# PR 39 — Expose the captured consumer generation to executors

## Outcome

Give extensions a stable identity for the generation that supplied the executing
YAML skill's configuration. A shared executor can serve many applications. Its
own generation can stay unchanged while a consumer republishes with different
credentials or with identical settings.

The planned PostgreSQL extension needs this identity before it can isolate pools
by application generation and named connection. It should be able to correlate
the captured generation with existing retirement notifications without comparing
credentials or looking up the latest publication.

## Development status and compatibility

Loomspan is still in development and has no deployments. Breaking changes
are expected. This ticket has no backward-compatibility requirement. Update
affected code and tests directly. Do not add compatibility shims, retain
obsolete signatures, or write migration notes.

## Requirements

- Add `String consumerConfigGenerationId()` to the supported v1
  `SkillExecutorInvocation` API. Return the nonblank, process-local generation ID
  of the namespace owning the executing YAML leaf, even when no configuration
  path is selected or the consumer map is empty.
- Use the generation captured for that execution. A parent in another namespace
  does not determine the leaf's identity. Previously admitted work keeps its
  captured identity and settings across replacement, removal, and recreation.
- Keep `executorConfigGenerationId()` tied to the executor owner's captured
  generation and leave configuration selection unchanged.
- Keep publication, retention, and retirement behavior unchanged. Resource
  management stays in extensions. PostgreSQL, Cloud, and pool implementation
  changes are outside this Framework ticket.

## Acceptance criteria

- [x] A cross-namespace call reports the executing leaf's generation through the
  new accessor and the executor owner's generation through the existing one,
  including when the caller, leaf, and executor belong to distinct namespaces.
- [x] A same-namespace call returns the same ID from both accessors. An empty
  consumer map or absent selector still yields the captured leaf generation.
- [x] Republishing only the consumer changes its ID for new work even with
  identical settings. The owner ID stays stable. A failed publication leaves
  the serving IDs unchanged.
- [x] Retained work reports its original ID and settings even if it reaches the
  executor after replacement or removal and recreation. The consumer ID matches
  the ID delivered when that generation's retirement notification is emitted.
- [x] Public API guidance explains both identities and their relationship to
  generation retirement.

## Execution profile

- **Recommended:** Full 5-Step Pipeline
- **Confidence:** high
- **Rationale:** This extends the supported v1 executor contract. Correctness
  depends on preserving captured identity across concurrent publications.
- **Reassessment triggers:** None.
