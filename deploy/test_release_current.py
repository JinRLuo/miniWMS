import importlib.util
from pathlib import Path
import subprocess
import unittest
from unittest.mock import patch


spec = importlib.util.spec_from_file_location("release_current", Path(__file__).with_name("check-release-current.py"))
policy = importlib.util.module_from_spec(spec)
spec.loader.exec_module(policy)


class ReleaseCurrentTest(unittest.TestCase):
    def setUp(self):
        self.built = {"backend": "a" * 40, "frontend": "b" * 40}
        self.latest = {"truncated": False, "tree": [
            {"path": name, "type": "tree", "sha": value} for name, value in self.built.items()
        ]}

    def test_later_docs_deploy_and_miniprogram_changes_do_not_cancel_release(self):
        self.latest["tree"].extend([
            {"path": "README.md", "type": "blob", "sha": "c" * 40},
            {"path": "deploy", "type": "tree", "sha": "d" * 40},
            {"path": "miniprogram", "type": "tree", "sha": "e" * 40},
        ])
        self.assertTrue(policy.matches_application(self.built, self.latest))

    def test_new_backend_or_frontend_code_supersedes_release(self):
        for entry in self.latest["tree"]:
            original = entry["sha"]
            entry["sha"] = "f" * 40
            with self.subTest(path=entry["path"]):
                self.assertFalse(policy.matches_application(self.built, self.latest))
            entry["sha"] = original

    def test_removed_application_directory_supersedes_release(self):
        self.latest["tree"].pop()
        self.assertFalse(policy.matches_application(self.built, self.latest))

    def test_incomplete_api_response_fails_instead_of_silently_skipping(self):
        for response in ({}, {"truncated": True, "tree": []}, {"truncated": False, "tree": None}):
            with self.subTest(response=response), self.assertRaises(ValueError):
                policy.matches_application(self.built, response)

    def test_api_failure_propagates(self):
        with patch.dict(policy.os.environ, {"GITHUB_REPOSITORY": "example/project"}), \
             patch.object(policy.subprocess, "check_output", side_effect=[
                 self.built["backend"], self.built["frontend"], subprocess.CalledProcessError(1, "gh")
             ]), self.assertRaises(subprocess.CalledProcessError):
            policy.is_current("c" * 40)


if __name__ == "__main__":
    unittest.main()
