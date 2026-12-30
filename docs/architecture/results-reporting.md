# Assignment results and reporting privacy

A teacher assigned an exam to 100 learners. Sixty completed it, including one who
scored 40% and then 80% on an ordinary retake. Twenty others had a technical
cancellation with no result. If 45 of the 60 passed and all results are released,
**60% completed, 45% of those assigned passed and 75% of those who completed passed**.
The learner with two attempts occupies one place in each applicable count.

If only 40 results have been released and 30 of those passed, the teacher can see
**75% among released results, covering 40 of 60 completions** when disclosure permits.
The same percentage now answers a different question. The other 20 grades are private.

This is the v1 decision contract for [#679](https://github.com/Gegcuk/QuizMaker/issues/679).
It supplies [executable examples](#executable-examples) for the reporting work under
[#594](https://github.com/Gegcuk/QuizMaker/issues/594). The operations below are future
contracts. Existing HTTP responses, permissions, data and client behavior stay unchanged.

## Which facts count

The current [quiz summary](../../src/main/java/uk/gegc/quizmaker/features/quiz/api/QuizController.java)
at `GET /api/v1/quizzes/{quizId}/results` returns
[QuizResultSummaryDto](../../src/main/java/uk/gegc/quizmaker/features/result/api/dto/QuizResultSummaryDto.java).
Its [snapshot](../../src/main/java/uk/gegc/quizmaker/features/result/application/impl/QuizAnalyticsServiceImpl.java)
counts completed attempts per quiz, reports raw point statistics and calculates
`passRate` using at least 50% correct against the current question count. With one
unchanged ten-question quiz, ordinary attempts of four and eight correct give
`attemptsCount = 2` and `passRate = 50%`. That snapshot cannot supply an assignment
roster, official release or one selected result per learner. Keep the
[existing response test](../../src/test/java/uk/gegc/quizmaker/controller/QuizControllerIntegrationTest.java)
and [snapshot tests](../../src/test/java/uk/gegc/quizmaker/features/result/application/impl/QuizAnalyticsServiceImplTest.java)
as compatibility controls. Never reconstruct assignment history from a quiz ID.

| Source of authority | How Reporting uses it | What to do when evidence is missing |
| --- | --- | --- |
| [Assignment publication](../../src/main/java/uk/gegc/quizmaker/features/assignment/domain/model/AssignmentPublication.java) and the assignment history for the period | Count distinct assigned participants in the exact saved version, including people without attempts. Use their authorized historical designations. | Withhold the affected metric. Today's roster cannot fill a gap. |
| [Activity classification](../../src/main/java/uk/gegc/quizmaker/features/attempt/domain/model/activity/ActivityContract.java) and [automatic result](../../src/main/java/uk/gegc/quizmaker/features/result/domain/model/AutomaticResult.java) | Use the selected graded version's authoritative pass decision and normalized score in basis points (0–10,000). A genuine graded zero counts. | Exclude ungraded and incompatible legacy facts from assessment. Missing, unknown or conflicting facts cannot mean zero or failure. |
| [Result selection](policy-driven-quiz-execution.md#internal-result-selection-550) and [official release](../../src/main/java/uk/gegc/quizmaker/features/result/application/CapturedResultRelease.java) | Bind the selected ID and version to the exact comparison scope. Verify release and field visibility for this reader separately. | Withhold unreleased, superseded, unresolved or unverifiable contributions. Reconcile drift before presenting a current total. |
| [Execution audit](../../src/main/java/uk/gegc/quizmaker/features/attempt/audit/application/ExecutionAuditService.java) | Require local evidence before returning someone else's personal result or disclosing an export. | Deny the sensitive operation if evidence cannot commit. A later external audit delivery failure leaves the committed fact intact. |

### Selection and correction

[ResultSelectionService](../../src/main/java/uk/gegc/quizmaker/features/result/application/ResultSelectionService.java)
distinguishes latest, best and selected. Use **selected**. Its `projectEarlyScore`
[implementation](../../src/main/java/uk/gegc/quizmaker/features/result/application/impl/ResultSelectionServiceImpl.java)
can record a participant disclosure before official release. Even a
`RELEASED` selection entry alone cannot open the teacher report or export.

1. Match the participant, source revision, assignment publication and version,
   captured policy and form membership. Separate different publications of one quiz.
   The existing selector requires the same immutable item occurrences regardless of order.
2. Use the best eligible result by default. A permitted risk retake with informed
   pre-start consent and a finite deadline binds the next valid result even when
   lower. A verified technical or organizer cancellation without a reliable new
   result, or later confirmed technical invalidation of a released risk result,
   restores only the captured predecessor's current eligible
   version. If it is unavailable, keep selection unresolved. Never search for a
   convenient older maximum. Normal expiry with a valid grade honors the commitment.
3. Keep correction history. Replace the previous contribution once, including when
   a different attempt becomes selected. Check the new version's release again.
   A late event cannot bring back a superseded value. Expose history only through
   an independently authorized history view.
4. For cohort comparisons across different forms, [#673](https://github.com/Gegcuk/QuizMaker/issues/673)
   requires matching versioned strategy, configuration, quotas, immutable revision,
   scoring contract and explicit equivalence group. Keep actual compositions visible
   where permitted. Missing or different evidence means separate groups. Composition
   equivalence neither changes selection keys nor proves statistical equivalence.

## Disclosure by audience

Resolve the actor, installation, resource, current assignment authority and applicable
organization membership on the server. Check scope **before** filtering and paging.
Check it again on continuation, cache hits, retries and downloads. An assignment,
quiz ownership, a role name, a client-supplied subject or previous membership alone
cannot establish reporting rights.

| Reader or action | Permitted output | Required control |
| --- | --- | --- |
| Participant | Own permitted status and released result fields only | Current self access. No cohort minimum or mandatory per-view audit for this read. |
| Teacher, one learner | Authorized designation, status and released result summary | Dedicated current reporting permission in the exact scope and individual disclosure authority. Audit `PERSONAL_RESULT_READ`. |
| Cohort viewer | Permitted released assignment-version, form-composition or topic aggregates | Current report authority and cell protection below. A safe aggregate alone needs no per-view audit. |
| Exporter | The same protected aggregate cells, filters and source time as the report | Also require separate export authority, applicable ownership or organization grant and `REPORT_EXPORT` evidence. |
| Completion-only teacher view | Designation, status, answered and total counts, original UTC completion time only when completed | Apply individual authority and [#684](https://github.com/Gegcuk/QuizMaker/issues/684). Keep `activityKind = UNGRADED` separate. |

Exclude raw answers, item-level participation, keys, private feedback, traces and
internal reasons from all these surfaces, including nested fields and errors.
Separate grading or review privileges cannot widen a reporting response.
Apply the same checks to web and native clients.
Reports require online authorization. Reconnect by rechecking current scope and
release. A stored page or cursor grants no continued access.

### Rates and small groups

Use the following sets within one authorized, comparable reporting scope.

| Measure | Numerator | Denominator |
| --- | --- | --- |
| Completion | Distinct completed participants | Historical assigned participants |
| Success among assigned | Distinct participants with a selected passing result | Historical assigned participants |
| Success among completed | Same passing participants | Distinct completed participants |
| Interim success | Passing participants in the eligible released subset | Participants in that subset |

Count a technical cancellation without a valid result separately. Keep the learner
in the assigned base and outside completed and failed counts. A cancelled retake
with a retained eligible result follows that result. Never infer a hidden grade from
completion. While grades are withheld, label interim success and coverage explicitly
or withhold them. Missing evidence makes a rate unavailable. A known empty
denominator has no numerical rate. Zero successes in a known nonempty population
give a measured 0%. Apply cell protection before disclosing any of these facts.

Apply the minimum of **five distinct eligible participants per released cell**
after every permitted filter. Count people across pages, without counting retakes
twice. Return `INSUFFICIENT_COHORT_SIZE` in place of a protected value. Suppress
counts, derived percentages, coverage, totals and complementary cells that would
reveal it by subtraction or combined queries. Check across filters, pages, previous
disclosures and exports. If safety cannot be established, withhold the affected
breakdown. Keep independently safe cells available. A five-person group grants
no individual access. The threshold alone never authorizes publication.

## Future HTTP contract

These candidate operation and schema names map the responsibilities of
[#607](https://github.com/Gegcuk/QuizMaker/issues/607),
[#644](https://github.com/Gegcuk/QuizMaker/issues/644) and
[#71](https://github.com/Gegcuk/QuizMaker/issues/71). Use one logical `reporting`
OpenAPI group, with full and grouped schema tests and `/api/v1/api-summary`
discovery when implemented. Keep the existing `quizzes` group and payloads intact.

| Operation | Named representation | Boundary |
| --- | --- | --- |
| `getMyResults` | `ParticipantReportPage` | Authenticated self only, no selectable participant |
| `getAssignmentResults` | `TeacherResultPage` | Individual summaries scoped to one assignment version |
| `getAssignmentAggregates` | `CohortReportPage` of `ReportCell` | Explicit measure, population, numerator and denominator where disclosable, percentage from 0 to 100 or suppression marker |
| `getMyActivityHistory`, `getAssignmentProgress`, `getActivityAggregates` | `ActivityHistoryPage`, `TeacherProgressPage`, `ActivityAggregatePage` | Separate completion history, individual progress and protected aggregates, with no score fields |
| `exportAssignmentAggregates` | `AggregateCsvRequest`, `AggregateCsvStatus`, `AggregateCsvDownload` | Foreground aggregate CSV with immutable filters, provenance, outcome and protected download metadata where applicable |

Reads are repeatable without changing results. Allow only scoped assignment
versions, reporting periods and the permitted form and topic dimensions. Reject
unknown filters and unsupported sorts. Bind an opaque continuation to the reader,
authorized scope, period, sort, filters and projection version. Use stable ordering
with a unique tie-breaker. Bound page size and query work. Never mix versions
across pages. Revalidate on change and restart an obsolete page sequence. Include
UTC `asOf` and a stale indicator. Omit withheld fields entirely and distinguish
suppression from measured zero.

Expected RFC 7807 `ProblemDetail` cases include invalid filters, bounds or cursors
(400), missing authentication (401), denied operations (403), concealed or absent
resources (the same 404), throttling (429) and unavailable authority, mandatory
audit or consistent data (503). Export also distinguishes conflicting reuse (409)
and an over-limit request requiring narrower filters (422). A suppressed cell is
an authorized report outcome. Never return hidden counts, resource existence,
private identifiers or cause details in errors.

## Decision sources and delivery boundaries

The repository owner's decisions below govern reporting v1. Later refinements
apply within their scope. The examples use synthetic data and the existing quiz
summary keeps its original semantics.

| Decision and approval | Why it matters | Delivery owner and proof |
| --- | --- | --- |
| [A32](decision-register.md#a32), [D35](decision-register.md#d35), 20 August 2026, [Q24/Q25](decision-register.md#quiz-certificate-batch-approved) and [Q34](decision-register.md#preparation-batch-approved), 22 October | Small groups can identify a learner. Viewing a summary and taking a file off the platform have different risks. | #607 and #644 check current grants and suppression. #71 checks export authority and [#698](https://github.com/Gegcuk/QuizMaker/issues/698) evidence. REPORTS-03–05, CSV-03. |
| [D36](decision-register.md#d36), 20 August, [R12](decision-register.md#r12), 21 August 2026 | A cached value can outlive its release. Derive bounded views without recalculating answers on every read. | [#606](https://github.com/Gegcuk/QuizMaker/issues/606) projects and reconciles. #607 checks freshness and visibility. REPORTS-06. |
| [Q23](decision-register.md#best-result-and-risk-retake), [Q28/Q33](decision-register.md#quiz-certificate-followup-approved), [Q45–Q47](decision-register.md#preparation-batch-approved), [Q56](decision-register.md#late-technical-risk-invalidation), 22 October 2026 | Retakes, cancellations, transfers and partial release can distort both the numerator and the population. | #606 consumes the authoritative selection from [#550](https://github.com/Gegcuk/QuizMaker/issues/550). #607 labels populations. REPORTS-01–03, REPORTS-06. |
| [Q48](decision-register.md#preparation-batch-approved) and [Q68](decision-register.md#aggregate-csv-first-stage-limits), 22 October 2026 | A row limit alone cannot bound encoded output. A truncated file can misrepresent results. | #71 enforces both limits with #607 disclosure rules. CSV-01–04. |
| [D23/D24/R14](https://github.com/Gegcuk/QuizMaker/issues/684), refined 16 December 2026 | Completion can be recorded without keeping any answer content. | #644 uses [#1072](https://github.com/Gegcuk/QuizMaker/issues/1072) roster and [#567](https://github.com/Gegcuk/QuizMaker/issues/567) progress. [#568](https://github.com/Gegcuk/QuizMaker/issues/568) verifies assessment exclusion. REPORTS-05. |

### Projection and recovery

The direct consumers of #679 are #606, #607 and #644. For #606, combine
[#566 classification](https://github.com/Gegcuk/QuizMaker/issues/566),
[#603 grading](https://github.com/Gegcuk/QuizMaker/issues/603) and #550 selection.
For #607, read the #606 projection under [#537 self access](https://github.com/Gegcuk/QuizMaker/issues/537),
[#555 disclosure](https://github.com/Gegcuk/QuizMaker/issues/555) and
[#556 release](https://github.com/Gegcuk/QuizMaker/issues/556) where applicable.
Both #644 and #71 depend on #607. Reporting owns only derived rows, applied-version
evidence, indexes, checkpoints and protected export state. Use additive storage.
Retain the legacy source discriminator. Never populate missing history from defaults.

For each affected scope, reconcile the current authoritative selection and release
against the applied version. Commit the contribution change and its marker together.
An identical retry after lost acknowledgement converges. Conflicting event reuse,
missing dependencies, unsupported versions and uncertain outcomes require reconciliation
before disclosure. Failure between writes must roll back both. A dry run reports
bounded drift counts without changing data. Rebuild or forward-fix derived state
without dropping original history. Apply [source retention and erasure](retention-and-erasure.md#history-and-assessment)
to derivatives and restored reads. A cache cannot extend access or retain erased data.

### Freshness and export

Invalidate affected cache entries immediately after the authoritative commit,
including finalization, release, correction, invalidation and revocation. Separate readers,
permissions, scopes, filters, pages and source versions. Bypass an unverifiable cache
and withhold data if a safe read is impossible. D36 defines two separate measures.

- **Projection age at read time** is `readAt - asOf`. Compare the server's UTC
  read time with the current projection's UTC snapshot time. Set `stale` when
  the age exceeds 60 seconds. Serving a cached page does not reset `asOf`.
- **Projection lag per change** is `visibleAt - committedAt`, from the authoritative
  commit until the change becomes visible in the projection. The targets are 95%
  within 60 seconds and 99% within five minutes. While a change is pending, measure
  elapsed time since its commit. Lag over five minutes triggers an alert to the
  reporting operator and reconciliation. Age alone never triggers this alert.

A stale marker never permits disclosure after access or release changes.

Bind an idempotent export request to the actor, exact scope, filters and source
snapshot. Recheck authority and release before delivery, including any retry or
download. Require local audit before disclosure. Stage bounded output privately.
Reject over 10,000 rows **or** 10,485,760 final encoded bytes with guidance to
narrow the request. On cancellation, serialization failure, expiry or revoked access,
release query resources and discard incomplete output. No partial file, individual
rows, raw answers or background large exports. An identical retry cannot produce a
second effect or revive access. A different request under the same identity conflicts.

### Evidence before activation

Verify projection lag, replay, drift and recovery in #606. In #607 and #644,
verify grouped HTTP contracts, non-enumeration, real grant changes, stable pages
and bounded SQL across multiple parents. In #71, measure query plans, memory,
cancellation and concurrency on real bounded exports. Record operation,
contract version, outcome, latency and lag using bounded labels. Keep identities,
filters, payloads and artifact locations out of diagnostics. The reporting runbook
must cover isolating affected scopes, checking release and version drift, rebuilding
and verifying a fresh authorized read before reopening access.

[Remaining preparation](open-questions.md#oq-r12) includes permission bindings,
wire names and empty-rate representation, page and query limits, query latency SLO,
reconciliation cadence, reporting storage lifetimes, file expiry and CSV encoding
and header conventions. No new limits, retention policy or production performance
claims follow from these examples. Ordinary non-Live ranking stays deferred.

## Executable examples

Run `python3 -B -m doctest docs/architecture/results-reporting.md` from the checkout
root. The examples exercise decisions offline. They take trusted inputs from the
named owners. HTTP enforcement, durable transactions and resource measurements
belong to the delivery issues above.

### REPORTS-01 and REPORTS-02 — one contribution and the correct population

The range of synthetic roster positions is fixed at publication. The first learner
has two attempts. Use the selected result and count that learner once. The sets
below represent independently disclosable facts. The interim calculation receives
no withheld grades. In this fixture `coverage_allowed` confirms permission to
show coverage. Given the known total of 60 completions, apply the same two-part
check as REPORTS-04 to the released group and its complement. Showing 56 of 60
would reveal that four results are withheld.

Here `None` means no available result and `empty_rate` identifies a known empty
denominator in the calculation only. These are local test conventions. Even a
known empty group gets the A32 marker when releasing its size or rate would
expose a protected cell. The marker replaces the rate and its coverage together.

```pycon
>>> from fractions import Fraction
>>> empty_rate = object()
>>> def percent(part, population):
...     if part is None or population is None:
...         return None
...     assert part <= population
...     return Fraction(100 * len(part), len(population)) if population else empty_rate
>>> roster = frozenset(range(100))
>>> completed, cancelled = set(range(60)), set(range(60, 80))
>>> attempts = [0, 0, *range(1, 60)]
>>> len(attempts), len(set(attempts)), set(attempts) == completed
(61, 60, True)
>>> passed = set(range(45))
>>> assert completed.isdisjoint(cancelled) and cancelled <= roster
>>> print(percent(completed, roster), percent(passed, roster), percent(passed, completed), len(cancelled))
60 45 75 20
>>> assert percent(None, completed) is None
>>> assert percent(set(), set()) is empty_rate
>>> assert percent(set(), completed) == 0
>>> hidden = "INSUFFICIENT_COHORT_SIZE"
>>> def cell(distinct_count, *, reveals_other):
...     if distinct_count is None:
...         return None
...     return distinct_count if distinct_count >= 5 and reveals_other is False else hidden
>>> def breakdown(total, group):
...     assert 0 <= group <= total
...     other = total - group
...     return cell(group, reveals_other=other < 5), cell(other, reveals_other=group < 5)
>>> def interim(released, successes, finished, coverage_allowed):
...     if coverage_allowed is not True or released is None or finished is None:
...         return None
...     assert released <= finished
...     count, _ = breakdown(len(finished), len(released))
...     if count == hidden:
...         return hidden
...     if successes is None:
...         return None
...     return "among released", percent(successes, released), (count, len(finished))
>>> released = set(range(30)) | set(range(45, 55))
>>> visible_passes = set(range(30))
>>> interim(released, visible_passes, completed, True)
('among released', Fraction(75, 1), (40, 60))
>>> assert interim(released, visible_passes, completed, False) is None
>>> assert interim(released, None, completed, True) is None
>>> assert interim(set(), set(), completed, True) == hidden
>>> interim({0, 1, 45, 46}, {0, 1}, completed, True)
'INSUFFICIENT_COHORT_SIZE'
>>> interim(set(range(56)), set(range(45)), completed, True)
'INSUFFICIENT_COHORT_SIZE'
>>> interim(set(range(45, 50)), set(), completed, True)
('among released', Fraction(0, 1), (5, 60))

```

### REPORTS-03 and REPORTS-04 — transfer and complementary disclosure

A transfer changes current membership. Neither former staff who lost the grant
nor new staff with rights only in the destination may read the original report.
An authorized colleague still sees the historical denominator.

```pycon
>>> current_class = roster - {0}
>>> def assigned_count(saved, report_scope, grants):
...     return len(saved) if report_scope in grants else None
>>> school_a = ("installation", "school-a", "exam", 1)
>>> school_b = ("installation", "school-b", "exam", 1)
>>> len(current_class), [assigned_count(roster, school_a, grants)
...                      for grants in (set(), {school_b}, {school_a})]
(99, [None, None, 100])

```

For this two-part breakdown an authorized total of nine is already known.
Releasing the count of five would reveal four. An independent five-person
cell is safe only when the surrounding disclosures permit it.

```pycon
>>> [cell(len(set(group)), reveals_other=False) for group in ([0, 1, 2, 3, 3], range(5))]
['INSUFFICIENT_COHORT_SIZE', 5]
>>> assert cell(None, reveals_other=False) is None
>>> assert cell(5, reveals_other=None) == hidden
>>> breakdown(9, 4)
('INSUFFICIENT_COHORT_SIZE', 'INSUFFICIENT_COHORT_SIZE')
>>> breakdown(10, 5)
(5, 5)

```

This fixture covers one known total. #607 and #71 must also test overlapping
filters, derived rates and repeated queries against the same disclosure history.

### REPORTS-05 — released fields only

These inputs represent one current selection and separately verified visibility.
The learner can read their own permitted result without the teacher's grant.
A teacher needs both the applicable authority and committed local audit. Even a
privileged reader receives only the allow-listed scalar fields. A participant-only
early score and an unreleased correction are both withheld from this teacher.

```pycon
>>> def personal_row(reader, fact, *, allowed, official, audited=False):
...     if not allowed or not official or fact["kind"] != "GRADED":
...         return None
...     if reader == "self":
...         return {"status": "released", "basisPoints": fact["basisPoints"]}
...     if reader == "teacher" and audited:
...         return {"designation": fact["designation"], "status": "released",
...                 "basisPoints": fact["basisPoints"]}
>>> grade = dict(kind="GRADED", designation="A", basisPoints=8000, internal={"excluded": True})
>>> personal_row("teacher", grade, allowed=True, official=True, audited=True)
{'designation': 'A', 'status': 'released', 'basisPoints': 8000}
>>> personal_row("self", dict(grade, basisPoints=0), allowed=True, official=True)
{'status': 'released', 'basisPoints': 0}
>>> for allowed, official, audited in [(False, True, True), (True, False, True), (True, True, False)]:
...     assert personal_row("teacher", grade, allowed=allowed, official=official, audited=audited) is None
>>> for kind in ["UNGRADED", "LEGACY", "UNKNOWN"]:
...     assert personal_row("self", {"kind": kind}, allowed=True, official=True) is None

```

The completion-only fixture has seven required and three optional items. Use the
verified activity outcome and count distinct committed participation records
against the saved form. Only a confirmed absence of a start for an assigned learner
supports `NOT_STARTED`. Withhold progress for unavailable or conflicting history.
Preserve abandonment and expiry as distinct incomplete outcomes. Only a committed
final submission supplies `COMPLETED` and its original UTC time.

```pycon
>>> required, form = set(range(1, 8)), set(range(1, 11))
>>> incomplete = {"NOT_STARTED", "IN_PROGRESS", "ABANDONED", "EXPIRED"}
>>> def progress(status, items, submitted_at=None):
...     if items is None or status not in incomplete | {"COMPLETED"}:
...         return None
...     answered = set(items)
...     if not answered <= form or (status == "NOT_STARTED" and answered):
...         return None
...     if status == "COMPLETED":
...         if not submitted_at or not required <= answered:
...             return None
...     elif submitted_at is not None:
...         return None
...     return status, len(answered), len(form), submitted_at
>>> seven = [1, 2, 3, 4, 5, 6, 7, 7]
>>> submitted = "2026-10-22T12:00:00Z"
>>> progress("NOT_STARTED", []), progress("IN_PROGRESS", [])
(('NOT_STARTED', 0, 10, None), ('IN_PROGRESS', 0, 10, None))
>>> [progress(status, seven) for status in ("IN_PROGRESS", "ABANDONED", "EXPIRED")]
[('IN_PROGRESS', 7, 10, None), ('ABANDONED', 7, 10, None), ('EXPIRED', 7, 10, None)]
>>> progress("IN_PROGRESS", form), progress("COMPLETED", seven, submitted)
(('IN_PROGRESS', 10, 10, None), ('COMPLETED', 7, 10, '2026-10-22T12:00:00Z'))
>>> assert progress(None, []) is None and progress("UNKNOWN", []) is None
>>> assert progress("IN_PROGRESS", None) is None and progress("NOT_STARTED", seven) is None
>>> assert progress("IN_PROGRESS", [11]) is None and progress("EXPIRED", seven, submitted) is None
>>> assert progress("COMPLETED", seven) is None and progress("COMPLETED", range(2, 9), submitted) is None

```

### REPORTS-06 — replay, pages and freshness

First check selection inputs against the [real release and selection tests](../../src/test/java/uk/gegc/quizmaker/features/attempt/submission/ImmediateResultReleaseMySqlIntegrationTest.java).
The fixture supplies the exact selected reference from the selection owner. The
predecessor was corrected from 80% to 82%. An unrelated 95% must never replace it.

```pycon
>>> official_scores = {("first", 1): 8000, ("first", 2): 8200, ("risk", 1): 6000, ("other", 1): 9500}
>>> cases = [("BEST_VALID", ("first", 1)), ("RISK_RESULT", ("risk", 1)),
...          ("RESTORED", ("first", 2)), ("UNRESOLVED", None)]
>>> [(kind, official_scores.get(ref)) for kind, ref in cases]
[('BEST_VALID', 8000), ('RISK_RESULT', 6000), ('RESTORED', 8200), ('UNRESOLVED', None)]
>>> assert official_scores.get(("first", 3)) is None

```

For a fixed comparison scope per learner below, one result per learner has
versioned corrections. Version numbers order changes **within one result only**.
A switch to another result requires a fresh authoritative selection, even when
the replacement's version number is lower. Keep the input history intact.

```pycon
>>> from itertools import permutations
>>> initial = [("A", 1, 1, 8000), ("A", 2, 1, 0), ("B", 1, 1, 7500), ("B", 2, 1, 9000)]
>>> correction = ("A", 1, 2, 8200)
>>> def project(facts):
...     history = {}
...     for assignment, learner, version, score in facts:
...         versions = history.setdefault((assignment, learner), {})
...         if versions.setdefault(version, score) != score:
...             raise ValueError("conflicting version")
...     return [(key, versions[max(versions)]) for key, versions in sorted(history.items())]
>>> expected = [(("A", 1), 8200), (("A", 2), 0), (("B", 1), 7500), (("B", 2), 9000)]
>>> for deliveries in permutations([initial[0], correction, correction]):
...     assert project(initial[1:] + list(deliveries)) == expected
>>> invalidated = ("A", 1, 3, None)
>>> assert project(initial + [invalidated, correction]) == [(("A", 1), None)] + expected[1:]
>>> project(initial + [("A", 1, 1, 6000)])
Traceback (most recent call last):
...
ValueError: conflicting version
>>> def page(rows, current, cursor, offset, grants):
...     reader, assignment, filters, revision = current
...     if (reader, assignment) not in grants:
...         return "denied"
...     if current != cursor:
...         return "restart"
...     scoped = [row for row in rows if row[0][0] == assignment]
...     return scoped[offset:offset+1]
>>> grants = {("teacher", "A")}
>>> before = ("teacher", "A", "all forms", 1)
>>> after = ("teacher", "A", "all forms", 2)
>>> page(expected, after, before, 1, grants)
'restart'
>>> pages = [page(expected, after, after, offset, grants) for offset in range(3)]
>>> assert pages[0] + pages[1] == [(("A", 1), 8200), (("A", 2), 0)] and pages[2] == []
>>> assert page(expected, after, after, 0, set()) == "denied"
>>> for cursor in [("other", "A", "all forms", 2), ("teacher", "B", "all forms", 2),
...                ("teacher", "A", "one form", 2)]:
...     assert page(expected, after, cursor, 0, grants) == "restart"

```

Here `None` removes the numerical contribution while keeping the roster entry.
The `restart` outcome discards an obsolete continuation. A caller who has lost authority
must be denied before processing the cursor. Test in-flight corrections, revoked
access on a warm cache and real database rollbacks in #606/#607.

A release commits at 10:00 UTC. The projection updates and becomes visible at
10:00:05. At 10:10 the teacher reads a **595-second-old** snapshot with just
**five seconds of lag**. Conversely, a newly visible snapshot can be fresh even
when its update took more than five minutes.

```pycon
>>> from datetime import datetime, timedelta, timezone
>>> def freshness(read_at, as_of):
...     age = read_at - as_of
...     return age.total_seconds(), age > timedelta(seconds=60)
>>> def projection_lag(committed_at, visible_at):
...     lag = visible_at - committed_at
...     return lag.total_seconds(), lag > timedelta(minutes=5)
>>> commit = datetime(2026, 10, 22, 10, 0, tzinfo=timezone.utc)
>>> snapshot = commit + timedelta(seconds=5)
>>> freshness(commit + timedelta(minutes=10), snapshot), projection_lag(commit, snapshot)
((595.0, True), (5.0, False))
>>> delayed = commit + timedelta(seconds=301)
>>> freshness(delayed, delayed), projection_lag(commit, delayed)
((0.0, False), (301.0, True))
>>> [freshness(snapshot + timedelta(seconds=s), snapshot) for s in (60, 61)]
[(60.0, False), (61.0, True)]
>>> [projection_lag(commit, commit + timedelta(seconds=s)) for s in (300, 301)]
[(300.0, False), (301.0, True)]

```

### CSV-01 and CSV-02 — both bounds apply

Use synthetic, permitted aggregate rows. The fixture uses UTF-8, CSV quoting,
CRLF and no header to isolate both edges. The byte counter includes every emitted
byte, including any header in a future format. The label contains a comma, quotes
and a multibyte character. Adding one byte at the limit must change the
decision. The preflight returns counts only after the whole output
fits. It never hands a partial file to a reader.

```pycon
>>> import csv, io
>>> def encoded(label, *values):
...     out = io.StringIO(newline="")
...     csv.writer(out, lineterminator="\r\n").writerow([label, *values])
...     return out.getvalue().encode("utf-8")
>>> row = encoded('Exam, "Ω"', 60, 45)
>>> row.decode("utf-8") == '"Exam, ""Ω""",60,45\r\n'
True
>>> def preflight(rows):
...     count = size = 0
...     for data in rows:
...         count += 1
...         size += len(data)
...         if count > 10_000 or size > 10_485_760:
...             return None
...     return count, size
>>> from itertools import repeat
>>> [preflight(repeat(row, n)) is not None for n in (9999, 10000, 10001)]
[True, True, False]
>>> def sized_rows(target):
...     width, extra = divmod(target, 10_000)
...     for index in range(10_000):
...         label = f'Form {index}, "Ω"'
...         padding = width + (index >= 10_000 - extra) - len(encoded(label, 60, 45))
...         yield encoded(label + "x" * padding, 60, 45)
>>> [preflight(sized_rows(n)) for n in (10_485_759, 10_485_760, 10_485_761)]
[(10000, 10485759), (10000, 10485760), None]

```

### CSV-03 and CSV-04 — disclosure and cancellation

A safe aggregate remains viewable under its own authority when an export fails.
For a large filtered source, group and protect cells before passing bounded rows
to the encoder. The example checks an allowed narrow export, early termination
and resource release on a synthetic iterator. It cannot establish a database
query plan or memory ceiling.

```pycon
>>> def can_deliver(report, export, current, audit, complete):
...     return all((report, export, current, audit, complete))
>>> assert can_deliver(True, True, True, True, True)
>>> for denied in range(5):
...     assert not can_deliver(*(i != denied for i in range(5)))
>>> assert cell(60, reveals_other=False) == 60
>>> assert not can_deliver(True, True, True, False, True)
>>> counts = breakdown(100_000, 40_000)
>>> assert counts == (40_000, 60_000)
>>> def export_rows(counts):
...     return (encoded(f"Group {n}", count) for n, count in enumerate(counts))
>>> assert preflight(export_rows(counts))[0] == 2
>>> protected = breakdown(100_000, 4)
>>> assert all(hidden.encode() in data for data in export_rows(protected))
>>> from contextlib import closing
>>> def source(state):
...     try:
...         for data in repeat(row, 100_000):
...             state["read"] += 1
...             yield data
...     finally:
...         state["closed"] = True
>>> state = {"read": 0}
>>> with closing(source(state)) as rows:
...     assert preflight(rows) is None
>>> state
{'read': 10001, 'closed': True}
>>> state = {"read": 0}
>>> with closing(source(state)) as rows:
...     assert next(rows) == row
...     # The caller cancels before consuming another row.
>>> state
{'read': 1, 'closed': True}

```
