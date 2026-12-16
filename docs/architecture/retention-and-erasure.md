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
   and unknown ownership require classification. Never reconstruct them from today's defaults.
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
An issue number identifies the feature responsible for the evidence. Only the explicitly
listed executors own deletion and restore for their declared scope.

## Retention matrix

### History and assessment

The [personal practice decision](decision-register.md#initial-practice-history-retention)
of 22 October 2026 supersedes the old age limits for personal history. The formal
[A27](decision-register.md#a27) and [A28](decision-register.md#a28) baseline still
starts at the attempt's terminal state. Keep calendar months distinct from
fixed day counts. Review availability under A25 is a separate decision.

| Record | Data owner and purpose | Start | Period | Action and dependencies | Delivery |
|---|---|---|---|---|---|
| Practice detail | Learner's attempt, policy, form, order and accepted answers for review | Personal start | No age cleanup | Preserve original questions, versions and answers. Erase selected personal history only after confirmation and explicit end of any selected active attempt. | #543, #529, #699 |
| Practice result | Learner's result, grades and review links | Personal result | No age cleanup | Keep full authorized review. Erase with eligible history, without leaving an anonymized training archive. | #603, #555, #556, #699 |
| Formal detail | Assignment participant's non-training attempt, form and answers | Terminal state | 12 months | Keep while active. At term remove eligible detail or irreversibly anonymize under the approved process. Preserve separately required provenance. Account deletion leaves this clock intact. | #534, #543, #699 |
| Formal result | Assignment's final result, grades, corrections and necessary provenance | Final result | 24 months | Preserve version lineage, release evidence and necessary links independently of detail expiry. At term reconcile surviving obligations before cleanup. | #603, #638, #639, #699 |
| Formal identity | Assignment's start-time designation and stable participant ID | Attempt start | Follows formal evidence | Preserve only required attribution and versioned corrections. Exclude contacts, profile and fallback identities. Require current authority for each read. | #621, #534, #699, #851 |
| Certificate verification | Issuer's minimum validity, result binding and succession evidence | Expiry, revocation or supersession | 12 months | Keep throughout validity and the stated period afterwards. Account deletion alone changes neither status nor independently usable verification links. Public status excludes private identity. | #557, #635, #558 |
| Shared content | Author or organization owns immutable quiz, policy, rubric, translation, case, image and scenario versions | Retained dependency | While required | Preserve exact dependencies of other participants, drafts, releases and protected evidence. Archive closed organizations. Ordinary library removal permits no automatic physical purge. | #700, #830, #636, #79 |
| Draft | Participant's restricted work in progress | Saved intent and lifecycle | Follows applicable detail | A19 expiry leaves an unsubmitted draft ungraded. Remove obsolete copies only with exact eligibility and finalization evidence. Keep unresolved proposals distinct from accepted responses. | #628, #834 |
| Ungraded activity | Participant's completion and any explicitly retained answers | Saved participation policy | Follows classified purpose | Preserve completion separately. In completion-only mode never retain answer text. Never infer a grade or training purpose from this mode. | #567, #642, #695 |
| Learning | Learner's sessions, forms, review history, schedules, plans and sets | Personal Learning activity | No age cleanup | Preserve prior cycles. Inventory this family separately for scoped erasure. Do not import or reset unexpected legacy repetitions. | #578, #650, #839–#841, #851 |
| Unclassified history | Custodian of legacy attempts, sentinel subjects or ambiguous links | Insufficient evidence | Pending classification | Reconcile provenance first. Preserve existing access rules. An inventory finding confers no deletion authority. | #608, #699 |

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

| Record | Data owner and purpose | Start | Period | Action and dependencies | Delivery |
|---|---|---|---|---|---|
| Trace | Execution service's ordered dispute evidence | Terminal state | 90 days | Keep bounded events, sequence, references and reasons. Retire eligible events without losing the form, stream identity or result linkage. Never copy answers. | #538, #540, #699 |
| Command receipt | Attempt service's actor-scoped retry acknowledgement | Terminal state | 30 days | Keep while nonterminal. At the boundary a retained receipt returns `EXPIRED`. Purge eligible receipts and dependent acknowledgements without removing accepted answers or natural uniqueness. | #599, #907, #699 |
| Guest binding | Capability issuer's minimal guest display and subject binding | Capability or assignment expiry | 30 days | Remove eligible bindings separately from results. Preserve only scoped references and fingerprints, never raw capabilities. | #611, #624, #625 |
| Guest security | Security owner's issue, exchange, use, revocation and abuse evidence | Security event | 90 days | Retire bounded evidence independently of binding expiry. Keep verified contact evidence under its own approved purpose only. | #611, #801 |
| Accommodation | Assignment's grant version, code, scope, actor and operational reason | Assignment end | 90 days | Keep during assignment and through this window. Exclude medical documents and free-text rationale. Preserve independently required audit. | #563, #565, #640 |
| Offline payload | Participant's encrypted working package | Package issuance | Until expiry | Deny at expiry even before maintenance. Revocation discards bytes. Neither event grants a second issuance. | #580, #651 |
| Offline metadata | Issuer's detailed issuance evidence and replay sequence | Package expiry | 30 days | Purge eligible metadata and dependent sequence bindings. The single-use marker follows the attempt and canonical receipts follow D08. | #580, #581, #652 |
| Offline security | Security owner's bounded package and replay evidence | Security event | 90 days | Retire separately from payload and sequence facts. Never retain plaintext responses as diagnostics. | #579, #691 |
| Live event | Live service's raw round outbox event | Queued time | 90 days | Require dispatcher acknowledgement and no outstanding claim, unresolved handoff, quarantine or active session hold. Revisit blocked events. | #587, #1007 |
| Live outcome | Session's authoritative rounds, responses, scores and released standings | Saved outcome purpose | Follows applicable result class | Keep authoritative facts independent of raw delivery and cursor expiry. Classify purpose before applying a result period. | #586, #656, #658 |
| Notice | Recipient's in-app result or certificate history | Related result or certificate | Follows related evidence | Retire with that evidence. Preserve separate notice identities and applicable audit. | #837, #800 |
| Delivery trace | Notification service's detailed delivery evidence | Terminal delivery | 90 days | Expire diagnostic detail. Preserve minimal cancellation, deduplication and uncertain-outcome facts while needed to prevent unsafe resends. Remove deleted-account contacts. | #800, #851 |
| Execution audit | Installation's mandatory action and sensitive-access facts | Recorded action | Source policy cutoff | Respect the saved policy version and `retained_until`. Export does not shorten or renew retention. Keep required linkage without copying content. | #698, #699 |

### Sources, accounts and recovery

The [recording decisions](decision-register.md#recording-intake-contract) distinguish
the original upload from the [durable personal source](decision-register.md#personal-source-retention).
Follow [Q63–Q66](decision-register.md#exceptional-material-and-backup-lifecycle) and
[Q69–Q71](decision-register.md#historical-original-erasure-approved) for exceptional
material, working copies and backups.

| Record | Data owner and purpose | Start | Period | Action and dependencies | Delivery |
|---|---|---|---|---|---|
| Temporary recording | Uploader's original for inspection and transcription | Original upload | 24 hours | Expire unconfirmed originals. Definitive technical failure uses the remaining window. Final cancellation, confirmed invalidity or durable delivery permits removal once recovery allows. Protect running and unresolved work. | #1030, #1031, #846 |
| Personal source | Owner's retained document, paid transcript and derived personal representations | Durable delivery | No age cleanup | Authorized owner or account deletion covers eligible copies. Preserve independent formal and shared evidence. Unknown ownership stays pending. | #844, #846 |
| Historical original | Custodian of the exact published generation and managed representations | Confirmed exceptional ground | Until authorized erasure | Restrict prohibited display first. Verify scope, impact and authority for physical erasure separately. Mark lost material explicitly. Preserve independent answers, grades and certificates. | #830, #831, #832 |
| Account | Account holder's profile, contact and login data | Confirmed account deletion | Scoped execution | Establish the manifest before identity loss. Disable access, process profile and authentication scope, track family outcomes. Preserve separately required financial and audit facts without keeping login access. | #851 |
| Working copies | Authorized personal history, personal sources or exceptional originals | Final authorization and prerequisites | 24 hours | Target per eligible part with no extra grace period. Keep actual completion time and report incomplete or overdue work. | #699, #844, #832 |
| Backup copies | Installation's recoverable copies of erased data | Actual working erasure | 30 days | Exclude erased data from new usable backups. Verify removal from older backups by the deadline. Block restored access pending complete replay. | #699, #832, #844, #845 |
| Deletion evidence | Family custodian's minimal independent proof of scope, action and time | Committed erasure | While needed for replay and audit | Preserve verified coverage of restorable copies and required audit facts. Never put erased values in the proof. Losing the working database must not destroy the only copy. | #699, #832, #844, #845 |

For historical originals, a scoped platform operator needs a dedicated display grant and a
recorded ground to restrict display. Physical erasure requires its own grant, dependency
preview, admissibility check, explicit confirmation and recorded outcome. Confirmed exposure
of others' personal data or secrets can qualify even with historical references. For a rights
dispute, verify that retaining the original is prohibited. A display restriction alone leaves
the bytes intact. Include affected thumbnails and extracts in the verified scope. Never
substitute a newer image or claim recall of copies outside platform control.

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

### RETENTION-MATRIX

The fixture uses completed months or days since the named event. Anna's personal practice
and her exam have known, distinct launch contexts. The exam reached a terminal state
13 months ago and its result became final 11 months ago. No organization override applies.

```pycon
>>> from pathlib import Path
>>> source = Path("docs/architecture/retention-and-erasure.md").read_text(encoding="utf-8")
>>> matrix = source.split("## Retention matrix", 1)[1].split("## What the current stores prove", 1)[0]
>>> rows = [line.strip("|").split("|") for line in matrix.splitlines()
...         if line.startswith("| ") and not line.startswith("| Record |")]
>>> clocks = {name.strip(): (start.strip(), period.strip()) for name, owner, start, period, action, delivery in rows}
>>> len(clocks) == len(rows) == 31 and all(all(cell.strip() for cell in row) and "#" in row[-1] for row in rows)
True
>>> def age(record, start, elapsed, units):
...     origin, period = clocks.get(record, (None, None))
...     if origin != start or period == "Pending classification":
...         return "pending"
...     if period == "No age cleanup":
...         return "retain"
...     count, _, unit = period.partition(" ")
...     if not count.isdigit() or unit != units:
...         return "pending"
...     return "check protection" if elapsed >= int(count) else "retain"
>>> age("Practice detail", "Personal start", 13, "months"), age("Practice result", "Personal result", 25, "months")
('retain', 'retain')
>>> age("Formal detail", "Terminal state", 13, "months"), age("Formal result", "Final result", 11, "months")
('check protection', 'retain')
>>> for record, origin, months in [("Formal detail", "Terminal state", 12), ("Formal result", "Final result", 24)]:
...     outcomes = [age(record, origin, n, "months") for n in (months - 1, months, months + 1)]
...     assert outcomes == ["retain", "check protection", "check protection"], record
>>> age("Formal result", "Final result", 24, "months"), age("Formal detail", "Final result", 24, "months")
('check protection', 'pending')
>>> age("Unclassified history", "Insufficient evidence", 25, "months"), age("Unknown version", "Personal start", 25, "months")
('pending', 'pending')
>>> for record, origin, days in [("Trace", "Terminal state", 90), ("Command receipt", "Terminal state", 30),
...                              ("Guest binding", "Capability or assignment expiry", 30), ("Guest security", "Security event", 90),
...                              ("Accommodation", "Assignment end", 90), ("Offline metadata", "Package expiry", 30),
...                              ("Offline security", "Security event", 90), ("Live event", "Queued time", 90),
...                              ("Delivery trace", "Terminal delivery", 90)]:
...     outcomes = [age(record, origin, n, "days") for n in (days - 1, days, days + 1)]
...     assert outcomes == ["retain", "check protection", "check protection"], record
>>> clocks["Offline payload"], clocks["Temporary recording"], clocks["Personal source"]
(('Package issuance', 'Until expiry'), ('Original upload', '24 hours'), ('Durable delivery', 'No age cleanup'))
>>> clocks["Certificate verification"], clocks["Learning"], clocks["Notice"]
(('Expiry, revocation or supersession', '12 months'), ('Personal Learning activity', 'No age cleanup'), ('Related result or certificate', 'Follows related evidence'))

```

### ERASURE-MATRIX

Anna confirms deletion of all her personal training history. The fixture partitions a
verified inventory for this request only. The inputs are saved facts after authorization,
never a list of record IDs supplied by the caller.

```pycon
>>> inventory = {"practice": "own training", "active": "own training", "disputed": "own training",
...              "legacy": None, "exam": "assignment", "revision": "shared",
...              "other learner": "other training", "transcript": "own source"}
>>> def classify(active, preservation_conflicts, *, account=False):
...     scope = {"own training", "own source"} if account else {"own training"}
...     selected = {item for item, purpose in inventory.items() if purpose in scope}
...     unknown = {item for item, purpose in inventory.items() if purpose is None}
...     pending = unknown | (selected & (active | preservation_conflicts))
...     eligible = selected - pending
...     return sorted(eligible), sorted(pending), sorted(inventory.keys() - eligible - pending)
>>> classify({"active"}, {"disputed"})
(['practice'], ['active', 'disputed', 'legacy'], ['exam', 'other learner', 'revision', 'transcript'])
>>> classify(set(), {"disputed"})  # Anna explicitly ended the selected active attempt.
(['active', 'practice'], ['disputed', 'legacy'], ['exam', 'other learner', 'revision', 'transcript'])
>>> classify(set(), set())  # An authorized decision released the hold. Legacy purpose is still unknown.
(['active', 'disputed', 'practice'], ['legacy'], ['exam', 'other learner', 'revision', 'transcript'])
>>> classify(set(), set(), account=True)  # Same facts, separate confirmed account request.
(['active', 'disputed', 'practice', 'transcript'], ['legacy'], ['exam', 'other learner', 'revision'])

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
training records or their entire training history and see incomplete progress. The core
operation belongs to #699, personal sources to #844 and account coordination to #851.
For account deletion, #851 must resolve the authenticated subject and applicable
`USER_DELETE` authority. A training request alone never authorizes account deletion.
The family services must expose durable progress internally. Public status access after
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
| [#845](https://github.com/Gegcuk/QuizMaker/issues/845) · Recovery design | Specify independent survival of deletion facts after server and disk loss. A selected installation must separately demonstrate recovery, coverage and backup expiration. |

On restore, keep the affected scope closed to readers until the family executor verifies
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
