## Capture project sources

Use `capture_project_snapshot` to record the HEAD, index, and working-tree versions of authorized sources. Pass the returned `snapshotId` to `inspect_project_snapshot`.

```json
{"projectName":"Example","includedProjects":["ExampleExtension"]}
```

`includedProjects` is optional. The server authorizes each exact EDT project name independently and pins its configured location. Capture covers allowed extensions under `src/` and preserves staged and unstaged changes independently.

To prepare a capture for `run_yaxunit_tests`, pass `"forYaxunit":true` and include the EDT projects for the configuration extensions the tests need. The capture then requires the full supported source tree and the EDT project descriptors. A successful result includes `yaxunitReady:true`. Use that snapshot ID to run the exact captured disk sources.

The build capture retains permitted files under `src/` even when Git ignores them. It checks `Configuration.mdo` and the declared metadata files, including nested subsystems. A capture for review follows the Git ignore rules for untracked files.

## Server setup

Use a dedicated Windows EDT installation with local working trees. Configure a token on the loopback MCP listener and require authentication on the protected route used by the client. Set the JVM property `edt.mcp.snapshots.policy` to a JSON object keyed by exact EDT project name.

```json
{"Example":{"location":"C:\\Dev\\Example","extensions":["mdo","bsl"]}}
```

Add `"yaxunit":true` to each project grant that may be executed. Include all source file types used by those projects in the respective `extensions` allowlists. Use the execution grant for project code trusted to run as the EDT server account.

Use the work tree's local `.git` directory. The source reader uses Windows handles and refuses reparse points in the capture scope. Keep the token and real policy locations in the stand's private configuration.

## Capture result

`projects` includes each project's branch, HEAD, and fingerprint of captured disk inputs, including unchanged allowed files. `rawDiskComparison` flags projects where Git attributes or configuration may require normalization. The registry keeps snapshots for ten minutes, with a limit of four retained snapshots per authenticated caller and a shared byte quota.

- `verified` means EDT has confirmed the captured inputs against the model.
- `diverged` means EDT has a dirty editor in scope or supplied evidence of different inputs.
- `unknown` means EDT supplied no matching model evidence.

`yaxunitReady` describes the retained disk inputs. It is independent of the live model status. Unsaved edits in EDT remain outside the capture.

Capture fails if its source observations disagree or a capture limit is reached. It reads source files without saving editors or resynchronizing the project.

## Repository capture for Step 5

After staging, request repository coverage for the checked-out branch. Use the same snapshot with `inspect_project_snapshot` for selective commit entry IDs and `inspect_project_version` for repository review.

```json
{"projectName":"Example","scope":"repository","repoId":"app","branch":"refs/heads/review"}
```

Authorize the exact worktree and branch in the project's `review` policy. Enable `repositoryInventory` for changed names and version coordinates, `repositoryContent` for addressed bytes and patches, or both. The response includes `repositoryGateId` when both grants permit complete inspection. It identifies the same snapshot, repository, branch and parent used for the Step 5 preview.

The repository capture includes changed tracked paths and nonignored untracked files. Only the root `openspec/` directory is excluded from the review scope. Review its decision documents by revision through `read_change_artifact`.

The repository walk requires local NTFS with working change notifications. It limits work to 50,000 entries, directory depth 96, 30 seconds, 4 MiB per file and 64 MiB of captured bytes per repository walk. Capture fails on unstable inputs, unsupported Git normalization, or unsupported paths. The snapshot TTL and shared registry quota apply.
