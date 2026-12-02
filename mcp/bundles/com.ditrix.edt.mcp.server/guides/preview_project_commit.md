# preview_project_commit

Preview a commit from changed disk entries in one retained project snapshot. Get the entry IDs with `inspect_project_snapshot` using the snapshot without `compareTo`. Pass the `snapshotId`, explicit `entryIds`, and final commit `message`. Select both IDs for an identified rename.

The preview reports the captured `modelStatus`, branch, parent SHA, tree ID, message, and selected versions. A stable capture with `modelStatus: "unknown"` is eligible. The status indicates that EDT could not attest that the model matches the disk. A `diverged` capture is rejected.

Each selected project must permit the exact local branch in its server-side `commitBranches` list. Select files from one ordinary local Windows work tree with an attached HEAD. Resolve index conflicts and align partially staged selections before retrying. Repositories with required commit signing, commit hooks, unsupported index layouts, or unconfirmed disk normalization are refused. Unselected staged changes do not enter the planned tree.

Filter drivers declared in the system or user Git configuration, including Git LFS, can make the disk comparison unconfirmed even on a repository without its own filter rules.

```json
{"snapshotId":"b0bb4f47-9d5f-48ae-a8a5-0acfacba4fd1","entryIds":["1dc01644-aca0-4fcf-bdff-d878f1a4e000"],"message":"Update the calculation module"}
```

The authenticated Windows EDT server reads the project grant from `edt.mcp.snapshots.policy`. For example, this grant adds preview access on `refs/heads/review` and gives confirmation access on that branch through `commit: true`.

```json
{"TestConfiguration":{"location":"C:\\work\\TestConfiguration","extensions":["bsl","mdo"],"commitBranches":["refs/heads/review"],"commit":true}}
```

Review the selected `entries`, `parentSha`, `treeId`, and `message`, then pass `planId` to `confirm_project_commit`. An expired snapshot or a changed Git state calls for a new capture and preview.
# Build verification

Add buildReview with repoId, changeId and projectName for a build preview. Include checked-out projects in snapshot order, base first. Optional artifacts contain kind, itemId (for nested types) and the revision from read_change_artifact. Enable the change's include and read grants to select documents. dependencies lists additional read-only projects in extension order, each with projectName, repoId, full branch and full commitSha.

Preview applies the selected source and document revisions to the parent tree. candidateInputsId identifies the retained inputs until expiresAt. inputs records each project, its tree, revision and fingerprint. manifestId binds their order and all source and descriptor bytes. Use inspect_project_version with planId, treeId and projectName to page through the actual build files. Verify again after changing a selected file, document or HEAD.

The base project can identify the build even when only a captured extension has selected source changes.

## Step 5 manual review

For manual remote verification, set `buildReview.profile` to `step5` and pass the `repositoryGateId` from the exact capture taken after staging. Complete the repository inspection and append the review result before requesting the final plan. Both repository grants and the change's read grant must still apply.

`buildReview.decisionInputs` lists the revisions used for the decision. Supply `proposal`, `design`, `tasks`, `iterationLog`, `designReview`, every `delta` in the current change, `metadataReview`, `buildReview`, and the other reports used for the decision. Each revision entry has `kind`, an `itemId` for a delta or another indexed kind, and the working-tree `revision` from `read_change_artifact`. `buildReview.artifacts` separately selects documents to commit.

Record a permitted absence by supplying the `kind`, `absentReason` and verbatim `journalEvidence`. Use `noTopLevelMetadata` for the canonical skipped design review and supply the recorded human agreement as `consentEvidence`. Use `metadataNotApplicable` for an inapplicable metadata report or plan, and `preExternalReview` for an absent build report before the external review. The harness establishes which branch applies and which decision is authorized.

Run YAxUnit with the final plan's `candidateInputsId`. After a successful match, confirm that `planId`. Changes to the repository gate or a decision document invalidate confirmation. Capture, review and test again when the plan becomes stale.
