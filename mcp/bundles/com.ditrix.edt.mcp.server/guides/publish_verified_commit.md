## Publish a confirmed plan

Use a committed planId and the exact commitSha returned by confirm_project_commit within receipt retention. The review policy grants publication by full ref and remote alias, for example `"publishTargets":{"refs/heads/feature":{"origin":"https://git.example.org/team/project.git"}}`. The sole configured push URL (or fetch URL when no push URL is configured) must match the trusted destination. Credentials are supplied on the server.

Send the observed destination commit in expectedRemote, or absent for a new branch. Check status and observedSha after publication. A conflict requires a new observation. For unknown or a lost response, repeat the same request; an already published SHA reconciles to published.
