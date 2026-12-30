# Adaptive execution v1

Anna has 20 mathematics questions. One permitted route can use only six of them.
Ivan could finish after five answers with four correct. With three correct he
needs another question, and he might need all 20. **A bank that supports only
the short route cannot be published for Adaptive execution.** Anna can save the
draft and see which topic or difficulty lacks coverage. Ivan keeps his attempt
allowance until a valid start commits.

This is the [#685 decision contract](https://github.com/Gegcuk/QuizMaker/issues/685)
for [Adaptive delivery](https://github.com/Gegcuk/QuizMaker/issues/484) under
[#472](https://github.com/Gegcuk/QuizMaker/issues/472). The [executable examples](#executable-examples)
describe the expected outcomes. They leave the application, public API and data unchanged.

## Decision record

| Approved source | Who applies it and why | Evidence |
| --- | --- | --- |
| [D25](decision-register.md#d25), 20 August 2026 | The server uses accepted correctness in this attempt and versioned question difficulty and topic/tag metadata. A deterministic decision can be reproduced without a learner profile. At least 5 items, at most 20, mastery at 8,000 of 10,000 basis points. | ADAPTIVE-06 |
| [D26](decision-register.md#d26), 20 August, and [R15](decision-register.md#r15), 21 August 2026 | The author can inspect static coverage. The participant sees only their delivered path within current disclosure rules. Private selection evidence stays protected so that reviewing one path cannot expose the bank. | ADAPTIVE-01, 06 |
| [Q18](decision-register.md#adaptive-bank-sufficiency-direction), 22 October 2026 | Check supply at publication and start to prevent predictable shortage. The author explicitly configures reserve levels and their order within the allowed policy. This refines R15 on difficulty only. | ADAPTIVE-01–04 |
| [Q27](decision-register.md#quiz-certificate-followup-approved), 22 October 2026 | The attempt lifecycle records technical cancellation only after authorized confirmation of irrecoverability and inability to assess reliably. A technical fault must never become a learner's grade. | ADAPTIVE-05 |

### Publication and admission

1. **Preview.** Use the exact revision and candidate configuration. Apply static
   topic, difficulty and exclusion rules. Return bounded eligible and required
   counts, grouped gaps, sufficiency, revision/configuration fingerprint, UTC
   `asOf` and staleness. Treat a changed revision or configuration as stale.
   A preview cannot certify participant-specific access.
2. **Publish.** Validate again against the authoritative inputs. Every reachable
   continuation must have enough distinct eligible questions until its normal
   stop, including a path that never reaches mastery. Account for overlaps,
   prior consumption and the actual order of reserves. A global count or separate
   counts for overlapping pools cannot establish that property. Reject insufficient
   coverage and identify the unmet requirement. If the check cannot run, report
   unavailability. In both cases keep the draft editable and the previous
   publication intact. Never publish a partial configuration.
3. **Start.** Resolve the current subject, quiz, assignment, organization and
   installation scope as applicable. Recheck access and any dynamic eligibility
   against the published revision before committing. A participant-specific
   exclusion can remove an item from consideration without becoming a signal
   for ability. Serialize a competing change against admission. A denied start
   leaves no attempt, form, snapshot, running clock or allowance consumption.
4. **Choose a level.** Use the requested level while any eligible question
   remains there. Only after verified exhaustion, try the author's saved levels
   in order. A reserve may be higher, lower or nonadjacent. An absent list
   permits none. Preserve topic, access, exclusions, distinctness and scoring
   weights. An unavailable lookup cannot establish exhaustion.

The [five-level scale](policy-driven-quiz-execution.md#versioned-question-difficulty-1067)
is independent of scoring. Use captured values with their version and provenance.
The strategy must resolve ties deterministically from versioned rules. Exclude
storage order, client claims, drafts, response times, confidence, cross-quiz
history, Learning schedules and external models. Unknown versions, missing
facts, invalid combinations and inconsistent identities block the operation.
Never substitute the latest revision or an implicit reserve.

### One decision, one delivery

The [current selection strategies](../../src/main/java/uk/gegc/quizmaker/features/attempt/domain/model/selection/QuestionSelection.java)
include fixed and stratified selection. The [progressive planner](../../src/main/java/uk/gegc/quizmaker/features/attempt/domain/model/form/ProgressiveFormAppendPlanner.java)
validates a proposed suffix and replay metadata. Its
[branching consumer](../../src/main/java/uk/gegc/quizmaker/features/attempt/application/impl/BranchingAttemptServiceImpl.java)
follows authored edges. Neither chooses the next Adaptive question.

- Count each accepted answer once. From answer five onward, stop when
  normalized correctness reaches **80% or higher**. Stop at item 20
  even below mastery. At the limit no path requests item 21. Mastery controls
  selection only. Grading, result release and any independent lifecycle deadline
  keep their own authority.
- Publication owns the immutable revision and canonical configuration binding.
  Preserve the exact strategy and configuration versions, content and question
  contracts, eligibility basis and reserve order. Identical publication of the
  same input reuses its identity. Later edits apply to a new version.
- Adaptive owns the decision, bounded input fingerprint, accepted-evidence
  references, chosen source identity or stop, and protected reason. Form owns
  the ordered occurrences. Under the [append contract](policy-driven-quiz-execution.md#neutral-progressive-append-contract-661),
  commit decision, evidence, trace, receipt and any append together in the
  caller's writable `READ_COMMITTED` transaction. Persist a stop without
  appending anything or incrementing the form version.
  A failed write rolls back the unit. Serialize by form, guard expected state
  and form version, and enforce unique `(formId, decisionId)`. Independent forms
  can progress concurrently.
- Delivery consumes an already committed item or safe stop. Record the delivery
  and its command receipt atomically. A pending append cannot be served. A
  committed but undelivered item stays out of review. Resume reads the committed
  path. It never selects a replacement.
- Reauthorize even on replay. Bind a command to the actor, scope, operation and
  semantic inputs. Check the original receipt before rejecting its old version.
  An exact retry recovers the original authorized outcome without a second effect.
  Changed reuse conflicts. Only one fresh writer can win a version. After a lost
  acknowledgement, reconcile the same identity before retrying. An unknown
  commit cannot justify a new decision or an assumed rollback.

### When progress is unsafe

| Observation | Required outcome |
| --- | --- |
| No eligible next item before normal stop, inconsistent strategy output, unsupported saved evidence or missing required revision | Block advancement. Preserve the last committed state and isolate unresolved integrity failures for investigation. No partial append, automatic early success, invented zero or switch to fixed questions. |
| Temporary dependency outage or uncertain evidence | Report unavailability and reconcile before advancing. A temporary image outage follows [Q02](decision-register.md#quiz-certificate-batch-approved) with an honest unavailable state and unchanged clocks. A client report cannot authorize cancellation. |
| Authorized confirmation that the active attempt is irrecoverable and cannot yield a trustworthy assessment | Record one technical cancellation without a grade. Preserve the accepted path and evidence. No automatic allowance refund, restart or invalidation of finished results. Another attempt needs separate authorization. |
| Expired or terminal attempt, revoked access, or stale view | Enforce current lifecycle and access before acting. No fresh delivery after closure. Withhold unauthorized content even on replay. Reload authoritative state or deny when freshness cannot be established. |

## Who can see what

| Reader | Authorized view | Keep private |
| --- | --- | --- |
| Anna, authorized author | Static coverage for her authorized revision and configuration, including bounded unmet requirements at publication | Candidate IDs, hidden content, answer keys and individual eligibility or traces through preview |
| Ivan, current participant | The authorized delivered item or safe stop and server-derived allowed actions. Review intersects his delivered path with fields released to him now. | Future or undelivered items, alternatives, candidate counts, thresholds, decision inputs, internal reasons and traces |
| Operator investigating a dispute | Only the [protected trace projection](policy-driven-quiz-execution.md#protected-internal-trace-queries-540) for the exact scope, current purpose and permission, with required audit | Raw answers, content, identity, candidate lists, fingerprints and private strategy evidence |

Quiz ownership alone gives no trace access. Require current `READ_PAGE` authority
for `DISPUTE` or `OPERATIONS`, available evidence and a valid continuation on
every subsequent page. Keep the original upper sequence bound and at most 100
events per page. A missing scope, ambiguous grant or unavailable mandatory audit
prevents disclosure. [#627](https://github.com/Gegcuk/QuizMaker/issues/627)
owns the operator HTTP boundary. A trace read grants no recovery command.

## Future HTTP contracts

These are candidate operation and schema names for the responsible implementation
issues. Follow the existing [OpenAPI groups](../../src/main/java/uk/gegc/quizmaker/shared/config/OpenApiGroupConfig.java).
Keep each operation in one group and verify the full schema and `/api/v1/api-summary`
when exposed.

| Group and operation | Proposed contract | Authority and limits |
| --- | --- | --- |
| `quizzes` · `previewAdaptiveCoverage` | `AdaptiveCoverageRequest` → `AdaptiveCoverage` | Read-only, one authorized revision and configuration. Only configured topic and difficulty groupings. No candidate list, arbitrary filters or pagination over questions. |
| `quizzes` · `publishAdaptiveConfiguration` | `PublishAdaptiveConfigurationRequest` → `PublishedAdaptiveConfiguration` | Current publication and source authority. Validate draft revision, command identity, configuration version and full sufficiency together. |
| `attempts-v2` · `startAdaptiveAttempt` | `AdaptiveStartRequest` → `AdaptiveStartResult` | Authoritative subject, current access, allowance and saved publication. The client cannot supply a participant, candidate set or correctness. |
| `attempts-v2` · `deliverNextAdaptiveItem` | `AdaptiveNextCommand` → `AdaptiveNextResult` | Online mutation with command identity and expected version. Return only the committed participant item or a safe stop, with allowed actions. Recheck delivery, navigation and scope on retry. |

Use the [publication checks](../../src/main/java/uk/gegc/quizmaker/features/quiz/api/QuizRevisionPublicationController.java)
for the underlying quiz. An active owner can publish a private quiz with
`QUIZ_UPDATE`. Public or cross-owner publication requires `QUIZ_MODERATE` or
`QUIZ_ADMIN`. Each source needs recorded ownership. Reuse of another author's
source requires `QUIZ_MODERATE`, `QUIZ_ADMIN` or `QUESTION_ADMIN`. No new grant
follows from configuring Adaptive. The [branch command](../../src/main/java/uk/gegc/quizmaker/features/attempt/api/BranchProgressController.java)
is a transport example only.

Map RFC 7807 `ProblemDetail` cases for malformed commands (400), missing
authentication (401), absent or inaccessible resources (same 404), stale state
or conflicting replay (409), insufficient publishable coverage or unsupported
input (422), inconsistent persisted facts (500), and unavailable authority,
storage or uncertain commit (503). Only the authorized author gets coverage
diagnostics. No participant error reveals selection data. Finalize wire names,
paths, safe stop values and operation-specific errors in the owning issues.
Web and iOS clients reconnect to current server state with the original command
identity. Offline packages and local selection cannot advance Adaptive attempts.

## Delivery and verification

The [programme tracker](https://github.com/Gegcuk/QuizMaker/issues/472) and
[Adaptive track](https://github.com/Gegcuk/QuizMaker/issues/484) separate these
five direct consumers of #685. Each row names the additional evidence needed
from the real implementation.

| Owner | Evidence to carry forward |
| --- | --- |
| [#693](https://github.com/Gegcuk/QuizMaker/issues/693) · revision configuration | ADAPTIVE-01–04. Prove bounded coverage for every supported continuation. Test publication rollback, canonical replay, stale preview and dynamic admission against concurrent eligibility changes. [Author preview](https://github.com/Gegcuk/QuizMaker-Frontend/issues/211) consumes only static coverage. |
| [#569](https://github.com/Gegcuk/QuizMaker/issues/569) · pure strategy | ADAPTIVE-02, 03, 06. Golden cases for immutable inputs, order-independent ties, duplicate and unknown input rejection, threshold and hard limit. |
| [#571](https://github.com/Gegcuk/QuizMaker/issues/571) · decision writer | ADAPTIVE-04–06. Use [append tests](../../src/test/java/uk/gegc/quizmaker/features/attempt/form/ProgressiveFormAppendPlannerTest.java) for identity checks. Prove reached-write rollback, independent forms, one concurrent winner, lost acknowledgement and restart with fresh MySQL reads. |
| [#645](https://github.com/Gegcuk/QuizMaker/issues/645) · participant delivery | ADAPTIVE-05, 06. Exercise concurrent next commands, revoked replay, stop, denial and positive controls through MVC and grouped schemas. Inspect nested payloads and errors for leaks. |
| [#694](https://github.com/Gegcuk/QuizMaker/issues/694) · conformance and controlled activation | Repeat ADAPTIVE-01–06 across real publication, start, selection, commit, delivery, review and recovery. Verify web/native compatibility, bounded multi-parent SQL where applicable, activation and rollback. |

Keep fixed forms and legacy attempts unchanged. No Adaptive backfill or inference
from missing metadata. Use additive storage with indexed exact bindings. Apply
[purpose-specific retention](retention-and-erasure.md#history-and-assessment)
to form detail and necessary result provenance separately. Preserve referenced
versions and holds. Reconcile eligible erasure and restore before serving.
[Trace and command receipts](retention-and-erasure.md#technical-evidence) have
separate 90-day and 30-day windows after terminal state. Expiring a receipt
cannot remove domain uniqueness or authorize a new item.

Keep Adaptive disabled until #694 proves the supported configuration across
all readers and writers. Under partial deployment or rollback, stop new admissions
to the affected mode. Preserve existing bindings and use compatible readers and
forward fixes. The execution operator monitors bounded strategy version, outcome,
latency and decision-to-delivery lag, investigates stuck decisions or integrity
faults and verifies recovery against the captured path before reopening. Keep
IDs, responses, candidate details and private reasons out of logs, labels and
alerts. Operational thresholds and repair commands require separate evidence.

## Executable examples

Run `python3 -B -m doctest -v docs/architecture/adaptive-execution.md` from the
repository root. The examples share synthetic facts in reading order. Labels
and tuples describe expected decisions and effects. They do not implement a
selector, prove database isolation or define wire values.

### ADAPTIVE-01 and ADAPTIVE-02 · Reachable paths and distinct supply

In this small fixture both routes draw exclusively from the same algebra pool.
One can stop at five, the other needs twenty distinct questions. Geometry is
outside both routes. Each ID denotes one question in the captured revision.
Here a union suffices because every remaining question in that pool is eligible
at every step. A strategy with changing constraints needs a proof for each
reachable continuation, including the items already spent getting there.

```pycon
>>> short, longest = 5, 20
>>> def gaps(pools, routes):
...     available = len(set().union(*pools))
...     return [(need, available) for need in routes if need > available]
>>> algebra, geometry = set(range(1, 7)), set(range(7, 21))
>>> len(algebra | geometry), gaps([algebra], [short])
(20, [])
>>> def publish(pools, previous):
...     missing = gaps(pools, [short, longest])
...     if missing:
...         return ("editable", previous, missing)
...     return ("published", "revision-B", [])
>>> publish([algebra], "revision-A")
('editable', 'revision-A', [(20, 6)])
>>> first, second = set(range(1, 11)), set(range(10, 20))
>>> len(first) + len(second), publish([first, second], "revision-A")
(20, ('editable', 'revision-A', [(20, 19)]))
>>> enough = [first, second | {20}]
>>> publish(enough, "revision-A")
('published', 'revision-B', [])

```

Anna can fix the gap by supplying enough eligible questions. Assigning the
same question to two pools leaves the gap intact. Reject inconsistent metadata
for one identity before counting. The pure strategy receives unique candidates.

Overlapping routes also require checking the **remaining** supply. Suppose a
reachable five-item prefix spends question 5, and the next fifteen positions
can draw only from 5 through 19. All twenty questions exist and the restricted
pool starts with fifteen. That prefix still leaves only fourteen. One reachable
failure rules out publication even if another prefix works.

```pycon
>>> restricted = set(range(5, 20))
>>> def remaining(prefix):
...     return gaps([restricted - set(prefix)], [longest - len(prefix)])
>>> remaining([1, 2, 3, 4, 20]), remaining([1, 2, 3, 4, 5])
([], [(15, 14)])
>>> def author_view(pool, authorized):
...     if authorized is not True:
...         return "hidden"
...     return {"topic": "algebra", "eligible": len(pool), "required": longest}
>>> author_view(algebra, True), author_view(algebra, False)
({'topic': 'algebra', 'eligible': 6, 'required': 20}, 'hidden')

```

### ADAPTIVE-03 · Ordered reserves

The following sets already satisfy all non-difficulty constraints on a validated
scale. Level 2 has questions but the author explicitly permitted only 1 and 5
after level 3. The order of the stored list matters. Only a known empty set
proves exhaustion. These examples check which level may supply an item,
leaving item choice and tie resolution to #569.

```pycon
>>> def supply(stock, requested, reserves):
...     for level in (requested, *reserves):
...         if stock.get(level) is None:
...             return "unavailable"
...         if stock[level]:
...             return level
...     return "exhausted"
>>> stock = {1: {"low"}, 2: {"adjacent"}, 3: {"requested"}, 5: {"high"}}
>>> supply(stock, 3, (1, 5))
3
>>> depleted = {**stock, 3: set()}
>>> [supply(depleted, 3, order) for order in [(1, 5), (5, 1), ()]]
[1, 5, 'exhausted']
>>> supply({**depleted, 1: set()}, 3, (1, 5))
5
>>> supply({**stock, 3: None}, 3, (1, 5))
'unavailable'

```

### ADAPTIVE-04 · Eligibility changes before start

The static preview for revision B was sufficient. One exclusion now removes
question 20. At the instant of admission, the server sees either the original
set or the reduced set. This example counts new attempts, forms, snapshots
and allowances consumed. A denial must also leave any clock unstarted.

```pycon
>>> def start_effects(pools, excluded, authorized):
...     if authorized is not True or excluded is None:
...         return (0, 0, 0, 0)
...     current = [pool - excluded for pool in pools]
...     return (0, 0, 0, 0) if gaps(current, [short, longest]) else (1, 1, 1, 1)
>>> start_effects(enough, set(), True)  # Start commits first.
(1, 1, 1, 1)
>>> start_effects(enough, {20}, True)   # Exclusion commits first.
(0, 0, 0, 0)
>>> [start_effects(enough, denied, access) for denied, access in [(None, True), (set(), False)]]
[(0, 0, 0, 0), (0, 0, 0, 0)]

```

For a real race hold the exclusion open until the competing start waits.
Commit the exclusion and verify zero start effects in a fresh transaction.
Reverse the lock order and verify a single start. Recover it by command identity
without spending a second allowance. Recheck access on subsequent requests.

### ADAPTIVE-05 · A shortage during an active attempt

Ivan has five accepted answers and still needs another question. An unexpected
gap prevents progress. The fixture retains his evidence and the committed start.
The three inputs are trusted lifecycle findings. Missing proof of **any** one
keeps the case unresolved. Only the first confirmed transition records an effect.

```pycon
>>> active = {"accepted": (1, 2, 3, 4, 5), "spent": 1, "grade": None, "cancellations": ()}
>>> def reconcile(state, authorized, irrecoverable, unable_to_assess):
...     if authorized is not True:
...         return "denied", state
...     if irrecoverable is not True or unable_to_assess is not True:
...         return "pending", state
...     if state["cancellations"]:
...         return "cancelled", state
...     return "cancelled", {**state, "cancellations": ("technical",)}
>>> for proof, expected in [((False, True, True), "denied"),
...                         ((True, None, True), "pending"),
...                         ((True, True, False), "pending")]:
...     assert reconcile(active, *proof) == (expected, active)
>>> confirmed = (True, True, True)
>>> outcome, saved = reconcile(active, *confirmed)
>>> outcome, saved
('cancelled', {'accepted': (1, 2, 3, 4, 5), 'spent': 1, 'grade': None, 'cancellations': ('technical',)})
>>> reconcile(dict(saved), *confirmed) == (outcome, saved)
True

```

### ADAPTIVE-06 · Normal stops, replay and disclosure

In a separate run Ivan continues normally. Each bit is one accepted binary
correctness fact in order. Compare the exact ratio without rounding a display
percentage. Reaching the threshold at the maximum still ends selection without
item 21. An invalid prefix cannot justify advancement.

```pycon
>>> def normal_stop(accepted, version=1):
...     n = len(accepted)
...     if version != 1 or n > 20 or any(bit not in (0, 1) for bit in accepted):
...         raise ValueError("unsupported evidence")
...     return n == 20 or (n >= 5 and sum(accepted) * 10_000 >= n * 8_000)
>>> ivan = [1, 1, 1, 0, 0]
>>> [normal_stop(case) for case in [[1] * 4, ivan, [1] * 4 + [0], [1] * 5]]
[False, False, True, True]
>>> [normal_stop(ivan + [1] * extra) for extra in range(6)]
[False, False, False, False, False, True]
>>> [n for n in range(1, 21) if normal_stop([0] * n)]
[20]
>>> normal_stop([0] * 4 + [1] * 16)
True
>>> normal_stop(ivan, version=99)
Traceback (most recent call last):
...
ValueError: unsupported evidence
>>> normal_stop(ivan + [None])
Traceback (most recent call last):
...
ValueError: unsupported evidence
>>> normal_stop([0] * 21)
Traceback (most recent call last):
...
ValueError: unsupported evidence

```

For Ivan's sixth item the writer has committed a choice from revision B.
The fixture supplies the original receipt lookup for this form and decision.
Each selection here adds one item. An exact retry after a later decision still
identifies the same occurrence and returns an empty suffix to append. A separate
form reaches mastery at five and replays its stop at the same form version.

```pycon
>>> original = ("decision-6", 5, "revision-B", "config-1", "evidence-5", "item-6")
>>> stop = ("decision-stop", 5, "revision-B", "config-1", "evidence-5b", "stop")
>>> receipts = {"decision-6": (original, 6)}
>>> path = ("item-1", "item-2", "item-3", "item-4", "item-5", "item-6", "item-7")
>>> def replay(request, authorized, committed_path, saved):
...     if authorized is not True:
...         return "hidden"
...     if request[0] not in saved:
...         return "unresolved"
...     saved_request, version = saved[request[0]]
...     if request != saved_request:
...         return "conflict"
...     if saved_request[-1] == "stop":
...         return ("replay", version, "stop", ()) if version == len(committed_path) else "inconsistent"
...     if version > len(committed_path) or committed_path[version - 1] != saved_request[-1]:
...         return "inconsistent"
...     return ("replay", version, saved_request[-1], ())
>>> replay(original, True, path, receipts)
('replay', 6, 'item-6', ())
>>> replay(original[:3] + ("config-2",) + original[4:], True, path, receipts)
'conflict'
>>> replay(original[:-1] + ("item-7",), True, path, receipts)
'conflict'
>>> replay(original, True, path[:5], receipts)
'inconsistent'
>>> replay(original, False, path, receipts)
'hidden'
>>> replay(original, True, path, {})
'unresolved'
>>> path[5:], len(receipts)
(('item-6', 'item-7'), 1)
>>> replay(stop, True, path[:5], {"decision-stop": (stop, 5)})  # Separate form with 4/5.
('replay', 5, 'stop', ())

```

Replay above is internal. Ivan has answered the sixth item. The seventh has
been selected and committed but awaits delivery. If review is allowed, it can
show only released fields of delivered items. The operator sees a permitted
trace summary. Both views exclude private strategy facts.

```pycon
>>> private = {"candidates": ("hidden",), "threshold": 8000, "evidence": "evidence-5"}
>>> rows = [dict(private, item=item, prompt="question " + str(i), key="withheld")
...         for i, item in enumerate(path, 1)]
>>> def review(delivered, released, authorized):
...     if authorized is not True:
...         return "hidden"
...     return [{k: row[k] for k in ("item", "prompt") if k in released}
...             for row in rows if row["item"] in delivered]
>>> delivered = path[:6]
>>> visible = review(delivered, {"item", "prompt"}, True)
>>> len(visible), visible[-1]
(6, {'item': 'item-6', 'prompt': 'question 6'})
>>> all(set(row) == {"item", "prompt"} for row in visible)
True
>>> review(delivered, {"item"}, True)[-1]
{'item': 'item-6'}
>>> review(delivered, {"item", "prompt"}, False)
'hidden'
>>> event = dict(private, sequence=6, actor="system")
>>> def trace(scoped, audited):
...     if scoped is not True or audited is not True:
...         return "hidden"
...     return {k: event[k] for k in ("sequence", "actor")}
>>> [trace(*access) for access in [(True, True), (False, True), (True, False)]]
[{'sequence': 6, 'actor': 'system'}, 'hidden', 'hidden']

```
