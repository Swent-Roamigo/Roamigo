# AI assistance was used for implementation support.
"""Tests for guard.py. Run with: python3 -m unittest discover -s .claude/hooks

Git behaviour is tested in real temporary repositories, so the guard reads actual repository state.
"""
import io
import json
import os
import subprocess
import sys
import tempfile
import unittest
from unittest import mock

sys.path.insert(0, os.path.dirname(__file__))
import guard  # noqa: E402


def git(cwd, *args):
    subprocess.run(["git", "-C", cwd, *args], check=True, capture_output=True)


def write(cwd, name, text="x"):
    with open(os.path.join(cwd, name), "w") as handle:
        handle.write(text)


class RepoCase(unittest.TestCase):
    """A repository on `main` with one commit, and helpers to run commands against it."""

    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.repo = os.path.realpath(self.tmp.name)
        git(self.repo, "init", "-q", "-b", "main")
        git(self.repo, "config", "user.email", "t@example.com")
        git(self.repo, "config", "user.name", "t")
        write(self.repo, "README.md")
        git(self.repo, "add", "README.md")
        git(self.repo, "commit", "-q", "-m", "init")

    def refused(self, command):
        return guard.check(command, self.repo) is not None

    def run_main(self, command):
        payload = json.dumps({"tool_input": {"command": command}, "cwd": self.repo})
        with mock.patch("sys.stdin", io.StringIO(payload)), mock.patch("sys.stderr", io.StringIO()):
            return guard.main()


class PushTest(RepoCase):
    def test_refuses_pushing_to_main_by_name(self):
        for command in ["git push origin main", "git push origin HEAD:main", "git push -u origin master",
                        "git push origin +main", "git push origin feature/x:refs/heads/main"]:
            self.assertTrue(self.refused(command), command)

    def test_refuses_an_implicit_push_while_on_main(self):
        for command in ["git push", "git push origin", "git push -u origin", "git push origin HEAD"]:
            self.assertTrue(self.refused(command), command)

    def test_allows_an_implicit_push_on_a_feature_branch(self):
        git(self.repo, "switch", "-q", "-c", "feature/x")
        for command in ["git push", "git push -u origin", "git push origin HEAD"]:
            self.assertFalse(self.refused(command), command)

    def test_allows_pushing_a_named_branch_while_on_main(self):
        self.assertFalse(self.refused("git push -u origin feature/x"))

    def test_refuses_all_and_mirror(self):
        self.assertTrue(self.refused("git push --all origin"))
        self.assertTrue(self.refused("git push --mirror"))

    def test_refuses_plain_force_but_not_lease(self):
        self.assertTrue(self.refused("git push --force origin feature/x"))
        self.assertTrue(self.refused("git push -f origin feature/x"))
        self.assertFalse(self.refused("git push --force-with-lease origin feature/x"))

    def test_sees_a_push_inside_a_longer_command(self):
        self.assertTrue(self.refused("git status && git push origin main"))

    def test_a_git_c_option_does_not_hide_the_push(self):
        self.assertTrue(self.refused("git -C . push origin main"))


class StagingTest(RepoCase):
    def test_refuses_adding_secrets_by_name(self):
        for name in ["app/google-services.json", "local.properties", "firebase.local.json", ".env"]:
            self.assertTrue(self.refused(f"git add {name}"), name)

    def test_refuses_a_broad_add_that_would_stage_a_secret(self):
        write(self.repo, "firebase.local.json")
        for command in ["git add .", "git add -A", "git add --all", "git add -u", "git add ."]:
            self.assertTrue(self.refused(command), command)

    def test_allows_a_broad_add_when_the_secret_is_ignored(self):
        write(self.repo, ".gitignore", "firebase.local.json\n")
        write(self.repo, "firebase.local.json")
        self.assertFalse(self.refused("git add ."))
        self.assertFalse(self.refused("git add -A"))

    def test_allows_an_ordinary_add(self):
        write(self.repo, "notes.md")
        self.assertFalse(self.refused("git add notes.md"))
        self.assertFalse(self.refused("git add ."))

    def test_refuses_a_commit_with_a_staged_secret(self):
        write(self.repo, "local.properties")
        git(self.repo, "add", "-f", "local.properties")
        self.assertTrue(self.refused('git commit -m "x"'))

    def test_refuses_commit_a_with_a_modified_tracked_secret(self):
        write(self.repo, "local.properties", "1")
        git(self.repo, "add", "-f", "local.properties")
        git(self.repo, "commit", "-q", "-m", "oops")
        write(self.repo, "local.properties", "2")
        self.assertTrue(self.refused('git commit -am "x"'))
        self.assertFalse(self.refused('git commit -m "x"'))

    def test_allows_a_clean_commit(self):
        write(self.repo, "notes.md")
        git(self.repo, "add", "notes.md")
        self.assertFalse(self.refused('git commit -m "x"'))


