# Architecture decision register

Synchronized: **23 October 2026**. This register summarizes approved issue clauses and explicit subsequent repository-owner decisions. The A/D approvals were recorded on 20 August; R refinements were recorded on 21 August 2026. A later explicit owner decision recorded below takes precedence over an older issue clause within its stated scope; source issues retain the remaining bounds, exceptions, permissions and acceptance criteria.

**Approved target behavior is not implementation or activation evidence.** An open issue can contain approved decisions and unfinished implementation. An approved decision can also have an unresolved interaction with another decision. Recommendations are not approved clauses.

Use [open questions](open-questions.md) for unresolved choices, conflicting clauses, engineering preparation, and ownership gaps. The [target architecture](policy-driven-quiz-execution.md) explains the model.

<a id="learning-history-selection"></a>
## Mistake and unanswered Learning selection (#648) — DECIDED

On 24 November 2026 the owner confirmed the #648 proposal with options 1A, 2A and 3A.
For the exact learner/quiz/publication/question revision, a mistake is the last accepted
assessment answer from a completed target attempt when that answer is incorrect. A later
correct accepted answer removes the mistake. An omission is not an answer and neither creates
nor clears an earlier mistake. Equal acceptance times use the unsigned response UUID as a
stable tie-breaker; result-worker completion order does not decide which answer is last.

Unseen means not yet answered: no accepted target assessment answer (including an active
attempt) and no committed Learning session response for that exact identity. Enrollment,
delivery and opening a question do not count as answering it. Both modes preserve publication
authored order and select one occurrence per question revision. The existing explicit batch
bound applies; this adds no default batch size, daily quota or implicit source fallback.

This approval covers internal read-only adapters and selection provenance, not new HTTP start
modes, schedule transitions or public activation. Current source authority and result disclosure
remain required; hidden correctness cannot be recovered through a mistake list. Ambiguous
legacy history is explicitly unavailable rather than mapped onto current question revisions.

For #1084 the owner subsequently selected option A. The existing online session command
may use either history filter for an authorized single publication, including questions
without enrollment and questions whose review is not due. These are practice sessions.
An accepted answer records private session progress and counts as an answer for future
unanswered selection. It neither enrolls an item nor advances FSRS or a custom plan.
New history starts require a separate opt-in that defaults to disabled.

<a id="learning-session-presentation"></a>
## First Learning enrollment and question order (#578) — DECIDED

On 20 November 2026 the owner approved preparing the entire immutable quiz revision on the
first explicit enrollment. Use the existing publication contract binder in the same transaction
as enrollment. A failure rolls back preparation, command credit and all schedule writes.
A learner can start with an ordinary published revision and empty Learning storage.

