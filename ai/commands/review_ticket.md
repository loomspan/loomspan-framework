---
description: Challenge new machinery in Loomspan's shared runtime with a V1 presumption in favor of simplicity
---

# Review a ticket or implementation plan for runtime architectural integrity

Run manually after drafting a ticket or implementation plan.

```text
Run ai/commands/review_ticket.md on <ticket path>
Run ai/commands/review_ticket.md on PR <first ID> through <last ID>.
Run ai/commands/review_ticket.md on the implementation plan for PR <ID>.
Run ai/commands/review_ticket.md on <plan path>
```

The review itself is read-only. Return the assessment in chat. Do not start
implementation, launch the pipeline, select a profile or issue a verdict.

## Compare reruns with the recorded agreement

Score the current proposal on its own merits. Then compare each assessment
with the owning ticket's `Accepted Architectural Complexity` section, even
in a fresh context. When an earlier review is available, also distinguish
what changed since that review from what still needs recording. Never infer
a previous score from a rerun request.

- In **Summary**, identify material changes in either direction. Show old
  and new cost ratings when known and explain which responsibility changed.
  If the ticket already reflects the new assessment, say so and skip the
  update question.
- If the proposed rating, responsibilities, boundaries or V1 limitations
  differ from the recorded agreement, state the specific proposed changes
  and ask whether to update the affected tickets. Include changes in
  ownership even when the rating stays the same. If a known rerun has no
  recorded agreement, offer to record the current one.
- Ask once for the series, naming only affected tickets. For a plan review,
  compare commitments at the same scope. Never replace a ticket-wide rating
  with a score for one plan decision. Omission percentages remain advisory.
  A percentage change alone requires no ticket update.

For example, “PR 40.14 fell from Moderate to Low because validation and
provider schemas now share one expansion. Should I update PR 40.14's
recorded cost and add that ownership boundary?”

## Record acceptance only on request

An explicit yes to the proposed update authorizes that separate editing
action. The developer can also request recording after discussion. Change
only the approved fields in the named tickets. If the developer declines
or does not answer, leave the tickets unchanged. A review, a profile
selection or a pipeline invocation alone never records acceptance.

Add or update one optional section in each selected ticket. Record only
what the developer accepted, including any qualifications. A high case for
omission does not tell you whether the developer chose omission or retention.
If that distinction matters and is unclear, ask before recording it.

```markdown
## Accepted Architectural Complexity

- **Shared runtime cost** — <agreed rating, if discussed>
- **Accepted** — <specific responsibilities, affected paths and owners>
- **Architectural boundaries** — <decisions that stay with existing owners and limits on new machinery>
- **V1 limitations** — <trigger and observable consequence, if accepted>
```

Keep it short. Omit empty fields. Preserve unrelated text and decisions.
For a series, put each commitment with its owning ticket and reference it
where needed. Never copy a blanket score or the whole review into each ticket.
If an accepted limitation changes a requirement, reconcile the affected
criteria only with explicit scope authorization. Flag unresolved conflicts.
Report the updated paths and decisions. No separate acceptance file is needed.

## Scope and evidence

1. Review the request against the current checkout. Accept a path, PR number,
   list or inclusive range. Default to tickets under `ai/thoughts/tickets/`.
   Only review plans when given a plan path or asked to do so. Resolve plan
   IDs under `ai/thoughts/plans/`, excluding testing companions.
2. Read [the V1 runtime principles and scoring guide](../v1-ticket-review-rules.md),
   repository guidance, the tickets and their linked design decisions.
   Identify the V1 outcome, callers and requirements that could add shared
   coordination. Treat open implementation choices as conditional risks.
3. Locate the existing owners in current source and tests. For example,
   check `ExecutionCoordinator` for dispatch, `ExecutionBindingScope` for
   context and `MissionLifecycle` for mission state. Cite paths and symbols.
   If the proposed change stays local, give the boundary evidence briefly.
   Use Unknown where evidence is missing.

## When reviewing a plan

