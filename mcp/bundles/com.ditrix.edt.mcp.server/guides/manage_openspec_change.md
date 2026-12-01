## Manage the remote change lifecycle

Use the authorized checked-out branch and the installed OpenSpec CLI configured for inspect_openspec. Create requires the create action and uses a stable operationId UUID. Retry with the same ID after interruption. Write the initial proposal using write_change_artifact create with expectedRevision=absent.

For names chosen during research, configure an operator-owned grant such as `"changePrefixes":{"auto-":["create","read","write","include","coordinate","archive"]}` under review. Exact names take precedence, followed by the longest matching prefix. A server receipt activates subsequent prefix actions for a successfully created name. Existing changes require a separate exact grant. Discovery returns the configured prefixes. Publication and branch actions require their own grants.

For design or archive, preview returns the selected repository-relative OpenSpec paths, message, parent, tree and planId. Review the records with inspect_openspec. Confirm with the same phase and the planId as operationId. The commit grant and existing commit consent apply. The design phase requires include; the archive phase requires archive. Publish the resulting committed plan separately. Archive preparation runs OpenSpec against a private snapshot and validates the resulting base specifications. A repeated confirmation checks the archive receipt and Git journal before attempting further writes.

After preview, call read with the same phase and operationId=planId, a path returned by preview, and a byte offset starting at 0. Verify blobId and treeId, then continue with nextOffset until complete. Deleted paths return status=deleted. After a server restart repeat confirm with the same planId. The archive worktree receipt and the Git journal persist independently. Ref, reflogs and selected index changes publish in one native NTFS transaction.

Before archive, use relocateEvidence with a change-relative path and the SHA-256 digest of its bytes from inspect_openspec. The destination preserves the relative path under openspec/.autopilot/evidence/<change> and must be ignored and untracked. The archive grant permits removal of the selected evidence from the index when the staged bytes match. A different staged version requires reconciliation. Retry with identical coordinates after a lost response. Configure edt.mcp.git.executable for the ignore check.

Prefix grants are branch-specific. For a change created by an earlier server version, repeat create with the original operationId on its original branch to upgrade its receipt.

If a concurrent commit advances HEAD after the worktree archive, confirm returns repreview_required. Call replan with the old planId as operationId. Review the new parent and tree, read the proposed specs, then confirm the new planId. The server checks the selected Git paths against the original parent and rejects a conflict on those paths.
