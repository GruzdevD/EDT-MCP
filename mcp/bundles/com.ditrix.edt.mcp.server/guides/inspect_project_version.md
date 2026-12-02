## Read an immutable source version

For a committed tree, supply commitSha and the full authorized branch ref in place of snapshotId and side:

    {"repoId":"app","projectName":"Base","commitSha":"<final SHA>","branch":"refs/heads/main","view":"diff","baseSha":"<BASE SHA>"}

Use the same endpoints for every page. Omitting baseSha compares a single-parent commit to its parent. Rename and deletion are represented by their old and new paths. Request the base manifest to obtain file handles for removed paths. A snapshot diff compares HEAD to the selected side. Each diff item reports whether its own text patch is complete. Use content for exact bytes when a patch exceeds the limit.

Configure a project in the existing authenticated loopback snapshot policy. Add this field inside its project grant:

    "review": {"repoId":"app","workTree":"C:\\Dev\\Repository","branches":["refs/heads/main"]}

Use the alias, EDT project and capture ID to read the manifest. The server checks the captured work tree and branch against the current project policy on every page. Capture again after enabling review.

    {"repoId":"app","projectName":"Base","snapshotId":"<id>","side":"disk","view":"manifest"}

Head, index and disk have separate manifests. An unchanged file appears on each side on which it exists. Use its fileId to request exact bytes or search for a UTF-8 literal across authorized files:

    {"repoId":"app","projectName":"Base","snapshotId":"<id>","side":"disk","view":"content","fileId":"<id>"}
    {"repoId":"app","projectName":"Base","snapshotId":"<id>","side":"head","view":"literalSearch","literal":"ПроверитьИтог"}

Decode base64 pages and concatenate in byteOffset order. Search offsets are zero-based bytes. Each page carries at most 20 rows or 16 KiB of file content. Search examines at most 1 MiB of candidate byte positions per page. The source capture supports files up to 4 MiB. Pass nextCursor with identical arguments until complete is true. A reason without a cursor reports incomplete coverage. The default projectSources scope covers captured files for the allowed source extensions. Request repository scope when the check requires other files, including root CI settings. The snapshot lifetime is ten minutes.

Use baselineId for the retained first failed or broken job. Exact perimeterPaths in the project's review policy enable scope=perimeter for a snapshot or a reachable commit.

For a committed tree, review.repositoryInventory=true grants repository-wide changed path names and object coordinates. Request scope=repository, view=diff and a reachable commitSha and baseSha on the authorized branch. Collect all pages. Rows carry oldPath/newPath, object IDs and Git modes. A rename can appear as deletion plus addition. Raw paths that cannot be represented or an inventory above 50,000 changes yield incomplete coverage.

The independent review.repositoryContent=true grant permits reading regular file bytes anywhere in reachable Git trees on the authorized branches. Both grants default to false. Supply the repository-relative path in fileId with view=content to read that commit, or view=diff to inspect its patch against baseSha. Check patch completeness separately and read the two file versions if needed.

For a candidate, the project diff lists selected source changes against its captured parent, including deletions.

For commit reads, `history_in_progress` means the server visited one portion of
up to 4,096 unique commits. Repeat the same query with its `historyCursor`.
Keep that value while reading subsequent data pages. The total proof limit is
8,192 unique commits. `history_limit`, `unreachable`, `shallow_history`
and `observed_head_changed` give distinct terminal results for that proof.

## Read a Step 5 repository snapshot

Use the snapshot ID from an explicit repository capture. With `repositoryInventory`, request `view=manifest` and follow every `nextCursor`. Rows identify the changed path and give separate presence, mode, size, Git blob ID and SHA-256 digest for HEAD, index and disk. Inventory pages carry version coordinates only.

`trackedHeadToDisk` identifies paths in the tracked Git comparison. `untracked`
identifies nonignored files outside the index. A staged deletion that has
been recreated on disk still records its physical disk side for review.

```json
{"repoId":"app","projectName":"Base","snapshotId":"<id>","scope":"repository","side":"disk","view":"manifest"}
```

With `repositoryContent`, supply the Git-relative `fileId` and select `head`, `index`, or `disk`. Use the same request and cursor until complete. For an absent side the response says `present:false`. For a present side, assemble decoded pages by `byteOffset` and verify the full length and digest. An addressed `view=diff` compares HEAD to index or disk. If `patchComplete` is false, check the reason and read both sides to reconstruct the comparison. A complete inventory establishes that the names were exhausted.

```json
{"repoId":"app","projectName":"Base","snapshotId":"<id>","scope":"repository","side":"head","view":"content","fileId":"ci/analyzer.yml"}
```

With both grants, retain the capture's `repositoryGateId` through preview. Each page requires current authorization. Expired snapshots and cursors from another request are refused.
