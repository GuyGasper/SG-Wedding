"""Exercise Git's actual pre-push input against disposable repositories."""
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest


ROOT = Path(__file__).resolve().parents[2]
ZERO = "0" * 40


class PrePushTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.directory = Path(self.temp.name)
        self.repo = self.directory / "repo"
        self.repo.mkdir()
        self.env = dict(os.environ)
        # Git exports repository settings when invoking hooks; keep fixtures isolated.
        for key in list(self.env):
            if key.startswith("GIT_"):
                self.env.pop(key)
        self.env["TMPDIR"] = str(self.directory)
        self.env["CHECK_RECORD"] = str(self.directory / "checks")
        self.git("init", "-q")
        self.git("config", "user.name", "Hook Test")
        self.git("config", "user.email", "hook@example.invalid")
        (self.repo / "scripts").mkdir()

    def git(self, *args):
        return subprocess.run(
            ["git", *args], cwd=self.repo, env=self.env,
            check=True, text=True, capture_output=True,
        ).stdout.strip()

    def commit(self, runner=None):
        (self.repo / "tracked.txt").write_text("committed contents\n")
        if runner is not None:
            (self.repo / "scripts/verify-local.sh").write_text(
                '#!/usr/bin/env bash\nset -euo pipefail\n'
                'cd "$(dirname "${BASH_SOURCE[0]}")/.."\n' + runner
            )
        self.git("add", ".")
        self.git("commit", "-qm", "Test snapshot")
        return self.git("rev-parse", "HEAD")

    def push(self, *updates):
        return subprocess.run(
            ["bash", str(ROOT / ".githooks/pre-push"), "origin", "unused"],
            input="".join(update + "\n" for update in updates),
            cwd=self.repo, env=self.env, capture_output=True, text=True,
        )

    def test_checks_committed_files_and_deduplicates_refs(self):
        oid = self.commit(
            'test "$(cat tracked.txt)" = "committed contents"\n'
            'echo checked >> "$CHECK_RECORD"\n'
        )
        (self.repo / "tracked.txt").write_text("uncommitted changes")
        (self.repo / "scripts/verify-local.sh").write_text("exit 97\n")
        result = self.push(
            f"refs/heads/main {oid} refs/heads/main {ZERO}",
            f"refs/tags/release {oid} refs/tags/release {ZERO}",
        )
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        self.assertEqual(Path(self.env["CHECK_RECORD"]).read_text(), "checked\n")
        self.assertEqual(list(self.directory.glob("sg-wedding-prepush.*")), [])

    def test_failure_blocks_push_and_retains_log(self):
        oid = self.commit("echo failing-check\nexit 7\n")
        result = self.push(f"refs/heads/main {oid} refs/heads/main {ZERO}")
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("Push blocked", result.stderr)
        snapshots = list(self.directory.glob("sg-wedding-prepush.*"))
        self.assertEqual(len(snapshots), 1)
        self.assertIn("failing-check", (snapshots[0] / "verify.log").read_text())

    def test_checks_each_distinct_commit(self):
        first = self.commit('echo first >> "$CHECK_RECORD"\n')
        second = self.commit('echo second >> "$CHECK_RECORD"\n')
        result = self.push(
            f"refs/heads/main {first} refs/heads/main {ZERO}",
            f"refs/heads/next {second} refs/heads/next {ZERO}",
        )
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(Path(self.env["CHECK_RECORD"]).read_text(), "first\nsecond\n")

    def test_deletions_and_non_commit_refs_do_not_run_checks(self):
        oid = self.commit("exit 91\n")
        blob = self.git("hash-object", "tracked.txt")
        result = self.push(
            f"(delete) {ZERO} refs/heads/old {oid}",
            f"refs/tags/blob {blob} refs/tags/blob {ZERO}",
        )
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertFalse(Path(self.env["CHECK_RECORD"]).exists())

    def test_commit_without_runner_is_blocked(self):
        oid = self.commit()
        result = self.push(f"refs/heads/main {oid} refs/heads/main {ZERO}")
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("missing scripts/verify-local.sh", result.stderr)

    def install(self):
        (self.repo / ".githooks").mkdir(exist_ok=True)
        shutil.copy2(ROOT / ".githooks/pre-push", self.repo / ".githooks/pre-push")
        shutil.copy2(ROOT / "scripts/install-git-hooks.sh", self.repo / "scripts/install-git-hooks.sh")
        return subprocess.run(
            ["bash", "scripts/install-git-hooks.sh"], cwd=self.repo,
            env=self.env, capture_output=True, text=True,
        )

    def test_installer_is_repeatable(self):
        for _ in range(2):
            result = self.install()
            self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(self.git("config", "--get", "core.hooksPath"), ".githooks")

    def test_git_push_invokes_hook_and_does_not_update_remote_on_failure(self):
        self.assertEqual(self.install().returncode, 0)
        self.commit("echo blocked-by-tests\nexit 9\n")
        remote = self.directory / "remote.git"
        self.git("init", "--bare", "-q", str(remote))
        result = subprocess.run(
            ["git", "push", str(remote), "HEAD:refs/heads/main"],
            cwd=self.repo, env=self.env, capture_output=True, text=True,
        )
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("Push blocked", result.stderr)
        self.assertEqual(self.git("ls-remote", str(remote)), "")

    def test_installer_preserves_other_hook_path(self):
        self.git("config", "core.hooksPath", "custom-hooks")
        result = self.install()
        self.assertNotEqual(result.returncode, 0)
        self.assertEqual(self.git("config", "--get", "core.hooksPath"), "custom-hooks")

    def test_installer_preserves_default_hooks(self):
        hook = self.repo / ".git/hooks/pre-commit"
        hook.write_text("#!/bin/sh\nexit 0\n")
        hook.chmod(0o755)
        result = self.install()
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("Existing Git hooks", result.stderr)


if __name__ == "__main__":
    unittest.main()
