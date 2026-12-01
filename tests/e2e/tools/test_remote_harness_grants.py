"""The six remote harness operations enforce the repository grant independently."""
from harness import PROJECT, assert_error, call, e2e_test


def denied(name, **arguments):
    scope = {"projectName": PROJECT, "repoId": "unavailable", "branch": "refs/heads/missing"}
    assert_error(call(name, {**scope, **arguments}))


@e2e_test(tool="coordinate_change")
def test_foreign_transition_is_private():
    denied("coordinate_change", changeId="demo", operation="read", ownerKey="0" * 64)


@e2e_test(tool="inspect_openspec")
def test_foreign_context_is_private():
    denied("inspect_openspec", view="discovery")


@e2e_test(tool="manage_harness_run")
def test_foreign_run_is_private():
    denied("manage_harness_run", operation="read", ownerKey="0" * 64)


@e2e_test(tool="manage_openspec_change")
def test_foreign_archive_cannot_be_prepared():
    denied("manage_openspec_change", changeId="demo", phase="archive", operation="preview")


@e2e_test(tool="prepare_harness_worktree")
def test_foreign_remote_cannot_be_compared():
    denied("prepare_harness_worktree", operation="compare", remote="origin")


@e2e_test(tool="publish_verified_commit")
def test_foreign_plan_cannot_be_published():
    denied("publish_verified_commit", planId="fe29a1c7-7471-4bb6-b31d-4a604920e938",
           commitSha="0" * 40, expectedRemote="absent", remote="origin")
