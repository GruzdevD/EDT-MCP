## Prepare the autonomous run

Use the checked-out local branch and its configured repoId/projectName. Operation ignore requires that branch in review.ignoreBranches and an absolute trusted Git executable in the server property edt.mcp.git.executable. The response reports each of the two harness rules, effective ignored status and whether the cache is tracked. FAIL must be recorded in the run log. The client decides phase progression according to the harness protocol.

Operation compare requires review.compareTargets, keyed by branch and remote name with the pinned fetch URL as value. The server fetches objects needed to compare the advertised branch and returns the observed SHAs and ahead/behind counts. The local index, HEAD and remote-tracking ref stay in place. Distinguish remote_branch_absent and remote_unavailable from a successful comparison.
