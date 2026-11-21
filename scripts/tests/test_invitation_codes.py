import importlib.util
from pathlib import Path
import re
import tempfile
import unittest

spec = importlib.util.spec_from_file_location('codes', Path(__file__).resolve().parents[1] / 'issue-invitation-codes.py')
codes = importlib.util.module_from_spec(spec)
spec.loader.exec_module(codes)


class InvitationCodeTests(unittest.TestCase):
    def groups(self):
        return [{'id': 'aa253fd9-0850-4dd3-bf07-d8d8f44a5b58', 'label': 'Family A'},
                {'id': '38813eec-32c9-488f-9154-62d3cd0fc785', 'label': 'Family B'}]

    def test_unique_private_codes_survive_reordered_and_partial_loads(self):
        first = codes.build_manifest(self.groups(), [])
        self.assertEqual(len({row['invite_code'] for row in first}), 2)
        for row in first:
            self.assertRegex(row['invite_code'], r'^[A-HJ-NP-Z2-9]{4}(-[A-HJ-NP-Z2-9]{4}){2}$')
        self.assertEqual(first, codes.build_manifest(list(reversed(self.groups())), first))
        self.assertEqual(first, codes.build_manifest(self.groups()[:1], first))

    def test_sql_contains_only_hashes_and_guards_against_accidental_rotation(self):
        manifest = codes.build_manifest(self.groups(), [])
        sql = codes.render_sql(manifest, self.groups())
        for row in manifest:
            self.assertNotIn(row['invite_code'], sql)
            self.assertNotIn(codes.normalize(row['invite_code']), sql)
        self.assertIn('already has a different code', sql)
        self.assertIn('FOR UPDATE', sql)
        self.assertIn('IF NOT FOUND', sql)

    def test_rejects_corrupt_duplicate_codes(self):
        manifest = codes.build_manifest(self.groups(), [])
        manifest[1]['invite_code'] = manifest[0]['invite_code']
        with self.assertRaises(ValueError): codes.build_manifest(self.groups(), manifest)
        with self.assertRaises(ValueError): codes.normalize('ABCD-EFGH-JKLI')

    def test_writes_owner_only_files(self):
        with tempfile.TemporaryDirectory() as directory:
            target = Path(directory) / 'codes.json'
            codes.private_write(target, 'private')
            self.assertEqual(target.stat().st_mode & 0o777, 0o600)
            self.assertEqual(target.read_text(), 'private')