Where the ticket has an agreement, compare against its specific commitments
using [Architectural drift](shared/automation-protocol.md#architectural-drift).
Highlight material differences in the existing summary and table. Manual
reviews remain advisory. The full pipeline uses a separate Step 4 handoff.

Read the plan and its linked or matching ticket. Use the ticket to establish
the outcome and the plan to identify concrete design choices. Distinguish
obligations imposed by the ticket from those introduced by the plan. Focus
on decisions that change ownership, coordination or execution paths. Score
each distinct decision once, even when it spans phases. Keep any later
implementation notes separate from the proposed design.

Use the same rules and two-section response below. In **Individual assessments**,
use one row per material design decision, identified by plan section or phase
and ticket ID. Keep contained work together. Do not append a ticket review.

## Start from the simplest engine

**For V1, favor simplicity over additional correctness in the shared runtime.**
The proposal must justify adding machinery. The reviewer does not owe an
equally correct alternative. Keep the core simpler when the evidence is tied.

1. Apply [Prevent parallel machinery](../v1-ticket-review-rules.md#prevent-parallel-machinery).
   Trace the existing owner and identify what the proposal makes a second
   path decide, mirror, restore or keep in sync. Use conditional language
   for choices the reviewed material leaves open.
2. Use V1-1 through V1-6 to measure the change against the current checkout.
   Follow one execution, a call that never uses the feature and one plausible
   future engine change. Name the extra places to update together. Show how
   a missed transition could affect a result or the ability to explain it
   from the trace. Give credit for obligations removed.
3. Rate the recurring cost before considering the benefit. Describe what
   can stay out of the engine, even if that means accepting a known limitation.
   A narrower V1 scope is a legitimate recommendation.
4. Apply the exception test in the rules. Credit only the benefit beyond
   what existing machinery provides. If evidence warrants the exception,
   explain why. Otherwise recommend simplicity. Flag any change to agreed
   behavior for discussion. Do not invent a new subsystem to avoid the choice.

## Reviewing a series

Read all requested tickets or plans before scoring. Assess each individually, then follow one
execution across the series. Look for responsibilities that accumulate or
split across tickets. Treat tickets under review as proposals, even when later
tickets depend on them. Count a shared obligation once and identify the
tickets that contribute to it.

## Initial response

Complete the full analysis. Return only these two sections in chat.

1. **Summary** — Summarize the main proposed change to the engine. Highlight
   the cumulative effect and the most important trade-off worth discussing.
2. **Individual assessments** — Give one table row per reviewed ticket or
   plan decision with its ID, shared runtime cost, strongest
   percentage supporting omission and the specific reason. Never average
   percentages. Use Unknown when evidence is missing. Keep each reason brief
   and include any applicable V1 limitation in the row.

When an update question is warranted, end **Summary** with it. Stop after
the table. Leave detailed findings for discussion.

## Detailed findings only on request

Use this format only when the developer asks for more detail. Cover just
the tickets or findings they ask about.
Lead with what the engine would inherit. Order findings by recurring cost.
Group symptoms of one dependency. Use this compact format, omitting empty
sections. A contained change needs only a brief explanation with evidence.

```markdown
## <ticket> — Runtime architectural integrity
**Scope and evidence** — <current tickets, relevant runtime owners, limitations>
**Largest shared runtime cost** — <rating and recurring obligation>

### <proposed machinery> · <cost rating> · <rule IDs>
- **Existing owner → proposed change** — <paths, added or removed obligations and source references>
- **Risk created by the addition** — <concrete regression, debugging or future-change scenario and scope>
- **Simplest V1 scope** — <what stays out of the core>
- **Case for an exception** — <specific evidence that earns the cost, or what is missing>
- **Recommendation** — <percentage supporting omission, judgment and any product decision>
- **V1 limitation** — <when it applies and what callers would observe or cannot rely on>

**Unknowns** — <missing evidence and what would settle it>
```

Include **V1 limitation** whenever the recommendation accepts a limitation,
narrows support or leaves a problem unsolved, even in a short review. Keep
it factual and separate from unknowns. It carries no action item or promise
of a fix. Omit the line when no limitation applies.

Percentages express the strength of the case for leaving machinery out.
Use Unknown for missing evidence. No score selects a profile, changes a
ticket or blocks implementation.

