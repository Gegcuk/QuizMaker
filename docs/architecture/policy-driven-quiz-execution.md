# Policy-Driven Quiz Execution Architecture

## Public personal practice (#609)

`POST /api/v2/attempts/quizzes/{quizId}` takes an `Idempotency-Key`, `quizRevisionId`
and `publicationVersion`. Send the revision and version returned by publication.
The authenticated actor needs current `ATTEMPT_CREATE` and ownership or full
question and answer editing authority for the quiz. Take-only access and metadata
editing do not qualify. The server fixes `FREE_PRACTICE/v1` to an untimed `ALL`
form with `ALL_AT_ONCE`, free navigation and the five initial families
`MCQ_SINGLE`, `MCQ_MULTI`, `TRUE_FALSE`, `FILL_GAP` and `ORDERING`.

An eligible publication has a complete set of immutable #701 response and scoring
bindings. The publication API saves the source revision. The publisher-owned
`PublishedQuestionContractService` prepares those bindings separately. The start
uses the existing shared binding read and returns `503 START_CONTRACT_UNAVAILABLE`
for an unprepared revision. Prepare and verify bindings for the intended scope
before exposing the public start to clients. Full editors consume the same prepared
revision under their current practice authority.

The published revision precondition applies to fresh starts. An identical replay
checks current access and returns the original receipt after republication or a
pause. Changed input for that key conflicts. Reconcile an uncertain start with the
same request and key and read the returned attempt using the v2 participant view.
A v2 acknowledgement belongs to v2 for its lifetime. Existing v1 clients keep
their current requests, responses and legacy engine. Cross-engine routing is #703.

V195 marks the public start binding in the same READ COMMITTED transaction as
the form, lifecycle, trace and receipt. Existing bindings and previous writers have
the false default. The periodic processor discovers marked committed submission
intents. Each grade and immediate release uses its existing independent transaction
and canonical submission identity. The real intent lock is acquired without waiting
behind a different processor. Before publishing, the worker takes shared locks on
the saved participant's current `ATTEMPT_READ` and owner/full-editor authority for
the exact quiz, even when replaying an existing release. Publication and its event
commit under those locks. If authority is missing, the calculated grade stays pending
and a later poll can release it after access is restored.

Each scan captures the greatest pending creation-time and submission-ID pair at
its start. The scan advances past busy or failed records within that bound and starts
again at the head after the bound is reached or exhausted. New tail work cannot
delay a retry indefinitely. A restart can begin at the head because both writers
reconcile immutable output. A committed grade with no release is still discoverable.
Flat practice shows per-item feedback on confirmed acceptance and the final total
after committed release. The scheduler processes the saved flat public binding and
prepared section starts. Internal, assignment and guest starts stay outside its scope.

Keep `quizmaker.attempts.practice-flow-enabled` off until first-launch evidence is
approved. Enabling it requires the flat-delivery, participant-view, response-acceptance,
response-batch, practice-feedback and submission adapter flags to use the literal
`true` accepted by their controller conditions, and explicit
`quizmaker.attempts.practice-result-batch-size` (1–100) and
`quizmaker.attempts.practice-result-poll-delay` (positive ISO-8601 duration).
`quizmaker.attempts.practice-start-enabled` separately opens fresh starts.
To pause after accepting public attempts, set only the start switch to false.
Keep reads, answers, completion and result processing available. A fresh authorized
start returns `503 TARGET_EXECUTION_TEMPORARILY_PAUSED` with `Retry-After: 900`;
exact committed starts remain recoverable.
Retain V195 and use forward recovery for already accepted work.

Observe `quizmaker.attempt.start`, `quizmaker.practice.result.work`,
`quizmaker.practice.result.pending.age`, `quizmaker.result.automatic`, and
`quizmaker.result.release.lag` by their bounded version, operation and outcome tags.
Check the actual pool, connection timeout, OSIV, isolation and shared v1/v2 load.
The batch caps processed submissions per poll. The pending query can examine
historical intents when work is sparse, so measure examined rows at representative
history sizes alongside release lag. Initial observation and escalation targets
require approval after local measurements. Follow the approved R09 incident pause
and guarded resumption rules in #688/#703. Client opt-in uses the explicit v2 path
and the `attempts-v2` group in `/api/v1/api-summary`.

### Prepared sectioned starts (#1079)

The same authenticated v2 start can use one server-prepared sectioned publication.
Configure `quizmaker.attempts.sectioned-start` with `quiz-id`, `flat-revision-id`,
`publication-version`, `structured-revision-id`, and `section-policy-id`. Prepare
the author-published format-2 or format-3 revision, its exact #696 policy and its
immutable question contract bindings before enabling fresh starts. This launch
uses the saved `ALL` selection in authored section order and the five supported
practice families. It preserves atomic case membership and the saved timing,
navigation, disclosure and completion settings without moving the flat head.
The prepared structure must contain the same immutable question revisions as its
configured base publication.

The client sends the structured `quizRevisionId` and configured base
`publicationVersion` with the usual `Idempotency-Key`. The fresh command requires
the current base publication and current #609 launch authority. It records the
policy snapshot, structured form, participant, lifecycle, start trace, allowance,
and any initial clock in the receipt owner's writable READ_COMMITTED transaction.
Both the form and any timer roll back with the receipt. The initial section
version is zero. The clock uses the persisted start instant and the earlier
applicable deadline. An untimed section gains no section clock.

Fresh starts require the progress, navigation, and participant-view controllers.
Their flags must equal `true`, ignoring case, as in the controllers' activation
conditions. Before creating the form, the service checks the published case-text
bindings for every selected section in batches. A missing binding returns
`503 START_MATERIAL_UNAVAILABLE` and rolls back the start. After the binding is
restored, the same key and body can start with the full configured time.

V198 keeps the section allowance scope and committed-start evidence separate from
the flat publication ledger. Its scope is the authenticated participant, exact
structured revision and expected base publication version. An active flat attempt
and an active sectioned attempt may coexist for the same participant. An additional
fresh start in the same section scope must satisfy its saved active-attempt,
limit and cooldown rules. The migration adds the section start tables without
backfill.
The start takes a participant-and-structured-revision guard before reserving
the command receipt. A waiting duplicate stays out of the receipt key range used
by independent participants.

The acknowledgement adds `sectionProgressUrl` for a committed structured form.
Read that resource for live state and any `sectionTiming.serverTime` and
`effectiveDeadline`. A separate `deliverNextAttemptItem` request with section and
navigation versions of zero opens the first permitted content. The start, replay
and progress responses contain no question or case content. A request at the
saved deadline cannot deliver expired content. Recover an uncertain response by
repeating the original key and body. Current authority is checked before replay.

`sectioned-start.enabled` defaults to false and only controls fresh sectioned
starts. The shared practice route and start gates still apply. Enable the
participant view, navigation and section commands to allow a new sectioned attempt.
Pause by setting `sectioned-start.enabled=false` while keeping the participant
routes and both workers available. A configured paused start returns
`503 TARGET_EXECUTION_TEMPORARILY_PAUSED`. A committed retry uses the captured
form even after the configured publication changes.

### Prepared sectioned attempt conformance (#711)

The initial online fixture uses immutable answers, binary scoring and a saved
total-score release after completion. Fresh starts require section progress,
navigation, participant details, response and submission controllers, the shared
practice result processor and `quizmaker.attempt-expiry.enabled=true`. Keep the
expiry poll delay and batch size explicitly configured. Route and worker flags
use the same literal-true checks as Spring. Exercise both confirmed completion
and expiry on the prepared publication before enabling new sectioned starts.

The existing response command accepts the current delivered item in an open
section at server receipt time. It writes the canonical accepted response,
lifecycle state, trace and command acknowledgement together. An identical
command can recover its original acceptance after section closure if the
participant still has permission. Fresh commands still require the current
clock, section and delivery evidence. The first public fixture does not publish
item-level feedback or completed review.

The shared processor discovers committed terminal intents through the saved
flat public marker or the prepared section start binding. The claimant verifies
the participant and exact revision and form before using the canonical grading
and immediate release transactions. The read path rechecks current RESULT
authority and the saved release. Participant details expose only the permitted
total on a section attempt. They do not disclose the question bank or case
passages through terminal result reads. The start switch does not affect
processing or reads for previously accepted attempts.

Before enabling the prepared publication in an environment, verify the effective
route and worker settings, the exact published revision, its policy and
question bindings, both terminal outcomes, and read access through the real
client. Check pending result age, expiry lag and scan cost at representative
history sizes. Pause only fresh section starts if the rollout needs to stop
while accepted attempts drain.

## Captured practice language (#95)

The trusted caller supplies the author's allowed ISO 639-1 languages and mixed-language
and switching rules for an authenticated, flat, untimed `ALL` practice start. Preview
uses the current immutable publication and the latest saved author version for each
question and language. A newer incomplete version makes that question unavailable in
the requested language for new attempts. The internal completeness result identifies
the exact missing version and manifest keys. The participant warning uses counts only.
Switching defaults on for practice and off for formal examinations. The same policy
resolves explicit author overrides for either mode. Text-graded `OPEN` and `FILL_GAP` questions stay
entirely in the original language when mixed practice is permitted. A mixed choice
contains both translated and original questions. An original-only form has its existing
start path. HOTSPOT still requires the participant delivery capability for that family.

The caller presents the mixed-language warning before forwarding the preview fingerprint
to `startTranslated`. The fingerprint covers version metadata and settings. A fresh start
rechecks them before writing and rejects a changed preview. V141 captures the permitted
languages and each exact revision/version pair with the form and the existing start
receipt in one READ COMMITTED transaction. An explicit original-language binding is
distinct from missing evidence. Exact start replay returns the committed result under
current access. Legacy and original-only attempts have no language capture.

The internal switch command rechecks participant access, command permission and disclosure
under the existing attempt lifecycle lock. It appends the language selection and its
command UUID together. The command's expected language version is independent of the
execution version. An exact retry returns its original acknowledgement. The lifecycle
lock and nested current-access checks preserve the retryable deadlock outcome, including
when the command checks access to a published review.
The canonical attempt and flat-form reads use the same captured language and original-language
item markers. They apply the captured text only to visible items. The attempt review
translates explanations only after authorized release. Form and option IDs, order, grading,
and current media and release rules still come from the original attempt.
Reads load the exact captured material for the
visible items in one batch. Missing or inconsistent evidence fails closed.

Public practice start/routing remains owned by #609. The formal #668 and section #711
integrations must prove their respective real allowance, delivery and locking contracts
before exposing translated variants. Text-graded translation requires a separate
answer evaluation contract. The V141 schema is additive and supports a forward fix
after translated attempts exist.

## Author-managed question translations (#94)

The author API in the `questions` OpenAPI group stores translation versions against one
question revision from an immutable quiz publication. The active recorded question-source
owner needs current `QUESTION_UPDATE` for the manifest, language list, exact-version reads,
new versions and exact retries. Quiz ownership, question reuse and moderation do not confer
translation authority. Missing evidence and inaccessible resources share the same `404`.

The versioned manifest identifies authored text, present hints and explanations, option and
region text by immutable ID, and type-specific text such as an OPEN model answer or FILL_GAP
template and gap answers. A translation can reorder gap markers in its text while preserving
their identities and multiplicities. The original content, identities, answer keys, grading
rules and media references remain authoritative. Only the author contract can read manifest
material. An image-only item retains its immutable ID and media reference and contributes
no textual field to the manifest. A submitted field must have a valid manifest key and
bounded text. FILL_GAP markers match by numeric ID and multiplicity. A complete translation
with a bank preserves each gap answer's original option UUID. The translated answer and that
option's translated label match after trimming and `Locale.ROOT` case normalization, which
also applies to bank validation. An ambiguous source answer-to-option match prevents
completion. Omission produces a valid saved `INCOMPLETE` version with the missing keys.
`COMPLETE` describes the manifest for one question revision, not the eligibility of a whole
quiz or attempt.

V140 adds an independent translation stream per source revision and an insert-only version
record per write. A write owns a READ COMMITTED transaction. A stream lock serializes advances
without upgrading source locks. The saved version also records command identity. A retry of
the same language, expected version and ordered fields returns the original acknowledgement
even after a later version. Stale versions and changed command reuse return a conflict.
No existing data is rewritten or backfilled. Retain V140 on application rollback; correct
persisted data through a forward fix. Existing v1 and v2 attempt behavior stays unchanged.

#95 owns participant authorization, language selection and binding exact translation versions
to attempts. Formal and section translation require their named integration fixtures. Author
completeness alone does not prove scoring or content equivalence across languages.

## Initial durable result events (#837)

`ImmediateResultReleaseService` now writes one `RESULT_OPENED` notification reference in its
existing independent RC transaction, after the authoritative release and trace writes. All
three commit or roll back together. The notification ID reuses the release/trace ID; immutable
result identity and source version are retained. The existing release replay does not insert an
event. This is the owner-approved new-release-only boundary, with no historical backfill.

V117 stores insert-only reference envelopes with a semantic source uniqueness constraint and
foreign keys to retained release/result evidence. Its initial schema/adapter accepts only the
real immediate producer and excludes scheduled bindings. It contains no raw score, response,
question/document content, contacts or reason text. The source's verified category allow-list
is narrowed to TOTAL_SCORE/PASS_FAIL metadata; practice does not acquire a PASS_FAIL grant.
Source/repository failures are sanitized before nested transaction interceptors can log them.
The bounded event counter counts acknowledged new commits, not replay or external delivery.

`ResultNotificationEventReader` is a trusted internal, checked RC boundary with bounded keyset
pages. A page cursor continues one scan; it is not a commit high-water mark. UUID ordering does
not imply transaction commit order, so later scans restart at the beginning and #800 must retain
its own per-event processing/dedup state. Reads/scan completion neither acknowledge nor delete
events. The reader has no participant HTTP route; possession of a reference grants no access.
The consumer must resolve the current recipient and release/access eligibility before delivery.

Pure typed classification preserves distinct visible score changes, validity/pass-fail changes,
certificate issuance/replacement/revocation and verified reason clarification. Hidden/internal-only
changes, unchanged visible totals and ordinary certificate expiry produce no corresponding event.
These conditional contracts contain references rather than private reason text; source owners
must supply real verified immutable versions. The initial JDBC writer rejects those additional
kinds until their real source integrations are implemented. Prepared classifier inputs prove no
correction, certificate transition, notification display or email delivery.

The real MySQL #556 tests prove source/event rollback, lost commit acknowledgement, stable replay,
same-revision participant independence, immutable references across later real publication/results,
and bounded scalar SQL. Later publication/result fixtures are not #550 correction evidence.
#633/#634, #550, #557/#635 and deferred #639 retain their individual integration gates; #800 owns
delivery. Legacy v1, public activation, operational retry policy and source retention are unchanged.
Retain V117 on application rollback and forward-fix; no automatic cleanup or provider call is added.

## Result notification delivery (#800)

The internal notice consumer uses the released result reference and saved attempt subject.
It checks current participant access before creating or returning a notice. The notice and
processing receipt commit together, with one durable identity per event. Reprocessing preserves
read state. First opening creates an in-app notice only. The consumer can process bounded pages.
A new sweep starts again without treating the previous cursor as a commit high-water mark.
The creation counter records each committed notice, including notices written during mail
handoff catch-up. Replays and rolled-back writes do not increase it.

Email preferences for score changes and certificate notices are independent and initially off.
Each visible change keeps its own in-app notice. Before handing off a score email, the worker
reads the authoritative current score and release state in the handoff decision transaction.
The source must stabilize that version and its disclosure through the decision. The worker can
catch up from the persisted delivery version through the authoritative version by applying
committed score changes in order. This preserves extensions contributed by intervening
corrections, even if the latest correction is outside the original retry window. Normal event
intake uses the same ordered writer, so delivery order cannot depend on which event arrived
first. A full prefix is persisted without sending until the requested version is reached.
An incomplete source read or outage leaves the work due.

An unsent automatic reservation belongs to the same logical delivery as a pending retry.
Consolidation keeps the next due time and extends an active deadline only to seven days from
the newer correction when that is later. The previous reservation retains its original event
and ends before handoff. The next reservation captures the newer event. Work already handed
off or reserved for a manual attempt retains its own delivery identity.

A committed reservation is eligible for local recovery and cannot be reconciled with the
provider. In a fresh transaction the worker revalidates current recipient access, current
delivery content, opt-in, and the authoritative score. It commits the handoff decision
before making the synchronous provider call. A failure before that decision leaves the same
reservation due. A failure after it may leave acceptance unknown, which requires provider
evidence before another attempt. Confirmed non-acceptance must rule out late acceptance of
that claim.

One MySQL coordination lock for the recipient and channel orders preference updates, commits
of newer email-bearing notices, and provider handoff. An opt-out or newer queued score committed
before handoff prevents the older reservation from sending. A newer score also prevents
retries of an older uncertain handoff after confirmed non-acceptance. Provider calls use a
bounded synchronous adapter and run outside the domain transaction. The coordination connection
stays held during the call and the short outcome transaction. A future runtime worker must
size concurrency together with its connection pool.
Invalid content terminates the affected delivery without occupying future due pages. Before
sending a revocation email, the worker also checks the source for an applicable committed
clarification, including an unconsumed one. A verified clarification cancels the unsent
fallback and queues its own email under the current opt-in. Both in-app notices and the
original read state are preserved. An unavailable clarification read leaves the reservation
due without sending the fallback. A temporarily unavailable delivery before provider handoff
yields its persisted queue position to work already due, including work in the same channel.
Its original claim, retry time and deadline are preserved across restart. A temporary retention
or restore restriction may defer queue position without granting permission to reserve or send.
Each sweep makes at most one bounded refill for unused slots and excludes rows already visited. A provider call
still consumes its slot if recording the outcome fails.
Both queue selections skip mail, preference and handoff rows locked by another transaction.
Automatic dispatch rechecks those locks without waiting at reservation and handoff. An
opt-out that starts after selection can also free a slot without moving the locked delivery.
At sweep start the worker samples the oldest overdue pending work or committed reservation
per channel. The `quizmaker.result.notice.mail.oldest.due` timer measures how long it has
waited past its scheduled time and records zero when the channel has no due work.

One manual attempt is available after temporary failures exhaust automatic retries. The caller
needs RESULT_NOTICE_MAIL_RETRY and an explicit operator grant for the notice's quiz. No existing
role is granted this permission by the migration. The manual allowance and audit fact commit
before provider handoff, and the same delivery cannot gain another allowance through replay.
Opt-out cancels pending work and prevents an uncertain handoff from producing further retries.
V152 records the time and outcome of each claim separately. V153 also captures the event,
source version and handoff time so consolidation cannot change the history of a prior claim.
Bounded cleanup removes diagnostics 90 days after delivery completion and keeps minimal
deduplication, cancellation and manual-attempt facts. Older ambiguous claims are retained
as unknown. The migration fills event identity only where the original binding is available.

The notification tables retain references and delivery metadata. They do not copy scores, addresses,
email bodies or reason text. Current approved content is projected through the authoritative
source at read or dispatch. Clarification retains its own notice and preserves the original.
The first-release sources are immediate practice release and the internal manual and scheduled
writers described below. Score and certificate producer integration, a provider capable of
authoritative reconciliation, scheduling and participant HTTP/UI activation retain their own gates.

### Formal first-release notification integration (#1069)

Manual release records `RESULT_OPENED` with its release, trace, receipt and audit. Scheduled
release records the same event with its release, trace and work completion. An event failure
rolls back those writes. Existing release replay reconciles the same release ID without writing
a second event. The notice consumer processes committed events in its own transaction and can
retry delivery without changing the release. Receipt deduplication preserves the participant's
read state. First availability emits one in-app notice without a mail reservation, regardless
of score-change and certificate preferences.

V191 preserves the event envelope, keys and historical immediate-release masks. The source mode
selects the matching manual receipt or completed scheduled work and its exact captured rule.
Notification reads require the same release trace as the result projection. The formal writer
also verifies that trace before recording the event. The writer and reader use only the rule's
`TOTAL_SCORE` and `PASS_FAIL` references, including
pass/fail alone or an empty set. The event contains no score values, and the notice contains a
link subject to current participant access. The existing internal result-access path and the
authenticated participant saved on the attempt govern notice eligibility. Formal roster access
and its matching result-link authorization need proof in the real #1066/#668 composition.

Deploy V191 and compatible readers before activating formal writers or their callers. Previous
immediate writers can keep using the column default during the transition. Readers predating V191
cannot read the new narrower masks, so retain the expanded schema and forward-fix after formal
writes. Earlier releases remain historical facts with no synthetic notices. Public activation also
requires the scoped manual grant, the verified publication/start binding, scheduled registration
and polling, and participant HTTP/UI integration.

The worker first selects a keyset page of event identities, then consumes each in its own
transaction. A corrupt event reports `INVALID_EVIDENCE` and remains unacknowledged. A temporary
failure reports `UNAVAILABLE`. Other events on the page can commit, and the next pass can retry
unacknowledged events. Direct consumption and participant reads continue to verify the event.

`quizmaker.result.notification.written` counts acknowledged new event commits by release mode.
`quizmaker.result.notification.consume` counts processing outcomes by mode, and
`quizmaker.result.notification.consumption.lag` measures time from publication to the first
committed notice. `quizmaker.result.notification.pending` samples unacknowledged outbox rows by
mode when processing the first page of a pass. It includes rows still inaccessible or corrupt
and retains the previous sample on a failed refresh. The refresh performs one grouped read of
outbox and receipt metadata per pass. Meters carry no event, result or participant identifiers.


## Result notification retention and recovery (#1053)

The internal retention service uses Q12 for notification evidence. Preview reads a bounded
recipient page in delivery-ID order. It shows at most the next removable diagnostic record
for each delivery. Continue with the returned cursor and revisit the recipient on a later
pass. A separate scoped command can retire a notice whose exact result or certificate has
been approved for erasure, or suppress a recipient with confirmed account erasure evidence.
The caller provides the immutable target and a stable command ID. The authority adapter
checks installation, organization where applicable, exact recipient, policy version and
current protections. It owns positive proof of purpose and retains those checks through
commit. Unknown evidence and holds leave working removal pending. In a preservation conflict
the authority also withholds display and sending. A scheduling hold alone leaves access
under its ordinary rules and cannot undo already committed erasure.

Once a delivery has been terminal for 90 days, the service can retire resolved claim
diagnostics and then clear disposable timestamps. It retains the notice while its source
permits access, along with receipts, manual-attempt evidence, and unresolved provider
claims. Retiring a notice removes its read timestamp and suppresses its display, intake
and dispatch. The remaining references support deduplication and delivery reconciliation.
A permanently suppressed delivery with no handoff in progress closes as cancelled. A
committed reservation can close with its claim only when durable facts prove handoff
has not started. A delivery already sending or with an unknown outcome stays protected
until reconciliation. Cancellation uses the original suppression time for an open delivery
and preserves an existing completion time. A recipient command closes the first bounded
delivery page with the suppression. Reuse that committed removal command with
`closeSuppressed` from a null cursor and follow the returned delivery cursor to finish
the recipient's remaining pages. Each page rechecks authority and uses the persisted
suppression to decide eligibility. Notification storage
has no copied contact address to erase. Account/profile erasure obtains and supplies the
confirmed scope under #851. An unresolved handoff may still be reconciled by claim ID;
it cannot cause a new send to a suppressed recipient.

Removal takes the existing channel locks before the recipient lock. The notification
effect, immutable working record and mandatory execution audit commit together. An identical
command returns its original outcome. A changed target under the same command ID conflicts.
Audit and history contain identity and timing evidence for the action, without delivery
text or contact data.

The V215 journal is part of the working database transaction. The installation must
independently retain committed changes and authenticate their ordered coverage. Before
restoring access, configure `quizmaker.result-notices.retention-managed=true`, supply
`ResultNoticeRetentionAuthority` and `ResultNoticeRestoreControl`, and keep writers fenced
while importing the snapshot. The control must account for the complete affected recipient
scope and declare unknown or incompletely classified scopes unavailable. Its window binds
the installation, exact scope, snapshot, lineage, restore identity and authenticated
commit history. Missing context or a gap keeps notification reads, intake and provider
handoff closed for that scope. A verified empty window still needs a committed checkpoint.
A completed erasure window allows permitted in-app reads and provider status lookups for
existing handoffs. Mail intake, reservation and handoff also require independent evidence
that delivery, intake and single-use manual retry receipts for that same restore window
have been reconciled. A mail item pending in the snapshot can already have been accepted
by the provider. Empty or unrelated erasure history does not verify that outcome. Fence
changes to delivery evidence against handoff.

Replay checks the exact stored reference and version. Positive evidence of absence
describes the original snapshot. If delivery reconciliation reconstructs the precise
diagnostic record, replay can remove it after checking the current binding and completion
time. A missing claim can belong to a delivery that was still pending in the snapshot.
Diagnostic replay normally requires a terminal parent at the captured version and completion time.
An `EXHAUSTED` delivery with an unused manual retry requires independent confirmation of
the exact window's delivery state and retry receipts before replay can proceed. Replay
preserves the terminal state and any existing retry receipt. An authorized operator may
use the remaining attempt after recovery. If the delivery completed again after the erasure,
independently attest the committed successor for that precise erasure and restore window.
Replay checks available successor evidence first, even if the row still has the historical
completion time. It verifies the successor's identity, version, completion time and current
diagnostic metadata. It can remove the original resolved claim by ID and leave later claims intact.
Mail timestamp erasure is complete if the exact reconciled successor already reflects it.
The original erasure time and any manual retry receipt remain part of their respective
histories. Unverified differences keep the scope closed. Cleanup skips deliveries whose last
attempt follows their recorded completion.

V216 records the recipient cancellation cursor with the restore checkpoint. Each page
commits with its cursor, and the history position advances after the last page. An older
checkpoint that already passed a recipient suppression can close an exact dependent
delivery when its committed suppression proves the recorded cancellation time. Keep the
mail subsystem fenced during active restore and migration. Replay retains original erasure
times. Command timestamps use the microsecond precision of the stored evidence.
See [deletion coverage](durability-and-recovery.md#deletion-coverage).

The default application has no managed retention or production restore adapter. Activation
requires evidence for the selected installation, current operator grants and an independently
recoverable commit history. The local contract reports backup removal separately as pending
until installation evidence is available. #1058 owns that backup verification.

## Scheduled result release (#634)

`ScheduledResultReleaseService` is an internal, independently committed RC boundary. It has no
HTTP route, automatic registrar or polling activation. A trusted consumer registers a committed
binary result with the exact #697 configuration captured by its start/assignment workflow;
passing identifiers does not grant participant access. Registration verifies the server-owned
submission/result/revision/owner binding, reads that immutable configuration and retains its ID,
hash, UTC instant and one stable release-event identity. It never reads an authoring head.

V116 adds work metadata without backfilling legacy attempts. Intent/lifecycle locks precede work
locks, matching grading and immediate release. The durable registered row identifies work;
transactional row locks claim execution without a process-local lease. Release, trace and completed
work commit together. A terminated transaction leaves pending work, while a committed release with
a lost acknowledgement is reconciled before any retry. Immediate release refuses a registered
scheduled result, including when registration and immediate execution overlap.

Each execution revalidates the current supported result binding, captured rule and injected clock.
At `T - 1 ms` it cannot release; at or after T an eligible execution may commit. This is not a
polling-frequency or exact wall-clock latency promise. If the registering host was ahead, execution
also waits until its clock reaches the persisted registration instant. This leaves work and retry
budget unchanged and makes the first committed release satisfy the same temporal bounds as replay.
A later clock regression cannot invalidate an already committed valid replay.
Unknown or inconsistent evidence enters
review instead of falling back to immediate disclosure. Q60–Q62 govern confirmed temporary
failures: after the initial failure, persist waits of 1, 5 and 15 minutes, then require operator
handling. A restart preserves this budget. Unknown commits are reconciled first, and another
worker observing the same failed work version cannot spend its retry twice. #707 owns the wider
repair/status/operator-resume integration; no automatic resume is supplied here.

Release repository JDBC failures are sanitized inside each method, before a nested transaction
interceptor can log them. Keep bounded conflict classification for retry decisions while dropping
driver messages, SQL and private throwable graphs; an outer worker catch is too late for this boundary.

Bounded keyset batches continue beyond a failed row. The due index follows `(next_at, submission_id)`;
the worker reads scalar metadata and bounded configuration bytes rather than question content,
answers or all grade items. Committed-outcome counters, release lag, due count and oldest-due age
use bounded labels. Operational alert thresholds and automatic polling remain activation work.

Participant projection still resolves current access independently. A scheduled binding supplies
only its captured category allow-list to #555; it never inherits practice's answer-key or unlimited
review grants. The existing compatible DTO can render an allowed total score. #555 separately
decides `PASS_FAIL`; its formal client representation and an explicit formal review-window binding
remain #668 integration work. No new public fields, routes or release permissions are introduced.

The MySQL worker fixtures use real #603 results and real #697/#538/#556 persistence. They prove the
scheduled component, including durable identity and failure recovery, but do not claim a formal
start captured the rule before participation. #668 owns that real start/answer/result composition.
Dual-trigger rules remain unsupported until real #633/#634 race conformance. #1069 integrates
first-release events and internal delivery. Certificates (#557), assignment revocation composition
and public activation retain their separately owned gates. Retain V116 records on application rollback and
use a forward fix after writes; no schedule is inferred from historical timestamps.

## Learning clean-start refinement

The owner confirms that no current quizzes/questions use repetitions. Plan new Learning without SM-2 import or mandatory legacy repetition adapters; ordinary quiz/API/training compatibility remains separate. The [approved clean-start contract](decision-register.md#learning-clean-start) supersedes earlier preservation/migration assumptions for the unused repetition subsystem. Verify the target-scope assumption before any later destructive cleanup; do not invent migration work or reset unexpected records.

## Status, Purpose, and Authority

This document is the architectural reference for evolving QuizMaker from its current practice and assessment implementation into a general-purpose learning and assessment platform.

It defines:

- the target product capabilities;
- the core domain concepts;
- architectural and security invariants;
- policy composition and resolution;
- ownership boundaries between features;
- compatibility and migration principles;
- extension points for future execution modes;
- the intended delivery sequence behind the [Quiz Execution tracker](https://github.com/Gegcuk/QuizMaker/issues/472).

This document is broader than any individual implementation issue. It explains how the individual issues fit together and what architectural assumptions future work must preserve.

It is not a commitment to implement every capability immediately. Each capability remains subject to product prioritisation, security review, data-retention decisions, operational constraints, and the acceptance criteria of its owning issue.

Apply the most recent explicit owner decision within its stated scope. The dated refinements in the [decision register](./decision-register.md) take precedence over older linked issue wording on that same point; otherwise a more specific approved issue clause governs. When a decision conflicts with an invariant or another still-applicable decision, resolve the conflict explicitly rather than silently interpreting it.

The [decision register](./decision-register.md) records the approved target decisions and their owning issues, synchronized with owner refinements through 22 October 2026. The [open questions](./open-questions.md) separate remaining choices and conflicting decisions from those already approved. Approval describes intended product behaviour; it is not evidence that a feature is implemented or publicly activated. Candidate strategies and future scenarios below are an extension catalogue, not permission to enable them.

Read [P1–P5 preparation evidence](./open-questions.md#preparation-evidence) for the verified current code, source issues, rate-limit distinctions, lifecycle gaps and bounded calculations. Proposed technical candidates and illustrative workloads there are not runtime defaults.

The [approved Q13–Q15 tag scope](./decision-register.md#quiz-certificate-batch-approved) keeps one author-provided display name initially and separate group-catalog management authority. Retirement hides a tag from new selection while preserving existing question bindings, including authorized drafts, immutable revisions and historical topic/report evidence. Existing published quizzes still work; no questions or attempts are deleted. A rename/merge is a different operation and does not authorize rewriting published revisions.

---

## V2 transaction ownership and composition (#905)

The [approved RC contract](decision-register.md#v2-read-committed) applies to policy-driven
execution only. It does not change v1 routes, legacy `AttemptService`, V108, billing/auth,
publication/binding, or the independent RR compatibility report. No pool/server isolation
setting is changed and no retries are added. #906 B simplifies only the immutable aggregate
reads listed below; authorization, command identity and canonical binding remain synchronized.

| Caller/entry | Ownership and isolation |
|---|---|
| Start, response, submit, draft and navigation | Identity read, receipt-owned REQUIRED command, and any follow-up read explicitly use RC when standalone. With an outer RC they all join that physical transaction. |
| Delivery, participant view/review | Read-only REQUIRED RC; a compatible read-only RC caller is permitted. |
| AttemptReadFactsService, expiry facts, submitted result source | MANDATORY compatible RC through projection; the enclosing owner retains its required locks. |
| Fixed form, option-order creation and materialization | REQUIRED writable RC with early rejection of incompatible callers; exact replay retains exclusive aggregate roots. Metadata-only bulk reads continue to follow their caller snapshot. |
| Expiry page/command, automatic-result pending/finalization, immediate release | Existing REQUIRES_NEW boundaries, explicitly RC; suspend caller state and commit independently. |
| Receipt cleanup primitive | Requires an existing writable RC transaction and unchanged cleanup authority. |
| #629 batch and future #534/#834 | One writable RC owner for all effects; batch does not open a transaction per item. |

`AttemptTransactions` checks composition before identity or domain SQL and receipt reservation.
An explicit incompatible Spring isolation is rejected immediately. DEFAULT/null metadata is
resolved from the already enlisted connection, never another connection; its RC proof is cached
for that physical transaction, removed during suspension/completion and restored on resume.
Unknown/unsupported isolation and write participation in read-only fail with bounded
`AttemptTransactionException` reasons, without message/cause/suppressed diagnostics from the DB.
This is an integration error, not UNKNOWN_OUTCOME, RETRYABLE or temporary unavailability.
Work failures still roll back the command; completion uncertainty still reconciles the same key.

Callers establish transaction characteristics before work begins. Direct session-isolation
changes, connection-level transaction manipulation and bypassing Spring ownership during an
active transaction are unsupported. In MySQL, changing the reported session default to RC does
not replace an existing RR snapshot. The DEFAULT connection lookup and explicit/cached Spring
metadata are bounded composition checks, not proof against arbitrary caller manipulation.

An outer caller must explicitly flush relevant JPA inputs before the JDBC-based command.
After JDBC writes, refresh/reload affected managed outputs before using them. No automatic
whole-context flush/clear is performed; unrelated pending changes remain managed. A returned
value is provisional until outer commit. A later outer rollback removes its unrelated writes,
command effects, trace and receipt. Caught participating failures remain rollback-only.
For reads, a caught NOT_FOUND marks joined work rollback-only. Review INACTIVE remains raised
*after* its successful read and does not itself mark an outer transaction rollback-only.

For example, a future assignment start can create its membership and attempt in one RC
transaction; failure of either rolls both back. Passing an old RR snapshot is rejected before
reserving a command. A scheduled expiry continues to commit independently even if its suspended
caller later rolls back, exactly as before this change.

On MySQL 8.0.46 and 8.4.11, Connector/J and Hikari, server-side statement history observes three extra
commands for standalone RC on an RR connection (read isolation, set RC, restore RR), or one
isolation lookup on an already-RC connection. DEFAULT participation validates once even across
500 boundary checks; explicit RC metadata needs no boundary lookup. The receipt integration
suite measures these commands separately from application SELECT budgets. Connection
restoration and reuse must preserve the default used by a subsequent legacy transaction.
Changing the server default is not required. Activation and large-quiz read/write-volume
optimization remain separately owned work.


### Exact publication-binding retries (#913)

The publication boundary still authenticates and checks current QUIZ_UPDATE/owner authority
(or the existing elevated exception), reads the exact published revision and validates all
family layouts before binding. It can replay an identical **complete** binding set without
queueing an exclusive request behind participants. A non-locking, batched metadata hint is
followed by canonical shared question protection and current binding/membership revalidation.
The hint alone is never authority. It selects WRITE on a miss, without a shared binding-row lock;
a mismatch after shared protection fails closed instead of attempting an upgrade.

This runs within the original transaction. Caller-owned writes remain visible and provisional;
no REQUIRES_NEW connection is borrowed. Existing declared scopes are not weakened. An exact
replay creates a singleton READ scope marked for publication replay only, which allows further
identical replays while preserving terminal expansion/upgrade rules and scope suspension.
First binding and explicitly declared WRITE callers retain the original exclusive behavior.
An old RR snapshot can miss a later committed binding and take the safe WRITE path; #598's
RR correctness remains, without a new performance promise for stale callers.

For example, Anna's response transaction may hold shared question locks while an authorized
author retries an already completed binding. That no-op and Boris's independent answer can
finish before Anna commits. A genuinely new binding, publication or access revocation still
uses its established protection. This is not a general guarantee that author writes never wait.

<a id="immutable-read-lock-inventory"></a>
### Immutable read lock inventory (#906 phase B)

Participants, expiry and grading read complete immutable content in RC. Start also uses ordinary
revision content reads; form/option materializers explicitly own/join RC rather than preserving
stale-RR write composition. A later commit becomes visible on the next statement, but cannot
replace previously read immutable identities. Readers keep all existing cardinality, identity,
policy, option ordering, contract hash and owner checks; missing/corrupt evidence fails closed.

| Removed scan protection | Root and atomic completeness | Actual writers and immutability | Deletion/reference protection |
|---|---|---|---|
| `attempt_form_item` delivery/result/expiry reads and exact-replay comparison | `attempt_form.item_count`; root and every item inserted in one transaction. Replay owns the unique form root exclusively and compares all persisted items. | `JdbcFixedFormRepository.createOrReplay` inserts or performs a no-op duplicate write; mismatched cardinality/identity fails. There is no application UPDATE/DELETE path for content. | V85 composite FKs to the form and exact revision item are restrictive; streams/order/response evidence retain referenced identities. |
| `attempt_form_item_option_order` and `attempt_form_option` reads/comparison | Order root `item_count` and per-item `option_count`; form/order creation shares one transaction. The exclusive order root serializes writers. | `JdbcFormOptionOrderRepository.createOrReplay` never overwrites policy, versions or order; a conflicting replay rolls back. Reads verify counts, contiguous positions and retained binding hash. | V89 composite FKs retain exact form/item/question/contract/option identities; these do not permit substitution with a new version. |
| `quiz_revision_items` content joins, nested membership subquery and `question_option_revisions` content reads | `JdbcQuizRevisionRepository.insertAggregate` writes questions/options/root/items atomically; publication exposes the completed revision and bound contracts in its transaction. Structured roots additionally validate declared section/case cardinality. | Only insert APIs exist. Reusing a question identity with different content/options fails. Authoring edits mutate legacy drafts; new publication gets new retained revision identities. Flat v1 UPDATE immutability is an application invariant. V110/V111 protect structured roots/sections/cases, not every question/option row. | V81/V85/V89 foreign keys prohibit referenced deletion. Question scope also holds the exact question identities while resolving bindings. Author removal does not rewrite retained revision content. |

Root/authority synchronization is unchanged: access locks active user/permissions/quiz, commands
lock their lifecycle and semantic receipt, form/order writers own their roots, publication locks
its source/current pointer, and #598 uses its declared canonical question scope and current
membership/binding checks. The latter remains a separate RR-capable contract; it is not an
isolation-dependent fallback in the new readers. FK checks can still take a shared lock on the
single item referenced by an accepted response. That integrity lock must not be confused with
locking every child while reading the entire form.

Existing policy-snapshot, timing, trace, accepted-response and result/receipt persistence reads
are outside this child-content change. Their cost and remaining purpose must be assessed in
their owning slices (#629/#907 where applicable); this is not a claim that all SQL is lock-free.
No indexes, triggers, caches, global defaults, response projections or retries are added.
Standalone internal form writers pay the same explicit-RC driver overhead described for #905;
when invoked inside the v2 RC owner they join it without a new transaction or isolation lookup.

For example, Anna and an authorized full editor Boris can answer or read the same revision
independently. Anna's response protects its own lifecycle, receipt and referenced item; it no
longer locks every form item and option merely to project immutable content. A concurrent second
command for Anna's *same attempt* still waits and then observes the committed state. If Anna's
outer RC transaction rolls back, its answer, trace and receipt all disappear together.

<a id="authoritative-response-inventory"></a>
### Authoritative response and receipt inventory (#629 / #907)

The executable baseline is the real #629 batch adapted onto #905 and both #906 phases. It
uses `/api/v2/attempts/{attemptId}/responses/batch`, gated by
`quizmaker.attempts.response-batch-enabled` (default false). The legacy route has no alias.
HTTP/schema versions, current owner/full-editor eligibility and single-response behavior remain.

| Path | Authority and serialization | Reads, writes and cleanup |
|---|---|---|
| Single response / atomic batch | Current subject/access checks; exclusive lifecycle lock before receipt work and accepted-row checks. | `AcceptedResponseWork` inserts authoritative rows, saves lifecycle and appends trace in the same transaction. Single `exists` and batch `references` are ordinary RC reads. Natural-key uniqueness `(attempt_id, form_item_id)` and unique command ID remain the final duplicate guards. |
| Navigation / facts / finalization | Navigation owns the lifecycle; facts joins the checked RC owner. `AcceptedSubmissionResponseFinalizer` runs under the terminal command's lifecycle lock. | References contain IDs and exact contract versions, not normalized answers. Form/question/provenance checks remain. No request-time derived/source reconciliation is added. |
| Batch retry | Lifecycle and user/key receipt lock; same request returns the saved acknowledgement. | V112 holds at most 500 identifiers per command, written once. One bounded query verifies the exact answer IDs, item order, per-item command IDs and bound contract versions against authoritative rows; it never rewrites them. |
| Draft / submitted source / result | Draft commands own lifecycle; terminal response sets cannot gain accepted rows after completion. Grading locks the submission/finalization and checks terminal lifecycle, count and provenance. | Existing draft-existence and submitted-response shared reads retain their own lower-level contracts. They execute in RC through v2 commands/workers; this change does not remove every lock from unrelated contracts. Submitted storage order remains item-ID order; participant/grading projections restore saved form order. |
| Receipt reservation / D08 cleanup | Existing user/key unique upsert and exact `FOR UPDATE`; cleanup requires writable RC and existing authorization. | Different keys do not share a coordination row. Expiry deletes receipts and cascades V112 acknowledgements only; accepted rows and trace evidence survive. |
| Maintenance / deletion | No application UPDATE/DELETE writer for accepted responses exists on this baseline. | V95 FKs retain the exact stream/form/item/question, and V97 grade rows restrict deletion of referenced responses. Receipt deletion has no FK cascade into accepted answers. Future retention writers must honor terminal/evidence invariants; arbitrary DBA mutation is not a supported writer. |

All batch validation runs before any item is persisted. A reached failure rolls back answers,
lifecycle, trace, receipt and batch acknowledgement together, including a participating caller's
writes. A lost successful commit response is uncertain, not proof of rollback: an identical retry
uses the original receipt and exact IDs. Known errors and database diagnostics are sanitized before
transactional logging, including nested cause/suppressed chains; optional metrics cannot change
acceptance. No retry, global lock, extra accepted-response index or schema function is introduced.

The [deployment inventory](decision-register.md#authoritative-response-writes) selects the fresh
V112-only path. V112 is additive while the previous master can serve requests; it neither reads nor
modifies legacy `answers`, V108 triggers or accepted rows. Old master can run with this extra table
but does not expose the batch route. Never deploy the historical #629 projection-reader build on
this schema: its V113/V114 objects are deliberately absent. The controlled performance comparison
installs those historical migrations only on a disposable benchmark schema, not application resources.

`JdbcAttemptAllowanceRepository` remains a separate cost follow-up: one growing `start_ids` array
per user/revision/publication, append on each start, 512-ID history read chunks with lifecycle,
subject, trace and policy JSON, then a completeness census. Answer writes do not update that array.
Measure increasing start histories and retained policy bytes before choosing a replacement; limits,
cooldown and consumption semantics must not change as a side effect of response optimization.
Whole-quiz rereads and duplicate access checks also remain, so linear *write volume* is not a claim
of constant response CPU/read cost or production capacity for 500-question quizzes.

For example, Anna's pending batch holds her own attempt until commit. Authorized Boris can save
an independent answer or batch on the same revision before Anna finishes; another command for
Anna's same attempt still serializes. Rolling Anna back removes every provisional answer and its
acknowledgement. Legacy users continue through v1 with their existing RR/projection behavior.

---

## Isolated Deployments and Operator Authority

The [22 October Q08 refinement](./decision-register.md#isolated-deployment-operator-boundary) requires an architectural foundation for on-premises and organization-dedicated virtual deployments with isolated organizational data and a local platform operator. Operator authority is deployment/trust-boundary scoped and still permission/resource checked; it is not inherently a central vendor account or an automatic privilege of every organization administrator.

Isolation must cover persistence, images/documents, queues/jobs, caches/projections, notification data, audit/logs/metrics, exports and backups. Configuration and project-owned external-system ports must support deployment-local identities, storage and services without mandatory transfer into a shared control plane or inherited central credentials. One tenant column or one separate database is not evidence that all these paths are isolated. Provisioning, keys/storage topology, bootstrap, backups and isolation tests remain engineering design; no infrastructure vendor or change to the existing shared-service topology is selected.

For example, a school-local operator may place an authorized hold on its examination evidence within its own deployment; that role grants no access to another installation or the shared SaaS environment.

---

## Product Vision

QuizMaker should support two equally important product families without maintaining two separate execution engines.

### Learning and self-improvement

A learner should be able to:

- practise an entire quiz;
- receive immediate feedback after each submitted answer;
- repeat only incorrectly answered questions;
- practise questions not seen before;
- keep a stable question order between sessions;
- receive a different random selection on every session;
- use hints and explanations;
- retry until correct where the policy allows it;
- rate confidence in an answer;
- review due material through spaced repetition;
- work towards topic mastery;
- resume an unfinished session;
- use flashcard or self-assessment workflows;
- complete ungraded reflective activities.

### Teaching and assessment

An author, teacher, or assignment manager should be able to:

- maintain a large reusable question bank;
- publish an immutable version of a quiz;
- create an assignment for a particular audience;
- distribute an authenticated or anonymous participant link;
- choose a fixed or random number of questions from a larger bank;
- require balanced selection across topics and difficulty levels;
- give every participant the same form or equivalent individual forms;
- set opening time, deadline, and attempt duration;
- configure total, section, or question-level timers;
- prevent backtracking or allow free navigation;
- limit the number of attempts;
- delay scores, correct answers, or explanations until a specified release point;
- manually grade free-text or file-based answers;
- view participant and cohort results;
- issue certificates where appropriate;
- provide participant-specific accommodations;
- investigate disputed attempts using reproducible evidence.

These workflows must reuse the same immutable content, policy-resolution, form, answer, grading, and review foundations.

---

## Representative Product Scenarios

The architecture must be capable of expressing the following scenarios without controller-specific mode branches.

### Scenario A: approved free-practice target

A learner opens a quiz they own or can fully edit, including its questions and correct answers, and chooses practice.

The system:

1. uses the current published revision;
2. selects all questions;
3. uses authored question and option order by default, with permitted option shuffling resolved and persisted before start;
4. allows free navigation;
5. accepts each submitted answer atomically and locks it immediately;
6. reveals correctness, question score, correct answer, and explanation only after that acceptance;
7. offers an authored hint before submission where the saved practice policy permits it;
8. restores the same form, order, accepted answers, and unanswered state after reconnect;
9. requires explicit final submission, allowing confirmed unanswered items without inventing accepted incorrect answers;
10. permits later practice through a separate attempt/session rather than editing the accepted answers.

This is the approved untimed, no-pause baseline in [#612 D01–D03/R01](https://github.com/Gegcuk/QuizMaker/issues/612) and [#687 D11–D13](https://github.com/Gegcuk/QuizMaker/issues/687). The [ONE_BY_ONE default and skip/return configuration](./decision-register.md#one-by-one-navigation) and [additional view/edit/pending-confirmation capabilities](./decision-register.md#answer-finalization-and-review) are also approved. Remaining finalization interactions and `TIMED` mapping details retain their activation gates; no unsupported capability becomes active implicitly.

### Scenario B: consistent learner practice

A learner wants to compare progress across repeated attempts.

The system:

- selects the same question set for that learner;
- uses a stable order derived from a versioned deterministic key;
- preserves the option order where configured;
- records each attempt separately;
- calculates progress without changing historical results.

### Scenario C: future timed randomized student assignment

A teacher has a bank of 120 questions and creates an assignment that:

- opens at 09:00 on 10 October;
- closes at 18:00 on 17 October;
- gives every student 45 minutes after first start;
- selects 30 questions;
- includes 10 questions from each of three topics;
- includes a defined balance of easy, medium, and difficult questions;
- gives every participant an individually randomized but equivalent form;
- allows one attempt;
- prevents returning to submitted questions;
- reveals no correctness or score during the attempt;
- automatically submits when time expires;
- releases the total score after the deadline;
- releases correct answers and explanations only after the teacher manually approves review.

The student accesses the assignment through an authenticated invitation or a capability-backed link. The participant cannot change any of these rules.

This broader capability example is not the approved initial formal fixture. The exact authenticated 40-item-bank/20-item-form, 30-minute, binary-scored fixture is owned by [#668 D38](https://github.com/Gegcuk/QuizMaker/issues/668); guest, stratified, manual-release, and other extensions require their own gates.

### Scenario D: future mixed automatic and manual grading

An assignment contains:

- multiple-choice questions;
- fill-gap questions;
- short free-text questions;
- one essay graded using a rubric.

The participant can submit before manual grading is complete.

The system represents:

```text
Execution: SUBMITTED
Answer submission: COMPLETE
Automatic grading: COMPLETE
Manual grading: PENDING
Result release: WAITING_FOR_GRADING
Review availability: HIDDEN
```

Submission, grading, result release, and review are therefore separate concepts.

Manual/rubric grading is deferred from v1 by [#675 R05](https://github.com/Gegcuk/QuizMaker/issues/675). This scenario describes the extension boundary, not the initial grading contract.

### Scenario E: branching scenario

A participant receives the next scenario node based on their previous decision. Future nodes are not preselected or visible.

Each selected edge and newly delivered node is persisted before delivery so that the participant path remains reproducible.

### Scenario F: live competition

A host opens a synchronized session. Participants receive rounds at the same server-controlled time.

Live coordination manages:

- lobby membership;
- teams;
- current round;
- answer windows;
- synchronized delivery;
- provisional scores;
- leaderboard publication.

The live feature reuses immutable content and scoring contracts but is not implemented as another `AttemptMode`.

---

## Architectural Objective

Support practice, assessments, assignments, review, manual grading, adaptive learning, branching scenarios, spaced repetition, surveys, and live sessions without creating a separate copy of the execution engine for each mode.

An execution mode is a reusable server-owned preset.

At attempt creation, the preset, published content, assignment configuration, participant context, accommodations, and only explicitly permitted overrides are resolved into one immutable versioned policy snapshot.

```text
Platform defaults
    + run preset
    + published quiz revision constraints
    + assignment or legacy share-link configuration
    + participant eligibility
    + authorized accommodation overlay
    + explicitly permitted start-time override
    = immutable ResolvedAttemptPolicy
```

The attempt executes its saved policy and saved form.

It must not reinterpret mutable quiz, link, template, accommodation, question-bank, or algorithm data after it starts.

---

## Fundamental Architectural Principles

### 1. Modes are presets, not runtime branches

`PRACTICE`, `ASSESSMENT`, `FLASHCARDS`, and similar names may be exposed as convenient product presets, but they must not become the primary runtime architecture.

Avoid:

```java
if (mode == PRACTICE) {
    ...
} else if (mode == ASSESSMENT) {
    ...
} else if (mode == LIVE) {
    ...
}
```

Prefer:

```text
Practice preset
    -> SelectionPolicy
    -> OrderingPolicy
    -> DeliveryPolicy
    -> NavigationPolicy
    -> SubmissionPolicy
    -> DisclosurePolicy
    -> TimingPolicy
    -> GradingPolicy
    -> ReviewPolicy
```

A new conventional mode should usually be expressible as another combination of existing policies.

### 2. Attempts execute immutable snapshots

After creation, an attempt never continuously reads mutable execution settings.

It executes:

- a specific immutable quiz revision;
- a versioned resolved policy;
- a persisted fixed or progressive form;
- stored answer and lifecycle state;
- versioned grading contracts.

### 3. The server owns every consequential decision

The server decides:

- who the participant is;
- whether they may start;
- which questions are selected;
- which question is currently available;
- which actions are allowed;
- whether time remains;
- whether an answer may change;
- how the answer is graded;
- which protected information may be released;
- whether review is available.

The client renders server state and requests actions. It does not authorize them.

### 4. Participant experience is persisted as evidence

A seed is useful but insufficient.

The system persists what the participant actually received:

- selected questions;
- section and case membership;
- question order;
- option order;
- progressive selections;
- branch transitions;
- applied accommodations;
- algorithm versions.

### 5. Submission, grading, release, and review are independent

Completing the participant interaction does not necessarily mean:

- every answer has been graded;
- the total score is final;
- results have been released;
- correct answers may be reviewed.

### 6. Fundamentally different runtimes use separate bounded contexts

Learning schedules, live orchestration, and potentially advanced analytics have different lifecycles from assessment attempts.

They may reuse shared immutable content and strategy interfaces, but they must not overload the ordinary attempt lifecycle.

---

## Starting Constraints

The repository contains an existing practice/assessment implementation and API contracts that remain authoritative until an explicit activation gate. The [22 October owner clarification](./decision-register.md#legacy-compatibility-and-retained-fallback) confirms that existing quizzes and a frontend that may lag behind backend changes must be supported. Exact production/attempt inventory still needs evidence; an empty or disposable environment must not be assumed.

Current constraints include:

- `Attempt` has a direct relationship to a mutable `Quiz`;
- `Answer` has a direct relationship to a mutable `Question`;
- execution uses a compact `AttemptMode` enum;
- current routes contain mode-specific or route-specific behaviour;
- existing request and response shapes are used by the frontend;
- existing historical attempts do not contain complete policy or form evidence;
- legacy anonymous access uses a sentinel user;
- share links currently act as capabilities but not immutable assignments;
- some request shapes contain disclosure-related flags;
- existing practice and assessment behaviour must continue during migration.

The target architecture is additive.

It introduces policy-aware application services and persistence alongside the retained legacy implementation. Legacy attempt execution stays on `/api/v1`; policy-driven attempt execution uses explicit `/api/v2` routes. Clients adopt v2 deliberately; enabling target capabilities does not redirect legacy requests.

The [owner's preservation decision](./decision-register.md#legacy-compatibility-and-retained-fallback) retains the existing API, quizzes/user data and required legacy execution path, including its writers. It refines [#688 D10/D29](https://github.com/Gegcuk/QuizMaker/issues/688): a preproduction cleanup cannot remove that required path or treat existing retained data as disposable. Any eligible disposable-data cleanup still needs an environment check, backup evidence and exact owner-confirmed scope. Target attempts retain their evidence and execution binding. [Operator-controlled fallback](./decision-register.md#operator-controlled-legacy-fallback) is decided; the exact [coordination and readiness evidence](./open-questions.md#oq-cutover) still precede activation.

The migration must not:

- rewrite all controllers in one change;
- destructively reinterpret historical attempts;
- alter active attempts in place;
- silently infer historical policies that were never stored;
- remove legacy routes before their migration lifecycle is complete.

---

## Core Terms

| Term | Meaning | Primary owner |
| --- | --- | --- |
| Mutable Quiz | Authoring aggregate that authors may edit. | Quiz |
| Quiz Draft | Mutable unpublished authoring state. | Quiz |
| Quiz Revision | Immutable published content and response contracts. | Quiz Revision |
| Question Revision | Immutable version of one question and its grading contract. | Quiz Revision |
| Section | Ordered grouping with optional policy overrides and completion rules. | Quiz Revision |
| Case Block | Atomic collection of related questions sharing context. | Quiz Revision |
| Question Bank | Eligible immutable questions used by selection strategies. | Quiz Revision |
| Run Preset | Immutable versioned policy defaults; initially code-defined, later managed within an approved ownership scope. | Quiz/Assignment |
| Assignment | Published delivery configuration bound to one quiz revision and policy configuration. | Assignment |
| Legacy Share Link | Existing capability-backed access path preserved through an adapter. | Sharing |
| Resolved Attempt Policy | Versioned rules applied to one attempt. | Attempt |
| Participant Subject | Server-resolved participant identity abstraction. | Attempt/Identity |
| Attempt | One participant execution governed by one policy and form. | Attempt |
| Attempt Form | Exact fixed or progressively constructed participant-visible content. | Attempt |
| Form Item | Immutable question occurrence within an attempt form. | Attempt |
| Answer Draft | Mutable, unsubmitted participant work where policy permits it. | Answer Submission |
| Provisional Response | Saved participant response that remains editable until the policy's finalization boundary; distinct from final accepted evidence. | Answer Submission |
| Pending Confirmation | Explicit intent to defer confirmation, optionally retaining a proposed response; still unanswered if the attempt completes without confirmation. | Answer Submission |
| Answer Submission | Accepted answer aligned to a form item and response contract. | Answer Submission |
| Grade | Automatic or manual evaluation of a submitted answer. | Grading |
| Result | Aggregated assessment outcome derived from eligible grades. | Results |
| Review | Participant-visible post-submission content controlled by release policy. | Review |
| Execution Trace | Append-only protected evidence of decisions and accepted commands. | Attempt |
| Learning Session | Non-assessment practice and scheduling lifecycle. | Learning |
| Live Session | Multi-participant synchronized orchestration. | Live |

---

## Bounded Contexts and Ownership

```mermaid
flowchart LR
    Quiz["Quiz Authoring"] --> Revision["Immutable Quiz Revision"]
    Revision --> Assignment["Assignment"]
    Preset["Run Preset"] --> Assignment

    Assignment --> Resolver["Policy Resolution"]
    Revision --> FormService["Attempt Form Service"]
    Resolver --> Attempt["Attempt Execution"]
    FormService --> Attempt

    Attempt --> Submission["Answer Submission"]
    Submission --> Grading["Grading"]
    Grading --> Results["Results"]
    Results --> Review["Review / Release"]

    Revision --> Learning["Learning Sessions"]
    Revision --> Live["Live Sessions"]

    Identity["Identity / Capability"] --> Assignment
    Identity --> Attempt
    Accommodation["Accommodation"] --> Resolver
```

### Quiz and Quiz Revision

Own:

- mutable authoring;
- publication;
- immutable question content;
- immutable response and grading contracts;
- sections;
- case blocks;
- authored order;
- question metadata;
- shuffle constraints;
- rubric definitions.

Do not own:

- participant progress;
- attempt policy snapshots;
- answers;
- assignment eligibility;
- result release.

### Assignment

Own:

- revision binding;
- policy or preset binding;
- audience and eligibility;
- availability window;
- participant limits;
- assignment publication and revocation;
- assignment-level reporting configuration.

Do not own:

- active attempt state;
- answer submissions;
- grades;
- participant review representation.

### Attempt Execution

Own:

- resolved policy snapshot;
- participant subject;
- attempt form;
- current execution state;
- allowed-action calculation;
- navigation;
- timing checkpoints;
- command idempotency;
- execution trace references.

### Answer Submission

Own:

- drafts;
- submitted response values;
- answer state;
- answer locking;
- response-contract validation;
- answer command concurrency.

### Grading

Own:

- automatic grade decisions;
- manual grading queue;
- rubric decisions;
- grading state;
- grading algorithm version;
- score correction or supersession records where supported.

### Results and Review

Own:

- result aggregation;
- pass/fail evaluation;
- result selection across attempts;
- release decisions;
- review windows;
- participant-visible review content;
- certificates;
- leaderboard projections where applicable.

### Learning

Own:

- due state;
- mistake-review selection;
- mastery state;
- scheduling strategy;
- learning-session outcomes.

Learning progress must not be stored as assessment result data.

### Live

Own:

- lobby;
- participants;
- teams;
- rounds;
- synchronized question windows;
- connection and reconnection state;
- provisional scoring;
- leaderboard timing.

---

## Domain Model

```mermaid
flowchart TD
    Q["Mutable Quiz"] --> QR["QuizRevision"]
    QR --> SEC["Sections / Case Blocks"]
    QR --> QREV["QuestionRevisions"]

    PRESET["RunPreset"] --> ASG["Assignment"]
    QR --> ASG
    ACCESS["Audience / Capability Rules"] --> ASG

    ASG --> ATT["Attempt"]
    SUBJECT["ParticipantSubject"] --> ATT
    ACC["Accommodation Overlay"] --> ATT

    ATT --> POLICY["ResolvedAttemptPolicy"]
    ATT --> FORM["AttemptForm"]
    ATT --> EXEC["Execution State"]
    ATT --> TRACE["Execution Trace"]

    FORM --> ITEM["AttemptFormItem"]
    ITEM --> ORDER["Question and Option Order"]

    ATT --> SUB["AnswerSubmissions"]
    SUB --> GRADE["Grades"]
    GRADE --> RESULT["Result"]
    RESULT --> REVIEW["Review Availability"]
    RESULT --> CERT["Certificate"]
```

---

## Policy Resolution and Precedence

### Authorized launch context

The [access-aware launch decision](./decision-register.md#access-aware-start) distinguishes ordinary launches from assignment participation. An ordinary launch offers a choice among policies authorized for the participant and quiz. Full rights over the particular quiz give an untimed training default with immediate feedback after immutable answer acceptance; take-only access is limited to the policies provided by the quiz creator, including their timing and disclosure restrictions.

The [22 October full-rights criterion](./decision-register.md#full-rights-practice-authority) includes the quiz owner and users authorized to fully edit that quiz's questions and correct answers. Qualifying editors need no separate free-practice grant. Determine effective ownership/content-editing authority on the server for the authenticated subject and specific quiz, with applicable resource, organization and membership checks. Taking/viewing a quiz, editing only metadata or a subset of questions, rights over another quiz, and a teacher/moderator/administrator role name alone do not establish this entitlement. Administrative or delegated authority qualifies when its actual permissions satisfy the criterion. A take-only participant may still use a practice policy explicitly authorized by the creator.

An assignment launch strictly uses that assignment's policy, including for a participant with full rights over the quiz. An ordinary-launch policy cannot replace it, and a separate practice attempt does not complete the assignment. Approved policy composition, such as an authorized accommodation, still occurs within that assignment context.

The server resolves resource-specific authority and the authorized launch context before composing the effective policy. A client mode cannot grant the training path, substitute the assignment policy or remove creator-policy restrictions. The owner/full-content-editor eligibility criterion is decided; mapping it to existing permission/resource checks remains engineering preparation and grants no new role permissions. Compatibility-request context/policy references, remaining mode compatibility and selection/unavailable-policy error contracts remain [open details](./open-questions.md#oq-r01).

The [22 October ambiguous-start decision](./decision-register.md#ambiguous-ordinary-policy-selection) requires an explicit policy choice before creating an ordinary attempt when several policies are authorized and the choice is ambiguous. Offer only participant-safe information about authorized alternatives. Pending selection creates no attempt, placeholder, form or attempt-bound policy snapshot, starts no timer, consumes no attempt allowance and emits no `AttemptStarted` evidence. Do not silently select the first or least restrictive policy. Revalidate the chosen policy and authority at the subsequent start boundary. The existing owner/full-editor practice default, strict assignment binding and unambiguous legacy mappings remain intact; ambiguous legacy starts require client choice support before activation. This decision does not choose an HTTP status or a new single-policy confirmation rule.

The separate [22 October legacy TIMED decision](./decision-register.md#legacy-timed-with-disabled-timer) preserves an untimed new start through the old API when the quiz timer is explicitly disabled and an authorized untimed policy is unambiguously resolved. The legacy enum does not create a duration or practice authority; preserve other legacy behavior and response contracts while capturing the effective policy. A stored duration for the disabled timer does not activate it. Ambiguity still requires a choice, and required assignment/policy timing cannot be removed by the legacy quiz flag. Enabled but invalid timing stays subject to validation before attempt creation; no invented duration or untimed fallback is authorized. Existing attempts retain their captured timers and historical evidence.

Once created, an attempt keeps its captured policy and timer. Quiz edits do not turn that attempt into untimed practice; pause follows the saved policy, and a permitted untimed run is a different attempt. A full-rights user explicitly entering a policy-bound self-test follows that selected policy for the whole attempt.

### Composition within the authorized context

Policy composition must use deterministic precedence.

A recommended order is:

1. platform safety defaults;
2. preset defaults;
3. quiz-revision structural constraints;
4. assignment configuration;
5. audience or cohort restrictions;
6. participant accommodation overlay;
7. explicitly permitted start-time overrides;
8. server-computed derived fields.

Later inputs may override earlier inputs only where the schema explicitly allows them.

For example:

- an assignment may disable pause even if the preset allows it;
- an accommodation may add time where its approval allows it;
- a participant may choose a permitted question count for personal practice;
- a participant may not disable an assignment deadline;
- an option ordering policy may not override a question-level `shuffleAllowed = false`.

Policy resolution must return both:

- the final immutable `ResolvedAttemptPolicy`;
- provenance explaining which source contributed each material override.

Example:

```text
timing.totalDuration = PT45M
    source: Assignment version 3

timing.extraDuration = PT15M
    source: Accommodation code EXTRA_TIME_33

timing.effectiveDuration = PT60M
    source: Derived policy value
```

Detailed accommodation rationale remains outside the attempt snapshot. Only the minimum approved code, version, and effective changes belong in the snapshot.

---

## Resolved Attempt Policy

The complete target model is composed from typed, versioned sub-policies.

```text
ResolvedAttemptPolicy
├── content
├── questionSelection
├── questionOrdering
├── answerOrdering
├── delivery
├── navigation
├── submission
├── answerChange
├── disclosure
├── hints
├── timing
├── pause
├── attempts
├── access
├── grading
├── review
├── results
├── accessibility
└── integrity
```

The approved v1 schema includes all of these typed dimensions. Unimplemented capabilities have explicit disabled/not-configured values and cannot be activated by arbitrary data. Only the code-defined `FREE_PRACTICE/v1` preset is initially supported; other capabilities require their own conformance gates. This is the broad-schema choice in [#612 A01/A02/D06](https://github.com/Gegcuk/QuizMaker/issues/612), not permission to omit dimensions or build a generic extension bag.

### Implemented policy vocabulary foundation (#515)

`features/attempt/domain/model/policy/ResolvedAttemptPolicy` is an immutable, transport-neutral
Java value with all 19 dimensions. Its constructor accepts the initial authenticated, flat,
untimed practice contract and rejects unsupported versions, missing values and unsupported
combinations. It has no Spring, JPA, Jackson, preset-name or `AttemptMode` dependency.
No existing endpoint or attempt writer consumes it yet.

The value follows #612 A01/A02, D01–D03, D07 and R01, A22 binary grading, and the subsequent
practice-retention, server-authorization and [policy-controlled completeness](./decision-register.md#voluntary-completion-requirement)
refinements. Every sub-policy is mandatory:
omitting a dimension is not equivalent to disabling it. Nullable configuration/default
inference and arbitrary extension maps are not supported.

| Dimension | Initial value contract |
|---|---|
| `content` | Exact quiz revision UUID and revision schema `1`; `PRECOMPUTED`, `IMPLICIT_FLAT`, cases `NOT_CONFIGURED`. The UUID is a reference, not proof of existence or access. |
| `questionSelection` | `ALL`, algorithm version `1`. |
| `questionOrdering` | `AUTHORED`, algorithm version `1`. |
| `answerOrdering` | `AUTHORED` or the approved `SHUFFLED_PER_ATTEMPT` choice, algorithm version `1`. This is vocabulary, not an ordering implementation. |
| `delivery` | `ALL_AT_ONCE`. |
| `navigation` | `FREE`; membership and answer immutability still apply. |
| `submission` | Drafts/autosave disabled; policy-controlled require-all accepts both `false` and `true`, with `false` the future preset default in #516. Completion confirmation remains required, with single and atomic batch acceptance, identical replay/changed conflict, payload-free terminal submit, and no credit for unanswered items without fabricating accepted incorrect answers. |
| `answerChange` | `LOCK_ON_ACCEPTANCE`. The known `EDIT_UNTIL_FINALIZATION` value is rejected by the aggregate; it does not activate the separately owned editable-answer capability. |
| `disclosure` | Correctness, question score, correct answer and explanation `AFTER_ACCEPTANCE`; total score `AFTER_COMPLETION`; rubric, grader comments and cohort statistics explicitly `NEVER`. |
| `hints` | Authored hints `ON_REQUEST`, or `DISABLED` for the permitted participant choice; no generated hint or retry mechanism. |
| `timing` | `NONE`; no invented duration, deadline or grace default. |
| `pause` | `DISABLED`. |
| `attempts` | `UNLIMITED`; this is not exemption from authorization or existing request-rate limits. |
| `access` | `AUTHENTICATED` with `SERVER_REVALIDATED_AT_START_AND_READ`; the value grants no identity, permission, ownership or visibility. |
| `grading` | `BINARY`, exact points with integer basis points. Score calculation and rounding remain owned by #603 and exact question contracts. |
| `review` | `AFTER_COMPLETION`, all four categories: submitted answers, correctness, correct answers and explanations; while the account/result is retained and current access permits it. |
| `results` | Running progress enabled; explicit pass threshold in integer basis points, inclusive range `0–10000`. D02's default `7000` is a named constant for the future preset owner, not a missing-value fallback. Result selection is `NOT_CONFIGURED`; leaderboard and certificates are `DISABLED`. |
| `accessibility` | Accommodations `NOT_CONFIGURED`; this does not disable ordinary accessible presentation. |
| `integrity` | Exact persisted identities/order, immutable engine binding, rejection of unknown versions. This describes required evidence; construction does not persist or verify it. |

`submission.requireAllAnswers` retains the supplied value without substituting a default.
Both values are supported with the same flat, untimed, immediate-lock configuration;
they do not depend on editable answers, timers or sections. The approved default `false`
belongs to the preset owner #516, not to value validation. #529 owns the actual completeness
check: with eight accepted answers out of ten, OFF permits confirmed completion, while ON
denies incomplete voluntary submission and preserves the answers and nonterminal state.
This foundation represents that choice only; terminal-command writes and their atomicity
must be proved by #529.

Disclosure rules must contain each closed category exactly once. Review categories must be
unique and complete for the supported aggregate. Both collections are defensively copied
and normalized into vocabulary order, making equivalent permutations equal. Their maximum
cardinality is the number of declared categories, not a new numerical product quota.
This normalization defines value equality only; it is not canonical JSON or a hashing format.

`parseValue` accepts exact declared symbolic names without aliases, ordinal conversion,
case folding or whitespace trimming. Unknown names fail with `UNKNOWN_VALUE`. Version
checks distinguish policy schema, content schema and strategy versions. Other bounded
`PolicyValidationException` reasons distinguish missing/invalid values, contradictory
combinations, unsupported combinations and deferred capabilities. Messages contain only
the fixed reason and never echo input. These are internal failures; no new HTTP status,
`ProblemDetail` mapping or public schema is introduced.

For example, locking an accepted answer and then disclosing its correctness is a valid
practice value. Asking to keep that answer editable while revealing its key fails with
`INVALID_COMBINATION`. Withholding feedback does not enable editing: that capability still
fails with `UNSUPPORTED_CAPABILITY`. A failed construction has no persistence side effects.

Pure JUnit vectors exercise the approved tuple, permitted hint/option choices, basis-point
boundaries, all required references, category completeness/duplicates, deterministic
permutations, immutable copies and safe failures. A compiled-class dependency check guards
the pure boundary. These tests prove the value contract, not authorization, answer writes,
algorithm execution, scoring, release, retries or a complete attempt.

Integration ownership remains separate: #516 supplies presets and legacy mappings; #517
resolves precedence/provenance and canonical bytes/hashes; #518 persists snapshots; #520,
#521 and #544 supply actual ordering/selection. Exact question response/scoring bindings
remain revision-owned under #597/#598 and are resolved through their existing boundary,
not copied into a competing policy authority. Consumers must check content, permissions,
question-level constraints and actual algorithm availability before writing. The dark
start is #600 and public activation is #609. Approved formal, timed, section, editable,
guest, Learning and other capabilities require their own typed extensions and conformance;
they cannot be enabled by supplying arbitrary policy data.

### Content policy

Defines:

- quiz revision;
- eligible sections;
- eligible question bank;
- case-block treatment;
- whether the form is fixed or progressive;
- response-contract versions.

### Question selection policy

Candidate strategies:

```text
ALL
MANUAL_SET
RANDOM_COUNT
RANDOM_PERCENTAGE
STRATIFIED
WEIGHTED_RANDOM
UNSEEN_ONLY
INCORRECT_ONLY
LOW_CONFIDENCE_ONLY
DUE_FOR_REVIEW
ADAPTIVE
```

#### Canonical selected-strategy start (#547)

The internal authenticated flat start supports explicit server-authorized `MANUAL_SET`,
`RANDOM_COUNT` and `RANDOM_PERCENTAGE` configurations alongside the unchanged `ALL`
default. The existing owner/full-content-editor check supplies author authority;
participant overrides cannot grant selection authority. This is a dark application
boundary, not a new start endpoint, assignment implementation or public activation.

The resolved policy captures the exact typed configuration and provenance. Historical
`ALL` canonical JSON/hashes and start fingerprints retain their original representation.
Non-default selection participates in command identity, so reusing a key with another
configuration conflicts. Random selection derives its context from the server-created
canonical receipt ID, never a client seed, selected result or display order.

The existing start transaction materializes the form and writes immutable
`attempt_form_selection` metadata before completing the subject/lifecycle/trace/receipt.
`attempt_form_item` and the existing option-order tables retain the exact delivered IDs
and order; metadata stores configuration/version and bounded seed provenance/fingerprint,
never raw seed/key material or rejected candidates. A committed replay reads its saved
acknowledgement without selecting again, including when seed configuration is unavailable.
A failed strategy or reached persistence fault rolls back all start-owned writes.
Non-default empty selections cannot start an attempt. Missing evidence on an older form
stays explicitly absent; the additive migration does not infer or backfill it.

The original standalone `materialize` boundary remains compatible; canonical start uses
`materializeSelected` to require metadata persistence in the same transaction. There is
no second start orchestrator. Structured/stratified selection remains gated by #546/#604;
formal D38 activation still requires real composition and conformance in #668. A valid
strategy test double proves only this extension boundary, not an algorithm or formal flow.

### Question ordering policy

Candidate strategies:

```text
AUTHORED
SHUFFLED_PER_ATTEMPT
STABLE_PER_USER
STABLE_PER_ASSIGNMENT
STABLE_PER_SHARE_LINK
STABLE_PER_COHORT
SEEDED
DIFFICULTY_ASC
DIFFICULTY_DESC
TOPIC_GROUPED
TOPIC_INTERLEAVED
ADAPTIVE
```

### Answer ordering policy

Candidate strategies:

```text
AUTHORED
SHUFFLED_PER_ATTEMPT
STABLE_PER_USER
STABLE_PER_ASSIGNMENT
STABLE_PER_COHORT
SEEDED
```

Question-level constraints override general shuffling where necessary.

### Delivery policy

Candidate modes:

```text
ALL_AT_ONCE
SECTION_AT_ONCE
ONE_AT_A_TIME
PREFETCH_NEXT
PROGRESSIVE
```

### Navigation policy

The [approved ONE_BY_ONE decision](./decision-register.md#one-by-one-navigation) preserves the legacy answer-before-next, no-skip default and also requires an authorized configuration that allows skipping and returning to unanswered questions. One-at-a-time delivery does not itself select either navigation behavior. Resolve the configuration before start and preserve it in the attempt policy; ordinary choice and assignment binding follow the authorized launch context.

Candidate modes:

```text
FREE
SEQUENTIAL
SEQUENTIAL_WITH_BACKTRACK
SECTION_LOCKED
BRANCHING
```

### Submission policy

Defines:

- draft availability;
- autosave support;
- answer requirement;
- skip behaviour;
- single or batch submission;
- answer locking;
- idempotency;
- completion confirmation;
- automatic submission.

### Disclosure policy

Defines independent rules for:

- correctness;
- per-question score;
- total score;
- correct answer;
- explanation;
- hints;
- rubric;
- grader comments;
- participant answers;
- cohort statistics.

### Timing policy

Defines:

```text
NONE
TOTAL_ATTEMPT
PER_SECTION
PER_QUESTION
COMBINED
```

It also defines availability, deadline, grace periods, and expiry behaviour.

### Pause policy

Candidate values:

```text
DISABLED
IMMEDIATE
AFTER_CURRENT_SUBMISSION
BETWEEN_SECTIONS
LIMITED_COUNT
LIMITED_DURATION
MODERATOR_ONLY
```

### Attempt policy

Defines:

```text
UNLIMITED
FIXED_COUNT
ONE_PER_PERIOD
ONE_PER_REVISION
MANUAL_RESET
```

It also defines cooldown, retake selection, and result-selection rules.

### Grading policy

Candidate strategies:

```text
BINARY
PARTIAL_CREDIT
NEGATIVE_MARKING
WEIGHTED
MANUAL
RUBRIC
CONFIDENCE_WEIGHTED
MASTERY
UNGRADED
```

### Review policy

Defines:

- review eligibility;
- release timing;
- review duration;
- content visible in review;
- revocation behaviour;
- whether only incorrect answers are shown.

### Result policy

Defines:

- participant visibility;
- author visibility;
- assignment reporting;
- pass thresholds;
- section thresholds;
- best/latest result selection;
- leaderboard behaviour;
- certificate eligibility.

---

## Typed Policies, Not a Generic Rules Engine

Policies are typed Java records or value objects.

For example:

```java
public record TimingPolicy(
        TimingMode mode,
        Duration totalDuration,
        Map<SectionId, Duration> sectionDurations,
        Duration defaultQuestionDuration,
        Instant opensAt,
        Instant deadline,
        Duration gracePeriod,
        ExpiryAction expiryAction
) {}
```

Canonical JSON acts as:

- a persistence boundary;
- a hashing boundary;
- a compatibility boundary;
- an operational inspection format.

It must not become an arbitrary expression language or generic runtime workflow engine.

Algorithmic behaviour belongs behind narrow interfaces:

```java
interface QuestionSelectionStrategy {
    SelectionResult select(SelectionContext context);
}

interface QuestionOrderingStrategy {
    OrderedQuestions order(OrderingContext context);
}

interface AnswerOrderingStrategy {
    OrderedOptions order(AnswerOrderingContext context);
}

interface GradingStrategy {
    GradeDecision grade(GradingContext context);
}

interface ReviewReleaseStrategy {
    ReviewDecision evaluate(ReviewContext context);
}
```

Each implementation must have a stable version identifier.

---

## Policy Validation

A central validator must reject unsupported or dangerous combinations before an attempt exists.

Examples:

```text
ALL_AT_ONCE
+ future questions hidden
= invalid
```

```text
ADAPTIVE v1 selection
+ fully precomputed fixed form
= invalid (v1 requires a progressive form)
```

```text
MANUAL grading
+ immediate final score release
= invalid
```

```text
correct answer released after submission
+ scored answer editable after submission
= invalid answer oracle
```

```text
timed protected assessment
+ unlimited participant-controlled pause
= invalid or explicit high-risk override
```

```text
branching navigation
+ client-selected next question
= invalid
```

The validator should distinguish:

- structurally invalid policy;
- unsupported combination;
- unauthorized override;
- insufficient content;
- incompatible revision structure;
- unavailable algorithm version.

Failures return stable RFC 7807 responses and create no partial attempt.

---

### Built-in practice preset and legacy mapping (#516)

`AttemptPresetService` exposes one code-defined `FREE_PRACTICE/v1` through
`AttemptPresetServiceImpl`. `BuiltInPracticePreset` supplies the complete typed #515 tuple
for explicit immutable `ContentPolicy` revision metadata. It reads no mutable quiz configuration.
The [ordinary start](#dark-atomic-authenticated-all-start-600) consumes this internal
catalogue. [Managed publication](managed-presets.md) has its own version lifecycle.

The frozen defaults follow #612 A01/A02, D01–D03, D06 and R01: `ALL` selection, authored
question/option order, `ALL_AT_ONCE` delivery, `FREE` navigation, untimed/no pause, authored
hints on request, immutable accepted responses and immediate per-item feedback after acceptance.
Final total and complete review follow completion. `requireAllAnswers=false`, completion
confirmation is required and the pass threshold is `7000` integer basis points. Other typed
disabled/not-configured dimensions retain the #515 values. Later participant choices and
authorized overrides are resolver work; they do not mutate this preset version.

`LegacyPracticeRequest` mapping version `1` accepts exact legacy mode names and trusted
server-prepared launch facts. It only describes a **new** launch. The caller must establish
identity, resource/organization/membership/visibility access, full question-and-answer editing
authority and authorized policy versions; role labels and client-supplied identifiers cannot
supply those facts. `AuthorizedPresetPolicy` references an unmodified preset policy version,
not a managed or overridden policy disguised as a built-in default.

| Input | Internal outcome |
|---|---|
| Unauthenticated or missing/ambiguous resource authority | `Unavailable`; no owner/default elevation. |
| Ordinary owner/full-content-editor without an explicit selection | The established built-in default; no additional practice grant or ambiguity from other alternatives. |
| Take-only with zero / one / multiple authorized alternatives | `Unavailable` / mapped supported preset / `ChoiceRequired`. No first-item selection or filtering away unsupported alternatives. |
| Explicit policy version selection | It must occur in the captured authorized alternatives, even for an owner. Unknown preset/version is unsupported; no built-in fallback. |
| Assignment, including an owner/full editor | `LegacyOnly(ASSIGNMENT_REQUIRES_BOUND_POLICY)`; this mapper supplies no replacement assignment policy. |
| `ALL_AT_ONCE` with unambiguous compatible authorization | Mapped preset reference plus selected authorized policy-version identity; that identity is absent for the full-rights default. The quiz timer flag does not make this mode timed. |
| `TIMED` with an explicitly disabled quiz timer and an unambiguous authorized untimed preset/default | Mapped untimed preset. An inactive stored duration does not participate. |
| `TIMED` with enabled / unknown quiz timing | Explicit `LegacyOnly` / `Unavailable`; no dropped timer or invented duration. |
| `ONE_BY_ONE` | Explicit `LegacyOnly`; never silently changed to all-at-once delivery. |
| Unknown mapping version, mode or selected preset/version | Explicit `Unsupported`; exact symbols/versions only. |

Assignment classification takes precedence over ordinary preset mapping. Within an ordinary
launch, the authorized preset reference/version is checked before delivery/timing limitations:
an unsupported version returns `Unsupported(UNSUPPORTED_PRESET)` even for `ONE_BY_ONE` or
`TIMED` with enabled/unknown quiz timing. A supported v1 keeps the mode outcomes listed above.

All outcomes are classifications, not authority to route to a retained engine. In particular,
`LegacyOnly` requires separate current eligibility checks before any future routing. No mapping
outcome starts an attempt, creates a form/snapshot, consumes an allowance, starts a clock or
releases feedback. Input and choice collections are defensively copied, duplicate policy-version
identities are rejected, and failure messages contain fixed reasons rather than input content.
Existing attempts and historical engine/policy evidence are never reinterpreted.

For example, an old client requesting `TIMED` with the quiz timer off and one authorized
`FREE_PRACTICE/v1` policy receives a compatible resolver input. Two ambiguous alternatives
produce a choice requirement. Required assignment timing remains outside this mapper and cannot
be removed by the disabled quiz flag. These are unit-level mapping outcomes, not HTTP-start proof.

The complete golden tuple and a fixed SHA-256 of a small, explicitly sorted **test-only** JSON
fixture guard version stability and serialization reconstruction. They define no production
canonical format/hash and never read document content. Additional tests cover mapping/version
boundaries, immutable captures, denied/ambiguous inputs and the absence of runtime wiring or
repository/provider/clock dependencies. No JPA read/write path is added, so N+1 does not apply.

Integration ownership remains #517 precedence/canonical bytes/hashes, #518 snapshot persistence,
#600 actual dark start, #833 public choice and current-access revalidation, #609 activation and
#668 formal/timed conformance. HTTP/API summary/OpenAPI contracts, current security rules,
legacy success/error responses, database schema, retry policy and frontend behavior are unchanged.

### Canonical practice-policy resolution (#517)

`AttemptPolicyResolver` is an internal application interface. It consumes trusted server facts
for an already selected ordinary `FREE_PRACTICE/v1` policy and returns an immutable
`PolicyResolution`. The implementation does not load identity, grants, revisions, assignments,
documents or accommodations, create attempts, persist snapshots, or activate an execution route.
The caller must establish current resource authority and revision existence and revalidate at
actual start. Prepared grant facts in unit tests are not integration proof of authorization.

The supported precedence is:

1. Fixed platform-safety invariants and the exact code-defined preset defaults.
2. Explicit immutable content metadata: quiz revision ID, revision schema and flat structure.
3. Authorized author choices within the supported typed allow-list.
4. Authorized participant choices within the exact values permitted by the preset/author.
5. Aggregate validation through the existing `ResolvedAttemptPolicy` constructor.

Only answer-option order (`AUTHORED`/`SHUFFLED_PER_ATTEMPT`) and authored hints
(`ON_REQUEST`/`DISABLED`) are override inputs in this increment, following A03/A04/R01. Each source
carries explicit allowed-value sets resolved by the server; an empty set grants no change.
For example, an author may disable hints and permit the participant only `DISABLED`; an attempted
`ON_REQUEST` choice then fails instead of silently restoring the preset default. Where both values
are explicitly permitted, a participant choice wins over the author choice. An explicitly selected
value receives that source even when it equals the preset default. Missing choices retain the
previous source/value. Input list/set iteration order never establishes precedence.

Identity, access, scoring, pass thresholds, submission/retry semantics, release, versions and
integrity have no generic override channel. The content metadata retains #597's typed structural
constraints. Per-question shuffle restrictions and exact option order remain #521's responsibility:
a global shuffled strategy does not authorize shuffling a protected question. Question-count,
question-order, managed-preset, assignment and accommodation extensions retain their own owners;
their unsupported values are not enabled by this resolver. No derived timing/arithmetic rule is
introduced for the untimed baseline.

Resolver, canonical format and source versions are exactly `1`; the hash algorithm is exactly
`SHA-256`. Unknown versions/algorithms, duplicate sources, duplicate settings and disallowed values
fail explicitly without a partial result or permissive fallback. Existing preset/version errors
retain their typed non-sensitive failures. Collections are defensively copied. The service has no
clock/random/provider/persistence dependency, so independent instances and concurrent invocations
produce the same result from the same facts.

Canonical format v1 is project-owned compact UTF-8 JSON, **not RFC 8785**. Its envelope contains
`resolverVersion`, `canonicalVersion`, `hashAlgorithm`, `preset`, `policy` and `provenance`.
Properties and map keys are sorted alphabetically, enum names are symbolic, UUIDs are lowercase,
and integers/booleans retain their JSON scalar types. Policy constructors normalize category
arrays; semantically ordered arrays are never generically sorted. The codec owns an isolated
mapper, independent of application JSON configuration. A material representation change requires
a new supported format/version and explicit golden evidence.

Provenance has one entry per effective-policy scalar leaf, using dotted paths and `[index]` array
positions. Each entry contains a closed source name and version. Content leaves originate from
`REVISION`; `schemaVersion` and integrity leaves from `PLATFORM_SAFETY`; remaining unchanged leaves
from `PRESET`; supplied choices from `AUTHOR` or `PARTICIPANT`. The lowercase hexadecimal hash
covers the complete envelope, including provenance. Equal values selected from different actual
sources can therefore have different hashes. The hash identifies resolution evidence; it is not
an authorization token, command identity or replacement for the captured policy. Only the bounded
policy structure is encoded/hashed; no document bytes or source text are read.

Independent frozen fixtures in `attempt-policy-resolution/` cover the baseline and a composition.
Tests cover every leaf's source, explicit equal-value choices, source/property/collection
permutations, semantic changes, forbidden choices with successful controls, unknown versions,
duplicate inputs, defensive copies, concurrent calls and reconstruction with a separate codec.
These are pure component/contract proofs, not database restart or actual-start integration.
No JPA read/write path changes, so N+1 is inapplicable.

Metrics `attempt.policy.resolutions` and `attempt.policy.resolution.sources` use only bounded
outcome/reason/source/version labels; they carry no policy values, IDs or sensitive rationale.
Telemetry failure cannot change a result or replace its original rejection. No new alert threshold
is selected for this resolver. #518 owns persisted snapshot verification, #600 actual start,
#666 any authorized preview and #609 activation. Existing HTTP/OpenAPI/security contracts and
legacy routes remain unchanged.

### Immutable resolved-policy snapshot storage (#518)

`PolicySnapshotService` is an internal application interface for already authorized server callers.
It stores #517's exact canonical UTF-8 representation, including effective values, preset reference
and per-leaf provenance, with a stable server-supplied snapshot UUID. `attempt_policy_snapshot`
also stores the snapshot/resolver/canonical versions, algorithm/hash and immutable quiz-revision
reference. The UUID is the replay identity; a hash alone is neither identity nor authorization.
Equal policies under different snapshot UUIDs are separate evidence, not globally deduplicated.

`createOrReplay` verifies the incoming evidence before writing. Its unique root key serializes
concurrent identical and conflicting requests, and no existing payload is overwritten. A current
locking read uses `FOR UPDATE OF s` to lock only the snapshot while retaining the revision-owner
scope check. Independent snapshot IDs referencing one revision do not upgrade their shared FK
locks on that revision. The read verifies the winner: exact replay returns the same evidence;
different evidence under that ID is a typed conflict. Both JDBC and JPA callers can include the
write in their transaction; a later outer rollback cancels a new snapshot. Ordinary reads retain
the caller's isolation semantics. In an older `REPEATABLE_READ` snapshot, use the returned replay
value rather than expecting an ordinary read to see another transaction's commit.

The trusted `revisionOwnerId` scope is resolved by the server and checked against the immutable
revision. It is not the current participant ID and grants no quiz/assignment/participant authority.
The actual caller must enforce those checks at its own boundary. Missing and foreign target IDs
share `SNAPSHOT_UNAVAILABLE`. `PolicySnapshotReference.Legacy.NO_SNAPSHOT` explicitly returns
legacy/no-snapshot without resolving settings or writing anything. A missing required target
snapshot is never automatically classified as legacy. Existing attempts receive no backfill or
new engine binding; #600 owns atomic start and #609 owns public activation.

Every stored read checks the exact supported versions/algorithm, revision binding, complete
structurally valid provenance, strict named JSON fields/types, exact canonical bytes and SHA-256.
Unknown versions, corrupt hashes, duplicate/unknown/missing JSON fields, coercion, trailing data,
changed canonical representation and impossible provenance fail closed. Verification never calls
the current preset service, re-resolves current grants/settings, or reads/hashes document bytes.
Hash verification detects corruption; it is not protection against an administrator replacing
both a payload and its digest. Application immutability comes from the write-only-once port and
the insert/no-op/compare transaction. There is no update/delete operation in that port.

V87 is additive, preserves the exact JSON string using text storage, validates version/hash/JSON
shape, indexes the immutable revision and restricts deletion of a referenced revision. There is
no FK to the legacy attempts table. Before any target writes, application rollback can leave this
empty table in place. After target writes, preserve retained evidence and use a forward fix rather
than dropping/rebuilding snapshots. Future erasure/lifecycle work retains its own decision gates.

`attempt.policy.snapshots` uses closed operation/outcome/version labels without payloads, hashes,
IDs or provenance values. `verified` means the service verified and returned evidence; it does not
claim that an enclosing transaction has committed. Telemetry failure cannot change the operation.
Database/JSON failures cross the service boundary as content-free typed errors without raw causes.

Focused tests use real MySQL transactions for migration, identical/different concurrent writes,
rollback after actual INSERT, commit acknowledgement loss/reconciliation, recreated-service reads,
JPA transaction participation, corruption and scoped isolation. Frozen #517 fixtures verify byte
compatibility independently of the resolver. Each single-snapshot read uses one joined metadata
query across a multi-revision fixture; no JPA relationship-loading path is introduced. These tests
prove the store, not an activated participant start, assignment, accommodation or offline package.

## Example Policy: Approved Free-Practice Baseline

This is a conceptual excerpt of the approved target in [#612](https://github.com/Gegcuk/QuizMaker/issues/612) and [#687](https://github.com/Gegcuk/QuizMaker/issues/687), not a complete serialized DTO or a claim of runtime availability. The complete typed schema also represents disabled/not-configured dimensions explicitly.

This is the default training context for a full-rights user. A take-only participant receives these settings only when the creator's applicable authorized policy supplies them; this example is not a universal participant fallback.

```yaml
schemaVersion: 1
preset: FREE_PRACTICE/v1

content:
  revisionId: quiz-revision-42
  formMode: PRECOMPUTED

questionSelection:
  strategy: ALL

questionOrdering:
  strategy: AUTHORED

answerOrdering:
  strategy: AUTHORED

navigation:
  mode: FREE

delivery:
  mode: ALL_AT_ONCE

submission:
  completionConfirmationRequired: true

answerChange:
  allowedUntil: NEVER_AFTER_SUBMISSION

disclosure:
  hint: ON_REQUEST
  correctness: AFTER_EACH_SUBMISSION
  questionScore: AFTER_EACH_SUBMISSION
  correctAnswer: AFTER_EACH_SUBMISSION
  explanation: AFTER_EACH_SUBMISSION
  totalScore: AFTER_ATTEMPT

timing:
  mode: NONE

pause:
  mode: DISABLED

grading:
  strategy: BINARY

review:
  availability: AFTER_ATTEMPT
  content:
    - SUBMITTED_ANSWERS
    - CORRECTNESS
    - CORRECT_ANSWERS
    - EXPLANATIONS
```

An accepted answer is locked before protected feedback becomes available. There are no within-attempt answer retries. Before start, permitted option shuffling is computed by the server and its exact stable-ID order is persisted; clients never reshuffle an active form. Final submit carries no answer payload. Confirmed unanswered items receive no credit without becoming accepted incorrect answers. The [initial personal-practice retention decision](./decision-register.md#initial-practice-history-retention) keeps detail and result evidence without age-based cleanup until retention is explicitly revisited. The separate [account-deletion decision](./decision-register.md#account-deletion-history-scope) deletes the user's personal training history while preserving non-training history from that operation; other record classes remain separately scoped.

---

## Example Policy: Approved Formal Conformance Fixture

[#668 D38](https://github.com/Gegcuk/QuizMaker/issues/668) defines this exact target fixture. It is a conformance requirement before formal activation, not a second initially active preset. The excerpt omits other typed dimensions and authentication fields rather than defining a complete wire schema.

```yaml
schemaVersion: 1

content:
  revisionId: formal-fixture-revision
  formMode: PRECOMPUTED
  fixtureBankSize: 40

questionSelection:
  strategy: RANDOM_COUNT
  totalCount: 20
  fixtureComposition:
    MCQ_SINGLE: 8
    MCQ_MULTI: 4
    TRUE_FALSE: 4
    FILL_GAP: 2
    ORDERING: 2

delivery:
  mode: ONE_AT_A_TIME

navigation:
  mode: SEQUENTIAL
  allowSkip: false
  allowBacktrack: false
  requireAnswerBeforeNext: true

answerChange:
  allowedUntil: NEVER_AFTER_SUBMISSION

disclosure:
  totalScore: AFTER_DEADLINE
  passFail: AFTER_DEADLINE
  correctness: NEVER
  questionScore: NEVER
  correctAnswer: NEVER
  explanation: NEVER

timing:
  mode: TOTAL_ATTEMPT
  duration: PT30M
  gracePeriod: PT0S
  effectiveExpiry: EARLIEST_APPLICABLE_DEADLINE

pause:
  mode: DISABLED

attempts:
  limit: FIXED_COUNT
  count: 1
  activeLimit: 1

grading:
  strategy: BINARY
  pointsPerItem: 1
  passThresholdBasisPoints: 7000

review:
  availability: NEVER

access:
  audience: AUTHENTICATED_ROSTER
```

The versioned deterministic fixture selects and persists the expected twenty-item form from forty immutable items. The family counts above describe that fixture's expected output, not additional runtime stratification. Passing requires 14/20; expiry is the earlier of assignment close and start plus 30 minutes. Final submit contains no answer payload. Guests, sections, accommodations, manual grading, Offline, Adaptive, Branching, and Live are excluded from this baseline.

---

## Attempt Creation

Starting an attempt is a single server-owned operation.

Before applying start limits or composing the snapshot, resolve the authorized launch context described above: full-rights default training or a creator-policy-bound run. When several ordinary-launch policies are authorized and selection is ambiguous, return the [choice-required outcome](./decision-register.md#ambiguous-ordinary-policy-selection) before creating an attempt or consuming its allowance. After a valid choice, revalidate start eligibility and persist that context's policy/version and effective settings atomically with the attempt. Missing or ambiguous access cannot be replaced with a more permissive practice policy.

A recommended transaction flow is:

1. resolve the entry resource;
2. resolve participant identity or exact capability;
3. check assignment visibility and eligibility;
4. verify opening time, deadline, revocation, capacity, and attempt limits;
5. load the immutable quiz revision;
6. capture the exact preset and assignment versions;
7. apply permitted accommodation overlays;
8. apply only authorized overrides;
9. validate the complete configuration;
10. persist the resolved policy snapshot;
11. create the participant subject binding;
12. create the attempt;
13. construct and persist the fixed form, or initialise a progressive form;
14. persist initial execution and lifecycle state;
15. append `AttemptStarted` evidence;
16. commit;
17. return the participant-safe representation.

If any required stage fails:

- no participant-visible attempt exists;
- no partial form is published;
- no attempt limit is consumed;
- no orphan snapshot remains;
- the failure is observable without exposing sensitive data.

Attempt creation must support canonical idempotency.

Concurrent start requests with the same semantic operation must not create duplicate attempts or consume multiple allowed attempts.

### Dark atomic authenticated ALL start (#600)

`AttemptStartService` composes the existing publication, contract, policy, form, subject,
lifecycle, receipt and trace boundaries in one database transaction. #600 introduced the
internal command. [Public practice](../testing-guide.md#public-practice-start-and-result-processing-609)
now uses this service through a separately gated v2 route. Existing v1 `AttemptService`
routes remain authoritative for legacy attempts.

The command names a quiz, exact published revision/publication version, preset, launch
context, legacy mode mapping, answer ordering and canonical command key. It accepts no
user/owner/subject ID, supplied allowed actions, form items or answer keys. Authentication
uses #536's supported server principal. `QuizPracticeSourceService` locks active-user,
effective permissions, quiz and publication metadata through commit. The owner qualifies
for the approved practice default. A non-owner qualifies only with the existing
`QUESTION_UPDATE` gate plus `QUESTION_ADMIN` or `QUIZ_MODERATE`, which confer full
question/answer editing in the current feature. Role names, `QUIZ_UPDATE`, `QUIZ_ADMIN`
alone and take-only access do not confer that authority. There is no organization-bound
launch in this slice; assignment/organization integration remains #534. Creator-authorized
take-only policy selection requires its real policy source and #833 integration; no
client-supplied grant or implicit public-quiz practice grant is introduced here.

A fresh start requires the current publication reference and the real, already bound
#701 contracts. It declares the complete #598 revision scope, resolves `FREE_PRACTICE/v1`,
persists its snapshot, materializes ALL items in authored order, binds the subject,
applies the #523/#527 start decision and persists `IN_PROGRESS/NOT_STARTED`. `FORM_CREATED`
and `ATTEMPT_STARTED` trace events and the #599 receipt commit with these writes.
The initial form uses authored option order or the approved participant-selected
`SHUFFLED_PER_ATTEMPT` order under the existing question constraints. Only the flat,
untimed mapping is supported. Legacy `TIMED` with an explicitly disabled timer retains
the approved untimed mapping. Legacy `TIMED` with an enabled or unknown timer,
assignments, unknown modes and unsupported presets cannot trigger a mutable-content
or legacy fallback.

The acknowledgement contains only attempt/form/revision references, the original state
version and replay classification. Identical retries, including after restart or lost
commit acknowledgement, use the persisted receipt. Reusing a key for changed input
conflicts. A later publication makes an old reference stale for a **fresh** command,
but an authorized replay still returns its original acknowledgement. Current account
and resource authority is checked before every receipt lookup. The command fingerprint
covers bounded request metadata, not the full document/question content. Different keys
remain independent under the existing unlimited practice policy; no new quota or retry
policy is introduced. Offline starts are unsupported: after reconnecting, the caller
reconciles with the authoritative server using the same semantic command identity.

All component writes join #599's REQUIRED transaction. A returned value is provisional
when the caller owns an outer transaction. A reached write failure rolls back all new
start evidence; existing publications/bindings remain intact. Unknown commit outcomes
retain that classification and require the same request, without automatic re-execution
or switching engines. Typed internal errors expose no rejected content or underlying
database diagnostics. The `quizmaker.attempt.start` metric uses only fixed version and
outcome labels; `start_returned` deliberately does not claim an outer transaction committed.

Outer transactions must now be `READ_COMMITTED`; older RR snapshots are rejected before work.
An RC caller can observe publication committed after an earlier read. Current reads cover revision roots,
items, question/option contents, contract membership and snapshot/form write checks.
Contract scope takes canonical question locks before shared aggregate reads, so two
independent starts do not need to upgrade shared question locks. The ordinary revision
read API retains its snapshot semantics; write composition uses `findByIdForShare`.
SQL conflicts are classified at the first diagnostic-sanitizing service boundary,
including identity, question contracts, snapshots, forms, option order, subjects,
lifecycle and trace. The internal `DatabaseConflictException` carries only a fixed
kind, with no driver cause, suppressed exceptions or SQL message. Start/receipt maps
MySQL `1213` to `RETRYABLE` and `1205` to `IN_PROGRESS`; ordinary storage failures keep
their existing unavailable reason. Neither classification introduces an automatic retry
or overrides commit uncertainty.

`AttemptStartMySqlIntegrationTest` composes real publication, five-family bindings and
start services, with external storage replaced at its port. It covers successful
AUTHORED/shuffled starts, fresh-transaction rollback, concurrent identical/conflicting
requests, receipt recovery, current-access denial and bounded relationship reads.
Regression cases publish after an outer snapshot, exercise outer rollback after successful
composition, and force actual authorization and nested question-lock deadlock/timeout
errors at RC before an explicit retry; unsupported caller levels have explicit rejection tests. Separate fault
injection at each SQL dependency boundary verifies safe reason propagation, rollback and
same-key recovery; it does not replace the real InnoDB conflict scenarios. Receipt tests
also preserve `UNKNOWN_OUTCOME` for completion failures carrying a sanitized conflict.
`AttemptStartValidationTest` checks malformed input without protected lookup or writes.
Public delivery, answer acceptance, feedback/release and API activation remain their
separate integration outcomes; this service does not claim those flows are enabled.

---

## Immutable Quiz Revisions

A mutable quiz is an authoring workspace.

A quiz revision is immutable delivery content.

A revision contains or references immutable versions of:

- question text;
- stimulus material;
- options;
- stable option IDs;
- response schema;
- correct-answer interpretation;
- explanation;
- hints;
- scoring contract;
- topic and difficulty metadata;
- authored order;
- section membership;
- case-block membership;
- shuffle restrictions;
- rubric;
- branching graph where applicable.

Editing a quiz after publication creates another revision.

It must not modify:

- existing assignments;
- active attempts;
- completed attempts;
- historical scoring;
- review content;
- learning sessions already started from the previous revision.

A physical deep clone and a strictly immutable versioned representation may be implementation alternatives, but their external semantics must be identical.

[#612 D04/D05](https://github.com/Gegcuk/QuizMaker/issues/612) selects explicit authorized publication and forms that retain revision references plus exact item/option order. An ordinary draft save does not publish. External media whose immutability and retention cannot be guaranteed needs retained snapshot/reference evidence; storing a URL alone does not prove that guarantee.

The [22 October initial image-publication decision](./decision-register.md#initial-stored-image-publication) requires an image already saved in platform-controlled storage, uploaded by the author or produced through an existing managed pipeline. Automatic external-URL import is deferred. An external-only image reference requires the stored image to be supplied before new publication; an already managed, authorized image can be reused without another upload. Publication binds the exact retained image version, not a mutable object key or transient delivery URL. Validate existence/readiness and applicable use authority server-side, and coordinate publication with removal/replacement so it cannot claim a complete binding to unusable evidence.

The first-stage decision preserves existing quiz APIs, active/historical attempts and the approved legacy path until compatible activation. It neither reconstructs past images from today's remote content nor expands #597/#818 or introduces a new fetching policy.

The [22 October ordinary-removal decision](./decision-register.md#referenced-image-author-removal) removes an image from the author's available materials while retaining the exact image version and bindings required by existing revisions and attempts. Do not refuse list removal merely because those references exist. Removal does not unpublish the quiz, change its original image/regions, revoke ordinary access or block permitted new attempts on the unchanged published revision. Existing reads remain subject to normal authority and release checks; the removed image is no longer offered for new selection. This action must not be presented as physical erasure of referenced bytes.

For a completed attempt with intact immutable form, image bindings, answers and result, the [22 October review decision](./decision-register.md#completed-review-unavailable-image) shows permitted available content with an explicit marker when an image is temporarily unavailable. Do not fail the whole review solely for that image or present it as fully available. Original references and grades remain unchanged; no substitute image, partial authoritative form or new snapshot is created. Missing/corrupt form evidence and uncertain authorization still follow their existing failure/denial contracts.

[Q36](./decision-register.md#preparation-batch-approved) separately covers completed review after an authorized exceptional display restriction: hide the prohibited part with an explicit marker, retaining only the independently permitted remainder. [Q57](./decision-register.md#exceptional-material-display-authority) requires a platform operator with a dedicated scoped permission and a recorded reason to impose that restriction, including an operator of an isolated installation. Teacher or organization-administrator status alone is insufficient. Enforce the prohibition on affected representations/delivery paths without rewriting immutable revisions; do not automatically alter grades/certificates. [Q63/Q66](./decision-register.md#exceptional-material-and-backup-lifecycle) limit initial grounds to confirmed disclosure of others' personal data, secrets/closed information or absence of permission to use material, and allow verified, recorded lifting by an authorized operator, including the original operator. Ordinary instructional errors/obsolescence use new revisions and applicable correction rules. Physical erasure requires Q64's separate authority/safeguards and an admissible request; Q65 governs authorized backup erasure. Active-attempt integrity/cancellation and ordinary author removal retain their own contracts.

[Q69–Q71](./decision-register.md#historical-original-erasure-approved) permit exceptional physical erasure of historical originals for confirmed grounds, require explicit resolution of preservation conflicts and set the working-storage deletion target. Storage lifetime, pre-existing draft/copy/republication references, restriction/lifting/erasure execution, case verification, unavailable-content handling and delivery ownership remain [implementation/coverage gates](./open-questions.md#oq-media). The completed-review decision selects no active-attempt behavior, timer pause, compensation, retry schedule or permanent-loss recovery policy.

The [approved Q01/Q02/Q11 batch](./decision-register.md#quiz-certificate-batch-approved) extends ordinary-removal survival to existing authorized draft bindings, while new selection/copy still needs an available authorized asset. Initially no automatic physical cleanup of ordinarily removed unreferenced images is enabled. During an active attempt, temporary image unavailability is explicit and does not automatically alter clocks; an organizer with the relevant scoped authority may compensate a verified fault through an eligible extension or a separate new-attempt allowance. Absolute assignment close and immutable finalized evidence remain protected. Permanent loss/corruption, exceptional erasure and storage-lifecycle evidence retain their separate gates.

### Retained saved-image boundary (#830)

Question creation/update prepares platform-owned images outside the authoring transaction,
then writes `saved_image_bindings` in the same transaction as the question. Each asset has
one `saved_image_versions` identity; replacing an image requires a new asset, not a metadata
edit. The identity includes an independently retained object key, trusted source ETag,
MIME type, byte size and dimensions. A media row's optimistic-lock version and CDN URL
are not image-generation identities. Client-provided delivery URLs are stripped from
question content and cannot choose the retained object.

Preparation first commits a durable pending identity. The storage port conditionally copies
the captured source generation to its server-owned `retained-images/` key and verifies
destination identity/metadata. That key is never offered as a client upload target.
After response loss or restart, the same identity is reconciled before another copy is
attempted. An unknown destination outcome or changed source fails closed; it never
silently substitutes newer source bytes. Storage calls run outside SQL transactions;
the subsequent transaction rechecks current ownership/library state under an asset lock.
These separate transactions discard any OSIV read cache before loading authoritative state;
a request-scoped persistence context must not reuse ownership from before the storage wait.
Existing caller-owned transactions are preserved, and preparation rejects provider work inside them.
Question and binding writes roll back together; a prepared but unbound object is internal
evidence, not a saved draft or published revision. No automatic physical cleanup is enabled.

`DELETE /api/v1/media/{assetId}` ordinarily removes a READY image from selection using
`library_removed`, without deleting either source or retained bytes. Existing question
bindings and question/article reads survive; repeated removal is idempotent. New question
references and article hero/inline selections reject removed images, including an old
reference that was detached and subsequently re-added. Existing question validation
continues to use HTTP 400 for invalid media; preparation conflicts/unavailability use
409/503 `ProblemDetail` and leave the question unchanged. Document deletion keeps its
existing behavior.

`POST /api/v1/media/{assetId}/restore` requires `MEDIA_DELETE` plus current ownership or
the existing media/article/system administrator authority. It verifies the exact retained
object outside SQL, rechecks authority in the write transaction, and returns the existing
`MediaAssetResponse` shape. Identical retries are idempotent. Expected errors are 401/403,
404 for an unavailable restorable identity, 409 for a conflicting identity, and 503 for
storage unavailability; a failed restore leaves library state unchanged. Library reads
and restored responses return the retained generation's key, URL and image metadata,
even if mutable source metadata now describes something else. The endpoint belongs to
the `media` OpenAPI group linked from `/api/v1/api-summary`.

`RetainedImageService.acquireForPublication` is an internal consumer contract. Its caller
must recheck current resource/publication authority and the current referenced assets in
the supplied transactional authorization callback. An asset ID or historical evidence row
alone grants no copy/publication authority. Acquisition returns existing binding/version
identities and exact object metadata, including after ordinary removal; it creates no
revision and performs no provider I/O. The #700 service below owns the real revision/current-pointer
transaction, complete publication validation and combined publication/removal conformance.
This boundary does not activate target execution or change grading/feedback policy.

Apply additive migration V92 before running this application version. Storage credentials
must support HEAD, conditional CopyObject and the existing public-image ACL; the retained
prefix must not be subject to an automatic object-expiration rule. Adapter tests use a fake
provider and do not certify deployment bucket permissions/lifecycle configuration. V92 defaults existing
assets to available and creates no invented historical generations or bindings. Legacy
unbound question/article reads retain their existing projection until a prospective version
is prepared. A new save can establish a binding while the image remains selectable. An unchanged legacy
reference can also adopt an already retained version after ordinary removal, using the current
reference read from the freshly locked question. This creates a prospective binding, not a
reconstruction of past image generations. A detached or newly selected reference still requires
an available library asset. Removal can preserve current legacy bytes but does not prove past
publication identity; acquisition rejects an unbound reference until that authorized save.
Quiz import treats attachment and nested media asset IDs in the external payload as new selections,
including upserts; exported IDs do not carry retained-use authority. Its per-quiz transaction checks
current ownership/administrator rights, READY image metadata and library availability using ordered,
batched locking projections. These scalar reads bypass stale managed media entities, and locks remain
held through question persistence and commit. Dry runs perform the same checks without writes or
storage calls; skipped duplicates keep their existing no-write behavior. A failed item rolls back its
quiz/questions while other valid items may succeed through the existing import summary contract.
An authorized import committed before removal remains editable through the legacy-reference transition;
a new import after removal cannot manufacture that prior-reference evidence. Import does not claim
that an unbound reference is an immutable published generation; publication acquisition still requires
a binding established by the authorized question writer.

Question writes refresh the locked question even in a caller-owned transaction, without clearing
unrelated pending changes. Removal likewise refreshes asset state under its lock and routes an
image finalized since the initial read through retained removal rather than marking it deleted.
Preserve the new tables
and retained objects on rollback; an older application must not resume its image-deletion
path against this evidence. Exceptional restrictions/erasure remain separately owned.

Automated evidence uses the real question/article writers, current permissions, complete
Flyway schema and MySQL transactions with a generation-aware fake only at storage.
It covers generation A versus replacement B, restore authority/outages, response loss and
service restart, concurrent removal/acquisition, and failures after real binding writes
followed by fresh rollback reads. An OSIV regression revokes a moderator permission while storage is
blocked and proves the former moderator cannot commit a question using cached authority. MVC tests use the real security configuration and permission
aspect, verify RFC 7807 errors, named restore schema/examples, grouping and discovery.
Multi-parent question/library projections compare five and ten rows; article list/detail
tests measure bounded SQL through serialization. Pure adapter tests cover conditional copy,
unknown outcomes and transaction guards without calling a real provider.
Metrics `quizmaker.media.retained` distinguish pending preparation, committed and failed
operations; `quizmaker.media.retained.duration` records bounded operation/outcome latency.
Resource identifiers, URLs, source content and provider diagnostics are not metric labels.

<a id="internal-immutable-publication-boundary-700"></a>
### Immutable publication boundary (#700 and #935)

`QuizRevisionPublicationService` owns explicit author publication. The #935 HTTP command
`POST /api/v1/quizzes/{quizId}/publications` invokes the same #700 writer. Ordinary saves edit
the draft, moderation manages the legacy status, and participant start uses existing attempt
contracts. An explicit publication snapshots the locked draft, ordered questions, options and
exact retained image bindings. The command uses internal format `1`, the quiz ID, a stable
command ID, the expected publication counter (`0` for unpublished), and the complete unique
question order. The supplied order becomes the saved order. Existing attempts and forms keep
their original identities.

The online request is one JSON document with `commandId`, `expectedPublicationVersion` and
`questionOrder`. The publication reader checks the entire body and validates its fields before
dispatch. MVC diagnostics show redacted request and acknowledgement representations and sanitized
input failures.
First publication, revision reuse and exact replay all return `200` with `quizId`, `quizRevisionId`,
`revisionSchemaVersion`, `publicationVersion` and the ordered `questionRevisionIds`. The
publication counter tracks changes to the current pointer. The schema version describes the
saved revision format and goes into Learning enrollment's `source` alongside `quizId` and
`quizRevisionId`. Enrollment receives the chosen `questionRevisionIds` separately.
The acknowledgement reads only the schema version and ordered UUIDs of the acknowledged
revision inside the publication transaction. A later publication therefore leaves the original
response intact. OpenAPI documents both DTOs in the `quizzes` group linked from `/api/v1/api-summary`.

The command returns `ProblemDetail` with `400` for malformed inputs, `401` for authentication,
and identical `404` problems for missing or inaccessible quizzes and unavailable source authority.
`409` distinguishes stale publication counters and changed use of a command ID. `422` means the
order or draft content cannot be published. `503` indicates unavailable retained media,
unavailable persistence or an unknown commit outcome. After losing the response or receiving
`QUIZ_PUBLICATION_UNKNOWN_OUTCOME`, resend the same command ID and all the original fields.
An internal integrity failure returns a generic `500`. Responses contain publication metadata
and sanitized diagnostics.

Publication resolves the authenticated, active account and current database permissions,
then checks ownership or existing quiz moderation/administration authority. Ordinary owners
need `QUIZ_UPDATE`; PUBLIC content additionally requires moderation/administration authority.
Caller-supplied owner IDs and cached OSIV roles are not authority. Current/history/content reads
use the same author ownership/permission boundary; they are not participant read projections.
Unauthorized, deleted or foreign resources produce the same bounded `UNAVAILABLE` reason.

A target quiz association is not sufficient source authority. `questions.source_owner_id`
records the resolved author when the real question, import or generation writer creates a new
question. It is not supplied by public DTOs, inferred from memberships, or replaced on edits,
import upserts, association changes or account deletion. V94 makes a known source owner immutable
at the database boundary using `question_source_authorities` and a composite foreign key with
`ON UPDATE RESTRICT`. A new question and its authority row commit together; confirmation writes
the owner, authority row and audit evidence atomically. Source checks require the matching
authority row, so an unsealed owner value alone grants nothing. This works with schema-scoped
migration privileges and binary logging enabled; no trigger, `SUPER`, or trusted-routine setting
is required. Physical authoring-question deletion cascades to its authority row, preserving prior
deletion behavior; confirmation audit evidence and immutable published content remain independent.
Association and publication require this recorded owner or the existing
`QUIZ_MODERATE`/`QUIZ_ADMIN`/`QUESTION_ADMIN` authority, independently of destination permission.
`QUESTION_ADMIN` alone never grants destination access. Public readability is not a reuse grant.
Current source-administration permissions are read with locked scalar SQL, without trusting
cached roles or loading one permissions collection per role.

V94 deliberately leaves legacy source owners unknown. An unknown source cannot be newly linked
or published, including by an administrator, until its provenance is explicitly confirmed.
`QuestionSourceConfirmationService.confirm(questionIds, verifiedOwnerId, evidence)` is an internal
moderation operation with no HTTP route. After verifying original ownership, a currently active
`QUIZ_MODERATE`, `QUIZ_ADMIN` or `QUESTION_ADMIN` actor can confirm up to 100 explicit question IDs
for an active owner. The transaction records owner, moderator, injected-clock time and bounded
evidence in `question_source_confirmations`. It does not infer ownership from the sole remaining
quiz or an image ID. A repeated confirmation for the same owner is a no-op preserving the first
evidence; a different established owner, missing/deleted question or inactive owner denies the
whole batch. Failure rolls back both ownership and evidence. Legacy authoring/reads and existing
published revisions remain available; confirm known legacy ownership before enabling new
publication or reusing those questions. Existing authorized retained images, including removed
library images, remain reusable after confirmation without selecting or copying them again.

Publication reads source authority from the already locked question rows in bounded batches.
The lock sequence is target quiz, target memberships, ordered questions, then retained/revision
metadata; source checking never locks a different quiz or its memberships. Two quizzes sharing
questions can therefore publish without the former target-quiz/shared-question/source-quiz cycle.
Removing or soft-deleting the original quiz cannot grant a stale foreign association authority.
The association endpoint retains its 204 success and RFC 7807 403 denial contract.

One service-owned transaction locks the quiz, membership and question rows, validates content
through the existing authoring handlers, acquires saved-image metadata in batches, and writes
the immutable aggregate, publication metadata, pointer and receipt atomically. Storage calls
remain in the earlier #830 preparation boundary. A retained draft binding remains publishable
after ordinary library removal; an unbound/foreign asset or external-only image fails closed.
Saved-image IDs, exact generations and object metadata are persisted; mutable source/CDN values
cannot replace the retained generation. Publication does not hash document bytes or fetch URLs.
The publication transaction explicitly uses `READ_COMMITTED`. Under MySQL's default
`REPEATABLE_READ`, a receipt lookup before a concurrent question save could otherwise pin an
older binding snapshot while the subsequent locking question read sees the newly committed
image. The explicit isolation keeps those reads consistent; connection defaults and caller-owned
transactions remain unchanged. The service still rejects publication inside a caller transaction.

Canonical format `1` preserves array order and numeric precision, sorts object keys, and omits
generated revision IDs/timestamps from the content hash. Identical content reuses its immutable
revision. A changed publication requires the expected counter to match; two different commands
from the same current version have one winner and one `STALE_PUBLICATION`. Identical concurrent
content converges successfully, while a future expected counter is rejected. Returning to an
older identical revision still advances the counter, preventing an ABA overwrite. Reusing a
command ID with different command fields produces `COMMAND_CONFLICT`. Replaying the original
command returns its durable acknowledgement without rereading edited content or moving the
current pointer backwards. After `UNKNOWN_OUTCOME`, retry the exact command/ID to reconcile;
do not assume rollback or construct a new command. No automatic retry schedule is introduced.
Unsupported command versions and malformed inputs fail before writes. SQL failures inside the
transaction return `PERSISTENCE_UNAVAILABLE`; commit/acknowledgement uncertainty returns
`UNKNOWN_OUTCOME`. Offline mutations are unsupported: reconnect to read authoritative state
and reconcile the same command. A legacy quiz without a head remains unpublished at this
boundary even if its old mutable status says `PUBLISHED`; that status is not revision evidence.

History returns a typed page (size 1–100) of unique immutable revisions ordered by publication
time and revision ID; `current` returns its separate monotonic counter. Full content reads use
the owner-scoped #597 aggregate and exact images. Authored option source keys are copied from
the family schema; matching sides use `left/` and `right/`, and legacy fill-gap strings use
`options/<index>`. Each immutable option receives an independent UUID. These keys do not select
a target response/scoring adapter: #701 owns those bindings and #600 owns dark start. Participant
delivery, exam/review and HOTSPOT activation still require their real downstream integrations.

Apply additive V93 after V92. It creates publication metadata, heads, receipts and image links,
with unique content identities and same-quiz/composite image foreign keys. Keep these tables,
receipts and retained objects on application rollback; do not delete historical evidence.
There is no new cleanup/retention policy. `quiz.publication` records operation/version/outcome
duration without resource IDs or content in labels; telemetry failure cannot undo a commit.

`QuizPublicationMySqlIntegrationTest` composes real authoring, retention, publication, permission
and fixed-form boundaries against full Flyway MySQL. It covers concurrent publication/removal,
generation A survival after source B, current permission revocation, changed-draft replay,
faults after real aggregate/pointer/receipt writes, acknowledgement loss and service restart.
Query counts compare five and ten questions with distinct images through serialized reads and
publication, plus history page sizes. This proves the internal foundation; it does not claim
participant HTTP, exam or review integration from a prepared form fixture.

### Immutable identity storage boundary (#597)

`QuizRevisionRepository` stores complete immutable content aggregates in `quiz_revisions`,
`question_revisions`, `quiz_revision_items`, and `question_option_revisions`. Its supported
operations are insert and owner-scoped reads; it exposes no update or delete operation.
Revision IDs identify immutable versions. Item and option IDs remain stable independently
of authored/display positions and are scoped by their containing revision. A new revision
can therefore reorder the same logical items/options without rewriting the old revision.

The repository accepts already authorized, server-owned publication input. Its owner argument
is an additional persistence scope, not a substitute for principal/permission/visibility checks.
Publication authorization, idempotency and the current pointer belong to #700. Response/scoring
contract versions and family-specific option-key interpretation belong to #598/#701. Question
content is validated as a JSON object and stored as the accepted canonical string in UTF-8
`LONGTEXT`. Object keys are sorted, array order is preserved, integers retain arbitrary precision,
and decimal numbers use Jackson `BigDecimal` nodes without stripping trailing zeros. MySQL binary
JSON is not used: it can round large integers and decimals. JSON validation stays at the immutable
Java boundary because MySQL JSON validation functions also reject valid numbers outside the
`DOUBLE` range. Malformed/non-object stored text fails closed on read. Option source keys use the
case-sensitive, `NO PAD` binary collation `utf8mb4_0900_bin`, so `a`, `A`, and `a ` are distinct;
exact duplicates are rejected both in Java and by the unique index. This storage boundary does
not reinterpret grading rules or hash documents.

An insert is one transaction across the complete aggregate. Existing question-revision IDs may
be reused only with exactly matching immutable content and metadata. A conflicting identity,
constraint error or concurrent conflicting insert aborts the transaction; no partial graph or
silent overwrite is accepted. Publication retry/idempotency remains the responsibility of #700.
Reads perform three SQL queries per batch of at most 500 requested revision IDs, independently
of the number of questions/options. Missing or wrong-owner revisions return no result; invalid
stored versions/content fail with a bounded integrity error and never fall back to mutable rows.

The additive migration does not backfill or rebind current attempts. `RevisionReference` classifies
missing identity as `LEGACY`; a non-null reference still requires successful repository resolution.
Historical content is not reconstructed from the current draft. Revision tables have no foreign
keys or cascades to mutable authoring/user records, so deleting a draft cannot silently remove or
rewrite retained revision content. Retention/erasure remains owned by the governance programme;
this port adds no retention duration or public history endpoint.

Current controllers, training feedback, scoring and legacy attempt reads retain their existing
behavior. A saved revision is not publicly activated by this foundation alone. Application rollback
before new writes leaves empty additive tables; after revision writes, preserve them and use a
forward fix rather than dropping history or editing an applied migration.

V82 upgrades V81 in place without rewriting its migration checksum. Conversion from binary JSON
retains the representation actually stored in each existing row; it cannot recover digits already
rounded by MySQL or Jackson. Historical snapshots are never reconstructed from mutable drafts.
Existing stored snapshots remain readable/reusable. An original pre-write object that differs from
an already rounded snapshot still conflicts under strict immutable equality; the migration does not
invent lost content or weaken identity checks. New writes retain the exact accepted snapshot.
The column/index alterations can rebuild revision storage and take metadata locks; migration
duration depends on retained history size. Apply V82 before accepting new writes with this fix.

---

## Question and Response Contract Versioning

Every form item references an immutable question revision and response contract.

Existing Fill Gap content without distractor options remains valid; option-aware Fill Gap behaviour is additive. [#701](https://github.com/Gegcuk/QuizMaker/issues/701) owns old/new payload compatibility and golden family fixtures rather than reinterpreting historical answers.

The owner-approved [all-nine-family compatibility decision](./decision-register.md#all-nine-question-families) requires support for all nine current families before fully switching training to target execution. #701 remains the five-family baseline; separate follow-ups must cover OPEN, MATCHING, HOTSPOT and COMPLIANCE with existing response and grading behavior. The formal D38 fixture is unchanged. This is an activation requirement, not evidence that the additional adapters already exist. [Legacy-path retention and operator-controlled fallback](./decision-register.md#legacy-compatibility-and-retained-fallback) are decided separately; their compatibility, coordination and readiness evidence remain activation gates.

Response validation and grading must not depend on the current Java implementation alone.

Examples of response contracts include:

- single option ID;
- multiple option IDs;
- ordered option IDs;
- free text;
- normalized fill-gap values;
- matrix responses;
- matching pairs;
- hotspot coordinates;
- confidence value;
- uploaded artefact reference.

A contract must carry a stable type and version.

Example:

```text
questionType: MULTIPLE_CHOICE_SINGLE
responseContractVersion: 2
gradingAlgorithmVersion: binary-option-id/v1
```

Display order must never affect scoring.

Correct answers use stable domain IDs rather than:

- array indexes;
- letters such as A, B, or C;
- text equality against the displayed option.

---

### COMPLIANCE immutable contract v1 (#829)

`question.compliance.response/1` and `question.compliance.binary/1` interpret the saved
question revision, never the current mutable authoring handler. Author content has 2–6
uniquely identified statements, boolean `compliant` flags and at least one compliant statement.
The complete, duplicate-free set of compliant statements earns exactly one point; empty,
partial, extra or repeated selections earn zero. Response order does not change grading.
No partial credit or change to the legacy COMPLIANCE handler is introduced.

The established v2 response and draft DTOs add `type: COMPLIANCE` with
`selectedStatementIds` containing saved statement UUIDs. Canonicalization sorts UUIDs while
preserving multiplicity; binding resolves only identities from that exact question revision.
Malformed or foreign references cannot become accepted wrong answers. Existing response-size
bounds, receipts, RC composition and per-attempt serialization remain authoritative.

Participant forms use a named `COMPLIANCE` content variant with saved statement order and
no correctness flags. Released submitted/correct answers use the existing typed `OPTIONS`
envelope, with duplicates retained in submitted answers and independent disclosure checks.
Inline images retain their original publication binding and use the existing current-authority
batch reader per statement occurrence; captured CDN URLs grant no display authority.
Active unavailable media fails closed, while released review preserves explicit unavailable
markers and the original grade. The default reader still rejects media without an integration.

This adds an internal family capability, not public start or full-cutover activation.
#609 and the runtime media integrations #818/#831 keep their separate gates. No migration,
legacy rewrite, new permission, provider activation or change to #701's five-family catalogue
is required. Publication and contract binding retain their independent transaction boundaries.

### Versioned registry and immutable bindings (#598)

`QuestionRevisionContractService` binds the complete distinct question-revision set of an
immutable quiz revision to exact response/scoring `(id, version)` pairs. Its caller must
already have authorized the operation and resolved the owner from trusted server context;
the persistence owner filter is additional protection, not permission or visibility authority.
This internal boundary adds no public endpoint or permission and does not route existing attempts.

V84 adds `question_revision_contract_bindings`, keyed by question-revision ID with a foreign
key to the immutable question snapshot. One question revision has one binding even when reused
in several quiz revisions. Supported ports expose no replacement/deletion. An identical bind
is idempotent; a different pair conflicts. A new pair needs a new question revision.
This is an invariant of the supported write boundary, not an independent database prohibition
on privileged SQL UPDATE/DELETE. The metadata digest detects inconsistency, not an administrative
rewrite that also recomputes the digest; V84 adds no triggers or new database access policy.
Existing rows are not backfilled: absent bindings fail with `UNBOUND_REVISION`, rather than
inferring a contract from the current question type, `QuestionContracts.VERSION`, or Java handler.
Missing/wrong-owner quiz revisions have the same `REVISION_UNAVAILABLE` failure.

`QuestionContractRegistry` resolves both exact references before returning a pair of project-owned
response/scoring ports. Duplicate registrations fail at startup. Unknown or unavailable versions
fail with `UNSUPPORTED_CONTRACT`; there is no latest-version alias or fallback. The registry has
no built-in family implementations in this foundation. #701 and #826–#829 supply the separately
owned adapters; existing validation, grading, feedback and web/iOS API shapes remain unchanged.
`ContractScore` carries exact decimal earned/possible points only; it defines no normalization,
pass threshold, stored result, release rule or concrete family algorithm.

Binding format v1 is fixed-order JSON encoded in UTF-8: `bindingFormatVersion`,
`questionRevisionId`, `response` (`id`, `version`), then `scoring` (`id`, `version`).
Identifiers use bounded lowercase ASCII names, positive integer versions and no class-name lookup.
SHA-256 covers only this bounded metadata; the saved digest is checked on read. No document,
question payload, media or source text is loaded/hashed to resolve or compare versions.
An external transaction must declare its scope before any bind or resolve. Use
`declareScope(ownerId, quizRevisionIds)` (READ) for resolution, or the overload with
`ContractScopeIntent.WRITE` when any binding will occur later. The declaration covers the
entire outer transaction. The service checks ownership of
**all** declared quiz revisions, reads their immutable membership in bulk and computes the union
of question-revision IDs itself. It reserves existing question identity rows, including unbound
questions, in canonical BINARY(16) primary-key order. READ uses FOR SHARE even inside a
read-write transaction; WRITE uses FOR UPDATE and also permits resolution. This intent is
independent of Spring's read-only flag. Disjoint question sets remain parallel and overlapping
READ scopes can proceed together. Lock queries select IDs only, without payloads/options.
Standalone bind/resolve creates its own transaction with a singleton WRITE/READ scope respectively.
Declaring a scope without an active external transaction fails with `TRANSACTION_REQUIRED`;
using an external transaction without a declaration fails with `SCOPE_REQUIRED`.

The first declaration freezes the owner, quiz-revision set and lock intent until completion.
Repeated declarations of the same set or a subset are idempotent and do not shrink the scope.
READ cannot upgrade to WRITE, and even an identical bind in a READ scope fails before binding
SQL. A repeated READ declaration inside WRITE does not downgrade the original reservation.
Every later bind/resolve must name a declared quiz revision, even when another undeclared revision
contains the same question union. An attempted expansion or READ-to-WRITE upgrade fails with `SCOPE_VIOLATION` and marks
the whole transaction rollback-only, including when the caller catches the exception. The scope
also retains a terminal violation flag outside JDBC savepoint state. Its `beforeCommit` callback
rejects the outer commit with `SCOPE_VIOLATION` even if a manual or NESTED savepoint rollback cleared
Spring's rollback-only marker. Ordinary savepoint rollback without a scope violation remains valid.
REQUIRES_NEW owns an independent scope/intent/flag and restores the suspended outer state on return. A missing
scope or intent argument fails with `INVALID_SCOPE`; null identity, unavailable or foreign-owner revisions
fail with `REVISION_UNAVAILABLE`. Scope state follows the actual Spring transaction: inner
REQUIRED calls and recreated service components share it, REQUIRES_NEW suspends/restores it, and
completion clears it. Each operation rechecks persisted owner/membership, so a savepoint rollback
cannot turn cached membership into authorization for a revision that no longer exists.

For example, two callers both declare quiz revisions containing A, B and A+B. One then resolves
A followed by B under READ; the other declares WRITE before resolving B followed by A and binding A+B. Their traversal order cannot
create the former lock cycle: the second writer waits for the full union before its first read.
Declaring only A and later requesting B is a transaction error, not an implicit scope extension.
This addresses contract-operation lock cycles, not every possible deadlock in an arbitrary outer
transaction. #700 must coordinate publication/current-pointer and revision-creation/FK locks with
this declaration order; callers must not first acquire overlapping identity locks in a conflicting
order. There is no global quiz mutex and no automatic transaction retry.

Phase A of #906 changes only scope intent. For example, an authorized owner's answer and a
full editor's answer/start/form read on the same revision can complete independently inside
explicit RC caller transactions. Binding still waits for an active reader. Existing authorization,
per-attempt/receipt serialization, isolation defaults and old-RR support remain unchanged.
RR range/gap coupling at other reads is not resolved here: #905 owns the new RC boundary,
and #906 phase B supplies the subsequent freshness-only aggregate read simplification. No schema, index,
projection or extra SQL query is introduced by the intent switch.

Scope setup uses two metadata queries for up to 500 quiz revisions and 500 distinct questions;
larger declarations use bounded batches in the same canonical order. Locking reads use
UNION ALL batches of exact primary-key lookups: an IN predicate can choose a full scan and lock
unrelated identities/bindings, even with FORCE INDEX. Each arm takes its point lock in canonical
order, keeping disjoint sets parallel. Within the scope, resolution uses one membership query
and a current FOR SHARE metadata query per batch of up to 500 distinct questions, regardless of
option/payload size. A standalone nonempty resolution with up to 500 questions uses four queries.
The binding read sees a concurrently committed identical binding even inside an older REPEATABLE
READ transaction. Empty revisions need no identity or binding lock query and
remain distinct from unavailable revisions. Joining an outer transaction preserves its effective
read-only flag, isolation and completion boundary.

The bind service joins the caller's transaction, including an existing JPA transaction. It
requires the complete question set for the requested quiz revision and orders writes canonically.
Membership checks read immutable metadata without additional source-graph locks. The unique-key
insert/no-op and current binding read preserve an existing winner under READ COMMITTED and
REPEATABLE READ; no metadata is overwritten. A later unknown version, conflicting binding,
scope violation or SQL failure rolls back earlier bindings and participating revision writes;
a joined transaction is rollback-only even if its caller catches the failure.
TransactionTemplate execution is inside the sanitizing boundary, covering begin, SQL, and owned
commit/rollback failures as bounded `PERSISTENCE_UNAVAILABLE` without exposing technical causes.
If an existing transaction is joined, its eventual outer commit happens after this service returns
and its failure handling belongs to the caller. A commit/rollback failure is not proof of rollback:
the database may have committed before its acknowledgement was lost. Callers must reread durable
state before retrying the same binding after an unknown outcome. There are no automatic retries.
Domain failures extend `RuntimeException` directly so Spring JPA's repository exception translation
preserves conflict/integrity categories rather than reclassifying them as database failures.
`question.contract.resolutions` records only fixed `supported`/`unsupported` outcome labels.

CONTRACTS-01 uses persisted v1/v2 bindings and explicit registry doubles to prove dispatch after
component recreation, not concrete family grading. CONTRACTS-02 proves reached SQL and fresh-read
rollback of bindings plus participating #597 revision writes. Actual publication/current-pointer
composition remains #700; actual family compatibility remains #701 and the other family owners.
CONTRACTS-03 proves real MySQL concurrent success/conflict, same-transaction identical replay and
resolution, including different quiz parents sharing several questions in opposite input orders
under READ COMMITTED and REPEATABLE READ. Connection-open, reached SQL, rollback and commit faults
exercise real Spring transaction boundaries; fresh reads distinguish rollback from lost commit acknowledgement.
Additional JDBC/JPA races cover same-set resolve-then-bind, opposite-order subset reads followed
by a superset bind, resolve-only A/B composition and opposite-order binds of initially unbound
questions. Both outer transactions must commit and preserve the binding. Separate races prove
parallel disjoint writers and overlapping READ scopes in read-only or write transactions while
both transactions stay open. Resolve-then-bind compositions declare WRITE from the beginning.
Caught declaration/resolve/bind expansions must roll back a binding that already reached SQL.
Scope lifecycle checks cover component recreation, input mutation, subset redeclaration,
REQUIRES_NEW suspension/restoration, completion and savepoint rollback. JDBC regressions prove
that manual/NESTED rollback cannot erase a scope violation after a reached binding write; fresh
reads must find no binding after the rejected outer commit. The current Hibernate JPA dialect
rejects savepoints even with nested transactions enabled; JPA tests cover that boundary and
independent REQUIRES_NEW failure state. JPA invokes beforeCommit even for a global rollback-only
transaction, so its scope guard reports the typed violation before provider commit. The concurrency
and rollback matrix uses both isolation levels and runs against MySQL 8.0 and 8.4. CONTRACTS-04 checks
bounded metadata SQL for bulk scope setup and read-only/read-write resolution against multiple
quiz parents and large stored payloads.
These local proofs do not activate target execution or claim the unavailable downstream integrations.

Apply V84 before using this boundary. Preserve additive tables and retained bindings on application
rollback; use a forward fix after writes rather than dropping history or editing an applied migration.
There is no new retention period, offline mutation capability or destructive cleanup.

### Flat editable-response finalization (#834)

The internal authenticated start can explicitly capture `EDIT_UNTIL_FINALIZATION` on a
flat precomputed form served all at once. The author-scoped choice binds the completeness rule
and the platform defers protected feedback until completed-result release. New policy snapshots
record those disclosure changes as platform safety. Earlier editable snapshots keep their
recorded provenance and hash on replay. The existing practice preset and
all legacy HTTP behavior retain immediate-lock semantics.

V139 distinguishes provisional responses selected for finalization from ordinary drafts and
pending-confirmation proposals. Existing rows default to ordinary draft. The private draft PUT
accepts `SAVE_EDITABLE`, `MARK_PENDING_CONFIRMATION`, and `CONFIRM_PROPOSAL` on the new
policy. The confirmation command uses the stored proposal at its expected item version.
The participant can restore their values and versions through
`GET /api/v2/attempts/{attemptId}/editable-responses`. This read holds the same attempt root
shared while loading the version and values. A fresh explicit mutation advances the root
version as well as the item version, so voluntary submission rejects a confirmation that did
not cover a newer edit. Existing draft command receipts remain replayable with their original
acknowledgements. The new HTTP capability is off by default.

Voluntary submission and authoritative overall expiry use the same terminal transaction.
Only ordinary editable responses become immutable accepted rows. Pending proposals stay
unanswered. Voluntary require-all validates the applicable form before conversion, while expiry
uses the captured deadline. The accepted rows, terminal evidence, receipt and result trigger
commit together. Retained proposals and generic drafts follow their existing lifecycle.
The automatic grader reads the committed accepted rows and follows the same immutable form,
contract, count, and lifecycle checks.
For a selected fixed form, it verifies the persisted selection against the captured policy,
published revision, and existing form fingerprint. It scores the delivered items in their saved
order and uses their count as the denominator. Random selection is preserved as recorded at start.
Missing or inconsistent evidence leaves the submission available for reconciliation.
The supported HTTP form uses the response families of the existing draft command.
Section, navigation-composition, cleanup and standard public admission remain separate gates.

### Private draft cleanup (#628)

An internal caller can process up to 100 candidates from one attempt in a call to
`DraftCleanupService`. A sweep ID is bound to its attempt. V142 stores one checkpoint per
sweep, with the last inspected form-item ID and cumulative examined and removed counts.
Completion means that the bounded scan reached the end of its candidates. `skipped` counts
candidates examined without a removal by this sweep, including rows already removed by a peer.
The `attempt.draft.cleanup` counter uses the same `skipped` outcome. Rows still present can be
reconsidered by a later sweep with a new ID.

The service requires one transaction-local authority to confirm provenance, applicable
retention and the absence of a hold for the exact draft and lifecycle versions. The authority
must protect those facts through commit. An ordinary draft on an already accepted item
requires the exact immutable response. A resolved-submission decision requires matching
committed terminal and finalization records. An editable value also requires its exact
accepted response before removal. Pending proposals remain subject to their own retention
decision. Missing, unknown or premature evidence keeps the draft.

The worker uses the existing lifecycle lock and a writable READ_COMMITTED transaction for
each candidate. Deletion also checks the scanned row version, intent and timestamp. The
cursor and counter move in the same transaction as the delete, so an interruption can be
reconciled using the same sweep ID. The indexed scan and eligibility checks use metadata
only. Accepted responses, scores, command acknowledgements and traces retain their existing
authorities.

Automatic execution remains gated on a real transaction-local retention and hold
authority and its integrated proof. The current application registers the internal service
without an authority or a scheduled caller. Cancellation, abandonment and uncertain legacy
outcomes remain deferred without applicable authoritative evidence.

## Assignments and Legacy Share Links

### Assignment

An assignment is a published immutable delivery binding.

It should contain:

- immutable quiz revision reference;
- preset or explicit policy configuration;
- audience definition;
- availability window;
- participant limits;
- attempt limits;
- same-form or individualized-form policy;
- result visibility;
- review release configuration;
- reporting ownership;
- status and publication version.

Changing material assignment behaviour creates a new version or assignment. It does not rewrite active participant attempts.

[Q04–Q06](./decision-register.md#quiz-certificate-batch-approved) approve exact-assignment management/delegation through dedicated scope, separate from ownership of the source quiz. Assignment transfer offers an explicit retained-access choice for the former owner, default off, and gives the new owner an effective-access view including inherited/independent grant sources. Transfer is not a hidden permanent grant or a power to revoke authorities outside the actor's scope. An authorized emergency action may cancel one active attempt or the whole assignment with reason/confirmation/audit. The whole-assignment action prevents new starts and cancels affected active attempts; it does not automatically revoke finished results/certificates or refund committed start allowances. Prepare permission mapping and transactional/race-safe behavior while preserving legacy contracts.

Under [#672 A08](https://github.com/Gegcuk/QuizMaker/issues/672), revocation blocks new starts by default while active attempts retain their snapshots. Cancelling active attempts requires the separately explicit, authorized and audited `cancelActiveAttempts` decision; checking current assignment state must not silently turn ordinary revocation into cancellation.

### Authenticated assignment eligibility (#532)

`AssignmentEligibilityService` is an internal, read-only preflight over the real #531 immutable
snapshot and #535/#536 subject contracts. Its facade re-resolves the current authenticated
principal through `AuthenticatedSubjectResolver`; a claimed foreign subject, anonymous/string
principal or unavailable active-user lookup cannot establish identity. It samples the injected
`Clock` once after identity validation. Lookup conflict/unavailability denies without retries;
clock failure denies without client-time fallback. No HTTP operation or security rule changes.

The pure decision requires independently verified resource authority, visibility and applicable
organization membership, bound to the exact assignment ID, snapshot ID/version, participant,
owner and scope. Personal scope explicitly marks organization membership not applicable.
Ownership/admin roles do not bypass captured roster/group membership; an empty audience denies.
Draft, superseded, revoked, missing or unknown current-publication observations deny. Current
publication/revocation and access observations are trusted reader inputs, not client fields or
state transitions implemented here. Structurally valid IDs alone never establish source existence
or authority. Unknown input/fact versions deny; #531 rejects unknown assignment/audience versions
before they can become a snapshot.

The [approved availability boundary](decision-register.md#assignment-eligibility-window) is
`[opensAt, closesAt)`, with absent bounds unbounded. Persisted bounds use #531 UTC microseconds;
the clock is not rounded. For a 10:00–11:00 window, eligibility begins exactly at 10:00 and ends
exactly at 11:00. This does not expire/cancel an existing attempt or allocate a place/allowance.

An internal allow names the exact eligible assignment version. `publicDecision()` returns only
decision version and ALLOW/DENY; every denial has the same shape, without internal reason,
resource identity, window or audience. Future API adapters must use this projection and their
own approved HTTP contract. Internal diagnostic strings redact identifiers. Metrics use only
bounded version/outcome/reason dimensions; metric failure cannot alter eligibility.

`AssignmentEligibilityTest` covers the decision table, exact time boundaries, scope/reference
mismatches, immutable membership, version rejection, non-enumerating projection and legacy-link
classification. `AssignmentEligibilityServiceTest` composes the real #536 resolver with a fake
active-user query to prove authentication/claimed-subject isolation, Spring interface wiring,
server-clock behavior and bounded telemetry. These are local contract/composition proofs, not
real publication, organization grants, assignment start, revocation persistence or guest execution.

#621 supplies publication/current-pointer readers and #798 revocation; #534 must reload current
access/publication/audience facts and locking authenticated identity in its atomic start boundary.
An old allow cannot authorize a later start or offline replay. #611/#625 remain required only for
guest capabilities. No assignment repository, migration, write, provider, mapper or JPA relationship
read is added; N+1 does not apply to this slice. Existing APIs, attempts and share links are unchanged.

### Internal assignment publication (#621)

`AssignmentPublicationService` owns create/save/publish and exact/current snapshot reads. It is
an internal author boundary, with no HTTP route, participant start or formal-preset activation.
V113 adds assignment heads, durable command receipts and captured participant designations;
V109 and legacy share links are unchanged. Existing unowned storage rows are not adopted or
backfilled. Nullable designation columns on old rows mean unknown evidence, never a profile or
contact fallback. New captures bind the exact audience member IDs to source-provided designations.

The authenticated username is re-resolved through the current active-user boundary.
`AssignmentManagementAuthority` checks the current permission for actor, operation, assignment ID
and exact scope. `ASSIGNMENT_CREATE` protects draft authoring/reads; `ASSIGNMENT_PUBLISH` protects
publication/current/history reads. Existing assignments use their persisted scope, never the
scope claimed in a command. New identity writes require scoped authority first. All reads and
exact create/save/publish replays revalidate this independent boundary before returning a result.
Missing or ambiguous authority providers deny; there is no global-role fallback. Organization
membership and exact assignment ownership remain separate requirements. For example, a teacher
in school A who is a student in school B cannot create an assignment in B merely because both
memberships and valid source references exist. The migration registers the permission vocabulary
without assigning rights to existing roles. Delegation/transfer remains #835, cancellation #798.

`AssignmentSourceVerifier` is a required trusted source integration for writes: it checks current
source authority/visibility, exact revision/policy/scope and immutable roster/group provenance,
including the captured participant designations, inside the writer transaction. No or multiple
verifiers fail closed. This source check never substitutes for assignment-management authority.
The local source and scope-role fixtures establish publication behavior only. Real scoped grant
and roster/group readers must be connected before authoring is exposed; they must retain necessary
authority/source protection through commit. The JDBC adapter additionally verifies the exact retained
revision/schema by scalar metadata, without rereading questions or document content. Only the
delivered `FREE_PRACTICE/v1` storage tuple is accepted; this is not formal assessment conformance.

Each edit appends a draft snapshot; a database update guard protects receipt-bound draft captures.
Publication inserts a new immutable version and moves the
head in the same transaction as its receipt. The aggregate's optimistic `version` increments
on each edit/new publication; snapshot numbers separately enumerate drafts and publications.
Publishing the already-published draft with a fresh valid command reuses its publication. A
receipt binds actor, assignment, command ID, operation and canonical command input. An exact
repeat returns the original snapshot and acknowledgement version even after a later publication;
it never moves the current pointer backwards. Changed key reuse conflicts; stale fresh commands
fail without writes. Hashing covers command configuration, never stored document bytes/text.

The service owns RC or joins an explicitly RC writable caller. Unsupported/read-only caller
transactions are rejected before work; no caller suspension or independent commit is introduced.
Root locking serializes one assignment, while unrelated assignments on the same revision can
complete independently. All failures roll back snapshots, pointer and receipt together; caught
participating failures mark the caller rollback-only. JDBC failures are sanitized before the
repository transaction interceptor. Public error/status mapping belongs to #533/#622.
An unavailable/uncertain commit is not proof of rollback: retain the same command identity and
reconcile by exact retry, which returns its durable receipt if the transaction committed.

`AssignmentPublicationMySqlIntegrationTest` proves A-to-B publication, immutable earlier identity
and bindings, replay after service reconstruction, one concurrent winner or exact replay, actual
head-lock waits, independent same-source progress, reached-write rollback and positive retries,
current permission/owner/organization/source denial, composite FK isolation and outer rollback.
Its SQL-backed scope-role fixture separates a teacher role in A from student membership in B,
including permission loss with membership intact, every read/replay and scope-substitution denial.
It measures four scalar application reads per current-publication read across three assignments,
including one current scoped-authority query; production readers need their own bounded-query
evidence. No question aggregate is loaded. `AssignmentPublicationSpringMySqlIntegrationTest`
additionally exercises production method-security/repository/identity proxies, the real JPA user
repository and `SafeJpaTransactionManager`, actual RC, pool restoration, reached-insert rollback
and shared JPA/JDBC caller rollback. Source/membership/scope-role fixtures remain distinguished
from production source or grant integration; the original standalone suite uses a SQL-backed
active-user test adapter and `DataSourceTransactionManager` for its concurrency/fault scenarios.
Retention/erasure periods are unchanged; recovery after target writes is forward-fix. Runtime
source integration, #622 publication HTTP, #534 start and formal release gates remain separately owned.

### Internal assignment delegation and transfer (#835)

The authenticated caller operates on the persisted assignment and its exact scope. Delegation and
revocation require `ASSIGNMENT_DELEGATE` and the right being administered. Local grants cover
`ASSIGNMENT_CREATE` (draft administration) and `ASSIGNMENT_PUBLISH` (publication administration).
The publication writer still checks independent content and audience authority for each edit or
publication. Transfer requires `ASSIGNMENT_TRANSFER` and an eligible recipient with current scoped
draft authority, including an effective editing grant on the same assignment. The caller may
explicitly retain the previous owner's effective rights within the caller's delegable authority.
An editing grant held by a previous owner is still effective for that check. The explicit
retained grant and the original grant keep their own sources. Revocation addresses
a local grant ID on the selected assignment; it cannot remove inherited authority.

V181 adds versioned local grants and management receipts. The assignment head owns current
management and coordinates edits, publication, grants and transfer. The saved owner identifies
the historical snapshot; a committed transfer receipt witnesses a previous owner when a
reader resolves that version. Publication pointers, audience, rules and attempt bindings keep
their exact identities across transfer. New snapshots capture the current owner even if an
authorized delegate wrote them.

Apply V181 before installing the management service. Once transfers have committed, retain
their receipts with the affected snapshots. Older authoring and start readers expect the saved
and current owners to match, so recovery after those writes requires a forward fix.

The assignment service owns or joins one writable READ COMMITTED transaction. It locks the
head before current authority, receipt and version checks. Every repeat rechecks current
authority, including a former owner's repeat after transfer. An authorized exact repeat returns
the original receipt; changed input under that identity conflicts. A fresh command must match
the head version. State, receipt, audit fact and audit outbox commit together. On an unconfirmed
commit, retry the original command ID and body subject to current authorization. Use the
installation's existing audit retention policy via the trusted authority port.

The access reader returns current owner and scope, local grants and independent assignment
grants in both personal and organization scopes. Organization scope can also show inherited
organization rights with their own provenance. The page includes the current publication's
audience kind and guest rule where present. Cursors are bound to the assignment and head version.
Each page revalidates access;
a page can be sparse when principals lose eligibility. Current local grants use an indexed
cursor and a batched eligibility check. The participation query reads scalar metadata, with
no roster or designation materialization. Credential values and contact information are
outside this projection.

Commands and access reads are internal. A deployed authority must provide exact scoped grants,
active membership, independent access and audit policy before an authoring integration exposes
these actions. Missing or ambiguous authority denies the new management boundary. V181 adds
permission names without adding grants to roles. Emergency cancellation remains #798, and
manual result release uses its independent #633 authority.

### Private assignment draft HTTP (#533)

The draft API is disabled by default. The `quizmaker.assignments.drafts-enabled` property
controls the three operations and their `assignments` documentation group. The group is listed
in `/api/v1/api-summary` when enabled. Exposure requires real scope-specific permission and
immutable roster/group source readers. The only delivered policy reference remains
`FREE_PRACTICE/v1` for the authoring fixtures.

- `POST /api/v1/assignments/drafts` uses a caller-generated assignment UUID and command UUID.
  It returns the original draft acknowledgement with `201` and a `Location` for the draft.
- `GET /api/v1/assignments/{assignmentId}/draft` returns the current private draft and its
  assignment version. The assignment version can advance independently of the draft number.
- `PUT /api/v1/assignments/{assignmentId}/draft` replaces the complete configuration with
  a fresh command UUID and `expectedVersion` from the current draft. A stale version or reuse
  of the same command identity with changed inputs returns `409`.

Creation requires an active authenticated account and `ASSIGNMENT_CREATE` in the requested
scope. The creator becomes the owner. Replaying creation requires current ownership and
scoped authority. Reading and replacing drafts require current `ASSIGNMENT_CREATE` on the exact
assignment through scoped ownership authority or an active assignment-scoped management grant.
The stored scope governs existing drafts and cannot be reassigned. The writer
checks the requested content, policy and audience against their exact trusted references inside
its transaction. Responses are private and non-cacheable. Missing and inaccessible drafts return
the same `404` problem. A temporary dependency or storage failure returns `503`. After an uncertain
write, repeat the original assignment/command UUIDs and input. Replays still require current
authorization and return the originally recorded draft/version. Subsequent reads return the
current draft. Draft operations keep publication and participant execution under their own contracts.
An inconsistent stored snapshot returns a sanitized `500` on both read and exact replay.
The designation object is checked for JSON string values before conversion.
Distinct JSON keys that resolve to the same participant UUID are treated as corrupt evidence.
New commands with invalid references still return `422`. The JDBC writer binds the audience
member IDs and designations without printing their values in parameter TRACE logs.
The existing assignment metric counts pre-service configuration failures once with
outcome `invalid_configuration`. Bean Validation failures return `400`. Domain configuration
failures return `422`.

### Private assignment publication HTTP (#622)

`POST /api/v1/assignments/{assignmentId}/publish` requires both
`quizmaker.assignments.drafts-enabled=true` and `quizmaker.assignments.publication-enabled=true`.
Both are off by default. When enabled, the operation is documented in the existing `assignments`
group, discoverable through `/api/v1/api-summary`. It requires an active authenticated account,
current membership for an organization scope, and `ASSIGNMENT_PUBLISH` for this assignment through
scoped ownership authority or an active assignment-scoped management grant.
A known in-scope owner explicitly denied publication receives `403`. Missing, foreign, and
otherwise inaccessible assignments return the same `404` problem. Quiz ownership does not confer
assignment authority.

Send a UUID in the assignment path, one UUID in the `Idempotency-Key` header, and the positive
`expectedVersion` returned by the draft API. Both UUIDs require the full hyphenated form. A
successful publication returns `200` with a private, non-cacheable summary, the
acknowledged assignment version, the immutable publication number, and an empty validation
findings list. Republishing the same draft with a new key and current version reuses its published
version. Exact retry with the original key and body rechecks current assignment authority and
returns the original acknowledgement, even after a later publication. A stale fresh command or
reuse of a key with changed inputs returns `409`. An invalid exact source reference returns `422`
with a safe `INVALID_REFERENCE` finding. A `503` leaves the outcome uncertain from the caller's
perspective. Retry with the original key and body. The existing writer commits the version, head,
and receipt together.

Assignment JDBC bindings redact owner, actor and command UUIDs from parameter TRACE logs.
For publication that joins a caller transaction, the counter and timer record `success` or
`replayed` after commit, `rolled_back` after rollback, and `unknown` when completion cannot be
confirmed.

The agreed increment covers the supported `FREE_PRACTICE/v1` reference. Full acceptance still
requires a real formal-assignment draft bound to an explicit, supported result-release rule and a
test that missing or invalid rules prevent both publication and head changes. No release default
is inferred. Activating authoring requires real scoped permission and immutable roster/group
source integrations. Before enabling cross-origin browser clients, the CORS deployment settings
must allow `Idempotency-Key`, which the current default allowlist omits. Starting attempts from
the published version remains #534.

### Formal exam publication (#1066)

A draft can select the versioned `FORMAL_EXAM/v1` reference with a nonempty
authenticated roster, an exact flat quiz revision, a closing instant and
`policy.formalExam` settings. The exam selects 20 questions with
`RANDOM_COUNT/selection-seed-v1`, uses sequential one-at-a-time delivery with
answer before next, scores one binary point per item and passes at 7,000 basis
points. The timer is 1,800 seconds, bounded by the assignment close, with no
pause or grace. Detailed review is disabled. Publication validates that the
bank has at least 20 items and uses the five supported automatic question
families. The D38 test bank has 40 items. Its exact selected composition is
evidence from the seeded selector and start in #1070/#668.

Send `attemptLimit`, `cooldownSeconds` and `examTimeZone` with the formal
settings. A valid explicit `policyReleaseConfigurationId` in the selected
policy is sufficient. Use `assignmentReleaseConfigurationId` when the policy
leaves the choice open. Different references are a conflict. The configuration
must belong to the same content owner, quiz and immutable revision. A close
time alone provides no rule. For an exam closing at 18:00 in Europe/London,
a scheduled 17:00 returns `422 RELEASE_BEFORE_EXAM_CLOSE` in
`validationFindings`. The `releaseTimeFinding` identifies the schedule field,
18:00 and the exam zone. Exactly 18:00 is valid. Later instants and the
configuration's captured zone and offset are preserved. Manual release
requires an organizational assignment under #633 and retains the separate
release authority. A personal assignment selecting manual release gets
`422 MANUAL_RELEASE_REQUIRES_ORGANIZATION` in `validationFindings`; its draft
can be corrected to use scheduled release.

The assignment head lock covers policy changes and the current authority
checks. A committed start in `attempt_assignment_start_binding` or an
individual adjustment recorded in `assignment_attempt_policy_freezes` fixes
both base attempt terms for the whole assignment. #1070 uses the shared head
lock and commits the start binding with the attempt. #1071 must use the same
head lock, recheck the current publication and insert the freeze marker in the
same transaction as its first committed adjustment. A permitted correction
with equal base terms can publish without resetting any learner's history.

V192 adds formal settings and a bound release snapshot to the existing
immutable draft and version tables. Versions, head changes and receipts
commit together. Existing practice writers use the original discriminator and
a null formal payload. Older readers reject the new discriminator. Keep the
draft, publication and release-configuration endpoints gated until the
installation supplies current scoped management, source and roster authority.
Use the original key and body after an uncertain outcome. Deploy the additive
migration before enabling authoring and repair committed versions forward.
The internal start is described under [Formal assignment admission](#formal-assignment-admission-1070).
Result visibility after deadline extensions and the complete rollout evidence remain with #1068 and #668.

### Assignment revocation and emergency cancellation (#798)

An ordinary revoke uses `ASSIGNMENT_REVOKE` on the exact assignment. It takes the
assignment head exclusively and closes availability. New starts check this state
under the existing shared head lock. A start that committed first keeps its
captured publication and can finish. Its exact replay still requires current
participant access. Existing publications and their pointers retain their meaning.

Emergency cancellation of one bound attempt uses `ATTEMPT_EMERGENCY_CANCEL`.
Whole-assignment cancellation requires that permission and `ASSIGNMENT_REVOKE`.
Both require explicit confirmation and one of `INCORRECT_ASSIGNMENT` or
`VERIFIED_TECHNICAL_FAILURE`. The canonical attempt lifecycle lock serializes
cancellation with answer and submit commands. `CANCELLED` has its own terminal
meaning and no submission timestamp. No grading intent or allowance adjustment
is created. Previously submitted attempts and their results are preserved.

The operator command identity is assignment, authenticated actor and command UUID.
The canonical fingerprint binds operation, expected head version, attempt target,
reason and confirmation. Recheck scoped authority before inspecting a receipt.
An exact completed repeat returns the stored outcome. Changed input conflicts.
An unconfirmed outcome requires the original key and body. The operator receipt
uses the assignment's scope because the actor can differ from the attempt subject.
The sequenced attempt trace and mandatory audit fact/outbox commit with each
cancellation. An external export failure does not reverse the committed action.

The whole-assignment command closes new starts first and retains progress across
independent transactions. It walks exact committed bindings in primary-key order
within the assignment. Each item commits its result and cursor together. Already
terminal items have a skipped receipt. A bounded request can return `202` with
committed counts. Resending the original command continues from the durable
cursor. An item failure rolls back that item and leaves earlier progress intact.
After authority changes, a currently authorized operator can confirm continuation
with both required permissions, the current assignment version, a fresh key and
an approved reason code. V183 links that immutable confirmation to the original
operation. Its cursor, counts and per-attempt receipts stay on the original
operation. A continuation has its own acknowledgement version and audit fact.
New cancellation facts identify the operator who executed the item and the
command that recorded their reason. The original confirmation retains its
recorded reason. A fresh command cannot restart a completed operation.
Revoke and single cancellation own or join writable READ_COMMITTED. Bulk
execution owns its transactions and rejects a caller-owned transaction.

The three operations belong to the `assignments` group and require both
`quizmaker.assignments.drafts-enabled` and `quizmaker.assignments.stop-enabled`.
The scoped authority port must be available for the installation and missing
authority denies access. The local authenticated flat assignment path supplies
start/submit integration evidence. Formal activation also requires the real
formal-policy authority and the `ASSIGNMENT-03/05` conformance path. Apply V182
and V183 before exposing the commands. Retain both migrations and use a forward fix after
cancellations commit, because older readers lack the `CANCELLED` vocabulary.

### Internal authenticated assignment start (#534)

`AttemptStartService.startAssignment` accepts the exact published assignment reference and
command key. The authenticated subject comes from the current security context. Start locks the
assignment head in shared mode through commit and uses the captured quiz revision and policy.
Editing the source quiz or moving its publication head does not change the assignment.

The participant authority port independently verifies the current scoped start permission, resource
access, visibility and required organization membership. The published roster and the current
server clock determine the remaining eligibility. Missing or ambiguous authority fails closed.
The supplied integration fixtures prove the application boundary. Production authority adapters
and public activation require their own integration evidence.

Current access is rechecked on every command, including exact replay. For a new attempt, the
assignment version must still be current and the clock must be in `[opensAt, closesAt)` after
receipt reservation. A committed exact replay returns the original acknowledgement while
current access to that publication remains valid. Reusing the key for a different version
conflicts. The start transaction requires actual writable `READ_COMMITTED` and joins a compatible
caller. An outer rollback also rolls back the assignment binding and receipt.

V143 adds the binding from an attempt to the exact immutable assignment version. Insertion
checks that the persisted form uses the quiz revision captured in that version. V144 rejects
updates and deletes of committed bindings at the database boundary. The stable subject and
published version identify the captured participant designation without duplicating personal data.
The internal start supports flat, authenticated `FREE_PRACTICE/v1` and rostered
`FORMAL_EXAM/v1` under the [formal admission contract](#formal-assignment-admission-1070).
Both presets enforce [assignment capacity](#assignment-capacity-across-publications-1065)
when configured. The formal path also applies the learner's saved attempt allowance and
captures the publication's release rule. Guest starts and public formal activation retain
their own conformance gates.

Fresh start distinguishes denied access, unavailable identity storage and recoverable database
contention. The participant authority adapter discards diagnostics within its own transaction
boundary. The assignment facade also bounds failures before its transaction interceptor.
`quizmaker.attempt.assignment.start.eligible` counts successful fresh eligibility checks.
`quizmaker.attempt.assignment.start` records the elapsed time and bounded command outcome,
including committed start/replay, access denial and stale publication. A provisional result uses
the caller's transaction completion to distinguish commit, rollback and unknown outcome.

### Assignment storage foundation (#531)

`AssignmentContract` defines a version-1 draft/published snapshot with its own stable ID,
assignment ID and positive version, captured owner and personal/organization scope. The
configuration names an immutable quiz revision, exact preset and schema versions, a resolved
roster/group membership snapshot and its source-version ID, optional UTC availability bounds,
explicit capacity/enforcement and independent guest name/email requirements. Membership is
copied into an immutable collection; diagnostics redact resource and participant identifiers.
An empty roster is empty membership, never implicit public access. Guest configuration records
requirements only; it does not issue a capability or authorize a start.

V109 adds empty `assignments`, `assignment_drafts` and `assignment_versions` storage. Foreign keys
bind snapshot identity and retained quiz revision; unique assignment/version keys prevent two
competing versions from silently replacing one another. Check constraints reject unknown schema
versions, malformed/duplicate member IDs, inconsistent scope, invalid availability and capacity,
and contradictory guest identity fields. Published configuration and membership occupy one row;
update/delete guards preserve that immutable evidence. Draft mutation and publication/current
pointer orchestration are not provided by this migration.

The only delivered policy reference is the exact code-defined `FREE_PRACTICE/v1` tuple from #516.
This is a supported storage fixture, not a formal-assessment preset, default release rule or proof
of guest/assignment execution. Unknown preset versions and mutable/current aliases are rejected.
Additional preset/policy sources require their own typed validation and schema evolution; #621
must resolve current source authority, exact revision/policy and roster provenance before writing.
A structurally valid snapshot, source UUID, owner UUID or organization UUID never grants access.
Formal publication must also satisfy the approved explicit release-configuration contract;
that integration remains outside this storage foundation.

No existing rows or share links are converted, no production writer/endpoint is registered and
no new start is routed here. #621 owns publication, #532 eligibility, #534 start binding and #623
the legacy-link adapter. The retained identity fields deliberately have no cascading dependency
on mutable users/organizations. These guards do not select a retention period: #664/#699 retain
their record-class rules, and a future authorized erasure implementation must explicitly reconcile
them with immutable storage. Disable unused code before target writes; after writes use forward
fixes rather than destructive downgrade. MySQL DDL is not transactional; inspect Flyway history
and any partially created objects before a reviewed repair/retry, never automatic repair.

`AssignmentContractTest` verifies immutable values, versions, bounds, independent identity fields,
redacted failures and existing legacy-link classification. `AssignmentSchemaMySqlIntegrationTest`
upgrades a private real MySQL catalog from V108, preserves an actual legacy link and quiz revision,
checks FK/unique/check/index behavior, published immutability, reached-write rollback with fresh
reads, and a two-writer version race with exactly one successful winner. These are schema tests,
not publication/start integration evidence. No JPA relationship read, mapper or serialization path
is introduced, so N+1 is not applicable to this increment. Existing HTTP/OpenAPI contracts remain
authoritative; this feature adds no endpoint or API group.

### Legacy share links

Existing share links remain supported through an adapter.

They are not silently renamed or rewritten into assignments.

The adapter may resolve a legacy link into:

- the current legacy access behaviour;
- an equivalent default preset;
- a legacy participant subject;
- a compatibility form and result representation.

The adapter must preserve documented success behaviour without preserving security vulnerabilities.

### Capability separation

These concepts must remain distinct:

```text
Quiz share capability
Assignment access capability
Attempt execution capability
Attempt review capability
Public certificate verification capability
```

Possession of a quiz or assignment link must not automatically authorize access to another participant’s attempt review.

---

## Participant Subjects

An attempt must not assume that every participant is a registered `User`.

Candidate subject types include:

```text
AUTHENTICATED_USER
CAPABILITY_GUEST
EXTERNAL_PARTICIPANT
COHORT_MEMBER
TEAM
```

The first free-practice walking skeleton is authenticated. Capability-bound guests have separate decisions and conformance gates; listing them here does not activate them. The target model must not use a common anonymous sentinel as authorization identity.

Participant identity and access capability are related but separate concepts.

For example:

```text
Participant subject:
    CAPABILITY_GUEST / pseudonymous subject 9271

Current authorization:
    exact attempt capability X

Display identity:
    "Student 14"
```

The server resolves the subject. A client-supplied `userId`, `participantId`, team ID, or subject type cannot establish ownership.

### Scoped guest access (#611)

V226 stores opaque entry and access credential fingerprints, exact resource/publication references,
and pseudonymous guest bindings. The credential never identifies a registered user. Practice
uses a quiz and its authorized revision. Exams use an assignment and its immutable publication.
A guest access credential names exactly one target and one operation. Starting, working on an
attempt, reading a result, and reading detailed review have separate scope.

The internal issuer prepares random credentials before writing. Exchange binds a caller-supplied
internal command ID and the prepared credential's fingerprint to one committed guest grant. After
an uncertain commit, the trusted adapter reconciles with the same entry, command ID and prepared
credential. A historical acknowledgement carries immutable identifiers and expiry. Using it still
requires current credential authorization. Rotation uses the same pattern with the previous
credential and the prepared replacement, preserves target and expiry, and disables the previous
credential. Withdrawing the logical grant closes all rotations, including when addressed by an
earlier credential's identifier.

A personal exam invitation supports one committed exchange. A shared exam link can admit distinct
guests through distinct exchanges. Personal invitations expire within 30 days and exam entries
respect the earlier assignment deadline. A downstream issuer supplies the applicable execution
or disclosure deadline after verifying the specific admission, attempt or released result.
Untimed practice execution is bounded by seven days from the first committed use of the root
start grant. All rotated credentials share this timestamp. A rolled-back use leaves the anchor
unset. V227 projects the earliest existing use across each V226 rotation chain onto its root.
An exchange only issues start rights. Closing the entry blocks new admission, while existing
execution and result grants have their own lifetime and withdrawal checks.

Resource owners establish current authority for issue and withdrawal. The transport port accepts
one dedicated guest cookie or header from a trusted adapter. Mixed authenticated and guest inputs
are denied. Use the transactional service boundary for operations whose authority must hold
through commit. Admission takes a shared lock on the entry, then locks the root grant and the
current credential when rotated. Distinct guests of the same shared link can commit independent
starts. Entry withdrawal takes an exclusive lock and either closes admission before the start,
or follows a committed start. Exchange uses a short exclusive entry lock to serialize receipt
creation, including for personal invitations. A one-time exchange, its
credential insert, and the consumption marker commit together. A failure rolls them back together.
First successful use is bounded evidence and writes in the same transaction as the caller's effect.
The owning operation still reconciles its own command identity.

The internal legacy adapter keeps one entry mapping per validated legacy link, bound to the
authorized practice revision, one-time or reusable mode and captured expiry. The legacy link's earlier
expiry still bounds access. V227 preserves existing mapping identities and receipts and removes
the now-unused separate entry fingerprints. The owning adapter validates the original legacy
bearer before each invocation and passes the trusted link ID to the internal exchange. After a
restart the adapter can reuse the existing mapping within its captured window. An exact exchange
reconciles with its original replacement credential and command ID. A fresh exchange of an active
reusable link uses a fresh command ID and prepared access credential and yields a separate guest.
Personal-mode consumption remains attached to the mapping.
Mapping preparation and exchange can share one writable READ COMMITTED transaction. Existing
mappings are locked exclusively from the first read, serializing competing exchanges of the same
link without a lock upgrade. Starts retain shared entry locks. The service rechecks the current
legacy link under a shared lock before exchange or admission. Historical attempts that use the
anonymous sentinel stay in the legacy inventory. Route ownership remains with #623. Public exchange and
throttling belong to #801, typed attempt subject persistence to #624, and participant access to
#625/#626. The dedicated expiry indices and original timestamps support the two A30 retention
purposes. Recovery and cleanup before guest activation belong to #1049. This feature runs only on
the server and adds no HTTP routes or offline grants.

### Guest attempt identity (#624)

A target attempt has one participant slot. V228 preserves the primary key, existing user
bindings and the user foreign key. A `CAPABILITY_GUEST/v1` row has a pseudonym, the original
entry reference, the exact quiz/revision or assignment/publication, and the admission expiry.
Only an `AUTHENTICATED_USER/v1` row can have a user ID. Guest rows store no names, email
addresses or credential material. Rotation preserves the guest, entry, publication and expiry.

The trusted start owner allocates the attempt ID and supplies the exact resource in its
writable READ COMMITTED transaction. `GuestAttemptSubjectService` validates current
`START` access through #611, holds its admission locks through commit, and binds the
participant in that same transaction. Exact replay returns the original binding. A different
guest or user cannot claim the same slot. An unsuccessful binding rolls back first-use
evidence along with the caller's writes. This boundary records identity. Eligibility,
attempt creation and capacity belong to the start owner, and current attempt access
belongs to #625/#626.

The internal subject lookup distinguishes guest and user bindings. Unbound and historical
sentinel attempts retain their existing legacy projection and are never backfilled. A binding
can remain as evidence after admission ends and grants no offline permission. #1049 uses
the original expiry and retained scope to apply A30 and reconcile restored records before
guest activation. The #623 adapter owns the first public start integration.

### Guest participant resolution (#625)

`ParticipantSubjectResolver` accepts dedicated guest transport evidence from a trusted online caller.
The adapter supplies at most one guest cookie or one native header and must reject repeated values
before adapting them. The resolver snapshots the presentation once. A guest credential together
with authenticated request context or an authenticated Spring principal receives the same denial
as other ambiguous evidence. D15 allows only an explicitly approved association; the resolver
supports guest and signed-in identities separately. For ordinary signed-in attempt resolution
with no guest evidence, it delegates to `AuthenticatedSubjectResolver`.

`resolveGuestStart` checks an already issued START credential through #611 for the precise
quiz/revision or assignment/publication before an attempt exists. `resolveAttempt` checks the
exact supplied operation and target and matches the current grant's pseudonym, entry and resource
to the V228 guest binding on that attempt. The caller establishes the attempt associated with a
result or review target from server-owned facts. A legacy or unbound slot cannot stand in for that
binding. A result contains only the typed identity and, for a guest, the validated target. The
retained admission expiry is historical evidence. Independent execution, result and review
credentials use their own current validity checks under #611.

Resolution follows the [#905 transaction contract](decision-register.md#v2-read-committed).
A standalone signed-in resolution owns a read-only READ COMMITTED transaction. Guest resolution
owns a writable READ COMMITTED transaction because #611 locks capability rows, and the guest
binding read joins that transaction. Both paths validate existing transactions before identity
SQL and propagate the typed transaction error for incompatible or unresolved isolation. Guests
also reject read-only callers before reaching #611. #626 must account for those locks when composing
guest access with the currently read-only participant-view and delivery transactions.
If completion of a transaction owned by the resolver fails, including loss of a commit
acknowledgement or failure during rollback, the resolver reports `UNAVAILABLE` and records
one unavailable outcome. The caller receives the bounded resolution failure without JDBC
diagnostics or a resolved identity.

Every request needs current evidence. Both entry points read without marking first use or persisting
a binding. A caller that needs authority through commit must still use the owning transactional
access boundary. Attempt eligibility, execution and disclosure remain the responsibility of their
owners. #801 consumes pre-attempt resolution for the public exchange and #626 owns the operation
access boundary. Guest resolution provides no enduring or offline authority. Credential and binding
denials are non-enumerating, while dependency outages raise a bounded unavailable outcome.

### Guest attempt operation access (#626)

`AttemptAccessService.withGuestAccess` authorizes one operation against an already bound guest
attempt. The operation owner chooses VIEW, ANSWER, RESULT or REVIEW. VIEW and ANSWER require the
attempt's EXECUTE grant. RESULT and REVIEW each require their own scope for the result associated
with that attempt by saved server evidence. The operation accepts no client-supplied identity,
resource, publication or result identifier. It supplies bounded attempt metadata to local work
after authorization. The result owner applies the saved release and disclosure rules.

The service locates the target without taking locks on an unverified attempt. The participant
resolver locks and verifies current guest authority in a writable READ COMMITTED transaction.
The first successful use of the grant is recorded in that transaction.
The attempt read then checks the guest binding, exact quiz/revision or assignment/publication,
and the captured flat graded form and policy. The command path locks the lifecycle row for
writing and rejects a cancelled attempt. Operation owners acquire guest authority before the
lifecycle lock and complete local reads, commands and receipt replay in the same transaction.
A failure rolls back the owner's writes. Every request, including replay, checks current access.
Contention on either the guest grant or the attempt preserves the same bounded classification.
MySQL 1205 becomes `IN_PROGRESS` (HTTP 409) and 1213 becomes `RETRYABLE` (HTTP 503).
The caller may retry the original operation after rollback. Database diagnostics stay private.

Closing the original invitation affects future admission. Explicitly withdrawing an execution,
result or review grant affects operations using that grant. A retained admission timestamp or
binding cannot extend current access. The formal assignment schema still restricts public guest
admission. Synthetic admitted guests exercise this access boundary. #623 owns the real start
binding and publication eligibility. #1064 owns the participant flow and result access on devices.
Public guest activation requires the separate #1049 and #710 evidence.

Consuming HTTP adapters use one issuer-scoped cookie or the dedicated `X-Guest-Access` header.
Use the established `attempts-v2` operation and DTO when an operation owner connects this adapter.
Document its exact scope and apply the route's CSRF protection for cookie-authenticated writes.
`GuestAttemptAccessHttp` rejects repeated guest evidence and mixed authorization and maps
unavailable targets to the same 404 ProblemDetail. Responses use `Cache-Control: no-store`.
Offline packages and replay use their separately authorized scope.

### Guest retirement and recovery (#1049)

[Rule A30](retention-and-erasure.md) has two independent UTC clocks. The v1 entry and
access rows use their own captured expiry. A guest attempt uses its admission expiry for the
exact revision or assignment publication. The first eligible instant is that expiry plus
30 days. An independent result grant, an unresolved purpose or an applicable hold can keep a
binding pending. The installation must confirm the applicable assignment deadline and current
references before allowing removal. Expiry and withdrawal continue to deny access immediately.

V234 adds an indexed security journal. The #611 writers record issuance, exchange, one-time
consumption, first use, rotation and withdrawal in the source transaction. Each event expires
90 days after its own timestamp. The migration imports only recorded facts, using the original
root first use. Counters in the exchange rate limiter have their own purpose. The current guest
model stores no display name or verified contact. Any future contact or abuse evidence needs
its own confirmed writer and classification before activation.

`GuestRetentionService.preview` reads one publication and kind in ID order, up to 50 candidates
plus a continuation check. Evaluate protections in one batch. For removal, recheck operator,
installation, tenant, ownership, policy, protection version and the exact source under the
publication lock. An uncertain reference stays pending while independent work can proceed.
A retired slot keeps its attempt ID and loses all guest fields. It cannot bind a new participant.
Keep results, audit, historical anonymous records and independently valid grants. Denial keys
prevent reuse of a retired fingerprint or legacy mapping. No raw credential enters cleanup.

Each working removal commits with a versioned receipt and #698 audit. After an uncertain
commit, retry the same input and operator in a fresh transaction. A changed input conflicts.
When two publications race on the same command ID, roll back the losing transaction, recheck
authority and read the winning receipt in a new transaction. Only an exact repeat can return
the original acknowledgement. A uniqueness failure without a matching command ID remains
unavailable.
The original removal anchors the 30-day backup deadline, even after recovery. Backup completion
requires separate evidence and remains pending here.

Before managed use, install exactly one `GuestRetentionAuthority` and `GuestRestoreControl` and
set `quizmaker.attempts.guest-retention-managed=true` on every reader and writer. Enabling
guest exchange also requires these controls. Pin authenticated local authority and independent
recovery evidence through commit. Only a positively identified live publication can skip replay.
For a restore, bind the installation, tenant, publication, snapshot, lineage, restore identity
and complete ordered evidence. Require positive coverage even for an empty history.
Replay a single verified removal or security fact per step, with its audit and checkpoint.
The authenticated order is fixed for a window. A security event can precede or follow the
removal it affects. Binding and security sources must match the snapshot and receipt exactly.
For an entry or access grant, `GuestRestoreControl.transitions` supplies the independently
confirmed changes between snapshot and removal, including those already replayed. Reconstruct
both fingerprints from the same locked row. Use empty fields for those transitions at snapshot
time and the confirmed timestamps at removal. Every other field must match both versions.
An already populated transition field must match its timestamp and the scoped security event
in the working journal. Missing proof or a changed guest leaves the row and checkpoint intact.

For example, if a withdrawal replays first, the next step can retire the withdrawn grant.
If removal replays first, the later journal step records the withdrawal without reissuing the
grant. Both orders preserve the original removal time and backup deadline.

A scheduling hold stops new removal. A preservation conflict also stops affected replay and
requires restriction until explicit resolution. Verify every surviving grant, denial key,
binding, protected result and security fact against independent evidence before serving the
publication. If an invitation was issued and retired between snapshots, a receipt alone
cannot reconstruct its denial key. Keep the publication closed until the missing issuance
evidence is recovered independently. Replay never issues credentials.

For example, a January 10 withdrawal still blocks the guest after restoring that morning's
snapshot. A January 11 expiry makes an unprotected binding eligible on February 10. The
withdrawal event remains until April 10 in 2027. A different guest keeps their own access.
Install V234 and all writers, reconcile any mixed-version interval, and verify independent
capture, restore and backup expiry before enabling guest traffic. Use a compatible forward
fix after writes. This internal server operation adds no offline or HTTP command.

### Public guest invitation exchange (#801)

`POST /api/v2/attempts/guest-capabilities/exchange` takes a prepared invitation, its exact
quiz/revision or assignment/publication, and the requested `WEB` or `NATIVE` transport.
Clients send the invitation in the JSON body and a fresh UUIDv4 in `Idempotency-Key`. A 200
response carries the START credential in a host-only, resource-scoped `Secure`, `HttpOnly`,
`SameSite=Lax` cookie for web, or in the acknowledgement body for native secure storage.
Native clients use `X-Guest-Access` on a compatible start. The operation creates no attempt,
subject binding or assignment membership. #623 owns adapting existing share links.

The shared MySQL admission store enforces both rolling windows before checking invitation
validity: 30 requests in 60 seconds per trusted client IP and 5 in 60 seconds per keyed
invitation fingerprint. If either is full, the same 429 reports the time until both allow a
request, rounded up to whole seconds. A limiter outage returns 503 for exchange. The ordinary
resolver continues to validate previously issued credentials via the capability store.

The exchange and current START resolution share a writable READ COMMITTED transaction.
An exact retry recovers the same credential from the original receipt while it remains
usable. The server reproduces the candidate with a purpose-separated key derived from
the existing installation rate-limit secret. Replicas need the same installation key to
recover the same receipt. An obsolete or withdrawn credential cannot be recovered through
an old receipt. The database retains fingerprints, and exchange responses are non-cacheable.
The route is controlled by `quizmaker.attempts.guest-exchange-enabled`, which defaults to off.
Restore reconciliation and integration into guest starts remain activation prerequisites.

### Authenticated subject resolution (#536)

`AuthenticatedSubjectResolver` is an internal application interface returning the existing
`AUTHENTICATED_USER/v1` value for a server-allocated attempt ID. Its Spring adapter reads only
the current `SecurityContext`: the authenticated `UsernamePasswordAuthenticationToken` with
`UserDetails` produced by the session/JWT boundary. Anonymous, unauthenticated, unsupported or
invalid principals fail closed. Principal account flags must be valid; a contradictory token
name and principal username is rejected. String/UUID principals and authentication details
cannot supply an alternative user, subject or guest identity. No raw credentials are inspected.

The user-owned `AuthenticatedUserLookup` performs one indexed scalar JDBC username query for current
active, non-deleted users, excluding the reserved `anonymous` sentinel. It does not load user
entities, roles, permissions, passwords or contact fields, and does not fall back to email or
interpret UUID-shaped usernames as user IDs. A missing or ineligible account receives the same
non-enumerating failure as an invalid principal. Database/transaction failures produce a typed
unavailable outcome; bounded outcome-only timing must never change success or failure semantics.
The repository fragment sanitizes driver failures at the SQL boundary and redacts the username
in JDBC parameter logging. Both reads use the caller's transaction connection when joining.

Resolution performs no writes and grants no resource permission. Its lookup checks current
eligibility, not a lifetime guarantee: #535 rechecks and locks eligibility when binding within
the eventual #600 start transaction. #537 owns attempt access, #625 owns guest resolution and
mixed-credential transport integration, and #609 owns public activation. Existing routes and
authentication responses do not invoke this resolver and remain unchanged. No endpoint, schema
migration or historical identity inference is introduced.

### Authenticated self-attempt access (#537)

`AttemptAccessService.requireAccess(attemptId, operation)` is the dark application boundary for
authenticated self-attempt `VIEW`, `ANSWER` and `RESULT`. The [6 November access decision](./decision-register.md#authenticated-self-attempt-access)
requires `ATTEMPT_READ` for view/result and `ATTEMPT_CREATE` for answer, plus current quiz ownership
or the same full-editor authority as #600. Public visibility, `ATTEMPT_READ_ALL`, role names and
caller-supplied identity cannot replace the immutable participant binding. A private quiz remains
accessible to its qualifying owner/editor for their own attempt; a removed quiz or revoked rights
deny access. Loss of editing rights also denies access to an already started public-quiz practice.

The existing #536 principal validation is reused through `resolveCurrent`, whose user-owned scalar
query takes a current shared lock rather than using the caller's earlier transaction snapshot.
The ordinary `resolve` lookup is nonlocking. First, a separate current locking read checks the
#535 binding using the exact `(user_id, attempt_id)` range and forces `ix_attempt_subject_user`.
Only a matching participant binding permits the subsequent bounded metadata read of lifecycle, trace scope, form,
policy snapshot and immutable quiz revision. This ordering and index selection prevent a locked
foreign subject/lifecycle/trace row from turning `DENIED` into an observable lock-timeout outcome;
a foreign or absent binding never reaches the metadata read. Missing roots,
unsupported metadata versions, mismatched revision references or unstarted/inconsistent lifecycle
evidence deny access. These queries read no questions, answers, policy JSON or source documents. The
quiz-owned access boundary locks current account, effective permissions and non-deleted quiz facts;
the revision's content owner must match the resource owner. A newer publication does not invalidate
the old attempt's saved revision or cause mutable-content reconstruction.

All reads join a caller transaction when one exists. Consumers must call this boundary inside
their own operation transaction after acquiring any command serialization lock. Shared access
locks last until that transaction finishes, including when it started before a permission change
under `REPEATABLE_READ`. Calling it without an outer transaction provides a current check only.
The returned references are invocation/operation-scoped facts, not a bearer credential or a cached
authorization grant. They do not authorize a lifecycle transition, delivery, grading, release or
an answer write; #523/#524/#543/#555/#556 retain those guards and their real integration tests.
`RESULT` can pass access checking while the result remains unreleased or does not yet exist.

The service writes no domain records. All missing/foreign/legacy/resource/version refusals use
the same content-free `DENIED` reason, without exception causes or suppressed diagnostics.
Absent authentication is `UNAUTHENTICATED`; ordinary storage failure is `UNAVAILABLE`.
Existing database-conflict classification is retained as `IN_PROGRESS` for MySQL 1205 and
`RETRYABLE` for 1213, without automatic retries. Failures within a joined transaction mark it
for rollback. The bounded `quizmaker.attempt.access` timer records operation/outcome only and
cannot change authorization. No HTTP route or exception advice is installed; future adapters
own uniform non-enumerating RFC 7807 mapping. Existing legacy routes remain authoritative.

`AttemptAccessMySqlIntegrationTest` creates real published, contract-bound content and invokes
#600 before checking access. It covers independent operation permissions, full-editor revocation,
wrong-owner and caller-identity probes, absent/legacy/partial/version-incompatible evidence,
old transaction snapshots, republishing, storage failure and actual lock contention. Under both
`READ_COMMITTED` and `REPEATABLE_READ`, locked foreign subject/lifecycle/trace rows return the same
`DENIED` as absent attempts for all three operations, while own contention retains `IN_PROGRESS`
and succeeds after the lock is released. It compares persisted state before/after reads, verifies
outer rollback, checks the binding lookup's actual index plan and measures SQL across multiple
owners/quizzes with small and larger forms (at most six SELECTs per successful check). External
storage is replaced only at its port.
These checks prove the access boundary; they do not claim target answer/result delivery or public
activation, which remain with their named consumers and #609.

### Authenticated subject storage (#535)

`AttemptSubjectService` is an internal, dark persistence boundary for `AUTHENTICATED_USER/v1`.
The immutable subject key is its type/version and user ID; the binding's natural key is the
server-allocated attempt ID. `bindOrReplay(trustedUserId, subject)` rejects a mismatched user,
missing/inactive/soft-deleted users and the reserved legacy `anonymous` sentinel. The trusted
argument must originate in the server authentication boundary, never a request field. #536
owns that resolver and #537 owns resource access; storage alone grants neither authentication
nor authorization. No current attempt route invokes this service.

V86 adds `attempt_participant_subject` with one row per attempt, exact type/version checks and
a non-cascading user FK. A read-only `AttemptSubjectEntity` mapping makes Hibernate schema
validation and test schema lifecycle aware of that FK; no runtime read traverses its lazy user
association and JDBC remains the only application writer. It does not read, backfill or alter legacy attempts. The table deliberately
has no FK to the legacy `attempts` model: #600 must create the target attempt and binding atomically
in its own transaction, using the same allocated ID. This storage increment does not prove that
start integration. It adds no guest subtype, account-erasure job or retention period; those remain
with #624/#851/#699 and the approved record-class rules.

First writes and identical retries serialize on the binding key. A conflicting user cannot replace
the winner. `bindOrReplay` returns the verified current stored binding and joins an existing
transaction, so a successful return is not an independent commit. Its later rollback removes the
new binding. Confirmed rollback and lost commit acknowledgement can both be reconciled by retrying
the same natural key after recreating the service. A shared user-row lock keeps eligibility stable
until commit; it does not prevent later account deactivation.

`read` returns either `Bound` evidence or `LegacyOrUnbound`. Absence proves no target binding, not
that an attempt exists or belongs to a particular user. It never derives identity from a legacy
user, sentinel or null reference. Retained evidence remains readable after soft deletion without
granting login/access. Unknown stored types/versions fail closed. Ordinary reads honor transaction
isolation: an older `REPEATABLE_READ` snapshot may still omit another transaction's binding after
an identical retry; use the verified return value or a fresh transaction.

Unit and real-MySQL fixtures cover identity disagreement, eligibility, unique/FK/type/version
constraints, concurrent identical/conflicting writers under both isolation levels, reached-write
rollback, commit uncertainty, recreated-service replay and participation in real JPA transactions.
The nullable historical-source fixture verifies preservation only; the current legacy `attempts`
schema does not permit null users. Reads use one indexed scalar query per binding and never traverse
JPA user/role/answer graphs. The bounded `quizmaker.attempt.subject.operations` timer uses only
operation/outcome tags and emits no identities. A database failure is a typed unavailable outcome,
not a successful empty read. Timer startup, registration and recording failures never change the
command result or replace its original error. Database tests prove successful standalone/outer
commits and preserved domain/rollback semantics with a real registry meter-type collision.

Schema conformance has two independent fixtures, each in its own temporary MySQL catalog: the
complete Flyway chain through V86 followed by Hibernate `validate` with the real mappings, and a
controlled Hibernate `create-drop` over the explicitly prepared retained-subject FK. An unmapped-FK
negative control fails on DDL errors. These fixtures do not recreate the shared legacy schema or
claim that mapping the new FK reconciles old Flyway/Hibernate constraint names. Timestamp precision
is preserved during validation; the controlled lifecycle alone asserts Hibernate's generated schema.

Before target writes, recovery can disable the dark consumer; after
target writes, preserve the binding evidence and use a forward fix rather than destructive downgrade.

After account deletion, [minimal participant identification is retained in non-training results](./decision-register.md#retained-non-training-identity) and may be read only with current access rights to that result and identity. The retained fields are the participant's name/designation from the assignment and stable participant identifier, without contact data. Do not use email or phone as a fallback name/identifier or copy the rest of the profile. The identifier distinguishes equal names within the applicable scope; the display name does not establish verified real-world identity. The retained subject/identity does not preserve login capability or grant access. Source/capture timing, identity corrections and handling of missing or contact-based historical labels remain [contract work](./open-questions.md#oq-r03); do not invent historical identity.

---

## Question Bank Selection

[Q38](./decision-register.md#preparation-batch-approved) requires an independently editable question copy for authorized reuse of another author's content, with retained provenance and only authorized material bindings. A source correction does not silently alter that copy; no existing published revision changes. Reading the source is not permission to copy it. Prepare explicit question ownership/source authority and compatible handling of existing shared/orphaned records; the current attachment method is not proof of the approved reuse contract.

Question selection is separate from ordering.

Selection answers:

> Which questions belong in this attempt?

Ordering answers:

> In what order are those selected questions shown?

### Pure ALL/MANUAL_SET selection boundary (#544)

`QuestionSelectionService` is an internal, side-effect-free boundary for already authorized
server callers. It selects immutable **item occurrence IDs**, not mutable question IDs or
question-revision IDs. Repeated occurrences of the same question remain separate items.
`QuestionSelection` defines version 1 of its input, configuration, output, evidence and supplied
atomic-group metadata. Each strategy also has an explicit algorithm version. The #544 increment
supports version 1 of the exact identifiers `ALL` and `MANUAL_SET`; #545 extends the internal
boundary with the random strategies described below.

The caller supplies the complete eligible metadata from one immutable revision. `ALL` selects
each eligible item exactly once. `MANUAL_SET` selects exactly the configured IDs, bounded by
that eligible membership, without a new numerical quiz-size quota. Both return authored
revision order, independent of metadata/configuration iteration order. Positions may have gaps;
duplicate IDs or positions are errors rather than a reason to deduplicate or break ties by UUID.
Manual configuration IDs are canonicalized as a set; their supplied order is not display order.
An `ALL` configuration cannot also carry unused manual IDs.

An empty eligible revision produces an empty result. An explicitly empty `MANUAL_SET` also
produces an empty result against a nonempty revision. This represents selection only: it does
not authorize starting an empty quiz. Start eligibility belongs to the consuming use case.
The existing resolved-policy vocabulary remains `ALL`; an internal `MANUAL_SET` configuration
does not add a public policy option, change canonical policy bytes or activate a new route.

`Input.fromRevision` checks the exact content binding from #515 against #597's real immutable
revision and projects item IDs/positions only. All items are eligible in this projection.
Callers applying further eligibility rules supply their complete verified metadata to `Input`;
the selector does not resolve ownership, permissions, visibility, contract availability or bank
membership from client claims. Neither constructor nor result is authorization evidence.

Optional atomic groups are supplied metadata, not section/case authoring or a database read.
Every group must be nonempty with distinct known eligible IDs; duplicate group declarations
are rejected. Each supplied group must be selected whole or not at all. Partial selection fails
without expanding the set or dropping requested items. Overlapping supplied constraints are
evaluated independently. These fixtures prove this local validator, not future case publication
or section-runtime integration owned by #552/#546.

The immutable result contains only selected IDs and evidence of the input/configuration/strategy
and revision versions. It omits question content, answers and unselected bank/group membership.
Evidence is not a complete input digest, command receipt or substitute for persisted exact form
membership/order. #522 owns materialization and persistence; #547/#600 own start integration,
and the applicable conformance/activation gates remain separate. No content hashing occurs.

Unknown versions/strategies, malformed metadata, missing/ineligible IDs and invalid/partial groups
fail through bounded `QuestionSelectionException` reasons without rejected values or causes.
The input's diagnostic string includes counts only. The #544 increment introduces no log, metric label, transaction,
repository, clock, random source, public endpoint, migration or offline package.
N+1 is inapplicable: the selector performs no storage/relationship reads. Plain tests cover
golden results, permutations, empty/invalid inputs, defensive copies and real in-memory
revision/policy/ordering composition; that composition is not persistence or start proof.

### Pure deterministic random selection (#545)

The same `QuestionSelectionService` accepts internal `RANDOM_COUNT` and `RANDOM_PERCENTAGE`
configurations over immutable eligible occurrence IDs. Both remain dark: the resolved policy,
public API, `FREE_PRACTICE/v1` and canonical ALL start remain unchanged. These are algorithms,
not a second start service or evidence that formal assignments are available.

The [9 November owner decision](decision-register.md#random-percentage-selection-ceiling)
selects upward rounding for percentage size. Percentages use integer basis points from zero
to 10000 inclusive. `ceil(candidateCount × percentageBasisPoints / 10000)` uses a long product,
so 33% of ten gives four, 50% of three gives two, and even int-sized pool arithmetic does not
overflow. Zero and empty selections remain valid at this pure boundary; the start consumer
owns empty-attempt eligibility. Count exceeding eligible membership fails with
`INSUFFICIENT_CANDIDATES`; there is no partial result, resampling or fallback.

Random input additionally requires a versioned `SelectionContext` carrying a **server-owned**
operation identity. The authorized consuming use case supplies the immutable revision,
complete eligible metadata, configuration and operation identity. Neither this record nor its
constructor is authorization evidence. No request accepts seed bytes, key material, a selected
replacement result or a client-chosen authoritative operation identity. #547 must establish
that authority at the actual start boundary; #545 does not claim integrated HTTP enforcement.

`SelectionSeedSource` is the project-owned port. `HmacSelectionSeedSource` implements
`selection-seed/v1` with HMAC-SHA-256 and separately configured secret material. The optional
Spring properties are `quizmaker.attempt.selection.seed-key-version` (positive integer) and
`quizmaker.attempt.selection.seed-key-base64` (canonical Base64 of a dedicated 32-byte key).
Provision the dedicated key through the installation's secret configuration; never reuse an
authentication/provider key or put it in source, logs, public DTOs or metric labels. Missing or
malformed configuration yields `SEED_UNAVAILABLE` on random selection, while application
startup and ALL/MANUAL_SET remain usable.

The seed message is the ASCII domain `quizmaker/selection-seed/v1` followed by a zero byte;
big-endian 32-bit input, revision-schema, configuration, algorithm, context and key versions;
count and percentage (unused value `-1`); revision and operation UUIDs as two big-endian
64-bit words each; then 32-bit strategy-name byte length and exact ASCII strategy name.
Candidate order, mutable content and system time are absent. Reusing an operation identity
under another revision/configuration/key version derives different seed evidence.

`random-selection/v1` ranks each occurrence with HMAC-SHA-256 keyed by that derived seed.
The message is ASCII `quizmaker/random-selection/v1`, a zero byte, and the occurrence UUID's
two big-endian 64-bit words. Compare digest bytes unsigned, with canonical UUID-string order
as the deterministic collision tie-break. Select the required prefix, then return IDs in
authored revision order. Selection membership and question display ordering remain separate.
The calculation uses O(n log n) time and O(n) extra space for n eligible items; no storage or
network access occurs. Supplied atomic groups are explicitly unsupported for random strategies
until #546; existing ALL/MANUAL_SET whole-group validation remains unchanged.

Bounded `RandomEvidence` records algorithm/context versions, server operation identity, key
version, a SHA-256 fingerprint of the **32-byte derived seed**, candidate count and exact
selected count. It contains no key, raw seed, question content or unselected bank membership.
Seed material uses defensive copies and redacted diagnostics. Request/seed diagnostics do
not print operation/revision identities or secret material. The only digest inputs here are
bounded metadata and seed bytes; documents are never read or hashed for selection/versioning.

Repeat construction with the same key version, key material and context reproduces exact IDs
and evidence after a new service/source instance. A key rotation is explicit new evidence;
historical forms are never regenerated using the current key. #547 must persist final IDs,
ordering and evidence atomically with start. #668 must use the real #545/#547 composition for
start/resume before formal activation; #604 owns stratified quotas, not this algorithm.

Tests use a public synthetic key and an independently calculated HMAC golden vector. The D38
fixture has 40 fixed occurrences (16/8/8/4/4 by authored family), operation UUID integer 6 and
key version 7; RANDOM_COUNT selects 20 exact golden IDs with composition 8/4/4/2/2. Family is
not an algorithm input. This proves selection only, not grading, persistence or restart of an
attempt. Property-style cases cover sizes, rounding, permutations, uniqueness and server
contexts; negatives cover insufficient pools, malformed versions/metadata, unavailable seeds
and unsupported constraints. New-instance, concurrent-call and Spring wiring tests use the
real seed adapter. N+1 is inapplicable because this increment adds no JPA read path.

### Candidate selection strategies

```text
ALL
MANUAL_SET
RANDOM_COUNT
RANDOM_PERCENTAGE
STRATIFIED
WEIGHTED_RANDOM
UNSEEN_ONLY
INCORRECT_ONLY
LOW_CONFIDENCE_ONLY
DUE_FOR_REVIEW
ADAPTIVE
```

### Stratified selection

[#604](https://github.com/Gegcuk/QuizMaker/issues/604) adds an explicit, server-owned
`STRATIFIED` strategy. Existing starts retain their configured behavior. For a request
for ten random questions without composition constraints, continue using `RANDOM_COUNT`
with a count of ten. Stratification requires an exact total, an equivalence group, and
versioned quota shares. For example, ten questions at 40% grade 2, 40% grade 3 and 20%
grade 4 yield 4, 4 and 2 questions from the immutable published revision.

- Shares sum to 10,000 basis points. Use largest-remainder rounding with ties in stable
  bucket order. A quota can target a difficulty, a topic, or a topic/difficulty pair.
  Allocation gives each selected question one place and can move a multi-topic question
  between its eligible buckets to find a complete allocation.
- Canonical starts use recorded `difficulty-scale/v1` values and the immutable
  [topic IDs](#scoped-question-topics-799) on the selected revision. Later draft or
  catalogue edits have no effect on either dimension. The public strategy settings
  remain unchanged pending legacy reconciliation.
- The sectioned start uses the already-published policy and the existing structured
  form validator. It selects an atomic case as a whole and preserves section and item
  order. Publication checks that the immutable revision can satisfy the policy.
  Selection solves independent difficulty quotas separately when every eligible case
  belongs to a single quota. With mixed cases, publication and start run the same
  bounded search for the number of cases of each difficulty composition. The start seed
  selects the concrete cases and remaining independent questions after that calculation.
  If the search reaches its work limit, the operation reports temporary unavailability.
  An impossible allocation fails before any authoritative start effects commit.
- The form stores exact selected occurrences and order. Its selection evidence stores
  the quota configuration, equivalence group, allocation and existing bounded seed
  provenance. Materialization and later use validate the saved allocation and bank size
  against the immutable revision. Current stratified starts pass the entire revision
  into selection, with quota eligibility and case constraints applied inside the selector.
  Committed replay uses the saved form and verifies its evidence
  without selecting again. Participant responses carry only the selected presentation.
  Reporting still requires the same scoring and revision contracts to compare forms
  in one equivalence group.
- The authenticated D38 formal assignment uses its captured `RANDOM_COUNT` policy.
  The current practice and published section-policy paths exercise `STRATIFIED`.
  Proving rejection of an impossible quota on an authenticated formal assignment
  requires a formal route with an approved stratified policy.

Example:

```text
Total: 20 questions

Topic quotas:
- Java: 5
- Spring: 5
- SQL: 5
- Security: 5

Within each topic:
- Easy: 2
- Medium: 2
- Hard: 1
```

This permits different participants to receive different questions while preserving comparable form composition.

### Candidate constraints

Selection should eventually support:

- minimum questions by tag;
- maximum questions by tag;
- required questions;
- recently seen exclusions;
- mutually exclusive questions;
- one question from a group of equivalent alternatives;
- prerequisite constraints;
- complete case-block inclusion;
- question-type quotas;
- difficulty quotas;
- content-exposure constraints;
- exclusion of retired or invalid items.

### Impossible selections

Under [#673 A14](https://github.com/Gegcuk/QuizMaker/issues/673), an unsatisfiable formal selection fails at publication/start. Practice also fails unless an explicit saved typed policy authorizes a partial/fallback form and records its unmet constraints and actual composition. This exception never permits silent degradation or invents a fallback for a policy that has none.

The system must not silently:

- reduce the requested count;
- ignore a topic quota;
- split an atomic case block;
- replace stratified selection with random selection;
- downgrade an unknown strategy to `ALL`.

### Equivalent forms

The architecture must distinguish:

```text
sameContent
sameOrder
equivalentComposition
equivalentDifficulty
individualRandomization
```

Two students may receive different questions while still receiving forms designed to be equivalent.

This equivalence should be auditable through composition metadata without exposing hidden questions or answers.

Advanced statistical equating is a future product capability, not implied by simple topic and difficulty quotas.

---

## Question Ordering

Candidate strategies include:

```text
AUTHORED
SHUFFLED_PER_ATTEMPT
STABLE_PER_USER
STABLE_PER_ASSIGNMENT
STABLE_PER_SHARE_LINK
STABLE_PER_COHORT
SEEDED
DIFFICULTY_ASC
DIFFICULTY_DESC
TOPIC_GROUPED
TOPIC_INTERLEAVED
ADAPTIVE
```

A fixed authored order is necessary when:

- later questions depend on earlier ones;
- the quiz follows a teaching sequence;
- all students discuss question numbers together;
- the content represents one story or case;
- stable comparison is more important than randomization;
- accessibility requires predictable navigation.

### Authored-order contract boundary (#520)

`AuthoredQuestionOrder` is a pure, internal `AUTHORED/v1` contract implementing the
authored-order part of #612 R01. Its immutable input contains the ordering format version,
quiz-revision ID/schema version, existing `QuestionOrderingPolicy`, complete trusted item
metadata (source occurrence ID and authored position), and explicit already-selected item IDs.
Selection remains a separate operation; ordering a supplied subset does not implement `ALL`
or `MANUAL_SET`. `Input.fromRevision` projects the real #597 immutable revision and checks
that #515's resolved content binding names that same revision. The metadata-only constructor
accepts already-resolved server facts; neither constructor proves existence or authorization.

Ordering uses authored position, independently of input/query order and UUID ordering. Positions
are nonnegative integers and may have gaps, matching #597/#519; missing positions, repeated
positions, duplicate source/selected IDs and selected IDs outside the revision fail explicitly.
Ambiguous unselected source metadata is rejected too. There is no UUID tie-break, silent
deduplication, renumbering, randomization or fallback to mutable authoring data. Empty selections
are representable without deciding whether a later start operation may accept them.

The immutable result contains the exact ordered source item IDs and typed evidence of the
ordering format, revision/schema and strategy/algorithm version. Two occurrences of the same
question revision retain their separate item IDs. Unknown ordering/revision versions fail closed;
unknown strategy versions are also rejected by the existing policy contract. Errors use bounded
`QuestionOrderingException` reasons without content or resource identifiers. Input/evidence/result
contain no question text, answer keys, hints, explanations or caller identity.

This boundary performs no I/O, relationship loading or writes and introduces no endpoint,
migration, telemetry, selection quota or application-service dependency. #521 owns option order;
#522 owns actual form materialization/persistence, including #612 D05's exact persisted order;
#600 owns start composition and #609 owns public activation. A deterministic calculation is not
proof of persisted resume/review behavior or activation of those future integrations.

### Shuffle scope

Randomization may operate on different units:

```text
QUESTIONS
SECTIONS
QUESTIONS_WITHIN_SECTION
CASE_BLOCKS
QUESTIONS_WITHIN_CASE
```

For example, section order may remain fixed while questions within each section are randomized.

---

## Answer Option Ordering

Option ordering is independent from question ordering.

Candidate strategies:

```text
AUTHORED
SHUFFLED_PER_ATTEMPT
STABLE_PER_USER
STABLE_PER_ASSIGNMENT
STABLE_PER_COHORT
SEEDED
```

Question- and option-level constraints include:

```text
shuffleAllowed
shuffleGroup
pinnedPosition: FIRST | LAST | NONE
preserveRelativeOrder
semanticOrder
```

These constraints support:

- “All of the above”;
- “None of the above”;
- Likert scales;
- Strongly disagree to strongly agree;
- chronological choices;
- grouped dependent options;
- matching questions;
- matrix questions.

The exact option order is persisted in the form and never regenerated during resume or review.

### Dark option-order storage and calculation (#521)

`FormOptionOrderService` adds exact option order alongside #519 without changing its identity-only
contract. Its already-authorized internal caller supplies trusted owner scope, a fixed form and
the resolved `AnswerOrderingPolicy`. The service loads the owner-scoped immutable revision and
resolves its exact saved response/scoring bindings through #598. External transactions must first
declare their complete revision scope using `QuestionRevisionContractService.declareScope`.
The operation joins that transaction; returning successfully does not commit an outer transaction.

The exact response adapter explicitly supplies `OptionLayout/v1`. Its default implementation
rejects unsupported contracts, so an existing adapter never silently acquires option support.
The descriptor partitions the complete authored option list into contiguous ordered blocks.
Members preserve their relative order; unpinned blocks may move as units; FIRST/LAST blocks stay
anchored. A semantic-order or shuffle-disabled question declares `shuffleAllowed=false`.
These are trusted adapter facts, not new authoring fields or an interpretation of arbitrary JSON.
Unsupported constraints must not be weakened into a permissive descriptor by a future adapter.

`AUTHORED/v1` preserves immutable authored positions. `SHUFFLED_PER_ATTEMPT/v1` uses Fisher-Yates
over movable blocks, seeded by the first eight SHA-256 bytes of the fixed big-endian format:
32-bit version 1, form UUID (two 64-bit words), then form-item UUID (two 64-bit words). Java Random's
specified algorithm and a frozen vector define this calculation version. Only 36 bytes of bounded
identity metadata are hashed; no document/question text is hashed. This is option display order,
not an unpredictable formal question-selection strategy or proof of persisted form evidence.
The exact stored order remains authoritative; reads never run the algorithm or reshape it from
mutable authoring data. A changed strategy, form or descriptor that produces different evidence
cannot overwrite an existing order.

The initial boundary accepts the five baseline family types. Concrete response/scoring adapters
remain #701's work; registry availability and adapter-supplied complete metadata are required
before a type can actually be written. No binding/version is inferred from a question-type enum
or the legacy handler. Tests use explicit registry component adapters and do not prove #701's
grading semantics. An adapter for an option-free question supplies an explicitly empty layout;
options are never fabricated. Repeated occurrences of a question have separate form-item order.

V89 adds `attempt_form_option_order`, `attempt_form_item_option_order` and `attempt_form_option`,
plus supporting unique indexes. Composite foreign keys bind each stored option to the correct
immutable question, source occurrence, fixed-form item and exact contract pair. Unique item-option
and display-position keys reject duplicate membership. Root/item counts distinguish a complete
empty order from absent or incomplete evidence. Existing forms are not backfilled and remain
without option-order evidence until explicitly processed through this boundary. There are no
cascades, retention jobs, destructive downgrade or legacy-attempt rebinding; recovery after writes
uses forward-fix.

Form and order writes commit atomically. Per-form serialization/current reads preserve identical
replay under READ_COMMITTED and REPEATABLE_READ, including an older snapshot; changed input conflicts.
The order root retains its exclusive lock through commit. Final comparison uses current FOR SHARE
reads without upgrading shared revision/binding locks. Different empty forms of the same revision
can therefore commit independently; MySQL tests synchronize both writers after real inserts and
before comparison under both isolation levels.
Unknown commit outcome is reconciled by replaying the same identities, never by allocating a new
form. Missing/foreign IDs are omitted by owner-scoped metadata reads; persistence failure is not an
empty result. Invalid stored versions, counts, binding metadata or positions fail closed.
Reads use three metadata SELECTs per batch of at most 500 requested IDs, without question content
or JPA relationship traversal. Multi-parent/increasing-option fixtures measure this bound.

The bounded `quizmaker.attempt.option.order.operations` timer carries operation/outcome only;
unavailable/unknown commit acknowledgement is `persistence_unavailable`, not a proven rejection.
Timer startup/recording failure cannot change command results. No new operational threshold is selected.
This increment adds no endpoint, permission, participant response, attempt start or activation.
#522/#600/#526 own materialization/start/delivery composition; #609 owns public activation.
Stored component fixtures are not proof of those future runtime integrations.

---

## Attempt Forms

An attempt form represents exactly what may be delivered to a participant.

### Verified fixed-form metadata (#613)

V114 adds nullable `fingerprint_version` and `form_fingerprint` to the existing option-order root.
Both are supplied by the first aggregate INSERT and never overwritten by exact replay. The
root and all children still commit together under the existing per-form serialization and RC
contract. A reached failure rolls back the fingerprint with the form/order; an uncertain commit
is reconciled with the original identities. No new transaction, retry or table is introduced.
Ordinary v2 metadata reads remain non-locking RC SELECTs; explicit internal shared reads include
the saved form positions in their existing shared-read contract, without adding a v2 RR fallback.
The nullable pair represents pre-upgrade unverified evidence, not permission to serve it.

`form-fingerprint/v1` uses SHA-256 over streamed big-endian metadata. The encoding begins with
the `QMFF` integer domain marker and version, then form UUID/schema, quiz-revision UUID,
order schema, ordering enum and algorithm version, and item count. In saved position order,
each item contributes item/source UUIDs, position, question-revision UUID, length-prefixed
response/scoring contract IDs and versions, option count and the exact option UUID sequence.
UUIDs are two 64-bit words; lengths, counts, positions and versions are 32-bit integers; strings
are UTF-8 (fixed enums and bounded ASCII contract IDs). Input collection iteration order is
not authority. Empty forms have an explicit encoding. The golden one-item fixture hashes
191 bytes to `9d1351585d3818df2041b4dcc278e8e2eafbf1dcbc7c4934613788135e253110`.

The encoder accepts only `FixedForm` and `FormOptionOrder`, streams directly into the digest
and records actual input bytes for diagnostics. No question/document content, private answer,
image, URL or storage call is available to it. Five hundred items with six options each and
maximum-length contract IDs encode about 208 KiB, independent of source-content size. This is
a measured fixture, not a new product limit. Work is linear in item/option metadata; it does not
claim constant work for arbitrarily large forms or solve the separately owned whole-quiz reads.

`JdbcFormOptionOrderRepository` includes saved positions in its existing item metadata SELECT
and verifies the complete fingerprint before returning any order. Its batched read remains three
SELECTs per up to 500 visible form IDs. Missing/unknown fingerprint evidence rejects before child
loading; mismatch or incomplete evidence rejects the entire batch. The shared read paths inherit
the same check. Identity-only #519 reads remain metadata storage, not verified participant forms.
Application delivery/view paths continue mapping corrupt evidence to their existing safe HTTP 500
problem and storage outages to 503; no partial DTO or new public schema is introduced. The bounded
option-order read timer records `integrity_failure` without resource IDs, hashes or content.

The [strict transition decision](decision-register.md#fixed-form-integrity) forbids automatic
backfill on read/replay. Before rollout, an operator inventories pre-existing v2 order roots with
either integrity field absent; any such rows require explicit handling before enabling affected
reads. Legacy v1 attempts remain classified as legacy history and use their existing reader; no
target form, fingerprint or historical snapshot is fabricated. A corrupt existing target binding
never becomes a legacy fallback. After writes, retain the additive fields and forward-fix.

### Fixed-form identity storage boundary (#519)

`FixedFormService` is a dark internal application boundary for already authorized server callers.
It stores identity and supplied positions only; it does not start an attempt, select questions,
resolve participant authority, deliver content or activate a new execution route. The trusted
owner scope is checked against the immutable quiz revision. It is additional persistence scoping,
not permission to publish, view or take a quiz and not a client-supplied identity claim.

V85 adds `attempt_form` and `attempt_form_item`. A v1 form has an immutable ID, schema version,
quiz-revision reference and item count. Each item has a stable ID scoped by its form, one source
item in that exact quiz revision and a nonnegative position. Item identity, source occurrence
and position are independently unique within a form. Composite foreign keys prevent attaching
an item from a different revision even when both sources exist. The source item identifies its
immutable question revision; question text, answer keys and response/scoring algorithms are not
copied or inferred. This foundation can retain unbound question identities: resolving supported
response/scoring implementations remains the later materialization/start boundary.

The service preserves supplied positions (including gaps) and returns items in position order;
it does not implement an ordering algorithm. Empty forms are structurally representable without
deciding whether a later use case may start one. Option order is #521, materialization is #522,
fingerprint/legacy-read interpretation is #613, and canonical start is #600.

Create/replay is atomic and keyed by the form ID. Identical immutable metadata replays successfully;
changed revision, cardinality, item identity, source or position conflicts. The root's immutable
item count prevents a larger retry from appending items. Unique-key no-op inserts serialize
competing writers without overwriting the winner; a final ordinary RC read compares all item
metadata before commit while the root is exclusively owned. Any late mismatch rolls back provisional inserts. Different forms do not require
an exclusive quiz lock. These guarantees cover the supported service/repository boundary, not
privileged SQL updates/deletes. No trigger or database access-policy change is introduced.

`findByIds` omits missing and foreign-owner forms, deduplicates requested IDs and retains request
order. It reads two metadata queries per batch of up to 500 visible form IDs, independently of
item count; an entirely missing batch needs only the root query. Parameter batching is not a
quiz-size or selection limit. Both queries are ordinary non-locking reads governed by transaction
isolation. An older `REPEATABLE READ` metadata-only reader may omit a later committed form;
create/replay now rejects such a caller before work. Writes own/join writable RC and see the
complete committed winner and their own inserts. The returned form is already verified. Successful return inside an
enclosing transaction does not commit it; a later rollback still cancels the new form and its items.
Write serialization and exact comparison remain inside `createOrReplay`. Ordinary reads take no
shared row/gap locks that would need upgrading when concurrent callers subsequently create/replay.
No JPA relationships, question payloads, media objects or document contents are loaded by these
operations.

Failures use bounded `FixedFormException` reasons without identifiers or SQL diagnostics.
Transaction/connection failure, including an unknown commit outcome, is reported as
`PERSISTENCE_UNAVAILABLE`: reconcile using the same form ID and exact metadata, never assume the
write disappeared or allocate a replacement identity. No automatic transaction retry is added.
The operations timer uses only `operation` (`create_or_replay` or `read`) and bounded `outcome`
tags. Success describes completion of this service boundary; an enclosing transaction may still
roll back. The combined create/replay operation does not claim to distinguish first insertion
from replay using driver-specific affected-row counts.

The migration neither alters nor backfills legacy attempts. Foreign keys retain the exact revision
references without deletion cascades. Retention/erasure remains purpose-scoped under #664 and its
implementation owners; this store adds no cleanup worker or retention period. Before target
writes, application rollback leaves empty additive tables. After writes, retain the tables and
use a forward fix. Existing quiz, training, authentication, scoring and public API contracts stay
on their current paths until their separately owned activation gates pass.

### Dark redacted fixed-form materialization (#522)

`FixedFormMaterializer` composes the existing immutable revision, selection, authored question
order and exact option-order boundaries. Its internal command supplies a fixed form with stable
form-item IDs, #544's selection result, #520's ordering result and the option-order policy. The
trusted server caller establishes eligibility and authorization; the owner ID only scopes the
retained revision. No client-supplied owner, include flag or raw question JSON is accepted as
disclosure authority. Selection IDs denote revision occurrences, including separate occurrences
of the same question. The materializer validates revision evidence, membership and the exact
authored source sequence before writing. Gapped positions and structurally empty forms retain
the existing #519 semantics; this does not decide whether a start may accept an empty form.

The service resolves the exact saved response/scoring bindings and calls the real #521 writer.
Form identity, items, contract bindings and complete option order join one transaction. A caller
already in a transaction must declare its complete #598 revision scope first; successful return
does not commit that transaction. A projection failure after actual inserts rolls back the new
form/order together. A caller cannot catch that failure and commit partial rows. Identical retries
reuse all identities; changed form/order conflicts without overwriting retained evidence. An
unknown commit acknowledgement is reconciled with the same command, not a new form identity.
Materialization and option-order creation now own/join writable RC. Incompatible callers reject
before scope/content work. Exclusive unique roots protect exact replay; ordinary RC child reads
see both the committed winner and the transaction's own writes.

The returned `ParticipantForm` is separate from `FixedForm`, `QuestionRevision` and contract
evidence. It exposes only form/item identity, display position, question family, question text and
closed `ParticipantContent` records. It has no raw JSON, source key, question/revision/owner ID,
correctness, answer, hint, explanation, scoring or private provenance field. Options carry immutable
option UUIDs and text, and the projector applies the exact order verified by #521. Missing, extra,
duplicate or wrong-family presentation data fails; source payloads and adapter diagnostics are
not retained as exception causes. #612 D05 is implemented with existing immutable content
references and persisted order, without copying complete question payloads or a new migration.
Fingerprint verification remains separately owned by #613.

The shared option-order service sanitizes unexpected `optionLayout` adapter exceptions at the
invocation itself, before any `TransactionTemplate` can log rollback diagnostics. Known contract,
option-order and revision failures retain their bounded type/reason but are rebuilt without causes
or suppressed exceptions. The same protection applies to direct option-order callers and callers
through the materializer. Regression fixtures enable the actual transaction DEBUG logger, assert
that throwable-bearing events occurred without protected markers, and verify rollback and a
successful retry through both paths.

The projector also rebuilds known `participantContent` contract/materialization failures with the
same reason, removing causes and suppressed diagnostics before rollback logging. Two reached-write
MySQL regression cases verify the returned exception, actual DEBUG events, complete rollback and
a successful retry; a safe top-level message alone is not sufficient evidence of redaction.

Presentation support is explicit on the exact `VersionedResponseContract` through
`participantContent`; its default rejects unsupported contracts. The first presentation vocabulary
covers text-only MCQ_SINGLE, MCQ_MULTI, TRUE_FALSE, FILL_GAP (with or without options) and ORDERING.
The adapter owns source-key interpretation and must describe the complete presentation rather
than silently dropping unsupported material. This boundary rejects attachments without a supported
retained representation; embedded media must be rejected by the exact adapter when it cannot
retain and represent it. Media-aware presentation needs the actual publication/binding/retention
integrations, including #830 where applicable. No binary-lifetime or media delivery guarantee is
inferred from an asset ID. The other four families keep their separately owned adapter gates.

`ParticipantFormProjectorTest` verifies the closed representation, stable option identity,
reordering, defensive copies, hidden-item omission, optional Fill Gap options and protected-field
absence. `FixedFormMaterializerMySqlIntegrationTest` composes real Flyway/JDBC repositories,
registry, contract service, form/order services and transactions. It proves reached-write rollback,
outer rollback-only behavior, restart/lost-ack replay, both isolation levels, concurrent successful
controls and typed conflicts, owner denial, changed immutable revisions and bounded SQL for
multiple forms/increasing child counts. Its family adapters are explicit component fixtures with
valid source shapes: they do not prove #701's actual validation/scoring, #700's publication writer,
#600's start or #526's participant-read integration. No JPA relationship loading is introduced.

The `quizmaker.attempt.form.materialization` timer has fixed format and bounded outcome labels.
Success covers a completed materialization boundary, including identical replay; it does not claim
an outer transaction committed or distinguish insert/replay with driver-dependent affected counts.
Telemetry failures cannot change the business outcome, and unavailable persistence is never an
empty form. The increment introduces no endpoint, policy change, permission, provider call,
attempt/lifecycle/subject/trace write, offline package or public routing change. #600 owns start
composition, #524/#526 delivery, and #609 public activation and compatibility conformance.

### Precomputed form

All selected questions and option orders are resolved at start.

Suitable for:

- ordinary practice;
- randomized tests;
- section-based assessments;
- offline-eligible full forms.

### Neutral progressive append contract (#661)

`ProgressiveFormAppend` and its pure `ProgressiveFormAppendPlanner` define append/v1 metadata
shared by Adaptive and Branching. `ProgressiveFormAppendPort` is the Form-owned application
contract for future storage integrations; this increment supplies no adapter, Spring bean,
progressive start, participant projection or HTTP operation. Existing fixed-form storage,
fingerprints, policies, transactions and delivery remain unchanged.

An append names the exact form/revision/schema, expected form version, decision kind and stable
decision/evidence references, and a nonempty ordered suffix of stable form-item/source-item IDs.
The source IDs identify immutable revision occurrences, not mutable questions. Trusted complete
revision membership bounds the form without adding a numerical product quota. Revision formats
1–3 can be referenced as metadata; accepting their references does not activate structured delivery.
No question/document payload, answer, candidate content, raw evidence or content digest is accepted.
The strategy integration owns resolution and validation of the actual decision/evidence contents.

An empty progressive form starts at version zero. Every fresh nonempty append advances the version
once and extends contiguous zero-based presentation positions without changing the prefix or
reusing an item/source occurrence. Supplied order is never repaired by sorting. A stop or terminal
decision is not an empty append; its semantics remain with the consuming strategy/lifecycle owner.
Fixed-form append is explicitly rejected; supported gaps in existing fixed positions remain valid.
Unknown contract/revision versions, wrong references, missing inputs and invalid metadata fail with
bounded typed errors. Diagnostic strings omit resource, decision, evidence and item identifiers.

The adapter must look up the exact `(formId, decisionId)` receipt, not only its latest receipt.
An identical request returns the original acknowledgement even after later appends; changing the
expected version, kind, evidence reference or selected suffix under the same decision conflicts.
Replay also checks the retained positions against the supplied current prefix. Fresh stale/future
versions reject. A pure plan never writes or repairs state and is not evidence of commit.
Validation is linear in supplied revision/prefix/suffix metadata; this contract makes no constant
read-cost or database concurrency claim.

For example, an internal Adaptive decision proposes items C then A at positions 0 and 1 against
form version zero. The plan describes version one and that suffix. A later trusted observation
may contain C, A, D at version two; replay of the first decision still returns version one and
performs no append. Constructing that observation in a contract test proves neither persistence
nor that a participant could receive any of those items.

#571 and #574 must implement the real writer in the caller's existing writable READ_COMMITTED
transaction under #905, with current authority checked even on replay. Decision, evidence, append,
expected-version guard and receipt commit or roll back together. They must serialize by form,
enforce one expected-version winner and unique form/decision identity, and preserve independent-form
progress. A returned receipt is provisional until its enclosing transaction commits; no caller-set
boolean or in-memory value certifies that commit. Delivery/resume reads the authorized committed
form and its real decision/evidence. Lost acknowledgement is reconciled with the original complete
request. Each adapter must prove actual MySQL races, reached-write rollback, restart/replay and
commit-before-delivery; pure contract fixtures cannot satisfy those integration gates. Adaptive
#694 and Branching #670 retain their independent public conformance/activation ownership.

### Progressive form

The form grows during execution.

Suitable for:

- adaptive selection;
- branching scenarios;
- some mastery workflows.

```text
AttemptForm
├── mode: PRECOMPUTED | PROGRESSIVE
├── formVersion
├── formHash
├── itemSequence
├── sectionMembership
├── caseMembership
├── optionOrder
├── selectionEvidence
└── algorithmVersions
```

Every progressive extension is persisted before the item is delivered.

This hypothetical v2 example illustrates the shape of a decision. Its topic
mastery signal falls outside [Adaptive v1](adaptive-execution.md).

```text
selectedItem: question-revision-219
strategyVersion: adaptive-rules/v2
reasonCode: TOPIC_MASTERY_BELOW_THRESHOLD
candidateSetFingerprint: ...
precedingSubmission: answer-submission-18
```

The reason code should explain the category of decision without exposing protected internal data to participants.

---

## Sections and Case Blocks

### Immutable section storage (#551)

`QuizRevision` format 1 remains the original flat aggregate. Format 2 explicitly carries
ordered `RevisionSection` values: stable identity, section schema version 1, authored position,
title, optional instructions and exact revision-item identities. Section titles and instructions
are limited to 100 and 1000 Unicode code points, respectively. Authored positions may have gaps;
they are preserved, not renumbered. Every item belongs to exactly one section, and concatenating
the sections in authored order reproduces the revision's authored item order. Empty structural
sections are representable; this does not establish executable eligibility or permit an empty attempt.

V110 adds nullable `section_count` to `quiz_revisions`, permits the explicit format 2, and adds
`quiz_revision_sections` / `quiz_revision_section_items`. The existing revision repository inserts
the entire aggregate in one transaction. Section and member ordinal slots are bounded by their
declared counts and unique within the parent. A complete aggregate has no free slots for later
insertion. Composite foreign keys reject cross-revision membership. Triggers reject section/member
updates/deletes and format-2 root updates/deletes, including downgrade to format 1. Supported ports
cannot attach sections to an existing flat revision. A later author edit uses a new revision ID;
it does not mutate an earlier publication or its retained bindings. This is internal persistence
for an already authorized publication caller, not a new publication HTTP command or permission grant.

`QuizRevisionStructureService` is the internal author-side adapter. Its owner ID must come from
the caller's authenticated publication/author boundary, never a request field. Missing and
wrong-owner revision reads both return absence. A known flat revision maps to one `IMPLICIT_FLAT`
section with exact item order and a stable ID derived only from the revision UUID. It invents no
title or instructions and persists no backfill. A missing historical revision reference returns
`LEGACY` with no fabricated revision, sections or mutable-authoring lookup. Neither adapter output
grants participant delivery access. Section structures contain no copied answers, question payloads,
contacts or case stimulus. Metrics expose only bounded version/outcome labels.
Repository read failures discard driver diagnostics before transaction interception; the service's
bounded outward error alone is insufficient to protect nested transactional logs.

Reads batch authorized roots before loading sections/membership. Multiple structured parents in
one repository batch use five physical SQL queries including questions/options; flat-only reads
retain three. Current shared reads preserve caller transaction/isolation semantics, including an
older `REPEATABLE_READ` snapshot. Missing slots/members, inconsistent counts, unknown versions and
invalid partitions fail closed rather than falling back to implicit-flat structure. Administrator
corruption is not repaired or reinterpreted. No document content is read or hashed for identity.

Existing publication/participant REST contracts stay unchanged. Current canonical policy/start
contracts accept revision format 1; flat materialization and participant projection also reject
structured content explicitly. Case blocks #552, section overrides #553, section-aware forms #554,
author/participant APIs #632 and runtime/timers #659/#660 retain their separate scopes and activation
gates. This storage slice does not activate any of them or change retention/erasure policy.

The migration does not reclassify existing attempts or rewrite flat revision content. Before
format-2 writes, unused code can be disabled. After such writes, retain this schema/evidence and
use an additive forward fix; an old reader must reject format 2, not treat it as a flat revision.

### Immutable case storage (#552)

Revision format 3 adds ordered `RevisionCaseBlock` values to the existing complete revision
aggregate. Formats 1 (flat) and 2 (sections without cases) retain their storage semantics.
Each case records its stable ID, case schema version 1, exact section ID, authored position,
opaque immutable stimulus-revision ID, explicitly supplied atomicity and nonempty ordered
revision-item IDs. Case positions are unique within a section; canonical case order follows
section order and then case position. Member order is retained exactly, including authored
order different from the enclosing section's item order. Members must belong to that exact
revision and section, and an item cannot belong to two cases. Ordinary items outside cases
remain representable. Atomicity is stored evidence, not new runtime selection eligibility.

The stimulus ID is a reference, not stimulus bytes, a mutable document URL or a promise that
the content has been resolved. This slice neither ingests stimulus material nor grants access
to it. An authorized future author/content boundary must supply the actual immutable source
and its applicable access/retention evidence before content delivery can be activated.
`QuizRevision` is the internal author-side value; `RevisionStructure.CaseBlock` omits the
stimulus reference and all question/answer payloads. Neither representation authorizes
participant reads. #554/#632/#615/#711 retain their materialization, API and runtime proof.

`QuizRevisionCaseService` is an internal interface for an already authorized publication
caller. It requires trusted owner context matching the aggregate, reads current evidence
and inserts the entire aggregate through `QuizRevisionRepository`. An identical committed
replay is read-only; the same identity with different content conflicts. Concurrent missing
publications may return a bounded conflict/storage failure to a losing caller; a later
same-input retry reads the winner rather than rewriting it. There is no automatic retry
policy. The service joins an enclosing transaction, so a failure in a consumer's subsequent
reference write also rolls publication back. It does not replace #700's authoring command,
advance a current pointer, activate a route or create an attempt.

V111 adds nullable `case_count` on revision roots and case/member tables. Composite foreign
keys enforce both case-section and actual section-item membership. Counts, unique ordinal
slots and immutable triggers seal complete aggregates against updates, deletion, downgrade
and late insertion. There is no backfill, cascade deletion or change to retention policy.
After format-3 writes, retain the schema/evidence and recover through an additive forward fix.
MySQL DDL is not a multi-statement transaction: a failed migration stops startup; inspect its
actual committed DDL and Flyway state before an explicit recovery. No automatic repair or
destructive downgrade is introduced.

Reads batch authorized roots and use seven physical SQL queries per case-bearing root batch
(at most 500 requested root IDs), independent of case/member count. Flat-only and section-only
batches retain three and five respectively. Current shared reads include all case/member rows
while retaining the caller's isolation and older nonlocking snapshot. Missing counts/slots,
invalid bindings and noncanonical persisted order fail closed. Read and format-3 write
diagnostics are sanitized inside the repository before transaction interception. The bounded
`quiz.revision.case.publish` outcome counter describes boundary execution, not an enclosing
caller's eventual commit. No full document read or digest is used for version comparisons.

### Immutable published case text (#969)

The internal structured publisher accepts a server-assembled format-3 quiz revision and one
text source for every case. It applies current quiz-publication and question-source authority.
Each case can use literal author text or ordered, nonoverlapping ranges from one normalized
document. Document selection also requires the authenticated actor's current ownership of
that document and the expected persisted source version. Paragraph metadata supplies offsets
when present. Plain text supports the same half-open UTF-16 ranges. Invalid offsets, including
a split surrogate pair, reject the publication. Ranges are joined with a blank line in the
author's selection order. The limits are 16 ranges and 32 KiB of UTF-8 per case and 256 KiB of
UTF-8 across the revision, including separators. The document port locks and checks scalar
ownership/version metadata before returning selected text. MySQL projects the requested UTF-16
segments, grouped by source and version, without transferring the complete document to Java.

The writer owns one READ_COMMITTED transaction. It stores the complete revision, an immutable
stimulus snapshot, the exact revision/case/stimulus binding and durable replay evidence. When
different quizzes concurrently insert the same stimulus or question revision, both can commit if
the stored text or complete question and options match. Different content conflicts and rolls
back the affected publication. A duplicate-key collision rolls the insert batch back to a
savepoint before comparing the shared rows. The case binding retains document provenance
privately and survives ordinary deletion of the source. A stable revision ID identifies a
publication. Exact replay by the original publisher requires current
quiz-publication authority and returns the stored acknowledgement without reading the document
again. Changed inputs conflict. The fingerprint covers bounded command inputs, including
ordered ranges and author-entered text. Source freshness uses only the persisted version.
A known storage failure rolls back the publication. Retry an unknown transaction outcome with
the identical command and revision ID.

V150 leaves existing case references, flat publication and participant contracts in place.
The reader consumes a scope resolved by an authorized caller and the exact permitted case and
stimulus IDs. It returns versioned text for all requested bindings or a bounded unavailable
result. Existing references without a published binding remain unavailable through this reader.
Batches project only the requested passages and omit source identifiers, range data and question
payloads. Metrics use bounded publication/read, source-kind and outcome categories.

Retain V150 after writing published evidence and repair through an additive change. Q69, Q70
and Q90 govern exceptional display restriction, erasure and separately protected evidence.
Any consumer exposing a passage must apply the relevant restriction and retention controls.
#632 owns public author and section representations, #615 owns participant eligibility and
delivery, and #711 owns conformance and activation. The publisher does not advance the flat
publication head or expose an HTTP route.

### Author section API and participant contract (#632)

`POST /api/v1/quizzes/{quizId}/publications/structured` assembles an immutable revision from
the exact flat publication of the same quiz. The author partitions its question revision IDs
into ordered sections. Empty case lists produce format 2. At least one case produces format 3
and each case supplies ordered membership and one text source. Section titles and instructions
must contain valid Unicode before the publication is fingerprinted. Section titles and direct
case passages must contain nonblank text. Publication checks the existing quiz permissions,
current source-question authority and document ownership. The revision keeps the original
published question versions and gets its own section, item, case and passage identities.
The flat publication head continues to serve flat clients.

The supplied new revision UUID identifies the command. A domain-separated request fingerprint
binds the base revision, order, section fields, case membership and bounded input. The existing
case publication receipt and immutable rows commit together in READ COMMITTED. An exact retry
checks current quiz authority and returns the same acknowledgment from the committed receipt.
The retry uses the stored fingerprint and skips mutable sources and document extraction.

`GET /api/v1/quizzes/{quizId}/publications/{revisionId}/structure` uses current author
publication read authority. It returns the exact retained sections and case text with
stable item and case identities. A flat revision is represented by the existing deterministic
implicit section. SQL reads only layout metadata and the requested case text in batches.
Unsupported formats, unavailable passages and inconsistent stored membership fail closed.
The `quiz.case.content` counter labels successful `author_read` observations with `revision_format`
(`1`, `2` or `3`). Observations without an acknowledged format use `unknown`.
Both operations are online, non-cacheable and documented in the `quizzes` OpenAPI group.
Participant reads use #615 and its gated `attempts` contract. #711 retains activation and
end-to-end section conformance.

### Section-scoped participant delivery (#615)

The existing participant GET uses current subject access, the captured section policy,
saved progress, and the effective deadline in one READ COMMITTED transaction. It returns
only the open eligible section after an explicit `navigation/next` with the saved section
and navigation versions. In one-at-a-time mode, it returns the committed current item.
For whole-section delivery, one trace event records delivery of the section. Use version
zero before a cursor exists or for FREE navigation. Closing a section or starting its
clock does not commit item delivery. First delivery commits the applicable position,
trace, and receipt together. A delayed command cannot deliver from a later section.
Before first delivery or a one-at-a-time cursor move, the same transaction checks the
exact required case bindings with a metadata-only query. It checks the target item's
case or all cases in a whole-section delivery. Missing text rejects the command before
the position, delivery evidence, or successful receipt can commit.
The command verifies the saved form option order and its fingerprint against the captured
ordering policy before delivery. It loads the immutable questions and bound contracts in
batches for the target item or active section, then checks that they render in their saved
option order. Corrupt order returns 500, and content that requires image rendering returns
422. In either case the position, delivery event, and receipt remain as they were before the
command, so a retry can deliver after the problem is resolved.

Case passages come from the exact published binding for visible items, in saved order.
A `readbackItemId` requests one delivered and accepted item from a permanently closed
section where revisit was explicitly allowed. It never moves the working position or
returns answers, private source details, or result fields. Both views use `Cache-Control:
no-store`. Missing required case text or conflicting saved evidence fails closed. The
readback selector is redacted from MVC request and handler diagnostics. The
public section start, integrated expiry and release checks, translated sections, and
capability activation retain their separate conformance gates.

Sections deserve explicit revision and form models.

```text
Section
├── title and instructions
├── ordered items or blocks
├── selection override
├── ordering override
├── timing override
├── navigation override
├── grading threshold
├── disclosure override
└── completion rule
```

Examples:

- untimed theory followed by timed practice;
- fixed first section and randomized second section;
- next section opens only after passing the previous section;
- first-section feedback is released before the next section;
- mandatory and optional sections;
- separate pause rules by section.

A case block contains shared stimulus material and multiple related questions.

Atomic case blocks must never be partially selected unless the authored block explicitly allows it.

Section policy precedence must be explicit:

```text
Global resolved policy
    overridden by permitted section policy
        constrained by immutable question/case rules
```

### Participant accessibility metadata (#662)

The v2 form and participant view publish optional `accessibility` metadata on each
visible item. Use the saved item ID for the question and the existing option or
statement IDs for its choices. Use `questionText` and the corresponding visible
option text as labels in the current captured language. An unavailable question
label is explicit. `optionsWithoutLabels` lists visible choices without text by
ID, including image-only choices. Non-breaking spaces alone do not make a label
available, and the original text is preserved. Clients localize instruction codes and can use
`allowedActions` as stable action codes. Display positions are never control IDs.

| Instruction | Response field code | Property inside `response` |
| --- | --- | --- |
| `SELECT_ONE_OPTION` | `SELECTED_OPTION_ID` | `selectedOptionId` |
| `SELECT_MULTIPLE_OPTIONS` | `SELECTED_OPTION_IDS` | `selectedOptionIds` |
| `SELECT_TRUE_OR_FALSE`, `ENTER_TEXT` | `ANSWER` | `answer` |
| `FILL_GAPS` | `ANSWERS` | `answers` |
| `ORDER_ITEMS` | `ORDERED_ITEM_IDS` | `orderedItemIds` |
| `MATCH_PAIRS` | `MATCHES` | `matches` |
| `SELECT_STATEMENTS` | `SELECTED_STATEMENT_IDS` | `selectedStatementIds` |

Section metadata uses the existing visible `sectionId` and distinguishes delivered
content from closed-item readback. Its authored label is unavailable to participants.
Waiting and withheld content have no section accessibility metadata. These projections
use already loaded participant content and preserve the current access and delivery rules.

When a single answer fails semantic validation after the server confirms the form item
is accessible and answerable, the existing 422 problem can include
`invalidField.formItemId` and `invalidField.field`. The field matches the control code
in the delivered item. Request-level errors, inaccessible items and unsupported
contracts carry no association. The problem never repeats the submitted value.
This applies to graded answers and both ungraded retention policies. A repeated
gap ID is a semantic rejection. If the current question cannot be confirmed, its
422 remains unbound. The rejected command marks any participating READ COMMITTED
transaction rollback-only, even if its caller catches the error. The graded response
timer and ungraded response counter
distinguish `invalid_input_with_field`, unbound `invalid_input`, and
`invalid_input_missing_field` when a confirmed association cannot be rendered.
A technical failure during the graded field lookup has its own
`invalid_input_field_lookup_failed` outcome. Denied or hidden questions use the
ordinary `invalid_input` outcome.
Metric tags contain no item identifiers or response content.
The existing public activation gates still apply.

### Section override resolution (#553)

The [approved v1 rules](./decision-register.md#section-policy-overrides-v1) limit the
section input to duration, incoming break and voluntary section completeness. For sectioned
content, `AttemptPolicyResolver.resolveSectionBase` composes the existing policy rules against
the loaded immutable revision. The result is usable for resolution only. The attempt snapshot
codec and participant commands reject explicit section content. `resolveSections` validates the
base policy's revision ID and format as well as the configuration's revision ID against the
loaded revision. Reusing section IDs across revisions does not transfer policy values. The
caller establishes current authority before resolution.
Formats 2 and 3 use their authored section order and existing case membership constraints.
The implicit flat format preserves the global values and has no explicit override targets.

Each effective section field identifies its source. A missing override inherits. Section
timers need explicit policy authority. A positive maximum limits an otherwise allowed break,
and an explicit disable leaves no break. The first section and an untimed incoming transition
have no timed break. A local completeness override applies to voluntary section submission,
including an explicit false. The attempt-wide requirement, timeout outcome and overall time
limits remain in the global output for downstream consumers. The resolver rejects unknown
versions and sections, duplicate overrides, invalid durations and forbidden combinations.
Section and break durations must fit a positive microsecond-precision interval within the
existing supported timestamp range. Runtime owners still validate the actual start and deadline.

Before hashing, the resolver rejects editing until attempt finalization when an effective
section timer can permanently close one section while another section remains. The check
uses the inherited or overridden duration of each section. If a section duration equals
or exceeds the overall attempt duration, the attempt deadline wins because the section
clock starts at or after the attempt starts. An absolute deadline alone supplies no such
guarantee before the actual start is known. Untimed section grouping and timeouts that
end the attempt keep the attempt finalization boundary.
The position of a section cannot establish that it will be the last unclosed section.

The v1 section hash covers the immutable revision identity, relevant global timing and
completion values and effective section values with their sources in authored order. The
encoder streams the canonical JSON directly into SHA-256. The same metadata has the same
canonical hash and does not depend on the command receipt encoder's JSON tree limits.
Fresh resolution derives the hash from those values. Restoring recorded evidence requires the
supported version and a recorded hash matching the canonical bytes of the restored values.
The hash includes no question, case stimulus, or document payload. The existing flat policy
serialization and hashes are preserved.
Resolution performs no I/O. `attempt.section.policy.resolutions` records contract version,
outcome and bounded reason. Both base preparation and final resolution report rejections.
Successful resolution is counted when the final result is produced. #696 owns immutable
configuration storage and voluntary section completion policy, #546 consumes the resolved
settings for validation, and #659/#660/#711 own runtime application and conformance.

### Section execution policy publication (#696)

The internal `SectionExecutionPolicyService` previews and publishes rules for an existing
immutable quiz revision. It verifies current quiz-author or moderation authority and requires the
revision to belong to that quiz and its current authoring scope. Publication reuses the real
section resolver and established quiz write-lock order. It stores the effective rules and the
author's command receipt together in READ_COMMITTED. The receipt is scoped to the exact revision
and actor. Retrying its command with the same settings returns the captured policy ID, while
altering those settings conflicts. Independent commands can reuse identical canonical evidence
for the same revision. There is no implicit current policy pointer.

The v2 storage envelope records the voluntary completion boundary. `GROUPING_ONLY` is compatible
with editing until final attempt submission and has no section submission requirement.
`SUBMIT_SECTION` applies the section completeness rules. Its author can explicitly select
`EDIT_UNTIL_SECTION_SUBMISSION` for structured content, with the existing draft and navigation
requirements for editable responses. The resolver requires the exact pair of answer editing
mode and `requireAllAnswers` in the server-established author grant. Publication and restore
reject this answer mode with `GROUPING_ONLY` and reject an attempt-finalization editing promise
with `SUBMIT_SECTION`.
Protected feedback retains the existing editable-response release timing. The new answer mode
is a stored policy value, with command execution owned by #659. It uses the same v2 representation
as other answer modes, so previously stored v2 policies and receipts keep their exact bytes and
identities. The authoritative timeout rules are independent of the voluntary boundary.
Preliminary v1 evidence has no explicit boundary. It is retained as written and rejected as
unsupported when read. No boundary is inferred for those records.

The versioned envelope covers the complete resolved policy metadata, including navigation,
disclosure, the voluntary completion boundary, global timing and ordered effective section
settings. It has its own canonical hash alongside the existing #553 resolution hash.
Reading a captured ID verifies the hash, versions, revision binding, and ordered section IDs
without loading questions, answers,
or case stimulus. A consumer with an already authorized visible section can project its duration,
incoming break and voluntary completeness requirement. Timing activation and question delivery
remain distinct. Permanently closed sections do not block voluntary attempt submission.

Existing flat revisions use the implicit flat preview path and acquire no section policy rows or
receipts. V146 adds delete guards to the V145 policy and receipt tables. After writes, recovery
preserves captured evidence and uses a forward fix. The publication metric reports a joined
write as successful or replayed only after commit. A failure before transaction work is
unavailable. Loss of a commit acknowledgement still requires an exact retry to resolve the
outcome. JDBC parameter trace redacts the stored policy and its private identifiers.
#554 consumes the exact policy ID for structured forms, #632 owns HTTP representations,
and #659/#660/#711 own actual completion, timing and integrated participant evidence.

### Structured selection validation (#546)

`StructuredQuestionSelection` validates a proposed set of immutable revision item occurrences
for an already authorized revision. The caller supplies the eligible candidates, selected IDs,
explicit inclusive count limits per section and excluded item IDs. Candidates, the selection
and the combined quota/exclusion rules each retain their source revision ID and schema version.
The #544 adapters take these bindings from the original input and result evidence. The validator
rejects mismatched bindings before checking membership or counts, even when IDs and positions
match across revisions. A section with no supplied quota has no count constraint. The validator
checks candidate identity and authored position, selected membership, duplicates, exclusions and
quota counts. It accepts an atomic case only
with all or none of its members selected. Non-atomic cases keep ordinary item selection semantics.

The validator requires a supported revision and the matching #553 resolution, including the
global revision binding and the exact authored section order. It checks effective values against
their declared sources using the same precedence rules as the resolver. Failure returns at most
one entry per violation category in a fixed order, with no bank membership or question content.
Validation runs in memory and preserves the proposed set. Existing flat `ALL` and random results
pass without section constraints. #554 consumes the validator before writing a structured form.

### Immutable structured forms (#554)

The internal `StructuredFormMaterializer` takes an authorized server selection for a
format-2 or format-3 revision and the exact section policy ID. It restores the published policy
with the same format and hash checks as #696 and lets the #546 validator check revision binding,
candidate membership, quotas, exclusions and atomic case membership. Before any form write,
`MANUAL_SET` must match the exact authored set. `ALL` requires the complete eligible pool
after exclusions. The random strategies validate the supplied size using the same effective
pool, fixed-count bounds and percentage ceiling as #545. Section quotas and atomic cases
constrain the composition of that size. The selector remains responsible for the random draw.

The fixed form follows the selected occurrences in authored section order. Case-member order
is captured separately because it can differ from section-member order. Empty portions of
the source tree do not add form nodes. The captured policy still identifies the complete
source revision.

The existing fixed-form and option-order writer serializes calls by form ID. In the same
READ_COMMITTED transaction, V147 adds the immutable policy reference, the selected sections and
cases, and membership rows. The structure root records the outcome for exact replay. A retry
revalidates the owner and selection and returns the same form for the same captured evidence.
A different policy or layout under that identity conflicts. Callers joining an outer
READ_COMMITTED transaction declare their full #598 scope first and retain ownership of commit and
rollback. The operation counts materialization or replay only after commit. Persistence
unavailability from the nested form writer retains the dedicated outcome counter.

The stored hierarchy contains references and order only. It omits source titles, instructions,
case stimulus, candidate-bank entries and protected answers. The internal content projection
reuses the existing response-contract redaction for selected items. #632 and #615 own public
representations and section-aware visibility. #659 and #660 own section lifecycle and timing.
V147 adds no backfill to flat forms and does not make structural materialization a start path.
After structured writes, preserve captured evidence and use an additive forward fix.

### Section submission and continuation (#659)

The section command service uses the authenticated attempt binding, the exact structured
form and its published section policy. It verifies that the explicit section snapshot
has the same base policy. The ordinary flat snapshot and command paths continue to
accept their existing formats. A governed section form starts with the first selected
section active at section version zero. V148 records each later transition against
that attempt and its captured form. The sequence survives receipt expiration and
requires no backfill.

Submission checks the captured completeness rule and explicit confirmation, finalizes
eligible ordinary responses, and permanently closes the section in one READ_COMMITTED
transaction. Pending proposals remain unanswered. The same lock and transaction protect
the saved section transition and the command receipt. Exact replay checks current access
and returns its original transition. A distinct stale command conflicts. Continuation
selects the next section from the saved order. Waiting and opening are separate from
question delivery.

Reading progress requires ATTEMPT_READ. Both command writes and their replays require
ATTEMPT_CREATE and the current bound participant and quiz authority. Progress shows
only the active section identity and currently permitted actions. Section commands do
not return question content or response payloads. They are disabled by default under
`quizmaker.attempts.section-commands-enabled`.

The section clock owner supplies a verified due fact and a stable event identity.
Section-only expiry uses the captured effective deadline and can close an undelivered
section. The saved closure determines the next clock handoff, including an explicitly
untimed continuation, a bounded incoming break or activation at closure. Last-section
expiry and the whole-attempt rule produce one durable terminal handoff identity.
Section clocks, terminal composition, content delivery, backtracking and public
activation retain the separate #660, #615, #616 and #711 delivery gates.

### Authoritative section timers (#660)

A structured starter calls `SectionProgressService.initializeTiming` after it binds the
attempt, form and snapshot, in the same writable READ_COMMITTED transaction. The first
timed section starts at the saved attempt start. V149 keeps one timer per timed section,
at most one open timer per attempt and a stable expiry event ID. Flat forms and sections
without a duration require no new records or backfill.

Closing a section writes the next timer in the same transaction as the transition. If a
break is prohibited, the next clock starts at the effective closure time, including when
a worker processes that closure late. A permitted break schedules the clock at its saved
end. An authorized continuation during the break can move the start earlier once. Time
passing the scheduled start is enough for the clock to run. This does not open or deliver a
question. Polling or recreating the runtime does not change the saved start or deadline.

The item-write gate uses server receipt time captured by its caller before any attempt
lock wait. Under the lock it checks current section membership and state, then rejects
writes received before the saved opening of that section. A timer may already be
running while the section is waiting for continuation. An opened section validates the
clock against the immediately preceding closure using the attempt and section version.
Missing or inconsistent closure evidence fails closed.

The existing expiry worker scans bounded indexed pages of overall and section deadlines.
With the attempt lifecycle lock held, it rechecks saved timing and applies the earliest
due event. The overall deadline wins a tie. A section-only event uses the real section
closure and response-finalization paths. A whole-attempt event or last unclosed section
expiry records one terminal request in the section journal. The expiry worker uses that
request to commit the canonical submission and one grading intent. The journal owns the
effective time and event identity. V194 indexes pending requests separately so the same
worker can recover requests already journaled by a delivery check or an older writer,
even after the corresponding clock work is gone. The new work and its acknowledgement
are reconciled under the attempt lock. A failed finalization does not discard pending work.
The existing polling configuration, independent worker transaction and flat expiry path
remain in effect. Candidate count per page, oldest due age at the start of a sweep and
committed section expiry lag use bounded metric labels. Retired section timers remain
with detailed attempt evidence and follow its retention boundary.

On the last applicable section, progress advertises `FINISH_QUIZ` when final submission
is enabled. Map progress's `activeSectionId` and `sectionVersion` to `sectionId` and
`expectedSectionVersion`. Map the participant view's `stateVersion` to `expectedStateVersion`
in `POST /api/v2/attempts/{attemptId}/submit`.
Confirm once with `completionConfirmed: true`. After a lost response, replay the same
body and `Idempotency-Key` to retrieve the original submission acknowledgement after
current authorization. An acknowledgement represents committed submission. Result
disclosure remains governed by the captured policy and the existing release facts.

The gated progress read can return the named optional `sectionTiming` object. It contains
the clock status, server time, scheduled or actual start, effective deadline,
and the break deadline while on a break. It reveals neither the next section ID nor
question content and does not process expiry. The internal delivery timing check shares
the worker's expiry path and must run before content is projected. Its decision covers
timing only. The delivery caller still enforces the saved section and item visibility.
When the gate applies a due event, the caller must finish the transaction to retain the
transition before returning a denial. Content delivery belongs to #615. Terminal
completion and public section start require the real composition in #711. Enabled
pauses require #602.

### Section-aware navigation (#616)

The gated v2 navigation commands resolve a graded flat or sectioned attempt through the
existing current participant and quiz authority. For a sectioned attempt they use the
captured form and navigation policy, the committed section journal and the saved time
window. The per-attempt lifecycle lock serializes a move against section close and
continuation. Navigation never changes the section journal or response state.

An explicit item target must already have delivery evidence. An active-section target
follows the captured FREE or SEQUENTIAL rules. A closed-section target requires both
an accepted response and explicitly enabled accepted-item revisit. A pending proposal
or unanswered question in a closed section cannot be revisited. Future, undelivered,
unauthorized and unknown explicit targets share the same 404 response. A successful
closed-section acknowledgement contains only the target metadata and `VIEW_ATTEMPT`.
The active cursor stays in place. Navigation does not return questions, answers or
protected feedback. Active FREE navigation keeps `NAVIGATE_TO_ITEM` even though it has
no cursor. The structured navigation trace uses the command ID as its event ID and
records whether the original view was active or read-only. Replay retrieves that
evidence by its unique key and retains the original action list after section closure.
An existing marker must match the command, attempt, authorized form, and target.
An existing trace identity without its event also fails as corrupt. Older receipts
without either the marker or its identity retain their original response shape.

The existing ONE_AT_A_TIME next command advances within the eligible active section
from its already delivered current item. It never initializes a subsequent section's
delivery. A cursor move, its trace and its receipt commit together. An exact retry
rechecks current READ authority and returns the original acknowledgement. Stale
versions and conflicting reuse keep the existing 409 contract. The persistence path
uses the current cursor, receipt and trace tables without a migration or backfill.
An effective deadline that ends the attempt prevents fresh navigation even before
the worker records expiry. Starting at the saved timer's deadline, navigation
can account for consecutive automatically timed sections using each selected
section's saved incoming break and duration. An untimed section stops that calculation
until participant continuation. An intermediate expiry can still permit readback
of an earlier closed section. The worker still owns expiry writes and terminal transitions.
The first section-item delivery and participant content are owned by #615, with
integrated start and public activation owned by #711.

---

## Delivery

Candidate delivery modes:

```text
ALL_AT_ONCE
SECTION_AT_ONCE
ONE_AT_A_TIME
PREFETCH_NEXT
PROGRESSIVE
```

The delivery policy defines:

- whether future questions may be fetched;
- whether future question IDs are visible;
- how many questions may be prefetched;
- whether the full participant-safe form is downloadable;
- when an item becomes “delivered”;
- whether repeated retrieval changes delivery state;
- what happens after reconnect.

The server should distinguish:

```text
selectedFormItemIds
deliveredFormItemIds
currentFormItemId
submittedFormItemIds
lockedFormItemIds
```

Selection does not automatically mean delivery.

Delivery may have security, timing, or exposure consequences.

### Persisted flat delivery (#524)

`AttemptDeliveryService.read` composes real #600 start evidence, #537 current participant access,
#522 fixed form/order, persisted question-contract bindings and #528 lifecycle state. The additive
`GET /api/v2/attempts/{attemptId}/form` adapter is absent unless
`quizmaker.attempts.flat-delivery-enabled=true`; public activation remains gated by #609. Existing
attempt routes, immediate practice feedback and legacy envelopes keep their behavior.

Only active, text-only, implicit-flat `ALL_AT_ONCE` / `PRECOMPUTED` forms are supported. The five
baseline families are `MCQ_SINGLE`, `MCQ_MULTI`, `TRUE_FALSE`, `FILL_GAP` and `ORDERING`. The response
contains stable form-item/option IDs and saved order, participant-safe content, `stateVersion`
and server-derived `allowedActions`. Reconnects and subsequent author publications return the
original saved form. This is an online-only read with `Cache-Control: no-store`; it neither creates
delivery state nor supplies an offline package. It exposes no keys, correctness, explanations,
private source references or raw author JSON. Client include flags do not expand disclosure.

The service holds current access and contract locks until its read transaction finishes. Access
requires the bound participant, `ATTEMPT_READ` and current ownership/full-editor authority under
the [authenticated self-attempt access decision](./decision-register.md#authenticated-self-attempt-access).
The locked lifecycle returned by #537 supplies current version/state in the RC owner. Policy
snapshots retain their existing current-read contract. Complete immutable form/order/revision
content uses ordinary RC reads, including attempts committed after an earlier RC statement.
Incompatible caller isolation is rejected before access/content work.
Question guards precede contract-binding locks, and shared read locks allow simultaneous readers.
The operation joins a compatible RC caller, or owns a standalone RC read. It does not silently
suspend an incompatible caller. Existing ordinary repository reads retain their snapshot semantics.
Missing accepted-response and completion facts remain unknown: #523 currently derives
only `VIEW_ATTEMPT`. Real answer/navigation/completion consumers (#543/#525/#529) must supply and
verify their facts before advertising their actions; this increment does not claim those integrations.

The named target DTOs use a discriminated content union in the `attempts-v2` OpenAPI group and API summary.
Failures return RFC 7807 without partial form content: `400` malformed ID, `401` unauthenticated,
uniform `404` absent/foreign/legacy/ineligible roots (including unknown root versions), `409`
inactive/busy, `422` unsupported saved delivery contract, `500` corrupt evidence and `503` storage
unavailability. Reads never regenerate, rebind, repair or fall back to mutable quiz content.
The `quizmaker.attempt.delivery` timer has fixed version/outcome tags only; `delivered` includes
successful resume. Telemetry failure cannot change the result.

`AttemptDeliveryMySqlIntegrationTest` publishes and binds real five-family content, starts through
#600 and reads through the service and HTTP adapter. It verifies both ordering policies, service
recreation, republishing, access loss, corrupt/versioned evidence, fresh lifecycle reads, storage
failure and a real permission-revocation race during projection. Regressions establish the caller's
snapshot before a real independently committed start, with publication both before and after the
read, under `READ_COMMITTED`. Separate tests reject unsupported caller isolation before SQL.
They compare the complete resumed view,
require a successful caller commit, prove simultaneous reads and preserve rollback of an outer
write after a caught delivery failure. It measures the complete read
for three independent participants/quizzes with one versus twenty questions: 60 SELECTs in either
case, with no authoritative writes. Lifecycle terminal-state fixtures demonstrate read behavior,
not the separately owned terminal command. MVC tests use the real security chain and verify typed
JSON, errors, examples, full/grouped OpenAPI, discovery and default-disabled activation.


### Canonical participant view (#526)

`GET /api/v2/attempts/{attemptId}` is owned by `ParticipantAttemptViewController` and
`ParticipantAttemptViewService`, registered only with
`quizmaker.attempts.participant-view-enabled=true`. The default remains disabled. Its
concrete response is `ParticipantAttemptView` (`representation: POLICY_DRIVEN`,
`schemaVersion: 1`); HTTP v2 does not change persisted policy/contract versions.

`GET /api/v1/attempts/{attemptId}` always uses the legacy `AttemptService` and returns
`AttemptDetailsDto`, including its existing answers and nullable `completedAt`. It gains
no target-only fields and never delegates to the target reader when flags change. The
v2 reader rejects legacy IDs, unknown/incomplete target roots and mixed identity; it never
calls legacy answer readers. Existing identity resolution, owner checks and current-root
probes and locks remain in place; v2 ownership follows the RC contract above.

The target view uses the same `AttemptReadFactsService` as #524. It holds current access,
lifecycle, policy, form/order, revision and contract evidence through projection, including
inside a compatible `READ_COMMITTED` caller transaction. `/form` keeps its
active-only, text-only behavior. The view adds immutable quiz/revision/form IDs, current
execution/answer-collection state, state/policy versions, original UTC start/submission times,
and the saved item/option order. The supported policy is untimed; `timing: UNTIMED` does not
invent a deadline. Actions come from #523 with unknown item/completion facts, currently only
`VIEW_ATTEMPT`. Reads neither create delivery/answer state nor grant more time.

For example, reconnecting after an author republishes a changed question still shows the
participant's original saved text and order. A committed submission changes `execution` and
`stateVersion`, but terminal status alone is not review-release proof: the default disclosure
reader returns `WITHHELD` and omits `items`. Keys, submitted responses, scores, explanations
and private provenance are structurally absent from the target DTO, regardless of query flags.

`ParticipantViewDisclosureReader` and `ParticipantViewMediaReader` are explicit boundaries
for the separately owned current release/display decisions. The media reader takes the exact
saved question/asset references in one batch. A released completed projection retains permitted
text and represents each top-level attachment as `AVAILABLE` with its original permitted URL,
`UNAVAILABLE` without a URL, or `RESTRICTED` without a URL. Family contracts explicitly opt in
to text projection with a separately represented attachment; embedded media is still unsupported.
Corrupt/missing form evidence fails before either reader can authorize partial content.
The default media adapter rejects unsupported media with `422`. With the separate #818
presentation flag, the HOTSPOT reader batches retained publication bindings for visible
question revisions. It checks each distinct exact object with a storage HEAD outside the
authorized read transaction, then revalidates authority and the current binding before using the
observation. The result of a joined read cannot treat a ready flag as verified availability.
Current author media and URLs are not consulted. A known binding without a reachable ready
object produces `UNAVAILABLE`. Missing or inconsistent binding evidence is a corrupt read.
Active-media failure from a typed reader rejects
the whole read with `503` without changing timing, accepted responses or results. The flag
remains off for public use until #831 display enforcement and #609 compatible activation.

Target responses use `Cache-Control: no-store`; the schema is online-only, with no pagination,
filters, sorting or idempotency key. The route belongs to `attempts-v2`; legacy stays in
`attempts`. Both groups are discoverable through `/api/v1/api-summary`.
Target RFC 7807 failures are `400` malformed ID, `401` unauthenticated, uniform `404`
absent/foreign/ineligible/unknown root version, `409` lock contention, `422` unsupported saved
contract, `500` corrupt evidence and `503` dependency failure. Exceptions contain no private
causes or partial view. A caught failed read still marks an enclosing transaction for rollback.
The `quizmaker.attempt.view` timer uses only fixed `version`/`outcome` tags and cannot affect
success or denial. No new migration, dependency, command, retention or cleanup behavior is added.

Automated evidence combines actual publication/binding/#600 start and HTTP reads, legacy writers
for all nine question families and all three modes, real permission-revocation contention,
concurrent readers, intervening RC commits, service recreation, corrupt/future-version evidence,
rollback after injected SQL failure, and full/grouped OpenAPI examples. Complete target reads
and serialization use 66 SELECTs for three independent participants/quizzes with either one or
twenty questions; legacy HTTP mapping uses six JPA statements for three parents with either one or
twenty accepted answers after #904. The v1 reader no longer performs target route-selection probes.

The `PARTICIPANT-VIEW-MEDIA` tests use real persisted publication/image bindings, form, lifecycle
and trace evidence plus typed disclosure/availability doubles. They prove DTO projection after
service recreation, current restriction changes, omitted restricted URLs, and unchanged evidence;
they do not prove media start, storage/restriction integration (#818/#831), real completed-review
release (#556), or real timed behavior (#668/#711). Those capabilities and public activation
(#609) retain their separate gates.

---

## Navigation

For the existing `ONE_BY_ONE` compatibility mapping, the default remains sequential answer acceptance without skipping. An explicitly authorized configuration permits skipping and returning to unanswered items. A skip creates no accepted answer and releases no pre-acceptance feedback; returning cannot edit an already finalized accepted answer. Preserve the form order, delivered items, response/confirmation states and durable navigation state across reconnects. The flexible configuration cannot infer the current item solely from accepted-answer count.

The [additional approved configurations](./decision-register.md#answer-finalization-and-review) support both read-only revisit and prohibition of revisit for finalized items, alongside provisional responses editable until final attempt submission. Navigation, revisit, finalization and disclosure are separate typed dimensions. Free navigation grants neither response editing nor protected feedback. A no-revisit rule limits subsequent server retrieval; it cannot erase question content or feedback already delivered to the client. A prohibition on revisiting finalized items does not by itself prohibit returning to an unanswered pending item. Post-completion review follows its own policy.

Candidate modes:

```text
FREE
SEQUENTIAL
SEQUENTIAL_WITH_BACKTRACK
SECTION_LOCKED
BRANCHING
```

Parameters may include:

- skip allowed;
- return to skipped item allowed;
- answer required before next;
- submitted answer editable;
- previous section locked;
- bookmark allowed;
- complete with unanswered items allowed;
- completion confirmation required;
- current item fixed until submission;
- direct item retrieval permitted.

The frontend must not determine navigation validity from its local array alone.

Every request is checked against authoritative server state.

---

## Server-Reported Allowed Actions

The participant representation should include actions computed from:

- resolved policy;
- attempt state;
- answer state;
- form state;
- timing state;
- participant subject;
- assignment and capability state.

Example:

```json
{
  "attemptState": "PAUSE_PENDING",
  "allowedActions": {
    "canViewCurrent": true,
    "canSaveDraft": true,
    "canSubmitCurrent": true,
    "canRequestNext": false,
    "canGoBack": false,
    "canSkip": false,
    "canPause": false,
    "canResume": false,
    "canComplete": false,
    "canReview": false
  }
}
```

This reduces client duplication of policy logic.

The server still validates every requested action. `allowedActions` is not an authorization token.

### Implemented initial command decisions (#523)

`AttemptCommands` is a pure, dark v1 contract consuming `ResolvedAttemptPolicy` (#515) and
`AttemptLifecycle` (#527). It has five initial participant commands: `START`, `VIEW_ATTEMPT`,
`NAVIGATE_TO_ITEM`, `SUBMIT_ANSWER` and `SUBMIT_ATTEMPT`. Its values have no Spring, HTTP,
database, clock, provider or legacy-mode dependency. No existing route calls this contract.

The following table assumes current verified access, supported versions, a fresh command at the
current optimistic state version, a delivered member item with no accepted answer, confirmed
completion and require-all OFF. View means a safe participant view, never an answer-key/review grant.

| Execution / answer collection | Start | View attempt | Navigate to item | Submit answer | Submit attempt |
|---|---|---|---|---|---|
| `CREATED / NOT_STARTED` | Allow | Not started | Not started | Not started | Not started |
| `IN_PROGRESS / NOT_STARTED` | Already started | Allow | Allow | Allow | Allow |
| `IN_PROGRESS / IN_PROGRESS` | Already started | Allow | Allow | Allow | Allow |
| `SUBMITTED / COMPLETE` | Terminal | Allow | Terminal | Terminal | Terminal |

`CREATED` remains a hypothetical pre-start value, not permission to persist an ambiguous-launch
placeholder. Start, response activity, terminal guards and replay-state checks delegate to #527;
the command layer does not introduce another transition table or perform its proposed writes.

- Each consumer supplies current identity/access checks, immutable policy and lifecycle facts,
  the authoritative optimistic counter, and exact target membership/delivery/response facts.
  `Access.VERIFIED` is a trusted server precondition, never a participant-provided flag. It covers
  all applicable permission, ownership, organization, visibility and subject boundaries. Missing
  or denied access is checked before protected facts and always returns public `DENIED` with no
  actions, even for stale, conflicting or previously committed commands.
- Navigation can revisit an accepted item; a fresh answer command cannot rewrite it. Non-members,
  undelivered/missing items and contradictory response facts do not grant item actions. Draft,
  editable and pending-confirmation item commands are outside this initial immediate-lock slice.
- Final submission requires every form item in saved order through trusted `CompletionFacts`.
  Captured require-all, immediate-lock finalization and completion scopes must match policy.
  `IMPLICIT_FLAT` requires `APPLICABLE` for every item, including already accepted responses and
  policies with require-all OFF. A `PERMANENTLY_CLOSED` scope returns `POLICY_FACTS_MISMATCH` and
  removes `SUBMIT_ATTEMPT` from allowed actions; #527's closed-section exception does not apply
  to a flat form. #527 applies confirmation
  and completeness: two unanswered items are permitted with require-all OFF and denied with ON.
  This contract accepts no answer payload and neither finalizes editable work nor releases results.
- Stateful commands require server-resolved metadata: expected optimistic version, an internal
  operation/receipt UUID and verified command identity. That UUID does not prescribe a transport
  idempotency-key format. #599 must prove operation, subject/context, target and canonical-input
  identity. `FRESH` with a different version returns `STALE`; conflicting reuse returns `CONFLICT`.
  `VERIFIED_IDENTICAL` can return no-effect `REPLAY` despite a later state version, without
  reevaluating new completion payload. The receipt still owns the original acknowledgement.
  Navigation replay requires a started state; lifecycle events use #527's exact replay table.
  `VIEW_ATTEMPT` is read-only and needs no mutation metadata or receipt.
- `allowedActions` is a deterministic, immutable list in command-vocabulary order, using the same
  fresh eligibility function as evaluation. It reflects the supplied item/completion context and
  currently satisfied guards; it is not a promise that a later command/version remains eligible.
  A caller must reevaluate every actual command. Client mode/status/allowed-action assertions are
  absent from the command input and cannot grant authority.
- Public `Acknowledgement` exposes only `ALLOWED`, `REPLAY`, `DENIED`, `STALE` or `CONFLICT`.
  `Decision` and its bounded reason/lifecycle reason are internal diagnostics and must not be
  serialized into participant responses. No existence, resource IDs, version, response or hidden
  content is included in the acknowledgement. HTTP status/ProblemDetail mapping belongs to the
  consuming endpoint; this foundation defines no new public HTTP contract.

Unknown names/schema versions fail closed with bounded, content-free errors. Typed policy and
lifecycle constructors retain their own strict version/tuple validation; no adapter may replace
invalid input with a current default. `Command` itself can represent an unsupported version/null
type so evaluation returns a denial. The broader command catalogue above/below does not enable
drafts (#541/#542), hints (#687), batch handling (#629), review/release (#555/#556), timing,
pause, sections, assignments or operator actions. Those capabilities need their own contracts
and real integrations; a vocabulary/parser fixture is not runtime evidence.

`AttemptCommandsTest` carries the explicit 20-row fresh table, 16-row verified replay table,
policy/completion/item guards and projection consistency across require-all, option order,
confirmation and response-state variations. Eight closed-scope regression cases explicitly assert
both command denial and absence of the completion action, with applicable-scope positive controls.
`CommandBoundaryTest` proves non-enumerating denial,
strict parsing, lack of client authority, immutable values and isolation from legacy wiring.
These are local contract tests, not receipt durability, authentication, HTTP or transaction proof.
#599 owns durable receipts; #528 owns state; #537/#600 own actual access/start composition;
#543/#529 own response/terminal writes; #526 owns participant mapping and #609 activation.
No persistence or relationship-loading path changes, so N+1 does not apply. No document content
is read/hashed, no new telemetry/retry/retention policy is added, and current API/training behavior
remains on its existing path.

---

## Answer Lifecycle

Candidate answer states:

```text
EMPTY
DRAFT
SUBMITTED
LOCKED
GRADED
REVIEWED
```

Not every question needs every state, but the architecture must preserve the distinction between mutable work and accepted submission. This candidate list is not an exhaustive enum: the approved editable-response and pending-confirmation capabilities require explicit response/confirmation intent as described below.

### Draft

A draft:

- may be overwritten where allowed;
- is not graded;
- does not trigger feedback;
- does not count as a submitted answer;
- may be returned only to the same authorized subject.

#### Implemented private draft storage (#541)

`AnswerDraftStore` is an internal persistence boundary, separate from draft commands and
immutable accepted answers. V99 introduced `attempt_answer_draft` without public commands,
autosave, cleanup or historical backfill. The opt-in #542 commands are described below. It reuses the delivered
canonical start's authenticated subject, lifecycle and trace/form binding, and the
materialized item's exact question/response-contract version. Current ownership of a
quiz does not grant access to another participant's draft.

The natural key is `(attempt_id, form_item_id)`; the attempt's immutable subject binding
supplies participant identity. Expected version zero means no prior record. Each successful
save or delete increments the version. Deletion removes the response value and retains a
versioned tombstone; recreation uses that tombstone's version. Thus a delayed delete or
save cannot overwrite work saved after deletion/recreation. An absent record and a deleted
value are distinct. Retention/physical cleanup remains #628/#699, not an age-based worker here.

The store validates bounded normalized JSON against the exact saved response contract
(existing v1 limit: 65,536 UTF-8 bytes), rejects writes to accepted items or non-active
attempts, and joins the caller's transaction. Concurrent mutations serialize with the
canonical acceptance/submission lifecycle lock and use a database version precondition.
Current reads retain their meaning inside an older REPEATABLE READ snapshot. Errors and
telemetry omit values and subject/resource identifiers; storage outcome counters and draft
age in seconds use bounded labels. A database/commit failure can leave an uncertain outcome:
reread the persisted version before deciding whether a mutation committed; do not infer absence.

Trusted callers remain responsible for authenticated identity, permissions, current content
access and the enabled policy/section rules. #542 owns public save/delete commands; #834 owns
ordinary editable-response versus pending-confirmation intent and atomic finalization. Tests
calling this internal store under an allowed-state fixture do not activate those capabilities
or prove their integration. In particular, a stored value neither advances lifecycle nor
creates acceptance, grading, terminal receipts or results. The default immediate-acceptance
practice path continues to use its existing writer and feedback rules.

#### Canonical online draft commands (#542)

`DraftCommandService` owns save/delete for authenticated, untimed, flat `ALL_AT_ONCE`
attempts. The internal `AttemptStartService.Command` has an explicit `draftsEnabled` choice;
its old constructor still means false. After current owner/full-content-editor authorization,
start captures the choice through an AUTHOR-only typed resolver override. Participant overrides
cannot enable it. Existing preset values, disabled-start fingerprints, historical snapshots and
active attempts remain unchanged. Automatic client autosave scheduling remains disabled.

The additive HTTP contract is `PUT`/`DELETE /api/v2/attempts/{attemptId}/drafts/{formItemId}`,
registered only with `quizmaker.attempts.draft-commands-enabled=true` (default false).
The registration flag never grants draft permission to an existing policy. Both commands
require `Idempotency-Key`, expected attempt version and expected draft version. PUT carries
the versions and a named five-family response union in JSON; DELETE uses required
`expectedStateVersion`/`expectedDraftVersion` query parameters and no request body.
Stable option UUIDs are normalized through the same saved response contracts as acceptance.

Every request, including replay, checks the current participant, `ATTEMPT_CREATE`, resource
authority and immutable target binding. Fresh commands additionally check saved draft policy,
active lifecycle, delivered form membership, accepted-answer lock and both versions. The attempt
version/lifecycle do not advance. Saving a draft never accepts, grades or releases its value.
The default immediate-lock acceptance and feedback behavior is unchanged.

Draft mutation, content-free `DRAFT_SAVED`/`DRAFT_DELETED` trace and command receipt/result
commit together. V100 expands existing command/event allow-lists and adds the immutable
`attempt_draft_command_result` receipt extension containing only references, draft version and
PRESENT/DELETED status. It follows receipt deletion via its foreign key; no new retention job
or answer-history deletion is introduced. Replay returns the original acknowledgement metadata,
not a newer draft's version or value. Unknown commit outcomes require the exact same key/request;
no automatic retries, alternative writer or inferred absence is allowed.

Each successful new save/delete increments the draft version. Deleting a never-saved item
with expected version zero creates DELETED version one, blocking delayed first saves at zero.
A repeated identical command replays; a new command key must carry the current version even
when the current value is a tombstone. For example, deletion at zero wins over a delayed first
save, while an intentional later save using version one can create version two.

The acknowledgement contains attempt/item references, original attempt/draft versions, status
and replay flag, without response content. Expected failures use RFC 7807: 400 malformed input,
401 unauthenticated, non-enumerating 404, 409 conflict/stale/inactive, 422 invalid/unsupported,
500 inconsistent evidence, and 503 unavailable/retryable/unknown outcome. Responses are no-store.
Both target operations belong only to the `attempts-v2` OpenAPI group and API summary discovery.
Bounded command outcome metrics and sanitized exceptions omit values and idempotency keys.

The real MySQL/HTTP command tests use authorized publication and opt-in start, not fabricated
policy rows or a fake finalizer. They cover stable replay after later changes/completion,
save/delete and identical-command races, reached rollback checkpoints, lost commit acknowledgement,
fresh service instances, current-access denials, five response families and bounded SQL.
MVC/OpenAPI tests separately cover the security chain, strict payload parsing and full/grouped
schemas/examples. #834 retains editable-response/proposal conversion and edit-versus-close
conformance; #628 cleanup, #581 offline replay, #526 presentation and production activation
remain their own capabilities.

Apply V100 before enabling this capability. Older binaries cannot interpret its new command/event
vocabulary; after target writes, preserve the additive schema/evidence and use a forward fix.

The multi-parent SQL fixture measures three attempts with one versus twenty questions per
form: save executes 120/120 SELECTs and delete 123/123, including authorization and receipt
reads. No new JPA relationship traversal is introduced by receipt metadata persistence.

### Provisional responses and pending confirmation

The [21 October owner decision](./decision-register.md#answer-finalization-and-review) approves a configuration where an ordinary participant response remains editable until final attempt submission. A separate [approved configuration](./decision-register.md#section-answer-finalization) permits editing until section submission. Such work is provisional until the applicable finalization boundary; a saved payload is not proof of immutable acceptance. The existing immediate-lock default continues to finalize each individually confirmed answer.

An explicit pending-confirmation mark has stronger semantics than a bookmark. It may retain a proposed answer, but the item is still unanswered until explicitly confirmed. Before final completion, the confirmation flow presents pending items with their saved proposals. Opening that flow, navigating, autosaving or submitting the attempt does not itself confirm them. If completion proceeds while a mark remains, the item stays unanswered and no accepted incorrect answer is fabricated. An enabled [require-all completion policy](./decision-register.md#voluntary-completion-requirement) prevents voluntary submission while such items remain in applicable non-closed sections; the requirement is disabled by default and never blocks authoritative expiry.

Persist the proposal and confirmation state for durable resume and apply the same server-side rules to single, batch and finalization operations. Never turn a finalized accepted answer back into an unanswered item by applying a mark. Exact state representation and finalization command composition require engineering preparation; ordinary ready-to-finalize work must remain distinguishable from an autosaved draft or a pending-confirmation proposal.

### Section finalization boundary

With [editing until section submission](./decision-register.md#section-answer-finalization), provisional responses remain editable while their section is active and its saved timing/navigation rules permit it. Present the section's pending-confirmation proposals before voluntary submission. Successful `SubmitSection` finalizes eligible ordinary responses and atomically locks the section under R17; afterwards neither an existing answer nor a previously empty/pending item may be changed or confirmed. The [saved require-all setting](./decision-register.md#voluntary-completion-requirement), disabled by default, determines whether voluntary submission with unanswered items is allowed.

Permitted later views are read-only and release-filtered. Reload, a later section or final attempt submission cannot reopen the section, and the final attempt overview must not offer edits or confirmation of its abandoned pending proposals. Editing until final attempt submission is compatible with sections used only for grouping, without intermediate irreversible submission. The policy validator must reject a combination promising that editing window while requiring an earlier section lock. Finalization does not automatically release feedback. The [saved section-timeout policy](./decision-register.md#section-timeout-scope) determines whether expiry closes only the section or the entire attempt.

### Voluntary completion requirement

The [approved require-all setting](./decision-register.md#voluntary-completion-requirement) is resolved in the saved policy and disabled by default. When disabled, voluntary section/attempt submission may proceed after explicit warning/confirmation of unanswered items. When enabled, every question in the applicable completion scope needs an answer, with the [approved exception for already permanently closed sections](./decision-register.md#closed-section-completeness). In other applicable sections, an empty item or a pending-confirmation proposal is insufficient. An eligible ordinary provisional response can satisfy the check through finalization in the successful completion operation; prior individual irreversible acceptance is not required in an editable configuration.

Rejecting incomplete voluntary submission must leave answers, section state and attempt lifecycle unchanged, without partial acceptance or a terminal result. Existing time continues to run. Authoritative expiry bypasses this voluntary-completion requirement: ordinary saved responses finalize under the approved expiry rule, while marked proposals remain unanswered. It never extends the deadline or grants disclosure beyond the saved policy.

The [22 October owner refinement](./decision-register.md#closed-section-completeness) excludes permanently closed sections from blocking final attempt submission. Their omissions remain unanswered with the original form membership and grading rules; no answers are invented and no closed section is reopened. Closure must be authoritative server lifecycle state, not a client flag, temporary access restriction or a not-yet-started section. The requirement continues to apply in other applicable sections. For example, eight answers plus two omissions in a closed first section and ten answers in the second permit final submission with eighteen answered and two unanswered items; an unanswered item in a still-open second section continues to block voluntary submission when require-all is enabled.

### Submitted answer

A submitted answer:

- has passed response-contract validation;
- has an accepted server timestamp;
- is aligned to one immutable form item;
- may trigger grading;
- may trigger disclosure;
- is immutable once finalized; subsequent navigation cannot reopen it.

### Answer change policy

The default practice contract locks an accepted answer immediately and allows no within-attempt retry ([#687 D12](https://github.com/Gegcuk/QuizMaker/issues/687)). Additional approved configurations allow provisional responses to change until [section submission](./decision-register.md#section-answer-finalization) or [final attempt submission](./decision-register.md#answer-finalization-and-review). They change when the response becomes final, not the immutability of finalized evidence or published quiz/question revisions. They do not authorize answer retries after protected feedback.

The following names describe policy dimensions, not a declaration that every combination is implemented or approved. Editing until section submission and until final attempt submission are approved additional capabilities, alongside [ordinary-response finalization at expiry](./decision-register.md#editable-response-expiry), [require-all completion with closed-section handling](./decision-register.md#voluntary-completion-requirement), [section-timeout scope](./decision-register.md#section-timeout-scope), [automatic completion at last-unclosed-section expiry](./decision-register.md#last-unclosed-section-expiry) and [clock activation with separate delivery, including immediate start when breaks are prohibited](./decision-register.md#section-start-and-break). Remaining command composition and compatibility work stays in [open questions](./open-questions.md#oq-answer-finalization). Existing defaults and section locks retain their contracts.

```text
UNTIL_SUBMISSION
UNTIL_NEXT_QUESTION
UNTIL_SECTION_SUBMISSION
UNTIL_ATTEMPT_SUBMISSION
NEVER_AFTER_SUBMISSION
```

### Retry policy

Candidate rules:

```text
NONE
FIXED_COUNT
UNTIL_CORRECT
UNTIL_SECTION_END
```

Retry attempts must remain distinguishable from attempt-level retakes.

### Locking after feedback

Under the approved scored-answer contract, the answer must be finalized and locked before protected feedback is disclosed. A response that remains editable receives no correctness, correct answer or protected explanation; delayed finalization therefore delays those categories. A revisit permission does not override disclosure.

Otherwise a participant could:

1. submit an answer;
2. observe correctness or the correct answer;
3. change the answer;
4. receive a score based on disclosed information.

An explicitly unscored learning activity would require a separately approved feedback/retry contract for different behaviour; the new editable-response capability does not approve that exception.

---

## Answer Submission, Idempotency, and Concurrency

All mutating commands require defined idempotency behaviour.

Canonical rule:

- same idempotency key and same semantic payload returns the previous result;
- same key and different semantic payload returns conflict;
- a retry never grants more disclosure than the original successful operation.

Submission must support:

- single answer submission;
- batch submission where approved;
- atomic answer submission plus transition request;
- optimistic version checking;
- duplicate request handling;
- two-device conflict handling;
- deterministic partial-batch semantics.

A batch must not apply looser policy than individual commands.

### Dark single-response acceptance (#543)

`ResponseAcceptanceService` composes the real saved form/contract readers, #523 guards, #528
lifecycle, #538 trace and #599 receipt transaction. The additive
`POST /api/v2/attempts/{attemptId}/responses` adapter is absent unless
`quizmaker.attempts.response-acceptance-enabled=true`; normal configuration leaves it disabled.
It accepts `formItemId`, `expectedStateVersion`, a named five-family `response` union and the
existing exact `Idempotency-Key` identity. Authentication, `ATTEMPT_CREATE`, bound participant
identity and current owner/full-question-editor authority are required, including on replay.
The route belongs to the Attempts OpenAPI group and API summary. It does not require the
separate `ATTEMPT_READ` permission to answer.

The supported slice is the existing authenticated, untimed, flat, text-only `ALL_AT_ONCE`
practice policy with `LOCK_ON_ACCEPTANCE`. Stable option UUIDs resolve against the frozen
question revision; display position and mutable authoring content cannot select an answer.
`MCQ_SINGLE`, `MCQ_MULTI`, `TRUE_FALSE`, `FILL_GAP` and `ORDERING` use their actual v1 validators.
Multi-choice selections normalize as a set; ordering preserves sequence; gap entries sort by
gap ID without rewriting answer text. Empty arrays retain the frozen family semantics.
The new HTTP parser rejects duplicate properties, unknown fields, scalar coercion and malformed
UUIDs without changing legacy JSON parsing. Arrays are bounded to 100 entries, gap answer text
to 10,000 Unicode code points, and normalized response JSON to 65,536 UTF-8 bytes.

V95 stores immutable learner evidence in `attempt_accepted_response`, including attempt/form/item,
question revision, response contract/version, normalized payload, command identity and acceptance
time. Natural uniqueness on attempt/item survives receipt expiry. Composite foreign keys bind
the form item to its actual question and attempt stream. There is no receipt foreign key,
legacy backfill or cascade. Existing erasure/retention ownership remains with #664; successful
target writes require forward-fix recovery rather than destructive downgrade.

The command serializes on the attempt lifecycle before shared content/access reads. Accepted
row, lifecycle version, `ANSWER_SUBMITTED` trace and receipt acknowledgement commit together.
Identical retries return the original accepted-response reference and version; stale versions,
changed same-key input and a new key for an already accepted item cannot overwrite evidence.
The acknowledgement retains `attemptId`, `acceptedResponseId`, `stateVersion` and `replayed`.
Enabled personal practice can also supply per-item `feedback` under #605.
Both success and errors use `Cache-Control: no-store`; errors are bounded RFC 7807 bodies:
400 malformed input/key, 401 unauthenticated, 404 inaccessible attempt/item, 409 conflict/stale/
inactive/busy/expired, 422 invalid response/unsupported contract, 500 corrupt saved evidence,
503 unavailable/retryable/unknown transaction outcome. An uncertain outcome is reconciled with
the exact same command in a fresh transaction; there are no automatic retries. Metrics contain
only bounded version/outcome labels, never answer text, identifiers or keys.

For example, losing the network acknowledgement after confirming a shuffled choice and retrying
with the same key returns the same acceptance; it neither creates a second answer nor interprets
the choice as its new display position. This foundation performs no grading, feedback release,
whole-attempt completion, editable conversion or batch submission. Those compositions remain
with #603, #555/#556, #529, #834 and #629; #609 owns initial-flow activation. Legacy `/answers`
and immediate practice feedback stay unchanged. Before browser activation, the deployment CORS
allowlist must permit `Idempotency-Key`; this issue does not alter the existing security config.

### Online hints and immediate practice feedback (#605)

The `attempts-v2` group adds `requestPracticeHint` when
`quizmaker.attempts.practice-feedback-enabled=true` (default false). The single-answer, batch
and participant-view adapters retain their own gates. Public start and client activation
remain with #609. The internal #600 start binds the participant, revision, form and policy.
This interaction requires active, untimed, flat personal practice with ALL selection and
immutable acceptance. An assignment binding excludes the attempt even for a quiz author
and even if the assignment uses the same preset. Drafts, offline packages and client
preferences grant no disclosure. Formal release remains separate.

Commands require the authenticated participant, current ownership or full editing authority
on this quiz and `ATTEMPT_CREATE`. Reading the participant view requires the same scope and
`ATTEMPT_READ`. A read-only participant cannot request hints or submit answers. Every retry
rechecks authority before consulting the receipt. Responses use `Cache-Control: no-store`.

For example, Anna opens a question about the capital of France. Before answering she sends
`POST /api/v2/attempts/{attemptId}/hints` with a fresh `Idempotency-Key` and the saved item ID.

```json
{"formItemId":"00000000-0000-0000-0000-000000000002","expectedStateVersion":1}
```

The response includes `attemptId`, `formItemId`, `stateVersion: 1`, `replayed: false` and
`hint: "The city is on the Seine."`. Only the bound authored hint is available. It costs
zero points and leaves the answer version unchanged. A new command on a locked item conflicts.
Missing, disabled and inaccessible hints return a generic 404 without usage evidence.

Anna submits London with another key via `POST /api/v2/attempts/{attemptId}/responses`.
The acknowledgement includes the saved option ID for Paris. A correct answer earns 1/1
even after the hint. The same feedback object appears on each accepted item of
`POST /api/v2/attempts/{attemptId}/responses/batch` in saved form order. One invalid
item rolls back the entire batch.

```json
{
  "attemptId":"00000000-0000-0000-0000-000000000001",
  "acceptedResponseId":"00000000-0000-0000-0000-000000000003",
  "stateVersion":2,
  "replayed":false,
  "feedback":{
    "correctness":false,"score":0,"possible":1,
    "correctAnswer":{"kind":"OPTIONS","optionIds":["00000000-0000-0000-0000-000000000004"]},
    "explanation":"Paris is the capital of France."
  }
}
```

The #701 families use `OPTIONS` with stable option UUIDs for both choice types, `BOOLEAN`
with `answer`, `GAPS` with `answers` keyed by numeric `gapId`, or `ORDERED_ITEMS` with
ordered `itemIds`. Missing explanations and withheld categories are omitted independently.
An omitted MCQ `correct` flag has the same meaning as `false` in scoring and feedback.
The ordering solution uses `correctOrder` when supplied and authored item order otherwise.
Every saved option must occur exactly once. A corrupt solution fails acceptance with
`RESPONSE_CORRUPT` (500) and rolls back the entire command. Replay and reconnect also
withhold a corrupt solution and leave historical grades intact.
Hint and explanation text follow the captured language selection. There is no running total.

After a timeout, resend the **same key, body and original expected version** online. Exact
replay preserves the acknowledgement version and IDs with `replayed: true`. Active, permitted
items can recover their hint or feedback. Changed input conflicts (409). Reload
`GET /api/v2/attempts/{attemptId}` for the current version before the next command.
Visible items expose `practice.locked`, `canAnswer`, `canRequestHint`, `hintUsed` and optional
`feedback` inside `practice`. An open item requires current write access and a permitted
navigation position. For such an item, either single submission or an enabled batch route
with `ALL_AT_ONCE` makes `canAnswer` true. Reconnect restores Anna's locked 0/1 and hint use without
resubmission or rescoring. Accepted-revisit rules and the current position still apply.
Unanswered items expose no solutions. Terminal views follow #555/#556.

The commands share the existing READ_COMMITTED lifecycle lock. V190 extends the receipt
and trace vocabularies and indexes hint lookup by attempt, event type and item. A delivered
`HINT_REQUESTED` event uses the receipt ID and the stream's policy/form binding. The accepted
response owns item identity and uniqueness. Its optional `attempt_practice_feedback` row
stores the policy reference, frozen scoring contract and binary points. Receipts retain
IDs only. These changes commit with the command and trace. Receipt expiry does not erase
the underlying evidence. No historical scores or hint uses are inferred. Roll out V190
and compatible readers before enabling writers. To suspend disclosure, disable the gate
and retain committed rows for a forward fix. Existing retention and erasure ownership applies.

### Dark atomic terminal submission (#529)

`AttemptSubmissionService` owns the participant command for the existing authenticated,
untimed, flat `ALL_AT_ONCE` immediate-acceptance slice. Its additive
`POST /api/v2/attempts/{attemptId}/submit` adapter is absent unless
`quizmaker.attempts.submission-enabled=true`. Public routing activation, including any
adaptation of the existing `/complete` route, remains #609. Existing legacy request/response
envelopes and immediate practice feedback are preserved; web/iOS clients need no change while
the adapter is disabled. Browser activation also requires the existing CORS deployment gate
for `Idempotency-Key`.

The named `AttemptSubmitRequest` accepts only `expectedStateVersion` and
`completionConfirmed`; final submit carries no answers, participant identity or policy overrides.
The strict adapter rejects unknown/duplicate fields, trailing JSON and scalar coercion without
changing legacy parsing. Authentication, `ATTEMPT_CREATE`, the bound participant and current
owner/full-question-editor authority are rechecked before both fresh execution and receipt replay.
The separate read permission is not required to submit. Form membership, immutable contracts,
saved require-all and confirmation are server-owned facts. Completeness reads one indexed set of
accepted-response metadata, without loading response payloads or querying once per item.

The command takes the same lifecycle root lock as #543 before shared content/access reads.
`AttemptTerminalSubmission` joins that receipt transaction, checks completeness and the expected
version, invokes the response-finalization boundary, closes collection, writes `ANSWER_LOCKED`
and `ATTEMPT_SUBMITTED` trace events, and records the submission plus one finalization intent.
Terminal state prevents a later answer from joining the accepted set. All writes commit together;
another connection cannot see the finalization intent before that commit. V96 adds retained
`attempt_submission` and `attempt_finalization_intent` evidence with natural uniqueness, immutable
form/policy/revision references, counts and a server timestamp. It introduces no legacy backfill,
cascade or cleanup. Receipt expiry does not erase these records. Keep the additive tables during
application rollback; forward-fix retained target attempts. #664/#699 retain lifecycle/erasure
ownership, and #603 owns actual intent consumption, automatic scoring and its recovery protocol.

`AttemptSubmitAcknowledgement` contains the original `attemptId`, `submissionId`, `stateVersion`
and `replayed`, plus the optional contract fields `execution`, `answerCollection` and
`allowedActions`. A successful assessed submission returns `SUBMITTED`, `COMPLETE` and
`["VIEW_ATTEMPT"]`. The action describes the original terminal state. A GET still requires current
`ATTEMPT_READ` and resource access. Result and review disclosure follow their own checks.
An identical retry first rechecks current authorization. The already locked lifecycle row must be
`SUBMITTED` with answer collection `COMPLETE` at the receipt's exact version. In the same transaction,
the server verifies the receipt's command, attempt, submission ID and version against the retained
voluntary submission. A mismatch returns `500 SUBMISSION_CORRUPT`. A matching retry returns the original
acknowledgement and version with `replayed: true`. Changed same-key input, a stale
version or another fresh submission conflicts. Unknown outcomes retain their identity and are
reconciled by an exact retry; no automatic retry policy is added. RFC 7807 `AttemptSubmitProblem`
documents 400 malformed input/key, 401 authentication, 404 inaccessible attempt, 409 conflict/
stale/inactive/busy/expired receipt, 422 missing required answers/confirmation/unsupported
capability, 500 corrupt evidence and 503 unavailable/retryable/unknown outcome. Only an authorized
incomplete response includes the safe `missingFormItemIds`; other failures have an empty list.
Success and errors use `Cache-Control: no-store`. Metrics use only version/outcome labels.

For example, eight accepted answers in a ten-item form finish with two unanswered items when
require-all is OFF and completion is confirmed. ON denies without state/receipt/trace/intent
writes; after the remaining two answers are accepted, a fresh version can complete. Standard
minimal start retains its OFF preset. The ON submission fixture captures a separate policy via
real foundation services; it does not claim a new public ON starter.

MySQL tests use actual publication, contracts, start, acceptance, receipts and terminal writes.
They cover RC participation and refusal of unsupported caller isolation, controlled answer-versus-submit orderings, concurrent submits,
recreated-service replay, commit acknowledgement loss, reached-write rollback, metadata corruption,
current access, history/receipt cleanup and multi-parent query counts. Closed-scope fixtures prove
the terminal contract with captured scope facts, not a working section/timer writer. The named
`SubmissionResponseFinalizer` double proves orchestration and rollback only: its eight eligible
values and pending/empty items are not proof of eight persisted conversions. Real editable
conversion remains #834; real timing/expiry is #601/#702, section composition #711, grading #603,
release #555/#556 and public conformance/activation #609. No unsupported capability is activated.

### Dark automatic result facts (#603)

`AutomaticResultService` consumes committed #529 submission intents through the internal
`SubmittedAttemptSource` boundary. It is a trusted system service, not participant read or
disclosure authority. The source derives scope from retained submission/subject/form/policy
references, verifies the terminal lifecycle and accepted set, and loads immutable revisions
and exact contract versions. It never reads mutable authoring questions or requires an active
participant session to finish already submitted work. Existing participant access checks and
all legacy routes remain unchanged.

`binary-result/v1` uses the five #701 binary family contracts. Each form item contributes one
possible point. Accepted correct responses earn one; accepted incorrect responses and allowed
unanswered items earn zero. An unanswered item retains a null response reference; no accepted
incorrect answer is fabricated. V97 stores integer earned/possible totals, per-item revision,
response/scoring versions and response references, the captured threshold, policy hash and
immutable form/policy/revision/submission references. [D02's owner-approved HALF_UP refinement](decision-register.md#automatic-result-normalization)
governs normalized basis points. Exact cross multiplication determines pass/fail independently
of rounding, and no floating-point value is authoritative.

One transaction locks the retained intent, validates source evidence and creates the immutable
result, item grades, `AUTOMATIC_GRADE_PRODUCED` trace and one `attempt_result_created` outbox fact.
The outbox ID is the result/trace ID. Unique submission and attempt keys protect the initial
automatic result; repeated processing returns the original result without rescoring or changing
its timestamp. Receipt expiration, author edits and service restart do not change it. Unknown
or missing contracts, inconsistent counts/scope, malformed evidence and unsupported stored
grading modes fail closed, leaving no partial result. No manual, mixed or ungraded writer is
introduced; future corrections create separately owned superseding evidence.
Stored responses round-trip through #543's frozen source-key adapter and canonical membership
validation before scoring. Unknown option/gap references cannot become synthetic incorrect
grades. Real accepted empty arrays retain their existing incorrect-answer semantics and their
accepted-response identity; they are not reclassified as unanswered.

Recovery uses bounded `pending(limit)` discovery and re-drives `finalizeSubmission` with the
same retained submission ID in a fresh transaction. A committed result consumes the intent by
natural identity; the intent itself is retained. After an unavailable/unknown commit outcome,
re-drive that identity rather than create another result. `BUSY` and `RETRYABLE` distinguish
lock timeout and deadlock. No automatic retry count, polling schedule or external dispatch is
selected here. Integrating runtime triggers and controlled public activation remains #609;
disclosure/release remains #555/#556. New metrics use only bounded version/operation/outcome
labels (`quizmaker.result.automatic`); failures contain no answer content or driver diagnostics.
For the grading path, runtime callback failures are sanitized at every participating
`TransactionTemplate`: the result command, lifecycle access, policy-snapshot read, question-contract
declaration/resolution and trace append. Cleanup happens before each template can log rollback
diagnostics. Known failure reasons and database-conflict classifications survive; original causes,
suppressed exceptions and raw driver messages do not cross these callback boundaries. Joined
transactions remain rollback-only after failure, and contract-scope violations retain their
transaction-wide poison flag even across savepoints. Same-submission recovery retains its identity.

For example, seven correct, one incorrect and two unanswered items produce `7/10`, `7000`, pass
at the default threshold, with eight accepted-response references. Restarting the consumer or
editing the author's current answer key preserves exactly that saved fact. This foundation
does not make the total participant-visible, issue a certificate or emit a delivered notice.
Keep additive tables on application rollback; forward-fix retained evidence. #664/#699 retain
erasure/retention ownership; this migration adds no cascade, age cleanup or legacy backfill.

### Implemented canonical command receipts (#599)

`CommandReceiptService` is an internal, dark authenticated-command boundary. Its Spring
implementation joins or creates a transaction and the V91 JDBC repository stores bounded
receipts in `attempt_command_receipt`. Existing controllers, legacy attempts, permissions and
response envelopes remain unchanged. #600 owns real start composition; #543/#529 own accepted
responses and terminal commands; #609/#617 own public adapters. These foundations do not prove
those consumers, guest/system commands, offline replay or public activation.

**Identity and consumer contract:** resolve the authenticated user and trusted context on the
server. The future `Idempotency-Key` transport carries an exact, case-sensitive opaque value of
1–200 printable ASCII characters without whitespace. Only its SHA-256 digest is persisted.
The key namespace is the authenticated user: changing operation, context, target, expected
state version or canonical input under that user's same key conflicts. Different users have
independent namespaces and cannot discover one another's receipts. Supported operations are
`START`, `NAVIGATE_TO_ITEM`, `SUBMIT_ANSWER` and `SUBMIT_ATTEMPT`; `VIEW_ATTEMPT` needs no receipt.
START can reserve its command before an attempt exists; it targets the immutable input revision,
not a newly generated attempt ID. Retries must reuse the original expected version and inputs.

`CanonicalCommandInput` v1 hashes already validated semantic command input. It sorts object
properties, normalizes finite numeric spelling, preserves exact strings and array order, and
distinguishes absent properties from explicit null. Consumers must reject duplicate JSON keys
when parsing and normalize any domain-specific unordered input before hashing. Encoding is
bounded to 5 MiB, depth 64 and 100,000 nodes; these are internal work bounds, not new public
endpoint limits. The fingerprint is computed once at the command boundary, never by rereading
stored document bytes/text. Unknown versions and unsupported nodes fail closed.

The authorization callback runs before every receipt lookup, including replay, conflict and
expiry. The caller must check current permission, ownership, organization, visibility and any
release rules; neither a key nor stored identity is authorization. Work runs only for the new
reservation and receives its stable internal command UUID. It returns a versioned acknowledgement
containing only attempt/result references and state version. Receipt storage checks the real
authenticated subject binding and authoritative lifecycle version. Command-specific validation,
target membership, natural uniqueness and actual business writes remain the consumer's duty.
Never serialize internal requests/receipts as participant DTOs or cache answer/feedback bodies.
Replay retrieves the original acknowledgement; any subsequent view still applies current access
and disclosure rules and cannot increase disclosure merely because the command was retried.

**Transaction and failure semantics:**

| Situation | Receipt-boundary outcome |
|---|---|
| New authorized command | Reserve `IN_PROGRESS`, execute work, set `COMMITTED` and persist its acknowledgement in the same transaction as the domain effect. |
| Identical committed retry, including after restart or later state changes | Return the original command UUID, references, version and timestamp with `replayed=true`; do not call work. |
| Conflicting reuse | Bounded `CONFLICT`; the future HTTP consumer maps it to 409 without exposing stored input or foreign scope. |
| Concurrent first requests | MySQL uniqueness serializes that user's key. The waiter reads the committed winner or executes after the winner rolls back. The owner uses RC; old RR composition is rejected before reservation. |
| Lock wait timeout / deadlock | `IN_PROGRESS` / `RETRYABLE`, with no hidden retry or losing partial writes. Future adapters distinguish pending-key conflict (409) from transient database failure (503). |
| Validation/work failure before commit | Roll back receipt and domain writes together; no independently committed failed reservation or execution lease. A caught inner failure marks the enclosing transaction rollback-only. |
| Failed connection acquisition | `PERSISTENCE_UNAVAILABLE`; no success acknowledgement. |
| Commit acknowledgement lost / transaction completion uncertain | `UNKNOWN_OUTCOME`; reconcile in a fresh transaction with the exact same request. Never infer rollback or switch to a new key. |
| `beforeCommit` / `afterCommit` synchronization throws | Clean `UNKNOWN_OUTCOME`, even for a `ReceiptException` carrying a business-denial reason. A failing `beforeCommit` rolls back; a failing observer in `afterCommit` leaves the receipt and effect committed, so an identical retry replays. |
| Unexpected persisted `IN_PROGRESS` or reentrant same-key execution | `IN_PROGRESS`, no takeover; an orphan requires separately owned investigation/repair. |

Callbacks must share the same database and transaction manager. `REQUIRES_NEW`, remote effects,
independent commits and after-commit business writes violate this contract. A returned result
inside an outer transaction is provisional until that transaction commits. Consumer business
denials use fixed `ReceiptException` reasons. Work failures are distinguished from transaction
completion failures. Runtime diagnostics and causes/suppressed exceptions from work and registered
transaction synchronizations are discarded before Spring can log them. Synchronization ordering,
resource callbacks and Spring's log-only semantics for `beforeCompletion` / `afterCompletion` are
preserved. Protection covers synchronizations registered when the receipt call exits, including
later completion by an outer transaction and callbacks registered by protected callbacks during
completion. Synchronizations added by the outer owner after return, global transaction-manager
listeners and diagnostics emitted directly by collaborators are outside this local boundary.
Optional telemetry uses
only bounded version/operation/outcome labels and cannot replace the command outcome; `returned`
does not assert that an outer transaction committed.

**D08 retention:** a receipt remains replayable while its attempt is nonterminal, then until
exactly its authoritative terminal timestamp plus 30 days. At that boundary a retained receipt
returns `EXPIRED`, with no work execution. `purgeExpired` is a caller-transaction primitive,
bounded to 100 rows, with authoritative terminal/version checks and indexed attempt scope.
It deletes receipts only; natural answer/result/certificate constraints and lifecycle facts
survive independently. After physical receipt removal there is no perpetual key-replay promise:
consumers must still enforce their natural uniqueness and current eligibility.

#699 owns purpose classification, cleanup authorization, hold coordination and scheduling. It
must lock/verify the relevant facts in the same transaction before invoking the primitive; missing
or ambiguous classification/hold evidence must not invoke deletion. No scheduler, hold decision,
organization retention override, automatic orphan takeover or historical backfill is added here.
Before any target writes, the dark application can be disabled while leaving the additive table;
after writes, preserve receipts and domain evidence and use a compatible forward fix.

`CommandReceiptTest` verifies canonical identity, opaque keys, bounded encoding and exact D08
boundaries. `CommandReceiptMySqlIntegrationTest` uses real subject/lifecycle/receipt writes,
fresh reads, controlled database lock waits, RC participation and unsupported-isolation rejection,
actual SQL/commit faults, rollback-only composition, restart, JPA transactions and
sanitized work/completion diagnostics, observer failure after commit, outer completion, and
synchronization ordering/resource lifecycle. Guard doubles prove callback ordering, not implementation of
#537 authorization. Lifecycle fixtures prove local atomicity, not #600/#543 business integration.
Replay uses two indexed SELECTs with 3 and 30 real parent attempts; EXPLAIN also confirms the
cleanup index. No JPA relationship-loading path is added. Full hold/deletion orchestration remains
#699 evidence, separate from local D08 eligibility and bounded transactional deletion tests.

[#629 D09](https://github.com/Gegcuk/QuizMaker/issues/629) approves `ATOMIC_ALL_OR_NOTHING`: at most 500 items, a 5 MiB request body, and 32 KiB per textual response unless its contract is stricter. An invalid item rejects the entire batch with no accepted answers, locks, grading trigger, or feedback. Errors retain stable form-item order; malformed JSON uses `400`, limits `413`, deterministic validation `422`, and lifecycle/version/idempotency conflicts `409`.

Possible future batch policies include:

```text
ATOMIC_ALL_OR_NOTHING
VALID_ITEMS_ONLY_WITH_ITEM_ERRORS
```

`VALID_ITEMS_ONLY_WITH_ITEM_ERRORS` is not the approved v1 behaviour. A later policy requires a separate contract; final attempt submission remains a distinct command without answer payload under #612 D07.

The approved editable-until-final-submission configuration requires explicit orchestration between acceptance of ready provisional responses and the terminal transition. A generic final-submit operation must not promote pending-confirmation proposals or arbitrary autosaved drafts. Define version/precondition and transaction boundaries that prevent an edit/confirmation race or ambiguous partial finalization while retaining D07/D09 responsibilities; the exact command composition is [engineering preparation](./open-questions.md#oq-answer-finalization), not an implicit API change.

---

## Execution, Grading, and Review Lifecycles

One attempt status is insufficient.

### Execution lifecycle

A possible target model:

```text
CREATED
READY
IN_PROGRESS
PAUSE_PENDING
PAUSED
SUBMITTED
EXPIRED
ABANDONED
CANCELLED
```

`SUBMITTED` is a terminal participant execution state, but not necessarily a terminal grading or review state.

### Answer-submission lifecycle

```text
NOT_STARTED
IN_PROGRESS
COMPLETE
```

Per-answer state remains separately represented.

### Implemented v1 lifecycle contract (#527)

`AttemptLifecycle` is a pure domain contract with `version = 1`. It is dark: no controller,
legacy service, persistence model or execution route calls it. The wider candidate vocabulary
above does not enable timing, pause, abandon/cancel, sections, grading, release or review.

Exactly four execution/answer-collection tuples are valid. `COMPLETE` means collection is
closed, not that every item has an accepted answer. `CREATED` is an internal pre-start value;
it does not authorize persisting a placeholder during an ambiguous policy choice.

| Current execution / collection | Fresh `START` | Fresh `RESPONSE_RECORDED` | Fresh `SUBMIT` |
|---|---|---|---|
| `CREATED / NOT_STARTED` | `IN_PROGRESS / NOT_STARTED` | Deny `NOT_STARTED` | Deny `NOT_STARTED` |
| `IN_PROGRESS / NOT_STARTED` | Deny `ALREADY_STARTED` | `IN_PROGRESS / IN_PROGRESS` | `SUBMITTED / COMPLETE`, subject to completion guards |
| `IN_PROGRESS / IN_PROGRESS` | Deny `ALREADY_STARTED` | Allowed, same tuple | `SUBMITTED / COMPLETE`, subject to completion guards |
| `SUBMITTED / COMPLETE` | Deny `TERMINAL_STATE` | Deny `TERMINAL_STATE` | Deny `TERMINAL_STATE` |

`RESPONSE_RECORDED` describes validated response activity, not an answer payload or a request
to accept one. Collection may remain `IN_PROGRESS` after provisional work is cleared.
Conversely, `NOT_STARTED` cannot be combined with non-empty response facts at submission.

State alone is not idempotency proof. The caller must first establish the same committed
operation/scope/key/canonical input using #599. With that `VERIFIED_IDENTICAL` context, the
following are no-effect `Replay` decisions; every other tuple/event denies
`REPLAY_STATE_MISMATCH`:

| State | Replayable events |
|---|---|
| `CREATED / NOT_STARTED` | None |
| `IN_PROGRESS / NOT_STARTED` | `START` |
| `IN_PROGRESS / IN_PROGRESS` | `START`, `RESPONSE_RECORDED` |
| `SUBMITTED / COMPLETE` | `START`, `RESPONSE_RECORDED`, `SUBMIT` |

`CONFLICTING` command identity always denies `CONFLICTING_REPLAY`. Replay returns no plan and
does not rerun completion against a new payload. The receipt owns the original acknowledgement;
current authorization and disclosure remain separately enforced by its consumer.

`CompletionFacts` contains trusted form-item IDs in persisted form order, response states,
captured finalization/require-all/confirmation facts and authoritative applicable/closed scope.
It contains no response payload. It distinguishes `EMPTY`, `DRAFT`, `EDITABLE`,
`PENDING_CONFIRMATION` and `ACCEPTED`. The immediate-lock contract rejects ordinary `EDITABLE`
facts. Editable-until-attempt-submission facts model the approved later capability without
enabling it in `ResolvedAttemptPolicy` or implementing #834.

- Already accepted answers remain untouched. Only ordinary eligible editable items enter the
  proposed finalization plan. A closed scope cannot contain an ordinary still-editable answer.
- Empty items, drafts and pending-confirmation proposals remain unanswered. With require-all
  enabled they deny voluntary submission in applicable scope; permanently closed scope does
  not block it. The model does not itself close any scope.
- Voluntary completion requires confirmation, including confirmation of omissions. Denial
  returns no partial plan and cannot change the immutable input.
- For eight editable responses, one pending proposal and one empty item, confirmed submission
  with require-all OFF proposes eight finalizations and two unanswered items. ON denies it.
  For eight already accepted responses, the same OFF submission proposes no new acceptances.

Every evaluation returns exactly one `Advance`, `Replay` or typed `Denied`. Structural invalid
input, contradictory tuples/facts and unknown versions/symbolic values are rejected with bounded
`LifecycleException` reasons; no input or protected content is echoed. Public error mapping is
owned by the consuming HTTP boundary. No default version, access or release is inferred.

`AttemptLifecycleTest` covers every valid tuple/event for fresh, verified identical and
conflicting identities, terminal replay and invalid tuples/versions. `LifecycleCompositionTest`
covers completion, immutable inputs/plans, eligible versus pending work and closed-scope facts.
`LifecyclePurityTest` checks strict symbolic parsing and framework/persistence/transport isolation.
No JPA relationship is read, so N+1 does not apply to this slice. These are pure contract proofs:
#528 owns storage; #529/#834 own real acceptance/terminal transactions; #600/#609 own start and
activation. Expiry workers, section runtime, durable command receipts and offline execution need
their separately owned integration evidence. No deployed behavior changes in #527.

### Authoritative lifecycle storage (#528)

`AttemptLifecycleService` persists the #527 execution/answer-collection tuple in the separate
`attempt_lifecycle_state` table (V88). It is an internal boundary for trusted, already authorized
server callers. It grants no access from an attempt ID and has no controller or public route.
No legacy `AttemptStatus` row is read, changed, backfilled or treated as target evidence. There
is deliberately no foreign key to legacy `attempts`; #600 owns atomic target start/binding.

The lifecycle contract version (`1`) is distinct from the nonnegative `row_version` concurrency
counter. Initialization creates only `CREATED / NOT_STARTED` at counter zero. `save` locks one
root using a current `SELECT ... FOR UPDATE`, checks the expected counter, and updates with
an explicit compare-and-set predicate. A successful write increments the counter once, including
new response activity whose tuple remains `IN_PROGRESS / IN_PROGRESS`. Stale writes and duplicate
initialization conflict. Storage prevents skipping start, regression and terminal rewriting;
callers still own the #527 guards, response/finalization writes, authorization and command identity.
Saving a tuple alone is not proof that an answer was accepted or an attempt command executed.

The injected application `Clock` supplies creation/update and first-start/submission timestamps.
They are stored as UTC `DATETIME(6)` values with microsecond precision. The original creation
and start instants survive later updates. Invalid time ordering, unsupported contract versions,
unknown exact symbolic names and contradictory tuples fail closed with bounded, content-free
errors; reads neither repair corruption nor select a current default. V88 also enforces the
supported tuple/version/time constraints, including rejection of case and trailing-space variants.
These timestamps do not introduce deadlines, pause, expiry or scheduling behavior.

`LifecycleReference.Legacy.NO_TARGET_STATE` returns an explicit legacy marker without database
access. A missing `Target` reference is an error, never an invitation to construct target state.
Ordinary reads respect the caller's transaction isolation. `lock` requires an existing caller
transaction and retains the root lock until that transaction ends. Current locking reads avoid
using an older `REPEATABLE_READ` snapshot when checking the expected write version.

Writes join real JDBC/JPA caller transactions: returning a value does not commit an outer
transaction, and a caught nested storage failure still makes that transaction rollback-only.
There is no automatic deadlock retry. Competing first inserts may also select a real MySQL
deadlock victim: one creator succeeds and the victim receives a typed storage failure. After
fresh reconciliation, trying to initialize the existing winner conflicts without overwriting it.
After an unavailable/unknown commit outcome, a caller
must reconcile through a fresh transaction; state equality does not establish command replay.
#599 owns durable receipts and original acknowledgements. The `attempt.lifecycle.storage` timer
uses bounded version/operation/outcome tags, and telemetry failure cannot change persistence.
Its `returned` outcome describes the service boundary rather than an outer transaction commit.

`LifecycleStateTest` checks metadata, tuple progression and compatibility with #527 advances.
`AttemptLifecycleMySqlIntegrationTest` applies the full V1–V87 history followed by V88 in a
generated test-owned catalog. It covers constraints/corruption, independent concurrency under
both isolation levels, an actual MySQL deadlock with one committed winner, explicit retry after
fresh reconciliation, reached-write rollback, lost commit acknowledgement, reconstructed services,
caller locks and real JPA composition. JDBC/JPA fixtures also catch a real deadlock, reach a
subsequent SQL write, and prove that the outer commit rejects the rollback-only transaction.
Fresh reads retain neither the victim's original changes nor its later writes.
`LegacyLifecycleIsolationIntegrationTest` exercises the
real existing start/read/answer/complete services and wrong-owner denial in all legacy modes,
with committed commands and fresh reads, without creating target state. A synthetic legacy
marker in the focused storage suite proves only migration/transaction isolation; it is not a
substitute for that real legacy-service test.

State reads load one indexed root and no JPA relationships. The focused SQL-count test measures
one query for an ordinary or locking read with multiple roots present, and verifies the primary-key
lookup plan. No list, aggregate, mapper or relationship-serialization path is added.

The migration is additive and creates no historical state. Before target writes, deployment may
disable the unused boundary. After target writes, preserve its evidence and use forward fixes;
destructive downgrade or new retention/erasure behavior is outside this increment. Actual start,
answer acceptance, terminal orchestration, grading and activation remain #600, #543, #529/#834,
#603 and #609 respectively. No public API, client rollout or production activation is implied.

### Grading lifecycle

```text
NOT_REQUIRED
PENDING_AUTOMATIC
PENDING_MANUAL
PARTIALLY_GRADED
GRADED
FAILED_RETRYABLE
```

### Result lifecycle

```text
NOT_AVAILABLE
CALCULATING
FINAL
INVALIDATED
```

### Release lifecycle

```text
HIDDEN
WAITING_FOR_GRADING
WAITING_FOR_DEADLINE
WAITING_FOR_MANUAL_RELEASE
AVAILABLE
REVOKED
```

### Review lifecycle

```text
NOT_AVAILABLE
AVAILABLE
EXPIRED
REVOKED
```

The final state names may differ, but these concepts must remain separate.

---

## Disclosure and Feedback

Correctness, score, correct answers, and explanations are different information categories.

Each requires its own release rule.

### Protected categories

```text
correctnessRelease
questionScoreRelease
totalScoreRelease
correctAnswerRelease
explanationRelease
hintRelease
rubricRelease
graderCommentRelease
participantAnswerRelease
statisticsRelease
```

### Candidate release conditions

```text
NEVER
ON_REQUEST
AFTER_HINT_REQUEST
AFTER_EACH_SUBMISSION
AFTER_N_FAILED_ATTEMPTS
AFTER_QUESTION_LOCK
AFTER_SECTION
AFTER_ATTEMPT
AFTER_PASSING
AFTER_DEADLINE
AFTER_ALL_PARTICIPANTS_FINISH
MANUAL_RELEASE
```

Examples:

- show only correct/incorrect immediately;
- show a hint after the second failed attempt;
- show explanation after the third failed attempt;
- show total score immediately but delay correct answers;
- release full review after the deadline;
- never release the answer key;
- release grader comments but not the complete rubric.

Disclosure is evaluated by a central server-owned service.

Request flags such as:

```text
includeCorrectness
includeCorrectAnswer
includeExplanation
```

must not override the stored policy.

Retained v1 clients can still select a subset of eligible feedback. These deprecated
submission preferences apply per answer, including each entry in a batch. They do not
change eligibility, grading, progression or release. See [v1 practice feedback](#v1-practice-feedback).

---

## Timing and Deadlines

The server clock is authoritative.

The client clock is display-only.

### Implemented overall-timing foundation (#601)

The internal authenticated starter accepts an explicit, server-authorized `TOTAL_ATTEMPT`
configuration with a positive duration, an overall close, or both. Its existing owner/full-editor
check supplies authority; participants cannot supply a timing override. The built-in default remains
`NONE`, and legacy `TIMED` mapping and public start routing retain their existing behavior.
Real assignment availability/binding remains #534; these internal overall-close inputs do not prove
that integration or activate formal assessment.

The canonical policy records exact integer seconds/nanoseconds and author provenance. Historical
`{"mode":"NONE"}` canonical bytes/hashes and old start fingerprints remain unchanged. Timing inputs
use MySQL-compatible microsecond precision; unsupported precision or unrepresentable deadlines
are rejected rather than rounded or replaced with a default.

V104 adds insert-only `attempt_timing` storage and the `(effective_deadline, attempt_id)` due index.
The checkpoint binds the exact policy snapshot and lifecycle start, and saves duration-derived and
overall terminal deadlines separately, their minimum, version 1 and zero grace. All writes share
the start/receipt/allowance transaction. For example, 17:45 plus thirty minutes with an 18:00 close
saves 18:15 as the duration deadline and 18:00 as the effective deadline. Author edits and restart
do not move either value. Exact committed replay returns the original attempt without restarting
its clock; a changed timing configuration under the same key conflicts.

New command entries sample the injected `Clock` before receipt/lifecycle lock waits. The pure timing
decision is open from the saved start up to, but excluding, the effective deadline. Acceptance,
draft, navigation, active delivery and voluntary submission consume that decision; expired fresh
operations return their existing inactive failure without writes. A committed identical command
can still replay after the deadline. No client timestamp participates in this decision.

Participant reads declare and lock question-revision scope before reading the timing checkpoint,
matching the starter's lock order. After #906 phase A, participant question scopes are shared:
a view can project while a start holds the same question identities. #905's RC fixtures require
timed and untimed starts to commit while the view transaction remains open, for read-only and
ordinary compatible callers. Old-RR target composition is rejected before work; no waiting RR
fallback remains. Immutable aggregate content reads are non-locking under #906 phase B; mutable authorization
and canonical binding synchronization retain their existing locks.

The participant projection adds `TIMED` and the named optional `ParticipantAttemptTiming` field
`timingDetails`: version, start, effective deadline, zero grace seconds, server time and an expired
indicator. `UNTIMED` envelopes omit that field. Reads retain current access checks and `no-store`;
source limits, snapshot IDs and operator facts are not disclosed. An expired indicator does not
mean terminal processing has committed; it removes fresh actions while preserving the actual
lifecycle evidence. Full/grouped OpenAPI share schema-valid examples in the `attempts-v2` group.

There is no historical backfill: a verified `NONE` snapshot with no checkpoint stays untimed.
A timed snapshot with missing, corrupt, mismatched or unsupported checkpoint fails closed and
never falls back to current settings or legacy execution. After timing writes, recovery is a
forward fix retaining the additive table, not a destructive downgrade.
The checkpoint belongs to the detailed-attempt data family and follows its existing scoped
retention/erasure rules; this increment adds no cleanup job or new retention period.

#702 owns due claims, expiry and restart recovery through the canonical terminal writer; #602
owns pauses, #660 section clocks, and #668 the actual formal composition and activation.
#601 does not auto-submit, finalize drafts, release results or turn on public timed starts.
Regression fixtures cover exact boundaries, committed replay, reached-write rollback, response
loss, concurrent starts, reader restart, author edits, negative access and bounded relationship
queries through participant serialization with multiple parent quizzes.

### Timing modes

```text
NONE
TOTAL_ATTEMPT
PER_SECTION
PER_QUESTION
COMBINED
```

Timing policy may include:

- assignment opening time;
- assignment deadline;
- duration from first start;
- section duration;
- question duration;
- grace period;
- warning thresholds;
- automatic submission;
- draft handling on expiry;
- participant accommodation;
- behaviour during pause;
- behaviour after reconnect.

### Important time concepts

These must not be conflated:

```text
assignmentOpensAt
assignmentDeadline
attemptStartedAt
attemptExpiresAt
sectionStartedAt
sectionExpiresAt
questionDeliveredAt
questionExpiresAt
submittedAt
serverReceivedAt
```

An assignment may close at 18:00 while an attempt started at 17:45 has a 45-minute limit. [#674 A07/A17/A18](https://github.com/Gegcuk/QuizMaker/issues/674) selects earliest-applicable-deadline behaviour and no formal v1 grace. With only these two deadlines, the saved expiry is:

```text
min(assignmentDeadline, startedAt + duration)
```

Persist the overall terminal deadline separately from section/question timing events. Each event retains its exact UTC instant, scope, saved policy outcome and adjustment evidence. The earliest event tells the worker what to process next; it does not automatically end the attempt. Default section expiry closes only that section; a configured whole-attempt outcome or expiry of the last unclosed section terminates the attempt. An overall deadline always terminates, including when it coincides with a section event. A question deadline follows its own explicitly supported saved outcome; do not infer whole-attempt termination merely because it is the earliest event.

For example, Grammar expires at 10:10 and the overall exam closes at 10:40. Under section-only expiry Vocabulary may still proceed through its saved transition/break rules; under the whole-attempt override the attempt ends at 10:10. Persist all timing evidence; do not recompute from later mutable configuration. Extensions follow #674 A21 and cannot silently rewrite the original facts.

### Expiry action

Expiry follows the approved response category and the saved event scope/outcome below. This is not an open menu of interchangeable submit/discard/no-result behaviors: accepted evidence stays immutable, eligible ordinary saved editable responses finalize, and pending-confirmation proposals remain unanswered. Existing unsubmitted legacy drafts retain their separate contract.

For existing v1 policies, [#674 A19](https://github.com/Gegcuk/QuizMaker/issues/674) retains an unsubmitted draft temporarily as restricted, ungraded evidence. It is not accepted automatically, does not affect score/completion, and follows detailed-attempt retention. The additional approved configuration below distinguishes ordinary saved responses intended for submission from arbitrary drafts; it does not enable generic `SUBMIT_DRAFTS_WHERE_VALID` behavior.

For the additional editable-until-final-submission configuration, the [owner's expiry decision](./decision-register.md#editable-response-expiry) requires automatic finalization of ordinary saved responses intended for submission when time expires. Marked pending-confirmation proposals stay unanswered even when their proposed response validates. For example, nine ordinary saved responses and one marked proposal yield nine finalized answers and one unanswered item.

The saved policy and authoritative server deadline determine eligibility. Apply expiry through the shared idempotent operation; reconcile concurrent edits/manual completion and delayed workers without extending time, duplicating acceptance or changing pending proposals into answers. Finalized answers become immutable, while grading and feedback release continue to follow the captured policy. The exact acceptance/terminal transaction composition remains engineering preparation. Existing policies retain A19's draft handling.

### Scope of section timeout

The [approved section-timeout policy](./decision-register.md#section-timeout-scope) closes and permanently locks only the expired section by default, permitting continuation to a later authorized section where one remains. When expiry closes the last unclosed section, automatically complete the attempt as specified below. A configured alternative terminates the whole attempt on any section expiry and prevents further section participation. In both cases, finalize eligible ordinary saved editable responses and leave pending-confirmation/empty items unanswered; require-all completion cannot delay expiry. Overall attempt expiry or assignment close prevents continuation, including when deadlines coincide.

The [approved start/break policy](./decision-register.md#section-start-and-break) determines next-section clock activation separately from question delivery. A permitted break allows explicit early start or automatic clock start at its expiry; its maximum defaults to five minutes. When breaks are prohibited, the next permitted section's clock starts immediately at previous-section closure. Both automatic-start paths wait for an explicit question request. Worker latency, client rendering or reconnect cannot silently establish a new timing policy.

### Expiry of the last unclosed section

The [22 October owner decision](./decision-register.md#last-unclosed-section-expiry) requires automatic attempt completion when expiry permanently closes the last unclosed section in the attempt's applicable scope, including under section-only timeout handling. Determine that condition from authoritative lifecycle state across the scope. Being the highest ordinal section is insufficient if another section remains open or unstarted.

No explicit final-submit action or participant presence is required. Use the effective saved deadline, preserve earlier outer-deadline precedence, finalize eligible ordinary responses, and leave pending-confirmation/empty items unanswered without changing grading rules. Coordinate finalization, section closure, terminal completion and result-processing effects through the shared idempotent expiry flow; retries or manual-completion races must not duplicate accepted evidence/results or leave an additional manual-submit requirement. Exact D07/D09 transaction composition remains engineering preparation. Terminal completion starts result processing but does not itself authorize release of results, correctness or explanations.

This also applies when a break automatically started the last section's clock and no question was requested before it expired. Do not fabricate delivery, reopen the section or grant fresh time. Resume reconciles expiry and returns the terminal state with disclosure filtered by the saved policy. For example, Grammar is closed and Vocabulary expires at 10:20: returning at 10:30 shows an attempt completed at the effective 10:20 deadline, subject to any earlier outer expiry. This refinement does not choose a new automatic-completion rule for voluntary last-section submission or reaching a Branching terminal node.

### Next-section activation and inter-section breaks

The [start/break decision](./decision-register.md#section-start-and-break) distinguishes previous-section closure, permission to continue, waiting, clock activation and question delivery. With a permitted break, an authorized explicit participant action may start the next section before the break expires; otherwise its clock starts automatically at the saved break deadline. When breaks are prohibited, the clock starts immediately at previous-section closure. All starts remain subject to outer deadlines and continuation authority. Starting a clock never by itself means that any form item was delivered.

Break availability and maximum duration come from the saved policy. The default maximum permitted inter-section break is five minutes (`PT5M`). A break does not pause the overall attempt clock, extend assignment availability, stop an active section timer or reopen the previous section. Earlier outer expiry prevents activation even if the break allowance has time remaining.

After automatic start, wait for an explicit participant request before delivering the next question. Until then, status/resume shows the running timer and a next-question action with no question content, including no hidden prefetch in a response or client cache. Persist clock and delivery states separately. A later delivery request rechecks authorization and deadlines and never grants a fresh duration. Once an item was delivered, ordinary durable resume/navigation preserves its delivery evidence.

Persist break/start timing so reload, device switching, reconnect, repeated commands and worker latency cannot restart the allowance or grant extra time. For automatic activation after a permitted break, the section start is the saved break deadline, not when the worker runs or the participant returns. For example, after a break from 10:00 to 10:05, a 15-minute section has ten minutes remaining at a 10:10 return even though no question has been requested. If its time has already elapsed, process the saved expiry outcome instead of serving an expired question or extending time. Manual-start/expiry races converge on one start/deadline.

The [22 October prohibited-break refinement](./decision-register.md#no-break-section-transition) starts the next permitted section's clock at the previous section's authoritative effective closure time, after either successful voluntary submission or section-only expiry. For expiry, use its saved deadline even if processing occurs later. A rejected submission leaves the current section active and cannot start another clock; terminal/outer expiry prevents further activation. The five-minute permitted-break default supplies no waiting time when breaks are prohibited. Preserve one idempotent closure/start outcome and keep question delivery explicit, including in the closure response. For example, Grammar closes at 10:00 and Vocabulary has ten minutes: its first question requested at 10:03 comes with seven minutes left. This changes no saved duration and creates no timer for an untimed policy. If the undelivered section has already expired, apply expiry, including automatic attempt completion when it was the last unclosed section.

---

## Pause Semantics

Candidate policies:

```text
DISABLED
IMMEDIATE
AFTER_CURRENT_SUBMISSION
BETWEEN_SECTIONS
LIMITED_COUNT
LIMITED_DURATION
MODERATOR_ONLY
```

For `AFTER_CURRENT_SUBMISSION`:

```text
IN_PROGRESS
    -> PAUSE_PENDING
    -> current question remains active
    -> current timer continues
    -> current answer is submitted
    -> PAUSED
    -> no next question is available
```

The architecture must define behaviour for:

- browser closure;
- connectivity loss;
- application backgrounding;
- share-link expiry;
- assignment revocation;
- capability revocation;
- another device login;
- server restart;
- deadline reached during pause;
- per-question timer expiry while pause is pending.

A disconnect is not automatically a pause.

[#674 A20](https://github.com/Gegcuk/QuizMaker/issues/674) permits an enabled pause to affect only the covered attempt/section-duration clocks. Assignment close, capability expiry and scheduled release do not shift. Pause is disabled in the initial free-practice and formal baseline fixtures; enabled-pause combinations still require their owning conformance and unresolved timing decisions.

---

## Attempt Limits and Retakes

Candidate limits:

```text
UNLIMITED
FIXED_COUNT
ONE_PER_PERIOD
ONE_PER_REVISION
MANUAL_RESET
```

Retake policy may define:

- cooldown;
- same or new question set;
- same or new order;
- same or new option order;
- incorrect-only selection;
- whether previous feedback remains visible;
- whether previous revealed answers exclude questions from the next attempt;
- retry penalties;
- abandoned-attempt continuation;
- assignment-level reset;
- participant-specific reset.

### Result selection across attempts

Candidate rules:

```text
FIRST_VALID
LATEST_VALID
BEST_VALID
AVERAGE_VALID
```

For the new reporting/result-selection policy, [Q23 selects BEST_VALID by default](./decision-register.md#best-result-and-risk-retake). The other listed strategies remain candidates unless separately authorized. A policy may offer a risk retake after explicit informed consent before start: a new valid result becomes definitive even when lower. With 80% selected, an ordinary 40% attempt leaves the selected best at 80%; a consented risk retake selects 40%. Preserve both immutable results and the versioned selection/consent evidence; do not let a generic MAX query undo that commitment.

[Q23А](./decision-register.md#best-result-and-risk-retake) initially permits risk retakes only with a preconfigured finite deadline, shown before consent/start. Closing a page does not cancel the stored attempt, commitment or server clock. At that deadline, ordinary expiry finalizes eligible saved answers and grades them; pending-confirmation proposals remain unanswered. Ordinary earlier submission also honors the commitment. No hidden timeout/default duration or change to ordinary untimed free practice follows. [Q28](./decision-register.md#quiz-certificate-followup-approved) now restores the previously selected still-valid eligible result, in its current corrected state, after verified terminal technical/organizer cancellation without a trustworthy new result. It does not select an arbitrary old maximum, resolve unknown commits by guessing, invent zero or refund an allowance. [Q29](./decision-register.md#certificate-after-examination-finality) requires examination finality before certificate issuance; a released passing attempt with an eligible continuation is insufficient. Existing attempt limits and genuine correction/release rules remain authoritative.

[Q56](./decision-register.md#late-technical-risk-invalidation) also resolves later technical invalidation after a risk-retake result has already been released as definitive: restore the previously selected result only if still valid and eligible, using its current corrected state. For example, selected 80 becomes a released definitive 60 after a consented risk retake; a later confirmed technical invalidation of that retake restores the still-valid eligible 80. A valid 60 remains definitive. Persist selection/invalidation history and protect restoration against concurrent corrections; do not run a historical MAX query, invent missing results or automatically grant another attempt. Retain release/current-access checks, mandatory visible-score-change notifications and A26 certificate correction/revocation/replacement conditions, without silently reactivating an old certificate. Unknown outcomes, nontechnical invalidation and an absent/invalid/ineligible predecessor do not qualify for this restoration by analogy.

Tie behaviour must be explicit.

#### Internal result selection (#550)

The internal `ResultSelectionService` imports a result by its durable automatic-result
ID after release. It reads the committed submission, release and trace evidence from
#529/#603/#556, including releases made by the scheduled or manual worker. Participant
disclosure and selection share the captured-release check. Assignment imports require the
matching manual receipt and rule or completed scheduled work and rule. A practice release
cannot supply assignment release authority. A score that has been calculated but withheld
is unavailable for this projection. A trusted consumer
can safely repeat the import after a lost response. The first release ID is the immutable
version-one receipt. Release workers keep their existing transactions and scheduling.
There is no global background scan or legacy backfill.

A comparison scope is one authenticated participant on one immutable quiz revision,
with the exact publication or assignment version, saved v1 policy hash and identical
saved form occurrence membership. V1 uses the persisted order-independent membership
key computed once for the import from sorted immutable occurrence IDs. Presentation order
does not change membership. Different question sets or publication versions stay
separate even when their totals or selection strategy match. The first import reads
only that result's form membership. Exact import replay, reads and historical version
changes do not reload questions, answers or a quiz bank.

Latest uses server completion time and a stable result UUID. Best uses the saved
normalized basis points, shorter elapsed time between the server start and terminal
submission, earlier completion, then ascending binary result UUID. For Maria's 80% and
60% ordinary attempts, latest is 60% and best and selected are 80%. A valid graded 0%
remains eligible. Absent, unreleased, ungraded and legacy evidence cannot create a
numeric selection.

Corrections and confirmed invalidations arrive as complete, already-authorized versions
from trusted application writers. One event ID identifies one result, version and body.
The same event returns the original receipt; conflicting event or version reuse fails.
A late older version is retained for history and cannot change the current version.
These internal inputs are the future producer contract, including for #639 where applicable.

A new risk consent must join the actual READ_COMMITTED transaction that created the
canonical start. Transaction-local proof must still be present and the locked attempt
must be at its initial unanswered version. The proof is suspended with its transaction and
cleared on completion. The consent matches the captured timed assignment, policy snapshot,
original deadline and exact current selected result/version disclosed before start. The
start owner supplies verified authorization and consent. Exact replays return the saved
consent after the start transaction commits. Each new consent takes the next durable
sequence number under the comparison-scope lock. The latest settled commitment is selected
by that sequence, including when start timestamps coincide. Recording consent alone leaves
the current selection in place.
A valid released 60% after consent becomes selected. Confirmed technical invalidation or
confirmed cancellation without a result restores the named predecessor's current eligible
version. If the former 80% is now 82%, restore 82%; if it is ineligible, report an unresolved
selection. General invalidation is not proof of technical restoration. A separate result
cannot replace the named predecessor through a maximum-score query.

Version imports, consent, cancellation and rebuild serialize on the comparison scope.
A different learner on the same publication uses a different lock. Writes own or join
supported READ_COMMITTED transactions; a participating acknowledgement is provisional
until the caller commits. The entry stores indexed current-version fields, and rebuild
repairs those fields from retained immutable versions for one scope. Committed telemetry
distinguishes applied, stale, and replayed versions, rebuilds that repair drift, and best-score
ties. The release-lag timer measures first import from the saved release instant through
commit. Metric labels carry the operation, contract version and bounded outcome.
The scope and version ledger are Results-owned retained evidence. Roll back application code without
dropping these tables; recovery after writes uses replay/rebuild or a forward migration.

#631 and #606 own authorized history and reporting. #836 owns actual risk start and
exam finality. #557 owns issuance, and #837/#800 own notification delivery and source
integration. The projection does not change participant routes, permission grants,
allowances, legacy scoring, release rules or certificates. Its internal scope identity
does not grant permission to disclose a result.

Failed attempt creation must not consume an attempt allowance.

Concurrent starts must not exceed the limit.

[#683 D21/D22](https://github.com/Gegcuk/QuizMaker/issues/683) specifies that a committed participant start consumes allowance and that a precommit failure consumes nothing. The formal examination scope is the server-resolved participant and stable assignment. Ordinary practice remains scoped to the publication. Each actual start preserves its exact revision and policy evidence.

### Formal assignment admission (#1070)

The internal `AttemptStartService.startAssignment` command accepts the exact
published `FORMAL_EXAM/v1` reference for an authenticated roster member. It
loads the immutable content, timing, attempt terms and release binding through
#1066. The persisted attempt has a 20-item `RANDOM_COUNT` form, a sequential
current-item cursor and a deadline of the earlier of start plus 30 minutes or
assignment close. The saved policy disables practice feedback, detailed review
and running scores. The assignment binding retains the precise release rule for
the separate formal result path. A working scoped authority and selection seed
provider are required. #668 owns the public conformance and activation proof.

The shared assignment-head lock orders each start against republication and
revocation. Under the same `READ_COMMITTED` transaction, an exclusive guard for
the assignment and learner serializes that learner's requests before reserving
a receipt. Queued retries leave other learners' receipt inserts available. The
service rechecks time after waiting for the guard. V193 indexes the authenticated
learner on the immutable assignment start binding.
That binding records consumption and the publication version and fixes the
assignment-wide terms when the transaction commits. A failed start leaves no
binding, time, form, guard or successful receipt from that transaction. Before
any committed start or adjustment, the owner can still correct the terms.
#1071 owns individual grants and restorations and must share this lock order.

For example, Anna completes her second of three starts at 14:00 UTC. Republishing
a corrected question preserves her one remaining start. With a one-hour cooldown
the next eligible instant is 15:00 UTC, subject to current entry and access. The
cooldown uses the recorded lifecycle terminal instant, including effective expiry
time, independently of grading and release. A retained exact retry repeats the
original acknowledgement only after current access is checked. A fresh request
for a superseded publication is stale. Exhaustion carries no next-start instant.

The formal history read uses indexed assignment/learner bindings and narrow
lifecycle and publication terms. Its query count is independent of history size.
Rows read for eligibility grow with this learner's committed starts. The reader
fails closed on an unclassified binding or missing evidence. V193 keeps existing
practice bindings and supports older writers of those rows. Older application
versions cannot execute formal starts. Keep the migration and committed history
and repair forward once starts have been recorded. A consumed attempt concerns
one learner. #1065 owns occupied assignment places.

### Formal exam attempt adjustments (#1071)

Two online commands manage one learner's allowance in the `assignments` API.
`POST /api/v1/assignments/{assignmentId}/extra-attempt-grants` lets a teacher
with scoped `ASSIGNMENT_MANAGE_ATTEMPTS` grant a positive whole number, including
one extra attempt before any start. `POST /api/v1/assignments/{assignmentId}/attempt-restorations`
credits one specific committed start once. The authorized teacher or scoped platform
operator with `ATTEMPT_RESTORE_PLATFORM_FAULT` attests to a verified incident and
supplies its reference. The server checks the exact assignment, current eligible
accounts, the published roster and the start's learner and original publication.

New commands require confirmation, reason, current assignment version and a
decision instant strictly before the effective close. Revocation also blocks new
commands. An exact replay rechecks current authority and roster membership before
returning the original balance receipt, even after closing or republication.
Changed input with the same key conflicts. Commands record the decision in UTC.
They never reactivate closed or terminal execution. Examination finality remains
owned by #836.

Both operations join supported `READ_COMMITTED` transactions. The assignment
head and learner guard use the same lock order as #1070. The append-only V212
adjustment doubles as the command receipt. It commits with the #698 audit fact
and the V192 policy freeze marker before any new start can use the credit.
The receipt retains the amount at commit. A start written by the current
transaction remains provisional. Restoration rejects that start even though
the caller can read its own binding. An independently committed binding is
eligible when the other restoration conditions pass.

V213 protects adjustment rows from ordinary deletion. Its trigger writes a
second immutable record of the command identity in the same transaction,
including when a V212 writer inserts a correction. The migration backfills
the identities of existing V212 rows. A retained key with missing detail
blocks replay even if the caller changes the learner. Fresh commands and starts
compare the learner's two indexed row sets and reject incomplete evidence.
The check uses scalar SQL with a fixed query count. Recovery reconciles both
stores before serving the affected allowance. If an installation had already
lost V212 records, reconcile its retained audit and backups before upgrading.
The guard implements no independent deletion or retention schedule. Any later
retirement of this formal evidence must preserve the #664 classification and
coordinate allowance consumption and replay across both stores.

For a finite limit, the balance is base plus grants plus unique restorations
minus committed starts. Cooldown, active attempts, entry, capacity and result
release remain independently enforced. The adjustment duration timer records
bounded operation and outcome tags for applied commands, replays, rejections,
unavailable decisions and rolled-back transactions. Applied and replayed
outcomes are recorded at the transaction boundary.

For example, Anna uses her only start before a verified platform fault. Restoring
that exact start leaves one start available. A teacher can separately grant one
additional opportunity without asserting a fault. Neither adjustment alters the
original attempt or creates a seat. The command receipt exposes the balance but
does not authorize a start.

The operations default to disabled. Enable `quizmaker.assignments.attempt-adjustments-enabled`
on an installation with assignment authoring enabled and a scoped administration
authority that implements the dedicated permissions. No role receives these
permissions by migration. Keep V212, V213 and their evidence on forward rollback. Once
an adjustment exists, an older start writer would ignore the credit, so pause
affected starts before rolling back to a binary without the V212 reader.

### Assignment capacity across publications (#1065)

The author can omit capacity or set a limit from 1 to 10,000. The draft API
normalizes an omitted enforcement mode to `HARD` for a configured limit.
`SOFT` requires explicit selection. A correction keeps the published limit
and mode. The publish operation rejects a change with `CAPACITY_FIXED` (422)
and preserves the current publication. A new assignment starts with its own
capacity.

The internal authenticated start resolves the current participant and exact
publication under the existing shared head lock. A participant already admitted
to that assignment keeps their seat across publications and terminal outcomes.
Personal allowance, cooldown, eligibility and current access still apply.
New participants on a limited assignment acquire its capacity row after the
learner allowance guard and before reserving a receipt. Existing seat holders
and unlimited starts skip the capacity row. Admission uses indexed seat and count
lookups. One transaction commits the attempt, immutable assignment binding,
seat, count and command receipt. A failed start consumes neither a seat nor an
attempt. A hard refusal returns internal `CAPACITY_EXHAUSTED`. A committed soft
overage records the responsible attempt and returns `ASSIGNMENT_CAPACITY_EXCEEDED`
on that start and its authorized exact replay, without revealing roster or counts.
For example, 30 learners with three attempts each occupy 30 seats. A 31st learner
can start only with `SOFT`, subject to the other eligibility checks.

`quizmaker.attempt.assignment.capacity` with `outcome=over_capacity` counts fresh overages
after confirmed commit. `outcome=over_capacity_replayed` counts authorized exact replays that
return the saved warning, including a replay after a lost commit acknowledgement. Several
retries of one attempt can each emit the replay signal. For the exact number of admitted
overages, count the persisted `overage_attempt_id` values.

For a reported discrepancy, an authorized operator can bind the affected assignment UUID as
`:assignment_id` and run this read-only query. The single statement compares the count and
the matching seat rows in the same database snapshot and returns only aggregate values.

```sql
SELECT c.occupied, COUNT(s.participant_id) AS seat_count,
       COUNT(s.overage_attempt_id) AS committed_overages
FROM assignment_capacity_state c
LEFT JOIN assignment_capacity_seat s ON s.assignment_id = c.assignment_id
WHERE c.assignment_id = UUID_TO_BIN(:assignment_id)
GROUP BY c.assignment_id, c.occupied;
```

A non-null `occupied` should match `seat_count`. A null value indicates unavailable
classification. If the count differs or expected state is absent, verify the current publication
and reconcile the committed assignment bindings and authenticated subjects across its versions.
Preserve the seat and attempt evidence for a forward fix.

V196 derives occupancy for existing limited assignments from distinct
authenticated subjects on committed assignment bindings across all historical
publications. It does not infer seats from rosters or receipts. Unclassifiable
history produces `CAPACITY_UNAVAILABLE` for fresh admissions. The migration
adds tables and leaves earlier writers' data contracts intact. Keep the new
tables and committed evidence after a rollback. Earlier binaries reject
configured limits and do not serve this capability. If an installation has a
custom assignment writer, quiesce its publication and start operations during
the census and replacement. The deployment workflow starts the candidate
before stopping the old backend. The canonical path remains internal and
formal and guest activation retain their separately owned conformance gates.

### Formal participant access after start (#1090)

The authenticated v2 participant checks the V193 binding against the committed
subject, captured publication, roster, quiz revision and formal policy version.
The assignment's captured scope and exact revision are passed to
`AssignmentParticipantAuthority.lockAttemptAccess`. The installation adapter
confirms current scoped resource access, visibility, applicable organization
membership and the requested permission. Views, navigation and results require
`ATTEMPT_READ`; answering and submitting require `ATTEMPT_CREATE`. Action
projections use the separately verified current `ATTEMPT_CREATE` fact. Missing,
ambiguous or inconsistent authority denies access before serving protected data
or inspecting a command receipt. Practice and legacy use their existing authority.

An ordinary revoke closes new starts. Anna can resume her already committed
exam against its original publication after a correction or ordinary revoke
while her participant access holds. Emergency cancellation stops fresh and
replayed answer, navigation and submit commands. The current lifecycle lock
serializes those commands with cancellation. The adapter protects current
participant rights through the caller's READ_COMMITTED transaction without
taking the assignment head after the lifecycle. Result disclosure still checks
its own committed release evidence and allowed categories.

The lookup uses the attempt binding's primary key and reads one captured
publication. It checks membership in that row's roster in SQL and returns only
the scoped metadata. It does not load a roster or an assignment-wide attempt
list into the application. #668 owns public activation and validation with the
installation's authority adapter and the full D38 scenario.

### Authenticated D38 exam (#668)

`POST /api/v2/attempts/assignments/{assignmentId}/formal` admits the current
authenticated roster member to the exact published formal exam. The request
contains `publicationId`, `publicationNumber`, and one UUID `Idempotency-Key`.
Fresh admission verifies both scoped `ATTEMPT_CREATE` and `ATTEMPT_READ` in
the start transaction. A learner missing read access can retry the same request
after receiving it without losing the one allowed start. Exact start receipt
recovery continues to require current start access. Reading the form and
participant view independently requires current read access.
The acknowledgement identifies the committed attempt and form. Read its
participant view for the effective deadline. The D38 profile uses one attempt,
zero cooldown, 20 randomly selected items, a 30-minute timer, and a saved
scheduled rule granting total score and pass/fail. The closed reference fixture
uses a bank of forty items. Family counts describe the deterministic fixture.

`quizmaker.attempts.formal-exam-flow-enabled` controls registration and OpenAPI
discovery. Fresh starts also require `formal-exam-start-enabled`, the formal
result worker, attempt expiry, and the flat delivery, participant view,
navigation, response acceptance and submission routes. Both formal start
switches are off by default. Pause fresh starts by turning off just
`formal-exam-start-enabled`. A currently authorized exact retry can recover the
original acknowledgement while paused. Keep the participant routes, expiry and
result workers available until the already admitted attempts are processed.

With the flow enabled, publication binds the supported question contracts in the
same transaction as the assigned version and its receipt. An already published
exam can be prepared by an authorized publication command with a fresh key.
Reusing the unchanged draft preserves the assignment version and attaches any
missing contract bindings. Learner starts take the existing shared read path.

The formal result worker finds committed finalization intents for D38. It
finalizes through the existing automatic grade writer and registers a scheduled
release using the configuration captured by the immutable assignment binding.
A restart between those two independent commits finds the unresolved intent
again. The release worker verifies the exact configuration ID, version, rule,
subject, revision and assignment closing bound before disclosure. It uses the
existing scheduled result retry and receipt rules. After a committed release,
the authorized participant sees `totalScore` and `passed`. Per-item evidence and
review stay withheld. The pass flag comes from the saved score decision.

Monitor `quizmaker.result.formal.prepare.oldest_pending_ms` for the age in
milliseconds of the oldest committed D38 finalization intent with neither a
scheduled registration nor a committed release. The gauge covers that backlog independently
of the worker's page cursor and returns to zero when it clears. Use the
`quizmaker.result.formal.prepare` outcome counter to investigate repeated
preparation failures and `quizmaker.result.scheduled.oldest_due_ms` for
delays after registration. Before enabling fresh starts, agree and configure the target
installation's escalation and pause thresholds for both stages. During a
pause, keep draining existing work using the captured release configuration.

For example, a learner starts at 17:45 for an exam that closes at 18:00, submits
at 17:55, and earns 14 of 20 points. The effective deadline is 18:00. The score
and pass flag appear only after the worker commits the release at or after the
saved 18:00 schedule. A later authoring configuration cannot substitute its
schedule for the one captured by the assignment.

An installation supplies current assignment management, source and participant
authority, a supported selection seed configuration, and explicit batch sizes
and polling delays for the formal result and expiry workers. This delivery
adds no production defaults for polling. Configure and prove those prerequisites
on the target installation before enabling fresh starts. Keep the captured
records and repair forward when admitted attempts already exist. Guest exams,
translations, deadline extensions and manual result release are separate
activation scopes.

### Formal exam deadline extensions (#1068)

An authorized operator may extend a published formal exam before its current
close. `ASSIGNMENT_EXTEND_DEADLINE` authorizes the exam command.
`ATTEMPT_EXTEND_TIME` authorizes the individual command. The installation
authority checks current access to the exact assignment and scope. Configure
those permissions explicitly before enabling
`quizmaker.assignments.deadline-extensions-enabled`.

A close adjustment belongs to the published version. New starts capture the
effective close. The operator may include still-open attempts bound to that
publication. Each included attempt retains its original start and personal
duration deadline. A personal extension changes its duration deadline under
its independently captured assignment limit. For example, a 17:45 start with
30 minutes remains due at 18:00 when the operator moves the close to 18:30
without including active attempts. Including that attempt moves its effective
deadline to 18:15. At the effective deadline, expiry wins even when its worker
has yet to claim the attempt.

The publication head serializes a decision with new starts and assignment
administration. The assignment identity row protects the decision from
concurrent timing and result-release commits. Those paths hold it shared.
A decision and its command receipt, individual adjustments, expiry index
updates and operator audit commit together. An interrupted command is retried
with the original key and body. Current authorization precedes receipt lookup.
An authorized exact replay recovers the recorded outcome after closing.

An inclusive decision validates timing evidence for every active bound attempt
before writing. Missing or inconsistent evidence rejects the entire decision.
The receipt captures how many effective deadlines increased, how many still-open
deadlines stayed the same, and how many elapsed attempts were queued for expiry.
The command restores those attempts' work entries at their existing effective
deadlines. The existing expiry worker owns terminal transitions in separate
transactions and can resume from the durable index after restart. Exact replay
returns the original counts even after the worker completes. Receipts written
before V211 omit these counts.

Unreleased exam results observe the later of their configured release instant
and the exam close adjustment. A claimed scheduled job rechecks the limit and
defers its wake-up time, retaining the captured schedule and work identity.
A new registration after an extension stores the effective wake-up time
separately from the original configured schedule.
A manual result also requires the separately authorized release command after
the window opens. Read checks use immutable facts and committed adjustments.
Deploy the additive schema before enabling writes. Turning off new commands
leaves saved deadlines enforceable by participant paths and workers. Use a
forward fix once an installation has accepted decisions.

### Internal retake eligibility calculation (#548)

`RetakeEligibilityService` evaluates current server-verified immutable facts without reading or
writing persistence. Its input port accepts an exact subject plus immutable assignment/publication
identity/version, an explicitly saved unlimited/finite limit and non-negative cooldown, entry
availability, complete start history and already authorized audited restoration facts. It accepts
neither client time nor a claimed remaining/used count. The facade samples the injected `Clock`
once; the pure domain calculation takes that instant and defensively copies evidence lists.

Every committed participant start consumes one allowance, including active, completed, expired,
abandoned and cancelled attempts. A classified technical failure before commit consumes none.
Pending, available or invalidated results do not refund a start. `StartFact.of` projects the existing
#527 lifecycle vocabulary: `SUBMITTED` is terminal before grading, while `CREATED` is not proof of
a committed start. `ResultFact.of` projects a real #603 automatic-result value without copying
scores or deciding the selected result. The wider terminal fact vocabulary does not implement or
activate expiry/cancellation writers.

The result contains only allow/deny, a bounded internal reason and, for cooldown denial only, the
next eligible UTC instant. Cooldown starts at the latest actual terminal instant, not result creation
or release; the exact deadline is eligible. For example, with three allowed starts, one committed
completion at 14:00 and a saved one-hour cooldown, 14:59:59 is denied until 15:00 and 15:00 is
allowed. An exhausted allowance does not promise future eligibility. A restoration reduces consumed
allowance but neither closes an active attempt nor removes cooldown. Duplicate/audit-replayed,
unscoped, future-dated or excessive restoration evidence is rejected, never silently clamped.

Missing access, unavailable/incomplete history, unresolved legacy classification, unknown versions,
unknown commit outcomes, contradictory scope/state/timestamps and arithmetic overflow fail closed.
An unavailable history is not an empty history. Diagnostic representations omit identity/audit data;
the outcome counter uses only bounded version/outcome/reason labels, and failed telemetry cannot
change a decision. No runtime route, saved policy format, public DTO, migration, transaction,
legacy writer or start orchestrator is changed. No JPA relationships are read, so this calculation
has no N+1 path.

`RetakeEligibilityTest`, `RetakeEligibilityBoundaryTest`, `RetakeEligibilityServiceTest` and
`RetakeEligibilityCompositionTest` cover decision tables, immutable evidence, scope/authority
negatives, server-clock boundaries, missing/unknown facts, restoration and telemetry failure.
Composition fixtures use real lifecycle/result value contracts; they do not prove durable starts,
concurrency, finality, issuance or a working facts reader. #549 owns actual transactional revalidation
and consumption with #600; #836 supplies real examination-finality/relative-window facts, #550
selected-result projection and #557 certificate issuance. Cached eligibility never grants online
or offline start authority; current facts and access must be revalidated at the actual boundary.

### Atomic canonical-start allowance (#549)

The internal `AttemptStartService` now applies D21/D22 in the existing #600 receipt transaction.
The authenticated user, current full-content access and current immutable publication are resolved
server-side. This remains an additive dark path: no public start operation, legacy attempt writer,
permission, participant DTO or OpenAPI group is switched. The current owner/full-editor boundary
can request typed author configuration; it is not a participant grant or a client-reported count.

`AttemptLimitPolicy` supports an explicit nonnegative fixed count (including zero), or unlimited,
and an explicit nonnegative cooldown. Unlimited/zero-cooldown retains the historical canonical
bytes, hashes, provenance and command fingerprint. Configured durations use exact integer seconds
and nanoseconds. No finite count, nonzero cooldown or automatic database retry is a new default.
The resolver requires author authority for limit overrides; forged participant provenance is rejected.

`attempt_allowance_scope` locks exactly authenticated user + immutable publication revision +
publication version until the shared transaction completes. It freezes that scope's authorized
limit/cooldown. A fresh key or different proposed configuration cannot raise the limit or remove
cooldown within that context. The row is a serialization/configuration guard, not a consumed-count
projection; unlimited has no separate counter. Its start-ID directory is updated atomically with
binding/trace/receipt writes. Current bulk point reads use the directory as an index, not as
proof of complete history. After validating the listed binding identities, a current authoritative
binding census must equal the directory length, including when the directory is empty. Missing
entries return ELIGIBILITY_UNAVAILABLE; the transaction does not repair either source of evidence.

The locking census runs before a rejecting decision, or after this command's binding/directory
writes and before receipt completion/commit. On that successful path no binding insert follows
the census: it cannot take a shared empty-range gap lock before independent first inserts in
REPEATABLE_READ. A mismatch rolls back every tentative start write, leaving the original binding,
lifecycle and malformed directory unchanged. A nonlocking count from an old RR snapshot is not
completeness evidence. SQL parameters remain batched without imposing an attempt quota; measured
multi-parent/history fixtures and independent-scope races cover the added census.

Current reads join durable `attempt_start_binding`, actual lifecycle, immutable policy and start
trace evidence in bulk. A committed start consumes one allowance even before grading. A real
terminal submission releases the active-attempt restriction but does not refund that consumption.
The latest terminal lifecycle instant determines cooldown; grading/release does not restart it.
One remaining attempt and two tabs produce one committed start; an exact retained-key retry returns
that same attempt, while a fresh competing key is denied. A reached write failure rolls back the
guard, binding, form, subject, lifecycle, trace and receipt together. Unknown commit outcomes retain
#599's reconciliation semantics; they never trigger a second start or legacy fallback.

V103 adds a durable publication-version binding so receipt cleanup cannot restore an allowance.
Its backfill copies only exact committed v1 START receipt metadata corroborated by immutable
form/publication/subject identity. It never infers target facts from legacy attempts or mutable
quiz settings. A pre-extension target root without durable context evidence is explicitly
unclassified and blocks new starts in the affected revision; unavailable history is not empty.
V103 records missing-context roots in the immutable `attempt_unclassified_publication` upgrade
classification; it is not a new runtime writer or automatic repair path. Existing historical
reads remain unchanged. Schema recovery after target writes is forward-fix,
without deleting retained history. The learner/publication context owns these new records; later
record-family erasure/retention work must preserve the same scoped evidence boundaries.

Internal failures distinguish active attempt, exhausted limit, cooldown (with safe next-eligible
instant), conflicting captured limits, closed entry and unknown/unavailable evidence. A future
canonical HTTP adapter must document and test its 409 conflict/eligibility, 429 cooldown and 422
invalid-configuration mappings, authentication/non-enumeration and RFC7807 schemas before exposure;
this increment adds no route and does not claim those future HTTP responses are activated.
Lock timeout remains IN_PROGRESS, deadlock RETRYABLE, and other storage failure is bounded and
sanitized. The allowance repository requires an active caller transaction explicitly and has no
transactional interceptor of its own. The owning service sanitizes JDBC failures before the first
transactional proxy can log them, including TRACE message text and nested exception diagnostics.
There is no hidden retry schedule. Existing bounded start/eligibility metrics contain
only version, strategy, outcome and reason values; identity and protected content are excluded.

The versioned `AttemptEntryReader` supplies current entry facts. Its publication implementation
uses the current publication/access already locked by #600. Contract fixtures for permitted,
closed and unknown entry prove gate consumption only. #836 owns actual examination finality and
its competing writer; #534/#668 own formal assignment composition, #557 certificate issuance.
Administrative allowance-adjustment commands, cancellation/expiry writers and their integrations
are not introduced here. The actual publication baseline uses real canonical writers and MySQL;
no mocked runtime writer is presented as formal/certificate integration proof.

---

## Grading

Grading is a separate domain from execution, even though execution policy determines when grading is triggered.

Approved v1 grading is binary all-or-nothing ([#675 A22](https://github.com/Gegcuk/QuizMaker/issues/675)); the baseline five-family binding belongs to #701. Exact earned/possible values and normalized integer basis points (`10000 = 100.00%`) follow [#612 D02](https://github.com/Gegcuk/QuizMaker/issues/612). The strategy catalogue below describes future extensions. Manual/rubric grading remains deferred by #675 R05.

### Candidate grading strategies

```text
BINARY
PARTIAL_CREDIT
NEGATIVE_MARKING
WEIGHTED
MANUAL
RUBRIC
CONFIDENCE_WEIGHTED
MASTERY
UNGRADED
```

### Grading configuration may include

- question weight;
- section weight;
- penalty for incorrect answer;
- penalty for hint use;
- penalty for retry;
- critical questions;
- total pass threshold;
- minimum section score;
- normalization rule;
- rounding policy;
- confidence weighting;
- manual grading requirement;
- mixed automatic and manual grading.

### Reproducibility

A grade decision must identify:

- question revision;
- response contract version;
- grading strategy version;
- participant response;
- configuration version;
- result;
- decision timestamp.

Historical answers must remain gradable after the current code or question draft changes.

---

## Manual Grading and Rubrics

### Rubric contract v1

[#559](https://github.com/Gegcuk/QuizMaker/issues/559) defines the internal rubric contract for
future publication [#636](https://github.com/Gegcuk/QuizMaker/issues/636). The `question.rubric` version
1 scoring reference requires a rubric with the exact bound response contract ID and version.
Automatic question revisions use their existing scoring contracts with no rubric. Runtime
resolution of executable scoring contracts remains with the existing question contract registry.

Weights and level awards use integer `QUESTION_MAX_BASIS_POINTS`. A rubric allocates exactly
10,000 basis points across its criteria. A criterion with weight 6,000 contributes up to 60% of
the question maximum. A level awarding 3,500 contributes 3.5 points on a ten-point question or
7 points on a twenty-point question. Each criterion can award its full weight. The internal
format bounds a rubric to 64 criteria and 32 levels per criterion.

Criterion IDs and level IDs are stable UUIDs, with each kind unique across the rubric. Canonical
UTF-8 JSON orders criteria and levels by their UUID text and uses alphabetical property order.
The stored format can be identified by the SHA-256 of those exact bytes. Validation rejects unknown
versions and incomplete, inconsistent or noncanonical evidence. Error paths identify fields
without including rubric values.

[#636](https://github.com/Gegcuk/QuizMaker/issues/636) provides a separate, online authoring
publication under `/api/v1/quizzes/{quizId}/questions/{questionId}/rubrics`. The active recorded
source owner must also own the quiz and hold both `QUIZ_UPDATE` and `QUESTION_UPDATE`. The author
selects an exact question revision from an ordinary quiz publication. The complete draft has an
optimistic version and explicitly selects a scoring contract. Publishing requires `question.rubric`
version 1 and the matching supported response version. The author-only fork preserves the
source question content and any media retained by its source publication.

One transaction creates the forked question revision and the one immutable publication of its
draft. The rubric publication references the stored canonical definition and SHA-256. Exact
replays recheck current ownership and permission and retain the original acknowledgement.
After saving another draft, the earlier rubric and fork remain available by their exact IDs.
The fork is not a quiz item or an executable contract binding. Ordinary publication pointers,
participant disclosure and binary grading remain governed by their existing paths. The
grader queue [#560](https://github.com/Gegcuk/QuizMaker/issues/560), grade decisions and
mixed-grading conformance retain their own delivery boundaries.

The migration appends evidence and performs no backfill. Draft and published evidence has no
cascade from a mutable authoring or user row. After publications exist, recover by forward fix
while preserving their version IDs and source relationships.

### Manual grading workflow

A separate internal transition contract belongs to [#618](https://github.com/Gegcuk/QuizMaker/issues/618).
Callers pass the existing `LifecycleState`, which carries both the attempt ID and its
execution/answer state. The contract checks that this ID matches the submission's attempt
before evaluating whether the attempt is submitted. Callers also provide trusted evidence
of required manual work and current result versions. The automatic-only result path keeps
its existing binary contract.

| Current phase | Event | Required evidence and next phase |
| --- | --- | --- |
| Not started | Begin | A submitted attempt with required manual decisions outstanding enters pending manual grading. |
| Pending manual | Finalize | All required current decisions and the first normalized result for this submission are present. Grading becomes complete. |
| Graded | Accept correction | An authorized, accepted immutable correction references the exact current result. The correction becomes pending and the current result reference is retained. |
| Correction pending | Apply correction | All required decisions are current and a new result for this submission explicitly supersedes the current result and names the pending correction. The new version becomes current. |

On 4 December 2026 the owner confirmed that a correction is eligible only after the first
final result. Unknown contract versions, invalid phase/event combinations, missing grade evidence,
foreign submissions and stale result references fail closed. Supersession uses exact immutable
result IDs and leaves prior evidence intact. The contract returns a transition decision without
writing state. Future writers own authorization, transactional revalidation, grade persistence,
idempotent command receipts, and release. This increment has no HTTP, schema or activation changes.

A submitted attempt may contain both automatic and manual items.

Manual grading should support:

- immutable revision-bound rubric;
- grader queue;
- explicit grader permission;
- item-level score;
- participant-visible feedback;
- private grader notes;
- idempotent decision submission;
- audit history;
- total-score recalculation;
- release re-evaluation.

An accepted grading decision should not be silently edited.

Correction should use explicit supersession:

```text
GradeDecision v1
    superseded by GradeDecision v2
```

Each decision records actor, time, reason, and previous decision reference.

Multi-grader moderation may be deferred, but the initial design must not store grading directly in a way that makes supersession impossible.

---

## Results

A result is a derived and versioned interpretation of eligible grades.

It may include:

- raw score;
- maximum score;
- percentage;
- pass/fail;
- section results;
- critical-question failure;
- mastery outcome;
- completion-only outcome for ungraded activities;
- selected attempt under best/latest rules.

A result must not be treated as automatically participant-visible.

### Terminal disclosure decision contract (#555)

`ResultDisclosureService` exposes the pure, versioned `ResultDisclosure` decision table.
Its trusted internal inputs describe current self-participant access, the captured category
allow-list, lifecycle, immutable result and committed release facts, review access and available
content. `Binding` compares bounded attempt/form/policy-snapshot/revision IDs and the already
verified policy hash; it never reads or hashes document content. The consumer must obtain
current `RESULT` access through #537 and read these facts in its own consistent transaction.
An `Access.VERIFIED` input is not a capability or an alternative authentication mechanism.

Every known category receives exactly one `ALLOW`, `DENY` or `PENDING` decision with a bounded
reason. Missing/denied/wrong-subject access wins before protected-context diagnostics. Unknown
context/policy/result/release versions, unknown category names, missing state and inconsistent
bindings fail closed. A terminal status alone grants nothing: an eligible category is pending
until its result and release are committed; revoked release denies it. Pending carries no data
and is never permitted by the projection helper.

`Policy.practice` adapts the existing saved #515/#516 policy without changing its schema or
canonical snapshot. The supported final practice categories are total score, question score,
correctness, correct answer, explanation, submitted answers and review. `PASS_FAIL` and a
separate `FEEDBACK` payload have no saved practice disclosure rule and are not inferred from
the existence of grading facts. R05's separate `Policy.formalDefault` permits only total score
and pass/fail; it does not select a release trigger or activate formal execution. Explicit
captured allow-lists are evaluated category by category. Permitting review never grants its
protected fields implicitly, and permitting a total never grants item details.

Current review-window/retention/revocation facts can withhold detailed review independently
of a released total. Unavailable authored content, such as an absent explanation, is denied
independently; it does not erase an otherwise permitted score. Personal-practice review has
no age cutoff in this evaluator, following the approved retained-history rule. D03's active
per-item feedback after immutable acceptance remains a separate #605 boundary; terminal
review decisions must not replace that feedback policy.

`Decisions.requested` is the contract adapter for legacy include flags and future projections:
it intersects requested categories with `ALLOW` only. Flags may hide authorized fields but
cannot reveal pending/denied ones. Later DTOs must omit disallowed fields structurally, rather
than send hidden values with a visibility flag. Cached/offline representations may consume
only already released categories and need their separately owned access/lifetime contracts;
this evaluator issues no offline grant. Existing HTTP envelopes, OpenAPI groups, legacy reads
and activation settings are unchanged.

`quizmaker.result.disclosure` counts category/outcome with bounded contract-version labels
(`1` or `unsupported`), never identities, content or input version values. Telemetry failure
does not affect decisions. The model performs no I/O, transactions, time lookup or writes;
there is no JPA relationship read or N+1 path. Unit evidence includes every explicit allow-list
combination, include-filter combinations, successful/denied controls, identity/version/binding
failures, pending/revoked release, current review restrictions and absent explanation. These
are decision-contract fixtures, not proof of real release persistence. #556 owns the actual
immediate-release transaction and participant/legacy-compatible projection; #633/#634 own
manual/scheduled writers, and #609 owns public activation.

The [22 October formal-assignment release decision](./decision-register.md#explicit-formal-result-release) requires an explicit supported release rule in the assignment's policy/settings before assignment publication. A rule already supplied by the selected policy needs no duplicate choice. If no valid unambiguous rule is resolved, require configuration before publication; do not silently choose manual release, a scheduled time, immediate release or the assignment close as a fallback. This is an assignment-publication requirement, not a new prerequisite for publishing ordinary quiz-content revisions.

Manual release retains A24's dedicated scoped authority. Scheduled release retains D37's exact persisted instant, time-zone/DST evidence and idempotent manual/scheduler race behavior. Use the approved override authority, retain the effective rule and provenance, and version supported later changes rather than rewriting released results. Result readiness and disclosure gates still apply: formal defaults expose TOTAL_SCORE/PASS_FAIL only, with other categories requiring explicit saved allowance. Preserve practice feedback, D38's explicit fixture and existing clients/legacy behavior until compatible activation.

The [22 October visible-score notification decision](./decision-register.md#visible-total-score-change-notification) requires participant notification for every actual correction to an already available total score, including increases/decreases that leave pass/fail and certificate eligibility unchanged. A 17/20 pass becoming an 18/20 pass qualifies without a minimum-delta threshold. Compare authorized before/after score values under the existing score contract; formatting/internal-only changes, unchanged visible totals and repeated handling of the same committed correction are not new score-change events.

Notification follows the durable correction/result transition under existing audit/outbox and idempotency contracts. Rollback produces no successful-change notification, and external delivery failure cannot undo the committed result. Notification is not a grant to hidden outcomes or private correction details and does not create a new retained-contact or deleted-account delivery policy. Initial release and hidden-score corrections are outside this score-change rule; [issued certificate revocation has its own approved event rule](./decision-register.md#issued-certificate-revocation-notification), while other category-only changes retain their scoped classification questions.

The [22 October channel decision](./decision-register.md#score-correction-notification-channels) makes in-app notification mandatory for these corrections. Email is an additional channel requiring the recipient's separate explicit opt-in and is off by default, including an absent preference. Email off does not suppress the in-app notification; email on does not replace it. Thus a 17/20 to 18/20 correction produces an in-app notification by default and also email when separately enabled. This category-specific decision does not change other platform emails or grant access/contact-retention rights. Email failure cannot undo the correction or remove the required in-app notification.

The [22 October email-content decision](./decision-register.md#score-correction-email-content) requires both the new total score and a link to the corresponding result: for example, “New score: 18/20” with a result link. The old score is not required by this choice. Bind the score to the committed result version represented by the notice; preserve existing access/release checks when following the link. An already delivered score copy cannot be revoked with application access, while the result page may show a newer authorized correction. This accepted consequence does not authorize hidden result details.

The [22 October consolidation decision](./decision-register.md#pending-score-correction-email-consolidation) combines pending emails for the same recipient/result and sends the latest committed eligible score with the result link. In-app notifications remain per actual change; immutable corrections and mandatory audit/outbox evidence are preserved. If 17/20 → 18/20 → 16/20 occurs before provider handoff, retain two in-app notices and consolidate the pending email to 16/20. Do not merge different results/recipients or let an older delayed event overwrite a newer pending version. Already handed-off messages cannot be assumed retractable; unknown handoff outcomes require an explicit delivery contract. Consolidation selects no extra waiting interval.

The [22 October daily retry decision](./decision-register.md#daily-score-correction-email-retries) requires one retry per day for the following seven days after an initial temporary sending failure, stopping after confirmed successful sending, exhaustion of the effective period or email opt-out cancellation. Without a new correction there are up to seven daily retries after the initial failure; repeated failures or event replays do not reset the period. Success means confirmed provider acceptance, not inbox delivery or reading. Keep delivery state durable, coordinate workers, preserve the approved latest-score consolidation and avoid resending already successful logical messages; uncertain outcomes need reconciliation rather than an assumed rejection. Email failure never undoes a committed result or removes in-app notices.

The [22 October extension decision](./decision-register.md#score-correction-retry-deadline-extension) gives a new actual score correction seven days from its authoritative committed time for active pending email retry work. Preserve the already scheduled next retry and daily cadence; no immediate extra send is introduced. A correction on day six moves the deadline from day seven to day thirteen, so seven is not a lifetime retry-count cap across distinct corrections. Use immutable correction identity/version/time; duplicate or older events, unchanged visible scores, processing delay by itself and repeated sending errors do not extend the deadline. Coordinate this with latest-score selection and dispatch, without losing newer corrections or assuming in-flight messages can be retracted.

The [22 October email opt-out decision](./decision-register.md#score-correction-email-opt-out-cancellation) cancels the recipient's still-pending score-correction emails, including consolidated and retry work. Re-enabling does not restore cancelled messages or restart their retry period. Preserve cancellation across off/on transitions, restarts and delayed/repeated events; a stale preference read or claimed retry must not bypass it. Each in-app notice and immutable result/correction/audit record remains. Already handed-off email cannot be assumed retractable; unknown outcomes require reconciliation. A genuinely new eligible correction after re-enabling can create new work under the existing rules.

The [22 October manual-attempt decision](./decision-register.md#single-manual-score-correction-email-attempt) allows an authorized operator one manual sending attempt after automatic retries are exhausted. The allowance is per logical exhausted delivery, not per operator/request; success or failure starts no new automatic cycle. Check current operator authority/scope, recipient eligibility, email opt-in and result access/release; send the latest eligible score and result link. The action cannot restore opt-out-cancelled messages, resend successful work or bypass an active/unknown sending outcome. Persist allowance, audit and dispatch intent consistently; repeated requests, concurrent operators or restarts must not create extra submissions. Preserve all immutable result/correction evidence and in-app notifications.

The [22 October operator-authority decision](./decision-register.md#platform-operator-manual-email-authority) initially limits the manual action to authorized platform operators with a dedicated permission within their assigned scope. Platform staff or generic administrator status alone is insufficient; organization representatives, teachers and quiz owners do not gain the action through those roles. Enforce authoritative principal, permission and resource/organization scope checks server-side, including revocation and missing-context denial. The permission does not itself grant access to scores, answers, contacts, grading or release. Preserve all manual-attempt limits and recipient protections; actual permission identifiers and integration with existing grants require implementation evidence.

The [22 October read-state decision](./decision-register.md#score-correction-notification-read-state) uses ordinary in-app read/unread status for score-correction notices, without separate participant acknowledgement. Notification creation and provider acceptance are not proof of reading. Maintain recipient-scoped state per logical notification, preserve it across duplicate processing and keep later corrections distinct. Corrected results take effect independently of reading; no new confirmation gate, reminder, email suppression or staff access is implied. Approved email delivery and immutable result/audit contracts remain intact.

The [22 October certificate-revocation decision](./decision-register.md#issued-certificate-revocation-notification) independently requires participant notification when an already issued certificate is actually revoked, even with an unchanged score. Preserve A26, the certificate's committed transition and immutable evidence; rollback produces no successful-revocation notice and delivery failure cannot restore validity. Duplicate handling does not create another logical revocation event, and simultaneous score correction must not hide the revocation fact. Existing recipient/privacy and account-deletion boundaries remain intact. Initial issuance, expiry and supersession are separate event classes; do not silently transfer score-only email preferences or message-consolidation rules. [Certificate-revocation channels are separately approved](./decision-register.md#certificate-revocation-notification-channels). Delivery implementation evidence remains in [R05](./open-questions.md#oq-r05), with shared retention in R03; [unknown acceptance blocks resending until clarified](./decision-register.md#unknown-notification-email-outcome), and the [N1–N8 notification choices are approved](./decision-register.md#notification-first-stage-batch).

The [22 October certificate-channel decision](./decision-register.md#certificate-revocation-notification-channels) makes in-app revocation notices mandatory and email additional, with its own explicit user opt-in, off by default. Keep certificate-revocation and score-correction email settings independent; neither an absent preference nor existing score/general email consent enables revocation email. Ivan can enable revocation emails while leaving score-correction emails off, with in-app notices still required for both eligible event categories. Preserve recipient/access/privacy boundaries and revocation effectiveness independently of delivery. [Separate score/revocation notifications are decided](./decision-register.md#separate-score-and-certificate-revocation-notices). [Revocation-email retry/cancellation/manual-attempt rules are decided](./decision-register.md#certificate-revocation-email-delivery). [Required revocation content is decided](./decision-register.md#certificate-revocation-notification-content); [predefined reasons are decided](./decision-register.md#predefined-certificate-revocation-reasons), and [unavailable-reason fallback is decided](./decision-register.md#unavailable-certificate-revocation-reason), and [separate later clarification is decided](./decision-register.md#certificate-revocation-reason-clarification), and [pending original cancellation is decided](./decision-register.md#pending-revocation-email-replaced-by-clarification), and [no resending during unknown acceptance is decided](./decision-register.md#unknown-notification-email-outcome); ordinary read-state integration remains preparation and the N1–N8 product choices are approved.

The [22 October notification-separation decision](./decision-register.md#separate-score-and-certificate-revocation-notices) keeps score-correction and certificate-revocation notices distinct even when one correction causes both. A visible 18/20 to 12/20 correction with certificate revocation requires two in-app notices. Both email preferences enabled means separate logical emails; only one enabled means only that category's email; with neither email preference enabled, both in-app notices remain required. Preserve consolidation within pending score-correction email, without merging it with or overwriting revocation messages. Deduplication and successful delivery of one category cannot suppress the other; immutable domain/audit evidence and recipient boundaries remain intact. [Revocation-email retry/cancellation/manual-attempt rules are decided](./decision-register.md#certificate-revocation-email-delivery); [required revocation content is decided](./decision-register.md#certificate-revocation-notification-content), and [predefined reasons are decided](./decision-register.md#predefined-certificate-revocation-reasons), and [unavailable-reason fallback is decided](./decision-register.md#unavailable-certificate-revocation-reason), and [separate later clarification is decided](./decision-register.md#certificate-revocation-reason-clarification), and [pending original cancellation is decided](./decision-register.md#pending-revocation-email-replaced-by-clarification), and [no resending during unknown acceptance is decided](./decision-register.md#unknown-notification-email-outcome); the N1–N8 choices are approved and delivery preparation stays scoped to R05.

The [22 October revocation-email delivery decision](./decision-register.md#certificate-revocation-email-delivery) applies daily retries for seven days after an initial temporary sending failure, cancellation of pending work when revocation email is disabled without restoration on re-enabling, and one manual attempt after automatic exhaustion by a platform operator with the dedicated in-scope permission. A score correction does not extend the revocation email's deadline; duplicate events, failures and restarts do not reset it. Maintain separate category preferences and delivery state, stop on confirmed provider acceptance, reconcile uncertain outcomes and preserve the one-attempt allowance across competing operators. Manual sending cannot restore cancelled or successful work or start a new cycle. In-app notices and certificate validity remain independent of email delivery; [required content is decided](./decision-register.md#certificate-revocation-notification-content), and [predefined reasons are decided](./decision-register.md#predefined-certificate-revocation-reasons); [unavailable-reason fallback is decided](./decision-register.md#unavailable-certificate-revocation-reason), and [separate later clarification is decided](./decision-register.md#certificate-revocation-reason-clarification), and [pending original cancellation is decided](./decision-register.md#pending-revocation-email-replaced-by-clarification), and [no resending during unknown acceptance is decided](./decision-register.md#unknown-notification-email-outcome); the N1–N8 choices are approved, with implementation preparation in R05.

The [22 October revocation-content decision](./decision-register.md#certificate-revocation-notification-content) requires the affected certificate identifier, revocation fact, concise participant-facing reason and associated result link in both the in-app notice and enabled email. Exclude internal comments and hidden/private/cross-participant data; keep all content associated with the same committed revocation across delayed delivery and retries. The result link retains current authorization/release checks, while A26's public verification remains minimal without the reason. For example, “Certificate #123 was revoked: after recalculation, the result no longer meets the issuance requirements,” with a result link. Separate score-email content and delivery contracts remain intact. [Initial reasons use predefined wording without free text](./decision-register.md#predefined-certificate-revocation-reasons). [Unavailable reason wording has an approved fallback](./decision-register.md#unavailable-certificate-revocation-reason). [Separate later clarification is decided](./decision-register.md#certificate-revocation-reason-clarification). [Pending original cancellation is decided](./decision-register.md#pending-revocation-email-replaced-by-clarification). [No resending during unknown acceptance is decided](./decision-register.md#unknown-notification-email-outcome). Catalog/mapping and provider integration evidence remain preparation; the N1–N8 choices are approved, with implementation preparation in R05.

The [22 October predefined-reason decision](./decision-register.md#predefined-certificate-revocation-reasons) initially permits only prepared participant-facing wording tied to the supported, verified revocation ground. Automatic revocations map the actual cause, and authorized human actions use the applicable supported reason. No free-text explanation, supplement, arbitrary label/template parameter or generated per-event narrative may bypass this constraint. Internal audit/correction comments remain separate under their existing access rules. Reason mapping adds neither new revocation grounds nor authority, and manual-email permission does not grant reason-authoring powers. Prepare supported reason mappings and fixtures; a missing mapping is not permission to invent a cause or apply an unrelated phrase. For an eligible valid committed revocation with unavailable wording, use the [approved fallback without holding notification](./decision-register.md#unavailable-certificate-revocation-reason); [separate later clarification is decided](./decision-register.md#certificate-revocation-reason-clarification), and [pending original cancellation is decided](./decision-register.md#pending-revocation-email-replaced-by-clarification), and [no resending during unknown acceptance is decided](./decision-register.md#unknown-notification-email-outcome); the N1–N8 choices are approved, with implementation preparation in R05.

The [22 October unavailable-reason decision](./decision-register.md#unavailable-certificate-revocation-reason) requires notifying an eligible valid committed revocation without a hold for missing reason wording. Both the in-app notice and enabled email include the certificate identifier, revocation fact, exact prepared text “Причина отзыва сейчас недоступна” and associated result link. This is the explicit exception to the actual-reason requirement; use the applicable predefined reason when available. Preserve the stored cause and immutable evidence, recipient/access/privacy boundaries, asynchronous delivery and approved retry/cancellation/manual-attempt rules. The fallback neither authorizes an invalid revocation nor guesses a cause or restores validity. Public verification remains minimal. [Later verified reason availability requires a separate clarification](./decision-register.md#certificate-revocation-reason-clarification); [pending original cancellation is decided](./decision-register.md#pending-revocation-email-replaced-by-clarification), and [no resending during unknown acceptance is decided](./decision-register.md#unknown-notification-email-outcome); the N1–N8 choices are approved, with implementation preparation in R05.

The [22 October reason-clarification decision](./decision-register.md#certificate-revocation-reason-clarification) requires a distinct in-app notice when a previously unavailable reason becomes verified and available, plus a separate email when revocation email is currently enabled and the recipient remains eligible. The authorized result view can show the verified predefined reason. Preserve the original notification/content/read state and immutable revocation evidence; clarification changes neither certificate validity nor score. Use a distinct logical clarification delivery under the approved seven-day temporary-failure retries, category opt-out cancellation and one scoped manual attempt after exhaustion. Replays do not create new notices/allowances, and the clarification cannot restart or restore original delivery work. [Cancel an unaccepted pending original in favor of the complete clarification](./decision-register.md#pending-revocation-email-replaced-by-clarification), while preserving original content and history. Accepted original email remains sent; unknown acceptance requires reconciliation.

The [22 October pending-original decision](./decision-register.md#pending-revocation-email-replaced-by-clarification) cancels the original unavailable-reason email when provider non-acceptance is established and sends only the complete clarification email under its existing rules. Preserve both in-app notices, original content and delivery history; cancellation stops old initial/retry submissions and cannot be bypassed by a stale worker or replay. The clarification retains its own bounded delivery state and current preference/access checks. Coordinate cancellation with handoff: already accepted email cannot be recalled, and an unresolved outcome is not proof of non-acceptance. This changes no certificate validity or reason and does not merge score and certificate emails. [An outcome still unknown after checks blocks resending until clarified](./decision-register.md#unknown-notification-email-outcome); the N1–N8 choices are approved, with implementation preparation in R05.

The [22 October unknown-outcome decision](./decision-register.md#unknown-notification-email-outcome) prohibits additional automatic or manual submission of the same result-notification email while provider acceptance remains unknown after available checks. Keep the in-app notice, original delivery evidence and actual uncertain status; do not infer success or failure from elapsed time. Later authoritative evidence applies the existing success/failure, opt-in/access, cancellation and retry/manual-limit contracts without resetting periods or restoring cancelled work. Independent genuine new events retain their own eligibility. This applies to score corrections, certificate revocations and reason clarifications, not unrelated authentication/security email. The [N1–N8 product decisions](./decision-register.md#notification-first-stage-batch) are approved; provider integration, ordinary read-state mapping, race handling and tests are engineering preparation, while the approved Q12 notification-retention class mapping stays in R03.

The [22 October first-stage notification batch](./decision-register.md#notification-first-stage-batch) approves in-app notices for first result availability, certificate issuance/replacement and visible validity/pass-fail changes, without new email categories. Ordinary expiry only changes displayed validity. Existing scoped correction/revocation actors may correct a published reason through a new audited version and the existing clarification-notice scheme. Permanent email failure ends that delivery; access loss cancels unsent work without restoration on access return; enabling email sends no historical backfill. Existing operator diagnostics suffice, without a new incident workflow/digest/SLA. Preserve all earlier score/revocation channel, cancellation, unknown-outcome, immutable-history and access contracts. Q12 now supplies the shared retention periods; class/cleanup mapping remains in R03 and delivery evidence in R05.

### Immediate practice release (#556)

`ImmediateResultReleaseService.release(submissionId)` is an internal command for an already
committed #603 automatic result under `FREE_PRACTICE/v1`. It neither grades an attempt nor
selects a retry budget, schedules work or exposes a release endpoint. The retained finalization
intent serializes this command with finalization and other identical release requests.
The command verifies the captured submission, form, revision, policy hash and result binding.
Missing result facts remain `NOT_READY`; unsupported or inconsistent facts fail closed.
The command requires an ordinary practice attempt. A retained assignment-start binding excludes
the practice release before it can write or replay a publication, even when no release row exists.
An assignment needs committed release evidence from its configured rule.

This `REQUIRES_NEW` publication transaction explicitly uses `READ_COMMITTED`, as do the other
v2 command/read owners after #905. Two different
results may both be absent from the release index; their locking reads must not acquire shared
`REPEATABLE_READ` gap locks that deadlock at insertion. The retained intent still serializes
requests for the same submission. Server defaults and the suspended caller keep their isolation;
v2 participant reads own/join RC. Regression coverage synchronizes different submissions after
their missing-row reads, requires both publications and exactly one event per result, and checks
that an older RR caller retains its snapshot while the release commits independently. A v2
view in that caller rejects; a fresh view sees the committed publication after caller rollback.

One insert-only `attempt_result_release` row and one `RESULT_RELEASED` trace event commit in
the same transaction. The unique result binding is the durable receipt; it does not depend
on expiring client-command receipts. Its schema version is `1`, and its timestamp uses the
injected clock and database microsecond precision. Concurrent callers converge on the same
identity. After an uncertain commit response, retry the same submission ID to reconcile the
stored outcome. No automatic retry count or recovery policy is introduced. The release row
references its result and trace evidence; future governance cleanup must account for those
references within #699's record-family implementation. This increment adds no cleanup or
retention policy and does not backfill legacy attempts.

`ParticipantResultService` rechecks current `RESULT` access inside the participant projection
transaction, then uses #555 with matching committed release evidence. A submitted status or
calculated grade alone grants no protected category. `ParticipantAttemptView.result` is absent
until publication commits. Once released, each nested field is independently omitted unless
authorized. Practice exposes its captured total, item scores, correctness, submitted answers,
answer key, authored explanations and review availability; it does not infer `PASS_FAIL` or
a separate `FEEDBACK` payload. Missing explanations stay absent. An unanswered item has
`responseState=UNANSWERED`, no submitted answer and no correctness boolean, while its zero
points retain #603's denominator semantics.

Released answer payloads are named typed unions: `OPTIONS`, `ORDERED_ITEMS`, `BOOLEAN` and
`GAPS`. Option/item UUIDs come from the original frozen revision, matching the saved form's
display identifiers. Authoring source keys and display indexes are not response authority.
No current mutable authoring content or scoring recalculation is used by the projection.

With the participant-view flag enabled, `GET /api/v2/attempts/{attemptId}/review`
and `/answer-key` return the concrete target `ParticipantAttemptView`. Their v1 equivalents
always use the legacy service and its `AttemptReviewDto` envelope and error behavior.
Target review requires committed release and current RESULT access; include flags only
narrow permitted fields. Target IDs are never converted to legacy attempts.

Public start/answer/complete activation remains #609. Manual/scheduled release, corrections,
certificates, #837 notification events and #800 delivery remain separate integrations. This
command's trace event is not proof of notification production or delivery. Real media adapters
remain required before media-dependent target paths activate; this increment does not turn
the existing text-only adapter into evidence of image availability or temporary storage loss.

`ImmediateResultReleaseMySqlIntegrationTest` composes real publication, contract binding,
start, accepted responses, terminal submission, grading, release and HTTP participant reads.
Only external image storage and the unused legacy fallback collaborator are test doubles.
It checks concurrent successes, reached-write rollback, lost acknowledgement/recreation,
read-versus-commit/rollback, authorization, include flags and bounded SQL through serialization.
The three-parent fixture uses 117 queries for both 1 and 20 items per attempt. The local
`PracticeReviewProjectorTest` separately composes #555's real decision table and the projector
for category isolation; its decision fixtures do not prove a future runtime policy writer.

### Immutable release-configuration publication (#697)

`ReleaseConfigurationService` publishes prospective, revision-bound formal release rules. It
does not open a participant result. The author endpoints under
`/api/v1/quizzes/{quizId}/revisions/{revisionId}/release-configurations` belong to `quizzes` and
are absent unless `quizmaker.results.release-configuration-enabled=true`. POST publishes,
POST `/preview` validates without writes, GET reads the current authoring pointer, and GET
`/{configurationId}` reads a captured version. These additive JSON contracts require current
`QUIZ_UPDATE` plus ownership or the established moderation exception; publishing for a PUBLIC
quiz retains the moderator requirement. Identical retries recheck that authority. They confer
no assignment/organization manual-release permission.

Formal triggers must be explicit: IMMEDIATE alone, MANUAL, SCHEDULED, or MANUAL plus SCHEDULED.
The latter retains D37's first-valid-committed-release rule for future executors. Missing/null
categories map to R05's `{TOTAL_SCORE,PASS_FAIL}`; an explicit empty set grants nothing. Other
categories require explicit entries. Manual rules capture the requirement for a dedicated
assignment-and-organization-scoped permission, not an actor grant. The v1 notification boundary
requires durable post-commit outcome events; event production/delivery remains #837/#800.
The pure practice adapter reuses `ResultDisclosure.Policy.practice` exactly, including its
absence of a separate PASS_FAIL grant, without changing existing policy bytes or routes.

Publication resolves IANA local time once, retaining local time, zone, selected offset and UTC
instant at microsecond precision. Gaps reject; overlaps require an explicit valid occurrence.
No new future-time requirement is inferred. Reads verify captured arithmetic and canonical
metadata/hash, never reinterpret the instant using process timezone or current tzdb rules.
Only bounded configuration metadata enters the digest; no document/question content is read.

V115 adds immutable versions, per-quiz/revision authoring heads and actor-scoped command
receipts. A publication serializes on its own quiz's existing author row, checks expectedVersion,
and commits version/head/receipt together in RC. Identical effective-rule publication at the
current version reuses that version; exact command replay returns its original acknowledgement
after later publications. Changed command input or a stale fresh publication conflicts. A
compatible outer RC transaction owns final commit/rollback; incompatible callers reject before
work. Update triggers protect versions/receipts and composite foreign keys preserve binding
scope. There is no historical backfill, cascade, cleanup or destructive downgrade. Retain
protected references under their owning retention policy; after writes use additive forward fixes.

Consumers capture the configuration ID. `ReleaseConfigurationReader` reads that exact reference
in a caller-owned RC transaction, scoped to the immutable content owner/quiz/revision, with one
metadata SELECT. Its caller must independently establish current participant/assignment access
and release authority; the reader is not a credential or a replacement for #555. No JPA graph
or relationship-backed list is introduced. Source revision metadata in local configuration
tests does not prove an actual attempt binding or release. #633/#634 execute release, #668
proves the formal composition, and #836/#557 consume it for finality/issuance. Their activation
requires their real integrations; existing practice and participant HTTP responses remain intact.

Failures return bounded `RELEASE_CONFIGURATION_*` ProblemDetail codes: 400 malformed/invalid
input, 401 unauthenticated, non-enumerating 404 unavailable authority/reference, 409 stale or
conflicting command, 422 invalid schedule/unsupported version, 500 corrupt saved evidence, and
503 unavailable storage or unknown commit. Reconcile unknown outcomes with the same command.
Responses use no-store. Operation/version/outcome metrics carry no identities or raw input;
bounded failure logs preserve reasons without exception diagnostics or private input, and
publication receipts retain the exact local actor/command/version evidence. Alerting/escalation
for storage or unknown-commit outcomes belongs to the result-operation owner; this increment
adds no arbitrary lag threshold or runtime polling/retry policy. Offline mutation is unsupported.
The success metric describes boundary execution; a participating return remains provisional
until its caller commits. MySQL DDL is not an atomic multi-statement transaction: a failed V115
stops startup and requires inspection of actual DDL/Flyway state before explicit recovery.

### Internal manual result release (#633)

The command accepts a submission ID, the expected immutable result ID, and an actor-scoped command
ID. It resolves the active actor from authentication and the organization and assignment from the
attempt's retained assignment-version binding. A configured context must resolve the current
dedicated grant for that exact assignment and organization and protect the grant through commit.
Absence of authority and an unknown target produce the same denial. A new release uses the exact
captured MANUAL-only configuration through the bound #697 reader. The current authoring head
cannot change its category allow-list. Scheduled-only and dual-trigger rules have their own
integration boundaries.

The command owns or joins a writable READ COMMITTED transaction. The same finalization-intent and
lifecycle locks used by other release commands serialize competing transitions. The release, trace,
V180 receipt, and local `RELEASE_RESULT` audit evidence commit together. Exact replay rechecks current
authority and reconstructs the same release from retained evidence. After authorization, reusing a
committed command ID with changed inputs conflicts before checking grading readiness. A fresh
command checks the receipt again after taking the submission lock to resolve a concurrent commit.
A failure before commit leaves the result hidden. A failure to deliver the committed audit record
leaves it queued for audit export. The source policy supplies the audit retention cutoff.

The participant projection resolves the rule from the receipt before applying #555. A practice
release row without matching formal release evidence leaves an assignment result hidden.
The default formal rule permits `TOTAL_SCORE` and `PASS_FAIL`. Per-question review stays withheld
pending its formal review-window integration. The current compatible HTTP DTO can render the total score.
The internal disclosure decision separately evaluates `PASS_FAIL`.

Public activation requires a production source for the scoped grant and the rule captured by
formal assignment publication/start, plus end-to-end evidence for that path. Until those are
available, the command fails closed. The MySQL composition uses fixture bindings for these two
inputs and the actual grading, release, receipt, trace, disclosure and audit transactions. Retain
V180 receipts on application rollback. Manual release evidence requires a forward fix after writes.


### Result visibility

Candidate scopes:

```text
PARTICIPANT_ONLY
AUTHOR_ONLY
PARTICIPANT_AND_AUTHOR
ASSIGNMENT_MANAGER
TEAM
COHORT
PUBLIC_LEADERBOARD
```

### Review content

Candidate content:

```text
SUBMITTED_ANSWERS
CORRECTNESS
QUESTION_SCORES
CORRECT_ANSWERS
EXPLANATIONS
HINTS
RUBRICS
GRADER_COMMENTS
COHORT_STATISTICS
```

### Review rules

Review may be:

- delayed;
- time limited;
- manually released;
- revoked;
- limited to incorrect questions;
- available without correct answers;
- available only after passing;
- disabled permanently.

Review uses the original attempt form and original display order.

For a completed attempt whose original form and result remain intact, [temporary image unavailability](./decision-register.md#completed-review-unavailable-image) is represented explicitly at the affected review item while otherwise permitted available content remains readable. Do not substitute an image, hide the affected question, change an answer/score or bypass release/access checks. A later authorized read can render the same bound image when it is available; exact availability transport/rendering remains implementation work. This tolerance does not apply to corrupt/missing authoritative form evidence or uncertain authorization.

[#675 A25](https://github.com/Gegcuk/QuizMaker/issues/675) approves practice review while account/result evidence is retained, and a formal window of 30 days by default within 1–365 days. The [22 October initial-retention refinement](./decision-register.md#initial-practice-history-retention) resolves the personal-practice conflict with [#664 A27/A28/R03](https://github.com/Gegcuk/QuizMaker/issues/664): initially retain personal-practice attempts/forms/answers/results and the immutable references needed for full review without scheduled age-based deletion or irreversible anonymization. Its previous twelve-month detail/answer and twenty-four-month result limits do not cause a result-only transition or removal in this phase. Every review still checks saved release, authority and revocation and uses original evidence.

Revisit this initial policy explicitly if measured storage/cost or performance raises concerns. Investigate query plans, indexes, table/media growth and backup/restore costs; access-preserving archival may address storage pressure. None of those signals automatically authorizes deletion or selects a threshold. At month thirteen or twenty-five, a personal-practice result and its authorized full review therefore remain available unless a separate applicable lifecycle rule intervenes.

This scoped decision does not change formal-assignment review/retention, technical/security metadata or temporary-record policies. Keeping evidence initially is not a decision to ignore deletion requests or to retain every record class indefinitely.

The [22 October account-deletion decision](./decision-register.md#account-deletion-history-scope) deletes the account holder's personal training history, including personal forms, answers and results, rather than retaining an anonymized training archive. Non-training attempts/results and their required evidence are preserved from that deletion. This does not reset their separate retention periods or extend review/release rights. Classify history using authoritative saved purpose and launch context; neither a missing timer nor a legacy mode proves personal practice. Historical records with insufficient classification evidence require a verified migration/deletion contract before destructive cleanup.

[Q37](./decision-register.md#preparation-batch-approved) permits unambiguously authorized parts of account/history erasure to proceed while disputed historical records remain protected pending classification, with honest incomplete progress. Do not block all proven personal-history erasure because some records lack purpose evidence, and do not guess or falsely declare full completion. Ownerless-document classification and backup replay retain their separate contracts; [Q69–Q71](./decision-register.md#historical-original-erasure-approved) now define exceptional historical-original erasure, preservation-conflict resolution and the working-storage deletion target.

The [retention and erasure matrix](retention-and-erasure.md#retention-matrix) applies these rules to individual records. For example, Anna takes an untimed exam using the same revision as her personal practice. Erasing her practice leaves the exam under its own retention rules. The shared revision must remain available to interpret the exam, even when an unrelated command receipt has expired. The [decision examples](retention-and-erasure.md#decision-examples) also cover an active attempt and disputed history.

[Q57](./decision-register.md#exceptional-material-display-authority) establishes dedicated scoped platform-operator authority for exceptional display restrictions. [Q63–Q66](./decision-register.md#exceptional-material-and-backup-lifecycle) now select the initial confirmed grounds, verified lifting, and separate physical-erasure controls: one authorized operator, an admissibility check, a preview of affected material/dependencies, explicit confirmation and recorded reason/outcome. Display permission alone is insufficient; no second operator is mandatory. [Q69/Q70](./decision-register.md#historical-original-erasure-approved) permit exceptional erasure despite historical references for confirmed disclosure of others' personal data or secrets; use-right grounds must cover retaining the original, not merely its display. A preservation conflict keeps erasure pending until explicit recorded resolution: retain, release or narrow the hold. The same operator may act with both required grants; destruction permission does not automatically override preservation. Conflicting external mandatory requirements are not resolved by an invented application priority.

[Q71](./decision-register.md#working-storage-erasure-target) targets erasure from working storage within 24 hours after final exceptional-erasure authorization with scope/obstacles resolved, or after a confirmed personal-training-history request and its existing prerequisites, including ending a selected active training attempt. There is no additional cancellation grace period or new fixed operator-review SLA. Q37's independently authorized parts proceed while disputed records remain pending. Persist scope/timing across retries; incomplete or overdue erasure must not be reported as completed. Validate this target against the actual installation before activation.

An uploaded source document and a delivered examination stimulus may have different dependencies. Prove whether deleting a source PDF preserves independently retained delivered content; do not infer a blanket deletion permission. Exceptional erasure of a delivered image may permanently prevent full reconstruction. Cover affected managed copies/representations within the verified scope and current authority; retain independently permitted identities, relationships and result facts plus bounded deletion evidence. Never replace historical content with a current image, copy erased sensitive content into audit, or cascade erasure into unrelated answers/results. Q36's partial review marker, Q27's confirmed irrecoverable ungradable active-attempt cancellation and existing correction/certificate rules retain their distinct triggers. Erasure alone does not change grades, revoke certificates, extend clocks or grant retakes.

For data authorized and erased from working storage at time T, Q65 permits isolated old backups to expire without immediate rewriting but requires the erased data to disappear from them by T plus 30 days. Replay applicable deletions before opening restored user access, exclude erased data from subsequent usable backups and report backup erasure as pending until complete. A restore/rebackup does not restart the deadline. Verify actual DB/object/backup coverage; do not treat the 30-day bound as permission to retain live deleted history or erase unrelated formal/shared evidence. For example, hiding a telephone-list image under Q36 is not proof that its originals/backups have been erased.

Account deletion must not cascade into another participant's history or shared immutable content/media needed by retained evidence. For example, deleting personal practice on a quiz must preserve an exam result and the same revision needed to interpret it. The [minimal retained-identity decision](./decision-register.md#retained-non-training-identity) keeps that non-training result attributable, with identity visible only to users with current access rights. Recheck result/identity authority and applicable resource, organization and disclosure boundaries on each read, including newly served reports/exports/cached responses. A teacher who loses those rights can no longer retrieve the retained identity; having taught the participant previously is insufficient.

The retained identity consists of the assignment's participant name/designation and participant identifier, with no contact data. Account deletion alone [does not revoke already issued non-training certificates](./decision-register.md#certificate-validity-after-account-deletion) or [disable their existing public verification links](./decision-register.md#certificate-verification-after-account-deletion). [Q03/Q07–Q12](./decision-register.md#quiz-certificate-batch-approved) fix the identity snapshot at attempt start with authorized versioned correction, permit separate selected/all personal-training history deletion, scope holds to the deployment's platform operator, initially disallow organization retention overrides, and archive organizations on closure under existing rights/retention. Notification history follows the related result/certificate lifetime; detailed technical delivery traces last 90 days after completion, while minimal safe cancellation/deduplication/unknown-outcome facts and mandatory audit keep their distinct purposes. Contacts of deleted accounts are not retained. Retaining identity does not authorize copying a profile, rewriting submitted answers, restoring account access or making identity public. Historical classification, exceptional shared-content erasure, backup/concurrent-write handling and class/cleanup evidence remain [R03 preparation/questions](./open-questions.md#oq-r03).

---

## Teacher Reporting

The [reporting v1 contract](results-reporting.md) defines who can see each field,
how to count retakes and cancellations, and which small cells to suppress. Its
[executable examples](results-reporting.md#executable-examples) cover REPORTS-01
through REPORTS-06 and CSV-01 through CSV-04. The current quiz summary counts
attempts. Assignment reporting needs the historical roster, one selected result
per participant and an independent check of official release.

The assignment and reporting model should eventually support:

- participant status;
- not started / in progress / submitted;
- remaining time where appropriate;
- grading pending;
- result released;
- selected result;
- section performance;
- question-level aggregate performance;
- completion rate;
- score distribution;
- manually graded work queue;
- form composition metadata;
- audit access for disputes.

Reporting must distinguish:

- assignment-level facts;
- attempt-level facts;
- result-selection projections;
- learning analytics;
- legacy analytics.

Participant answers and identities must not be exposed through aggregate endpoints unless authorization and privacy rules permit it.

[#679 A32/D35](https://github.com/Gegcuk/QuizMaker/issues/679) requires at least five eligible distinct participants for public/cohort aggregate cells, with explicit suppression and protection against complementary-cell inference. A participant's own authorized result does not depend on that cohort threshold. Reporting requires the dedicated permission in the exact assignment/organization scope; quiz ownership alone is insufficient.

[Q24/Q25](./decision-register.md#quiz-certificate-batch-approved) approve separately authorized individual teacher summaries of released identity/status/result without raw answers, and bounded aggregate CSV export with its own permission and the same k=5/complementary-cell and current-access checks. Individual summaries do not authorize individual-row or raw-answer export. [Q23](./decision-register.md#best-result-and-risk-retake) supplies BEST_VALID and informed risk-retake selection; [Q33](./decision-register.md#quiz-certificate-followup-approved) separates success among completed, completion among assigned and success among assigned. For 100 assigned, 60 completed and 45 passed these are 75%, 60%, 45%.

[Q45–Q48](./decision-register.md#preparation-batch-approved) refine those reports: technical cancellation without an eligible result remains in the assigned base, separately labelled and not counted as failed; a cancelled retake does not erase a valid prior selected result. Historical periods retain their actual assignment/roster history despite later membership changes. Interim statistics may show the eligible released subset with explicit coverage: 30 successful among 40 released out of 60 completed is 75% among released, not an unlabeled final success rate for all 60. Privacy applies to coverage as well as grades. Initially reject oversized foreground aggregate CSV and request narrower filters; no silent truncation or background large-export feature. [Q56](./decision-register.md#late-technical-risk-invalidation) supplies the selected result after later technical invalidation of a released risk retake; reports must use that versioned selection and its ordinary release/eligibility rules. [Q68](./decision-register.md#aggregate-csv-first-stage-limits) sets the first aggregate CSV target to at most 10,000 rows and at most 10 MiB (10,485,760 bytes), both applying. A 12,000-row, 8-MiB report requires narrower filters under Q48. Define counting/encoding and cancellation precisely and validate query, memory and concurrent-load behavior before claiming support; do not silently lower the selected target or truncate output. Query/form equivalence, eligibility, correction/selection races and empty denominators remain preparation.

---

## Certificates

Certificate-bearing examinations have configured finite submission/attempt bounds and a finite attempt allowance, **one attempt by default**. The [Q29 owner refinement](./decision-register.md#certificate-after-examination-finality) selects **immediate issuance after an eligible successful final outcome by default**, with explicit deferred result/certificate conditions. Certificates still require examination finality and an eligible released result; ordinary continuation must not cause provisional issuance followed by revocation.

Model completion opportunity, result release and certificate release separately. A one-attempt result may await the configured deadline or responsible-person approval. Multiple attempts may share a finite submission window measured from the first start; later starts do not restart it. A certificate may be issued after success, approval or the configured certificate-release date/deadline. A delayed certificate does not extend the answer window, and approval does not introduce manual grading. No numerical duration is selected; saved configuration carries the applicable defaults and explicit release rules. Existing untimed training and legacy APIs keep their approved compatibility boundaries.

[Q42–Q44](./decision-register.md#preparation-batch-approved) make completion and issuance behavior creator-configurable when the certificate-bearing quiz is created, captured in its immutable execution/assignment configuration. Support automatic finalization on eligible success and an explicit learner-choice mode to finalize or keep improving within saved limits. Continuing never issues a provisional certificate. Configured mandatory release conditions compose with AND: an approval on Thursday plus release not before Friday permits issuance no earlier than Friday; approval only on Monday delays it until Monday. When issuance awaits the submission deadline, a passing result alone does not close otherwise eligible improvement attempts under the chosen completion mode. Keep the existing one-attempt/immediate-success default; do not infer a universal multi-attempt mode.

For example, a successful single attempt with immediately available result produces its certificate immediately. In a three-attempt automatic-success configuration, passing the second closes the exam; in a learner-choice configuration, the participant can finalize or use the last opportunity before issuance. A seven-day first-start window is only an illustration, not a default. Date/approval gates do not grant continuation beyond the saved window. Finalization, active/new starts, approval tied to a result version, extensions and issuance need [concurrency/conformance preparation](./open-questions.md#prepared-p1). Actual correction/invalidation still follows A26.

Certificate issuance must be:

- idempotent;
- based on an immutable result reference;
- attributable to a policy version;
- auditable;
- revocable or invalidatable through an explicit lifecycle if corrections are supported.

A certificate must not be issued for:

- pending manual grading;
- unreleased results;
- invalidated results;
- ungraded activities;
- attempts that fail certificate policy.

Public verification, if introduced, follows [A26](./decision-register.md#a26): only the current minimal validity state is disclosed, without private correction details. Its capability is separate from assignment access, attempt execution and private result review.

The [22 October owner decision](./decision-register.md#certificate-validity-after-account-deletion) preserves already issued non-training certificates from revocation merely because the participant deletes their account. The existing certificate/result/policy binding and required verification evidence survive that account cleanup. Existing expiry and A26 correction/invalidation/idempotent replacement rules still apply; deletion does not reissue a certificate, reset expiry or reactivate an expired/revoked/superseded certificate. For example, deleting an account in October does not change an issued certificate's 31 December expiry or protect it from a later result invalidation.

The existing R03 minimal verification-record retention baseline remains while valid and twelve months after expiry/revocation/supersession; this does not extend all detailed attempt/answer retention. The separate [22 October verification-link decision](./decision-register.md#certificate-verification-after-account-deletion) preserves previously issued public certificate-verification links from disablement merely on account deletion. Their own scope, expiry and revocation rules remain unchanged; expired/revoked verification access is not restored and need not depend on the holder retaining a login account. Preserve its scoped binding and minimal evidence through account cleanup without retaining unrelated account credentials or capabilities.

A usable verification link returns the current minimal certificate state, including an expired/revoked/superseded state where applicable; it does not guarantee that the certificate is still valid. Neither the link nor preserved certificate validity grants public access to the retained participant identity, full result, answers or private correction history. For example, an employer using the original QR after the holder deletes the account can still check the certificate under the link's existing rules, but receives its current status rather than a stale pre-deletion assertion.

---

## Ungraded and Self-Assessment Activities

Approved D23/D24/R14 distinguish participation from assessment. Initial ungraded v1 supports
non-scoring responses and explicit completion, without score, correctness, pass/fail, ranking,
certificate or confidence/self-rating fields. Reflection and surveys do not become an assessment
with a zero score. Self-rating and mixed graded/ungraded sections are future capabilities, not
part of this initial contract or evidence of an enabled participant flow.

### Internal activity contract (#566)

`ActivityContract` defines separate version-1 `GradedPolicy` / `UngradedPolicy` and outcome
variants. The graded wrappers retain the existing `ResolvedAttemptPolicy` and `AutomaticResult`
unchanged, including a genuine zero score and the original pass calculation. Ungraded variants
have no nullable assessment slots, scorer, answer payload or release authority.

`UngradedPolicy` explicitly selects `RETAIN_IMMUTABLE_RESPONSES` (D23's ordinary retained-response
mode) or `COMPLETION_ONLY_NO_RESPONSE_RETENTION`. The latter requires the start owner to prove
that the participant saw the privacy notice before starting. `StartFacts` is a trusted server
fact, not a client credential or substitute for that integration. This contract changes no
retention period and performs no response storage, erasure or feedback delivery.

Before start the future writer binds immutable form membership and each item's required/optional
participation flag. An empty requirements list means no additional item-participation conditions;
it does not establish that an empty form is executable. Only an in-progress activity with explicit
final submit and all configured required participation can produce `Completed`. Optional items
may remain incomplete. Unknown/duplicate item evidence rejects. Completion evidence contains
no response text; participation in the no-retention mode must still be established by the real
writer before it supplies these facts. A plan is not proof that anything committed.

`Incomplete` explicitly represents `NOT_STARTED`, `IN_PROGRESS`, `ABANDONED` or `EXPIRED` without
`completedAt`. `Completed` carries only the contract version and caller-supplied completion time,
normalized to the existing microsecond precision. No clock is read by this pure model. Viewing,
expiry and abandonment do not become successful completion. The model does not add lifecycle
commands, reopen a terminal activity or implement durable idempotency; those remain writer concerns.

For example, Anna participates in a required reflection item, skips an optional item and explicitly
submits. The pure contract returns a completion time, not `0/2` or a failed assessment. The same
participation without final submit cannot complete the activity. An actual graded result `0/2`
remains graded and retains its original meaning.

`classify` treats absent historical kind/version metadata as `LEGACY`; partial metadata, unknown
versions or unknown kinds reject rather than choosing a default. `assessmentDisposition` supplies
the pure exclusion input for later pass-rate, score-distribution, best/latest numeric result,
ranking and certificate consumers. `GRADED_CANDIDATE` indicates kind comparability only; it grants
neither validity nor release/access/certificate eligibility. `requireGrading` and `assessedResult`
reject ungraded variants before a consumer can obtain scored configuration or result facts.
Existing graded services are not routed through a new engine by this contract.

`ActivityContractJson` is an isolated internal codec, without global ObjectMapper registration or
Java-class discriminators. Its version/kind envelope strictly rejects unknown fields, duplicate
keys, trailing JSON, scalar coercions and contradictory completion shapes. Even null/zero score
fields are forbidden on ungraded policy/outcome branches. Parser errors expose bounded reason
codes without rejected values or causes. Existing canonical policy bytes/hashes, stored results,
legacy classifications and public API envelopes are not rewritten.

An ungraded completion serializes as:

```json
{"version":1,"kind":"UNGRADED","completion":{"state":"COMPLETED","completedAt":"2026-11-18T12:00:00.123456Z"}}
```

This is an internal foundation with no persistence, endpoint, authorization change or activation.
The participant owns future response/completion evidence; callers must establish current identity,
resource access, exact saved policy/form and participation facts. Kind does not authorize answer
keys or authored feedback: release remains independently server-owned. #567 owns actual response
and submit transactions, #642 the participant API, #568/#644 reports, #643 certificate exclusion,
#709 ranking exclusion and #695 integrated conformance/activation. No prepared contract fixture
proves those downstream writes, exclusions or public behavior. A future offline package must
preserve the explicit kind/version; this contract enables no offline execution.

### Internal ungraded response and completion commands (#567)

`AttemptStartService.startUngraded` captures the versioned activity policy alongside a new canonical
attempt and its fixed form. A trusted start owner supplies the saved required source occurrences
and verified notice evidence. Start binds them to delivered form item IDs in the same transaction
as the start receipt. The lifecycle row captures the activity kind at creation. Its kind
constrains the policy binding and supplies the current access check in both RC and RR. A graded
access check never needs to inspect a missing ungraded policy row. The unique participant lookup
key lets a current RR read lock the existing binding without locking adjacent new bindings.
This composition supports the
existing authenticated, flat, untimed, all-at-once form with immediate response acceptance. Its
start does not consume or alter the ordinary assessment allowance. Timed, sequential, editable,
guest and offline integrations remain outside this increment.

`UngradedActivityService` checks current participant and resource authority before inspecting
receipts, including replay. Both commands serialize on the canonical attempt row and use the v2
writable READ_COMMITTED contract. A response is validated against the immutable form item and its
response contract. In retained-response mode the validated value is saved once. In completion-only
mode the value is validated in memory and neither its bytes nor a digest of those bytes is stored.
The retained value is bound through the shared private JDBC parameter wrapper, which binds the
exact normalized text and uses a fixed redaction marker in Spring JDBC TRACE.
The same key, attempt, item and expected version return the first participation acknowledgement
even with a different valid response value. Reusing that key for another item or version conflicts.
The database constrains the response column to be empty in completion-only mode.

An explicit completion uses saved requirements and committed participation. Optional items may
remain empty. The canonical lifecycle holds the terminal timestamp. Its transition, trace and
receipt commit together without a scored submission, finalization intent or result. Existing
graded commands and participant reads reject the ungraded binding. The per-attempt write lock,
unique participation identity and command receipt distinguish an exact repeat from a second write.
An unconfirmed commit is reconciled by repeating the same command. Recovery after writes uses a
forward fix. Existing attempts require no backfill and receipt retention is unchanged.

For example, an authenticated participant answers the required reflection, skips an optional
question and submits. The command returns the same completion timestamp after a restart, and the
graded worker has no job for that attempt. Publication/participant integration, feedback and
reporting, retention/erasure integration for these new facts and public activation remain with
their owning tasks. A trusted local composition proves the commands and persistence, without
establishing that participant-facing notice presentation or a published ungraded start is ready.

### Completion-only publication and start (#1063)

An authorized publisher sends the current flat quiz revision ID and quiz publication version
to `POST /api/v1/quizzes/{quizId}/publications/activities`. The activity defines its own
immutable publication ID, activity version, policy version and notice version. Authors
select required questions by their published question revision IDs. The server resolves
those IDs to the exact saved occurrences, checks question-source authority and captures
the existing question contracts. Other occurrences in the publication are optional.
The first activity uses `expectedActivityVersion: 0`. Replacing the activity advances that
version. Exact publication replay keeps the original settings and checks current authority.

An owner or full content editor with `ATTEMPT_READ` calls
`POST /api/v2/attempts/quizzes/{quizId}/activities/{publicationId}/preview`. The server
returns the applicable notice and requirements and issues one reusable notice reference
for that participant and publication. The client displays the notice before submitting
its ID and version to the same path without `/preview`. A start requires `ATTEMPT_CREATE`
and current quiz and content rights. The server checks the saved notice reference against
the authenticated participant and exact publication. The reference grants no source or
assignment access. The assigned notice text describes the authorized teacher's summary;
#1072 owns the assigned participant flow and its authority.

A fresh launch uses the current activity and current quiz publication. Anna can reuse
one preview for a second launch of the same version. After replacement she previews the
new publication. An authorized replay with the original `Idempotency-Key`, path and body
recovers the original attempt even after replacement or a new-start pause. Changed
inputs under the same key conflict. The versioned activity and notice references,
canonical fixed form, attempt, ungraded policy binding and start receipt commit together
in writable READ COMMITTED. Start locks the participant's notice row before reserving a
receipt. A duplicate waits on that row while another participant can start the same
activity. The publication read checks distinct required question and occurrence IDs,
their exact revision membership and the total count before returning settings. This
checks indexed item metadata in one statement and discards inconsistent settings.
The participant can open the existing #642 view and complete
after participating in the required item. No assessment allowance is consumed. Participation
and completion use the existing no-response-retention lifecycle, including #1054 ownership
of erasure and restore reconciliation. Use forward repair for committed facts.

New launches require `quizmaker.attempts.completion-activity-start-enabled=true` and the
existing ungraded participant, view, response acceptance and submission switches. Each
switch uses the same case-insensitive `true` check as the participant controller registration.
The new launch switch defaults to false. Pause it to stop new launches while preserving
authorized replay and existing attempts. #695 owns integrated activation. #1073 owns
retained responses and author explanations.

### Assigned completion-only activities (#1072)

An authorized teacher uses the existing assignment draft and publish commands with
`ASSIGNED_COMPLETION_ACTIVITY/v1`, the exact flat `quizRevisionId`,
`policy.completionActivityPublicationId`, an authenticated roster and `availability.closesAt`.
The published assignment stores the roster, scope, opening and closing instants, and the
immutable activity reference. Source authorization and roster provenance are checked separately
from the management permission. Versioned publication preserves the older captured activity and
its requirements. The assignment can continue to use its original activity after quiz republication
while its source remains available.

For web and iOS, use `POST /api/v2/attempts/assignments/{assignmentId}/activities/{activityId}/preview`
with the published `assignmentPublicationId` and `assignmentPublicationNumber`. The authenticated
learner needs current scoped `ATTEMPT_READ` and the applicable organization membership. The response
contains the captured title, UTC close, question counts, required revision IDs, and the assigned
privacy notice. Display this notice before calling the same path without `/preview` with the same
publication reference, `noticeId`, `noticeVersion` and `Idempotency-Key`. The notice row binds
presentation evidence to the learner and exact assignment publication. Preview opens zero attempts.

The owner approved a start window of `[opensAt, closesAt)` and one attempt per learner per
assignment publication. A learner who starts at 17:58 can answer and explicitly submit at 18:03
after the 18:00 close while still authorized. An otherwise eligible learner without an attempt
cannot start at 18:00. The close does not introduce an individual timer or complete the activity.
Current `ATTEMPT_CREATE` is checked before receipt lookup. An exact retry recovers the original
acknowledgement. A new key with the matching notice reopens the saved attempt. Read current state
with `GET /api/v2/attempts/{attemptId}`. The existing participant read, response and submit paths
check the captured assignment and current authority. Revocation of start availability preserves
access to an already committed attempt while the participant grant holds.

Start holds the shared assignment head and current participant authorization through its writable
READ_COMMITTED boundary. The entrant's notice row serializes initial starts before receipt reservation.
A replay takes a shared lock on a bound notice. The first-start path takes an exclusive lock directly
and checks the record again after waiting. Participant commands validate the immutable notice without
locking it while they hold the lifecycle row. Start recovery takes a shared lifecycle lock before the
receipt, matching the participant command order for those records. The canonical form, participant, ungraded state,
assignment binding, notice and receipt commit together. The assigned variant uses the untimed
fixed form and the existing ungraded writer, with
no assessment allowance, response retention, answer digest or grading job. For #644, start with
the scoped `assignment_versions` roster and `completion_activity_id`. Join the activity's saved
total and left-join `attempt_assigned_activity_entrant` by version and learner. The committed
entrant points to the canonical participation and lifecycle facts. Missing presentation evidence
must preserve the known start, and a canonical binding without an entrant row requires reconciliation.
#644 owns classification, access and disclosure of report rows. #1054 owns erasure and restoration
of the new participation evidence.

V201 adds exact activity references and a unique entrant notice. V202 makes bound notices immutable
and records one entrant per learner and version alongside the immutable canonical start binding. Its
census uses the saved assignment and authenticated subject, including starts whose notice is missing. Duplicate
or unclassifiable starts stop the upgrade before persistent DDL. Pause assigned launches during this
migration if they are enabled. A mismatch between notice and canonical binding requires recovery and
blocks preview or start without creating another attempt. Draft and publication use the same retained
item and question-count validation as participant preview.

New starts require `quizmaker.attempts.assigned-completion-activity-start-enabled=true`
and the ungraded participant, view, response and submission switches. The start flag defaults to
false. #695 owns controlled activation with verified installation adapters for management, source
and participant authority and the required cross-consumer checks. Preserve committed assignment
and notice facts for forward recovery. An older runtime cannot serve the assigned activity access
contract. If a rollback requires that runtime, disable its ungraded participant routes until a
compatible runtime can serve the activity evidence again.

### Participant API for an existing ungraded attempt (#642)

The three canonical v2 operations support a previously started, authenticated, flat, untimed
ungraded attempt when the operation's ordinary flag and
`quizmaker.attempts.ungraded-participant-enabled` are both enabled. The latter defaults to false.
The server selects the representation using the persisted activity kind and authenticated
participant binding. This selection grants no access. Each operation checks current resource
authority again. Reads require `ATTEMPT_READ`, commands require `ATTEMPT_CREATE`, and exact
command replays require the same current access as the first submission.

| Operation under `/api/v2/attempts/{attemptId}` | Ungraded success |
|---|---|
| `GET` | `UngradedParticipantView` carries the saved form ID, state version and allowed actions. During participation it returns participant-safe questions in saved order, with required and participated flags. A completed view returns the original completion time. |
| `POST /responses` | `UngradedParticipationAcknowledgement` identifies the participation and its committed state version. The response authority remains the saved form item. |
| `POST /submit` | `UngradedCompletionAcknowledgement` returns the committed time and state version after explicit confirmation and participation on all required items. |

All three responses carry `activityKind: UNGRADED`. No grade, score, pass/fail, correctness,
answer key or grading provenance is present. The read projects participation IDs in one batch
without retrieving response text. A read-only participant can see progress but cannot submit.
A foreign, missing or inaccessible attempt gives the same operation-specific 404. Graded review
and answer-key operations cannot disclose an ungraded attempt. The local contract includes
named examples in the full specification and the `attempts-v2` group.

Use the same `Idempotency-Key`, body and expected version to reconcile a lost response. Retained
mode rejects changed content for the same key. A malformed response body, including trailing JSON,
returns 400 and leaves a fresh key available. In no-retention mode a different valid value for
the same item, key and expected version yields the original participation acknowledgement.
An incomplete confirmed submit returns 422 with the missing required form item IDs in saved order.
Completion replays return the original terminal timestamp. Missing required participation and
unconfirmed completion return 422 without consuming the key. Existing graded JSON is preserved.

There is no public start in this increment. Internal start supplies the saved policy, participation
requirements and trusted advance privacy notice where required. End-to-end publication, start
and public activation remain gated by #695.

---

## Accessibility and Accommodations

Accommodations are authorized overlays applied before attempt creation.

Candidate overlays include:

- additional time;
- disabled per-question timer;
- stable question order;
- stable option order;
- adjusted navigation;
- additional pause allowance;
- alternative delivery setting.

The attempt snapshot stores only the applied code, version, and effective policy changes.

It should not contain medical evidence or detailed sensitive rationale.

An accommodation:

- does not modify the assignment for other participants;
- cannot be self-declared through the attempt request;
- cannot silently alter an active attempt;
- must remain auditable under restricted access.

Accessibility also requires:

- screen-reader-friendly navigation;
- no dependence on visual A/B/C positions;
- semantic labels;
- stable order after reconnect;
- preserved scale ordering;
- predictable focus and error handling.

[Q16/Q17](./decision-register.md#quiz-certificate-batch-approved) choose the maximum valid EXTRA_TIME_25/50/100 increase without addition and round computed duration up to seconds. Resolve before start and retain the grant snapshot. The earliest absolute assignment close still wins: a participant nominally entitled to 45 minutes with only 25 left may start after an explicit shorter-time warning. There is no automatic assignment extension or mutation of an active captured allowance. Bounds/overflow/compatibility evidence remains preparation.

[#565](https://github.com/Gegcuk/QuizMaker/issues/565) composes this timing
with the canonical authenticated rostered D38 start. Preview reads the exact
scope and produces a server-authenticated timing reference. Fresh admission
holds the assignment and learner guards used by grant changes and verifies
the complete version chain for each scoped grant. Immediately before opening
the attempt, the server samples its clock again and resolves the locked grant
facts at that instant. Closure aborts the start. A changed duration returns a
revised offer and leaves no committed form, receipt, clock, allowance or seat.
The next command rechecks authority, timing, the closing window and admission. Pending offers
are stateless, so the participant may discard an offer or request fresh
terms after a server key rotation. The original command and reference still
recover a committed start, using its saved timing and current start access.

An accommodated start writes the effective policy and its hash, timing, form,
trace, allowance and receipt together. Canonical policy version 2 identifies
the adjusted duration. Existing formal policy snapshots retain their version 1
bytes and hash. Tied grant references and overlay provenance are stored
separately so #1050 can retire grant metadata while retaining the independently
required timing. The internal outcome supplies #641. The existing public start,
certificate opportunity and risk-retake paths keep their current contracts.

### Restricted accommodation reads (#640)

With both assignment drafts and accommodation grants enabled, an installation
can supply its scoped `AssignmentAdministrationAuthority` to serve the
`accommodations` group. The same dedicated `ASSIGNMENT_MANAGE_ACCOMMODATIONS`
permission as #563 is required for each request, including every continuation.
A participant or a platform operator has no implicit access. The server holds
the assignment, authority and current membership checks through the local
audit transaction. No offline access is granted.

- `GET /api/v1/assignments/{assignmentId}/accommodation-grants/{grantId}`
  returns the latest recorded version for the current exam publication.
  Use its `version` as `expectedVersion` for a subsequent change. A racing
  change can still produce a command conflict. Read again before deciding.
- `GET /api/v1/assignments/{assignmentId}/accommodation-grants` accepts
  optional `learnerId`, `limit` (1 to 50, default 20) and `cursor`. Each page
  has `items` and an optional `nextCursor`. Follow the cursor with the same
  learner filter. The order is ascending unsigned binary grant UUID. Each
  page reads current committed data. Supersession and revocation keep their
  position and appear only once. A new grant behind the cursor appears on
  a fresh traversal. A changed publication, actor, filter or signing key
  invalidates the cursor. Restart at the first page after HTTP 400.

Both operations expose only the grant ID, version, learner ID, recorded
state, code and inclusive start and exclusive end instants. A future or
expired interval can still be `GRANTED`. A revoked grant is `REVOKED`.
These views do not establish the time available at start or alter an
active attempt. Grant reasons, receipt data and internal scope details
are excluded. The list checks membership for the entire page and lookahead
in a batch and withholds the page if that scope cannot be confirmed.

The #698 transaction records an accessed assignment for a page or the
resolved grant for a single read. A scoped denial records `DENIED` against
the trusted assignment before returning the generic 404. An invalid cursor
is a rejected continuation (400). The audit records no supplied learner,
filter or unverified grant ID. Authentication failures (401) and missing
assignment or authority (404) cannot create a scoped fact without a trusted
actor and installation policy. Missing audit policy, inconsistent versions
and local audit failures prevent disclosure (503). The access audit
retains its own source policy. #1050 owns A31 grant cleanup.

Apply V224 before serving unfiltered pages. The query names the non-unique
`ix_accommodation_publication_grant` index to seek by assignment, publication
and grant ID without scanning grants from previous publications. The learner
filter can still use `ix_accommodation_learner`. Earlier writers remain
compatible. Leave the index in place on application rollback.

Keep reads disabled until every audit consumer understands
`READ_ACCOMMODATION`, `LIST_ACCOMMODATIONS` and `DENIED`. The V177 string
columns already fit these values. Older export workers cannot decode them.
For rollback, stop new reads and retain a compatible audit reader for
existing evidence. The grant flag also controls commands. The #641
participant and support projections remain separate.

### Exam timing for participants and support (#641)

The `attempts-v2` group exposes the following online operations under
`/api/v2/attempts` when `quizmaker.attempts.accommodation-api-enabled=true`.
The default is off. Both POSTs also require the formal exam flow. The
existing D38 start switches control new admissions. The ordinary `/formal`
route, certificate exams, result release and offline packages are unchanged.

1. Send the publication ID and number to
   `POST /assignments/{assignmentId}/formal/accommodation/preview` with
   one UUID `Idempotency-Key`. The signed-in learner needs current start
   and read access. No attempt or seat is reserved. Display the returned
   time, a shorter-time warning for `cappedByClose` and an ended-increase
   notice for `previousIncreaseEnded`. Declining requires no command.
2. After acceptance send the same key and publication with the opaque
   `offerReference` to `POST /assignments/{assignmentId}/formal/accommodation/start`.
   HTTP 200 with `CONFIRMATION_REQUIRED` supplies revised terms without
   spending the attempt. Ask again before sending the revised reference.
   HTTP 200 with `STARTED` supplies the acknowledgement and captured time.
   After response loss retry the exact body and key, including during a
   new-start pause. Reusing a committed key with different terms conflicts.
3. On resume `GET /{attemptId}` checks current participant access.
   For an applied increase, `timingDetails.accommodation` repeats the
   original version 1 terms from the verified policy and start instant.
   Ordinary attempts omit the field. Use the enclosing `effectiveDeadline`
   and `serverTime` for the current timer, including authorized extensions.
   Review, offline issuance and legacy reads receive no additional data.

For a 30-minute exam with 25% and 50% increases, `nominalSeconds` is 2700.
With 25 minutes until close, preview reports `availableSeconds` of 1500
and the absolute close as the UTC deadline. Elapsed time can reduce that
number further, including fractions of a second. If both increases end
before acceptance, the learner must agree to 1800 nominal seconds.
Revocation after start leaves the captured terms intact.

`GET /{attemptId}/accommodation` requires a single installation-provided
`AccommodationInspectionAuthority`. It must lock the actor's current
`ATTEMPT_ACCOMMODATION_READ` permission, membership and visibility for
the exact assignment, publication, learner and attempt through audit commit.
Grant administration confers no such access. Version 1 returns only
`source` (`FORMAL_EXAM` or `ACCOMMODATION`), nominal seconds, the current
effective deadline and, for an increase, its overlay version. Verification
uses the original tied grant versions and hash. The grant IDs, reasons,
learner identity, other policy sources and answers stay private.

Missing authority, ambiguous scope and unavailable attempts share HTTP 404.
With a trusted actor, target and installation policy, the local #698 audit
records `PROTECTED_INVESTIGATION` on the attempt for `OPERATIONS` with
`ACCESSED` or `DENIED`. An unsupported saved version returns 422. Missing
or inconsistent capture evidence and audit failures withhold the view (503).
After A31 grant evidence retirement (#1050), the learner's independently
retained timing remains usable. No new tables or backfill are required.

Keep activation gated on [#712 conformance](#timed-exam-conformance-712) and compatible audit readers.
Older workers may reject scoped investigation denials. On rollback, stop
new reads and retain a compatible reader for existing audit records.

### Timed exam conformance (#712)

The authenticated D38 variant preserves the original one-attempt policy and
all non-timing fields. Two learners share the published revision. The first
has +25% and +50% and receives 45 minutes under Q16. The second receives
30 minutes. Revoking the winning grant after admission leaves 45 minutes
on the first attempt. At minute 30 the second attempt expires while the
first learner can still answer and submit. Scheduled disclosure remains
bound to the original assignment. With only 25 minutes until close, Q17
caps even a 45-minute offer at that close.

Under [#677](https://github.com/Gegcuk/QuizMaker/issues/677), losing the
increase before admission has a different effect. The learner can decline
or explicitly accept the revised offer. If +25% remains, the new duration
is 37 minutes 30 seconds. If that grant also ends, the learner must agree
to 30 minutes. An offer spends no seat or attempt. Current access and the
absolute close still govern the confirmation.

The [test matrix](../testing-guide.md#extra-time-on-an-authenticated-d38-exam-712)
and [rollback rehearsal](../runbooks/attempt-expiry.md#exam-extra-time-712)
cover the opt-in online path. Installation-specific authorities, compatible
audit readers and client consent handling are required for rollout. Grant
metadata retirement and restore reconciliation remain with #1050 under A31.
An authorized change to a running timer remains with #1068.

### Accommodation retirement and restore (#1050)

[Rule A31](retention-and-erasure.md) applies to the recorded grant chain.
`AccommodationRetentionService.preview` pages one exact published assignment
version by grant ID (up to 50 per request). The cutoff is the publication's
effective formal close, including assignment extensions, plus 90 days in UTC.
Personal time extensions, grant expiry and revocation do not start this clock.
A grant with three versions contributes one target and three command receipts.
Preview reads history and attempt links in two batches. If a revocation or
replacement commits between those reads, only the changed grant stays
pending. A fresh preview can evaluate its new version.
An unknown owner, unsupported policy, damaged chain, uncertain link or unresolved
protection stays pending. A scheduling hold blocks working removal until every
applicable hold has ended. Recheck protection even when the preview was clear.

A working command names a stable operation ID and the preview target. The
installation supplies current scoped authority and versions for the applicable
protections. The assignment head serializes removal against grant changes,
admission and deadline extensions. Recheck the captured owner, publication,
roster, close, versions and precise attempt link set. V225's `link_digest`
binds the learner and every immutable V222 field in version order, including
the original command receipts, followed by the ordered V223 links. Even an
unused grant has a distinct fingerprint. No learner identifier or reason is
copied into the retirement journal. Remove only this grant's
V223 references and V222 versions (including their embedded receipts). Commit
the V225 receipt and #698 audit in the same transaction. Retry an uncertain
outcome in a fresh transaction with the original command and operator. The
receipt returns the original removal time and backup deadline. A conflicting
request cannot reuse the receipt. Re-preview pending work separately.

Keep the actual attempt duration, deadlines, score and independent audit.
For example, a learner who used 45 minutes on a 30-minute exam and earned
14/20 keeps those facts. The grant no longer appears in management reads.
Inspection requiring the retired evidence remains unavailable. Do not
reconstruct the reason or assume ordinary timing from an absent reference.

Before managed operation, supply exactly one trusted
`AccommodationRetentionAuthority` and `AccommodationRestoreControl` and set
`quizmaker.assignments.accommodation-retention-managed=true` on every reader
and writer. Both integrations must use local, transaction-pinned evidence.
Preserve committed receipts independently of the working store and authenticate
the exact installation, assignment, restore, snapshot, lineage and complete
ordered journal. Only confirmed live or unaffected scopes may bypass replay.
Require positive proof even for an empty history. Verify each restored grant
prefix against the independent snapshot's full fingerprint or prove absence.
A changed recipient or version keeps that step pending without deleting rows
or advancing progress. Reconcile still-retained revocations, supersessions
and links against independently committed current facts before certifying
the remaining inventory. Missing or stale
evidence blocks the affected grant operations, protected inspection and
accommodated starts, including acknowledgement replay.

Start replay at position zero. Each step processes at most one original
removal. Retry the same position after an uncertain reply. The final check
can remain pending after all changes have been applied. Resume access only
with a verified checkpoint bound to that exact window. The `a31-v2` binding
excludes older link-only checkpoints. Use a fresh authenticated restore
window with full evidence if an older checkpoint exists. A scheduling hold
cannot undo a committed removal. An unresolved preservation conflict blocks
reconciliation. A restore keeps the original working removal time and the
Q65 deadline of 30 days from that time. Backup completion stays pending for
#1058. Deployment-specific independent durability remains subject to #845.

The default application supplies no production adapter or cleanup scheduler.
Keep managed access closed on rollback until all nodes enforce the same
guard. Preserve V225 and its independent evidence and repair forward after
writes. See the [verification scenarios](../testing-guide.md#accommodation-retirement-and-restore-1050).

### Overall timing overlay (#564)

`AccommodationOverlayResolver` accepts a resolved policy and trusted facts for the exact
participant, scope, assignment version and quiz revision. The caller supplies the proposed
start using the server clock and supplies only currently authorized grant facts. The resolver
validates the binding and the grant's effective window. Conflicting versions of one grant
fail closed. Without an applicable grant the base duration is preserved. The earlier absolute
deadline applies even when the base policy has no personal timer. The resolver supplies a
deadline-only timing policy in that case so the timing service can capture the assignment
close. A policy with neither a duration nor an absolute deadline remains untimed.

For a timed policy with a nominal duration, the resolver applies the largest active percentage
and rounds the product up to a whole second. All grants with that percentage remain in the
evidence, sorted by grant ID. The nominal duration and the earlier of the absolute deadlines
remain separate. The preview uses the same deadline calculation as attempt timing and gives
the exact available time and a shortened-time indicator. At the absolute deadline the window
is closed. Rounding cannot extend an absolute deadline. Unrepresentable deadlines fail closed.

The versioned SHA-256 evidence binds the base policy hash, scope, applied grant references and
effective timing settings. Preview time is transient, so a new preview of the same policy
and grants can show a different remaining time with the same evidence hash. A golden SHA-256
vector pins the v1 evidence format. Existing policy snapshots retain their own canonical format.
#563 owns grant authority and revocation. #565 owns capture and replay at the actual start.
#641 and #712 own participant representation and end-to-end conformance.

---

## Adaptive Execution

The [Adaptive v1 contract](adaptive-execution.md) and its
[six executable scenarios](adaptive-execution.md#executable-examples) define
the approved behavior for [#685](https://github.com/Gegcuk/QuizMaker/issues/685).
Adaptive selects from the eligible bank. Branching follows authored edges.
Both use the [progressive form](#neutral-progressive-append-contract-661).

1. Allow incomplete drafts. Before executable publication prove sufficient
   distinct questions on every reachable path. Recheck dynamic eligibility at
   start without consuming an allowance on rejection. Twenty questions in
   total may still leave a required topic short.
2. Apply deterministic rules to current-attempt accepted correctness and
   versioned difficulty and topic metadata. From the fifth accepted answer,
   stop at or above 8,000 basis points. Stop by item 20. Response time,
   confidence, Learning history and external models are outside v1.
3. Use only the author's ordered difficulty reserves after genuine requested
   level exhaustion. Preserve all other constraints and the captured revision.
   Commit the decision and any extension before delivery. Review exposes only
   delivered content within current release rules.
4. An empty pool cannot establish mastery or a grade. Preserve evidence and
   isolate unresolved failures. [Q27](decision-register.md#quiz-certificate-followup-approved)
   requires authorized confirmation of irrecoverability and inability to assess
   before technical cancellation without a grade or automatic allowance refund.

The [coverage proof](open-questions.md#oq-adaptive-sufficiency-proposal),
[recovery integration](open-questions.md#oq-r15) and
[activation evidence](adaptive-execution.md#delivery-and-verification) belong
to the implementation issues.

---

## Scoped question topics (#799)

An author can attach several flat topics to a draft question. Publication freezes the
IDs in `question_revisions.topic_ids_v1`. A teacher can rename Java to Java basics,
retire it and still save a question that already used it. Removing it from a draft
prevents reattaching it. Earlier quiz revisions, topic allocations and reports keep
the original ID. Display names are current catalogue metadata. Difficulty remains a
separate dimension. There is no primary topic, inherited access or hierarchy.

### Online authoring

All operations require an authenticated active account. Use the `quizzes` and
`questions` groups in `/api/v1/api-summary`. Responses are private and uncached.
Catalogue paths below are relative to `/api/v1/quizzes/topics`.

| Method and path | Authority | Input and result |
| --- | --- | --- |
| GET base | `TAG_READ` | Required `scope`, shared `scopeId`, optional literal `prefix` up to 50 characters. Active entries ordered by normalized name then ID. Zero-based `page` defaults to 0 and `size` defaults to 20, range 1–100. |
| POST base | `TAG_CREATE` | `scope`, shared `scopeId`, `name`, UUID `commandId`. Returns 201 with `topicId`. Reuse the same command and input after a lost acknowledgement. |
| GET `/{topicId}` | `TAG_READ` | Current name, scope, ID, positive version and retirement status. |
| PATCH `/{topicId}` | `TAG_UPDATE` | `expectedVersion` and `name`. Returns the updated state. |
| POST `/{topicId}/retire` | `TAG_DELETE` | `expectedVersion`. Returns the archived state. No hard delete. |
| GET or PUT `/api/v1/questions/{questionId}/topics` (absolute) | `QUESTION_UPDATE`, confirmed source ownership, ownership of each active containing quiz and `TAG_READ` | Read all bound entries or replace them using `expectedTopicIds` and `topicIds`. Each is a set of up to 50 distinct UUIDs. An empty target clears the bindings. Repeating an already applied set succeeds. |

`TAG_ADMIN` covers the tag permissions only. The server resolves a personal catalogue
from the caller. Omit `scopeId` for `PERSONAL_AUTHOR`. For `ORGANIZATION` and `GROUP`
the ID selects a catalogue. Exactly one installed `TopicScopeAuthority` must verify
current membership and the specific use or management grant for each shared scope
through commit. The default installation denies shared operations pending the
[shared membership integration](open-questions.md#shared-topic-membership).
After group exit the caller loses access to those topics, including new publication of that draft.
An existing publication acknowledgement and committed participant evidence stay intact.

Names use 1–50 UTF-16 units before stripping surrounding whitespace. Blank names,
control characters and malformed UTF-16 are invalid. The comparison key uses Java 17
`Locale.ROOT` lowercase and binary UTF-8 equality. For example, ÉCOLE and école
collide in one catalogue while ecole remains distinct. Retired names stay reserved.
The catalogue treats slashes and percent signs literally. When lowercase conversion
depends on the end of a word, prefix search covers both the complete and continuing
forms with indexed ranges. For example, typing Ο, ΟΣ and ΟΣΑ keeps ΟΣΑ visible.

Each write accepts a single JSON object. Duplicate fields, unknown fields, malformed
suffixes and additional documents return 400 before any write. A corrected create
can reuse the same command ID.

Success returns 200 except for creation. ProblemDetail uses 400 for malformed input,
401 for missing authentication, 404 for missing or inaccessible resources, 409 for a
name, command, version, binding or retirement conflict and 503 for unavailable data or
an uncertain outcome. Refresh after an edit conflict or lost response. Reconcile the
version or current bindings before retrying. Offline packages have no catalogue write
authority. The duration metric `quizmaker.topic.duration` uses bounded operation,
scope type and outcome labels.

### Compatibility and selection

V236 records aggregate counts of global tags and question, quiz and article links in
`topic_legacy_inventory` as `LEGACY_GLOBAL_UNKNOWN_OWNER`, with zero automatic
backfills. That snapshot records the migration instant. Existing `/api/v1/tags`,
imports and legacy links remain independent and can still change. Refresh those
counts and reconcile ownership and normalized-name collisions explicitly before
activating public topic selection. Resolve ambiguous records in a forward migration.
A creator of a linked resource cannot establish catalogue ownership by itself.

V237 adds a scenario batch procedure that persists topic IDs alongside optional
difficulty. Apply the migration before updating the application. The earlier procedures
remain available for older writers. When reusing a question revision, missing, added
or changed metadata conflicts with its stored identity and rolls back the graph.

Untagged and older revisions retain SQL NULL and the original publication hash.
A changed set produces a distinct content fingerprint. Renames and retirement leave
it unchanged. Internal stratified starts verify the captured allocation against each
selected item's frozen IDs. Five Java-only questions, four Spring-only questions and
one covering both fill a 5/5 request by assigning the shared question to Spring.
Replay uses the original ten occurrences without consulting the catalogue. No topic
configuration is accepted from participants. See [automated coverage](../testing-guide.md#scoped-question-topics-799).

---

## Versioned question difficulty (#1067)

Authors can send `difficultyLevel` with `scaleVersion: "difficulty-scale/v1"`
and an integer `grade` from 1 through 5 on question creation and update. The
labels in order are Very Easy, Easy, Medium, Hard, and Very Hard. A create
without either difficulty field records 3. An update without either field
retains the stored value. Explicit null, a fractional grade, an unsupported
version, or disagreeing numeric and legacy fields is a bad request.

The legacy `difficulty` field shows `EASY` for 1–2, `MEDIUM` for 3, and
`HARD` for 4–5. Repeating that category on an edit preserves the exact grade.
If a legacy edit would change the category of a grade 1 or 5 question,
the single-question API returns 409 and the bulk API returns `CONFLICT` for
that item. An import update reports a per-quiz failure and rolls back the quiz
and questions together. A numeric request can change either extreme explicitly.
Existing import and generation input formats still accept the original enum.
Copying a question internally preserves its recorded grade.
Import dry runs report the same authoring-scope and compatibility failures as
the writer. A repeat import by content hash keeps an unambiguously matched
recorded question, including its ID. An unmatched or ambiguous recorded
question blocks the replacement of that quiz.

Authorized question detail and list reads include the exact value, label,
and provenance. An active author with confirmed source ownership can read
their detached question by ID. The author structure read under
`GET /api/v1/quizzes/{quizId}/publications/{revisionId}/structure` reads the
saved grade for that revision. A historical `HARD` without numeric evidence
appears as 4 with `LEGACY_ENUM`, whereas a recorded 4 has `RECORDED` provenance.
For example, changing a draft from 5 to 2 leaves the earlier published revision
at 5. Publishing without a material draft change can reuse the current
publication. Difficulty is separate from scoring, taxonomy, and attempt policy.

Apply V205 before starting the new application. Upgrade all question writers
before sending numeric edits. The previous binary understands the three-value
projection and cannot safely perform every write once exact grades exist.
After numeric writes begin, retain the additive migration and use a forward fix
or pause authoring during recovery. Existing immutable revisions require no
backfill.

## Branching Scenarios

A branching revision contains an immutable directed graph.

```text
ScenarioGraph
├── nodes
├── entry node
├── edges
├── server-evaluated conditions
├── terminal outcomes
└── graph version
```

### Internal graph revision storage (#572)

Quiz revision format 4 stores one scenario graph with an independent graph format version.
The revision identifies the exact graph. Node and edge IDs are scoped to that revision and can
remain stable across edits. Nodes have authored positions. Edges have authored positions within
their source node. An item node references an occurrence in the same immutable quiz revision.
Routing and terminal nodes carry no item. A conditional edge retains its condition version and
opaque payload for the future validator. A default edge has neither.

`QuizScenarioRevisionService` accepts a complete revision from a server-side caller that has
already authorized the quiz and its source content. It joins the caller's transaction. Revision,
items, nodes, edges and sealing the graph at its entry node commit together. Database constraints require
same-revision references, including the entry point, and seal the published graph and its item
membership. Publication takes a transactional key scoped to the revision ID before writing
questions or graph rows. V133 tracks successful item, node and edge inserts on one row per
graph. The seal compares its declared counts with that current row while holding the header
exclusively. This keeps first publication independent of ranges in the child indexes.
Open headers that predate V133 retain their row-count check. V132 stores a SHA-256 fingerprint
of the canonical format-4 command on that key in the same transaction. An exact replay compares the fingerprint on the current
key row, including from an older caller snapshot. The replay never locks graph or question
rows. For an earlier sealed graph, the first exact replay establishes its fingerprint after
checking the immutable graph and question seals with nonlocking reads. Different content under
the same ID, including an ID occupied by an ordinary revision, conflicts. The key and graph
commit or roll back together. An edit uses a new revision ID, so a retained reference still
resolves the original graph.

The rollout from V127 runs alongside ordinary publication. A pre-fingerprint scenario writer
from an intermediate revision can commit a graph outside an already open caller snapshot.
Replaying that graph for the first time requires a transaction that can see it.

Scenario publication checks which questions are visible before submitting the remaining
candidates in UUID order. Each batch uses one database procedure call. The procedure
tolerates only duplicate keys and returns the IDs it inserted, whose options still need
to be written. Item insertion checks the current evidence for questions another writer saved.
V134 stores a SHA-256 fingerprint of the question and a fixed-size digest of its options in
authored order. Each ordinary option insert extends the digest with one fixed-size update.
New questions enter the fingerprint index after their option set has been written. The digest
leads that index, so neighboring question UUIDs do not determine where their proofs are stored.
Direct edits or out-of-order inserts rebuild the digest for that question. A new scenario item references the metadata by question ID
and the fingerprint of its complete current content. The foreign key both verifies the expected
content at insertion and prevents later changes to the referenced content. Ordinary and retained
items continue to reference their question directly. Equivalent legacy JSON encodings can be
compared in batches from the caller's snapshot, with its recorded fingerprint still checked
against the current foreign key. The update trigger preserves the existing fingerprint
when a JSON edit changes only structural whitespace or object member order. Its comparison
retains array order, scalar types, and exact number spellings. Object-order comparison
requires both documents to fit MySQL's JSON nesting limit. The existing whitespace
comparison still applies to more deeply nested documents.
V134 fills fingerprints after installing the tracking triggers. The backfill acquires the
question metadata lock before opening the options snapshot in READ COMMITTED, so it includes
changes committed by an option writer it had to wait for.
The database rejects mutations to sealed question content and options. V132 reconciles
missing or stale unsealed counts after V131 has installed all tracking triggers, including
for ordinary questions published while the old application is still serving requests.
Existing seals are retained so that prior inconsistencies fail closed.
An incomplete or corrupt graph fails closed on read. Formats 1–3 keep their existing meanings
and require no graph rows or backfill.

Format 4 is available through the internal revision boundary. The existing public publication and
participant APIs keep their current contracts. The shared fixed-form writer rejects format 4.
The graph writer preserves structural identity and references, rejects malformed Unicode in
the scenario snapshot, and keeps author text and option keys out of JDBC parameter diagnostics.
Internal branching execution (#574) composes format 4 with the #661 append contract. Authoring transport, participant path disclosure and public
conformance are later boundaries. Scenario revisions inherit the quiz revision retention class
under #664. Recovery after graph writes uses forward fixes.

### Durable branching decisions (#574)

A trusted server launcher supplies an exact scenario revision for one authenticated graded attempt.
It owns source admission and launch idempotency. Ordinary quiz publication maintains its own head.
Inside the launcher's writable READ COMMITTED transaction, the branch service verifies the subject,
quiz, owner, captured policy and started lifecycle. It binds a fresh progressive form and records
the first question with the start trace. Graded completion needs at least one delivered item.
A graph reaching a terminal before any item cannot start this graded execution.

An advance identifies the attempt, command and expected lifecycle/form versions. Under the
attempt's lifecycle lock, the server loads the sealed graph and applies its versioned rules.
At a conditional fork, even the default edge needs a saved accepted response. A skip leaves the
same question and versions available for retry. The scoring contract attached to the immutable
question evaluates that response. Unconditional routing nodes require no response evidence.

One transaction stores the input fingerprint, accepted response reference when applicable, ordered
selected edges, trace event, and the new question with its stable form identity and option order.
A terminal transition records readiness without appending a question. Exact replay returns the
original decision after rechecking current authority. If commit acknowledgement is lost and the
receipt cannot be read, the caller receives `UNKNOWN_OUTCOME` and retries the same decision ID.
Before appending a question, execution verifies its ordered participant content using the same
projection as answer acceptance and submission. Resume and exact replay verify the stored edge
sequence from its source (or graph entry) to its destination without loading answers or rerunning
scoring. The internal path response contains only delivered form-item IDs, the form version and
terminal readiness.

Voluntary submission requires terminal readiness, confirmation and the captured completion policy.
Require-all and grading apply to the delivered questions. The existing deadline worker can expire
an active prefix, including one still at a fork. Both finalization paths serialize on the same
attempt. V136 adds the retained path and immutable decision/edge evidence for new scenario
attempts. No historical bindings are inferred. Recovery after writes uses forward fixes under
the attempt evidence retention rules (#664). Participant progress (#646), online activation
and conformance (#670), authoring transport and offline eligibility remain separate.

### Participant branch progress (#646)

A scenario attempt already admitted by a trusted launcher can use the v2 participant API with
`quizmaker.attempts.branch-participant-enabled=true`. This is disabled by default. The view,
response, and submit operations also require their existing feature switches. No public start
or authoring route is added. Public flow conformance and activation belong to #670.

- `GET /api/v2/attempts/{attemptId}` includes `branchProgress` with the committed form version,
  delivered form-item IDs in order, the current item if present, and terminal and advance
  availability. Those IDs identify delivery records, not graph nodes. Content and completed
  review use the existing authorized participant projections.
- `POST /api/v2/attempts/{attemptId}/branch-progress/next` takes a UUID `Idempotency-Key` and
  the expected attempt and form versions. A committed transition returns `APPENDED` and its
  delivered item ID or `TERMINAL_READY` with no item. Exact replay returns the original
  acknowledgement after current authorization. An unanswered fork returns 409 without a
  decision. The initial scenario renderer supports text-only content. A selected question
  requiring unavailable media support returns 422 before any append, decision, or trace
  write. The previous committed path and accepted answer remain readable. Resolve an unknown
  commit by replaying the exact command.
- `/responses` and `/submit` keep their existing v2 command representation and receipt rules.
  The scenario writer enforces membership in the delivered form and checks terminal readiness,
  explicit confirmation, any deadline, and saved require-all on voluntary submit. The expiry
  worker retains its independent finalization boundary. Missing and unauthorized targets are
  non-enumerating, and legacy and fixed-form HTTP behavior is preserved.

The controller never receives scenario routing input. Branches, conditions, alternative
questions, and decision provenance remain private. All participant operations retain current
authorization and the v2 READ_COMMITTED contract. Responses use no-store.

### Author scenario publication and preview (#1074)

The `quizzes` API publishes text-only format-4 scenarios through
`POST /api/v1/quizzes/{quizId}/publications/scenarios`. An active author sends the
current flat revision ID and publication version, a new `commandId`, and an ordered
graph. ITEM nodes reference the `questionRevisionId` returned by that flat publication.
The server resolves those occurrences and their saved option identities. It validates
the full graph using #573 and captures the response and scoring contracts used for routing.
Version 1 supports the existing `SCORE_IS` outcomes and explicit default edges.

A fresh command takes the existing quiz publication lock and checks the current flat
head. V197 records the author command and exact scenario revision in the same transaction
as the graph and contract bindings. Existing exact bindings are verified under shared
question locks. Initial binding uses ordered batches under exclusive question locks.
The HTTP validation path uses the author's original node and edge indexes, including
when the stored graph orders edges by source. A temporary SQL conflict returns 503.
A missing or invalid stored contract required by preview is a server integrity error.
Replaying the same command and body validates current
quiz and source authority before returning the stored acknowledgement, even after the
flat head moves. Changed input with the same command ID and a fresh command targeting a
replaced base each return 409. The flat head and ordinary publication history use their
existing records. Historical graph readers continue to use the sealed graph.

An authorized author previews the exact saved revision at
`POST /api/v1/quizzes/{quizId}/publications/scenarios/{revisionId}/preview`. Submit an
empty `steps` list for the first item. To advance, append the displayed node ID and a
sample answer using its saved option IDs. Omitting the answer advances an unconditional
item only. A conditional fork evaluates the exact saved scoring adapter and waits for an
answer. The server returns the visited node IDs and the current item or terminal state.
A path mismatch fails before returning any content. Preview persists no sessions, answers,
attempts, allowances or results. Assignment consumes the immutable reference in #1075.
Teacher path inspection and learner activation belong to #1077 and #670 respectively.

#### Scenario rule version 2 (#1076)

Use publication version 2 and an edge condition with `version: 2` and a typed `predicate`.
The graph retains occurrence IDs even when the same question revision is delivered at
several nodes. A selection references the exact occurrence and the published option
UUIDs. Use `IS` for single choice, and `CONTAINS`, `ANY`, `ALL` or `EXACT` for
multiple selection. Option order and display text do not affect matching.

`POINTS` compares cumulative earned points using `LT`, `LTE`, `EQ`, `GTE` or `GT`.
The threshold is a nonnegative exact decimal with at most 18 digits and 12 fractional
digits. Each accepted scored occurrence contributes once through its captured contract.
`GROUP` evaluates a list of predicates with `ALL` or `ANY`. A rule can have up to
64 predicates and eight levels. V2 conditional edges at a fork use distinct priorities
when there is more than one. The lowest matching priority wins. The explicit default
handles a valid evaluation without a match. A fork must use a single condition version.
Publication checks reachable nodes and the availability of earlier answers after excluding
transitions that cannot win. Exact point intervals and the saved options of each single-choice
occurrence are checked independently. Possible single-choice options carry forward through
selectable edges and are unioned where paths join. A later Design rule cannot select a branch
reachable only by learners who chose Programming. If higher-priority conditions cover every
remaining option, the default cannot win. Within an `ALL` group, an `EXACT` multiple-choice
set must satisfy the other required comparisons for that occurrence. The analysis keeps edges
whose reachability depends on combinations it cannot prove. Preview and execution validate
paths with the same analysis and evaluate the original rules in priority order. Retained graphs
may contain nodes that the newer analysis proves unreachable. Their committed decisions and
replay receipts retain the original edges.

For example, after a scored question, the author can add an inline `routingChoice`
with Programming and Design options. The learner submits its ordinary `MCQ_SINGLE`
answer. A subsequent `ALL` group can require Programming at that occurrence, both A
and C at the current question, and at least three points. Two points select the
authored default. Preview uses the same rules and accepts sample answers for the
same option IDs. A route-only choice affects delivery and has no answer key or grade
row. It does not contribute to possible or earned points. The first delivered item
remains graded, including when an attempt later expires before completion.

An option source must occur on every selectable route to its fork. An item required
by a later rule needs an accepted response before advancing. Missing required evidence
leaves the fork open. The advance transaction stores the selected transition and
references to the accepted current and earlier responses used in evaluation. Resume
and exact replay verify those references against the saved command fingerprint and use
the committed path without reevaluating the rule. Released review validates the response
binding on each delivered route-only item and projects the scored items. Participant
responses retain the existing delivered-path visibility. Graphs authored with v1
retain their original behavior. After v2 publications exist, use forward recovery
with a reader that understands v2.

Authoring, revision publication and branch transaction metrics tag the graph version. The
`quizmaker.attempt.branch.rule` timer measures evaluation by condition version and
outcome. The timer records evaluation before persistence. The branch transaction
counter reports the committed or rolled-back outcome separately.

### Assigned scenario start (#1075)

An assignment draft selects `ASSIGNED_SCENARIO/v1` and the exact format-4 revision
returned by scenario publication. It requires a nonempty authenticated roster, a
closing instant, and scenario settings. The optional positive attempt limit is
counted per learner across assignment publications. The optional require-all setting
applies to delivered questions at voluntary submit. The source verifier independently
checks the author's current source rights and exact roster provenance. Publication and
management retain the existing assignment-scoped permissions.

With `quizmaker.attempts.assigned-scenario-start-enabled=true`, the authenticated
learner sends `POST /api/v2/attempts/assignments/{assignmentId}`, the immutable
publication ID and number, and a UUID `Idempotency-Key`. The publication's closing
instant is the exact UTC attempt deadline. New starts use the current eligible
publication. After an uncertain response the learner repeats the original key and
body. An authorized replay recovers its original attempt and closing instant after
republication or closure.

Fresh starts require the `branch-participant-enabled`, `participant-view-enabled`,
`response-acceptance-enabled` and `submission-enabled` flags under
`quizmaker.attempts`. An otherwise eligible start with incomplete participant
activation returns `503 TARGET_EXECUTION_TEMPORARILY_PAUSED` with `Retry-After: 900`.
Current access still permits an exact replay of a committed start receipt.

The canonical start joins or owns a writable READ_COMMITTED transaction. The shared
assignment publication lock orders start against replacement and revocation. The
entrant guard precedes receipt reservation and protects the per-learner allowance.
Subject, policy, clock, lifecycle, form, first path decision, trace, and classified
assignment binding commit with the receipt. The binding is the durable consumed start.
The V199 index addresses one learner's history without locking peers. A committed
binding freezes the attempt-limit terms across publications. The original scenario
revision remains the runtime authority after later author edits. A lock timeout
during initial branch binding returns `409 START_IN_PROGRESS`. A deadlock returns
`503 START_RETRYABLE`. The caller can retry the original command after rollback.

Participant reads, answers, progress, submit and result access verify the committed
assignment and current scoped participant rights. No quiz editing grant is required.
Retained v1 scenario rules, terminal readiness, explicit confirmation and authoritative
expiry govern the delivered path. Automatic grading can use the existing submission
facts. Result release and review visibility require their own configured execution
path before #670; reaching the terminal or submitting does not release a result.

Local fixtures supply the scoped management, source and participant authority ports.
A deployed installation needs corresponding production authorities before enabling
assignment authoring or learner start. Enable the start switch and the relevant
participant command switches only when that authority is available. Apply V199 before enabling the new profile.
Keep committed evidence for forward recovery after starts exist.

### Protected scenario inspection (#1077)

Enable `quizmaker.attempts.scenario-inspection-enabled` in an installation only
when its scoped authority is available and #670 has verified activation. The
switch defaults to off. The installation grants the current caller access for the
exact operation and purpose, with an independent `ATTEMPT_BRANCH_HISTORY_READ`
grant for the assignment, organization and learner. A current quiz author also
needs source rights. An operator needs an explicit graph grant in the installation.
Global roles or graph access alone cannot open another participant's history.

The graph endpoint returns the exact immutable publication, ordered nodes and
edges, and typed v1 score or v2 predicate conditions. The history endpoint reads the
assigned attempt's committed decisions in order. Compare the recorded edge ID with
the graph to see whether a condition won or the default was selected. Evidence
references identify saved form items and accepted responses. They carry no answer
content. For example, when Programming, choices A and C, and three points select
the advanced route, a teacher can see the selected transitions in the original
revision after a later publication. Learner views remain limited to delivered
content and the permitted review.

A history continuation keeps the `through` value and uses `nextOffset`. The
decision prefix remains stable as the attempt advances. Progress and versions
describe the current committed attempt. Reaching the terminal and submitting are
separate states. An unanswered item referenced by a later rule can block advance
even when its own edge is unconditional. The history uses the same captured
answer requirements as branch advance. Expiry requires the matching persisted
submission, timing and expiry receipt. Voluntary submission requires a
terminal-ready path and no expiry receipt. The server reauthorizes every page,
verifies the saved path, and uses #698's mandatory read boundary to commit local
`PROTECTED_INVESTIGATION` audit evidence and its delivery row before responding.
Operator graph and history grants must agree on installation and purpose. A
graph grant with an organization scope must match the history organization.
Unavailable evidence returns a bounded error. A failed audit denies disclosure.
The inspection does not evaluate grading or routing or change the attempt.

### Assigned branching conformance (#670)

Check a single sealed revision through author preview, rostered start, participant
advance and protected inspection. At the combined fork, an earlier Programming
choice, both required selections and three points win over the lower-priority
rule. Two points with both selections take the default. At three points a missing
selection changes the route. The six routes run under both authored display
orders for the single choice, and the same option ID follows the same branch.
The acceptance tests compare each full preview path with separately committed
learner decisions on its captured publication.

The assigned scenario may omit require-all. In that case, a learner at the
terminal can explicitly confirm leaving a delivered question unanswered. A
two-item form with one correct response grades 1/2. At the assignment close,
new starts are denied. Concurrent submit and expiry serialize on the lifecycle
row and retain exactly one terminal cause and receipt.

The assigned scenario contract supports submission and immutable grading evidence.
Its start does not register scheduled result work, and immediate practice release
does not accept an assignment-bound result. The learner's completed review
remains pending in this flow. Public readiness requires an approved and verified
release path for this assignment type and production authority for the exact
roster and inspection scopes. The retained internal practice fixture verifies
release and delivered-only review through its own release boundary. Track the
assigned-scenario release implementation as a separate delivery under
[#487](https://github.com/Gegcuk/QuizMaker/issues/487).

For a rehearsal, start with the assigned-scenario switch absent and confirm
ordinary fixed-form practice remains available. Enable the assigned and
participant switches in the disposable installation, run the trace from preview
to submission, and compare receipts and durable path counts. Recreate the
application after an advance, replay that exact command and continue the same
attempt. Pause new starts
by disabling the participant branch switch while leaving the assigned start
handler available for exact replay. Expect a fresh command to return
`503 TARGET_EXECUTION_TEMPORARILY_PAUSED` with `Retry-After: 900`.
Confirm that protected inspection and the committed attempt still agree after
the restart. Existing active branch commands need their participant switches to
stay available during normal service.

### Executable graph publication validation (#573)

New format-4 publications validate the complete graph under the existing per-revision key before
writing revision, question or graph rows. Rejection rolls back the key in the same transaction.
Readback and exact replay of earlier sealed graphs preserve the stored evidence, including opaque
conditions accepted before validation existed. A future execution boundary must establish that a
retained graph is executable before using it. Formats 1–3 and existing HTTP publication remain as before.

The graph must have a valid entry and targets, and every node must be reachable from the entry
through selectable transitions. The validator checks all declared edges for cycles, including
self-loops and cycles containing losing edges. A terminal node has no outgoing edges. Each other
node has exactly one explicit default edge. Together these rules make every path end at a terminal.
The validator uses an iterative traversal and checks the longest declared path through shared successors.

Condition version 1 permits `SCORE_IS` on an `ITEM` node. The source item identifies the immutable
question occurrence whose accepted response supplies the score under its versioned scoring contract.
`FULL_CREDIT` means earned points equal possible points, and `NOT_FULL_CREDIT` covers lower scores.
Other fields, item references, operators, values and grammar versions are rejected. For example:

```json
{"operator":"SCORE_IS","value":"NOT_FULL_CREDIT","priority":10}
```

Priority is an optional nonnegative 32-bit integer. Conditions for the same outcome can overlap,
so all such edges in a node must have distinct explicit priorities. Only the lowest priority value
can select its edge for that outcome. The two score outcomes are mutually exclusive. An item node's
default participates in the reachability check when at least one score outcome has no condition.
A routing node uses its default. A node reached only by losing transitions or a fully covered
default is rejected. The node can still be reached through another selectable route. Authored
position gives stable diagnostics. Execution and missing score evidence remain with the runtime contract.

One selectable path can append a revision `itemId` to the progressive form only once, as required
by #661. The same `itemId` may appear in mutually exclusive branches, and distinct `itemId` values
may refer to the same question revision. The check tracks item presence across incoming paths in
topological order using bounded bit sets.

The v1 limits are 1,024 nodes, 4,096 edges, 768 nodes on the longest path including entry and terminal,
256 UTF-8 bytes per serialized condition and 256 KiB of condition payload across a graph. Whitespace
counts toward the byte limits. The fixed reason and zero-based path refer to the graph's authored
order and exclude payloads and identifiers. The publication counter records version and a bounded
outcome that distinguishes graph errors and each complexity limit. The validator adds no database reads.

### Execution and delivery boundaries

The participant cannot request an arbitrary branch or hidden node.

Each selected edge is persisted as execution evidence.

Review normally displays only the participant’s path unless broader exploration is explicitly permitted.

For v1, [#686 D27/D28/R16](https://github.com/Gegcuk/QuizMaker/issues/686) requires an acyclic graph, hides alternative paths from participants, and makes a reached terminal node terminal-ready rather than automatically submitted. Final submission remains explicit; the remaining required-data/deadline/confirmation semantics are still open in that issue.

---

## Learning and Spaced Repetition

Spaced repetition and mistake review belong in a separate Learning bounded context.

They reuse:

- immutable question revisions;
- participant-safe content representations;
- selection and ordering infrastructure where appropriate.

They own:

- per-learner due state;
- review intervals;
- last-reviewed timestamp;
- confidence/self-rating;
- scheduling strategy version;
- mistake history;
- learning-session forms.

Learning sessions do not create assessment results unless explicitly designed as assessments.

Candidate learning selections include:

```text
DUE_FOR_REVIEW
INCORRECT_ONLY
UNSEEN_ONLY
LOW_CONFIDENCE_ONLY
TOPIC_MASTERY_GAP (future; requires separately approved mastery definition)
```

[#681 A33–A36](https://github.com/Gegcuk/QuizMaker/issues/681) selects pinned versioned FSRS-6 and quiz-local Learning state. Active sessions finish against their original question revision; a new revision starts separate state unless a separately approved lineage migration transfers it. [Q49–Q53](./decision-register.md#preparation-batch-approved) select the first configuration to validate: desired retention 90%, learning steps 1 and 10 minutes, relearning 10 minutes, profile-local calendar days, no additional fuzz and a shared fixed parameter vector with individual state/schedules. Profile calendar grouping does not alter authoritative due instants or silently reschedule deadlines. [Q67](./decision-register.md#learning-maximum-interval) selects a 3650-day maximum interval for this first configuration. [Q91](./decision-register.md#fsrs-transcription-implementation-selection) selects Java FSRS 1.0.0 and its full explicit 21-weight vector. Bind the complete versioned manifest, supply project-owned identity/clock values, and verify dependency compatibility, exact rating/rounding/overdue/timezone mapping, the selected maximum, replay and workload before activation. The selected model target is not measured recall quality.

The [clean-start clarification](./decision-register.md#learning-clean-start) confirms that no current quiz/question uses repetitions. New Learning starts clean by explicit user action, without SM-2 import, mandatory old-route adapters or dual-writer cutover. Do not infer FSRS state from old fields or ordinary quiz scores. Verify the target-scope assumption before any later obsolete-code/data cleanup; ordinary quiz and training API behavior remains protected. Personal model fitting and any actual future import are separately scoped.

### Reproducible FSRS calculation (#577)

`features/learning` provides the dark `LearningSchedulingStrategy` interface and
`FsrsSchedulingStrategyImpl`. It pins `io.github.open-spaced-repetition:fsrs:1.0.0`, release
commit `c561ee6c56239b621a0a45b16a6c2e688441eae5`, behind project-owned types. `FsrsManifest`
captures the complete Q91 vector, FSRS-6, configuration/time-mapping versions, retention 0.90,
learning steps 60/600 seconds, relearning 600 seconds, maximum 3650 days and disabled fuzz.
Unknown or modified manifests are rejected; caller lists/arrays and upstream mutable getters
cannot reinterpret a captured configuration. Spring Boot continues to manage Jackson versions.

The schedule identity is learner + quiz + quiz revision + question revision + cycle, independent
of session/form/entry-point identity. A custom strategy may reuse that identity vocabulary but
owns its own configuration/state and calendar arithmetic. This calculation contract does not
create enrollment, decide access or establish active-cycle uniqueness. Trusted callers resolve
current learner/content authority and capture the identity before calculation.

Initial state has sequence zero and an explicit supplied due Instant. A review carries its
stable review ID, exact identity, expected sequence, rating and supplied review Instant. A
successful calculation returns a new state and the same review evidence without mutating the
input. A different identity, stale sequence, backwards time or unsupported calculation fails
with a bounded reason. A day interval exceeding the pinned engine's signed-int representation
is rejected as a calculation failure before returning a wrapped interval; it is not clamped by
a replacement scheduler. Same-input reconstruction is deterministic; this is not durable review
deduplication. #649 must save the state and review receipt atomically, reconcile response loss
and enforce one active cycle; #650/#667 own real command/concurrency conformance.

`FsrsStateFormat` stores only project-owned versioned manifest/state/transition JSON, including
explicit nullable fresh-state fields. It rejects unknown fields/versions, scalar coercions,
duplicates, trailing JSON and oversized input. Library JSON, integer card IDs, system-clock
defaults, assessment scores, mastery and question/answer content are not stored. Supplied
Instant precision is retained; a future writer must capture any storage precision normalization
before calculation and persist exactly the time it supplied, rather than rounding afterward.

The adapter uses elapsed full 24-hour days, the pinned positive-day rounding and actual review
time. Profile-local activity grouping does not move deadlines. For a fresh item at
`2026-10-24T09:00:00Z`, AGAIN/HARD/GOOD yield 60/330/600 seconds; EASY yields
`2026-11-09T09:00:00Z`. The retained EARLY/overdue/relearning transitions and London spring/fall
DST fixtures are calculation evidence, not measured recall quality or production capacity.

The 19 November 2026 pre-implementation read-only production check found no enabled repetition
quizzes, `spaced_repetition_entry` rows or `repetition_review_log` rows (three existence results
were zero). This dated observation does not authorize later cleanup or replace a new inventory
for another environment/time. No legacy writer/route/storage is changed here.

#577 adds no endpoint, database migration, enrollment/session writer, Learning activation or
custom-plan implementation. #575/#649/#578/#667 retain those boundaries; #839/#840/#841 and
public mastery #847 remain separately owned. Future observability uses bounded strategy,
manifest/state/time-mapping version and outcome/drift dimensions, never learner IDs or payloads.

### Independent pre-form Learning sessions (#575)

`LearningSessionService` stores one server-allocated session for each authenticated learner and
creation command ID. Exact retries return the captured session; a different source/configuration
under that key conflicts. Different command IDs remain independent: this is neither an active-session
quota nor the common active-schedule/cycle authority owned by #649.

The additive V118 tables retain learner, exact quiz/revision/schema identity, the complete approved
FSRS manifest, initial `CREATED` lifecycle/version and UTC microsecond timestamps. `CREATED` means
stored before form materialization, not started review or enrollment. #578/#650 own later start,
progress and completion commands and must explicitly evolve the versioned lifecycle schema. No
Assessment Attempt table or schedule is reused; no legacy history is imported or reset. A separate
creation receipt commits with the session. Missing receipt/configuration evidence is corruption,
never repaired by reading or replaying. Personal Learning history has no initial age cleanup;
separately owned erasure/retention work must classify this family before claiming complete cleanup.

The service resolves the current authenticated account through `AuthenticatedUserLookup` and
requires exactly one `LearningSessionSourceVerifier`. That project-owned port checks current
content access, visibility, release and applicable tenant/organization authority through commit,
including exact retries and reads. It does not inherit Assessment-only owner/editor eligibility or
the unused legacy repetition flag. #575 storage tests use source contract fixtures. The #692
author-source implementation below supplies the initial real authority. Missing or ambiguous
providers deny. A bounded database metadata lookup additionally verifies the exact retained revision.

Standalone operations own READ_COMMITTED transactions. Participating calls require explicit writable
outer RC metadata and return provisionally until caller commit; incompatible/default/read-only
callers reject before identity/domain SQL. No hidden independent transaction or retry is introduced.
Identity eligibility and source protection remain held through commit. Concurrent creators serialize
on the learner/command key, while retained revisions use shared locks and independent learners can
commit against the same revision. Retry an uncertain commit with the original command identity.

Reads return bounded session/configuration/revision metadata, without loading question content or
JPA relationships. Counters use operation and bounded outcome only. #575 adds no public endpoint,
form, schedule, custom-plan implementation, mastery, notifications or Learning activation.

### Immutable fixed Learning forms (#647)

`LearningFormService` consumes the authorized #575 session and an explicitly selected ordered
list; it does not select due items, enroll, start/complete the session or advance a schedule.
The additive V119 form/item/option tables retain exact source-item/question revisions, response
contract versions and option order. One session has one form. An empty selection has the durable
`EMPTY_COMPLETE` form outcome; the #575 session still has its original `CREATED` lifecycle.
An identical materialization replays the committed form, while a different selection conflicts.
Reads never manufacture a missing form, replace selection or repair corrupt evidence.

The versioned SHA-256 streams identity/order/contract metadata only, without question/document
text, source content, answers or aggregate JSON. Reads verify saved metadata, counts, fingerprint
and retained revision/item/option membership. JDBC selects only requested metadata in batches
of 500 item IDs, rather than loading the entire quiz. There is no JPA relationship traversal.
The digest detects accidental metadata changes, not a privileged rewrite of evidence and digest.

`LearningFormContent` is a one-way participant-safe content port: it resolves only the requested
immutable identities/contracts and exact saved option order, preserving current display authority
through commit. Its closed question-domain presentation types contain no correct answers or raw
source JSON. This slice supplies no production adapter; missing/ambiguous providers deny, including
empty-form materialization. Contract fixtures prove storage/presentation boundaries, not real
Learning eligibility or content-provider integration. #578/#692/#667 retain those activation gates.

Standalone calls own writable READ_COMMITTED; participating callers require explicit writable RC
before work. Form creation locks only its authorized session, so identical/conflicting creators
serialize without a missing-row gap lock; independent sessions can commit on the same revision.
No hidden independent transaction or automatic retry is introduced. A caller rollback removes
all participating writes. After uncertain commit, retry the same session/selection to reconcile.
Nested repository failures are sanitized before transaction logging; only bounded conflict kinds
survive. Metrics have bounded operation/outcome labels, never learner IDs or source payloads.

The real #700 author edit/publication integration retains a form bound to revision A after
publication B moves the current pointer. #692 now verifies real author access to A on that path.
The participant-content reader and response binding remain explicit fixtures. Assessment facts, legacy repetition storage/routes, FSRS state,
public APIs and media/offline capabilities remain outside this foundation. Retention has no
new age cleanup or mutable-account cascade; separate erasure owners must classify these tables.

### Durable FSRS state and common cycle authority (#649)

`LearningScheduleService` is the dark self-scoped application boundary for explicit item
enrollment, rating, new-cycle restart and session capture/release. It resolves the current
authenticated learner and rechecks current exact-source access even for receipt replay. A
question must belong to the supplied immutable quiz revision. Missing/ambiguous access
adapters deny; no new author strategy restriction or legacy enrollment flag is inferred.

V120 adds separate Learning slot, cycle, FSRS state, semantic receipt, review event and
session-capture tables. The slot key is learner + quiz + quiz revision + question revision;
strategy is not part of that key. Its active-cycle reference and monotonically increasing
cycle version are the common authority for FSRS and future custom writers. The repository's
strategy-neutral `lockCycle`/`replaceCycle` boundary serializes replacement and refuses active
captures. A custom writer must use that same slot/CAS transaction and persist its own state;
the header contract does not implement a custom algorithm or activate a switch operation.

FSRS enrollment uses the pinned manifest and sequence-zero state, with the first review
available immediately. Another enrollment does not create a competing schedule. Only an
explicit Learning rating advances it; ordinary quiz practice and assessment facts are not
inputs. A restart compares the expected cycle/version/sequence, creates fresh state and
preserves earlier cycles and events. Changed content has separate revision-bound state,
without inferred progress transfer. Reads do not enroll, advance or repair missing evidence.

Commands reserve a learner/command receipt with bounded canonical input metadata, then lock
the slot. The receipt, immutable review transition and next state commit together. Reuse with
different semantic input conflicts; exact replay returns the original saved snapshot even
after later reviews/replacement. An old uncommitted command cannot advance a new cycle.
An incomplete committed receipt, unknown strategy/manifest/state version or inconsistent
source/state/last-event evidence fails explicitly, never through library defaults or legacy
fallback. Saved manifests/state contain no question, answer or document payload.

FSRS state, event and receipt encodings use bounded ASCII text with database JSON-validity and
object-shape checks. MySQL's native binary JSON can render some doubles to a different adjacent
double on a text round trip; the persisted golden histories exposed two such cases. Retaining
the exact project-owned JSON text preserves the engine result without numerical tolerances,
rounding or a change to the #577 manifest/state format.

Standalone operations own RC transactions; participating callers require explicit writable
outer RC. There is no hidden independent transaction around a command. Participating results
remain provisional until caller commit. Normalize injected server time to microseconds before
calculation and retain exactly that instant. Due arithmetic remains the pinned elapsed-time
FSRS mapping. Database/driver failures are sanitized before repository transaction logging;
bounded lock-timeout/deadlock classification is retained. Telemetry uses fixed operation and
outcome dimensions and cannot change the command result.

Capture checks a real owned session, matching configuration/source and a saved form containing
the question. Replacement is refused while captures remain. Release requires the separately
owned authoritative session-completion verifier; its missing/ambiguous implementation denies.
A session's binding for that question remains attached to its original cycle after release and
replacement. A new command cannot move the old session into a later cycle; exact receipt replay
remains non-mutating. A fresh session can capture that later cycle, and other questions in a
multi-question session retain their independent bindings.
#649 does not complete sessions or treat CREATED identity storage as a completed review.
#578/#650 must compose their real lifecycle and capture/release commands in the same RC
transaction; the #649 completion fixture is not proof of that future integration.

The companion tests exercise real enrollment/review persistence, all 28 golden FSRS traces,
restart/response-loss replay, reached-write rollback, both capture/restart serial orders and
shared-revision independence. Current source access and future session completion are named
contract fixtures. Real Spring/JPA proxy tests retain caller rollback, actual RC and clean
driver-error traces. Single-item reads use bounded scalar metadata/state projections rather
than whole-form/quiz/history loading; query-count, selected-row and EXPLAIN evidence is in
the [testing guide](../testing-guide.md#durable-learning-schedules-and-common-cycles-649).

No public endpoint, feature activation, assessment/result write, old repetition import/reset,
age cleanup, new daily quota or public mastery metric is added. #576 consumes due state;
#578 exposes explicit enrollment/start, #650 review/session orchestration, #692 current access
and rate enforcement, and #667 the first real public conformance. Custom lifecycle/scheduling
and nested selection remain #839/#840/#841. Existing legacy/quiz/training contracts stay intact.

### Current author access and accepted command rates (#692)

The [first access scope](decision-register.md#learning-author-source) uses the exact publication,
its retained owner, the active account, the current quiz owner and an effective publication-history
permission (`QUIZ_UPDATE`, `QUIZ_MODERATE` or `QUIZ_ADMIN`). The personal source check applies
even to an elevated user. A shared lock protects the current authorization path during the operation.
The read selects bounded metadata for the saved revision without loading the question bank.
Session ownership is checked independently. Unsupported subjects and foreign sources are denied.

D33 gives each authenticated learner one shared mutation budget. The initial capacity is 20
commands, replenished continuously at 60/minute on the database admission clock shared by replicas. Deployments may lower
`quizmaker.learning.command-rate.burst` and `quizmaker.learning.command-rate.per-minute` within
these bounds. V121 holds one operational row per learner. Idle balances refill fully; subsequent
accepted traffic can remove expired rows, and account deletion cascades to this operational row.
Existing session receipts retain command identity across restart and expiry of the balance.
The session, receipt and debit share the caller's writable RC transaction. Failure rolls them back.
Read-only polling and exact retries do not consume credit. A conflicting key retains its conflict.
Clients receiving HTTP 429 use the integer `Retry-After` and retry the same logical command.

The first real integration was private session creation. All command owners (#578/#650/#839) must
charge once at their outer logical mutation, including when it performs multiple internal writes;
read-only resume uses current authorization without a debit. #667 owns public conformance.

### Read-only due selection (#576)

`LearningDueSelectionService` supplies an internal, authenticated, source-scoped read for
future #578. It uses #649's active-cycle authority and exact state/initial-receipt/last-event
validation. Server time and the authenticated active learner are authoritative. An explicit
`quizmaker.learning.due.max-batch-size` is required; no numerical production default is added.
Requests cannot raise this bound. Standalone calls own read-only RC and compatible outer
read-only/writable RC participates. Incompatible/default caller metadata rejects before work.

Select only due FSRS question revisions from the exact immutable quiz revision, earliest due
first, then ascending unsigned question-revision UUID bytes. Equality with server time is due.
Return immutable question/cycle/version/sequence provenance, server selection time, explicit
READY/PARTIAL/EMPTY and a keyset continuation when another row exists. A repeated occurrence
of the same question revision still has one schedule and one selected item; #578 resolves
fixed-form occurrence/content contracts separately.

The cursor is a position in current committed schedule state, not a durable session snapshot.
Reviews/restarts between pages may change eligibility. #578 must revalidate/capture actual
cycles and persist its fixed form; a selection alone cannot prevent a concurrent review.
Selection order does not require sequential answers. Random presentation and arbitrary
response order are not established by this port or by frontend reordering.

There are no schedule, receipt, session, form or assessment writes and no schema migration,
legacy import, read-time repair or fallback. Unknown strategy/state/manifest versions fail
explicitly, including unsupported future-due headers. Missing/inconsistent selected evidence
fails without inventing empty success. The selector's local tests use an access fixture.
#692 additionally exercises a real authorized author read from a published source. Custom pause/completion
and nested eligibility retain their real #839/#840/#841 integration gates.

The batch query uses existing learner/source slot indexes and bounded schedule JSON, never
question/answer payload or a per-item query. LIMIT bounds returned rows, while ordering and
header checks may examine the authorized source's active slots. This does not prove constant
work as a quiz grows or production capacity. Real MySQL SQL/row counts, EXPLAIN and Spring
transaction/error-proxy evidence are described in the [testing guide](../testing-guide.md#read-only-due-selection-576).

### Read-only mistake and unanswered selection (#648)

`LearningHistorySelectionService` is an internal self-scoped read with separate
`MistakeHistorySource` and `UnseenContentSource` ports. It owns read-only READ_COMMITTED or
joins an explicitly RC caller. It reuses current author-source authority, the explicit
`quizmaker.learning.due.max-batch-size` bound and injected clock. No public session mode,
schedule, form, receipt, rate debit, assessment mutation or schema migration is introduced.

The [owner-approved selection rules](decision-register.md#learning-history-selection) use
the latest accepted answer in a completed graded target attempt for `INCORRECT_ONLY`. Ordering by
acceptance time and unsigned response UUID is independent of result-worker completion time.
Missing answers never become incorrect answers. Rank accepted answers before joining optional
grades: a submitted attempt with no accepted answers does not block history while its result is
pending, and a superseded pending answer cannot replace the latest accepted evidence. A pending
result for the latest accepted answer remains unavailable. `UNSEEN_ONLY` instead excludes any accepted
graded target answer, including active attempts, and actual Learning responses. Both modes exclude
explicit `UNGRADED` activity before evaluating assessment availability or submission integrity.
They still classify missing or unsupported lifecycle evidence through the compatibility checks.
Selection does not infer
answers from enrollment, a self-rating event alone, a displayed form or mutable legacy data.
Each question revision appears once, at its first authored occurrence. Selection has bounded
lookahead and a source/mode-bound authored-position continuation.

The adapters query exact learner/publication metadata with one current result-permission read
and one statement snapshot for compatibility, latest evidence and candidate selection. Legacy
answers or unexpected old repetition in that source yield `LEGACY_UNKNOWN`. Unknown/corrupt
stored contract headers yield `UNSUPPORTED`; missing source adapters or unavailable result
evidence yield `SOURCE_UNAVAILABLE`. These are explicit empty selections, distinct from an
exhausted `COMPLETE` history. Before incorrect-answer filtering or pagination, the same statement
validates all grades of each result referenced by the latest accepted answers: count and position
bounds must match its possible points, and earned-point sums must match its total. Contradictory
aggregates or a missing grade in an existing result raise sanitized `CORRUPT` without source
repair. The result must also retain #603's creation record with the same creation timestamp
and a matching `AUTOMATIC_GRADE_PRODUCED` system trace for its attempt and form. Every grade's response
and scoring contract IDs/versions must match its question revision binding. These metadata-only
checks also match each grade to its captured form position and accepted-response identity, with
complete form membership/counts and matching accepted-response contracts. Contract identifiers
use byte equality, preserving whitespace significance despite MySQL PAD SPACE collations.
Result headers must match the retained submission's form/policy/revision and the captured policy's
integer pass threshold. These checks share the same statement and precede pagination; they read
no response payloads and do not rescore answers. Persistence failures remain sanitized typed
failures. Bounded metrics classify validation,
access, integrity and storage failures by their actual reason. No alternate
mode is tried. Future consumers must revalidate and persist their own fixed form; a cursor is
not a durable history snapshot or an access grant.

Both modes validate accepted-response completeness from every completed attempt root, before
joining answers or requiring a result. Recorded accepted count must match retained response rows,
including attempts with zero surviving rows. A mismatch yields `CORRUPT`; a genuine empty
submission (`0 == 0`) remains valid. Active attempts without a submission are outside this check.
Before the latest-answer ordering can supply mistake candidates, completed accepted answers must
also have consistent submission facts: accepted plus unanswered count matches the form, and
state version/submission time match the terminal lifecycle.
Invalid chronology yields `CORRUPT` even when the damaged answer would not win the ordering.
The inclusive acceptance-time upper bound is the submission time for voluntary completion and
the lifecycle's actual processing time (`updated_at`) for expiry. Matching expiry receipt facts
remain required. This preserves an on-time response that waited for a lock and persisted after
the deadline; it does not reinterpret the effective deadline as the persistence-time limit.

Mistake selection requires current ATTEMPT_READ and released per-question correctness. The
existing scheduled-result participant reader withholds review; those histories cannot supply
mistake selection here. Selected practice policy metadata is verified with the canonical
decoder and the existing disclosure decision service. The SQL integrity check hashes retained
policy metadata only, never document/question/answer content. No new disclosure permission,
release trigger, age window or retry policy is selected.

The query scans/sorts source-local history in MySQL, but returns only bounded identity,
provenance and selected policy metadata. It does not fetch normalized answers, document bodies
or question content. This is not a constant-work or production-capacity claim. Real-writer,
compatibility and multiple-parent SQL evidence belongs in the existing testing guide. Public
mistake/unseen session integration and its additional conformance remain separate from the
existing due, early and extra-practice routes.

### Single-quiz Learning sessions (#578)

The online Learning API uses the authenticated learner and their own accessible published
quiz revision under #692. Its Spring setting `quizmaker.learning.sessions-enabled` defaults to
false. When enabled, the routes belong to the `learning` OpenAPI group and appear in
`/api/v1/api-summary`. Configure a positive `quizmaker.learning.due.max-batch-size` before use.
The v1 source is `QUIZ_REVISION` and configuration is `fsrs/v1`, version 1.

| Operation | Committed result |
|---|---|
| `POST /api/v1/learning/enrollments` | First enrollment calls the #701 binder for the entire publication. Only explicitly requested question revisions receive #649 enrollments. The receipt preserves their ordered revision, cycle and cycle-version references. |
| `POST /api/v1/learning/sessions` | By default select up to the explicit limit in #576 due order and apply the saved quiz preference. With `limit: 1` and a `selection`, use one explicitly chosen enrolled question for `EARLY` or `PRACTICE`. Materialize the #647 form, capture each selected cycle and save the start receipt together in writable READ COMMITTED. An empty due selection commits an `EMPTY_COMPLETE` form. |
| `GET /api/v1/learning/sessions/{sessionId}` | Check current source access and return the persisted form, ordered participant content, version, progress and next allowed response. An active session returns 422 instead of offering RESPOND when a schedule the next response reads is unsupported or damaged: its own item, and every capture before the final answer (#667). Completed and superseded sessions stay readable. |
| `POST /api/v1/learning/sessions/{sessionId}/responses` | Accept a typed answer and self-rating for the next saved item. Advance FSRS once for due/early review; keep the schedule unchanged for extra practice. Save the original acknowledgement and complete when the last item is accepted. |

An exact retry on the same mutation route and learner uses the original `commandId` and
payload. A conflicting payload returns 409. A missing or inaccessible resource returns 404.
The shared D33 limit charges one accepted enrollment, start or response, regardless of internal writes.
Reads and exact replays spend no credit. A rate denial returns 429 with whole seconds in
`Retry-After`. The first full binding, budget debit, receipt and schedules commit together.
Later content reads load the requested immutable question and option rows in bounded SQL batches.
If the same question revision occurs more than once, its one schedule selects the first authored
position for a new form. Resume loads the exact occurrence stored in the form. A damaged binding
returns 500 and a storage outage returns 503 on both resume and start replay. On a lock wait
timeout, 409 `data-conflict` permits retrying the same request. A changed payload for an accepted
key returns 409 `idempotency-conflict`.
This text-content adapter rejects items requiring an unavailable authorized image display.

The ordinary quiz create/update/read DTOs carry the additive `shuffleLearningQuestions`
setting. Omission on create yields false, and omission on update preserves the saved value.
When enabled, the server shuffles whole selected items once before storing form positions.
Each option retains its captured identity and position. Later edits, new due items and retries
cannot reorder the saved form. Existing internal CREATED sessions keep their own lifecycle;
this API serves sessions with a committed start and matching form. There is no historical
enrollment or response backfill. #667 records the first full FSRS conformance and the
[activation boundary](#learning-first-conformance); public activation remains gated.
See the [owner decision](decision-register.md#learning-session-presentation) and
[verification fixtures](../testing-guide.md#single-quiz-learning-sessions-578).

### Practice sessions from personal history (#1084)

Use `POST /api/v1/learning/sessions` with `source.kind=QUIZ_REVISION` and
`historySelection.mode=INCORRECT_ONLY` or `UNSEEN_ONLY`. The positive `limit`
uses the existing server batch bound. Omit the single-question `selection` when sending
`historySelection`. Omit both selectors for a due review. An explicit null history
selector, duplicate JSON keys, or trailing input returns HTTP 400. These starts work online only and require
`quizmaker.learning.history-sessions-enabled=true` in addition to the session opt-in.
An authorized empty batch returns `EMPTY_COMPLETE`. Unavailable disclosure or history
returns a sanitized problem instead of a form or a count of hidden questions.

Both filters preserve immutable publication order, independently of the quiz's shuffle
setting. A skipped assessment question does not clear an older mistake. An accepted
assessment answer or a committed Learning response counts for the unanswered filter.
The returned mode is `PRACTICE`. An answer records Learning progress and returns
`nextDueAt: null`, even if the learner has an existing cycle for that question.
Unenrolled questions need no cycle. Due reviews, explicit early reviews and single-item
practice retain their existing behavior.

V208 adds selection kind and schema version to the session start. V209 records the
distinct exact results that supplied the latest answers in the original mistake selection.
This includes correct answers that excluded a question and results outside the requested
page. A zero count certifies a completed selection with no applicable result. The form
owns the selected items and order. Assessment answers and scores remain in their original stores.
Read, answer and replay check current publication access, shared #648 result integrity
and disclosure for the captured results. Mistake sessions written before V209 lack the
complete proof and return HTTP 404. New history affects new selections. An exact retry of the
same command and body uses the saved form or acknowledgement. Disabling new history
starts preserves authorized access to existing sessions and accepted retries.
After sessions have been created, pause new starts with the flag and keep a V209-capable
reader available for the retained forms and receipts.

### Sequential Learning responses (#650)

The [approved response order and modes](decision-register.md#learning-response-order-and-mode)
use the saved item position and one-based session version. Read the live progress through GET.
An exact accepted retry returns the original acknowledgement, including its original version,
next item and due time; an exact start retry likewise returns the original start snapshot.
Changed key reuse returns 409 `idempotency-conflict`; a mismatched position, session version or
stale schedule step returns 409 `optimistic-lock-conflict`. A fresh command for a completed
or superseded session returns 409 `data-conflict`. Source and session ownership are checked
before replay. Rating and explicit start mode are JSON strings. Invalid input returns 400;
corrupt retained question content returns 500 with bounded diagnostics.

V123 defaults historical starts to `DUE` at version one and adds personal Learning response
evidence without rewriting historical sessions. A response validates the saved revision with
its captured question-response contract, without calling assessment scoring. The debit,
optional FSRS event, cursor update, acknowledgement and final release of the session's
cycle captures commit in one writable RC transaction. Failure leaves all of them unchanged.
The version retains a session's own progress; the scheduled review also checks the exact captured
cycle and sequence so concurrent sessions cannot advance the same step twice.
The command does not change an assessment answer, result, rank, allowance or certificate.

If another due or early session still has that captured step outstanding, the winner marks it
`SUPERSEDED` and releases all its captures in the same transaction. GET returns its preserved
review count, advanced session version and read-only action. Previously accepted commands still
replay their original acknowledgements. Extra-practice sessions continue under the existing
restart barrier. V124 also reconciles retained V123 overlaps when a committed public receipt and
its schedule event prove that the shared step advanced.

Response handling loads the saved form's bounded metadata to verify its fingerprint and just one
immutable question's content for validation. Exact replays read receipt metadata after current
authorization. Final release visits the completed form's captures once per item. Existing
personal data and future retention ownership apply to the new Learning evidence.

<a id="learning-first-conformance"></a>
### Private Learning erasure and replay (#1048)

`LearningRetention` owns the private graph of one learner for an explicitly confirmed,
installation-scoped request. The graph includes session and enrollment receipts, retained
forms and history references, active and superseded schedule cycles, FSRS and custom state,
private plans and bindings, and nested Learning sets. It preserves shared publications,
question revisions, assessment results, publication preparation and the separate command budget.
There is no age-based erasure. The installation must resolve protection and authorization for
the whole graph. An active session, unsupported stored strategy or inconsistent ownership leaves
that graph pending. Independently authorized learner graphs can proceed separately.

Preview reads the graph's version and per-family counts. Confirmation binds that version.
A private Learning mutation changes the version in its own transaction. Reads share the
account lock through their READ_COMMITTED transaction, including when the learner has no
fence row yet. Erasure and replay lock the account exclusively before the durable learner
fence. After account removal the fence still serializes work. The executor applies one
bounded row batch at a time in foreign-key order. The change, progress, receipt and audit
commit together. A partially applied operation fences the graph until completion.

The restore authority supplies verified coverage for the exact installation, snapshot,
lineage and learner. Verified empty coverage is explicit. Missing evidence keeps access
closed. A preservation conflict pauses replay before another physical deletion. Verified
whole-graph erasure covers the older private records in its snapshot. Reconciliation checks
and records the original command's receipts in bounded pages before physical erasure.
The final transaction reconciles the original request status and completes the checkpoint.
Exact step retries return the original committed receipt after current authorization.
The original time of erasure and backup deadline survive replay. Independent evidence of
coverage and actual backup expiry belongs to the selected installation under #845.

Replay leaves a completed V217 checkpoint pending and preserves the learner's graph.
The checkpoint identifies the old snapshot and later Learning writes may already exist.
An unfinished V217 checkpoint requires its original restore fence before replay can continue.

`quizmaker.learning.retention.oldest_pending_ms` reports the age of the oldest durable
unfinished request for managed installations. V218 derives the start of existing V217
requests from their original position-zero receipt.

The operation is internal and disabled without the installation authority and recovery
control. Installation readiness requires `quizmaker.learning.retention-managed=true` on every
Learning reader and writer and during recovery, upgraded writers, and an independently
retained committed journal with completeness and lineage verification. Keep restored Learning
unavailable until that control can identify the installation and its exact coverage. #851
owns account-level coordination, and the existing Learning HTTP contracts and public
activation gates remain in place.

### First single-quiz Learning conformance and activation boundary (#667)

`LearningConformanceMySqlIntegrationTest` runs the production application context with
`quizmaker.learning.sessions-enabled=true`, real JWT authentication, security filter chain and
error advice, a Flyway-built catalog and MySQL. All Learning rows come from HTTP commands that
start from empty Learning and legacy repetition storage. The only precondition outside HTTP is the
source revision, published by the internal #700 writer. The scenario covers concurrent identical
first enrollment, a second enrollment that reuses the active cycles, due start, saved order,
pinned first-review intervals, lost-response replay, completion, an explicit empty session, the
next due item and explicit early review or extra practice. It also covers authentication, foreign
source and session denials, unsupported strategy or source kinds, damaged retained FSRS evidence,
D33 exhaustion and refill, ordinary v1 training on the same quiz, and revision B. Outside Learning
tables, only the documented first-enrollment contract bindings change. Existing v1 and v2 results,
the v2 allowance and legacy reports stay identical after Learning completes. The
[testing guide](../testing-guide.md#first-learning-conformance-667) maps each acceptance case.

**Damaged retained schedule (owner decision, 22 November 2026).** An active session is shown only
while its next response can pass the same schedule checks. A middle answer reads its own item; the
final answer also releases every capture of the form. When a schedule that the next response reads
has an unsupported strategy or saved FSRS evidence, GET returns the same 422 as the response command,
so the client never receives a RESPOND action that must fail. Before the final answer, GET therefore
visits each capture once, as the release does; this grows linearly with the session size, which the
configured batch size bounds. Completed and superseded sessions remain readable as
history, and an exact start retry still returns the original acknowledgement. Nothing is repaired
or replaced by library defaults. A read that overlaps the committing final or superseding response
finds the next capture already released; it rereads the progress and returns the committed terminal
state. The read takes no new lock, and an active session without its capture remains a 500 integrity error.

This is the first single-quiz FSRS gate only. NESTED-REVIEW-INTEGRATION is owned by #1083 and uses
real #841 and, in the enabled custom profile, #839/#840. History-based selection from #648 has
its own scenarios and activation gate in #1084.

**Activation boundary (owner decisions, 21 November and 16 December 2026).** The setting stays
`false` by default. [#1082](https://github.com/Gegcuk/QuizMaker/issues/1082) stage 1 verifies the
author-only HTTP flow on a disposable installation. The [#935](https://github.com/Gegcuk/QuizMaker/issues/935)
publication acknowledgement supplies the exact quiz and question revision IDs for enrollment.
The author resumes the saved form, commits a first review and repeats the same command after losing
its acknowledgement. Stage 2 requires the real revision-and-audience grant from #1081, including
exam-only denial and grant withdrawal before resume and replay. Public enablement needs both stages,
target-installation capacity and an explicit release decision.

When an environment is later approved for activation, the operator:

1. Confirms the clean-start assumption with read-only counts of `spaced_repetition_entry`,
   `repetition_review_log` and `quizzes WHERE is_repetition_enabled = TRUE`. Unexpected rows are a
   discrepancy to classify, not permission for a reset or import.
2. Sets `quizmaker.learning.sessions-enabled=true` and a positive
   `quizmaker.learning.due.max-batch-size`. `quizmaker.learning.command-rate.*` may only lower D33.
3. Restarts the application and checks that `/api/v1/api-summary` lists the `learning` group.

Rollback sets the same flag to `false` and restarts the application. Learning discovery and session
routes become unavailable. The stage 1 local rehearsal checks that ordinary training still
completes, re-enabling with an invalid batch bound rejects enrollment, and re-enabling with the
valid bound returns the retained form and review acknowledgement without advancing the schedule
again. This rehearsal uses the same disposable catalog throughout. An installation-specific
rollback rehearsal, including any in-flight commands, remains part of the public release gate.

Bounded signals exist for the gate: `quizmaker.learning.study` uses only `operation`, `outcome`,
`strategy` and `version` tags, and `http.server.requests` records route templates without IDs.
The application currently configures no metrics exporter or alert threshold. Choosing an
exporter, dashboards and thresholds remains an activation-time operational decision.

### First enrollment, selection and public progress

[23 October scope](decision-register.md#learning-initial-selection-and-mastery) selects bounded page/session sizes without a daily Learning quota. With 100 due items and a batch of 20, finishing the batch permits continuing that day. Command-rate limits are independent. Public mastery is deferred to #847; desired retention, exam scores and finite-plan completion retain distinct names and meanings.

#578 owns the explicit authenticated `EnrollLearningItems` boundary and invokes #649. Start/resume/due reads do not silently enroll or advance schedules. #649 owns common active-cycle uniqueness across strategies; #839 reuses it for custom enrollment/restart/switch. The first #667 fixture starts with empty new Learning tables and calls real enrollment/start/review commands. No schedule repository seeding substitutes for a reachable user action.

A switch uses an expected current cycle/version; old committed review receipts stay attached to their historical cycle and cannot advance the replacement. Finish captured active sessions before switching as already approved. Timezone preview confirmation in #840 compares the preview's cycle/schedule version; a review committed since preview requires a fresh preview. Nested membership in #841 rejects self/ancestor cycles even under concurrent edits; bounded paging alone does not bound graph traversal.

### Private plan and cycle management (#839)

The opt-in management boundary under `/api/v1/learning/plans`, `/plan-bindings` and
`/plan-cycles` implements Q96/Q101–Q106 without a custom review writer. Both
`quizmaker.learning.sessions-enabled=true` and `quizmaker.learning.custom-plans-enabled=true`
are required; the new flag has no enabled default. It does not activate custom progression.
The retained FSRS-only session/due readers reject an active `custom/v1` cycle when custom review is disabled.
For this learner, one custom item makes FSRS due selection for the entire captured quiz revision
unavailable, even while other FSRS items remain valid and individually readable.
#840 supplies the separately gated mixed-strategy integration described below; management alone does not expose it.

Plans belong to the server-resolved active account. Source bindings and cycle operations also
require current author authority over the exact retained publication under #692, including replay.
No caller-supplied owner or tenant is accepted. Plans are private reusable settings, not grants to
content. There are no shared templates, new daily quotas, reminders or assessment writes.

V125 separates the mutable head counter (including pause changes) from immutable configuration
versions. A quiz default follows the chosen plan head when a question is newly enrolled; a question
override pins its explicit version. Existing cycles keep their captured version/due. Clearing a
binding retains its optimistic counter. Applying changed settings uses a confirmed new cycle;
merely editing or binding settings never enrolls or reschedules an item. Minute/hour duration
values need whole-minute precision; integer day values preserve calendar semantics. Calendar
settings require an explicit timezone/local time. No example local time becomes a default.

Cycle changes reuse #649's locked strategy-neutral slot and expected cycle/version/sequence.
Custom switch/restart confirmation also names the exact target plan/version. If the current
default or override no longer resolves to that target, reject without changing the cycle.
An active session capture blocks replacement. Switching back creates real FSRS state and its
original creation receipt, so the existing reader can verify it. History remains retained and an
old accepted command replays its original acknowledgement without advancing the replacement.
Custom initialization captures immediate availability, stage/sequence zero and the exact plan
version; #840 owns later progression/completion. Restart of a completed custom snapshot is a
management consumer contract, not evidence of a completed real custom review.

Pause affects active custom items across the private plan's versions, preserving stage/due.
Enrollment while paused captures settings but remains excluded from due/upcoming selection.
Resume shows each overdue item once. ALL metadata reads include paused/completed active cycles;
DUE/UPCOMING exclude them and order by UTC due instant plus unsigned question UUID. Required page
sizes use the existing configured Learning batch bound; missing configuration fails closed.

Every new mutation shares D33 admission and saves one exact-input acknowledgement atomically with
its state. Rejections and reached failures roll back credit and writes; response loss is reconciled
with the original command ID. Compatible outer writable RC owns commit/rollback; incompatible,
unknown and read-only callers reject before identity/domain SQL. Strict bounded JSON rejects
trailing documents, duplicates, unknown fields and scalar coercions before dispatch. DTO logging
is redacted, responses are `no-store`, and metrics contain only operation/outcome/version.
Successful operation counters are emitted only after transaction completion: `success` after
commit, `rolled_back` after rollback and `unknown` after uncertain completion. An outer RC caller
does not publish success merely because the service returned provisionally.

Single-cycle GET first reads the existing strategy-neutral slot under `FOR SHARE` and retains
that shared scope through state projection. A concurrent strategy replacement therefore cannot
mix a custom check with a later FSRS state; no absent slot is created and unrelated slots remain
independent. Unknown strategy versions return 422 in both detail and metadata pages, including
outside the requested time/cursor window; missing known state remains corruption. A temporary
FSRS persistence failure remains 503 rather than being reclassified as corrupt evidence.

<a id="custom-learning-intervals"></a>
### Custom review and explicit calendar rescheduling (#840)

With sessions-enabled, custom-plans-enabled and the separate custom-reviews-enabled opt-in, canonical session commands select active
FSRS/custom cycles from the same learner/publication. The existing `fsrs/v1` request configuration
retains the pinned FSRS manifest; it does not replace a custom item's captured plan. Each form item
captures its own authoritative cycle, and response/release validates that identity. Without the
review flag, the original FSRS-only selector and writer remain in use. Existing plan-management opt-in alone never activates progression. With the review opt-in, the first explicit custom
enrollment/switch prepares the whole publication in the same transaction, just as FSRS enrollment
does; start/resume do not implicitly enroll or repair source bindings.
For a retained V125 custom cycle without preparation, a new explicit enrollment command prepares
the source while retaining that cycle and its immediate due. Reads and old exact receipts do not
manufacture preparation or review history.

Custom responses use Q94–Q114, append a durable change and advance the schedule together with the
ordinary response receipt/progress. Initial availability precedes the first entered interval;
successful first review schedules that interval. Finite completion has no next scheduled date
(`nextDueAt=null`); the plan-cycle read supplies its explicit `completed` fact. Extra practice also
returns null but preserves the schedule. A pause excludes new scheduled captures, while an already
captured response can finish; practice does not advance paused/completed state. Generated lineage
contains only reached stages, with one constant/capped plateau; each review still has its own event.

`POST /api/v1/learning/plan-cycles/{questionRevisionId}/timezone/preview` computes one cycle's
new zone from its last actual advancing review, preserved unit and chosen local time. It changes
neither due nor credit. `/timezone/confirm` requires the exact preview and explicit confirmation,
current source authority and no active capture. It compares cycle/sequence and schedule version;
a review or earlier rescheduling invalidates an old preview. Confirmation preserves stage/review
count, records calendar evidence and one exact-input acknowledgement atomically. Other cycles and
immutable reusable settings do not change implicitly; profile changes alone never rewrite dues.
Elapsed minute/hour dates stay elapsed; DST gaps use the first valid time and overlaps the earlier
occurrence. No generic date clamp, mastery percentage, daily quota or notification channel is added.

V126 adds current calendar evidence, reached generated stages and immutable custom changes to the
V125 cycle store. Old untouched cycles keep immediate availability; reads do not manufacture review
history. Unknown strategies/configurations fail closed. All mutations join writable RC and caller
rollback. The dedicated local profile is an explicit synthetic opt-in; remote activation and the
separate #1083 nested-review composition retain their own gates.

Calculated custom due instants are normalized to microseconds before state/history/receipt
construction, matching MySQL DATETIME(6). Accepted nanosecond local-time definitions remain
valid and immutable. Custom rating and timezone events share the learner/command namespace;
a fresh command colliding with another event returns 409, while the original receipt replays.
That lookup runs in admission's callback before quota refusal, including its second check under
the learner lock after a competing command commits. A zero balance never changes a known
custom-history conflict into 429. Ordinary unused keys retain rate-limit behavior; FSRS and
practice retain their existing command namespaces.

Session inspection shares the existing learner admission row before progress or schedule locks;
new mutations acquire it exclusively first. This prevents inverse lock order during final-item
release and overlapping-session supersession without charging or refilling a read. Existing
balances are untouched. If the idle-row recycler removed the balance, inspection seeds the same
full metadata that the next mutation already initializes, without changing immutable evidence.

### Private nested Learning sets and selections (#841)

`quizmaker.learning.sets-enabled=true`, together with `sessions-enabled`, exposes private set
organization and schedule metadata. Both remain opt-in; the dedicated local Docker profile
enables synthetic checks. Organization and views are independent of #1083 nested session starts.

A set belongs to the authenticated active account. A member is another set owned by that
account, an exact published quiz revision, or one question revision in that publication.
Publication references never move to a newer head. Membership grants no content access:
the initial #692 current-author and publication-history rules are checked independently.
Unavailable source members are omitted from nested member/item pages, with no private counts.
Direct requests for an unavailable set/publication return a non-enumerating 404.

The set and quiz entry points select the same existing learner/quiz/revision/question slot.
Recursive `UNION DISTINCT` visits each reachable set once; slot identity is deduplicated before
joining FSRS/custom state. Neither a set nor an entry point owns a schedule. Reads do not
enroll, advance, spend/refill command credit, grant an early review or emit notifications.
`UPCOMING` returns exact non-due cycle provenance that a later explicit review must revalidate.
Custom selection uses the existing captured plan and requires both custom capability flags;
paused/completed custom cycles are excluded. Unsupported evidence fails explicitly.

One durable learner graph row coordinates shared reads and exclusive structural mutations.
The existing Learning command budget admits mutations. Membership writes, set/graph counters,
command receipts and the debit commit or roll back together in READ_COMMITTED. An identical
retry returns its original acknowledgement, including after deletion or response loss;
changed input conflicts. Adding a source, including replay, rechecks current authority.
Removal remains available to the set owner after source access is lost. Opposite concurrent
edges are serialized and an edge that would close a cycle is refused before membership writes.

Deletion marks the set deleted and detaches incoming/outgoing links. It advances affected
parents' counters and preserves child sets, every question cycle, sessions and review history.
Tombstones and command receipts retain original acknowledgements under the personal Learning
data family; account/retention executors must include these records. No historical backfill,
age cleanup, destructive downgrade or new retention period is introduced. Disable the opt-in
before rollout recovery; persisted target writes require forward-fix.

The HTTP operations are `POST /api/v1/learning/sets`, `GET /sets`, `GET /sets/{setId}`,
`POST /sets/{setId}/members`, `GET /sets/{setId}/members`,
`POST /sets/{setId}/deletion`, `GET /sets/{setId}/items` and `GET /quiz-items`, with the
same `/api/v1/learning` prefix. They belong only to the `learning` OpenAPI group and API summary.
Responses are named metadata envelopes with `no-store`; expected errors use `ProblemDetail`.

Required page sizes reuse configured Learning `maxBatchSize`, without a daily quota.
Item order is UTC due instant followed by unsigned quiz/revision/question UUIDs; DUE includes
the current instant and UPCOMING is strictly later. Opaque member/item cursors bind scope,
window and graph version. Structural changes return 409 and require restarting the page.
Cursors describe positions in a live schedule view, not snapshots or access grants.

Authorization is batched over distinct reachable publications and retains positive mutable
grants through commit. Each member/item query is restricted to the exact publication identities
returned by that locking read, passed as one JSON metadata parameter. It cannot expand its
authority through a grant committed between the two RC reads; a fresh request may acquire that
new grant. No per-publication query or expanding SQL placeholder list is needed.
Selection loads bounded schedule/configuration evidence, not source
bodies or complete history. A page limit bounds returned rows; recursive graph traversal and
sorting still examine the reachable graph and authorized slots. Database recursion/resource
failure returns an explicit unavailable outcome without a partial page or silent truncation.
The multi-parent SQL evidence is recorded in the testing guide.

### Sessions from a private nested set (#1083)

With `quizmaker.learning.nested-sessions-enabled=true` in addition to the Learning session and set
switches, `POST /api/v1/learning/sessions` accepts
`"source":{"kind":"NESTED_SET","setId":"<uuid>","version":1}`. The default due selection uses
the set view's due order and limit. A question reached through both Biology and its child Anatomy
appears once. The same question in a separate publication retains its separate quiz-local cycle.
`EARLY` and `PRACTICE` require limit one and the question's exact `selection.publication`. Both
reuse the existing session response command. Practice leaves the cycle untouched.

V206 retains the set identity and each saved occurrence's exact publication. A nested item returns
its publication in the session view and exposes a session-specific `sourceItemId` for answering.
This keeps even identical occurrence IDs from different publications distinct. The fixed form,
response contract, captured cycle and order survive membership edits. Current set ownership and
access to every captured publication are checked on resume, response and exact replay. Deletion or
loss of source authority returns 404 while preserving existing evidence. A temporary storage failure
returns 503, so clients can retry the same command or read. Deleting a set atomically supersedes
its unfinished sessions (including practice) and releases the cycles they hold. Their forms,
answers, schedules and history are retained. V207 repairs captures left behind by V206 deletions.
A scheduled response
advances the quiz-local cycle and supersedes other scheduled sessions still waiting on that step in
the same transaction. Both custom opt-ins are required to select and review custom cycles.

The nested-start switch defaults to off. Apply V206 and V207 before enabling it. Turning it off pauses new
nested sessions while keeping authorized resume, response and replay available on the same backend.
Keep the reader and strategy switches for already committed sessions during recovery. The single-quiz
request, response shape and v1 form fingerprint remain supported without backfill. Author grants for
other learners and public Learning activation belong to #1081 and #1082.

`quizmaker.learning.sets` uses only bounded operation/version/outcome labels. Successful work
records the transaction's actual completion; an uncertain commit is `unknown`, preserving the
distinction from rollback. Private names, identifiers, questions and command bodies are absent
from metric labels and operation diagnostics.
`quizmaker.learning.form` classifies resolved forms as `quiz_revision` or `nested_set`, with
`unknown` when form resolution fails. `quizmaker.learning.set.selection` records the result of a
committed nested due start as `unique`, `deduplicated` (a selected question was reachable through
overlapping membership entries), or `empty`. Exact retries do not record another selection.
The MySQL conformance suite measures both the batched content read and full HTTP start, resume
and final answer paths across 1, 2 and 10 questions. The latter include per-cycle work and repeated
shared reads, so their statement counts grow with the number of questions.
Set commands, acknowledgements, selection items/pages and cursors have closed diagnostic
representations; MVC DEBUG/TRACE body diagnostics do not render their private values. Their
JSON fields and opaque continuation tokens remain available to authorized clients.
Paged set/selection routes also bind incoming `after` through closed diagnostic query objects
and mask raw query strings before MVC request logging. Parsed query parameters and pagination
contracts remain unchanged. The filter matches Spring's decoded path segments, including
equivalent percent-encoded letters and context/servlet prefixes, without decoding separators into
new path boundaries or replacing an existing MVC path cache. This applies with Spring request-detail logging disabled (the
application default); explicitly enabling raw parameter/header logging is outside this boundary.

### User-defined repetition intervals — Q94–Q114 APPROVED

**Approved on 22 October 2026:** a learner may use a personal interval sequence, review both questions and quizzes, and organize review through nested Learning sets. The [Q94–Q114 decisions](./decision-register.md#custom-interval-decisions) include unit-preserving duration/calendar scheduling and DST resolution, a two-interval rollback, coefficient-based indefinite continuation and nondecreasing entered sequences. All Q108–Q113 answers are A, including the explicitly accepted DST rules. [Q114 A](./decision-register.md#custom-interval-decisions) also approves nominal mixed-unit ordering with unchanged due calculation. No product question remains open within this selected scope; implementation evidence is still required.

For example, a learner preparing for an anatomy examination can use `1 day, 3 days, 7 days, 14 days`, a quiz default and a different plan for one difficult question. The first review is available immediately; later intervals follow actual review activity. Again on the review due after the 14-day step returns to the 3-day step. Successful advancement after the final entered step completes a finite plan; in indefinite mode the default coefficient 2 produces 28, then 56, then 112 days, subject to the 3650-day ceiling. Day scheduling uses the learner's selected local time, such as 09:00; that example time is not a default.

This is a scheduling capability within **Learning**, using its project-owned scheduling boundary. It is not a new strategy line in the legacy repetition feature and does not replace or reconfigure the approved first FSRS release. The approved scope does not select a delivery date, activate custom schedules or establish implementation readiness.

#### Existing architectural boundaries

- Learning state remains personal, quiz-local and bound to immutable question revisions. Reusing a sequence definition across quizzes does not share progress or merge similar questions. A new content revision follows the already approved separate-state rule; custom intervals do not authorize lineage transfer.
- A schedule does not grant access to content. Existing permission, visibility and release rules apply at start, review and resume; a custom plan cannot expose a hidden examination question, answer or explanation. Within content already available for Learning, Q95 lets the learner select FSRS or a personal plan without an additional author-controlled strategy restriction.
- A custom review is not an assessment result. Its progress, completion, pause or restart cannot alter an examination timer, accepted answer, final grade, attempt allowance or certificate.
- New Learning starts explicitly under its own approved context. Because no current quiz/question uses repetitions, the new design need not inherit `Quiz.isRepetitionEnabled` or adapt the unused legacy writer. Content access and strategy permissions remain server-enforced; ordinary training is unaffected.
- Each active schedule has one authoritative strategy/version. Durable review identity, state version and idempotency prevent one event from being applied twice. Any strategy switch must be explicit and preserve evidence; it must not fabricate FSRS state or reinterpret old reviews.
- Persist the exact sequence/configuration version and the facts needed to explain transitions. Q101 applies edited definitions to new bindings only. Existing schedules retain their captured versions and due dates; applying a changed plan is an explicit confirmed new cycle. An active Learning session retains its captured strategy/content until its safe completion boundary. Q102 preserves history without inferred progress transfer when restarting or switching FSRS/custom.
- Use injected time, preserved interval units and persisted due instants. Q109 defines duration/calendar calculations below. The selected FSRS arithmetic and profile-local activity grouping remain unchanged. A late worker or restart does not by itself prove that a learner reviewed anything.

#### Approved lifecycle and selection

A finite sequence has an explicit completed state with no next due review after its required progression; it does not mean “assessment passed” or prove mastery. Again at the final step must follow the chosen rollback rather than claim completion. The learner may restart a completed plan or switch strategies through a confirmed new cycle. Pausing hides items from active due selection without freezing their due dates; resuming shows an overdue item once. Explicit early review may advance a step, while ordinary extra practice does not.

Quiz and individual-question review are both included, along with nested sets. For example, a learner can choose “Biology”, its nested “Anatomy” set, a quiz within it or a particular question. Under Q108 these are entry points selecting the same authoritative quiz-local question schedules, recursively for nested sets. Reviewing a question through Anatomy does not make it due again when opening Biology. There is no independent quiz/set schedule or automatic advancement of all members on quiz completion. Whole-quiz practice remains available; non-due questions advance only through explicit early review. Selection does not grant access to unavailable content, merge separate quiz/revision identities, start a formal assignment or consume an examination attempt. Flashcard feature expansion is not introduced by the analogy.

Personal reusable plans are private initially. Q96 permits a quiz default for new enrollments and explicit question overrides. Reusing a definition across quizzes does not merge progress. Nested organization does not silently introduce inherited scheduling overrides or cross-quiz identity. Shared templates and teacher-controlled updates to personal schedules remain outside this increment.

#### Calendar and duration calculation

Q109 preserves the entered scheduling unit. Minutes/hours are elapsed durations from the actual advancing review. Day intervals add calendar days to that review's profile-local date, at the learner-selected local time. Thus ten minutes remains ten minutes, while one day can mean tomorrow at 09:00. Do not convert a day into 24 elapsed hours before calculating its due instant. Late and explicit early reviews anchor their next interval to their actual review, without manufacturing missed events.

For a local time skipped by a clock change, choose the first valid local time afterward. For a local time occurring twice, use its earlier occurrence once. A repeated clock hour must not create two due items or two review events. Existing due instants are preserved on a profile timezone change unless the learner explicitly confirms a preview of the resulting rescheduling. Persist enough zone/local-time and resolved-instant evidence to explain the calculation and reproduce the selected transition; do not rely on an unexamined library resolver default.

#### Entered stages, rollback and generated continuation

Q106/Q113 accept 1–100 positive entered intervals, from 1 minute through 3650 days, with whole-minute duration precision and supported hour/day input units. Entered intervals must be nondecreasing; equal intervals remain allowed. Reject zero/negative/empty/decreasing sequences with an explanation rather than silently sorting them. For example, `1, 14, 3, 7` days is invalid. Q114 compares nominal lengths for validation, with 1 day = 24 hours only for ordering; due calculation still preserves the entered scheduling unit.

Q110 counts rollback from the interval of the review being performed, before successful advancement: in `1, 3, 7, 14, 30` days, Again at 14 returns to 3. At either of the first two stages it returns to the first interval. Initial review starts at the beginning; rollback preserves review history and does not delete two events. Hard/Good/Easy advance one stage without rating-specific multipliers. Again at the final finite stage rolls back rather than completing the plan.

Under Q111/Q112, each plan version has a coefficient of at least 1, default 2. Indefinite continuation multiplies the previously produced actual interval by that coefficient, rounds upward to a whole calendar day or whole duration minute, and caps the generated interval at the selected 3650-day maximum. The rounded/capped result is the next multiplication's input: 7 days with coefficient 1.2 gives 9 days, then 11 days. Preserve the duration/calendar distinction in generated intervals too.

When a generated interval stops growing because of the ceiling or coefficient 1, retain one plateau stage instead of creating indistinguishable later growth stages. Each review remains a separate history event, and Again can return to earlier stages under Q110. Explicit equal input stages remain intentional user steps; this generated-plateau rule does not collapse them or erase history. Generate only the needed continuation state, not an infinite list of future reviews. Changes to the coefficient follow immutable plan versioning and the same explicit new-cycle boundary as other plan edits.

#### Approved mixed-unit ordering and rollback

Under Q114 A, compare entered lengths nominally to validate a nondecreasing sequence, using 1 day = 24 hours only for that comparison. Calculate actual due instants under Q109, preserving duration/calendar units. Rollback selects the earlier stage and applies its interval as entered; it does not clamp to the current stage's next date.

For example, `20 hours, 20 hours, 1 calendar day` is valid. With day appointments at 09:00, a learner reviewing the day stage at 22:00 and selecting Again returns to the first 20-hour step and sees tomorrow at 18:00 on an ordinary day. Tomorrow at 09:00 would apply to a calendar-day step, not to this rolled-back duration step. Show the resulting next date clearly; moving back two stages does not guarantee a strictly shorter elapsed wait across these unit families. This rule does not change FSRS arithmetic or existing training behavior.

Q107 initially provides due/upcoming views without new reminders, email or push. The former proposed reminder-inheritance hierarchy is not part of this scope; existing result/certificate notifications remain unaffected.

Implementation preparation requires a precise transition table with dated examples; nested quiz/question selection and identity; finite completion and generated-tail/plateau rollback; calendar/DST and overdue/early-review cases; version/switch boundaries; permission negatives; duplicate/concurrent reviews and restart; bounded due/history reads. These are verification needs, not additional product questions, restored class-by-class tasks or a new migration sequence. Mixed-unit acceptance cases must reproduce Q114 A. The [issue-alignment review](./issue-alignment-review.md#custom-interval-issue-alignment) identifies the remaining contract/implementation coverage rather than reopening approved product decisions.

---

### Private flashcard authoring (#497)

The Flashcards feature owns private decks, a library of the owner's cards,
immutable text revisions, and ordered membership. Its online API is discoverable
as `flashcards` under `/api/v1/api-summary`. Active authenticated accounts can
author their own content. Foreign and missing resources share the same response.

Creating a card in a deck writes its first revision and attachment together.
An existing owned card can appear once in each of several owned decks. Editing
advances only the current card revision. Historical reads use the explicit
card ID and version. Detach leaves the card in the owner's library. Archive
removes the deck from the active listing and freezes its membership and title;
the owner can still read its entries via the archive listing. Cards in an
archived deck remain independent and deck entries resolve their current revision.

Deck mutations serialize by deck and card edits by card. Mutations on existing
resources require the current deck or card version. Each authenticated owner
can repeat the same command UUID and input to recover the original receipt.
Reusing the UUID with changed input conflicts. Successful receipts record only
protected identifiers, operation, timestamp, versions and the input fingerprint.
They commit with the mutation. Application diagnostics omit card content; metric labels contain only bounded
operations and outcomes. Deck and library listing uses bounded keyset pages. An order
page is valid for the returned deck version and must restart after changes.

Flashcards are a separate content source. Current quiz/question Learning
sessions continue to bind their own immutable sources. A future card-backed
session can pin an exact card revision without copying current authoring text.
The migration is additive and has no backfill. Forward fixes preserve written
revisions, attachments and receipts.

## Live and Team Sessions

Live execution is a separate bounded context.

<a id="individual-live-v1-conformance-contract"></a>
### Individual Live v1 conformance contract (#678)

[A37–A43 and R11](decision-register.md#r11) record the approved transport,
admission, timing, visibility and standings rules. Apply the subsequent
[Q19–Q22 decisions](decision-register.md#quiz-certificate-batch-approved),
including the 7 December 2026 refinement to Q22. The first Scenario F fixture
is an online, authenticated individual session bound to one published flat quiz
revision. It runs with team capability disabled and empty team tables. Live
owns the session, membership, round transitions, accepted responses, provisional
score evidence and standings. Scope the conformance writes to Live tables and
assert zero new ordinary Attempt or Learning records. Team conformance has its
own #584/#654 conditions.

#### Runtime entry points and access

Anna, the recorded host, creates and starts the session through `LiveSessionService`
and opens rounds through `LiveRoundService`. The host must currently own the quiz
and have `QUIZ_UPDATE`. Grant issuance and revocation use `LiveAdmissionService`.
These operations are internal service calls. Round recovery uses `LiveRoundRecovery`
and the same saved transition/version as host closure. Scoring takes an accepted
response ID through `LiveRoundScoringService`.

The table shows the existing opt-in HTTP operations. Paths are relative to
`/api/v2/live/sessions/{sessionId}`. Discover the `live` group in
`/api/v1/api-summary` and its schemas in `/v3/api-docs/live` when the routes are
enabled. Each participant operation uses bearer authentication and the original
`X-Live-Join-Grant` for that account and session. Host operations resolve the
recorded host, current quiz ownership and `QUIZ_UPDATE` on the server. Web and
iOS send grants and resume cursors in headers. Recovery requires an online request.

| Operation | Named contract | Observable outcome |
| --- | --- | --- |
| `POST /join` | `LiveJoinRequest` → `LiveJoinAcknowledgement` | `200` with saved `membershipId` and `admittedAt`. An authorized `409` distinguishes `FULL`, `CLOSED` and `COMMAND_CONFLICT`. Join quota returns `429` with `Retry-After`. |
| `POST /reconnect`, `POST /leave`, `POST /memberships/{membershipId}/remove` | `LiveReconnectAcknowledgement`, `LiveLeaveRequest`, `LiveRemoveRequest`, `LiveMembershipEndAcknowledgement` | Reconnect returns the same active membership and version. Leave and removal end the membership once. Retry a terminal command with the same ID and original expected version. A conflicting authorized terminal command returns `409 COMMAND_CONFLICT`. |
| `POST /responses` | `LiveResponseRequest` → `LiveRoundResponseAcknowledgement` | `200` returns `responseId`, `roundNumber`, `roundVersion`, `itemId` and `receivedAt`. Authorized conflicts return `409` with `COMMAND_CONFLICT`, `ROUND_CONFLICT` or `WINDOW_CLOSED`. |
| `GET /snapshot`, `POST /resume` and the corresponding `/host/{quizId}` operations | `LiveResumeResult` | Snapshot has the committed phase and visible round metadata. Only a participant sees their own `answered` flag. Resume sends `X-Live-Resume-Cursor` and returns `REPLAY` with at most 64 contiguous notifications or `SNAPSHOT` with an empty `events` list. Both return a fresh cursor. |
| `GET /events`, `GET /host/{quizId}/events` | `LiveStreamEvent` in `text/event-stream` | Opt-in SSE on a single Live instance. Check current authority at subscription and before sending. Each notification has only the original event ID, round sequence, format version and type. After the ready comment, a reconnect or a gap, use the matching snapshot or resume operation. |
| `GET /rounds/{roundVersion}/items/{itemId}` | `LiveCurrentQuestion` | Use the participant snapshot's `roundVersion` and `openItemId`. An eligible member receives the pinned question's text and typed presentation before the deadline. A mismatched version/item, missed or closed round, or unavailable membership authority returns the same `404`. |
| `GET /roster`, `GET /host/{quizId}/roster` | `ParticipantLiveRoster`, `HostLiveRoster` | The individual roster exposes session-local pseudonyms and the participant's `self` marker. Account IDs, contact information and grant material stay private. |
| `GET /standings`, `GET /host/{quizId}/standings`, `POST /host/{quizId}/standings/publish` | `ParticipantStandings`, `HostStandings`, `PublishStandings` → `PublishedStandings` | A released page holds rank, pseudonym, points and `tieTimeMicros`. Participant entries and version are omitted when hidden or pending. Manual publication binds the host's preview version. A stale page version returns `409` and the client restarts at the first page. |

HTTP failures use problem details. Authentication is required (`401`), and
unavailable resources and out-of-scope authority share `404`. Invalid input uses
`400` where the operation accepts input. Unsupported authoritative round state or
a storage failure can return `503`. An unreadable notification or expired cursor
still permits a safe `SNAPSHOT` when the authoritative state is readable. HTTP
responses omit answer keys, grants and private participant content. The returned
cursor is for its authorized recipient. Keep raw grants, cursor tokens, answers
and identifying labels out of logs and metrics. The snapshot carries an item
reference for the eligible open round.

[#1003](https://github.com/Gegcuk/QuizMaker/issues/1003) serves text presentation
for `TRUE_FALSE`, `MCQ_SINGLE`, `MCQ_MULTI`, `FILL_GAP`, `OPEN` and `COMPLIANCE`.
Only the saved question text and the participant's display fields are projected.
MCQ and COMPLIANCE submissions use the published choice and statement UUIDs.
For FILL_GAP, each `response.answers` entry uses the published integer gap ID as
`gapId` and the selected or entered text as `answer`. Display option UUIDs do
not belong in that response. Unsupported
formats, media and unreadable bindings return a generic `503` to an eligible
caller. The read checks MySQL time against the saved window, including the
opening instant and excluding the deadline even before the close is recorded.
The read owns its READ_COMMITTED transaction so callers cannot expose an
opening they still control. The shared session lock orders it against close,
revocation and termination. MVC diagnostics omit the session and item IDs on
this route. A newer publication cannot replace the question used by this
session. The route uses the existing Live join, resume and response switches.

#### Scenario F inputs and expected results

Use a capacity of three and two questions with 30-second rounds. Anna is the
host. Boris and Vera join before start, with the original account-bound grants
valid through the fixture. Use a fixed server timeline. The start leaves round
progress at `READY` version 1. Round 1 opens at 10:00:00 UTC (version 2), becomes
due at 10:00:30, and closes at the saved deadline (version 3). Opening round 2
advances to version 4. Use independent fixtures for conflicting variants of the
timeline. `QuizPublicationMySqlIntegrationTest` exercises the named component
boundaries below, and `LiveAdmissionOpenApiContractTest` covers HTTP schemas,
route gating, current authentication and safe representations.

For the positive response, bind the first `TRUE_FALSE` item to the synthetic
`itemId` below. With Boris's current grant, submit the following body at
10:00:10 UTC. Keep both the command ID and this body when retrying.

```json
{
  "commandId": "00000000-0000-4000-8000-000000000001",
  "roundNumber": 1,
  "expectedRoundVersion": 2,
  "itemId": "00000000-0000-4000-8000-000000000002",
  "response": { "type": "TRUE_FALSE", "answer": true }
}
```

| Case | Input and expected result | Existing evidence and proof owned by #671 |
| --- | --- | --- |
| Last seat and reconnect | With two seats occupied in the lobby, two other eligible accounts race for the last seat. One membership commits and the other gets `409 FULL`. Retrying the winning join recovers the same acknowledgement. Boris reconnects with his original current grant and reuses his membership without changing seat count. | `liveAdmissionLastSeatHasOneWinnerAndExactReplaySurvivesARecreatedService` and `liveMembershipRequiresTheOriginalCurrentGrantAndStopsAtSessionEnd` prove the component rules. `LIVE-INDIVIDUAL-RACES` proves the composed flow. |
| Late join and future content | An authorized newcomer joins at the same stored microsecond that Anna opens round 1. If admission commits first, round 1 is eligible. If opening commits first, the newcomer can see the session phase but round 1 contributes no item access, answer, waiting-set entry, points or tie time. The newcomer first participates in round 2. | `liveLateAdmissionFollowsTheCommittedOpeningOrderAtTheSameMicrosecond` uses the real join and round writers in both orders and calls the participant question route before and after advancement. `LIVE-02` combines this with the other release components. |
| Deadline and recovery | Submit for version 2 using its bound item. The opening instant is inclusive and the deadline is exclusive. At exactly 10:00:30, a member who has yet to answer gets `409 WINDOW_CLOSED`. A fresh command targeting round 1 after round 2 opens gets `409 ROUND_CONFLICT`. If host and recovery race after the deadline, only one close for version 2 commits, with effective close 10:00:30 even after a restart. | `liveResponseUsesSavedWindowAndReplaysOnlyWithCurrentAuthorityAfterFinish` and `liveRoundsHostAndSystemRaceOnTheSameDueRoundAndPreserveItsDeadline` prove the component rules. |
| Exact response replay | Boris answers successfully before the deadline and loses the acknowledgement. Reusing the same command ID, round/version, item and full response body returns the original receipt while his grant and membership remain current. Changing the response with the same ID gives `409 COMMAND_CONFLICT`. After removal or revocation, the same request gets `404`. A fresh observer sees one accepted response. | `liveResponseUsesSavedWindowAndReplaysOnlyWithCurrentAuthorityAfterFinish` proves durable acceptance and authorization on replay. #671 also checks that replay creates one score fact in the composed flow. |
| Disconnect, departure and removal | Vera has answered and Boris loses his connection while his answer is outstanding. Anna's ordinary close is denied. If Boris leaves or Anna removes him, the round stays open until Anna explicitly closes it. The close preserves Vera's accepted answer and receipt. If Boris's response commits before removal, it is preserved too. | `liveRoundEarlyCloseUsesCommittedMembershipAndKeepsTheOriginalResponse` covers the paired cases and `liveRoundEarlyClosePreservesAnswersWhenResponseAndRemovalRace` covers both write orders. `LIVE-03` verifies the composed flow before activation. |
| Cursor recovery and role isolation | Boris reconnects before the session ends. A valid version 2 cursor with committed events 3 and 4 returns `REPLAY` with those events in order. A missing event returns `SNAPSHOT` at version 4 with `events: []`. For the expiry variant, issue the cursor at 10:00:00 and leave round 2 unopened until 10:15:00. Then submit the cursor at its expiry while round 2 is open and expect the same snapshot outcome. The snapshot exposes only the current eligible item reference and Boris's own answer status. A former member or a host of a different quiz gets `404` on the relevant scoped read. | `liveResumeUsesOnlyCommittedEventsAndRechecksCurrentAuthorityOnEveryRead` and `liveResumeReturnsOnlyTheSnapshotForMissingOrUnreadableHistory` cover recovery facts at the service boundary. #671 proves the same result after an adapter outage and restart. |
| Scoring and release | Boris answers round 1 correctly after 10 seconds and round 2 incorrectly after 1 second. Vera answers round 1 incorrectly after 1 second and round 2 correctly after 20 seconds. Both have one point. Boris ranks above Vera with `40,000,000` versus `50,000,000` tie microseconds. An eligible unanswered round also contributes all 30 seconds, including after an early host close. With `END_OF_SESSION`, before the final close and scoring completion the participant receives no entries or version. | `LiveRoundScoreTest`, `liveScoringUsesTheOriginalWindowAfterEarlyCloseAndReplaysWithoutRescoring` and `liveStandingsRespectSavedVisibilityPolicy` cover scoring and visibility independently. `LIVE-04` and `LIVE-INDIVIDUAL` prove server-owned scoring and release from the committed responses. |

<a id="late-admission-equal-timestamps"></a>
##### Late-admission boundary at equal timestamps

Q20 makes the first round opened after admission eligible. Admission and round
opening must serialize on the Live session lock. Capture the committed round
version observed by the admission command and preserve that boundary on exact
replay and reconnect. A round is eligible when its opening transition follows
that boundary. Use the same boundary for current question delivery, snapshot and
resume, response acceptance, the waiting set and standings. The stored server
times remain the authority for answer deadlines and elapsed time.

Pin the MySQL clock to the same microsecond for both writes. Use two independent
transactions and a reached barrier to exercise each order. If the join commits
while the session is `READY` at version 1, the next opening (version 2) is
eligible. If version 2 commits first, admission observes an already open round
and version 4 is the first eligible opening in this scenario. From a fresh
connection verify admission identity and capacity, then assert both the eligible
and missed cases through the participant entry points. After an application
restart, the original join replay and reconnect must preserve the admitted round
boundary. Cover retained pre-start memberships with their existing behavior.

[#1002](https://github.com/Gegcuk/QuizMaker/issues/1002) captures this boundary
as `live_memberships.admitted_round_version`. New individual memberships record
version 0 before start, version 1 in `READY`, or the latest committed transition
in `OPEN` and between rounds. A fresh join after `FINISHED` returns `409 CLOSED`.
Exact replay checks the current account and original grant and returns the saved
identity and timestamp. Reconnect uses that membership and its captured boundary.
Capacity, quota, and the authenticated grant model follow the existing contract.

V172 adds a nullable field without backfill. Memberships written by the previous
pre-start writer retain their timestamp interpretation. Keep the existing Live
HTTP gates off during mixed-version rollout. Before enabling them, every reader
and writer must support V172. If a versioned late membership has already been
written, disable Live before reverting application binaries and keep its row
and assigned version for the forward fix.

For #671, run the positive flow and the failure variants across the actual
entry points with a fresh observer after restart. Component fixtures can establish
what each reader or writer does. The release check requires the actual late
admission, waiting-set closure, scoring and transport composition listed in
[the Live readiness gates](open-questions.md#individual-live-release-readiness).

### Internal individual session lifecycle (#582)

`LiveSessionService` creates, starts and reads a host's session. Each operation checks
the current authenticated account, current quiz ownership and `QUIZ_UPDATE`. Reads and
retries also require the recorded host. Missing and unauthorized sessions share the
same bounded failure.

Live binds the exact published, nonempty flat quiz revision selected by the host.
The revision supplies the authored item order. Publishing a newer version leaves
the earlier binding intact. The Live session stores configuration v1 for individual
mode: capacity defaults to 100 within 2–500, and round duration defaults to 30 seconds
within 5–300, per A38/R11. The caller supplies the effective settings at creation.

The host and create command identify one creation. Reusing that command with the same
quiz, revision and settings returns the original creation acknowledgement, even after
start. MySQL supplies the creation and start times. The first valid start advances
session version 0 to 1 and stores its command identity and time in one write while
holding the session lock. The time is at least the saved creation time and the latest
admission time. Retry the identical command
after an unknown outcome. Changed create data, a stale expected version or another
start command after start returns a conflict.

Live opens or joins a `READ_COMMITTED` transaction. With `DEFAULT`, it checks the
caller's enlisted JDBC connection. Incompatible or unknown isolation and write
commands in a read-only transaction are rejected before resource lookup. Callers
establish transaction settings before work begins. A service-owned transaction commits
before return, and an outer transaction retains ownership of commit and rollback.

The additive Live table owns session state and references the published revision.
Ordinary attempts and Learning keep independent storage and execution. Admission
and rounds started in #583 and #585. #1006 owns the real-time adapter, and #671
owns individual conformance and activation.
Team activation also requires #584/#654. The internal service has no HTTP entry point.

### Internal Live team rosters (#584)

An opted-in internal caller can create a team lobby with
`quizmaker.live.teams.internal-enabled=true`. Existing settings create individual
lobbies. The team count defaults to two and is fixed at lobby creation. The host
may assign an admitted member to a team or explicitly allocate all current members
at random. Random allocation uses only the admitted membership identities. Team
sizes differ by at most one. Before locking, the host can inspect and change the
draft allocation through `LiveTeamService`.

Roster commands check the recorded host, current quiz ownership and `QUIZ_UPDATE`.
The session row serializes allocation, admission, membership termination, locking
and start in `READ_COMMITTED`. A fresh command requires the expected roster version.
An exact retry by the authorized host returns the original receipt, including the
original random distribution, after later edits or start. Changing the operation,
version or assignment with the same command ID conflicts. The roster, assignments
and receipt commit together in Live-owned tables.

Locking requires every active membership to be assigned and every team to have a
member. Fresh admissions close at lock. Reconnect still checks current membership
and the original grant. A departure or removal preserves the locked assignment
as historical evidence. Start checks the current members again under the same
session lock. If a team has emptied, the lobby stays unstarted and the host must
prepare a new one.

The creation flag defaults off. V170 preserves individual rows and permits older
individual writers during rollout. The gameplay HTTP routes serve individual Live.
Role-specific roster views belong to #654. The team round, scoring, transport
and activation evidence remain part of the later Live integration.
Keep team lobby creation off in a mixed-version installation.

### Live roster views (#654)

The online roster has separate host and participant GET operations in the Live
OpenAPI group. The host must be the recorded host and the current quiz owner
with `QUIZ_UPDATE`. A participant must have an active account, the original
current Live grant and active membership in an ongoing session.

Individual sessions expose the active participants' session-local pseudonyms
from the lobby onward. Team participants see their own pseudonym before roster
lock and the active members of their own team after lock. The host sees current
draft assignments and lock state. The initial roster policy keeps opponent
membership and profile data private. A membership termination removes the row
from current views. The assignments in a locked roster remain historical facts.

Roster reads own a `READ_COMMITTED` transaction and hold the shared session lock
while reading active membership and assignments. Pagination is sorted by
pseudonym and scoped to the caller's visible projection. Each continuation
rechecks access and returns a conflict if the visible version changed. Routes
require both Live admission and `quizmaker.live.roster.enabled`, which defaults
to off. Team gameplay and activation require their integration evidence.

### Individual lobby admission (#583)

The current host can issue or revoke a grant through the Live application service.
An issued grant names one active account and one session, expires at an explicitly
provided instant and is stored as an SHA-256 digest of a random 256-bit credential.
The grant does not provide general account identity or authorize another session.
Admission resolves the participant from current authentication and checks the exact
grant, its expiry and revocation before disclosing any session-specific outcome.
Issuance and revocation use the database clock. Join samples the same clock when
it reads the grant after acquiring the session lock. A new acknowledgement falls
at or after creation and strictly before grant expiry. For an older lobby with a
future creation timestamp, a grant that expires at or before that timestamp cannot
produce a new membership.

Admission, host start, and round opening lock the same Live session row. A fresh
join can create an individual membership before start or during an active session.
An indexed count of committed memberships under that lock enforces the fixed
capacity. A fresh join after `FINISHED` returns `409 CLOSED`. The membership row
stores the original command, acknowledgement time, and the admission round
version. For a late participant, the
[first eligible round](#late-admission-equal-timestamps) is the first round opened
after admission. The unique session/account key permits only one seat per
account. An exact retry with the original current grant returns the saved
acknowledgement for an unterminated membership, including after the session
reaches capacity or finishes. A different command or grant cannot replace the saved
acknowledgement. Revocation prevents use of the grant and retains past membership.
Removal and reconnect are owned by #653.

`POST /api/v2/live/sessions/{sessionId}/join` is opt-in and documented in the
`live` OpenAPI group when enabled. The request sends the grant in `X-Live-Join-Grant`
and a command UUID in a single JSON object. Trailing content is rejected before
service invocation, independently of the Attempt response acceptance flag. Nginx
forwards API requests and preflight to Spring's configured production CORS policy.
The request quota uses the shared durable store in a Live-specific namespace and
requires explicit configuration. A standalone call finishes the independent quota
charge before opening the membership transaction, which revalidates the account
under its lock. In a compatible caller-owned transaction, both early and late grant
denials mark the transaction rollback-only. The quota charge still commits separately.
After a new membership commits, `quizmaker.live.lobby.occupancy.ratio`
records the share of occupied seats with no identifying labels. Replays and rollbacks
produce no occupancy sample. Short-code exchange, roster and guest admission are
separate integrations.
Public availability is gated by #671.

### Internal individual round progression (#585)

After the existing host start, the round service reports READY at version 1.
Opening the next round advances to OPEN and binds one stable item from the
session's published flat revision in authored order. The publication is the
round's fixed form. Each advance seeks the next item by the indexed authored
position and reads only its ID and position. A newer publication cannot change
the order of an existing session.

The host and system use the same session lock and supply the expected round
version. MySQL time after lock acquisition determines whether a round is due.
The opening time is bounded by the preceding transition, and the deadline is
the opening time plus the session's saved round duration. Closing at or after
the deadline records the deadline as the effective close time, even with delayed
processing. An explicit host force-close records the authorized actor and reason
and may close an open round early. The last close completes round progression.
This does not publish scores or standings.

One immutable row records each transition, with a unique session/version and
session/command pair. The same row provides current state, the exact receipt
and a versioned event source. Replaying a command checks the same operation and
input and, for host commands, revalidates current authority. Another command
for a stale version conflicts. Readers validate the stored event format before
using it for current state or replay. The audit reason must be well-formed
Unicode and is preserved exactly for comparison with a retry. Readers see
committed events under READ COMMITTED. If a service-owned commit has an
unknown outcome, it returns UNAVAILABLE. The caller can repeat the identical
command to recover the saved result or apply it once if the commit did not
succeed. A joined operation and its event still roll back together if the
caller aborts. V160 extends existing sessions additively. A started session
without transitions is READY. Retained transitions follow the Live execution
evidence lifecycle.

The phase-age metric measures time since the persisted opening or closure on
committed reads and new transitions. It uses only phase and format tags.
Replays of older receipts and rolled-back transactions do not report age.

The internal result contains the current round's identity and timing, without
question text, options, answer keys, audit reason or future item IDs. The
trusted expiry entry point exposes only the due transition and uses the saved
deadline. #655 owns due recovery and safe projection. #587 owns event production,
#1006 owns the adapter, and #671 owns activation.

#### Ordinary early closure (#1004)

`LiveRoundService.closeEarly` is an explicit command for the recorded host with
current quiz ownership and `QUIZ_UPDATE`. It applies to the expected opening
version of an individual round. Under the exclusive session lock, it checks
the saved eligibility boundary and the accepted response for the exact round
and item. A committed `LEFT` or `REMOVED` termination excludes that membership.
When no eligible answer is outstanding, an empty waiting set also permits the
host to close. Admission and termination take the same exclusive lock. A response
holds a shared session lock through commit. Those locks order the waiting-set
check with the writes it depends on.

A new command before the deadline returns `ANSWERS_PENDING` while a member still
owes an answer. At or after the deadline it returns `ROUND_DUE` and the existing
due-close path records the saved deadline. A successful early command records
`HOST_CLOSE_EARLY` with the MySQL time sampled under the lock, bounded below by
the opening time. It advances the phase to `CLOSED` or `FINISHED` and commits the
journal, receipt, recovery index and outbox together. A competing operation on the
old opening version sees `CONFLICT`. An exact retry first rechecks current host
authority and then returns the saved receipt, including after the deadline.

### Individual Live membership lifecycle (#653)

Reconnect uses the original #583 grant together with the same currently active
account and its exact retained membership. The grant's expiry stays unchanged.
The service checks MySQL time under a shared session lock, so a reconnect at expiry,
after grant revocation or after the final round cannot restore participation.
Different accounts in the same session can reconnect independently. An eligible
reconnect returns the stored membership identity, admission time and version
without writing or using another seat. A disconnect alone changes no stored state.

The participant can terminate their own membership with `leave`. The recorded
host can remove a membership within their session with current quiz ownership and
`QUIZ_UPDATE`. Both actions exclusively lock the session row, as do admission,
grant revocation and round progression. The first authorized terminal command advances
version 0 to 1 and saves its receipt in the same write. The terminal row retains
the original admission receipt. A retry must use the same membership, operation,
command and original version, and still pass current authority checks. A stale
version or a competing authorized terminal command cannot replace that receipt.
A terminal membership cannot regain authority by replaying its admission.

V161 adds the lifecycle columns and defaults retained admissions to version 0.
Readers check the stored version and lifecycle fields together. An unsupported
combination returns `UNAVAILABLE` before restoring or changing membership.

### Individual Live response acceptance (#586)

The response command reads MySQL UTC time before waiting for locks. The
saved opening instant is inclusive and the deadline is exclusive. The session
must still have the same open round when the command obtains current membership
authority. An already committed close, departure, removal or grant revocation
prevents a new acceptance. The original grant must still be current after the
participant's membership lock has been acquired.

The session lock coordinates acceptance with host phase and membership changes.
An exclusive lock on the caller's membership serializes their submissions while
different participants can answer concurrently. One Live-owned row records the
normalized response, round and item identity, immutable question contract binding,
server receive time and command receipt. It commits in the caller's compatible
writable READ COMMITTED transaction or in the service-owned transaction.
The request must pass the question family's response shape validation before an
exact replay can return its saved acknowledgement with the original receive time.
Replay remains available after the round or session ends while the account,
original grant and membership remain current. An exact retry reconciles an unknown
commit. Invalid request data returns a bounded 400. An unreadable or invalid
stored question prevents new acceptance and returns 503.

The opt-in `POST /api/v2/live/sessions/{sessionId}/responses` lives in the `live`
OpenAPI group. It accepts stable identifiers and returns only response identity,
round and timing evidence. Live preparation binds new sessions through the existing
published-question contract service when responses are enabled. A publication
without a known binding cannot accept a fresh response. V162 adds Live response
storage without backfilling answers. Existing Live data lifecycle and the separate
scoring (#656), state recovery (#655), snapshot/resume (#657) and activation (#671)
contracts still apply.
The recorded seat count and initial admission policy are retained. Newly written
terminal facts follow the Live evidence lifecycle. Recovery after the first
terminal writes preserves them and uses a forward fix if needed. Membership
operations record bounded operation/outcome metrics after commit for successful
decisions. A disconnect timestamp requires actual transport evidence. Normal
round completion from the waiting set, snapshot/resume and public activation
are verified by their respective consumers.

The three HTTP operations are grouped under `live`. They require both
`quizmaker.live.join.enabled` and `quizmaker.live.membership.enabled`. The local
Docker profile enables them for contract checks. The deployment default is off.

### Individual Live due recovery and current-state source (#655)

V163 adds an indexed due-work position to each session. The transition and the
derived position commit together in current writers. A bounded reconciliation
pass compares the indexed version and deadline against the committed journal.
An open round needs its exact saved deadline. A closed round needs an empty
deadline. The worker repairs missing and stale positions under the session lock,
including when an older writer opened a round after a newer writer cleared the
due-work position.

The worker orders due work by deadline and session ID, skips busy sessions and
uses the stored system command to close the expected version. A pass ends at
the greatest eligible key captured at its start. Later work can enter the next
pass, which starts again from the oldest eligible round. A restart can discard
the scan positions. The transition journal owns the phase and answer window.

The internal participant snapshot has a format version, a round-state version
and phase. Versioned memberships use the
[committed round boundary](#late-admission-equal-timestamps) and retained
timestamp-only memberships use their original timestamp rule. A participant
can see the session phase before their first eligible opening. The visible round
details include the round number and saved times, the open round's item reference
and the caller's own accepted-response flag.
It uses current account, grant and membership checks. The source opens its own
READ COMMITTED transaction and rejects a caller with an already active
transaction before checking membership. That keeps the caller's pending answer
out of a snapshot that can leave the application. The phase is stable under
the shared session lock, and the response bit comes from the indexed immutable
response lookup. The source enforces the existing restriction on restoring
membership after the final round.

The scheduler is off by default, and the runtime does not gain an HTTP operation.
The [recovery runbook](../runbooks/live-round-recovery.md) describes the settings,
bounded scans and failure signals. #657 owns the public API and cursor semantics.
Full activation remains with #671.

### Individual Live provisional scoring (#656)

The internal scoring service takes the identity of a server-accepted Live response.
It loads the exact opening transition and verifies the saved question revision and
contract binding before running the question's bound scoring adapter. V1 captures
binary points and exact microsecond timing. Correct answers use the elapsed server
time from opening to receipt. Incorrect answers and eligible unanswered rounds
use the full window fixed at opening, even if the host closes the round early
(A43, R11, Q22 and the 7 December 2026 owner refinement). Speed adds no points.
Unanswered rounds contribute duration through the standings consumer without a
synthetic accepted response or score row. That consumer owns eligibility and
aggregate ordering by points, time and earlier completion.

V164 stores one immutable provisional score per accepted response, with the Live
algorithm version, session configuration version and question scoring contract.
The response link retains the question, round and receive-time provenance. The
service locks the accepted response key in writable READ COMMITTED. Two calls for
that key return the same saved evidence, and another response can score while the
first transaction is open. Joined writes roll back with their caller. Saved facts
can replay without the original scoring adapter. Missing accepted responses are
skipped. Invalid evidence, unsupported versions and persistence failures produce
bounded errors. After an uncertain commit, the caller can submit the same accepted
response identity and recover the existing fact or create it once.

The score follows the Live response evidence lifecycle and has no historical
backfill. The HTTP response receipt, safe snapshot and final assessment path keep
their existing contracts. #658 owns standings and release, and #671 owns public
activation. The internal metric reports only bounded outcomes and the algorithm
version.

### Committed Live round notifications (#587)

Every new round transition written by the current host or recovery service
appends a Live-owned event in the same writable READ COMMITTED transaction.
The transition journal still owns phase and timing. Exact command replay returns
the existing receipt and leaves the event unchanged. V165 adds the queue without
copying historical transitions or changing retained evidence.

The first envelope carries `ROUND_STATE_CHANGED`, format 1, a stable event ID
and the saved round-state version as a per-session sequence. The session ID is
separate routing metadata. The envelope has no phase, item reference, answer,
score, participant identity or moderation reason. Consumers resolve authorized
state through a separate read. Old writers may leave gaps during a rolling
upgrade. #657 owns resync when an event window is incomplete.

Each session has an indexed dispatch head. Workers skip locked or unavailable
heads and claim in independent READ COMMITTED transactions. Publication happens
after claim commit. An acknowledged head promotes the next retained event in
sequence. A claim token prevents an expired worker from changing a reclaimed
head. The adapter must durably deduplicate the event ID and enforce current
subscription authority before any public delivery.

Temporary failures retry after 1, 5 and 15 seconds. Permanent failures, invalid
formats and exhausted attempts quarantine the head and stop dispatch for its
session. Other sessions keep moving. The [Live runbook](../runbooks/live-round-recovery.md#committed-round-notifications)
describes uncertain outcomes, observability and the activation gates. Delivery
is off by default. #657 owns the public snapshot and cursor, #658 owns standings,
and #671 owns end-to-end activation.

### Individual Live scoring recovery (#1005)

V174 adds an indexed work queue keyed by the accepted response ID. The response
writer creates the work in the acceptance transaction, and an authorized exact
replay returns the saved acknowledgement. The dedicated worker uses the existing
scoring adapter and the saved opening, response and revision evidence. It commits
the score and removes the pending work in one independent READ_COMMITTED
transaction. A failed or interrupted attempt leaves the accepted response
intact, including when the participant quits the application or leaves the
session. Leaving still prevents HTTP replay.

One persisted cursor scans bounded primary-key pages for accepted responses
written before V174. The worker skips locks held by other operations and delays
an unsuccessful item using the storage clock. Standings remain a read of the
saved release policy and committed score facts. In END_OF_SESSION, the final
closed round and the last outstanding score make the table eligible for release.
The [Live runbook](../runbooks/live-round-recovery.md#individual-response-scoring-1005)
describes the worker flag, retry settings and rollout order. #671 owns public
activation.

### Individual Live HTTP recovery (#657)

The participant snapshot and resume operations require the current authenticated
account, original Live grant, and active membership. A finished session cannot
be resumed as a participant. The host operations require the recorded host,
current quiz ownership, and `QUIZ_UPDATE`. Each read opens its own READ COMMITTED
transaction. A shared session lock keeps the committed snapshot and its replay
boundary consistent. Round fields appear only when visible to the caller. The
open item is omitted after close, and participants see only their own answer
status. Hosts do not receive participant answers or answer status.

Each response includes the current snapshot and a new cursor. The cursor is
signed for the session, subject, and role and expires 15 minutes after issuance.
The client sends it in `X-Live-Resume-Cursor`. A usable cursor returns up to 64
contiguous outbox notifications in ascending version order. The notification
IDs are stable across retries and transport delivery. A gap, unsupported format,
unusable cursor, or larger backlog returns the current snapshot and an empty
event list. Clients replace their local state, then use the returned cursor.
The HTTP read does not depend on dispatch acknowledgement or transport health.

The HTTP operations are opt-in via `quizmaker.live.resume.enabled` and the
existing Live admission flag. They require an online request. Clients and
future transports must recheck authority when reconnecting and must use
`eventId` to deduplicate overlapping deliveries. #671 owns public activation,
including enabled writers, transport authorization, and retained-event evidence.

### Individual Live standings (#658)

Live derives each view from the session's committed opening and closing
transitions, membership history, accepted response times, and immutable
provisional scores. Unknown opening, closing or membership formats make a
derived view unavailable until that history can be interpreted. Admission
takes effect from the next eligible opening. Leaving or removal ends coverage for future rounds,
and an already accepted result remains attributable to the same session-local
pseudonym. The captured answer window and the committed acceptance remain
authoritative after a backward clock step at close or removal. Termination
captures the current committed round version under the same session lock as
round closure. An eligible round closed before termination retains its
unanswered time. Receipts written before version capture retain the legacy
timestamp comparison. A missing
score for an accepted answer is pending. An eligible unanswered closed round
uses the window fixed at opening, including after force-close. Standings sort by
total points, total tie time in microseconds, last accepted completion, and
pseudonym for deterministic order.

The session selects an immutable standings policy at creation. Existing sessions
receive `CONTINUOUS`. The participant view exposes scored changes as they commit
under `CONTINUOUS`. `END_OF_ROUND` exposes the latest closed range whose
accepted responses have been scored. `END_OF_SESSION` waits for the final close
and scores. `HOST_RELEASE` exposes the last version explicitly selected by the
current host. `NEVER` hides standings for both roles. The other policies allow a
host preview. A hidden or pending participant response omits entries and version.

Reads recheck current authority in a standalone READ COMMITTED transaction. The
participant must still hold their original current grant and active membership,
including for a released final table. The host must still be the recorded host,
own the quiz, and have `QUIZ_UPDATE`. These reads use the existing shared Live
session lock. The manual command serializes on that session and captures a
versioned, bounded snapshot and command receipt in one commit. Identical retries
return the original receipt after current host authorization. Pages are scoped
to the role, session and visible version, so a changed view requires restarting
at the first page. The standings counter distinguishes pending reads, released
pages, acknowledged publications and exact replays using bounded outcome labels.
A successful read that examines pending scores records the age of the oldest
accepted unscored response in seconds, using the MySQL statement clock. The
sample carries only the operation, policy and format. It can capture scoring
delay even while a previously released range remains visible.

Confirmed score revisions enter through a trusted internal port. A higher source
version supersedes the earlier evidence, while an exact replay is safe and a
changed replay conflicts. An invalidated response contributes no points.
Original evidence is retained. A manual release stays on its selected snapshot
until the host explicitly publishes a newer view. The current environment has
no caller that adjudicates corrections.

The new HTTP routes use the `live` OpenAPI group and private, no-store responses.
They are gated by `quizmaker.live.standings.enabled` and Live admission. The
ordinary snapshot and resume contracts stay separate. #671 owns the activated
composition of response acceptance, scoring, standings, and authorized event
delivery. Team standings require the separately owned team capability.

### Live outcome retention and recovery (#1052)

`LiveRetentionService` owns bounded internal preview, removal and replay for a
single installation, optional organization and Live session. The
[retention contract](retention-and-erasure.md) governs the separate clocks.
Preview pages use a keyset of at most 50 targets. Each removal rechecks the
current scoped grant, saved purpose, control version, source fingerprint and
preservation decision under the session lock. Missing classification, unsupported
policy, a stale reference or unresolved protection leaves the target pending.
An ambiguous actor or scope gets no preview or removal.

* Raw events use the [#1007 worker](../runbooks/live-round-recovery.md#raw-live-event-retention-1007),
  its UTC database cutoff, dispatcher acknowledgement and active session holds.
  Both entry points write the same V235 evidence. The 90 days apply only to
  the queued event. A gap still leads to a fresh authorized snapshot.
* A finished individual v1 membership can retire with its own grant, responses
  and settled scores when a trusted decision confirms the entire set under its
  saved personal or formal purpose. A queued or missing score, correction,
  manual standings publication or team roster blocks this path. Another
  participant's facts survive and the normal standings projection still
  determines visibility. Session settings alone establish no outcome purpose.
* Shared round history requires separate authority, a finished individual
  session, a drained stream and no remaining grants, memberships, publications,
  team roster or raw events. The session command receipt remains. A retirement
  receipt prevents its reuse as an empty game. Graphs exceeding 1,024 responses
  per membership or 1,024 transitions per history stay pending in their entirety.

V235 records the original command, scope, versions, digest, purpose, actor and
working removal time with the deletion and #698 audit. It stores no answers,
grant credentials, release payload or audit reason. On an uncertain commit,
retry the same identity and input in a fresh transaction. An existing receipt
must match and the exact target must be absent. A changed command conflicts.
The raw sweep uses its committed cursor and original event identity. Working
removal starts the 30-day backup deadline once. Backup proof stays pending
independently of local replay.

Before recovery traffic, isolate the restore and discard old connections,
workers and process state. The installation must independently retain committed
receipts and authenticate their scope, original times, ordering, snapshot,
lineage and complete coverage, including any earlier removals. A database
restored from that snapshot cannot certify itself. Replay consumes one ordered
step per transaction and checkpoints it with audit. A scheduling hold can
defer new work but cannot reverse an earlier erasure. A preservation conflict
keeps replay pending. Changed evidence, unproven absence or an unresolved
survivor check keeps the session unavailable. Only the same fully verified
window opens session, admission, resume, standings, scoring and delivery paths.

**Activation** requires V235, a durable installation setting
`quizmaker.live.retention-managed=true` on every reader and worker, and exactly
one trusted local `LiveRetentionControl` adapter. The adapter must pin authority
and preservation through commit and verify surviving state, including scores,
releases and dispatcher positions. Keep the setting enabled even if the adapter
is unavailable. Existing unmanaged installations have no automatic outcome
classification. This change supplies neither a production evidence provider
nor an offline command. #851 owns integration and #845 installation recovery
proof. Team and unsupported reference graphs require separate writer and
recovery evidence. After any writes, preserve the receipts and use a compatible
forward fix.

### Live orchestration

```text
LiveSession
├── host
├── lobby
├── participants
├── teams
├── current phase
├── current round
├── synchronized form item
├── answer window
├── provisional scores
└── leaderboard release
```

Live policy may define:

- admission rule;
- participant capacity;
- late joining;
- team membership;
- synchronized or individualized forms;
- speed-based scoring;
- answer-window duration;
- reconnection;
- participant elimination;
- leaderboard release.

The server clock controls all phase transitions.

Live orchestration may reuse ordinary form items, response contracts, and grading strategies, but it must not add live-specific branches throughout the ordinary attempt service.

[Q19–Q22](./decision-register.md#quiz-certificate-batch-approved) approve host-managed teams with a random-allocation action before lock, default two teams and a nonempty team count bounded by participants/overall capacity. [Q32](./decision-register.md#quiz-certificate-followup-approved) balances random allocation with team counts differing by at most one, without ability/profile-based placement. The host can inspect/edit before locking; persist the allocation rather than reshuffling after reconnect. Individual late joins begin at the next round, while locked team rosters remain fixed. Disconnect alone does not remove a participant from early-close waiting, but explicit authorized removal does. For equal scores, sum correct-answer server elapsed time plus full effective durations of other rounds; keep the existing score/time/earlier-completion ordering and no speed bonus to points. Visibility, capacity and release restrictions remain; event-window/recovery and random-allocation conformance evidence still need preparation.

---

## Offline Boundary

Offline behaviour is explicit opt-in functionality, not a general permission to execute without the server.

[#682 D18–D20](https://github.com/Gegcuk/QuizMaker/issues/682) limits Offline v1 to untimed personal free practice with a precomputed fixed form. Packages are subject/attempt-bound, not device-bound, use versioned authenticated encryption, and last at most seven days bounded by attempt/capability expiry. Formal, timed, progressive, Adaptive, Branching and Live execution are ineligible in v1.

An offline package may contain:

- participant-safe immutable form data;
- package version;
- package expiry;
- integrity information;
- display order;
- already authorized participant instructions.

It must not contain:

- correct answers;
- unreleased explanations;
- capability secrets;
- grader data;
- privileged policy internals.

While offline, the client may:

- display already delivered package content;
- collect local drafts or queued commands according to the client contract.

It may not:

- start an attempt;
- authorize a participant;
- choose adaptive questions;
- evaluate branches;
- extend the form;
- trust its clock for final timing;
- grade answers authoritatively;
- release results.

Every replayed command is revalidated after reconnect.

### Offline practice contract v1 (#579)

The issuance boundary supplies explicit opt-in, current participant view authority, the exact
subject and attempt binding, and the verified saved policy, quiz revision and full participant-safe
presentation. A candidate requires active untimed personal free practice with a complete flat
precomputed form, all-at-once delivery and free navigation. Sequential navigation remains online
because the offline queue has no navigation command.

The form ID, schema version, and each item ID and position must match the saved order. Resolve each
selected source item against the exact saved revision. A partial presentation, missing source
evidence, a top-level attachment, or inline media that still needs online authorization makes the
form ineligible. Images attached to unselected source items do not affect eligibility. Portable
media needs its own verified delivery path.

The plaintext manifest has three fields: `header`, `form`, and `commandTypes`. The header records
the manifest version, package/subject/attempt/form IDs, the form schema version, the lifecycle
version at issuance, the UTC issuance/expiry instants, and the algorithm and key versions. Each
form item uses `type` to interpret its participant content; item and option arrays preserve their
saved order. The schema contains no scores, answers, explanations, private references, or capability
material. The future download media type is `application/vnd.quizmaker.offline-package` and carries
the encrypted artifact. Keys and integrity metadata for that envelope belong to #580.

Expiry is exclusive and is the earliest of seven days after issuance and any verified attempt or
capability expiry. The caller supplies positive maximum item and byte limits. There are no package
size defaults. Count the exact UTF-8 manifest when writing to a provisional sink, then check the
complete encrypted package size before making it available. The #580 adapter must authenticate the
bound metadata before replay uses it, verify supported algorithm and key versions, and discard a
partial artifact on failure. For rotation, keep a decryption key available only for the supported
package window and approved operational overlap. Retiring a key cannot extend any package lifetime.

Replay validates the full envelope first: version 1, ordered contiguous positive sequence numbers,
unique command IDs, and D09 ceilings of 500 commands, 5 MiB encoded input, and 32 KiB per textual
response unless a command's existing contract is stricter. Draft save/delete uses the saved policy's
draft permission. Confirmed answers and an optional last terminal submit go through their ordinary
online handlers. A terminal submit carries no answers and retains the online completion check.

Every command reauthorizes the participant and rechecks the package/form binding, server receipt
time, and current expiry. A fresh command requires the exact next sequence and current lifecycle
version. A verified repeat of an already committed sequence can return the original receipt while
authorization and expiry checks still pass. A final-submit replay uses the durable acknowledgement
for that exact command and offline sequence. Its attempt must be submitted at the same version as
the acknowledgement, exactly one version after the command's original expected version. Missing
or inconsistent acknowledgement evidence is stale state. Conflicts, gaps and stale state stop
replay and request resynchronization. A cursor is returned only after the scope and expiry checks
pass. The adapters for #581 and #652 own transaction composition, ordinary command payload
validation, durable receipts, replay cursor updates and stopping on the first denial. #652 must
preserve the online final-submit handler's verification of the retained voluntary submission
before returning the original acknowledgement. No partially applied final submit is permitted.
### Protected offline package issuance (#580)

Issuance is an explicit internal participant operation. Before any package lookup, resolve the
authenticated participant, lock their own attempt binding and the canonical lifecycle root,
and confirm current view access. Require the committed publication-practice start for the same
subject and revision. An assignment binding or missing positive start evidence cannot qualify.
New issuance uses the existing verified saved form and option order, participant-safe projection,
and captured language. A form whose complete presentation is unavailable or contains nonportable
stimuli cannot produce a partial package.

There is one issuance per attempt. The same command ID, form, and original expected attempt
version can return the same package and bytes while current access, active attempt, expiry,
revocation, visibility, limits and cryptographic checks still pass. If the saved policy hides
accepted items, a committed accepted answer prevents returning the full package. When revisits
are allowed, later answers do not change the exact replay. Both replay and verification apply
current byte and item limits. The store bounds transferred ciphertext and the authenticated
manifest supplies the actual item count. Another issuance command conflicts while the
package is usable. Expiry and revocation close issuance for the attempt. Revocation and expiry
do not modify the underlying attempt, online response commands, or result release.

The Java AES-GCM adapter writes the bounded UTF-8 manifest directly into the encryption sink.
The v1 stored envelope contains a random 12-byte nonce, ciphertext and a 16-byte authentication
tag. The tag covers the immutable package binding (including command identity, form and state
versions, issuance and expiry) and the contents. Issuance authenticates the new envelope using
the exact recorded key version before persisting it. Installing a new active key does not rewrite
earlier packages or extend expiry. The
installation supplies the separate keyring and determines which earlier versions are still
readable under D19. Missing keyring configuration fails closed.

The JDBC store commits the encrypted payload, its issuance evidence, and a single-use attempt
marker together. A successful return inside a caller's READ_COMMITTED transaction is provisional
until that caller commits. Revocation discards the payload. Expired bytes are unavailable even
before bounded storage maintenance clears them. Detailed issuance metadata is retained until
package expiry plus 30 days. The remaining marker records only that this attempt already used
its one issuance and follows the attempt lifecycle. The internal storage operations implement
the retention boundaries. Scheduling and keyring provisioning belong to operational activation.

#581 and #652 own command execution. #691 must prove local client consumption, verified key
provisioning and rotation, retention execution, and end-to-end offline behavior before public
activation. The server key is never a client credential.

### Authorized offline package download (#651)

`GET /api/v2/attempts/{attemptId}/offline-packages/{packageId}` requires bearer authentication,
the existing participant `ATTEMPT_READ` authority and current access to that exact package and
attempt. Authenticate the complete stored envelope and its binding in the existing participant
verification transaction before returning any file bytes. The response writes the bounded encrypted
payload after verification ends. It does not keep a database transaction open while the recipient
reads the response. An authorized download returns the original envelope and its recorded metadata.
The envelope carries its authentication tag. Downloads use `Cache-Control: private, no-store`,
an invariant attachment name, and the exact encrypted length. A `Range` request returns the full
file with `200`; repeat the same GET to restart an interrupted transfer. The download does not
change the package or extend its expiry.

Wrong, unknown, revoked, stale, expired, ineligible, unsupported, oversized or corrupt packages
share `404`. Authentication failures use the existing `401` boundary. Store or verification
outages produce a generic `503`. The authorized account shares one download quota across
instances. A committed permit consumes quota before package lookup, including on attempts that
later return `404` or an operational error. A throttled request receives `429` with `Retry-After`.
If quota storage is unavailable the download fails closed. The quota uses a separate digest
namespace in the existing atomic store and does not consume authentication quotas.

`quizmaker.attempts.offline-download.enabled` is off by default. An enabled installation supplies
`max-items`, `max-package-bytes`, `requests-per-window`, and `window-seconds` under
`quizmaker.attempts.offline-download`. Use the same authentication limiter key on every instance.
Provisioning and public rollout belong to #691. A cross-origin web deployment must expose the
four `QuizMaker-Offline-*` metadata headers to its allowed client origins. The bounded download
metrics cover authorization outcomes, preparation duration and authorized bytes. A successful
authorization records bytes prepared for the response, not bytes acknowledged by the client.
The existing verifier separately records corrupt envelopes.

### Offline draft replay (#581)

`POST /api/v2/attempts/{attemptId}/offline-packages/{packageId}/draft-replay` belongs to the
`offline` OpenAPI group. It requires an authenticated bound participant with current
`ATTEMPT_READ`, `ATTEMPT_CREATE` and the quiz authority required by the ordinary draft path.
The saved policy must permit ordinary private drafts. The request contains versioned
`SAVE_DRAFT` and `DELETE_DRAFT` commands and follows the D09 size limits. The existing
per-response byte limit and the 10,000 Unicode code point limit for each `OPEN` answer and
`FILL_GAP` entry are checked for the whole queue before command processing.

Each command owns one READ COMMITTED transaction. Under the current attempt and package
locks, the server checks authority, scope, expiry, sequence and lifecycle before invoking
the ordinary draft handler. The request authenticates the bounded stored artifact once and
checks its immutable binding and current revocation and expiry per command. V157 binds the
package sequence and command UUID to the existing command identity. Changes to a draft, its
canonical receipt and its sequence commit together. Deleting expired package metadata removes
its sequence bindings through the foreign key. Canonical receipt retention follows D08.

On conflict, receipts for commands that already committed remain valid. An authorized
response can carry those receipts and the next sequence and current attempt version. A denied,
revoked or expired package, or a terminal attempt, does not expose progress. An exact retry returns the canonical
original draft version and status, after fresh access checks. When the outcome is unknown,
the client repeats the same queue and the same command UUIDs. Accepted responses and terminal
submission belong to #652.

`quizmaker.attempts.offline-draft-replay.enabled` defaults to off. An enabled installation
supplies `max-items`, `max-package-bytes`, `requests-per-window` and `window-seconds` under
`quizmaker.attempts.offline-draft-replay`. The existing atomic quota store admits requests before
parsing the body, using a dedicated account digest namespace. The quota is independent of package
downloads. A denied request receives `429` with `Retry-After`; an unavailable quota store
produces `503` before command processing. Installations sharing one quota use the same signing
material. Key provisioning, operational limits and public activation belong to #691.
Operational SQL failures in the replay sequence and quota stores discard driver diagnostics
before their transaction boundaries handle the failure. Replay records bounded `reason` tags,
including `expired` for package expiry and `unavailable` for an operational failure.

### Offline accepted-response and final-submit replay (#652)

`POST /api/v2/attempts/{attemptId}/offline-packages/{packageId}/replay` is in the
`offline` group. The authenticated attempt participant needs current `ATTEMPT_READ`,
`ATTEMPT_CREATE` and quiz authority. The versioned request accepts `SUBMIT_ANSWER` and
an optional final `SUBMIT_ATTEMPT` with `completionConfirmed` and no answers. Both
replay routes use one sequence per package, with the limits and encodings from D09
and the existing online answer limits. The server validates the whole queue's shape
and limits before invoking any command. The offline replay schema rejects unknown
fields in answers, including inside `FILL_GAP` and `MATCHING` entries.

Each command rechecks the locked package, saved binding, current access and server
expiry. The request authenticates the immutable encrypted artifact once and does not
return its content. Each command and its canonical receipt and sequence entry commit
together in one READ COMMITTED transaction. A stopped queue leaves earlier commits
intact. An authorized conflict can include preceding receipts and the current next
sequence, execution state and attempt version. An unavailable, revoked or expired
package does not disclose progress. Exact retries reuse the complete command and its
sequence and UUID. An ordinary online receipt cannot claim an offline sequence.

The online handlers still validate the saved response contract, allowed actions,
expected version and completion. A submitted attempt permits recovery of bound
receipts under current access and package expiry. Final-submit recovery also requires
the existing canonical proof of voluntary submission and the exact submitted version.
Missing or inconsistent proof during exact recovery returns `409`. Corrupt server evidence
encountered during first submission returns `503` after rollback. An unknown outcome can be
reconciled by retrying the same queue. Receipts contain
identities, versions and the replay indicator, without answers, grades or disclosure data.

`quizmaker.attempts.offline-final-replay.enabled` defaults to off. When enabled,
configure `max-items`, `max-package-bytes`, `requests-per-window` and `window-seconds`
under `quizmaker.attempts.offline-final-replay`. A separate durable per-account quota
is admitted before body parsing. Instances share the quota store and key. Quota
exhaustion returns `429` and `Retry-After`. An unavailable quota store stops processing.
The `quizmaker.attempt.offline.final-replay` counter and duration timer use bounded
outcomes without account identifiers or response content. The `.batch-size` summary records
one command count per validated request, including a queue stopped on its first command.
Provisioning and public activation remain under #691.

### Offline package retention and recovery (#1051)

`OfflineRetentionService` previews one identified personal-practice package and
pages security evidence using an opaque local continuation. The installation
supplies the operator, exact attempt and participant scope, policy version and
current protections. Preview and apply distinguish supported evidence from
pending classification. Each working request binds an operator, policy version,
exact target and stable operation ID. Issuance metadata and the package's sequence bindings
expire at the stored package expiration plus 30 days. The expiry and revocation
paths clear package bytes. The minimal security journal records issue, revoke
and first application of a queued command in the source transaction. It stores
package reference, version, event kind and time. Security events expire
individually after 90 days. Package metadata deletion preserves the separate
security journal, the single-use marker, accepted answers and D08 receipts.

Apply uses the canonical lifecycle lock shared by issuance and replay. The
removal, its durable receipt and required execution audit commit together.
Operator holds can stop working removal. A preservation conflict can also
stop protected access and replay. Retrying a committed request returns its
original removal time and backup deadline. Backup completion is independent.

Use the installation-owned `OfflineRetentionAuthority` and
`OfflineRestoreControl` with `quizmaker.attempts.offline-retention-managed=true`
on each Offline writer and reader before relying on managed recovery. The
trusted adapter supplies local, transaction-pinned authority and independent
committed removal coverage, including the exact snapshot, lineage, attempt and
the outcome of core recovery. It also certifies the exact issuance or positive
proof of no issuance, the complete retained sequence bindings and the exact
retained security events after all committed removals. The adapter pins these
proofs for the restore window. New writers must be present on every node before
the installation claims complete coverage. Historical telemetry and quota rows
do not supply security-journal evidence.

Each recovery step takes the same lifecycle lock and applies the next verified
change to its exact package or event. If package metadata is present, verify it
against the issuance proof before applying any removal in that step. A mismatch
leaves the restore checkpoint and the affected records intact. Only independent
absence evidence lets the step settle a target absent from the restored snapshot. Commit removal, the
single-use marker, original journal fact, audit and checkpoint together. A
replayed revocation also restores its original security event ID and timestamp.
An older V219 removal fact with no event ID requires that ID from independent
evidence. The normal event cutoff still applies.

After the removal positions, each step checks one verified sequence binding
against the restored row or inserts that exact binding if the artifact exists.
Recovery then reconciles one retained security event per step in binary ID
order. `ISSUED`, `COMMAND_APPLIED` and `REVOKED` use their original IDs and
timestamps. A bounded index probe detects any extra event between proved IDs
or after the last one. An erased event is excluded from the retained proof.
The terminal step verifies the sequence boundary and preserves the single-use
marker even when the snapshot predates issuance. Each restored record commits
with audit and its checkpoint.

If security events survive without package metadata, V220 binds them to the
verified installation, attempt, subject and package. Scoped cleanup can then
use each event's original 90-day cutoff. Cleanup drops the binding when it
removes the last event and preserves the attempt's single-use marker. A missing
package stays unavailable. Repeating a completed recovery returns the original
result. Older checkpoints require a fresh authenticated window that also
covers retained security events before managed access can resume. Pending or
conflicting evidence keeps issuance, download and command replay unavailable.
Installation backup durability, expiry and the client rollout are separate
proofs under #845, #1058 and #691.

#### Offline outcome metrics

The consuming adapters record counters at the final outcome of each operation. Emit one
eligibility sample per evaluation and one issuance sample per issuance request, after commit for a
new package. For replay, emit one sample per processed command, or one batch rejection if envelope
validation ends the request before command processing. A forwarding decision alone is not a
committed command.

| Counter | Allowed `outcome` values |
|---|---|
| `quizmaker.attempt.offline.eligibility` | `eligible`, `rejected` |
| `quizmaker.attempt.offline.issuance` | `issued`, `reused`, `rejected`, `failed` |
| `quizmaker.attempt.offline.replay` | `applied`, `receipt_returned`, `resync`, `batch_rejected`, `failed` |

The issuer also records verification outcomes (including authentication-tag corruption),
operational crypto and storage failures, and the committed encrypted byte count.

Allowed values of `version` are `v1` for a verified supported version and `unknown` for missing,
unverified, or unsupported versions. Unsupported versions use the reason `unsupported_version`.
Do not add new tag values for incoming numbers or strings. The only `reason` values are `none`,
`invalid`, `unsupported_version`, `denied`, `ineligible`, `expired`, `limit`, `sequence_gap`,
`unavailable`, `conflict`, and `stale_state`. Use `none` for success and `unavailable` for operational
failures. Do not use identities, content, keys, client input, or exception messages as tags.

---

## API Representation Boundaries

A universal `QuestionDto` with nullable privileged fields is prohibited.

Separate purpose-specific schemas are required.

### Authoring representation

May contain:

- answer keys;
- explanations;
- rubric;
- internal metadata;
- unpublished content;
- validation warnings.

### Participant representation

Contains only:

- delivered question content;
- visible options in saved order;
- response schema;
- permitted instructions;
- current allowed actions;
- permitted timing summary.

### Answer acknowledgement

Contains:

- accepted submission reference;
- answer state;
- server timestamp;
- permitted feedback;
- updated actions;
- updated lifecycle state.

### Grader representation

Contains:

- submitted response;
- permitted participant context;
- immutable rubric;
- current grading state;
- previous decisions where authorized.

### Review representation

Contains only categories currently released by the review policy.

### Reporting representation

Contains authorized result and aggregate projections, not authoring DTOs.

---

## API Contract Principles

Every public operation must:

- belong to one logical grouped OpenAPI document;
- use named request and response schemas;
- define authentication or capability authorization;
- define expected RFC 7807 errors;
- define idempotency where mutating;
- define concurrency and stale-version behaviour;
- define ordering;
- define pagination and filtering where lists are exposed;
- preserve additive client compatibility;
- avoid exposing internal policy implementation details.

A participant-facing policy summary may expose:

- duration;
- attempt count;
- navigation restrictions;
- feedback timing;
- deadline;
- whether answers may be changed.

It should not expose:

- hidden strategy thresholds;
- answer-key metadata;
- candidate question bank identifiers;
- private accommodation rationale;
- internal security rules.

---

## Command Model

Attempt interactions should be represented as application commands rather than controller-specific mutations.

Candidate commands:

```text
StartAttempt
ViewAttempt
SaveDraft
DeleteDraft
DeliverCurrentItem
RequestNextItem
NavigateToItem
SubmitAnswer
SubmitSection
RequestPause
ResumeAttempt
SubmitAttempt
ExpireAttempt
ReleaseResult
ReleaseReview
```

Each command:

1. resolves actor and subject;
2. loads immutable policy and form;
3. checks lifecycle;
4. checks timing;
5. checks assignment and capability state;
6. validates the command;
7. applies one atomic transition;
8. records required evidence;
9. returns the updated participant-safe representation.

---

## Persistence Model

A possible conceptual schema:

```text
quiz
quiz_revision
question_revision
quiz_revision_section
quiz_revision_case_block
quiz_revision_item
question_option_revision
rubric_revision

run_preset
run_preset_version

assignment
assignment_version
assignment_audience
assignment_capability

attempt
attempt_participant_subject
attempt_policy_snapshot
attempt_form
attempt_form_item
attempt_form_option_order
attempt_progressive_decision

answer_draft
answer_submission
answer_submission_version

grading_record
manual_grading_queue
grade_decision
grade_decision_supersession

attempt_result
result_release
review_release
certificate

attempt_command_idempotency
attempt_execution_event

learning_session
learning_form_item
learning_schedule

live_session
live_membership
live_team
live_round
live_response
```

The exact table split may differ, but ownership and immutability boundaries must remain clear.

### Database rules

New persistence uses additive Flyway migrations with:

- foreign keys;
- uniqueness constraints;
- check constraints where appropriate;
- optimistic version fields;
- indexes for start eligibility;
- indexes for resume and grading queues;
- bounded idempotency retention;
- explicit retention ownership;
- no destructive reinterpretation of legacy rows.

JSON policy snapshots should be accompanied by searchable typed columns only where operational queries require them. The JSON snapshot remains authoritative for the attempt.

---

## Snapshot Versioning

Each persisted policy, form, response contract, grading algorithm, graph, and scheduling strategy requires a version.

Example:

```text
policySchemaVersion: 1
formSchemaVersion: 1
selectionAlgorithm: stratified-random/v2
questionOrderingAlgorithm: seeded-fisher-yates/v1
gradingAlgorithm: mcq-partial-credit/v3
responseContract: multi-option/v2
```

Unknown versions fail closed.

The system must not:

- assume the latest implementation;
- silently migrate at read time;
- replace an unknown strategy with a default;
- regenerate a historical form.

Operational tooling may later support controlled offline migration, but it must not happen implicitly during participant requests.

---

## Hashing and Integrity

Useful integrity values include:

- policy hash;
- form hash;
- revision content hash;
- response-contract hash;
- execution-event chain hash where approved.

Hashes support:

- corruption detection;
- audit evidence;
- duplicate detection;
- operational comparison.

A hash is not a replacement for storing the actual immutable evidence.

If a persisted hash does not match:

- do not regenerate from mutable content;
- stop the affected operation safely;
- record an operational incident;
- return a non-sensitive support-oriented failure.

---

## Execution Trace

### Dark transactional trace storage (#538)

`ExecutionTraceService.append` stores internal evidence only and requires an existing caller
transaction. It neither executes nor authorizes a business command. The initial typed v1
vocabulary is `ATTEMPT_STARTED`, `FORM_CREATED`, `QUESTION_DELIVERED`, `ANSWER_SUBMITTED`,
`ANSWER_LOCKED`, `ATTEMPT_SUBMITTED`, `AUTOMATIC_GRADE_PRODUCED` and `RESULT_RELEASED`.
Defining an evidence type does not implement or activate its producer. Other event types and
versions fail closed; future capabilities extend their own explicit contracts.

V90 adds `attempt_trace_stream`, `attempt_trace_identity` and `attempt_trace_event`. A stream
references an existing target lifecycle and authenticated-subject binding plus an immutable
policy snapshot and form from the same quiz revision. Its scope cannot change on replay.
There is no legacy backfill, inference from mutable quizzes or cascade deletion. The subject
reference is the existing attempt binding, without copying user IDs or contacts into events.
The policy snapshot retains its original hash. No form fingerprint is fabricated before the
separately owned fingerprint contract is available; document content is never read or hashed.

Appending locks the stream root and reserves a globally unique server event UUID. Reserving
an existing identity row before replay lookup avoids shared absent-key gap locks between
unrelated first appends under `REPEATABLE_READ`. The reservation, event and sequence counter
commit or roll back with the caller's business writes. Identical scope/type/actor/metadata
returns the original sequence and server timestamp, including after restart or a lost commit
acknowledgement. Changed semantic data or cross-attempt reuse conflicts. Sequence order is
the serialized append order, not timestamp order or a promise about which racing caller wins.
Rolled-back allocations consume no sequence. No automatic deadlock or database retry occurs;
an uncertain commit must be reconciled in a fresh transaction with the same identity/data.

There is no arbitrary JSON, text, map or extension payload. Metadata is limited to an internal
command reference, optional form-item reference, optional paired typed lifecycle states and a
closed reason code. The actor is participant or system. Constructors, exact enum parsing,
database checks and form-item foreign keys reject unsupported or incompatible values.
Diagnostics omit identities and rejected values. Counter/tail inconsistencies, unknown stored
versions and corrupt metadata fail closed. The writer exposes no event update/delete method;
this boundary does not change database-administrator privileges or implement retention jobs.

The repository's sequence cursor reads at most 100 rows per call through the attempt/sequence
primary key. This is an internal I/O bound, not a public pagination or learning allowance.
It is not the protected purpose/authorization query service (#540) or operator HTTP API (#627).
Metrics use only fixed version/type/outcome labels; `append_returned` and `replay_returned`
describe the method return, not successful commit of an outer transaction. Telemetry failure
cannot replace a business result or commit partial evidence.

`ExecutionTraceTest` and `ExecutionTraceMySqlIntegrationTest` cover the structural allow-list,
real prerequisite persistence, immutable replay, reached-write rollback, concurrent append and
identity conflicts, stale snapshots, restart/commit ambiguity, real MySQL deadlocks and JDBC/JPA
transaction composition. Multi-parent fixtures measure one bounded SQL query per repository
page and inspect the primary-key plan; no JPA relationships or document content are loaded.
These are component persistence proofs, not completed start/answer/grading/release integrations.
Their real producers remain owned by #600/#543/#529/#603/#556 and activation by #609.
Existing legacy routes, grading, immediate practice feedback and public schemas remain unchanged.

Approved A29's 90-day-after-terminal retention and documented hold exceptions remain separate
from this writer. Cleanup/hold execution and protected query behavior require their owning
implementations. Disable unused code before first target writes; after writes, preserve evidence
and use additive forward fixes rather than destructive schema downgrade.

### Protected internal trace queries (#540)

`TraceQueryService` is a separate internal read boundary over the existing #538 stream, not a
participant route or operator HTTP endpoint. It requires authentication and exactly one trusted
`TraceQueryContextReader`. That reader resolves the current caller's exact resource/scope,
purpose (`DISPUTE` or `OPERATIONS`) and `READ_PAGE` operation, independently of request IDs or
global roles. Missing, ambiguous, denied or mismatched context fails before trace SQL. Every
continuation reauthorizes. Real operator grants, required access audit and their HTTP mapping
remain #627/#698 integration gates; the query does not grant a role or activate a route.

The context reader also supplies current evidence availability: `AVAILABLE`, `EXPIRED`,
`RETAINED_AWAY` or `UNKNOWN`. These are trusted governance facts, not age guesses or HTTP input.
A29's retention and documented hold exceptions remain unchanged. #699 owns actual retention,
hold and erasure execution. Missing/unknown facts fail unavailable; explicit expiry and retained
away return distinct bounded errors. A missing stream with claimed available evidence is corrupt,
not proof of deletion or an invitation to reconstruct history. Only an existing valid empty
stream returns a successful empty page. No cleanup, hold or retention clock is implemented here.
Context integrations must retain necessary authority/governance protection until the read commits
and perform no remote I/O while that transaction is held.

Queries own read-only READ_COMMITTED or join compatible RC, using the existing composition guard
before context/domain work. Incompatible callers are rejected rather than suspended. The #538
writer's separate transaction and RR compatibility contracts remain intact. A joined return is
provisional until its caller completes; query execution performs no business writes or retries.
An audited consumer that needs an atomic audit write owns a writable RC transaction and joins
the query to it; this reader must not invent an independent audit commit or suspend the caller.

Ascending pages retain the existing maximum of 100 events and use the attempt/sequence primary
key. One scalar statement reads the stream and physical tail in the same snapshot, rejecting a
counter/tail mismatch. The first page captures a sequence upper bound; subsequent pages retain
that cut while later appends can commit independently. Each page checks the complete expected
contiguous range before returning anything. Missing rows, unknown versions, corrupt enum/state
values and scope inconsistencies fail without a partial page.

The versioned, bounded Base64url cursor contains a metadata-only scope/purpose/operation digest
and sequence positions, without raw resource IDs. It is an untrusted continuation position, not
a credential, signature or saved-content integrity proof. It needs no secret or cursor table;
current scope authorization and range validation still apply to every use. Reconstruction of the
service preserves continuation; a cursor never authorizes a different attempt, purpose or scope.

The response allow-list contains only sequence, server timestamp, event type, actor category,
reason and paired lifecycle states. It excludes event/command/item IDs, participant identities,
policy/form references, source content, answers and arbitrary payloads. The JDBC query explicitly
selects these columns; it never serializes the writer's internal `Stored` type. Diagnostics and
metrics expose fixed outcome/version values, without cursors, queried IDs or original exceptions.

For example, a dispute service can inspect answer-submission and terminal-state metadata without
receiving the answer itself. If another answer arrives while support pages through the original
cut, that event appears only in a new query. Revoked access prevents the next page even when the
caller retains a previously valid cursor.

`TraceQueryTest` and `TraceQueryMySqlIntegrationTest` cover the query contract, real #538 appends,
Spring method security, current-context denial/revocation, service reconstruction, append/read
barriers, corruption, reached query failure, caller rollback and pool-state restoration. Their
SQL-backed context fixture proves this consumer boundary, not production grants, audit, holds or
erasure. Three-parent fixtures measure two scalar trace statements plus one context-fixture
statement per nonempty page, fixed returned page rows/bytes and primary-key plans, including
serialization. No JPA relationships, question aggregates or documents are loaded. Real future
context readers need their own query-volume and authorization evidence before exposure.

### Candidate extensions and access evidence

Full event sourcing is not required.

However, the system needs append-only evidence sufficient to explain important outcomes.

Candidate events:

```text
AttemptStarted
FormCreated
QuestionSelected
QuestionDelivered
DraftSaved
AnswerSubmitted
AnswerLocked
PauseRequested
AttemptPaused
AttemptResumed
SectionCompleted
AttemptSubmitted
AttemptExpired
AutomaticGradeProduced
ManualGradeProduced
ResultFinalized
ResultReleased
ReviewReleased
ReviewRevoked
CertificateIssued
```

An event should contain only the minimum evidence necessary:

- event type;
- sequence;
- server time;
- actor/subject reference;
- policy hash;
- form hash;
- state transition;
- bounded reason code;
- command idempotency reference.

[Q34/Q35](./decision-register.md#preparation-batch-approved) define a distinct mandatory access-evidence contract: viewing another person's personal result, exporting a report and protected operator investigation require durable evidence. Own-result, privacy-safe aggregate and public-verification views do not require a mandatory event per view. Deny a sensitive consequential operation if required local evidence cannot be committed; do not block exempt views merely for that failure. All ordinary authorization/disclosure checks still apply. External audit-export outage does not undo the committed action. Preserve a non-exportable event and an explicit gap while letting later events export. [Q55](./decision-register.md#manual-audit-export-authority) restricts manual export retry to a platform operator with a dedicated scoped permission, including isolated-installation operators; organization administration, repair or email-retry permission alone does not grant it. Retry transfers existing evidence without replaying the original domain action. [Q58/Q59](./decision-register.md#audit-export-first-stage-configuration) select waits of 1, 5, 15 and 60 minutes after successive temporary failures, then hourly, for at most seven days from the first failure. Success ends retries; restarts do not reset the window. A delivery delay of 15 minutes alerts the operator at export-destination/incident scope, without an alert per event. After automatic exhaustion, authorized manual export remains possible while the source audit record is retained; failure does not extend retention or create an indefinite payload copy. Persist retry identity/state and validate bounded dispatch, deduplication and source-retention races; email and recovery-command budgets remain separate. These records prove access operations, not that a person read or understood the page.

#### Internal execution audit evidence and export (#698)

An authorized consumer classifies its action from trusted identity, resource ownership and policy.
Required reads use the audit service's read boundary. It returns the authorized projection after
the evidence and outbox are written in the same writable READ COMMITTED transaction. A result
inside a joining transaction is provisional until the caller commits. Required mutations append
in their existing writable transaction. Repeated fact IDs require the exact original typed fact.
An incompatible participating transaction is marked rollback-only before the audit failure returns.
The transaction callback replaces application exception diagnostics with bounded failure reasons
before Spring logs a rollback.
An audit-storage failure rolls back both the action and its evidence. The record contains typed
IDs, purpose, action, outcome, resource and policy version, with no answer, credential or free-form
metadata. The actor ID is required, including for actions initiated by a system service.
The consumer supplies its source policy's retention cutoff. V177 adds the audit tables
without backfilling past activity. V178 rejects changes to stored facts at the database boundary
and permits the published writer's no-op duplicate update for exact replay. V179 protects the
stored cutoff from early deletion using MySQL wall time in UTC, with the server's default
`SYSDATE()` behavior. Authorized cleanup can delete expired facts under its own policy.

The opt-in poller uses one configured destination per installation and a bounded queue claim.
It releases database locks before handing the immutable fact to the sink. The sink must deduplicate
by fact ID even when its acknowledgement was lost. A replaced lease cannot finalize new work.
Unexportable evidence leaves a scoped, queryable gap and later work remains eligible. The durable
lag incident closes when no retained automatic or manual item is delayed by 15 minutes.
Automatic age starts at initial queueing and manual age starts at the recorded manual request.
An independent scheduled check can open an incident while a delivery waits for the sink. Before
acknowledging an overdue item the worker checks again, in the completion transaction, so a batch
that drains the backlog cannot hide the delay. The active incident is visible through the bounded
`attempt.audit.export.lagging` gauge, including after the poller restarts. The incident counter
records observed openings even if the backlog drains between checks.

The internal status and manual-export operations use the configured authority port for the
dedicated current grant and exact installation or organization. A manual request records its
operator, identity and delivery outcome. It can queue retained evidence after automatic
exhaustion and can replay its original receipt without creating another export. A manual
attempt does not reopen the automatic window or extend retention. Every claim and manual
request checks the retention cutoff. Physical retention and hold execution remain under #699.

The scheduler defaults to disabled. This slice supplies no production sink, authority adapter,
public HTTP operation or grant. Real command/reader integrations, destination paging/alerts
and operator access need their respective activation evidence.

Raw answers, correct answers, capability values, and sensitive personal information should not appear in the general execution trace.

Detailed protected data remains in its owning aggregate and is retrieved only under explicit authorization.

---

## Security and Privacy Invariants

1. The server determines authorization, ownership, participant identity, navigation, timing, grading, result visibility, and disclosure.
2. Missing or ambiguous identity and capability context defaults to deny.
3. Assignment access does not automatically grant attempt review.
4. Participant, author, grader, reviewer, and operator representations remain separate.
5. Correct answers never enter participant responses before release policy allows them.
6. Client include flags cannot override release decisions.
7. Future questions and question-bank membership remain hidden where policy requires it.
8. Direct item endpoints cannot bypass form delivery restrictions.
9. Capability tokens never appear in logs, metrics, trace payloads, public errors, or cache keys.
10. Raw participant answers do not appear in metric labels or ordinary application logs.
11. Sensitive accommodation data is minimised and access-audited.
12. Caches vary by representation and authorization context.
13. Error responses do not permit assignment, user, capability, or attempt enumeration.
14. Every sensitive endpoint has negative authorization tests.
15. Client time, state, score, subject ID, and allowed-action claims are untrusted.

---

## Caching Rules

Authoring, participant, grader, and review representations require distinct cache handling.

A participant-safe form cache key may include stable internal references such as:

- attempt ID;
- form version;
- authorized representation type;
- review state version.

It must not include:

- raw capability token;
- participant email;
- answer text;
- correct answer;
- private accommodation details.

A cached review representation must not remain usable after review revocation without appropriate invalidation or short bounded expiry.

Public caches must never store capability-authorized private responses.

---

## Failure Semantics

Expected failures use stable RFC 7807 responses.

Important categories include:

- invalid configuration;
- unauthorized override;
- assignment unavailable;
- attempt limit reached;
- attempt expired;
- invalid state transition;
- stale attempt version;
- idempotency conflict;
- form integrity failure;
- unsupported policy version;
- unsupported algorithm version;
- insufficient eligible questions;
- review not released;
- grading pending;
- capability revoked.

[Q41](./decision-register.md#preparation-batch-approved) permits deterministic automatic recovery of derived views from committed facts, due attempt expiry via the existing authoritative command, and result release under proved saved conditions. Require version/identity/authority preconditions, receipts, transaction boundaries and required audit. Reconcile uncertain commits before retry; missing or conflicting source evidence stays quarantined. Manual review retains Q30's scoped operator authority. [Q60–Q62](./decision-register.md#recovery-first-stage-configuration) allow at most three retries after a confirmed safe recovery execution fails, waiting 1, 5 and 15 minutes, then operator handoff. Persist retry progress; these do not consume learner attempts. Show the checking state and last-update time without a fixed review/resolution promise or unverified saved-answer claim. After manual resolution, an authorized operator explicitly resumes the stopped processing; clocks, allowances and result-release gates retain their existing rules. Unknown outcomes still require reconciliation before replay. Concrete command/receipt mapping, detection thresholds, durable budgets and race evidence remain preparation.

Failures must preserve invariants:

- no partial attempt;
- no partial form;
- no partial state transition;
- no additional disclosure;
- no consumed retry on failed creation;
- no silent fallback;
- no hidden server exception details in public responses.

---

## Observability

Use low-cardinality metrics for:

- policy resolution;
- policy validation rejection;
- attempt starts;
- attempt-start conflicts;
- form creation failures;
- selection strategy outcomes;
- invalid transitions;
- command idempotency hits and conflicts;
- timing expiry;
- grading queue age;
- result-release state;
- legacy-adapter usage;
- unknown version failures;
- integrity mismatches.

Metrics may use bounded values such as:

- policy schema version;
- strategy type;
- lifecycle state;
- result code;
- legacy/new execution path.

Metrics must not use:

- user IDs;
- participant names;
- emails;
- capability tokens;
- quiz titles;
- question text;
- answer text;
- correct answers.

Structured operational logs and protected audit records serve different purposes and should not be conflated.

---

## Legacy Compatibility and Migration

Compatibility rules below protect existing clients, quizzes, retained history and behavior throughout migration. The [22 October owner decision](./decision-register.md#legacy-compatibility-and-retained-fallback) retains the required legacy execution path and limits any older preproduction cleanup language accordingly.

### Read-only compatibility inventory (#608)

`LegacyCompatibilityService` exposes an internal inventory and the existing #516 request mapping.
It has no HTTP endpoint, scheduler, migration writer or engine-routing hook. Existing successful
attempt, shared-attempt, result and repetition routes retain their current authority. Inventory
classification is diagnostic: it neither grants resource access nor disables a retained legacy
writer. An operator integration must supply an authorized database scope; this service is not a
tenant-facing arbitrary-database reader.

Two different questions must remain separate:

- **Can this new request be mapped?** `classifyLaunch` delegates to the actual versioned
  `AttemptPresetService`. An eligible authenticated `ALL_AT_ONCE`, or `TIMED` with disabled quiz
  timing and an unambiguous authorized untimed policy, has a supported **request adapter**.
  This is not evidence that #600's target start, #701's family adapters or #609 activation exists.
  `ONE_BY_ONE`, enabled timing and assignments retain their separately owned capability boundary;
  no-authority, unknown-version and choice-required outcomes retain their typed reasons in #516.
- **What can be known about existing rows?** Legacy `attempts`/`answers` have mutable quiz/question
  references, not immutable revision/policy/form provenance. All otherwise recognized rows remain
  `LEGACY_ONLY`. Today's quiz flags, question text, answer key or aggregate score never become
  fabricated historical target evidence. The existing completed-review reader still resolves
  current question context; the nine-family HTTP fixture explicitly demonstrates that limitation.

Inventory vocabulary v1 has four classifications. `SUPPORTED_ADAPTER` applies to a proven request
mapping only. `LEGACY_ONLY` means retain the existing representation and its established operations,
not impose a new read-only restriction on an active legacy attempt. `UNSUPPORTED` describes a
known unavailable mapping/selection/access outcome, without changing existing HTTP statuses.
`UNKNOWN` requires reconciliation before a proposed target transformation; it is a report bucket,
not a physical quarantine, deletion or regrading operation.

Each row contributes to exactly one fixed finding with an exact downstream issue owner. Overlapping
anomalies use explicit precedence: missing references, unknown vocabulary, ambiguous sentinel
identity, duplicate answer, inconsistent state, unexpected repetition, then the known legacy
family. The report therefore counts rows, not the sum of all anomalies on those rows. Absent a
higher-precedence discrepancy, every duplicate answer is reported under #848, including identical
and conflicting payloads; no response content is read to select a winner. Missing current
quiz/question membership is a discrepancy, not proof that the original historical answer was unauthorized.
This is a metadata inventory, not validation of stored question/response payloads. Recognizing a
family name does not prove that its historical payload is valid or gradeable by a target adapter.

| Source / current contract | Classification and boundary | Owner / executable evidence |
|---|---|---|
| `attempts`: `ALL_AT_ONCE`, `ONE_BY_ONE`, `TIMED`; `IN_PROGRESS`, `PAUSED`, `COMPLETED`, `ABANDONED` | Recognized history is legacy-only; malformed state or unknown vocabulary is explicit. No target policy/state is inferred. Legacy abandoned rows need not have the newer timeout timestamp. | #704 historical reads, #619 state mapping; `LegacyInventoryMySqlIntegrationTest`, `LegacyLifecycleIsolationIntegrationTest` |
| `POST /attempts/quizzes/{quizId}`, current-question, pause/resume | Optional start body defaults to `ALL_AT_ONCE`. Disabled timing does not become enabled because an inactive duration is stored. These existing contracts do not prove target launch authorization. | #600/#609 integration; `LegacyCompatibilityHttpIntegrationTest`, `LegacyPracticeMappingTest` |
| `answers`, single/batch answer, completion | All nine current family names remain known. Duplicate historical rows stay unknown without deletion or score rewrite. A locked v1 answer supports immediate optional feedback. A duplicate submission returns `422`. | #690 [v1 practice feedback](#v1-practice-feedback), #848 retained writer, #543/#529 target writers. `LegacyCompatibilityHttpIntegrationTest`, `QuestionContractGradingCompatibilityTest`, `LegacyAttemptTimeoutMySqlIntegrationTest` |
| Active detail, completed review, answer-key, lists/summary/stats and quiz result/leaderboard reads | Existing authorization/disclosure and response shapes remain. Completed review is legacy context, not proof of the original rendered question. Quiz analytics is a derived legacy aggregate, not an immutable grade fact. | #704/#606, #555/#556 disclosure; `AttemptControllerReviewTest`, `AttemptControllerSummaryTest`, `AttemptServiceImplSummaryTest`, `QuizAnalyticsSnapshotIntegrationTest` |
| `share_links`, `share_link_usage`, `share_link_analytics`; shared start/answer/current-question/complete | Known scopes/events, consumed one-time links and expired/revoked links remain legacy evidence. A sentinel without its link, a foreign-quiz link, or a non-sentinel linked attempt is not converted into a target subject. IP hashes, user-agent, referrer and token hashes are not selected. | #623/#624/#625/#626; `AnonymousAttemptIntegrationTest`, `AnonymousAttemptAnswerIntegrationTest`, `ShareLinkControllerIntegrationTest`, inventory fixtures |
| `quizzes` launch configuration, including archived/private/draft rows | Mutable configuration only. Enabled timing without a positive duration is inconsistent; a disabled timer's stored duration is inactive. A repetition-enabled quiz is reported as an unexpected enrollment signal. | #700/#608, #667 repetition discrepancy; inventory and HTTP fixtures |
| `spaced_repetition_entry`, `repetition_review_log`, current repetition routes | Any existing schedule/review row contradicts the clean-empty assumption in the inspected scope and is retained for classification. No SM-2 import, reset or new Learning adapter is implied. | #667, #577/#649 clean Learning; inventory fixtures, existing `RepetitionControllerQueryIntegrationTest` and `RepetitionControllerActionIntegrationTest` |
| Missing references, unknown future enum values, unavailable schema/query failure | Fixed non-sensitive findings or `LegacyInventoryException`; no default mapping and no successful partial report after query failure. | #608 reconciliation; inventory negative/fault fixtures |

`LegacyCompatibility.routingInput` distinguishes proven-absent, committed-target and
unknown/in-flight start evidence. Committed identity stays target-owned even when the requested
mapping is unsupported. Unknown never becomes absent. A compatible candidate still requires
#703's real operator authorization, synchronized no-target check, competing-engine/allowance race
and audit transaction; this pure classification supplies none of those effects.

The inventory uses one independent read-only `REPEATABLE_READ` transaction across all nine families
and all pages. Its bounded scalar SQL windows use an exclusive binary-UUID keyset, explicit column
lists and one look-ahead row. No answer JSON, question content, document bytes, names, email or
capability material enters the projections/report. Existing foreign-key indexes support relationship
lookups; answer-duplicate detection checks the same attempt/question using the retained answer index,
without assuming a uniqueness constraint exists. Work still depends on the inspected rows and
answer fan-out, so query count alone is not a latency guarantee.
The multi-parent fixture observes nine queries for both 3 attempts/24 answers and 67 attempts/536
answers when each family fits one page, and fourteen for the smaller fixture with four-row pages.
After refreshing statistics in the newly populated fixture, `EXPLAIN` verifies indexed relationship
lookups and primary-key range access for continuation pages. The inventory never changes table
statistics; actual plans depend on database statistics and MySQL's cost estimates.

The caller supplies `Limits(batchSize, maxRowsPerFamily, timeoutSeconds)` explicitly. Technical
input bounds are 1–1000 rows per batch, 1–1,000,000 examined rows per family, and 1–300 seconds per
transaction; there is no automatic production scan/default or new execution/retry/retention policy.
Reaching the row budget with a look-ahead row returns `complete=false` for that family and report.
Its reconciled counts are only the examined prefix, never advertised as whole-database totals.
Transaction/query failure returns no report. `emptyRepetitionConfirmed()` requires complete clean
quiz-configuration coverage plus both empty repetition tables in that same snapshot. A synthetic
empty fixture cannot establish that production is empty.

The only metric is `attempt.legacy.inventory`, with bounded `complete`, `truncated`, `unavailable`
outcomes. Reports contain per-family row counts, fixed findings and completeness, without row IDs.
Metric registration/update is best-effort: a telemetry failure neither discards a complete/truncated
report nor replaces the sanitized inventory exception with telemetry diagnostics.
Query failures are sanitized before transaction rollback logging. The MySQL fixture migrates a fresh
isolated catalog through V91 and tests counts, missing links, duplicate preservation, unknown values,
query plans, SQL counts, transaction read-only enforcement, cross-page concurrent commits and failure
redaction. JDBC scalar projections introduce no JPA relationship traversal. Current OpenAPI group
and discovery coverage is retained through `QuizOpenApiContractTest`; no new operation is published.

#### V1 practice feedback

[#690](https://github.com/Gegcuk/QuizMaker/issues/690) verifies the retained client contract
across the [explicit API boundary](./decision-register.md#legacy-compatibility-and-retained-fallback).
An incident is not a prerequisite. The server decides eligibility for the participant and item
before applying presentation preferences. [D03](./decision-register.md#d03) and
[D12–D13](./decision-register.md#d12) keep personal practice feedback immediate after acceptance.
An available authored hint may precede acceptance. An unanswered or still editable item has
no earned points, correctness, solution or protected explanation.

For example, Anna confirms that Paris is the capital of France. In each equivalent fresh
attempt the accepted answer earns one point, stays locked and advances the same way.

| V1 submission preferences | Additional fields in the successful receipt |
| --- | --- |
| Omitted, null or all false | None. The receipt includes `score: 1.0` and `correctAnswerAvailability: NOT_INCLUDED`. |
| Only `includeCorrectness=true` | `isCorrect: true`. A wrong answer returns `false`. Web and iOS clients must distinguish absence from `false`. |
| All three true | `isCorrect`, `correctAnswer` with availability `AVAILABLE`, and `explanation` when authored. |

`includeCorrectAnswer` and `includeExplanation` are independent. Absent values are omitted.
Only the accepted item receives feedback. A `ONE_BY_ONE` next question stays safe.
The `attempts` and shared `quizzes` operations apply the same rules, including per-item
selection in atomic `ALL_AT_ONCE` batches. A null item rejects the whole batch with
`400`. Correct it and resubmit the batch on the same attempt. A duplicate or unsupported
batch mode returns `422` without partial feedback. Unavailable required question content
can return `409`. Shared submissions require a valid `share_token` cookie. A missing or
malformed cookie returns `400`. On `429`, wait the number of seconds in `Retry-After`.
After interruption, reconnect through the original attempt API. Resubmission cannot
change a locked answer or select a different receipt.

The authenticated owner's review and answer key require completion (`409` while active).
Review defaults `includeUserAnswers`, `includeCorrectAnswers` and `includeQuestionContext`
to true. The key omits submitted responses. Retained reads preserve the original v1
contracts, including any missing historical grading evidence. The submission preferences
do not change these reads. Neither activation nor rollback for new starts reclassifies history.

V2 uses the saved policy and committed release evidence (#555/#556). Completion alone
cannot release withheld formal categories. #605 owns target practice hints and per-item
feedback. #609 and #668 own public activation and formal conformance. No v2 submission
preference is introduced. `QuizOpenApiContractTest` covers full and grouped specifications.
`ParticipantViewLegacyHttpIntegrationTest` covers both versions with target reads enabled.

#849 serializes answer/completion and persists timeout. The legacy HTTP integration class races identical and different same-question
answers in independent MySQL transactions for all three modes: one immutable answer and one score
contribution survive, and subsequent retries keep the existing rejection.
Inventory does not activate those routes or replace real writer evidence with a target fake.

#### Legacy status on policy-driven attempt details (#619)

`GET /api/v2/attempts/{attemptId}` may include `legacyStatus` on assessed participant
details after the existing authorization checks. It provides a display label based on the
bound attempt's saved execution state.

| Saved v2 evidence | Legacy status |
|---|---|
| `IN_PROGRESS` | `IN_PROGRESS`, even when a deadline has elapsed and terminal processing is still pending. |
| `SUBMITTED` with a matching voluntary submission and no expiry receipt | `COMPLETED`, independently of grading and result release. |
| `CREATED`, committed expiry, or a terminal state without matching submission evidence | Omitted. |

The terminal lookup uses the existing participant read transaction at `READ_COMMITTED`.
One statement checks the submission's form, quiz revision, state version and submitted time,
matches its policy snapshot against the bound trace stream, and checks for an expiry receipt
by attempt ID. Conflicting evidence leaves the label absent. v1 keeps reading its own recorded
`AttemptStatus`, including `PAUSED` and `ABANDONED`. Ungraded, review and answer-key responses
have no compatibility label.
Consumers continue to use `allowedActions` for commands and `result` for released outcomes.
The existing v2 participant-view flag retains its default and activation boundary.

`quizmaker.attempt.legacy.status` uses the fixed `version=1` tag with four outcomes.
`mapped` and `unmappable` describe the compatibility label on assessed v2 details.
`legacy` counts successful v1 detail reads and v2 reads classified as legacy-only.
`mixed_authority` counts v2 reads that reach the existing legacy/target collision check.
Both classification outcomes preserve the existing v2 `404` response.

#### Retained-answer uniqueness and rollout (#848)

V106 adds `uq_answers_attempt_question` on `answers(attempt_id, question_id)`; the `Answer` mapping
also declares it for Hibernate compatibility fixtures. The same question in different attempts
and different questions in one attempt remain valid. Existing success DTOs and `200`/`422`
answer/duplicate/terminal behavior, ownership, shared routes, timing and feedback remain unchanged.
There is no new client idempotency key, grading policy, target routing or automatic retry policy.

**10 November 2026 owner decision:** commands use a synchronous database-maintained projection of
minimal accepted-answer facts in the attempt row, without independently rereading physical
`answers` rows on each command. Exact correspondence is established at migration and maintained
transactionally on every supported source mutation. This is a deliberate replacement of the
previous per-command physical-row check, not an assertion that the two guarantees are identical.
The [decision register](decision-register.md#legacy-answer-projection) records the scope.

V107 introduces `attempts.accepted_answer_projection` as nullable JSON: NULL means uninitialized,
not an empty attempt. V108 installs the three answer triggers, rebuilds from stored values, runs a
separate exact source/projection comparison, then makes the column NOT NULL with a valid empty
default. Its version-1 format is `{"version":1,"answers":{answerUUID:fact,...}}`. Each fact contains
`questionId`, Boolean `isCorrect`, nullable saved `score` and numeric `answeredAtEpochSeconds`
(UTC epoch seconds at the source timestamp precision). Answer text, correct choices, explanations
and other large/sensitive content are absent. A null saved score retains the legacy zero-point
contribution; unavailable correctness is an error, never inferred or regraded.

Hibernate maps this field with both `insertable=false` and `updatable=false`. `AttemptCommandState`
selects current scalars and the raw projection under the attempt's row lock, independently of an
already cached entity. The guard flushes previous writes in the caller's existing transaction,
without committing, clearing or detaching its persistence context. It then copies the fresh values
into that managed attempt. Ownership/state/timing guards precede projection decoding. Current
immutable `AcceptedAnswerFact` values supply duplicate/ONE_BY_ONE checks, score and result DTOs.
Batch processing loads that working set once, adds each accepted answer to it, and reads requested
questions in groups of 256 while retaining input order, deadline checks and complete rollback.
Pause/resume retain the current scalar guard; attempt deletion acquires the parent lock before
a native parent DELETE delegates removal of its current children to the existing FK cascade.
It evicts only that parent and the child IDs from its current projection. DETACH does not cascade
through the cached inverse collection: an answer already rebound to another participant remains
stored and managed, and unrelated caller changes after deletion still flush normally.

`JsonCurrentAnswerRepository` decodes this already selected JSON and issues no SQL. Unknown
versions, missing/extra fields, invalid canonical UUIDs, duplicate question IDs, incorrect types or
unusable timestamps fail with bounded `AcceptedAnswerEvidenceException`. Parser diagnostics are
not retained as cause/suppressed exceptions or logged with the projection. Commands do not clear
or rebuild an orphan-removing association merely to read evidence. Their correctness does not
depend on a cached `Attempt.answers` or cached `Answer` scalar. No locking child SELECT is used.

The earlier range read, and the candidate UNION of primary-key point reads, are not the retained
strategy. Isolated JDBC reproductions on MySQL 8.4.11 and 8.4.13 showed independent inserts waiting
on PRIMARY/supremum even for an existing unique key with LIMIT 1. Binary binding, UUID_TO_BIN and
UNION branch limits did not satisfy the behavioral criterion. This evidence is specific to those
versions/fixtures; it does not prove every possible point-read implementation is impossible.
The replacement avoids acquiring child locks for reads instead of accepting a favorable EXPLAIN.
It does not promise the absence of every possible deadlock elsewhere in InnoDB.

V108's triggers maintain INSERT, DELETE and changes to any copied field, answer identity or parent
binding. They lock the parent and check the previous projected fact before replacing/removing it;
a missing, unknown or mismatched previous state aborts the source statement. Explicit rebinds
update both parents in stable order. Source and projection remain in one InnoDB transaction, so a
later service/caller failure rolls back both and the caller's other writes. Noncopied response
changes do not rewrite this projection. Parent/quiz FK cascades do not execute child triggers in
MySQL; the parent and its projection disappear together and require explicit cascade regressions.

This is not an independent runtime cross-check against `answers`. Structurally valid arbitrary
administrator tampering can evade command validation. Trigger bypass, constraint bypass or manual
schema/data manipulation requires a separately controlled exact reconciliation before reopening
writers. An adjacent counter/hash does not establish physical correspondence and is not added.

**Required rollout boundary:** pause and drain all paths capable of legacy writes on every
instance, including corresponding background tasks, service/maintenance writers and affected
cascade operations. Keep that external pause throughout installation, population and validation.
It is not automatically released by application startup, migration completion callbacks or failure
cleanup. The operator resumes writes only after all stages below succeed; the duration must be
measured on the actual data volume. This change defines the gate, not a new public maintenance API
or an automatic deployment action.

Use the existing #608 inventory first and require a complete `ANSWER / DUPLICATE_ANSWER` report.
Identical and conflicting historical duplicates both require separate classification. V106's
atomic unique-index DDL rejects them without choosing a winner, deleting answers, changing
published scores or rewriting analytics. A truncated/unavailable report does not prove readiness.

With writers paused, run V106 uniqueness, V107 uninitialized column and V108 triggers/rebuild/exact
verification/final default in order. Rebuild copies the saved score/correctness/time, never invokes
question handlers. Per-parent transactions on the migration connection use READ_COMMITTED and
parent-before-source ordering; application/caller isolation is unchanged. A separate second pass
compares each complete projection with all of that parent's original rows. Missing mandatory facts
or any discrepancy aborts rollout. The application's existing Flyway validation and Hibernate
`ddl-auto=validate` must remain enabled; Hibernate schema update cannot replace these migrations.

MySQL DDL is nontransactional. If V108 fails, keep every writer paused, inspect the failed history
and installed objects, resolve the cause, and explicitly review repair/retry before continuing.
The script's owned-object DROP IF EXISTS permits that controlled retry; the application never
calls Flyway repair automatically. A later startup must continue to fail on unresolved migration
history. Neither partial population nor an empty/default value is evidence that validation passed.
V106 remains unchanged; retain the successful constraint/projection/triggers on code rollback.
V107/V108 were unpublished working files; the checked local application of the earlier candidate
was confined to the disposable test-schema history.

The migration identity needs ALTER, TRIGGER, CREATE/ALTER ROUTINE and the required binary-log
routine privileges. Provision those before rollout; the migration does not change server-wide
trust settings. Runtime code needs no new dependency, public endpoint, permission model or
transaction/isolation boundary.

Storage grows with accepted-answer count. Every source insert updates a growing JSON object;
large batches may incur more than linear total JSON rewriting. There is no new answer-count limit.
Acceptance therefore measures real write time and JSON size, not just SELECT count. The full-Flyway
application fixture exercises 1/129/512/2048 answers, multiple independent attempts and adjacent UUID
inserts while a real command/caller transaction holds its own attempt lock. SQL capture includes
DTO construction/serialization where applicable and requires bounded reads with no answer-table
read dependency. Application SELECT counts exclude statements inside database triggers; elapsed
write times include their cost. Its figures are local regression evidence, not a production
capacity guarantee.

`LegacyAnswerUniquenessMySqlIntegrationTest` owns migration/preflight, stored-evidence preservation,
exact reconciliation, partial failure and explicit recovery/retry evidence in isolated catalogs.
`LegacyAnswerMembershipMySqlIntegrationTest` uses a complete Flyway schema with ORM schema creation
disabled for actual triggers, field ownership, all copied-field updates, rebind/delete/cascades,
projection errors, old snapshots, caller/batch rollback and independent-command cost/lock evidence.
Older Hibernate-created compatibility fixtures install the same production V108 through Flyway;
they are compatibility coverage rather than substitutes for the complete-schema fixture.

Local MySQL 8.4.11 evidence (10 November 2026): the focused command
`./mvnw -o -B clean test -Dtest=AttemptServiceDeleteTest,LegacyAnswerMembershipMySqlIntegrationTest,LegacyAttemptTimeoutMySqlIntegrationTest`
passed 92 tests. The 512-answer batch took approximately 0.68 seconds and the 2048-answer batch
8.10 seconds, including trigger maintenance; their projections occupied 93,237 and 372,789 bytes.
Batch SELECT counts for 1/129/512/2048 answers were 3/3/4/10; completion used 4 at every size,
without answer-table reads. Completion's own measured time, excluding the deliberately gated peer
write, was approximately 25/36/55/132 ms. Independent writes committed before the caller completed,
including the frozen 512-key boundary fixture. These costs expose substantial large-batch write
amplification; they do not establish production latency or remove the paused-rollout gate.

`LegacyCompatibilityHttpIntegrationTest` retains all nine families, immutable duplicate winners,
all three modes, feedback/history, wrong-owner and unauthenticated contracts. The timeout/current-state
fixture additionally forces both answer/completion orders, preloaded shared HTTP state under RC/RR,
old-snapshot scoring/navigation, cached pause/resume and real rollback checkpoints. One completion
event survives and no accepted answer appears after completion. Full verify remains a handoff gate.

### Compatible cutover with a retained legacy path

Retain the old public API and the legacy implementation needed by supported flows and fallback. Existing quizzes and retained user data must remain usable under their supported contracts; users need not recreate them for the new architecture. Backend readiness does not imply frontend readiness. Legacy v1 requests stay on the legacy engine. New target flows use v2 explicitly after their activation gates; frontend migration is required to adopt those capabilities. API version selection never grants permission or bypasses launch policy. There is no transparent target execution behind v1.

The owner refinement supersedes unconditional target-only routing and removal of required legacy writers after the conditional [#688 D10/D29](https://github.com/Gegcuk/QuizMaker/issues/688) reset. Any separate cleanup is limited to proven disposable development/test data with exact scope, backup evidence and owner confirmation. Account, billing, quiz authoring, retained attempts and other user data remain protected; current inventory cannot be inferred from the existence of a preproduction exception.

Fallback retention concerns eligible new starts, never conversion of an existing target attempt into legacy. Equivalent timing, disclosure, authorization and grading behavior must be supported, and authoritative operation/idempotency state must establish that the target start did not commit. A lost response or timeout is not sufficient proof; recover an already committed target attempt instead of creating a duplicate. Preserve established integrity/rate/burst stops and target-bound evidence.

The [22 October operator-control decision](./decision-register.md#operator-controlled-legacy-fallback) requires a scoped operator action to enable fallback for compatible new-start scenarios; an individual error, timeout or retry does not switch engines automatically. Compatibility and participant/resource authorization remain server-enforced for every start. Operator control cannot permit unsupported timing, disclosure, grading or navigation behavior, and normal integrity stops remain authoritative.

The no-target-attempt check must be coordinated with alternate creation and concurrent routing/target commits. An isolated read followed by an unguarded legacy write does not establish safety. Recover committed target outcomes, and do not start legacy while the target operation's outcome is unknown or it may still commit. Preserve one semantic operation, one attempt and one allowance effect across duplicates or operator switching. Persist the execution binding and durable operator/scope/routing audit evidence using existing operational authority and audit contracts. Exact coordination and control implementation remains [engineering preparation](./open-questions.md#oq-cutover).

Return to target already follows [#703 R09](https://github.com/Gegcuk/QuizMaker/issues/703): the owner or designated deployment/on-call operator authorizes resume after cause identification, deployed fix, focused/conformance testing, reconciliation and confirmation that no corruption remains, with a clean canary of at least thirty minutes and five hundred meaningful target requests; a repeat resets the window. Already created legacy attempts continue on their original engine. No automatic return or changed threshold is selected by the new fallback decision. Complete compatibility, concurrency, authority/audit and readiness evidence before #609/#703 activation.

Retirement of a retained legacy boundary continues to follow #688 D30: at least 14 days and two releases of observation, zero critical attributable integrity/security incidents, reconciliation and backup/restore evidence, no confirmed consumers, and owner go/no-go approval. Backend readiness or elapsed time alone cannot remove the compatibility path or fallback while it is still needed.

### Legacy attempts

Historical legacy attempts remain readable through their existing v1 services; existing target attempts remain on their v2 services. Neither version reconstructs or converts the other engine's evidence.

The retained writer's timeout guard (#849) preserves its existing timing rule: only `TIMED` with an enabled quiz timer expires, strictly after `startedAt + timerDuration`. Equality remains on time; a stored duration does not enable a disabled timer. Answer and completion commands serialize on the attempt row and commit `ABANDONED` plus its completion timestamp before returning the existing `422 ProblemDetail`. A later completion cannot create a score or completion event. Pause/resume use the same row guard so a concurrent command cannot overwrite terminal state. Other command failures still roll back, including failures after real answer inserts or completion writes. These are legacy compatibility repairs, not activation of target expiry/finalization policy.

`LegacyAttemptTimeoutMySqlIntegrationTest` covers fresh-transaction reads, reopened persistence/service components, before/equal/after boundaries, controlled command races, authenticated/shared routes, immediate practice feedback, unrelated-write rollback, and bounded relationship queries with multiple attempts and answers. OpenAPI contracts retain the existing DTOs and document the `422` response in the `attempts` and `quizzes` groups.

They are not retroactively assigned invented policy snapshots unless a separate migration can derive the information unambiguously and is explicitly approved.

Legacy attempts may therefore have lower reproducibility guarantees than new attempts. The API may identify their provenance internally or in authorized operator views.

### Legacy modes

Existing `AttemptMode` values map to explicit legacy-compatible presets.

The mapping is tested and versioned.

For [legacy `TIMED` with a disabled quiz timer](./decision-register.md#legacy-timed-with-disabled-timer), preserve untimed execution only when the launch resolves unambiguously to an authorized untimed policy. This compatibility case does not override assignment binding, enable a disabled timer using its stored duration, remove required timing, relax other legacy behavior or rewrite existing attempts. Ambiguous ordinary selection must be resolved before creation. The complete mode/error matrix remains a conformance prerequisite.

New code should not add more business behaviour directly to the legacy enum.

### Legacy routes

Existing routes initially call adapter services that translate legacy requests into:

- new commands where possible;
- legacy behaviour where translation is not yet safe.

Business logic must not be duplicated indefinitely between the adapter and new execution services.

### Historical data

No migration should reinterpret a mutable current question as definitive historical content when the original delivered content is unknown.

Unknown history remains explicitly legacy rather than fabricated.

---

## Extension Rules

Use the smallest suitable extension point.

| Product need | Preferred extension |
| --- | --- |
| New conventional practice or assessment mode | New preset |
| Additional configurable behaviour | Typed policy value |
| New selection algorithm | Versioned selection strategy |
| New ordering algorithm | Versioned ordering strategy |
| New grading algorithm | Versioned grading strategy |
| New release timing | Versioned release strategy |
| New authored immutable structure | Quiz revision extension |
| New participant execution command | Attempt application command |
| Spaced repetition | Learning bounded context |
| Live competition | Live bounded context |
| Cross-feature side effect | Domain/application event where direct coupling is harmful |

Do not create:

- a generic untyped workflow engine;
- a central `switch` covering every mode;
- one endpoint family per preset;
- a universal DTO containing all privileged fields;
- algorithms that rely on mutable current entities for historical attempts.

---

## Expected Preset Catalogue

The [managed preset contract](managed-presets.md) defines who can publish
and select a version. A new publication can change the default for an unbound
use. An assignment keeps its exact version and an attempt keeps its snapshot.
The [launch examples](managed-presets.md#launch-and-compatibility) cover
ambiguous choices, revocation, legacy timing and existing attempts.

The architecture should eventually be able to express the following without separate execution engines.

### Learning

- open practice;
- sequential practice;
- stable-order practice;
- immediate-feedback learning;
- work-on-mistakes practice;
- unseen-question practice;
- mastery learning;
- hint-assisted practice;
- flashcards;
- spaced repetition;
- confidence-based practice;
- explain-after-answer;
- self-assessment;
- ungraded reflection.

### Assessment

- untimed test;
- timed test;
- no-backtracking test;
- section-based examination;
- open-book assessment;
- certification attempt;
- diagnostic test;
- placement test;
- homework assignment;
- manually graded assignment;
- delayed-review assignment;
- mixed automatic/manual assessment.

### Shared and group delivery

- public practice link;
- authenticated assignment;
- invited-user assignment;
- anonymous capability assignment;
- one-time attempt link;
- same-form cohort;
- individualized randomized cohort;
- team assignment;
- classroom session;
- live competition.

### Non-linear execution

- branching scenario;
- adaptive difficulty;
- case study;
- decision simulator.

### Operational

- author preview;
- moderator validation;
- grader review;
- support dispute review.

---

## Delivery Roadmap

The programme is sequenced by architectural invariants rather than by visible modes.

### Foundation

The current foundation owner is [#591](https://github.com/Gegcuk/QuizMaker/issues/591), with implementation in its exact children. Historical #447/#461 are context, not executable prerequisites.

1. [#597](https://github.com/Gegcuk/QuizMaker/issues/597): immutable quiz/question/item/option revision identity.
2. [#700](https://github.com/Gegcuk/QuizMaker/issues/700): idempotent publication and the current pointer after #597.
3. [#598](https://github.com/Gegcuk/QuizMaker/issues/598): versioned response/scoring registry after #597; [#701](https://github.com/Gegcuk/QuizMaker/issues/701): approved family bindings after #598/#700.
4. [#474](https://github.com/Gegcuk/QuizMaker/issues/474), [#477](https://github.com/Gegcuk/QuizMaker/issues/477), [#475](https://github.com/Gegcuk/QuizMaker/issues/475), and [#480](https://github.com/Gegcuk/QuizMaker/issues/480): policy, form, command, and separate lifecycle tracks through their implementation children.
   Under #474, the [#680 contract](managed-presets.md#delivery-and-verification)
   precedes managed publication (#665). Preview (#666) and lifecycle changes
   (#708) each consume #665 independently. Built-in practice can proceed separately.
5. [#599](https://github.com/Gegcuk/QuizMaker/issues/599): canonical command receipts after form-item identity #519; downstream start, submission, results and release use these foundations.

[#612](https://github.com/Gegcuk/QuizMaker/issues/612) owns the core product decisions; [#609](https://github.com/Gegcuk/QuizMaker/issues/609) is the separate technical conformance/activation gate. The exact native dependency graph and delivery order remain in [#472](https://github.com/Gegcuk/QuizMaker/issues/472); a tracker or closed planning issue is not proof of implemented behaviour.

### Assignment, Identity, and Evidence

1. [#476](https://github.com/Gegcuk/QuizMaker/issues/476): immutable assignments while preserving legacy share links.
2. [#489](https://github.com/Gegcuk/QuizMaker/issues/489): participant subjects without weakening capability security.
3. [#478](https://github.com/Gegcuk/QuizMaker/issues/478): protected execution trace.
4. [#479](https://github.com/Gegcuk/QuizMaker/issues/479): drafts and safe final submission.
5. [#481](https://github.com/Gegcuk/QuizMaker/issues/481): validated question-bank selection.
6. [#482](https://github.com/Gegcuk/QuizMaker/issues/482): attempt limits, retakes, and selected results.

### Content and Assessment Extensions

1. [#473](https://github.com/Gegcuk/QuizMaker/issues/473): sections and atomic case blocks.
2. [#483](https://github.com/Gegcuk/QuizMaker/issues/483): result release and certificates.
3. [#485](https://github.com/Gegcuk/QuizMaker/issues/485): manual grading and rubrics.
4. [#492](https://github.com/Gegcuk/QuizMaker/issues/492): accessibility accommodations.
5. [#491](https://github.com/Gegcuk/QuizMaker/issues/491): ungraded and self-assessment activities.

### Progressive and Offline Extensions

1. [#484](https://github.com/Gegcuk/QuizMaker/issues/484): adaptive selection over the shared neutral progressive-form contract #661.
2. [#487](https://github.com/Gegcuk/QuizMaker/issues/487): immutable branching graph and decision append over the same #661 contract; it does not depend on Adaptive algorithms.
3. [#486](https://github.com/Gegcuk/QuizMaker/issues/486): eligible offline full-form packages and replay through ordinary server command handlers.

These extend shared content/form/command foundations rather than introducing competing attempt engines.

### Separate Runtime Bounded Contexts

1. [#488](https://github.com/Gegcuk/QuizMaker/issues/488): learning sessions, schedules and mastery.
2. [#490](https://github.com/Gegcuk/QuizMaker/issues/490): live session and team orchestration.

### Related Existing Work

- [#445](https://github.com/Gegcuk/QuizMaker/issues/445): feedback and answer privacy.
- [#446](https://github.com/Gegcuk/QuizMaker/issues/446): canonical idempotency.
- [#448](https://github.com/Gegcuk/QuizMaker/issues/448): analytics policy.
- [#450](https://github.com/Gegcuk/QuizMaker/issues/450): anonymous capability security.
- [#462](https://github.com/Gegcuk/QuizMaker/issues/462): related execution work.
- [#465](https://github.com/Gegcuk/QuizMaker/issues/465): operational design.
- [#494](https://github.com/Gegcuk/QuizMaker/issues/494): publication and maintenance of this reference.

---

## Approved Decisions and Their Authority

The [decision register](./decision-register.md) is the local index of approved A/D decisions and R follow-ups, with source issue, status and remaining qualifications. It distinguishes approved target behaviour from implementation and activation evidence. The owning issue remains authoritative when more specific; unresolved conflicts must be settled explicitly rather than interpreted by an implementation.

The foundations established by those decisions include:

- broad typed `ResolvedAttemptPolicy` v1, with unsupported capabilities explicitly disabled;
- a code-defined `FREE_PRACTICE/v1` initial preset and versioned legacy mappings;
- explicit publication, immutable quiz/question/item/option identity, and persisted exact form order;
- accepted answers locked at acceptance, identical retry success and conflicting retry rejection;
- immediate practice feedback only after immutable acceptance, with authored hints permitted earlier;
- binary v1 scoring, exact earned/possible values and normalized basis points;
- independently versioned execution, grading, result, release and review responsibilities;
- additive foundations and compatible activation while preserving existing clients/data and the required legacy execution path;
- explicit scoped authorization, retention ownership, and separate Learning/Live lifecycles.

These are not assertions that all corresponding services or policies exist in the current runtime. In particular, the #597 storage foundation does not by itself publish content, bind attempts, version grading contracts, retain external media, or activate a new engine.

## Remaining Decisions and Coverage Gaps

The [Q34–Q54 approvals](./decision-register.md#preparation-batch-approved) close the discussed audit/access, failed-export, review restriction, partial erasure, copy reuse, explicit linking, quiz-only scope, recovery, configurable certificate, reporting and first Learning settings. [Q55–Q57](./decision-register.md#operational-and-result-followup-approved) additionally choose scoped operator-only manual audit-export retry, restoration of the prior still-valid eligible selection after later technical risk-result invalidation, and scoped operator-only exceptional display restrictions with a recorded reason. [Q58–Q68](./decision-register.md#operational-values-and-lifecycle-approved) additionally select export/recovery retries, no fixed review SLA, explicit manual resumption, restriction grounds/lifting, one-operator erasure safeguards, at-most-30-day backup erasure, the 3650-day Learning maximum and 10,000-row/10-MiB CSV target. [Q69–Q71](./decision-register.md#historical-original-erasure-approved) additionally select exceptional historical-original erasure, explicit preservation-conflict resolution and the 24-hour working-storage erasure target. [Remaining gates](./open-questions.md#remaining-after-q71) separate factual case verification and implementation evidence from downstream prerequisites and [broader unselected product requirements](./open-questions.md#broader-product-questions); [the remaining-decision inventory](./open-questions.md#remaining-owner-decisions) does not reopen these approved first-stage settings. [Q39 code/test evidence](./decision-register.md#q39-current-linking-evidence) confirms that current automatic email-match linking differs from the approved explicit existing-account-proof flow; completed login transport does not prove safe linking.

[The later source-input and invitation refinements](./decision-register.md#source-input-and-invitation-refinements) defer initial personal-data/secret content filters for every source sent to external AI, including documents, recordings and transcripts. This does not remove ordinary access/technical validation, prompt trust or logging protections, and the product must not claim automatic anonymization. Q77/Q78 select audio-only extraction from MP3/M4A/WAV or MP4/WebM with audio, at most 120 minutes and 250,000,000 bytes per recording, with a clear pre-processing explanation that images/text on screen are not analyzed. Q79/Q80 select separately priced transcription/generation stages, a paid owner-accessible transcript retained after later generation failure/cancellation, and at most one additional automatic paid call per recording after confirmed temporary failure, at platform expense within ten minutes from first transcription execution including waits/retry. Reuse successful parts, reconcile unknown outcomes and persist budgets across restarts; existing text-generation policy remains separate. [Q92/Q93](./decision-register.md#fsrs-transcription-implementation-selection) select OpenAI `gpt-transcribe` behind a project-owned port and two explicit confirmations: exact transcription price before transcription, then exact generation price after the transcript exists. Before transcription, generation is a clearly labelled estimate/rule. A teacher may stop with the paid source. Split provider requests within their limits without lowering the recording limits or multiplying retry allowances. The [owner’s pricing refinement](./decision-register.md#transcription-tokens-per-minute) sets N internal billing tokens per minute of source duration, with numerical N configured later; pack prices or USD conversion are not architecture/issue-synchronization prerequisites. Prorate the measured duration, round up once to whole tokens and keep retries platform-funded. Codec/quality/cost/capacity and transaction evidence remain preparation. [Q90](./decision-register.md#personal-source-retention) retains durable personal sources without age cleanup and selects authorized owner/account erasure, preserving protected dependencies.

[Q81/Q83](./decision-register.md#invitation-recipient-and-current-authority) require the intended verified-email account and the inviter's current authority to grant the specified organization role at acceptance. Losing inviter authority blocks that pending admission, not existing memberships. Q82's lifetime is configurable at creation. [Q86–Q89](./decision-register.md#invitation-and-personal-source-lifecycle) set an editable seven-day default, inclusive one-hour/30-day bounds, explicit reissue replacing prior pending links within the actor's authority and membership-only acceptance preserving existing roles. Delivery retries do not restart expiry; expiry/reissue/concurrent acceptance require atomic enforcement.

[Q84/Q85](./decision-register.md#multilingual-attempt-presentation) require complete requested-language translations for formal starts, with no attempt/allowance effects on failure. Practice may use author-permitted mixed-language content disclosed before start. Language switching is creator-configurable, on by default for practice and off for formal examinations; languages and exact translation versions are bound at start. Switching cannot reopen closed/prohibited content or expose translations added later, and existing equivalence/scoring/release rules remain.

[Q74](./decision-register.md#single-server-confirmed-data-durability) requires preservation of confirmed examination data and balance operations after loss of the working server and its disk. Prove the defined failure scenario with independently durable facts/material and a recovery exercise; this is not a claim that current deployment meets the target or survives every catastrophe. Q75 has no numerical service-restoration target and remains operational planning rather than a universal prerequisite for quiz-domain development.

[Deployment sequencing](./decision-register.md#deployment-separation-readiness) keeps the current small-VPS assumption. The accepted preparation uses location-independent backend/frontend/database/storage boundaries, streamed storage ports and stable version metadata, shared durable job/attempt/billing/idempotency state, short transactions and recovery safe across restart or later concurrent backends. When a balancer is added, correctness must not depend on sticky routing. No additional S3 daemon on the same VPS is selected. Restore preserves exact required originals and replays authorized deletions before reopening access. This is architectural readiness, not proof of Q74 or a selected operational recovery-time target. [Q91–Q93 and the recovery boundaries](./open-questions.md#concrete-transcription-fsrs-recovery-options) are approved; [the remaining inventory](./open-questions.md#remaining-owner-decisions) separates numerical tariff configuration, deferred operations and technical verification from issue synchronization; numerical N does not block it.

Remaining owner questions are maintained separately in [open questions](./open-questions.md), rather than mixing approved defaults with unresolved choices. That register identifies the source, owner and affected implementation/activation boundary for each item.

Partial decisions retain their approved clauses. Their undecided parts cannot be filled by a candidate strategy or an illustrative example in this document. The [Q01–Q26 batch](./decision-register.md#quiz-certificate-batch-approved) records approved media, administration, retention, accommodations, Live, reporting and repetition refinements. Q13 tag retirement preserves existing bindings while hiding new selection. Q18 approves incomplete drafts, full publication/start sufficiency and author-configured reserve levels/order; proof implementation and exceptional recovery remain. Q23 chooses best-result default and informed risk retakes with a preconfigured finite deadline initially. The [Q27–Q33 follow-up](./decision-register.md#quiz-certificate-followup-approved) resolves confirmed irrecoverable cancellation, no-result risk selection, operator repair authority, no initial rate exemptions, balanced random teams and separate report metrics. Q29 requires finality before certificate issuance. The [P1–P5 evidence](./open-questions.md#preparation-evidence) records actual code boundaries, calculations and remaining implementation/policy inputs; it does not select unapproved values. Initial practice retention, legacy-path retention, operator-controlled fallback and guarded resume remain decided; exceptional erasure, compatibility, coordination and operational readiness keep their gates. Implementation issues must reference the applicable approved decision and any remaining gate; they must not reopen already approved policy without a new owner decision.

<a id="recording-intake-workflow"></a>
### Recording workflow from upload to reusable text

The [13 December 2026 decisions](./decision-register.md#recording-intake-contract) govern
the separate recordings API. [Owner status reads (#296)](../testing-guide.md#recording-status-contract-296)
use `GET /api/v1/recordings/{recordingId}` in the `media` group. A known stage,
including a failed or unresolved one, returns 200. A failure to read the state
returns a problem response. The route defaults to off and requires a committed
state reader from the recording workflow. Upload and command routes remain separate.
The two document uploads and `POST /api/v1/quizzes/generate-from-upload` retain their
existing request, response, permission and error behavior. The following are user-visible
steps. [Wire details and activation evidence](./open-questions.md#recording-intake-readiness)
remain separate work.

For user commands that require `TRANSCRIPTION_CREATE`, including admission (#1030)
and track selection (#1031), call `TranscriptionAccess.requireCreator()` in the
transaction performing the protected write. `@RequirePermission` and
`AppPermissionEvaluator` check the permission name alone. Only the transactional
check verifies the matching resource and action and holds the grant through
completion. Use the returned account ID to verify ownership, the exact revision
and the applicable tenant scope before acting.

1. **Admit a private upload.** [POST /api/v1/recordings](../testing-guide.md#recording-upload-317)
   accepts a file and command UUID in the multipart body. Its 202 response is
   the original admission receipt even if inspection has since finished.
   The upload switch is independent of the status switch. Both default to off.
   Resolve the authenticated owner and `TRANSCRIPTION_CREATE`
   (#1029), initially granted to all registered users independently of `QUIZ_CREATE`.
   Enforce the declared type at admission (#317), the measured file limits (#297)
   and the configurable initial limit of three simultaneous unconfirmed recordings
   per user (#1030). Concurrent admissions must not both take the last slot.
   Persist the private source revision and original 24-hour deadline. Return an ID
   while inspection is pending. Admission does not reserve funds or start transcription.
   The [internal admission contract](../testing-guide.md#private-recording-admission-1030)
   serializes per account across scopes. [Cancellation, invalidity and quota after failure](decision-register.md#temporary-recording-originals-1030)
   govern reuse and disposal. The stage writer must publish its lifecycle fact in
   the same transaction as the source transition.
2. **Inspect and select.** #1031 discovers audio tracks on the staged revision and
   uses #294 and #297 for validation. Reject missing audio, select a single track or
   wait for the owner to choose among multiple tracks. A bilingual lecture must not
   silently default to the first language. Distinguish corrupt input from processing
   unavailability. [Inspection commands and recovery](../testing-guide.md#asynchronous-recording-inspection-1031)
   bind each choice to its revision and version. The owner can change tracks
   before confirmation. [A rejected track and a local outage](decision-register.md#recording-inspection-and-selection-1031)
   require different actions. Reconnecting uses the latest authorized state
   through #296 once the combined workflow reader is active.
   The [internal progress projection](../testing-guide.md#internal-source-progress-309)
   reuses that read for #846. It groups the exact owner-visible state by step and
   activity without adding a polling endpoint or changing the status response.
3. **Offer and confirm.** #305 uses #306 to bind the owner, source revision, selected
   track, measured duration, rate, total and original expiry to a stable offer.
   At an illustrative ten tokens per minute, 1,820 seconds costs
   `ceil(1820 × 10 / 60) = 304`. Preserve subsecond precision through one final ceiling.
   A tariff change leaves this offer intact. At confirmation recheck current authority,
   exact offer and expiry, then check funds and reserve once with #308. Insufficient
   funds leave the offer available until expiry. Replaying a successful confirmation
   returns the committed result. A stale or conflicting request cannot authorize work.
4. **Transcribe and deliver.** Only a confirmed, funded stage can enter
   [confirmed recording routing (#295)](../testing-guide.md#confirmed-recording-routing-295).
   The worker resolves a live claim against the original selection, reservation
   and execution window. Recheck access after opening the private revision and
   before resolving each part. The converter returns evidence to the workflow.
   #846 serializes dispatch, cancellation and durable publication. The ten-minute
   execution budget starts on first execution. Unknown outcomes require reconciliation.
   An unfinished cancelled or definitively failed stage releases its reservation once.
   Durable owner-readable publication wins over a later cancellation and settles once.
5. **Clean up and reuse.** Delete the original once successful delivery and recovery
   permit. A definitive technical failure leaves only the unused portion of the
   original 24 hours for a newly confirmed operation. Preserve evidence needed for
   unresolved outcomes. The private transcript follows Q90/#844. A user may stop here.
   Generation requires its own authority, exact quote and confirmation. Declining or
   failing generation leaves the paid transcript available.

For progress, use the committed recording identity through delivery and the separate
generation offer. Only an independently authorized job status can supply generation
percentages. A completed link fetch likewise establishes only that the fetch succeeded.
Neither polling nor reconnecting authorizes a subsequent step.

#### Temporary recording recovery (#1057)

Anna uploads a lecture on Monday at 14:00 UTC. A backup at 15:00 contains
the pending row and audio. She cancels at 16:00 and the original is erased
at 16:05. Restoring the backup at 18:00 must keep that generation unavailable.
Reconcile the cancellation before inspection, reuse, confirmation, status,
processing or quota accounting. An unrelated unconfirmed upload from 14:00
still expires on Tuesday at 14:00. A delivered transcript keeps its identity.
Uncertain processing and its reservation remain protected.

- Apply [R03](decision-register.md#r03) to the exact V186 revision and V187
  inspection. Use the current installation, owner, organization, purpose,
  permission, references and protection version. Q08 pauses scheduled action.
  Resume after release with a fresh grant and recheck its protection version
  through the attempt. Keep the original intent identity and erasure time.
  A preservation conflict requires [Q70 resolution](decision-register.md#erasure-preservation-conflict).
  Under Q37 continue other independently authorized work.
- A V188 receipt records the committed intent and the first verified erasure
  time. Preserve intent independently before touching the object. The guarded
  store must reconcile a lost reply for that generation. Couple final disposition,
  receipt and scoped audit in MySQL. A retained transcript, funding and paid
  stage decisions are outside this action.
- Require [independent coverage](durability-and-recovery.md#deletion-coverage)
  for every import, even an empty interval. Authenticate the snapshot, writer
  lineage, exact scope, ordered actions, original times, copy inventory and
  required end separately from the exported records. A fresh import ID prevents
  reuse of a restored checkpoint. Each step verifies its link and captured
  versions before touching storage, then commits with its checkpoint. A gap
  keeps affected reads closed. A scheduling hold cannot revive an erased copy.
- If the database snapshot predates Anna's upload, recover her original
  command and terminal receipt from authenticated admission metadata. A
  repeated command cannot reserve a slot or extend expiry. Restore the
  inspection result with the source and checkpoint. V189 adds CLOSED for
  cancelled or delivered sources, keeping them out of inspection work.
- Under Q65 the backup deadline remains 30 days from Monday at 16:05. Report
  backup removal as pending until separate installation evidence exists (#1058).
  See [local recovery tests and activation requirements](../testing-guide.md#temporary-recording-recovery-1057).
  These internal services add no public or offline operation.

---

## Deliberate Non-Goals

[Q40](./decision-register.md#preparation-batch-approved) explicitly limits the initial product to quizzes, with no standalone or in-quiz AI chat and no conversational clarification/follow-up flow. Non-conversational ingestion/generation serving quizzes remains in scope. Existing utility endpoint exposure and client compatibility need an implementation inventory; this scope decision is not runtime evidence that those routes are already disabled.

This architecture does not require:

- one release containing every listed capability;
- a universal workflow scripting language;
- AI-based adaptive selection;
- AI grading;
- proctoring or surveillance;
- plagiarism detection;
- video or chat;
- public matchmaking;
- distributed global live infrastructure;
- full offline execution for every mode;
- immediate migration of historical attempts;
- a current iOS implementation.

These may require separate product and architectural decisions.

---

## Testing Strategy

### Unit tests

Use for:

- pure policy validation;
- policy composition;
- selection;
- ordering;
- timing calculations;
- lifecycle transitions;
- grading algorithms;
- review-release decisions;
- stable hashing and canonicalization.

### MVC and OpenAPI tests

Use for:

- participant-safe representations;
- privileged representation isolation;
- authorization negatives;
- RFC 7807 contracts;
- idempotency headers and conflicts;
- schema compatibility;
- legacy-route responses.

### MySQL integration tests

Use for:

- transactional attempt creation;
- immutable form persistence;
- start-limit concurrency;
- answer-save/submit races;
- grading races;
- release races;
- uniqueness and foreign-key constraints;
- adapter compatibility with historical rows.

### Compatibility fixtures

Maintain fixtures for:

- every existing `AttemptMode`;
- existing practice flow;
- existing assessment flow;
- legacy share links;
- authenticated attempts;
- sentinel anonymous attempts;
- historical rows without policy/form data;
- old request fields and response shapes.

### External systems

Automated tests never call real:

- AI providers;
- payment systems;
- email providers;
- storage providers;
- identity providers;
- certificate providers.

---

## Quality Gates

Every implementation issue must:

- follow the repository issue-writing guide;
- have explicit readiness decisions;
- remain narrowly scoped;
- identify its domain owner;
- define API and data changes;
- define authorization and privacy behaviour;
- define failure and offline behaviour;
- define compatibility impact;
- include automated tests at the correct level;
- record essential manual/operator verification in the handoff when automated evidence is insufficient; create a manual-testing file only when the owner directly requests one;
- use feature-owned interfaces across package boundaries;
- use additive Flyway migrations;
- preserve logs and metrics free of secrets and sensitive content;
- follow the [repository branch and delivery rules](../../AGENTS.md#branch-and-deliver).

Use the [repository review-size guidance](../../AGENTS.md#agree-on-the-work) when estimating an implementation issue.

Documentation-only changes validate links, Markdown, and consistency with the tracker and child issues.

---

## Cross-Issue Invariants

Every issue in this programme must preserve these invariants.

1. The server, never the client, decides authorization, participant identity, navigation, timing, grading, and disclosure.
2. Every new policy-driven attempt references immutable content.
3. Every new policy-driven attempt executes a versioned resolved policy snapshot.
4. Every delivered fixed form is persisted.
5. Every progressive form extension is persisted before delivery.
6. Resume never changes previously delivered content or order.
7. Correct answers use stable domain IDs, not visual positions.
8. Question selection and question ordering remain separate.
9. Submission, grading, result finalization, release, and review remain separate.
10. Participant, authoring, grader, review, and reporting representations remain separate.
11. Quiz, assignment, execution, and review capabilities have explicit scopes.
12. Unknown persisted versions fail closed.
13. Replays, caches, batch requests, and offline queues cannot gain authority.
14. Historical attempts are not regenerated from mutable authoring data.
15. New conventional modes extend presets and typed policies.
16. New algorithms extend narrow versioned strategies.
17. Fundamentally different runtimes use separate bounded contexts.
18. Security-sensitive content does not appear in logs, traces, metrics, public errors, or public cache keys.
19. Full and grouped OpenAPI documents describe the same security and policy contract.
20. Legacy compatibility is explicit and tested rather than assumed.

---

## Architecture Completion Criterion

The architecture is sufficiently extensible when all of the following are true:

- a new conventional practice or assessment mode can be added through a preset and typed policy composition;
- a new question-selection algorithm can be added without rewriting attempt controllers;
- a new ordering algorithm can be added without changing grading semantics;
- a new grading or release strategy can be added behind a narrow versioned interface;
- a teacher can create an immutable timed assignment from a large bank and distribute it safely;
- participants can receive fixed, randomized, or stratified forms that remain reproducible;
- students can use learning-oriented feedback without weakening protected assessments;
- manual grading does not distort attempt completion or result release;
- participant-specific accommodations do not change other participants’ assignments;
- adaptive and branching execution can extend forms progressively;
- live sessions can coordinate ordinary immutable content from a separate bounded context;
- legacy attempts and routes remain readable during migration;
- historical attempts remain reviewable without reading mutable current questions;
- adding a feature does not require expanding one central mode switch across controllers and services.

The intended outcome is not the literal absence of future refactoring. No architecture can guarantee that.

The intended outcome is that new capabilities usually arrive as:

- a preset;
- a typed policy value;
- a versioned strategy;
- an immutable revision extension;
- an application command;
- or a separate bounded context;

rather than requiring a rewrite of the core attempt model.


## Transaction and lifecycle evidence clarified after audit

Document structure processing uses the target short authorize/claim → external AI → short reauthorize/version-check/publication boundary described in [normalized ownership](normalized-document-ownership.md). #850 owns the correction; current implementation still holds the transaction through AI. Public build requires `NORMALIZED`; repeated build of `STRUCTURED` is rejected before AI and is not an existing public replacement operation. First publication stays atomic. Its rollback test must reach real writes and read after rollback in a new transaction; a repeat-build status guard, self-invoked transaction annotations or mocked save calls cannot prove this. No public reset/rebuild or partial-success mode is added.

For transcription Q79, #846 owns cancellation/delivery serialization and #308 owns settlement/release against its committed stage outcome. Cancel-first means an unfinished stage cannot become delivered/charged through a late callback; future dispatch stops, though an in-flight provider call may complete. Durable-delivery-first remains payable once even if settlement is delayed. Unknown provider or commit outcomes are reconciled, not guessed. #306's frozen quote does not itself authorize settlement or quiz generation.

For erasure, #832 and #844 capture scope before losing ownership and dependency
evidence. When a backup predates a deletion, [the #845 recovery procedure](durability-and-recovery.md#deletion-coverage)
requires evidence that survived the loss of the working server. Never recreate a
missing deletion record from test memory. #1058 verifies the selected installation's
backup coverage, starting with #699. Each family still owns its restored read guards.

### Runtime ownership and capability gates

The prerequisite graph must supply actual operations used by conformance tests. Section state/closure is #659, participant section delivery is #615, authoritative section clocks are #660 and their real composition is #711. Flat #524 does not implement section delivery. With Grammar closed at 12:00, prohibited breaks and ten-minute Vocabulary, a real first request at 12:10 handles expiry before content. A separate 12:03 positive-control fixture delivers content with seven minutes remaining.

The section foundation also needs its consumed contracts in the native graph: #552 requires #551; #553 requires #517 and #552; #546 requires #553 and #544; #554 requires #546 and #522 in addition to #696. These minimal edges supply the other structure, policy and canonical-form prerequisites transitively. A dependency recorded only in prose does not make materialization ready.

Formal D38 #668 unconditionally requires #614 persisted ONE_AT_A_TIME delivery/resume, #525 SEQUENTIAL navigation and #634 scheduled release with #697/#675 configuration/decisions. The real #543 answer command must enable a successful next-item transition after an unanswered request was denied; resume retains that position. After the assignment deadline the actual #634 worker releases only TOTAL_SCORE/PASS_FAIL, with #526 participant reads applying #555 disclosure to persisted release facts. Neither flat delivery nor immediate release proves D38. These requirements do not become prerequisites of first practice or FSRS.

### Flat navigation boundary (#525)

`POST /api/v2/attempts/{attemptId}/navigation` is additive and disabled unless
`quizmaker.attempts.navigation-commands-enabled=true`. It requires `ATTEMPT_READ`, the bound
participant and current quiz ownership/full-content-editor authority. It accepts an immutable
`formItemId`, `expectedStateVersion`, and a positive `expectedNavigationVersion` for sequential
policies; FREE requests omit the latter. The case-sensitive `Idempotency-Key` follows the existing
canonical receipt contract. Unknown outcomes are retried with the original input/key.

The internal start accepts an authorized `NavigationPolicy` with independent versioned skip/return
and accepted-revisit settings. Omitted settings preserve the historical FREE representation,
provenance, hashes and start fingerprints. Explicit configuration is author-owned, never a
participant-supplied grant. No active policy is rewritten. Sequential start stores the first form
item at position version 1. FREE never creates a cursor. V101 adds only target metadata and a
content-free receipt extension; it performs no legacy backfill. Disable the endpoint for rollback;
retain captured policies, positions and receipts for a forward fix rather than deleting evidence.

Default sequential navigation advances to the next available item after the current answer is
accepted. Explicit skip/return permits advancing unanswered and returning to an earlier unanswered item; accepted
revisit is a separate read-only choice. Forward navigation passes over accepted items hidden by
the no-revisit policy, but cannot jump over an available item. Returning to a skipped item and
answering it therefore cannot strand the participant before a hidden accepted neighbour.
A move updates only position metadata, trace and receipt,
not answers, lifecycle or grades. Commands for another item cannot bypass the saved position.
Active delivery and participant reads omit accepted items when revisit is prohibited; this does
not erase browser copies or change separately authorized post-completion review.

Identical replay returns the original position/version after current read authorization, even
after a later move or completion. Acknowledgements expose no content or feedback. Participant
views add an optional `navigation` position for sequential policies. Wrong/hidden targets return
non-enumerating 404; stale versions, answer-required and prohibited transitions use typed 409;
unsupported contracts use 422. Malformed requests use 400, authentication 401, corrupt evidence
500 and unavailable/retryable/unknown storage outcomes 503. Responses use `no-store`.
The endpoint belongs only to OpenAPI group `attempts` and is discoverable through API summary.
Metrics use bounded version/outcome labels without resource IDs, answers or keys.

The initial #525 boundary is online, flat and ALL_AT_ONCE. #614 extends that same position and
command boundary with the one-at-a-time contract below. Section locks, editable/proposal
finalization and public rollout retain their own gates; #834 owns its real composed
response/navigation scenarios and #616/#711/#668/#609 retain their activation responsibilities.

### Current-item delivery boundary (#614)

An explicitly author-authorized internal start may capture `ONE_AT_A_TIME` with `SEQUENTIAL`
navigation. Existing constructors, ordinary starts and `FREE_PRACTICE/v1` still default to
`ALL_AT_ONCE`; legacy mode mapping, historical canonical bytes/hashes and old start fingerprints
are unchanged. The new delivery choice has AUTHOR provenance and cannot be granted by a
participant override. No active snapshot is rewritten, and no additional table or migration is
needed: `attempt_navigation` remains the sole current-position authority.

Start atomically assigns the first current item with version 1 and a `QUESTION_DELIVERED`
event. A successful move atomically updates that same position and stores its content-free
result, receipt, navigation event and delivery event. Delivery evidence means the question was
made available at the committed current position, not that a person saw an HTTP response.
Reads/resume do not move the cursor or append another delivery event. An outer rollback or a
failure after a real insert leaves no partial assignment, receipt or evidence. Unknown commit
outcomes require the original request/key; there is no speculative legacy fallback.

`GET /api/v2/attempts/{attemptId}/form` returns only the current readable item and an optional
`navigation` position/version for this mode. Its existing ALL_AT_ONCE envelope is unchanged.
The active participant view applies the same current-item filter, including media reads; future
text, options and media URLs are absent. A current accepted item may remain unreadable under
captured no-revisit rules; its position is still available for a permitted next command.
Read/navigation actions do not imply permission to answer. Direct answer and draft commands
reject a non-current item with the same non-enumerating 404 as an unknown item. Post-completion
review remains governed by its separate persisted release and per-category disclosure checks.

`POST /api/v2/attempts/{attemptId}/navigation/next` accepts the named `NextAttemptItemRequest`:
`expectedStateVersion` and positive `expectedNavigationVersion`, plus `Idempotency-Key`.
It returns `NavigateAttemptAcknowledgement`. The server selects the next permitted stop, so the
client never needs a future item ID. Default answer-before-next, captured skip/return and
independent accepted-revisit settings use the real #525 rules. A guessed explicit forward target
through `/navigation` is unavailable; that endpoint can still revisit a permitted current/earlier
stop. Repeated reads and concurrent commands cannot select a different second next item for the
same expected version. Identical retries return original metadata even after later moves or
completion; clients read the current form to reconcile it. At the last stop, next is a typed 409;
submission remains a separate command.

Both navigation routes use existing `ATTEMPT_READ`, immutable self binding and current
ownership/full-content-editor checks, including on replay. Malformed input is 400,
unauthenticated access 401, unavailable attempts/items 404, stale/answer-required/last-item or
identity conflicts 409, unsupported contracts 422, inconsistent evidence 500 and transient or
unknown storage outcomes 503. Responses are `no-store`; errors contain no content or driver
causes. The endpoint belongs only to `attempts`, with named request/response schemas, examples
and `/api/v1/api-summary` discovery. It uses the existing disabled-by-default navigation gate;
no public start selection or rollout is activated by this increment.

Existing delivery-duration, navigation outcome and typed trace metrics remain bounded.
`quizmaker.attempt.delivery.active.age` samples seconds since the authorized IN_PROGRESS
attempt started, using an injected clock; it is not time spent on the current question, a
deadline or a learning allowance. Telemetry failures cannot change access or command outcomes.
No participant IDs, keys, answers or source text are metric labels.

`NavigationMySqlIntegrationTest` exercises real start/access/receipt/trace/answer/submission
boundaries, RC composition and unsupported-isolation rejection, concurrent next and resume, reached-write
rollback, unknown commits, independent app-context recovery and multi-parent SQL counts.
`AttemptDeliveryMySqlIntegrationTest` and the MVC/OpenAPI contracts protect existing flat
behavior. These local checks do not prove timed D38, section delivery or public activation;
#668/#711/#609 retain their actual composition and rollout gates.

D38 selection is RANDOM_COUNT through actual #545/#547, with a fixed bank and server-controlled fixture seed yielding the approved five-family composition; it is not stratification by family/topic/difficulty quotas. #545 requires #544's strategy contract. #547 requires #600, which supplies #522/#544 transitively; a typed selector double can prove only this extension's real persistence transaction, while D38 uses the actual #545 algorithm. #604 separately requires #547 for real stratified start integration and retains its own structured/topic inputs. It is not a prerequisite of #668, #545 or the generic #547 extension. Readiness checks must inspect each producer's own ancestor closure, not rely on a common downstream conformance issue to provide implementation order.

Release configuration #697 owns immutable versions, validation and saved instants, not release execution or certificates. Its R05 choices are approved. #633/#634 prove their actual release transitions, authority, replay and restart; #633 consumes #698 mandatory audit. The dual manual/scheduled trigger mode requires both real commands as a conditional integration gate. #836 owns finality proof and #557 retains actual certificate issuance, including conditional approval/date modes. Assignment publication #621 likewise owns publication/supersession, while #835 owns transfer/access and #798 revocation/cancellation. Real start/submit races in #798 additionally require #534/#529 for the enabled integration; a prebuilt active-attempt fixture proves only the local cancellation writer.

Notification producer #837 has a mandatory first real writer: #556 immediate release. The release/evidence/receipt and bounded semantic event/outbox write commit together. Tests must reach a failure after actual release writes and before event completion/commit, observe neither side from a fresh transaction after rollback, and prove successful retry/restart with one source version and stable event identity. A best-effort after-commit callback or fake release cannot establish this. Consumer #800 is not a prerequisite of event production; it owns in-app state, preferences, daily retries, cancellation, unknown-outcome reconciliation and the single scoped manual send.

Before notifications from a source activate, #800 composes its actual consumer with #837 and that source writer, faking only external sending/status providers in the full path. #837's classifier/event-reader fixtures do not prove visible notices, and #800's synthetic persisted-event fixtures do not prove source atomicity. Optional source integrations use #633/#634 release modes, #550 selected-result/validity transitions, #557 issuance, #635 certificate lifecycle/reason clarification, or deferred #639 manual/mixed correction. These owners retain their state machines; #837 does not implement manual grading or reinterpret initial automatic grading as a correction. Each enabled producer needs its own atomic source/event proof, while first release remains independent of later producer types.

Certificate lifecycle #635 owns real status/history/causality and verified reason-clarification writes; #558 owns public status/privacy/cache reads. Before lifecycle verification activates, #558 composes real #557 issuance, #635 correction/revocation/supersession and its actual public endpoint. Warm the read, commit a real transition and verify its new minimal status. Separately reach a failure after actual lifecycle writes/flush before commit, verify the previous state in fresh transactions and HTTP reads, then retry successfully and restart. Prepared status fixtures remain useful for local projection tests but cannot replace this composition. Event atomicity remains #837 and delivery #800; #635/#558 need no mutual unconditional dependency.

Account deletion has a separate command owner #851: real account/profile/authentication writes and resumable orchestration using #844 personal-source cleanup and, transitively, #699 core-history cleanup. Neither a User deletion flag nor #699's core-family apply is full account deletion. Exact family scope and truthful partial/completed evidence must survive ownership removal; do not infer an unapproved post-deletion status-access policy. #558 owns conditional integration through the actual #851 command, real #699 and the public certificate endpoint, with #635 additionally for correction/deletion races. A holder can lose their account and personal history while the old usable verification link still reports the retained certificate's actual status, without contact/private result disclosure or reactivation after correction. The account task does not depend on certificate reads; these conditional gates do not block D38, first-release notifications or independent foundations.

Practice translation #95 uses real #600 start and #526 participant views over immutable #94/#700 versions. Formal translation additionally composes #534 assignment binding and #549 allowance in the #668 capability gate; section translation uses #615/#616 in #711. Both remain conditional extensions rather than blockers of authoring or first practice. An incomplete-language denial only establishes the intended invariant if the same formal path successfully starts a complete-language control and consumes exactly one allowance. Unsupported capability, exhausted allowance and legacy status-only resume are not substitutes for that proof.

Draft storage #541, commands #542 and immutable acceptance #543 prove their own real writes; #834 proves editable conversion and rollback, and #628 proves cleanup eligibility without destroying unresolved work. #702 owns real base expiry through the canonical #529 terminal persistence/receipt/trigger boundary. An expiry cause does not pretend to be voluntary submission or disable require-all in the saved policy. Scoped extension doubles cannot replace real base expiry, while #668/#711 provide full timed/section integration.

Navigation integration in #834 additionally requires real #525 and successful next/skip/answer/return controls. Base editable-finalization can complete independently. #614 one-at-a-time delivery and #616 section locks are needed only for variants that use them; a missing route or fake cursor does not establish either navigation denial or success.

The [#664 delivery boundaries](retention-and-erasure.md#delivery-boundaries) assign
proof separately to each family. #699 owns core deletion and real database replay,
including histories without uploaded files. Its test commits deletion, preserves
bounded independent facts and restores old attempts, forms and answers in a fresh
context. Inject failure after a write and before the checkpoint commits. Verify
after restart that the real handler blocks reads until replay succeeds. Missing or
incomplete coverage keeps the affected scope closed.

#832 and #844 inspect actual object generations and replay their own actions.
A handoff cannot establish physical erasure. Local database replay needs no provider
selection. The [#845 installation rehearsal](durability-and-recovery.md#recovery-procedure-and-installation-rehearsal)
requires separate proof of independent durability and backup removal. Personal practice
retains details and results beyond the old 12/24-month thresholds. Formal and technical
baselines remain class-specific and organizations cannot override periods initially.


### Implemented overall expiry foundation (#702)

The internal system-expiry command reuses #529 terminal persistence with an explicit EXPIRY
cause. It preserves immutable accepted answers, closes missing responses without disabling the
saved require-all rule, and records effective completion at the saved overall deadline separately
from processing time. A durable system receipt, SYSTEM trace event, submission and existing
finalization intent commit atomically. The real automatic-result reader recognizes this cause;
voluntary completion retains its original validation.

A derived deadline-indexed work queue and transaction-scoped root claims support bounded batches,
multiple workers and restart. There is no persistent lease to strand, participant impersonation,
legacy backfill, or new public API. The scheduler is disabled unless explicitly configured and
remains subject to #668/timed activation gates. See the [expiry runbook](../runbooks/attempt-expiry.md).
Editable conversion (#834), section events (#660/#711), pause (#602), full timed conformance
(#668), and public activation retain their independent owners and evidence requirements.