class GhTest(RepoCase):
    def gate(self, command, code=0, output="READY"):
        with mock.patch.object(guard, "run_gate", return_value=(code, output)) as gate:
            refused = self.refused(command)
        return refused, gate

    def test_refuses_priority_labels(self):
        self.assertTrue(self.refused("gh pr edit 5 --add-label P1"))
        self.assertTrue(self.refused("gh pr create --label bug,P0"))
        self.assertFalse(self.refused("gh pr edit 5 --add-label bug"))

    def test_refuses_a_session_link(self):
        self.assertTrue(self.refused('git commit -m "x https://claude.ai/code/session_01abc"'))

    def test_refuses_closing_and_merging(self):
        for command in ["gh pr merge 5", "gh pr close 5", "gh pr reopen 5"]:
            self.assertTrue(self.refused(command), command)

    def test_approval_of_a_numbered_pr_runs_the_gate(self):
        refused, gate = self.gate("gh pr review 12 --approve")
        self.assertFalse(refused)
        gate.assert_called_once_with("12", "", self.repo)

    def test_approval_refused_when_the_gate_fails(self):
        refused, _ = self.gate("gh pr review 12 --approve", code=1, output="NOT READY")
        self.assertTrue(refused)

    def test_approval_without_a_number_checks_the_current_branch(self):
        refused, gate = self.gate("gh pr review --approve -b ok")
        self.assertFalse(refused)
        gate.assert_called_once_with("--current", "", self.repo)

    def test_approval_without_a_number_is_refused_when_not_green(self):
        refused, _ = self.gate("gh pr review --approve", code=1, output="NOT READY")
        self.assertTrue(refused)

    def test_approval_of_another_repository_passes_it_to_the_gate(self):
        for command in ["gh pr review 12 -R other/repo --approve", "gh pr review 12 --repo=other/repo --approve",
                        "gh pr review -R other/repo 12 -a"]:
            refused, gate = self.gate(command)
            self.assertFalse(refused, command)
            gate.assert_called_once_with("12", "other/repo", self.repo)

    def test_approval_by_url_or_branch_passes_the_selector(self):
        _, gate = self.gate("gh pr review https://github.com/o/r/pull/9 --approve")
        gate.assert_called_once_with("https://github.com/o/r/pull/9", "", self.repo)
        _, gate = self.gate("gh pr review feature/x --approve")
        gate.assert_called_once_with("feature/x", "", self.repo)

    def test_a_body_value_is_not_mistaken_for_the_selector(self):
        _, gate = self.gate('gh pr review -b "looks good" 12 --approve')
        gate.assert_called_once_with("12", "", self.repo)

    def test_commenting_or_requesting_changes_does_not_run_the_gate(self):
        for command in ["gh pr review 12 --comment -b hi", "gh pr review 12 --request-changes -b no"]:
            refused, gate = self.gate(command)
            self.assertFalse(refused, command)
            gate.assert_not_called()


class MainTest(RepoCase):
    def test_exit_code_two_refuses_and_zero_allows(self):
        self.assertEqual(2, self.run_main("git push origin main"))
        self.assertEqual(0, self.run_main("./gradlew check"))

    def test_ignores_malformed_input(self):
        with mock.patch("sys.stdin", io.StringIO("not json")):
            self.assertEqual(0, guard.main())

    def test_a_command_with_unbalanced_quotes_is_still_read(self):
        self.assertTrue(self.refused("git push origin main 'oops"))


if __name__ == "__main__":
    unittest.main()
