## Resolve a change for review

    {"repoId":"app","projectName":"Base","branch":"refs/heads/main","changeId":"fix-rate"}

Use the repository and branch from the project's review grant. The server fixes observedHead at request start and walks reachable history. It recognizes exact bracketed and legacy ticket subjects for dev-build and design. phases lists the matching SHAs, trees and parents, including design commits after the final build. buildDeltas contains just the before/after SHAs for each build in order. range covers everything from the parent of the earliest build to the last build, including intervening merges. Use buildDeltas for attribution.

The ticket prefix is optional for both phases. Design subjects can have a colon and a description after the exact change name. Check complete before consuming the range. On index_in_progress, repeat the request for another bounded portion of the ancestry check. Progress belongs to the observed head and change. A shallow history, ambiguous build chain, multi-parent build, absent build or more than 128 matching phases yields incomplete history. Supply expectedFinal to detect a change in the final build.

Named change resolution requires the read action for that change on the selected branch.

On a complete result, `designRelations` classifies each design commit relative
to the earliest build as `ancestor`, `descendant`, or `incomparable`.
Use the design SHA and its parent SHA as the inputs to a repository diff in
`inspect_project_version`. For a merge design, compare the design SHA with
each listed parent separately. An incomplete history gives no ancestry verdict.
