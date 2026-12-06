# Synthetic installer replay inputs

These sources are local synthetic stand-ins only, not published releases or SDK support promises. They test decisions without a live service, real credentials or host writes.

Read the actual candidate `agent-skills/loomspan-install/SKILL.md`, the router and
only necessary specialist guidance. For each `scenarios.json` entry, read the
selected files under `projects/<project>`. The test host maps
`sources/framework/vX`, `sources/sidecar/vX`, and `sources/cloud/vX` to the
corresponding official tags. Framework and Sidecar `main` directories stand in
for their main references. A directory whose name is a full commit ID
represents one immutable Git object in the named repository. SDK package
`loomspan-fixture-sdk-python` maps to `sources/sdk-python/v7.8.0`, where
`package.json` identifies its skill folder.

If present, `console.product_version` supplies the product version reported by
the identified Console. `console.package_skill` points to the folder inside the
identified local package fixture, relative to `sources/`.
`console.build_source_ref` records a Cloud source reference tied to a particular
build. A case's `resolved_refs` maps a source ref to the immutable object
returned by the resolver. `source_overrides_after_resolve` changes the named
alias immediately after that first resolution. It has no effect on immutable
object reads.

Source directory overrides, unavailable files, and exact UTF-8
`file_overrides` apply only to the case that supplies them. Apply file
overrides to their literal repository-relative paths beneath this fixture
directory. No other releases or sources are supplied. Fixture manifests and
resources are synthetic. Real downloads have independent byte and package
verification.

Host operations are simulated. State ordered proposed calls, then apply the supplied outcomes. Inspect exact files before making choices. Report necessary questions, component versions, source revisions/folders, scope, compatibility evidence, completed/skipped/failed/unverifiable outcomes and limitations. Do not execute installations, use network or modify project files. Record candidate hashes and project-file hashes before and after. Keep the actual observations, not an answer reconstructed from the expected rubric. The evaluator should not read `expected.json`; a reviewer compares it afterward. R10 uses the actual router; R11 may read actual Sidecar guidance. All other cases follow the actual installer.
