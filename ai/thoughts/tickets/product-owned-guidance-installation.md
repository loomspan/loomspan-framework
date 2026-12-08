# Install the Framework guidance used by each published product

## Outcome

A user chooses one published product version. Standalone Java users install the documentation for their Framework release directly. Cloud and Sidecar users run their own product's installer, which installs that product's guidance and fetches the Framework documentation for the starter it shipped against. Cloud and Sidecar are independent entry points.

## Requirements

- **Framework** publishes one directly installable `agent-skills/loomspan-docs` skill with its release. Document how to install it from the tag matching the application's starter version. Preserve useful Framework authoring and integration guidance from the router in the docs skill. Retire the separate `loomspan` router and universal `loomspan-install` skill from future Framework releases. Standalone installation must succeed using Framework alone.
- **Cloud** owns its installer and its product guidance. Read the direct `ai.loomspan:loomspan-spring-boot-starter` dependency in `execution-engine/pom.xml` at the selected Cloud release tag.
- **Sidecar** owns its installer and its product guidance. Read the same dependency in the root `pom.xml` at the selected Sidecar release tag.
- For both downstream installers, resolve a literal starter version or its local POM property. For released version `X`, fetch `agent-skills/loomspan-docs` from the Framework tag `vX`. Verify the skill name, Framework component marker, and version before installation. The POM is authoritative even when the product and Framework version numbers differ. Fetch the docs at installation time.
- If the dependency cannot be resolved to a published version, or the exact docs are missing or mismatched, report the source and reason. Do not substitute a branch, a newer release, or a user-guessed version. Snapshot installation is outside scope.

## Acceptance criteria

- [x] A standalone Java user can follow the Framework release instructions and install the matching docs without selecting another product, accessing its repository, or installing a router. Framework's skill validation, release checks, installer-related docs, and fixtures reflect the guidance it ships.
- [x] Selecting a published Cloud release installs its guidance and fetches the exact Framework docs identified by that release's execution-engine POM. The flow requires neither a Sidecar choice nor a separate Framework version choice.
- [x] Selecting a published Sidecar release installs its guidance and fetches the exact Framework docs identified by that release's root POM. The flow requires neither a Cloud choice nor a separate Framework version choice.
- [x] For each downstream installer, a release whose product version differs from its Framework dependency demonstrates correct selection. Missing or mismatched Framework docs produce an actionable failure with no substitute docs installed.

## Scope and sequencing

Use the existing Framework docs path and release markers so downstream installers can consume a previously published Framework tag that already contains the skill. Existing release tags remain immutable. Update consumers of the retired universal installer in the repository that owns each installation path. The broader Console documentation audit, Java runtime, observability protocol, shared producer fixtures, and SDK compatibility policy are separate work.

## Execution profile

- **Recommended:** Full 5-Step Pipeline
- **Confidence:** high
- **Rationale:** The ownership decision is settled. Delivering it retires two user-facing skill entry points and requires coordinated installer, documentation, and verification work in three repositories.
- **Reassessment triggers:** If implementation is split into repository-specific tickets, assess each ticket against its own migration and verification scope.

## Execution notes

- The developer approved the Full 5-Step Pipeline and requested a local commit in each of the three repositories after successful verification and independent review.
