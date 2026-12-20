# V1 architectural integrity of the Loomspan runtime

**For V1, keeping the shared execution engine simple takes priority over
maximizing correctness.** Prefer an understandable runtime with a
known limitation to one that handles more cases through parallel machinery.

The [ticket review](../commands/review_ticket.md) starts with a presumption
against adding machinery to the core. The proposal carries the burden of
proof. Accepting a known limitation, narrowing supported behavior or leaving
a problem unsolved are legitimate recommendations. The reviewer need not
find an equally correct replacement. When evidence is mixed or the two options
are evenly matched, choose simplicity.

**What would the next maintainer have to coordinate, remember or debug
because we added this?** Establish that cost before considering any benefit.

Complexity contained within a feature is acceptable. One extra transition
on a shared path can matter more than a large local implementation. Ignore
line counts, test volume and general preferences about design.

## Prevent parallel machinery

Before scoring, check for a second mechanism in each of these areas.

- Lifecycle
- State hierarchy
- Cancellation mechanism
- Execution context
- Configuration resolution path
- Validation mechanism
- Failure propagation path
- Result publication mechanism

For each overlap, trace the existing decision from its owner to its callers.
Which paths would coexist after the change? Which would be retired? Check
whether the feature simply acts on the owner's decision or must independently
reproduce it. For example, closing streams when a mission ends is a consequence
of cancellation. Mirroring the mission ancestry to decide whether a write may
publish creates a second set of transitions to keep consistent.

Test the same failure with the current mechanism, a narrow extension of its
owner and the proposed addition. Include the cost of widening the existing
owner. A separate local mechanism can be preferable when reuse would spread
feature-specific policy through the engine. If no owner exists, identify the
genuinely new responsibility. Report only relevant overlaps.

## Measure the cost first

For each material guarantee, compare what a maintainer must do today with
what they would do under the proposal. Use the same execution and future
change for each option. Count obligations when the evidence permits. Name
them when exact counts are unknown.

- **Change cost.** Which additional paths must a developer update together
  for one policy change? Which previous obligations disappear?
- **Coordination cost.** Which state, transitions and ordering rules must
  agree across owners? When does each apply, including on unrelated calls?
- **Debugging cost.** Which additional causes, timelines or records must
  someone reconcile to explain one observed outcome? What remains ambiguous?

Rate the largest demonstrated recurring burden and show the evidence behind
it. These are comparisons against the checkout. Implementation effort and
the importance of the guarantee do not change the cost rating.

| Shared runtime cost | What changes for maintainers |
| --- | --- |
| Reduced | An existing coordination obligation disappears without an equivalent replacement. |
| Contained | Shared decisions, ordering and diagnostic responsibilities stay the same. |
| Low | A localized integration follows an existing decision. Future policy changes still have one owner. |
| Moderate | Another path must participate in a shared change or failure investigation, with one clear authority. |
| High | Independent state or decisions must stay aligned across paths, or explaining an outcome requires reconstructing competing timelines. |

Show savings separately when costs move between areas. Use **Unknown** for
unresolved design choices. Never infer High from a count alone or average
the ratings. A high cost can be justified. A low cost can buy nothing.

## The proposal must earn an exception

Start with the existing engine. Identify what can stay unchanged if the
feature owns its work locally, reuses an existing decision, supports fewer
cases or accepts a bounded imperfection. Consider removing an obligation
before proposing new infrastructure. If the change stays local, show the
boundary and stop.

For each addition to the core, make the strongest evidence-based case for
leaving it out. Trace one way the addition itself could create a regression,
conflicting decisions, an ambiguous trace or a fragile future change. Name
the affected execution and relevant source. Distinguish a plausible risk
from an observed failure. Do not invent a defect to support the preference.

Only then ask **Is the specific failure we prevent worth the lasting
complexity we add to Loomspan's shared execution model?**

Extra machinery must meet both conditions to earn a recommendation.

1. A concrete, material V1 need warrants the added shared burden. A real
   improvement in an edge case or a line in a ticket alone is insufficient.
2. Existing ownership, a narrow extension, local handling and a smaller
   supported scope each fall short in a way that matters for that need.

The more unrelated executions and future changes must participate, the
stronger the evidence required. If the case falls short, recommend keeping
the core simple.

