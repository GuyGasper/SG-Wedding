import importlib.util
import json
from pathlib import Path
import unittest
from unittest.mock import Mock, patch

spec = importlib.util.spec_from_file_location("verify_https", Path(__file__).parents[1] / "verify-https.py")
verify = importlib.util.module_from_spec(spec)
spec.loader.exec_module(verify)


class GuestFeatureSmokeTest(unittest.TestCase):
    def test_accepts_only_explicitly_disabled_flags(self):
        connection = Mock()
        with patch.object(verify, "fetch", return_value=(
                json.dumps({"rsvpUiEnabled": False, "registryUiEnabled": False}).encode(), {}, 0, 0)) as fetch:
            verify.verify_guest_ui_disabled(connection)
        fetch.assert_called_once_with(connection, "/api/features")

    def test_rejects_enabled_missing_and_non_boolean_flags(self):
        for flag in ("rsvpUiEnabled", "registryUiEnabled"):
            for value in (True, None, "false", "true", 0):
                with self.subTest(flag=flag, value=value):
                    features = {"rsvpUiEnabled": False, "registryUiEnabled": False, flag: value}
                    with patch.object(verify, "fetch", return_value=(json.dumps(features).encode(), {}, 0, 0)):
                        with self.assertRaisesRegex(AssertionError, flag):
                            verify.verify_guest_ui_disabled(Mock())
            with patch.object(verify, "fetch", return_value=(b"{}", {}, 0, 0)):
                with self.assertRaises(AssertionError):
                    verify.verify_guest_ui_disabled(Mock())


if __name__ == "__main__":
    unittest.main()
