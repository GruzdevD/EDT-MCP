## Create intent and recovery

On branches listed in `review.intentBranches`, OpenSpec scaffold creation requires a saved intent. The branch also needs the normal context branch and change `create` grants. Keep the same authorized `repoId`, `projectName`, and checked-out `branch` for all operations.

1. Choose `changeId` and a canonical `operationId` UUID. Call `digest` with these coordinates and keep the returned `requestDigest`.
2. For manual research, call `save` with the coordinates and digest before sending create. To recover with a new client, call `read` without the change and UUID. A single pending intent is returned directly. When discovery is ambiguous, select one of the returned owned candidates and read its exact coordinate.
3. Call `create` with the original name, UUID and digest. Repeat that request after a lost response. A different request conflicts, and an independently existing change name returns `name_conflict`.
4. After the create receipt is known, call `complete` for a manual intent. Then write `exploreSummary` with `write_change_artifact`, operation `create`, and expected revision `absent`. The file is immediately readable in the managed scaffold under the change `read` grant.

An automatic client saves the object `{"changeId":"example","operationId":"d604f915-f8f5-4e74-b5e6-af5bd0f6d242","requestDigest":"<digest>"}` as the active run's `create-intent.json` with the run CAS. Recover that file with the same principal and owner key. Call `create` with the original intent fields plus `runId` and `ownerKey`. Bind the run after recovering the create receipt. Keep owner keys in the client's credential store.

```json
{"repoId":"app","projectName":"Demo","branch":"refs/heads/feature/APP-1","operation":"read"}
```

Discovery returns only the current principal's pending intents for the authorized route. Completed intents remain addressable with their original UUID. Pending intent creation and scaffold creation check the same local transition-lock namespace used by worktree preflight.