The author can opt into question shuffling with `shuffleLearningQuestions` on the quiz.
Existing and new quizzes default to false. Start preserves the due selector's order by default.
When enabled, start shuffles the selected questions once and saves the resulting form.
Option order and due eligibility are independent of that setting. Resume and exact command
replay use the saved form even after the author changes the flag or publishes a newer revision.
The [initial source authority](#learning-author-source) and #650/#667 activation gates still apply.

<a id="learning-response-order-and-mode"></a>
## First Learning response order and explicit review modes (#650) — DECIDED

On 21 November 2026 the owner approved sequential responses in the saved presentation order,
including a form shuffled at start. Only the next unanswered item accepts a fresh command.
Exact accepted commands retain their original acknowledgements after later progress.

The owner also approved an additive single-question start for an already enrolled item in the
learner's own authorized publication. Explicit early review can advance a not-yet-due step.
Explicit extra practice records session progress without an FSRS transition. The existing due
selection remains the default. These choices keep the initial author-source and D33 rules and
leave first public conformance with #667.

In the #650 review, the owner approved automatic supersession when a committed scheduled
response advances a step that is still unanswered in another active session. End that session
and release all of its cycle captures in the winning response transaction. Retain accepted
progress and original acknowledgements. Extra-practice sessions can continue because their
responses do not depend on advancing that step. Ordinary active-session restart protection
continues for sessions that can still proceed.

<a id="learning-author-source"></a>
## Initial Learning source authority (#692) — DECIDED

On 20 November 2026 the owner selected personal authored material for the first implementation.
A signed-in learner may use their own confirmed published quiz revision while they remain the
quiz owner with current access to that publication. Check both retained and current ownership,
including on session reads and exact replays. A later publication can move the head without
invalidating that proof for the captured revision. A catalogue listing, moderation of somebody
else's quiz, organization membership alone, or an assessment score release cannot grant the
whole source. Foreign material needs separate authoritative access to the exact revision before
such learners can be enabled. #578 uses this authority on its opt-in routes. D33 applies to accepted
logical mutations; Q95 continues to govern strategy choice within already accessible content.

<a id="result-notification-producer"></a>
## Initial durable result-notification producer (#837) — DECIDED

**Decision date/source:** 19 November 2026, explicit owner approval of option A in the #837
implementation chat: produce events for new releases, without historical backfill. The owner
reports that no old releases exist; this context is not an inventory of every deployed database.

The first producer is the real #556 immediate-release transaction. Its release, trace and one
immutable notification reference commit together. Replays retain the same source identity and
do not emit a second event or synthesize historical notices. Existing release acknowledgements
remain compatible. The event records only immutable source/result references, time and permitted
notification categories; no answers, contact information, score values or private reason text.

The #800 consumer owns current recipient/access checks, in-app notices, preferences, delivery,
deduplication and any sending acknowledgement. Reading an event does not acknowledge/delete it.
First release adds no email category. Other source kinds have classification contracts only;
their actual producer integration remains gated on the named real writers and #837 source tests.
Neither the classifier nor this foundation activates scheduled/certificate/correction notices.

<a id="fixed-form-integrity"></a>
## Fixed-form integrity and pre-fingerprint forms (#613) — DECIDED

**Decision date/source:** 18 November 2026, explicit owner approval of #613, including selection
of the strict transition option and the requirement to exclude large content from hashing.

New complete v2 forms/orders persist a versioned SHA-256 over identity, saved positions, contract
bindings and option order only. No document/question text, answer, image or source payload enters
the digest. Calculate it while writing the aggregate and verify the already selected metadata
before delivery; do not add content reads or assemble an aggregate JSON buffer for this purpose.
The fingerprint detects accidental changes, not a privileged rewrite of both evidence and digest.

Existing v2 order rows without fingerprint evidence remain explicitly unverified. Reads and exact
replays must not initialize their digest or fall back to mutable questions/legacy. Inventory any
such rows before rollout; their presence requires an explicit transition rather than an automatic
backfill. The owner's current context is that policy-driven execution is unused and only legacy
quizzes are in use; this is not a production-database inventory. Legacy v1 and its classified
no-form history keep their existing compatibility path. Activation remains separately owned.

<a id="v2-read-committed"></a>
## V2 execution transaction contract (#905) — DECIDED

**Decision date/source:** 14 November 2026, explicit owner request to implement #905 after #906 phase A.

Standalone v2 commands and participant reads own READ_COMMITTED transactions. Participating
calls require actual RC; unsupported or unresolved isolation is rejected before identity/domain
SQL or receipt reservation. Writes also reject read-only callers. DEFAULT metadata requires
one bounded inspection of the enlisted connection, cached for that transaction and suspended
with it. Callers establish isolation before work and must not change session/connection
transaction characteristics or bypass Spring ownership inside an active transaction. Driver
session values and cached metadata cannot prove the isolation of a pre-existing snapshot after
such unsupported manipulation; this guard is not a general connection-tampering detector.
Existing expiry, automatic-result and release workers retain independent REQUIRES_NEW
transactions, now explicitly RC. No other command silently suspends its caller.

Domain effects, trace and receipt remain atomic, and participating returns are provisional.
JPA callers flush relevant pending inputs before JDBC work and refresh/reload stale managed
outputs afterward; services do not unconditionally flush or clear the persistence context.
Current authorization, rollback-only on caught participating work failures, commit uncertainty,
exact replay, and post-read review INACTIVE semantics are preserved. Invalid composition is a
bounded integration error, not a retryable command outcome.

Legacy v1, V108, the independent RR compatibility report, publication/binding contracts and
global pool/server defaults remain separate. #906 phase B owns removal of freshness-only locks;
#629/#907 integrate the batch owner with this contract; activation remains separately gated.

## Question-contract lock intent (#906 phase A) — DECIDED

**Decision date/source:** 14 November 2026, explicit owner request for phase A in the implementation chat.

Participant contract resolution declares READ and takes shared question-identity locks, even
inside a write transaction. Binding declares WRITE for its complete revision scope before any
resolution and takes exclusive locks. READ-to-WRITE upgrades fail with terminal scope violation;
owner checks, canonical order, rollback/savepoint and REQUIRES_NEW scope isolation remain.
This permits independent authorized participants on one revision without weakening binding.
Phase A itself does not change isolation or remove current-read/range locks. The subsequent
#905 contract above narrows v2 composition to RC; phase B remains separate work.

## Exact publication-binding replay (#913) — DECIDED

**Decision date/source:** 15 November 2026, explicit owner request to implement #913.

An authenticated publication-binding repeat may establish a singleton READ scope when a
non-locking metadata hint matches the complete expected set. Under shared question-identity
protection it revalidates current membership, exact IDs/versions/hash and registry support.
Only that verified no-op returns without WRITE. A hint miss leaves the original WRITE path
available without a binding-row shared lock or scope upgrade. A post-lock mismatch fails closed.
The hint reads the caller's connection, including its own uncommitted data; there is no new
transaction or independent commit. An old RR hint may miss a later winner and select WRITE;
this does not change #598's correctness contract or promise RR replay-path performance.

Explicit caller scopes are preserved. Repeated exact publication replays may reuse their own
READ scope, but ordinary READ callers cannot bind, WRITE callers keep their reservation, and
late expansion remains terminal across savepoints. First/different binds retain the original
canonical exclusive write path. Current publication authorization and caller rollback remain.

## Immutable execution reads (#906 phase B) — DECIDED

**Decision date/source:** 14 November 2026, explicit owner request for phase B after #905.

V2 reads of complete immutable forms, option orders and revision content use ordinary batched
SELECTs inside the checked RC boundary. Form creation/materialization also owns or joins writable
RC, rejecting incompatible callers before work; exclusive form/order roots still serialize exact
replays. Children need no extra locks for freshness or replay comparison once their root is owned.
Legacy isolation and #598's independent canonical binding/scope contract remain unchanged.

This relies on atomic aggregate creation and append-only application writers, not on a fictional
DB-wide immutability guarantee. Flat schema-v1 revisions have no blanket UPDATE-prevention
trigger. Existing schema-v2/v3 root/section/case triggers have their narrower documented scope;
RESTRICT prevents referenced deletion, not arbitrary UPDATE. No new schema guard is introduced.
Current access/revocation, lifecycle, receipt, binding and publication locks remain authoritative.
See the [lock/invariant inventory](policy-driven-quiz-execution.md#immutable-read-lock-inventory)
for roots, writers, completeness and deletion evidence. No old-RR fallback or projection is added.

<a id="authoritative-response-writes"></a>
## Authoritative RC responses and atomic batches (#629 / #907) — DECIDED

**Decision date/source:** 15 November 2026, implementation of #907 on the delivered #905/#906 baseline.

Accepted rows remain the only answer authority. Single and batch commands serialize their own
attempt through its lifecycle row, reserve their existing semantic receipt and read authoritative
existence/reference metadata in RC without extra read locks. No RR fallback or growing identity/
reference JSON is introduced. Same-attempt conflicts, authorization/revocation, exact provenance,
unknown-commit replay and caller rollback retain their existing meaning.

The real #629 implementation is adapted from `703bfbe3` (batch foundation `ad1cd033`, safety
refinement `74b01548`), with its bounded acknowledgement storage from V112 and without V113/V114.
The batch has one RC transaction and one receipt, prepares all items before the first write,
retains the 500-item/5 MiB/per-text limits and deterministic form-order errors, and stores the
identifier-only acknowledgement once. Its v2 route remains independently disabled by default.

Read-only deployment inventory on **15 November 2026, 01:49:40 UTC** found MySQL **8.0.43**,
`quizmakerdb`, successful history through V111, no failed history, no V112–V114 entries, no target
projection columns/triggers and no batch-result table. This selects the unapplied path for the
checked deployment. No repair or historical checksum change is needed. An additional environment
with those historical migrations requires its own compatible transition before deployment.
Legacy V108 and allowance `start_ids` are not changed. See the
[response inventory](policy-driven-quiz-execution.md#authoritative-response-inventory).

<a id="assignment-eligibility-window"></a>
## Assignment start availability boundaries — DECIDED

**Decision date/source:** 12 November 2026, explicit repository-owner confirmation of #532 in the implementation chat; option A.

- An assignment start window is `[opensAt, closesAt)`: the exact opening instant is eligible; the exact closing instant is not. Either absent bound is unbounded on that side. Compare the injected server clock against the captured UTC microsecond bounds without rounding the clock or adding grace.
- For a 10:00–11:00 assignment, an otherwise eligible participant can pass the check at 10:00 and before 11:00, but not at 11:00. Other permission, visibility, organization, audience and current-publication checks remain independent.
- #532 owns the read-only internal decision. #534 must revalidate at atomic start; an earlier allow is not a reservation. This does not change existing attempt deadlines, active attempts, guest access, or legacy routes.

<a id="random-percentage-selection-ceiling"></a>
## Random-percentage selection size — DECIDED

**Decision date/source:** 9 November 2026, explicit repository-owner confirmation of #545 in the implementation chat; option A, round upward.

- `RANDOM_PERCENTAGE` selects `ceil(eligible item count × percentage / 100)`. For example, 33% of ten selects four; 50% of three selects two; 0% selects zero and 100% selects the entire eligible bank.
- The internal fixed-precision configuration expresses percentages in basis points (`3300 = 33.00%`, `1 = 0.01%`, `10000 = 100%`). Integer arithmetic preserves the ceiling without floating-point drift.
- An empty bank remains an empty selection; this does not authorize starting an empty attempt. `RANDOM_COUNT` rejects a requested count greater than the eligible bank without partial selection or fallback.
- A13's largest-remainder allocation across groups remains unchanged. This rule determines the total random selection size, not stratified quotas, family proportions, or a new minimum-one constraint.
- #545 owns the pure algorithm and bounded seed evidence; #547 owns actual start/form persistence and #668 owns the real randomized formal scenario. No public capability is activated by this decision.

<a id="legacy-answer-projection"></a>
## Retained legacy answer projection — DECIDED

**Decision date/source:** 10 November 2026, explicit repository-owner confirmation in the #848 implementation chat.

- Retain `answers` and its `(attempt_id, question_id)` uniqueness, the specific attempt row lock, old REPEATABLE_READ compatibility and caller-transaction atomicity.
- Commands read a versioned, database-maintained projection of only answer ID, question ID, correctness, saved score and answer time. They do not independently reread physical answer rows on each invocation. Migration and synchronous INSERT/UPDATE/DELETE maintenance establish correspondence; malformed/unknown projection state fails closed.
- This replaces the earlier literal per-command physical-row-check requirement. Arbitrary administrative bypass requires exact reconciliation before returning data to use; the projection is not claimed to detect every structurally valid manual corruption.
- Pause and drain all legacy write paths on all instances, including affected background/maintenance writers. Resume only after trigger installation, population and successful exact source reconciliation. Failure never automatically reopens writes.
- Acceptance includes independent attempts while the reader transaction remains open, the adjacent-UUID fixture, RR/shared/preloaded state, real rollback checkpoints, migration failure/retry, all nine families, bounded SQL and measured large-batch write/JSON cost, then full verify. No general deadlock-freedom, new retry policy, grading/disclosure change or deployment activation is selected.

**Consumer:** [#848](https://github.com/Gegcuk/QuizMaker/issues/848); implementation and rollout details are in [retained-answer uniqueness](policy-driven-quiz-execution.md#retained-answer-uniqueness-and-rollout-848). The earlier ID-only/child-locking candidate is not accepted as completed evidence.

## Reading order and document status

| Source | Role |
|---|---|
| Dated explicit owner refinement recorded below | Current approved outcome within its stated scope; reconcile older consumer issues before implementation. |
| Linked approved GitHub clause, including subsequent R refinement | Authoritative decision; use its explicit scope and unresolved qualifications. |
| This register and [open questions](open-questions.md) | Local decision index and unresolved-work index, synchronized on the date above. |
| [Policy-driven execution](policy-driven-quiz-execution.md) | Target design and invariants; illustrative examples do not activate capabilities. |
| [Normalized document ownership](normalized-document-ownership.md), [question contracts](../question-contracts.md), generation [coverage](../quiz-generation-coverage.md)/[idempotency](../quiz-generation-idempotency.md), [generation finalization](../runbooks/quiz-generation-finalization.md) | Scoped descriptions of implemented contracts; check current code/tests for delivery evidence. |
| [User-defined intervals](policy-driven-quiz-execution.md#custom-learning-intervals), [Q94–Q114 outcomes](#custom-interval-decisions) and [approved mixed-unit semantics](open-questions.md#custom-interval-mixed-unit-order) | Q94–Q114, including DST resolution and nominal mixed-unit ordering, are approved on 22 October 2026. No product question remains open within the selected custom-interval scope; implementation and conformance evidence are still required. New capabilities belong in Learning; the selected FSRS increment and legacy compatibility remain separate. |


<a id="learning-initial-selection-and-mastery"></a>
## Initial Learning batches and deferred public mastery — DECIDED

**Decision date/source:** 23 October 2026, repository owner accepted the audit recommendations for both daily quota and mastery.

- Initial due selection has bounded pages/sessions but no daily study quota. Reaching a page/session size does not prevent another session that day. Existing request/command-rate limits remain separate; neither local-day activity grouping nor a rate limiter defines a daily learning allowance.
- Example: with 100 due questions and a selected batch of 20, the learner may continue the other due questions on the same date. Twenty is an example, not a new default. Distinguish end-of-page/session, no currently due items, paused state and finite-plan completion.
- Defer the public mastery indicator to #847. First FSRS/custom/nested releases may show their approved due/review/plan facts without a mastery percentage. A target retention of 0.90, an 80% examination score or completion of a finite interval plan is not an approved measure of mastery.
- The future definition must specify meaning, units, evidence sufficiency, strategy/version semantics, revision handling and quiz aggregation with concrete expected examples before implementation. No formula or threshold is selected here. This is a scope decision, not a reason to delay #577/#649/#667/#839/#840/#841.

**Implementation owners:** #576 selection, #578 explicit enrollment/start boundary, #649 common active-cycle authority and FSRS state, #650 review, #667 first empty-state conformance; #839 custom plans reuse the shared cycle authority, #840 custom progression and #841 nested selection. #681 carries the refined A35 boundary.

**Due-order refinement, 19 November 2026 (#576):** the owner approved option A in the
implementation chat: earliest due instant first, then immutable question-revision ID in
ascending unsigned UUID byte order. This is selection order, not a sequential-answer rule.
Selection does not grant navigation/response actions or prescribe a future session's presentation
order. [#578 defines optional randomized presentation](#learning-session-presentation).
Response order belongs to #650. A server-configured bound is required before using the internal
port. The decision sets no numerical production batch default.

## A01–A43: product decisions

Every row below has a sourced approved clause. The interaction column identifies qualifications that prevent treating a row as a complete implementation specification. Follow the R refinements in the next section as well.

| ID | Approved outcome, summarized | Source | Remaining interaction |
|---|---|---|---|
| <a id="a01"></a>A01 | Broad, strictly typed, versioned `ResolvedAttemptPolicy` v1, formal-ready; unimplemented capabilities explicitly disabled/not configured. No arbitrary extension bag or runtime rules engine. | [#612](https://github.com/Gegcuk/QuizMaker/issues/612) | Activation still gated. |
| <a id="a02"></a>A02 | Initially one advertised built-in preset: `FREE_PRACTICE/v1`. Other presets need their own conformance gates. | [#612](https://github.com/Gegcuk/QuizMaker/issues/612) | [Access-aware launch defaults](#access-aware-start) refine who receives that default; R01 legacy mappings remain scoped. |
| <a id="a03"></a>A03 | [Author overrides](managed-presets.md#resolution-and-preview) require a bounded typed allow-list, authority and provenance. Identity, security, immutable content, versions and integrity remain protected. | [#680](https://github.com/Gegcuk/QuizMaker/issues/680) | #665 validates supported fields. #666 previews the same constraints. |
| <a id="a04"></a>A04 | Participants may choose permitted practice ordering, hints and count. Grading, timing, access, release and retries stay fixed. | [#680](https://github.com/Gegcuk/QuizMaker/issues/680) | [Choice examples](managed-presets.md#overrides-and-preview) preserve question-level restrictions and both preset and author limits. |
| <a id="a05"></a>A05 | [Published versions](managed-presets.md#version-lifecycle) are immutable. Supersede, deprecate and retire explicitly. Retained evidence keeps its original semantics. Unknown persisted versions fail closed. | [#680](https://github.com/Gegcuk/QuizMaker/issues/680) | #708 requires proof that no protected use or hold remains. |
| <a id="a06"></a>A06 | Versioned assignment rosters/groups and separately scoped guest capabilities. Public practice links grant scoped participation, not roster membership or administration. | [#672](https://github.com/Gegcuk/QuizMaker/issues/672) | R02 administration details. |
| <a id="a07"></a>A07 | No new starts after assignment close; an existing attempt uses its persisted effective deadline and explicit timing adjustments. | [#674](https://github.com/Gegcuk/QuizMaker/issues/674) | No automatic unlimited continuation. |
| <a id="a08"></a>A08 | Revocation blocks new starts; active attempts continue by default. `cancelActiveAttempts=false` unless an authorized explicit audited cancellation is requested. | [#672](https://github.com/Gegcuk/QuizMaker/issues/672) | R02 cancellation scope/outcome. |
| <a id="a09"></a>A09 | Capacity may be absent; configured capacity defaults to atomic `HARD`. Explicit `SOFT` warns without rejecting. Personal practice is unlimited by default. | [#672](https://github.com/Gegcuk/QuizMaker/issues/672) | No new capacity value selected here. |
| <a id="a10"></a>A10 | Guest name and email requirements are independent immutable policy dimensions, including optional/required and verified-email variants. | [#672](https://github.com/Gegcuk/QuizMaker/issues/672) | Capability/security boundaries still apply. |
| <a id="a11"></a>A11 | Shared or individual deterministic forms are policy choices; persist exact items/order/options and equivalence evidence. | [#673](https://github.com/Gegcuk/QuizMaker/issues/673) | Reports cannot assume identical forms. |
| <a id="a12"></a>A12 | Server-owned keyed versioned deterministic selection; persist final stable IDs and order. The persisted form is authoritative, not a seed alone. | [#673](https://github.com/Gegcuk/QuizMaker/issues/673) | Client seeds/order are not authority. |
| <a id="a13"></a>A13 | Quotas use floor plus largest remainder, with deterministic ties and exact requested total. Minimum-one is a separate constraint. | [#673](https://github.com/Gegcuk/QuizMaker/issues/673) | Version the taxonomy/configuration. |
| <a id="a14"></a>A14 | Unsatisfied formal quotas fail. Practice fallback requires explicit saved authorization and disclosed unmet constraints. | [#673](https://github.com/Gegcuk/QuizMaker/issues/673) | Does not resolve Adaptive D26/R15. |
| <a id="a15"></a>A15 | New revisions use `difficulty-scale/v1`, 1–5 (Very Easy through Very Hard). Legacy enums keep original semantics; compatibility mapping 2/3/4 does not rewrite history. | [#673](https://github.com/Gegcuk/QuizMaker/issues/673) | R04 topic-tag details remain separate. |
| <a id="a16"></a>A16 | Comparative equivalence requires matching versioned strategy/configuration, quotas, source revision, scoring and explicit equivalence group; otherwise report separately. | [#673](https://github.com/Gegcuk/QuizMaker/issues/673) | R12 metric definitions. |
| <a id="a17"></a>A17 | Persist overall terminal deadlines separately from section/question timing events, each with exact UTC instant, scope and saved outcome. | [#674](https://github.com/Gegcuk/QuizMaker/issues/674), [section timeout scope](#section-timeout-scope) | The earliest event is not necessarily attempt termination. Outer expiry wins; default section-only and last-unclosed-section rules remain authoritative. |
| <a id="a18"></a>A18 | Formal v1 has no grace; server receipt time determines timeliness. | [#674](https://github.com/Gegcuk/QuizMaker/issues/674) | Client-clock/network claims do not extend time. |
| <a id="a19"></a>A19 | Expired unsubmitted drafts remain restricted, temporary, ungraded evidence; never promote arbitrary drafts into accepted answers. | [#674](https://github.com/Gegcuk/QuizMaker/issues/674) | Detailed-attempt retention applies. The additional [editable-response expiry policy](#editable-response-expiry) finalizes ordinary saved responses, excluding pending-confirmation proposals; existing policies retain their contract. |
| <a id="a20"></a>A20 | Enabled pause affects only covered attempt/section duration clocks, never assignment availability, external deadlines or release; persist intervals. | [#674](https://github.com/Gegcuk/QuizMaker/issues/674) | R01 default practice has no pause. |
| <a id="a21"></a>A21 | Worker, request-time checks and reconciliation invoke one idempotent expiry command. Explicit audited extensions preserve snapshots; reopening is limited to eligible non-finalized attempts. | [#674](https://github.com/Gegcuk/QuizMaker/issues/674) | Section/Branching terminal interactions remain in R16/R17. |
| <a id="a22"></a>A22 | Binary all-or-nothing v1 scoring; no partial, negative or confidence-weighted scoring. Later changes require a new scoring contract. | [#675](https://github.com/Gegcuk/QuizMaker/issues/675) | R05 defers manual/rubric grading. |
| <a id="a23"></a>A23 | Authorized corrections create immutable superseding grade/result versions with reason, actor and precondition; stale corrections conflict. | [#675](https://github.com/Gegcuk/QuizMaker/issues/675) | [Every actual change to an already visible total score requires notification](#visible-total-score-change-notification), with [mandatory in-app delivery and optional email, off by default](#score-correction-notification-channels). [Email includes the new score and result link](#score-correction-email-content), with [pending emails consolidated to the latest score](#pending-score-correction-email-consolidation). Other payload and delivery details remain in R05. |
| <a id="a24"></a>A24 | Manual release requires dedicated assignment/organization-scoped permission and audit/version evidence; grader or quiz-owner status alone is insufficient. | [#675](https://github.com/Gegcuk/QuizMaker/issues/675) | [Formal assignments require an explicit release rule](#explicit-formal-result-release); no implicit manual/scheduled default is selected. |
| <a id="a25"></a>A25 | Practice review remains available while account/result is retained unless revoked. Formal default is 30 days, configurable 1–365; every read rechecks authority and original form. | [#675](https://github.com/Gegcuk/QuizMaker/issues/675) | [Initial practice-history retention](#initial-practice-history-retention) removes age-based cleanup for that scope. [Completed review tolerates temporary image unavailability with an explicit marker](#completed-review-unavailable-image); formal release/review windows remain unchanged. |
| <a id="a26"></a>A26 | Correction revokes/supersedes the old certificate and idempotently replaces it only if the new released result remains eligible; public verification is minimal. | [#675](https://github.com/Gegcuk/QuizMaker/issues/675) | Correction does not delete history. [Revocation of an issued certificate independently requires participant notification](#issued-certificate-revocation-notification), with [mandatory in-app notice and a separate email opt-in, off by default](#certificate-revocation-notification-channels). Account deletion alone [does not revoke issued non-training certificates](#certificate-validity-after-account-deletion) or [disable their existing public verification links](#certificate-verification-after-account-deletion); implementation/erasure contracts stay in R03. |
| <a id="a27"></a>A27 | Detailed terminal attempts/forms retain their scoped retention policy; active attempts are retained during their ordinary lifecycle and documented holds/minimal facts have separate purposes. | [#664](https://github.com/Gegcuk/QuizMaker/issues/664) | [Initial personal-practice retention](#initial-practice-history-retention) removes age-based cleanup; [account deletion](#account-deletion-history-scope) deletes the user's personal training history and preserves non-training history from that deletion. The twelve-month baseline remains for other scopes; identity/governance details stay in R03. |
| <a id="a28"></a>A28 | Accepted-answer retention follows the detailed attempt's applicable policy; grades/results/provenance remain separate, without automatic cascade into results. | [#664](https://github.com/Gegcuk/QuizMaker/issues/664) | [Initial personal-practice retention](#initial-practice-history-retention) supersedes its twelve-month cleanup. [Account deletion](#account-deletion-history-scope) explicitly covers that user's personal training results as well as details; it must not cascade into non-training or shared evidence. Other scopes retain their approved baseline. |
| <a id="a29"></a>A29 | Bounded execution trace: 90 days after terminal state; no raw answers, capabilities or content; documented hold may extend. | [#664](https://github.com/Gegcuk/QuizMaker/issues/664) | R03 hold authority. |
| <a id="a30"></a>A30 | Guest display/binding: until capability/assignment expiry +30 days. Bounded security evidence: 90 days. No retained raw capability. | [#664](https://github.com/Gegcuk/QuizMaker/issues/664) | These are bounded defaults, not minimum indefinite retention. |
| <a id="a31"></a>A31 | Accommodation operational metadata: assignment lifetime +90 days. No medical documents or free-text medical rationale. | [#664](https://github.com/Gegcuk/QuizMaker/issues/664) | Documented holds remain separate. |
| <a id="a32"></a>A32 | Aggregate cells require at least five eligible distinct participants; suppress small/complementary revealing cells with `INSUFFICIENT_COHORT_SIZE`. | [#679](https://github.com/Gegcuk/QuizMaker/issues/679) | R12 metrics and pagination. |
| <a id="a33"></a>A33 | Pinned project-owned FSRS strategy, immutable parameters, ratings Again/Hard/Good/Easy; R13 selects FSRS-6. | [#681](https://github.com/Gegcuk/QuizMaker/issues/681) | [Q91](#fsrs-transcription-implementation-selection) pins the engine and complete parameter vector; integration/conformance evidence remains. Existing SM-2 is not silently migrated. |
| <a id="a34"></a>A34 | Active Learning uses its starting revision; new revisions create separate state unless an explicit audited lineage migration permits transfer. | [#681](https://github.com/Gegcuk/QuizMaker/issues/681) | Similar text/title is not identity. |
| <a id="a35"></a>A35 | Any future mastery metric uses versioned Learning evidence, distinct from assessment scores. Public mastery is deferred from the initial release. | [#681](https://github.com/Gegcuk/QuizMaker/issues/681), [23 October scope](#learning-initial-selection-and-mastery) | #847 owns definition and a future fixture oracle. FSRS settings are not a mastery formula; first reviews do not wait for it. |
| <a id="a36"></a>A36 | Learning state is quiz-local in v1; no sharing by apparent similarity. | [#681](https://github.com/Gegcuk/QuizMaker/issues/681) | Future sharing needs identity/lineage and a new strategy. |
| <a id="a37"></a>A37 | Project-owned WebSocket/SSE transport over durable outbox/projector, with authenticated HTTP snapshot/resume. Transport failure does not undo domain commits. | [#678](https://github.com/Gegcuk/QuizMaker/issues/678) | R11 event-window details. |
| <a id="a38"></a>A38 | Atomic Live capacity: default 100, initial maximum 500; reconnect reuses membership. | [#678](https://github.com/Gegcuk/QuizMaker/issues/678) | R11 gives configurable range 2–500. |
| <a id="a39"></a>A39 | Scoped expiring rate-limited join capability/code, optionally roster-bound; exchange into a narrower credential. | [#678](https://github.com/Gegcuk/QuizMaker/issues/678) | No capability-free public lobby in v1. |
| <a id="a40"></a>A40 | Live displays approved names/pseudonyms and phase-filtered identity; no email, internal ID or bearer material. | [#678](https://github.com/Gegcuk/QuizMaker/issues/678) | Host identity access remains purpose-scoped. |
| <a id="a41"></a>A41 | Team membership becomes visible after lock; opponent visibility requires policy; draft allocations are host-only. | [#678](https://github.com/Gegcuk/QuizMaker/issues/678) | [Q19 host allocation and random action are approved](#quiz-certificate-batch-approved); [Q32 balances random team counts](#quiz-certificate-followup-approved); algorithm/locking evidence remains preparation. |
| <a id="a42"></a>A42 | Reconnect restores the same durable membership and permitted cursor/snapshot; revocation/removal/expiry wins. | [#678](https://github.com/Gegcuk/QuizMaker/issues/678) | No extra capacity slot. |
| <a id="a43"></a>A43 | Live leaderboard default `CONTINUOUS`, with configured alternatives. Deterministic score/speed/earlier-completion ties; protected answers stay hidden. | [#678](https://github.com/Gegcuk/QuizMaker/issues/678) | [Q22 defines elapsed-time aggregation](#quiz-certificate-batch-approved); no speed bonus. |

## D01–D38: detailed contracts

| ID | Approved outcome, summarized | Source | Remaining interaction |
|---|---|---|---|
| <a id="d01"></a>D01 | First practice default: `ALL_AT_ONCE` and `FREE` navigation over the persisted form. | [#612](https://github.com/Gegcuk/QuizMaker/issues/612) | Navigation never unlocks accepted answers; R01 mode details. |
| <a id="d02"></a>D02 | Exact earned/possible scores plus normalized integer basis points (`10000=100%`); pass/fail never uses rounded display values. | [#612](https://github.com/Gegcuk/QuizMaker/issues/612) | Versioned scoring contracts. |
| <a id="d03"></a>D03 | Practice feedback follows immutable acceptance: correctness, score, answer, explanation. Authored hints may precede acceptance; protected feedback may not. | [#612](https://github.com/Gegcuk/QuizMaker/issues/612) | D12 forbids editing/retrying accepted answers. |
| <a id="d04"></a>D04 | Explicit authorized Publish creates/reuses an immutable revision and atomically advances its pointer; saves edit drafts; existing attempts remain pinned. | [#612](https://github.com/Gegcuk/QuizMaker/issues/612) | #597 identity and #700 publication are separate implementation slices. |
| <a id="d05"></a>D05 | Forms retain immutable revision/item/option identities and exact order. Copy content only where external immutability/retention cannot be guaranteed. | [#612](https://github.com/Gegcuk/QuizMaker/issues/612) | [Initial publication uses stored images](#initial-stored-image-publication); [ordinary removal preserves existing bindings](#referenced-image-author-removal); [completed review explicitly marks temporarily unavailable images](#completed-review-unavailable-image). Physical cleanup, other unavailable-media cases and delivery ownership [remain](open-questions.md#oq-media). |
| <a id="d06"></a>D06 | Initial built-in preset is immutable code-defined and versioned with explicit legacy mapping; managed presets have a later publication lifecycle. | [#612](https://github.com/Gegcuk/QuizMaker/issues/612) | D34 does not turn initial practice into mutable presets. |
| <a id="d07"></a>D07 | Core final submit has no answer payload; accept answers beforehand, then validate completeness and commit the terminal transition. | [#612](https://github.com/Gegcuk/QuizMaker/issues/612) | Separate atomic batch is D09. The [editable-until-finalization capability](#answer-finalization-and-review) needs explicit acceptance/terminal orchestration; generic drafts are not implicitly submitted. |
| <a id="d08"></a>D08 | Bounded command receipts remain until terminal state +30 days; natural domain uniqueness persists independently. | [#664](https://github.com/Gegcuk/QuizMaker/issues/664) | No full sensitive request body in receipts. |
| <a id="d09"></a>D09 | Atomic batch: at most 500 items, 5 MiB JSON, 32 KiB per text unless stricter. Reject duplicates; stable form-item error order; 400 malformed, 413 limits, 422 validation, 409 conflicts. | [#629](https://github.com/Gegcuk/QuizMaker/issues/629) | All-or-none; larger file/essay uploads require a separate contract. |
| <a id="d10"></a>D10 | Conditional one-time pre-public-production reset is limited to proven disposable attempts; preserve retained user data and target facts. | [#688](https://github.com/Gegcuk/QuizMaker/issues/688) | [22 October preservation decision](#legacy-compatibility-and-retained-fallback) excludes the required legacy path and existing retained quizzes/data from disposal. Any eligible cleanup still requires environment/backup and explicit scope confirmation. |
| <a id="d11"></a>D11 | Authored practice hints before submission when allowed; no default score penalty; bounded hint-use evidence. | [#687](https://github.com/Gegcuk/QuizMaker/issues/687) | Formal hints disabled unless separately approved/certified. |
| <a id="d12"></a>D12 | Default practice locks each accepted answer immediately; no same-attempt retry. Incorrect/unanswered practice later creates a separate attempt/session. | [#687](https://github.com/Gegcuk/QuizMaker/issues/687) | Additional approved configurations allow provisional responses to change until [section submission](#section-answer-finalization) or [final attempt submission](#answer-finalization-and-review); finalized accepted evidence is never rewritten. |
| <a id="d13"></a>D13 | Practice feedback is immediate after acceptance; no within-attempt retry sequence. Formal feedback follows a saved bounded disclosure policy. | [#687](https://github.com/Gegcuk/QuizMaker/issues/687) | An author explicitly testing a policy-bound attempt gets that policy's feedback; their separate default practice follows [access-aware start](#access-aware-start). |
| <a id="d14"></a>D14 | Web capability exchange into scoped Secure/HttpOnly/SameSite cookie; native secure storage and dedicated header; only server-side hash/fingerprint. | [#676](https://github.com/Gegcuk/QuizMaker/issues/676) | Reuse only within exact operation/resource/expiry scope. |
| <a id="d15"></a>D15 | Serialize capability use/revocation; reject mixed credentials unless subject and context agree; non-enumerating errors. | [#676](https://github.com/Gegcuk/QuizMaker/issues/676) | R06 exchange throttling details. |
| <a id="d16"></a>D16 | Dedicated scoped accommodation authority; persist code/version/provenance and operational reason, never medical evidence. | [#677](https://github.com/Gegcuk/QuizMaker/issues/677) | R07 timing-only allow-list. |
| <a id="d17"></a>D17 | Revocation affects future starts; active attempts retain their grant snapshot; changes require explicit audited emergency flow. | [#677](https://github.com/Gegcuk/QuizMaker/issues/677) | Redacted participant/operator views. |
| <a id="d18"></a>D18 | Offline v1: untimed personal practice with fixed form, subject/attempt-bound, not device-bound. | [#682](https://github.com/Gegcuk/QuizMaker/issues/682) | Formal/progressive/Live/manual/protected delayed-release modes excluded. |
| <a id="d19"></a>D19 | Authenticated versioned encryption; personal-practice package at most seven days, bounded by attempt/capability expiry. | [#682](https://github.com/Gegcuk/QuizMaker/issues/682) | Future formal 24-hour cap is not activation; key overlap duration remains source-scoped. |
| <a id="d20"></a>D20 | Replay ordered commands through ordinary handlers/receipts; conflicts, gaps, expiry or denial stop replay and require safe resync. | [#682](https://github.com/Gegcuk/QuizMaker/issues/682) | Server receipt/current state wins; no partial final submit. |
| <a id="d21"></a>D21 | A committed participant start consumes allowance; precommit technical failure does not. Cooldown starts at terminal state; practice default is none. | [#683](https://github.com/Gegcuk/QuizMaker/issues/683) | Later abandonment/cancellation does not refund a consumed start automatically. |
| <a id="d22"></a>D22 | Formal assignments share one personal allowance, cooldown and active-attempt guard per server-resolved participant and stable assignment across its publications. Every start retains its exact immutable publication. Ordinary practice keeps its existing publication scope. | [#683, 16 December clarification](https://github.com/Gegcuk/QuizMaker/issues/683) | The first committed start or individual adjustment fixes the shared limit and cooldown. Individual adjustments are audited and preserve history. |
| <a id="d23"></a>D23 | Ungraded responses/feedback have explicit retention policy; completion-only no-response mode requires advance notice. No hidden scoring. | [#684](https://github.com/Gegcuk/QuizMaker/issues/684) | R14 excludes participant self-rating. |
| <a id="d24"></a>D24 | Ungraded completion requires explicit final submit and required participation; reports contain approved completion facts only. | [#684](https://github.com/Gegcuk/QuizMaker/issues/684) | Excluded from grades, rankings and certificates. |
| <a id="d25"></a>D25 | [Adaptive v1](adaptive-execution.md) uses accepted correctness in the current attempt and versioned difficulty and topic metadata. Stop at 8,000 basis points or higher from answer 5 onward, with a maximum of 20 items. | [#685](https://github.com/Gegcuk/QuizMaker/issues/685) | No client, AI, cross-quiz or Learning authority. [Q18](#adaptive-bank-sufficiency-direction) prevents predictable shortage before execution. [Q27](#quiz-certificate-followup-approved) governs confirmed irrecoverable ungradable attempts. See the [executable examples](adaptive-execution.md#executable-examples) and [implementation evidence still required](adaptive-execution.md#delivery-and-verification). |
| <a id="d25-stages"></a>D25 · staged variant | [Adaptive configuration v2](adaptive-execution.md#author-configurations-693) supports teacher-defined topic and/or grade stages, cumulative correct-answer targets and positive points per stage. Optional stage answer limits and a separate score stop can end the path after any answer, up to 20. Passing depends only on reaching the optional overall mark. Omit it for points only. | [#693](https://github.com/Gegcuk/QuizMaker/issues/693) freezes these rules. D25 v1 retains its own mastery stop. Both require Q18 coverage. Attempt delivery and scoring require separate integration. |
| <a id="d26"></a>D26 | Participant review stays on delivered path/released fields. The Q18 direction prevents predictable shortage and permits explicitly configured lower/higher levels after requested-level depletion. | [Q18 approved contract](#adaptive-bank-sufficiency-direction) replaces the blanket ban on author-configured difficulty reserves and requires publication/start sufficiency. Neither former ordinary-shortage terminal outcome is selected; [proof implementation and exceptional recovery remain](open-questions.md#oq-r15). [#685](https://github.com/Gegcuk/QuizMaker/issues/685). |
| <a id="d27"></a>D27 | Deterministic Branching edges with validated priority/default/terminal outcomes; ambiguous overlaps and unknown operators fail closed. | [#686](https://github.com/Gegcuk/QuizMaker/issues/686) | R16 additionally rejects cycles and requires explicit final submit. |
| <a id="d28"></a>D28 | Participant review reveals only delivered path and released categories; full graph/trace is separately authorized. | [#686](https://github.com/Gegcuk/QuizMaker/issues/686) | No hidden alternate paths. |
| <a id="d29"></a>D29 | Server owns routing, target-bound history survives rollback, and the required legacy path remains available during migration and as a retained fallback. | [#688](https://github.com/Gegcuk/QuizMaker/issues/688) | [22 October preservation refinement](#legacy-compatibility-and-retained-fallback) replaces unconditional target-only routing/removal after reset. [Operator-controlled fallback](#operator-controlled-legacy-fallback) is decided; exact eligibility and coordination remain [preparation](open-questions.md#oq-cutover). |
| <a id="d30"></a>D30 | Retirement of a retained legacy boundary requires at least 14 consecutive days and two production releases plus integrity, reconciliation, restore and consumer evidence. | [#688](https://github.com/Gegcuk/QuizMaker/issues/688) | [Preserve existing clients/data and retained fallback](#legacy-compatibility-and-retained-fallback); elapsed time alone is not retirement authority. |
| <a id="d31"></a>D31 | Explicit SubmitSection/Continue; future content hidden before activation, safe structure only. | [Next-section start and bounded breaks](#section-start-and-break) refine activation: a permitted break allows waiting, while [prohibited breaks](#no-break-section-transition) require immediate clock start at previous-section closure. Question delivery remains explicit; R17's permanent section lock remains. |
| <a id="d32"></a>D32 | Earliest total/section deadline wins; enabled pause follows A20; accepted answers stay accepted, drafts stay unsubmitted. | [#689](https://github.com/Gegcuk/QuizMaker/issues/689) | [Response finalization](#editable-response-expiry), [timeout scope](#section-timeout-scope), [break expiry without question delivery](#section-start-and-break), [closed-section completeness](#closed-section-completeness) and [automatic completion at last-unclosed-section expiry](#last-unclosed-section-expiry) are decided; remaining integration details stay in R17. |
| <a id="d33"></a>D33 | Learning mutation token bucket: 60 accepted commands/minute, burst 20; identical idempotent retry counted once; 429 with Retry-After. | [#681](https://github.com/Gegcuk/QuizMaker/issues/681) | Read traffic has separate infrastructure limits. |
| <a id="d34"></a>D34 | The first managed release supports [PLATFORM, ORGANIZATION and PERSONAL_AUTHOR](managed-presets.md#ownership-and-visibility) with scoped authority and immutable versions. | [#680](https://github.com/Gegcuk/QuizMaker/issues/680) | Retirement reuses publication authority under [#708](https://github.com/Gegcuk/QuizMaker/issues/708). D06 remains code-defined. |
| <a id="d35"></a>D35 | Teacher reporting needs dedicated exact-scope permission/membership; released fields only, raw answers excluded by default, k=5 suppression. | [#679](https://github.com/Gegcuk/QuizMaker/issues/679) | R12 raw-answer view does not authorize export. |
| <a id="d36"></a>D36 | Invalidate authorization-aware caches after authoritative commit; projection p95≤60s, p99≤5min, stale after 60s, alert/reconcile after 5min. | [#679](https://github.com/Gegcuk/QuizMaker/issues/679) | Reports show asOf; these are approved targets, not measured delivery claims. |
| <a id="d37"></a>D37 | Resolve local time + IANA zone once into persisted UTC evidence; reject unresolved DST ambiguity; first valid manual/scheduled release commit wins. | [#675](https://github.com/Gegcuk/QuizMaker/issues/675) | Release changes create new evidence, not reinterpretation. |
| <a id="d38"></a>D38 | Formal fixture: bank 40; persisted random form 20 (8 single MCQ, 4 multi, 4 true/false, 2 fill-gap, 2 ordering); sequential, answer-before-next, no skip/backtrack; 30min, one attempt, binary 1 point/item, pass14/20; score/pass only after deadline. | [#668](https://github.com/Gegcuk/QuizMaker/issues/668) | Authenticated roster; no pause/grace/guests/sections/accommodations/manual/Offline/Adaptive/Branching/Live. Exact fixture remains in source. |

<a id="automatic-result-normalization"></a>
### D02 automatic-result normalization refinement — 7 November 2026

The repository owner approved #603's implementation scope and selected `HALF_UP` for
the persisted integer basis-point representation. Calculate `earned * 10000 / possible`
using exact arithmetic and round once to an integer: `2/3 → 6667`, `1/32 → 313`.
Pass/fail still compares exact earned/possible values with the captured threshold;
`13999/20000` rounds to `7000` basis points but fails a `7000` threshold. The saved
threshold remains authoritative, with the already approved default `7000`.
This refinement does not change family scoring, unanswered-item treatment or disclosure.

## R01–R17: refinements and readiness

An approved part below is preserved even when the surrounding issue is partially decided. The open-question link names the remaining scope, not a request to choose the whole feature again.

| ID | Approved refinement | Readiness/source |
|---|---|---|
| <a id="r01"></a>R01 | All eligible items, authored stable order, untimed/no-pause practice default; optional constrained option shuffle; explicit unanswered completion without invented incorrect answers; durable resume; three legacy mode mappings. | **Partial:** [access-aware launch](#access-aware-start), [owner/full-content-editor practice authority](#full-rights-practice-authority), [choice before an ambiguous ordinary start](#ambiguous-ordinary-policy-selection), [legacy TIMED with a disabled timer](#legacy-timed-with-disabled-timer), [ONE_BY_ONE default and skip/return](#one-by-one-navigation), and [view/edit/pending-confirmation capabilities](#answer-finalization-and-review) are decided. Context representation and remaining compatibility/error details stay in R01, alongside engineering permission mapping and [finalization interactions](open-questions.md#oq-answer-finalization). [#612](https://github.com/Gegcuk/QuizMaker/issues/612), [remaining](open-questions.md#oq-r01). |
| <a id="r02"></a>R02 | Separate scoped assignment delegation, explicit retained-access choice on transfer with new-owner effective-access view, and separately authorized attempt/assignment emergency cancellation with reason/confirmation/audit. | [Q04–Q06 approved](#quiz-certificate-batch-approved); permission mapping, atomicity and legacy compatibility remain preparation. [#672](https://github.com/Gegcuk/QuizMaker/issues/672), [remaining](open-questions.md#oq-r02). |
| <a id="r03"></a>R03 | [Retention and erasure matrix](retention-and-erasure.md) for bounded cleanup. Personal practice has no initial age cleanup and supports scoped erasure with or without account deletion. Start-time minimal assignment identity, scoped operator holds, no initial organization overrides, archive on organization closure, no initial physical image cleanup and Q12 notification retention are approved. | [Q03/Q07–Q12](#quiz-certificate-batch-approved), [isolated deployment/operator direction](#isolated-deployment-operator-boundary), [#664](https://github.com/Gegcuk/QuizMaker/issues/664). A29–A31/D08 and formal class periods retain their scoped contracts. [Q63–Q66](#exceptional-material-and-backup-lifecycle) select display grounds, erasure controls, backup deletion and lifting restrictions. [Q69–Q71](#historical-original-erasure-approved) approve exceptional historical-original erasure, explicit hold-conflict resolution and a 24-hour working-storage deletion target. Case verification, classification and implementation evidence [remain](open-questions.md#oq-r03). |
| <a id="r04"></a>R04 | Flat stable scoped multi-valued tags with separate difficulty and case-insensitive name comparison; initially one author-provided name and separate group-catalog management authority. | [Q13–Q15 approved](#quiz-certificate-batch-approved): retirement removes new selection while preserving existing bindings; normalization/collision mapping is preparation. [#673](https://github.com/Gegcuk/QuizMaker/issues/673), [remaining](open-questions.md#oq-r04). |
| <a id="r05"></a>R05 | Binary v1; manual/rubric grading deferred. Formal default disclosure only TOTAL_SCORE/PASS_FAIL. [Formal release rule is explicit](#explicit-formal-result-release); [every actual change to an already visible total score requires notification](#visible-total-score-change-notification), with [mandatory in-app delivery and optional email, off by default](#score-correction-notification-channels). [Email includes the new score and result link](#score-correction-email-content); [pending emails are consolidated while in-app notices remain per change](#pending-score-correction-email-consolidation). [Temporary email failures are retried daily for seven days, stopping on success](#daily-score-correction-email-retries); [a new correction extends the deadline without postponing the next retry](#score-correction-retry-deadline-extension). [Disabling email cancels pending messages without restoration on re-enabling](#score-correction-email-opt-out-cancellation). [One authorized manual attempt is allowed after automatic exhaustion](#single-manual-score-correction-email-attempt), initially for [platform operators with a dedicated scoped permission](#platform-operator-manual-email-authority). [Ordinary read state is sufficient; no separate participant acknowledgement](#score-correction-notification-read-state). [Issued certificate revocation is a separate notification event even with an unchanged score](#issued-certificate-revocation-notification), with [mandatory in-app notice and independent email opt-in, off by default](#certificate-revocation-notification-channels). [Score corrections and certificate revocations keep separate notifications](#separate-score-and-certificate-revocation-notices). [Revocation email reuses bounded retries, opt-out cancellation and one scoped manual attempt, without score-driven deadline extension](#certificate-revocation-email-delivery). [Revocation notices include the certificate identifier, revocation fact, participant-facing reason and result link](#certificate-revocation-notification-content), with [predefined reason wording only in the initial phase](#predefined-certificate-revocation-reasons) and an [explicit unavailable-reason fallback without delaying notice](#unavailable-certificate-revocation-reason). [Later verified reason availability creates a separate clarification notice and eligible email, preserving the original message](#certificate-revocation-reason-clarification); [an original email not accepted by the provider is cancelled in favor of the complete clarification](#pending-revocation-email-replaced-by-clarification). [Unknown provider acceptance blocks resending until clarified](#unknown-notification-email-outcome). Notification intent follows durable commit; delivery failure cannot undo correction/revocation. | **Release, visible-score significance, score-notification channels/content/delivery choices, ordinary read state, certificate-revocation significance, its channels/preferences, separate score/revocation notifications, revocation-email retry/cancellation/manual-attempt rules, required revocation content, predefined reasons, prompt unavailable-reason fallback, separate later clarification and cancellation of an unaccepted pending original and no resending while acceptance remains unknown decided; the remaining N1–N8 choices are [approved](#notification-first-stage-batch), with delivery implementation evidence and shared retention tracked separately:** [#675](https://github.com/Gegcuk/QuizMaker/issues/675), [remaining](open-questions.md#oq-r05). |
| <a id="r06"></a>R06 | Independent capability-exchange limits: 30/min trusted IP and 5/min capability digest; 429 on either; outage denies new exchanges only. | **Partial:** proxy, windows/bursts, retry/status, exemptions, monitoring. [#676](https://github.com/Gegcuk/QuizMaker/issues/676), [remaining](open-questions.md#oq-r06). |
| <a id="r07"></a>R07 | Pre-start timing-only EXTRA_TIME_25/50/100; choose the maximum valid increase without addition, round up to seconds, honor earlier absolute close with an explicit shorter-time warning and permit start. Active snapshots survive revocation. | [Q16/Q17 approved](#quiz-certificate-batch-approved); representation/bounds and integration evidence remain preparation. [#677](https://github.com/Gegcuk/QuizMaker/issues/677), [remaining](open-questions.md#oq-r07). |
| <a id="r08"></a>R08 | Mandatory audit evidence is persisted atomically with consequential actions; asynchronous export outage cannot undo a commit. Q34 selects sensitive-view/export/investigation evidence and own-result/aggregate/public-verification exemptions. Q35 quarantines a failed export event while continuing later events with a visible gap. Q55 restricts manual export retry to a platform operator with a dedicated scoped permission. | [Q34/Q35 approved](#preparation-batch-approved), [Q55 authority approved](#manual-audit-export-authority). [Q58/Q59](#audit-export-first-stage-configuration) select retry timing, alerting and retained manual recovery. Endpoint/command mapping and operational validation remain [preparation](open-questions.md#oq-r08); [#698](https://github.com/Gegcuk/QuizMaker/issues/698). |
| <a id="r09"></a>R09 | Integrity incidents immediately pause starts; rate/burst stops, typed paused response and operator-controlled guarded resume thresholds are recorded in #703. Target attempts never become legacy. | **Retention and operator control decided, implementation preparation remains:** [preserve legacy compatibility](#legacy-compatibility-and-retained-fallback), [controlled fallback](#operator-controlled-legacy-fallback), [#703](https://github.com/Gegcuk/QuizMaker/issues/703), [#688](https://github.com/Gegcuk/QuizMaker/issues/688), [remaining](open-questions.md#oq-cutover). |
| <a id="r10"></a>R10 | Version-aware idempotent repair uses persisted facts; uncertain outcomes are reconciled and ambiguity quarantined. Q30 restricts manual review to scoped platform operators. Q41 permits deterministic projection recovery, due expiry and release under saved conditions. | [Q41 approved](#preparation-batch-approved); [Q60–Q62](#recovery-first-stage-configuration) select three retries, honest participant status without a fixed SLA, and explicit operator resumption. Exact commands, detection thresholds and validation remain [preparation](open-questions.md#oq-r10). [#706](https://github.com/Gegcuk/QuizMaker/issues/706), [#707](https://github.com/Gegcuk/QuizMaker/issues/707). |
| <a id="r11"></a>R11 | Live individual default, capacity2–500/default100 and round5–300s/default30. Host controls teams with random allocation before lock; default2 bounded nonempty teams. Individual late joins start next round; disconnect still waits, explicit removal does not. Equal-score time is correct-answer elapsed plus full effective duration of other rounds. | [Q19–Q22 approved](#quiz-certificate-batch-approved); A41/A43 visibility/ranking order and no-speed-bonus remain. Event/cursor retention and conformance preparation [remain](open-questions.md#oq-r11). [#678](https://github.com/Gegcuk/QuizMaker/issues/678). |
| <a id="r12"></a>R12 | [Assignment reporting contract and examples](results-reporting.md) for released scoped aggregates with k=5 and bounded pagination. Select the best eligible result by default, with explicit consent for risk retakes. Q24/Q25 authorize scoped individual summaries and separately authorized aggregate CSV. Q33/Q45–Q48 distinguish denominators, technical cancellations, historical membership and partial release. Q56 restores the still-eligible predecessor after confirmed technical invalidation of the released risk retake. | [#679](https://github.com/Gegcuk/QuizMaker/issues/679) applies [the reporting refinements](#preparation-batch-approved) and [Q56](#late-technical-risk-invalidation). [Q68](#aggregate-csv-first-stage-limits) limits foreground CSV to 10,000 rows and 10 MiB together. Query bounds, eligibility mapping and capacity evidence remain [preparation](open-questions.md#oq-r12). Certificate [finality](#certificate-after-examination-finality) is separate. |
| <a id="r13"></a>R13 | FSRS-6 with an immutable reproducible configuration. Q49–Q54 select the first configuration to validate: 90% retention, 1/10-minute learning and 10-minute relearning, profile-local calendar days, no fuzz, shared parameters, no initial legacy import. | [Approved settings](#preparation-batch-approved) are not readiness evidence. [Q67](#learning-maximum-interval) selects a 3650-day maximum. [Q91](#fsrs-transcription-implementation-selection) pins the artifact/21 weights. Verify exact time/rounding/overdue mapping and conformance/workload evidence; [#577](https://github.com/Gegcuk/QuizMaker/issues/577), [remaining](open-questions.md#oq-r13). |
| <a id="r14"></a>R14 | No participant confidence/self-rating in Ungraded v1; no implied scoring/mastery/ranking. | **Decided.** [#684](https://github.com/Gegcuk/QuizMaker/issues/684). A future rating feature needs its own decision. |
| <a id="r15"></a>R15 | Prevent predictable Adaptive shortage; author may authorize lower/higher-level reserves only after actual requested-level depletion. No implied change to other eligibility, repeated/unrelated substitution, partial extension or mutable revision switching. | [22 October Q18 contract](#adaptive-bank-sufficiency-direction) approves incomplete drafts, publication/start sufficiency and explicit reserve levels/order. Q27 defines confirmed irrecoverable technical cancellation; proof implementation and recoverable/unknown failure handling remain [separately scoped](open-questions.md#oq-r15). [#685](https://github.com/Gegcuk/QuizMaker/issues/685). |
| <a id="r16"></a>R16 | Branching graphs are acyclic; terminal node creates terminal-ready state, not a result; explicit idempotent SubmitAttempt and durable resume. | **Behavior decided; preparation:** map delivered-path/completion scope for the [require-all setting](#voluntary-completion-requirement), required data, existing deadline behavior and confirmation without requiring hidden alternative paths or introducing implicit terminal submission. [#686](https://github.com/Gegcuk/QuizMaker/issues/686), [remaining](open-questions.md#oq-r16). |
| <a id="r17"></a>R17 | Explicit section submission atomically locks answers and permits progression; later permitted views are read-only/release-filtered; global FREE never reopens the section. | **Lock, [editing](#section-answer-finalization), [require-all and closed-section handling](#voluntary-completion-requirement), [timeout scope](#section-timeout-scope), [automatic completion at last-unclosed-section expiry](#last-unclosed-section-expiry) and [start/break expiry with separate delivery](#section-start-and-break) decided; remaining interactions:** [#689](https://github.com/Gegcuk/QuizMaker/issues/689), [remaining](open-questions.md#oq-r17). |

<a id="all-nine-question-families"></a>
## All nine current question families before full cutover — DECIDED

**Decision date/source:** 21 October 2026, repository owner selected option A in the architecture decision discussion: preserve all nine current families before fully switching training to target execution.

Full cutover must support MCQ_SINGLE, MCQ_MULTI, TRUE_FALSE, FILL_GAP, ORDERING, OPEN, MATCHING, HOTSPOT and COMPLIANCE with their existing accepted payload and grading behavior. A currently supported quiz must not become unavailable merely because one of its question families lacks a target adapter.

[#701](https://github.com/Gegcuk/QuizMaker/issues/701) remains the scoped five-family baseline slice. OPEN, MATCHING, HOTSPOT and COMPLIANCE have separate compatible implementation/fixture owners [#826](https://github.com/Gegcuk/QuizMaker/issues/826), [#827](https://github.com/Gegcuk/QuizMaker/issues/827), [#828](https://github.com/Gegcuk/QuizMaker/issues/828) and [#829](https://github.com/Gegcuk/QuizMaker/issues/829) before full cutover. The five-family formal D38 fixture remains unchanged. This decision does not approve temporary loss of four families. [Retaining the legacy path](#legacy-compatibility-and-retained-fallback) and [operator-controlled fallback](#operator-controlled-legacy-fallback) are decided separately; exact compatibility and routing coordination still need evidence.

**Example:** a quiz with eight multiple-choice questions and two MATCHING questions must still support the complete training flow after full cutover, with no omitted items or changed scoring. Current contracts and golden compatibility fixtures provide the evidence. Snapshot storage alone does not satisfy this requirement.

**Consumers:** family-adapter follow-ups, [#608](https://github.com/Gegcuk/QuizMaker/issues/608) compatibility matrix and [#609](https://github.com/Gegcuk/QuizMaker/issues/609) activation evidence. This local record captures the owner decision; existing GitHub issue text must be reconciled before implementation/activation is declared ready.

<a id="fill-gap-v1-locale"></a>
## FILL_GAP v1 locale independence — DECIDED

**Decision date/source:** 5 November 2026, repository owner explicitly selected `Locale.ROOT` during implementation of [#701](https://github.com/Gegcuk/QuizMaker/issues/701).

The new immutable FILL_GAP response/scoring v1 contract trims answers and lowercases with `Locale.ROOT`. Choice-pool validation uses the same normalization. It does not inherit the server's default locale and does not add a database locale setting. For example, answer `I` against key `i` receives one point on both English and Turkish hosts. The existing legacy handler remains unchanged; its Turkish-locale behavior is not transferred to the new contract. This is an explicit exception to exact legacy grading equivalence, covered by a dedicated compatibility test. Other payload, validation and binary-scoring semantics remain unchanged.

<a id="open-v1-locale"></a>
## OPEN v1 locale independence (#826) — DECIDED

**Decision date/source:** 17 November 2026, repository owner explicitly selected option A
in the #826 implementation discussion.

The additive immutable OPEN response/scoring v1 contract compares the complete answer after
`trim()` and lowercasing with `Locale.ROOT`. It awards exactly zero or one point, with no
partial credit, internal-whitespace folding, fuzzy matching or locale setting in the database.
The original submitted text remains the immutable response and exact retry identity; equal
grades do not make differently cased or spaced submissions identical commands.

This is an explicit exception to exact legacy grading equivalence: key `I` and response `i`
earn one point on English and Turkish hosts. The legacy OPEN handler keeps its existing
default-locale behavior. Missing/null/non-string public responses remain invalid; valid empty,
blank, partial or incorrect text earns zero. Lower-level defensive grading of malformed input
is not permission to accept it through either public command boundary.

This decision neither activates v2 nor changes #609, other question-family policies, release
permissions, immutable revisions, transaction composition or the five-family #701 baseline.

<a id="access-aware-start"></a>
## Access-aware default launch — DECIDED, details scoped separately

**Decision date/source:** 21 October 2026, explicit repository-owner instruction in the architecture discussion.

- A person with [full rights over the particular quiz](#full-rights-practice-authority) starts a new attempt in training format by default: no timer and immediate feedback after each accepted answer. D03/D12 still define the feedback boundary: acceptance locks the answer before correctness, the correct answer and explanation are released. This does not introduce answer-key disclosure before acceptance.
- A person whose rights permit only taking the quiz follows the policy or policies provided by its creator. Timing, disclosure and other execution constraints come from the applicable authorized creator policy. The participant cannot turn that start into unrestricted practice by supplying a different mode or missing duration.
- For an ordinary launch, the participant chooses among the policies authorized for that participant and quiz. If several are available and the choice is ambiguous, [request selection before creating an attempt](#ambiguous-ordinary-policy-selection). The full-rights training default remains available in this ordinary context. For a launch within an assignment, the attempt strictly follows that assignment's policy; an alternative ordinary-launch policy cannot replace it, including when the participant has full rights over the quiz. A separate practice attempt does not count as completing the assignment.
- Resolve the authenticated subject, resource-specific authority and authorized launch context server-side, then persist the selected policy/version and effective settings with the new attempt. A client-supplied role, owner or mode does not establish authority.
- An already-started attempt retains its timing and disclosure policy. Its timer cannot be switched off by editing the quiz or obtaining different rights. Pause is available only under its saved approved rules; an authorized untimed run is a separate new attempt. Existing explicit timing-adjustment and cancellation rules remain scoped to their approved operations.
- If a full-rights user explicitly enters a policy-bound self-test, that attempt obeys the selected policy; the default practice path does not rewrite its timer or disclosure later.

**Example:** a creator permits both untimed practice and a 15-minute assessment for ordinary launches. A learner chooses either authorized policy there. An assignment bound to the 15-minute assessment always starts with that policy and its feedback restrictions; choosing practice elsewhere does not complete the assignment. The creator's ordinary default training run is still untimed with immediate post-answer feedback, but their own participation in the assignment follows its assessment policy. Later policy edits cannot remove an active attempt's captured timer.

<a id="full-rights-practice-authority"></a>
**Full-rights refinement — DECIDED, 22 October 2026:** the repository owner selected option A: free practice is available to the quiz owner and to users with full rights to edit the questions and correct answers of that particular quiz.

- Resolve ownership or full content-editing authority for the authenticated subject and the specific quiz on the server. Full content-editing authority covers the quiz's questions and correct answers, rather than only a subset of its items or metadata. A qualifying editor does not need an additional separate free-practice grant.
- Taking/viewing the quiz, editing its title/tags, editing an isolated question, or holding rights over a different quiz does not establish this authority. A teacher, moderator or administrator role name alone is insufficient: delegated and administrative access qualifies when its effective permissions actually confer full content editing for this quiz.
- A take-only participant can still use a practice policy explicitly authorized by the creator. The owner/full-editor criterion establishes entitlement to the ordinary free-practice default; it does not remove authorized practice policies from other participants.
- Apply existing resource, organization/tenant and membership boundaries as relevant; missing or ambiguous identity/authority cannot establish free-practice eligibility. This decision grants no new role permissions and does not select a new delegation, ownership-transfer or security-bypass mechanism. Mapping the approved criterion to existing permission and resource checks is engineering preparation.
- This authority supplies the ordinary untimed training default with feedback after immutable answer acceptance. Assignment participation remains strictly bound to its assignment policy, including for owners and full editors. Gaining editing rights cannot switch off the timer or change disclosure within an already captured attempt.

**Example:** Anna owns a quiz and Boris is authorized to edit all its questions and correct answers. Both can start ordinary free practice without a separate practice grant. Vera may only rename the quiz, and Gleb may only take it; neither receives unrestricted practice from those rights. Boris launching an assignment still follows its timed assessment policy.

<a id="ambiguous-ordinary-policy-selection"></a>
**Ambiguous ordinary-launch refinement — DECIDED, 22 October 2026:** the repository owner selected option A: if several policies are authorized for an ordinary launch and the choice is ambiguous, request an explicit choice before creating the attempt.

- Resolve the authenticated participant, quiz, launch context and authorized policies before start. When no explicit choice, established default or compatible legacy mapping determines a single applicable policy, ask the participant to choose among their authorized alternatives. Do not select the first, least restrictive or an implicitly invented creator-default policy to conceal ambiguity.
- While that choice is pending, create no attempt, placeholder attempt, form or attempt-bound policy snapshot; start no timer and consume no allowed attempt. Do not emit `AttemptStarted` evidence. The selection response contains only authorized, participant-safe policy information needed to understand the alternatives, without question content or answer keys.
- After selection, revalidate the chosen policy and resource authority through the normal start boundary and persist the resolved immutable policy with the newly created attempt. Merely displaying an option does not grant authority to launch it later; current start eligibility still applies. Exact request/response, version-conflict and error representation remains engineering preparation.
- Preserve the already approved owner/full-editor practice default and strict assignment policy binding. Those established contexts do not become ambiguous merely because other ordinary policies exist. Unambiguous authorized legacy mappings remain compatible; an ambiguous legacy request must obtain a choice before start, with the required client support included in activation readiness.
- This refinement decides multiple-policy ambiguity. It grants no unrestricted-practice fallback when no policy is authorized and does not define a new single-policy confirmation requirement or HTTP status. [Legacy `TIMED` with a disabled quiz timer](#legacy-timed-with-disabled-timer) is decided separately below.

**Example:** a take-only participant may choose untimed practice or a twenty-minute assessment. A generic ordinary start cannot distinguish them, so the system requests a choice and creates no attempt. Selecting the assessment starts its twenty-minute timer only through a successful subsequent start; time spent choosing consumes no attempt duration or attempt allowance. A changed or revoked authorization must be revalidated before that start.

<a id="legacy-timed-with-disabled-timer"></a>
**Legacy TIMED refinement — DECIDED, 22 October 2026:** the repository owner selected option A: preserve an untimed start for a legacy `TIMED` request when the quiz timer is disabled and an authorized untimed policy is unambiguously resolved.

- Apply this rule at the legacy request compatibility boundary for a new attempt. The quiz timer must be explicitly disabled and the server must resolve one applicable authorized policy without a timer. The old enum value alone neither creates a time limit nor grants practice rights. A stored duration for a disabled quiz timer does not turn that timer on.
- Preserve the other approved legacy delivery, navigation, grading, disclosure and response contracts; this timing mapping does not authorize additional practice capabilities or rename legacy response enums. Capture the effective untimed policy/version with the new attempt and retain compatibility fixtures for the legacy representation.
- Revalidate subject, quiz and launch-context authority before creating the attempt. If several authorized ordinary policies remain ambiguous, require a choice without creating an attempt. If no applicable policy is authorized, the request cannot manufacture unrestricted practice.
- Assignment binding and required timing in the resolved policy take precedence over the disabled legacy quiz flag. An enabled/required timer with missing or invalid duration does not qualify for this compatibility rule; do not drop its timer or invent a duration. Validate the effective configuration before creation under the existing policy-validation boundary. Exact invalid-configuration response details remain preparation.
- This is a mapping for new legacy starts, not permission to disable an active attempt's saved timer or rewrite historical mode/policy evidence. A new policy-based request follows its explicit resolved configuration; unsupported combinations still require implementation and conformance before activation.

**Example:** an old client sends `TIMED` for a quiz whose timer is off, even though an inactive fifteen-minute duration remains stored. The authorized launch resolves unambiguously to an untimed compatible policy, so the attempt starts without a timer, as before. If the launch instead belongs to an assignment requiring twenty minutes, the old quiz flag cannot remove that assignment limit.

**Remaining details:** launch-context/policy references, remaining compatibility mappings and selection/unavailable/invalid-configuration error contracts remain in [R01](open-questions.md#oq-r01). Choice before an ambiguous start, assignment binding, full-rights eligibility and this disabled-timer compatibility case are decided. Exact mapping to existing permission checks remains preparation, not an unresolved product choice or permission to add role grants. This decision does not activate unsupported capabilities or approve a fallback that weakens the creator's policy.

**Consumers:** #612 and #680 launch-policy wording, #515–#518 resolution/snapshots, #535–#537 subject/access checks, #600 start, #608 compatibility and #609 activation. Reconcile their older generic practice-default wording with this access distinction before declaring the relevant work ready. Cover owner and delegated full-editor eligibility without an extra practice grant; deny elevation from take-only, metadata-only, partial-question or other-quiz rights and role names alone. Include missing identity, applicable wrong-organization/resource boundaries, assignment-policy binding and unchanged active-attempt timing/disclosure. For ambiguous starts verify authorized alternatives, absence of attempt/form/snapshot/start-event/allowance effects, successful selected-policy start, changed authority before start, repeated requests and unambiguous legacy compatibility.

For the legacy `TIMED` refinement, cover disabled quiz timing with an unambiguous authorized untimed policy, a stored inactive duration, ambiguity without attempt creation, absent authority, a required timed assignment, invalid enabled timing, unchanged legacy response fields and active-attempt immutability. Do not substitute a broad "TIMED always becomes practice" test for these conditions.

<a id="authenticated-self-attempt-access"></a>
## Authenticated self-attempt access — DECIDED

**Decision date/source:** 6 November 2026, repository owner approved options 1A and 2A for [#537](https://github.com/Gegcuk/QuizMaker/issues/537).

- The initial dark authenticated practice path requires `ATTEMPT_READ` for `VIEW` and `RESULT`, and `ATTEMPT_CREATE` for `ANSWER`. Each operation is checked explicitly. `ATTEMPT_READ` alone cannot authorize an answer; `ATTEMPT_CREATE` alone does not authorize a view/result. A result access check is not permission to disclose result categories.
- The current actor must be the immutable participant bound to the target attempt and must still own the quiz or have full question-and-answer editing authority over it. Reuse the implemented #600 mapping: owner, or `QUESTION_UPDATE` together with `QUESTION_ADMIN` or `QUIZ_MODERATE`. The operation permission is required for owners and editors alike. `ATTEMPT_READ_ALL`, a role name, public visibility, metadata editing or historical rights do not bypass either condition.
- Loss of full editing authority closes access to this initial practice path even when the quiz remains public. For example, Boris starts as a full editor; after `QUESTION_UPDATE` is revoked, he cannot view, answer or request the result of that attempt through #537. Restoring the relevant rights can restore access; it does not rewrite the captured policy, form or result.
- Active-account, non-deleted-resource and current-permission checks are repeated per operation. Unknown/missing target evidence fails closed without inferring identity from legacy rows. Current author edits or a later publication do not replace the attempt's saved revision.
- This scope does not add role grants, an endpoint, new start restrictions, guest/assignment access, release decisions or target activation. Creator-authorized take-only paths remain their separately owned integration. Existing legacy routes retain their behavior.

<a id="flat-navigation-access"></a>
## Flat navigation implementation boundary — DECIDED

**Decision date/source:** 8 November 2026, repository owner confirmed #525 with options A/A.

- Flat navigation requires `ATTEMPT_READ`, the immutable participant binding and the same current quiz ownership/full-content-editor authority as #537 VIEW. It does not grant `ATTEMPT_CREATE`, answer acceptance or editing. A read-only participant can navigate but cannot answer; every replay rechecks current read authority.
- #525 includes the minimal typed, server-authorized internal-start configuration and initial sequential position needed to exercise the real command. Existing callers still create `FREE`; no public launch selection or legacy mode mapping changes here.
- Position has its own optimistic version. A navigation command checks both the captured attempt-state version and, for `SEQUENTIAL`, the position version. Moving does not update answer collection, accept a response or change grading. `ALL_AT_ONCE/FREE` needs no authoritative cursor.
- Sequential movement visits the next item after acceptance by default. Explicit skip/return permits next without acceptance and return to earlier unanswered items; accepted-item revisit is independently controlled. Revisit never unlocks accepted evidence. The existing one-at-a-time, section and editable-finalization integration owners retain their gates.

<a id="current-item-delivery-boundary"></a>
## Current-item delivery implementation boundary — DECIDED

**Decision date/source:** 8 November 2026, repository owner confirmed the #614 proposal and its compatible API extension.

- Extend the real #525 position; no second delivery cursor. Explicit internal author-authorized start captures `ONE_AT_A_TIME` with sequential navigation. Existing starts retain `ALL_AT_ONCE` and their exact historical fingerprint/representation.
- The server selects the next permitted item through `POST /api/v2/attempts/{attemptId}/navigation/next`, using current state/position versions and the existing command identity. No future item ID is required from the client. Existing default answer-before-next, explicit skip/return and independent accepted-revisit decisions stay in force.
- Active form and participant views expose only the current permitted question; direct hidden-item answer/draft commands cannot bypass it. First assignment and subsequent transitions persist delivery evidence atomically with their owning start/navigation command; resume is read-only.
- The compatible API addition remains behind the existing disabled navigation route gate. Legacy routes, ordinary launch, scoring/disclosure, section/timing/finalization and public activation retain their existing owners and gates.

**Example:** after A → B commits, resume returns B. A lost response retried with the same command identity returns the original B acknowledgement, without advancing to C. An uncommitted transition leaves A current; retry can then make B current exactly once.

**Implementation contract:** [current-item delivery](policy-driven-quiz-execution.md#current-item-delivery-boundary-614). #668 still owns actual timed formal composition; this decision does not activate that capability.

<a id="one-by-one-navigation"></a>
## ONE_BY_ONE sequential default and configurable skip/return — DECIDED

**Decision date/source:** 21 October 2026, explicit repository-owner instruction: preserve current behavior by default for backward compatibility and also support a configuration that permits skipping and returning to unanswered questions.

- The existing `ONE_BY_ONE` compatibility mapping keeps sequential answer acceptance by default: the current question must be answered before advancing to answer the next question. Existing requests do not implicitly enable skipping.
- Support a separate, explicitly authorized configuration for one-at-a-time delivery that allows skipping a question, answering later delivered questions and returning to the skipped unanswered question. This is an approved capability to implement, not merely an unspecified future possibility; activation still requires its conformance coverage.
- Resolve and capture the navigation configuration with the attempt's policy before start. Ordinary launches may select only authorized policies; an assignment keeps its own policy. A participant cannot enable skipping mid-attempt by changing client settings.
- Delivery and navigation remain separate policy dimensions. Persisted form membership/order, delivered-item state and accepted answers remain authoritative. Flexible navigation and durable resume cannot derive the current item solely from the count of accepted answers.
- A skipped item remains unanswered: skipping creates no accepted incorrect answer and grants no pre-acceptance correctness, answer key or explanation. Existing explicit unanswered-completion and disclosure rules still apply. Returning permits answering an unanswered item, never changing an accepted answer.
- The default `ALL_AT_ONCE` / `FREE` practice preset and the strict no-skip/no-backtrack D38 formal fixture retain their approved behavior. Both read-only revisit and no-revisit configurations are now approved in the [answer finalization and review decision](#answer-finalization-and-review); their capability support does not change existing defaults.

**Example:** with the legacy default, question 3 must be answered before question 4. With the authorized skip/return configuration, a participant may leave question 3 unanswered, answer question 4 and later return to answer question 3. Reloading restores those accepted/unanswered states and the durable navigation state; it neither erases the skip nor reopens answer 4.

**Consumers:** #612 contract wording, #515–#518 policy schema/resolution/snapshots, #523/#527 navigation and answer acceptance, #600/#601 start/answer commands, #608 compatibility fixtures and #609 activation. Verify legacy out-of-order rejection, configured skip/return with reload, accepted-answer immutability and pre-acceptance disclosure boundaries.

<a id="answer-finalization-and-review"></a>
## Navigation, answer finalization and pending confirmation — CAPABILITIES DECIDED

**Decision date/source:** 21 October 2026, explicit repository-owner instruction to support free navigation, finalized answers with or without read-only revisit, answers editable until final attempt submission, and deferred confirmation with a retained proposed answer. Existing behavior remains the default; these are authorized policy configurations, not participant-controlled changes to an active attempt.

The owner's numbered scenarios are combinations of independent dimensions, not five mutually exclusive modes. Scenario 4 duplicates scenario 2b. Free navigation alone neither grants editing nor reveals protected feedback.

| Dimension | Approved capability | Boundary |
|---|---|---|
| Navigation | Free switching within the authorized form, or the existing sequential behavior; configured skip/return is supported. | Form membership, delivered-content restrictions, assignment policy and section constraints still apply. |
| Finalized-item revisit | Permit read-only revisit, or prohibit revisiting a finalized item during the active attempt. | A read-only view never unlocks the answer or releases feedback earlier. A no-revisit policy prevents future server retrieval; it cannot erase content already delivered to a browser. Post-completion review remains a separate policy. |
| Answer finalization | Lock on individual answer confirmation, on section submission, or on final attempt submission. | The latter two retain provisional responses until the applicable boundary. [Section submission](#section-answer-finalization) permanently closes that section; final-attempt editing cannot reopen it. |
| Deferred confirmation | Save an optional proposed answer, mark it as requiring explicit confirmation and present it again in the final confirmation flow with the saved proposal. | The mark is not a final answer or an ordinary bookmark. While confirmation is pending, the item remains unanswered for final scoring/completion. |

**Confirmed semantics:**

- In the editable-until-final-submission configuration, an ordinary response remains revisable before that boundary and is finalized through the approved completion flow. Saving a response is distinct from final immutable acceptance. This capability does not retroactively reopen previously finalized answers or alter the legacy immediate-lock practice contract.
- A response marked as requiring confirmation must not be automatically accepted by a generic save, navigation action or final-submit operation. If the attempt completes while the mark remains, that item counts as unanswered even when a proposed answer is stored. No accepted incorrect answer is fabricated. The [saved completion requirement](#voluntary-completion-requirement), disabled by default, determines whether voluntary incomplete submission is allowed; expiry follows its separate approved outcome.
- The final confirmation flow must bring pending items back with their retained proposals; simply reaching that flow does not confirm them. Reload/reconnect preserves both the proposal and its pending-confirmation state, subject to the saved policy and lifecycle.
- A finalized answer cannot be converted back into an unanswered pending item by applying a mark. The capability concerns provisional/unanswered work and does not revoke already accepted evidence.
- Existing disclosure rules remain: correctness, the correct answer and protected explanation follow immutable acceptance. A response that remains editable must not gain those fields. The default practice path still locks and then releases immediate feedback; delaying finalization delays such feedback. This decision does not approve answer changes after protected feedback or a new retry/scoring policy.
- No-revisit and editing settings must be coherent with navigation and finalization. For example, forbidding revisit of finalized items does not by itself forbid returning to an unanswered pending item. The typed policy validator and server allowed actions must reject or disable combinations whose promised confirmation/edit path is unreachable.

**Example:** with editing until final submission, question 2 has an ordinary response that may be changed before completion. Question 3 has proposed answer B and is marked as requiring confirmation. The final confirmation flow shows question 3 with B, but an attempt completed without confirming it leaves question 3 unanswered. Question 2 is finalized through the ordinary completion flow. In an immediate-lock configuration, confirming question 2 locks it at once; a separate revisit setting determines whether it can then be viewed.

**Expiry refinement:** the owner approved [automatic finalization of ordinary saved responses at expiry](#editable-response-expiry) for this additional editable configuration. Pending-confirmation proposals remain unanswered.

**Section refinement:** [editing until section submission](#section-answer-finalization) is approved. Pending questions are presented for confirmation before their section closes; submitting it permanently ends editing in that section.

**Completion refinement:** [requiring all questions to be answered before voluntary submission](#voluntary-completion-requirement) is policy-controlled and disabled by default. It does not block or extend time expiry.

**Remaining interactions:** exact compatibility read surfaces and the transactional D07/D09 command composition are tracked in [open questions](open-questions.md#oq-answer-finalization). [Closed-section completeness](#closed-section-completeness), [section-timeout scope](#section-timeout-scope), [automatic completion at last-unclosed-section expiry](#last-unclosed-section-expiry) and [start/break clock activation with separate delivery, including prohibited breaks](#section-start-and-break) are decided. A19's existing contract remains for other policies and arbitrary drafts; R17's section locks remain authoritative. The capability decision does not activate unsupported combinations.

**Consumers:** #612/#687 scoped default wording, #515–#518 typed policy/resolution/snapshots, #523/#527 navigation/answer lifecycle, #479 draft/final-submission work, #600/#601 commands, #529/#629 final-submit/batch integration, #555/#556 disclosure/review, and #608/#609 conformance/activation. Fixtures must distinguish ordinary editable responses from pending-confirmation proposals, prove default compatibility and final immutability, and cover both permitted and prohibited revisit.

<a id="editable-response-expiry"></a>
## Expiry finalization for editable responses — DECIDED

**Decision date/source:** 21 October 2026, repository owner selected option A: when time expires, finalize ordinary saved responses and leave marked pending-confirmation items unanswered.

- In the additional editable-until-final-submission configuration, authoritative expiry finalizes ordinary saved responses intended for submission, even without a timely manual final-submit action. Once finalized, those responses are immutable and follow the saved grading/disclosure policy.
- A response still marked as requiring confirmation is excluded, even if a valid proposed answer was saved. It remains unanswered, with no fabricated accepted incorrect answer. Ordinary finalization eligibility must be explicit; a non-empty autosaved draft alone does not establish that intent.
- Use the authoritative server deadline and eligible saved state under the existing timing/receipt rules. Worker delay, reconnect or a competing manual completion must not extend editing time, finalize an item twice or promote a pending proposal. Existing expiry entry points share one idempotent operation; define the acceptance and terminal transaction boundaries before implementation.
- Auto-finalization does not imply immediate feedback: release remains controlled by the captured policy. It does not alter the default immediate-lock practice path, historical answers, generic draft handling in existing policies, or permit arbitrary draft acceptance under A19.
- Which scope closes on section timeout is defined by the [approved timeout policy](#section-timeout-scope): section-only by default, optionally the whole attempt. When expiry closes the [last unclosed section](#last-unclosed-section-expiry), the attempt completes automatically. Otherwise the next permitted section follows the [saved break/start policy](#section-start-and-break): explicit early start or automatic clock start at a permitted break's expiry; immediate clock start at previous-section closure when breaks are prohibited. Automatic clock activation leaves question delivery waiting for a request.

**Example:** the server has nine ordinary saved editable responses and one proposal marked as requiring confirmation when the attempt's time expires. The nine ordinary responses finalize; the marked item remains unanswered. Repeating the expiry command or reconnecting produces the same result and does not reopen editing.

**Consumers:** #674 timing/expiry contract, #612/#687 scoped finalization wording, #479 draft state, policy/resolution and answer-lifecycle work, #529/#629 acceptance/final-submit composition, and #608/#609 conformance/activation. Verify mixed ordinary/pending/empty items, immutable finalized values, duplicate/concurrent expiry/manual completion, deadline boundaries and unchanged existing-policy behavior.

<a id="section-answer-finalization"></a>
## Editing until section submission — DECIDED

**Decision date/source:** 21 October 2026, repository owner selected option A: add editing until section submission; after a section is submitted, its answers can no longer change.

- Support an explicitly authorized edit-until-section-submission configuration alongside immediate answer locking and editing until final attempt submission. Preserve existing defaults. The saved policy must name the actual finalization boundary.
- While a section remains active, its provisional responses may be edited under its saved navigation and timing rules. Before voluntary section submission, present that section's pending-confirmation items with their retained proposals. Opening the confirmation flow is not acceptance.
- Successful `SubmitSection` finalizes the eligible ordinary responses and atomically locks the section under R17. Finalized answers cannot change afterwards; empty or still-pending items cannot be answered or confirmed later in that closed section. Voluntary incomplete submission follows the [saved require-all setting](#voluntary-completion-requirement), disabled by default.
- Returning to a closed section, where permitted, is read-only and disclosure-filtered. Global free navigation, later section access, reload or final attempt submission never unlocks it. Any final attempt overview must not offer an actionable confirmation/edit flow for already closed sections.
- Editing until final attempt submission is compatible with sections used only as grouping, without intermediate `SubmitSection` boundaries. Reject a policy combination that promises editing until the end while requiring an earlier irreversible section submission; do not silently shorten the promised editing period.
- Section finalization does not itself disclose protected feedback; the saved release policy still governs it. [Section-timeout scope](#section-timeout-scope) is configured separately and never waives an existing overall deadline.

**Example:** a quiz has Grammar and Vocabulary sections. With editing until section submission, the participant can revise Grammar responses and review its pending proposals before submitting Grammar. Submission permanently closes Grammar; the participant may then explicitly start the permitted Vocabulary section under the saved break/timing policy. Finishing Vocabulary cannot reopen Grammar answers or confirm its abandoned pending proposals.

**Consumers:** #689/#659/#660 section lifecycle, #515–#518 policy schema/resolution, #479 provisional responses, #523/#527 navigation/answer acceptance, completion command integration and #608/#609 conformance. Verify successful section finalization/lock, duplicate submission, concurrent edit versus submission, reload, immutable closed-section contents, pending-item handling and rejection of incompatible finalization policies.

<a id="voluntary-completion-requirement"></a>
## Policy-controlled requirement to answer all questions — DECIDED

**Decision date/source:** 21 October 2026, repository owner selected option A: the policy determines whether all questions must be answered; the requirement is disabled by default. Expiry retains its already approved handling.

- Apply the saved requirement to voluntary section/attempt submission. With the requirement disabled, the participant may complete after explicit warning/confirmation that empty and pending-confirmation items remain unanswered.
- With the requirement enabled, voluntary submission requires an answer for every question in the applicable completion scope, with the [approved exception for sections already permanently closed](#closed-section-completeness). In other sections, empty items and pending-confirmation proposals do not satisfy it, even when a proposed payload is valid. Eligible ordinary provisional responses may finalize as part of the successful completion flow; do not require their earlier irreversible acceptance just to satisfy this check.
- A denied voluntary submission must not partially finalize responses, close a section, advance navigation or create a terminal result. Preserve editable work so the participant can resolve the missing answers within the existing time limit.
- The requirement never blocks authoritative expiry or extends the saved deadline. At expiry, ordinary saved editable responses finalize under the approved expiry policy, while marked proposals remain unanswered. Auto-finalization does not alter the captured disclosure policy.
- Resolve this setting with the authorized policy before start; participant navigation or final-submit payloads do not grant permission to disable an enabled requirement. Existing practice behavior and already captured attempts retain their contracts.

**Example:** eight ordinary saved responses, one empty question and one pending-confirmation proposal. With the requirement off, confirmed voluntary completion finalizes the eight and leaves two unanswered. With it on, voluntary submission is denied until both unresolved items are answered/confirmed; time still runs. Expiry finalizes the ordinary saved responses and leaves unresolved items unanswered regardless of this setting.

<a id="closed-section-completeness"></a>
**Closed-section refinement — DECIDED, 22 October 2026:** the repository owner selected option A: permanently closed sections do not block final attempt submission; their missing answers remain unanswered. The require-all rule continues to apply in the other sections.

- Use authoritative server section state to recognize permanent closure after a permitted submission or expiry. Client flags, temporary unavailability, a read-only view or a section that has not started do not establish closure.
- Exempt the closed section only from blocking final submission. Preserve its unanswered items, accepted answers, original form membership and saved grading/result rules; the exception neither invents answers nor removes items from scoring merely to satisfy completeness.
- Do not reopen the closed section. Questions in other applicable sections remain subject to the saved require-all rule, including pending-confirmation proposals. This exception cannot be used to skip a section that has not been completed or expired through its authorized lifecycle.

**Example:** Grammar closed at expiry with eight answers and two unanswered items; Vocabulary has ten answers. Final submission is permitted despite Grammar's two omissions. The attempt retains eighteen answered and two unanswered items. If Vocabulary is still open with an unanswered item and require-all is enabled, voluntary submission remains blocked.

**Remaining integration boundary:** Branching completeness still needs its delivered-path scope specified. [Automatic completion when the last unclosed section expires](#last-unclosed-section-expiry) is decided separately from voluntary submission.

**Consumers:** #612 completion compatibility, #515–#518 policy/resolution, #529/#629 finalization/atomic acceptance, #689/#659/#660 sections, and #608/#609 conformance. Verify both setting values with ordinary/empty/pending responses, closed-section omissions permitting final submission without changing grading evidence, unresolved non-closed sections still blocking it, no partial writes on denial, deadline precedence and unchanged defaults.

<a id="section-timeout-scope"></a>
## Section timeout scope — DECIDED

**Decision date/source:** 21 October 2026, repository owner selected option A: by default a section timeout closes only that section and permits continuation; a policy may instead terminate the whole attempt.

- Capture the timeout outcome in the resolved policy before start. The default closes and permanently locks the expired section while allowing continuation to a later permitted section, if one exists. When that closure leaves no unclosed section, [complete the attempt automatically](#last-unclosed-section-expiry). A separately authorized whole-attempt outcome ends the attempt on any section expiry and permits no further section participation.
- In either outcome, preserve the approved response treatment: finalize eligible ordinary saved editable responses, keep finalized answers immutable, and leave pending-confirmation/empty items unanswered. An enabled require-all setting cannot block expiry or extend the deadline.
- Overall attempt expiry or assignment close always prevents continuation, including when it coincides with a section timeout. Section-only handling cannot override those saved outer deadlines or bypass other section-access restrictions.
- Reuse the shared idempotent expiry boundary. Concurrent workers, request-time checks, manual section submission and reconnect must resolve to one durable outcome, with no reopened section, duplicated acceptance or advancement after terminal expiry. Closure does not itself release feedback.
- The [approved start/break policy](#section-start-and-break) determines clock activation separately from question delivery. A permitted break allows explicit early start and has a five-minute default maximum; at break expiry the next clock starts without delivering a question. With breaks prohibited, the next permitted section's clock starts immediately at previous-section closure, still without delivering a question. After expiry closes the last unclosed section, there is no next-section break or start action.

**Example:** Grammar expires after ten minutes and Vocabulary remains. Under the default, Grammar closes and the participant may continue with Vocabulary while outer deadlines still permit it. Under the configured whole-attempt outcome, the attempt ends and Vocabulary cannot be taken. Grammar's pending proposals remain unanswered in both cases.

**Consumers:** #689/#659/#660 section/expiry lifecycle, #674 authoritative timing, policy schema/resolution, completion integration and #608/#609 conformance. Verify both outcomes, outer-deadline precedence including simultaneous expiry, no require-all extension, irreversible closure, duplicate/concurrent expiry and durable resume.

<a id="last-unclosed-section-expiry"></a>
## Automatic attempt completion at last-unclosed-section expiry — DECIDED

**Decision date/source:** 22 October 2026, repository owner selected option A: automatically complete the attempt when time expiry closes its last unclosed section.

- Apply the condition to authoritative server lifecycle state: after the timed section closes permanently, no section in the attempt's applicable section scope remains unclosed. The highest ordinal section alone does not establish this condition; an earlier open or not-yet-started section is not closed merely because another section expires.
- Even under the default section-only timeout outcome, this expiry automatically makes the attempt terminal and starts result processing without requiring an explicit final-submit action or participant presence. The configured whole-attempt timeout alternative still terminates on any section expiry. Earlier overall attempt/assignment deadlines retain precedence.
- Finalize eligible ordinary saved responses, retain accepted answers unchanged, and leave pending-confirmation/empty items unanswered under the existing expiry rules. Require-all never prevents this transition. Preserve form membership and grading rules; no section is reopened.
- Use the effective authoritative deadline, not worker execution, reconnect or question-request time. The shared idempotent expiry operation must coordinate response finalization, section closure, terminal completion and result-processing effects so retries and competing manual completion converge without duplicate acceptance/results or an extra manual-submit requirement. Exact D07/D09 transaction and delivery composition remains engineering preparation.
- The outcome also applies when the last section's clock started automatically after a break but the participant never requested its first question. Do not fabricate question delivery or grant fresh time. After expiry is reconciled, resume shows the terminal attempt and only the result/review information allowed by the saved release policy; automatic completion does not itself release protected feedback.
- The [16 December clarification in #689](https://github.com/Gegcuk/QuizMaker/issues/689) separately defines voluntary completion. When the active section is the last applicable unclosed section, one explicit Finish quiz confirmation closes the section and submits the attempt. Cancel leaves it open subject to the saved clock. The saved completeness rule still applies to open items. Omissions from permanently closed sections stay unanswered. #1080 owns the terminal command, and #711 owns activation of the sectioned flow.

**Example:** Grammar is already closed. Vocabulary is the only unclosed section and expires at 10:20 with nine ordinary saved responses and one pending-confirmation proposal. The attempt completes at that deadline with nine finalized Vocabulary answers and one unanswered Vocabulary item, even if the participant returns at 10:30. A delayed worker or reconnect does not move completion to 10:30; result visibility still follows the saved policy. If another applicable section remains unclosed, section-only expiry does not satisfy this automatic-completion condition.

**Consumers:** #689/#659/#660 section lifecycle, #674 authoritative expiry, #529/#629 completion/acceptance composition and #608/#609 conformance. Cover last-unclosed-section expiry, the highest ordinal section expiring while another remains open or unstarted, expiry before first question delivery, mixed ordinary/pending/empty responses, require-all, delayed workers/resume, duplicate or concurrent expiry/manual completion, outer-deadline precedence and release filtering. Preserve voluntary completion and existing-policy behavior.

<a id="section-start-and-break"></a>
## Next-section clock, bounded breaks and explicit question delivery — DECIDED

**Decision date/source:** 21 October 2026, explicit repository-owner instructions: start the next section after an explicit participant action by default; policy controls break availability and maximum duration, default five minutes (`PT5M`). At break expiry, start the next section's timer automatically but wait for the participant's request before delivering its next question.

- Distinguish closure of the previous section, permission to continue, break/wait state, next-section clock activation and question delivery. Where a break is permitted, an authorized explicit start before its expiry may activate the next clock. When the break expires first, the next clock starts automatically at the saved break deadline, provided the attempt and outer deadlines still permit continuation. Where breaks are prohibited, apply the immediate-start refinement below.
- Clock activation alone never delivers a question, prefetches it into a hidden client payload or records an item as delivered. After automatic activation, the participant must explicitly request the next question. The server checks current authority, section state and deadlines before delivery; a successful delivery request neither resets nor starts a fresh duration clock.
- While no question has been requested after automatic activation, the participant view shows the running timer and an action such as "Next question", with no question content. Reload/reconnect returns that same undelivered state and actual remaining time. Once an item has actually been delivered, ordinary resume/navigation rules apply; this decision does not erase its delivery evidence.
- The saved policy determines whether a break is allowed and its maximum duration. The default maximum for a permitted inter-section break is five minutes, not an unlimited wait. No additional numerical limits are inferred.
- This break is between sections; it does not stop or disable a timer for an already active section, reopen the previous section, pause the total-attempt clock, or extend the assignment deadline. An earlier outer deadline can shorten the available waiting time and prevents later section activation.
- Persist authoritative break/start timing and separate delivery state. The automatic start is the saved break deadline for a permitted break, or the previous section's effective closure time when breaks are prohibited; it is never reconnect, worker execution or first-question request time. Repeated commands and manual-start/expiry races must converge on one start/deadline. If section or outer time has already expired before delivery is requested, apply the saved expiry policy rather than granting time or serving the expired question.
- This refines older D31/R17 wording that could be read as always starting the next section immediately when the previous one closes. Closing remains atomic and irreversible; the saved break policy determines whether clock activation follows immediately or after waiting. Question delivery remains a separate action. Conformance must cover both paths before activation.

**Example:** Grammar closes at 10:00; the permitted break ends at 10:05; Vocabulary has a 15-minute duration. Without an earlier explicit start, its clock starts at 10:05. A participant returning at 10:10 sees ten minutes remaining and a "Next question" action, without the question. Requesting it at 10:11 leaves nine minutes, not a new fifteen-minute allowance. Earlier outer expiry still wins.

<a id="no-break-section-transition"></a>
**Prohibited-break refinement — DECIDED, 22 October 2026:** the repository owner selected option A: when policy prohibits breaks, start the next section's timer immediately after the previous section closes, and deliver its question only on request.

- Apply this transition after both successful voluntary section submission and section-only expiry, provided a next authorized section exists and the attempt remains eligible to continue. A rejected submission does not close the current section or start another timer. Whole-attempt expiry, earlier/equal outer deadlines and terminal completion prevent further activation.
- The next clock starts at the previous section's authoritative effective closure time. For an expired section, use its saved deadline rather than delayed expiry processing. No intermediate waiting allowance or participant start confirmation postpones that clock; the five-minute default applies only to permitted breaks.
- Preserve explicit question delivery, the undelivered state, authorization checks and remaining-time display. Neither the closure response nor background activation may silently include the next question. A later question request does not reset the clock. If time has already elapsed, apply expiry, including automatic attempt completion when that closes the last unclosed section.
- Persist one coherent closure/start outcome and make retries, duplicate submissions and competing expiry checks idempotent. This decision changes no duration and introduces no timer into an authorized untimed policy. Current runtime defaults and already captured policy contracts retain their compatibility/activation gates.

**Example without a break:** Grammar closes at 10:00 and Vocabulary has ten minutes. Vocabulary's clock starts at 10:00. A participant requesting its first question at 10:03 has seven minutes left, with no question marked delivered before that request. If Grammar expired at 10:00 but a worker observes that at 10:03, Vocabulary still has only seven minutes left.

**Conformance clarification:** `SECTIONS-05` tests an explicitly captured authorized untimed policy with participant-driven progression and no automatic timed-break rule. It does not create a third, unbounded waiting mode for target timed policies. For those, permitted breaks have a saved finite end; prohibited breaks start the next clock at closure. With Grammar closed at 12:00 and ten-minute Vocabulary, a first request at 12:10 processes expiry instead of granting ten new minutes. Until the request no Vocabulary question is delivered; outer deadlines still apply even to untimed section progression.

**Consumers:** #689/#659/#660 section lifecycle/timing, #674 outer-deadline precedence, policy schema/resolution, safe content delivery and #608/#609 conformance. Verify explicit start within a permitted break, deadline-based auto-start without question delivery, immediate clock start with prohibited breaks after voluntary closure and expiry, rejected submission without advancement, default/custom permitted-break duration, delayed workers, no implicit question delivery or clock reset, duplicate closure/start races, and requests after section/outer expiry. Preserve untimed practice and existing-policy behavior.

<a id="section-policy-overrides-v1"></a>
## Section override fields and precedence (#553) — DECIDED

On 1 December 2026 the repository owner confirmed 1A, 2A and 3C for #553.

- An authorized section can specify a positive duration when the governing policy permits
  section timers. Absent values inherit. The overall time limit and external deadlines keep
  precedence. Durations preserve microsecond precision.
- The override for a break belongs to the section the participant is entering. It can turn
  off an allowed break or cap it at a positive duration within the global maximum. It cannot
  enable a globally prohibited break. With no break, the previously approved immediate
  clock activation rule applies. The first section has no incoming break.
- The timeout outcome remains shared across the attempt. Voluntary section submission can
  explicitly require every answer or permit omissions with the established confirmation,
  irrespective of the inherited requirement. The attempt-wide submission requirement stays
  in force, including the established exemption for permanently closed sections. Expiry
  never waits for missing answers.
- Navigation, disclosure, and answer finalization remain governed by their existing policies.
  A section override applies to the section as a whole and cannot change its case membership.

<a id="legacy-compatibility-and-retained-fallback"></a>
## Preserve legacy compatibility, existing data and the legacy execution path — DECIDED, implementation preparation remains

**Decision date/source:** 22 October 2026, the repository owner chose to retain the legacy path, noting that the frontend may lag behind backend implementation and existing quizzes and other data already need support.

- Preserve existing frontend-facing API contracts and supported quiz/training behavior during migration. Existing quizzes and retained user data are migration inputs, not disposable fixtures. Do not assume an empty environment or require users to recreate their quizzes merely because target foundations are implemented.
- Retain the legacy execution implementation and the reads/writes needed by existing flows and the fallback. A target backend release or preproduction cleanup does not itself authorize removal. Existing attempts remain bound to their original execution path; target attempts never convert to legacy, and historical policy/form evidence must not be invented from current mutable content.
- **API boundary refinement, 13 November 2026 (#904):** legacy attempt execution stays on `/api/v1/attempts`; target attempt execution uses `/api/v2/attempts`. Existing v1 reads/writes remain legacy when target flags change. Clients must explicitly adopt v2 for target capabilities; no transparent target execution is introduced behind v1. Keep original DTO/error contracts on v1 and typed target schemas on v2. HTTP v2 does not rename persisted policy/preset/contract v1. Additional configurations and ambiguous-policy selection retain their client/conformance gates.
- Retaining fallback permits a future scoped route for new attempts through legacy when equivalent behavior is supported and no target attempt has been created for that operation. It does not authorize switching an existing attempt's engine, weakening required timing/disclosure/security, or creating a second attempt after an ambiguous target timeout. Authoritative operation/idempotency state must rule out a committed target start before any alternate creation; an unknown outcome is not proof of absence.
- This refinement supersedes D10/D29 language that could remove the still-required legacy writers or mandate target-only new starts immediately after reset. Any cleanup remains limited to separately verified disposable data and must preserve the existing frontend, quiz authoring, user data and required compatibility paths. D30 retirement evidence and owner decision still apply; elapsed time or backend readiness alone is insufficient.
- Retention and [operator-controlled fallback](#operator-controlled-legacy-fallback) are decided. Exact failure/scope eligibility checks, readiness evidence and activation/recovery coordination remain engineering preparation in [R09](open-questions.md#oq-cutover). Preserve established integrity stop conditions and operator-controlled return-to-target rules.

**Example:** the existing frontend still sends a legacy `TIMED` request and users have existing quizzes. Those requests and quizzes remain usable under their supported contracts. A client that adopts the separately activated v2 contract can start a new target attempt; its existing legacy attempts still use v1. If a target start times out after commit, the saved target attempt remains the outcome; the system must not create a duplicate legacy attempt merely because the response was lost.

<a id="operator-controlled-legacy-fallback"></a>
**Operator-control refinement — DECIDED, 22 October 2026:** the repository owner selected option A: initially use operator-controlled fallback, only for compatible scenarios and after verifying that no attempt has been created in the target engine.

- A scoped operator action enables fallback for proven-compatible new-start scenarios. An individual request error, timeout, frontend flag or repeated retry must not automatically switch the execution engine. Operator control does not waive the normal participant/resource authorization or compatibility checks.
- Compatibility must cover the actual quiz/family, launch context, saved policy requirements, timing, disclosure, navigation, grading and API behavior. An operator cannot make an unsupported scenario eligible by selecting the legacy route. Existing integrity stop conditions remain authoritative.
- Before an alternate legacy start, reconcile authoritative operation/idempotency state. If target already created the attempt, recover that existing outcome. If the outcome is unknown or the target operation may still commit, do not create a legacy attempt. The no-target-attempt check and alternate creation must be coordinated against concurrent target creation; an isolated check-then-write is insufficient.
- Keep one semantic start outcome and one attempt-allowance effect across retries and routing changes. Persist the selected execution binding and preserve existing attempts in their original engine. The exact transaction/coordination mechanism and control interface remain engineering design, not new product defaults.
- Operator switching must use the established scoped operational authority and durable audit evidence. Record the acting operator, affected scope and routing transition under existing audit contracts; do not infer a new role grant or a participant-facing switch.

**Existing return-to-target rule, not a new choice:** [#703 R09](https://github.com/Gegcuk/QuizMaker/issues/703) already requires the repository owner or a designated deployment/on-call operator to authorize resume after cause identification, deployed fix, focused/conformance tests, reconciliation and confirmation that no corruption remains. Require a clean canary of at least thirty minutes and five hundred meaningful target requests; a repeat resets that observation window. Recovery does not move already created legacy attempts to target. This refinement selects no automatic failback or new thresholds.

**Example of a controlled switch:** the operator enables legacy starts for a verified-compatible ordinary practice flow. A new operation proven not to have created a target attempt may start once in legacy. Another request whose target attempt committed before the response was lost returns that existing target attempt; the operator's routing switch cannot create a second one.

**Consumers:** #608 compatibility, #609 activation, #688 migration/retirement and #703 operational routing, alongside #600 start idempotency and mandatory audit integration. Verify old frontend requests/responses, existing quizzes/share links, historical and active attempts, mode/timing/grading compatibility, supported family coverage, operator authority/scope, no automatic fallback, unsupported-scenario rejection, target-committed and unknown/in-flight outcomes, concurrent start/routing changes, single allowance effects, audit and preserved execution binding. Complete readiness/coordination evidence before activation; retain the all-nine-family gate for full target cutover.

<a id="initial-practice-history-retention"></a>
## Initial retention of personal practice history — DECIDED, later review and erasure scoped separately

**Decision date/source:** 22 October 2026, in the discussion of personal-practice review and evidence retention, the repository owner chose not to delete this history initially and to revisit retention if database performance or storage consumption becomes a concern.

- For personal practice, initially retain attempts, original forms/order, answers, results/grade evidence and the immutable references needed for authorized full review without a scheduled age-based deletion or irreversible-anonymization deadline. Preserve referenced evidence while needed by those retained attempts; do not keep an aggregate result while aging out its required review details.
- This refinement replaces the twelve-month detail/answer cleanup and twenty-four-month result planning limit for this scope. There is no automatic result-only transition at month thirteen or age-based result deletion at month twenty-five. It is an initial policy subject to explicit later revision, not a promise that retention can never change.
- Review still follows saved disclosure, identity, access and revocation rules and uses the original form/revisions. Retaining data does not release protected information or extend a formal assignment's review window. The separate media-lifetime contract still needs implementation ownership/evidence; retention does not make an external URL immutable.
- Storage growth or degraded performance triggers investigation and a future retention decision, not an automatic purge or an invented size/latency threshold. Inspect actual table/index/media growth, important query plans/latency and backup/restore costs. Query/index improvements or archival that preserves required review access may address the cause without destroying history; no storage migration or deletion policy is selected here.
- The scope is the personal-practice history under discussion. Formal-assignment retention, bounded technical traces, security/capability metadata, temporary packages and other separately classified records retain their existing policies. A29–A31/D08 are not disabled by this decision.
- Account deletion has its own [approved history scope](#account-deletion-history-scope): delete that user's personal training history; do not delete non-training history through that operation. Standalone history-deletion requests, author/shared-content deletion and applicable holds remain separate lifecycle rules. Resolve their remaining contracts in [R03](open-questions.md#oq-r03), preserving shared evidence and existing authority boundaries.

**Example:** at month thirteen, an authorized participant can still open a retained personal training result and review the original questions, order and answers. At month twenty-five the result does not disappear merely because of age. If storage later becomes expensive or queries slow down, diagnose the cause and reconsider the policy explicitly; do not silently delete the oldest attempts.

**Consumers:** #664 retention matrix, #555/#556 result/review, #699 cleanup enforcement and immutable-evidence/media ownership work. Verify no age-based deletion/anonymization of personal-practice detail/results or their needed references, full original-form review beyond the old boundaries, unchanged authorization/release/revocation, no cascade from another cleanup class, and preserved unrelated retention policies. Account-deletion work follows the separate approved scope and its remaining readiness contracts below.

<a id="account-deletion-history-scope"></a>
## Account deletion: personal training history only — DECIDED, execution contracts remain

**Decision date/source:** 22 October 2026, the repository owner chose to delete the account holder's personal training history on account deletion and explicitly required non-training history not to be deleted by that operation.

- Delete that user's personal training attempts and their personal forms/order, answers, results and grade/history evidence. The selected outcome is deletion of personal training history, not retention of the same history as an anonymized archive. No initial age-based cleanup still applies while this separate deletion trigger has not occurred.
- Preserve non-training attempts, answers, results and their required evidence from the account-deletion operation. This includes assessment/assignment results classified as non-training. Their separate retention periods, review windows and release rules remain in force; preservation from this trigger does not mean indefinite retention or newly granted access.
- Resolve personal-training scope from authoritative persisted launch context and policy evidence. A timer being absent, a legacy `AttemptMode`, or a current quiz title/setting is not sufficient: an untimed assessment remains non-training. Establish a verified classification for historical/mixed records before enabling destructive cleanup; missing evidence is a migration/readiness gap, not permission to guess their purpose or rewrite history.
- **Q37 refinement:** execute independently proven authorized deletion work while disputed historical records remain protected pending classification, with honest partial progress. Missing evidence for some records does not require postponing every safe part; do not declare complete erasure or guess the disputed purpose.
- Delete only the affected user's personal history. Do not cascade into other participants' history, authoring content, shared immutable revisions or media needed by retained evidence. This decision does not select the separate ownerless/shared-content lifecycle.
- Keep the assignment's participant name/designation and participant identifier, without contact data, in non-training results. These fields are accessible only to users with current rights to that information, as separately [approved below](#retained-non-training-identity); retaining the whole account/profile is not implied.
- Existing separately classified technical/security records and applicable hold rules remain scoped. Specify deletion execution, active-attempt/write races, retry/idempotency, completion/status and backup handling before activation; this decision sets no new deadline, grace period, hold authority or public API contract. Account deletion alone [does not revoke issued non-training certificates](#certificate-validity-after-account-deletion) or [disable their existing public verification links](#certificate-verification-after-account-deletion). Standalone history-erasure requests retain their separate open questions.

**Example:** one user has twenty personal practice sessions and one completed course exam, both using the same quiz revision. Account deletion removes the personal practice history, preserves the exam's answers/result/form evidence and the revision needed to interpret it, and leaves another student's attempts intact. The teacher may see the retained assignment name/designation and participant identifier only while their access rights permit it; the retained identity record contains no contact data.

**Consumers:** #664 retention matrix, #699 cleanup and account lifecycle, #555/#556 review/result reads, participant identity and shared-evidence ownership. Required evidence includes mixed practice/non-training history, untimed assessment, missing historical classification, shared revisions and another user's attempts, complete personal-history cleanup, absence of orphan/cascade loss, retry and concurrent-write safety, and preserved unrelated retention/access policies. This records target behavior, not an already implemented account-deletion guarantee.

<a id="retained-non-training-identity"></a>
## Minimal identity in retained non-training results — DECIDED, implementation contracts remain

**Decision date/source:** 22 October 2026, the repository owner chose to retain minimal participant identification in non-training results after account deletion, visible only to users with current access rights.

**Field refinement, same date:** the owner selected the name/designation used for the participant in the assignment and the participant identifier, without contact data.

- Preserve enough participant identification to keep the retained non-training result attributable. This is an identifiable educational record, not an anonymized result. Personal training history still follows the separate deletion decision.
- Evaluate the reader's current authority for the specific result and identifying information on every read, including applicable resource, organization/membership and disclosure boundaries. Historical teacher/owner status, former membership or previous access is insufficient. Missing or ambiguous authority cannot expose identity.
- Apply the same boundary to result details, reports and newly served exports or cached responses. A saved identity record or previously authorized read is not a new access grant; revocation must affect subsequent server reads. Existing release/review rules remain in force.
- Keep retained participant identity conceptually separate from the deleted account's authentication and profile lifecycle. This decision does not authorize preserving the whole profile, restoring account access or expanding who can read a result. It does not extend the result's retention period or select public certificate-verification behavior.
- The retained participant-identity fields are the assignment's recorded participant name/designation and stable participant identifier in the applicable scope. The identifier distinguishes participants with the same name; the display name/designation is not proof of verified real-world identity. Do not copy email, phone or other contact/profile fields into this record.
- A contact address cannot be retained by using it as a fallback display name or participant identifier. Map existing identifiers and historical assignment labels to this contract explicitly; missing assignment identity or contact-based legacy values require a specified handling contract, not invented names or silent copies of contact data. No new identity-verification, cross-organization correlation or account-relinking policy is selected.
- This field allow-list concerns the retained participant-identity record. It does not authorize rewriting immutable questions, submitted answers or grading evidence. Source/capture timing and identity-correction semantics still need their own contract; do not silently substitute a later mutable profile for the assignment identity or invent missing historical evidence.

**Example:** a participant deletes their account after passing a course exam. An authorized teacher sees the assignment identity "Ivan Petrov, participant 123" next to the retained result; another Ivan Petrov has a different participant identifier. No email or phone is retained in that identity record. If the teacher later loses access to the course results, a subsequent report or result read must not reveal the identity. Another organization's teacher gains no access from the mere existence of the record.

**Consumers:** #664 retention matrix, #699 account-deletion cleanup, participant subject/access contracts, #555/#556 result/review and reporting. Verify the two approved identity fields and absence of contact data after account deletion, distinct participants with equal names, assignment/profile identity differences, missing or contact-based historical labels, deleted personal training history, current authorized reads, revoked/former and wrong-organization access denial, and no identity leakage through newly served reports/exports/caches. Source/capture/correction contracts and storage/API implementation remain preparation/decision work, not a claim of delivered runtime behavior.

<a id="certificate-validity-after-account-deletion"></a>
## Issued non-training certificates after account deletion — DECIDED

**Decision date/source:** 22 October 2026, the repository owner approved that account deletion by itself does not revoke already issued certificates for non-training attempts.

- Keep an already issued non-training certificate subject to its existing validity, expiry, revocation and supersession rules. Deleting the participant's account is not itself a certificate-revocation or supersession event and does not require reissuing the certificate.
- Preserve the existing certificate/result/policy binding and the minimal evidence needed to determine its validity under the approved retention contracts. Account cleanup must not cascade-delete those records merely because the login account is removed. The existing R03 certificate-verification baseline remains while valid and twelve months after expiry/revocation/supersession; this decision does not extend all attempt/answer retention to the certificate lifetime.
- A26 still applies when a result is corrected or invalidated: revoke/supersede the old certificate and issue an idempotent replacement only when the corrected final released result remains eligible. Account deletion must not prevent that lifecycle from taking effect or mask a concurrent correction. An expired, revoked or superseded certificate is not reactivated, and expiry is not reset or extended.
- This decision covers already issued certificates for non-training attempts. It does not authorize certificates for personal training or ungraded activity, change eligibility, retain the whole profile, restore login access or relax the current-rights restriction on retained participant identity.
- Validity and access to verification are separate. A26's minimal public validity response and prohibition on private correction details remain approved. The separate [verification-link decision](#certificate-verification-after-account-deletion) preserves an existing, independently scoped verification capability from disablement merely on account deletion; its expiry/revocation rules and private identity boundary remain in force.

**Example:** Ivan passes a course exam and receives a certificate valid until 31 December. Deleting his account in October does not itself invalidate or replace that certificate, and it still expires on 31 December. If the exam result is subsequently invalidated, the certificate follows A26 even though the account is already deleted. A previously issued verification link follows its own unchanged scope, expiry and revocation rules.

**Consumers:** #664 retention/account-deletion matrix, #699 cleanup, #483 certificate lifecycle and A26 correction consumers. Verify an issued valid certificate survives account deletion with the same immutable references and expiry, personal training history is still deleted, no synthetic revocation/reissue occurs, expired/revoked/superseded certificates remain so, and corrections/concurrent deletion preserve the correct current state. Prove required verification evidence survives account cleanup without copying contact data or widening private result/identity access. This records target behavior, not delivered certificate functionality.

<a id="certificate-verification-after-account-deletion"></a>
## Existing public certificate-verification links after account deletion — DECIDED

**Decision date/source:** 22 October 2026, the repository owner approved that account deletion by itself does not disable a previously issued public certificate-verification link for the retained non-training certificate.

- Preserve the existing independently scoped verification access under its own expiry and revocation rules. Account deletion alone does not revoke the link, require a replacement link or extend its lifetime. An expired or revoked verification capability is not restored.
- A26's public response remains the current minimal validity state. Do not expose the retained participant name/identifier, contact data, full result, answers or private correction details through this link. The existing current-rights checks continue to govern private result/identity reads.
- Verify the actual current certificate state, including expiry, revocation or supersession after a result correction. A usable link is not evidence that its certificate remains valid; certificate state and access-capability state are separate. Cached responses must not turn preserved link access into a stale assertion of validity.
- Preserve the scoped capability binding and minimal verification evidence through account cleanup. Verification must not depend on an active login account for the certificate holder. Existing capability storage/exchange, hashing, scope and access rules still apply; this decision preserves no other account credentials, execution/review capabilities or private access by inference.
- The approved minimal verification-record retention contract remains unchanged. This decision creates no public participant search, new identity disclosure, new capability lifetime or retention extension. Implement the certificate/account-deletion boundary with the approved scope before declaring it available.

**Example:** Ivan deletes his account and later presents his certificate to an employer. A previously issued QR/link whose verification capability is still usable returns the current minimal certificate status. If the certificate has since been revoked, the check reflects that state; if the verification capability itself has expired or been revoked, account deletion does not restore it. The link does not disclose Ivan's private result or retained identity record.

**Consumers:** #483 certificate verification, #664/#699 retention/account cleanup and scoped capability/access contracts. Verify unchanged usable links after account deletion, denial for expired/revoked capabilities, current expired/revoked/superseded certificate states, no leaked identity/results, preserved binding and minimal evidence, and unchanged private access restrictions. Certificate-validity and verification-access decisions are complete; their implementation and unrelated erasure/governance contracts still require evidence.

**Implementation ownership clarification, 23 October 2026:** #851 owns the actual account/profile deletion command and resumable composition of #844 personal-source and #699 core-history cleanup; a deleted flag or core-only fixture does not prove account erasure. #635 owns certificate status/history/causality; #558 owns public verification and its conditional composition with those real writers, including rollback/retry/restart and correction/deletion races. #837 retains certificate-fact/event atomicity and #800 delivery. These are engineering evidence boundaries under the approved decisions, not new validity, access or retention rules.

<a id="initial-stored-image-publication"></a>
## Initial image publication: already stored images — DECIDED, URL import deferred

**Decision date/source:** 22 October 2026, the repository owner selected already stored images for the first stage of the new publication flow and deferred automatic import from external image URLs.

- Use an image already saved in platform-controlled storage, either uploaded by the author or produced through an existing managed pipeline. An ordinary external URL alone does not satisfy the initial publication prerequisite; an author must supply the stored image before publishing the affected content. An already managed image need not be uploaded again.
- Do not add automatic external-image downloading as a side effect of publication, attempt start or historical review. A later URL-import capability requires separate implementation and approved security/operational contracts; no fetch limits, retries, fallback order or provider policy are selected now.
- Bind the published revision to the exact retained image version. A mutable storage key or expiring delivery URL is not immutable image identity. Use an immutable asset/version reference and bounded persisted version/generation/integrity metadata where applicable, without introducing repeated full-content hashing as a version check. The object must be retained and must not be overwritten while required by its bound evidence.
- Resolve the referenced image's existence/readiness and the caller's applicable use authority on the server, including resource and organization boundaries. Merely supplying a stored asset ID cannot authorize another owner's private image. Publication must not claim a complete authoritative media binding when the required asset is missing, unavailable or unusable; exact preparation/error contracts remain implementation work.
- This is the first-stage target publication contract. Preserve existing quiz APIs, active/historical attempts and the approved legacy path until compatible preparation/activation gates pass. Do not import today's remote image as proof of what a historical participant originally saw. This choice neither expands #597/#818 implicitly nor requires retroactive replacement of their stored references.
- [Ordinary author removal](#referenced-image-author-removal) removes an image from the author's materials while preserving the exact version required by existing revisions and attempts. [Completed review with temporary image unavailability](#completed-review-unavailable-image) has its own approved read behavior. Media ownership/lifetime, physical cleanup and other unavailable-content cases still need their scoped contracts. Author-facing removal does not authorize destruction of referenced bytes.

**Example:** a HOTSPOT draft references a diagram on another site. For the new initial publication flow, the author supplies a stored image first; publication binds that exact version and the regions that refer to it. If the author or an existing managed pipeline already saved the image, the same authorized immutable version can be used without a second upload. Later changes at the external site cannot replace the published stimulus.

**Consumers:** #700 publication, #519/#522 form references, #818 HOTSPOT integration and the still-unassigned stored-media lifecycle delivery scope, plus #608/#609 compatibility/activation. Verify authorized stored-image publication, managed-pipeline reuse, no automatic fetch for external-only input, missing/unusable/private or wrong-organization assets, stable image/version binding, concurrent replacement/removal safety, and preserved existing API/history behavior. Storage/reference coordination and media retention ownership require evidence before media-dependent reconstruction is activated; no new implementation issue or runtime change is implied.

<a id="referenced-image-author-removal"></a>
## Ordinary removal of an image from author materials — DECIDED, physical cleanup separate

**Decision date/source:** 22 October 2026, the repository owner chose to remove the image from the author's materials while preserving it for existing revisions and attempts.

- Honor an authorized ordinary removal by removing the image from the author's available-material list. Existing references are not a reason to refuse that list-removal action. Describe the action as removing from materials rather than promising physical erasure of every stored copy.
- Retain the exact image version and bindings required by existing published revisions, forms and attempts. Do not delete, overwrite or substitute the image or rewrite those records. Existing questions, region coordinates, answers, grades and authorized review continue to refer to the same original stimulus.
- Removing the material does not unpublish a quiz, disable an existing assignment or block otherwise permitted starts from an already published revision. Continue resolving that revision's retained image under its existing access and lifecycle rules. A new attempt using an already published revision is distinct from selecting a removed image for new authoring.
- Preserve normal authorization, resource/tenant boundaries and disclosure checks. An immutable asset reference is not a public download grant; removal does not broaden access. Physical ownership, exceptional takedown and account-deletion governance are not redefined by this author-facing operation.
- The image no longer appears as an available material for new selection. Exact handling of pre-existing draft references, copying/republication and possible restoration needs its scoped contract; do not silently convert a list-removal choice into a new reuse permission or destructive edit to a published revision.
- Physical cleanup of unreferenced bytes, retention schedules and exceptional removal remain separate decisions. This action neither schedules a purge nor selects a grace period. Coordinate publication, reference creation and removal so a concurrent operation cannot lose required evidence; bounded reference/version metadata must be authoritative rather than assuming that a hidden item is unreferenced.

**Example:** an author removes a heart diagram from their materials after participants have answered a HOTSPOT question using it. The diagram disappears from the material picker, but the published question, existing attempts and authorized reviews still show the same image with the same regions. A permitted new attempt on that unchanged published revision also uses that image. The action does not erase the underlying file while those references require it.

**Consumers:** stored-media authoring/lifecycle delivery scope, #700 publication, #519/#522 reference/form binding, #818 HOTSPOT integration and #555/#556 review. Verify list/picker removal succeeds for a referenced image, immutable image identity and question associations survive, old and new authorized attempts on the existing revision still work, foreign/private access remains denied, and repeated/concurrent removal/publication does not lose bytes or bindings. New-content reuse, physical cleanup and unavailable-media cases outside the completed-review decision retain their own open contracts.

<a id="completed-review-unavailable-image"></a>
## Completed review with a temporarily unavailable image — DECIDED

**Decision date/source:** 22 October 2026, the repository owner chose to show the available part of an authorized completed-attempt review while explicitly marking a temporarily unavailable image.

- When the saved immutable form, image binding, answers and result remain intact, temporary inability to serve the image bytes does not by itself block the whole review. Show the otherwise permitted available result, text and other review content, with an explicit unavailable-image state at the affected item. Do not present the review as complete or silently omit the affected question.
- Every displayed field still follows current authorization, subject/resource/organization scope, release, expiry and revocation rules. Degraded image availability cannot release a score, answer, correctness or explanation that the saved policy otherwise withholds.
- Preserve original question/region associations, submitted answers, grades, result versions and image references. Do not substitute a current/different image, fetch an external fallback, draw a misleading substitute stimulus, mark the answer unanswered/incorrect or recalculate the result because image delivery failed. This is a read-view availability state, not a partial authoritative form or a new snapshot.
- Distinguish a temporary image-delivery/storage failure from missing/corrupt form evidence, failed materialization, uncertain authorization and other unsupported cases. The existing bounded failure/no-partial-authoritative-form rules still govern those cases; do not disguise corruption or denied access as a temporary image outage. No permanent-loss recovery or exceptional takedown policy is selected here.
- When the original image becomes available, subsequent authorized review can display that same bound version under the then-current access/release rules. No new automatic retry schedule, retry limit, background fetching rule or public API status/envelope is chosen by this decision.
- The scope is completed-attempt review only. It does not choose behavior for an active timed/untimed attempt, pause a clock, change a deadline, grant compensation or weaken publication's media-readiness requirement. Preserve existing API compatibility until the affected response/presentation contracts and activation fixtures are ready.

**Example:** a participant opens a completed exam review whose released result is 85%. The saved form and responses are intact, but storage temporarily cannot serve the heart diagram. Show the permitted result and available review content, with "Image temporarily unavailable" at that question. Keep the original region/answer evidence and the 85% result unchanged. Once the same stored image is available, an authorized later read displays it again.

**Consumers:** #555/#556 result/review, #818 HOTSPOT presentation and stored-media availability integration. Verify mixed available/unavailable images, an explicit affected-item marker, preserved immutable references and grades, no fallback/mutation, continued disclosure and access denials, recovery to the same image version, and bounded failure for corrupt/missing form evidence. Define typed availability transport and compatible client rendering without making successful functional output alone proof of bounded storage/query behavior.

<a id="explicit-formal-result-release"></a>
## Explicit result-release rule for formal assignments — DECIDED

**Decision date/source:** 22 October 2026, the repository owner required the result-release rule to be explicitly defined by the formal assignment's policy or settings, without an implicit system choice.

- Before publishing a formal assignment, resolve one valid supported release rule from its policy/settings. A rule already explicitly defined by the chosen policy satisfies this requirement; do not demand a duplicate manual choice. If the rule is absent, invalid or unresolved, require it to be specified before assignment publication rather than silently selecting manual, scheduled, immediate or deadline-based release.
- Manual release remains a configured trigger executed only with A24's dedicated scoped authority. Scheduled release requires its configured time to resolve to an exact persisted instant with the D37 time-zone/DST evidence and race semantics. Do not infer a release time merely from an assignment close time or a participant finishing the attempt.
- Use the approved policy-resolution/override authority and retain the effective rule/version and its source. This decision grants no new assignment override precedence or permissions. An unresolved policy/settings conflict cannot be hidden by guessing which rule the author intended; later supported scheduling changes retain D37's versioned evidence rather than mutating released results.
- A completed/graded result is not automatically participant-visible. Apply the configured trigger and existing result-readiness/disclosure gates. Formal default categories remain TOTAL_SCORE/PASS_FAIL; opening a result does not release per-question correctness, answer keys, explanations or other categories without their explicit saved allowance.
- **Owner refinement, 25 December 2026 (#836).** Formal exams can explicitly enable early access to the current participant's own total score. The setting defaults to off for every formal exam, including certificate exams. An early score supplies only the total to the authorized participant. Official result publication, its permitted categories, the exam-close lower bound, release events and result-correction notifications retain their existing contracts. A risk-retake offer requires an available current total, an explicit deadline and separate participant consent to replacement by a valid lower result.
- This requirement applies to formal-assignment publication, not to ordinary quiz-content revision publication or personal free practice. Preserve practice's immediate post-acceptance feedback, strict assignment-policy binding, D38's explicitly defined release-after-deadline fixture and existing client/legacy behavior until approved compatible activation. Do not invent release rules for historical records.
- Exact typed configuration/validation/HTTP errors, UI presentation and migration evidence remain implementation work. [Visible total-score corrections](#visible-total-score-change-notification) and their [notification channels](#score-correction-notification-channels) have separate approved rules; payload, delivery details and any operational release delay are not selected by this release-configuration decision.

**Example:** an assignment policy explicitly schedules results for Friday at 17:00 in its configured zone. Ivan finishes on Monday; completion alone does not release his result, and no extra choice is required when publishing the assignment because the policy already defines the rule. For another assignment with no release rule, the publisher must choose a supported rule before publication. The system does not silently use Friday's assignment close or manual release as a fallback.

**Consumers:** #675 R05, assignment policy/configuration/publication, #697/#633/#634 release consumers, #555/#556 result/review and #800 notifications. Verify policy-defined and permitted assignment-defined rules, no duplicate selection, missing/invalid/unresolved-rule publication failure without partial published state, scoped manual release, explicit scheduled instant and existing race/idempotency behavior, no premature/category disclosure, and unchanged practice/D38/legacy contracts. Other notification-event classification, payload and delivery details retain their separate contracts.

<a id="visible-total-score-change-notification"></a>
## Notification for every actual visible total-score change — DECIDED

**Decision date/source:** 22 October 2026, the repository owner required participant notification for every actual change to a total score already available to that participant.

- Treat an actual correction to the already visible total score as notification-worthy, for both increases and decreases. No minimum delta or pass/fail/certificate-change condition is required. In particular, 17/20 pass becoming 18/20 pass is material even when certificate eligibility remains unchanged.
- Use the before/after score values the participant is entitled to receive under the existing score contract. A repeated command/event, new internal version with the same visible total, formatting-only change or hidden internal correction is not by itself a new visible total-score change. Do not invent a rounding threshold or suppress a real change because pass/fail remains the same.
- Preserve the existing R05 boundary: the outcome must already be available to the participant, and notification follows the durable correction/result transition. Failed or rolled-back corrections produce no successful-change notification; delivery failure does not undo the committed grade/result. Keep existing mandatory audit/outbox atomicity and idempotency contracts; this choice does not introduce external delivery inside the correction transaction.
- Associate notification intent with the committed result transition so repeated handling of the same correction does not create a new logical change notification. Do not claim exactly-once external delivery from that requirement. [Daily retries for the following seven days after a temporary email failure](#daily-score-correction-email-retries) are approved; deduplication transport, uncertain outcomes and remaining operational handling still need delivery contracts.
- Notification never grants access to hidden score categories, answers, keys, private correction details or another participant's result. Existing authorization, release, revocation and account-deletion boundaries still apply. This decision does not retain contact data in deleted-account identity records or grant a new ability to contact a former account holder.
- Initial result release and corrections while the total is still hidden are outside this particular rule. The already approved material pass/fail example remains intact. [Revocation of an issued certificate independently requires notification](#issued-certificate-revocation-notification), even without a total-score change; certificate issuance/replacement, ordinary expiry and other visible result-status changes follow the [approved first-stage batch](#notification-first-stage-batch). [Channels and email opt-in](#score-correction-notification-channels), [email with the new score and result link](#score-correction-email-content) and [consolidation of pending emails](#pending-score-correction-email-consolidation) are decided separately for score corrections; remaining payload/provider integration details require implementation evidence.

**Example:** Ivan already sees 17/20 and a pass result. An authorized correction commits 18/20 with pass and certificate eligibility unchanged; notification is required. A later correction to 16/20 also qualifies. Retrying the same committed correction does not create another logical notification, while correcting an unreleased score does not disclose it through this rule.

**Consumers:** #675 R05, #800 notifications, immutable correction/result consumers and the audit/outbox boundary. Verify increases and decreases with unchanged pass/fail, the existing threshold-crossing case, no-op/repeated/internal-only changes, hidden/unreleased outcomes, rollback, duplicate event processing and committed-result survival through delivery failure. Verify notification content/access does not bypass disclosure. The [first-stage notification choices are approved](#notification-first-stage-batch); payload/provider integration and shared retention remain preparation or separately scoped questions, not a claim of implemented notifications.

<a id="score-correction-notification-channels"></a>
## Score-correction notification channels — DECIDED

**Decision date/source:** 22 October 2026, the repository owner required in-app notifications and separately user-enabled email, with email off by default.

- For the approved visible total-score correction events, in-app notification is mandatory. Email is an additional channel, enabled only by the recipient's separate explicit choice; the default, including an absent preference, is off. A general platform email setting or an assignment creator's choice does not substitute for this opt-in.
- Turning email off does not suppress the in-app notification or change which committed score corrections qualify. [It cancels pending emails, and re-enabling does not restore them](#score-correction-email-opt-out-cancellation). Turning email on does not replace the in-app notification. This decision covers score-correction notifications, not authentication, security or other platform email categories.
- Preserve the durable-commit, audit/outbox, idempotency and disclosure boundaries above. Email delivery failure cannot undo the committed correction or remove the required in-app notification. [Use ordinary notification read state without a separate participant acknowledgement](#score-correction-notification-read-state). Mandatory in-app notification or provider acceptance does not prove that the participant has read it; operational delivery remains a separate contract.
- Existing account and current-access boundaries still apply. Email opt-in is not permission to reveal hidden results or retain contacts in deleted-account result identity records, and this decision creates no new delivery authority for deleted or otherwise ineligible accounts.
- [Email includes the new total score and a result link](#score-correction-email-content); [pending emails about the same result are consolidated](#pending-score-correction-email-consolidation) while in-app notices remain per change. [Temporary email failures receive daily retries for the following seven days, stopping on success](#daily-score-correction-email-retries); [a new correction extends the deadline without postponing the next retry](#score-correction-retry-deadline-extension). [Opt-out cancellation](#score-correction-email-opt-out-cancellation) is decided. [Initial manual sending authority belongs to platform operators with a dedicated scoped permission](#platform-operator-manual-email-authority). Other email/in-app payload details, preference/dispatch race handling, recipient resolution, terminal failure handling and operational follow-up still require their own contracts. [No historical email backfill is approved](#notification-first-stage-batch).

**Example:** Ivan's already visible score changes from 17/20 to 18/20. With the default settings he receives an in-app notification and no email. If he has separately enabled score-correction emails, both channels apply. Disabling email leaves the in-app notification requirement intact.

**Consumers:** #675 R05 and #800, notification preferences, in-app delivery and the email port/outbox consumer. Verify default/absent/off email preferences, explicit opt-in producing both channels, mandatory in-app notification independently of email preference, duplicate event handling and committed-result survival through email failure. Use email fakes/stubs; these documents do not activate new runtime behavior. Remaining payload and delivery contracts are in [R05](open-questions.md#oq-r05).

<a id="score-correction-email-content"></a>
## Score-correction email: new score and result link — DECIDED

**Decision date/source:** 22 October 2026, the repository owner chose to combine the new total score and a link to the result in the optional correction email.

- Include both the new total score and a link to the corresponding result. Use the existing score representation, for example 18/20; the old score is not required by this decision. Do not reduce the approved email to a neutral notice with no score.
- The score must come from the committed result version represented by the notification. The link opens the corresponding result under its existing access and release checks; it does not grant new access or bypass a later revocation. The result page may show a newer authorized correction than a previously delivered email.
- Keep mandatory in-app notification and the separate email opt-in, off by default. This choice does not release hidden scores, answers, explanations or private correction details, and does not authorize adding other result categories or contacts to retained identity records.
- An already delivered email contains a copy of the score that cannot be revoked through application access controls. This is an accepted consequence of the selected content, not a reason to remove the score. Current recipient/access handling before delivery remains a separate contract.
- [Pending emails are consolidated to the latest score](#pending-score-correction-email-consolidation), without merging in-app notifications or rewriting correction evidence; [daily retries after temporary failures use a seven-day period](#daily-score-correction-email-retries), [extended by a new correction](#score-correction-retry-deadline-extension). [Disabling email cancels pending work without restoration on re-enabling](#score-correction-email-opt-out-cancellation). [N1–N8](#notification-first-stage-batch) settle the first-stage event/access/failure choices; delivery ordering, payload mapping and concurrency need implementation evidence. No old/new score comparison is required.

**Example:** Ivan's visible result changes from 17/20 to 18/20. If he enabled these emails, the message says “Your result was updated. New score: 18/20” and includes a link to open the result. The in-app notification is still required. Later access revocation applies to the result page; it cannot erase the already delivered message.

**Consumers:** #675 R05 and #800, correction notification content and the result-read boundary. Verify the new score and corresponding link, correct committed result binding, unchanged opt-in/default behavior, existing access checks on link traversal and absence of unauthorized result details. Use email fakes/stubs. Remaining delivery contracts are in [R05](open-questions.md#oq-r05).

<a id="pending-score-correction-email-consolidation"></a>
## Pending score-correction emails: latest score, separate in-app notices — DECIDED

**Decision date/source:** 22 October 2026, the repository owner chose to consolidate emails not yet sent, send the latest score, and preserve an in-app notification for each actual change.

- Consolidate pending score-correction emails for the same recipient and result into one logical email containing the latest committed eligible total score and the corresponding result link. Keep recipients and different results/attempts separate; this is not a cross-result digest.
- Preserve an in-app notification for every actual committed visible score change, along with the immutable correction/result history and mandatory audit/outbox evidence. Email consolidation changes pending delivery work, not the underlying events or grades. Reprocessing the same correction does not create another logical in-app notification.
- Determine the latest score from authoritative result-version order, not event arrival order. A delayed older event must not replace a newer pending score, and concurrent corrections/dispatch must not lose a committed change. Bind the outgoing score to the committed result version represented by the consolidated email.
- Consolidation applies before handoff to the email provider; an already handed-off or delivered message cannot be assumed retractable or editable. A timeout with an unknown handoff outcome is not proof that the email remains unsent. The implementation must define this boundary, concurrency and uncertain-delivery handling without promising exactly-once email or controlling inbox arrival order.
- Preserve email opt-in, off by default, current access/release boundaries and mandatory in-app notification. Delivery failure does not undo a committed correction or remove its in-app notice. The separate [daily retry decision](#daily-score-correction-email-retries) defines the seven-day retry period after a temporary email failure; [new corrections extend its deadline without delaying the next retry](#score-correction-retry-deadline-extension). [One authorized manual attempt is allowed after automatic retries are exhausted](#single-manual-score-correction-email-attempt). Consolidation selects no extra waiting interval or periodic digest.

**Example:** Ivan's visible score changes 17/20 → 18/20 → 16/20 while both emails remain pending. The application retains two change notifications; the pending email is consolidated to “New score: 16/20” with a result link. If the 18/20 email was already handed off before the second correction, it cannot be merged away; the later change still requires its own eligible email delivery work.

**Consumers:** #675 R05 and #800, pending email delivery and in-app notification persistence. Verify two corrections producing one pending email with the latest score and two in-app notices; separate recipients/results; delayed older events, duplicate processing, correction/dispatch races, already handed-off messages and unknown provider outcomes. Preserve immutable result/audit evidence and transaction boundaries; use email fakes/stubs. Remaining implementation/validation work is in [R05](open-questions.md#oq-r05).

<a id="daily-score-correction-email-retries"></a>
## Temporary score-correction email failure: daily retries for seven days — DECIDED

**Decision date/source:** 22 October 2026, the repository owner approved retrying once per day for the following seven days after a temporary sending error, stopping after successful sending.

- After the initial temporary email failure, retry once per day over the following seven days: without a new actual correction, up to seven daily retries in addition to the initial failed sending attempt. Stop automatic retries when sending succeeds, the effective retry period is exhausted, or the work is [cancelled by email opt-out](#score-correction-email-opt-out-cancellation). A later failure or replay of the same delivery work does not start another seven-day period. [A new correction may extend the deadline](#score-correction-retry-deadline-extension), so seven is not a lifetime attempt cap across distinct corrections.
- Successful sending means confirmed acceptance by the email provider for that logical message, not proof of inbox delivery or reading. Persist that outcome so duplicate event handling or worker restart does not deliberately send the same successful message again. An ambiguous provider timeout is not proof of rejection; uncertain-outcome reconciliation and deduplication remain required before applying the known-failure path.
- Preserve the approved consolidation rule: for an eligible email still pending, send the latest committed score for the same recipient/result, with its result link. In-app notifications remain per actual correction. [A new correction extends the existing pending email's deadline to seven days from that correction without postponing the next retry or increasing its frequency](#score-correction-retry-deadline-extension); ordinary retry failure or event replay does not extend it.
- Keep retry state durable and coordinate competing workers under the daily cadence and stop-on-success boundary. This approval does not add rapid retries, catch-up bursts or multiple provider submissions hidden inside a daily retry. Scheduling/recovery implementation must preserve the approved limit and must not promise exactly-once external delivery.
- This rule concerns temporary sending failures of this optional email category. It does not change the initial-send trigger, other platform email policies, in-app notification requirements or release/access rules. [Disabling email cancels pending work and stops its retries](#score-correction-email-opt-out-cancellation), without restoration on re-enabling. [One authorized manual attempt after retry exhaustion](#single-manual-score-correction-email-attempt) does not start another automatic cycle and initially requires [a platform operator's dedicated scoped permission](#platform-operator-manual-email-authority). Committed corrections and their audit/outbox evidence survive email failure. Permanent-failure classification, later bounce handling, preference/dispatch races, recipient/access changes, other terminal delivery-state details and delivery-record retention remain separate contracts.

**Example:** Friday's first email submission fails temporarily. Daily retries follow over the next seven days. If a retry succeeds on Sunday, subsequent retries stop. If all seven daily retries fail and no new correction has extended the deadline, this retry cycle ends; the committed result and each in-app correction notification remain available under their existing access rules.

**Consumers:** #675 R05 and #800, durable email delivery scheduling and the email port. Verify daily scheduling and the seven-day bound without a new correction using an injected clock, stop after success, no reset on repeated failure/event replay, persistence across restart, competing workers, latest-score consolidation and unchanged in-app/result evidence. Use provider fakes/stubs; do not test against a real email service. Remaining delivery contracts are in [R05](open-questions.md#oq-r05).

<a id="score-correction-retry-deadline-extension"></a>
## New score correction extends the retry deadline, not the next retry — DECIDED

**Decision date/source:** 22 October 2026, the repository owner approved extending the pending email's retry deadline to seven days from a new correction, without postponing the next retry or changing the daily frequency.

- For an eligible new actual visible score correction consolidated into still-active pending email for the same recipient/result, extend the retry deadline to seven days from the correction's authoritative committed time. Preserve the next scheduled retry and the once-per-day cadence. Updating the score does not itself add an immediate extra sending attempt.
- Use immutable correction identity/version and its persisted time, not delayed event processing or worker restart time. A duplicate event, an older out-of-order event, unchanged visible score or another sending error must not extend the deadline or replace a newer pending score. Extension must not shorten an existing deadline.
- The pending delivery can consequently last more than seven days and perform more than seven daily retries across distinct actual corrections. Once new corrections stop, the remaining retries are bounded by the effective deadline; successful sending or opt-out cancellation still stops them. Do not impose the original seven-retry total as a cap that prevents the approved extension.
- Keep extension, latest-score selection and dispatch coordination consistent under concurrent workers/corrections. A newer correction must not be lost when completion of an older in-flight message is recorded. Preserve the distinction between pending, already handed-off and successfully sent work and the existing uncertain-outcome boundary.
- This rule extends active pending retry work. It does not replay previously sent messages or revive cancelled/expired work merely because an old event is processed again. [Opt-out cancels pending emails, and re-enabling does not restore them](#score-correction-email-opt-out-cancellation). [One explicit authorized manual attempt after automatic exhaustion](#single-manual-score-correction-email-attempt) is a separate action, not an automatic deadline extension. A genuinely new correction remains subject to the existing notification eligibility rules; preference/dispatch races and other terminal-state handling remain separate contracts.
- Preserve the committed result, immutable correction/audit history and one logical in-app notification per actual change. Only pending email delivery is consolidated and its deadline extended; access/release checks and email opt-in are unchanged.

**Example:** the initial temporary failure is on day zero, with a retry deadline on day seven. On day six the visible score changes from 18/20 to 16/20. The pending email now carries 16/20 and its deadline moves to day thirteen. The already scheduled next retry keeps its original time, followed by the same daily cadence until success or the effective deadline.

**Consumers:** #675 R05 and #800, durable pending delivery and correction-event processing. With an injected clock, verify the day-six extension, unchanged next retry, unchanged daily cadence, latest score, no seven-attempt lifetime cap across new corrections, stop on success, no extension on duplicate/older/no-op events or sending errors, delayed event timestamps, restart persistence and correction/dispatch races. Use email fakes/stubs and preserve separate in-app notifications. Remaining preference and delivery choices are in [R05](open-questions.md#oq-r05).

<a id="score-correction-email-opt-out-cancellation"></a>
## Disabling score-correction email cancels pending messages — DECIDED

**Decision date/source:** 22 October 2026, the repository owner required cancellation of pending emails when the user disables the channel, no restoration on re-enabling, and preservation of in-app notifications.

- Disabling this email category cancels the recipient's still-pending score-correction emails, including consolidated messages and work awaiting a daily retry. Stop subsequent submissions/retries for that cancelled work. This is cancellation, not suspension until the preference becomes enabled again.
- Re-enabling email does not restore cancelled messages, restart their retry periods or replay their old correction events. Preserve cancellation evidence across worker restarts, delayed/repeated event processing and a rapid off/on preference change; checking only the current enabled flag must not recreate cancelled delivery work.
- A genuinely new eligible correction after re-enabling can create new email work under the approved content, consolidation and retry contracts. It does not revive the cancelled message. [The first-stage refinement excludes historical email backfill](#notification-first-stage-batch), including changes while email was disabled.
- Keep each in-app notification and immutable correction/result/audit evidence. Cancelling email delivery neither hides the result nor deletes the notification history, alters a score or changes the participant's access rights. Do not infer physical deletion or a new retention period for delivery records from cancellation.
- Coordinate disabling, event processing and dispatch so pending work cannot bypass cancellation through a stale preference read or an already claimed retry job. Define and test the handoff boundary; already handed-off or delivered email cannot be assumed retractable. Unknown provider outcomes need reconciliation and must not be presented as confirmed non-delivery or trigger another submission of cancelled work.
- This decision is scoped to score-correction email. Other platform emails, mandatory in-app notifications, account-deletion identity/contact rules and result-release boundaries retain their existing contracts. [The approved manual attempt after automatic exhaustion](#single-manual-score-correction-email-attempt), initially limited to [authorized platform operators](#platform-operator-manual-email-authority), cannot restore opt-out-cancelled messages. Other delivery failures and recipient/access changes remain separate contracts.

**Example:** Monday's email about 18/20 is awaiting a retry. Ivan disables these emails on Tuesday and re-enables them on Wednesday without a new correction. Monday's email remains cancelled; its in-app notification remains available under the existing access rules. A later genuine correction to 16/20 can produce new eligible email work.

**Consumers:** #675 R05 and #800, notification preferences, durable pending email and dispatch. Verify cancellation of initial pending and retry work across the recipient's results; off/on before worker processing; restart, duplicate/delayed events and claimed-worker races; no restoration or retry-deadline restart; preservation of all in-app/result evidence; new eligible correction after re-enabling; and already handed-off/unknown outcomes. Use email fakes/stubs. Remaining implementation/validation work is in [R05](open-questions.md#oq-r05).

<a id="single-manual-score-correction-email-attempt"></a>
## One authorized manual email attempt after automatic retry exhaustion — DECIDED

**Decision date/source:** 22 October 2026, the repository owner allowed an authorized operator one manual attempt after automatic retries are exhausted, without starting a new retry cycle or restoring user-cancelled messages.

- Allow one manual sending attempt for the logical score-correction email whose automatic temporary-failure retries have exhausted their effective deadline. The allowance belongs to that exhausted delivery, not to each operator, command, browser click or day. A second operator or a different request identifier does not create another allowance.
- The manual attempt does not restart the daily retry schedule, extend the deadline or grant another manual attempt after failure. Record success, known failure or an uncertain outcome durably. Unknown provider acceptance requires reconciliation under the existing delivery contract, not another submission justified as an HTTP retry.
- Recheck the operator's explicit authority and applicable resource/organization scope, current recipient eligibility, email opt-in and access/release conditions. Resolve the latest eligible score and corresponding result link server-side. The sending permission does not itself grant permission to read scores, answers, contacts or other private result data. The initial population is [authorized platform operators with a dedicated permission within their assigned scope](#platform-operator-manual-email-authority).
- Do not restore opt-out-cancelled messages, including after re-enabling email. Already successful messages, active retry work, an in-flight manual attempt or an unresolved earlier sending outcome are not eligible for this exhausted-delivery action. Resolve concurrent newer notification work so the manual action cannot compete with or duplicate delivery already covering the same latest correction. This approval does not add manual replay for other permanent-failure classes.
- Claim the single manual allowance and persist mandatory audit/dispatch intent consistently with existing transaction and outbox contracts. Idempotent requests, competing operators and worker restarts must not produce additional provider submissions. Keep external email sending outside the correction transaction and preserve the existing provider-handoff boundary.
- Manual delivery does not mutate immutable grades, corrections or audit history and creates no new score-change event or duplicate in-app notification. A genuinely new eligible correction remains governed by the ordinary notification rules; replaying an old correction or copying delivery work must not bypass the one-attempt limit.

**Example:** automatic retries for Ivan's correction email end on day seven. After the email service recovers on day nine, an authorized operator can make one manual attempt with the latest eligible score and result link. Whether it succeeds or fails, no new automatic week starts. A second click/operator cannot send it again. If Ivan cancelled the email through opt-out, this action is unavailable even after he re-enables the channel.

**Consumers:** #675 R05 and #800, operator commands, durable delivery state, audit/outbox and email port. Verify exhausted-delivery success and failure, no restarted automatic cycle, repeated commands with the same and different keys, concurrent operators, restart/unknown outcomes, cancellation after off/on, opt-out/access/scope denial, active/already-successful work, latest authorized score and unchanged result/in-app evidence. Use email fakes/stubs. Permission mapping and remaining delivery contracts require the preparation recorded in [R05](open-questions.md#oq-r05).

<a id="platform-operator-manual-email-authority"></a>
## Initial manual email authority: platform operators with a dedicated scoped permission — DECIDED

**Decision date/source:** 22 October 2026, the repository owner restricted the initial manual sending permission to authorized platform operators, with a separate permission and within their assigned authority.

- In the initial implementation, grant this manual score-correction email action only to authorized platform operators through a dedicated permission under the existing permission model. Server-side authorization must check both the permission and the applicable resource/organization scope. Platform staff status alone is insufficient, and a grant does not imply unrestricted access across organizations.
- Organization representatives, teachers and quiz owners are not eligible for this action solely through those roles in the initial stage. Generic administrator status does not substitute for the specific permission. Use authoritative principal/grant/scope information; deny missing, revoked, ambiguous or out-of-scope authority rather than trusting client-supplied role or organization identifiers.
- The sending permission does not grant result-reading, answer-key, contact-reading, grading, release or permission-administration rights. Preserve current recipient eligibility, result access/release and email opt-in checks. Operator interfaces and responses must not reveal private message content or scores merely because the operator can trigger delivery.
- Preserve the single manual attempt per exhausted logical delivery, mandatory audit/idempotency, no new automatic retry cycle and the ban on restoring user-cancelled messages. Two authorized platform operators still share the same one-attempt allowance for that delivery.
- Exact permission identifiers, grant/scope representation, assignment workflow and API/UI mapping are implementation preparation within the existing authorization model. This decision does not automatically assign the permission to existing accounts or extend unrelated operator powers. Delegating this action to organization staff later requires its own decision.

**Example:** a school's correction email exhausts automatic retries. A platform operator with the dedicated permission covering that school's delivery may trigger the single manual attempt. A teacher, the school's administrator without that specific platform-operator authority, a platform operator without the permission, or an operator whose grant covers another school cannot do so. Triggering delivery does not itself reveal the pupil's score to the operator.

**Consumers:** #675 R05 and #800, scoped operator authorization, permission mapping, audit and manual dispatch. Verify an authorized in-scope platform operator; unauthenticated, missing/revoked-permission, organization-only and wrong-scope denial; untrusted client identity/scope values; response/data-disclosure boundaries; and shared one-attempt enforcement across authorized operators. Use provider fakes/stubs. The [first-stage N1–N8 choices are approved](#notification-first-stage-batch); remaining implementation evidence is in [R05](open-questions.md#oq-r05).

<a id="score-correction-notification-read-state"></a>
## Score-correction notices use ordinary read state, without separate acknowledgement — DECIDED

**Decision date/source:** 22 October 2026, the repository owner selected ordinary notifications with read status, without a separate “I have read this change” acknowledgement.

- Show an ordinary in-app notification for each actual eligible score correction and track its read/unread state. Do not require a separate acknowledgement button, acknowledgement command or participant confirmation before the corrected result takes effect.
- Keep notification creation, email-provider acceptance and in-app read state separate. Creating or sending a notice does not by itself mark it read, and read state is not a separate explicit statement of agreement with the correction. Exact ordinary UI read triggers and API mapping remain implementation preparation.
- Read state belongs to the recipient and the particular logical notification. Enforce authenticated recipient/access boundaries for state changes. Reading an earlier correction must not silently mark a later correction read; repeated processing of the same event must not create another notice or reset an existing notice's read state.
- Preserve one in-app notification per actual change even when pending emails are consolidated. Changing read state does not change scores, immutable correction history, certificate state, release rules or the approved email opt-in/retry/cancellation policy. No new email suppression, reminders or access restrictions are introduced merely because a notice is read or unread.
- This decision grants no new teacher/operator access to another user's notification/read state and creates no separate acknowledgement reporting or retention policy. Other visibility and delivery contracts continue to apply.

**Example:** Ivan's visible score changes from 18/20 to 16/20. He receives an ordinary in-app notification whose read status can be updated through the normal notification interaction; there is no additional “I have read this change” action. The correction is already effective independently of reading. A later correction creates its own notification and read state.

**Consumers:** #675 R05 and #800, in-app notification reads/state and correction delivery. Verify ordinary read-state transitions under recipient authorization, duplicate-event stability, separate state for later corrections, no read inference from email acceptance, no extra acknowledgement gate, unchanged email delivery rules and unchanged result/correction evidence. Use scoped tests and provider fakes where applicable. Remaining event classification and delivery contracts are in [R05](open-questions.md#oq-r05).

<a id="issued-certificate-revocation-notification"></a>
## Issued certificate revocation independently requires participant notification — DECIDED

**Decision date/source:** 22 October 2026, the repository owner made revocation of an already issued certificate a separate reason to notify its participant, even if the score does not change.

- Treat an actual committed revocation of an already issued certificate as independently notification-worthy. A change to the total score, pass/fail or another visible result field is not required. An unchanged score must not suppress the revocation event.
- Preserve A26's authorized certificate lifecycle and immutable certificate/result history. This decision adds no revocation authority, eligibility rule or new cause for revocation. Revocation takes effect under its existing domain contract, independently of notification delivery or participant reading; delivery failure cannot undo it.
- Associate notification intent with the particular certificate and committed revocation transition under existing mandatory audit/outbox and transaction contracts. A rolled-back/failed revocation creates no successful-revocation notice; duplicate commands/events or observing an already revoked certificate are not new revocations. Do not promise exactly-once external delivery.
- If one operation changes both the visible score and certificate validity, preserve both notification-worthy facts. [Keep score-correction and certificate-revocation notifications separate](#separate-score-and-certificate-revocation-notices); the revocation must not disappear through score-only filtering, consolidation or deduplication.
- Notification remains subject to recipient, access, release and privacy boundaries. It grants no access to hidden scores, answers, private correction reasons or other participants' data, and does not expand A26's minimal public verification response. Account deletion alone still does not revoke certificates; this event rule neither restores a deleted account nor authorizes retaining contacts or contacting a former account holder.
- This choice covers actual revocation of an issued certificate. Initial issuance, scheduled expiry and SUPERSEDED/replacement transitions remain separate event-classification questions. [Revocation channels are decided separately](#certificate-revocation-notification-channels): mandatory in-app notice and an independent email opt-in, off by default. [Separate score/revocation notifications are decided](#separate-score-and-certificate-revocation-notices). [Revocation-email retry/cancellation/manual-attempt rules are also decided](#certificate-revocation-email-delivery). [Required revocation content is decided](#certificate-revocation-notification-content). [Predefined reasons are decided](#predefined-certificate-revocation-reasons); [unavailable-reason fallback is decided](#unavailable-certificate-revocation-reason), and [separate later clarification is decided](#certificate-revocation-reason-clarification), and [pending original cancellation is decided](#pending-revocation-email-replaced-by-clarification), and [no resending during unknown acceptance is decided](#unknown-notification-email-outcome), while ordinary read-state UI/API mapping remains preparation; do not broaden an existing score-correction opt-in.

**Example:** Ivan's historical result remains 18/20, but an authorized result invalidation revokes the certificate based on it. The unchanged score produces no score-change event; the certificate revocation nevertheless requires participant notification under the applicable recipient boundaries. Reprocessing the same revocation does not create a second logical revocation event.

**Consumers:** #675 R05/A26, #800 and the certificate lifecycle/notification boundary. Verify revocation with unchanged score, simultaneous score change and revocation, duplicate/no-op handling, rollback, delivery failure without certificate reactivation, privacy/recipient boundaries and unchanged account-deletion behavior. Preserve immutable evidence; use notification/email fakes. [Certificate-revocation channels are decided](#certificate-revocation-notification-channels); remaining contracts are in [R05](open-questions.md#oq-r05).

<a id="certificate-revocation-notification-channels"></a>
## Certificate revocation uses mandatory in-app notices and a separate email opt-in — DECIDED

**Decision date/source:** 22 October 2026, the repository owner selected mandatory in-app notifications for issued-certificate revocations and a separate user-controlled email preference, off by default.

- An eligible committed revocation requires an in-app notification regardless of either email preference. Email is an additional channel and never substitutes for the required in-app notice.
- Send revocation email only with the recipient's explicit opt-in for certificate-revocation emails. A missing preference is off; an enabled score-correction or general email preference is not consent for this category.
- Keep the two category preferences independent. Enabling or disabling certificate-revocation email does not change score-correction email settings, and changing score-correction email settings does not change the revocation setting. Neither preference suppresses required in-app notices.
- Preserve the approved revocation event, certificate lifecycle, immutable evidence, recipient/access/privacy and account-deletion boundaries. Email failure cannot reverse revocation or remove the required in-app notice. The preference grants no additional result access or permission to retain contacts for deleted accounts.
- This decision does not classify initial issuance, expiry or supersession as revocation events. [Separate score/revocation notifications are decided](#separate-score-and-certificate-revocation-notices). [Revocation-email retries, pending-work cancellation and one manual attempt are decided](#certificate-revocation-email-delivery), without score-driven deadline extension. [Required revocation content is decided](#certificate-revocation-notification-content); [predefined reasons are decided](#predefined-certificate-revocation-reasons), and [unavailable-reason fallback is decided](#unavailable-certificate-revocation-reason), and [separate later clarification is decided](#certificate-revocation-reason-clarification), and [pending original cancellation is decided](#pending-revocation-email-replaced-by-clarification), and [no resending during unknown acceptance is decided](#unknown-notification-email-outcome), while [the approved first-stage batch excludes backfill](#notification-first-stage-batch) and ordinary read-state integration remains preparation.

**Example:** Ivan enables revocation emails and leaves score-correction emails off. An eligible 17/20 to 18/20 correction requires an in-app notice without score-correction email. A later certificate revocation requires an in-app notice and also email under the separate enabled preference. With both preferences off, both event categories still require in-app notices.

**Consumers:** #675 R05 and #800, category preferences and notification dispatch. Verify all four combinations of score/revocation preferences, absent-preference default, no inherited opt-in, recipient authorization and unchanged domain state on delivery failure. Use provider fakes. [Separate score/revocation notifications are decided](#separate-score-and-certificate-revocation-notices); remaining delivery contracts are in [R05](open-questions.md#oq-r05).

<a id="separate-score-and-certificate-revocation-notices"></a>
## Score corrections and certificate revocations keep separate notifications — DECIDED

**Decision date/source:** 22 October 2026, the repository owner selected separate notifications for score changes and issued-certificate revocations, respecting their independent email preferences.

- When one committed correction both changes an already visible total score and revokes an issued certificate, create two distinct logical in-app notifications: one for the score correction and one for the certificate revocation. Do not combine them into one notification or suppress either fact because both share an originating operation.
- Evaluate email eligibility independently by category. With both preferences enabled, the correction produces separate logical score-correction and revocation emails; with only one enabled, only that category's email is eligible; with neither enabled, no email is eligible. Both required in-app notifications remain in all four cases.
- Preserve the existing consolidation of pending score-correction emails for the same recipient/result. This does not authorize combining them with revocation emails, replacing a revocation notice with a newer score or deduplicating across the two categories. Separate logical emails do not mean one score email per intermediate correction when the approved score consolidation applies.
- Keep delivery identity and outcomes distinct: successful delivery or repeated processing of one category cannot consume or suppress the other category's notification. Replaying the same committed events creates no additional logical notices. No external exactly-once guarantee is introduced.
- Preserve immutable result/certificate/audit evidence, durable notification intent, recipient/access/privacy boundaries and domain effectiveness independently of delivery. This decision changes neither revocation authority nor certificate validity rules. [Revocation-email retries, cancellation and one manual attempt are decided](#certificate-revocation-email-delivery). [Required revocation content is decided](#certificate-revocation-notification-content); [predefined reasons are decided](#predefined-certificate-revocation-reasons), and [unavailable-reason fallback is decided](#unavailable-certificate-revocation-reason), and [separate later clarification is decided](#certificate-revocation-reason-clarification), and [pending original cancellation is decided](#pending-revocation-email-replaced-by-clarification), and [no resending during unknown acceptance is decided](#unknown-notification-email-outcome), while [N1–N8 are approved](#notification-first-stage-batch) and ordinary read-state integration remains preparation.

**Example:** Ivan's visible result is corrected from 18/20 to 12/20 and the certificate is revoked. With both email preferences enabled, he receives two in-app notices and two separate emails, subject to the existing score-email consolidation contract. With only revocation email enabled, he still receives both in-app notices and only the revocation email. A later score correction cannot overwrite the revocation notice.

**Consumers:** #675 R05/A26 and #800, event classification, notification identity and dispatch. Verify simultaneous score change/revocation with all four preference combinations, distinct-event versus duplicate-event handling, score-only pending consolidation, independent delivery outcomes and rollback without successful-change notices. Use provider fakes. Remaining delivery questions are in [R05](open-questions.md#oq-r05).

<a id="certificate-revocation-email-delivery"></a>
## Certificate-revocation email reuses bounded retries, cancellation and one manual attempt — DECIDED

**Decision date/source:** 22 October 2026, the repository owner approved the same retry, opt-out cancellation and single-manual-attempt scheme for certificate-revocation emails, explicitly without deadline extension from score changes.

- Apply the [daily temporary-failure retry contract](#daily-score-correction-email-retries) to the separate logical revocation email: after its initial temporary sending failure, retry once per day over the following seven days, up to seven daily retries in addition to the initial attempt. Stop on confirmed successful sending, period exhaustion or revocation-email opt-out cancellation. No rapid retries, catch-up bursts or hidden extra provider submissions are added.
- Keep this delivery's retry deadline independent of score corrections. A new score correction, repeated sending failure, duplicate revocation event, worker restart or delayed processing cannot extend or restart the period. The score-email deadline-extension rule remains scoped to score email; a newer score cannot replace the revocation message.
- Successful sending means confirmed provider acceptance, not inbox delivery or reading. Persist delivery outcomes and coordinate competing workers. An unknown provider outcome is not a confirmed temporary failure and requires reconciliation before further sending; external exactly-once delivery is not promised.
- Apply the [pending-work cancellation contract](#score-correction-email-opt-out-cancellation) using the certificate-revocation preference: disabling it cancels pending initial/retry emails in this category; re-enabling does not restore cancelled messages or restart their periods. Preserve cancellation across off/on transitions, duplicate events, restarts and claimed-worker races. Already handed-off email cannot be assumed retractable. Neither category's preference cancels or enables the other category's work.
- After automatic temporary-failure retries are exhausted, allow [one manual attempt](#single-manual-score-correction-email-attempt) per logical revocation delivery, shared across operators and requests. Success, failure or repeated commands grant no further attempt or new automatic cycle. Require an [authorized platform operator's dedicated permission within scope](#platform-operator-manual-email-authority), current recipient eligibility, revocation-email opt-in and applicable access/release checks. No automatic permission grants or new access to private message content are implied.
- The manual action cannot restore user-cancelled messages or replay successful, active or unresolved in-flight deliveries. It does not add manual sending for permanent-failure classes. Persist the allowance, audit and dispatch intent consistently; keep external sending outside the domain transaction. Reuse the safeguards of the referenced delivery contracts without importing score-specific payload, consolidation or deadline extension.
- Preserve mandatory in-app notices, immutable certificate/result/audit history, separate category identities and recipient/privacy/account-deletion boundaries. Delivery failure never restores certificate validity. [Required revocation content is decided](#certificate-revocation-notification-content). [Predefined reasons are decided](#predefined-certificate-revocation-reasons). [Unavailable-reason fallback is decided](#unavailable-certificate-revocation-reason). [Separate later clarification is decided](#certificate-revocation-reason-clarification). [Pending original cancellation is decided](#pending-revocation-email-replaced-by-clarification). [Unknown acceptance blocks resending until clarified](#unknown-notification-email-outcome). [The first-stage batch](#notification-first-stage-batch) ends permanently failed deliveries, excludes historical backfill and cancels unsent mail on access loss without restoration. Ordinary read-state integration is preparation and retention belongs to the shared R03 data-class matrix.

**Example:** Ivan's revocation email fails temporarily on day zero. Daily retries run over the next seven days. A score correction on day six leaves this revocation email's deadline at day seven, even if a separate score email receives its own extension. If retries exhaust, an authorized operator may make one manual attempt without starting another cycle. If Ivan instead disables revocation email, its pending message is cancelled and cannot be restored by re-enabling or manual sending.

**Consumers:** #675 R05/A26 and #800, durable email dispatch, preference cancellation and operator commands. Verify with an injected clock and provider fakes: seven-day daily bound, stop on success, no score-driven extension, duplicate/restart stability, category-isolated cancellation including off/on and claimed-worker races, shared one-manual-attempt limit, authority/scope negatives, unknown outcomes and unchanged in-app/certificate evidence. Remaining contracts are in [R05](open-questions.md#oq-r05).

<a id="certificate-revocation-notification-content"></a>
## Certificate-revocation notices include an identifier, revocation fact, participant reason and result link — DECIDED

**Decision date/source:** 22 October 2026, the repository owner approved the certificate identifier, revocation fact, a concise explanation intended for the participant and a link to the result, excluding internal comments.

- Include these four elements in both the required in-app revocation notice and the separately opted-in revocation email: the affected certificate identifier, the fact that it was revoked, a concise participant-facing reason and a link to its associated result. Do not omit the explanation merely because the score did not change. When the actual reason wording is unavailable, use only the [explicitly approved fallback](#unavailable-certificate-revocation-reason); otherwise keep the applicable predefined reason.
- The reason must be intended and authorized for disclosure to that participant. Exclude internal operator/audit comments, private investigation or correction details, hidden scores/answer keys and other participants' data. Internal commentary is not a ready-made notification payload; this approval does not authorize copying or automatically summarizing it into the participant message.
- Associate the certificate identifier, revocation fact, reason and result link with the same committed revocation. Delayed delivery, retries or a later score correction must not substitute another certificate, an unrelated reason or another participant's result. Preserve immutable certificate/result/audit evidence; this content choice does not add new revocation grounds or authority.
- The result link uses the normal current authorization, release and availability checks; it does not create a new public capability, restore revoked access or release hidden result categories. A26's public certificate verification remains minimal and does not expose the participant-facing reason or private result through this decision.
- Preserve separate score-correction and revocation messages, independent email preferences, mandatory in-app delivery and approved retry/cancellation/manual-attempt rules. Content requirements do not make committed revocation depend on email success or participant reading. The approved score-email payload remains unchanged.
- Required content and [predefined wording without free text](#predefined-certificate-revocation-reasons) and [the unavailable-reason exception](#unavailable-certificate-revocation-reason) and [separate later clarification](#certificate-revocation-reason-clarification) and [pending original cancellation](#pending-revocation-email-replaced-by-clarification) and [no resending during unknown acceptance](#unknown-notification-email-outcome) are decided; historical mapping evidence and ordinary read-state integration remain preparation, with the [N1–N8 choices approved](#notification-first-stage-batch). Do not invent a reason or use internal comments as a fallback. No new editing, retroactive backfill or disclosure policy is selected here.

**Example:** the in-app notice and enabled email say “Certificate #123 was revoked: after recalculation, the result no longer meets the issuance requirements,” with a link to the associated result. The recipient sees a concise explanation; the internal correction comment is excluded. Opening the link rechecks current access, and public certificate verification still returns only its approved minimal validity information.

**Consumers:** #675 R05/A26 and #800, revocation notification projection/rendering and delivery. Verify all four required elements in both channels, correct certificate/result association, unchanged-score revocation, exclusion of internal comments and hidden/cross-participant data, retry identity stability, result-link access checks, unchanged public verification and separate score-email content. Use provider fakes. [Predefined reasons are decided](#predefined-certificate-revocation-reasons); [unavailable-reason fallback is decided](#unavailable-certificate-revocation-reason), and [separate later clarification is decided](#certificate-revocation-reason-clarification), and [pending original cancellation is decided](#pending-revocation-email-replaced-by-clarification), and [no resending during unknown acceptance is decided](#unknown-notification-email-outcome), with the [N1–N8 choices approved](#notification-first-stage-batch) and implementation preparation in [R05](open-questions.md#oq-r05).

<a id="predefined-certificate-revocation-reasons"></a>
## Initial participant-facing revocation reasons use predefined wording only — DECIDED

**Decision date/source:** 22 October 2026, the repository owner selected only predefined participant-facing revocation reasons for the initial phase, without free text.

- Render the participant-facing reason in both the in-app notice and revocation email from predefined wording corresponding to a supported, verified revocation ground. Automatic revocations use the applicable mapping from their actual cause; authorized human correction/revocation actions use the applicable supported reason.
- Do not provide a free-text participant explanation, optional prose supplement or per-event generated narrative in this phase. A template parameter or client-supplied label must not become a way to insert arbitrary text. Resolve supported reasons and their applicability server-side rather than trusting an arbitrary submitted reason/text.
- Internal correction/audit comments retain their own existing contracts and access restrictions; they are not notification wording. Do not copy, summarize or interpolate them into a participant reason. The predefined wording must still respect the approved privacy/disclosure boundaries.
- A reason mapping explains an already authorized domain action; it grants no new ground or permission to revoke. Someone allowed only to retry an email cannot choose a new revocation reason. Keep the reason associated with the actual committed revocation, with existing immutable evidence and delivery identity preserved.
- Preserve the approved certificate identifier, revocation fact and result link alongside the predefined reason; separate score/revocation notices, independent email preferences, delivery rules and minimal public certificate verification remain intact. No participant-facing free-text exception is selected for unusual cases.
- Prepare the supported reason catalog and verified mappings for current and historical events. For an eligible valid committed revocation with missing/unsupported reason wording, use the [approved unavailable-reason text without holding notification](#unavailable-certificate-revocation-reason). Do not guess a reason, select an unrelated standard phrase or extract internal commentary. The exception does not alter certificate validity; [later verified reason availability requires separate clarification](#certificate-revocation-reason-clarification).

**Example:** a valid recalculation causes loss of certificate eligibility. Its supported reason renders “After recalculation, the result no longer meets the issuance requirements” in both channels. An internal comment about the correction does not appear, and no employee-written participant supplement is added. A different actual cause must not be labelled as recalculation merely because that template exists.

**Consumers:** #675 R05/A26 and #800, reason mapping and notification rendering. Verify supported automatic/human-action mappings, truthful cause-to-wording correspondence, exclusion of free text/internal comments/arbitrary labels, reason applicability and permission boundaries, channel consistency and preserved event identity. Cover missing/unsupported mappings with the [approved fallback](#unavailable-certificate-revocation-reason); use provider fakes. Remaining contracts are in [R05](open-questions.md#oq-r05).

<a id="unavailable-certificate-revocation-reason"></a>
## Notify a valid committed revocation without waiting for unavailable reason wording — DECIDED

**Decision date/source:** 22 October 2026, the repository owner approved prompt notification of a confirmed revocation with the prepared text “Причина отзыва сейчас недоступна”, the certificate identifier and result link when the reason wording is unavailable.

- For an eligible notification of a valid committed revocation whose actual reason cannot currently be rendered using supported predefined wording, do not hold the notice merely to resolve that wording. Include the affected certificate identifier, explicit revocation fact, the exact prepared participant text “Причина отзыва сейчас недоступна” and the associated result link in the in-app notice and separately opted-in email.
- This is the approved narrow exception to requiring the actual participant-facing reason. Use a known applicable predefined reason when available; do not replace it with the unavailable-reason text for convenience. Do not guess an explanation, select an unrelated reason or copy internal comments. The unavailable-reason text describes the presentation limitation and is not a new domain revocation ground.
- A confirmed authorized revocation and eligible recipient remain prerequisites. Missing authority, an unverified certificate/result association or a failed/rolled-back revocation cannot be converted into a successful-revocation notice by using the fallback. Preserve immutable certificate/result/audit evidence and the actual stored cause; unavailable wording does not rewrite that cause or restore certificate validity.
- “Prompt” means no additional hold for reason preparation. Preserve durable notification intent, asynchronous email handoff, independent email opt-in, recipient/access/privacy boundaries, idempotency and approved retries/cancellation/manual-attempt limits. This decision adds no delivery-time guarantee or faster retry cadence. The result link retains current access/release checks; public verification remains minimal without the reason.
- [Later verified reason availability requires a separate in-app clarification and eligible email while preserving the original message](#certificate-revocation-reason-clarification). [Cancel an original email with confirmed provider non-acceptance in favor of the full clarification](#pending-revocation-email-replaced-by-clarification), preserving its content and history. These choices select no automatic historical backfill, new cause-resolution authority or resolution deadline.

**Example:** a confirmed older revocation is eligible for notification, but its stored cause has no supported wording mapping. The participant receives “Сертификат №123 отозван. Причина отзыва сейчас недоступна” with the result link through the approved channels, without waiting for the mapping to be repaired. The system does not label the event as a recalculation without evidence.

**Consumers:** #675 R05/A26 and #800, reason mapping, notification projection and delivery. Verify available versus unavailable wording in both channels, exact fallback text plus certificate/fact/link, no reason-based hold, correct event association, no internal-text fallback, denial for invalid/unverified events and unchanged delivery/access/public-verification contracts. Use provider fakes. [Separate later clarification is decided](#certificate-revocation-reason-clarification); [pending original cancellation is decided](#pending-revocation-email-replaced-by-clarification), and [no resending during unknown acceptance is decided](#unknown-notification-email-outcome), with the [N1–N8 choices approved](#notification-first-stage-batch) and implementation preparation in [R05](open-questions.md#oq-r05).

<a id="certificate-revocation-reason-clarification"></a>
## A newly available revocation reason requires a separate clarification notice — DECIDED

**Decision date/source:** 22 October 2026, the repository owner selected a separate in-app notification and email when revocation email is enabled once the previously unavailable reason becomes available, preserving the original message.

- A genuine transition from unavailable wording to a verified applicable predefined reason after an unavailable-reason notice requires a distinct in-app clarification notice. Make the verified explanation available on the authorized result view. This completes the explanation of the existing revocation; it is not another revocation or a score/certificate-validity change.
- Preserve the original notification's content, history and existing read state. Do not replace the unavailable-reason message, delete it or reuse it as the new clarification. Preserve immutable certificate/result/audit evidence and the relationship between the original event and its clarification.
- Send a separate clarification email when the certificate-revocation email preference is currently enabled and the recipient remains eligible. Use this existing category's independent opt-in; score-email settings do not control it. With revocation email off, retain the required in-app clarification without sending the email.
- Apply the [approved revocation-email delivery scheme](#certificate-revocation-email-delivery) to the distinct logical clarification delivery: daily retries for seven days after its initial temporary failure, cancellation on category opt-out without restoration on re-enabling, and one manual attempt after automatic exhaustion by an authorized platform operator with the dedicated in-scope permission. Do not restart or extend the original email's period, restore cancelled original work or reuse its manual allowance. Score changes do not extend clarification delivery's period.
- Associate the clarification with the same certificate, result and verified reason evidence. Use the approved identifier, revocation fact, predefined participant-facing reason and result link; exclude internal/free-text commentary and retain current access/release/privacy boundaries. Public verification stays minimal. Permission to send an email does not grant authority to establish or change the reason.
- Record and handle the actual clarification transition idempotently under existing durable audit/notification contracts. Replayed events, duplicate mapping jobs or ordinary rerendering of an already available reason must not create new logical notices or new retry/manual allowances. A rolled-back/unverified clarification creates no successful clarification notice. Later changes to an already known reason retain their own scope.
- Separate clarification and preservation of the original message are decided. [Cancel an original email whose provider non-acceptance is established and send the complete clarification](#pending-revocation-email-replaced-by-clarification), preserving both in-app notices and delivery history. Already accepted original email remains sent; unknown acceptance requires reconciliation. [Later corrections of a published reason use existing scoped correction/revocation authority](#notification-first-stage-batch). Evidence mapping, ordinary read-state integration and shared retention retain their scopes.

**Example:** on Monday Ivan receives the unavailable-reason notice and his enabled email is successfully sent. On Tuesday a verified mapping identifies loss of eligibility after recalculation. The result view can show that reason; Ivan receives a new in-app clarification and, if revocation email is still enabled, a separate email. Monday's message remains intact. Processing Tuesday's clarification again creates no additional logical notification.

**Consumers:** #675 R05/A26 and #800, verified reason resolution, result projection and clarification delivery. Verify the unavailable-to-verified transition, preserved original content/read state, new in-app notice with email on/off, category independence, current access/scope checks, duplicate/rollback handling, distinct bounded delivery state without restoring original work and unchanged certificate validity/public verification. Use provider fakes and an injected clock for delivery checks. [Pending original cancellation is decided](#pending-revocation-email-replaced-by-clarification); [no resending during unknown acceptance is decided](#unknown-notification-email-outcome), with the [N1–N8 choices approved](#notification-first-stage-batch).

<a id="pending-revocation-email-replaced-by-clarification"></a>
## Cancel an unaccepted original revocation email and send the full clarification — DECIDED

**Decision date/source:** 22 October 2026, the repository owner selected cancellation of the original email when the provider has not accepted it, sending the full clarification instead while preserving both in-app notifications and delivery history.

- When a genuine verified reason clarification exists for the same recipient, certificate and original revocation, cancel further sending of the original unavailable-reason email if it is still pending and provider non-acceptance is established. This covers an unsubmitted initial email and retry work after a confirmed temporary rejection; a merely absent success record is insufficient evidence when handoff may have occurred.
- Send the separate complete clarification email under its existing eligibility and delivery rules. Include the certificate identifier, revocation fact, verified predefined participant reason and result link, so the recipient does not need the cancelled original email to understand the event. Retain the independent revocation-email opt-in and current recipient/access/release checks.
- Preserve both in-app notifications, their content/read state, the original email content and delivery history, and immutable revocation/clarification evidence. Record cancellation of the original pending work without rewriting its payload or deleting its history. Cancel its future initial/retry submissions; cancelled original work is not eligible for the exhausted-delivery manual-send action.
- Coordinate cancellation with dispatch and durable clarification intent. A previously claimed worker, stale state, restart, duplicate clarification or delayed original event must not revive the cancelled send or create another logical clarification email. Preserve the distinction between cancellation because clarification is available and user opt-out, without adding a retention or restoration policy.
- Provider acceptance already confirmed means the original cannot be recalled or classified as cancelled-before-acceptance; preserve its real outcome and send the separate eligible clarification. Unknown or unresolved in-flight acceptance is not confirmed non-acceptance. Reconcile that outcome and coordinate handoff before applying this cancellation rule; never report that an already accepted message was retracted.
- The clarification keeps its own approved seven-day temporary-failure retry scheme, category opt-out cancellation and one scoped manual attempt after automatic exhaustion. This is a new genuine clarification event, not a way to restart the original delivery's deadline or allowance. Do not restore user-cancelled original work or merge score-correction emails with certificate emails.
- This decision adds no waiting interval, new reason wording, revocation ground or participant access. [An outcome that remains unknown after available checks blocks automatic and manual resending until clarified](#unknown-notification-email-outcome); unresolved acceptance must not be relabelled as failure or success.

**Example:** Monday's unavailable-reason email is rejected temporarily and waits for retry. On Tuesday, before any provider acceptance, a verified reason becomes available. The original pending send is cancelled, its record and both in-app notices remain, and the full clarification email is sent if the recipient is still eligible and opted in. If Monday's email had already been accepted, its sent record remains and Tuesday's clarification is a separate email.

**Consumers:** #675 R05/A26 and #800, pending dispatch, reason clarification and durable cancellation. Verify unsubmitted/rejected originals, confirmed-accepted and unknown handoff cases, claimed-worker races, restart/replay stability, full clarification content, preserved in-app/message/delivery history, no revival/manual resend of cancelled originals and unchanged clarification limits and access checks. Use provider fakes and an injected clock. [Unknown acceptance handling is decided](#unknown-notification-email-outcome); the [N1–N8 choices are approved](#notification-first-stage-batch), with provider integration evidence in [R05](open-questions.md#oq-r05).

<a id="unknown-notification-email-outcome"></a>
## An email with unresolved provider acceptance is not sent again until clarified — DECIDED

**Decision date/source:** 22 October 2026, the repository owner prohibited sending the email again while its outcome remains unknown after checks, preserving the in-app notification.

- For score-correction, certificate-revocation and reason-clarification email, persist an explicit unknown outcome when available reconciliation cannot establish provider acceptance. Do not submit that same logical message again automatically or manually until the outcome is clarified. A retry timer, worker restart, different request identifier or different sender/provider must not bypass this boundary.
- Keep the in-app notification and immutable result/certificate/audit evidence under their existing access rules. Unknown email acceptance is neither confirmed success nor known temporary failure; it must not alter grades, certificate validity or notification read state. The boundary concerns the uncertain delivery, not suppression of independently eligible new notification events.
- Status lookups and authoritative provider evidence may clarify the original attempt without sending another email. Confirmed acceptance records the actual success and stops repeat sending. Confirmed non-acceptance returns the particular attempt/message to its applicable existing handling, including current opt-in/access, cancellation, clarification replacement and original retry/manual limits. Clarification of the outcome does not itself restart a seven-day period or restore cancelled work.
- Retain original attempt timestamps, represented event/version and consumed allowances. A late response for an older message must not consume or overwrite newer distinct work. If opt-out or another approved cancellation occurred while the result was unknown, late evidence records the real outcome but grants no renewed sending permission. A consumed manual-attempt allowance is not recreated by resolving uncertainty.
- Preserve the approved cancellation of an original unavailable-reason email only when provider non-acceptance is established. Unknown acceptance cannot be used as evidence that the original was cancelled before handoff, nor can already accepted email be recalled. No external exactly-once promise is added.
- This choice does not change authentication/security email, create a new operator permission, promise a resolution deadline or select a retention period. Provider status mapping, durable evidence and race-safe reconciliation are implementation preparation. The remaining first-stage N1–N8 choices are [approved](#notification-first-stage-batch); implementation/readiness and the approved Q12 retention class mapping remain in R05/R03.

**Example:** the response to Ivan's email submission is lost and provider checks cannot establish acceptance. Its outcome stays unknown; neither the next daily job nor an operator resends it. Ivan's in-app notice remains. If authoritative evidence later confirms acceptance, record success; if it confirms rejection, apply the existing eligibility, cancellation and retry limits without starting a fresh period merely because the check completed later.

**Consumers:** #675 R05 and #800, email port, durable dispatch and reconciliation. Verify unresolved outcomes across automatic/manual paths and restarts, late success/rejection, opt-out during uncertainty, event/version association, no reset of consumed allowances or deadlines, independent new events and unchanged in-app/domain state. Use provider fakes and an injected clock; no real email submissions are needed.

<a id="notification-first-stage-batch"></a>
## Remaining first-stage result/certificate notification choices — DECIDED

**Decision date/source:** 22 October 2026, the repository owner selected option A for all eight proposed notification choices (N1–N8).

| ID | Approved outcome |
|---|---|
| N1 | Notify in-app when a result first becomes available and when a certificate is actually issued or replaced. Keep distinct genuine result/certificate events; a replacement notice may identify the old/new pair. Add no new email category initially. An actual revocation still has its separately approved notice. |
| N2 | Ordinary certificate expiry updates the visible validity state without a separate expiry notification in the first stage. No expiry email or advance reminder is introduced. |
| N3 | Notify in-app of actual participant-visible result validity/pass-fail changes even when the total score is unchanged. Add no new email category; hidden/internal-only and formatting changes are not notification events. |
| N4 | A factually wrong published revocation reason may be corrected only by actors already explicitly authorized for the relevant correction/revocation within the same resource scope. Create a new audited reason version and separate in-app clarification plus eligible revocation-category email under the existing scheme. Preserve original content/history and use predefined wording. Manual-email authority alone is insufficient. Deterministic rendering or typo-only template changes do not create a new material reason event. |
| N5 | A confirmed permanent email failure/bounce ends that delivery with its real failure status. Preserve the in-app notice and user preferences; no additional automatic or manual resend route is introduced for this failure class. The separately approved one manual attempt after exhausted temporary-failure retries remains scoped to that class. A timeout is not proof of permanent failure. |
| N6 | Loss of current access cancels unsent result-notification email. Restored access alone does not restore it. Enforce eligibility at dispatch, preserve access-filtered in-app history and real handoff outcomes, and never claim that accepted email was recalled. This does not reopen opt-out cancellation. |
| N7 | Enabling email applies to genuinely new eligible events only; no historical backfill or separate user-requested email-copy feature initially. It never restores cancelled deliveries. |
| N8 | Keep inspectable delivery state under existing scoped operator authority and existing diagnostics. Add no separate incident workflow, daily operator digest or response-time promise in the first stage; no new resend authority follows from inspection. |

**Example:** Anna sees her newly released result and issued certificate in the application. A later revocation uses the already approved independent notice and email preference. If she enables that email preference only after the revocation, no historical email is sent. A confirmed nonexistent mailbox ends an eligible delivery without daily retries, while its in-app notice remains. Unknown acceptance instead follows the separately approved no-resend-until-clarified rule.

**Compatibility and verification:** these decisions concern the new mechanism and do not activate it or change reachable legacy API/training contracts. Preserve recipient/access/release filtering, immutable evidence, ordinary read state, category separation and existing durable commit/idempotency rules. Verify real events versus replays/no-ops, all relevant preference combinations, reason-correction scope negatives, permanent versus temporary/unknown outcomes, cancellation across access loss/restoration, and absence of backfill. [Q12 subsequently selects the shared notification retention periods](#quiz-certificate-batch-approved); R03 class/cleanup mapping and R05 delivery implementation/readiness remain required.

<a id="quiz-certificate-batch-approved"></a>
## Quiz/certificate batch Q01–Q26 — APPROVED OUTCOMES AND SCOPED REMAINDERS

**Decision date/source:** 22 October 2026, the owner approved Q01–Q26, including the subsequent explicit selection “13А, 18А, 23А”. Refinements to Q05, Q08, Q19 and Q23 remain applicable. Q13 archives tags without detaching existing bindings; Q18 permits incomplete drafts but requires full publication/start sufficiency; Q23 initially limits informed risk retakes to a preconfigured finite deadline. The subsequent [Q27–Q33 follow-up](#quiz-certificate-followup-approved) resolves no-result handling and adds the certificate-finality gate; concrete integration remains preparation. The former proposed latest-result default for Q23 is superseded by the owner's best-result default.

| ID | Approved outcome |
|---|---|
| Q01 | Existing authorized exact-image bindings in pre-existing drafts survive ordinary removal from the author's material library and may be published. New selection/copy requires an available authorized asset; restoration checks current rights. Existing immutable publications/attempts remain unchanged. |
| Q02 | A temporary image outage during an active attempt does not automatically change clocks. Show an honest unavailable-image state. An organizer with the appropriate scoped authority may compensate a verified platform fault through an eligible active-attempt extension or a separate authorized new-attempt allowance. No automatic absolute-assignment extension, response rewrite or reopening of a finalized attempt. Client-reported failure alone is not authority. |
| Q03 | Capture the assignment participant name/designation and stable participant identifier at attempt start, without contacts. Later authorized identity corrections are versioned; a corrected certificate replaces its predecessor with history retained. Do not invent historical identity or mutate accepted answers. |
| Q04 | A creator manages their own assignment and may appoint/remove assignment managers with an explicit scoped delegation permission, within their own delegable authority. Quiz ownership alone does not manage all assignments using that quiz or cross organization boundaries. |
| Q05 | Assignment transfer offers an explicit choice to retain the former owner's access, without retaining ownership-derived access by default. Independent valid grants remain separate. The new owner can inspect who retains access and its sources; see the transfer refinement below. |
| Q06 | Support separate scoped emergency cancellation of one active attempt or the whole assignment, with reason, confirmation and audit. Whole-assignment cancellation stops new starts and cancels affected active attempts. Show cancellation rather than failure; completed results/certificates are not automatically revoked. No automatic refund of a committed start's allowance. |
| Q07 | Permit deletion of selected personal training history or all of the user's personal training history without deleting the account. An active selected training attempt is explicitly ended first. Preserve formal results, other users' evidence and shared content; retain the existing separately scoped erasure/hold boundaries. |
| Q08 | Temporary holds against scheduled cleanup require a platform-operator permission, with scope, reason, end time and audited creation/renewal/release. Ordinary cleanup resumes after the hold ends if no other hold applies. Support the same authority within an isolated on-premises or organization-dedicated installation; see the deployment refinement below. This does not create an exception to approved account-deletion outcomes. |
| Q09 | Initially organizations cannot customize retention periods. Use the approved scoped class periods; separately authorized holds remain available. No retroactive duration change and no change to initial personal-practice retention. |
| Q10 | Closing an organization archives its assignments and prevents new starts while preserving records/verification under existing retention and current access rules. A certificate does not lose validity merely because its organization closed. Former administration is not perpetual authority; closure does not publish private history or grant export. |
| Q11 | Do not initially enable automatic physical cleanup of ordinarily removed, unreferenced image assets. Referenced drafts/revisions/attempts/results and holds remain protected. This is separate from account/contact erasure and exceptional content withdrawal. |
| Q12 | In-app notification history follows the related result/certificate lifetime; technical delivery traces are retained for 90 days after delivery completion. Keep minimal cancellation/deduplication/unknown-outcome facts while required for safe handling, separately from detailed logs. Deleted-account contacts are not retained, and mandatory audit retains its separate class. Class mapping and deletion dependencies must be verified before cleanup. |
| Q13 | Archive a tag by removing it from new selection, preserving existing question bindings, including authorized drafts, immutable revisions and historical topic/report evidence. Do not delete questions/attempts or bulk relabel content; existing published quizzes continue to work. Rename/merge is a different operation. |
| Q14 | Initially a topic tag has one author-provided display name, without localized alternatives. Stable identity, historical meaning and reporting do not depend on UI language. |
| Q15 | Group tag-catalog mutation requires separate catalog-management authority. Current authorized members can use available tags without thereby receiving catalog editing rights. Leaving the group removes corresponding current authority; historical versions and other authors' quiz permissions remain unchanged. |
| Q16 | Resolve multiple valid EXTRA_TIME_25/50/100 grants to the greatest increase, never add them. Round the computed duration up to a whole second. Capture the resolved pre-start grant; active attempts keep their snapshot. For 30 minutes with +25% and +50%, use 45 minutes. |
| Q17 | The earlier absolute assignment close still caps extra time. Permit starting with an explicit warning about the actual shorter time; no automatic extension of the assignment. With 25 minutes left and 45 nominal minutes, the participant may start with 25. |
| Q18 | Permit incomplete Adaptive drafts. Publication of an executable configuration must prove sufficient distinct eligible questions for every supported selection path to its normal stopping bound; revalidate applicable participant-specific dynamic eligibility before start, with no partial attempt/allowance on denial. Author-configured reserve levels and their preference order apply only after genuine requested-level depletion. Preserve the immutable bank/policy, other eligibility rules and D25; see the full contract below. |
| Q19 | The Live host controls team allocation and also has a random-allocation action before roster lock. Default two teams, from two to the participant count within the overall 500-person bound, at least one member per team and everyone allocated before start. Persist the chosen allocation; the host may inspect/edit it before lock. No random reshuffle on reconnect or after lock. Team visibility remains A41. |
| Q20 | In individual Live, a new late participant joins from the next round, without replay or score/time advantage for missed rounds. Restoring an existing membership is reconnect, not late admission. Locked team rosters do not expand mid-game. |
| Q21 | Disconnect alone keeps the participant in the round's waiting set. A committed voluntary departure or authorized host removal excludes that member. When no eligible answers are outstanding, including when every eligible member has left, the host may explicitly close the round early. Audited force-close remains available and historical responses are retained. |
| Q22 | For equal-score Live ranking, aggregate server-measured time for correct answers plus the full persisted effective duration of other rounds. A fast wrong answer does not reduce this time measure. Preserve A43/R11 score → time → earlier-completion ordering and no speed bonus to points. **Owner refinement, 7 December 2026 (#656):** for an incorrect or eligible unanswered round, use the full window fixed at opening, including when the host closes the round early. |
| Q23 | Default report/result selection is the best eligible comparable result. A policy may offer an informed risk retake whose new valid result becomes definitive even when lower, with explicit pre-start consent. Initially require a preconfigured finite deadline disclosed before consent/start; page closure does not cancel the commitment, and ordinary completion/expiry rules apply. Preserve all evidence; subsequent Q28 resolves verified no-result handling and Q29 requires examination finality before certificate issuance. |
| Q24 | Teachers with dedicated current exact-scope authority may see participant-level released name/designation, status and result summaries without raw answers. Aggregate k=5 suppression does not itself grant individual access or raw-answer export. |
| Q25 | Permit bounded CSV export of authorized aggregates with a separate export permission, the same filtering and k=5/complementary-cell protections. No individual rows or raw answers. Prepare the bound and query evidence before activation. |
| Q26 | Develop the new capabilities in Learning. The later [clean-start clarification](#learning-clean-start) confirms no quizzes/questions currently use repetitions, so no SM-2 import or mandatory legacy compatibility adapter is required. Ordinary quiz/API/training behavior remains protected. |

**Compatibility and verification:** these are target contracts, not runtime activation evidence. Preserve existing API/training behavior until compatible activation. Verify permission/resource negatives, immutable snapshots, idempotency/transaction effects, retention dependencies, current access on reports/exports, and the stated participant/author outcomes. New service boundaries and isolated-deployment support remain subject to the repository's interface/port conventions; no new vendor or topology is selected.

<a id="assignment-transfer-access-choice"></a>
### Transfer with an explicit retained-access choice — DECIDED

- Offer the transferring authorized actor an explicit choice of retained access for the former owner; leaving it unselected removes access derived solely from ownership. Do not revoke independent valid grants merely because ownership changed.
- The new owner can inspect current effective access to the transferred assignment: principals/groups, permitted scope and source such as ownership, explicit delegation or inherited organization authority. Display any applicable public/participation access rule without exposing bearer secrets or pretending anonymous visitors are enumerable identities.
- A retained permission is an explicit scoped grant within the transferring actor's authority, not hidden perpetual ownership or an automatic cross-organization grant. Current membership/resource boundaries still apply. The access view does not grant the owner power to revoke authority they do not control.
- Record transfer and the selected access effects consistently with the required audit evidence; existing quiz/assignment identities and historical attempts remain intact.

**Example:** Ivan transfers an assignment to Maria and explicitly retains editing access. Maria sees Ivan and that grant in the access view. If Ivan does not select retention, his ownership-derived access ends; an independently valid organization grant, if any, remains visible with its source.

<a id="isolated-deployment-operator-boundary"></a>
### Organization-isolated deployments and local platform operators — DIRECTION DECIDED, PREPARATION

The architecture must support on-premises and organization-dedicated virtual deployments in which the organization's data remains isolated. Such an installation can have its own platform operator. Platform-operator authority is scoped to the deployment/trust boundary and applicable resources; it is not inherently tied to a central SaaS vendor account. An organization administrator in the shared service is not automatically a platform operator.

- Carry the boundary through authentication/permission resolution, persistence, images/documents, queues and scheduled jobs, caches/search/projections, notification state, audit/logs/metrics, exports and backups. A tenant identifier alone does not establish dedicated-environment isolation.
- External-system ports, deployment configuration and runtime identity must allow organization-specific storage/services/operator identities without mandatory movement of organization data into a shared control plane. Do not inherit central credentials, operator grants or default cross-deployment exports implicitly.
- All operator capabilities, including hold management and the already approved manual-email capability, still require their dedicated permission and correct scope. One installation's operator cannot operate another organization's environment through this refinement.
- The deployment manifest, provisioning and identity bootstrap, storage/key topology, backup/restore and operator lifecycle need explicit engineering design and isolation tests. This direction selects neither a vendor nor a compulsory database-per-tenant strategy for the existing shared deployment.

**Example:** a school runs QuizMaker in its own virtual infrastructure. Its assigned local operator can place an authorized hold on its examination evidence; the school's storage, audit and backups remain in that environment. The role does not grant access to another school or the shared service.

<a id="best-result-and-risk-retake"></a>
### Best result by default; explicit informed risk retakes — CORE AND FINITE DEADLINE DECIDED

- For the new report/result-selection policy, the default is BEST_VALID among eligible comparable released valid results. A selected result is a projection/reference; no older attempt or result is overwritten or deleted.
- A saved policy may authorize a risk retake: before starting, the participant is explicitly told that the new result will replace the selected result even if lower and gives informed consent. Show the current selected result and the consequence; a generic “improve result” button without that explanation is insufficient. Bind consent to the applicable policy and start operation, not a later choice after seeing the score.
- With 80% selected, ordinary best-result mode keeps 80% after a valid 40% attempt. Under an authorized explicitly accepted risk retake, the new valid 40% becomes the selected definitive result; the old 80% remains in history and cannot win again merely through a generic MAX query.
- “Definitive” does not itself grant or prohibit further attempts; the existing attempt-limit/retake policy remains authoritative. Corrections, invalidation and disclosure still follow their own contracts. The subsequent [Q29 invariant](#certificate-after-examination-finality) prevents certificate issuance while examination continuation remains possible; do not treat ordinary retaking as correction of the issuing result.
- **Finite deadline decided, 22 October 2026, Q23А:** initially allow a risk retake only with an explicit preconfigured finite ending time/deadline, known before consent and start. Closing the page does not cancel the attempt, commitment or server clock. At the saved deadline, apply ordinary completion/expiry and grading of eligible saved answers; pending-confirmation proposals remain unanswered. An authorized ordinary earlier submission likewise produces the committed new result. There is no after-grade choice of which result to retain, new hidden timeout, default duration or change to untimed free practice.
- **No-result handling now decided in Q28:** after verified terminal technical/organizer cancellation without a trustworthy new result, return to the previously selected still-valid eligible result in its current corrected state, not an arbitrary older maximum. Unresolved outcomes stay unresolved; ordinary expiry with a valid grade honors the risk commitment. No automatic allowance refund. Q27 specifies technical cancellation for confirmed irrecoverable ungradable attempts; Q29 gates certificate issuance on examination finality.

**Example:** the participant sees “Your current result is 80%. The new result becomes final even if lower; this attempt ends at 15:00” and confirms before starting. Closing the page at 14:50 does not escape the commitment: at 15:00 ordinary expiry grades the eligible saved answers and the resulting valid score becomes selected under the saved disclosure rules. A verified cancellation without any trustworthy new result follows Q28 and can restore the prior valid eligible selection; it never invents zero.

<a id="adaptive-bank-sufficiency-direction"></a>
### Adaptive sufficiency and author-authorized lower/higher levels — PREVENTION AND CONFIRMED IRRECOVERABLE OUTCOME DECIDED

The [#685 decision record](adaptive-execution.md#decision-record) maps D25, D26,
R15, Q18 and Q27 to publication, start, progression, recovery and disclosure.

**Decision date/source:** 22 October 2026, Q18 refinement followed by explicit “18А”: the owner approved incomplete draft saving, publication/start sufficiency and explicitly configured lower/higher-level reserves. Predictable shortage is prevented before execution, not selected as an ordinary successful or failed terminal outcome.

- Permit incomplete drafts so an author can build the bank gradually. Before publication of an executable Adaptive configuration, prove sufficient distinct eligible supply for every supported selection path up to its normal stopping bound. A deliberately understocked configuration cannot rely on early mastery or ordinary “ran out” completion. Report useful bounded diagnostics naming the insufficient permitted level/topic/reserve.
- The author explicitly configures permitted lower/higher reserve levels and their preference order. Capture them in the immutable policy/content context and use them only after genuine depletion of eligible questions at the requested level. No global distance, direction or ordering default is selected; do not assume adjacent levels only. This narrowly refines R15's older blanket difficulty-fallback prohibition without broadening topic, permission, unrelated bank, repeat/unseen or other applicable exclusions, or changing grading weights.
- Preserve D25's current-attempt evidence, minimum five, maximum twenty and 80% mastery rule. Reaching five does not prove enough supply: a non-mastering valid path may need twenty eligible distinct items. Mutable later publication cannot silently supply an older active attempt.
- Before start, additionally revalidate applicable participant-specific dynamic eligibility. An insufficient start produces no partial attempt or allowance consumption. Do not add prior cross-quiz/Learning selection inputs excluded by D25. The bounded reproducible proof/admission algorithm and fixtures are engineering preparation: prove the approved invariant rather than assuming a total count suffices or requiring an arbitrary exhaustive implementation.
- A stored-image outage, corrupt/missing revision or defect is not ordinary content depletion and cannot manufacture a pass, switch to unrelated questions or be proven impossible merely by authoring validation. Preserve evidence and fail closed under existing integrity rules. Q27 now defines technical cancellation after authorized confirmation of irrecoverability; unknown/recoverable cases and exact repair commands retain their separate evidence gates. No automatic allowance refund follows.

**Example:** an author saves two questions today and continues tomorrow. A bank later contains twenty questions in total but only two at a reachable level/topic: publication still requires a sufficiency fix. An explicitly configured lower/higher reserve can resolve it only if every supported selection path can reach its normal stop. A participant never starts a predictably understocked assessment; a later publication does not supply replacement questions to an active attempt.

<a id="quiz-certificate-followup-approved"></a>
## Quiz/certificate follow-up Q27–Q33 — APPROVED

**Decision date/source:** 22 October 2026, the owner selected 27А, 28А, 30А, 31А, 32А and 33А, and replaced the premise of Q29: a certificate cannot be issued while the participant can still continue the examination. These are target contracts; implementation/activation evidence remains separate.

| ID | Approved outcome |
|---|---|
| Q27 | After authorized confirmation that an active attempt's original form/required material is irrecoverable and no trustworthy assessment result can be produced, terminate it as a technical cancellation without a grade. Preserve saved evidence. A new attempt requires a separate authorized action; do not automatically refund the committed-start allowance. Temporary media unavailability remains Q02; uncertainty remains quarantined until resolved. Finished results/certificates are not automatically invalidated. |
| Q28 | If a risk retake terminates without a trustworthy new result because of a verified fault or authorized organizer cancellation, select the previously selected result again only if still valid and eligible, using its current corrected state. Do not search for an arbitrary historical maximum or resurrect an invalid result. No automatic allowance refund. Page closure, ordinary expiry/valid grading and unresolved commit outcomes do not qualify. |
| Q29 | Certificate-bearing examinations require finite configured submission/attempt bounds and a finite attempt allowance, default one attempt. Default issuance is immediate after an eligible successful final outcome; explicit result-release or certificate-release conditions may defer it until a configured date/deadline or responsible-person approval. Multiple attempts may share a finite window measured from the first start. Q42 requires creator-configurable completion modes; Q43 combines configured mandatory release conditions; Q44 preserves eligible improvement attempts while issuance waits for the submission deadline. Preserve examination finality and do not revoke merely for ordinary continuation. |
| Q30 | Initially manual quarantine review/authorized repair requires a platform operator with a dedicated permission in the correct deployment/resource scope, including a local operator in an isolated installation. Do not grant it implicitly to teachers or organization administrators. Only approved commands derived from retained facts, with receipts/audit; no rewriting accepted responses or guessing history. Q41 subsequently approves three automatic recovery classes; exact command mapping, thresholds and quarantine resumption still need preparation. |
| Q31 | Initially no manual exemptions from the applicable capability-exchange limits. This approves the absence of an exception route, not a change to any existing API limit. Current quiz search is 120/min per IP; current share-link operations use 60/min per operation and IP+token. Future R06 specifies 30/min trusted IP plus 5/min capability digest. See the verified rate inventory in the preparation evidence. |
| Q32 | The Live random-allocation action balances team counts with a maximum difference of one, randomly assigning everyone to nonempty teams. Do not use ability/grades/profile data. The host can inspect/edit before lock; persisted allocation remains unchanged after lock/reconnect. Ten participants/two teams gives 5+5; eleven gives 6+5. |
| Q33 | Report separately, with explicit denominators, success among completed participants, completion among assigned participants, and success among assigned participants. For 100 assigned, 60 completed and 45 passed: 75%, 60%, 45%. Preserve one eligible selected result per participant, comparability, release/current access and k=5/complementary-cell protection. Q45–Q47 refine technical cancellation, historical membership and partial release. Invalid/incomparable-result and zero-denominator mapping still needs preparation; no new individual access is granted. |

<a id="certificate-after-examination-finality"></a>
### Bounded certificate examinations and configurable completion — DECIDED; IMPLEMENTATION PREPARATION

**Owner refinement, 22 October 2026:** a certificate-bearing test always has configured finite submission/attempt bounds and a finite number of permitted attempts. The default allowance is **one attempt**. On an eligible successful outcome, the default is **immediate certificate issuance**. No numerical duration is selected by this refinement. These target defaults must be represented explicitly in the saved configuration; they do not silently replace the existing formal-release contract or legacy training behavior.

Keep three concepts separate: the participant's opportunity to complete the examination, release of their result, and release of their certificate. With one attempt, result availability may be deferred until the configured deadline or responsible-person approval. With multiple attempts, a finite submission window may run from the first attempt's start; a later attempt does not restart that same first-start window. Certificate conditions may require immediate issuance after success, approval, or reaching a separately configured certificate-release date/deadline. A later certificate-release date does not extend permission to answer. Approval is a release/issuance gate, not approval of the otherwise deferred manual-grading feature.

**Examples:** (1) one attempt, successful eligible result released immediately: issue the certificate immediately; (2) one attempt, result release after Friday's deadline or an authorized approval: show the applicable pending state and do not disclose or certify an unreleased result; (3) three attempts within seven days of the first start, with certificate release on a separately configured date: subsequent starts do not reset the seven-day window. The seven-day value is illustrative, not a default.

The earlier finality invariant remains: do not issue provisionally and later revoke merely because the participant uses ordinary continuation in the same examination. The new immediate-success option means an unused numerical allowance alone must not be interpreted as a requirement to wait until the submission deadline.

**Q42 clarification, 22 October 2026:** support the discussed completion modes and configure the intended mode when creating the certificate-bearing quiz, captured in its versioned execution/assignment policy. This is not a global choice of automatic completion for every multi-attempt examination. Support automatic finalization on an eligible success, closing remaining opportunities, and a learner-choice mode offering finalization/issuance versus continued improvement within the saved limits. In learner-choice mode, continuing does not issue a provisional certificate; the approved best-result/risk-retake rules remain. Show the configured consequence before start. The existing one-attempt/immediate-success default remains; no additional global default for ambiguous multi-attempt configurations is inferred.

**Q43/Q44 approved:** configured mandatory certificate conditions compose with AND: finality, eligible released result and each configured approval/date condition must all hold. Approval on Thursday with release not before Friday issues no earlier than Friday; approval only on Monday delays issuance until Monday. When issuance is deferred until after the submission deadline, a passing score alone does not consume or close otherwise eligible improvement opportunities: the participant can continue under the saved completion mode, allowance, window and result-selection rule. A delayed certificate is not itself a reason to stop attempts. Finality and release checks remain atomic with applicable command/version guards; approval for an old result cannot silently approve a different issuing result.

**Engineering preparation:** identify the examination/assignment scope, immutable window/allowance and release-condition configuration, persisted finality evidence, and concurrency with in-flight/new starts, extension, extra-attempt grants, result corrections, approval of a specific result version and issuance retries. Unlimited attempts or an unbounded completion window are not valid executable certificate-examination configurations. Future reopening/extra-attempt rules cannot silently invalidate an already issued valid certificate. Do not introduce a new default duration, automatic approval deadline, certificate-linked revocation option or public identity disclosure.

Existing A26 correction/revocation/supersession addresses a genuinely corrected or invalidated issuing result; it is not ordinary continuation after a successful exam. Preserve the previously approved independent certificate notification rules. [Preparation evidence](open-questions.md#preparation-evidence) distinguishes this future certificate gate from the currently implemented legacy attempt lifecycle.

<a id="preparation-batch-approved"></a>
## P1–P5 follow-up Q34–Q54 — APPROVED

**Decision date/source:** 22 October 2026. The owner approved A for Q34–Q54 with explicit refinements: Q39's target is approved but current implementation must be checked; Q40 is quizzes only, with no chats or conversational clarifications; Q42 supports the discussed modes configured at certificate-quiz creation, rather than selecting one universal mode. These clauses record product direction; code, issue readiness and activation remain separate.

| ID | Approved outcome |
|---|---|
| Q34 | Mandatory access evidence covers viewing another person's personal result, report export and operator investigation of protected evidence. Own-result viewing, privacy-safe aggregate viewing and public certificate verification do not require a mandatory event for every view. If required local evidence cannot be persisted, deny the consequential sensitive access; the exempt views may continue if their ordinary dependencies and authorization permit. External audit-export failure alone does not block them or undo a committed action. No new viewing permission or proof of human reading is implied. |
| Q35 | Quarantine an audit event that cannot be exported, preserve the authoritative original and visible export gap, and continue exporting later events. Do not present incomplete export as complete or discard the failed event. Q55 selects manual export-retry authority; Q58/Q59 subsequently select retry timing, alerting and manual-export availability bounded by source retention. |
| Q36 | After an authorized exceptional restriction on material display, hide the prohibited part of a completed review and explicitly mark it unavailable while retaining other currently permitted parts. Apply the restriction to every affected representation; remaining text/answers may be shown only if independently permitted. Do not automatically change grades/certificates. Q57 selects restriction authority and Q63/Q66 select grounds/lifting. Q64/Q65 govern admissible physical-erasure controls/backups; active-attempt handling and ordinary library-removal rules retain their separate contracts. |
| Q37 | For account deletion with historically unclassified records, execute unambiguously authorized parts, retain disputed records for classification and honestly report incomplete progress. Do not guess training purpose, delete protected formal/shared evidence, retain the entire account indiscriminately or falsely report complete erasure. Classification and backup/restore execution still need their own evidence. Q71 subsequently selects a 24-hour working-storage deletion target for the authorized scope, without an additional cancellation grace period; disputed classification does not become permission to erase. |
| Q38 | Authorized reuse of another author's question creates an independently editable copy with provenance and authorized retained material bindings. Source corrections do not silently alter the copy; published revisions and attempts remain immutable. Source-view access alone is not copy authority. Independent question ownership, permission mapping, orphan handling and migration of existing shared references remain implementation preparation. |
| Q39 | Linking a new external identity to an existing account requires proof of access to that existing account and an explicit linking action. Email equality alone is not authority to merge/link accounts. Preserve established identities and existing valid login methods while preparing the approved change. Current source/test evidence below shows this target is not yet implemented by the inspected linking path. |
| Q40 | Initial product scope is quizzes only. Do not add a standalone AI chat, an in-quiz conversational assistant or conversational clarification/follow-up flows. Non-conversational ingestion and generation needed to create quizzes remain in scope. This is stronger than merely keeping an AI chat inside the quiz UI. Existing utility endpoints require a separate compatibility/exposure inventory before an implementation changes their availability; this documentation update does not disable them. |
| Q41 | Permit automatic deterministic recovery of (1) derived views from committed facts, (2) provably due attempt expiry through the existing authoritative command, and (3) result release when the saved conditions are proved satisfied. Retain command identity/version checks, mandatory audit and transaction/idempotency boundaries. Missing or contradictory facts, unknown commits and uncertain authority stay quarantined; never invent answers or grades. Manual review retains Q30's scoped operator authority. |
| Q42 | Support creator-configurable certificate-examination completion modes, including automatic finalization on eligible success and an explicit learner choice to finalize or continue improving. Configure at certificate-quiz creation and capture the versioned mode for execution. No provisional certificate while choosing to continue; no universal automatic-success rule for all multi-attempt exams. See the bounded certificate contract above. |
| Q43 | Permit multiple mandatory certificate conditions together; all must hold. For example, approval plus a not-before release date means the later satisfied condition determines eligibility, in addition to finality and an eligible released result. Do not introduce an arbitrary OR/rules engine or an automatic approval timeout. |
| Q44 | In a configuration with certificate release after the submission deadline, preserve otherwise eligible attempts to improve a passing result within the configured completion mode, remaining allowance and window. Release delay alone does not close attempts. Preserve BEST_VALID and explicitly consented risk-retake selection; issuing waits for finality and all configured release conditions. |
| Q45 | A technically cancelled participant with no valid eligible result remains in the assigned denominator, is not counted as completed with a result or failed, and is shown in a separate cancellation category. With 100 assigned, 20 technical cancellations, 60 completed and 45 passed: completion 60%, success among assigned 45%, success among completed 75%. A retained eligible prior result under Q28 is evaluated normally rather than erased by the cancelled retake. |
| Q46 | Historical report periods use the recorded assignment/roster history for that period. A later membership removal/transfer does not rewrite old denominators or improve old completion percentages. Current membership may be a separate explicitly labelled slice. All reads retain current authorization and privacy limits; historical membership is not perpetual access. |
| Q47 | Permit interim success statistics over eligible released results with an explicit coverage/partial-result label. For 40 released out of 60 completed and 30 successful released results, show 75% among the released subset, not an unlabeled final success rate for all 60. Hidden grades are excluded; even coverage/status facts require disclosure authority and k=5/complementary protection. |
| Q48 | Initially reject aggregate CSV requests exceeding measured supported bounds and ask for narrower period/filters; do not silently truncate or return a partial file as complete. Background large-export jobs are deferred. Q68 subsequently selects the initial 10,000-row/10-MiB target; capacity, query cancellation and resource behavior require verification. Existing aggregate-only and separate export authority remain. |
| Q49 | Select 90% desired retention for the first FSRS-6 configuration to validate. This is a target recall probability for scheduling, not a demonstrated learner outcome or assessment pass threshold. [Q91](#fsrs-transcription-implementation-selection) subsequently pins artifact/weights; evaluate workload/accuracy before activation; do not silently adopt other library defaults. |
| Q50 | For the first new-Learning configuration to validate, use learning steps of 1 and 10 minutes and a 10-minute relearning step after forgetting. Bind exact rating/state transitions to the validated pinned scheduler. Learners need not keep the page open waiting; overdue return behavior requires reproducible fixtures. Existing legacy repetition is unchanged. |
| Q51 | Group new Learning daily activity/workload by the calendar day in the profile's configured timezone. Preserve authoritative instants and existing scheduled deadlines; neither a device-location change nor viewing a report silently reschedules work. Timezone provenance/change/DST handling needs deterministic mapping and tests. |
| Q52 | Initially disable additional scheduling fuzz/jitter in the configuration to validate. Equal calculated due dates may remain grouped. Any later load-spreading behavior requires its own approved version/range and reproducibility evidence; do not randomly shift stored dates on reads. |
| Q53 | Initially use one pinned shared parameter configuration with individual history/state/schedules. Do not fit a separate parameter vector per learner in the first stage. Different ratings already produce different personal schedules; no cross-user state sharing is implied. |
| Q54 | Do not import legacy repetition history into new Learning in the first stage. New Learning begins clean state through an explicit user action; the later clean-start clarification removes the requirement to preserve unused repetition adapters. No silent reset, automatic migration, guessed FSRS state or double advancement of a single review event. A future optional verified import is separately scoped. |

<a id="operational-and-result-followup-approved"></a>
## Q55–Q57 — APPROVED

**Decision date/source:** 22 October 2026. The repository owner selected **55A, 56A, 57A**. These decisions refine R08, risk-result selection and exceptional material-display restrictions; implementation and activation evidence remain separate.

| ID | Approved outcome |
|---|---|
| Q55 | Manual retry of audit export is restricted to a platform operator with a dedicated permission and the applicable installation/organization scope, including an operator of an isolated installation. Organization-administrator status, manual-repair authority and manual-email permission do not grant this operation. Retry transfers existing evidence; it does not repeat the original grade change or other domain action. Q58/Q59 separately select automatic retry timing, alerting and retention-bounded manual recovery. |
| Q56 | If a selected risk-retake result has already been released and is later invalidated for a confirmed technical reason, restore the previously selected result only if it remains valid and eligible, using its current corrected state. Preserve the released retake, invalidation and selection history. Do not choose an arbitrary historical maximum, invent a grade or automatically refund/grant another attempt. An ordinary valid lower retake remains definitive. |
| Q57 | An exceptional prohibition on displaying already published material requires a platform operator with a dedicated permission, a recorded reason and authority within the applicable installation/organization scope. An isolated installation may have its own operator. Teacher or organization-administrator status alone is insufficient. Enforce the restriction on affected historical/current representations under Q36 without rewriting immutable revisions. This grants display-restriction authority; Q64 separately requires physical-erasure permission and safeguards, and Q65 governs authorized backup erasure. |

<a id="manual-audit-export-authority"></a>
### Q55 — Manual audit-export authority

**Example:** a teacher changes Masha's score from 70 to 80. The grade change and its audit event commit locally, but the organization's external journal is unavailable. Masha still sees 80 under the normal release rules. An authorized operator can later retry transferring that existing event; no second grade correction occurs. An organization administrator without the separate operator permission requests operator assistance.

Bind the dedicated permission to concrete commands and current resource/deployment authority. Record manual attempts and outcomes without exposing the protected payload through permission errors. Q30 repair and the manual-email decisions remain separate grants. [Q58/Q59](#audit-export-first-stage-configuration) now select audit-export retries, alerting and retention-bounded manual recovery; mapping and validation remain in [R08](open-questions.md#oq-r08).

<a id="late-technical-risk-invalidation"></a>
### Q56 — Later technical invalidation of a released risk retake

**Example:** Masha's selected score is 80. She accepts a risk retake, receives 60, and 60 is released as definitive. A later confirmed technical fault invalidates that retake; the first result remains valid and eligible. Restore 80 and preserve why 60 ceased to be authoritative. If the retake remains valid, its lower score stays definitive. Q28 already covers verified cancellation without a trustworthy new result; Q56 adds the later-invalidation case after release.

Restoration uses selection provenance and the prior result's current valid corrected version, not a MAX query or a stale cached score. Preserve release/current-access checks, mandatory score-change notifications and A26 certificate correction/revocation/replacement conditions; restoring a selection does not silently reactivate an old certificate. Concurrent correction, invalidation, selection and issuance need version/idempotency fixtures. Unknown commit outcomes, nontechnical invalidation and an absent/invalid/ineligible predecessor are not permission to apply this restoration by analogy or invent a result.

<a id="exceptional-material-display-authority"></a>
### Q57 — Exceptional restriction of published material

**Example:** a teacher accidentally uploads an image containing pupils' telephone numbers. Ordinary library removal preserves historical bindings, so it cannot serve as a global display prohibition. The teacher reports the problem; an operator with the dedicated scoped permission records the reason and restricts display in affected published quizzes and old reviews. Q36 keeps independently permitted review content visible with an explicit marker for the restricted part. An isolated school's operator can act within that installation; authority does not extend to unrelated installations or organizations.

The prohibition must cover affected representations and delivery paths; hiding only the library entry is insufficient. Immutable content/evidence remains intact and scores/certificates do not change merely because display is restricted. Active-attempt handling retains its separate integrity/cancellation contracts. [Q63–Q66](#exceptional-material-and-backup-lifecycle) now select initial restriction grounds, lifting, separate physical-erasure controls and the backup-erasure boundary. [Q69–Q71](#historical-original-erasure-approved) subsequently define exceptional historical-original erasure eligibility, hold-conflict resolution and the working-storage deletion target. Their implementation requires concrete case evidence; Q57 alone neither grants arbitrary deletion nor broadens operator access to unrelated content.

<a id="operational-values-and-lifecycle-approved"></a>
## Q58–Q68 — APPROVED FIRST-STAGE CONFIGURATION AND LIFECYCLE

**Decision date/source:** 22 October 2026. The repository owner selected **A for every question Q58–Q68**. Numeric values are the approved first configuration to implement and validate, not measured production capacity or permission to change existing API/training behavior. If verification cannot support a selected value, report the concrete limitation before proposing a different value; do not silently substitute a library default or a smaller limit.

| ID | Approved outcome |
|---|---|
| Q58 | After temporary audit-export failures, wait successively 1, 5, 15 and 60 minutes, then retry hourly, for at most seven days from the first failure. At 15 minutes of delivery delay, alert the operator about the affected export destination/incident, not separately for every record. Stop automatic retries on success or expiry of this window; retain Q35 failed-record isolation and Q55 manual authority. |
| Q59 | After automatic export retries end, retain the possibility of manual export while the authoritative source audit record is retained. An export failure does not extend that source record's approved retention. Preserve the visible gap and delivery history under their applicable retention; do not create an indefinite extra payload copy or a separate 30-day manual-export cutoff. |
| Q60 | After a failed execution of a confirmed safe, approved recovery operation, allow at most three retries, waiting 1, 5 and 15 minutes respectively, then hand it to an operator. These are technical retries, not learner retakes or allowance consumption. Unknown outcomes require reconciliation before any command replay; missing or contradictory facts do not qualify. |
| Q61 | Initially make no fixed operator-review or resolution-time promise. Show the checking state and last-update time. Do not claim that unconfirmed answers were saved or that a result will appear by a particular time. No 24-hour review SLA is selected. |
| Q62 | After manual resolution, require an explicit authorized operator action to resume the stopped processing and record it. Execute only approved commands whose conditions are satisfied. Do not automatically extend clocks/deadlines, grant attempts or bypass result-release gates. Routine successful automatic recovery under Q60 does not require this extra manual step. |
| Q63 | Initially permit exceptional display restrictions for a confirmed disclosure of other people's personal data, disclosure of secrets/closed information, or confirmed absence of permission to use the material. Ordinary instructional errors or obsolescence are addressed through new revisions and applicable result-correction rules, not this restriction ground. |
| Q64 | Exceptional physical erasure of shared material requires one platform operator with a separate physical-erasure permission, a check that the requested erasure is admissible, a preview of affected material/dependencies and explicit confirmation. Record the reason and outcome. Display-restriction permission alone is insufficient; a second operator is not mandatory. This control does not make an otherwise prohibited erasure admissible. |
| Q65 | For data already authorized and erased from working storage, isolated old backups need not be rewritten immediately, but the erased data must disappear from them within at most 30 days of that erasure. On restore, replay applicable deletions before opening user access. Until backup removal is complete, report that stage as pending. This does not set a 30-day lifetime for live data or authorize erasure of protected formal/shared records. |
| Q66 | An authorized operator may lift an erroneously imposed display restriction after checking and recording the reason, including the operator who imposed it. A different second operator is not required. Restore access to the same retained material only within the otherwise applicable rights; do not recreate physically erased originals or silently broaden access. |
| Q67 | Set the first new-Learning configuration's maximum interval to 3650 days (approximately ten years), alongside Q49–Q54. This is a ceiling, not a required delay or demonstrated recall guarantee. Validate the pinned scheduler/configuration; existing legacy repetition is unchanged. |
| Q68 | Target the initial aggregate CSV export at no more than 10,000 rows and no more than 10 MiB (10,485,760 bytes), with both limits applying. Validate capacity before activation. Q48 still rejects oversized exports with narrower-filter guidance; no silent truncation, individual/raw-answer export or background large-export feature is introduced. |

<a id="audit-export-first-stage-configuration"></a>
### Q58/Q59 — Export retries, escalation and retained manual recovery

Waits are measured after successive failed export executions: 1 minute, then 5, then 15, then 60, then 60 minutes for later retries. The automatic window ends seven days after the first failure; retries and process restarts do not restart it. Preserve idempotent export identity and the original domain transaction: retrying an audit export never repeats a grade correction. Bind the 15-minute delivery-delay alert to the affected destination/incident so one outage does not produce one operator alert per queued record. Success ends retries; authoritative source retention still bounds what may be exported. This policy is separate from score/certificate email and recovery-command retries.

**Example:** a teacher corrects Masha's score from 70 to 80 while the external journal is down. Masha sees the released 80; failed export does not reverse it. A 15-minute backlog alerts the operator. If the external journal is restored only on day 20, automatic retries have ended, but an operator with Q55's permission may still export the event if its authoritative source is retained. The failure never extends that source's retention or authorizes reconstructing an expired record from current mutable data.

Remaining preparation is endpoint/command mapping, real event sizes, bounded batching/concurrency, durable retry state, alert deduplication, retention/hold mapping and race/load evidence. Q59 keeps manual recovery available after automatic exhaustion; it does not import the email-specific single-manual-attempt limit or authorize an unbounded synchronous replay loop.

<a id="recovery-first-stage-configuration"></a>
### Q60–Q62 — Safe recovery, participant status and explicit resumption

The three retries follow the failed initial recovery execution; their waits are 1, 5 and 15 minutes, rather than three new learner attempts. Apply them only to Q41's approved classes when command identity, facts, authority and outcome are sufficiently established. Persist retry progress across restarts. An uncertain commit is reconciled, not replayed merely because a retry timer fired. Exhaustion hands the operation to the scoped Q30 operator; operational detection thresholds and exact commands need engineering evidence.

**Example:** the result and its release conditions are established, but a safe release operation fails temporarily. Bounded retries can complete it without consuming an allowance. If operator review is needed, the learner sees “Checking attempt completion” and the last-update time, without an unverified saved-answer claim or fixed completion promise. After manual resolution, the operator explicitly resumes the permitted processing; result release still waits for all saved conditions. This does not reopen finalized answers, reset elapsed time or grant a new attempt.

<a id="exceptional-material-and-backup-lifecycle"></a>
### Q63–Q66 — Restriction grounds, erasure control, backups and lifting restrictions

Q63 defines the initial exceptional display-restriction grounds. Record the selected bounded ground and verification evidence without copying exposed secrets or personal content into a general log. Q57's scoped operator authority remains. Q66 permits verified, recorded lifting by the same authorized operator; all current access rules and independently applicable restrictions still govern delivery.

**Example:** an image exposing pupils' telephone numbers is restricted; Q36 shows only independently permitted review content with a marker. An ordinary outdated teaching diagram is corrected through a new revision instead. If a restriction was mistaken, an authorized operator may lift it and restore permitted access to the retained original. If the original was physically erased, lifting a restriction cannot recreate it or substitute a newer image as historic evidence.

Q64 selects the control for an admissible exceptional erasure: a separate permission, dependency/impact preview, explicit confirmation and a recorded outcome by one scoped operator. It does not extend ordinary library removal into physical deletion, authorize routine cleanup, decide that every display restriction requires erasure or override applicable preservation/hold rules. [Q69/Q70](#historical-original-erasure-approved) subsequently define admissibility for protected historical originals and explicit resolution of a preservation conflict. Q63's display grounds alone still do not trigger automatic erasure.

For authorized erasure from working storage at time T, Q65 requires absence from retained backups no later than T plus 30 days. A restore or creation of a replacement backup cannot reset this deadline. Replay deletion evidence before exposing restored data to users and exclude erased data from subsequent usable backups. Keep accurate pending/completed states; do not claim complete backup erasure merely because working storage was cleared. Verify DB/object/backup coverage and restore/deletion replay against the actual installation. These are target safeguards, not a claim about current backup configuration or a new permission to erase unclassified legacy records.

<a id="learning-maximum-interval"></a>
### Q67 — New Learning maximum interval

Use a versioned maximum of 3650 days in the first configuration to validate. For example, if the validated scheduler computes four years, the ten-year ceiling does not shorten that to one year; if it computes more than 3650 days, the ceiling applies through the pinned scheduler's defined transition. Use the [Q91 engine/vector manifest](#fsrs-transcription-implementation-selection) and test rating/time/overdue/rounding behavior with Q49–Q54. Do not silently reschedule existing legacy state or reinterpret an existing version through changed defaults.

<a id="aggregate-csv-first-stage-limits"></a>
### Q68 — Aggregate CSV bounds

The first target is at most 10,000 rows and at most 10 MiB together, under the existing aggregate-only permission, release, current-access and k=5/complementary-cell rules. A 12,000-row, 8-MiB school report exceeds the row bound and requires narrower period/class filters. Meeting only the byte bound is insufficient. Reject without presenting a truncated file as complete; Q48's foreground scope remains.

Define counting/encoding and cancellation behavior precisely at the API boundary and verify realistic row/byte edges, query plans, bounded memory and concurrent workload before advertising supported capacity. Query-time and internal batch parameters require technical evidence; they are not permission to silently lower the approved target or introduce a new product limit.

<a id="historical-original-erasure-approved"></a>
## Q69–Q71 — APPROVED HISTORICAL-ORIGINAL ERASURE AND EXECUTION TIME

**Decision date/source:** 22 October 2026. The repository owner selected **69A, 70A and 71A**. These rules refine the exceptional-material lifecycle and authorized personal-training-history erasure. They do not enable ordinary age-based image cleanup, rewrite retained examination results or declare existing storage/backup mechanisms compliant with the target.

| ID | Approved outcome |
|---|---|
| Q69 | Confirmed disclosure of other people's personal data or secrets may justify exceptional physical erasure even when the original is referenced by protected examination history. For use-right restrictions, independently confirm that the ground concerns retaining the original, not merely displaying it. Apply Q64's scoped permission, dependency preview, explicit confirmation and recorded outcome, and resolve Q70 obstacles first. Historical references alone do not prohibit an otherwise admissible exceptional erasure; loss of full reconstruction must be explicit. |
| Q70 | When a preservation hold conflicts with a confirmed erasure request, restrict display and keep physical erasure pending until the conflict is explicitly resolved and recorded: retain, release or narrow the hold. The same operator may perform both actions if authorized for both; a second person is not mandatory. An erasure permission does not automatically override a hold. The application does not invent priority between conflicting external mandatory requirements. |
| Q71 | Target erasure from working storage within at most 24 hours, without an additional cancellation grace period. For an exceptional original, the clock starts after final authorization with scope and obstacles resolved; for personal training history, it starts after a confirmed request and satisfaction of the already approved conditions, including ending a selected active training attempt. Q37 permits independently authorized parts to proceed while disputed records remain pending. Q65's separate 30-day backup bound starts at actual working-storage erasure. Validate the new target before promising it in operation. |

<a id="historical-original-erasure-eligibility"></a>
### Q69 — Exceptional loss of historical material

**Example:** a teacher accidentally includes pupils' telephone numbers in an examination image. An authorized operator verifies the ground and affected dependencies. Once erasure is admissible and any hold conflict is resolved, the managed original and the affected representations within the confirmed scope are erased even though completed examinations reference them. A participant retains the recorded score and eligible certificate, but review explicitly reports the removed image; the full original question can no longer be reconstructed. Mere disappearance of the material does not prove that the score was wrong.

Ordinary library removal, author/account deletion, instructional obsolescence or the end of a review window does not itself authorize this exception. Preserve the ordinary original-version/reference contract and Q11's initial deferral of automatic physical image cleanup. A display prohibition alone is not a destruction command. Apply the verified ground only to the affected material and within current organization/installation authority; a request in one scope cannot erase another organization's material without the necessary authority.

Distinguish an uploaded source document used for generation from material actually delivered to the participant. Deleting a source PDF need not impair examination reconstruction if all delivered content was independently and faithfully retained, but this must be established from actual dependencies; it is not a new blanket source-document cleanup permission. Conversely, deleting an image used by a HOTSPOT question loses part of the original stimulus. Deleting a file alone is insufficient if the same covered information remains in managed thumbnails, extracted text or other affected representations. Copies already downloaded outside the platform's control cannot be recalled by a storage deletion command.

Retain only independently permitted revision identities, relationships, result facts and bounded deletion evidence. Record the loss explicitly; never substitute a current/edited image or manufacture a historical answer. Do not cascade into unrelated attempts, grades or certificates, and do not copy the erased sensitive payload into audit. Q36's available-review remainder, Q27's authorized technical cancellation of a confirmed irrecoverable ungradable active attempt, Q02's temporary-outage handling, and existing correction/certificate rules retain their distinct triggers. No automatic clock extension, new-attempt allowance or certificate revocation follows from erasure alone.

<a id="erasure-preservation-conflict"></a>
### Q70 — Explicit resolution of a preservation conflict

**Example:** an operator preserves an examination image while a participant's result is disputed. A later verified request identifies exposed personal data in that image. Hide the prohibited display immediately under the approved restriction rules, but show erasure as pending while the preservation conflict remains. An authorized decision records whether the hold is retained, released or narrowed to permit the exact erasure. An operator with both grants may perform both actions; deletion authority by itself is insufficient.

Retain Q08's bounded scope, reason, end time and recorded hold lifecycle. A hold's ordinary expiry does not establish the erasure ground or authorize a broader scope; recheck current eligibility and remaining holds before destruction. Conflicting external mandatory requirements remain pending their explicit resolution, without an application-invented priority or a new fixed operator-review SLA. This refinement does not create a new exception to the separately approved account-deletion outcomes.

<a id="working-storage-erasure-target"></a>
### Q71 — Working-storage target and independent backup completion

**Example:** final authorization for an exceptional original is complete at Tuesday 10:00, with scope established and no unresolved hold. Target working-storage erasure by Wednesday 10:00. If actual working-storage erasure completes Tuesday 16:00, Q65's backup-removal deadline is 30 days after that Tuesday 16:00; it is not an extra month of live retention. For a confirmed personal-training-history request, apply the same 24-hour target once its existing prerequisites are satisfied. Do not hold unambiguously authorized history behind unrelated disputed legacy records.

This target does not promise that an operator will resolve an unverified ground or conflicting obligation within 24 hours. It does not introduce a seven-day cancellation window, extend ordinary retention or start deleting records of unknown ownership/purpose. Persist the eligible scope and timing so retries/restarts cannot silently reset the target. A failed or overdue operation remains visibly incomplete; do not claim physical deletion from a hidden-library flag or a successful database update alone. Working-storage and backup completion remain separate, and restoration must replay applicable deletions before user access.

Prepare bounded, restart-safe erasure across actual managed copies, restriction/deletion states, concurrent publication/start/write barriers, referential integrity and backup restoration. Validate the 24-hour target and the independently approved 30-day backup bound against the installation before activation; a demonstrated capacity shortfall needs a concrete proposal, not silent weakening of the selected policy.

<a id="source-input-and-invitation-refinements"></a>
## Q72–Q85 — SOURCE, RECOVERY, INVITATION AND TRANSLATION DECISIONS

**Decision date/source:** 22 October 2026. In response to the proposed Q72–Q85 batch, the repository owner deferred personal-data/secret content filters, selected a 120-minute media duration and explicitly clarified **250 MB = 250,000,000 bytes**, and required invitation lifetime to be configurable at link creation. A subsequent explicit clarification extends the filter deferral to **all sources sent to external AI**, including documents, recordings and transcripts. The owner subsequently selected **74A, 77A, 79A, 80A, 81A, 83A, 84A and 85A**. Q75 has no numerical restoration-time target. The subsequent Q86–Q90 approval below finalizes invitation parameters and personal-source retention.

| ID | Approved outcome |
|---|---|
| Q72 | Defer personal-data/secret content detection, masking and rejection before external AI for all source types in the initial stage. Do not make the proposed privacy-filter pipeline a prerequisite for initial source processing. |
| Q73 | Defer the proposed uncertain-detection/content-redaction review workflow along with those filters. It is not an initial required author interaction. Later filter categories, detection quality, ambiguous-case handling and review behavior require their own concrete proposal. |
| Q74 | For the stated failure scenario—loss of the working server together with its disk—require no loss of confirmed examination data or balance operations. A saved-response acknowledgement must remain trustworthy after recovery. Prove independent durable storage and recovery; this is not a claim that current infrastructure meets the requirement or a guarantee against every catastrophe. |
| Q76 | Initially accept recordings without a new personal-data/secret content screen or a content-based “suitable for external processing” gate. Do not require local transcription/redaction as a prerequisite for that purpose. The owner's follow-up applies the same filter deferral to documents and transcripts. |
| Q77 | Initially derive quiz source content from speech/audio only. Support MP3, M4A and WAV, plus MP4 and WebM with an audio track, subject to validated technical compatibility. Before processing, explain that screen images/text are not analyzed. Visual slide/frame analysis is not included. |
| Q78 | The approved initial media-upload target is at most **120 minutes** and at most **250,000,000 bytes** per recording; both bounds apply. The size means decimal megabytes, not megabits, mebibytes or bitrate. Validate actual supported processing against these limits before activation. |
| Q79 | Price transcription and quiz generation separately. Q93 subsequently requires the exact price and confirmation before each stage; before transcription, generation is shown only as an estimate/rule. A successfully completed transcription is paid for and remains an author-accessible source document even if later quiz generation fails or continuation is cancelled. On cancellation, charge only a stage already successfully completed; unfinished transcription is not a delivered service. Reusing the saved transcript does not transcribe the recording again. Existing text-generation billing is unchanged. |
| Q80 | Permit at most one additional automatic paid provider call per recording after a confirmed temporary transcription failure, at the platform's expense and without increasing the user's agreed price. The entire transcription stage has a ten-minute limit from its first execution start, including waits and retry; successful parts are not resubmitted. Reconcile an unknown outcome before any repeat. This is a recording-wide budget, not one retry per chunk or SDK layer, and does not change existing text-generation retry budgets. |
| Q81 | Only an authenticated account with the verified email address to which the invitation was issued may accept it. Opening a forwarded link or signing in under another address does not confer membership. Existing-account linking and organization/resource authority retain their separate checks. |
| Q82 | The authorized creator configures an invitation link's lifetime when creating that link. A fixed seven-day lifetime is not selected. Q86–Q89 subsequently define the default, bounds, reissue and existing-member behavior. |
| Q83 | At invitation acceptance, recheck the inviter's current authority to grant the specified role in that organization. If authority was lost, the old invitation cannot grant membership; a currently authorized administrator issues a new invitation. This check does not by itself remove already admitted members. |
| Q84 | For a formal examination, permit the requested language only when the required translation is complete. Otherwise offer a fully available authorized language or wait for correction; a failed language choice creates no attempt and consumes no allowance. Practice may use author-permitted mixed-language content with an explicit warning before start. Silent fallback is not allowed. |
| Q85 | Language switching is creator-configurable, enabled by default for practice and disabled by default for formal examinations. Bind the available languages and exact translation versions at attempt start. Switching cannot reveal a question whose revisit/disclosure is prohibited or use a translation added after the attempt began. |

<a id="initial-ai-source-filter-deferral"></a>
### Q72/Q73/Q76 — Initial source-content filtering is deferred

**Example:** a teacher uploads a supported recording containing names. The initial flow does not run a new detector that blocks the upload or requires the teacher to redact those names. The same applies to an uploaded document or a resulting transcript before external AI processing. Do not advertise automatic anonymization, successful sensitive-data screening or a guarantee that private information cannot reach the provider.

This is a source-content screening decision, not removal of ordinary authentication, ownership/access checks, technical file validation, resource limits, prompt trust boundaries or secret/content-free logging. It does not authorize additional recipients or provider purposes, change existing AI invocation budgets, or override the separately approved restriction/erasure process for a confirmed incident. In particular, removing a secret from logs and filtering secrets out of user source content are different controls. Existing approved quiz-only/no-conversational-clarification scope remains.

<a id="initial-recording-input-limits"></a>
### Q78 — Recording duration and byte-size target

**Example:** a 110-minute, 240,000,000-byte recording is within both selected bounds if its format and other technical conditions are supported. A 121-minute recording exceeds the duration bound even if small; a 251,000,000-byte recording exceeds the size bound even if only 30 minutes long. The byte limit is not a network speed or bitrate limit. Q77 now selects the initial audio-only source flow and supported format families; Q79/Q80 govern its separate charging and retry rules. Q78 does not change existing unrelated upload limits.

Prepare bounded metadata validation, real decoding/transcription support, memory/storage/concurrency measurements and exact boundary fixtures. The selected target is not evidence of current provider or installation capacity; a concrete shortfall must be reported before selecting a different limit.

<a id="configurable-invitation-lifetime"></a>
### Q82 — Lifetime selected at invitation creation

**Example:** an authorized organization administrator chooses a lifetime while creating an invitation; that link's expiry follows the chosen value. The product must expose and enforce that expiry. [Q86–Q89](#invitation-and-personal-source-lifecycle) complete the current contract: seven days is an editable default, bounds are one hour through 30 days, and explicit reissue replaces eligible prior pending links. No indefinite lifetime or automatic extension on email-delivery retry follows. Q81/Q83 require verified-recipient identity and current inviter grant authority at acceptance; Q89 preserves existing-member roles.

<a id="single-server-confirmed-data-durability"></a>
### Q74 — Confirmed data survives the defined server failure

**Example:** a pupil receives a saved-answer acknowledgement, then the working server and its disk are lost. Recovery must preserve that accepted response, its required examination evidence and the confirmed balance operations. Periodic backup alone does not establish this outcome. Verify durable boundaries across the database, required original material and recovery evidence using the actual deployment and a representative failure exercise. Preserve existing idempotency and unknown-outcome reconciliation; never fabricate a missing answer, grade or ledger fact.

The requirement concerns the stated working-server/disk loss. It does not choose an infrastructure provider, replication implementation, a service-restoration deadline or a guarantee against simultaneous destruction of every independent copy. Deployment changes need their own concrete design/cost proposal. Q75's time-to-recover question remains distinct from this approved data-durability outcome.

<a id="audio-only-transcription-commercial-contract"></a>
### Q77/Q79/Q80 — Audio source, delivered transcript and bounded retry

**Example:** a teacher uploads a supported MP4 lecture. The flow says before processing that quiz source content comes from speech, not an unspoken equation on a slide. [Q93](#fsrs-transcription-implementation-selection) requires confirmation of the exact transcription price before that stage, then separate confirmation of the exact generation price after the transcript exists. Before transcription, generation cost is only a clearly labelled estimate/rule. Once the transcript is successfully completed and retained for the author, a subsequent quiz-generation failure does not make that delivered transcription free. The author may reuse it for another quiz without retranscribing the original recording. Cancellation charges only already successfully completed stages; an unfinished stage is not a delivered transcript.

Completion must bind a durable, owner-accessible transcript and idempotent billing facts; provider success alone without a delivered document must not be represented as a completed paid service. Prepare completion/cancellation/settlement races, retries and restart fixtures with provider fakes. This charging decision grants no transcript-sharing permission. The subsequent [Q90 approval](#personal-source-retention) selects the personal-source lifecycle separately.

One additional automatic paid provider call is the maximum for the whole recording after a confirmed temporary failure, including recordings processed in multiple parts. A successful part is reused; per-part loops, SDK retries and restarts must not multiply the additional-call budget. The platform bears that retry expense without increasing the user price. Persist the first transcription execution time and used retry budget: the ten-minute stage window includes waits/retry and cannot restart after worker recovery. Unknown provider outcomes require reconciliation before repeating work. Existing quiz-generation deadlines and per-invocation retry policy remain separate.

Validate the combined 120-minute/250,000,000-byte input target, supported codecs/containers and the ten-minute processing bound against a concrete provider/adapter and workload before activation. Unsupported/corrupt input must have honest bounded validation behavior; filename extensions do not establish format safety. The selected audio-only scope does not silently include slide OCR, frame interpretation or new content screening.

<a id="invitation-recipient-and-current-authority"></a>
### Q81/Q83 — Intended recipient and current role-grant authority

**Example:** a teacher invited at a verified work address opens the link while signed in with a personal address. That account cannot join through the invitation. If the inviting administrator leaves the organization before acceptance and loses the required authority, the old invitation cannot grant membership; an authorized administrator may issue a new one. Already admitted teachers are not automatically removed because the inviter later leaves.

Resolve recipient identity and current grant scope server-side at acceptance, together with the invitation's actual expiry/state and organization boundary. A verified-address match does not grant arbitrary roles, bypass resource authority or silently link another account. Race tests must cover expiry, changed inviter authority and concurrent acceptance without duplicate membership. Q82's lifetime configuration is approved; [Q86–Q89](#invitation-and-personal-source-lifecycle) subsequently select its default/bounds, reissue and treatment of invitations to existing members.

<a id="multilingual-attempt-presentation"></a>
### Q84/Q85 — Complete formal translations and policy-controlled switching

**Example:** a pupil chooses Spanish for a formal examination but two required questions have no Spanish translation. Do not start that Spanish attempt or consume its allowance; the pupil may choose another fully available authorized language or wait for author correction. In practice, a creator may permit a mixed-language version with a clear warning before start. No silent replacement of Spanish questions with current English content is permitted.

Language switching is a creator-controlled capability captured at start, on by default for practice and off for formal examinations. Persist the available languages and exact versions so later author edits or new translations cannot change an active/historical attempt. If a formal creator enables switching between the complete approved languages, a pupil can reread an otherwise accessible question in the other bound language. The same switch cannot reopen a closed section, reveal a prohibited answered question or bypass feedback/release policy.

Translation completeness must be verified for the content the configured formal flow can actually deliver, including later selected items where applicable. Do not infer statistical/form equivalence merely from being a translation; existing versioned equivalence, scoring and reporting rules remain. These approvals do not choose automatic machine translation or rewrite legacy single-language behavior.

### Approved invitation settings and remaining recovery planning

[Q86–Q90](#invitation-and-personal-source-lifecycle) settle the invitation parameters, existing-member case and durable personal-source lifecycle. The discussed Q74/Q77/Q79/Q80/Q81/Q83/Q84/Q85 outcomes above also remain settled. [Q91–Q93](#fsrs-transcription-implementation-selection) subsequently select the FSRS manifest, transcription adapter and two-stage confirmation flow. [Recovery preparation](#deployment-separation-readiness) is approved; [remaining questions](open-questions.md#remaining-owner-decisions) distinguish the approved configurable token-per-minute rule, [approved token rounding](#recording-intake-contract), deferred operations and technical evidence.

Q75 describes an operational recovery objective, which may inform infrastructure, recovery automation, staffing and a future service promise. It is not a universal blocker for quiz-domain development, and no four-hour or 24-hour target is selected. Prepare a concrete failure scenario, infrastructure/cost alternatives and a restore exercise before asking for such a commitment. Q74's data-durability choice remains distinct, as do Q61's operator-review policy and Q65/Q71's erasure deadlines.

<a id="invitation-and-personal-source-lifecycle"></a>
## Q86–Q90 — INVITATIONS AND PERSONAL SOURCE LIFECYCLE APPROVED

**Decision date/source:** 22 October 2026. The repository owner explicitly selected 86A, 87A, 88A, 89A and 90A, including the proposed 24-hour working-storage erasure target for authorized personal-source deletion. These decisions refine Q82 and distinguish Q79's delivered paid transcript from temporary ingestion files.

| ID | Approved outcome |
|---|---|
| Q86 | Prefill invitation lifetime with seven days; the authorized creator may change it within Q87's bounds. This is an editable default, not a fixed lifetime. |
| Q87 | Permit invitation lifetimes from one hour through 30 days, inclusive. Indefinite invitations are not supported. |
| Q88 | Explicit reissue creates a new link with a newly selected lifetime measured from its creation and invalidates previous pending invitations for the same recipient in the same organization within the actor's authority. Technical email-delivery retries do not rotate links or restart expiry. |
| Q89 | Invitations establish membership only. Accepting an invitation as an existing member preserves the current role and does not create duplicate membership. Role changes use separately authorized member management. |
| Q90 | Retain durable personal source documents, including paid transcripts, without age-based cleanup while retained by their owner. Delete on an authorized owner deletion request or account deletion, preserving separately protected shared/formal evidence. Target erasure of the unambiguously authorized personal-source scope from working storage within 24 hours after prerequisites are satisfied; Q65's independent backup rule applies. |

An administrator can accept the seven-day default or choose two days. Reissuing an invitation makes the new email authoritative within the administrator's cancellation scope; it cannot cancel an invitation outside that scope. Q81's verified intended-recipient check and Q83's current role-grant authority still apply at acceptance. Resolve expiry, reissue and concurrent acceptance atomically so an invalidated link cannot admit a member. A teacher opening an old student invitation keeps the teacher role. No invitation flow silently links accounts or changes the permission model.

<a id="personal-source-retention"></a>
### Q90 — Durable personal sources and authorized erasure

A teacher can reuse a paid transcript six months later without retranscription or age-based expiry. An authorized request to delete that personal source, or account deletion, initiates erasure of the independently eligible personal-source scope; it does not cascade into examination evidence, results, certificates or shared material that must remain under existing governance. A source that is itself required historical material follows the already approved ordinary-preservation/exceptional-erasure rules; do not manufacture a replacement copy to bypass them.

The 24-hour target starts only after the request is confirmed, ownership/purpose/dependencies are established and applicable obstacles are resolved. Independently authorized parts may proceed while disputed parts remain pending. Quarantined ownerless/legacy rows are not assigned a guessed owner or silently included in an account cascade. Q65's backup deadline starts at actual authorized working-storage erasure, with deletion replay before restored data becomes accessible. Temporary upload staging keeps its separate lifecycle.

This is an approved target, not a claim that account deletion already erases source text. The current [normalized-document ownership boundary](normalized-document-ownership.md#data-policy) can deny access while retaining content; deletion orchestration must establish the eligible scope before losing owner/dependency evidence.

<a id="fsrs-transcription-implementation-selection"></a>
## Q91–Q93 — FSRS MANIFEST, TRANSCRIPTION ADAPTER AND STAGE CONFIRMATIONS APPROVED

**Decision date/source:** 22 October 2026. The repository owner explicitly selected 91A, 92A and 93A and accepted the recovery-preparation recommendation below. These are implementation selections for new Learning and recorded-source ingestion; they do not activate either feature or migrate existing repetition.

| ID | Approved outcome |
|---|---|
| Q91 | Pin `io.github.open-spaced-repetition:fsrs:1.0.0` (release commit `c561ee6c56239b621a0a45b16a6c2e688441eae5`) in process behind the project-owned Learning strategy, using the full Java release vector below and Q49–Q54/Q67 settings. No Python runtime or alternative reference vector is selected. |
| Q92 | Use OpenAI `gpt-transcribe` at `/v1/audio/transcriptions` as the initial recorded-source transcription adapter behind a project-owned port. Extract audio and split requests within provider limits while preserving Q77/Q78 input limits and Q79/Q80 delivery, billing, retry and time-budget semantics. |
| Q93 | Require two explicit stage confirmations: exact transcription price before transcription, with generation shown only as an estimate/rule; then exact generation quote after the transcript exists, with separate confirmation before generation. The author may stop and keep the paid transcript. Existing text/document generation pricing and success settlement remain unchanged. |

**Q91 immutable configuration:** the complete ordered 21-value vector is `[0.2172, 1.1771, 3.2602, 16.1507, 7.0114, 0.57, 2.0966, 0.0069, 1.5261, 0.112, 1.0178, 1.849, 0.1133, 0.3127, 2.2934, 0.2191, 3.0004, 0.7536, 0.3332, 0.1437, 0.2]`. Bind it with the artifact/commit, FSRS-6, desired retention 0.90, learning steps 60/600 seconds, relearning 600 seconds, maximum 3650 days, disabled fuzz and strategy/time-mapping version. Copy mutable arrays; changed library defaults must never reinterpret persisted state. Individual state remains quiz-local and bound to immutable question revisions. New Learning starts explicitly without legacy import; the later clean-start clarification removes mandatory compatibility with the unused repetition mechanism.

The selected scheduler's elapsed-day arithmetic uses full 24-hour intervals between Instants and `Math.round` for positive day intervals; overdue reviews use the supplied review time. Q51's profile-local daily activity/workload grouping does not change those due Instants. Supply project-owned identity and explicit clock values through the adapter. Validate transitions, DST, replay, duplicate reviews and Spring Boot/Jackson compatibility before activation. [Pinned sources and integration evidence](open-questions.md#proposed-fsrs-manifest) separate source-derived calculations from full-library execution, workload or learning-quality evidence.

**Q92 limits and provenance:** the product still accepts supported recordings up to both 120 minutes and 250,000,000 bytes; the researched provider request limit is 25 MB, so one maximum-size upload cannot be forwarded unchanged. Preserve ordered chunk provenance and successful parts, the single extra automatic paid call for the entire recording, the persisted ten-minute execution window and reconciliation of unknown outcomes before retry. Provider success alone is not paid delivery: the transcript must be durably available to its owner with idempotent settlement. Persist adapter/model and returned provenance; retain the delivered text rather than promise identical AI regeneration. [Provider cost/limit evidence](open-questions.md#proposed-transcription-cost-and-flow) is dated research, not a customer tariff or a capacity proof.

**Q93 example:** after paid transcription produces 60,000 characters, the current generation formula quotes 45 billing tokens for two requested question types. Show that exact quote and await confirmation. If the teacher stops, the transcript remains accessible and no generation starts. The transcription charge is separate. The subsequent [token-per-minute refinement](#transcription-tokens-per-minute) selects N internal billing tokens per minute, with the numerical N configured later. Pack-price research is not a prerequisite for the architecture or issue synchronization. An initial generation estimate is never represented as a guaranteed final price.

<a id="transcription-tokens-per-minute"></a>
### Transcription pricing refinement — configurable internal tokens per minute

**Decision date/source:** 22 October 2026. The owner selects **N internal billing tokens per minute of transcribed source duration**. N is a configurable tariff parameter whose numerical value can be set later; architecture and issue/acceptance-criteria preparation do not require token-pack prices, a USD conversion or a margin calculation.

For an exactly 30-minute recording the transcription quote is `30 × N` internal billing tokens. This is source duration, not worker elapsed time, provider token usage or the sum of overlapping/retried chunks. Q80's platform-funded retry must not increase the confirmed user price. Under Q93, show the exact token quote and obtain confirmation before transcription; later configuration changes must not silently alter that confirmed price. Generation retains its separate existing quote and confirmation.

The [13 December 2026 refinement](#recording-intake-contract) settles partial minutes,
final token rounding and the validity of an offered price. The numerical rate remains configurable.

<a id="recording-intake-contract"></a>
## Recording upload and transcription — approved 13 December 2026

The owner selected the following twelve options for [#846](https://github.com/Gegcuk/QuizMaker/issues/846).
They refine [Q77–Q80](#audio-only-transcription-commercial-contract), [Q90](#personal-source-retention)
and [Q92–Q93](#fsrs-transcription-implementation-selection). The choice numbers refer to this discussion.

| Choice | Approved behavior |
| --- | --- |
| 1A | Use a separate recording API. Keep both document upload routes and quiz generation from upload compatible with their existing document clients. |
| 2A | Return a recording ID after admission. Check the contents asynchronously. The owner can leave, sign back in and read progress without submitting the file again. |
| 3C | Require `TRANSCRIPTION_CREATE` independently of `QUIZ_CREATE`. Check the authenticated owner and applicable scope separately. |
| 4B | Select a sole audio track automatically. For multiple tracks, require an explicit owner choice before quoting or transcribing. Reject sources without audio. |
| 5B | Keep an unconfirmed original for **24 hours from the original upload**. Display that fixed deadline. |
| 6A | Delete the original after durable, owner-readable transcript delivery once recovery no longer needs it. The paid personal transcript remains reusable under Q90. |
| 7B | Charge `ceil(durationSeconds × N / 60)` internal tokens. Use the measured source duration including fractions of a second and round the final total up once. No started-minute, chunk or intermediate rounding and no separate minimum fee. |
| 8A | Honor the offered transcription price until the original upload expires, including after tariff changes. Preserve the price after confirmation. |
| 9A | Allow authorized upload, inspection and quoting with insufficient funds. Check balance at confirmation. Without funds, allow a top-up and confirmation while the offer remains valid. No reservation or dispatch on refusal. |
| 10A | Grant `TRANSCRIPTION_CREATE` by default to all registered users, existing and new. This grants no quiz creation rights. |
| 11A | Initially allow at most **three simultaneous unconfirmed recordings per user**, configurable. Keep both Q78 limits per recording. |
| 12B | On definitive technical failure, charge nothing and retain the original only for the remainder of the original 24 hours. A new operation requires fresh explicit confirmation. Do not extend expiry, expand automatic retries or treat an uncertain outcome as a definitive failure. |

For a lecture uploaded Monday at 14:00 UTC, a 30 minute 20 second track at an illustrative
`N = 10` costs **304 tokens**. A one-second track costs one token under that same formula.
A user with 100 tokens can see the quote and add funds. An offer issued at 14:15 still
expires Tuesday at 14:00. A definitive failure Monday at 18:00 leaves 20 hours to start
a separately confirmed operation. A pending provider or publication outcome requires
reconciliation before any new paid attempt. The upload deadline does not cancel a
confirmed running stage or expire the transcript.

The [recording workflow](policy-driven-quiz-execution.md#recording-intake-workflow) and
[remaining work](open-questions.md#recording-intake-readiness) distinguish these decisions
from wire design, numerical tariff configuration and activation evidence.

### Recording inspection and selection (#1031)

On 15 December 2026 the owner approved the following refinements to 2A and 4B.

- **1A.** Before confirmation the owner may switch tracks. A new selection
  immediately invalidates the previous offer and requires fresh validation and
  pricing. The original expiry stands. An unchanged selection keeps its offer.
  Decision 8A protects the price for the same selection across tariff changes.
- **2A.** A definitively unusable track is removed from the available choices.
  Require explicit consent for another track, even when just one remains.
  Only a source with no usable choices becomes invalid.
- **3A.** Local processing failure leaves the original available until its
  original deadline. Show `PROCESSING_UNAVAILABLE` and require an explicit retry.
  An interrupted claim with no committed outcome can still be recovered.
  Discovery and validation share 600 seconds from the claim. The worker
  retains the claim for a further 30 seconds to commit the outcome, including
  a timeout. Recovery after a crash is possible at 630 seconds. Both deadlines
  are capped by the original expiry and neither starts the paid stage.

For example, Anna selects Russian and changes to English. The Russian quote
cannot be confirmed with the new selection. If English fails validation, Anna
can choose Russian again. No automatic switch, charge or new storage window
follows the failure.

### Temporary recording originals (#1030)

On 15 December 2026 the owner chose 1A, 2A and 3A for the following lifecycle cases.

- A final cancellation ends reuse. Release the slot and delete the original when
  recovery permits. An owner who changes their mind uploads again.
- A conclusively invalid source also releases its slot and is removed as soon as
  recovery permits. A decoder outage alone cannot establish invalidity.
- A definitive technical failure counts toward the unconfirmed limit for the
  remainder of the original window. If another upload has taken the slot since
  confirmation, preserve all existing originals. Refuse new admissions until
  occupancy falls below the configured limit. Never evict an existing upload.

Unresolved outcomes keep the evidence needed for reconciliation. These decisions
leave paid transcripts, reservation settlement and retry budgets unchanged.

### Independent transcription access (#1029)

On 14 December 2026 the owner selected A1 for decisions 3C and 10A.
Grant `TRANSCRIPTION_CREATE` initially to `ROLE_USER`, `ROLE_QUIZ_CREATOR`,
`ROLE_MODERATOR`, `ROLE_ADMIN` and `ROLE_SUPER_ADMIN`. Custom roles require
an explicit grant. Keep the existing registration roles and all quiz permissions.
An administrator's removal of the grant from an existing role survives startup
and policy reconciliation until explicitly reassigned. Permissions from other
assigned roles still apply. See [upgrade and recovery](../testing-guide.md#independent-transcription-access-1029).

### Transcription rate precision (#306)

On 14 December 2026 the owner selected option B for the rate in 7B. Configure a
positive **whole** number of internal tokens per source minute. Keep fractional
seconds in the measured duration and round up only the final price. No commercial
rate has been chosen. The [quote contract](../testing-guide.md#internal-transcription-quotes-306)
describes configuration and replay.

<a id="deployment-separation-readiness"></a>
## Deployment sequencing — current VPS, separable components

**Decision date/source:** 22 October 2026. For current design work, the repository owner explicitly keeps the existing small-VPS operating assumption and defers operational hosting choices. The application must be ready for separate backend, frontend, database and storage servers, with a load balancer potentially added later. The owner also accepted preparing location-independent application boundaries while retaining the current deployment; this does not add an S3-compatible storage daemon to the same VPS. No cloud vendor, cluster purchase, migration, availability topology or numerical recovery-time commitment is selected.

Keep service and storage boundaries explicit, durable authoritative state outside process memory, configurable network endpoints and stable storage keys/version metadata rather than host-specific paths. Storage ports stream content; routine version checks do not reread/hash entire documents. Preserve the existing deployment while preparing those boundaries. The frontend need not share the backend host; multiple future backend instances must not require sticky routing for correctness.

Persist authoritative answers, balances, job claims, idempotency, retry budgets and recovery checkpoints in shared durable storage. Coordinate concurrent workers; restart or a later balancer must not duplicate a charge/answer or restart a recording's budget. Keep database transactions short, outside provider/storage waits; couple durable content publication and settlement through explicit recoverable states. Distinguish temporary staging from retained authoritative sources. Recovery preserves schema/version metadata, exact required originals and erasure records; Q65 deletion replay and integrity checks precede restored access, without duplicate external effects. [Concrete engineering boundaries and the later operational gate](open-questions.md#recovery-readiness-on-current-vps) retain the existing timer/compensation policies.

[Q74](#single-server-confirmed-data-durability) remains the target for confirmed examination/balance data after server-and-disk loss. A single VPS with the only data copy does not establish that guarantee. Architectural readiness and an external backup alone are not evidence of zero confirmed-data loss; the operational replication/durability design and failure exercise remain a later gate. Q75's restoration-time target stays deferred, not silently changed to a one-hour or 15-minute promise.

<a id="q39-current-linking-evidence"></a>
### Q39 current linking evidence — APPROVED TARGET DIFFERS FROM CURRENT CODE

At HEAD `5b04855`, [CustomOAuth2UserService](../../src/main/java/uk/gegc/quizmaker/features/auth/infra/security/CustomOAuth2UserService.java) first resolves an existing provider identity; for a new identity it finds an existing user by email and immediately creates the provider link. That branch does not require authentication to the existing account or a separately authorized link intent. [SecurityConfig](../../src/main/java/uk/gegc/quizmaker/shared/config/SecurityConfig.java) wires this user service; the checked-in Google registration uses `profile,email`. The authorization resolver's client/redirect/PKCE context protects login transport, not proof of authority over an existing account. [OAuthAccountController](../../src/main/java/uk/gegc/quizmaker/features/auth/api/OAuthAccountController.java) exposes listing and unlinking, not the approved explicit linking flow.

The existing [CustomOAuth2UserServiceTest](../../src/test/java/uk/gegc/quizmaker/features/auth/infra/security/CustomOAuth2UserServiceTest.java) case `loadUser_ExistingUserByEmail_LinksOAuthAccount` asserts automatic email-based linking. Its 18-test class passed on Java 17 on 22 October, with provider retrieval mocked. This verifies the exercised current service behavior, not a live Google callback/deployment or a demonstrated account takeover. Q39 is therefore an approved change with implementation/compatibility work remaining; #454's completed one-time-code transport is not that change.

<a id="custom-interval-decisions"></a>
## Q94–Q114 — User-defined intervals APPROVED

**Decision date/source:** 22 October 2026. The owner selected A for the remaining Q94–Q107 questions and explicitly refined Q94 to include both quizzes and questions with nested sets, Q98 to calendar dates, Q99 to moving back two intervals when possible and otherwise to the beginning, and Q100 to multiplying the last interval by a coefficient in indefinite mode. The owner subsequently selected **A for every Q108–Q113 question and explicitly accepted the daylight-saving transition rules**. Q113 refines Q106: entered intervals must be nondecreasing, with equal values allowed. The owner then selected **Q114 A**: compare nominal lengths for input ordering, preserve the chosen unit for due calculation and apply no rollback-only due-date clamp. The table records the current outcomes. These choices do not select a deployment date or replace the approved first FSRS increment.

| ID | Approved outcome |
|---|---|
| Q94 | Support reviewing both quizzes and individual questions, including nested Learning sets analogous to decks/subdecks. The analogy selects nested organization/review scope, not another product's complete behavior or a new flashcard feature. Q108 selects member-question schedules without an independent whole-quiz schedule. |
| Q95 | The learner selects FSRS or a personal custom plan for content already available to them in Learning. Do not introduce an additional author-controlled strategy restriction. Existing content access, visibility and release rules still apply. The new Learning design does not have to inherit the unused legacy repetition-enable mechanism; see the later clean-start clarification. |
| Q96 | A personal default plan applies to newly enrolled questions in a quiz, with explicit per-question overrides. Existing schedules do not change merely because the default is edited. Nesting does not silently add a new inheritance/override scheme beyond this rule. |
| Q97 | The first Learning review is available immediately. Subsequent intervals are anchored to actual advancing reviews, not fixed offsets from enrollment. A late return creates no duplicate missed-review backlog. Calendar calculation follows Q98/Q109. |
| Q98 | Use calendar dates for day-valued custom intervals. Q109 preserves minute/hour elapsed durations alongside them, with explicit local time, timezone-change confirmation and DST resolution. The approved FSRS arithmetic remains unchanged. |
| Q99 | On Again/forgot, move back **two intervals** if possible; otherwise return to the beginning. Hard/Good/Easy advance one step without rating-specific multipliers. Q110 selects the interval of the review being performed as the rollback reference, before any successful advancement. Q113 requires nondecreasing entered intervals; Q114 separately addresses ordering across duration/calendar units. |
| Q100 | Support finite completion and indefinite continuation. In indefinite mode, multiply the previously produced interval by the plan's coefficient, recursively, under Q111/Q112. Do not cycle the entire entered sequence. Constant continuation is available through coefficient 1 or the selected ceiling/plateau behavior. |
| Q101 | Editing creates a new immutable plan version for new assignments/enrollments. Existing schedules retain their version and due dates. Applying a changed plan to an existing schedule is an explicit new-cycle action, not an automatic or bulk rewrite. |
| Q102 | Allow explicit restart of a finished plan and switching between FSRS/custom through a confirmed new cycle, preserving history and one active schedule per item. Do not infer or transfer progress between strategies. Finish any active session under its captured configuration before changing its strategy. Legacy SM-2 import remains excluded. |
| Q103 | Pausing hides the plan's items from active due selection while preserving stage and due dates. On resume, an overdue item appears once; no countdown freeze or automatic advancement occurs. This is a personal Learning control, not examination timer control. |
| Q104 | Explicit early review may advance one scheduled step, with the next interval anchored to that review. Ordinary extra practice does not change the custom schedule. Early/due commands cannot advance the same step twice under a retry or race. |
| Q105 | Initially plans are private and reusable by their owner in permitted quizzes. Reusing their settings does not share questions, learner history or cross-quiz progress. Shared templates and teacher-controlled schedule updates are not included. |
| Q106 | Accept 1–100 positive entered intervals, from 1 minute through 3650 days inclusive, with whole-minute precision for duration values and supported hour/day input units. Under Q113 the sequence must be nondecreasing; equal intervals are allowed. Reject zero, negative, empty and decreasing sequences without silently sorting them. Preserve calendar-day versus duration semantics under Q109; Q112 also bounds generated intervals. Q114 compares nominal cross-unit lengths, treating a day as 24 hours only for input ordering, never for calendar due calculation. |
| Q107 | Initially provide due/upcoming views within Learning without a new reminder notification, email or push channel. Existing result/certificate notification behavior is unaffected. |
| Q108 | Quiz/nested-set review recursively selects member-question schedules. Each quiz-local question has the same authoritative schedule regardless of entry point; reviewing it through “Biology → Anatomy” does not make it due again when opening Biology. Whole-quiz practice remains available, but non-due questions advance only through explicit early review under Q104. There is no independent quiz/set schedule or automatic advancement of every member on quiz completion. Nesting neither merges separate quiz/revision contexts nor grants access. |
| Q109 | Preserve the interval unit. Minutes/hours are elapsed durations from the actual review; days use the review's profile-local date plus the calendar interval at a learner-selected local time. A ten-minute interval stays ten minutes; a day may mean tomorrow at the selected 09:00. Preview and explicitly confirm rescheduling caused by a profile timezone change; otherwise existing due instants remain. For a nonexistent local time, use the first valid local time afterward. For an overlapping local time, use the earlier occurrence once. Do not normalize a calendar day into 24 elapsed hours for due calculation. The time 09:00 is an example, not an approved default. |
| Q110 | Roll back from the interval of the review being performed, before successful advancement. For 1/3/7/14/30 days, Again on the review due after 14 days returns to 3 days. At the 3-day or 1-day step it returns to the first 1-day step. Initial and generated-tail reviews use the same beginning/current-step convention. Preserve history; rollback does not delete review events. |
| Q111 | The coefficient belongs to the versioned plan, defaults to **2**, and accepts values **at least 1**. Each generated interval multiplies the previously produced actual interval, after Q112 rounding/capping. A final entered 14-day interval with coefficient 2 yields 28, 56, 112… days; coefficient 1 gives steady maintenance. Editing uses Q101's immutable version/new-binding rules. |
| Q112 | Round generated intervals **upward** to their scheduling unit: whole calendar days for day intervals and whole minutes for duration intervals. Apply the **3650-day ceiling** to generated intervals too. When growth reaches the ceiling or produces the same interval, including coefficient 1, retain one plateau stage instead of accumulating indistinguishable growth stages. Reviews remain separate history events, and Again can return to earlier stages under Q110. With coefficient 1.2, 7 days produces 9 days, then 11 days; each calculation uses the actual rounded/capped predecessor. Do not materialize an infinite future schedule. |
| Q113 | Require nondecreasing entered intervals; equal values remain valid. The editor rejects 1/14/3/7 days with an explanation and lets the learner correct it, rather than silently sorting it. This refines Q106's earlier input freedom. Q114 makes ordering nominal across duration/calendar units; rollback does not promise a strictly shorter elapsed wait across those unit families. |
| Q114 | Compare entered intervals by nominal length for nondecreasing validation, using 1 day = 24 hours **only for ordering**. Preserve elapsed minute/hour and calendar-day semantics when calculating due instants. Again moves back two stages and uses that stage’s interval without a special due-date clamp. In a 20-hour / 20-hour / 1-calendar-day plan with day reviews at 09:00, reviewing the day stage at 22:00 and selecting Again schedules tomorrow at **18:00** on an ordinary day, not 09:00. Display the resulting next date clearly. |

**Examples of settled behavior:** a learner may set a quiz default and a special plan for one difficult question, pause it for a month, then see one overdue item on returning. Editing the reusable plan does not rewrite that item's bound version. Restarting or switching creates a new cycle and preserves history. Completion of this personal plan is not a passed examination or an issued certificate.

**Decision status:** Q94–Q114 are settled, including DST gap/overlap handling and mixed-unit rollback. Remaining work is implementation preparation and verification. Implementation owners are [#839](https://github.com/Gegcuk/QuizMaker/issues/839) for private plans/cycles, [#840](https://github.com/Gegcuk/QuizMaker/issues/840) for custom review/calendar progression and [#841](https://github.com/Gegcuk/QuizMaker/issues/841) for nested selection/views. The [issue-alignment review](issue-alignment-review.md#custom-interval-issue-alignment) records coverage; this does not declare runtime readiness.

Implementation must preserve quiz-local immutable content identity, current access checks, versioned strategy evidence, explicit Learning start, deterministic time handling and idempotent transitions. Nested organization cannot by itself merge unrelated question states or grant content access. Prepare executable traces for forgotten/early/overdue reviews, completion, nesting, pause/resume, edits/switches and calendar transitions before activation. Architectural approval is not runtime readiness or a restoration of the old legacy implementation sequence.

<a id="learning-clean-start"></a>
## Learning from clean state — APPROVED CLARIFICATION

**22 October 2026:** the owner confirms that no current quiz or question uses repetitions and permits planning the new mechanism from scratch. This refines the earlier preservation assumptions in Q26/Q54/Q91/Q95: do not require SM-2 state import, old/new repetition route adapters, dual-writer cutover or preservation of an unused legacy enrollment flag as prerequisites for Learning.

Keep the approved FSRS manifest, custom-plan rules Q94–Q114, explicit enrollment, quiz-local immutable question identity and one active schedule per cycle context. Preserve ordinary quiz APIs, training, formal results and certificates independently of this clarification. A first explicit enrollment begins new schedule state; it does not guess progress from quiz scores or history.

Before any implementation removes obsolete storage or routes, verify the stated empty repetition usage in the actual target scope and identify affected clients. Unexpected records are a discrepancy to classify, not permission for an automatic reset. This is a clean implementation plan, not a claim that code, migrations or data have already been changed. A hypothetical future import does not block first delivery.

## Related approved generation policy

The [20 August owner update on #442](https://github.com/Gegcuk/QuizMaker/issues/442#issuecomment-5353857319) rejects the older issue body's proposed `2 × P` whole-job provider ceiling. Preserve up to five dispatches per chunk/type fallback invocation, shared across Spring client retries, three normal attempts and two reduced-count attempts. A new retry, aggregate-budget, redistribution, fallback or scheduling policy requires its own decision; a stale issue body does not override that comment. See [current provider execution](../runbooks/ai-provider-execution.md) for implemented accounting and [queue-wait questions](open-questions.md#oq-generation-policy) for the separate unresolved/revalidation scope.

## Synchronization rule

When an approved issue clause changes, update its row, the affected architecture example, and its open-question entry together. Preserve the source date; keep only the current approved outcome and unresolved qualifications in local documentation. Do not turn proposed values into defaults, close a conflict by source ordering alone, or infer runtime readiness from a decision status. Current APIs, training behavior, security and retention remain governed by their implemented contracts until the corresponding approved implementation and activation gates are satisfied.
