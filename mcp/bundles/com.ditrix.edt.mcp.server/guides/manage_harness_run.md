## Preserve an autonomous run

Configure review.runBranches for the checked-out branch. The runtime keeps a private 32-byte ownerKey. Start with a new runId, operationId, expectedRevision=absent and the exact initial state.md encoded in base64. The change can be absent during research. Bind changeId with a subsequent state.md save under its coordinate grant.

Use read without runId or file to rediscover the current run and document digests. Use read with file to recover the exact Markdown/JSON bytes. Save writes the whole selected document against the run revision. Retry a lost final response with the same operationId and payload. Save the handoff before advancing the state to the next phase. The state, run-log, assumptions, phase handoffs and change-bound evidence are visible under the standard .autopilot locations. A local edit of the selected document results in working_tree_conflict.

Use finish after saving the terminal state. Supply runId, changeId when bound, ownerKey, expectedRevision and a new operationId. The server keeps the verified documents in private Git metadata and clears the active registration in one transaction. Local edits cause a conflict. Repeat with the same coordinates to reconcile a lost response, then start the next run with a new runId.

EDT error snapshots use edt-errors/errors-<change>-YYYYMMDD-HHMMSS.txt. Writes require the bound change and an untracked, effectively ignored path. The run keeps the newest two snapshots for that change.
