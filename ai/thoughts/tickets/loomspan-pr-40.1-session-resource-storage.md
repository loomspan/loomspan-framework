# PR 40.1 — Store and publish session-scoped binary resources

## Outcome

Let a producer stream a file to local disk and give another skill in the same session a stable reference to the completed content.

## Requirements

- Capture the entry namespace once at root admission. Under the configured root (default `${java.io.tmpdir}/loomspan-vfs`), atomically create and own only a fresh `<entry-namespace>/<session-uuid>/` directory. Keep it across namespace calls. Never adopt an existing directory. Enforce containment against filesystem links on creation and lookup. Keep the storage root injectable internally for 40.2.
- Accept natural relative paths with nonempty slash-separated components, including spaces and Unicode. Reject empty, absolute, leading/trailing/repeated separators, backslashes and dot segments before normalization. Only null requests a unique path and null filename. Atomically claim paths across pending writes and published resources. Fail named collisions with the path, without renaming or overwriting.
- Emit `ref://` plus components encoded as UTF-8 with uppercase percent escapes except ASCII letters, digits and `-._~`. Split on literal slashes and decode once. Reject malformed escapes, invalid UTF-8, decoded separators and dot segments. Use the same decoded identity everywhere. Only complete whitespace-free references qualify. Never interpolate prose.
- Stream caller-owned input and writer callbacks through one Framework-owned destination. Publish only after successful writing and close. Discard failed content and free its path after successful cleanup. Only registered, published content can resolve. Provide independent read-only streams without exposing physical paths.
- Record actual byte count and hexadecimal SHA-256 during writing. Validate explicit concrete MIME types with Spring Core, allowing parameters and rejecting invalid or wildcard values. Otherwise use the descriptive final filename with JDK URLConnection detection, then `application/octet-stream`. Ignore generated names. Keep storage disk-only.
- Keep the existing UUID session identity and shared parent directories. Only successful atomic directory creation establishes ownership. Use the session registry for lookup. An existing file alone never proves publication. Keep a single local filesystem path for all sizes, with no memory threshold, storage provider SPI or mandatory whole-file buffering.

## Acceptance criteria

- [ ] A named file round-trips spaces, Unicode, plus and literal percent signs without aliases from double decoding. Invalid paths, escapes, links outside the session and unregistered files cannot retrieve content.
- [ ] Concurrent writers have one winner. Failed writes leave no readable partial result. A cleaned-up path can be retried. An earlier published file survives a collision.
- [ ] Both creation forms support independent readers, exact metadata without rereads and unnamed resources. Closing the destination leaves a supplied source caller-owned.
- [ ] Sessions can use identical names independently. Cross-namespace children share the entry directory and directory collisions preserve existing content.
- [ ] `April Invoice.pdf`, `April%20Invoice.pdf` and `a+b.pdf` yield `ref://April%20Invoice.pdf`, `ref://April%2520Invoice.pdf` and `ref://a%2Bb.pdf` respectively. Java lookup and attachment resolution use the same rules. A concrete explicit MIME type overrides a conflicting extension. Invalid explicit values fail even with a recognized extension.
- [ ] Affected Loomspan documentation describes the supported behavior and examples in present tense without change history.

## Context

Disk streaming bounds heap use for concurrent documents of unknown size. One storage path keeps accounting and cleanup consistent. The entry namespace keeps cross-namespace work together. Atomic directory ownership lets independent engines share a root without locks, ownership markers or discovery.

Start here. Keep storage internal. 40.2 owns configuration and accounting, 40.3 owns lifecycle integration and 40.4 verifies the combined store. Public declarations start in 40.5.

This is ticket 1 of 9 for GitHub PR 40. Read [Session-scoped binary resources](../future/binary-resources.md) for the binding V1 contracts, rationale and verification examples. This ticket defines which part to deliver. Resolve routine details using Framework conventions. A missing detail or different existing behavior alone does not reopen a decision. Work in numeric order with one local commit per ticket. Do not push or sync between tickets.

## Execution profile

- **Recommended:** Full 5-Step Pipeline
- **Confidence:** high
- **Rationale:** Session isolation, serialized references and atomic publication span the VFS.
- **Reassessment triggers:** Reassess scope if checkout evidence conflicts with a settled contract or a prerequisite is missing. Obtain agreement before changing the contract.

## Pipeline notes

- Tests may be grouped at the named gates. Carry deferred callers, fixtures, tests and build repairs into the owning ticket through the implementation plan (ticket execution notes if no plan). Identify the exact outstanding obligation and ticket number so it survives a fresh session. Run `LoomspanPublicSurfaceArchitectureTest` after production type changes. Record blocked checks as unrun and repeat them when unblocked.
- Loomspan is in development with no deployments. Destructive changes within this scope are expected and authorized. Replace or remove obsolete APIs, schemas, configuration, code, fixtures and tests directly. No compatibility shims, aliases for retired names, legacy paths or deprecation periods.
- Update affected README sections, Loomspan authoring guides and examples as native feature documentation. Omit migration notes, before-and-after comparisons, implementation narratives and references to tickets or rollout stages.
- Intermediate local commits may leave partial integration or a broken build where the ticket boundary warrants it. Avoid temporary workarounds. Record each expected failure or unrun check, its reason and its owning follow-up ticket. 40.4 owns the storage gate. Treat unrelated regressions separately.
