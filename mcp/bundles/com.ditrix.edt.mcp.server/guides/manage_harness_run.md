## Preserve an autonomous run

Configure `review.runBranches` for the checked-out branch. Use the original authenticated principal and a private 32-byte `ownerKey` encoded as lowercase hexadecimal. Start with a new `runId`, `generation` and `operationId`, `expectedRevision=absent` and `file=state.md`. The base64 document includes a blank `## Change` section. The server returns revision 0 and the generation to use for subsequent mutations. Keep the exact role identifiers, profile and budgets in the state document.

Before create, save `create-intent.json` with `changeId`, `operationId` and `requestDigest` as returned for the canonical create request. Call `manage_openspec_intent` to apply that exact create intent. Bind the resulting change using `operation=bind`, `file=state.md`, the selected `changeId`, the generation and current revision. The state payload names the same change in its `## Change` section. Bind requires `coordinate` on that change and verifies the committed scaffold receipt.

Use `read` without an ID to discover the active run. With `file`, it returns exact bytes and their SHA-256 digest. Use `checkpoint.json` for structured phase checkpoint data and `handoffs/design.md` for a verbatim handoff at the design gate. Each `save` compares generation and expectedRevision. A local edit to relevant recorded state returns `working_tree_conflict`. Retry a missing response with the original operationId and payload. Supply `operationId` to `read` to recover its receipt.

Save `final-report.md`, `assumptions.md` and the phase handoff before `finish`. Supply the same runId, changeId, generation and ownerKey with the current revision and a fresh operationId. Finish publishes a stable `resultId` and `retainUntil` and atomically releases the active slot. Repeat finish using its original identity to recover the same result address while a later run is active.

Use `discoverClosed` with the same branch, ownerKey and, when known, changeId. If discovery reports multiple retained matches, select the exact runId. Read the closed result by passing that runId and the requested file to `read`. At the seven-day deadline the retained result returns `expired`. A state file with no ownership ledger returns `existing_state` and reason `legacy_migration_required`.

Discovery uses a 64 KiB index for each owner, repository, branch and optional change. Discovery considers current grants before deciding ambiguity. Finish prunes expired entries, preserves every live candidate and returns `discovery_limit` if the combined live entries exceed the index budget. The active run remains available until a later finish succeeds. The direct result address remains available throughout retention independently of later finishes.

| Action | Required authorization |
|---|---|
| Start or discover an unbound run | Original principal, ownerKey and current `runBranches` |
| Bind or update checkpoint state | Original principal, ownerKey, generation, expectedRevision, current `runBranches` and `coordinate` on the bound change |
| Read the active or closed bound run | Original principal, ownerKey, current `runBranches` and `coordinate` on the bound change |
| Finish or replay a closed receipt | The same run and operation identity with current `runBranches` and `coordinate` |

EDT error snapshots use edt-errors/errors-<change>-YYYYMMDD-HHMMSS.txt. Writes require the bound change and an untracked, effectively ignored path. The run keeps the newest two snapshots for that change.

The server reserves the Git index, HEAD, packed refs and the selected ref while checking mutation destinations against Windows filename casing. It checks the current grant before publication and rolls back the run mutation if authorization changed.
