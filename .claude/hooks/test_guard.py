# AI assistance was used for implementation support.
"""Tests for guard.py. Run with: python3 -m unittest discover -s .claude/hooks"""
import io
import json
import os
import sys
import unittest
from unittest import mock

sys.path.insert(0, os.path.dirname(__file__))
import guard  # noqa: E402


def run(command: str) -> int:
    payload = json.dumps({"tool_input": {"command": command}})
    with mock.patch("sys.stdin", io.StringIO(payload)), mock.patch("sys.stderr", io.StringIO()):
        return guard.main()


class GuardTest(unittest.TestCase):
    def test_refuses_pushing_to_main(self):
        for command in ["git push origin main", "git push origin HEAD:main", "git push -u origin master"]:
            self.assertEqual(2, run(command), command)

    def test_allows_pushing_a_branch(self):
        self.assertEqual(0, run("git push -u origin feature/x"))
        self.assertEqual(0, run("git push --force-with-lease origin feature/x"))

    def test_refuses_plain_force_push(self):
        self.assertEqual(2, run("git push --force origin feature/x"))

    def test_refuses_adding_secrets(self):
        for name in ["app/google-services.json", "local.properties", "firebase.local.json", ".env"]:
            self.assertEqual(2, run(f"git add {name}"), name)
        self.assertEqual(0, run("git add app/src/main"))

    def test_refuses_priority_labels(self):
        self.assertEqual(2, run("gh pr edit 5 --add-label P1"))
        self.assertEqual(0, run("gh pr edit 5 --add-label bug"))

    def test_refuses_a_session_link(self):
        self.assertEqual(2, run('git commit -m "x https://claude.ai/code/session_01abc"'))

    def test_refuses_closing_and_merging(self):
        self.assertEqual(2, run("gh pr merge 5"))
        self.assertEqual(2, run("gh pr close 5"))

    def test_approval_needs_a_green_gate(self):
        with mock.patch("subprocess.run") as gate:
            gate.return_value = mock.Mock(returncode=1, stdout="NOT READY", stderr="")
            self.assertEqual(2, run("gh pr review 12 --approve"))
            gate.return_value = mock.Mock(returncode=0, stdout="READY", stderr="")
            self.assertEqual(0, run("gh pr review 12 --approve"))

    def test_commenting_does_not_run_the_gate(self):
        with mock.patch("subprocess.run") as gate:
            self.assertEqual(0, run("gh pr review 12 --comment -b hi"))
            gate.assert_not_called()

    def test_ignores_malformed_input(self):
        with mock.patch("sys.stdin", io.StringIO("not json")):
            self.assertEqual(0, guard.main())


if __name__ == "__main__":
    unittest.main()
