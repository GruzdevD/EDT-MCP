## Write an exact working-tree revision

Configure grants for the named change. write permits normative edits, report permits buildReview, create-only evidence (raw, boundary, manifest) and task completion checkboxes. append permits typed build events in iterationLog. Build events carry an operation UUID and a base64 payload. Human approval is obtained separately by the confirm workflow.

    {"repoId":"app","projectName":"Base","branch":"refs/heads/main","changeId":"fix-rate","kind":"boundary","itemId":"review-1","operation":"create","expectedRevision":"absent","base64":"<bytes>"}

Use read_change_artifact to obtain the current revision for put. Concurrent changes cause a conflict. checkbox accepts a complete tasks document in which only unchecked task boxes become checked. For append, send the same operationId, original expectedRevision and identical bytes on retry. The log retains the operation marker and the server reconstructs the original receipt even after later appends. Use a new UUID for a distinct event.

Writes require local transactional NTFS support and exclusive access to the target. On conflict, read the file before deciding whether to retry. The operation updates the working tree independently of Git staging.

Use designVisual for design-visual.md and exploreSummary for explore-summary.md. Both accept create and put under the write grant.

For a manual build journal, use `operation=appendMarkdown` and `kind=iterationLog`.
Encode the exact UTF-8 fragment in `base64`, including any required line breaks.
Supply the current document revision and a canonical `operationId` UUID.
The server stores the receipt with the append in a single transaction. On a
lost response, retry with the same UUID, original revision and payload. The
receipt reports the original resulting revision and SHA-256 digest after later
appends as well. The complete journal remains subject to the 256 KiB document
limit.

Use `operation=storeManualEvidence` for temporary material in a manual build.
Pass `kind=raw`, `probe`, `checkpoint`, or `diagnostic`, the item ID, exact
base64 bytes, the expected revision or `absent`, and an operation UUID.
Raw, probe, and checkpoint IDs are lowercase hyphenated names. Diagnostic
IDs are UTC timestamps in `yyyyMMdd-HHmmss` format.

The change's `report` grant permits writing. For a checkpoint also supply the
active change coordination `generation`, `coordinateRevision`, and
`ownerKey` under the `coordinate` grant. A retry preserves the original
receipt. The destination must be untracked and effectively ignored. The
server uses its configured trusted Git executable to check the ignore rule.

Raw, probes, and checkpoints use `openspec/.autopilot/evidence/<change>/`.
Diagnostics use `openspec/.autopilot/edt-errors/`, with two snapshots retained
per change. The limits are 256 KiB for one file, 128 materials and 16 MiB per
change. Reading expires after seven days.
For the first research artifact in a managed scaffold, create `exploreSummary`
with expected revision `absent` and the change's `write` grant. After losing the
write response, read the artifact and compare its digest with the bytes originally
submitted. Use `concept`, `architecture`, and `datamodel` for explicitly selected
design material. Nested deltas use capability paths such as `accounting/registers`
as the `itemId`.