Whenever a recommendation leaves a limitation in place, include a brief
**V1 limitation** disclosure. State when it applies and what callers will
observe or cannot rely on. This disclosure is informational only. It creates
no defect, backlog item, follow-up obligation or expectation of a future fix.

The review is advisory. Label changes to agreed behavior **product decision**.
Keep repository policy and access boundaries intact. Prefer declining an
unsupported operation to silently violating a required boundary. Never
silently implement a weaker contract.

## Six questions to test against the checkout

### V1-1. Does equivalent work still follow one coherent execution model?

Follow the affected entry points through dispatch, validation, execution and
result handling. Compare only routes that share the guarantee, such as root
and child calls or standard and step-loop execution. Different engines can
legitimately implement different behavior. Flag an added bypass, fallback or
copy of a shared rule that future changes must update separately.

### V1-2. Who makes each authoritative decision?

Identify who decides identity, configuration, permissions, cancellation,
publication or failure precedence as applicable. Distinguish the decision
from its consequences. Tracking open streams is a local job. Maintaining a
second view of whether a mission and its ancestors are active creates a
coordination obligation. Show whether the views can differ, for how long and
whether that difference is intentional or still unknown.

### V1-3. What has to happen in the right order?

Walk one relevant interruption, retry, nested call or failure. Identify
additional writes, locks, callbacks, registrations or cleanup steps that
must agree across owners. Name the consequence of skipping or reordering
one. Check whether the existing transition already supplies the guarantee.
Respect deliberate differences, such as allowing bookkeeping during
cancellation while prohibiting new work.

### V1-4. What changes for an execution that never uses the feature?

Follow a real unaffected call. Check for new ambient context, work at every
binding, extra branches, teardown and failure modes. State what still runs
when the feature is unused and why. A shared call site alone proves little.
Explain what the engine must now know about the feature, including any
obligation to restore state after nested execution.

### V1-5. Can a maintainer explain the outcome from the existing trace?

Pick a concrete outcome and follow the decision through the recorded cause,
execution identity and final result. Can someone distinguish two plausible
causes from the available evidence? Check primary versus secondary failures,
ordering and attribution where relevant. Cite the recording path or an actual
trace. Distinguish an observed ambiguity from a question requiring a runtime
example. A generic local exception alone does not prove the trace is unclear.
Avoid adding a parallel diagnostic system to explain a parallel execution path.

### V1-6. What does the next unrelated change have to know?

Choose one plausible change to an existing responsibility, such as adding a
cancellation cause or changing how child results are validated. Name the
places a maintainer would have to understand or update before and after.
Check whether the proposal removes an old path, adds another copy of an
existing exception, or requires future features to repeat the pattern.
Attribute inherited debt separately. A change that removes coordination
deserves credit even if it adds substantial local code.

## Score the case against adding machinery

Estimate how strongly the evidence supports leaving the proposed machinery
out of the shared runtime. Percentages are judgment anchors. They express
neither incident frequency nor the severity of a defect. Keep the separate
cost rating even when a high-cost exception is justified.

| Estimate | Evidence |
| --- | --- |
| 0% | No additional shared burden, or the change removes an existing coordination obligation without replacing it. |
| 25% | Concrete V1 evidence earns an exception despite the demonstrated shared cost. |
| 50% | The case is genuinely close. Recommend the simpler engine. |
| 75% | Recurring shared obligations outweigh the incremental V1 benefit, even if the extra guarantee works exactly as intended. |
| 100% | Demonstrated duplication with no distinct V1 responsibility. Cite the existing owner and equivalent behavior. |

Use **Unknown** when the evidence cannot support a score. State the missing
fact. An open design choice is no evidence of duplication. When a concrete
addition is proposed but its justification is unknown, the default remains
simplicity. Group related symptoms once. Never average the estimates or
turn them into a pipeline gate.

## Calibration example

Suppose two concurrent failures are both recorded with their causes and
identities. Guaranteeing a stable display order would require every completion
path to wait on a common decision. One stalled participant could then delay
unrelated reporting. Prefer variable display order for V1 (**75%**). The
ordering promise is achievable. The shared dependency is the reason to
leave it out. If presentation can order the records locally, the shared
cost is contained (**0%**).
