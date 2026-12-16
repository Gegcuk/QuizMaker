# Execution data retention and erasure

Anna practises with a quiz and later takes an untimed university exam on the same revision.
At month 25 she asks to erase her personal practice history. Her request covers the practice
answers and results, preserves the exam under its own rules and leaves the shared revision
available to the university. A third, older attempt has no reliable launch context. Record
that part as pending and process the independently verified part.

This is the classification contract for [#664](https://github.com/Gegcuk/QuizMaker/issues/664).
It defines expected decisions for implementers. It runs no cleanup and grants no access.
The [decision register](decision-register.md#r03) records the approved choices.
[Delivery boundaries](#delivery-boundaries) distinguish existing mechanisms from the work
required before a service can report erasure.

## How to classify a record

1. **Establish scope before changing identity.** Resolve the authenticated actor, current
   permission, owner, installation, organization and resource. Capture the exact authorized
   records and dependencies before account removal can sever their ownership links.
   An organization cannot override a period (Q09). A policy update alone deletes nothing.
2. **Read saved purpose and version.** Use the original subject, launch and assignment binding,
   policy, lifecycle and immutable revision. A timer, current quiz settings, a missing assignment
   row or a legacy mode alone cannot prove personal practice. Record the applicable retention
   rule version alongside the decision. Missing or inconsistent evidence, unknown versions
   and unknown ownership require classification. Keep those records pending. Only positive
   evidence of a different purpose or owner can place a record outside the request.
   Never reconstruct a missing fact from today's defaults.
3. **Identify the trigger.** Age, a confirmed request, an account closure and a verified
   exceptional erasure have different scopes. A period ending makes the record a candidate
   for its stated action. It grants neither disclosure nor permission to remove dependencies.
4. **Check protection for every row.** A scheduled cleanup hold requires a platform operator
   with the applicable permission in the installation and resource scope. Record actor,
   reason, scope and end time. Audit creation, renewal and release. Resume scheduled cleanup
   only after all applicable holds end and eligibility is rechecked. An ordinary scheduling hold
   creates no exception to account deletion. A conflicting preservation obligation blocks
   destruction of the affected part. Require a recorded decision by an authorized operator
   to retain, narrow or release the hold. Keep any scope still covered by a hold protected.
   A deletion grant cannot resolve that conflict by itself.
5. **Separate outcomes by scope.** Keep outside-scope facts intact. Resolve disputed facts
   separately from eligible work. Report partial progress until all required parts are
   reconciled. Recheck current access, release, revocation and review windows on every read,
   including exports and cached views.

These rules apply throughout the tables below. See [Q03 and Q07–Q12](decision-register.md#quiz-certificate-batch-approved),
[Q37](decision-register.md#preparation-batch-approved) and [Q70](decision-register.md#erasure-preservation-conflict).
Use the [implementation owners](#implementation-owners) to distinguish the source of
each fact from the services responsible for erasure and recovery.

## Retention matrix

### History and assessment

The [personal practice decision](decision-register.md#initial-practice-history-retention)
of 22 October 2026 supersedes the old age limits for personal history. The formal
[A27](decision-register.md#a27) and [A28](decision-register.md#a28) baseline still
starts at the attempt's terminal state. Keep calendar months distinct from
fixed day counts. Review availability under A25 is a separate decision.

| Record | Data owner and purpose | Start | Period | Action and dependencies |
|---|---|---|---|---|
| Practice detail | Learner's attempt, policy, form, order and accepted answers for review | Personal start | No age cleanup | Preserve original questions, versions and answers. Erase selected personal history only after confirmation and explicit end of any selected active attempt. |
| Practice result | Learner's result, grades and review links | Personal result | No age cleanup | Keep full authorized review. Erase with eligible history, without leaving an anonymized training archive. |
| Formal detail | Assignment participant's non-training attempt, form and answers | Terminal state | 12 months | Keep while active. At term remove eligible detail or irreversibly anonymize under the approved process. Preserve separately required provenance. Account deletion leaves this clock intact. |
| Formal result | Assignment's final result, grades, corrections and necessary provenance | Final result | 24 months | Preserve version lineage, release evidence and necessary links independently of detail expiry. At term reconcile surviving obligations before cleanup. |
| Formal identity | Assignment's start-time designation and stable participant ID | Attempt start | Follows formal evidence | Preserve only required attribution and versioned corrections. Exclude contacts, profile and fallback identities. Require current authority for each read. |
| Certificate verification | Issuer's minimum validity, result binding and succession evidence | Expiry, revocation or supersession | 12 months | Keep throughout validity and the stated period afterwards. Account deletion alone changes neither status nor independently usable verification links. Public status excludes private identity. |
| Shared content | Author or organization owns immutable quiz, policy, rubric, translation, case, image and scenario versions | Retained dependency | While required | Preserve exact dependencies of other participants, drafts, releases and protected evidence. Archive closed organizations. Ordinary library removal permits no automatic physical purge. |
| Draft | Participant's restricted work in progress | Saved intent and lifecycle | Follows applicable detail | A19 expiry leaves an unsubmitted draft ungraded. Remove obsolete copies only with exact eligibility and finalization evidence. Keep unresolved proposals distinct from accepted responses. |
| Ungraded activity | Participant's completion and any explicitly retained answers | Saved participation policy | Follows classified purpose | Preserve completion separately. In completion-only mode never retain answer text. Never infer a grade or training purpose from this mode. |
| Learning | Learner's sessions, forms, review history, schedules, plans and sets | Personal Learning activity | No age cleanup | Preserve prior cycles. Inventory this family separately for scoped erasure. Do not import or reset unexpected legacy repetitions. |
| Unclassified history | Custodian of legacy attempts, sentinel subjects or ambiguous links | Insufficient evidence | Pending classification | Reconcile provenance first. Preserve existing access rules. An inventory finding confers no deletion authority. |

For [account removal](decision-register.md#account-deletion-history-scope), keep the
[minimal assignment identity](decision-register.md#retained-non-training-identity)
only for the protected purpose. Never copy the previous contact address into a name field.
Retained linkage can still identify a participant. Do not describe it as anonymous.
[Certificate verification](decision-register.md#certificate-verification-after-account-deletion)
does not reinstate expired access or publish that linkage.

### Technical evidence

Apply [A29–A31](decision-register.md#a29), [D08](decision-register.md#d08) and Q12
independently of personal history. A restricted evidence store may preserve a required
reference without retaining its sensitive payload.

| Record | Data owner and purpose | Start | Period | Action and dependencies |
|---|---|---|---|---|
| Trace | Execution service's ordered dispute evidence | Terminal state | 90 days | Keep bounded events, sequence, references and reasons. Retire eligible events without losing the form, stream identity or result linkage. Never copy answers. |
| Command receipt | Attempt service's actor-scoped retry acknowledgement | Terminal state | 30 days | Keep while nonterminal. At the boundary a retained receipt returns `EXPIRED`. Purge eligible receipts and dependent acknowledgements without removing accepted answers or natural uniqueness. |
| Guest binding | Capability issuer's minimal guest display and subject binding | Capability or assignment expiry | 30 days | Remove eligible bindings separately from results. Preserve only scoped references and fingerprints, never raw capabilities. |
| Guest security | Security owner's issue, exchange, use, revocation and abuse evidence | Security event | 90 days | Retire bounded evidence independently of binding expiry. Keep verified contact evidence under its own approved purpose only. |
| Accommodation | Assignment's grant version, code, scope, actor and operational reason | Assignment end | 90 days | Keep during assignment and through this window. Exclude medical documents and free-text rationale. Preserve independently required audit. |
| Offline payload | Participant's encrypted working package | Package issuance | Until expiry | Deny at expiry even before maintenance. Revocation discards bytes. Neither event grants a second issuance. |
| Offline metadata | Issuer's detailed issuance evidence and replay sequence | Package expiry | 30 days | Purge eligible metadata and dependent sequence bindings. The single-use marker follows the attempt and canonical receipts follow D08. |
| Offline security | Security owner's bounded package and replay evidence | Security event | 90 days | Retire separately from payload and sequence facts. Never retain plaintext responses as diagnostics. |
| Live event | Live service's raw round outbox event | Queued time | 90 days | Require dispatcher acknowledgement and no outstanding claim, unresolved handoff, quarantine or active session hold. Revisit blocked events. |
| Live outcome | Session's authoritative rounds, responses, scores and released standings | Saved outcome purpose | Follows applicable result class | Keep authoritative facts independent of raw delivery and cursor expiry. Classify purpose before applying a result period. |
| Notice | Recipient's in-app result or certificate history | Related result or certificate | Follows related evidence | Retire with that evidence. Preserve separate notice identities and applicable audit. |
| Delivery trace | Notification service's detailed delivery evidence | Terminal delivery | 90 days | Expire diagnostic detail. Preserve minimal cancellation, deduplication and uncertain-outcome facts while needed to prevent unsafe resends. Remove deleted-account contacts. |
| Execution audit | Installation's mandatory action and sensitive-access facts | Recorded action | Source policy cutoff | Respect the saved policy version and `retained_until`. Export does not shorten or renew retention. Keep required linkage without copying content. |

### Sources, accounts and recovery

The [recording decisions](decision-register.md#recording-intake-contract) distinguish
the original upload from the [durable personal source](decision-register.md#personal-source-retention).
Follow [Q63–Q66](decision-register.md#exceptional-material-and-backup-lifecycle) and
[Q69–Q71](decision-register.md#historical-original-erasure-approved) for exceptional
material, working copies and backups.

| Record | Data owner and purpose | Start | Period | Action and dependencies |
|---|---|---|---|---|
| Temporary recording | Uploader's original for inspection and transcription | Original upload | 24 hours | Expire unconfirmed originals. Definitive technical failure uses the remaining window. Final cancellation, confirmed invalidity or durable delivery permits removal once recovery allows. Protect running and unresolved work. |
| Personal source | Owner's retained document, paid transcript and derived personal representations | Durable delivery | No age cleanup | Authorized owner or account deletion covers eligible copies. Preserve independent formal and shared evidence. Unknown ownership stays pending. |
| Historical original | Custodian of the exact published generation and managed representations | Confirmed exceptional ground | Until authorized erasure | Restrict prohibited display first. Verify scope, impact and authority for physical erasure separately. Mark lost material explicitly. Preserve independent answers, grades and certificates. |
| Account | Account holder's profile, contact and login data | Confirmed account deletion | Scoped execution | Establish the manifest before identity loss. Disable access, process profile and authentication scope, track family outcomes. Preserve separately required financial and audit facts without keeping login access. |
| Working copies | Authorized personal history, personal sources or exceptional originals | Final authorization and prerequisites | 24 hours | Target per eligible part with no extra grace period. Keep actual completion time and report incomplete or overdue work. |
| Backup copies | Installation's recoverable copies of erased data | Actual working erasure | 30 days | Exclude erased data from new usable backups. Verify removal from older backups by the deadline. Block restored access pending complete replay. |
| Deletion evidence | Family custodian's minimal independent proof of scope, action and time | Committed erasure | While needed for replay and audit | Preserve verified coverage of restorable copies and required audit facts. Never put erased values in the proof. Losing the working database must not destroy the only copy. |

For historical originals, a scoped platform operator needs a dedicated display grant and a
recorded ground to restrict display. Physical erasure requires its own grant, dependency
preview, admissibility check, explicit confirmation and recorded outcome. Confirmed exposure
of others' personal data or secrets can qualify even with historical references. For a rights
dispute, verify that retaining the original is prohibited. A display restriction alone leaves
the bytes intact. Include affected thumbnails and extracts in the verified scope. Never
substitute a newer image or claim recall of copies outside platform control.

## Implementation owners

Read each row from left to right. The source column identifies the feature that records
or inventories the facts. The next two columns assign the working action and the replay
that must finish before restored data can be served. An assignment to an open issue
is a delivery requirement. Each feature must prove its own behavior before activation.

| Record | Creation and storage | Working action | Restore and replay |
|---|---|---|---|
| Practice detail | #600, #518, #522, #543, #529, #907 | #699 | #699 |
| Practice result | #603, #556 | #699 | #699 |
| Formal detail | #534, #543, #529 | #699 | #699 |
| Formal result | #603, #562, #638, #639 | #699, #1056 | #699, #1056 |
| Formal identity | #621, #534 | #699, #851 | #699, #851 |
| Certificate verification | #557, #635 | #1055 | #1055 |
| Shared content | #700, #830, #636, #94, #572 | #832 | #832 |
| Draft | #541, #542, #834 | #628, #699 | #699 |
| Ungraded activity | #567 | #1054 | #1054 |
| Learning | #575, #578, #647, #649, #650, #839, #840, #841 | #1048 | #1048 |
| Unclassified history | #7, #608 | #699 | #699 |
| Trace | #538 | #699 | #699 |
| Command receipt | #599, #629, #907 | #699 | #699 |
| Guest binding | #611, #624 | #1049 | #1049 |
| Guest security | #611, #801 | #1049 | #1049 |
| Accommodation | #563, #565, #640 | #1050 | #1050 |
| Offline payload | #580 | #580, #1051 | #1051 |
| Offline metadata | #580, #581, #652 | #580, #1051 | #1051 |
| Offline security | #580, #581, #652 | #1051 | #1051 |
| Live event | #587 | #1007 | #1052 |
| Live outcome | #582, #585, #586, #656, #658 | #1052 | #1052 |
| Notice | #837, #800 | #1053 | #1053 |
| Delivery trace | #800 | #1053 | #1053 |
| Execution audit | #698 | #699 | #699 |
| Temporary recording | #1030, #1031 | #1030 | #1057 |
| Personal source | #775, #846 | #844 | #844 |
| Historical original | #830, #700 | #832 | #832 |
| Account | #453, #851 | #851 | #851 |
| Working copies | #543, #775, #830, #846 | #699, #844, #832 | #699, #844, #832 |
| Backup copies | #1058 | #1058 | #1058 |
| Deletion evidence | #699, #832, #844, #851 | #1058 | #1058 |

**Core boundary.** [#699](https://github.com/Gegcuk/QuizMaker/issues/699) owns the authenticated
attempt, form, answers, automatic result and their required links, including core trace,
receipt and audit retention. It reconciles unclassified history without deleting disputed rows.
Legacy v1 `AttemptServiceImpl` writes attempts and answers. #608 only inventories them.
#628 removes eligible draft copies. #699 must include retained draft state in core replay.
Manual corrections and ungraded participation have separate owners. Preserving required
formal attribution in #699 and removing account contacts in #851 must agree.

**Limits on removal.** Shared content stays protected through ordinary account and
library changes. #832 applies only to an exceptionally authorized original and its
representations. #831 restricts display. The offline package store (#580), raw Live
worker (#1007) and temporary recording cleanup (#1030) have narrower duties than
their restore owners. Security rows identify the source operations. #1049 and #1051
must verify exactly which bounded facts exist before applying their separate clocks.

**Coordination.** `UserServiceImpl` creates the account, #453 covers authentication sessions
and #851 records the account deletion manifest. #851 must collect real progress from each
enabled family. For example, a completed #699 attempt action and #844 transcript action
leave Anna's Learning history pending until [#1048](https://github.com/Gegcuk/QuizMaker/issues/1048)
reconciles her reviews, FSRS state, schedules, plans and sets. A missing executor cannot
turn that pending scope into a completed account request.

**Working copies and backups.** The working-copy row lists the three Q71/Q90 targets,
in the same order as their executors. Every family that removes data must write independent
deletion evidence for its own records and use it on restore. The deletion-evidence row
shows the initial core, original, source and account producers. [#1058](https://github.com/Gegcuk/QuizMaker/issues/1058)
owns the installation's backup inventory, exclusion from new copies and removal from
older backups under the approved lifecycle. It must verify the outcome and preserve
the independent proof required for replay. Backup removal cannot substitute for replay
by a family or authorize serving an unverified restore.

## What the current stores prove

| Evidence on the backend | Consequence for an executor |
|---|---|
| [Legacy inventory](policy-driven-quiz-execution.md#read-only-compatibility-inventory-608) reports `LEGACY_ONLY` and `UNKNOWN`. V103 records start and allowance scope, including unclassified publications. V143/V144 bind and protect exact assignment versions. | A compatible new request does not classify old history. Protect the original subject, assignment and allowance evidence. An untimed exam remains formal. Preserve the V108 legacy answer membership contract. |
| [Assignment publication](policy-driven-quiz-execution.md#internal-assignment-publication-621) captures designations on a version in V113. The V143 start binding identifies which version applied. | Resolve the participant against that exact version. A missing historical designation stays unknown. Never substitute a current roster, profile or email. |
| [Accepted responses](policy-driven-quiz-execution.md#authoritative-response-and-receipt-inventory-629--907) are authoritative in V95. V100/V101/V112 attach acknowledgements to V91 receipts. | [Receipt expiry](policy-driven-quiz-execution.md#implemented-canonical-command-receipts-599) can remove acknowledgements. It cannot erase answers or grant a fresh attempt. [Draft cleanup](policy-driven-quiz-execution.md#private-draft-cleanup-628) needs its own eligibility authority. |
| V97 `fk_grade_response` references accepted answers. V97/V98 link result creation and release to trace events. V103 and V136 also reference events. V90 connects the stream to the subject, form and policy. | A trace event at 90 days or an answer at 12 months can still have protected dependants. #699 must prove how required links survive removal of eligible detail. An unresolved constraint leaves work pending. Never disable it, cascade into results or silently extend the whole class. |
| [Offline storage](policy-driven-quiz-execution.md#protected-offline-package-issuance-580) separates V156 bytes and issuance from V157 sequences. [Live retention](../runbooks/live-round-recovery.md#raw-live-event-retention-1007) uses UTC `queued_at` and V176 session holds. | Replaying a draft does not extend package expiry. Transport acceptance alone cannot retire a Live event. Neither feature provides a general-purpose erasure worker. |
| V117 binds notification events to releases and results. V151–V154 store delivery state. V177–V179 protect mandatory [audit facts](policy-driven-quiz-execution.md#internal-execution-audit-evidence-and-export-698). | Verify each consumer before retiring its source. Preserve the original audit cutoff and the facts needed to reconcile uncertain delivery. Replaying erasure must never resend a notice. |
| [Document ownership](normalized-document-ownership.md#data-policy) has `ON DELETE SET NULL` in V74. V86 restricts user deletion for attempt subjects. V185 billing reservations and V186/V187 temporary recordings have distinct lifecycles. | A null owner or a denied read cannot prove erasure. Capture document and generation identities before account changes. Do not delete, charge or refund a reservation as a side effect of source cleanup. |

## Decision examples

Run `python3 -m doctest docs/architecture/retention-and-erasure.md` from the repository
root. The examples read the tables above and use synthetic facts only. They check the
specification without opening a database, calling a service or simulating a successful write.
The offline issue list records the GitHub issues verified on 16 December 2026.
Recheck changed assignments against their GitHub scope before updating the list.

### RETENTION-MATRIX

The fixture uses completed months or days since the named event. Anna's personal practice
and her exam have known, distinct launch contexts. The exam reached a terminal state
13 months ago and its result became final 11 months ago. No organization override applies.
For these examples `v1` identifies the table above. It is a synthetic saved retention
version, independent of the attempt schema and API version. Unknown versions have no fallback.

```pycon
>>> from pathlib import Path
>>> source = Path("docs/architecture/retention-and-erasure.md").read_text(encoding="utf-8")
>>> import re
>>> def table_rows(heading, end):
...     section = source.split("\n## " + heading + "\n", 1)[1].split("\n## " + end + "\n", 1)[0]
...     return [[cell.strip() for cell in line.strip("|").split("|")] for line in section.splitlines()
...             if line.startswith("| ") and not line.startswith("| Record |")]
>>> rows = table_rows("Retention matrix", "Implementation owners")
>>> clocks = {name: (start, period) for name, owner, start, period, action in rows}
>>> len(clocks) == len(rows) == 31 and all(all(row) for row in rows)
True
>>> assignments = table_rows("Implementation owners", "What the current stores prove")
>>> registered = {
...     7, 94, 453, 518, 522, 529, 534, 538, 541, 542, 543, 556, 557, 562, 563,
...     565, 567, 572, 575, 578, 580, 581, 582, 585, 586, 587, 599, 600, 603, 608,
...     611, 621, 624, 628, 629, 635, 636, 638, 639, 640, 647, 649, 650, 652, 656,
...     658, 698, 699, 700, 775, 800, 801, 830, 832, 834, 837, 839, 840, 841, 844,
...     846, 851, 907, 1007, 1030, 1031, 1048, 1049, 1050, 1051, 1052, 1053, 1054, 1055, 1056,
...     1057, 1058,
... }
>>> def issue_ids(cell):
...     if not re.fullmatch(r"#[1-9][0-9]*(?:, #[1-9][0-9]*)*", cell):
...         raise ValueError(cell)
...     ids = tuple(int(ref[1:]) for ref in cell.split(", "))
...     if len(set(ids)) != len(ids) or not registered.issuperset(ids):
...         raise ValueError(cell)
...     return ids
>>> owners = {name: (issue_ids(writer), issue_ids(action), issue_ids(replay))
...           for name, writer, action, replay in assignments}
>>> len(owners) == len(assignments) and owners.keys() == clocks.keys()
True
>>> {number for roles in owners.values() for role in roles for number in role} == registered
True
>>> owners["Learning"]
((575, 578, 647, 649, 650, 839, 840, 841), (1048,), (1048,))
>>> for name, executor in [("Guest binding", 1049), ("Guest security", 1049), ("Accommodation", 1050)]:
...     assert owners[name][1:] == ((executor,), (executor,)), name
>>> for invalid in ("", "#", "#0", "#999999", "#851, #851"):
...     try:
...         issue_ids(invalid)
...     except ValueError:
...         continue
...     raise AssertionError(invalid)
>>> rules = {"v1": clocks}
>>> def age(version, record, start, elapsed, units):
...     saved = rules.get(version)
...     if saved is None or record not in saved:
...         return "pending"
...     origin, period = saved[record]
...     if origin != start or period == "Pending classification":
...         return "pending"
...     if period == "No age cleanup":
...         return "retain"
...     count, _, unit = period.partition(" ")
...     if not count.isdigit() or unit != units:
...         return "pending"
...     return "check protection" if elapsed >= int(count) else "retain"
>>> age("v1", "Practice detail", "Personal start", 13, "months"), age("v1", "Practice result", "Personal result", 25, "months")
('retain', 'retain')
>>> age("v1", "Formal detail", "Terminal state", 13, "months"), age("v1", "Formal result", "Final result", 11, "months")
('check protection', 'retain')
>>> for record, origin, months in [("Formal detail", "Terminal state", 12), ("Formal result", "Final result", 24)]:
...     outcomes = [age("v1", record, origin, n, "months") for n in (months - 1, months, months + 1)]
...     assert outcomes == ["retain", "check protection", "check protection"], record
>>> formal = ("Formal result", "Final result", 24, "months")
>>> [age(version, *formal) for version in ("v1", "v2", None)]
['check protection', 'pending', 'pending']
>>> age("v1", "Formal detail", "Final result", 24, "months")
'pending'
>>> age("v1", "Unclassified history", "Insufficient evidence", 25, "months")
'pending'
>>> age("v1", "Unknown class", "Personal start", 25, "months")
'pending'
>>> for record, origin, days in [("Trace", "Terminal state", 90), ("Command receipt", "Terminal state", 30),
...                              ("Guest binding", "Capability or assignment expiry", 30), ("Guest security", "Security event", 90),
...                              ("Accommodation", "Assignment end", 90), ("Offline metadata", "Package expiry", 30),
...                              ("Offline security", "Security event", 90), ("Live event", "Queued time", 90),
...                              ("Delivery trace", "Terminal delivery", 90)]:
...     outcomes = [age("v1", record, origin, n, "days") for n in (days - 1, days, days + 1)]
...     assert outcomes == ["retain", "check protection", "check protection"], record
>>> clocks["Offline payload"], clocks["Temporary recording"], clocks["Personal source"]
(('Package issuance', 'Until expiry'), ('Original upload', '24 hours'), ('Durable delivery', 'No age cleanup'))
>>> clocks["Certificate verification"], clocks["Learning"], clocks["Notice"]
(('Expiry, revocation or supersession', '12 months'), ('Personal Learning activity', 'No age cleanup'), ('Related result or certificate', 'Follows related evidence'))

```

### ERASURE-MATRIX

Anna confirms deletion of all her personal training history. The fixture partitions a
verified inventory for this request only. The inputs are saved facts after authorization,
never a list of record IDs supplied by the caller. Each purpose needs consistent evidence.
An inventory finding such as `UNKNOWN` cannot establish purpose. An unresolved item prevents
a complete result even when all other eligible work has finished.

```pycon
>>> inventory = {"practice": "own training", "active": "own training", "disputed": "own training",
...              "legacy": None, "exam": "assignment", "revision": "shared",
...              "other learner": "other training", "transcript": "own source"}
>>> known = {"own training", "own source", "assignment", "shared", "other training"}
>>> def classify(active, preservation_conflicts, *, account=False, records=inventory, contradictory=()):
...     scope = {"own training", "own source"} if account else {"own training"}
...     eligible, pending, outside = [], [], []
...     for item, purpose in records.items():
...         if item in contradictory or not isinstance(purpose, str) or purpose not in known:
...             pending.append(item)
...         elif purpose not in scope:
...             outside.append(item)
...         elif item in active or item in preservation_conflicts:
...             pending.append(item)
...         else:
...             eligible.append(item)
...     return sorted(eligible), sorted(pending), sorted(outside)
>>> classify({"active"}, {"disputed"})
(['practice'], ['active', 'disputed', 'legacy'], ['exam', 'other learner', 'revision', 'transcript'])
>>> classify(set(), {"disputed"})  # Anna explicitly ended the selected active attempt.
(['active', 'practice'], ['disputed', 'legacy'], ['exam', 'other learner', 'revision', 'transcript'])
>>> classify(set(), set())  # An authorized decision released the hold. Legacy purpose is still unknown.
(['active', 'disputed', 'practice'], ['legacy'], ['exam', 'other learner', 'revision', 'transcript'])
>>> classify(set(), set(), account=True)  # Same facts, separate confirmed account request.
(['active', 'disputed', 'practice', 'transcript'], ['legacy'], ['exam', 'other learner', 'revision'])
>>> mixed = {"missing": None, "blank": "", "legacy": "UNKNOWN", "future": "unclassified-v2",
...          "exam": "assignment", "practice": "own training", "conflict": "own training",
...          "disputed exam": "assignment"}
>>> for account in (False, True):
...     result = classify(set(), set(), account=account, records=mixed, contradictory={"conflict", "disputed exam"})
...     assert result == (["practice"], ["blank", "conflict", "disputed exam", "future", "legacy", "missing"], ["exam"])

```

The three lists mean eligible, pending and outside this request. None reports execution.
For an **account** request, #851 also hands the eligible personal transcript to #844.
The exam, other learner and shared revision remain protected. A routine hold on scheduled
cleanup cannot preserve the entire account. An unverified caller or a caller with authority
in another organization gets no inventory, command receipt or mutation.

Suppose Anna's practice becomes eligible at 10:00 UTC and its actual working deletion
is confirmed at 16:00. Her transcript may still be pending. Each family keeps its own
timestamps, even if a retry or restore occurs a week later.

```pycon
>>> from datetime import datetime, timedelta, timezone
>>> ready = datetime(2026, 12, 1, 10, tzinfo=timezone.utc)
>>> erased = ready.replace(hour=16)
>>> def deadline(record, start):
...     count, unit = clocks[record][1].split()
...     return start + timedelta(**{unit: int(count)})
>>> deadline("Working copies", ready).isoformat(), deadline("Backup copies", erased).isoformat()
('2026-12-02T10:00:00+00:00', '2026-12-31T16:00:00+00:00')
>>> clocks["Working copies"][0], clocks["Backup copies"][0]
('Final authorization and prerequisites', 'Actual working erasure')

```

## Delivery boundaries

### Command and progress

Classification needs no new HTTP route. A user needs a way to erase selected personal
training records or their entire training history and see incomplete progress. #699 handles
core history, #1048 handles Learning and #844 handles eligible personal sources. #851
coordinates account deletion across the applicable families.
For account deletion, #851 must resolve the authenticated subject and applicable
`USER_DELETE` authority. A training request alone never authorizes account deletion.
Family services must expose durable progress internally. Public status access after
account restriction needs an explicit authority decision before exposure. Do not keep a
login active to permit polling. No generic administrator deletion endpoint is required.

For any future HTTP mapping, use authenticated, scoped commands and named asynchronous
receipts. Return only the caller's permitted stage and bounded reasons. Reject invalid input,
deny unauthorized access without revealing records, distinguish changed-input conflicts
from temporary unavailability and document RFC 7807 responses in one OpenAPI group.
The owning API issue must settle paths, permission mapping, statuses and client compatibility
before exposure. Offline deletion is unsupported. On reconnect, recheck authority and
reconcile the original command.

### Proposed additive records

These are logical fields for the owning services to map onto their stores. Reuse existing
authorities and keep content, credentials and contact details out of progress records.

| Record | Identity and minimum facts | Consistency rule |
|---|---|---|
| Request and scope | Installation, authenticated actor scope, operation and command ID. Bind the canonical request fingerprint, policy version and captured manifest reference. | Unique command per scope. Exact retries recover the same operation after current authorization. Changed input conflicts. Never recalculate the scope from a now missing owner. |
| Family work and receipt | Request, family, opaque resource key, exact version or generation and action. Record eligibility time, hold/reference versions, committed outcome, actual erasure time and checkpoint. | One durable outcome per action. Index bounded pending work by family, state and ordered key. Reconcile uncertain commits before retrying the same identity. |
| Hold and quarantine | Protected scope, reason code, owner, review or expiry evidence, version and audit reference. Keep missing provenance or unresolved conflicts distinct from an operator hold. | No guessed backfill. Recheck changed protection before acting. An expired hold cannot clear unrelated quarantine. |
| Replay evidence | Independently durable family, scope, exact affected versions, action, original erasure time, backup deadline and coverage checkpoint. | Preserve the original deadline across retries and replacement backups. Require proof of complete coverage, including when the replay set is empty. |

Each executor first reports bounded dry-run counts by class, action and reason without
mutation. At apply time protect the authoritative ownership, version, dependency and hold
checks through commit. Commit each database action with its progress, receipt and required
audit or roll it back. A competing reference or changed eligibility invalidates the stale
decision. Keep storage calls outside database transactions. Reconcile the exact generation
after an uncertain response before declaring success. A queued handoff alone proves no
physical removal.

| Owner | Proof required in that issue before claiming the outcome |
|---|---|
| [#699](https://github.com/Gegcuk/QuizMaker/issues/699) · Core history | Enumerate the supported family. Compare dry run and committed effects. Race new references and holds. Inject failure after a real write, check rollback from a fresh transaction and retry the original command. Restore pre-deletion attempts, forms and answers without files and replay before reads. |
| [#831](https://github.com/Gegcuk/QuizMaker/issues/831) · Display restrictions | Demonstrate that a display-only action withholds prohibited representations and leaves originals intact. |
| [#832](https://github.com/Gegcuk/QuizMaker/issues/832) · Exceptional originals | Verify operator scope, impact, conflicts and exact generations. Reconcile partial removal across managed copies and replay after restore. |
| [#844](https://github.com/Gegcuk/QuizMaker/issues/844) · Personal sources | Capture ownership before unlinking. Verify database, object and derived-copy outcomes independently, including interrupted work, preserved shared references and restored older content. |
| [#851](https://github.com/Gegcuk/QuizMaker/issues/851) · Account | Prove loss of login access, profile handling and resumable handoffs. A missing family executor leaves that part pending. Include Learning and other enabled families before claiming complete coverage. |
| [#845](https://github.com/Gegcuk/QuizMaker/issues/845) · Recovery design | Use the [server-loss exercise](durability-and-recovery.md#local-exercise) to distinguish verified empty coverage from missing evidence. A selected installation must separately demonstrate recovery, coverage and backup expiration. |

The following issues extend coverage for the indicated families. Each row lists the
direct prerequisites of that implementation. These extensions do not block the matrix
or the initial account command. Account progress stays incomplete for every requested
part that has no verified executor.

| Owner | Requires | Proof before enabling the affected scope |
|---|---|---|
| [#1048](https://github.com/Gegcuk/QuizMaker/issues/1048) · Learning | #664, #840, #841 | Erase eligible personal sessions, reviews, FSRS state, schedules, plans and sets. Replay before any restored read or resume. Preserve other learners and shared content. |
| [#1049](https://github.com/Gegcuk/QuizMaker/issues/1049) · Guest access | #664, #801 | Apply the two A30 clocks independently. A restored binding must never reopen expired or revoked access. |
| [#1050](https://github.com/Gegcuk/QuizMaker/issues/1050) · Accommodations | #565, #640 | Retire eligible grant versions under A31. Restore neither obsolete overlays nor removed reasons. Preserve required timing evidence. |
| [#1051](https://github.com/Gegcuk/QuizMaker/issues/1051) · Offline | #664, #580, #652 | Reconcile payload, issuance, replay sequence and security data after restore. Preserve single use and D08 independently. |
| [#1052](https://github.com/Gegcuk/QuizMaker/issues/1052) · Live | #664, #1007, #658, #657, #1006 | Replay raw event cleanup and separately reconcile the authoritative outcome. Protect released standings from loss or stale replay. |
| [#1053](https://github.com/Gegcuk/QuizMaker/issues/1053) · Notifications | #664, #837, #800 | Prove that Q12 expiry and replay preserve required suppression facts. Never resend to a deleted contact. |
| [#1054](https://github.com/Gegcuk/QuizMaker/issues/1054) · Ungraded activity | #642, #699 | Reconcile participation by saved purpose. Replay before completion reads. Never reconstruct answers for completion-only activity. |
| [#1055](https://github.com/Gegcuk/QuizMaker/issues/1055) · Certificate verification | #664, #635, #558 | Preserve verification across account closure. Reconcile expiry, revocation and supersession before serving restored status. |
| [#1056](https://github.com/Gegcuk/QuizMaker/issues/1056) · Manual grading | #639, #699 | Keep required grade and correction lineage when detail expires. Reconcile removed evidence before restored grading or review. |
| [#1057](https://github.com/Gegcuk/QuizMaker/issues/1057) · Temporary recordings | #664, #1031 | Replay confirmed removals before restored inspection, reuse or accounting. Preserve unresolved work and the original deadline. |
| [#1058](https://github.com/Gegcuk/QuizMaker/issues/1058) · Backup coverage | #845, #699 | Exclude erased data from new backups. Prove removal from older copies by the original deadline and recovery of independent evidence after disk loss. Start with core history. |

On restore, use the [independent coverage rules](durability-and-recovery.md#deletion-coverage).
Keep the affected scope closed to readers until the family executor verifies
independent coverage, replays applicable deletions and checks the restored facts. If evidence
is unavailable, incomplete or unverifiable, keep access closed. For Anna's example, restore a
copy from before 1 December. The practice must stay absent, the protected exam must remain
intact and the original 31 December deadline must survive. Never seed the missing proof
from the lost database or from test memory.

Family owners report counts by family, action and outcome, oldest pending age, overdue
work, holds, classification errors and dry-run versus applied drift. Distinguish committed
working deletion from pending backup removal. Record mandatory scoped audit through #698.
Keep identifiers, raw requests, answers and source content out of logs and metric labels.
Validate the 24-hour target and the 30-day bound on the selected installation before
activation. The examples here prove no storage, transaction or deployment guarantee.
