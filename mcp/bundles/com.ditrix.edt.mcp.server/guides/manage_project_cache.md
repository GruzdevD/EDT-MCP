## Project resolver cache

Use this tool to read or update one GitLab project entry in the checked-out worktree. The server operator grants `review.cacheRead` and `review.cacheWrite` independently. Supply the authorized `repoId`, `branch`, and an EDT `projectName` verified with `list_projects`.

```json
{"repoId":"app","projectName":"Demo","branch":"refs/heads/feature/APP-1","projectKey":"gitlab-demo","operation":"read"}
```

An old string entry is returned as an object with `edtProject`. An absent key has revision `absent`. Updating accepts a patch with the following fields.

- `edtProject` holds the explicit EDT route name. The resulting entry always needs it.
- `route` can record `repoId`, `branch`, and `projectName`. Supplied coordinates must match the authorized route.
- `smokeSubsystem` accepts `added`, `modified`, and `controlled` names, or null.
- `consumerConfigs` accepts objects with `name` and `edtProject`.
- `contractPages` accepts objects with `system` and `page`.
- `confluence` accepts `spaceKey` and `rootId`. They are stored as operator-supplied coordinates.

```json
{"repoId":"app","projectName":"Demo","branch":"refs/heads/feature/APP-1","projectKey":"gitlab-demo","operation":"update","expectedRevision":"absent","operationId":"d604f915-f8f5-4e74-b5e6-af5bd0f6d242","entry":{"edtProject":"Demo","confluence":{"spaceKey":"DEMO","rootId":"1234"}}}
```

Use the last returned revision for an existing entry. The server merges object fields and replaces supplied arrays. Existing fields and other project entries survive an update. Reuse the same UUID and content after a lost response. The receipt retains the original entry, digest and revision. A changed request under that UUID returns `request_conflict`; a fresh UUID with an old revision returns `revision_conflict`.

The entry limit is 32 KiB and the cache file limit is 256 KiB. The file must be untracked in HEAD and the index, and effectively ignored by Git. `tracked` and `not_ignored` require operator intervention. Run worktree preflight before the first mutation. A local transition lock acquired after preflight still blocks the update. Automatic updates on an existing run use `runId`, the original `ownerKey`, and current `runBranches` authorization.
