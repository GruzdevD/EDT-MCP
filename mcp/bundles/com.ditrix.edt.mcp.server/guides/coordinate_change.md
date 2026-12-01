## Coordinate a harness transition

Use this operation for initial binding or replacement of roles in an existing change on the checked-out authorized branch. The change requires the coordinate action in its review grant. All calls include repoId, projectName, branch, changeId and ownerKey. Generate the private ownerKey (32 random bytes in lowercase hex) in the originating runtime before the first call. Retain it in private runtime state so an authenticated resumed session can present it. Keep the key out of reports, handoffs and Git.

1. Call acquire with sessionId, a fresh canonical UUID in replacementId, and purpose set to initial or replacement. Only active authorizes the transition. The shared directory is the Git path harness-replacement/&lt;change&gt;.lock. Its owner.json contains version (1), owner_session_id, replacement_id and purpose.
2. Call save with the same coordinates, the decimal expectedRevision as a string and a JSON object encoded in the checkpoint string. Store the profile, role bindings, authorization and evidence coordinates required to resume. A successful save advances revision. An identical retry at the previous revision returns the saved result.
3. Read without replacementId to discover the active binding, or read with its UUID to recover the final checkpoint. A fresh process can resume through the same authenticated runtime and ownerKey.
4. Release with the expected revision after verifying the checkpoint. If the response is lost, repeat the same release. A releasing result requires reconciliation before ordinary work resumes.

Foreign, incomplete or unsupported locks remain in place. A generation_used response prevents a completed transition from being acquired a second time. Inspect the status field on every successful tool response.
