## Publish a confirmed plan

Use a committed planId and the exact commitSha returned by confirm_project_commit or by the archive receipt lookup in manage_openspec_change. Archive receipts retain the original parent, tree and SHA for seven days. The review policy grants publication by full ref and remote alias, for example `"publishTargets":{"refs/heads/feature":{"origin":"https://git.example.org/team/project.git"}}`. The sole configured push URL (or fetch URL when no push URL is configured) must match the trusted destination. Credentials are supplied on the server.

Send the observed destination commit in expectedRemote, or absent for a new branch. Check status and observedSha after publication. A conflict requires a new observation. For unknown or a lost response, repeat the same request. An already published SHA reconciles to published. An expired archive receipt or revoked publication grant prevents a new push.
