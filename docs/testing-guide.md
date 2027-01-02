# QuizMaker Testing Guide

## Formal certificate correction lifecycle (#635)

```sh
python3 -B tools/agent/verify.py test CertificateLifecycleMySqlIntegrationTest ImmediateResultReleaseMySqlIntegrationTest
```

Issue a certificate through a real formal start, grade and official release on MySQL 8.4.13.
Commit a newer result version through the result projection, then invoke the internal lifecycle
consumer as a trusted correction source. The current selected result in the captured comparison
scope determines eligibility. Losing eligibility revokes the original certificate. A different
eligible result or version produces one replacement using the initial issuer's finality, release
and persistence rules. The original issuance, exact result versions and replacement link remain
available in history.

Check a stale version, exact replay, changed replay, wrong scope, technical invalidation and
unavailable graded activity evidence.
Race duplicate commands on the real entrant guard. Inject failures after closing the old
certificate, inserting a replacement and writing the transition. Use fresh reads to verify
rollback, then retry. Simulate a lost commit acknowledgement and recreate the consumer before
replay. Repeat the lifecycle with a disabled holder and a retained expiry. Check that a verified
clarification commits once and preserves the original revocation and validity.

V231 preserves V229 issuance rows and the one-initial-certificate guarantee. It allows one
current certificate per opportunity and retains older rows. V232 indexes the last certificate
in the chain, including a revoked certificate. It keeps the revocation receipt and links a
later reissuance to it. With 80%, then 65%, then 75%, processing the failing correction early
or after the passing correction leaves one current certificate for 75%. The earlier revocation
remains recorded if it committed. Test both delivery orders and the application of V231 and V232
to existing issuance and revocation data.

While holding the result selection scope lock, compare the projection's version, disposition
and score to the latest immutable versions. Check that a risk retake is marked as settled exactly
when it has a result in that scope or a recorded cancellation. Drift returns `NOT_READY` before
writing the correction version and its selection effect or applying a certificate transition.
Rebuild the projection and repeat the same event. Exercise mismatched scores in both directions,
a mismatched disposition, a projection one version behind and a corrupted settlement flag.
For a technically invalid risk retake, verify the exact captured predecessor. Then correct
either the retake or the predecessor and compare the final certificate in both delivery orders.
With ordinary retakes, change the higher score or invalidate its result and check that the
certificate follows the best eligible released result. A result from another publication of the
same quiz is outside the comparison scope.

V233 records the exact selected result and version before and after a correction under the same
scope lock and transaction as the result version. Only the latest correction that changed the
selection can apply a transition, and its selected version must still match. Verify this even
when the selection returns to a previously selected version or a later version on the same
attempt leaves selection intact. Deliver a non-winning correction before and after committing a
correction that revokes or replaces the certificate. It receives a
durable `UNCHANGED` receipt and creates no transition. The event and result version responsible
for the revocation remain available for clarification. Roll back after writing the selection effect
and inject a failure after writing the unchanged receipt, then verify rollback and retry. A current
correction recorded before V233 without a prior certificate receipt returns `NOT_READY` because
its selection effect is unknown.
The added reads use indexed JDBC scalar lookups and the existing bounded result selection queries.

A correction source must supply one authoritative scoped adapter before using this consumer.
The test adapter supplies source authority only. The certificate writes, result versions and
release checks are real. Public verification (#558), event production (#837) and notification
delivery (#800) have separate activation evidence. Invoke this consumer through its application service.

## Guest retirement and recovery (#1049)

```bash
python3 -B tools/agent/verify.py test GuestAttemptAccessMySqlIntegrationTest GuestCapabilityMySqlIntegrationTest \
  GuestCapabilityExchangeOpenApiTest AttemptAccessMySqlIntegrationTest AttemptSubjectMySqlIntegrationTest \
  AttemptSubjectSchemaMySqlIntegrationTest AuthenticatedSubjectResolverMySqlIntegrationTest ParticipantSubjectResolverTest
```

Use disposable MySQL 8.4.13. Check the populated legacy migration and the full Flyway path.
Use committed practice and exam attempts and the actual exchange, binding, issuance and
withdrawal services. Advance the injected clock across expiry plus 30 days and a later event
plus 90 days at microsecond precision. Check the protected score, independent result access,
spent key and occupied participant slot. Exercise a foreign scope, changed source, unknown
version, hold and preservation conflict. Observe the actual lock wait during revocation
while a different publication commits. Compare session SELECT counts for one and five guests
and check pagination. The JDBC page uses a single indexed existence check per binding in
one statement. The installation supplies one batch of protection decisions.

The synthetic installation saves an earlier committed snapshot and retains the real changes
in a separate catalog. Restore working rows, rebuild the services and replay twice. Check
exchange, typed subject reads and protected guest operations during missing, incomplete and
verified coverage. A stale snapshot identity must invalidate a completed checkpoint.
Inject failures after audit and checkpoint writes, inspect rollback through another connection
and verify the original receipt time and backup deadline after retry. Race two publications
after both miss the same command ID. Expect one applied removal, one conflict, one receipt
and one audit on the first attempt.

Change the guest while keeping the attempt ID and expiry fixed. Check that replay leaves
the original row, audit count and checkpoint untouched. Repeat with changed entry, access
and security evidence. Replay the changes since the snapshot in separate windows with
withdrawal first and removal first for both entries and access grants. Also put removal
between first use and withdrawal. Retry each step from a fresh service and verify the same
receipt, original time, audit count and final inventory. Withhold transition evidence, change
the guest to match only the receipt or shift the grant or journal time by one microsecond.
Each mismatch must leave removal pending without advancing the checkpoint. Also exercise
an invitation issued and retired after the snapshot. Its missing denial key must prevent
certification.
Restore the submissions and scores with the guest rows. After two replays verify the exact
submission, attempt, form, policy and revision links and use the independent result grant
through the real guest access and release checks.

Inspect `quizmaker.attempt.guest.retention` by operation and outcome and
`quizmaker.attempt.guest.retention.pending.age` for overdue protected rows. Keep identifiers
out of labels. Local replay proves the server boundary. Installation authority, completeness
of the independent archive, mixed-version rollout and physical backup deletion require
installation evidence before activation. See [the recovery contract](architecture/policy-driven-quiz-execution.md#guest-retirement-and-recovery-1049).

## Bound guest attempt access (#626)

```sh
python3 -B tools/agent/verify.py test GuestAttemptAccessMySqlIntegrationTest AttemptAccessServiceTest \
  AttemptAccessMySqlIntegrationTest GuestCapabilityMySqlIntegrationTest ParticipantSubjectResolverTest \
  GuestCapabilityExchangeOpenApiTest ResultDisclosureServiceTest
```

The MySQL 8.4.13 suite runs the real guest binding, capability, resolver and attempt access
services. Its MVC fixture routes call the production guest HTTP adapter with issued credentials.
Check both transports, wrong and missing bindings, extra credentials, expiry, withdrawal and the
uniform 404 and no-store contract. Synthetic guest attempts exercise exact practice and exam
publication bindings. The result and review cases supply release evidence to the existing
disclosure service and verify withheld and allowed fields.

Race an operation against withdrawal in both orders. Wait for the actual MySQL capability row
lock and verify that a separate guest operation can commit first. Check the caller's committed
effects from a fresh transaction after failure or rollback. Hold the guest grant and the
attempt lifecycle row separately until MySQL reports a lock timeout. Both HTTP calls return 409
and the same command succeeds after the lock is released. Inject a deadlock code at the guest
grant read to verify that the service retains the retryable category. Exchange one shared
invitation twice and use identical target and entry facts to isolate the guest identity check.
The gate uses bounded scalar JDBC lookups by attempt, publication and result keys.

Public HTTP scenarios for guest starts and operation flow belong to #623, #1064 and #710. For
those local Postman scenarios, select requests from the running `attempts-v2` OpenAPI contract
and use separate synthetic guest sessions.

## Public guest invitation exchange (#801)

```sh
python3 -B tools/agent/verify.py test GuestCapabilityExchangeOpenApiTest GuestCapabilityMySqlIntegrationTest \
  ParticipantSubjectResolverTest MySqlAuthRateLimitStoreTest TrustedProxyUtilTest \
  ShareLinkRateLimitIntegrationTest ShareLinkControllerIntegrationTest OAuthCodeExchangeSecurityTest
```

The MVC contract covers the opt-in operation in the full and `attempts-v2` specifications
and API Summary. It checks the web cookie, native response, browser preflight, error
redaction, denial of mixed identities, and strict JSON rejection before the exchange service.
The MySQL fixture resolves both HTTP transports through #625 and checks a subsecond cookie
lifetime against the exact server-side expiry. It exercises a classroom of 25 or more guests,
both rate dimensions, competing instances at the last IP slot, a reached-write rollback,
and a committed replay after reconstructing the service. It also checks that the success
timer advances only after the owning transaction commits.
Run against disposable MySQL 8.4.13. The limiter and capability paths use indexed JDBC
statements and introduce no JPA relationship reads.

Alert on a sustained increase in the `unavailable` outcome of
`quizmaker.attempt.guest.exchange`. The backend operator checks shared rate-store health,
capability transactions and replica configuration. Protect credential values, IPs and command
keys in diagnostics. Any user retry after 503 retains the original key and body. Existing
access uses the normal resolver during a limiter outage.

## Initial formal-exam certificate issuance (#557)

Use disposable MySQL 8.4.13 and run the certificate, opportunity and result-release scenarios:

```sh
python3 -B tools/agent/verify.py test FormalExamCertificateMySqlIntegrationTest FormalExamOpportunityMySqlIntegrationTest ImmediateResultReleaseMySqlIntegrationTest
```

Exercise a certificate-bearing exam with one attempt, a passing grade and an explicitly scheduled
official release. Early score visibility gives no certificate. When release commits, the issuer
records one certificate with an opaque ID and the exact assignment publication, selected result
version and official release version. Replaying release leaves that certificate in place. The
manual release scenario uses the existing scoped operator contract. Check the denial before the
successful control. Formal result release keeps its existing schedule and authorization.

Redeliver the same official release event while work waits for a future date. The handler keeps
one row and the original due time. Before issuing, the worker validates the selected result's
official release and its captured rule through the same evidence reader as participant disclosure
and scheduled release replay. Exercise a missing schedule, a damaged hash, a sibling publication
of the same rule, and registration after release. Each discrepancy keeps work pending, including
when an early score already created the projection. The original configuration and timestamps
allow replay and issuance even when a newer configuration is current. Capture JDBC parameter
TRACE during the real worker call and assert that the participant, result, release and certificate
identifiers are absent.

Verify that a failing result and an unsettled retake produce no certificate, that the certificate
date is inclusive and leaves the exam deadline intact. Fresh starts for certificate policies
requiring separate approval return 422 `START_UNSUPPORTED_CAPABILITY` before recording a start.
Risk-offer requests for those policies return the same problem before persisting an offer.
Pair the denial with a successful offer and start for a policy supporting automatic issuance.
Keep exact replay and finality proof coverage for retained exams with that policy. The
approval-required portion of CERTIFICATE_FINALITY-03 needs a trusted producer of approval for the
exact result version and a durable wake-up when that approval becomes available.

V229 adds certificate evidence and a pending row written with each applicable official release.
The first attempt to issue runs after release commits. The existing formal result scheduler
processes pending rows in bounded keyset pages and uses its existing batch size and cadence.
Check rollback after a reached certificate insert, then recover from fresh transactions with two
workers contending on the same opportunity guard. A failed issuance leaves the official release and
pending work intact. A successful issuance and work acknowledgement commit together. All issuer
reads use scalar JDBC projections. The local formal-flow fixtures provide the scoped assignment
and operator authority adapters. Public certificate verification and correction-driven lifecycle
changes belong to #558 and #635.

### Certificate eligibility for ungraded activity (#643)

```sh
python3 -B tools/agent/verify.py test FormalExamCertificateMySqlIntegrationTest FormalExamOpportunityMySqlIntegrationTest CertificateLifecycleMySqlIntegrationTest AttemptSubmissionMySqlIntegrationTest
```

Check that both ungraded response-retention modes can complete and replay without creating a
numeric result, release, certificate or issuance work. The issuer fixtures commit real formal
results and releases, then simulate ungraded or missing attempt evidence in the disposable
catalog. Excluded work retains the blocking attempt while another valid certificate remains
available. With a page size of one, the worker advances across blocked work without repeating
eligibility checks. Restoring the original evidence makes the work runnable through the
existing scheduler. Outcome metrics use fixed labels and omit identifiers.

Publish a failing examination result and confirm there is no certificate or remaining work.
Apply a passing result version through the real projection, first in a transaction that
rolls back and then successfully. The rollback leaves both the grade version and work
unchanged. The committed correction queues the original release once, and processing
issues one certificate for the current result version. Replay of the correction has the
same outcome. V230 adds the nullable blocker to existing work without changing its due time.

For a risk retake with only an early score, a confirmed technical invalidation also makes the
recorded predecessor's official release eligible for reprocessing. Exercise both event orders
through the result projection and manual release services. A rollback of the technical
invalidation leaves no queued work. Both committed orders issue once for the same released
predecessor after the worker checks current selection, finality and eligibility.

An ordinary retake's release can wake issuance for a previously selected result. The worker
checks the stored activity kind of both results when they differ. The MySQL test injects a
failure at the selected result's classification read and verifies that retry issues exactly
one certificate for the selected result. A database failure keeps the committed release and
pending work available. Each classification is a scalar lookup by result and attempt keys.

## Guest participant resolution (#625)

```sh
python3 -B tools/agent/verify.py test ParticipantSubjectResolverTest \
  GuestCapabilityMySqlIntegrationTest GuestCredentialTest AttemptSubjectMySqlIntegrationTest \
  AuthenticatedSubjectResolverTest AuthenticatedSubjectResolverMySqlIntegrationTest \
  AuthenticatedSubjectResolverWiringTest AttemptTransactionsTest SafeJpaTransactionManagerTest
```

The MySQL fixture resolves already issued START credentials for practice and exams through either
dedicated transport. It checks two guests under one entry, mismatched scope and publication, a
credential issued for an incompatible guest binding, an unbound attempt, and separately scoped
result access. It rechecks rotation, the entry closure and withdrawal of execution access through
the same resolver, and verifies that reads create no subject or first-use evidence. The existing
JDBC trace fixture checks redaction after reaching real resolution queries. Both delegated lookups
use indexed scalar JDBC projections. Unit tests cover a single transport read, ambiguous guest and
registered identities, current signed-in resolution, dependency outages, safe failure messages
and bounded metrics. The contract is internal; public HTTP and Postman checks belong to the
consuming operations.

The #905 regressions exercise writable and read-only READ COMMITTED, explicit REPEATABLE READ,
and DEFAULT on a REPEATABLE READ server. Guest START and attempt resolution both require writable
READ COMMITTED. The authenticated fixture takes a snapshot of an inactive account, commits
reactivation on another connection, and then invokes the resolver. READ COMMITTED sees the
committed account, while the incompatible callers receive the typed transaction error with
zero identity SQL. A standalone lookup after the rejected call resolves the same account.

The same MySQL fixture injects a JDBC connection failure before guest commit, after guest
commit, during guest rollback, and before the read-only authenticated commit. It reaches real
identity SQL and uses Hibernate with `SafeJpaTransactionManager` in all four cases. Each failure
produces the same safe `UNAVAILABLE` reason, records one unavailable outcome, and allows a
fresh resolution after the fault is removed.

## Scoped guest access (#611)

Use disposable MySQL 8.4 with the test administrator configured according to the local verification
guide. The focused test uses its own catalog with a pre-V226 legacy link fixture. It applies
V226, seeds an existing legacy mapping and rotated credential, and then applies V227. The test
verifies that the earlier use time is carried to the root and the legacy mapping and receipts
survive without the extra fingerprint.

```sh
python3 -B tools/agent/verify.py test GuestCredentialTest GuestCapabilityMySqlIntegrationTest
```

The tests exercise current authority on both dedicated transports, malformed and conflicting inputs,
scope/publication boundaries, exact expiry, historical exchange and rotation receipts, and legacy
link withdrawal. The MySQL tests check the fingerprint index, separately committed guests, real
entry row-lock waits in both use/withdrawal orders, a second start on the same shared entry
while the first transaction holds its lock, and an independent exchange while a contender
waits. Multiple rotations preserve the original seven-day boundary and a rolled-back first use
leaves no timestamp. Reusable and one-time legacy mappings both reconcile after service
reconstruction with the original exchange receipt. With both existing and newly created legacy
mappings, each of two callers prepares and exchanges inside its own READ COMMITTED transaction.
One caller waits on the mapping and both commit distinct grants under one entry. A synthetic
trigger reaches a write between the new credential and personal invitation consumption. A fresh connection checks rollback before exact retry. First use commits with the
protected caller effect. The production repository uses scalar JDBC projections, so there is no
JPA relationship loading to measure. Existing shared-link HTTP tests still cover the legacy success
contract. Public guest HTTP and Postman checks belong to the integration issues.

## Guest attempt identity (#624)

```sh
python3 -B tools/agent/verify.py test GuestCapabilityMySqlIntegrationTest GuestCredentialTest \
  AttemptSubjectTest AttemptSubjectMySqlIntegrationTest AttemptSubjectSchemaMySqlIntegrationTest \
  AttemptAccessMySqlIntegrationTest
```

The full migration fixture builds through V227, commits an authenticated binding and applies
V228. It validates Flyway history, the real Hibernate mapping and the retained user foreign key.
The subject fixtures also exercise Hibernate create-drop and confirm that legacy user, sentinel
and null identity evidence stays unbound.

The guest fixtures use real #611 capabilities and the application binding service. They exercise
separate guests under a shared practice or exam entry, rotation and replay, mismatched publication,
wrong operation, mixed credentials and expiry. Independent transactions reach real MySQL wait
points on the capability or the attempt's primary key. Exact replay returns the winner and a
different guest fails without committing first-use evidence. An authenticated and a guest
writer also contend for the same slot in both orders. A trigger proves the insert was
reached before injecting failure. Fresh reads verify the rollback, then a separate caller rollback
and retry prove both effects use the same transaction. The user access path denies a guest row.
The schema also rejects mixed or incomplete identity columns. The JDBC trace fixture checks
redacted parameters for exam, ordinary practice and legacy practice, including the reached
legacy link lookup. The `created` and `replayed` counters advance when the outer transaction
commits. Rollback of a creation or replay contributes neither outcome, including when a waiting
guest takes the slot after the first writer rolls back. Rollback to a Spring-managed savepoint
discards observations for work after that savepoint. Earlier committed work and a subsequent
successful retry are counted. Guest lookup uses one primary-key scalar projection across both
guest rows without loading a JPA relationship. This slice has no public HTTP or Postman scenario.

## Formal exam opportunity and early score (#836)

An omitted or false `formalExam.earlyScore` leaves the current total private until the official
release is available. An explicit true applies to the authenticated learner's own total in
`GET /api/v2/attempts/assignments/{assignmentId}/formal/opportunity`, including ordinary formal
exams without certificates. The official release still follows its saved rule and the exam close.
Early score access provides no item review, class visibility, pass/fail field or release notification.

Optional `formalExam.certificate` settings capture the completion mode, positive first-start window
in seconds, risk-retake availability and any certificate date and approval requirement. The author
publishes these settings before the first start or adjustment. Each learner's opportunity captures
the exact assignment publication and starts its window at the first committed start. Certificate
retakes reuse the learner's saved question occurrence selection to keep scores comparable across
retries and seed-key changes. An assignment extension cannot move an active attempt past the
certificate window or accepted risk deadline. Existing formal exams keep their previous start contract.

`POST .../formal/opportunity/risk-offers` requires the early score opt-in and a certificate policy
that permits risk retakes. Display the returned current total, deadline and the consequence that a
valid lower score replaces it. After explicit consent, send `riskOfferId` to the formal start with
an idempotency key. `POST .../formal/opportunity/finalize` uses a UUID idempotency key and closes
remaining starts once the learner chooses to finish. The proof consumed by the certificate issuer checks
the selected result version, official release, completion and all configured certificate gates in
the consuming transaction. A submitted attempt still blocks proof while its result can change
selection. A risk commitment must settle through its result or a recorded authorized cancellation.
Automatic completion uses the authoritative passing grade even when the participant cannot see
the score. A retry stays blocked while the grade is missing from the admission read, including
when grading commits between that read and the outcome query. Score visibility and certificate
proof retain their independent checks.

Before official `PASS_FAIL` disclosure, the opportunity response omits the closure reason,
finalization time and any action hint that would reveal a hidden outcome. A deadline or exhausted
attempt allowance can still make `canContinue` false independently. An explicit learner
finalization remains visible. The HTTP regression compares the complete JSON for passing and
failing learners with the same schedule and attempt allowance, including just before release.
When attempts are exhausted and pass/fail remains private, `POST .../finalize` returns the same
`409 START_CONFLICT` for both grades without recording a manual finalization. An exact replay
of a previously confirmed finalization still succeeds. The MySQL HTTP tests check the problem
body, committed closure and idempotency key.

Cold opportunity reads prepare missing projections in bounded SQL batches. The query-count
regression measures server-side SELECTs for one and four released results, then repeats the same
reads after projection. The concurrency regression holds an actual MySQL result-scope lock and
verifies that two distinct transactions are waiting before allowing proof, correction or
invalidation to proceed.

Run the focused MySQL and HTTP tests before the canonical verification gate.

```shell
./mvnw -o test '-Dtest=FormalExamCertificateMySqlIntegrationTest#certificateProofRequiresCurrentApprovalAndOfficialReleaseEvenWithAnEarlyScore+certificateProofWaitsForACompletedOrdinaryOrRiskRetakeToBeGradedAndPublished+certificateProofRestoresThePredecessorAfterCommittedAndReplayedTechnicalCancellation+certificateProofSerializesWithConcurrentCorrectionAndTechnicalInvalidation,FormalExamOpportunityMySqlIntegrationTest#formalEarlyScoreIsAnExplicitOptInEvenWithoutCertificates+realCertificateRetakesKeepTheComparableFormAndRestoreOnlyTheCurrentRiskPredecessor+certificateFinalizeAndStartSerializeOnTheRealAllowanceGuard+automaticExamSuccessClosesAllStartsRegardlessOfEarlyScoreVisibility+firstFormalReadBatchesSqlAcrossMultipleReleasedResults,ResponseAcceptanceOpenApiTest,AssignmentDraftOpenApiTest'
./mvnw -o test '-Dtest=FormalExamOpportunityMySqlIntegrationTest#automaticExamStartCannotRaceWithAPassingGrade+formalOpportunityHttpWaitsForOfficialPassFailDisclosure+formalFinalizeHttp*'
```

## Author publication to first Learning review (#1082, stage 1)

Use JDK 17, the offline test environment and disposable MySQL. Run the scoped
tests before the full verification launcher:

```sh
./mvnw -o test '-Dtest=LearningConformanceMySqlIntegrationTest,LearningSessionOpenApiTest,QuizPublicationHttpMySqlIntegrationTest'
python3 tools/testing/context_benchmark.py verify --workers 4 \
  --output /private/tmp/quizmaker-1082-verify-RUN
```

`authorPublishesAnOrdinaryDraftAndCommitsTheFirstReviewThroughHttp` starts with
an ordinary unpublished biology draft and empty Learning storage. The #935 HTTP
acknowledgement supplies the revision IDs used for enrollment and session start.
During the session, publication B changes the question while resume keeps the
original form from A. A second author cannot enroll or resume A, and can enroll
and resume their own publication without inheriting progress. With one and three
questions, the measured SQL statement count for initial resume must be equal.
The HTTP requests join a supported `READ_COMMITTED` transaction. A separate
MySQL connection observes only the statements on the request's connection.
`QuizPublicationMySqlIntegrationTest#finalItemResumeChecksEachCapturedScheduleOnceLikeTheFinalRelease`
separately checks the bounded schedule reads when the next answer is the last.

`authorEnrollmentRollsBackAfterPartOfTheBatchAndReplaysTheOriginalCommand`
fails the second enrollment item insert. The trigger sees the first item, both
cycles, the prepared publication and the debited budget inside the transaction.
The real HTTP request returns `503` and marks the caller rollback-only. A fresh
read verifies that the enrollment, question contract bindings and command debit
rolled back. Two requests using the original ID and body return the same
acknowledgement for two active cycles in the requested order, with one debit.

A MySQL trigger records that one review event and one unit of session progress
were written before failing response receipt persistence. A fresh read verifies
that the rollback removed the writes and restored the command budget. Two
requests wait at the learner lock with the original command and body. Once the
lock is released they return the same acknowledgement, one review and one
schedule advancement. A changed rating conflicts. The OpenAPI test checks that
both the grouped and full contracts document `application/problem+json`, matching
the runtime error responses.

The [local Postman scenario](../postman/README.md#author-publication-to-first-learning-review-1082)
uses the verified JAR to check the live contract and rehearses disabling and
re-enabling against the same disposable catalog. The public audience and release
checks remain in stage 2 and require #1081.

## Sessions from private nested Learning sets (#1083)

Use JDK 17, the offline environment and disposable MySQL. Run scoped tests before the full gate:

```sh
./mvnw -o test '-Dtest=LearningConformanceMySqlIntegrationTest,LearningSessionOpenApiTest,LearningFormMySqlIntegrationTest,LearningSetMySqlIntegrationTest,LearningSessionMySqlIntegrationTest'
python3 tools/testing/context_benchmark.py verify --workers 4 \
  --output /private/tmp/quizmaker-1083-verify-RUN
```

The HTTP journey enrolls source publications and creates a parent and child through the real
operations. It compares due order with the saved form, removes an overlapping path and verifies
resume. It observes response and cycle writes before rolling back the caller, then races two
original commands and verifies one committed response and advancement. A peer session waiting on
that same step is superseded, and the separate quiz copy remains due. The test checks the same
upcoming instant in the child and quiz views, existing practice and early-review semantics,
source revocation on all replay/read paths, an explicit empty outcome and the nested start pause.
The custom test uses a published quiz, a real calendar plan and the actual response endpoint.
The deletion tests exercise both outcomes of a learner-lock race with a practice response, and
verify that deleting a set releases its captures and allows the same cycle restart command to
succeed. They inspect deletion writes before rolling back and apply V207 to a V206-style
tombstone while retaining completed forms, answers and schedules. The storage-outage test
checks 503 on start, resume, exact start replay and response, then recovers the original form
and commits a single review.

The material adapter measures selected rows and statements across one and two publications.
The HTTP suite caps MySQL statement counts on the request's connection for start, resume and
final answer with one, two and ten questions. Each cap allows five statements above its
measured baseline. These counts include per-item cycle work and repeated reads.
The form suite also applies V206 over a retained V205 single-publication session, receipt, form
and options and reads the exact records through the current repositories. The named source union
and examples are checked in the Learning OpenAPI group.

## JDBC executions during quiz import (#358)

Use JDK 17, the offline fixture environment, and a disposable MySQL instance.
Run the measured cases and the import compatibility tests from the repository root.

```sh
./mvnw -o test '-Dtest=QuizImportReferenceCacheIntegrationTest,QuizImportServiceImplTest,ReferenceResolutionServiceImplTest,QuizImportControllerIntegrationTest,QuizImportEdgeCasesIntegrationTest,QuizImportPerformanceIntegrationTest,QuizImportSecurityIntegrationTest,QuizImportExportRoundTripTest,RetainedImageMySqlIntegrationTest'
python3 tools/testing/context_benchmark.py verify --workers 4 \
  --output /private/tmp/quizmaker-358-verify-RUN
```

`QuizImportReferenceCacheIntegrationTest#importJdbcExecutionsAndCommittedRows`
runs the regular import service with fixtures of one 3-question quiz, one
50-question quiz, and three 50-question quizzes. Each item uses a shared category,
one existing tag, and two new tags. The test measures creates and updates after
fixture setup and checks committed question IDs, payloads, ownership, and links.
It reports single executions, the lengths of `executeBatch` calls by operation
and table, and reads by table, without SQL parameters or imported content. The
baseline used the same measurement cases on `f1743764` with Hibernate batch size
`1` and insert and update ordering disabled, matching the checked-in application
defaults. Both runs used MySQL 8.4.11 and Connector/J 9.1.0 with the driver's
default `rewriteBatchedStatements=false`. These figures count driver calls.

| Operation | Fixture | Baseline singles | Final singles | Final batch calls | Reads in both runs | Baseline / final time |
| --- | --- | ---: | ---: | ---: | ---: | ---: |
| Create | 1 × 3 | 15 | 15 | 0 | 4 | 43 / 17 ms |
| Create | 1 × 50 | 156 | 156 | 0 | 4 | 108 / 91 ms |
| Create | 3 × 50 | 468 | 468 | 0 | 6 | 304 / 247 ms |
| Update | 1 × 3 | 10 | 2 | 5 | 6 | 72 / 27 ms |
| Update | 1 × 50 | 57 | 2 | 7 | 6 | 68 / 52 ms |
| Update | 3 × 50 | 171 | 6 | 21 | 12 | 185 / 137 ms |

The 50-question update sent question mutations in batches of `1, 20, 20, 9` per
quiz. The quiz update and quiz-tag delete each used one single-row batch, and the
three quiz-tag links used one three-row batch. The two new tags were inserted
individually before this batch scope. Elapsed times are single local observations.
Existing quiz and question lookups stayed at one call per quiz when moving from
3 to 50 questions. Category preload stayed at one read for the import, and tag
reads were one preload plus one lookup per quiz with new tags.

The size-20 probe across all item transactions reduced driver calls for creates
but took longer in the larger create cases. The implementation uses size 20
only for `UPSERT_BY_ID` of an existing quiz when the payload contains at least two
questions and all supplied IDs are already attached. It retains an explicit
session batch size or an already-enabled factory batch size. Each import item
still owns its original transaction. After commit or rollback, a request-bound
session recovers its previous setting. A mixed update that replaces a question
and an ordinary create still take the original write path.

For three 50-question quizzes, the reached-write fault tests throw after a link
insert and after a 20-row update batch, respectively. A fresh transaction sees
only the first and third changes. The first import reports two creations and the
second reports two updates, both with a failure at index `1`. The tests verify
question and tag state, reference-cache recovery and zero writes during dry runs.

## Shared quiz generation start allowance (#269)

Run on JDK 17 with disposable MySQL and the offline provider environment.

```sh
./mvnw -o test '-Dtest=GenerationWorkAcceptanceMySqlIntegrationTest,QuizControllerGenerateFromTextTest,QuizGenerationIdempotencyMySqlIntegrationTest,QuizOpenApiContractTest'
python3 tools/testing/context_benchmark.py verify --workers 4 \
  --output /private/tmp/quizmaker-269-verify-RUN
```

The acceptance suite applies the actual allowance and active-job migrations and
uses the real job, billing, idempotency and durable work writers. The clock is
controlled at the MySQL connection. At 45 seconds a fresh command receives a
15-second retry delay; at the final microsecond it receives one second, and at
60 seconds it opens a new window. Exact replay recovers the original job after
exhaustion. A reached failure after work enrollment leaves no count, job or
reservation. While the last start is uncommitted, observe the competing command
at the InnoDB allowance lock before the existing shared FIFO sequence allocation,
and verify an independent author's committed job from a fresh transaction. The
MVC test checks the `503` response when the allowance table is unavailable and
recovers the original job through the same endpoint. With Open EntityManager
in View enabled, hold the original HTTP operation after its work is linked
and observe its exact retry waiting at the operation row. Both responses
must return the same job even when the original uses the last start. The MVC
suite checks active-job conflicts on each route and exhausted text and upload
starts with fresh, repeated and absent keys. Fresh reads prove the latter
requests create no documents or chunks. A request that passes the initial
check and loses the final check retains its prepared document for an exact
retry. The acceptance suite rechecks source ownership on replay. Use the
local Postman folder for the shared document, text and multipart upload scenario.

## Assigned completion-only activities (#1072)

Use JDK 17, the offline fixture environment and disposable MySQL.

```bash
./mvnw -o test '-Dtest=QuizPublicationHttpMySqlIntegrationTest#assignedCompletionActivity*,AssignmentContractTest,AttemptStartValidationTest'
python3 tools/testing/context_benchmark.py verify --workers 4 \
  --output /private/tmp/quizmaker-1072-verify-RUN
```

The real MVC and MySQL journey publishes a reflection, captures the roster and deadline,
issues the learner notice, starts and explicitly completes the ungraded attempt. Check that
seven required answers can complete a ten-question form after new entry closes and that
the remaining roster members have no manufactured attempts. Compare preview statements
for distinct roster sizes. Negative controls exercise the exact organization, current
access and foreign notice. After a failure at the binding write checkpoint, retry the
original command. For concurrent starts, observe two same-entrant requests waiting on the
notice row and a peer from the same roster committing before the first learner releases it.
Also hold the learner's lifecycle write lock and observe an exact replay or reopening wait for it,
then verify that both commands succeed without a MySQL deadlock. Prove that V202 rejects rewriting
or deleting a bound notice and classifies historical attempts even when the notice is missing. A
restore fixture with lost notice evidence must refuse a fresh start and preserve the original binding
and receipt. For publication, corrupt the question count or one required occurrence after a valid
publication and exercise both draft validation and revalidation at publish time.

## Completion-only publication and start (#1063)

Use JDK 17, the offline fixture environment and disposable MySQL.

```bash
./mvnw -o test '-Dtest=QuizPublicationHttpMySqlIntegrationTest#completionActivity*,ActivityContractTest,CompletionActivityStartServiceTest,AttemptStartValidationTest,AttemptSubmissionOpenApiTest'
python3 tools/testing/context_benchmark.py verify --workers 4 \
  --output /private/tmp/quizmaker-1063-verify-RUN
```

The HTTP journey publishes an immutable activity, previews its privacy notice, starts
through the canonical writer and completes one required question while leaving an
optional question unfilled. It checks the stored notice binding and participation,
the absence of assessed answers or submission, notice isolation between authorized
editors, current access on replay and stale publications. Fault injection reaches the
activity binding before rollback or loss of the successful commit acknowledgement.
Fresh observers inspect the attempt and retry with the same key and body. The race
observes the duplicate waiting on the participant's notice before an independent editor
commits on the same publication. Retained-evidence tests reject mismatched, duplicate or
malformed requirements and an incorrect total before any start. Metadata reads stay
bounded when the quiz grows. The flag tests cover controller-compatible values and the
HTTP test verifies the same policy-version error for equivalent path spellings. The
OpenAPI check covers the full specification and both operation groups.

## Adaptive decision persistence (#571)

Run [AdaptiveDecisionMySqlIntegrationTest](../src/test/java/uk/gegc/quizmaker/features/attempt/submission/AdaptiveDecisionMySqlIntegrationTest.java)
on isolated MySQL with JDK 17 alongside `AdaptiveRulesV1Test`,
`ProgressiveFormAppendPlannerTest` and `ExecutionTraceTest`. Include the
four-worker gate and the packaged Flyway upgrade with historical regressions
for V239. The internal writer has no HTTP operation. A test admission adapter
supplies the future #1149 binding and a flat policy snapshot for option order.
The fixture uses real subject, permission, response, form and trace storage.

- ADAPTIVE-04/06 excludes Q1 at admission, restores its eligibility and verifies
  Q2 then Q3 with the real v1 strategy. Recreate the writer, disable selection
  and recover both receipts. Check empty, missing and changed exclusions.
- Exercise v1 stops at four correct out of five and zero out of twenty. Compare
  SELECT counts for fresh appends after 1, 4 and 19 answers. A v2 fixture
  stops at the score threshold after one answer. Recover it with v1 installed
  and verify the original version, fingerprint, reason and unchanged form.
- At three points with a stop threshold of three, have the v2 fixture propose
  a second item. Expect `CORRUPT` and no extra item, decision or trace event.
  Retry the same command with the correct stop and replay it after restart.
  Check that the form stays at version one and the stop is recorded once.
- Keep the response ID and change a prior miss to a hit. Verify refusal before
  the strategy can turn three correct out of five into mastery. Restore the
  answer and expect item six. Change only normalized bytes or the response
  contract version and check replay denial. Reject a skipped v1 tie winner,
  a lower priority reserve and a v2 score stop after a miss worth zero.
- Race identical and competing commands. Observe the blocked writer, check
  visibility from a separate connection and advance an independent form.
  Verify current access, stale versions, changed inputs and damaged history.
- Fail the first option order insert with transaction TRACE enabled. Verify
  that the repository interceptor logs no driver diagnostics, rollback leaves
  no order and retry commits once. Inject failures after writing the item,
  updated order, trace, decision and admission head. Roll back the first
  decision with admission and a later decision with its answer. Simulate
  lost acknowledgements on both sides of commit.
  Check the stored path and trace before retry, then reconcile the original
  command. Check redaction of failures and logs.
  ADAPTIVE-05 blocks an invalid selection or shortage without issuing a grade,
  stop or cancellation. See the [integration boundary](architecture/adaptive-execution.md#adaptive-attempt-integration).

## Adaptive mastery selection (#569)

Run `python3 -B tools/agent/verify.py test AdaptiveRulesV1Test AdaptiveCoverageTest QuestionSelectionBoundaryTest`
with JDK 17 and the [executable examples](architecture/adaptive-execution.md#executable-examples).
The strategy takes server-supplied facts and has no database or HTTP boundary.

- ADAPTIVE-02 projects a flat revision with repeated occurrences and overlapping
  topics. Check that the same 20 distinct sources suffice for the proof and the
  actual 20-item path. Reject ambiguous candidate metadata.
- ADAPTIVE-03 permutes candidates with IDs ordered opposite to authored positions.
  Verify the exact source, reason and grade for each prefix, including exclusions
  and both nonadjacent reserve orders.
- ADAPTIVE-06 compares generated paths with an independent integer threshold
  check. Exercise the first stop, answer 20, invalid history, a shortage after
  five answers and rejection of a valid one-answer v2 configuration.

Keep decision persistence, command retries and participant disclosure in the
[integration checks](architecture/adaptive-execution.md#delivery-and-verification).

## Adaptive publication and coverage (#693)

Use `AdaptiveCoverageTest`, `PublishedFamilyContractsMySqlIntegrationTest` and
`QuizPublicationHttpMySqlIntegrationTest#adaptive*` with JDK 17 and the isolated
MySQL fixture. Run the
[executable examples](architecture/adaptive-execution.md#executable-examples)
and the four-worker verification gate. [Postman folder 70](../postman/README.md#adaptive-quiz-publication-693)
checks both Adaptive author operations, including the three-stage banks,
replay, stale previews, foreign authors and retirement. Run it with folder 11
to include teacher role assignment and removal. Folders 21, 22 and 61 cover
the underlying revision publication, access and difficulty contracts.

The pure checks exercise every continuation through the first possible stop
and the longest route. They cover multi-topic overlap, repeated sources,
ordered reserves, the version 1 mastery boundary and the version 2 stage limits,
points, optional result threshold and impossible passes. The HTTP fixture
checks both OpenAPI documents, discovery, authorization after revocation,
strict payloads, stale previews, concurrent publication, command conflicts,
rollback and lost acknowledgements. It measures the revision read on the
same JDBC connection for six and twenty questions using MySQL statement
and row counters. Both fixtures require three SELECTs for the revision root,
question rows and options. The configuration and receipt lookups use indexed keys.

Measure contract binding separately on the first Adaptive publication through
HTTP. For banks of six and twenty questions, MySQL Performance Schema must
show equal SELECT counts and one multi-row INSERT per bank. A new command for
the same configuration rechecks the exact bindings without inserting them
again. Replaying the original command bypasses binding. The family tests
inject failure after a batch write and force concurrent publishers to read
the same missing bindings before either reserves the questions.

Retire a topic on an excluded question and check that the five remaining
questions are still eligible. A new requirement selecting that topic returns
422. Revoking access blocks both preview and replay, even with the exclusion.
Validate grade-only and topic-only counts and gaps against the full and
`quizzes` OpenAPI 3.1 response schemas with the JSON Schema 2020-12 validator.

The populated V237 fixture copies the existing publication and form table
definitions before applying V238. Confirm neither acquires an inferred binding.
The admission test uses a transactional eligibility and allowance fixture,
observes a real lock wait and verifies rollback and historical resolution.
Participant delivery and technical cancellation require the integration
tests listed in the [delivery matrix](architecture/adaptive-execution.md#delivery-and-verification).

## Scoped question topics (#799)

Use the isolated MySQL test environment and Java 17. The focused selectors are
`TopicTagTest`, `QuizPublicationHttpMySqlIntegrationTest#topic*`,
`AttemptStartMySqlIntegrationTest#topic*+stratifiedStart*`,
`QuizPublicationMySqlIntegrationTest#bulkQuestionUpdatesCommit*`,
`BranchingAttemptMySqlIntegrationTest#topic*` and `ScenarioGraphMySqlIntegrationTest`.
The publication fixture seeds a global tag before V236 and verifies the aggregate
unknown-owner inventory and zero inferred topics. The HTTP tests exercise the real
security filter, both grouped OpenAPI documents and discovery. Each write rejects
duplicate JSON fields and trailing input before changing state. Check a corrected
create with its original command ID and a Greek prefix ending in capital sigma.

The V237 scenario tests write new questions with topics, difficulty or both, reload
and replay the graph and reject mismatched metadata in either direction. Test a
competing tagged revision committed after a repeatable-read snapshot. Verify rollback,
corrected retry and restart while retaining the original batching and lock checks.

- **TAGS-01** checks retirement, retained and removed bindings, version conflicts,
  immutable IDs and publication rollback. A failing insert after removal must leave
  the previous bindings intact. A retry of a committed command has one effect.
- **TAGS-02** checks personal ownership and separate use and management grants.
  An installation fixture authorizes exact group or organization scopes. Losing
  membership prevents further reads, writes and publication. Concurrent creates
  collide on the normalized key or resolve the same receipt. Concurrent edits with
  one expected version produce one winner.
- **TAGS-03** publishes ten questions and eleven links through one relationship
  query for the batch. A real stratified start fills two five-place quotas. Remove
  draft bindings, rename and archive catalogue entries, reload the persisted form
  and replay with a selector that fails if called. The original allocation remains
  intact and participant output omits the topic IDs.

Run the local collection folders 21, 22, 36 and 61 against the candidate build for
compatibility with publication, ownership, bulk updates and versioned difficulty.
Folders 53, 55 and 58 cover scenario publication, assigned starts and versioned rules.

## Stratified question selection (#604)

```sh
python3 -B tools/agent/verify.py test StratifiedQuestionSelectionTest SelectionEvidenceJsonTest \
  RandomQuestionSelectionTest HmacSelectionSeedSourceTest AttemptStartMySqlIntegrationTest \
  StructuredFormMaterializerMySqlIntegrationTest
```

Exercise a published bank with three recorded difficulty levels. The stratified
form of ten has 4/4/2 questions and the ordinary random form still has ten without
composition requirements. Verify exact replay, conflicting quotas under the same key,
an impossible quota, and a fault after the selection evidence insert. Fresh reads
must show the original committed form or a complete rollback. The sectioned fixture
starts from a published policy, preserves the whole case, and reopens the saved layout
after restart. Publication rejects an odd-sized form from a large bank of atomic pairs.
A published 120-question bank across five grades starts and replays a sixty-question
form with twelve questions per grade. Run the scenario with pairs from one grade
and with a cycle of mixed pairs across all five grades. The selector repeats both
compositions at bank sizes of 120 and 200 across twelve seeds and checks that cases
stay whole and a repeated seed gives the same form.
The selector fixtures also cover mixed case sizes and an impossible difficulty split
at a reachable total. Topic and joint quota fixtures cover a feasible reassignment,
strict rounding, deterministic allocation and bounded search.

Both materializers reject incorrect grades and an inconsistent candidate count.
MySQL cases swap two saved allocations or alter just the saved bank size and verify
that replay, delivery, response, submission and grading reject the discrepancy. The
section expiry worker preserves the attempt and its section journal until the evidence
is valid. Start, materialization and grading reuse the immutable revision they already
load. Replay and authorized access verify the selected grades and one index-scoped
count of the same revision in a single JDBC query. The ordinary paths add no JPA
relationship loading.

The authenticated D38 fixture starts and replays its captured `RANDOM_COUNT` form.
Impossible quotas are covered through practice and published section policies. The
formal acceptance case needs a formal assignment route with an approved stratified
policy before it can be exercised through authenticated start.

## Versioned question difficulty (#1067)

With JDK 17, the offline test environment, and disposable MySQL, run:

```bash
./mvnw -o test '-Dtest=QuizPublicationHttpMySqlIntegrationTest#versionedDifficulty*+assignedScenarioPublishesStartsAndFinishesThroughLearnerHttp,QuestionSourceMigrationMySqlIntegrationTest#difficultyMigration*,QuizImportControllerIntegrationTest#legacyImportPreservesExactDifficultyAndRollsBackAConflictingCategory,QuestionContractsOpenApiTest'
python3 tools/testing/context_benchmark.py verify --workers 4 \
  --output /private/tmp/quizmaker-1067-verify-RUN
```

The authoring cases exercise exact numbers and the existing three-value form.
They verify both extreme-grade round trips, a conflict that preserves the
question, strict integer input, the default, and access with an otherwise
authorized foreign user. The migration case starts from V204 data and compares
legacy provenance with recorded metadata. The publication cases use real
HTTP commands and MySQL to detect a 5-to-4 edit within `HARD`, count saved
snapshots after a reached failure, and replay the same publication command.
The author structure read measures statement and byte counts for two different
publication sizes. The assigned attempt retains the original grade after the
revised quiz is published. The legacy import case verifies that an unrelated
edit preserves the grade and that both a dry run and a write reject a
conflicting category. The same authoring suite reads a detached question
through confirmed source ownership and denies an otherwise authorized author
and a legacy row without authority evidence.

The import regressions in `QuizImportControllerIntegrationTest` check that
`UPSERT_BY_ID` denies a foreign question when importing into either a
new or an existing quiz. Fresh reads check the title, question text, grades,
and links after rejection. Repeating the same file by content hash preserves
grades 5 and 1 with their original question IDs. Two identical questions with
recorded grades 5 and 4 produce a per-quiz error in both modes and both
recorded rows survive. `QuizImportReferenceCacheIntegrationTest` exercises
multiple committed quiz imports and the bounded question lookup and write
budgets.

The concurrent MVC checks in `QuizImportReferenceCacheIntegrationTest` hold
the first import after acquiring its question lock and observe the second
import waiting for a quiz row in MySQL. An independent import commits while
the first remains open. Both overlapping imports then commit and a fresh
read checks the shared question ID and grade 5. A separate case inserts a
new link after the scope read and verifies `ImportConflict` and the original
quiz contents. The database-error case injects a classified conflict at the
locking statement and checks the fixed per-quiz response. The 3- and
50-question fixtures both use two membership reads per affected quiz.

## Assigned scenario start (#1075)

Run the assigned scenario HTTP and compatibility tests with JDK 17, disposable
MySQL and the offline environment.

```sh
./mvnw -o test '-Dtest=QuizPublicationHttpMySqlIntegrationTest#assignedScenario*,AssignmentContractTest,AttemptStartValidationTest'
python3 tools/testing/context_benchmark.py verify --workers 4 \
  --output /private/tmp/quizmaker-1075-verify-RUN
```

The HTTP scenario publishes an authored branching revision and creates and
publishes its assignment through the real commands. A scoped roster fixture
supplies installation authority, while the authenticated learner has attempt
permissions only. The start, exact replay, captured close, first and subsequent
delivery, explicit submit, and delivered-item grading are checked through the
production services. The authorization negatives include a different learner
with attempt permissions and withdrawal of the current assignment grant. The
rollback test reaches the binding write before injecting a failure. The race holds
one learner's write while a peer commits on the same assignment, then loses the
first learner's commit acknowledgement and retries the exact start. The worker
runs just before, at, and after the closed interval boundary and retains one
submission. Release and review disclosure remain gated before activation.

## Author scenario publication and preview (#1074)

With JDK 17 and disposable MySQL in the offline environment, run the author HTTP and
graph tests before the full verification.

```sh
./mvnw -o test '-Dtest=QuizPublicationHttpMySqlIntegrationTest#scenario*,ScenarioGraphValidatorTest'
python3 tools/testing/context_benchmark.py verify --workers 4 \
  --output /private/tmp/quizmaker-1074-verify-RUN
```

The HTTP tests publish from a real flat revision and evaluate full-credit and fallback
branches using option IDs returned by preview. They verify replay after republication,
current-author and question-source denials, graph validation, live schemas, and concurrent
requests for one command. Faults after the graph, contracts and receipt were written
exercise rollback and a lost acknowledgement. Fresh observers check the durable rows.
The query comparison uses graphs with three and twenty-one question occurrences. Bulk
content, source authorization and contract reads use the same statement count below
the batch limits, with returned rows and bytes growing with actual graph size.
The publication tests measure binding SQL separately for the same sizes on initial
publication and on a new publication that reuses exact existing bindings. The
latter requires zero binding writes. Additional HTTP regressions hold real
question-revision locks, corrupt or remove a committed binding in the disposable
catalog, and check diagnostic paths against the authored JSON order.

## Protected scenario inspection (#1077)

Use JDK 17, disposable MySQL and the offline environment.

```bash
./mvnw -o test '-Dtest=QuizPublicationHttpMySqlIntegrationTest#scenarioVersionTwoUsesCommittedOccurrencesAndExcludesRoutingChoiceFromTheGrade+scenarioInspectionAppearsInFullAndGroupedOpenApi+scenarioInspectionChecksIndependentOperatorGrantsOnEveryPage+assignedScenarioStartRollsBackAndReconcilesRacesThroughTheOriginalKey,ScenarioInspectionServiceTest,ParticipantAttemptViewActivationTest,ScenarioGraphValidatorTest,ExecutionAuditMySqlIntegrationTest'
python3 tools/testing/context_benchmark.py verify --workers 4 \
  --output /private/tmp/quizmaker-1077-verify-RUN
```

Use the real publication, assignment, response, advance and submission writers.
Compare the Programming route with its authored alternatives and original revision.
Exercise scoped history, graph-only access, a grant for the wrong organization,
revocation between pages and participant isolation. Verify that revocation waits
until the audited read commits. A failure after the actual audit fact and outbox
inserts rolls both back. Observe durable state from a new transaction. The history
projection reads one and five committed decisions with the same statement count.
The existing path verifier checks the whole bounded prefix before the page query
loads its transition and response references. Neither step selects response
payloads. The timed assignment test reads the captured v1 graph after expiry and
denies a conflicting completion cause, version mismatch and missing receipt.
The v2 journey observes a default-only item waiting on an answer referenced by
a later rule, then accepts the answer and confirms that both views can progress.
The transaction checks exercise incompatible Repeatable Read and a reached audit
failure in Read Committed. A fresh transaction finds neither caller marker.
The operator fixture checks independent graph and history grants, exact scope and
purpose, and access withdrawal before continuation. A separate guard test denies
installation setups with a missing or ambiguous authority provider.

## Versioned scenario rules (#1076)

With JDK 17, a disposable MySQL and the offline environment:

```sh
./mvnw -o test '-Dtest=ScenarioGraphValidatorTest,PracticeReviewProjectorTest,QuizPublicationHttpMySqlIntegrationTest#scenarioVersionTwo*+scenarioRejectsInvalidGraphs*,BranchingAttemptMySqlIntegrationTest'
python3 tools/testing/context_benchmark.py verify --workers 4 \
  --output /private/tmp/quizmaker-1076-verify-RUN
```

The HTTP scenario publishes a scored opening and a Programming/Design choice,
previews the three-point threshold, and uses the real assignment and participant
commands to complete the Programming path. A repeated question revision occupies
separate form items. A fresh database read confirms the selected terminal and the
earlier response references. The automatic result contains the three scored items,
and replay preserves the exact grade. A choice before any scored item, foreign
options, an unanswered fork and an unrelated participant exercise denial paths.
Additional fixtures release a graded result and read the attempt and review over
HTTP, reject conclusively unreachable edges, and publish exact decimal thresholds
including 10.0. They verify strict stored types, substitution of an earlier response
from the same attempt, rollback and unknown acknowledgements, and a real overlap
between two advance calls. The long-path case compares statement counts for
two and 36 earlier answers and verifies replay without loading response payloads.
Further HTTP cases reject contradictory single-choice conditions and defaults covered
by all published options, with a third option as a positive default control. They
compare preview with the stored execution path when an earlier answer is available
on every selectable route. A reachable bypass still fails publication. The revision
publication test asserts v2 tags for rejection, insert and exact replay.
Sequential forks reject contradictory track requirements and retain both options after
a merge. The HTTP fixtures check both an earlier winning rule and its default, compare
preview with the committed learner route, and reject an impossible multi-choice
conjunction while exercising its compatible counterpart.

## Prepared sectioned attempt conformance (#711)

With JDK 17, the offline environment and disposable MySQL, run:

```sh
./mvnw -o test -Dtest=StructuredFormMaterializerMySqlIntegrationTest,SectionedAttemptStartActivationTest,ResponseAcceptanceOpenApiTest,SectionProgressOpenApiTest,AttemptSubmissionOpenApiTest
python3 tools/testing/context_benchmark.py verify --workers 4 \
  --output /private/tmp/quizmaker-711-verify-RUN
```

The Grammar and Vocabulary journey starts both attempts through the v2 HTTP
operation on one published revision. The first run recovers the saved start
while new starts are paused, delivers the Grammar case, accepts and replays an
answer, and finishes with explicit confirmation. It reaches a failure after the
release write, observes the durable grade and absent release, and reads the
result after the restarted worker publishes it once. The second run reaches the
saved Vocabulary deadline before delivery and uses real expiry to create one
submission and one result. Existing section and flat-practice suites cover
section-only and whole-attempt expiry, break boundaries, editable response
finalization, concurrent completion, rollback, legacy behavior and access
changes. The HTTP reads expose only the released total for an authorized
section participant.

The section answer regressions publish a real FILL_GAP question and verify that
semantic rejection marks the caller's READ COMMITTED transaction rollback-only.
The field diagnostic requires authorized delivery. The database fault cases
reach revision and binding reads, section progress and the authoritative timer.
They preserve unavailable, retryable and in-progress classifications, compare
durable state, and retry the exact command after restoring the database path.

## Public practice start and result processing (#609)

Run with JDK 17, cached Maven dependencies and disposable MySQL 8.4 using the
offline fixture environment. Start with the HTTP, contract and transaction paths
owned by public practice, then run the complete four-worker verification.

```sh
./mvnw -o test '-Dtest=ResponseAcceptanceMySqlIntegrationTest#publicPractice*+publicStart*,ResponseAcceptanceOpenApiTest,ResponseAcceptanceActivationTest,AttemptStartValidationTest'
python3 tools/testing/context_benchmark.py verify --workers 4 \
  --output /private/tmp/quizmaker-609-verify-RUN
```

The public journey exercises the real start, feedback, resume, submit and release
writers. Its reached SQL failures prove rollback at start and after a release write.
A new processor recovers the unreleased committed grade. The competing worker test
holds the submitted intent for one participant and observes another participant's
committed release before it unlocks. Internal attempts with the same practice
preset are excluded by their saved start binding. Revocation before release leaves
one grade and zero release events, and restoration publishes that grade once.
A separate test observes a revocation waiting on the grant lock before publication
commits. The bounded-pass test keeps submitting work during a poll series and
verifies that the same worker revisits a failed release. Activation tests check
all six controller flags against absent values and alternate boolean spellings.
Legacy HTTP regressions remain
in `LegacyCompatibilityHttpIntegrationTest` and `LegacyAttemptTimeoutMySqlIntegrationTest`.

## Recording upload (#317)

Anna sends a bilingual lecture with zero available tokens and no quiz creation
grant. With `quizmaker.recordings.upload-enabled=true`, the `media` operation
`uploadRecording` accepts an authenticated `POST /api/v1/recordings` with exactly
two multipart parts and no query parameters.

| Part | Example | Rule |
| --- | --- | --- |
| `commandId` | `f74cb0ab-bb48-490d-afb7-c50c6b0ef71e` | UUID text. Generate once per new submission. |
| `file` | `lecture.mp4`, `video/mp4` | Nonempty file with a matching [bare MIME and suffix](#recording-mime-configuration-282). |

Resolve the owner, scope and current `TRANSCRIPTION_CREATE` on the server.
The 202 receipt contains `recordingId`, `uploadedAt`, `expiresAt` and `bytes`.
The original deadline is 24 hours after admission. A lost response on web or
iOS requires the same UUID, file bytes and normalized format/MIME. The server
returns the historical receipt even at quota or after disposal. Replaying it
grants no access to the original and never extends expiry. The separate status
route remains independently controlled. No offline admission is available.

| HTTP | Client action |
| --- | --- |
| 400 / 415 | Correct the form or unsupported declaration. A later [inspection failure](#asynchronous-recording-inspection-1031) belongs to the owner's progress. |
| 401 / 403 | Sign in or resolve permission and scope before resubmission. |
| 409 | For `recording-upload-busy`, repeat the exact submission later. For `idempotency-conflict`, recover the original request or start an intentionally different command. |
| 413 | Check both the 250,000,000-byte file and 250,065,536-byte request limits. |
| 429 | Wait for an unconfirmed slot to become available. The initial limit is three per account. |
| 503 | The commit may have succeeded. Reuse the original UUID and file. |

Send a nonempty `boundary` parameter and finish the body with the matching closing
delimiter. A missing or blank parameter and a file part cut off before its delimiter
return 400 before storage or quota use. An I/O failure writing temporary parts or
the private object still returns 503.

Tomcat can return both parts if the last boundary token is complete but one or
both final hyphens are missing. The server uses the servlet parts without parsing
the body again. A 202 acknowledges the file bytes Tomcat delivered. It cannot
certify the original client file or the multipart framing. For these two endings,
the HTTP tests compare the stored WAV byte for byte and repeat the command with
a complete delimiter. Expect one receipt, one occupied slot and one inspection.

Run on JDK 17 with offline providers, FFmpeg and disposable MySQL.

```sh
./mvnw -o test '-Dtest=RecordingUploadControllerTest,RecordingAdmissionMySqlIntegrationTest#httpAdmission*'
./mvnw -o test -Dtest=RecordingAdmissionMySqlIntegrationTest,RecordingUploadControllerTest,RecordingUploadMvcTest,RecordingStatusMvcTest,RecordingMimePropertiesTest,RecordingUploadValidationTest
```

The HTTP cases use embedded Tomcat, real authentication, Flyway, MySQL and
controlled inspection. Only the recording servlet has the larger limits.
Servlet parts spool to disk and the admission service streams the original
outside database transactions. Budget space for concurrent proxy buffers,
temporary parts and private objects. Track request statuses separately from
the [admission metrics](#private-recording-admission-1030). A 415 never enters
the storage service. Check 503s against storage availability and recovery
outcomes before resubmitting. Keep request bodies, names and identifiers
out of logs and metric labels.

**Activation.** Leave the switch off until V184 and V186–V189 are present,
shared private storage, current scope, cleanup, inspection scheduling,
[restore controls](#temporary-recording-recovery-1057) and owner status are
operational, and #846 is ready. Apply the exact-location
limit and 413 problem response from `server/local/nginx.conf` to the deployment
gateway with its existing upstream and trusted proxy headers. Preserve the
ordinary 150 MiB default. Prove exact size with multipart overhead, one byte
over, ordinary document limits and concurrent capacity through the actual
ingress before exposure. Disabling upload removes the route and its discovery
entry. Keep workers and cleanup running for already accepted sources.

## Recording ingestion conformance (#298)

Anna selects the Russian track of a bilingual MP4 lecture. The integration
test uses distinct tones for English and Russian. It compares the WAV samples
available to the offline transcription port with an independent decode of
the second audio track. An exact upload replay keeps the inspected revision.
Only a valid confirmation, reservation and claim fixture permits conversion.

Run on JDK 17 with [local FFmpeg](#internal-recording-conversion-279), the
offline test environment and disposable MySQL. Allow temporary disk space for
the input, staged original, decoder copy and PCM output of a full-size WAV.

```sh
./mvnw -o test '-Dtest=RecordingAdmissionMySqlIntegrationTest#ingestion*'
./mvnw -o test -Dtest=RecordingAdmissionMySqlIntegrationTest,RecordingUploadValidationTest,RecordingUploadMvcTest,RecordingStatusServiceTest,RecordingStatusMvcTest,SourceProgressServiceTest
```

**INGESTION-CONFORMANCE** uses real admission, controlled inspection,
selection, routing and conversion for MP3, M4A, WAV, MP4 and WebM. The
250,000,000-byte, 120-minute WAV exercises ordered, size-bounded parts.
Each second starts with a distinct sample. The port compares every part's
PCM bytes against one continuous read of the original audio. Repeating the
first twelve minutes in place of minutes 24–36 fails even with correct metadata.
One excess byte fails admission. One excess sample at the same byte limit
fails inspection. Neither case reaches the port. The same suite covers
denied access, selection conflicts, stale funding and revocation.
`RecordingUploadMvcTest` keeps text uploads working and recordings out
of the existing document and quiz upload routes.

**INGESTION-FAULT-MAPPING** checks the exact converter result and the
owner's status and progress for each corresponding workflow snapshot.
Both confirmed failure categories retain their distinct part outcomes.

| Port outcome | Conversion | Supplied stage and expected owner state | Activity |
| --- | --- | --- | --- |
| Identified transcript | `COMPLETE` | `PUBLISHING` | `RUNNING` |
| Temporary failure | `FAILED` | `PROVIDER_UNAVAILABLE` | `UNAVAILABLE` |
| Permanent failure | `FAILED` | `DEFINITIVE_FAILURE` | `FAILED` |
| Unknown acceptance | `UNKNOWN_ACCEPTANCE` | `RECONCILIATION_PENDING` | `RECONCILING` |

Reconstructing the projections and polling again must preserve the state
without another dispatch, a transcript reference, settlement or quiz generation.
The test supplies private storage, scope, stage authority and the post-conversion
snapshot. #846 owns the writer connecting conversion to committed state, real
funding, restart recovery and retained delivery. #317 owns HTTP admission.
These offline checks establish neither deployment capacity nor paid activation.

## Confirmed recording routing (#295)

Anna selects the second audio track of a bilingual MP4 lecture. The Russian
track has audio ordinal 1. Upload, selection and a price offer leave the
converter idle. Only a committed confirmation with an active reservation and a
live execution claim allows the workflow to submit that track for conversion.

1. The worker calls `ConfirmedRecordingService.convert` with the stage ID and
   claim ID outside a transaction. The workflow supplies `RecordingRoutingAuthority`.
   Its non-locking lookup locates the stored owner and revision. Under the router's
   READ COMMITTED transaction, lock the current grant and scope, source,
   inspection, then stage and funding. Withhold missing, cancelled, unresolved,
   superseded and replayed work. A historical billing receipt alone cannot establish
   a current hold. The hold and stage must agree on the entire confirmation.
2. Compare the committed RUNNING lifecycle and the READY inspection separately.
   The inspection version remains the one captured at confirmation. Changing tracks
   and switching back before confirmation invalidates an earlier selection even when
   its duration is identical. Open only the guarded private revision outside MySQL.
   Recheck after opening and before resolving each segment. A busy guard returns
   `BUSY`. A short or oversized storage read cannot authorize a provider call.
3. Pass the original configuration and the deadline derived from the persisted
   first execution time to [the converter router](#internal-recording-routing-280).
   For an execution started at 13:59:59 with upload expiry at 14:00, the deadline
   is 14:09:59. At that deadline the worker cannot start another conversion.
   Under the segment locks, resolve only an exact saved part or a dispatch ID from
   the stage plan. If the budget expires while waiting for a segment lock, the
   segment transaction rolls back and routing records `DEADLINE`. The converter
   keeps earlier receipts, including a saved part returned at the deadline,
   and blocks any new dispatch.
   The adapter still requires a separate physical dispatch permit.
4. Preserve the returned parts and provider evidence even on failure to close the
   reader. Reconcile `UNKNOWN_ACCEPTANCE` before any further paid attempt. The
   `recording.routing` timer groups elapsed time by outcome. `COMPLETE` describes
   conversion only. It never records a delivery, charge or generation request.

Run on JDK 17 with offline FFmpeg and disposable MySQL.

```sh
./mvnw -o test '-Dtest=RecordingAdmissionMySqlIntegrationTest#confirmedRoute*,RecordingConversionRoutingTest,RecordingUploadMvcTest,TranscriptionAccessMySqlIntegrationTest'
```

`UPLOAD-ROUTING` exercises private admission, inspection, selection, the real
converter router and FFmpeg with an offline transcription double. The WAV and
bilingual MP4 fixtures produce 500 ms and 750 ms of selected audio respectively.
`UPLOAD-ROUTING-FAILURE` uses a typed converter double to preserve failures
and partial results. Storage, scope, stage authority and funding are fixtures.
Without a workflow authority the internal entry point fails closed. #298 owns
broader ingestion conformance. #846 must supply durable claims, reservation
checks, dispatch permits, recovery, delivery and settlement before activation.

## Asynchronous recording inspection (#1031)

Anna uploads a bilingual lecture at 14:00 UTC on Monday. Only speech is used.
Slides and other images are excluded. With no balance and no quiz creation grant,
Anna can return, select the Russian track and review the result before payment.
The unconfirmed original expires at 14:00 UTC Tuesday, even after a change or retry.

### Internal integration

1. Call `RecordingAdmissionService.admitForInspection` with a command UUID, borrowed
   stream and declared format and MIME. #317 owns the HTTP checks. Admission
   commits a pending inspection with the source. Exact upload retries use the
   same command, bytes and normalized declaration. The original `admit` method
   remains staging only. Old receipts have no implicit media declaration.
2. Drive `RecordingInspectionWorker.inspect` independently of the request. Start
   at a null cursor and pass each returned cursor to the next call until null.
   Pages examine at most 100 entries plus one lookahead. A new pass can start
   at null after restart. A busy object defers its item. Discovery and validation
   share 600 seconds from the claim. The worker has another 30 seconds to
   record the outcome. For a 14:00 claim, a timeout at 14:10 leaves Anna's
   recording in `PROCESSING_UNAVAILABLE` until she retries. If the process
   crashes without committing an outcome, recovery can begin at 14:10:30.
   Both deadlines are capped by the original expiry. At or after `claim_until`
   the worker cannot publish, even if the token is unchanged. If the deadline
   passes during the writes, both versions roll back. Neither inspection nor
   recovery starts the paid execution budget.
3. Call `RecordingInspectionService.read` as the current owner. The worker checks
   the admitted account, grant, scope and version independently of a login
   session. It commits the claim before opening storage, checks again after
   opening and before publication, and holds no database locks during decoding.
   The storage guard must support reopening the same immutable generation.
   Discovery and validation use bounded separate passes on a sole track.
   Each pass must read the admitted byte count before its verdict can be
   trusted. A short, empty or oversized storage read results in
   `PROCESSING_UNAVAILABLE`. Preserve the original, choice and expiry for
   explicit retry, even if the decoder rejected the partial copy.
4. For `TRACK_SELECTION_REQUIRED`, pass the recording ID, revision ID, observed
   version and zero-based **audio** ordinal to `select`. Language codes are
   optional hints. An absolute container stream number can identify a different
   track. A sole original track is automatic. The last remaining alternative
   after a rejection still needs explicit selection. A silent or fully invalid
   original releases its slot and enters cleanup. For MP4, M4A and WebM the
   decoder reads the track list from container headers. Packet validation
   is specific to the chosen stream. For example, a damaged first packet
   in Russian must leave an intact English track accessible. For multi-track
   WebM, copy the chosen audio packets and timestamps into a private WebM
   without re-encoding. Run normal stream analysis on that track alone.
   A 505 ms Opus clip encoded from 16 kHz must yield 24,240 native samples
   at 48 kHz and 8,080 mono frames at 16 kHz after trimming. Keep the original
   audio ordinal and original byte count in the verified result.
5. For `PROCESSING_UNAVAILABLE`, request `retry` explicitly with the same source
   identity and observed version. Polling never requeues work. Current access,
   lifecycle and expiry take precedence over replay. The last accepted command
   can be repeated with its original version and payload to recover current
   progress. Changed input on that version conflicts. An earlier command cannot
   undo a later selection.
6. `Progress.beforeOffer()` maps pending, choice and failure states to #296.
   `READY` means measured evidence exists. The workflow supplies its own committed
   offer for HTTP projection. Call `forQuote` inside the writer transaction to
   lock the current owner, source and inspection. Preserve both duration integers
   and the returned version with the offer. #846 must recheck that version at
   confirmation and invalidate old offers on a switch, including A to B to A.
   [Selection decisions](architecture/decision-register.md#recording-inspection-and-selection-1031)
   leave the original window and all charging rules intact.

V187 adds an empty inspection table keyed by private revision. Apply before
enabling the writer. There is no document backfill. Existing writers can still
stage originals. During rollback pause inspection admission and workers and
keep the table, receipts and objects for forward recovery. Keep cleanup for
inspection-owned originals on a compatible version. The index supports bounded
cursor reads even when every item is pending.

Watch `recording.inspection.backlog.sample` (page plus lookahead) and
`recording.inspection` (elapsed time by outcome). Investigate sustained
`BUSY`, `CONFLICT` and `PROCESSING_UNAVAILABLE` separately. The probe reads
audio indexes and language only, caps its report at 1 MiB and fails closed on
unavailable measurements. No diagnostic text or paths are returned.

Run the offline FFmpeg and disposable MySQL suites on JDK 17.

```sh
./mvnw -o test -Dtest=RecordingCapsTest,RecordingUploadValidationTest,RecordingStatusServiceTest
./mvnw -o test -Dtest=RecordingAdmissionMySqlIntegrationTest,TranscriptionAccessMySqlIntegrationTest,RecordingStatusMvcTest
```

The tests supply storage and current scope. Activation still requires the
production implementations, an independent worker driver, dedicated admission
(#317) and integration of [confirmed routing](#confirmed-recording-routing-295)
with status, offers, capacity and delivery (#846). Keep the HTTP status flag
disabled until the real reader exists.

## Private recording admission (#1030)

Anna uploads a lecture at 14:00 UTC on Monday without enough funds. The internal
service returns a recording ID, exact private revision, owner, scope, original time,
measured bytes and a Tuesday 14:00 UTC deadline. At the deadline she cannot use
an unconfirmed original, even when physical deletion is delayed. A definitive
failure Monday at 18:00 leaves 20 hours for a new explicit confirmation.

- Set `quizmaker.recordings.admission.max-unconfirmed` to a positive integer
  consistently on every instance. The default is three per account across scopes.
  A writing claim occupies a slot. Pending inspection, selection, a quote and
  insufficient funds leave it occupied. A confirmed operation releases it.
  [Failure, invalidity and cancellation](architecture/decision-register.md#temporary-recording-originals-1030)
  determine whether it counts again. A GONE receipt never occupies a slot,
  even if the clock moves back across the original deadline after restore.
  Lowering the cap never evicts existing sources.
- Call `RecordingAdmissionService.admit` without a surrounding transaction.
  Supply the same command UUID and identical original bytes on retry. The caller
  closes the input. The account and current scope come from server authorities.
  After access checks a pending write returns `BUSY`, a changed body conflicts and
  an exact retry recovers the historical receipt even at quota or after disposal.
  A replay never grants access. Use `available` for current eligibility and
  `read` for guarded inspection of the exact revision. The inspection consumer
  must recheck the revision, authority and deadline before committing results.
- Admission owns short READ COMMITTED transactions. Lock the account/grant,
  current scope, restore coverage, quota row and source in order. Stream the original outside MySQL
  through [the measured byte check](#measured-recording-limits-297). Compute the
  submission digest once per incoming stream for command comparison. No stored
  object is reread for replay or version checks. Recheck the owner and permission
  at publication. A failed publication can only abandon a still-writing claim.
- The stage writer must serialize on the same owner and source before locking
  stage evidence and call `RecordingCleanupService.synchronize` in its transaction.
  Provide the current schema-1 fact with the exact source and a monotonic version.
  Pending starts at zero. Confirmation before expiry enters RUNNING. A provider
  callback alone cannot establish delivery. UNKNOWN retains recovery evidence.
  DELIVERED requires a durable, owner-readable transcript ID. Only a terminal
  decision with recovery complete can dispose of that original early. Preserve
  the transcript reference separately through deletion and replay.
- Call `sweep` outside a transaction with a positive page size. Each call examines
  at most 100 candidates. Pass the returned cursor to continue,
  then start another pass at null. An interrupted pass can restart at null.
  Inspect `recording.cleanup` outcomes, `recording.cleanup.backlog.sample`,
  `recording.admission`, `recording.admission.occupied` and
  `recording.admission.bytes`. The backlog sample is page-sized with one
  lookahead. Repeated deferrals warrant checking storage availability and stage
  evidence. A committed delete intent fences reuse. Repeating a delete after
  a lost reply only targets that revision. Never infer expiry from a missing fact.

V186 adds empty tables and indexes. Existing upload and billing writers need
no backfill. Apply the migration before any new writer. Keep source metadata,
receipts, guards and cleanup capability through rollback. Preserve private
objects until forward recovery can establish their committed disposition.

The test supplies server scope, an exclusive generation-aware storage fake and
controlled lifecycle facts. Production needs shared private storage with crash
fencing, a current scope resolver and an authoritative lifecycle writer before
activation. No schedule, HTTP upload, paid processing or status flag is enabled.
#1031 owns asynchronous inspection, #317 owns transport, #846 owns real
confirmation and delivery races and #844 owns retained transcript erasure.

Run on JDK 17 with the offline environment and disposable MySQL.

```sh
./mvnw -o test -Dtest=RecordingCapsTest,RecordingStatusServiceTest
./mvnw -o test -Dtest=RecordingAdmissionMySqlIntegrationTest,TranscriptionAccessMySqlIntegrationTest,ContextTestManifestTest
```

## Temporary recording recovery (#1057)

Use JDK 17, offline providers, local FFmpeg and disposable MySQL 8.4.

```sh
./mvnw -o test -Dtest=RecordingHistoryTest
./mvnw -o test -Dtest=RecordingAdmissionMySqlIntegrationTest,RecordingStatusMvcTest,RecordingStatusServiceTest,SourceProgressServiceTest,ExecutionAuditMySqlIntegrationTest
```

**Working originals.** Call `RecordingCleanupService.preview` or `sweep`
outside a transaction. Use the same cursor and positive limit to compare
unchanged pages. The inventory grant covers the queue. Each candidate needs
a current scoped grant and a known temporary purpose. Each page examines
up to 100 sources plus one lookahead. Advance past deferred items and revisit
them on a new pass. The preview leaves claims, receipts and bytes untouched.
The worker rechecks eligibility under short READ COMMITTED transactions.
The source writer still calls `synchronize` within its own transaction.

For an admitted source, commit the deletion fence and V188 intent receipt
with scoped #698 audit before independent journal and object operations.
The immutable revision identifies the action. Reuse the same intent on retry.
Record the actual first erasure time even after a lost reply. Keep work pending
if the store cannot establish that time or a reference or hold changes.
The intent keeps its first protection version. Each new attempt rechecks
purpose, authority, references and holds. Once a scheduling hold ends,
a fresh CLEAR grant may have a higher version. Recheck that attempt's actor
and version before erasure and again before committing completion.
Use `RecordingRecoveryService.progress` for working, replay and backup states.
Inspect `recording.cleanup`, `recording.recovery` and
`recording.removal.pending.seconds` by bounded outcome or age only.
The original erasure time fixes the backup deadline. Escalate pending cases
at that deadline to the installation operator.

**Restore.** Fence writers and workers throughout the import. Supply
`RecordingRestoreContext` independently of the restored database. Only
positive identification of a live catalog permits an empty list. A restored
scope requires an authenticated window including a fresh restore ID, even
for zero actions. Bind each expected position to the snapshot and lineage,
the admitted source and inspection versions or verified absence, the original
disposal evidence and the next digest. The chain covers bounded metadata.
Never derive its trusted head solely from the exported journal.

Call `RecordingRecoveryService.replay` outside a transaction with the same
owner and restore ID until complete. Each call processes up to 100 entries.
For an included copy remove only the exact guarded generation. An excluded
copy requires both trusted inventory and confirmed absence in the store.
Stop on a gap, changed version, unresolved work or disputed preservation.
The committed checkpoint, source disposition, receipt and audit advance
together. Verify all affected account scopes before admitting against the
shared quota. The recording-v2 chain also authenticates the original command,
byte count, admission digest and normalized media declaration. Reuse the
digest computed on upload. Never reread a stored recording to rebuild it.
Treat earlier windows lacking this evidence as incomplete and obtain a
fresh certified import before reopening access.

If the database snapshot predates admission, check the owner and command
for collisions before file removal. Recreate only the terminal GONE receipt
and, where applicable, a finished inspection. An exact retry returns the
original 202 receipt, even at quota. Changed bytes or a changed declaration
return 409. The inspection ends in INVALID_SOURCE for an invalid video,
EXPIRED for an expired original, or CLOSED for cancellation or delivery.
All three states leave the inspection queue, including after repeated replay.

For a FAILED snapshot, a later cancellation, invalid result or delivery
requires room for two version advances, one for the new confirmation
(RUNNING) and one for its result. If the original expires with the failure
still current, its processing status stays DEFINITIVE_FAILURE with no
reuseUntil. Only expired PENDING work reports EXPIRED to the owner.
Compare the status before restore and after two replay calls, then verify
that the owner can upload a different recording.

**Evidence and rollout.** The MySQL tests restore a committed pre-removal
snapshot and files, reopen the worker with fresh Spring contexts and consume
independent evidence written by cleanup. They check protected reads before,
during and after replay, expiry to the nanosecond, scoped grants, preservation,
a paused worker, an independent owner, uncertain commits, a retained transcript
reference and a real outstanding reservation. SQL tracing checks page cost,
batched scope reads and redaction. The tests use local storage, journal and
control doubles and typed stage facts for #846.

Apply V188 before use. It adds empty tables without inferring history for
old `GONE` rows. V189 appends CLOSED to the inspection enum. Pause writers
and allow space for MySQL to copy the table while altering the column used
by the stored due time. Upgrade readers before writing CLOSED. Stop older
cleanup writers before collecting coverage.
After writes, retain receipts and apply compatible forward fixes. Before
activation, prove that every restorable store is inventoried and unpublished
partial writes and aborted claims are excluded. Provide independent durable
intent and completion storage, authenticated restore control, a guarded store
with first-erasure evidence, and a local authority that protects references
and holds through commit and honors committed fences. Keep access closed
when coverage is uncertain. #1058 verifies real recovery and backup expiry,
#844 owns retained sources and #851 coordinates account deletion.
The disposable upload fixture identifies only its own fresh catalog as live.

## Transcription billing (#308)

For a 1,820-second lecture at an illustrative ten tokens per minute, Anna sees an
offer of 304 tokens even with only 100 available. A refused confirmation moves
nothing. After a 400-token top-up, confirming that same live offer leaves 196
available and 304 reserved. Delivery settles 304 once. Cancellation before delivery
or definitive failure restores 500 available. Neither provider success alone nor
an uncertain publication result releases or charges the reserve.

### Recording workflow integration

1. The recording service supplies [the quote authority](#internal-transcription-quotes-306).
   Resolve the current owner, scope, visibility, selected revision and command under
   the stage lock. The #846 implementation must serialize confirmations by
   `(ownerId, commandId)` across recordings and protect each offer through commit.
   Reusing the command for another offer must fail with
   `CONFLICT` before checking funds. An exact retry returns the original receipt
   even after expiry. A missing or uncertain commit requires reconciliation.
2. In the command transaction call `TranscriptionBillingService.reserve(Confirm)`.
   It checks `TRANSCRIPTION_CREATE`, validates consent through the quote service,
   locks the owner's balance and checks the deadline again after waiting. Store
   the returned reservation ID and confirmation with the stage transition before
   committing. A replay returns the original receipt. Skip dispatch on replay.
   A rejected transaction must roll back. Retry the same command and body after
   an ambiguous acknowledgement. Never hold these locks during a provider call.
3. For recovery call `reconcile(reservationId)` using the stored reference.
   `TranscriptionOutcomeAuthority` supplies one committed decision for that
   confirmation. Keep its winning version and transcript reference stable after
   later events. `PENDING` and `UNKNOWN` leave the reserve open. A missing reader
   fails with `UNAVAILABLE`. A conflicting or invalid receipt cannot change funds.
   Duplicate JSON fields in `confirmation_v1` cause `INVALID_EVIDENCE` on both
   replay and reconciliation. The reserve stays open until valid evidence is restored.
   Only a new committed debit feeds [settlement metrics](#internal-transcription-metrics-312).
   The recording workflow (#846) owns the reader, dispatch, recovery and emission.

MySQL locking reads run in the caller's transaction for reservation and in a
participating or new transaction for reconciliation. Acquire the account and
grant for a user command, then stage evidence, balance and billing receipt.
Keep balance mutations in this boundary. The scalar JDBC writes increment the
shared balance version. Refresh any previously loaded JPA balance before reuse.
Unique owner/command and owner/offer keys protect first writes. The separate
reserve table keeps the quiz timeout sweep away from undecided recordings.

### History and rollout

V185 appends `TRANSCRIPTION` to the ledger source enum and creates an empty
reservation table. No history rewrite or backfill is required. Deploy the
migration and compatible readers before enabling a writer. Older JVMs with a
closed enum cannot read new rows. If pausing activation, preserve the migration,
ledger and outstanding evidence and keep a compatible recovery reader. Use a
forward fix after the first new row. Paid processing remains inactive here.

With bearer authentication and `BILLING_READ`, use
`GET /api/v1/billing/transactions?source=TRANSCRIPTION&page=0&size=20`.
The existing page and owner filter apply. `refId` is an opaque billing reference.
`RESERVE` carries zero debit, `COMMIT` the positive charge and `RELEASE` the
returned amount. Web and iOS clients should tolerate new sources and offer a
separate filter. Selected link text continues to use the normal generation
tariff and generation operation key after ingestion. URL fetching is separate.

Run on JDK 17 with the offline environment and disposable MySQL.

```sh
./mvnw -o test -Dtest=TranscriptionBillingMySqlIntegrationTest,GenerationWorkAcceptanceMySqlIntegrationTest,GenerationWorkBillingMySqlIntegrationTest,TranscriptionAccessMySqlIntegrationTest
```

Race two 304-token offers for Anna's different recordings with the same command ID
under both `READ COMMITTED` and `REPEATABLE READ`. While A holds the command,
B must wait before checking the balance. If A commits, B must see its receipt
even with an older snapshot and report `CONFLICT` at both 500 and 608 starting
tokens. If A rolls back, B may reserve once. Another owner can use the same ID
independently. Repeat these checks against the real recording workflow in #846.

The stage fixture supplies decisions and stores the simulated command receipt
in the caller's transaction. The balance, ledger, Flyway upgrade, locks, rollback
and history API use real collaborators. Actual publication, the winner of a
delivery/cancellation race and separate generation consent still require #846.

### Transcription billing decisions (#310)

Run the decision tests offline on JDK 17 without MySQL.

```sh
./mvnw -o test -Dtest=TranscriptionBillingServiceImplTest,RecordingEstimationTest,TranscriptionQuoteServiceImplTest,TranscriptionQuoteTest,EstimationServiceImplTest,ContentLengthPerQuestionTypeTariffTest -DfailIfNoTests=true
```

- **BILLING-UNIT-ARITHMETIC.** At ten tokens per minute, 30 minutes, 30 minutes
  20 seconds, 60.001 seconds and one second cost 300, 304, 11 and 1 tokens.
  `TranscriptionBillingServiceImplTest` follows each estimate through reservation
  and delayed settlement after a rate change. Anna can retry the same confirmation
  after topping up until the original expiry. The quote and estimation suites
  cover invalid measurements, chunk boundaries and unchanged text and link pricing.
- **BILLING-UNIT-OUTCOME.** Repeating Anna's committed command after expiry
  requires current access and returns the same reservation. Using its ID for a
  second lecture yields `CONFLICT` even with insufficient funds. Pending or
  uncertain publication leaves 304 reserved. Delivery settles once. Cancellation
  or definitive failure before delivery releases once. A different confirmation,
  winning version or transcript cannot replace the original evidence. The suite
  also checks expiry during the balance lock wait, changed confirmation time,
  delivery under another reservation ID and cancellation replay after JSON reload.

The tests call the application services directly. An in-memory stage supplies
the selected recording, saved consent and outcome. The repository double records
the requested movements and balances. Use the MySQL suite above for transaction
and concurrency guarantees and #846 for real dispatch, recovery and delivery.

## Recording status contract (#296)

`GET /api/v1/recordings/{recordingId}` is disabled by default. The MVC suite sets
`quizmaker.recordings.status-enabled=true` and supplies a test-only `RecordingStateReader`.
The flag requires a reader bean at startup. Keep it off until the recording workflow
can supply committed, owner-visible evidence. With the flag on, discover the operation
through `/api/v1/api-summary` and `/v3/api-docs/media`. Existing uploads and quiz
generation status retain their contracts.

Use bearer authentication and a canonical recording UUID. Each read checks the active
account and current `TRANSCRIPTION_CREATE` grant, owner, installation and organization.
The reader resolves current membership and visibility on the server. It must return
one coherent snapshot for the requested revision and stage. Use an empty result for
inaccessible or missing recordings and fail the read if authoritative facts are
unavailable. A delivered reference requires durable text the owner can currently read.
Only supply a generation offer eligible for that transcript and scope. The service
also checks the current `QUIZ_CREATE` grant before showing it.

Every known state returns HTTP 200. Responses include the source revision, committed
stage version, original UTC expiry, track choices and available actions. Unused lists
are empty and absent optional fields are omitted. After reconnect, read again. The
client must treat an unknown state as having no actionable consent. Do not cache
responses or use them as authorization for commands.

| State | What the owner can do |
| --- | --- |
| `INSPECTING`, `TRACK_SELECTION_REQUIRED` | Wait for inspection or select a listed stream before pricing. |
| `AWAITING_TRANSCRIPTION_CONFIRMATION`, `INSUFFICIENT_FUNDS` | Review the frozen token price and original deadline. Confirm separately or top up and read again. |
| `EXPIRED`, `INVALID_SOURCE` | An expired unconfirmed upload or invalid source cannot start processing. |
| `PROCESSING_UNAVAILABLE`, `PROVIDER_UNAVAILABLE` | Distinguish a local inspection outage from a confirmed temporary provider failure. Neither implies corrupt input. |
| `TRANSCRIBING`, `PUBLISHING`, `RECONCILIATION_PENDING` | Wait for a committed outcome. Provider output alone does not establish delivery. |
| `CANCELLED`, `DEFINITIVE_FAILURE` | No automatic restart. Only a definitive failure within the original window shows `reuseUntil`. A new operation needs fresh consent. |
| `DELIVERED`, `AWAITING_GENERATION_CONFIRMATION` | The retained transcript is available. Generation requires its own exact offer and explicit confirmation. |

For example, Anna uploads a bilingual lecture on Monday at 14:00 UTC. After she selects
the 1,820-second track, an illustrative rate of ten tokens per minute yields 304 tokens.
After top-up, the offer ID, amount and Tuesday 14:00 UTC deadline remain unchanged.
At that instant an unconfirmed offer disappears. This deadline never cancels a running
operation or expires a delivered transcript.

Read failures use `application/problem+json`. The type suffixes are `invalid-argument`
(400), `unauthorized` (401), `access-denied` (403), `resource-not-found` (404 for
missing and out-of-scope recordings) and `processing-failed` (503 for an unavailable
reader, unknown schema or inconsistent evidence).

Run on JDK 17 with the offline environment and disposable MySQL.

```sh
./mvnw -o test -Dtest=RecordingStatusServiceTest,RecordingStatusMvcTest,RecordingUploadMvcTest,TranscriptionAccessMySqlIntegrationTest
```

The tests exercise private polling through Spring MVC, current grants in MySQL,
OpenAPI, expiry boundaries and redacted diagnostics. The fixture does not persist
recordings. [#309](#internal-source-progress-309) owns progress, #308 owns the ledger and #846 proves actual delivery,
confirmation and recovery with the recording workflow.

## Internal source progress (#309)

Use `SourceProgressService` in `features.quiz.application.query` to report one
step and its activity. Success applies only to that step. Keep the exact state
for the decision shown to the owner. Read again after reconnect and check all
command preconditions separately. The projection has no write or dispatch path.

| Input | Example observation | Meaning |
| --- | --- | --- |
| `fetch(fetchId)` | `FETCH` / `RUNNING` | The link workflow reports `FETCHING` for a committed source revision and stage version. No URL is needed to poll. |
| `recording(recordingId)` | `RECORDING_INTAKE` / `ACTION_REQUIRED` | Anna must select one of two audio tracks. No price is available yet. |
| Same recording after selection | `TRANSCRIPTION` / `ACTION_REQUIRED` | A 1,820-second track at ten tokens per minute costs 304 tokens. After top-up the action changes from `TOP_UP` to `CONFIRM_TRANSCRIPTION`. The offer and Tuesday 14:00 UTC deadline stay fixed for Monday's 14:00 upload. |
| Uncertain publication | `TRANSCRIPTION` / `RECONCILING` | The owner has no delivered reference or generation action. Wait for authoritative evidence. |
| Delivered text and an eligible generation offer | `GENERATION_CONFIRMATION` / `ACTION_REQUIRED` | The transcript remains delivered. Anna can stop or separately confirm the exact generation price. |
| `generation(authorizedJob)` | `GENERATION` / `RUNNING` | Pass a current owner-authorized status from `QuizQueryService` for a real job. Only this step carries percentages. Only a completed job reaches 100%. |

The recording query retains [its current permission, scope, version and expiry
checks](#recording-status-contract-296). A local outage and a provider outage both
have activity `UNAVAILABLE`, with distinct recording states. Invalid input is
`FAILED`. Reuse after definitive failure requires fresh consent before `reuseUntil`.
Generation projects the supplied status without another query. Never accept a
client-supplied status or reuse a prior authorization after reconnect.

The link workflow must supply a `LinkFetchStateReader` that verifies current access
and visibility for the active account. Version 1 binds the owner, fetch ID, scope,
source revision and stage revision. A missing or out-of-scope resource produces
`NOT_FOUND`. An absent reader, unsupported version or inconsistent revision causes
a read failure (`UNAVAILABLE`), distinct from a known unavailable step. Keep the
recording flag off until #846 supplies committed state. Neither reader is supplied
by these projections. Existing HTTP responses and OpenAPI remain unchanged.

Run offline on JDK 17 with disposable MySQL.

```sh
./mvnw -o test -Dtest=SourceProgressServiceTest,RecordingStatusServiceTest,QuizGenerationStatusTest,TranscriptionBillingServiceImplTest
./mvnw -o test -Dtest=RecordingStatusMvcTest,GenerationWorkMySqlIntegrationTest,QuizGenerationStatusSecurityTest,TranscriptionAccessMySqlIntegrationTest,ContextTestManifestTest
```

The reader fixtures exercise mapping, repeated polls and reconstructed projections.
The MySQL suites verify current account and grant changes, no paid effects and
zero extra Hibernate statements for projection on pages of three and ten jobs.
The fixtures do not establish real link retrieval, worker recovery or paid delivery.

## Internal transcription metrics (#312)

Inject `TranscriptionMetrics` into the recording workflow. For each new fact use
`Occurrence.FIRST`. For a repeat identified by the authoritative producer use
`Occurrence.REPLAY` with the same evidence. Keep the existing invocation timer
separate. See [transcription monitoring](runbooks/ai-provider-execution.md#transcription-monitoring-312)
for units, allowed labels, example calculations and alert interpretation.

1. After storing a [quote](#internal-transcription-quotes-306), pass it to
   `offered`. The adapter reads the original amount and measured source duration.
   Calculating or polling a price emits no offer automatically.
2. Report insufficient funds, expiry, reservation and unresolved outcomes through
   `billing`. Supply the actual attempt result, elapsed time and optional reported
   provider tokens to `provider`. Identify a platform retry explicitly. Never
   infer usage from elapsed time, the transcript or the offer.
3. Call `stageFinished` for a terminal stage with its entire elapsed time.
   Call `settled` only after a committed debit, using the ledger amount.
   The adapter performs no database reads or writes.

Run on JDK 17 in the offline test environment.

```sh
./mvnw -o test -Dtest=MicrometerTranscriptionMetricsTest,TranscriptionQuoteServiceImplTest,TranscriptionQuoteTest,RecordingEstimationTest,MediaTranscriptionServiceContractTest,OpenAiTranscriptionAdapterTest,ContextTestManifestTest -DfailIfNoTests=true
```

The tests inspect real Micrometer counts, sums, timers and tags. Controlled
observations cover a 300-token offer with a platform retry, a 304-token offer
after a top-up, missing and reported zero usage, known repeats, uncertain
acceptance and a throwing registry. The Spring test feeds a stored 364-token
offer through the interface without a configured rate. #308 owns durable
ledger evidence and #846 owns production event emission and delivery.

## Independent transcription access (#1029)

Anna has only `ROLE_USER`. She can pass the server's check to request a transcript
of her own lecture and still cannot create a quiz. Password and OAuth2 registration
continue to assign both `ROLE_USER` and `ROLE_QUIZ_CREATOR`. A user with both roles
retains access if only one role loses its grant. Custom roles need an explicit grant.

Call `TranscriptionAccess.requireCreator()` inside the transaction that admits a
recording or authorizes a new transcription. It takes no request data. It resolves
the current authenticated, active account and holds shared locks on the account,
membership and a matching grant through transaction completion. Missing authentication
or missing authority stops the operation. A database error must abort the operation.
Use the returned account ID to check the exact owner, revision and tenant before
acting. These checks belong to the recording workflow. This permission enables no
recording endpoint, payment, provider call or quiz action by itself.

The check flushes the caller's persistence context before either JDBC locking
read. A pending JPA revocation, grant or account deactivation is visible without
a manual flush. The caller still owns commit and rollback. Keep the transaction
narrow because the flush synchronizes all pending JPA changes. In
`TranscriptionAccessMySqlIntegrationTest`, a same-transaction revocation denies
the write and rolls back the revocation. A pending grant allows the check but
disappears on caller rollback. A mismatched permission action denies access
even when the permission name matches.

### Upgrade and recovery

- V184 adds one permission and its initial mappings to the five built-in roles
  under the [approved grant policy](architecture/decision-register.md#independent-transcription-access-1029).
  It leaves user memberships and custom roles intact. Check for a pre-existing
  permission with the same name before rollout. A collision stops migration so
  that an administrator can review its meaning and assignments safely.
- Manifest 1.1.0 and fallback initialization seed newly provisioned standard roles.
  An absent mapping on an existing role stays absent on restart, full reconciliation
  and single-role reconciliation. Check effective grants through
  `GET /api/v1/admin/roles` with `ROLE_READ`. Reassign deliberately using the existing
  role-permission operation with `ROLE_ASSIGN`. No new role name or closed client
  enum is required. The admin permission list continues to use strings for names.
- Capture the intended mappings before rollback. Older binaries read permission
  names as strings but their older manifest can **remove** the new mappings on
  startup or reconciliation. Avoid mixed-version reconciliation. After a return
  to this version, compare the current mappings with the captured assignments and
  explicitly restore only authorized grants. V184 runs once. Replaying migrations
  or changing Flyway history would lose the distinction between a grant and a revocation.

Run on JDK 17 with the offline environment and disposable MySQL.

```sh
./mvnw -o test -Dtest=RoleServiceImplTest,PermissionServiceImplTest,PolicyReconciliationServiceTest
./mvnw -o test -Dtest=TranscriptionAccessMySqlIntegrationTest,AuthThrottleFetchPlanTest,ContextTestManifestTest
```

## Internal source estimates (#305)

`EstimationService` keeps generation estimates separate from transcription offers.
Neither operation confirms work, checks funds, reserves tokens or contacts a provider.

- **LINK and TEXT.** After authorizing the source and selecting the text, pass the
  server-measured character count (Java `String.length()` units) and the distinct
  requested question types to `estimateTextGeneration`. For extracted links, exclude
  markup and the URL. Use the same selection as the document estimate. The default
  generation tariff quotes `3 + ceil(0.35 × 60,000 / 1,000) × 2 = 45` billing tokens
  for 60,000 characters and two types, even before persistence. The result is advisory.
  It carries no LLM usage prediction or authorization to start generation. Link
  fetching and the public document estimate remain separate.
- **AUDIO and VIDEO.** Call `estimateTranscription(recordingId)` under the recording
  owner's serialization boundary. Only the [quote authority](#internal-transcription-quotes-306)
  supplies the permitted selection and any stored offer. The estimator forwards the
  complete offer or typed rejection. Without a selection there is no price. Without
  the authority the result is `UNAVAILABLE`. The stage must store the first offer
  before display. Repeating a calculation without that evidence cannot recover its ID.

For example, Anna uploads a lecture Monday at 14:00 UTC. Her selected track lasts
30 minutes 20 seconds. With 100 tokens available, she can still receive a 304-token
offer at an illustrative rate of 10. Reading the stored offer after a rate change
preserves the same ID, price and Tuesday 14:00 UTC expiry. At that instant a fresh
estimate fails with `EXPIRED`. #308 checks funds at confirmation. #846 owns actual
stage persistence, delivery and separate generation consent. No recording route is
enabled by estimation.

Run offline on JDK 17. The second command requires disposable test MySQL. It uses
the real estimator and billing tables with a test recording authority. A fresh
transaction checks the balance, ledger, reservations and generation jobs.

```sh
./mvnw -o test -Dtest=RecordingEstimationTest,EstimationServiceImplTest,TranscriptionQuoteServiceImplTest,TranscriptionQuoteTest,ContentLengthPerQuestionTypeTariffTest
./mvnw -o test -Dtest=GenerationWorkAcceptanceMySqlIntegrationTest
```

## Internal transcription quotes (#306)

`TranscriptionQuoteService` evaluates the [approved recording price](architecture/decision-register.md#recording-intake-contract).
Set `billing.transcription.tokens-per-minute` to a positive whole number of internal
tokens before offering new prices. There is no default. The preflight and application
reject invalid configured values, including fractional rates. With the property absent,
existing generation pricing remains available. New transcription offers return
`RATE_MISSING` once an authorized selection is available. A stored price never needs
the current rate.

For example, a lecture uploaded Monday at 14:00 UTC has a selected track of
87,360,000 ticks at 48,000 Hz. At an illustrative ten tokens per minute, compute
`ceil(87,360,000 × 10 / (48,000 × 60)) = 304`. Do this once for the original
track. Bitrate, video streams, prepared chunks, provider usage and retries do not
enter the calculation. A price outside the signed 64-bit token range is rejected.

1. The stage supplies a `TranscriptionQuoteAuthority`. Without it, the service
   returns `UNAVAILABLE`. Resolve current permission, scope and owner on every
   lookup. Use the selected revision's verified stream and duration from
   [recording inspection](#measured-recording-limits-297) and the original upload
   times. Never bind this internal evidence from an HTTP request.
2. Call `quote` under the stage owner's serialization boundary. Save the full
   versioned offer before displaying it. Return that same offer on later reads.
   An offer issued at 14:15 still expires Tuesday at 14:00 UTC. No balance check
   is required to receive it.
3. For explicit consent supply the recording, offer and command IDs. On a fresh
   decision the caller must check funds, reserve once and commit the confirmation
   together with the stage transition. A refusal leaves the live offer intact.
   An exact committed replay returns the original evidence even after expiry or
   original-file cleanup. Skip reservation and dispatch on replay. Reconcile an
   uncertain commit before treating the command as new.

The service makes no writes. #305 consumes the price, #308 owns balance and ledger
effects, and #846 owns durable commands, expiry races and delivery. The tests use a
stage double and round-trip the evidence without a database or external providers.
The recording HTTP flow remains inactive.

Run offline on JDK 17.

```sh
./mvnw -o test -Dtest=TranscriptionQuoteTest,TranscriptionQuoteServiceImplTest,BillingConfigurationPreflightTest,ContentLengthPerQuestionTypeTariffTest,EstimationServiceImplTest,RecordingCapsTest -DfailIfNoTests=true
```

## Measured recording limits (#297)

An authorized caller can check a recording in two steps using the
[configured limits](#recording-and-link-limits-281). Both checks must succeed
for the same private revision before quoting or paid processing.

1. During admission, use `new RecordingCaps(limits).copy(input, output, budget)`
   to stream into private staging. Supply a checkpoint that throws on cancellation
   or expiry. The caller closes both streams and discards partial output on failure.
   The returned byte count includes the entire original file, even tags removed
   from a temporary decoder copy. A declared multipart length cannot establish
   acceptance. The copy uses a 32 KiB buffer, reads at most 250,000,001 bytes and
   never writes beyond 250,000,000 bytes.
2. During inspection, validate the selected track through `RecordingInspector`.
   `RecordingCaps.checkDuration(ticks, ticksPerSecond)` compares its measured
   duration against 7,200 seconds in the original time base. Preserve both integers
   from `Verified.duration()` for the quote consumer. For example, 87,360,000 samples
   at 48,000 Hz represent 30 minutes 20 seconds. Never round to whole seconds or
   derive the price from the 16 kHz transcription chunks.

The local FFmpeg build must include `aformat`, `asettb`, `astats` and `ametadata`. During
the existing decode, the inspector streams sample counts before resampling and
checks the resulting PCM length. For every MP4 or M4A codec, check the selected
track's exact presentation ticks when available, before any compensation.

For WebM, the same pass measures the selected track from its earliest frame
timestamp to its latest frame end in native sample ticks. This excludes the
initial offset and includes gaps. Missing or invalid timestamps stop processing.
For example, a 7,199-second Opus recording with a two-second gap exceeds the
limit even if its decoded samples fit. A shorter track in the same file can
still pass. Only decoded audio contributes to the WebM duration used for quotes.

For a 48 kHz track, 345,600,000 samples fit and 345,600,001 exceed the limit,
even if the resampled length is identical. An unreadable measurement stops
processing. The converter rechecks both bounds before resolving a dispatch
and retains its existing `INVALID_SOURCE` outcome for exceeded limits.

Use JDK 17 and the [offline decoder prerequisites](#internal-recording-conversion-279).
Allow temporary space for a 250,000,000-byte WAV and its private input and PCM copies.

```sh
./mvnw -o test -Dtest=RecordingCapsTest,DecodedSamplesTest,RecordingUploadValidationTest,AudioVideoTranscribingConverterTest,DocumentValidationServiceImplTest -DfailIfNoTests=true
```

The exact-limit WAV and fractional overrun tests exercise local validation.
The 48 kHz ALAC example produces exactly 115,200,000 frames after conversion
to 16 kHz on FFmpeg 8.0.1. Checking only those frames would miss the extra
source sample. The test asserts rejection before the dispatch plan runs.
[Private admission](#private-recording-admission-1030) and
[asynchronous selection](#asynchronous-recording-inspection-1031) have separate
internal tests. HTTP admission (#317), production capacity and settlement (#846)
still require integrated verification.
Existing document endpoints retain their multipart limits.

## Internal recording upload validation (#294)

An authorized ingestion service can check a multipart recording through
`DocumentValidationService` before requesting conversion. For a 30-minute
`lecture.mp4` declared as `video/mp4`, pass the selected zero-based audio
track and an absolute inspection deadline from the caller, outside a database
transaction. The upload must still be available to that caller.

```java
RecordingInspector.Result result = validation.validateRecordingUpload(file, audioStream, deadline);
```

For this lecture, expect `Verified` with `MP4`, `video/mp4`, track zero,
the measured file size and the [source duration](#measured-recording-limits-297)
when the first audio track is selected. Only use that result with the exact inspected input.
The filename extension and bare MIME must agree with the configured
[recording types](#recording-mime-configuration-282). The check streams the
input to private temporary storage and uses the [local decoder](#internal-recording-conversion-279)
to check the container and selected audio through the end of the track.
It does not interpret slides. Allow space for the bounded input and decoded
audio during validation. The service closes its stream and cleans up the
working files on return. Validation does not retain the recording or start
the transcription clock. The caller supplies an inspection deadline within
the existing decoder budget. No failure triggers an automatic retry.

| Result | Meaning |
| --- | --- |
| `Verified` | The recording matched its declaration and the selected audio decoded. |
| `INVALID_UPLOAD` | The multipart file was absent or empty. |
| `UNSUPPORTED_TYPE` | The extension or declared MIME was missing, unsupported or inconsistent. |
| `BYTE_LIMIT_EXCEEDED` | The recording exceeded 250,000,000 bytes. Validation records `REJECTED/UPLOAD_SIZE`. |
| `DURATION_LIMIT_EXCEEDED` | The selected audio exceeded 120 minutes. Validation records `REJECTED/RESOURCE_LIMIT`. |
| `INVALID_SOURCE` | The content failed inspection, for example a renamed PDF or MP4 without audio. |
| `INVALID_CONTEXT` | The track index, transaction or deadline was invalid. |
| `DEADLINE`, `CANCELLED`, `UNAVAILABLE` | Inspection timed out, was interrupted or could not complete locally. |

The two document uploads and `/api/v1/quizzes/generate-from-upload` retain
their document-only contracts. A verified recording grants no dispatch,
publication, billing or generation authority. Conversion rechecks the source
and decodes the selected track again. Budget for both passes when measuring
the integrated workflow. Media HTTP handling (#317), authorized routing (#295)
and confirmed processing and delivery (#846) remain separate. Before activation, verify the deployment
has the decoder binaries, isolated capacity and end-to-end input limits.

Use JDK 17 and the offline FFmpeg prerequisites below. The second command
also requires disposable MySQL.

```sh
./mvnw -o test -Dtest=RecordingUploadValidationTest,DocumentValidationServiceImplTest,AudioVideoTranscribingConverterTest,FfmpegDiagnosticsTest,RecordingConversionRoutingTest,RecordingMimePropertiesTest,LocalDocumentUploadStagingServiceTest -DfailIfNoTests=true
./mvnw -o test -Dtest=RecordingUploadMvcTest,QuizControllerGenerateFromUploadValidationTest,DocumentProcessControllerTest,DocumentControllerFileTypeTest,DocumentOpenApiContractTest,ContextTestManifestTest -DfailIfNoTests=true
```

## Internal recording routing (#280)

Use `features.conversion.application.DocumentConversionService` (Spring bean
`documentProcessConversionService`) outside a transaction. For a 30-minute MP4
lecture started at 12:00, the stage owner supplies the authorized source revision,
inspected MP4 format, `video/mp4`, selected audio track, original stage ID,
configuration and 12:10 deadline. At 12:09 the same deadline still applies.

```java
try (InputStream input = Files.newInputStream(authorizedLocalRevision)) {
    RecordingConverter.Conversion result = conversionService.convertRecording(stage, input, plan);
    // Keep the ordered parts and their original requests, including on failure.
    return result;
}
```

The service passes the stream directly to the first matching recording converter.
The converter checks the format/MIME pair and the actual audio track. No matching
type yields `INVALID_SOURCE`. An absent recording converter yields `UNAVAILABLE`.
The caller owns the stream. Spring uses `java.io.tmpdir` as the parent for the
converter's private per-operation directory. Provision a writable POSIX directory
with room for input and decoded audio before enabling recording workloads.

Only `COMPLETE` permits `text()`. Inspect `parts()` for the original dispatch
state, failure category and provider provenance. Repeated reads of these values
do not repeat conversion. Resolve `UNKNOWN_ACCEPTANCE` before any new dispatch.
The router grants no permits, tries no alternative after selection, and never
publishes a document, charges the author or starts quiz generation. The ordinary
`isSupported` and `convert(name, bytes)` methods remain document-only.

Run with the offline environment and FFmpeg prerequisites below.

```sh
./mvnw -o test -Dtest=RecordingConversionRoutingTest,DocumentConversionServiceTest,NormalizedDocumentConversionServiceTest,AudioVideoTranscribingConverterTest,OpenAiTranscriptionAdapterTest,MediaTranscriptionServiceContractTest,RecordingMimePropertiesTest,ContextTestManifestTest -DfailIfNoTests=true
```

`PIPELINE-ROUTING` checks selection and stage identity with converter doubles
and exercises Spring wiring with a synthetic WAV. `PIPELINE-OUTCOME` checks
ordered results, successful reuse, confirmed failure and uncertain acceptance.
The tests use an in-memory receipt. Upload routing (#295), durable delivery and
separate confirmations (#846), and billing (#308) remain independent.

## Internal recording conversion (#279)

For a 110-minute MP4 lecture of 240,000,000 bytes, the caller supplies a
private local input stream for the exact authorized source revision. The caller
closes the stream. `RecordingConverter.Stage` carries the recording, revision,
inspected format, MIME type, zero-based audio stream index, stage ID,
`OpenAiTranscriptionConfiguration.CONFIGURATION` and original absolute deadline.
If execution started at 12:00, pass 12:10 even when resuming at 12:09.

Spring constructs `AudioVideoTranscribingConverter` with the
recording settings, clock, temporary working root, the same
`PreparedWaveSource` used by the adapter and `MediaTranscriptionService`.
The internal route calls `convert(stage, input, plan)` outside a transaction.
The converter rejects direct byte-only calls.

The converter uses local FFprobe and FFmpeg processes with cleared environments
and fixed private filenames. It checks the selected stream and decodes only audio
from MP3, M4A, WAV, MP4 or WebM before requesting any dispatch. It stages at
most 250,000,000 input bytes and checks the decoded mono 16 kHz, 16-bit PCM
against 120 minutes (230,400,000 bytes). For multi-track WebM, allow up to
250,000,000 bytes for the isolated track alongside the staged input. The
staged copy is removed before PCM decoding. An oversized intermediate
stops processing with an unavailable result. Allow additional space for
probe output and decoder write granularity per active conversion. Each
request reads a bounded range with a WAV header. For exactly 110 minutes of
decoded audio, nine contiguous requests each fit the 25,000,000-byte file
limit including headers. Offsets start at the selected audio's first sample.
No video frames or slides are sent. Temporary files are removed on return.

For MP3, check every Layer III frame against its own declared length, including
padding, before resolving the first dispatch. This works for constant and
variable bitrates. Trailing ID3v1 and APEv2 tags are excluded from the audio
length and removed only from the private decoder copy. An incomplete frame
returns `INVALID_SOURCE` even if FFmpeg could decode it. Xing or Info counts,
when present, also detect missing whole frames. Without those counts, a file
ending exactly between frames is indistinguishable from a shorter recording.

For MP4 and M4A, both validation and conversion check top-level box boundaries
against the staged file length before decoding. A declared box extending past
EOF returns `INVALID_SOURCE` even when the selected audio ends cleanly. The
check supports extended sizes, final boxes extending to EOF and fragmented MP4.
For the selected audio track, add the initial sample count (if present) to
the counts in every `moof/traf/trun` whose `tfhd` identifies that track.
Use the container track ID, which can differ from the audio stream ordinal.
Budget for an additional local FFprobe pass to stream packet sizes before
presentation edits. For grouped PCM, use the frame width to locate the end
of the initial samples on a packet boundary, then count fragment packets
separately. Missing indexed packets fail independently of duration
rounding, even when the last `mdat` extends to EOF. For example, a hybrid
track with 500 initial packets and 451 in a fragment requires all 951.

For AAC and ALAC, compare available presentation duration with decoded audio
using the movie timescale from `mvhd`. Allow one movie tick plus one resampled
frame and retain the bounded AAC padding rule. This tolerance never increases
the duration cap. A complete clip saved without re-encoding can differ by
several samples when the movie clock has only 1,000 ticks per second.

After a stream copy, a fragmented or hybrid MP4 can align audio with
reordered H.264 frames by stretching the first timestamp interval.
For fragmented AAC, measure this interval even when final padding hides a
leading gap. For ALAC, check it when decoded audio falls short of the
presentation beyond the allowed tolerance. FFprobe reads up to two packets
from the selected track. Compare the elapsed time
from the first packet to the start of the last decoded frame in that pair
with the audio samples decoded before that point. This also accounts for
an AAC priming packet skipped by the decoder. Subtract only the measured
leading gap and repeat the duration check. For example, an ALAC track with
7.080 seconds on the timeline and an 80 ms leading gap delivers seven
seconds of audio. The original presentation and delivered audio must both
fit the 120-minute limit. A later timing discrepancy still fails the check.

The 60 FPS regression fixture copies the same AAC packets into two videos.
Reordering video frames adds 576 ticks to one timeline. Both inspections
return 2,879,824 ticks at 48 kHz, just under one minute, and the converter
sends the same amount of audio in both cases.

A missing final fragment may be undetectable if the remaining file is
self-consistent and no index or declared duration identifies the loss.

Decoder output failures such as a full disk and unrecognized process failures
return `UNAVAILABLE`. Validation records `FAILED/PROCESSING` in that case.
Confirmed corruption returns `INVALID_SOURCE` and records `REJECTED/TYPE_MISMATCH`.
Neither failure reaches the dispatch plan. Raw diagnostics are discarded.

The stage plan rechecks authorization and resolves each segment to a retained
`Part` or a new `Dispatch`. The latter still needs the adapter's real dispatch
permit. An exact saved success retains its original request, provider evidence
and text. A different revision, offset, duration or configuration cannot reuse
it. Only `COMPLETE` has combined text. After an interruption, inspect the ordered
parts and their original typed outcomes. Reconcile `UNKNOWN_ACCEPTANCE` before
any further paid work. A final successful receipt read or returned at or after
the original deadline stays in `parts`. The conversion returns `DEADLINE`
without combined text. Conversion never retries, publishes or charges.

Run with JDK 17, the offline test environment, a POSIX temporary directory
and `ffprobe` and `ffmpeg` on the trusted system PATH. CI provisions the
FFmpeg package before entering the offline namespace. Synthetic fixture
generation needs the MP3, AAC, ALAC, MPEG-4, H.264 (libx264), VP9 and Opus encoders.

```sh
./mvnw -o test -Dtest=AudioVideoTranscribingConverterTest,OpenAiTranscriptionAdapterTest,MediaTranscriptionServiceContractTest,RecordingMimePropertiesTest,NormalizedDocumentConversionServiceTest -DfailIfNoTests=true
```

The tests exercise real extraction with a local transport double or a recording
port fake. They compare every PCM byte across the adapter boundary, check
saved evidence and failure stops and assert cleanup. Deployment still needs
the binaries, isolated worker capacity and representative codec, quality,
timing and maximum-input evidence. Durable checkpoints, cancellation,
separate confirmations and delivery (#846), and
settlement (#308) remain independent requirements before activation.

## Recording and link limits (#281)

Inject `RecordingLimitsProperties` for the [Q78 recording limits](architecture/decision-register.md#initial-recording-input-limits)
and the [Q80 stage budget](architecture/decision-register.md#audio-only-transcription-commercial-contract).
Omitting the keys below gives the same values as setting them explicitly.
Startup rejects any different value, including a smaller cap.

```properties
quizmaker.ingestion.recording.limits.max-duration-minutes=120
quizmaker.ingestion.recording.limits.max-bytes=250000000
quizmaker.ingestion.recording.limits.stage-budget-minutes=10
```

A 110-minute MP4 lecture of 240,000,000 bytes fits both recording limits.
The ordinary document upload limit and the adapter's 25,000,000-byte limit per
prepared audio request remain separate. Check both measured limits before paid
work (#297). Capture the deadline once from first execution (#846). If the
stage starts at 12:00 and resumes at 12:09, use the original 12:10 deadline
for every remaining chunk. Reading `stageBudget()` never starts a timer.

`LinkLimitsProperties` exposes three independent optional settings. The following
values illustrate binding in tests. There are no numeric defaults. A missing
setting stays empty. Supplying any or all of them does not enable URL fetching.

```properties
quizmaker.ingestion.link.limits.connect-timeout-ms=1234
quizmaker.ingestion.link.limits.read-timeout-ms=5678
quizmaker.ingestion.link.limits.max-redirects=2
```

Use positive decimal integers (up to ten digits, at most 2147483647) in the
units shown. Blank values, unit suffixes, overflow and unknown keys under
these two prefixes fail startup. For environment variables, use the uppercase
prefix with dots replaced by underscores. Remove hyphens from the final name
or replace them all with underscores. For example, set only one of
`QUIZMAKER_INGESTION_LINK_LIMITS_READTIMEOUTMS` and
`QUIZMAKER_INGESTION_LINK_LIMITS_READ_TIMEOUT_MS`. Both spellings together
fail even when equal. The same rule applies to aliases in a single properties
source. An override in a higher-priority source takes precedence as usual.
Correct the named setting or remove the override.

Run with JDK 17 and the offline environment.

```sh
./mvnw -o test -Dtest=IngestionLimitsPropertiesTest,RecordingMimePropertiesTest,DocumentProcessingLimitsTest,OpenAiTranscriptionAdapterTest,ContextTestManifestTest -DfailIfNoTests=true
```

The binding suite checks startup, units, isolation from MIME and document
settings, and a reconstructed test consumer with a supplied deadline. It
verifies zero audio, transport and billing interactions. The adapter suite
checks the actual dispatch boundary. [Measured limits](#measured-recording-limits-297)
are covered separately. Durable recovery and maximum recording capacity still require #846.

## Recording MIME configuration (#282)

Inject `RecordingMimeProperties` to check a recording format and its bare MIME
type together. The default list covers the [Q77 source families](architecture/decision-register.md#source-input-and-invitation-refinements).

| Source format | Accepted MIME types by default |
| --- | --- |
| MP3 | `audio/mpeg` |
| M4A | `audio/mp4` |
| WAV | `audio/wav` |
| MP4 | `video/mp4`, `audio/mp4` |
| WebM | `video/webm`, `audio/webm` |

An explicit list replaces the defaults. For example, this configuration selects
two MIME types for the internal check.

```properties
quizmaker.ingestion.recording.mime.allowed-types=audio/wav,video/mp4
```

For an environment override, use the exact name below. This example allows
only WAV and excludes the MP4 lecture.

```sh
export QUIZMAKER_INGESTION_RECORDING_MIME_ALLOWEDTYPES=audio/wav
```

Under `QUIZMAKER_INGESTION_RECORDING_MIME_`, choose one way to supply the list.

- Prefer one comma-separated variable. The supported suffixes are
  `ALLOWEDTYPES`, `ALLOWEDTYPES_` and `ALLOWED_TYPES`. Set only one.
- Alternatively, use consecutive indices starting at zero. Use one spelling
  per index, such as `ALLOWEDTYPES_0`, `ALLOWEDTYPES_0_` or `ALLOWED_TYPES_0`.
  Different indices may use different spellings.

Unknown keys, missing indices, multiple names for the same list or index,
and mixing a whole list with indexed entries stop startup. This applies even
when the values agree. For example, to switch from MP4 to WAV, replace the
old value or remove the old variable before setting its alias. Keep only the
intended override and restart. The name check is scoped to this prefix.

With the two-type properties example, `allows(Format.MP4, "video/mp4")` succeeds for the declared
pair on `lecture.mp4`. The same check rejects `Format.M4A` with `video/mp4`.
Case and surrounding whitespace are normalized. Repeated MIME values within
a single list collapse to one entry.
An empty list, empty entry, wildcard, parameterized value or unsupported type
fails startup. Correct the property or remove the override to restore the defaults.

This check grants no upload or transcription access. Both document staging
and the asset library keep their own rules. [Internal upload validation](#internal-recording-upload-validation-294)
checks the actual format and audio track. Size and duration checks (#297),
the upload response (#317) and confirmed processing and delivery (#846) remain separate.

Run with JDK 17 and the offline test environment.

```sh
./mvnw -o test -Dtest=RecordingMimePropertiesTest,DocumentProcessingLimitsTest,LocalDocumentUploadStagingServiceTest,MimeTypeDetectorTest,DocumentProcessControllerTest,MediaAssetServiceImplTest,ContextTestManifestTest -DfailIfNoTests=true
```

The binding tests exercise the production registration, ordinary properties,
`SystemEnvironmentPropertySource` overrides, invalid startup,
immutable lookups, document staging with synthetic file headers and the absence
of audio preparation or transport calls. They do not decode media or test codecs.

## Internal OpenAI transcription adapter (#278)

Inject `MediaTranscriptionService` and call `transcribe(request)` outside a transaction.
The recording-wide `TranscriptionDispatchAuthority` (#846) first checks current
access and looks up the dispatch without reserving a call. An authorized exact
replay returns the original result even after the deadline or removal of the
temporary audio. The saved request must match the invocation, complete chunk
metadata, configuration revision and deadline. Deny conflicting reuse or lost
access before disclosing the transcript.

New dispatches also need a trusted `PreparedAudioSource` (#279) and the existing
OpenAI credential. Missing required collaborators or credentials yield
`NOT_DISPATCHED / PERMANENT_FAILURE`. After audio preparation, `claim` atomically
rechecks authority, prior results and the shared budget. If another worker
completed that dispatch during preparation, return its result without another POST.
If preparation fails or the deadline expires, the adapter repeats the authorized
lookup without claiming a permit. A result saved by another worker before this
check takes precedence over the local failure. If the lookup finds no result
or refusal, the adapter returns the original preparation failure.

For a 30-minute MP4 lecture started at 12:00, supply the original stage ID,
the exact prepared audio revision, `OpenAiTranscriptionConfiguration.CONFIGURATION`
and the 12:10 deadline. The adapter verifies chunk identity, order, duration and
actual encoded size against the supplied metadata before claiming a permit.
The [file transcription limit](https://developers.openai.com/api/docs/guides/speech-to-text)
is 25,000,000 bytes of audio per request. Multipart framing is additional.
The preparation owner supplies validated audio, including for MP4 and WebM.

Each permit allows one multipart POST of the audio and `gpt-transcribe` to
`/v1/audio/transcriptions`. Preserve the request alongside its result to correlate
recording, chunk, configuration, stage and dispatch across reconciliation.
At 12:09 the exchange has at most one minute left, including reading the response.
At 12:10 a new dispatch returns `NOT_DISPATCHED / DEADLINE_BEFORE_DISPATCH`.

- A confirmed temporary rejection can lead to one separately authorized extra
  call across the whole recording, with a new dispatch ID and the same deadline.
  The stage owner accounts for that allowance and withholds unauthorized requests.
- If the full body was handed off and acknowledgement was lost, expect
  `DISPATCHED / UnknownAcceptance`. Uncertain handoff uses `UNKNOWN`. Reconcile
  both before sending any further chunk of the same recording. A worker may
  also stop after receiving a permit but before saving the result. Treat that
  permit as unresolved until reconciliation. Independent recordings can proceed.
- The returned transcript and optional provider provenance remain private.
  `quizmaker.transcription.invocation` times service invocations, including replays,
  with bounded version, outcome and dispatch tags. Physical request counts come
  from the receiving test server. Delivery, cancellation and settlement require
  the real stage and billing owners (#846 and #308).

Run with JDK 17 and the offline test environment. The loopback server receives
synthetic WAV data and exercises the actual HTTP transport.

```sh
./mvnw -o test -Dtest=OpenAiTranscriptionAdapterTest,MediaTranscriptionServiceContractTest,ContextTestManifestTest -DfailIfNoTests=true
```

### Offline retry and timeout scenarios (#285)

- **ADAPTER-RETRY-TEST** counts physical POSTs at the loopback server. Two chunks
  with confirmed temporary rejections share one extra call across adapter instances.
  Repeating conversion gives prepared audio a fresh revision. The test authority
  still recognizes the same recording, stage and segment ordinal. The first
  rejection, its successful retry and the second rejection total three POSTs.
  A permanent rejection or unresolved outcome cannot authorize a retry. Exact
  replay requires the entire original request, including its audio revision,
  and returns the original result without another POST.
- **ADAPTER-TIME-TEST** reuses the 12:10 deadline at 12:09 and checks expiry
  before dispatch, during preparation and during permit acquisition. It covers
  the exact file bound and one extra byte, connection refusal before upload
  (`NOT_DISPATCHED / TEMPORARY_FAILURE`) and stalls before headers and mid-body.

When the server closes before sending headers, it can receive the whole upload
before the client records handoff. In either order the outcome must be
`UnknownAcceptance` and further chunks must wait for reconciliation.
For a confirmed dispatch with an unreadable result, the server returns HTTP 200
with incomplete JSON. The headers establish `DISPATCHED` independently of the
upload thread. The tests also cover changed revisions and byte counts, conflicting
requests, revoked access and replay after storage failure.

The four-worker clean verification includes this suite in the context pool.
Before user activation, #846 still needs
durable restart and reconciliation evidence and representative capacity checks
for 120 minutes and 250,000,000 bytes.

## Internal media transcription contract (#277)

`MediaTranscriptionService` accepts one prepared audio chunk with its immutable
revision, encoded size, duration and order in the original recording. The caller
supplies the selected adapter configuration revision, stage identity, an ID for
one authorized physical dispatch, and the original absolute deadline for the
stage. Any separately authorized dispatch gets a new ID under the same stage
and deadline. Provider idempotency requires independent evidence.

For a 30-minute MP4 lecture, a lost acknowledgement for a submitted audio chunk
preserves the dispatch ID and unknown acceptance. The stage owner resolves that
outcome before another paid dispatch. A confirmed rejection carries a typed
failure instead. Cancellation before dispatch records that no call was sent.
Local cancellation after handoff can leave remote acceptance unknown. Successful
provider output carries text and any model identifier or request ID returned by
the provider. For example, the model identifier returned for a request sent with
an alias is preserved verbatim. If the provider omits provenance, it stays absent.
Delivery requires a committed, owner-readable transcript. #278 owns real adapter
deadline and dispatch checks, #279 owns media preparation, #846 owns stage
orchestration and delivery, and #308 owns settlement.
The contract is available to Java consumers. HTTP uploads and transcription
remain governed by their existing integration and activation boundaries.

Run the focused contract test offline with JDK 17.

```sh
./mvnw -o test -Dtest=MediaTranscriptionServiceContractTest -DfailIfNoTests=true
```

Two provider fakes verify request and result identity, deadline propagation,
known failure categories, both forms of uncertain dispatch evidence,
cancellation, and redacted diagnostic rendering. The test serializes and restores
the internal JSON result for all three outcome types. The `outcome` object has one
named member, `TRANSCRIPT`, `FAILURE`, or `UNKNOWN_ACCEPTANCE`. The round-trip
checks preserve invocation identity, dispatch state, and optional provenance.
The serialized result carries the transcript itself and is internal data.

## Bulk question deletion (#89)

With JDK 17 and the disposable offline MySQL environment, run:

```sh
./mvnw -o test '-Dtest=QuestionContractsOpenApiTest,QuizPublicationMySqlIntegrationTest#bulkQuestionDelete*,LegacyCompatibilityHttpIntegrationTest#legacyStartCountsCurrentQuestionsWhenADraftEditCommitsAfterItsFirstRead'
./mvnw -o test '-Dtest=QuizPublicationHttpMySqlIntegrationTest#legacyStartAllowsAnotherAuthorsQuestionToCommitBeforeItsTransactionEnds,LegacyCompatibilityHttpIntegrationTest#legacyStartParticipatesInCallerOwnedRepeatableReadTransaction'
```

`POST /api/v1/questions/bulk-delete` marks up to 50 owned questions deleted in
one transaction. Detached questions and questions belonging only to the author's
unpublished drafts without attempts or a moderation lock are eligible. The
operation preserves existing publication evidence, saved answers, memberships,
and source authority records. A rejected batch makes no changes. If the commit
acknowledgement is lost, an exact retry either performs the whole deletion or
returns `404` when it already committed.

The MySQL cases use committed fixtures and inspect durable rows after a write
failure, an uncertain commit, a publication race, and a legacy attempt insert.
Permission revocation waits for the authorized batch and takes effect on the next
command. Count SQL statements for a single item and a multi-draft selection to
detect per-question reads. The moderation fixture verifies a locked draft vetoes
the entire batch, including a peer question on an unlocked draft.
The authenticated and share-link HTTP fixtures verify the question count when a
draft edit commits after the start transaction's first read, including replacement
memberships. A start-owned transaction reads the count at READ COMMITTED after
inserting the attempt, using one ordinary read of both tables. Caller-owned
transactions retain their isolation and rollback. On the Flyway schema, a
separate author commits a real question addition in another quiz while the
start transaction is held open after its count. MVC and OpenAPI cover strict
request parsing, the response count, discovery, and the bulk command's validation
error description.
Finish with the four-worker clean verification and the local Postman scenario.

## Bulk question updates (#90)

Use JDK 17, the offline test environment, and disposable MySQL 8.4:

```sh
./mvnw -o test '-Dtest=QuestionContractsOpenApiTest,QuizPublicationMySqlIntegrationTest#bulkQuestionUpdates*'
```

The MySQL cases exercise mixed ownership, detached-source authority, failures
after both metadata writes, and lost commit acknowledgement followed by the
same request. They also cover a username that matches another account ID and
reassignment of a username between committed items. Later items retain the
original account ID and recheck its current permission. An observed InnoDB row
wait demonstrates serialization while another question in the same quiz
commits. Compare statement counts with one versus several linked quizzes and
tags. The update uses scalar JDBC reads and
does not traverse JPA relationships. The tests also reread the exact published
revision after the draft metadata changes.

The MVC tests check exact difficulty values, strict input, error statuses,
live schema generation for the full and `questions` documents, and discovery.
Finish with the four-worker clean verification and the dedicated local Postman
scenario.

## Private flashcard authoring (#497)

Use JDK 17, the offline test environment and disposable MySQL 8.4:

```sh
./mvnw -o test -Dtest=FlashcardMySqlIntegrationTest,FlashcardOpenApiTest,LearningConformanceMySqlIntegrationTest
```

The MySQL fixture exercises the actual flashcard commands, immutable revisions,
independent deck attachments, conflict and rollback. An observed InnoDB deck
lock wait demonstrates conflicting command order. A separate deck commits before
the held transaction releases its lock. A fresh database read after the reached
revision-write fault proves the rollback and the exact retry uses the original
command. The HTTP completion-fault cases return 503 after a real commit or
rollback, then retry the exact command and observe one deck and one receipt.
Joined operations record success only after the caller commits. The contract
test validates actual payloads with explicit nulls against the grouped and full
OpenAPI documents. The card page selects attachments and current card text in one indexed
JDBC query after a scoped deck lock. Compare one-card and multi-card decks;
there is no ORM relationship traversal. The existing Learning flow exercises
quiz/question-based review on its own persisted sources.

Finish with the full four-worker clean verification and the focused Postman
scenario on the dedicated localhost stack.

## Live roster views (#654)

Use JDK 17, the offline test environment and disposable MySQL 8.4.

```sh
./mvnw -o test '-Dtest=LiveAdmissionOpenApiContractTest,QuizPublicationMySqlIntegrationTest#liveRoster*+liveTeams*+liveMembership*+liveResume*+liveStandings*'
```

Check the draft, locked, removed and individual views from real membership and
assignment commands. Test paging against the visible rows, including stale
versions and versions that must remain stable when a hidden row changes. The
race fixtures observe the roster read waiting for the actual InnoDB row lock;
a different lobby of the same quiz can commit while the first writer holds
its transaction. Compare the JDBC queries for one and eleven participants and
check TRACE for private membership and grant values. Exercise MVC and Spring
Security logging at DEBUG and TRACE, with request details enabled and disabled.
A harmless control header reaches detailed TRACE, while bearer credentials,
single and duplicate Live grants, and the version returned by the first roster
page stay private. Continue with that actual version through the JWT filter
and check both viewer routes. Cover regular and error dispatches for grants.
On MySQL, use the stored mode and standings policy with trailing spaces to
exercise the corrupt-data failure without changing the schema. A valid roster
viewer receives unavailable, and a foreign grant is denied before the corrupt
mode is disclosed. Finish with the four-worker clean verification and the
focused local Postman scenario.

## Internal Live team rosters (#584)

Use JDK 17, the offline test environment and disposable MySQL 8.4.

```sh
./mvnw -o test '-Dtest=LiveTeamAllocationTest,MySqlAuthRateLimitStoreTest,QuizPublicationMySqlIntegrationTest#liveTeams*+liveAdmissionLastSeat*+liveMembershipReconnectAndRemove*,LiveAdmissionOpenApiContractTest'
```

The fixtures use real publication, grants and membership commands. Check every
assignment for ten and eleven participants, the original allocation on replay
after a move, and conflict on changed command input. Observe the InnoDB wait
when a lock races admission or a move, and when a start races removal. Confirm
the durable result after each race. A second lobby on the same quiz can commit
while the competing transaction waits. Exercise both commit outcomes behind a
lost acknowledgement and retry the original command. Check that caller rollback
and a caught command conflict leave no roster, assignments or receipt. Roster
reads use bounded Live membership and assignment rows through JDBC. The upgrade fixture
retains an individual lobby and verifies the previous writer's insert shape.
The JDBC TRACE fixtures reach membership admission, removal and their exact
replays alongside allocation and private roster reads. They check that logs
omit private identifiers, grants and quota keys. A fixed random test supplies
a known swap sequence so alternating the original member order fails.

Finish with the standard four-worker clean verification. The focused OpenAPI
suite covers the existing individual routes. Verify team preparation at the
internal application boundary.

## Authorized question copies (#91)

Run the HTTP contract and retained-image MySQL suites on JDK 17 in the offline
test environment.

```sh
./mvnw -o test -Dtest=QuestionContractsOpenApiTest,RetainedImageMySqlIntegrationTest
```

The copy fixtures use separate source and quiz owners, actual question
authoring and retained image bindings. They cover a revoked grant and its
older acknowledgement, a different quiz linked to the same question, edited
copy content, source revision evidence, a reached failure after binding, and
a fresh observer after a concurrent revocation. The copy writes use bounded
scalar queries for the source, scope and receipt and set-based tag copying.
Image asset, binding and version reads run in bounded batches. Use the standard
four-worker clean verification and the dedicated local Postman scenario.

## Individual Live standings (#658)

Use JDK 17, the offline environment and disposable MySQL. Start with the Live
HTTP contract tests and real MySQL fixtures:

```bash
./mvnw -o test '-Dtest=LiveAdmissionOpenApiContractTest,QuizPublicationMySqlIntegrationTest#liveStandings*+liveScoring*'
```

The fixtures cover all five saved modes, a scored and a pending response, and
opening the next round without revealing it in an end-of-round view. The
two-round case checks the exact 40 and 42 second tie times after an early close,
then applies real confirmed revisions out of order and rebuilds with a fresh
service. Equal-score, equal-duration cases exercise both accepted completion
time and pseudonym ordering. Reads reject unknown opening, closing and
membership formats. Publication verifies the same membership evidence even when
the preview version was issued before the unsupported row appeared. The final
read preserves committed answers across a backward clock step at close or
removal. The final standings require a current grant and original membership. Membership termination on either side of round closure keeps
omission time consistent even when clock order disagrees with committed round
order. A V167 receipt keeps its original timestamp across V168. MVC rejects a
second JSON document before dispatching publication. Standings metrics
distinguish pending and released reads, and acknowledged publication from
replay. Lag samples use the oldest accepted response still awaiting a score
and the MySQL statement clock. The fixtures cover more than ten minutes of
backlog, clearing the oldest response first, a backward clock step, waiting
for release alone, and a read with an unacknowledged commit. Manual publication
verifies both possible outcomes of a lost commit acknowledgement. A same-session
retry waits for the holder while another session
on the same quiz publishes and commits. The scalar JDBC projection compares
one- and 22-item publications and explains the actual response query. Read work
scales with committed rounds and responses in the session. Unopened questions
do not enter the read, and there is no JPA relationship loading. Finish with the
four-worker clean verification gate and the dedicated local Postman scenario.

## Committed Live round notifications (#587)

On JDK 17 and disposable MySQL in the offline environment, run:

```bash
./mvnw test '-Dtest=LiveEventDeliveryActivationTest,QuizPublicationMySqlIntegrationTest#liveOutbox*+liveRounds*+liveRecovery*+liveResponse*'
```

The fixtures open and close actual Live rounds, inject a failure after the
queue write and observe durable state from a separate transaction. They exercise
replay after both possible outcomes of a lost commit acknowledgement. The fake
transport checks the permitted envelope, the exact retry ID, and isolation of an
unrelated stream while a worker is in flight. The scheduler fixture also
commits recovery of another round while the transport is held. Compare the
indexed head plan with one and 24 queued events. The upgrade fixture preserves
a real V164 round without creating a historical notification. Inspect persisted
backoff values, the ordered dispatch head, quarantine after a lost commit
acknowledgement, and the format tags for valid and unsupported events. Check
publication lag with a skewed application clock and during a real InnoDB lock
wait. Finish with the standard four-worker clean verification. #587 adds no
public HTTP scenario.

## Individual Live event streaming (#1006)

Run the stream contract and focused MySQL cases with the offline test
environment:

```bash
./mvnw -o test '-Dtest=LiveAdmissionOpenApiContractTest,LiveEventDeliveryActivationTest,QuizPublicationMySqlIntegrationTest#liveSse*'
```

The MySQL cases invoke the outbox worker and SSE adapter with real Live
authority, committed transitions and MVC streams. They count emitted frames
before client processing, simulate an acknowledgement loss after the first frame,
and retry the saved event after recreating the adapter. The V174 upgrade case
writes with the previous outbox schema and delivers that event after V175. The commit fault cases
check both durable outcomes with a fresh observer. For removal and revocation,
the authorized peer's ordered frames establish that the original connections
were exercised. The OpenAPI cases check discovery, initial authentication and
private diagnostics when an open stream completes off-thread. With the actual
MVC persistence interceptor and MySQL, the host and participant streams leave
Hikari at its idle baseline. The host permission test revokes `QUIZ_UPDATE`
before the expiry worker commits the next event. Lock and pool tests cover
independent delivery while an event row stays locked, bounded acceptance when
all pool connections are borrowed, and retry of the original event. Finish with the standard
four-worker clean verification and the dedicated local Postman scenario.
The close tests hold the first HTTP flush after a rejected write or an
uncertain acceptance and observe the neighboring room through its original
stream. They also check a close retried by the heartbeat. The exhausted-pool
test measures the real 28-second acceptance timeout against the 30-second claim
lease. The delayed transaction tests interrupt the publisher once the worker
has written the acceptance and entered commit. They verify cancellation on both
threads, hold the write uncommitted through all four attempts, then observe
commit and rollback separately and check `UNKNOWN_OUTCOME`.

## Raw Live event retention (#1007)

With JDK 17 and the offline disposable MySQL environment, run:

```bash
./mvnw -o test '-Dtest=LiveEventDeliveryActivationTest,QuizPublicationMySqlIntegrationTest#liveRetention*'
```

The fixtures enqueue and acknowledge real round transitions, verify microseconds
on both sides of the 90-day cutoff, and reuse an issued HTTP cursor across a
gap produced by the worker. They check the released standings and accepted
response, score and transition rows from committed state. The durable SSE
acceptance and quarantine cases keep the original events available to delivery
recovery. Hold tests cover current authorization, replay, overlap and the exact
expiry boundary. The lock test observes a peer deletion before the first session
commits its hold. The index plan and a larger backlog check the bounded scan,
and both outcomes of a lost commit acknowledgement exercise restart from saved
state. The V175 upgrade fixture retains the old writer's events and SSE evidence.
These paths use scalar JDBC queries. Finish with the four-worker clean
verification gate.

## Live outcome retention and recovery (#1052)

Use the isolated MySQL setup above with JDK 17 and run the focused cases first.

```bash
./mvnw -o test '-Dtest=LiveEventDeliveryActivationTest,QuizPublicationMySqlIntegrationTest#liveRetention*+liveRestore*+liveResume*+liveOutboxUpgrade*'
```

The publication fixture applies V177 audit and V235 retention alongside its
historical Live upgrade track. It uses real Live writers, a controlled clock
and a local installation double. Compare committed worker receipts with
preview, exercise a concurrent hold and check an unrelated session. Disconnect
after observing deletion, receipt, audit and delivery together on the committing
connection. Check both rollback and lost acknowledgement from fresh transactions.
Compare one and two parents at the JDBC statement boundary, including the
response and score graph. No JPA relationship traversal is involved.

Keep the V235 event index installed even after the V164 upgrade fixture rebuilds
the outbox. Check the captured 64-event replay with `EXPLAIN`. It must use
`PRIMARY` in round order without a filesort. A 65-event gap still uses a snapshot.
Pause the host between session and transition reads and race it against history
removal in both orders. Observe the shared and exclusive InnoDB locks, an
independent room advancing, and only the original finished state or a missing
session.

Save committed pre-cleanup rows and an independent copy of the worker receipt.
Disable the original adapter and restore the earlier rows. Rebuild the readers,
control, guard and database connections in a parentless Spring context. Close
it after replay and resume from the durable checkpoint in another fresh context
with the same journal. Verify blocked resume, standings, scoring and dispatch
and repeat the original step after verification. Check the original
removal time and backup deadline, authorized snapshots, surviving scores and
absence of retired events. Incomplete coverage and a different history of the
same length must keep access closed. Exercise the local Live Postman folders
31, 32 and 40–42 and the full four-worker verification gate. These checks
establish local behavior only. See the [activation requirements](architecture/policy-driven-quiz-execution.md#live-outcome-retention-and-recovery-1052)
for independent installation evidence and backup verification.

## Individual Live provisional scoring (#656)

Use JDK 17 and the existing offline launcher with disposable MySQL. Start with
`LiveRoundScoreTest`, `QuizPublicationMySqlIntegrationTest#liveScoring*` and
`LiveAdmissionOpenApiContractTest`, then run the standard four-worker clean verify.
The scoring integration cases submit through real Live membership, round and
response services. They check the saved opening window after host force-close and republication,
exact subsecond timing, stable replay after recreating the service without the
original adapter, rejection of invalid and unsupported evidence, and rollback
after the score write is reached. Simulated loss of the commit acknowledgement
checks replay with and without a committed score. Concurrent calls for the same
response preserve one fact. Scores for a different response in the same round
and for a separate publication can commit before the first call releases its
lock. Small and large publications exercise bounded
statement and question-row counts, and MySQL explains the actual scoring queries
against populated records. Replay rejects damaged v1 windows and reads a frozen
v1 configuration independently of the session writer. A successful score write
keeps its bound values out of Spring JDBC TRACE. The existing Live HTTP contract
tests cover the response boundary. Scoring is internal and adds no HTTP scenario.

## Individual Live scoring recovery (#1005)

Use JDK 17, disposable MySQL and the offline test environment.

```bash
./mvnw -o test '-Dtest=QuizPublicationMySqlIntegrationTest#liveScoringWorker*+liveResponseJoinedRollbackRemovesReachedWriteAndPermitsSameCommand,LiveAdmissionOpenApiContractTest'
```

The HTTP fixture observes a committed receipt, interrupts the configured
scheduler at the score append, then starts a fresh scheduler on the same
database. Check the persisted score before replay and check the released
standings after the final close. The leave case proves the durable score and
the existing 404 for replay. Additional MySQL cases cover answer/queue rollback,
a locked response with an independent peer in the same round, both outcomes
of a lost score commit acknowledgement, unsupported scoring versions and
a bounded upgrade scan that resumes from its saved checkpoint after V174
migrates existing response facts. Inject unexpected scoring, work-removal and
deferral failures after reached writes. A separate response on the same
publication must commit in the same poll and the warnings must identify only
the failed stage. Capture Spring transaction DEBUG logs at both callback
boundaries and verify that the original exception graph is absent. Run the
entire publication integration class when changing Live migrations so its
older-schema fixtures are covered.
Finish with the four-worker clean verification gate and the local Postman
scoring scenario.

## Individual Live response acceptance (#586)

On JDK 17 and disposable MySQL, run the Live response cases in
`QuizPublicationMySqlIntegrationTest`, `LiveAdmissionOpenApiContractTest` and
`LiveJoinQuotaTest`. Use real publication bindings, admission, round transitions
and response persistence. The tests check one immutable response per member/round,
authorized replay after finish, expiry after a reached membership lock wait,
reached-write rollback, bounded SQL reads across publications and concurrent
submissions from the same and different members. An invalid gap identifier is
rejected both before and after acceptance. When a stored question type disagrees
with its binding, the response service reports unavailability. A wrong answer
type for a healthy question is rejected as invalid input. Damaged published
content and a publication read failure leave no partial rows and permit retry
after recovery, including during lobby creation.
The opt-in Live operation shares the `live` group and retains private, no-store
success and error responses, including for absent or JSON null request bodies.
Finish with the standard four-worker clean verification and the dedicated local
Postman scenario.

## Individual Live current question (#1003)

Use JDK 17, the offline environment and a disposable MySQL server:

```bash
./mvnw -o test '-Dtest=LiveAdmissionOpenApiContractTest,QuizPublicationMySqlIntegrationTest#liveCurrentQuestion*+liveLateAdmissionFollows*'
```

The real participant route reads one pinned question in each supported text
format, compares the small and large publication reads, and checks that a
replacement publication leaves the active question unchanged. The same route
denies foreign grants, terminated memberships, stale or future items and
missed rounds. MySQL fixtures check both lock orders against host close and the
inclusive opening and exclusive deadline at microsecond precision. The MVC
contract checks named schemas, bearer authentication, disabled routes, and
redaction during successful rendering and problem responses with DEBUG and
TRACE enabled, including percent-encoded route literals and identifiers and
the UUID spellings accepted by MVC conversion.
A caller-owned opening is rolled back and remains unreadable.
A reached JDBC fault changes a readable question from 200 to 503, and a new
read succeeds after removing the fault. The FILL_GAP HTTP fixture submits the
integer gap ID and display text from GET, then verifies the committed answer
and one persisted point from the Live scorer.

Finish with the four-worker clean verification and the dedicated local
Postman scenario.

## Internal individual Live rounds (#585)

Run the existing publication integration fixture with JDK 17, the offline test
environment and a disposable MySQL database:

```bash
./mvnw -o test '-Dtest=QuizPublicationMySqlIntegrationTest,LiveAdmissionOpenApiContractTest,LiveJoinQuotaTest'
```

The fixture uses real publication, admission-compatible sessions and V160. It
verifies authored order after republication, replay through a recreated service,
current host authority, force-close audit evidence, preserved deadline and a
host/system race at the same version. It observes the reached append before
rollback, checks that a separate connection cannot observe an uncommitted
transition, and proves that a second session on the same publication makes
progress while the first holds its lock. The read test compares statement and
returned-row counts across short and longer publications. State and item reads
are scalar JDBC queries, without JPA relationship traversal. Additional tests
lose the acknowledgement before and after a real commit, reject an unknown
event version on read, replay and write, and verify exact replay for a valid
Unicode audit reason. Phase-age observations use stored times and require a
committed transaction. Finish with the standard four-worker clean verification.
The existing Postman scenario covers admission. Round progression is exercised
through the internal application services.

## Individual Live admission (#583)

Run the focused contract, quota and MySQL tests with JDK 17, the offline test
environment and a disposable MySQL database:

```bash
./mvnw -o test '-Dtest=LiveAdmissionOpenApiContractTest,LiveJoinQuotaTest,CorsConfigTest,QuizPublicationMySqlIntegrationTest#live*'
```

The real MySQL suite creates sessions and issues grants through the Live application
services. It covers last-seat contention between distinct accounts, a duplicate command
from concurrent workers, stable replay through a newly created service, loss of grant
authority, rejection after session completion, rollback after a reached insert, and rollback when a
caller catches either a missing or a revoked grant denial. The bounded count and latest
admission aggregate both use the session/account index. Admission reads scalar JDBC rows and does not traverse
JPA relationships. Two concurrent standalone calls exercise the real durable limiter
and each holds at most one connection at a time. Timeline tests use fast and slow host
clocks, cover an older future-dated lobby whose grant would expire before admission,
and verify start ordering and exact replay.
The occupancy metric records both committed seats, including the fill to capacity,
and excludes replay and rollback. HTTP tests cover browser preflight, credential-free
MVC argument logs at TRACE, rejection of trailing content before service invocation,
unchanged parsing with Attempt response acceptance enabled or disabled, typed conflicts,
throttling, schema discovery, and the disabled route. Use the
canonical four-worker full verification gate before handoff.

### Active-session admission (#1002)

`QuizPublicationMySqlIntegrationTest` runs the actual join and round writers in
independent `READ_COMMITTED` transactions with the same MySQL microsecond. It
observes a real session-row lock wait and an independent admission on another
session of the same quiz. The test reads the stored version and checks snapshot,
resume, response acceptance and standings in both commit orders. It also covers
capacity, a reached insert followed by rollback, and lost commit acknowledgement
with and without a committed membership. V172 is applied over a retained
pre-start membership and its original join receipt is replayed.

`LiveAdmissionOpenApiContractTest` checks that `joinLiveSession` documents the
versioned eligibility rule, retains named request and response schemas, and uses
the existing problem response model. The grouped and full schemas describe the
relative `instance` in the HTTP problem response as a URI reference.

## Internal individual Live session (#582)

On JDK 17 with an isolated MySQL 8.4 instance and the offline test environment, run:

```sh
./mvnw -o test '-Dtest=QuizPublicationMySqlIntegrationTest#live*'
```

The fixture exercises real authoring and publication, Spring services and the Live
schema. It covers exact command replay after subsequent edits and service recreation,
denials after permission revocation and ownership changes, rejection of unpublished
revisions, competing commands, rollback after each reached write, retry, and independent
Attempt and Learning stores. Two connections reproduce the earlier stale snapshot and
verify rejection under explicit and default `REPEATABLE READ`. Under `READ COMMITTED`,
replay and reads observe the same peer commit and the caller can roll back its own
changes. Different service clocks exercise create, admit and start on the MySQL timeline. The SQL
check measures a host read across multiple Live sessions and two distinct publications
with different numbers of items. Finish with the standard four-worker clean verification.
Postman coverage begins when an owning issue adds a public Live operation.

## Offline package retention and recovery (#1051)

Run the targeted MySQL scenarios with the offline environment and disposable
MySQL, followed by the four-worker gate:

```sh
./mvnw -o test '-Dtest=AttemptStartMySqlIntegrationTest,DraftCommandMySqlIntegrationTest'
python3 tools/testing/context_benchmark.py verify --workers 4 \
  --output /private/tmp/quizmaker-1051-verify-RUN
```

The expiry fixture starts a real practice attempt and issues a real package.
It verifies the saved expiry, the 30-day detail cutoff, the 90-day security
cutoff, the single-use marker, and a reached failure between working removal
and mandatory audit. It also loses the acknowledgement on both sides of
commit. A fresh transaction distinguishes rollback from committed removal.
Retrying the same command returns the original time once either case converges.
Changed input or operator under the
original command ID conflicts. The security preview reads a bounded page of
one package with the same number of SQL statements as other packages are added.

The recovery fixture commits an Offline answer, archives a pre-revocation
snapshot, revokes through the application service and copies its committed
removal evidence to a separate disposable catalog. It restores the earlier
rows, uses fresh service instances and the independently read journal, and
checks that incomplete coverage and a reached checkpoint failure keep the
package fenced. Replaying the committed revocation twice preserves the original
time and backup deadline, accepted answer, canonical receipt and marker. The
original revocation event survives with its original ID and timestamp and
expires at its original 90-day cutoff. An older V219 removal fact without an
event ID uses the exact archived event.
The real download boundary returns its existing 503 problem while coverage is
pending and its existing 404 problem after the revocation is restored.

Two additional fixtures confirm the independent operation history. A snapshot
before issuance with zero removals keeps access closed until the archive
confirms the issuance, then restores the single-use marker and prevents a
second package. A snapshot before the first draft keeps the committed
canonical receipt and restores the original sequence from a separate catalog.
A checkpoint failure after inserting the sequence rolls it back. After recovery
another command at the same sequence conflicts and the exact original command
gets its original receipt. The test reads and compares the entire persisted draft.
The original `ISSUED` and `COMMAND_APPLIED` events also survive the relevant
earlier snapshots with their original IDs and timestamps. Missing evidence increments
the bounded restore failure counter. Verified proof of no issuance opens only
the exact checkpointed window. A truncated security proof leaves a package
with a real restored event unavailable.

The pre-issuance revocation fixture restores security history with no package
row or metadata-removal receipt. The scoped binding and checkpoint roll back
together on an injected failure. A different installation cannot remove the
event. The correct scope removes it at the original 90-day boundary and
releases the binding after the last event. A failed mandatory audit rolls
back the deletion of both the event and the binding. A second fixture retires the event
before restore and proves that committed removal is replayed before access
opens. Repeating recovery leaves the retired event absent.

The damaged-snapshot fixture restores the correct package ID with a different
form ID. It captures real payload and metadata removals in the independent
journal and checks that the replay reaches no destructive SQL and leaves the
checkpoint, package row and bytes intact. The metadata-removal case also
damages the restored row between committed steps. The next step blocks, and
recovery resumes from the same checkpoint after the correct form is restored.

In the concurrency fixture, one participant's cleanup holds the attempt root
after clearing the bytes. Their queued answer reaches the competing lock,
while another participant on the same revision commits and a fresh read sees
the peer's answer. The waiting command is denied after cleanup commits.

The test's installation authority is a local double. Production use requires an
independently durable archive and verified coverage for the installed topology.

## Offline accepted-response and final-submit replay (#652)

On JDK 17, use the fake provider environment and a disposable MySQL instance:

```sh
./mvnw -o test -Dtest=OfflineFinalReplayOpenApiContractTest,OfflineDraftReplayOpenApiContractTest,OfflinePracticeContractTest,DraftCommandMySqlIntegrationTest
```

The real MySQL fixture publishes a quiz, starts untimed practice and issues an encrypted
package. It checks the shared draft/final sequence, whole-queue retry after submission,
changed payload conflict, first denial and committed prefix, terminal rollback after a
reached sequence insert, concurrent online submission, expiry between commands, and
separate quota admission across service instances. It checks the server error and identical
retry after repairing corrupt evidence on first submit, plus one size sample per validated
queue. The replay adapter uses the existing indexed JDBC reads and checks that a multi-command
request reads the payload once. MVC covers the bounded JSON and ProblemDetail responses, auth,
group discovery, and the default-disabled route. The contract test validates the published
request example against the generated schema and checks HTTP and schema agreement on
unknown fields for all eight offline response types, including nested gap and match entries.
Finish with the standard four-worker clean verification.

The default local Postman stack has no offline issuance and key fixture. Local test
keys are supplied only within the isolated MySQL test. The enabled end-to-end client
scenario and provisioning remain under #691.

## Offline draft replay (#581)

On JDK 17 with a disposable MySQL server and the offline test environment, run:

```sh
./mvnw -o test -Dtest=OfflineDraftReplayOpenApiContractTest,OfflinePracticeContractTest,DraftCommandMySqlIntegrationTest
```

The MySQL suite uses real publication, draft-enabled start, encrypted package issuance,
canonical draft commands and durable receipts. It verifies that a valid prefix remains
committed when the next command conflicts, that a restarted service returns the original
receipt, and that a failure after inserting the sequence rolls back both the draft and its
evidence. It checks current package access, the shared replay quota, actual READ COMMITTED
and one bounded payload read across multiple commands. It also checks the 10,000/10,001
Unicode code point boundary with a second draft in the queue, JDBC failure redaction at the
sequence and quota transaction boundaries, and the expiry reason at the recorded package
deadline. The replay path uses indexed JDBC reads. MVC tests check authentication, input
limits, progress disclosure, grouped schemas and discovery. Finish with the standard
four-worker clean verification.

The default local Postman stack has no offline issuance and key fixture. MVC exercises the
HTTP contract and real MySQL exercises the canonical storage integration. The enabled
end-to-end client scenario and provisioning remain under #691.

## Authorized offline package download (#651)

Use JDK 17, the offline test environment, and a disposable MySQL instance. Start with
`./mvnw test -Dtest=OfflinePackageDownloadOpenApiContractTest,OfflinePracticeContractTest,AttemptStartMySqlIntegrationTest`.
The MVC contract checks the binary response, authentication, errors, headers, discovery in
`attempts-v2`, and absence of package bytes in DEBUG and TRACE response logs. The MySQL fixture
issues a package through the actual publication, start, and crypto services and downloads it through
the HTTP adapter. It compares exact bytes after a retry, tests
current permission, a second account, expiry, limits, corruption and revocation, and injects a
reached JDBC payload-read fault before a successful retry. It measures the read path with 5, 10,
and 20 saved items and proves two independent adapters share one atomic account quota while a
second account can still download. A missing-package request spends the last permit, so the next
request receives `429` before reading package storage. Apply the existing four-worker clean
verification after the scoped checks. The ordinary local Postman stack does not have an offline
issuance or key fixture.
Public activation and end-to-end client consumption remain under #691.

## Protected offline package issuance (#580)

Run `./mvnw test -Dtest=OfflinePracticeContractTest,AttemptStartMySqlIntegrationTest` with the
supported JDK and a disposable MySQL instance. The manifest suite verifies the encrypted
envelope, its final byte limit, binding tampering, version denial, rotation and retirement.
The MySQL suite issues packages from actual publication and attempt writes, exercises current
authority and exact replay, observes the lifecycle lock during concurrent issuance and revocation,
and checks expiry, retention, and rollback after an actual storage write. It also verifies package
visibility after a real accepted answer, current limits on stored packages, and diagnostic redaction
in rollback logs. It measures fresh
issuance and replay reads separately across different persisted publications and form sizes.
The issue provides an internal service. HTTP download and its Postman coverage belong to #651.

## Author section API (#632)

Use JDK 17 with disposable MySQL and the offline test environment.

```sh
./mvnw -o test -Dtest=QuizPublicationHttpMySqlIntegrationTest,QuizCaseContentMySqlIntegrationTest,StructuredFormMaterializerMySqlIntegrationTest,ParticipantAttemptViewOpenApiContractTest
```

The MVC/MySQL suite publishes a flat quiz followed by two section revisions. It exercises
literal text and Unicode document selections, current authority, stale and inaccessible
sources, exact replay after deleting the source document, and rollback after the case rows
are written. Fresh reads verify immutable history, the implicit flat section, output fields
and the unchanged flat publication head. The sections-only fixture verifies format 2, one
publication receipt, authored question order, rejection of unmatched surrogates without a
receipt, and round-trip text with supplementary Unicode characters. The HTTP suite also
checks the bounded author-read metric labels. The physical MySQL probe compares the author layout
queries and bytes for multiple sections and cases. The read path uses JDBC layout projections.
The participant fixture verifies delivery and resume through the existing section boundary.
Full and grouped OpenAPI checks cover operation discovery, named schemas and examples, plus
rejection of extra case source fields and an empty `DOCUMENT` ranges array.

## Prepared sectioned starts (#1079)

Use JDK 17, disposable MySQL and the offline provider configuration.

```sh
./mvnw -o test -Dtest=StructuredFormMaterializerMySqlIntegrationTest,SectionedAttemptStartActivationTest,ResponseAcceptanceOpenApiTest,SectionProgressOpenApiTest
```

Publish a flat quiz, its sectioned revision with an atomic case, and the exact
timed or untimed section policy through the production services. Start through
the existing v2 HTTP operation, read saved progress, and explicitly deliver the
first section. Compare committed form membership, first deadline, authorization
and hidden future content before and after restart, republication and new-start
pause. Recover the original body and key after both uncertain commit outcomes.
Two identical commands converge while a different authorized actor on the same
revision can commit before the first transaction releases. Inject failures
after form and clock writes and check durable state from a fresh transaction.
Remove a saved case-text binding from either the first or a later section in the
disposable schema. Verify that neither an attempt nor a clock survives the
rejection, then restore the binding and retry with the original key and body.
Check that the start gate and Spring controller conditions agree for literal
true values, an absent flag, and alternate boolean spellings.
Check full and grouped OpenAPI, including the optional progress link and the
flat acknowledgement. Finish with the standard four-worker clean verification.

## Section-scoped participant delivery (#615)

Use JDK 17 with disposable MySQL and the offline test environment.

```sh
./mvnw -o test -Dtest=StructuredFormMaterializerMySqlIntegrationTest,ParticipantAttemptViewOpenApiContractTest,NavigationOpenApiTest
```

The structured fixture publishes actual case text, captures a policy and form, and
uses the real section, navigation, and participant-read boundaries. The view returns
only the eligible section and only committed current-item content in one-at-a-time mode.
Verify the pending view before explicit delivery, stable item and case text after
recreating the reader and publishing a later revision, and absent future content.
For whole-section delivery, verify that one section marker covers both questions
and supports readback of an accepted second question without per-item markers.

Verify both allowed and denied closed-item readback, including unchanged cursor,
responses, and receipts. A readback has no answers or working position. The fixture
uses valid accepted-response evidence for the navigation/read contract. The structured
answer API has a separate conformance gate. Verify first delivery at the saved deadline,
successful on-time delivery, rollback after actual writes, competing commands, and
exact replay. Measure SELECTs and returned rows/column bytes for small and larger forms.
The case-text query is batched for authorized case bindings. Fixed form and revision
metadata still scale with form size.
Exercise reference-only case bindings before first delivery, ordinary advance, and
whole-section delivery. Compare position, trace, results, and receipts from before the
command. Verify that an authorized readback's returned item UUID is absent from both
the MVC request line and handler arguments. A reached route-classification fault must
return a bounded 503 and put only sanitized diagnostics in the repository transaction log.
Compare text and image-bearing matching questions for first delivery, advance, and
whole-section delivery. Two identical commands against unsupported content must return
422 with the original position, trace, and receipts. Text controls commit a single
delivery and remain readable through participant GET. The SQL probe checks that the
binding query is batched over just the target item or active section.
Repeat the same delivery paths with a corrupted saved option count or form fingerprint.
Both identical requests must return 500 without changing the position, trace, navigation
results, or receipts. Restore the saved data and use the same key to commit one delivery,
read the question through GET, and confirm exact replay. The SQL probe checks one query
each for the order root, item counts, and option rows on a multi-item form.

Run the standard four-worker clean verification after the scoped checks. A structured
attempt can be constructed in the MySQL fixture. The public start and complete sectioned
HTTP workflow remain gated by #711, so the local collection cannot run a standalone
sectioned start/resume scenario.

## Authoritative section timers (#660)

Use JDK 17 with the existing disposable MySQL and offline provider configuration.

```sh
./mvnw -o test -Dtest=StructuredFormMaterializerMySqlIntegrationTest,SectionProgressOpenApiTest,AttemptExpirySchedulerTest,AttemptExpiryContractTest,AttemptTimingTest
```

The structured fixture writes real policy, form, participant, lifecycle and clock
evidence. It exercises the shared worker, section closure and the timing gate before
a future delivery request. The tests cover an on-time control, a late first request,
scheduled and explicit break starts, overall deadline precedence, last-section handoff,
restart, duplicate processing, a held participant write and rollback after a real
transition write. OpenAPI tests cover the named optional timing object, its examples,
authorization and discovery. Finish with the existing four-worker clean verification.
The item-write regression confirms a real MySQL row wait while server time crosses the
deadline, with controls for an open section and a closure committed by the holder.
The opening regression holds the attempt lock until the next section opens. It checks
that receipt one microsecond before the saved opening is stale and receipt exactly at
opening passes the gate, with both timed and untimed sections.
The restart regression shifts the clock while keeping either a submitted or expired
predecessor in the journal and checks that reads, delivery and a fresh submission
reject the mismatch without a transition or receipt. Read checks compare two and five
sections before and after continuation. An opened timed section adds one primary-key
lookup for its predecessor. The shared structured form read still scales in rows with
membership size.

## Final section submission and recovery (#1080)

```sh
./mvnw -o test -Dtest=StructuredFormMaterializerMySqlIntegrationTest,AttemptSubmissionMySqlIntegrationTest,SectionProgressOpenApiTest,AttemptSubmissionOpenApiTest,AttemptExpiryContractTest,AttemptExpirySchedulerTest
```

Use the offline JDK 17 environment and disposable MySQL. The structured tests
exercise the participant receipt transaction, the canonical submission and
grading writers, an already committed timer request, and the shared expiry worker.
An independent attempt on the same revision can submit while the first attempt
holds its transaction. The migration verification starts with a v193 terminal
request and no expiry work, then verifies one terminal submission after v194.
For a failed grading-intent write, check that the same request remains queued
and completes at its saved deadline on retry. The review regressions also move
the wall clock backward during final submission, remove an earlier or terminal
journal step, and reintroduce an open clock or change the retired timer's deadline.
Verify consistent grading time, one bounded journal query for both two and five
sections, and recovery only after consistent evidence is present. Run the standard four-worker
clean verification after the scoped tests. A clock regression after batch selection
must defer intact terminal work without a failed batch item. The next on-time pass
commits one submission and grading intent. #1079 supplies public section start
and #711 verifies integrated start and release before activating the flow.

## Section submission and continuation (#659)

Run the contract and persistence checks on JDK 17 with disposable MySQL.

```sh
./mvnw -o test -Dtest=SectionProgressOpenApiTest,StructuredFormMaterializerMySqlIntegrationTest,SectionExecutionPolicyMySqlIntegrationTest,SectionPolicyResolverTest,CommandReceiptTest,CanonicalPolicyFormatTest
```

The MySQL fixture composes real immutable revisions, captured policies, forms, subject
bindings, lifecycle, section transitions and command receipts. It exercises closure,
reconnect, continuation, authorization on replay, completeness, rollback after a
stored transition, and duplicate expiry. The progress query check uses two and five
sections and compares SQL statement counts. The MVC suite verifies the disabled
default, discovery, named schemas, authorization boundary, private response shape and
malformed requests.

Finish with the standard four-worker clean verification. Public sectioned start,
delivery and clock activation remain gated. A fixture that can establish an internal
sectioned attempt for Java tests does not establish a runnable public Postman workflow.

## Section override resolution (#553)

With JDK 17, start with:

```sh
./mvnw -o test -Dtest=SectionPolicyResolverTest,AttemptPolicyResolverTest,CanonicalPolicyFormatTest,PolicyResolutionBoundaryTest,AttemptCommandsTest,ResolvedAttemptPolicyTest,PolicyValidationTest,PolicySnapshotTest,AttemptTimingTest,QuizRevisionSectionsTest,QuizRevisionCasesTest
```

Use the actual policy resolver and immutable revisions with ordered sections and an atomic
case. Cover inherited values, both section completeness overrides, shortening and disabling
a permitted break, and the unchanged overall time and timeout outcome. Check matching
global policy and configuration revision bindings, and reject cross-revision timing and
completeness. Exercise the runtime snapshot/command denials for a section-policy base.
Include rejection for first-section/untimed breaks, a longer or globally forbidden break,
sub-microsecond and unrepresentable durations, duplicate or unknown sections, and another
revision reusing its section IDs. Run 8,000 sections both with and without breaks.
Compare the frozen v1 hash and existing flat golden vectors, including order invariance,
explicit provenance and the implicit-flat compatibility control.
Use inherited and per-section timers to test rejection of edit-until-attempt-finalization
when a section may close independently. Against a ten-minute attempt duration, reject
five-minute section timers and accept equal or longer timers. With only an absolute
deadline, check rejection when there is no guaranteed duration bound. Include untimed
grouping, whole-attempt expiry and a single section as positive controls. Assert one
rejection count per base error and one success count after the final resolution.

Finish with the four-worker clean-verify gate. The resolver has no database reads or writes,
so there is no new relationship loading to measure. No new Postman scenario is needed for
this internal operation. The section timing and submission runtime are verified separately
by their owning issues.

## Captured practice language (#95)

With JDK 17 and disposable offline MySQL, start with:

```sh
./mvnw -o test -Dtest=ParticipantAttemptViewMySqlIntegrationTest,AttemptDeliveryMySqlIntegrationTest,ParticipantAttemptViewOpenApiContractTest,AttemptFormOpenApiContractTest,ResolvedAttemptPolicyTest
```

The translated scenarios use real author saves, publication, start, switch and participant
read. They cover incomplete latest translations, warnings, stable captured versions, exact
replay, denied switches, outer rollback after real writes, and concurrent switches through
the lifecycle lock. Both v2 GET routes prove the same captured content before and after
switching, with and without mixed-language fallback. Injected MySQL deadlocks at the lifecycle
lock and nested permissions read leave the selection intact and produce the same retryable
outcome. The result release suite also distinguishes a deadlock from storage unavailability
at the released review's submission lookup, then proves rollback and exact replay.
The focused policy test proves the formal default and the explicit override.
The read fixture uses three parent attempts per form size and counts the SQL statements
through both serialized responses. Full and grouped OpenAPI describe the optional language metadata
and mixed-language marker on the existing v2 reads.
The public start and switch are still gated, so the local Postman collection has no new
scenario for these commands.

Finish with the existing four-worker clean-verify gate.

## Immutable author translations (#94)

On JDK 17 with the disposable MySQL 8.4 test environment and offline provider fakes, start with:

```bash
./mvnw test -Dtest=TranslationManifestTest,QuizPublicationHttpMySqlIntegrationTest
```

The manifest tests cover all supported question types, stable option IDs, gap markers, and
missing versus invalid material. The publication materializer produces real retained media
references and stable item IDs for image-only choices with absent and empty captions across
all five supported choice families. The FILL_GAP HTTP regression publishes two numbered gaps
with a bank, permits a partial translation and reordered numeric markers, and rejects a complete
bank with a missing answer or an answer moved to a distractor's UUID. A rejected write creates
no version or receipt. Correcting it with the same command succeeds independently under
`tr-TR` and `en`. A retained ambiguous bank still allows partial drafts. The grouped and full specs check
the translation-specific problem schema on 400 alongside other expected errors.
The HTTP tests publish ordinary source questions and exercise
the real JWT, owner permission and JDBC paths. Check incomplete and complete versions,
historical reads, exact retry after an edit, denied foreign ownership and revoked permission,
malformed payloads, and named schemas in grouped/full OpenAPI and API discovery. The transaction
fixture checks visibility after an actual INSERT, injects rollback and lost acknowledgement,
and starts two valid contenders at the write boundary with one successful durable winner.

Finish with the existing four-worker clean-verify gate. Use the dedicated local Postman stack
after verification. The JVM tests use no external translation, AI or storage provider.

This guide explains which test style to use, what behavior to prove, and how to keep tests trustworthy. It applies to human contributors and AI agents.

## Editable responses and finalization (#834)

With JDK 17 and disposable offline MySQL, start with:

```sh
./mvnw -o test -Dtest=AttemptSubmissionMySqlIntegrationTest,DraftCommandMySqlIntegrationTest,DraftCommandOpenApiTest,DraftCommandActivationTest,ResolvedAttemptPolicyTest,AttemptPolicyResolverTest
```

The editable scenarios use the canonical start and private draft commands. They check recovery of a
proposal, explicit confirmation, stale confirmation after an edit, foreign-subject denial, no
feedback before acceptance, and durable replay. Real MySQL errors after three and eight accepted
inserts must leave all provisional work intact and the attempt open. Controlled independent
transactions exercise edit-first and close-first with exact failure reasons. Numeric intent and
trailing JSON fail before any draft, receipt, or attempt state change. The real automatic grader
persists one result after voluntary submission and one after an expired attempt, using committed
accepted responses and preserving unanswered items. Deadline processing uses the saved effective
time and leaves pending proposals and ordinary draft rows untouched. Three attempts with two versus
twelve items measure the bounded reads for recovery and finalization. Run the full four-worker
clean verification after those checks pass.

The selection regression grades two delivered questions from a three-question revision for
`MANUAL_SET`, `RANDOM_COUNT`, and timed `RANDOM_PERCENTAGE` using the persisted form. Missing or
inconsistent selection evidence and an invalid form fingerprint leave the submission queued without
a partial result. The same submission grades once after the valid evidence is restored. Three forms
at each of two selection sizes record bounded grading reads. An exact replay of the losing edit or
submission receives the same denial and leaves the committed state and receipt count intact.

## Private draft cleanup (#628)

With JDK 17 and the disposable offline MySQL environment, start with:

```sh
./mvnw -o test '-Dtest=AttemptSubmissionMySqlIntegrationTest#draftCleanup*'
```

The focused tests use real draft writes, immutable responses, and voluntary and timed
finalization. A transaction-local authority fixture supplies record-specific retention
and hold decisions. The tests verify that eligible copies are removed while active,
unresolved and protected rows survive, and that immutable evidence and exact command
replays remain intact. On a completed attempt, an unsupported eligibility version and a
missing finalization record each independently prevent deletion. The restart fixture reaches
the actual delete and checkpoint update before a fault, then verifies durable progress
through fresh reads. A controlled interleaving commits a newer draft after the scan and
proves that a stale candidate cannot delete it. When two sweeps see the same row and one
deletes it, the other records one skipped candidate while the database has zero drafts.
A lost acknowledgement after commit is recovered using the same sweep ID. The metadata-read
check measures three attempts with two versus seven drafts at a
one-candidate batch size and verifies the ordered SQL limit and absence of response payloads.

Finish with the existing four-worker clean-verify gate. This internal service does
not create a new public HTTP scenario.

## Interrupted provider usage reconciliation (#451)

With JDK 17, a disposable MySQL server and the offline provider environment, run:

```sh
./mvnw -o test -Dtest=QuizGenerationProviderUsageTest,ProviderUsageServiceRetryTest,SpringAiStructuredClientProviderUsageTest,ProviderUsageSchemaMigrationTest,ProviderUsageServiceMySqlIntegrationTest,GenerationWorkMySqlIntegrationTest,GenerationWorkBillingMySqlIntegrationTest,QuizGenerationFacadeImplBillingTest
```

The provider tests verify start observation before dispatch with a fake transport and
preserve usage when parsing fails. The generation-work suite uses real leases
and provider-accounting writes to distinguish active, expired and replaced
workers. It checks a concurrent reporter holding the job lock, successful
reconciliation on a later pass, exact replay after a late report, and one
stable token total. An injected database write failure leaves the whole page
eligible for retry. Two pages across three owners measure four SQL statements
per nonempty update page, with no entity or collection loads. The migration
fixture proves historical states and token totals survive and an older writer
can still record a terminal fact. Concurrent reports with different token totals
leave one accepted amount and a durable conflict on the exact attempt. The V138
fixture proves a 150 ms duration across the old rounding boundary using the new
precise start column, preserves the previous timestamp schema, and checks the
bounded legacy lookup. A terminal report without a start counts as a failure.
The conflict counter increments after a confirmed conflict commits.
Billing coverage checks existing settlement
and reservation recovery using an isolated payment boundary.

Run the full four-worker clean-verify gate on the final implementation.
The public generation status uses the existing provider-usage states. The
internal scan is covered at its persistence and generation boundaries.

## Participant branch progress (#646)

With JDK 17, the offline test environment and disposable MySQL, start with:

```sh
./mvnw -o test -Dtest=BranchingAttemptMySqlIntegrationTest,ParticipantAttemptViewOpenApiContractTest,ParticipantAttemptViewActivationTest
```

The HTTP integration uses the internal trusted admission fixture with real immutable graph,
response, branch, submission, and release writers. It checks a lost-response replay, denied
hidden or foreign targets, completion over the delivered path only, terminal readiness before
explicit confirmation, corrupt persisted evidence, and committed-result disclosure.
Unsupported images in matching options or compliance statements return 422 on first request
and retry. Fresh reads verify the previously delivered path and accepted answer remain, with
no new append, decision, edge, or trace event. Text-only controls advance and resume. MVC
TRACE captures the acknowledgement on success and exact replay and verifies it hides the
delivered item identity while the HTTP body retains it.
The read records SQL counts for different committed prefix lengths. OpenAPI checks cover the
named progress and command schemas in the full and grouped specs and the authentication boundary.
Run the full four-worker verification on the final inputs before publishing the issue branch.

The trusted admission tests cover retained media and the separately released practice
result. For the public author and assigned learner path, use the #670 checks below.

## Assigned branching conformance (#670)

Run the focused suites on JDK 17 with the offline environment and disposable MySQL.

```sh
./mvnw -o test '-Dtest=QuizPublicationHttpMySqlIntegrationTest#scenario*+assignedScenario*+pausesFreshAssignedScenario*,BranchingAttemptMySqlIntegrationTest,ScenarioGraphValidatorTest,ParticipantAttemptViewActivationTest,ParticipantAttemptViewOpenApiContractTest'
python3 tools/testing/context_benchmark.py verify --workers 4 \
  --output /private/tmp/quizmaker-670-verify-RUN
```

| Checks | Evidence |
| --- | --- |
| BRANCHING-01/02 | With require-all enabled, only delivered omissions block submission. The default allows a delivered omission after explicit confirmation, grades the form 1/2 and replays the original receipt. At the deadline, the worker sees BUSY when submit holds the lifecycle row. When expiry holds it first, MySQL reports the waiting submit, which then returns 409. Fresh reads assert one submission, one finalization intent and only the winning receipt. |
| BRANCHING-03/04 | Graph validation rejects invalid or ambiguous routes. HTTP publication, assignment and start pin one revision under current scope. A stale publication denies a new start and the authorized original start receipt remains replayable. A second rostered learner's first start at and after the close returns `START_ENTRY_CLOSED` with no binding or receipt. |
| BRANCHING-05/06 | Six routes run with each of the two opposite displayed orders for the equal-credit single choice. Preview and the participant view verify the displayed order. Compare the full preview path, including the terminal, with the committed node sequence. Reuse the request and key for every advance replay. |
| BRANCHING-07 | Current protected teacher authority is independent of graph access. Revocation denies the next history page. Reached audit failure commits neither a new audit fact nor its delivery. An assigned learner receives no result or review before release. The retained practice control uses the real release writer and checks only delivered scored items in review. |
| BRANCHING-08 | Reached write faults and lost acknowledgement exercise both durable outcomes. A fresh observer checks decision, edge, append, trace and receipt; an independent learner on the same revision can advance while the first writer still holds its transaction. The default-off check leaves fixed-form practice available. |

Use the [assigned scenario Postman fixture](../postman/README.md#assigned-scenario-start-protected-inspection-and-conformance-1075-1077-670)
twice with fresh scratch directories and the verified JAR. The fixture also admits
a synthetic historical graph through the real internal writer for the unsupported-media
case. Verify the same 422 code twice and unchanged participant fields apart from
the reported server clock. Check the original persisted delivery, decision and
accepted answer from MySQL. The fixture also recreates the app after an active
attempt commits `APPENDED`. Replay the original key and body against the new
container, verify the saved form, then answer and submit on that same attempt.
The saved Newman report redacts UUIDs before writing request and assertion output.

The positive review control uses retained practice. Public result release for
assigned scenarios remains an activation gate. See the
[activation conditions](architecture/policy-driven-quiz-execution.md#assigned-branching-conformance-670).

## Durable branching execution (#574)

Run the evaluator and append contract first, followed by the real MySQL suite.

```sh
./mvnw -o test -Dtest=ScenarioGraphValidatorTest,ProgressiveFormAppendTest,ProgressiveFormAppendPlannerTest,ProgressiveFormAppendBoundaryTest
./mvnw -o test -Dtest=BranchingAttemptMySqlIntegrationTest
```

The MySQL suite owns a disposable catalog on `TEST_MYSQL_PORT`. It publishes immutable graphs
and exercises subject/policy binding, canonical answer acceptance, append, submit, expiry and
grading. It checks both score outcomes, skip at a fork, exact retry through a fresh service bean, a hidden item,
lost permission, terminal readiness, require-all and deadline contention. Faults injected after
decision, edge and cursor writes test rollback. Lost commit acknowledgements, overlapping
commands and two forms sharing one revision exercise independent transactions. Legacy opaque
rules and incomplete routing must fail before admission commits. Resume measures SQL for
multiple forms and checks that neither answer nor condition payloads are selected.
Regression cases cover unsupported attachments at entry and on a selected branch, unavailable
receipt reads after a lost commit acknowledgement, gaps or substitutions in recorded edges,
and a single path check during expiry. A selected MCQ with an image in an option returns
`UNSUPPORTED` on advance and retry. The same question with text-only options can advance and replay.
Grading read faults exercise transaction TRACE redaction
and distinguish lock timeouts, deadlocks and other database errors.

#574 has no HTTP operation. The two branch decisions and the terminal command are tested through
internal application interfaces. Participant progress and public conformance belong to #646 and #670.

## Executable scenario graph validation (#573)

Use JDK 17, the offline test environment and a disposable MySQL server.

```bash
./mvnw test -Dtest=ScenarioGraphValidatorTest,ScenarioGraphTest,ScenarioGraphMySqlIntegrationTest
```

- The deterministic validator tests exercise invalid references, strict condition versions and grammar,
  equivalent input permutations, explicit priorities, topology, and exact acceptance/rejection at
  each of the five bounds. The longest-path fixture includes a shared successor reached by a shortcut.
- Reachability cases distinguish losing edges and a default covered by both score outcomes from
  selectable routes. Cycles remain invalid in any declared component. Item cases include a repeat
  through one side of a merge, shared items in exclusive branches and distinct items for one question revision.
- The MySQL cases exercise the real first-publication path with a cycle or invalid grammar. A statement
  hook observes writing the publication key before rejection. Fresh reads prove the transaction leaves
  no key, revision, graph or question rows. Correcting the same candidate ID then publishes and replays.
  The same fresh-state and retry assertions cover a question reached only by losing priority and a
  repeated source item. A different route or two distinct item IDs, respectively, permits publication.
  Direct aggregate insertion uses the same validation. A retained V128 graph with an opaque condition
  still reads and replays, preserving its supplementary Unicode and exact condition text.
- Existing concurrent publication, lock scope, rollback, fixed-format compatibility and measured SQL
  count tests remain applicable. Validation runs on the in-memory graph and introduces neither queries
  nor JPA traversal. The internal boundary has no new HTTP scenario.

Run the full four-worker verification on the final implementation before publishing the branch.

## Immutable scenario graph revisions (#572)

With JDK 17, the offline test environment and a disposable MySQL server, start with:

```bash
./mvnw test -Dtest=ScenarioGraphTest,ScenarioGraphMySqlIntegrationTest,QuizRevisionCasesMySqlIntegrationTest,FixedFormMaterializerMySqlIntegrationTest
```

- Structural tests cover stable graph identity and authored order, exact condition retention,
  missing and duplicate identities, unknown format, and an item reference from another revision.
- The MySQL suite upgrades real format 1–3 rows from V127, verifies replay of a graph sealed
  in V128, and seals an open V132 graph after V133. The scenario writer and reads exercise exact
  replay, a conflicting replay, caller ownership, new revisions after edits and reading the original after rebuilding the
  service and repository. An older outer repeatable-read snapshot can replay the committed winner.
- Faults are injected after actual node, edge and graph header writes. Fresh transactions confirm
  rollback of the whole aggregate and then a successful retry. Two separate publication
  transactions meet at the real publication-key insert. Equal requests both succeed with one
  stored graph, and different requests have one complete winner. A separate revision commits
  while another caller holds an uncommitted sealed graph, then the first caller rolls it back.
  This includes neighboring revision UUIDs with a single terminal node and no questions.
  An open `REPEATABLE READ` caller also refuses to seal a graph when another transaction
  commits an extra node outside its snapshot.
  Two other authors publish neighboring revisions while a repeatable-read exact replay remains
  open. Distinct scenario revisions contend for the same question with equal or changed options.
  The former both commit and the latter leave one complete winner. Older repeatable-read
  snapshots can reuse a question already committed by either supported writer.
- A replay of a 512-question scenario stays open in repeatable read while other authors
  commit graphs with one new question apiece, using UUIDs inside and above the original key
  range. MySQL reports record locks only on the publication key. The first scenario use of
  one or 512 ordinary questions also allows another author to commit a neighboring question.
  MySQL reports shared locks on the question metadata, with record-only locks in the
  single-question fixture, and no question or option-index locks for these visible existing
  questions. Bulk foreign-key validation can also take shared metadata gap locks.
  Adoption compares current question and option fingerprints even when a reused question
  or a change to its content was committed after the caller's repeatable-read snapshot.
  The V134 upgrade backfills fingerprints for questions published while its tracking triggers
  are being installed. A same-ID, same-count option replacement holds the metadata lock before
  the backfill and commits while the migration waits. The original content then conflicts and
  the current content can publish, read back and replay. Equivalent legacy JSON fixtures verify
  whitespace and reordered object keys under a stale snapshot, plus bounded retries for
  one or 128 questions with legacy fingerprints. The question-creation regression opens a
  repeatable-read snapshot before another transaction commits 32 or 128 questions. The
  disposable MySQL server's general log records one additional call for either batch size.
  Direct changes to sealed questions, their options and recorded replay fingerprints fail.
  First publication of 128 new questions uses one question-creation procedure call.
  The upgrade exercises ordinary question publications on separate connections before and
  between V131 trigger installations. V132 reconciles a missing key and a zero count,
  and the scenario writer successfully adopts both questions.
  SQL constraints and guards cover cross-revision references, invalid entry, incomplete graphs,
  and late mutation.
- A multi-revision read measures six JDBC statements per batch with both two small graphs and
  six larger graphs, with indexed graph table lookups. A flat-only read uses three statements.
  Exact replay with a recorded fingerprint uses one select regardless of graph size.
  The real fixed materializer succeeds for a flat revision. Both direct fixed-form and option
  order services reject scenarios and continue to support formats 1–3. Actual JDBC TRACE events
  exclude distinct title, description, option key, question, answer, explanation and condition
  markers. A supplementary Unicode
  character is preserved through publication, reload and replay. Lone surrogates are rejected.
- The suite uses a generated catalog and belongs to the context manifest as a database companion.
  The full four-worker verify remains the final backend gate. Scenario graph storage adds no
  public HTTP behavior for Postman.

## Neutral progressive-form append contract (#661)

On JDK 17, start with the pure contract/planner/boundary suites and existing identity/fingerprint
compatibility tests, using the existing offline provider environment:

```bash
./mvnw test -Dtest=ProgressiveFormAppendTest,ProgressiveFormAppendPlannerTest,ProgressiveFormAppendBoundaryTest,FixedFormTest,QuizRevisionTest,FormFingerprintTest
```

- Both decision kinds use the same reference-only contract. First/later suffixes retain selected
  order, stable identities and the unchanged prefix. Complete immutable revision membership bounds
  selection; no new numerical quota, content loading, document hashing or strategy algorithm exists.
- Exact replay returns the original receipt before the stale-version check, including after later
  progress and after reconstructing all metadata values. Changed kind/evidence/expected version/items
  conflict; a receipt for another form/decision, future version or missing/changed prefix is refused.
- Fixed forms retain supported position gaps and explicitly reject append. Unknown append/revision
  versions, missing inputs, invalid state/order, duplicate identity/source and cross-revision inputs
  fail closed. Successful controls accompany denial cases. Defensive copies and redacted diagnostics
  preserve the metadata/privacy boundary.
- A controlled `CopyOnWriteArrayList` mutation between the first input observation and constructor
  completion exercises both state and request capture. Validation and retention must use the same
  owned snapshot; later planning sees distinct identities, not a newly substituted duplicate.
  Reached barriers and worker completion prove the mutation without sleep-based timing assumptions.
- A controlled `CopyOnWriteArraySet` null insertion before/after membership capture verifies the
  same rule for `RevisionScope`: a captured null gives `INVALID_INPUT`, while a later insertion
  cannot alter the retained non-null snapshot or cause `Set.copyOf` to throw `NullPointerException`.
- A real try-with-resources close failure during an `INVALID_INPUT` planner rejection cannot attach
  suppressed diagnostics. The close checkpoint is reached; the safe exception retains its reason
  and useful stack while its cause/suppressed collection and printed trace exclude the private marker.
- Seeded permutations with varied batch sizes validate contiguous suffixes and replay of every
  earlier request against the final metadata observation. The competing-plan fixture explicitly
  permits two valid proposals against the same observation, then rejects the stale request on
  reread. It does not claim a database race winner, durable restart, rollback or delivery integration.
- The compiled-boundary test excludes Spring, persistence, content, provider, clock, random and
  delivery dependencies from the pure model/planner/port. No context/database suite is added, so
  the context inventory remains unchanged; the new ordinary unit tests are discovered automatically.

After stable implementation inputs, run the existing full four-worker clean-verify launcher and
compare its source fingerprint with the candidate tree before commit:

```bash
python3 tools/testing/context_benchmark.py verify --workers 4 --output /private/tmp/quizmaker-661-verify-<unique-run>
```

`ProgressiveFormAppendPort` deliberately has no storage implementation. #571/#574 must use real
writers and committed fixtures to prove same-form CAS/receipt uniqueness, independent-form progress,
decision/evidence/form atomicity, reached failure rollback through fresh transactions, restart/lost
acknowledgement and commit-before-delivery. Current authorization must be checked even for replay.
Only later adapters can provide those proofs; a pure plan or caller-constructed receipt/state cannot.
Neither algorithm nor progressive HTTP behavior is activated here. No new Postman scenario is needed
because public operations remain unchanged. No JPA/persistence read is added; N+1 is not applicable.

## Read-only mistake and unanswered Learning selection (#648)

Start with `LearningHistorySelectionTest`, then run the `history*` methods in
`LearningConformanceMySqlIntegrationTest` using JDK 17 and the existing disposable MySQL/offline
helper. The complete four-worker `context_benchmark.py verify` remains the final backend gate.
The conformance class already belongs to the existing context inventory.

- The real publication binder, canonical assessment start/accept/submit, #603 result and #556
  release writers supply mistake history. A later correct answer removes a mistake; a later
  unanswered submission does not, including the interval before its result worker runs. Only a
  pending result for the latest accepted answer blocks selection; a superseded pending answer
  and later completion of its worker do not change the selected evidence.
- Result integrity is checked before incorrect-answer filtering and pagination: changed earned
  points, missing grades and noncontiguous positions produce `CORRUPT`, including an exhausted
  cursor. All grades of a referenced result contribute to validation, even when some answers
  have since been superseded. The real #603 reader independently rejects corrupted fixtures;
  restoring them restores selection. Reads preserve assessment and Learning table checksums
  and never repair source history.
- Result provenance follows #603's retained creation evidence: missing `attempt_result_created`,
  a mismatched creation time, or the wrong trace type, actor, reason or attempt/form scope yields
  `CORRUPT`. Grade response/scoring contract IDs and versions must match the saved question
  revision binding. Tests change each dimension independently, compare #603's rejection, check
  refusal before pagination and prove recovery after restoration. Contract validation includes
  superseded grades when their result still supplies another latest answer.
- #603 replay metadata checks also require each grade's position to match its captured form item,
  exact response identity for every item, matching accepted-response contract metadata, and
  complete form membership/counts. Swapping positions without changing their bounds is rejected.
  Contract IDs use byte equality: trailing spaces are not discarded by MySQL's PAD SPACE
  collation. The result's pass threshold must match the captured policy, and its header must
  retain the submission's form/policy/revision binding. Regressions independently corrupt these
  facts, including superseded responses, compare #603, preserve source checksums and restore
  successful controls. A padded unsupported root contract remains explicitly `UNSUPPORTED`.
  The extra corrupted form-count control currently maps to #603 `UNAVAILABLE`; selection
  still refuses that inconsistent metadata as `CORRUPT`.
- Completed-answer chronology is checked across history before consuming its latest-answer
  ordering. A damaged old timestamp cannot revive a mistake after a later correct response,
  or silently pass merely because it does not win the ordering. Independent submission
  accepted/unanswered counts, balanced count changes, terminal version and submission time
  are compared with real retained answers and lifecycle facts; restoration recovers selection.
  Voluntary acceptance is bounded inclusively by `submission.submitted_at`; expiry acceptance
  is bounded by `lifecycle.updated_at` and requires matching expiry receipt metadata. The real
  response writer waits on an observed MySQL lifecycle lock across the deadline, then the real
  expiry/result/release writers preserve that answer at the inclusive processing-time boundary.
  Later acceptance, a contradictory voluntary cause and a mismatched expiry receipt are refused.
- Both modes check accepted-response counts from every completed graded attempt root, before an answer
  join can drop a root with no surviving rows. Real pending submissions lose one or all response
  rows in separate regressions; #603 and both selectors refuse the incomplete history, including
  an exhausted cursor, without modifying storage. Restoring the rows restores pending/answered
  classifications; real grading then leaves only the remaining mistake. Genuine empty submissions
  (`0 == 0`) preserve both views before and after grading, and active attempts without a submission
  do not trigger the completed-attempt check.
- In mixed history for the same learner and revision, accepting and completing a real ungraded
  activity preserves both selections and their evidence. A corrupt accepted-response count on
  the graded submission still fails both modes with `CORRUPT`; restoring the count restores both results.
- Real Learning enrollment/delivery leaves questions unanswered. An actual HTTP response removes
  only that exact question revision; a later publication has separate state and old reads retain
  their captured identity. No assessment facts are repurposed as Learning grades.
- Unreleased correctness yields an explicit unavailable empty selection. A real legacy answer
  yields `LEGACY_UNKNOWN`, without manufacturing a revision mapping or falling back to another
  selection mode. Empty complete history remains a different result.
- Self/current-source authority, anonymous/foreign denial, RC participation and incompatible
  outer isolation are checked alongside successful controls. Unit tests cover configuration,
  unknown versions, bounded continuation, unavailable adapters, sanitized failures and diagnostics.
  Invalid input, denied source access, lock conflicts and reached storage faults retain separate
  bounded metric outcomes; invalid input executes no SQL and does not count as storage failure.
- The measured JDBC adapter reads one then four real assessment parents on the same publication.
  Its permission probe and history query return bounded candidate metadata, without per-question
  statements or normalized response/content reads. The same query batches grade count, point sum
  and exact form positions/membership, creation evidence, submission/policy and contract bindings
  for referenced result roots. Accepted responses contribute identity/contract metadata only.
  A real `EXPLAIN FORMAT=JSON` plan is retained
  in the test report. MySQL still examines/sorts source history;
  statement counts alone do not establish constant work. No JPA relationship read is added.

The implementation is internal only. It changes no public HTTP operation, so no new Postman
scenario is required. Existing session OpenAPI/HTTP conformance remains relevant; public
mistake/unseen session modes require their own integration before activation.

## History session commands (#1084)

With JDK 17, offline providers and disposable MySQL, start with:

```sh
./mvnw test -Dtest='LearningHistorySelectionTest,LearningSessionOpenApiTest,LearningConformanceMySqlIntegrationTest#history*'
```

The HTTP fixtures check both selection modes with real assessment history. They cover
release, a corrected answer and a later omission, active assessment answers, fixed order,
cross-account access, concurrent exact retries and conflicting commands. They also verify
that the response advances only session progress. MySQL insert triggers observe the earlier
start or progress write before injecting a failure. Fresh transactions check that the
failed command left no form, answer, progress change or debit. Resume compares SQL
statement counts for one and five items across multiple attempts. The migration suite
reads a V207 practice start after V208 and proves the previous writer still works.
The V209 regressions revoke release of an excluded correct answer, including an all-correct
empty form, and damage the creation trace of an already captured result. They cover start
replay, GET, fresh response and response replay with restoration of the same evidence.
Malformed start JSON is rejected with a valid due item present, and fresh database checks
prove that the budget, sessions and schedule are unchanged.
Run the standard four-worker clean verification after the focused tests.

## Private Learning erasure and restore (#1048)

Use JDK 17, the offline fixture environment and a disposable MySQL 8.4 instance.

```sh
./mvnw -o test -Dtest=LearningRetentionMySqlIntegrationTest
python3 tools/testing/context_benchmark.py verify --workers 4 \
  --output /private/tmp/quizmaker-1048-verify-RUN
```

The MySQL fixture uses real publications, FSRS and custom reviews, a nested set, and the
Learning HTTP boundaries. Compare counts for an eligible private graph before and after
erasure, verify another learner can commit while the first graph is locked, and inject a
failure after a reached delete to observe rollback from a separate transaction. Advance
past a bounded batch, retry its exact step, and preserve the original audit and timestamps.

Restore older committed Learning rows from a separate snapshot catalog. Load the previously
committed erasure fact from outside the restored database, create a fresh executor, and
exercise session resume, answer replay, and plan and set reads through the application.
Restore snapshots from before erasure and from between committed batches. Check missing
receipts, a new preservation conflict during replay, verified empty coverage, and the
original status and exact receipts after reconciliation. Preserve the original backup deadline.
Create a plan after completed replay, apply the V217 checkpoint format and retry the old
window twice. Verify the pending status, original checkpoint and new plan in committed storage.

Run due and history selections in standalone and caller-owned read-only READ_COMMITTED
transactions. Observe the same learner's competing operation waiting at the account lock
for both cycle-restart orderings. Corrupt a custom change's owner after a real review and
check both affected learners remain pending through live erasure and replay. Apply V218 to
a V217 receipt and verify the pending age uses its original time. The fixture proves replay
of local evidence. Installation backup coverage is verified separately.

## Private nested Learning sets and selections (#841)

Start with `LearningSetTest`, `LearningSetOpenApiTest` and `LearningSetMySqlIntegrationTest`.
Then run the existing plan, due-selection and session-contract companions on JDK 17 with the
disposable MySQL/offline helper. The final backend gate remains the complete four-worker
`context_benchmark.py verify`; the two new context/database suites are in its existing inventory.

- NESTED_LEARNING-01/03: parent/child/diamond and quiz selection return one unchanged cycle
  identity. A real internal #649 review changes both views, and replay does not advance it twice.
  Repeated reads preserve schedule/event/receipt/credit rows. UPCOMING identifies the exact
  non-due item without granting or executing early review. This is reader/#649 composition,
  not the #650 nested-session activation proof owned by #667.
- NESTED_LEARNING-02: different publications with copied question text keep independent cycles.
  Real current author checks exclude lost ownership/permission, deny foreign sets and exact
  add replay after access loss, and permit removing an inaccessible member. Inactive/missing
  identity cannot read private set metadata. Organization membership grants no new authority.
- NESTED_LEARNING-04: equal due instants page without duplicates; scope/window/graph changes
  invalidate incompatible cursors. Real custom enrollment/pause/resume and a completed-state
  consumer fixture preserve the authoritative cycle while excluding inactive custom items.
  That fixture uses the real custom calculator/state-event writer; it does not claim a #650 session.
- NESTING-CYCLE: self-links fail; a reached real receipt write holds one edge transaction while
  the opposite edge is observed in MySQL's lock-wait table. One commits, the other is refused,
  and fresh reads contain only the permitted edge.
- Reached faults after member/receipt writes roll back membership, graph/set versions, debit
  and caught outer-caller writes. Lost commit acknowledgement survives service reconstruction
  with one set/receipt. Exhausted credit still permits exact replay and changed-input conflict.
  Supported outer RC rollback and incompatible-caller refusal retain their existing meanings.
- The MVC suite checks authentication, bounded strict body parsing, named schemas/examples,
  explicit nullable fields, expected ProblemDetail responses, no-store, unique OpenAPI grouping,
  API-summary discovery and both opt-in flags. Publication-source version enums must contain
  JSON numbers, not strings, so real selection responses validate against OpenAPI 3.1.
  Existing session contracts remain unchanged.

The local Postman child `24 Nested Learning / Private sets and shared due views` independently
checks structure, deduplication, shared identities, bounded/stale paging, replay, validation,
ownership, unchanged schedules and guarded cleanup. Its live-schema assertion exposed the
numeric-enum regression; it remains in the scenario. See `postman/README.md` for Runner setup.

The measured multi-parent fixture uses one then four distinct authorized publications, shared
descendants and overlapping whole-quiz/question paths. Each item read executes five statements:
identity, graph guard, set ownership, batched source grants and the recursive candidate query.
With four source parents and a one-item page it receives nine JDBC rows, including two candidate
rows for lookahead. It selects no question/document bodies. The graph/slot examination and sort
still grow with reachable data; this is a bounded fetch plan, not constant work per page size.
No new JPA relationship path is introduced.

The existing Q114 HTTP regression retains its November 23/24, 22:00-to-next-day-18:00 vector
in the next calendar year. JWT parsing checks wall time; the former fixed 2026 fixture began
rejecting expired credentials before the Learning assertion. Real authentication, intervals,
progression, replay and persisted-due assertions remain in the scenario.

Direct member paging locks only its own source grants, without traversing descendant sources.
The one-child fixture returns four JDBC rows (identity, graph, set, direct member), with five
statements including an empty direct-grant query. Schema checks additionally refuse incomplete
publication references and foreign-owner child edges; the service verifies exact question
membership independently of those foreign keys.

Review regressions additionally pause the real JDBC grant query before the candidate read and
use a second MySQL connection to commit a grant in that gap. Both direct-member and nested-item
reads exclude this unheld publication; revocation of the new grant completes while the outer
GET transaction remains open. A fresh read is the positive control. The complementary scenario
observes the revoker's specific connection in `performance_schema.data_lock_waits` both before
and after selection, proving returned publications retain their grants until the enclosing
read-only READ_COMMITTED transaction completes. Revocation then commits and a fresh read denies.

The DEBUG/TRACE MVC regression captures the real body processors, DispatcherServlet and handler
argument diagnostics. It follows `next` from actual JSON on all four paged routes, including
quiz-source query parameters, and verifies that the service receives each unchanged `after`.
Each level runs with both literal paths and equivalent percent-encoded segments on the second
page. The encoded case also requires four actual encoded request-path diagnostics, so a builder
that double-encodes `%` or silently uses the literal route cannot satisfy the regression.
It requires three request-read, twelve response-write and nine GET diagnostics; TRACE must also
record twelve resolved argument lists. All eight query-bearing GET diagnostics must retain a
redaction marker. Complete expected wire objects are compared on both pages. Command IDs,
question/source/cycle IDs, private names and cursors extracted from those actual responses must
be absent from the captured diagnostics (set IDs remain legitimate path arguments).
Spring's explicit request-detail logging remains disabled, as in the application defaults;
turning it on deliberately logs raw parameter maps and headers and is outside this guarantee.
The route-scoped filter changes only raw query-string presentation, preserving parsed parameter
values, repeated parameters and unrelated routes. Separate unit checks cover that boundary and
every set command, response, retained receipt and cursor's diagnostic representation.
Path matching uses Spring's parsed request path and `PathPattern`, including context and servlet
prefix handling. Tests preserve the previous MVC path cache, exclude encoded separators and
double-encoded letters from unrelated paths, and leave malformed-path rejection to the existing
chain while masking its query string.

Publication rows are committed immutable source fixtures, not proof of the #700 publication
command. Initial empty legacy repetition tables, ordinary training, assessment results and
allowances remain separate compatibility checks. #667's full nested review gate stays closed.

## Custom and mixed Learning reviews (#840)

Start with `CustomSchedulingStrategyTest`, then run `LearningCustomMySqlIntegrationTest`,
`LearningPlanMySqlIntegrationTest`, `LearningSessionOpenApiTest` and
`LearningConformanceMySqlIntegrationTest` on JDK 17 using the existing disposable MySQL/offline
environment. The full four-worker `context_benchmark.py verify` remains the final backend gate.

The calculation suite covers all ratings, finite completion, initial/overdue anchoring, two-stage
Again, explicit duplicate stages, recursive 14/28/56/112 and 7/9/11 generation, minute rounding,
the 3650-day ceiling, constant/capped plateaus, DST gap/overlap, and Q114's next-day 18:00 result.
Generated stages are retained only when reached. No review reads or rebuilds the whole lineage.

The HTTP suite runs the real application, JWT security, publication writer, plan/cycle commands,
mixed selector and response transaction on its own Flyway catalog. It verifies:

- One fixed session advances custom and FSRS independently; exact responses survive service
  reconstruction and a later strategy switch without advancing the replacement.
- Ordinary practice preserves active/completed schedules; finite success completes, and real
  restart, pause/resume and generated history retain their respective meanings.
- A barrier in MySQL's lock-wait table admits two competing requests. One scheduled response
  wins and supersedes its peer; identical concurrent retries return the same acknowledgement.
- A fault after real custom, progress and response writes rolls back schedule, event, receipt,
  progress and command credit; fresh reads and the original command prove successful recovery.
- A reached first custom-cycle fault rolls back the real whole-publication contract preparation.
  An identical enrollment retry prepares the entire publication and creates one cycle.
- A classified V125 cycle without preparation remains readable without repair. A new explicit
  enrollment prepares its source without replacing the cycle; the first actual response succeeds.
  Constant and 1.2 tails also prove durable repeated events, rounded predecessor dates, reconstruction
  and exact replay, with zero generated stages for the constant plateau.
- Timezone preview spends no credit or writes. A later review invalidates it; fresh confirmation
  preserves review count/stage, records one rescheduling change and replays exactly. Outer RC
  rollback restores due/history/credit; RR, RU and read-only composition are refused.
- Foreign ownership and current permission loss deny the new routes, including an old replay.
  Named OpenAPI requests, examples, errors, discovery and strict body parsing are checked.
- A measured due query returns one/four rows using one statement across four different private
  plan parents. It selects bounded schedule/configuration metadata, never source bodies. Sorting
  still examines this learner/publication's slots; LIMIT is not a constant-work claim. No JPA
  relationship read is introduced; existing content/publication conformance remains applicable.

Legacy repetition and assessment stores remain empty in the custom fixture. Existing FSRS-only
conformance separately proves unchanged ordinary training/results/allowances and the original
FSRS configuration. The local Docker profile explicitly enables synthetic mixed HTTP checks with the separate
`quizmaker.learning.custom-reviews-enabled=true` opt-in; existing plan-management settings alone
do not activate progression.
These settings do not enable a deployment or claim nested-review/production readiness.

The #840 Learning OpenAPI contract explicitly represents nullable acknowledgement,
cycle and cursor fields using OpenAPI 3.1 unions. Its ProblemDetail URI fields
accept URI references, including relative request paths. These contract checks
were added after the initial local HTTP scenario exposed the generated-schema gap.

The review regressions additionally exercise accepted nanosecond local times through one- and
two-question HTTP sessions, exact response replay, resume, fresh cycle reads and timezone
confirmation. All persisted due instants use microsecond precision. Q114 now reaches the
calendar stage through real commands before verifying the API's next-day 18:00 acknowledgement,
exact replay and persisted due.

Barrier-controlled MySQL tests cover GET versus the final response in both arrival orders and
an overlapping session's supersession. They wait for the real command-coordination row lock,
assert both HTTP outcomes and exactly-once events, and verify that inspection never spends or
refills command credit. A retained session also remains readable after idle admission metadata
has been recycled. Response and timezone UUID collisions are tested in both directions: repeated
409s preserve state/progress/credit while the original accepted command still replays.
The exhausted-quota regressions spend credit through real plan commands with a fixed admission
clock, then verify repeated cross-operation 409s, ordinary fresh-command 429/Retry-After,
unchanged state/history/credit and original replay. Both arrival orders also race a response and
a timezone confirmation on different cycles for the last credit using a common UUID. The loser
waits on the real admission lock and must observe the winner's key before any quota refusal.
A separate barrier pauses the first real receipt read, commits an identical peer command, and
then releases the retry. Both response and timezone retries must return the original 200 at zero
credit. The conflict probes exclude their own receipt within one statement snapshot, preventing
a false conflict between the initial receipt lookup and shared-key lookup. FSRS/practice keep
their existing namespaces and still debit a fresh response rather than bypassing throttling.

## Private Learning plans and cycles (#839)

Run `LearningPlanTest`, `LearningPlanOpenApiTest` and `LearningPlanMySqlIntegrationTest` with
JDK 17 and the existing isolated MySQL/offline launcher. The MVC suite verifies the named
schemas, schema-valid creation example, authentication, sanitized errors, strict whole-body
parsing, no-store responses, unique Learning group and API-summary discovery. Both capability
flags are required. The new suites retain the existing four-worker inventory and scheduling.

The MySQL suite uses real plan, binding, shared-cycle, FSRS receipt and command-budget writers.
Committed immutable/publication fixtures supply the source facts; the real #692 author checker
verifies current ownership and permission. Those fixtures do not prove #700 publication.

- CUSTOM_CONFIG-01/02: new default enrollment captures v2 while old cycles and pinned overrides
  keep v1/due; 1/100 interval bounds, equal stages, invalid/decreasing/fractional values and units.
- CUSTOM_CONFIG-03/CYCLE-CAS: a reached shared-slot/receipt transaction blocks a competing switch
  in MySQL; one commits and the stale request conflicts. Real form materialization and capture
  block replacement. The separately named completion-contract fixture permits canonical release;
  it does not replace #650's end-to-end completion proof.
  A plan edit between target choice and confirmation conflicts instead of silently capturing
  the newer version; a fresh explicit confirmation can then succeed.
- CUSTOM_CONFIG-04: pause for a month, stable due pages, paused enrollment and resume preserve
  one item per question and original stage/due without review writes.
- Reached custom-state, version and receipt failures roll back through fresh transactions, including
  command credit and a caught failure in outer RC. A lost commit acknowledgement survives service
  reconstruction and exact replay. Incompatible/read-only callers reject before domain SQL.
- Wrong plan owner is denied through an otherwise authorized source; foreign source, permission
  revocation, account deactivation and missing identity deny without forbidden writes. Exact
  replay rechecks source authority. Exhaustion spends no additional credit on replay.
- List tests compare real SELECT/row counts across multiple plan parents and custom question
  cycles: two SELECTs (including account lookup) for one/three plans return two/four total rows.
  Three question cycles bound to three different plans use one CTE with three SQL candidates
  for a two-item output page. No JPA relationship path is introduced. Reads select bounded configuration/metadata,
  not question or document bodies; a limited page does not claim constant source-scan cost.

A completed custom-state fixture tests only #839's restart consumer. Actual custom review,
calendar/DST transitions and durable completion remain #840 activation gates. The unchanged
FSRS conformance and publication suites must still pass before the full four-worker clean verify.
Do not enable a custom session or interpret this fixture as that integration evidence.

Review regressions cover both directions of strategy replacement while a real GET holds the
shared slot after reading its header. Observe the competing writer in MySQL's slot lock-wait
table; a second GET of the same slot and an unrelated question both complete before the held
reader is released. GET returns its captured strategy, the replacement then commits, and the next
GET returns the new strategy.
The inverse barrier holds the writer after real state/receipt writes: a GET waits on a shared slot
lock, then reads the newly committed header and state together in both replacement directions.
Missing-cycle GET creates no slot. A reached FSRS SQL fault returns 503 through MVC; the same GET then succeeds.
Unknown strategies return 422 for detail and all page windows, even behind a future cursor or
pause; missing state under a known strategy still returns 500. An accepted FSRS answer replays
its original receipt after switching to custom, retaining one review event and an untouched new
cycle. Metrics remain provisional inside outer RC: rollback emits no success; commit emits one
success and uncertain commit emits `unknown`. Mixed-strategy selection remains unavailable for
the learner's whole quiz revision until #840; a second healthy FSRS question stays individually
readable. These tests do not activate or implement mixed-strategy sessions.

## Author publication HTTP command (#935)

`QuizOpenApiContractTest` exercises the request example through MVC and checks the acknowledgement
shape, error schemas and discovery in the Quizzes group. Invalid numeric versions, including fractions
and out-of-range values, fail before dispatch and leave request data out of the error body.

`QuizPublicationHttpMySqlIntegrationTest` uses real JWTs, ordinary quiz and question creation, and
the #700 writer on a Flyway-built MySQL catalog. Fresh transactions compare the authored order with
the immutable question IDs, current pointer and persisted receipts. The same route proves
non-enumerating denials, invalid order, one committed winner for concurrent edits, an exact replay
after replacement, rollback after the receipt write and reconciliation after a committed response is
lost. It exercises legacy draft edit, moderation and training on the same quiz. The acknowledgement
projection is measured using actual statements, rows and bytes at two quiz sizes.
Trailing JSON is rejected without writing a revision, pointer or receipt. The same command with
trailing whitespace publishes successfully. MVC diagnostics at DEBUG and TRACE record redacted
request and acknowledgement representations and content-free validation errors. The log assertions
use the draft UUIDs and the distinct published question revision UUIDs returned in JSON.
`QuizPublicationMySqlIntegrationTest` continues to cover the #700 storage contract and retained images.

Run the scoped suites on JDK 17 with the disposable MySQL and offline provider setup described below,
then run the complete four-worker verification launcher.

## First Learning conformance (#667)

`LearningConformanceMySqlIntegrationTest` is the single-quiz FSRS phase gate. It starts the full
`@SpringBootTest` application with the Learning setting enabled, real JWT access tokens, the real
security filter chain and error handlers, and a class-owned catalog built by Flyway and checked by
Hibernate `validate`. Every Learning row comes from HTTP. The suite prepares its source revision
through the #700 writer. The #935 publication HTTP suite separately starts with an ordinary author
draft. Public activation requires the integrated publish-to-enrollment and first-review scenario.

Use JDK 17, the offline fake environment and a disposable MySQL server:

```bash
./mvnw test -Dtest=LearningConformanceMySqlIntegrationTest,ContextTestManifestTest,DatabaseTestExecutionTagTest
```

| Acceptance case | Evidence |
|---|---|
| LEARNING-EMPTY-START | An independent connection holds the learner's account row while two identical first enrollments wait in `performance_schema`. Both return the same body; one receipt and one cycle per item exist. Due start, saved order, lost-response replay, completion, `EMPTY_COMPLETE` at the same instant and the AGAIN item 60 seconds later follow. Credit equals accepted commands. |
| FSRS-03 | Two ratings racing for one current state stay in `LearningScheduleMySqlIntegrationTest#realLockRacesHaveOneWinnerAndReplayOrExplicitConflict` and, through the response command, `QuizPublicationMySqlIntegrationTest#concurrentLearningResponsesGiveOneReviewAndKeepTheExactReplay`. The conformance suite adds the exact HTTP replay of an accepted response. |
| Multiple entry points | A second enrollment command reuses the active cycles. EARLY advances its selected cycle once. PRACTICE leaves the FSRS state text and event count unchanged. |
| FSRS-01 | First ratings return the pinned +600 s, +60 s and +16 days. Golden traces and serialization stay in `FsrsSchedulingStrategyTest` and `FsrsStateFormatTest`. |
| FSRS-02 | Explicit instants, DST and full-day arithmetic stay in `FsrsSchedulingStrategyTest`. HTTP adds no profile-time input. |
| FSRS-04 | An unknown retained strategy and a changed saved FSRS weight each make both GET of the active session and the response return 422, so RESPOND is never offered for an item that cannot be reviewed. Learning checksums are compared before the fixture is restored: no event, progress, credit or self-repair. An exact start retry keeps its original acknowledgement, and a completed session stays readable. The restored state accepts GOOD with the approved +600 s. |
| Final answer readiness | After Anna answers the first of three questions, the schedule of that answered question is damaged in each of the two ways. Resume still offers the middle answer, which reads only its own schedule and is accepted. Before the final answer, which releases every capture, GET and the response both return 422 with unchanged Learning checksums. After restoration the final answer completes and the event count matches. `QuizPublicationMySqlIntegrationTest#finalItemResumeChecksEachCapturedScheduleOnceLikeTheFinalRelease` measured 24, 28 and 32 statements for one, two and three captures: one bounded schedule read per capture, as the final release performs. |
| Resume during completion | `QuizPublicationMySqlIntegrationTest#resumeOverlappingTheCompletingResponseShowsTheCommittedTerminalStateInsteadOfAnError` holds two GETs after their progress read while the final response commits, completing one session and superseding the other. Both return 200 with `COMPLETED` and `SUPERSEDED`, not 500, and one review event exists. |
| LEARNING_BOUNDARY-01 | `CHECKSUM TABLE` over every non-Learning table changes only `question_revision_contract_bindings`. Ordinary v1 start, answer and completion on the same quiz keep their envelopes and change no Learning row. A scored v1 result with its refreshed analytics, and a submitted v2 result with a three-attempt allowance from the real start, response and submission writers, then exist. The v1 review, quiz results and attempt statistics, the v2 earned points, the allowance and every non-Learning checksum stay identical after the final Learning answer and its exact replay. Legacy repetition remains empty; no certificate store exists yet. |
| LEARNING_BOUNDARY-02 | After an author edit and publication B, the open session still shows A and accepts its answer. B enrollment creates new cycles at sequence 0, including for unchanged content. A remains at sequence 1. |
| LEARNING_BOUNDARY-03 | Missing and forged bearer tokens return 401. Another user, a known foreign session ID, a public foreign quiz and a missing session return the same 404. No foreign credit row is created. |
| LEARNING_BOUNDARY-04, D33 | `custom/v1`, a future FSRS version, `NESTED_SET` and an unknown mode fail before writes. Twenty accepted starts exhaust the burst; the next start or enrollment returns 429 with `Retry-After: 1`. An exact replay still succeeds, and one second refills one command. |
| Invalid item, failure | A foreign or stale item returns 409 and a response of another family returns 400; Learning checksums and credit stay unchanged. Rollback after reached form, schedule, receipt and budget writes stays in the #578/#650 trigger fixtures of `QuizPublicationMySqlIntegrationTest`. |

`quizmaker.learning.study` must keep only its four bounded tags, and the HTTP metric must record route
templates. Service reconstruction after restart remains covered by the #578/#650 publication suite.
NESTED-REVIEW-INTEGRATION and mistake/unseen selection have no implementation yet. Their
scenarios must be added here before those capabilities activate.

Three harness rules matter. MockMvc's security support keeps one context object per test thread, and the
JWT filter writes into it, so the suite clears it before each simulated request. Issue tokens from the
stored user row: the Flyway column `users.password_changed_at` has whole-second precision. Failure reports
name the operation, status, problem type or expectation only; body, JSON and ID comparisons never put
either value into the assertion message or its expected/actual payload.

## Learning responses and completion (#650)

The publication MySQL fixture starts from a real owned revision and uses the actual Learning
enrollment, start, response and resume boundaries. Verify the saved presentation order,
original acknowledgement after service reconstruction, rejection after loss of access, due/early
advancement, and a practice response that preserves the full schedule. A blocked peer races a
committed winner on the same captured step; GET shows `SUPERSEDED`, all affected cycle restarts
succeed once valid captures have completed, and exact replays retain their historical progress.
V124 runs against a reconstructed V123 overlap with a committed event and public acknowledgement.
A trigger after the real response insert checks that the schedule event, cursor, supersession
and capture release were reached before failing. Fresh reads verify rollback of all four, restored
command credit and a successful exact retry.
The nonterminal response SQL comparison across two- and five-item forms measures one immutable
question row per command and equal statement counts. Form metadata still scales with the form.

`LearningSessionOpenApiTest` checks typed requests and acknowledgements, exact error contracts,
strict enum parsing, the unique group and API discovery. The MySQL suite compares GET and POST
against the same corrupt retained revision, then restores it and retries the response successfully.
Use the existing offline starter and the four-worker verification gate after the focused MVC
and MySQL suites.

## Single-quiz Learning sessions (#578)

Use `LearningFormTest` for the optional question permutation, saved option order and empty
form. `QuizMapperTest` and `QuizOpenApiContractTest` cover the additive quiz preference.
`LearningSessionOpenApiTest` checks the security filter, request validation, errors, named schemas,
the three paths and their unique discovery group.

`QuizPublicationMySqlIntegrationTest` starts with real published questions and empty Learning
and legacy repetition storage. Its HTTP fixture enrolls one of two questions, checks both
publication bindings but only one schedule, then starts and resumes the form. Verify command
credit after the start, read and exact replay using frozen admission time. A different fixture
holds the winning enrollment open and observes the competitor in MySQL's lock-wait table.

The same suite changes the quiz setting, publishes revision B, and reads the original form
through a new application-service instance. It compares resume statement counts and counts
actual immutable question rows for one and three selected items. First preparation intentionally
reads the whole revision. Enrollment and capture each invoke the existing transactional schedule
writer per selected item. Exercise rollback after reached form/capture writes, corruption on an
unselected first-enrollment binding, permission loss and the absence of assessment/review writes.
A MySQL trigger can fail the start receipt after the form and cycle captures exist. Check that
transaction TRACE redacts its diagnostic, SQL and keys, then replay the rolled-back command.
Exercise both GET and start replay with a damaged binding or content row, an unavailable database
read and revoked access. Change the saved response contract version and remove its binding in
separate cases. After restoring the binding both routes must return the original form. An invalid
candidate still fails before the first form write. Hold a second author permission on a separate
MySQL connection during first enrollment so the nested publication read times out. Check HTTP
409 `data-conflict`, rollback of the credit and preparation, and one accepted enrollment on retry.
Repeated occurrences must produce a single enrollment and due item;
a saved form referencing the second occurrence must still resolve that exact occurrence.
Use the normal four-worker `context_benchmark.py verify` gate after these scoped suites.

## Learning command accounting (#692)

Use JDK 17, the offline provider environment and disposable MySQL. Run
`LearningSessionSpringTest` for configuration bounds and
`LearningSessionSpringMySqlIntegrationTest` for the real session, receipt and budget writes.
Freeze server time, accept 20 distinct commands, replay the first at exhaustion, reject a conflicting
command, and reject the next new mutation with an RFC 7807 response and a one-second
`Retry-After`. Restore exactly one command at the next second. A lower fractional refill rate
must round the HTTP wait up without granting an early token. Reads spend no credit.

Race two distinct session creations for the final credit and assert one committed session and one
rate denial. Inject failure after the receipt and balance are visible inside the transaction,
then inspect all three tables after rollback. Also exercise a failed budget write, caller rollback,
and a successful retry. The MVC transport fixture calls the real creation service and the central
error handler. Public Learning routes and their OpenAPI discovery belong to #578 and #650.

Run `QuizPublicationMySqlIntegrationTest` for the real #700 writer and the #692
source verifier. Check capture of revision A, an author edit and publication of B, continued
read/replay on A, and denial after permission revocation, quiz deletion or ownership transfer.
Cover an inactive account and a foreign moderator with a visible quiz. Compare scoped SQL counts
across two authors with different role counts and published revisions with 1 and 12 questions.
Question text, answers and option lists are outside the authority query. Missing and foreign
session IDs share the same HTTP 404. A guest has no supported Learning identity. During an open
author transaction, observe the competing revocation waiting on the actual membership row while a
second author commits against their own revision. After revocation, deny the first author's replay.

After the scoped tests, run the complete four-worker clean verify on the reviewed inputs:

```bash
python3 tools/testing/context_benchmark.py verify --workers 4 --output "/private/tmp/quizmaker-692-verify-$(date -u +%Y%m%dT%H%M%SZ)"
```

## Read-only due selection (#576)

Use JDK 17, the existing fake/offline environment and disposable MySQL:

```bash
./mvnw test -Dtest=LearningDueSelectionSpringTest,LearningScheduleMySqlIntegrationTest,LearningScheduleSpringTest,LearningSessionSpringMySqlIntegrationTest
```

The internal selector requires an explicit positive server setting,
`quizmaker.learning.due.max-batch-size`. There is no production default or daily study quota.
The configured value 20 in tests is a fixture. Missing/invalid configuration denies selection;
the request cannot raise the bound or supply a learner or clock. The bound must leave room for
one lookahead row. Results distinguish a full batch, a partial batch and no currently due items.

Use real #649 enrollment/review writers over #597 immutable sources. Verify earliest due first,
inclusive server-time boundary, unsigned UUID ties, stable repeat, keyset pages and reconstruction.
An unchanged 100-item fixture pages without writes; five real 20-item review batches remain
available on the same date. Compare all authoritative Learning rows before/after reads and retain
the existing legacy fixtures. Selection itself creates no session, cycle, review or assessment.

Current source access is a named contract fixture, as in #649. Fail closed for absent/ambiguous
authority, foreign sources, inactive users and unknown strategy/state/manifest versions. An
unsupported future-due state must not be disguised as an empty result. Corrupt selected evidence
fails without repair. Custom pause/finite-completion and nested-source eligibility require their
real #839/#840/#841 integrations; this FSRS-only boundary does not manufacture those states.

The MySQL companion measures three SELECTs with the scalar identity/access fixture: identity,
source identity and one batch query. Returned rows are bounded by the requested size plus three
(two metadata rows and one lookahead). Compare one versus twenty items across learners/sources
and a 501-question source with large content; inspect the actual bound EXPLAIN plans. No JPA
relationships, question/answer content, schedule history scan or per-item round trip is used.
SQL may inspect/sort all active slot metadata within the authorized source: bounded returned
rows and query count do not establish constant CPU cost or production capacity.

The Spring/MySQL companion uses the real method-security, user lookup, repository and
SafeJpaTransactionManager proxies. Prove actual RC on the RR-default pool, read-only standalone
ownership, compatible read-only/writable outer RC and caller rollback. Unsupported/default
caller metadata rejects before selection work. Reach real source/batch queries, inject ordinary,
1205 and 1213 driver failures, inspect nested transaction TRACE messages/throwable graphs and
verify caller writes before and after a caught read failure roll back. Retry the successful path.

After stable implementation inputs, use the complete existing gate and match its source/bytecode
fingerprints to the reviewed candidate tree; inspect Markdown separately:

```bash
python3 tools/testing/context_benchmark.py verify --workers 4 \
  --output /private/tmp/quizmaker-576-verify-<unique-run>
```

No public Learning endpoint, form materialization, random presentation or arbitrary response
order is activated. #578/#650/#692/#667 retain their real integration and activation evidence.

## Durable Learning schedules and common cycles (#649)

Use JDK 17, the existing offline/fake environment and a disposable MySQL server:

```bash
./mvnw test -Dtest=LearningScheduleSpringTest,LearningScheduleMySqlIntegrationTest,LearningSessionSpringMySqlIntegrationTest,LearningFormMySqlIntegrationTest,LearningSessionMySqlIntegrationTest,FsrsManifestTest,FsrsSchedulingStrategyTest,FsrsStateFormatTest,FsrsBoundaryTest,ContextTestManifestTest
```

The schedule companion migrates real V119 data to additive V120, retaining actual legacy
quiz/attempt/answer rows. Enrollment and reviews use the real #597 revision writer, pinned
#577 engine, #649 application service and JDBC repositories. Capture tests create actual
#575 sessions and #647 forms. Current content access is an explicit contract fixture; the
completion verifier is a named future #650 contract fixture. Neither proves public Learning
access, session completion, custom scheduling or feature activation.

Persist and reconstruct all 28 pinned golden traces, including learning/relearning states,
four ratings and the 23h59m/24h boundary. Normalize server time to microseconds before calling
the engine, never afterward. Same-command replay must retain the original state/time even
after further reviews or cycle replacement; conflicting input must not overwrite the receipt.
New quiz/question revisions retain separate state. Reads never implicitly enroll.
For stability/difficulty against the external frozen oracle, reuse #577's shared `1e-12`
comparison. Java [Math](https://docs.oracle.com/en/java/javase/17/docs/api/java.base/java/lang/Math.html)
does not promise bit-identical pow/exp results across JVM platforms; Linux/amd64 CI exposed
1–2 ULP differences from the macOS/arm64 fixture. Phases, steps and due instants remain exact.
Keep strict equality between the actual calculated state and its serialized/persisted/replayed
state. State/events/receipt results retain exact JSON text with database validity/shape/size
checks, avoiding native binary-JSON rendering changes. Never apply oracle tolerance to these
round trips, round scheduler parameters/state, or regenerate the oracle from the adapter.

Reach faults after actual cycle, state, active-pointer, event and receipt writes, plus a
before-commit synchronization. Inspect state through fresh transactions and retry the same
command. A separate lost acknowledgement occurs after an actual commit and is reconciled
from the durable receipt after component reconstruction. Preserve outer RC rollback and
rollback-only after a caught participating failure; incompatible/default/read-only callers
must reject before identity/domain SQL.

Concurrency tests use reached barriers and Performance Schema receipt/slot waits. Identical
commands replay; conflicting identities and stale sequences have explicit losers, with one
successful committed winner. Capture/restart races prove both permitted serial orders. An
independent item, another learner on the same revision and an unrelated-quiz control must
commit before releasing a held review. Watchdogs bound hangs, not promised throughput. The strategy-neutral repository
CAS fixture proves shared slot ownership only, not an implemented custom strategy/switch API.
After releasing a session's question binding and replacing its cycle, a new capture command
using that old session must fail without a new binding or receipt. Exact original capture/release
replays retain their receipts; a fresh session may capture the replacement. A multi-question
session keeps independent bindings for its other questions. The guard reads historical metadata
under the already-held slot lock, not only the current cycle/session pair.

The existing Spring/MySQL companion additionally uses real method-security, JDBC MANDATORY
proxies, UserRepository and SafeJpaTransactionManager. Prove actual RC/pool restoration,
caller rollback, reached ordinary/1205/1213 failures and clean transaction TRACE messages and
throwable graphs. A real AFTER INSERT MySQL SIGNAL separately exercises the driver boundary.

Read-volume tests execute against multiple schedules/parents and a 501-question source with
large raw payloads. Each single-item read selects three rows in three SELECTs, including
identity and exact source membership. EXPLAIN uses the actual executed SQL and bound values;
no full scans, question/answer payload or whole-history reads are allowed in this fixture.
The new state/cycle paths use JDBC scalar projections, without JPA relationship traversal.

After stable inputs, run the existing complete gate and match its source/bytecode fingerprints
to the reviewed candidate; check documentation separately:

```bash
python3 tools/testing/context_benchmark.py verify --workers 4 \
  --output /private/tmp/quizmaker-649-verify-<unique-run>
```

Public enrollment/start/review, real session completion and current Learning access/rates
remain #578/#650/#692/#667 gates. Custom plans use #839/#840; no daily quota, mastery metric,
SM-2 import or ordinary assessment mutation is introduced.

## Immutable Learning forms (#647)

On JDK 17, use the existing offline/fake environment and disposable MySQL launcher for:

```bash
./mvnw test -Dtest=LearningFormTest,LearningFormSpringTest,LearningFormMySqlIntegrationTest,LearningSessionSpringMySqlIntegrationTest,QuizPublicationMySqlIntegrationTest,ContextTestManifestTest
```

The form companion migrates a real V118 schema with retained legacy attempt/answer rows to V119.
It uses the real #597 revision and #575 session writers; exact contract bindings and current
Learning access/content are named fixtures. Verify saved item/option order, immutable resume,
component reconstruction, identical replay, conflicting selection, explicit empty completion,
unknown/mismatched metadata/contracts, duplicates, missing/corrupt evidence and current access
denials with successful controls. Serialization/presentation must not expose raw answers/content.

Reach failures after header/item/option SQL and before commit, then inspect fresh state and retry.
Lose acknowledgement after an actual commit and reconstruct the component to prove one retained
form. Verify outer RC rollback, caught-failure rollback-only and incompatible/default/read-only
callers rejecting before SQL. Race identical/conflicting creators with reached barriers and an
actual Performance Schema session-row wait; one creator commits and the peer replays/conflicts.
An independent learner must commit forms on the same and an unrelated revision before the holder
is released. Finite watchdogs are test safety bounds, not throughput promises.

The existing Spring/MySQL session companion additionally exercises real form method-security,
JDBC and SafeJpaTransactionManager proxies, actual RC and pool restoration. Inject ordinary,
1205 and 1213 failures after real form SQL and require reached proxy TRACE events with clean
formatted messages and throwable graphs. Successful caller writes roll back with the failure;
fresh reads and same-selection retry prove recovery. A real AFTER INSERT MySQL SIGNAL separately
proves driver diagnostics are sanitized before nested transaction logging.

The publication companion calls the real #700 author edit/publish path for A and B, then resumes
the actual #647 form on A. Its safe Learning source/access and response binding are fixtures:
this is publication/form compatibility evidence, not public Learning conformance. The primary
read fixture measures statement and returned-row counts across multiple forms and 1/3/500/501
selected items in a 1001-item revision with large raw payloads. It checks 9 SELECTs at up to 500
items, 11 at 501, and exactly 5 + 6 × selected-item rows (two options per fixture item), plus
bounded 500-row insert batches. New JDBC paths select only bounded
requested metadata, never question text/answer JSON; future real content adapters retain their
own volume/N+1 gate. Assessment/schedule state and legacy rows must remain unchanged.

After stable implementation inputs, run the complete existing four-worker gate:

```bash
python3 tools/testing/context_benchmark.py verify --workers 4 \
  --output /private/tmp/quizmaker-647-verify-<unique-run>
```

Match the tested source fingerprint to the candidate tree; review Markdown separately. This
foundation enables no endpoint, enrollment, review, schedule mutation or public Learning flow.

## Independent Learning session storage (#575)

On JDK 17, begin with `LearningSessionTest` and `LearningSessionSpringTest`, then use the existing
offline/fake environment and disposable MySQL launcher for:

```bash
./mvnw test -Dtest=LearningSessionMySqlIntegrationTest,LearningSessionSpringMySqlIntegrationTest,ContextTestManifestTest
```

The MySQL companion migrates the real schema through V117, retains actual legacy quiz/attempt/answer
rows, then applies additive V118. It uses the real #597 revision writer and real #575 persistence.
Verify exact source/manifest/microsecond retention, same-key replay after component reconstruction,
conflicting payloads, unknown/missing/wrong source metadata, foreign ownership, current source denial
and inactive accounts. Current identity uses a SQL-backed test adapter; source access is an explicit
contract fake, not proof of future public Learning authorization.

Reach failures after the session insert, after the real receipt insert and before commit; fresh
connections must see neither record, and an independent retry must succeed. Lose acknowledgement
after actual commit and reconstruct the service/repository: the same command must replay one stored
session. Outer RC rollback removes both records; a caught participating write failure marks the
caller rollback-only. Incompatible/default/read-only callers reject before identity/domain SQL.

Race identical and conflicting creators with reached barriers and an actual MySQL key-wait check.
One creator must commit; the identical waiter replays, and conflicting data cannot overwrite it.
Hold a creator after its receipt insert and prove another learner commits on the same revision and
an unrelated revision before releasing the holder. Finite watchdogs bound hangs, not product latency.

`LearningSessionSpringMySqlIntegrationTest` additionally exercises the real method-security,
repository and `AuthenticatedUserLookup` proxies, UserRepository and SafeJpaTransactionManager.
Verify actual RC, participating rollback, reached SQL failure/retry and pool isolation restoration.
The ordinary Spring-only suite proves absent/ambiguous source providers deny and no scheduler is
required. Both context suites and the database companion are assigned in the existing inventory.

The Spring/MySQL suite also enables TRACE on the real nested transaction interceptors. Inject
driver failures after actual SQL for all five repository methods, including create, read and exact
replay; inspect both formatted messages and rendered throwable graphs for private SQL/driver,
cause, next-exception and suppressed markers. Require a reached repository exception event so an
empty capture cannot pass. Direct proxy calls retain only sanitized DataAccessException categories
and bounded 1205/1213 conflict evidence. A caught service failure rolls back the caller's successful
control write and all failed-command writes; fresh reads and same-key retry prove recovery. A real
MySQL SIGNAL trigger independently reproduces the original diagnostic leak and verifies cleanup
before repository TransactionInterceptor logging, not just the later service translation.

Apply the same boundary rule to `AuthenticatedUserLookupImpl`: both ordinary and locking lookup
sanitize DataAccessException before their own transaction proxy. The Learning Spring/MySQL suite
injects faults after the real Spring Data identity query for create, read and exact replay, with
ordinary/1205/1213 failures. Require the reached lookup-proxy TRACE event, clean messages/throwable
graphs, preserved conflict classification, rollback of successful caller writes and same-command
retry. Direct facade tests cover both methods, including standalone read-only lookup. Run
`AuthenticatedUserLookupTest`, `AuthenticatedSubjectResolverTest`,
`AuthenticatedSubjectResolverMySqlIntegrationTest` and `AuthenticatedSubjectResolverWiringTest`
for shared-consumer compatibility. The multi-user role/permission fixture measures one scalar
JDBC query per identity and zero Hibernate statements or entity/collection loading for both
ordinary and locking reads.

The metadata read fixture has three sessions for each of 1- and 100-item revisions. Count selected
statements and assert no question/form/answer/schedule content is queried. These JDBC metadata paths
have no JPA relationship traversal; the test proves bounded source loading rather than relying on
an annotation. Retained legacy rows/results and repetition tables must remain unchanged.

No endpoint, new access policy, active-cycle authority or public Learning capability is verified by
this slice. #647/#649/#578/#650/#692/#667 retain their real integration/activation responsibilities.
After stable inputs, run the existing full four-worker gate:

```bash
python3 tools/testing/context_benchmark.py verify --workers 4 \
  --output /private/tmp/quizmaker-575-verify-<unique-run>
```

Match its source fingerprint to the reviewed candidate tree before commit; Markdown is reviewed
separately. Keep complete diagnostics outside the repository and report actual results in the handoff.

## Reproducible FSRS contract (#577)

On JDK 17, run the pure manifest, calculation, format and boundary cases before the small
Spring/Jackson compatibility context and existing SM-2 compatibility tests:

```bash
./mvnw test -Dtest=FsrsManifestTest,FsrsSchedulingStrategyTest,FsrsStateFormatTest,FsrsBoundaryTest,FsrsSpringCompatibilityTest,Sm2AlgorithmTest,ContextTestManifestTest
```

Use the existing offline/fake environment. No scoped FSRS test needs MySQL or an external
provider. Resolve the approved `io.github.open-spaced-repetition:fsrs:1.0.0` artifact before
offline execution; do not import its Jackson versions over Spring Boot dependency management.
The current resolved Jackson components are 2.18.3. The compatibility context exercises the
actual library's Card/Scheduler JSON as well as Boot's mapper and the project-owned format;
library JSON remains test evidence, never persistence authority.

`src/test/resources/learning/fsrs-v1-golden.tsv` freezes 28 transitions from the direct pinned
binary, independent of the project adapter. Every source state is reached from a fresh card
through the histories in `FsrsSchedulingStrategyTest.source`: all four ratings, both learning
steps, early/overdue review, and short/long relearning. Compare phases, steps, stability/difficulty
state (floating tolerance 1e-12), exact nanosecond due/review Instants, manifest and identity.
Do not regenerate expected values from the adapter being tested. The separate approved first
rating controls assert 60/330/600 seconds and 16 days; repeated reachable reviews must hit the
3650-day ceiling without fuzz.

Reconstruct both source and output with fresh codecs/components. Verify defensive array/list
copies, unknown/malformed versions/configuration, strict JSON shape, scalar/enum coercions,
missing/null required fields, duplicate/trailing data, identity/cycle mismatch, stale sequence,
backwards time and controlled calculation failure. An already advanced state is not a replay
input: #649 owns durable command receipts and must reconcile retries before calculating again.
Numeric compatibility fixtures also reject Instant overflow and the pinned library's rounded
day interval overflow before its int conversion can return a wrapped delay. These are explicit
calculation failures, not a different scheduler or a workload/capacity claim.
Concurrent pure calculations must retain independent learner/cycle state. Profile-zone clocks
and London spring/fall fixtures preserve elapsed 24-hour days; do not change the JVM-global
timezone in parallel tests.

The Spring-only suite has one context-manifest entry; it adds no database companion and
preserves the four-worker/exclusive inventory. No JPA-backed read is touched, so N+1 is not
applicable. Existing SM-2, quiz, training, assessment, release and certificate paths remain
separate compatibility checks. No API/OpenAPI, enrollment, database-write, workload or public
Learning activation claim follows from this pure contract.

After stable implementation inputs, use the full release gate:

```bash
python3 tools/testing/context_benchmark.py verify --workers 4 \
  --output /private/tmp/quizmaker-577-verify-<unique-run>
```

Compare the launcher's tested source fingerprint with the candidate inputs before commit.
The fingerprint includes `src/`, `.github/`, `tools/`, `.mvn/`, `pom.xml` and `mvnw`, including
new nonignored files; architecture/testing Markdown is reviewed separately. #649/#667 own
real review persistence, transaction rollback, durable duplicate races and activation evidence.

## Result notification delivery (#800)

Run `ImmediateResultReleaseMySqlIntegrationTest#notices*` and `ResultNotificationEventTest`
on JDK 17 with the existing disposable MySQL launcher and offline configuration. Finish with
the four-worker clean-verify gate. The first-opening case uses the actual release writer and
consumer. It reaches an insert fault before the processing receipt and a lost commit
acknowledgement. Fresh reads verify that release evidence survives, that replay creates no
second notice and that only the participant can read or mark it. A real release whose participant
loses read permission returns an ordinary denial, and the rest of the page still processes.

Barriers stop the sender after reservation commit and before provider handoff. Verify that
neither early reconciliation nor a transient database read can strand the reservation. Check
that opt-out, recipient access revocation and a newer committed score prevent the provider call.
When an older handoff holds the coordination lock, prove newer notice intake waits for that
handoff to finish. Queue cases also verify progress past invalid content and prove that separate
attempt times, outcomes and source versions survive consolidation until the 90-day cleanup.
Commit a newer score in the source while its event is unconsumed, and verify the worker sends
only that score and subsequent intake replays the receipt. Disable the source read and verify
the worker leaves the reservation due without sending. For a correction during an unsent
retry reservation, verify the next due time, the deadline anchored to the correction and the
absence of provider calls after that deadline. Cover two corrections with normal, delayed
and reversed intake. Advance beyond a replay page and verify that only the complete ordered
history can authorize handoff. Commit a verified certificate clarification before its intake
and confirm that only the clarified email is handed to the provider. A failed clarification
lookup or a held handoff lock must leave the fallback unsent and let a ready score retry
proceed with a queue limit of one. With two unavailable scores ahead of a good retry, restart
the worker and verify the good retry proceeds, then restore the source and confirm that the
older reservations send with their original claims and schedules. An outcome-write failure
after a provider call must still consume that slot. Verify
the creation counter includes committed catch-up notices once and stays unchanged for a
rolled-back catch-up or subsequent replay.
Hold one participant's opt-out transaction open with pending and claimed rows, then verify
another participant's ready mail sends with a queue limit of one. Cover contention both
before selecting the page and as opt-out races reservation or handoff.
Check oldest-due age independently per channel, including an empty queue. Compare MySQL
handler reads with a small and a large backlog to verify the refill and channel age queries.

Score and certificate cases use typed persisted input fixtures with the real application
consumer, preference, queue, read-state, permission and cleanup paths. A fake provider supplies
acceptance, temporary failure and unknown outcomes. These fixtures establish local delivery
behavior. Activation of an additional source requires its actual committed writer and the
producer-to-consumer integration checks. The initial workflow introduces no public HTTP
operation, so its verification is through the MySQL application boundary.

## Notification retention and recovery (#1053)

Run with JDK 17 and disposable MySQL 8.4 under the offline environment.

```sh
./mvnw -o test '-Dtest=ImmediateResultReleaseMySqlIntegrationTest#noticesRetention*'
./mvnw -o test '-Dtest=ImmediateResultReleaseMySqlIntegrationTest#notices*'
python3 tools/testing/context_benchmark.py verify --workers 4 \
  --output /private/tmp/quizmaker-1053-verify-RUN
```

Use a real committed first release for the in-app notice. For mail, the fixture
provides persisted typed source events and a fake provider while using the actual
intake, queue, claim and handoff implementations. Verify the 90-day boundary,
unchanged unknown claims and retained notice, rollback after a reached write, and
exact retry after a lost commit acknowledgement. Pause after a committed reservation
and retire its recipient before handoff. The reserved work must not call the provider.
Check authorization using the same recipient across distinct scopes so that the scope
grant, not an absent row, determines the denial.

The restore fixture captures older rows in a separate disposable catalog and reads
committed removal facts from an independent file. Reconstruct the services, show
that missing coverage prevents reads and mail handoff, replay the ordered history
with a bounded checkpoint and repeat it. Verify the same identities and original
erasure time from fresh transactions. Local coverage does not certify installation
backup removal or activate a production provider. The changed boundary is internal.

For review regressions, restore a committed pending delivery from before an accepted
provider handoff. Verify that even confirmed absence of the later claim leaves replay
pending until the original delivery outcome is reconciled. Put an allowed delivery
behind two temporarily restricted ones and restart the worker. Verify that the allowed
delivery commits while the original claim and retry schedule survive. Exercise permanent
suppression by notice and by recipient, including continuation beyond the first page.
Known pending deliveries must close on the original suppression clock and become
eligible for diagnostics cleanup after 90 days. Uncertain handoffs remain protected.
Reject sub-microsecond notice and claim targets before repository work.

Cover different restore gates with pending-mail snapshots from before provider acceptance.
Exercise both an empty erasure history and an unrelated erasure. Verify that completed
erasure replay allows permitted reads while mail stays unavailable until trusted evidence
certifies the exact restored queue. After reconciliation, a fresh eligible notice can send
and the accepted delivery stays closed.

Replay recipient suppression over more than 100 deliveries. Verify the persisted cursor
after the first page, rollback after a reached checkpoint write, and the original
cancellation time on the last delivery before its diagnostic record is removed. Exercise
the V215 checkpoint shape and preserve its position when migrating to V216. Restore a
pending snapshot whose diagnostics were absent, apply its confirmed terminal delivery
facts, and verify that both claim and delivery detail replay succeed when the current
version matches. A changed completion time keeps replay pending.

Exhaust automatic score-mail delivery using eight temporary provider failures. For both
`CLAIM_DETAIL` and `MAIL_DETAIL`, restore the committed pre-cleanup data and verify that
missing independent evidence keeps replay pending when the manual retry is unused. After
certifying the exact window and its manual retry receipts, replay the erasure twice and
read an unrelated notice. Verify that automatic dispatch stays idle, an authorized
operator can use the remaining retry once, and an already spent retry stays spent.

For each diagnostic kind, erase an exhausted delivery's eligible detail and then complete
a manual handoff or opt out of mail. Reconcile the actual committed successor against the
older restore. General window reconciliation alone cannot authorize replay against a
different completion time. Tamper with the restored successor's completion time or
diagnostic metadata and verify replay stays pending, including when the current completion
time exactly matches the old erasure. With the exact successor present,
replay the historical command twice. Verify that only the old claim is removed, or the
historical mail timestamp erasure is recognized, and that later claims, mail timestamps,
terminal state and manual retry receipts survive.

Exercise managed and unmanaged cleanup when the last attempt follows the recorded
completion. Preview and explicit removal must keep both diagnostic kinds intact, and
unmanaged cleanup must preserve the contradictory row's claims and timestamps.

## Durable first-release events (#837)

On JDK 17, run `ResultNotificationEventTest` first, then
`ImmediateResultReleaseMySqlIntegrationTest#events*` using the existing offline environment and
disposable MySQL launcher. The new cases share the established real publication/start/acceptance/
submission/grading/release context. The final four-worker gate includes the complete release
suite and disclosure/configuration tests; existing scenarios and fixture sizes stay intact.

The real #556 transaction must save exactly one release/trace/notification reference. Reach
failures after release, before event insertion, after the actual event insertion and at commit;
fresh transactions must see none of the three. Retry through the same real writer successfully.
Lose the actual commit acknowledgement, reconstruct repositories/readers and reconcile the same
source/event identity. Repeated reads with a lost consumer acknowledgement retain the same row;
this local consumer double proves no #800 delivery or deduplication implementation.

Hold the first event insert, prove its duplicate reaches the serialization boundary and waits,
and require another authorized participant on the same revision to commit before releasing the
holder. Both identical callers must succeed with one new release and one replay. Read before
commit to prove the event is invisible, then start a fresh scan after commit. Scan cursors are
not commit watermarks; every new sweep starts at null so a late lower-ID commit remains eligible.

Publish a real later revision, accept/grade/release a new result, and reconstruct/replay the old
event: its references/categories/bytes and original result remain unchanged. This tests immutable
source references, not a corrected result or #550 selection. Conditional score/certificate tests
use typed source facts only and are explicitly classification evidence. Every additionally enabled
producer still requires its named real writer and its atomic integration scenarios.

Check duplicate/schema/source constraints, bounded page validation, actual RC, incompatible caller
refusal before domain SQL and outer-RC rollback. Inject repository insert/find/scan failures through
real transaction proxies at TRACE and inspect messages/throwable graphs for SQL, driver/contact,
cause, suppressed and chained payloads. Retain successful controls after removing each fault.
Measure one scalar event-scan SELECT for three one-item parents, then after adding three 20-item
parents; inspect its primary-key range plan and absence of grade/answer/content collection reads.
New reads are JDBC scalars, so JPA
relationship N+1 does not apply; existing multi-parent participant projections still run.

Immediate release is the original #837 producer. #1069 adds the manual and scheduled producers
through the internal service boundary. First availability has no email channel, participant event
endpoint, historical backfill or read-time deletion.

After final implementation inputs are stable, use a fresh output directory:

```bash
python3 tools/testing/context_benchmark.py verify --workers 4 \
  --output /private/tmp/quizmaker-837-verify-<unique-run>
```

Record the launcher's actual evidence and source fingerprint, then match them to the candidate
inputs/tree before committing. A source fingerprint is not itself proof that a test passed.

## Formal first-release notifications (#1069)

Run `ResultNotificationEventTest` and `ImmediateResultReleaseMySqlIntegrationTest` on JDK 17 with
the offline environment and disposable MySQL. The manual, scheduled and notice tests exercise
the real release, event and consumer paths. Manual tests use the existing controlled source of
captured assignment rules and scoped grants. Scheduled tests use real committed binary results and
recorded rules. These are component-level integrations. #668 owns the formal start-to-release
path, including roster access and release timing.

At one microsecond before the saved instant, verify that the release and notice are absent. At
the instant, verify that the same scheduled identity yields exactly one persisted event and
one notice. Confirm the exact captured categories and fail closed on a mismatched stored mask.
After reaching the event insert, inject a write failure and use fresh reads to verify the
release, trace, event and applicable audit/receipt or scheduled completion rolled back. Repeat
the original operation. Reconcile a lost acknowledgement from committed evidence without
resending the notice. Two participants can commit independently on the same revision and read
only their own notice. Revoked access denies read and mark-read. Verify absence of mail under
both preference settings and retain the immediate-practice regression.

The event scan uses a bounded SQL page with indexed release, work, receipt and configuration
lookups. Compare scans after adding larger result fixtures. The queries select scalar references
and bounded rule metadata without reading result items or responses. This path uses JDBC and
does not load JPA relationships. Corrupt the release trace for each formal mode before consuming
and after delivering its notice. Verify denial at the result and notice boundaries and retention of
read state after repair. Corrupt the category mask of a real scheduled event at the look-ahead
position. Verify that the previous and following notices commit, that the corrupt event remains
unacknowledged, and that a fresh pass consumes it once after repair. Assert bounded mode/outcome
meters, pending counts and first-consumption lag through the actual worker. Finish with the
standard four-worker clean verification and match its source fingerprint to the reviewed tree.

## Scheduled result release (#634)

On JDK 17, run `ScheduledReleaseTest` first. Use the existing offline/disposable-MySQL launcher
for `ImmediateResultReleaseMySqlIntegrationTest#scheduled*`, then the complete release suite,
`ReleaseConfigurationMySqlIntegrationTest` and disclosure tests. The scheduled scenarios share
the established release context; they do not introduce a duplicate database/context fixture.

The worker fixtures use real publication/start/answers/submit/automatic-result commands to supply
committed binary results, and real configuration publication/reading, trace and release writers.
Attaching a captured rule at this component boundary does not prove formal-start capture; #668
owns that integration. No external provider or fake release flag supplies a successful outcome.

Check T minus one millisecond, T, saved configuration A after authoring B, timezone changes,
strict unknown-version handling, authorization negatives and category withholding. Reach faults
after trace, release and completed-work writes; inspect fresh transactions for rollback, persisted
retry time and a successful same-path control. Lose actual commit acknowledgements for registration
and execution, then reconstruct and verify the same retained identities and unchanged retry budget.
Advance all three approved retry waits across reconstruction and prove exhaustion cannot auto-resume.

Use actual Spring transaction proxies for worker dependencies, including reconstructed repositories.
Inject reached failures in release lookup and insertion and capture the nested `TransactionInterceptor`
at TRACE, proving that the exception completion was logged without driver messages, SQL, cause,
suppressed or chained-exception payloads. Retain bounded deadlock/timeout classification, real rollback
and successful retry/replay controls through those same proxies. An unproxied `new` repository cannot
establish this logging guarantee.

Register a due job at 13:00:10, then execute with another host's clock at 13:00:09 and just before
the captured registration instant. Both calls must return NOT_DUE without writes or retry-budget use.
At 13:00:10, the first release or its lost-acknowledgement reconciliation succeeds; reconstruct and
repeat with recovered and subsequently regressed clocks, preserving one release and its exact receipt.

For concurrency, hold a reached write, prove the duplicate is waiting, then require both callers to
converge on one committed release. A separate participant attempt using the same revision and
configuration must commit before the holder is released. Race registration with immediate release
to prove the immediate worker cannot bypass a captured schedule. Verify actual RC on the enlisted
connection and restoration of a suspended outer RR caller; worker work remains independently committed.

Measure worker SQL for three parents with 1 and 20 items. No question/document/response payload or
grade collection is selected by the worker, so JPA relationship N+1 is inapplicable there. The
existing participant-read multi-parent tests also remain part of compatibility coverage. Validate
the due cursor query's covering index and absence of a filesort, and ensure a poison row cannot
starve later pages. Keep inventory, four-worker scheduling and coverage gates unchanged.

After the final inputs are stable:

```bash
python3 tools/testing/context_benchmark.py verify --workers 4 \
  --output /private/tmp/quizmaker-634-verify-<RUN>
```

## Immutable release configuration (#697)

Start on JDK 17 with `ReleaseConfigurationTest` and `ReleaseConfigurationActivationTest`.
Use the existing offline/disposable-MySQL launcher for `ReleaseConfigurationOpenApiTest` and
`ReleaseConfigurationMySqlIntegrationTest`. The context manifest includes both programmatic/MVC
contexts and the standalone database companion; exclusive scheduling and existing suites remain.

Validate explicit trigger/category combinations, the independent canonical golden bytes, strict
unknown/null/version parsing, rejection of numeric enum ordinals, IANA gap/overlap controls and
exact existing practice mapping.
For each denied time input retain a successful same-path control. Reconstruct the codec/service
under another process timezone and compare the saved local/zone/offset/UTC evidence unchanged.
The HTTP suite checks real security filters, named full/grouped schemas, actual responses,
request examples, safe ProblemDetail errors, discovery and default-disabled authoring. SQL-backed
author tests prove owner/permission/public-moderation/active-account checks, including replay.
The wrong-owner control must have real `QUIZ_UPDATE`, so denial reaches ownership validation.
Source reads use the actual `TransactionInterceptor` around `JdbcQuizPublicationRepository`.
Inject driver failures after each reached user/permission/quiz/revision SELECT, capture TRACE
messages and throwable graphs, and assert that private diagnostics and SQL are absent before
the outer adapter translates the error. Catch the safe failure inside an outer RC transaction,
prove writes both before and after it were reached, then verify their rollback in fresh reads.
Disable the fault and prove the same authorized publication/replay path still succeeds.

The MySQL suite owns actual version/head/receipt writes. Inject faults after each reached SQL
checkpoint, inspect through fresh transactions, and prove one successful retry. Preserve outer-RC
rollback, caught-failure rollback-only and incompatible-caller refusal. Race identical and stale
commands with real committed fixtures; prove one durable version and a permitted winner. Hold
one publication after INSERT and require another quiz with the same author to commit before
releasing the holder. Finite watchdogs guard the barriers, not performance promises.
Lose the acknowledgement after the real commit, reconstruct the service, and reconcile the
same durable version/receipt. A future-version fixture must carry its corresponding canonical
metadata hash; reject it without moving the current binding or inventing a current format.

Configuration reads select bounded scalar metadata, without JPA relationships or content reads;
JPA N+1 is inapplicable. The source revision fixture uses the real immutable revision repository
but does not claim full publication/start/release conformance. Manual/scheduled execution,
notification delivery and certificate issuance remain separate integration gates.

After final inputs are stable, run the unchanged four-worker complete clean-verify gate with a
fresh output path and compare its `source` fingerprint with the candidate implementation:

```bash
python3 tools/testing/context_benchmark.py verify --workers 4 \
  --output /private/tmp/quizmaker-697-verify-<RUN>
```

## Internal ungraded response and completion (#567)

On JDK 17 and disposable MySQL, with the standard offline test environment:

```bash
./mvnw test '-Dtest=ActivityContractTest,AttemptStartValidationTest,AttemptSubmissionMySqlIntegrationTest#ungraded*+*Ungraded*+repeatableReadAccessDistinguishesBothActivityKindsCommittedAfterItsSnapshot'
```

The MySQL cases start real fixed-form activities and exercise both response retention modes.
They check required versus optional participation, private binding and replay authorization,
post-terminal attempts, same-key changed content, conflicts, and no response payload or
payload-derived command fingerprint in the no-retention mode. The graded control invokes the
same OPEN scorer through the real automatic-result worker. Ungraded commands must produce no
scorer invocation, graded submission, finalization intent or result row.

With Spring JDBC parameter TRACE enabled, the retained OPEN response keeps the exact normalized
text in MySQL and logs only the private parameter marker. A separate graded RR access transaction
holds its own attempt open until a second user commits a real ungraded start on a different quiz.
The test exercises both relative user ID orders in the participant binding index.
An older RR snapshot also grants each kind only through its matching access operation, even when
both attempts committed after that snapshot.

The suite injects failures after real participation and terminal writes, checks rollback through
fresh reads, and retries using a reconstructed service and real receipts. It also covers outer
rollback, uncertain commit, and overlapping completion transactions at the lifecycle row lock.
Completion loads participation IDs in one statement and measures the total SELECT count across
three forms with different item counts. The test compares statement counts and checks the
participation read excludes response values. Existing fixed-form reads still load the form's
immutable revision, so row volume depends on form and revision size.

Run the full four-worker clean verification before publishing a branch. The feature's internal
commands have no HTTP scenario. Public ungraded start/notice production and the participant
workflow are separate integration and activation checks.

## Ungraded activity contract (#566)

On JDK 17, start with the pure contract and existing scored compatibility cases in the offline
test environment:

```bash
./mvnw test -Dtest=ActivityContractTest,ActivityContractSerializationTest,ActivityContractPurityTest,ResolvedAttemptPolicyTest,AttemptLifecycleTest,AutomaticResultTest
```

Cover both explicit response-retention modes. No-retention start requires the advance notice;
ordinary retained-response start remains a successful control without that additional gate.
Exhaust required/optional participation subsets and both final-submit choices. Missing required
participation, foreign/duplicate items, not-started, abandoned, expired and completed states must
not produce a new completion. These are pure plans over trusted form/participation facts, not
proof of real response storage, final-submit transactions or durable replay.

Verify actual graded zero/nonzero results as positive controls, with unchanged pass semantics,
canonical policy bytes/hash and provenance. Include an unanswered graded item with its valid
explicit null `responseId`; missing fields and null required identities still reject.
An ungraded completion must structurally omit score,
denominator, correctness, pass, grader and rating fields. JSON rejects these fields even when
null/zero, at the root and nested levels. Also cover both retention modes, every incomplete state,
missing/null fields, unknown kind/version, partial legacy metadata, invalid timestamps/UUIDs,
duplicate keys, trailing documents and forbidden scalar coercions. Reconstruct the codec for a
round trip; no global ObjectMapper or default-typing change is needed. Failures must retain no
private input, parser cause or suppressed exception.

The purity check excludes framework, I/O, application-scorer and clock-lookup dependencies.
The contract performs no persistence or JPA relationship read, so transaction/concurrency and
N+1 tests are inapplicable here. Actual writer/access/disclosure/API integration belongs to
#567/#642, reporting/certificate/ranking consumers to their named issues, and activation to #695.
Do not present these contract tests as proof of those integrations.

After implementation inputs are stable, run the existing complete four-worker clean-verify
launcher with a fresh output path, preserving inventory, exclusive scheduling and merged coverage:

```bash
python3 tools/testing/context_benchmark.py verify --workers 4 \
  --output "/private/tmp/quizmaker-566-verify-<RUN>"
```

## Fixed-form integrity (#613)

Start on JDK 17 with `./mvnw test -Dtest=FormFingerprintTest,FixedFormTest,LegacyCompatibilityTest`.
The independent golden fixture fixes the v1 byte format; mutation cases cover identity, revision,
position, policy, response/scoring bindings and option sequence. The large fixture measures actual
canonical bytes for 500 items/3000 options and maximum-length contract IDs. The encoder accepts
metadata only and streams to SHA-256 without source reads or aggregate JSON allocation.

Use the existing disposable MySQL/offline environment for `FormOptionOrderMySqlIntegrationTest`
and `FixedFormMaterializerMySqlIntegrationTest`. The V89-to-V114 fixture preserves an existing
unverified row without inventing a fingerprint. Exercise structurally valid position/option
changes, altered digest, unsupported version and absent evidence with successful controls.
Exact replay must not reseal corruption or an unverified row. Restore only each deliberately
corrupted field and prove the same read/replay succeeds after service reconstruction. A corrupt
second parent must reject the entire batch. Keep constraint, lost-acknowledgement, reached-write
rollback, outer rollback and concurrency fixtures; both racing workers failing is not success.
Synthetic coherent future-contract fixtures must also carry their corresponding form fingerprint;
changing binding metadata alone is corruption and cannot prove unsupported-contract behavior.

The measured metadata read uses three parent forms of 500 items and six options each. Assert
three SELECTs, actual returned rows/bytes and absence of question/document payload columns; inspect
the joined item lookup plan. Smaller existing multi-parent fixtures retain the same query count.
The extra join follows `(form_id,item_id)` keys and loads no JPA relationship graph.
Measured on 18 November 2026: three 500-item/six-option forms returned 10,503 metadata rows and
784,617 bytes in three SELECTs. The maximum-contract-ID encoder fixture consumes 212,068 bytes
for AUTHORED and 212,080 for SHUFFLED_PER_ATTEMPT; these are input sizes, not latency guarantees.

Then run `AttemptDeliveryMySqlIntegrationTest`, `ParticipantAttemptViewMySqlIntegrationTest`,
`LegacyCompatibilityHttpIntegrationTest`, the affected OpenAPI suites and terminal submission/expiry
coverage. Real HTTP tests must preserve the existing safe 500 integrity problem (503 is storage
unavailability), return no partial content and perform no repair. Preserve authentication/permission/
ownership denials, compatible RC participation, incompatible-caller refusal and no target-to-legacy
fallback. All nine legacy families must still answer/review through the actual old path without
creating any target forms. Finish with the unchanged four-worker clean-verify, inventory, exclusive
scheduling and merged coverage gates. Do not infer production row absence from local fixtures.

## Protected internal trace query (#540)

Start with `TraceQueryTest`, `ExecutionTraceTest` and `ContextTestManifestTest` on JDK 17.
Use the existing disposable MySQL/offline environment for `TraceQueryMySqlIntegrationTest`
and `ExecutionTraceMySqlIntegrationTest`. The former opens a small programmatic Spring context
and has one context inventory entry; preserve all existing worker/exclusive selections.

Run the real append writer and prerequisite stores before querying. Cover ascending pages,
changed page sizes, same timestamps, append after the first cut, service reconstruction and
exact continuation. An append must successfully commit before releasing a held reader barrier;
neither both workers failing nor a runner-speed assertion proves independence. Verify that a
new first-page query includes the later event while the original cut excludes it.

Exercise authentication through the actual Spring method-security proxy. The SQL-backed context
fixture grants only exact principal/attempt/purpose rows; global operator-role text alone grants
nothing. Cover missing/ambiguous context integration, foreign resource/organization/no grant,
revocation between pages, cross-attempt/purpose cursor reuse and successful controls. Context
fixtures establish consumer enforcement, not the production #627 permissions or #698 audit.
Explicit expired/retained-away/unknown facts test query classification only, not #699 cleanup.
Missing rows must never be silently classified as erased or reconstructed from mutable content.

Corrupt the second stored event, stream version/counter and an interior sequence under isolated
test-only constraint control. Assert a bounded typed failure and no partial page, restore each
constraint and prove the valid control still succeeds. Inject an actual query timeout checkpoint,
prove it was reached and confirm fresh reads retain all committed evidence. Verify actual RC,
compatible outer writable/read-only RC, caller rollback, early incompatible-caller refusal and
restoration of isolation/read-only state across the entire small pool. Existing writer RR cases
remain enabled and unchanged.

For three parents with 3, 30 and 250 events, serialize a two-row query page and measure SQL and
actual returned rows/bytes. Expect two scalar trace statements plus the context fixture's one
authorization statement; the event page selects the same two bounded metadata rows regardless
of total history. Inspect both head/tail and page plans for primary-key access without filesort.
No JPA graph or document/question content is involved. Future production context readers must
separately establish their own bounds. Finish with the unchanged four-worker clean-verify,
complete inventory, exclusive scheduling and merged coverage gates. No HTTP schema or endpoint
is introduced by this issue; #627 retains that contract work.

## HOTSPOT internal response/scoring contract (#828)

Start with `HotspotContractV1Test`, `HotspotHandlerTest`, `HotspotSemanticsTest`,
`ComplianceContractV1Test`, `MatchingContractV1Test` and `StableResponseNormalizerTest`.
Golden tests use the real public legacy handler; direct `doHandle` coercion is not a supported
HTTP response contract. Cover any correct region, unknown integer IDs, malformed responses,
2–6 regions, signed IDs, zero dimensions, overlap, nonnegative geometry and bounded optional
descriptions. Blank strings still have their schema length bound. Ignored extensions must
not bypass byte/string/array limits. Stable UUID transport rejects foreign form-item references.

Run `ImmediateResultReleaseMySqlIntegrationTest#hotspot*` through the existing disposable
MySQL/offline launcher, then the full affected result/publication/form suites. The HOTSPOT
fixture uses actual retained-image preparation and binding, publication, start, acceptance,
batch, submission and automatic grading. External storage is fake; no remote URL is fetched.
The #818 HTTP tests in the same suite verify exact HOTSPOT presentation on real starts and
on authorized released review before and after an author edit. A loopback S3 HEAD returns
503 while the persisted binding stays ready, and recovery proves the active clock advanced
without changing its deadline. The fixture separately checks restriction, corruption, and
authority revocation between object verification and the final read. It compares query counts
through active and released review serialization. An active survey uses the same image check.
Unfinished review and answer-key requests return `409` without any S3 requests. A released review
without question context validates the saved image binding without S3, and missing binding
evidence returns `500` with either context setting. The compatibility counter records one
event for the final successful detail response even when media verification repeats the read.
`RetainedHotspotMediaReaderTest` checks
that a changed visible question gets its own storage observation and continued changes return
the busy response. Restriction is a typed reader input, while
#831 owns the real restriction source and delivery/cache proof. The Postman folder exercises
the saved graded attempts, the survey and premature review requests through actual HTTP.
Public activation remains #831/#609 gated.

Assert distinguishable saved v1 and test-only v2 resolution after edits/reconstruction.
Unknown-version and reached-INSERT binding failures must preserve the previously committed
publication/current pointer/receipt while leaving zero partial bindings. A binding race must
have one successful durable winner and one conflict. Reach failures after real answer,
lifecycle, trace and receipt SQL; inspect fresh transactions before retry and reconstructed
replay. Keep unauthenticated, wrong-user, insufficient-permission and real cross-item-reference
negatives with successful controls. Prove joined RC caller rollback with the real atomic batch.

Measure internal-form, active and completed review reads for three parent attempts with 1 and
20 HOTSPOT questions and require equal bounded SELECT counts. In the larger fixture, pairs of
questions share an image across ten distinct images per attempt. Assert one HEAD per distinct
visible object. Metadata-only contract resolution must select no question
or document content and perform zero storage calls after preparation. Finish with the unchanged
four-worker clean-verify launcher, complete-inventory checks, exclusive scheduling and merged
coverage thresholds. Existing v1 and all other family fixtures remain enabled.

## COMPLIANCE immutable answer contract (#829)

Run `ComplianceContractV1Test`, `ComplianceHandlerTest`, `MatchingContractV1Test`,
`OpenContractV1Test`, `FamilyContractV1Test` and `StableResponseNormalizerTest` first.
Then run `PublishedFamilyContractsMySqlIntegrationTest`,
`ImmediateResultReleaseMySqlIntegrationTest`, `DraftCommandMySqlIntegrationTest`,
`ResponseAcceptanceOpenApiTest`, `DraftCommandOpenApiTest`, `AttemptFormOpenApiContractTest`
and `ParticipantAttemptViewOpenApiContractTest` through the existing isolated MySQL/offline
launcher. Finish with the full four-worker clean-verify gate; keep all previous inventory
entries, exclusive scheduling and coverage thresholds.

Golden fixtures compare the actual public legacy handler with frozen COMPLIANCE v1.
Cover multiple compliant statements, exact/partial/extra/empty/unknown selections,
order independence and duplicate selections. Duplicates are valid answers worth zero;
canonical transport sorts UUIDs but must never deduplicate them. Public transport rejects
foreign or malformed UUIDs before an accepted answer is written. Author fixtures include
2–6 statements, missing/non-boolean flags, duplicate/signed-boundary IDs and media-only
statements. The five-family #701 catalogue stays frozen.

Publication evidence must distinguish saved v1 from deliberately different test-only v2,
reach binding-write failures, retain the independent committed publication/pointer, and
prove one durable concurrent binding winner. Production supports only COMPLIANCE v1.
The existing metadata-only registry tests cover large scopes without selecting document
or question content; text-only family storage fakes reject all external access.

Execution evidence uses real publication, start, acceptance, batch, terminal submission,
grading and release writers. Reach failures after answer/state/trace/receipt SQL and inspect
fresh transactions before retry. Preserve caller RC rollback, replay authorization, original
statement UUID/order and historical results after author edits. Draft save/restart/replay
must retain duplicates without confirming or grading the answer. Measure serialized released
views for three parents with 1 and 20 COMPLIANCE questions and assert equal bounded SELECTs.

Media fixtures prepare/bind/remove an actual retained image and publish media-only statements.
Only storage and the current display-authority port are faked. Repeated use of one asset in
two statements must retain two occurrence identities. Reader-authorized URLs must differ
from captured publication URLs; unavailable/restricted review keeps markers and scores,
active delivery refuses missing access, and missing/foreign occurrence output fails closed.
The default missing integration must refuse media. No provider availability or public
activation is established by these local component integrations; #818/#831 and #609 retain
their respective rollout gates.

## MATCHING immutable answer contract (#827)

Run `MatchingContractV1Test`, `MatchingHandlerTest`, `FamilyContractV1Test`,
`OpenContractV1Test` and `StableResponseNormalizerTest` first. Then run
`PublishedFamilyContractsMySqlIntegrationTest`, `ImmediateResultReleaseMySqlIntegrationTest`,
`ResponseAcceptanceOpenApiTest`, `DraftCommandOpenApiTest`, `AttemptFormOpenApiContractTest`
and `ParticipantAttemptViewOpenApiContractTest` with the existing isolated MySQL/offline
launcher. Finish with the unchanged four-worker clean-verify gate. The new programmatic
Spring catalogue test has one context inventory entry; existing suites and fixtures remain.

Golden fixtures compare the actual public legacy handler with frozen MATCHING v1. Cover
correct/partial/wrong/empty pairs, last-pair-wins duplicates, many-to-one authoring, signed
integer boundaries, malformed values, duplicate IDs, missing right references and media-only
items. Invalid-media and missing-reference fixtures must contain two items in both columns
so the intended check is reached. Stable transport separately rejects foreign/wrong-side UUIDs.

Publication tests prove exact v1/test-only-v2 dispatch with distinguishable points, actual
binding rollback on an unknown version with the independent published pointer/receipt preserved, reached binding-write rollback,
and one durable concurrent binding winner after reconstruction. Publication still rejects an outer
transaction before work; these tests do not invent atomic publication/binding composition. Existing large-content
metadata-only resolver tests retain the bounded version-check proof; storage fakes reject
unexpected content access.

Execution tests use real publication, start, accepted-response, batch, terminal submission,
grading and release writers. Inject faults after real answer/lifecycle/trace/receipt SQL and
inspect fresh transactions before retry. Retained-media tests call the actual image preparation
and binding services with a storage fake, publish the media-only question, remove it from the
library, then accept and grade against its retained original. Storage calls during execution
fail the test. Inline images in both columns must reach the same batched current-authority port
as attachments. Test reader-authorized URLs different from the captured CDN URL, RESTRICTED,
UNAVAILABLE, the default missing-integration reader, incomplete output and wrong occurrence
keys. Active `/form` and view refuse unavailable images; released review emits markers without
URLs and preserves results. Reusing one image in two column options must produce two scoped
references. A successful real start/accept/grade/release control precedes each denial.
This does not prove provider availability or authorize public activation.

Measure released views across three parent attempts with 1 and 20 MATCHING questions and
assert equal bounded application SELECT counts. Typed requests, forms, drafts and released
pairs must validate against both full and `attempts-v2` OpenAPI documents; malformed HTTP
values never reach the mocked application writer. Preserve all existing family controls.

## OPEN immutable answer contract (#826)

Run `OpenContractV1Test`, `OpenQuestionHandlerTest`, `FamilyContractV1Test` and
`StableResponseNormalizerTest` first, then `PublishedFamilyContractsMySqlIntegrationTest`,
`ImmediateResultReleaseMySqlIntegrationTest`, `ResponseAcceptanceOpenApiTest`,
`DraftCommandOpenApiTest`, `AttemptFormOpenApiContractTest` and `ParticipantAttemptViewOpenApiContractTest` in the existing
isolated MySQL/offline environment. The existing database suites retain their inventory slots; the programmatic-context
`OpenContractV1Test` is added to the context inventory. No new worker group or reduced fixture
is introduced. Finish with the unchanged full
four-worker clean-verify launcher.

Preserve the five-family controls. New OPEN evidence must reach real response inserts,
rollback accepted rows/receipts/state/trace together, retry the same identity, reauthorize replay
and prove that a later author edit/publication cannot change historical text or scores. The
version-2 adapters in the publication suite are deliberately different test doubles only for
exact saved-version resolution; production still supports OPEN contract version 1 exclusively.
Use the second revision's correct answer to distinguish real v1 scoring (one point) from the
test-only v2 scorer (zero), and assert the resolved scorer version as well as its binding.
An OPEN draft accepted by HTTP must validate against both the full and grouped OpenAPI schemas.
Use English/Turkish/Lithuanian locale controls for the approved ROOT rule and assert the
unchanged legacy Turkish difference. Empty/blank valid text scores zero; malformed public
input never becomes an accepted wrong answer.

The released-view test measures actual application SELECTs for three parents with 1 and 20
OPEN items. Metadata-only contract resolution additionally uses the existing CONTRACTS-04
large-content fixture; version checks must not fetch/hash stored document content. External
storage fakes fail on any access in the text-only publication path. No activation,
capacity or complete nine-family support follows from these local checks.

## Assignment publication (#621)

Run `AssignmentPublicationTest`, `AssignmentPublicationMySqlIntegrationTest`,
`AssignmentPublicationSpringMySqlIntegrationTest`,
`AssignmentContractTest`, `AssignmentSchemaMySqlIntegrationTest`, `AssignmentEligibilityTest`
and `AssignmentEligibilityServiceTest` first using the isolated MySQL/offline environment below.
The database companion and Spring suite are included in the complete four-worker inventory.

Publication tests must use the real service and JDBC writer. Versioned source/membership
fixtures may establish already-valid source facts; they do not establish real roster management,
HTTP authoring, assignment start, transfer or cancellation. The active-user service facade uses
a SQL-backed repository test adapter in the standalone suite. Its current SQL scope-role fixture
binds role permissions to the actor's exact personal/organization scope; global role permissions
plus membership are insufficient. Include teacher-in-A/student-in-B controls, refusal before
identity writes, permission loss with membership intact, persisted-scope rather than caller-scope
checks, missing/ambiguous authority, and reauthorization of all reads and exact command replays.
The Spring suite uses real method-security/repository/identity proxies, the actual JPA user
repository and production `SafeJpaTransactionManager`, with caller rollback, reached-insert
rollback/retry, actual connection isolation and pool restoration. Only source/membership/scoped
grant readers remain fixtures; they do not prove production grant/delegation integration.

For publication races, hold after the real version INSERT, observe the peer's root lock wait,
then check one committed winner or exact replay. For independent assignments on the same source,
prove the peer committed before releasing the holder. Reach INSERT/pointer/receipt fault points
and inspect fresh transactions for full rollback; a successful retry must commit once. Preserve
old A after publishing B and reconstruct the service before replaying A. Three current-publication
reads each use four scalar application SELECTs with the SQL authority fixture, with no question
aggregate load. Production authority readers need their own bounded-query evidence. Driver
transaction-control commands are separate from this measured application count.

For the #622 HTTP command, run `AssignmentDraftActivationTest`, `AssignmentDraftOpenApiTest`,
`AssignmentPublicationSpringMySqlIntegrationTest` and `AssignmentPublicationMySqlIntegrationTest`
in the same offline environment. The grouped and full OpenAPI specs, the request example and
success summary, and the typed problems are exercised through MVC. MySQL-backed HTTP tests
verify historical replay after a later publication, current authorization on replay, stale and
changed command conflicts, and rollback after a reached version insert followed by exact retry.
The existing writer concurrency tests observe real root lock waits. The HTTP summary reads
scalar fields of the returned snapshot and adds no query or JPA relationship traversal.
The formal-release negative case remains a full-acceptance condition. The dedicated Postman
runtime does not expose this command while the public activation gate is closed. Finish with
the complete four-worker clean-verify gate.

## Internal assignment delegation and transfer (#835)

Start with `AssignmentPublicationSpringMySqlIntegrationTest`,
`AssignmentPublicationMySqlIntegrationTest`, `AttemptStartMySqlIntegrationTest` and
`ExecutionAuditMySqlIntegrationTest` on JDK 17 in the offline disposable MySQL environment.
Use the real management, publication, start and audit writers. The test authority supplies
current scoped permission and membership evidence. Production authority and public activation
require their own evidence.

Check that the receiving manager can read the original publication, an eligible participant can
start and replay against that exact publication, and only explicitly retained or independently
granted access survives for the previous owner. The same exact transfer is denied after loss
of transfer authority. When current authority permits replay, the original receipt remains
available, and changing the command inputs conflicts.

For a personal assignment, page through independent grants both with and without local grants.
Assert that every editor appears with the corresponding provenance. A current editor can
receive ownership with either a local or an independent grant on this assignment. Revoked
grants and grants on another assignment leave ownership and audit evidence unchanged.
Transfer the assignment again from a new owner who edits through a local grant. Choose to
retain that permission, verify both grant sources and revoke the original delegation to
prove the explicit retained grant still authorizes editing. In independent access pages,
verify membership loss and account deactivation before the page limit is applied.

Verify the losing writer reaches the head lock and an independent assignment in the same
organization commits before the winner releases its transaction. Force audit outbox failure
after the owner, grant and receipt writes, then observe rollback from a fresh transaction and
retry with the original command ID. Access pages use scalar SQL and a single batch eligibility
query per local page, with one-item and multiple-principal fixtures.

The migration check upgrades a populated V180 catalog and compares the prior head and role
grants. On lost commit acknowledgement, inspect durable ownership before replaying the original
command. Both a committed transfer followed by authorization loss and a rolled-back transfer
followed by successful retry converge on one management receipt, audit fact and outbox row.

Finish with the complete four-worker clean-verify gate.

## Assignment revocation and emergency cancellation (#798)

Run `AttemptStartMySqlIntegrationTest`, `AttemptSubmissionMySqlIntegrationTest`,
`ExecutionAuditMySqlIntegrationTest`, `AssignmentDraftActivationTest` and
`AssignmentDraftOpenApiTest` with JDK 17 and disposable MySQL before the full
four-worker clean-verify gate.

Use real assignment publication, start, submission, lifecycle, trace and audit
writers. The test fixture supplies scoped authority; the local practice participants
who submit have the existing source-editor permissions. Both start/revoke and
cancel/submit orderings must reach the expected MySQL lock. In the cancellation
race, a second participant on the same publication submits before the winner is
released, and a fresh read sees that submission. After ordinary revocation, the
participant with an existing start can submit. The denied fresh start leaves the
binding and receipt counts unchanged.

Fail after the actual audit delivery insert and compare lifecycle, trace, audit
and command receipts from a fresh transaction. An identical retry commits once.
For bulk cancellation, fail at a later per-attempt receipt, keep the earlier
committed progress and run the original request again. Check the final counts,
each terminal lifecycle, the pre-existing submission, and the audit facts.
After the first committed cancellation, transfer the assignment and confirm
continuation with the new owner's own command. Observe the MySQL lock wait
against a real submission for the remaining attempt in both commit orders.
Lose the acknowledgement after the shared cursor and counts commit, then retry
the original continuation input. The first receipt remains intact, and the
last receipt and audit reflect the actual winner and operator.
Check named schemas, permission requirements, confirmation and failure mapping
using the grouped and full OpenAPI contracts. Production authority and formal
activation retain their own evidence gates.

## Private assignment draft HTTP (#533)

Run `AssignmentDraftActivationTest`, `AssignmentDraftOpenApiTest` and
`AssignmentPublicationSpringMySqlIntegrationTest` first. The MVC contract suite checks
authenticated routing, strict draft input, safe errors, both OpenAPI documents
and API discovery. The Spring/MySQL suite uses the real draft controller, service
and writer with local scope and source fixtures. It verifies exact replay after
a later edit, published-version immutability, unchanged state after denial or
reached-write failure, and one successful edit when two requests use the same
version. It observes the second request waiting on the assignment row before
the first is allowed to commit.

Review regressions use the real JDBC parameter logger and verify both persisted audience
JSON columns with a nonempty group. A disposable insert fixture stores mismatched audience
evidence and verifies sanitized `500` responses for the read and exact replay, with one
unchanged draft and receipt. Numeric, boolean, null and structured designations are rejected.
Two keys for the same UUID in different cases are also rejected. One string designation
with either key case remains valid. Configuration errors on POST and PUT increment the
existing assignment counter once each for Bean Validation and domain validation, separately
from the service's invalid-reference outcome.

Use the existing four-worker clean-verify gate on the final implementation.
Draft reads continue to use scalar identity and JDBC head/snapshot reads. The
HTTP DTO projects the captured snapshot without traversing JPA relationships.
The default local HTTP environment keeps draft authoring disabled until real
scoped authority and roster/group readers are available.

## Internal assignment start (#534)

Run `AttemptStartMySqlIntegrationTest`, `AttemptStartValidationTest`,
`AssignmentEligibilityTest` and `AssignmentEligibilityServiceTest` on the isolated test
database. The assignment scenarios use the real publication and canonical start writers.
Scoped participant authority comes from SQL-backed fixtures and is independent of the real
captured roster. The scenarios cover current access and replay, exact window boundaries,
supersession, and a historical form after quiz republication.

The concurrency scenarios observe the database lock wait for duplicate commands and for a
start competing with an assignment publication. Separate participants on the same revision
can commit while the first binding is held. A reached binding insert and an outer caller
rollback both leave the durable start tables empty. The same command can then succeed.

The review regressions try to change a committed binding to another valid publication with a
different quiz revision and delete the original binding. MySQL rejects both. The exact replay
then returns the original attempt and form. Identity-read faults after receipt reservation keep
their bounded storage or contention reason. The identity test captures Hibernate ERROR and Spring
transaction TRACE. The authority test checks TRACE at both its MANDATORY adapter proxy and the
outer assignment proxy. Each fault test checks rollback and a successful retry with the same key.
Check metrics during and after outer commit/rollback, including replay, access denial, a stale
version and a lost commit acknowledgement.

Compare application SELECTs across three revisions with 5, 10 and 20 items, including
replays. Fresh start loads the chosen revision to create the fixed form. Replay reads
the exact assignment snapshot and scalar source/receipt state without reloading its question
aggregate. The snapshot reader decodes the captured audience of that version. The feature
has an internal service boundary, so the new behavior is covered by the MySQL suite.

## V2 READ_COMMITTED contract (#905)

V2 standalone start/answer/submit/draft/navigation and participant reads explicitly own RC.
Tests composing them must set outer RC explicitly; DEFAULT on a server-default RR database
is intentionally rejected. `hibernate.connection.isolation=2` was ineffective with the configured
pool and has been removed from both test profiles. Do not replace it with a global test RC default:
that would hide missing transaction ownership and weaken legacy RR coverage.

Run scoped boundaries first, using the existing isolated MySQL launcher and fake external ports:

```bash
./mvnw test -Dtest=AttemptTransactionsTest,CommandReceiptMySqlIntegrationTest,ResponseAcceptanceMySqlIntegrationTest
./mvnw test -Dtest=AttemptStartMySqlIntegrationTest,AttemptDeliveryMySqlIntegrationTest,ParticipantAttemptViewMySqlIntegrationTest,DraftCommandMySqlIntegrationTest,NavigationMySqlIntegrationTest,AttemptSubmissionMySqlIntegrationTest,AutomaticResultMySqlIntegrationTest,ImmediateResultReleaseMySqlIntegrationTest,ParticipantViewLegacyHttpIntegrationTest
```

The rejection matrix covers DEFAULT-on-RR, explicit RR, READ_UNCOMMITTED, SERIALIZABLE,
and read-only write callers before identity/domain SELECTs or reservations. Read-only RC reads
remain permitted. NOT_FOUND still makes joined work rollback-only; post-read review INACTIVE
still does not. Real JPA composition explicitly flushes inputs, refreshes JDBC outputs and
keeps unrelated pending changes, with commit and outer rollback controls. Existing real deadlock,
unknown-commit, authorization, sanitization and independent-participant tests remain.
Only obsolete successful target-RR cases are withdrawn. Phase B also makes fixed-form/option
writers and materialization RC-only; metadata-only snapshot reads remain available. Legacy,
canonical question binding and unrelated storage RR tests remain.

Workers retain independent RC read/write transactions: hold an outer RR snapshot, run expiry,
grading or release, roll back the caller, and verify the worker's committed evidence in a fresh
transaction. Validate actual connection isolation, not annotations. The receipt suite uses
Performance Schema's per-thread statement history and a real Hikari pool for driver overhead,
restoration/reuse, DEFAULT validation once across 500 calls, and suspension/resumption cleanup.
The measured overhead on MySQL 8.0.46 and 8.4.11 is +3 server commands for standalone RC over RR,
+1 over an RC connection, and one check for a DEFAULT participating transaction.
Use disposable MySQL 8.0 and 8.4 servers; the statement-history consumer must be enabled (the
images enable it by default). Keep this observation separate from bounded application SELECTs.
Suites change only their own pool default. Never change GLOBAL isolation inside a shared worker:
other cached pools could reconnect during the change. A server-default RC comparison uses a
separate disposable server and the receipt suite, followed by deletion of that server.

After focused checks, run the unchanged full `verify` and evidence gate with four workers.
Post-merge CI/CD checks remain enabled. Multi-parent fixtures with 1/20 items retain bounded
query counts: view 66/66, delivery 60/60, draft save 123/123, draft delete 126/126, and
navigation plus view JDBC 186/186 and JPA 15/15. Legacy view remains 6/6. These are measured
application query counts across three parents; they do not count driver isolation commands.
RC is not evidence of reduced whole-quiz rows/bytes,
removal of all contention, or activation readiness; #906 B, #629/#907 and #609 retain those gates.

## V2 replay and regression hardening (#913)

Run the publication/binding and response suites together after changing replay. The exact-set
path must preserve current authorization, all expected contract IDs/versions/hash, caller-owned
state and scope rules. The three-party regression holds a standalone HTTP single/batch request
before its actual response INSERT; two authenticated binding repeats and another participant's
answer/batch/form read (or internal start) complete before the holder is released. Inspect the
actual RC connection on an RR-default server and prove durable peer state from a fresh observer.
Use the existing owner/full-editor fixtures; do not invent assignment/student authority.

The ordinary READ-to-WRITE prohibition, predeclared WRITE scope, first-binding exclusivity,
500/501 metadata batching, stale-RR safe fallback and rollback/savepoint tests remain important.
A snapshot hint miss must not acquire binding-row shared locks or poison the transaction before
WRITE. A successful hint must be revalidated under protection; corruption never becomes replay.

The RC guard assumes isolation was established through the supported transaction manager
before work. A characterization deliberately changes session isolation inside a snapshotted
DEFAULT/RR transaction and proves that the session variable can report RC while the old data
view remains. That is an unsupported caller and a documented guard limitation, not a passing
example of supported stale-RR composition. Normal DEFAULT/RR refusal tests remain unchanged.

Existing raw-SQL cycles in deadlock tests prove exception classification and rollback/retry
behavior; they do not estimate how often normal application call order deadlocks. Correctness
races use reached barriers and committed outcomes rather than sleep-based success guesses.
Application SQL counters omit some Connector/J transaction commands: retain separate server
statement/row/byte diagnostics and representative TRUE_FALSE and MCQ_SINGLE fixtures.

Verification before commit is identified by **base HEAD plus the tested source fingerprint**.
The result's `commit` field alone names the starting commit when the worktree is dirty. Check
`source` in the verify result (`source_fingerprint` in optional diagnostic metadata) against
the final source, preserve the build/worker/coverage artifacts,
and record the eventual commit/tree when publishing. Do not claim that an unmodified base
commit was the tested implementation merely because it appears in the pre-commit result.

For separate read-volume and transaction-overhead measurements, use the existing opt-in probe:

```bash
python3 tools/testing/response_write_cost.py --read-cost --output /private/tmp/response-read-cost
```

This collects 36 samples: form read and one single answer, TRUE_FALSE and MCQ_SINGLE,
5/50/500 questions, three repetitions. Setup and assertions are outside the measured interval.
`jdbc_statements` counts application execute calls. Server counters separately report total
statements, SET/COMMIT/ROLLBACK events (`session_commands`) and isolation SELECTs
(`isolation_reads`). These categories describe this driver/configuration, not a universal
subtraction formula. Rows and bytes include server responses; neither excludes repeated data.

Local diagnostic, 15 November 2026: base `4eb124b05450f475d5112ebea9dc72a577095922`,
source fingerprint `33bbc99382b975f0366258de2129bbe4ca74807cbb9dea426ae92a35422b106e`,
JDK 17.0.17, Connector/J 9.1.0, Docker MySQL 8.4.11, 128 MiB buffer pool, ROW/FULL binlog,
server default RR and standalone RC operations. Medians of three local samples follow;
KB means 1,000 bytes. These are remaining-cost evidence, not capacity guarantees.

| Family | Questions | Form rows / KB | One-answer rows / KB |
|---|---:|---:|---:|
| TRUE_FALSE | 5 | 48 / 22.6 | 66 / 36.1 |
| TRUE_FALSE | 50 | 363 / 53.9 | 381 / 67.4 |
| TRUE_FALSE | 500 | 3,513 / 367.9 | 3,531 / 381.4 |
| MCQ_SINGLE | 5 | 68 / 24.0 | 86 / 37.5 |
| MCQ_SINGLE | 50 | 563 / 67.9 | 581 / 81.4 |
| MCQ_SINGLE | 500 | 5,513 / 507.9 | 5,531 / 521.4 |

Every form sample used 20 application / 28 server statements (7 session commands and one
isolation read); every answer used 45 / 59 (12 and two). Constant statement counts do not
remove whole-quiz growth. The metadata-only replay probe separately verifies 1/500/501
questions in 6/6/9 SELECTs with no content read, hash of document content or binding write.
The authenticated publication boundary still reads and validates the exact revision itself.

Verification of #913 on that base, 15 November 2026: final source fingerprint
`1755f7efaa4cbc28a2aae9322f0d60728b579f64b4f56fa08429848776668a78`.
Scoped persistence/consumer suites passed on MySQL 8.0.43; the final nine tightened race/rollback
cases and full four-worker `clean verify` passed on MySQL 8.4.11. The full run executed 9,808
cases, with zero failures/errors/skips: all 9,786 identifiers from the #907 baseline plus 22.
Maven reported 13:41; the launcher measured 13:43 for the command and 13:55 including DB setup
and evidence validation. All four database identities, the exclusive legacy assignment,
coverage merge/check and packaging passed; owned containers were cleaned up.

All 38 original legacy cases remain, plus the conflicting-lock control. On MySQL 8.0.43 the
2,048-answer peer took 21.0 seconds and committed before reader release, which would exceed
the former 20-second deadline. In the full 8.4.11 run it took 6.8 seconds. The three-second DB
lock budget still rejects the deliberately blocked writer. These timings are not a controlled
MySQL-version comparison or an improvement in V108 write cost.

Merged coverage is 88.42% lines / 67.93% branches (32,665 lines / 14,519 branches covered).
Coverage is not bit-for-bit identical to #907. Eight previously covered lines belong to the
unchanged ten-minute token cleanup jobs; three are the unchanged AI-start tracking catch path,
which the baseline log reached through an optimistic-lock failure on an asynchronous provider
thread and the current run did not. No unchanged source line lost branch coverage. These
incidental executions are not deterministic regression evidence; all existing test cases and
business/data/rollback/bounded-SQL assertions are retained. No coverage threshold was lowered.

## Internal execution audit (#698)

Run `./mvnw -o test -Dtest=ExecutionAuditMySqlIntegrationTest,TraceQueryMySqlIntegrationTest`
with JDK 17, the offline test environment and a disposable MySQL instance. The audit fixture
upgrades populated V176, V177 and V178 schemas, uses the real JDBC writer and worker, and covers the
reached outbox-write failure, caught incompatible callers, independent commits and immutable stored
facts with early deletion blocked and expired cleanup allowed.
The Spring rollback logger is exercised for failures in both protected read callbacks. The trace
suite exercises the real protected reader and verifies that an audit failure withholds its page. A scoped
authority double and an idempotent sink exercise denial, replay, the retry window, a lost
acknowledgement, lease replacement, quarantine, retained manual recovery and manual lag measured
from the request. It also checks one incident for an overdue batch that drains in a single poll
and a monitor running while a send is still blocked. No external destination or public operator
route is used. Finish with the standard four-worker clean verify.

## Choose The Smallest Correct Test

| Concern | Preferred test | What it proves |
| --- | --- | --- |
| Pure transformation, validator, parser, calculation, or service rule | JUnit 5 unit test | Business behavior without Spring or MySQL. |
| Controller mapping, validation, HTTP response, security, or `ProblemDetail` | `@WebMvcTest` with MockMvc | The HTTP boundary and serialization contract. |
| Custom JPA query, index-sensitive behavior, mapping, locking, or constraint | `@DataJpaTest` or focused database test | Actual persistence semantics. |
| Transaction, event listener, security chain, migration, async job, or several real layers | Focused integration test | Cross-layer behavior that a unit test cannot prove. |
| Provider protocol or API contract | Fake/stub plus contract/schema test | The boundary without calling a real provider. |

Do not start Spring or MySQL for JSON parsing, schema validation, deterministic scoring, or other pure logic. Conversely, do not mock the database when the behavior being claimed is a JPA query, lock, or database constraint.

## Project Test Environment

The full test suite uses the `test` profile and a MySQL test database. CI starts MySQL and runs Flyway migrations before the suite. Follow the existing profile and base-test conventions in the feature you are changing; do not add ad hoc database setup to individual tests.

Use `BaseIntegrationTest` only when the test genuinely needs the full Spring context. Keep unit and MVC tests independent of application startup.

### Shared MySQL Schema Isolation

The `test` and `test-mysql` profiles share schemas within one test JVM. A Spring Boot or JPA test that uses either schema must be marked `@Tag("db-serial")`. Without `context-forks`, Maven Surefire runs these tests in the dedicated `tests-db-serial` lane with JUnit parallel execution disabled. With `context-forks`, manifest-selected suites run sequentially within each isolated worker, each with its own MySQL server. The tag does not serialize different workers globally. Several legacy integration tests use Hibernate `create` or `create-drop`, which changes the complete shared schema within their worker.

- Plain JUnit and Mockito tests remain eligible for parallel execution. Do not disable JUnit parallelism globally to address a database failure.
- Add the tag to tests using `@SpringBootTest` or `@DataJpaTest`; `@WebMvcTest` normally does not create a database context and should remain in the parallel lane unless it deliberately connects to MySQL.
- Do not use `@Execution(CONCURRENT)` on a `db-serial` test. Data cleanup, transactions, and `@DirtiesContext` keep one serial test independent from the next; the tag prevents destructive schema lifecycles from overlapping.
- `DatabaseTestExecutionTagTest` enforces this policy against compiled test classes, including nested Spring contexts.
- Preserve the existing `@DirtiesContext`, transaction, and cleanup conventions in the test being changed. The serial lane protects schema lifecycle, not test data that a scenario intentionally commits.

In `QuizPublicationMySqlIntegrationTest` and `ResponseAcceptanceMySqlIntegrationTest`,
commit the initial owner, grants and quiz together before exercising the application.
These suites and `ImmediateResultReleaseMySqlIntegrationTest` use `MySqlFixtureCleanup`
for ordered teardown in their disposable catalogs. Each batch uses one dedicated
connection and one transaction. Keep the SQL fixed, preserve foreign-key order and
leave batch rewriting off the application pool. Keep DDL such as `TRUNCATE` outside
the batch. The rollback case forces a duplicate key on the final statement and
checks the original row from the application pool.

`QuestionRevisionContractsMySqlIntegrationTest`, `FixedFormMySqlIntegrationTest`
and `PolicySnapshotMySqlIntegrationTest` also batch their fixture writes before
and after each case. Reset fault hooks first. Keep the post-commit legacy marker
and constraint checks on the original datasource so they observe committed state.
The application writers, fault injection and competing transactions still use
their own connections.

`AttemptSubjectSchemaMySqlIntegrationTest` compares Flyway/`validate` and controlled `create-drop`
in separate, generated `quizmaker_535_schema_<id>` catalogs. It never drops shared test catalogs.
Its test-only administrative connection uses `TEST_MYSQL_PORT` and optional
`TEST_MYSQL_ADMIN_USERNAME`/`TEST_MYSQL_ADMIN_PASSWORD`; defaults match the disposable MySQL
service in CI. Those credentials need catalog create/drop privileges. This is independent of the
application datasource credentials. Each catalog is created exclusively and removed in `finally`,
including after a failing migration/validation. The fixture uses real `User`, `Role`, `Permission`
and `AttemptSubjectEntity` mappings without starting the application or provider clients.

### Canonical Verification Gate

The release-quality command is `./mvnw verify`. It runs the bounded parallel lane, the serial MySQL lane, JaCoCo reporting and threshold checks, then packages the tested application. CI runs this same command; `test` alone is not a release gate.

- Builds require JDK 17. Maven fails during `validate` with a clear message on another JDK. Set `JAVA_HOME` to a JDK 17 installation before running a build.
- The non-database JUnit lane uses a fixed pool of four workers. Do not change it to unlimited workers or disable parallelism globally. The `db-serial` lane remains one-at-a-time because legacy tests change the shared MySQL schema.
- Default and CI verification are offline with respect to third-party providers. Tests must use fakes, stubs, WireMock, or local test infrastructure; a nonblank environment variable must never be enough to authorize a paid provider call.
- CI preloads Maven dependencies before removing network access. The JUnit Platform provider is declared as a Surefire plugin dependency using Surefire's managed version. Because `dependency:go-offline` does not discover compiler `annotationProcessorPaths` or fully initialize the provider's runtime closure, CI then runs only `MavenVerificationContractTest`. This plain JUnit file/POM/workflow contract uses no Spring context, database, or external provider client; executing it resolves the exact provider engine, launcher, and commons artifacts selected by Maven. CI then runs `clean verify` in Maven offline mode inside a Linux network namespace with no default route, rebuilding and executing the complete suite without provider access. Namespace loopback port `3306` reaches the baseline MySQL service; accelerated runs also bridge the isolated workers' loopback ports `33901`–`33904`. The Actions runner remains online so logs and artifacts can still be uploaded.
- The isolated Maven process receives the job's captured environment through NUL-delimited stdin and `run_with_ci_environment.py` after returning to the runner user. This preserves the JDK 17 selected by `setup-java`, `HOME`, `PATH` and test settings even when `sudo` ignores `-E`. Values are neither shell-evaluated nor placed in command arguments or diagnostic output. An invalid capture or missing `JAVA_HOME` fails before Maven; Maven's exit status still propagates through the verification log pipeline. Python regression tests exercise the actual workflow command with simulated environment loss; Linux namespace execution remains covered by CI.
- Every test capable of contacting OpenAI, Stripe, Stripe CLI, or another live provider must use the test-only `@RealProviderTest` annotation. It assigns the `db-serial` and `real-provider` tags and disables direct IDE/class execution unless the manual Maven profile sets the explicit opt-in property.
- `live-provider-tests` is an explicit human-only Maven profile for tagged provider smoke tests. It is never enabled in CI and requires non-production credentials supplied securely in the local environment. It is not required for normal verification and must not use production user content.
- Test profiles disable automatic Stripe pack synchronization. A test that needs pack synchronization must provide a fake `StripePackSyncService` or explicitly opt into the live-provider lane; a real-looking key must never activate background network access.
- When CI fails, the `surefire-reports` artifact includes Maven timing and bounded failing suite summaries. Inspect the failing step and reproduce locally for complete XML, logs, fork dumps or detailed coverage.

#### Maven dependency preparation (#1160)

CI runs the following two commands while dependency repositories are reachable.

```bash
./mvnw -B -DskipTests dependency:go-offline
./mvnw -B -Pci-warmup -DskipTests=false -Dtest=MavenVerificationContractTest clean test
```

The second command skips main compilation and compiles only the file-based
contract into `target/ci-warmup`. Test compilation resolves the project's actual
annotation processors. Surefire runs the contract with the normal provider and
agents. Keep that class independent of application and other test classes.
The profile requires the exact selector and fails before packaging. Both
commands run even on a cache hit. Any resolution failure stops the job.

To exercise a cold cache, use the same fresh `-Dmaven.repo.local` directory
for both commands and the subsequent offline build. For a partial cache,
withhold a processor JAR from that disposable directory. The offline probe
must fail, then the ordinary preparation must restore it. The release gate
always starts a separate offline `clean verify` without `ci-warmup` or a test
selector. Never retain compiled classes between preparation and verification.

#### Local verification evidence

Run `tools/agent/verify.py` from a backend checkout on macOS or Linux with Python 3,
Git, JDK 17, and the pinned Maven distribution and dependencies already cached.
MySQL-backed checks use the repository's disposable local MySQL test configuration.
The launcher runs Maven offline with the standard lanes and JaCoCo gate. It selects
the `local-verification-evidence` resource profile, uses test credentials and confines
Spring Boot's default configuration search to the classpath root and its `config/`
directory. It directs the optional `.env` import to an absent file and excludes local
secret resources from Maven output. The local MySQL port and credentials can be
supplied through the existing test environment variables.

1. Run a focused check for the feature. Use exact Java class names, including quoted
   binary names such as `'QuizPublishValidatorTest$DifferentQuestionTypes'` for nested
   classes, or select a named `--concern` from the CLI help.

   ```bash
   python3 -B tools/agent/verify.py test AttemptStartValidationTest
   python3 -B tools/agent/verify.py test --concern verification-contracts
   ```

2. Stage the candidate files and run the complete gate when required.

   ```bash
   python3 -B tools/agent/verify.py verify
   ```

3. Copy the report path from the summary. Compare it with the Git index before
   committing and with the resulting commit before publishing.

   ```bash
   python3 -B tools/agent/verify.py check /path/to/report.json --against index
   python3 -B tools/agent/verify.py check /path/to/report.json --against head
   ```

The JSON report records the starting commit, candidate tree, command, tool versions,
Maven exit code, fresh Surefire counts when available, and the location of the complete
log. The report and log are stored in a private directory under the system temporary
directory. Inspect the complete log locally when the summary reports a failure or
missing evidence. The reported test scope stays attached to the result when it is rechecked.
Rerun checks that produced version 1 reports before relying on them for publication.

The candidate tree records the checked-out contents of tracked files using a temporary
Git index and object directory. Stage intended new build inputs or identify each with
`--include <project-relative-file>`. Review the index separately before publication.
The launcher excludes local secrets, uploads and private Postman files. Other untracked
or ignored files in build-input directories require resolution before evidence can be
recorded. File and directory metadata detect edits, including files or packages created
and removed during Maven execution. Those changes mark the report stale even if Maven
passes. `check` also compares the current working tree to the tested tree.

The wrapper uses the checkout's normal `target/` directory and starts with `clean` so
reports are from the current run. Allow other builds using that checkout to finish before
starting. Run launcher regression tests with `python3 -B -m unittest discover -s tools/agent`.

### Required Flyway upgrade check (#1131)

For every build that runs `build-and-test`, including PRs, CI resolves one serving
release from verified CD evidence. The existing administrative migration check on
an empty MySQL schema stays in place. After offline verification, the required
upgrade step exercises the packaged JAR. A failure prevents the JAR upload. The
documentation-only path continues to skip the build. The PR check has no host
access or production credentials. After merge the push runs the check again for
the actual release commit and artifact.

Every full build includes the administrative control and both upgrade paths.
The Git classifier only selects the additional historical cases. It checks the
full PR diff from the merge base or both push tips, including deletions and
both sides of renames. Changes to migrations, application properties, Flyway
sources or fixtures, Maven inputs, CI scripts or workflows, the backend
deployment bundle or local Compose enable `--regressions`. Manual runs, empty
diffs and inconclusive classification run the extended suite as well.

To repeat this on a developer machine, use JDK 17, Docker, Git history containing
the serving commit and historical V44 (`acf2444d`), and a fresh
`target/QuizMaker-*.jar` from the verification gate.
Resolve the non-sensitive baseline with a GitHub CLI identity with Actions read
access. The lookup and image pulls need network access. The test itself runs with
no external network. Run from the repository root.

```bash
out=$(mktemp -d)
GITHUB_REPOSITORY=Gegcuk/QuizMaker python3 -B .github/scripts/flyway_release.py baseline "$out/serving.json"
docker pull "$(python3 -B tools/testing/flyway_upgrade.py --java-image)"
docker pull "$(python3 -B -c 'import sys; sys.path.insert(0, ".github/scripts"); from verify_production_mysql import MYSQL_IMAGE; print(MYSQL_IMAGE)')"
# Required upgrade check for an ordinary application change
python3 -B tools/testing/flyway_upgrade.py --baseline "$out/serving.json" --output "$out/upgrade.json"
# To include historical regressions, use this command instead
python3 -B tools/testing/flyway_upgrade.py --baseline "$out/serving.json" --regressions --output "$out/extended.json"
python3 -B -m unittest discover -s .github/scripts -p 'test_*.py'
python3 -B -m unittest discover -s tools/testing -p 'test_*.py'
```

An offline local run can reuse a previously verified report. Omitting `--baseline`
locally exercises both variants of the original V238. GitHub Actions requires explicit
evidence. Missing commits, changed historical SQL bytes, duplicate versions and
unresolved or expired reports block verification. See [baseline recovery](runbooks/backend-rollout.md#flyway-release-evidence-1131).

The fixture verifies the packaged SQL against Git objects from the serving SHA.
In two separate disposable databases it bootstraps V238 as an administrator and
checks the pinned clean and [installed variants](runbooks/backend-rollout.md#flyway-release-evidence-1131).
The installed fixture uses only the historical V44 procedure definition and
recreates the reviewed V108 definitions under their original session mode.
Both V238 fixtures reproduce the application's ownership of triggers and routines.
The pinned MySQL image supplies `mysqldump` for this step. It streams only
historical program definitions in memory from a disposable database. The fixture
sets the synthetic account as definer before any later migrations run. No rows
are exported, no file is uploaded and the account receives no additional grants.

The schema owner replays later migrations to the serving version. The fixture
checks the ordered history and installed physical digest against serving evidence,
then seeds a synthetic category. Extend this fixture with relevant pre-existing
records and postconditions for data-dependent changes.

The administrative install and the two baseline replays run concurrently.
All three must succeed and the baseline differences must match before either
application starts. The two candidates run in parallel from the same read-only
JAR with production properties, disposable credentials, offline substitutes
and the schema owner. The clean variant starts once. The installed variant
starts and then restarts on the same database. Every launch must pass private
readiness, retain the fixture and match the control plus exactly the reviewed
differences. Both paths require strict Flyway validation with no pending work
and identical final history. Restart must preserve history and structure.

The administrative control uses a third disposable container. Each database
has the name `quizmakerdb` because MySQL adds local schema qualifiers to
view definitions. This keeps the original SQL, including literals and references
to other schemas, intact. Regression tests check that identical views match
across containers and that adding a filter changes the fingerprint.

Before startup and after each launch on both upgrade paths, CI calls the same
`snapshot()` as CD with the application account. The administrative inventory
checks completeness. If the application cannot read a routine definition or
the inventories differ, CI fails. Only CD checks the retired V30/V31 history
prefix that exists on the installed server.

CI and CD hash sorted JSON rows from MySQL metadata. These cover tables, ordered
columns, indexes, keys, FK actions, checks, triggers, routine bodies and parameters,
views and events. Database-local references are normalized. Definer identities,
statistics, timestamps and auto-increment counters are excluded. Missing routine
definitions block verification. Regression probes add an unrecorded table and
vary `ON DELETE` and `ON UPDATE` separately while preserving Flyway history.

The optional historical cases run concurrently in three disposable databases
before the required upgrade phase, limiting either phase to three MySQL containers.
Failure of any selected case blocks the build. V236 to V237 must install
the scenario procedure under the restricted identity. V222, V236 and V238 must
each reach the first trigger, return MySQL error 1419, leave a committed table and
failed history, and refuse a retry. The expected failures belong only to those
fixtures. Any failure on the actual candidate fails the build. No database dump,
raw application output or additional JAR is uploaded. The evidence records
the CI attempt, SHA, JAR digest, starting release, initial and final schema identities,
profile, elapsed time, historical regression selection and readiness outcome.
Compare the `seconds` field using the same JAR digest, baseline and local images.
The timer excludes image pulls and baseline resolution.

On upgrade failure the checker writes `flyway-upgrade-failed.json` next to the
requested output. This diagnostic is limited to 4 KiB. It records the stage,
variant, category, elapsed time and available migration version, MySQL code,
JAR digest and baseline. For a failed historical case, `scenario` identifies
the parallel test and `version` identifies the migration that actually failed.
For example, `scenario=V236` and `version=108` with `mysql=1419` means setup
stopped at V108 before reaching the V236 trigger. CI retains the diagnostic
separately for seven days. It contains no raw SQL or exception text and cannot
authorize rollout. The successful format 2 report includes the installed
physical digest before and after upgrade.

### CI runner interruption diagnostics

Every CI run that reaches the offline verification step collects runner metrics. For
per-class JVM measurements, select **Collect detailed test JVM diagnostics** (`resource_diagnostics`) under **Actions → CI → Run workflow**.

During verification, a separate stdlib-only Python process emits a compact
`[ci-resources]` JSON record at startup, once every 60 seconds, and when stopped. It runs
outside the test network namespace, reads Linux counters without elevated privileges, and
does not inspect command arguments, environments, test payloads, or arbitrary process names.
Records include available memory/swap, load and pressure, OOM/swap counters, visible cgroup-v2
memory/PID limits and events, free disk space/inodes, and bounded process RSS/thread summaries.
Compare counters between samples: an existing nonzero `oom_kill` count alone does not prove
that this verification was killed. Summed process RSS can count shared pages more than once.
Missing or unreadable metrics are marked unavailable; v1-only cgroups have no v2 evidence.

The primary evidence is the live Actions log. `quizmaker-resources.jsonl` lives in runner temp
so Maven `clean` cannot remove it, and an independent best-effort `ci-resource-diagnostics`
artifact uses the existing seven-day diagnostic retention. A terminated runner may never
reach artifact upload or the final sample; the last live sample remains useful but cannot
prove a shutdown cause by itself. For example, rising memory use plus a new OOM event supports
memory-pressure investigation; `shutdown signal` without those observations remains unexplained.

The collector uses no subprocesses or Docker queries, scans at most 4096 PIDs per sample,
reports the eight largest RSS entries plus up to 64 Java/MySQL processes with PID, start ticks,
CPU ticks and RSS (including Maven), and records its
own sample wall/CPU time. It waits between samples. Diagnostic failures do not change the
verification result; cleanup allows at most five 100 ms polling intervals before stopping an
unresponsive collector. Test selection, worker settings, offline isolation, coverage thresholds,
Maven exit propagation, and post-merge verification remain the same. Focused checks are:

```bash
python3 -B -m unittest discover -s .github/scripts -p 'test_*.py' -v
python3 -B -m unittest discover -s tools/testing -p 'test_*.py' -v
```

With detailed JVM diagnostics enabled, each Surefire lane also emits `[test-resources]` JSONL from an automatically registered
JUnit extension. Records join by `jvm_id`, PID, lane, fork and `class_id`; class names are
the only test identifiers recorded. `class_start` precedes class setup, and `class_end`
follows class cleanup, including Spring's callbacks. Nested containers get separate windows;
`max_active_classes` includes enclosing/nested and parallel containers. Explicit
`context_close_start/end/failed` markers bracket JPA and JDBC slice context closure.
No contexts are created, beans initialized or GC forced for diagnostics.

JVM snapshots contain heap/non-heap used, committed and maximum bytes, metaspace, direct/mapped
buffers, loaded/unloaded classes, live/daemon/peak threads, cumulative GC count/time, process
CPU time, uptime and Linux RSS/high-water RSS. `-1` means unsupported, including RSS on macOS.
Class-end records include process-wide CPU/GC/memory deltas and sampled peaks. These are
observations of a JVM during a class window: they include other active classes and background
threads. Do not sum overlapping rows, treat heap growth as retained/live memory, or infer an
object leak from one window. RSS includes native memory; the heap limit alone cannot bound it.

A daemon samples once per second and emits every five samples; begin/end/cleanup records
also take snapshots. Delays under load and shorter spikes can be missed. Every emitted record
carries cumulative JVM peaks and up to 16 active class windows with their peaks, so the last
live line is useful when a killed class produces no Surefire XML or `class_end`. It remains a
lower bound, not an exact peak or proof that the active class caused the kill.
A 256-record queue separates test threads from console/file I/O; dropped records and sink
errors are counted, sampling cost is recorded, and shutdown waits at most 500 ms for the daemon
writer. Diagnostic errors do not change test outcomes. SIGKILL cannot run shutdown hooks;
absence of `jvm_end` is evidence of an incomplete stream, not by itself evidence of OOM.

CI stores raw streams and a best-effort `summary.json` in
`$RUNNER_TEMP/quizmaker-test-resources`, alongside host samples in `ci-resource-diagnostics`.
Maven `clean` cannot erase them. For local `context_benchmark.py verify` or `compare`,
pass `--resource-diagnostics`. The `verify` command then writes streams directly to
`<output>/verify/test-resource-evidence`, including evidence from a failed Maven run.
For plain Maven, pass `-Dquizmaker.tests.resources.enabled=true` to write streams to
`target/test-resource-evidence`. To summarize a directory, run

```bash
python3 -B tools/testing/summarize_test_resources.py \
  --directory /path/to/test-resource-evidence --output /tmp/test-resource-summary.json
```

The summary ranks elapsed/CPU time, sampled RSS/heap and heap change at class boundaries, retains
incomplete windows and marks overlap. Correlate a suspect JVM's PID and timestamps with host
`MemAvailable`, pressure, OOM counters and the Java/MySQL process list. Compare several class
boundaries in one worker and multiple runs before choosing a memory or scheduling fix.

### CI JVM memory budget

The CI release gate sets `JAVA_TOOL_OPTIONS=-Xms256m -Xmx1536m` when the effective
worker count is four. The serial baseline and one- and two-worker modes use the
job-level `-Xms256m -Xmx2g`. Maven's `-Xms128m -Xmx1g -XshowSettings:vm` from
`MAVEN_OPTS` takes precedence in the Maven process. Surefire JVMs inherit the test
heap. The safe local launcher uses the job-level defaults and adds its IPv4 option.
Maven prints its effective heap settings at startup; each isolated worker's JSON evidence
records `max_heap_bytes` and `java_version` alongside its PID and database identity.

The four-worker CI pool permits at most **7 GiB Java heap** concurrently: 1 GiB for Maven
plus 1536 MiB per test JVM. The unit lane and the exclusive fixture run in separate phases;
the exclusive JVM does not overlap the four-worker pool. These are heap limits, not RSS
limits: reserve additional memory for metaspace, code caches, stacks, MySQL and the OS.
Test inventory, four-worker scheduling, fixture sizes, context cleanup, offline execution,
merged coverage thresholds, complete verify/package and post-merge CI are preserved.

The first instrumented CI run at `cd61966d` (run `44118311685`) had four CPUs and about
15.6 GiB RAM. Four context JVMs reached sampled RSS peaks of 2.8–3.5 GiB each, Maven
reached about 1.7 GiB, available memory fell to 99 MiB, and only 7 MiB of swap remained.
OOM-kill counters stayed zero; this is evidence of memory pressure, not proof of the earlier
runner shutdown cause or a Java object leak. Closing JPA contexts after each top-level suite
was already enabled. The old local launcher capped JVMs at 2 GiB while CI relied on JVM
ergonomics, allowing each process to size itself independently from the host's memory.

Compare complete runs on the same runner class: exact test identities, coverage checks,
effective worker heap limits, elapsed time, available memory, swap deltas and pressure.
A small heap can increase GC activity or expose an OOM; a green result alone does not
prove adequate headroom. Retain the existing resource diagnostics for that comparison.

Local validation on 17 November 2026 passed the full four-worker clean verify: 9,960 tests,
zero failures/errors/skips, all 9,959 previous test identities retained plus the new budget
contract. Every context/exclusive JVM reported a 2 GiB maximum heap; Maven reported 1 GiB.
Maven elapsed time was 794.95 seconds versus 803.36 seconds for the earlier local run, with
identical application bytecode. A 15-second sampler observed a peak summed Java RSS of
6.80 GiB. This single local comparison is not a CI capacity or throughput guarantee; the
instrumented GitHub runner remains the reference for available-memory/swap measurements.

### Immediate Result Release

Run the focused #556 checks with Java 17 and the existing test MySQL configuration:

```bash
./mvnw test -Dtest=ImmediateResultReleaseMySqlIntegrationTest,PracticeReviewProjectorTest,ParticipantAttemptViewOpenApiContractTest,ParticipantAttemptViewActivationTest
./mvnw test -Dtest=ImmediateResultReleaseMySqlIntegrationTest -Dresult.test.isolation=TRANSACTION_READ_COMMITTED
```

The MySQL class creates its own `immediate_release_<id>` catalog through `TEST_MYSQL_PORT`
and optional `TEST_MYSQL_ADMIN_USERNAME`/`TEST_MYSQL_ADMIN_PASSWORD`. It uses the real internal
writers through publication, start, acceptance, submission, grading and release. No remote or
paid provider is called. Fixture/pool isolation defaults to `REPEATABLE READ`; v2 command/read
owners explicitly use RC. Release retains its independent RC transaction. The second command
also checks pool defaults at RC; a suspended RR caller remains RR.

Tests distinguish a missing result from a committed release, verify structural absence of
protected fields, current RESULT authority, deterministic frozen answer identifiers, concurrent
successful releases, failures after actual writes and commit-response loss. Fresh transactions
inspect rollback, and recreated services reconcile the same durable release identity. Real
HTTP reads cover include flags, wrong participants and lost permission. Multiple parents with
1 versus 20 items are serialized while measuring both JDBC and JPA queries. OpenAPI checks
cover full/grouped schemas, examples, expected errors and exclusive legacy/target envelopes.
The independent-submission race waits after both real missing-publication reads and requires
two successful publications, stable replays and one release event per result. A separate test
observes the publisher's RC transaction, the unchanged server default, and the resumed RR caller
and participant reader, including a genuinely old nonlocking snapshot.

### Documentation-Only Pull Requests and Pushes

CI inspects the complete change before starting `build-and-test`. On a pull request it compares the head with the single merge base. On a push to `master` or `main` it compares the event's exact before and after commits, including earlier commits in the push. It skips the build, including MySQL and Maven, only for a non-empty diff whose paths are all in the documentation allowlist. This covers root `.md`/`.rst`/`.adoc` files, those formats plus `.txt`/`.png`/`.jpg`/`.jpeg`/`.gif`/`.svg`/`.webp`/`.pdf` under `docs/`, and Markdown issue/PR templates under `.github/`. The diff covers deletions and both paths of a move. Application prompts, build inputs, workflows, and scripts under `docs/` require full verification.

The existing `build-and-test` check remains visible and is marked skipped on a confirmed documentation-only change. Empty or ambiguous diffs, missing commits, detector failures, and manual CI runs use full verification. For example, a merge changing only `docs/testing-guide.md` skips the build. Adding a `pom.xml` change anywhere in the same push requires full verification.

The deployment workflow checks the jobs of the triggering `master` push CI run and attempt against its `head_sha`. A successful classification with the documentation-only confirmation step and a skipped build ends the workflow before the production job. A successful full build proceeds to exact-attempt artifact verification. Missing or ambiguous job evidence or a missing expected artifact fails the gate. The `production-backend` concurrency group runs one deployment at a time. `queue: max` keeps up to 100 waiting deployments. Additional arrivals are canceled when the queue is full.

Inside that group, the workflow reads the running backend image and compares its release SHA with the candidate using Git ancestry. If B already runs and is a descendant of A, the queued rollout of A reports `superseded` before requesting the artifact or changing the host. Undeployed documentation commits do not affect the decision. The same release, a newer candidate, and recovery after confirmed absence of a running backend can proceed. Missing, ambiguous, or divergent evidence fails before rollout. New images carry their revision in an OCI label. The probe can identify older images from release tags bound to the running image ID, including a rollback with one surviving original release tag.

Run the Git fixture and simulated deployment checks without Java or MySQL:

```bash
python3 -B -m unittest discover -s .github/scripts -p 'test_*.py' -v
```

### Flat Navigation

Run #525 checks with JDK 17 and the existing local test MySQL configuration:

```bash
./mvnw test -Dtest=FlatNavigationTest,NavigationPolicyTest,NavigationOpenApiTest,NavigationActivationTest,NavigationMySqlIntegrationTest
```

`NavigationMySqlIntegrationTest` creates and removes its own `flat_navigation_<id>` catalog using
`TEST_MYSQL_PORT` and the existing optional test-admin credentials. It uses the real publication,
authorized internal start, navigation, answer/draft commands, receipts, transactions and participant
readers. External image storage is a fail-on-use fake for these text-only fixtures; the legacy
delegate is outside this target-flow fixture. No paid/remote provider is needed.

The navigation counter is separate from lifecycle state. Tests must distinguish a successful
cursor move from accepting an answer, and exercise successful controls for answer-before-next,
skip/return, readback and read-only access. The complete skip A → answer B → return A → answer A →
continue C route is checked with accepted revisit both off and on. Hidden accepted neighbours do
not block progress, while available questions cannot be jumped over. Concurrent navigation uses
both MySQL isolation levels;
reached SQL failures and lost commit responses use fresh reads and recreated services. Query
measurements include multiple attempts, different form sizes and participant DTO serialization.
Policy golden fixtures retain the historical FREE bytes/hash. Run `./mvnw verify` after scoped
checks for existing API, training, migration and shared-reader compatibility.

### Section-aware navigation (#616)

```bash
./mvnw test -Dtest=StructuredFormMaterializerMySqlIntegrationTest,NavigationMySqlIntegrationTest,NavigationOpenApiTest,NavigationActivationTest
```

The section suite uses committed form, real submit/continue commands and real navigation
receipts. Its starter records the initial delivery evidence as a fixture for #615.
Valid active navigation and permitted closed readback are positive controls for the
hidden, undelivered, pending and forbidden cases. Check that navigation neither reopens
the section nor alters accepted answers. The same effective deadline is exercised before
and after the worker for section-only, final-section, and whole-attempt expiry.
Late-worker fixtures also cover consecutive deadlines, inherited and overridden
breaks, effective closure times, and an untimed section that stops automatic progression.
Active FREE acknowledgements preserve their actions on exact replay following closure.
A conflicting trace target or a missing event with a retained trace identity produces
`NAVIGATION_CORRUPT`. A pre-marker receipt still replays with its original actions.
An SQL failure after a cursor move and delivery
trace must leave no cursor, trace or receipt change. The race holds the winner at a real
write and observes the second command enter the lifecycle lock before releasing it.
One command advances and the stale competitor is rejected. Replay uses a recreated
service and the committed acknowledgement. Flat compatibility uses the existing real
start and navigation fixtures. Transaction TRACE diagnostics are checked for faults
at cursor update, result insert, and post-commit result lookup. A failed lookup retains
the commit and the same key recovers its original acknowledgement.

The section path reads immutable structure metadata in batches and checks delivery and
answer evidence directly. It does not load questions, answer payloads, JPA collections
or the entire trace. The two- and six-section fixtures both run 28 SELECTs. The larger
form returns 12 additional rows for its four section identities and eight item memberships.
Public structured start and content delivery remain outside this navigation slice.
An independently runnable localhost Postman flow requires a supported HTTP start for
an authorized sectioned attempt.

## Unit Tests

### Immutable revision sections (#551)

With JDK 17 and the existing disposable test MySQL configuration, run:

```bash
./mvnw test -Dtest=QuizRevisionSectionsTest,QuizRevisionStructureServiceTest,ParticipantFormProjectorTest
./mvnw test -Dtest=QuizRevisionSectionsMySqlIntegrationTest,QuizRevisionMySqlIntegrationTest,QuizRevisionAuthoringMySqlIntegrationTest,FixedFormMaterializerMySqlIntegrationTest
```

The new MySQL suite creates/drops only its own generated `revision_sections_<id>` catalog. It
migrates through V109, inserts a real flat revision, then applies V110 and checks repeat migration
without backfill. Real repository/adapter calls cover exact structured round trips, a later
revision with edited section metadata, wrong-owner absence, legacy classification without SQL,
immutable database guards, foreign membership, and incomplete-evidence rejection. Faults occur
after actual section/member inserts; fresh transactions verify whole-aggregate rollback before
the same input succeeds. Two independent publication contenders synchronize before the root
insert and require one successful complete winner. RC/RR old-snapshot fixtures use committed
worker writes and real current reads. These are internal storage/adapter proofs, not author HTTP
or section-runtime conformance.

Real JDBC section-read faults also cross the actual service/repository transaction proxies with
transaction logging enabled at TRACE. Single/batch regressions require bounded outward failures
and no driver message, SQL, nested cause or suppressed diagnostic in transaction logs. They prove
rollback-only after a caught read failure, fresh-transaction absence of writes made before/after
that failure, and successful recovery through the same read path. Sanitization must occur inside
the repository, before its transaction interceptor can log the exception; a mock repository does
not establish this boundary.

The real flat materializer, baseline response/scoring contracts and persistence provide a
successful control; the same flat command shape cannot reinterpret a structured revision or
persist a partial form. Five revisions with multiple sections are read and serialized while
counting physical JDBC statements: five per structured batch, three for flat-only reads. MySQL
`EXPLAIN` verifies indexed parent/membership lookup. No JPA associations or external providers
are substituted in these new tests. Run the full `./mvnw verify` gate for existing API, training,
publication, authorization and OpenAPI compatibility before handoff.

### Immutable structured forms (#554)

Run these checks with JDK 17 and the existing isolated test MySQL configuration:

```bash
./mvnw test -Dtest=StructuredFormMaterializerMySqlIntegrationTest,StructuredQuestionSelectionTest,SectionExecutionPolicyMySqlIntegrationTest,FixedFormMaterializerMySqlIntegrationTest,ParticipantFormProjectorTest
```

The suite upgrades a disposable catalog from V146 to V147 with a flat form already present.
It uses the real policy publisher, structured selection validator, fixed-form and option-order
writers, and question-family redaction. It checks exact saved order, the authored `MANUAL_SET`
binding and the required size for `ALL` and both random strategies, including exclusions,
percentage rounding and insufficient candidates. It also covers replay after reconstruction,
conflicting and invalid inputs, rollback after reached writes, and duplicate commands in
independent transactions. An injected connection failure at the canonical form insert verifies
the dedicated persistence-unavailable counter. Layout reads compare the SQL statement and
returned-row counts for forms of different sizes. The public API and Postman collection require
no scenario changes for this internal boundary. Finish with the existing four-worker clean-verify
gate.

### Immutable revision cases (#552)

With the existing offline fake environment, JDK 17 and disposable test MySQL:

```bash
./mvnw test -Dtest=QuizRevisionCasesTest,QuizRevisionCaseServiceTest,QuizRevisionSectionsTest,QuizRevisionStructureServiceTest
./mvnw test -Dtest=QuizRevisionCasesMySqlIntegrationTest,QuizRevisionSectionsMySqlIntegrationTest,QuizRevisionMySqlIntegrationTest,QuizRevisionAuthoringMySqlIntegrationTest,FixedFormMaterializerMySqlIntegrationTest
```

The case suite uses its own generated `revision_cases_<id>` catalog. It first persists real
format-1/2 revisions at V110, then upgrades to V111 without changing those rows or inventing
cases. It asserts exact case/stimulus-reference/member/atomicity round trips, read-only replay,
later revision B with a retained FK reference to A, fresh-transaction/restarted-component reads,
ownership denial, database immutability and invalid/missing/foreign/overlapping membership.
Administrator-created partial rows test corruption refusal separately from real publication.

Write faults occur after real case/member inserts and assert the checkpoint was reached.
Fresh transactions check absence of roots, sections, cases, members and newly inserted question
evidence before a successful retry. A consumer-reference write and subsequent outer failure
prove shared transaction rollback. Concurrent contenders synchronize before the real root
insert, require a complete successful winner and replay it after replacing the components.
RC/RR fixtures compare current shared reads with an older nonlocking snapshot. Actual nested
transaction proxies with TRACE enabled must not expose injected private JDBC diagnostics.

The measured read fixture serializes five parents with one and twelve cases per section:
seven statements per case-bearing batch, with indexed parent lookups; flat/section-only controls
remain three/five. The real existing flat materializer has a successful flat control and must
reject a case-bearing revision without writing a partial form. The case suite passes on both
the CI MySQL 8.4 line and the Compose MySQL 8.0 line. This is JDBC persistence evidence, not JPA association loading or proof of
participant delivery. Stimulus IDs are fixture references; no real content-source writer,
attempt start, section runtime or external provider is simulated as an integrated capability.
The separately owned temporary upgrade catalog exercises atomic refusal of invalid existing
version data and explicit test-fixture correction/Flyway repair before a successful retry;
it does not provide automatic production migration recovery.

Run the complete `verify` gate using the established launcher below before handoff. The new
MySQL suite is registered as a database companion in the existing context manifest.

### Published case text (#969)

With JDK 17, the offline environment and disposable MySQL, run the focused coverage before
the four-worker clean verification gate.

```bash
./mvnw test -Dtest=QuizCaseContentTest,QuizCaseContentMySqlIntegrationTest,QuizRevisionCasesMySqlIntegrationTest
```

The case-content database companion upgrades existing flat and reference-only case revisions
from V149 to V150 in its own catalog. It uses the real structured publisher, owner-scoped
document selection and exact case-content reader for manual and saved-document inputs. It
checks UTF-8 and UTF-16 boundaries, source/revision changes, access denial, replay, reached-write
rollback and successful retry after reconstructing the reader. A source-update test observes
the competing MySQL lock wait before letting publication complete. A separate fixture proves
that concurrent exact requests produce one committed publication and one replay. Independent
quizzes also reach the same first-insert boundary for a stimulus and a question revision.
Matching content lets both quizzes commit. Different text or options leave one complete
publication and no evidence for the conflicting one. Database trace tests verify that
successful section writes hide titles and instructions, and that source-authority failures
hide driver diagnostics before transaction interception.

The read fixture requests two passages from each of two revisions with different total case
counts. It asserts the physical statement count and bytes of returned passage text. A large
document fixture checks projection of only the selected Unicode ranges. The internal contract
has no HTTP or Postman scenario. Participant and author integration remain with the public
contract and conformance issues.

Use real input values and narrow collaborator doubles. A unit test should describe a rule in observable terms, for example:

```java
@Test
void calculateSchedule_whenGradeIsAgain_resetsRepetitionAndUsesMinimumEase() {
    // Given
    // When
    // Then
}
```

- Cover the happy path, validation boundary, and important failure semantics.
- Use parameterized tests for a compact matrix of equivalent rules or boundary values.
- Use builders or small factory methods for readable fixture creation; keep fixtures local unless they are genuinely shared.
- Mock only a real collaborator boundary. Do not invent impossible collaborator output merely to reach defensive code.
- Inject a fixed `Clock` rather than using sleeps or timing-sensitive assertions.

## MVC And API Contract Tests

Use `@WebMvcTest` or standalone MockMvc when testing controller behavior.

- Verify status, response DTO shape, validation errors, and relevant `ProblemDetail` fields.
- Include `.with(csrf())` for state-changing routes when CSRF is enabled for that test path.
- Use `@WithMockUser` or the project security test support for protected endpoints.
- Assert negative authorization paths where applicable: unauthenticated, missing permission, wrong owner, wrong organization, and private resource.
- Mock service interfaces, not their implementations. Controller tests are not service tests.

## Repository And Migration Tests

Use a real test database for custom queries and persistence invariants.

- Assert owner/tenant scoping, pagination ordering, soft-delete filtering, and null behavior.
- Test unique constraints, optimistic locking, and migration-backed invariants when they protect data integrity.
- Test fetch plans where an endpoint needs relationships. Use multiple parent rows and observe generated SQL or assert a bounded query count; the count must not increase linearly with parent count. Avoid claiming that N+1 is fixed from a functional assertion or annotation alone.
- Prefer deterministic fixtures and explicit ordering. Tests must not depend on execution order or left-over data.

The focused contract, fixed-form, and policy-snapshot MySQL suites migrate their owned tables once in `@BeforeAll` and drop them in `@AfterAll`. Before and after each scenario they clear committed rows in foreign-key order, restore legacy fixture markers, and reset fault hooks and SQL counters. Keep foreign keys enabled and preserve the scenarios' real JDBC/JPA transactions; an outer test rollback is not a substitute for this cleanup. Rollback assertions must inspect durable state before cleanup runs.

`QuestionRevisionContractsMigrationMySqlIntegrationTest` owns the scenario that deliberately reapplies a migration. Include it when running the contract suite. Snapshot corruption scenarios restore both the original value and CHECK enforcement in `finally`; cleanup verifies that every migrated CHECK is present with its original enforcement state.

```bash
./mvnw test '-Dtest=QuestionRevisionContracts*MySqlIntegrationTest,FixedFormMySqlIntegrationTest,PolicySnapshotMySqlIntegrationTest'
```

Before task handoff, repeat this N+1 check for every touched JPA-backed list, aggregate, mapper, and serialization path. Record the command/test and result, or state that N+1 is not applicable because no relationship-loading read path changed.

Immutable publication has a pure canonical-content suite and a real MySQL composition suite:

```bash
./mvnw test -Dtest=PublicationContentTest,QuizPublicationMySqlIntegrationTest
```

The MySQL suite uses `TEST_MYSQL_PORT` and optional `TEST_MYSQL_ADMIN_USERNAME` /
`TEST_MYSQL_ADMIN_PASSWORD` to create an exclusive `publication_<id>` catalog, applies the full
Flyway history and drops only that catalog after the class. It stays in the serial DB lane.
Internal authoring, retained-image, publication and fixed-form services are real; only object
storage is fake. Publication SQL faults occur after verified writes and assertions inspect
committed state before cleanup. Query counters include JDBC and JPA calls through full content
serialization and compare multiple questions/images, not just a single-parent fixture.
Its connection default is `REPEATABLE_READ`; a barrier after the receipt read lets the real
question writer commit a new image before publication locks the question. Assertions require
the new content and its exact retained binding to publish together. Source-authority regressions
exercise the real association/removal commands and pre-fix foreign memberships, before/after
library removal, alongside successful own-source and moderation controls. Detaching or
soft-deleting the original quiz must not grant the remaining foreign association publication.
A barrier after locking two different target quizzes reproduces the former shared-question
deadlock; both publications must commit and replay, with intact retained media.
The association regression also measures five versus ten actor roles and revokes source-question
administration while an OSIV role graph remains cached; the subsequent association must fail.
Legacy-confirmation tests exercise actual current permissions, atomic evidence writes, injected
post-write failure, idempotent confirmation, immutable ownership and reuse after library removal.
`QuestionSourceMigrationMySqlIntegrationTest` upgrades a pre-V94 row without inventing its owner
under a schema-scoped migration user without `SUPER`, and verifies the composite foreign-key
immutability constraint. A lone owner value without its authority row must not grant publication.
Import and generation tests cover trusted
new-source attribution and preservation of unknown legacy authority on import updates.

## Integration Tests

Flat attempt delivery has a focused real-MySQL composition suite and separate HTTP/activation checks:

```bash
./mvnw test -Dtest=AttemptDeliveryMySqlIntegrationTest,AttemptFormOpenApiContractTest,AttemptFormActivationTest,AttemptAccessServiceTest,AttemptAccessMySqlIntegrationTest
```

`AttemptDeliveryMySqlIntegrationTest` uses a generated `attempt_delivery_<id>` catalog via
`TEST_MYSQL_PORT` and the same optional administrative credentials as the publication suite.
It migrates the full schema, invokes real publication/binding/start/access/read services and
drops only its own catalog. Object storage is fake. Persisted-state comparisons surround reads
and injected SQL failures; a lock-wait assertion proves that permission revocation waits for
actual content projection. SQL counts cover multiple parents and complete form serialization.
The HTTP suite checks the real security chain; activation tests keep the new route absent by
default. These tests do not claim answer submission, navigation, completion-command or #609
activation conformance.

Canonical participant views (#526) add the following scoped verification:

```bash
./mvnw test -Dtest=ParticipantAttemptViewMySqlIntegrationTest,ParticipantViewLegacyHttpIntegrationTest,ParticipantAttemptViewOpenApiContractTest,ParticipantAttemptViewActivationTest,FamilyContractV1Test,ParticipantFormProjectorTest,AttemptDeliveryMySqlIntegrationTest,AttemptFormOpenApiContractTest,AttemptFormActivationTest
```

The new view suites use generated `attempt_view_<id>` and `legacy_view_<id>` MySQL catalogs
with Flyway and the same `TEST_MYSQL_PORT`/administrative credential convention. They exercise
actual target start/read and legacy writer/mapper/HTTP paths, access revocation, repeatable-read
snapshots older than publication/start, concurrent reads, rollback of a caller write, and
non-enumerating failures. Bounded-query assertions include serialization for three parents at
one and twenty children. `PARTICIPANT-VIEW-MEDIA` explicitly uses persisted canonical fixtures
and typed disclosure/media reader doubles: it proves projection of available/unavailable/restricted
images after service recreation, not completed-review release, a real storage backend, media
start or timing compensation. Full/grouped OpenAPI validates both legacy and target examples;
v1 stays on its legacy reader with the participant-view flag absent, false or true, while v2
requires the flag. Run `./mvnw verify` after these checks for API/family-contract regressions;
real providers remain excluded.

For the #619 compatibility field, run:

```bash
./mvnw test '-Dtest=LegacyCompatibilityTest,ParticipantAttemptViewOpenApiContractTest,ParticipantAttemptViewActivationTest,ParticipantViewLegacyHttpIntegrationTest,ParticipantAttemptViewMySqlIntegrationTest,AttemptSubmissionMySqlIntegrationTest#participantDetails*'
```

The submission fixture uses real voluntary submission and system expiry. Verify the
active, voluntarily submitted and expired detail responses, including an elapsed clock
before the expiry worker commits. The two- and twelve-item forms exercise one indexed
submission lookup per terminal read and the same total statement count. Reads leave the
stored facts intact. Missing or conflicting evidence omits the field, including a submission
with another attempt's policy snapshot or a voluntary reason alongside a real expiry receipt.
The storage-failure test proves that the current request reaches the injected statement exactly
once. A foreign participant receives the standard unavailable response before any submission
lookup. The OpenAPI fixtures cover the optional field in the full and grouped contracts. The
legacy HTTP fixtures preserve the original responses and distinguish `legacy` from
`mixed_authority` without counting unrelated denials. The local Postman profile does not enable
the assessed v2 view or provide a public assessed start fixture. Use the HTTP/MySQL tests for
this gated workflow.

Reserve integration tests for behavior that crosses real boundaries: service transactions, `AFTER_COMMIT` listeners, migration wiring, security configuration, serialization, or asynchronous job orchestration.

The assessed v2 submit acknowledgement (#617) returns `SUBMITTED`, `COMPLETE`, and
`VIEW_ATTEMPT` at the saved submission version. The action describes the terminal state.
The participant view checks current `ATTEMPT_READ` and resource access. The HTTP/MySQL
tests compare the acknowledgement to the authorized view, verify full exact replay through
result release, and cover changed input and revoked permissions. Replay fails with
`500 SUBMISSION_CORRUPT` when the saved receipt or locked lifecycle disagrees with the submission.
The tests cover a reopened lifecycle at the same version, a terminal lifecycle at a different
version, rollback of earlier caller writes, and recovery after restoring the original row.
The grouped OpenAPI schema accepts the original four fields alone and documents the additive fields
in its graded example. Replay reuses the existing lifecycle lock and checks the retained submission
with at most one indexed read.
The default local profile keeps assessed submission gated. Use the existing HTTP/MySQL suites
and `AttemptSubmissionOpenApiTest` and `AttemptSubmissionActivationTest` for this change.

Immutable response acceptance (#543) has a focused suite:

```bash
./mvnw test -Dtest=StableResponseNormalizerTest,ResponseAcceptanceMySqlIntegrationTest,ResponseAcceptanceOpenApiTest,ResponseAcceptanceActivationTest
```

The MySQL class creates an exclusive `attempt_acceptance_<id>` catalog through `TEST_MYSQL_PORT`
and the existing optional administrative credentials, applies all migrations, and drops only
that catalog. Publication, contract binding, start, access, acceptance, lifecycle, trace and
receipt services are real; unexpected object-storage calls fail the fixture. Five families run
with authored and shuffled option order. Independent transactions at READ_COMMITTED require
an actual acceptance winner, one immutable row/event/receipt, and durable replay through recreated
services. RC callers observe the committed lifecycle version; RR callers reject before work. Faults after each real authoritative write and before/after
the actual commit are followed by fresh reads and successful same-command recovery.
Nested question-revision reads also preserve conflict classification: a real two-connection
InnoDB deadlock with an RC command and a READ_COMMITTED or REPEATABLE_READ blocker must return `RETRYABLE`, roll back the
reservation and all target state, and allow the same command to accept once after the competing
transaction releases its locks. Injected 1205/connection-failure controls retain `IN_PROGRESS`/
`UNAVAILABLE`; ordinary delivery keeps its existing `BUSY`/`UNAVAILABLE` read responses.

Negative controls cover current subject/permission/editor/account checks, foreign real form
items, invalid option IDs, stale versions, terminal state and unknown saved contracts. Future
contract fixtures keep foreign keys enabled and consistent; terminal fixtures do not claim the
future #529 writer. Receipt expiry/cleanup must retain the accepted row. HTTP-to-MySQL tests
exercise real acceptance and replay; the separate MVC/OpenAPI suite verifies the security chain,
strict request parsing, error mapping, named five-family schemas, valid examples, one logical
group, API-summary discovery and default-off activation. Unicode tests distinguish character
and UTF-8 byte bounds. SQL counters compare three parents with one versus twenty items,
including real JDBC/JPA readers and complete participant projection.

Run `./mvnw verify` for compatibility after this suite. In particular, retained legacy answer and
practice-feedback behavior, participant view/delivery readers and frozen family scoring remain
covered by their existing suites. These checks do not prove grading/result, terminal submission,
editable finalization, batch acceptance or #609 activation, which retain their separate owners.

Reuse the Spring context within a class when scenario isolation does not require a restart. `QuestionSoftDeleteTest` and `BalanceEndpointIntegrationTest` retain their test-managed rollback and verify fixture removal in `@AfterTransaction`. `AttemptControllerCurrentQuestionIntegrationTest` and `QuizControllerCachingAndRateLimitTest` retain committed fixtures and real request transactions; they physically remove only their own rows after each scenario, with foreign keys enabled. Rate-limit scenarios use a distinct client IP per scenario and keep one IP for every request within the 120/121 boundary check. ETag scenarios retain direct requests without forwarded headers. These classes still close their contexts after the class and run in the serial database lane.

Avoid adding `@Nested` containers beneath a class-level `@DirtiesContext` solely for display grouping: inherited context invalidation can cause a restart after each nested container. Balance endpoint scenarios use grouped display names in one class instead. Do not globally remove `@DirtiesContext` from shared integration bases, since other suites change the shared schema or bean state.

- Keep each scenario narrow and name the cross-layer contract it verifies.
- For asynchronous behavior, invoke a synchronous seam, use a controlled executor, or wait on a deterministic signal. Do not use arbitrary sleeps.
- Verify idempotency, retries, and rollback/partial-failure behavior where the feature uses them.

### Automatic result facts (#603)

```bash
./mvnw test -Dtest=AutomaticResultTest,AutomaticResultMySqlIntegrationTest
./mvnw test -Dtest=AutomaticResultMySqlIntegrationTest -Dresult.test.isolation=TRANSACTION_READ_COMMITTED
```

Use the existing test MySQL configuration (`TEST_MYSQL_PORT` and optional administrative
credentials). The integration suite creates and drops its own `automatic_result_<id>` catalog,
keeps foreign keys enabled and runs actual publication, contract binding, start, response
acceptance and terminal submission before grading. Only external image storage is a fake.
Pool/fixture default is explicitly `REPEATABLE READ`; v2 owners use RC. The second command
covers a READ_COMMITTED pool default. Grading stays independent of suspended caller rollback.

Coverage includes correct/incorrect golden inputs for all five families, MCQ_MULTI all-or-nothing
scoring, unanswered items, HALF_UP normalization and exact pass boundaries, immutable provenance,
author edits, receipt cleanup, missing deployed scorers through the real registry, corrupt scope/
counts/payloads, unsupported stored grading modes, real uniqueness/CHECK/FK constraints, concurrent
successful consumers and restart recovery. Reached-write faults after result, grades, trace and
outbox inserts prove rollback through fresh transactions. A 501-item fixture proves rollback after
the first real 500-grade batch. Lost commit acknowledgements are reconciled with the same retained
submission ID. Query counters compare three parents with five versus twenty-five items for both
creation and replay, including actual JDBC/JPA composition.
The four result/grade/trace/outbox write-fault scenarios explicitly capture `TransactionTemplate`
DEBUG logs, including throwable causes and suppressed exceptions. They require actual rollback
diagnostics and reject a synthetic private driver marker, while retaining reached-write, fresh-read
rollback and successful-retry assertions. Direct trace tests additionally exercise SQL, known-domain
and unexpected-runtime failures with sensitive nested diagnostics in a participating transaction.
Read-fault coverage exercises lifecycle `lock`, policy `readCurrent`, contract `declareScope` and
`resolve`, plus direct accepted-response reads as a protected control. Each point runs SQL codes
`0`, `1213` and `1205`: fifteen scenarios verify sanitized DEBUG diagnostics, preserved failure/
conflict classification, actual rolled-back completion and one successful same-submission retry.
Well-shaped impossible option/gap references fail closed; positive controls use real accepted
empty MCQ_MULTI/ORDERING/FILL_GAP arrays and preserve their zero-credit accepted identity.

No public endpoint, release, notification, scheduler or offline activation is claimed. Run the
full `./mvnw verify` gate for existing API/training/OpenAPI compatibility after focused checks.

### Internal result selection (#550)

```sh
./mvnw -o test '-Dtest=ImmediateResultReleaseMySqlIntegrationTest#resultSelection*+manualReleaseAssignmentReadWithholdsAnExistingPracticePublication+scheduledSavedInstantAndRuleControlRealReleaseAndDisclosureAcrossRestartAndTimezoneChange'
python3 tools/testing/context_benchmark.py verify --workers 4 \
  --output /private/tmp/quizmaker-550-verify-RUN
```

Use JDK 17, the offline configuration and disposable MySQL 8.4. The suite applies
V214 with Flyway and uses real start, submission, grading and release commands for
the initial facts. It reads durable projection state on fresh connections and
checks unreleased scores, a graded zero, exact scope boundaries, completion and
score ties, reversed correction versions, replay conflict and repair of a drifted
current-version entry from immutable history.

The reached-write fault targets the selection version INSERT. Another participant
on the same publication commits while the failed scope remains locked. A separate
race observes an exact retry waiting on the MySQL scope lock and verifies one
committed version. The tests also cover rollback by a participating caller and
both outcomes when the commit acknowledgement is lost. The read-cost assertion
compares one and seven imported attempts and verifies exact import replay without
reading saved form membership. The scope queries use JDBC scalar results. The
logging test reaches the SQL write and replay with Spring SQL parameter tracing
enabled, and checks that actual result IDs, subject IDs and scores are absent.

Risk tests supply the future start owner's policy/consent facts through the typed
internal boundary. The tests exercise a timed start, committed manual release and
the actual selection writes, including late consent after a committed start, consent after
a real answer in the start transaction, exact replay after commit, same-clock 80% → 60% →
40% commitments, cancellation without a grade and restoration of the predecessor's
corrected version. A practice publication later associated with an assignment leaves no
selection writes. The scheduled positive control imports only after the actual worker
commits. Telemetry assertions distinguish applied, stale and replayed versions, score ties,
drift repair versus a clean rebuild, and first-import lag. A JDBC caller rolls back to
two real MySQL savepoints and commits the outer transaction. The test verifies that
imports and telemetry before the rollback boundary survive, while rolled-back imports,
replays, and lag measurements are discarded. An exact retry then records one import
and one lag measurement. Participant risk-mode activation, manual grading correction
wiring, and selection consumers for certificates and notifications retain separate
integration gates. The internal selection tests use the service boundary.

## Separate attempt API versions (#904)

The legacy `AttemptController` owns `/api/v1/attempts` regardless of target flags.
`ParticipantAttemptViewController`, form, response, submission, navigation and draft
controllers own `/api/v2/attempts` and retain their existing feature gates. The public
v2 start belongs to #609 and is not introduced here. The integrated #629 batch uses
`POST /api/v2/attempts/{attemptId}/responses/batch` behind its independent gate.

Verify both full and grouped OpenAPI: legacy responses are `AttemptDetailsDto` or
`AttemptReviewDto`; target views are `ParticipantAttemptView`. `attempts` and `attempts-v2`
are disjoint groups, both listed by `/api/v1/api-summary`. HTTP version 2 is independent
of persisted schema version 1. Include flags never expand target disclosure.

```bash
./mvnw test -Dtest=ParticipantAttemptViewActivationTest,ParticipantAttemptViewOpenApiContractTest,AttemptFormOpenApiContractTest,ResponseAcceptanceOpenApiTest,AttemptSubmissionOpenApiTest,NavigationOpenApiTest,DraftCommandOpenApiTest,ApiDocumentationTest,ApiDocumentationServiceTest
./mvnw test -Dtest=ParticipantViewLegacyHttpIntegrationTest,ParticipantAttemptViewMySqlIntegrationTest,AttemptDeliveryMySqlIntegrationTest,ResponseAcceptanceMySqlIntegrationTest,AttemptSubmissionMySqlIntegrationTest,NavigationMySqlIntegrationTest,DraftCommandMySqlIntegrationTest,ImmediateResultReleaseMySqlIntegrationTest
```

Keep the real legacy all-family/mode/read/review fixtures and their SQL bounds. The target
fixtures retain concurrent access, revocation, rollback, restart and released content checks.
Target transaction composition now follows #905: reject incompatible old RR before work and
verify participating rollback under RC. Legacy RR fixtures remain unchanged. Reject legacy IDs
at v2 without fallback, and prove v1 still returns its own successful envelopes with target enabled.
Wrong-version detail/review/answer-key failures must mark a compatible joined caller transaction
rollback-only even when caught; check the rollback of an unrelated caller write under RC.
Scoped tests precede full `verify`; the isolated context worker launcher and post-merge
verification remain unchanged.

The checked frontend attempt endpoints still use legacy start/answers/complete and
v1 reads. On 13 November 2026 the owner confirmed that no clients/environments consume
the target v1 routes, so #904 introduces no temporary aliases. A future v2 frontend must
retain each attempt's engine/version and must not retry a failed v2 command through v1.

## Question-contract lock intent (#906 phase A)

Use the default `QuestionRevisionContractService.declareScope(owner, revisions)` for READ.
Any composition that will bind must pass `ContractScopeIntent.WRITE` on its first declaration,
before resolving a subset. A read-write transaction is not evidence of binding intent.
Tests deliberately blocking participants behind a binder must declare WRITE explicitly.
Do not silently replace a binding race with concurrent shared reads.

`ResponseAcceptanceMySqlIntegrationTest` holds a real answer transaction open while a different
authorized user answers, reads a form, or starts on the **same** revision. These fixtures set and
assert actual RC on their own connections; no application default is changed. The start fixture
has no pre-existing active attempt for the second user. Require the second operation to commit
before releasing the first and inspect durable data from a fresh transaction. The held reader's
question-record locks are inspected through `ENGINE_TRANSACTION_ID` and `innodb_trx`, not the
lock structure creator's `THREAD_ID`. Current eligibility is owner/full editor, not general students.

`QuestionRevisionContractsMySqlIntegrationTest` keeps the JDBC/JPA and RC/RR matrices for
canonical order, exact bindings, owner scope, retries and rollback. It additionally rejects
READ-to-WRITE upgrades/direct bind, including empty revisions, and proves that savepoints cannot
erase the terminal violation and REQUIRES_NEW restores the outer READ intent. A binder still
waits for an active shared reader. Existing bounded metadata/query and multi-parent response
tests remain; identical query shapes select the same columns in the same batch sizes.

The current v2 view/start timing regression uses RC, with read-only/read-write and timed/untimed
variants. The view must project while start is paused with shared question locks; start must
commit while the completed view transaction is still open. Unsupported outer isolation is
rejected at the #905 boundary. Do not restore the obsolete successful v2 RR variants; retain
RR cases for the separate canonical binding and legacy contracts.
Form replay tests synchronize at the unique form-root insert, where contenders now serialize,
instead of expecting participant question scopes to take an exclusive lock.

```bash
./mvnw test -Dtest=QuestionRevisionContractServiceTest,QuestionRevisionContractsMySqlIntegrationTest,QuestionRevisionContractsMigrationMySqlIntegrationTest,PublishedFamilyContractsMySqlIntegrationTest,ResponseAcceptanceMySqlIntegrationTest,AttemptStartMySqlIntegrationTest,FixedFormMaterializerMySqlIntegrationTest,FormOptionOrderMySqlIntegrationTest,ParticipantAttemptViewMySqlIntegrationTest
```

Run full `./mvnw verify` after the scoped suites; keep post-merge verification. Phase A is not
an RR gap-lock fix. #905 narrows target composition to RC with explicit rejection tests;
phase B supplies the immutable-content query simplification below. Legacy RR remains unchanged.

## Immutable RC reads (#906 phase B)

Form/option creation and materialization own or join writable RC. The three focused form suites
retain same-ID winner/conflict, empty forms, reached-write failures, outer JDBC/JPA rollback,
restart and owner-scope checks. Successful old-RR write composition is replaced by early refusal
for DEFAULT-on-RR, RR, RU, SERIALIZABLE and read-only writes. Do not weaken barriers or remove
business variants when updating the isolation dimension. #598 binding/publication storage keeps
its independent canonical-scope and RR tests.

The response suite holds Anna's real response transaction open while Boris's **standalone**
answer/form/start completes on the same revision, letting #905 choose RC on the actual default
connection. Additional real aggregate writers use adjacent form/revision/item UUIDs. Fresh reads
prove their commit before releasing Anna. The empty-form concurrency fixture keeps child tables
empty, without artificial gap anchors. Run the independence methods separately on dedicated
MySQL 8.0 and 8.4 servers with RR and RC defaults; never change GLOBAL isolation in a shared worker.

Inspect record locks through `ENGINE_TRANSACTION_ID` joined to `innodb_trx`, not the creator's
`THREAD_ID`. Before the change, a five-family answer held 44 record locks on form-item/order/option
and question-option tables. Afterward only the two exact item locks required by trace/response
FKs remain. This is a lock-footprint measurement, not proof of zero contention elsewhere.
Authorization, lifecycle, same-key receipt and canonical binding locks are expected.

`immutableReadCostRemainsBatchedAndRecordsRowsAndBytes` records SELECT counts plus server-side
`SUM_ROWS_SENT` statement-summary and `Bytes_sent` deltas from the command's connection (observed on a separate admin
connection, with no payload logging). On local MySQL 8.4.11, one answer with 1/20 MCQ items
used 36/36 application SELECTs, returned 40/249 rows and sent 33,606/51,770 bytes. These are
fixture measurements, not production capacity estimates. Keep multi-parent bounded-query tests for form/order,
revision, delivery/view, navigation and draft reads. Content volume still grows with quiz size;
this change removes lock clauses, not whole-quiz loading or duplicated authorization.

```bash
./mvnw test -Dtest=FixedFormMySqlIntegrationTest,FormOptionOrderMySqlIntegrationTest,FixedFormMaterializerMySqlIntegrationTest,ResponseAcceptanceMySqlIntegrationTest
./mvnw test -Dtest=QuestionRevisionContractsMySqlIntegrationTest,PublishedFamilyContractsMySqlIntegrationTest,QuizPublicationMySqlIntegrationTest,QuizRevisionMySqlIntegrationTest,QuizRevisionSectionsMySqlIntegrationTest,QuizRevisionCasesMySqlIntegrationTest
./mvnw test -Dtest=AttemptStartMySqlIntegrationTest,AttemptDeliveryMySqlIntegrationTest,ParticipantAttemptViewMySqlIntegrationTest,DraftCommandMySqlIntegrationTest,NavigationMySqlIntegrationTest,AttemptSubmissionMySqlIntegrationTest,AutomaticResultMySqlIntegrationTest,ImmediateResultReleaseMySqlIntegrationTest
./mvnw verify
```

Corrupt/incomplete/mixed content must fail closed. Author edits/new publication must leave old
form content unchanged, and reached failures must roll back form/order/response/trace/receipt
writes. Repository errors must be sanitized before their transaction interceptor logs them,
including the ordinary read entry points. Full verify and post-merge CI/CD gates remain required.

## External Systems And AI

Automated tests must never call real OpenAI, Stripe, email, storage, transcription, or other paid/remote services.

- Define project-owned ports/interfaces around providers.
- Use fakes or stubs that model valid provider responses and meaningful failures.
- Mark deliberate human-run provider smoke tests with `@RealProviderTest`; do not rely on filenames, environment-variable assumptions, or conditional skips to keep them out of default verification.
- Validate AI payloads at the structured-client or parser boundary.
- Test the application service only with collaborator output that the real collaborator can validly produce.
- Treat prompts, schemas, examples, and backward-compatible payload variants as contract assets; test them directly when they matter to generation.

## OpenAPI, Compatibility, And Security

For a changed public contract, add focused tests for:

- the endpoint's OpenAPI group and `/api/v1/api-summary` discovery;
- named request/response schemas, examples, enums, and expected RFC 7807 errors;
- request validation and authentication/permission behavior;
- old payloads or persisted data that must remain supported;
- the changed payload or response fields that the frontend relies on.

## Naming And Structure

Use names that identify the use case and observable outcome:

```text
methodOrRoute_whenCondition_thenExpectedOutcome
```

Examples:

```text
createQuiz_whenTitleIsBlank_thenReturnsBadRequest
parseFillGap_whenOptionsAreMissing_thenPreservesLegacyTypingMode
findDueEntries_whenEntryBelongsToAnotherUser_thenDoesNotReturnIt
```

Use Given/When/Then sections where they make a test easier to read. One test may have several assertions when they prove the same outcome.

## Commands

Use JDK 17 and run Maven commands from the repository root.

### Local feedback loop

Run the narrowest relevant tests while implementing a change:

```bash
./mvnw test -Dtest=PolicySnapshotTest
./mvnw test -Dtest=PolicySnapshotTest,PolicySnapshotMySqlIntegrationTest
```

Choose tests by changed behavior and affected callers. Changes to shared
security, transactions, configuration or migrations require broader checks
than changes confined to one feature.

Do not run `clean` after every small edit. Use it for final clean verification
or when stale compiled/generated classes are suspected. A focused run is not
a full-suite verification.

### Full verification

Run full verification on the completed change:

```bash
./mvnw clean verify
git diff --check
```

CI runs the complete offline `clean verify` gate for code changes in pull
requests and pushes to `master`/`main`, and for manual runs. The same
documentation allowlist applies to pull requests and pushes.

### Timing diagnostics

To generate a local timing summary, preserve Maven's failure status through
the logging pipeline:

```bash
set -o pipefail
./mvnw -B -Dorg.slf4j.simpleLogger.showDateTime=true clean verify \
  2>&1 | tee /tmp/quizmaker-verify.log
```

Then render the summary:

```bash
python3 -B .github/scripts/summarize_tests.py /tmp/quizmaker-verify.log
```

Every non-cancelled full CI run publishes the summary to Actions, including
available timings after failure. The summary shows elapsed time by Surefire lane
and the 20 slowest classes or containers. Overlapping durations cannot be added
to obtain elapsed time. Maven's exit status determines verification success.
Incomplete windows and absent lanes provide no evidence of success.

The start, exam, certificate, response, submission and immediate release suites
also measure completed method windows with `DatabaseTestTiming`. Setup and
cleanup surround the test body. The fixture column is a subset of body time
spent in marked builders such as bank creation, exam submission or restoration
of a certificate. Nested builders count once. Class startup and shutdown are
included only in Surefire's class time. Detailed JVM sampling is optional.
The summary adds no artifact.

#### Single-runner comparison (#1159)

Run this locally before and after a change with the same JDK, four isolated
MySQL workers and a fresh output path each time.

```bash
out=$(mktemp -d)/benchmark
python3 -B tools/testing/context_benchmark.py verify --workers 4 --output "$out"
python3 -B .github/scripts/summarize_tests.py "$out/verify/maven.log"
```

Compare `test_seconds`, `total_seconds`, production `bytecode`, the multiset of
test cases and merged JaCoCo lines and branches in each `verify/result.json`.
For a baseline before #1159, map the methods from both formal exam suites
and `CertificateLifecycleMySqlIntegrationTest` to their original
`AttemptStartMySqlIntegrationTest` class. Keep parameterized invocations separate.
Compare time for the same cases and report full wall time separately.

The suites use separate catalogs. Bank builders persist all drafts for
a quiz together before publication. Formal exams still submit 20 real answers
and 19 navigation commands. The full retake test checks every delivered item
against the cursor returned by navigation. For correction scenarios the first
case of each kind creates a real released result with either one attempt, a
normal retake or a risk retake. Subsequent cases restore those committed rows
in a transaction after cleanup. Restores keep foreign keys and triggers active.
Copies live only in that suite's disposable catalog. The template covers issued
exam data only. Historical schema upgrades still exercise the actual migrations.

Before integrating #1160, on one local machine with JDK 17 and MySQL 8.4.13, the full four-worker
benchmark took 1,510.86 s at `5e321be3` and 1,416.49 s after #1159. An
intermediate run before the deterministic dispatcher test took 1,410.75 s.
The same 49 certificate cases went from 268.84 s to 51.49 s of method time.
Each of the three catalogs still applied 234 migrations in 11–12 s. The
benchmark includes database setup and verification but excludes the separate
packaged Flyway check. GitHub runner timings may differ.

The final run retained all 13,808 earlier invocations and added three. With
identical application bytecode, merged JaCoCo covered 64,406 lines and 33,775
branches, up from 64,398 and 33,774. No previously covered line lost covered
instructions or branches. Scheduled work can vary between runs, so compare
the per-line counts as well as the totals.

The table compares saved measurements for the sources in `e0996ed0` with
new runs at `fe6f01c8` on the same machine, JDK, MySQL image and worker count.
The hybrid profile uses `--mysql-storage hybrid`. Each column represents
one full run. Small differences in total time may reflect run-to-run variation.

| Elapsed seconds | #1160 disk | #1159 disk | #1160 hybrid | #1159 hybrid |
| --- | ---: | ---: | ---: | ---: |
| First start-suite launch to last finish | 394.20 | 210.83 | 325.51 | 198.62 |
| Four context workers | 1,046.68 | 1,031.42 | 870.50 | 847.00 |
| Maven clean verify | 1,284.22 | 1,273.73 | 1,109.65 | 1,081.63 |
| Total including database setup and evidence checks | 1,294.48 | 1,284.32 | 1,120.34 | 1,092.97 |

The first row uses Maven timestamps for the same 367 invocations, split into
269 general start, 45 formal exam and 53 certificate cases. Three workers
ran these classes concurrently. Two additional catalogs needed migrations
and other classes continued to run after all three finished. The reduction
in elapsed time for the group therefore only partly carries over to the full run.

For the inventory comparison, ignore the removed `TestInfo` parameter in the
two restore controls. The earlier #1159 single-exam correction check is the
`SINGLE` invocation of the parameterized #1160 control. Both runs passed
13,830 cases, including all 13,827 from #1160 plus the dispatch, timing
and existing billing pack checks. The parser test now signals a late worker
exit only after the background reaper has entered its wait.

Application bytecode matched. Neither run lost covered instructions or
branches on any line relative to either original branch. Both covered
64,426 lines and 406,749 instructions. Disk covered 33,783 branches.
Hybrid also observed cancellation while handling a chunk failure in
`AiQuizGenerationServiceImpl`, bringing that run to 33,784 branches.

SQL and bind-value logging are quiet by default. Enable SQL logging only for
a focused diagnostic run:

```bash
./mvnw test -Dtest=UserRepositoryTest \
  -Dlogging.level.org.hibernate.SQL=DEBUG
```

In CI, a new run for the same PR cancels its outdated run. Push-triggered
verification runs have independent concurrency keys and are not cancelled
by this PR optimization.

### Manual provider smoke tests

Run the Maven command from the repository root. Use the live-provider profile only for a deliberate, owner-run smoke test after securely configuring test-mode provider credentials:

```bash
./mvnw -Plive-provider-tests test -Dtest=RealAiQuizGenerationIntegrationTest
./mvnw -Plive-provider-tests test -Dtest=RealStripeApiIntegrationTest
./mvnw -Plive-provider-tests test -Dtest=RealAwsSesE2ETest
```

Never use production Stripe credentials, production OpenAI data, or a production database for these smoke tests. Without `-Plive-provider-tests`, provider suites must be excluded rather than reported as skipped.

Report what ran, what did not run, and any residual risk. A passing test that asserts the wrong thing is not useful coverage.

### Atomic canonical-start allowance (#549)

With JDK 17 and the existing local test MySQL configuration, run:

```bash
./mvnw test -Dtest=AttemptLimitContractTest,AttemptStartMySqlIntegrationTest,AttemptSubmissionMySqlIntegrationTest
```

The start suite uses its exclusive generated catalog and actual canonical publication, receipt,
form, policy, subject, lifecycle, trace and allowance writers. It checks identical/different-key
races at RC, unsupported caller isolation rejection, terminal counting, immutable limits, exact cooldown,
real InnoDB lock timeout, classified storage faults, reached-write rollback, restart/commit
reconciliation and receipt-cleanup independence. The submission suite composes the real #529
submission command with the gate: terminal submission permits a subsequent unlimited/remaining
start, while an exhausted finite allowance remains exhausted. Start-only terminal fixtures use
the real lifecycle writer and do not claim full submission integration on their own.

The V103 SQL fixture recreates only the new tables in its exclusive test catalog after producing
real canonical roots, then proves exact pre-extension binding migration. An unclassified root is
separately denied without inventing publication-version history. Entry-reader doubles supply
versioned permitted/closed/unknown facts only, with a successful real-start control. They do not
prove #836 examination finality or #534 formal assignment behavior.

Existing multi-parent start fixtures measure SQL SELECT counts for 5/10/20-item banks and retained
receipt replay, including new bulk allowance reads; counts must remain constant. Separate races
require two distinct publication guards to be reached together and both starts to commit, with
and without prior history. Historical 1/3/5-start fixtures independently measure bounded bulk
reads. RC fixtures verify current terminal/count evidence after intervening commits.

`AttemptLimitContractTest` plus existing policy golden fixtures check the original unlimited
canonical bytes/hash, exact finite/duration round trips and forbidden participant overrides.
The allowance review regressions also cover empty and partially missing directories with real
retained bindings/lifecycle, finite and unlimited policies, and commits newer than an earlier
RC read. Old-RR callers fail before work. A cardinality mismatch must return ELIGIBILITY_UNAVAILABLE
without a second committed attempt or automatic repair. Restoring the fixture's directory must
restore ordinary active/limit denial or permit a genuinely eligible unlimited start.

TRACE capture targets the actual TransactionInterceptor logger. Faults at scope creation,
history reads, binding insert, directory update and the authoritative census include private
markers in the SQL exception/cause/suppressed/next-exception chain. Tests require a reached fault,
safe timeout/deadlock/storage classification, no marker in transaction messages/throwables,
fresh-transaction rollback assertions and successful retry. A plain unit test separately proves
that removing the repository's transactional proxy cannot permit autonomous JDBC access.

No public canonical-start endpoint is added; the full verification suite retains legacy HTTP,
participant-view, security and OpenAPI compatibility coverage. Run `./mvnw verify` before handoff.

### Formal assignment admission (#1070)

With JDK 17, the offline test environment and a disposable MySQL instance, run:

```bash
./mvnw test '-Dtest=RetakeEligibilityTest,ResolvedAttemptPolicyTest,AssignmentPublicationMySqlIntegrationTest,AttemptStartMySqlIntegrationTest#formal*,FormalExamCertificateMySqlIntegrationTest#formal*,FormalExamOpportunityMySqlIntegrationTest#formal*'
```

The start suite publishes a real formal exam over forty bound questions. It
verifies the 20 saved items, initial cursor, timer and exact publication on
replay. The multi-attempt scenario uses real submission at 14:00 UTC, then
checks the last allowance at 14:59:59 and 15:00 across publications. Held InnoDB
locks expose both publication-race orders, distinct and identical last-attempt
requests, and an independent learner who commits while the first start is
still open. Fault cases inspect fresh committed state after a reached binding
write and recover both possible outcomes of a lost commit acknowledgement.
The history probe analyzes the actual application SQL against multiple learners
and different counts of committed starts. The publication suite covers the
separately written adjustment marker. Run the complete four-worker clean
verification on the final source inputs.

### Exam accommodation grant commands (#563)

`ASSIGNMENT_MANAGE_ACCOMMODATIONS` must be resolved by the installation's scoped
assignment authority. Both `quizmaker.assignments.drafts-enabled` and
`quizmaker.assignments.accommodation-grants-enabled` are required for the
`accommodations` HTTP group. An enabled test installation uses a fixture
authority bound to the exam and its roster.

Create binds the current published assignment and exact quiz revision to the
eligible learner. Supersede and revoke address the same grant and expect its
current version. `GRANTED` is the recorded state. The effective interval starts
inclusively and ends exclusively. A new interval must overlap the published
exam window, including any configured opening and current authoritative close.
An interval expiring at or before opening returns `422`. A revocation can
preserve the history of a previous publication. The response acknowledges one
committed version. An exact retry returns that version after current permission
and membership checks.

The writer locks the same assignment and learner guard as formal admission.
Reading the committed grants and applying them to a new start belongs to #565.
Grant metadata retains its assignment and publication binding for the A31
retention executor in #1050. HTTP queries and access auditing belong to #640.

Run against disposable MySQL with JDK 17 and the offline test configuration.

```sh
./mvnw -o test '-Dtest=QuizPublicationHttpMySqlIntegrationTest#accommodationCommands*,AccommodationOverlayResolverTest'
```

The HTTP suite checks applied and replayed command versions, missing authority,
loss of membership, strict input, and the grouped OpenAPI contract. A fault
after the grant and audit writes proves that both roll back and the original
key can be retried. The race waits for two connections at the real learner
guard while a grant for a different learner commits. The stale replacement
returns a conflict and the exact revocation replay returns the winning receipt.
The opening-window regression checks both sides of the exclusive expiry
boundary and confirms that an invalid replacement preserves the preceding
version and has no audit effect. Successful, conflicting and invalid-token
requests exercise a real grant ID while MVC DEBUG and TRACE and JWT WARN are
enabled.

### Restricted accommodation reads (#640)

Use the disposable MySQL configuration with JDK 17. The HTTP fixture publishes
a formal exam, uses the #563 commands and supplies an installation-specific
authority. Check the API summary, the full contract and the `accommodations`
group for both reads. The `assignments` group excludes these routes.

```sh
./mvnw -o test '-Dtest=QuizPublicationHttpMySqlIntegrationTest#accommodation*,ExecutionAuditMySqlIntegrationTest,AttemptStartMySqlIntegrationTest#accommodation*'
```

The HTTP cases compare exact response fields and exercise replacement,
revocation, filter and cursor validation, privacy in diagnostics, wrong
scope, membership loss and permission removal. A second MySQL connection
measures the request's SQL statement count with one and three learners.
The repository regression populates two assignments with 8,192 total versions.
It measures the change in `SUM_ROWS_EXAMINED` for the reading connection
across the first page, a continuation and a selective learner filter.
It also republishes the assignment and measures `Handler_read_next` for
an empty publication and a single new grant against 4,096 historical
versions. This counter includes index advances that the publication
filter can hide from `SUM_ROWS_EXAMINED`. V224 supplies the publication range.
The bounds include version validation. They detect full scans even when the
statement count is constant. The race verifies that the selected learner's
membership update waits for the audit commit while another learner's update
in the same assignment commits independently.
An injected fault after evidence and delivery insertion checks
rollback on both access and denial. A version gap withholds the entire
response. The audit suite checks that a denial cannot authorize a view
and can be read and exported through the existing worker.

### Accommodation timing at formal start (#565)

Use the internal authenticated D38 rostered start. An accommodation offer
contains the nominal duration, actual available time, deadline and warnings.
It does not reserve a seat or an attempt. The reference binds the exact
assignment, publication, participant, command key and nominal timing. A changed
duration produces a fresh offer. Declining discards the reference. Clock
progress under the same absolute close does not invalidate it. An exact
committed replay returns the original timing under current start authority,
including while new starts are paused.

```sh
./mvnw -o test '-Dtest=AccommodationOverlayResolverTest,CanonicalPolicyFormatTest,AttemptStartMySqlIntegrationTest#accommodation*'
```

The unit fixtures cover the rounding and exact validity boundaries. MySQL
fixtures use the real grant writer and start transaction for tied maximum
grants, two learners, bounded scoped SQL, an expired or revoked increase,
the remaining lower increase, a second timing change and a closed exam.
Controlled lock waits prove both start/revocation orders and concurrent
confirmation. A fresh read checks rollback after timing and grant evidence
were written, and a failed grant read cannot fall back to ordinary timing.
Clock changes immediately before lifecycle initialization prove that closing
or grant expiry during form preparation leaves no start effects. An unchanged
duration uses the fresh start time and current tied-winner provenance.
Corruption fixtures cover a version gap, a supersession after revocation, and
a revocation that changes terms. Both preview and start reject those chains.
The D38 tests and existing local Postman scenario cover the existing HTTP
contract. #712 owns public conformance.

### Exam timing HTTP and support inspection (#641)

Use JDK 17 and disposable MySQL in the offline test environment.

```sh
./mvnw -o test '-Dtest=AttemptStartMySqlIntegrationTest#accommodation*,ExecutionAuditMySqlIntegrationTest#accommodation*,FormalExamStartActivationTest,ResponseAcceptanceOpenApiTest,ParticipantAttemptViewOpenApiContractTest,AccommodationOverlayResolverTest,CanonicalPolicyFormatTest'
python3 -B tools/agent/verify.py verify
```

The MVC and OpenAPI tests check opt-in, one logical group, named schemas,
strict inputs, authentication, DTO allowlists and redaction in MVC diagnostics.
The MySQL tests use committed grant changes, the real start and participant
services, a scoped installation permission fixture and the local audit outbox.
They check the 45-minute maximum, the 25-minute cap and subsecond passage,
reconfirmation without spending an attempt, exact replay during a pause,
wrong participant or organization, concurrent permission revocation and an
audit write failure. A caller cannot read before its own audit commit.
Unsupported versions, inconsistent hashes and missing capture links withhold
support data. Independent participant timing survives grant metadata retirement.

Participant resume reads the existing verified snapshot. Inspection uses
JDBC and one join for original grant versions. Two attempts with one and
four tied winners must have the same total SELECT count. The existing local
D38 Postman scenario exercises ordinary start, restart and recovery. For the
opt-in contract, compare the local `attempts-v2` discovery document with
preview, confirmation, resume and a denied inspection on the same build.

### Extra time on an authenticated D38 exam (#712)

Use JDK 17, an isolated MySQL 8.4.13 instance and the offline test
environment. Run the focused checks, the complete verification gate and
the [two local recovery folders](../postman/README.md#formal-exam-extra-time-712).

```sh
./mvnw -o test '-Dtest=QuizPublicationHttpMySqlIntegrationTest#accommodation*+formalD38*,AttemptStartMySqlIntegrationTest#accommodation*,ExecutionAuditMySqlIntegrationTest#accommodation*,AccommodationOverlayResolverTest,CanonicalPolicyFormatTest,FormalExamStartActivationTest,ResponseAcceptanceOpenApiTest,ParticipantAttemptViewOpenApiContractTest,LegacyCompatibilityHttpIntegrationTest'
python3 -B tools/agent/verify.py verify
python3 -B postman/fixtures/suite.py recovery --folder 60 --folder 69
```

`QuizPublicationHttpMySqlIntegrationTest#accommodationD38*` uses the same
HTTP clients, real publication, injected clock, navigation and submission
checks as the independently runnable #668 baseline. A second deterministic
bank avoids sharing immutable IDs between tests. The installation fixture
locks scoped access rows in MySQL. Production services own all grant,
attempt, release and audit writes.

| #677 scenario | Evidence |
| --- | --- |
| 01 | The +25% and +50% learner has one captured +50% version. An ordinary peer on the same revision expires at minute 30. The first learner completes 20 questions across five families after that boundary. Compare the two saved policies outside timing. Before close, a fresh ordinary start and a second tab's pending offer both return `409 START_LIMIT_EXHAUSTED` after submission. Neither creates another attempt, receipt or seat. The scheduled worker releases only 14/20 and pass at the original close. |
| 02 | Preview shows 1,500 available seconds and a warning. Starting 250 ms later leaves 1,499.75 seconds. The expiry worker waits until the exact close and replays the original acknowledgement. |
| 03 | `AccommodationOverlayResolverTest` rounds fractional nominal products upward once. D38 fixes the base at 1,800 seconds, so every supported percentage yields a whole nominal second. `AttemptStartMySqlIntegrationTest` loses acknowledgement after commit, revokes the grant and recovers the original 45-minute start after restart. |
| 04 | The start suite observes both revocation lock orders, concurrent confirmation, rollback after writes and an unavailable grant source. HTTP checks separate participant, manager and support access, including a wrong organization, durable audit and redacted diagnostics. Compare SQL counts across multiple grants and learners in the read and inspection suites. |
| 05 | Revoke before expiry or reach expiry exactly. Discard one revised offer and confirm another. Verify zero admissions before consent and one seat, receipt, form and binding after retry. |
| 06 | Removing +50% leaves 2,250 seconds. Losing +25% then requires another confirmation. Removing roster access or reaching close prevents admission. |

The HTTP checks exercise bounded start outcomes and private responses.
Run the full and grouped OpenAPI assertions, API summary checks and legacy
compatibility suite together. The optional participant timing field is absent
for ordinary attempts. These are server contract checks for web and mobile.
Client UI behavior and production activation require separate evidence.
See the [operational checks](runbooks/attempt-expiry.md#exam-extra-time-712).

### Accommodation retirement and restore (#1050)

Use JDK 17, the offline test environment and disposable MySQL 8.4.13.
Run the focused cases, the complete verification gate, then the existing
[local recovery folders](../postman/README.md#formal-exam-extra-time-712)
with the verified JAR.

```sh
./mvnw -o test '-Dtest=AccommodationRecoveryGuardTest,QuizPublicationHttpMySqlIntegrationTest#accommodation*+formalD38*,AttemptStartMySqlIntegrationTest#accommodation*,ExecutionAuditMySqlIntegrationTest#accommodation*,AccommodationOverlayResolverTest,CanonicalPolicyFormatTest,FormalExamStartActivationTest,ResponseAcceptanceOpenApiTest,ParticipantAttemptViewOpenApiContractTest,LegacyCompatibilityHttpIntegrationTest'
python3 -B tools/agent/verify.py verify
python3 -B postman/fixtures/suite.py recovery --folder 60 --folder 69
```

The `accommodationRetention*` tests use the real grant commands and an
installation fixture for scoped decisions. Compare one and three learners
using MySQL statement counts on the same request connection. Page by grant
ID. Exercise an extended second assignment, the microsecond before cutoff,
the exact boundary, overlapping holds, a preservation conflict, changed
protection and an unsupported policy. Only the independent clear chain
is removed. Observe an actual wait on `assignment_publication_heads` while
a replacement is uncommitted and confirm another assignment can progress.
Commit a revocation between the two preview queries. Check that only the
changed grant is pending, the other grant can be removed immediately and
the next preview returns the committed version for removal.
Fail after the receipt and required audit writes, check rollback from a
fresh transaction and retry after losing the commit acknowledgement.

The D38 case snapshots grant versions and links before revocation. It
compares a changed link with the original preview, retires the two chains,
archives committed receipts in another catalog and restores the older rows.
A fresh service reads the archive. Verify rollback at a replay write,
duplicate replay, the original Q65 deadline, an incomplete final inventory
and a mismatched snapshot. A separate pending restore with zero journal
entries denies grant command replay, preview and a fresh start without
spending a seat. Check the 45-minute timing and 14/20 result through the
participant route after recovery. Grant inspection cannot recreate the
removed evidence.

For a grant with no attempt links, substitute another learner on the same
roster or modify the first command receipt behind a later version. Both
restores must leave the rows intact, with no retirement receipt or checkpoint
and no access. An older link-only checkpoint cannot open a restore.

Exercise a mixed inventory using a snapshot taken before a revocation.
Archive the committed versions, links and removal separately. Replay the
eligible removal and check that a missing revocation or changed link keeps
access closed. After restoring the exact retained evidence, verify through
HTTP that the removed grant is absent, the held attempt retains 45 minutes
and the revoked learner starts with the ordinary 30 minutes.

The local archive proves replay behavior. Before managed activation, verify
independent durability, complete current grant and revocation coverage,
installation authority and backup expiry separately. See the
[operating boundaries](architecture/policy-driven-quiz-execution.md#accommodation-retirement-and-restore-1050).

### Formal exam attempt adjustments (#1071)

Use JDK 17, disposable MySQL and the offline test environment.

```sh
./mvnw -o test '-Dtest=RetakeEligibilityTest,RetakeEligibilityBoundaryTest,RetakeEligibilityServiceTest,QuizPublicationHttpMySqlIntegrationTest#formalAttemptAdjustment*'
python3 tools/testing/context_benchmark.py verify --workers 4 \
  --output /private/tmp/quizmaker-1071-verify-RUN
```

The HTTP scenarios use real assignment publication, committed starts and the
production allowance reader. A grant of one and a verified restoration each affect
the selected learner once. The replay compares the original HTTP acknowledgement
and rejects changed input, an unrelated start, and lost manager authority. An
injected audit failure sees the adjustment before failing and a separate observer
checks rollback. A concurrent start waits on the learner guard while an independent
learner on the same examination commits. A grant before any start fixes the base
policy, and the resulting credit survives a compatible republication.

The review regressions start with an exhausted learner and assert two actual
lock waiters. After the restoration commits, exactly one contender starts.
When audit failure rolls it back, both are denied and the original command
can be retried. An independent learner starts on the same exam before the
restoration transaction closes. A separate test sees a provisional start
inside its caller transaction and verifies from an independent connection
that restoration cannot credit it. The fixture also verifies an authorized
platform operator can restore without a grant and records bounded outcome
metrics for apply, replay, rejection and rollback.

`AssignmentSchemaMySqlIntegrationTest#formalCommandMigrationsKeepExistingReceiptsAndAcceptPriorWriters`
upgrades a V212 receipt and inserts through the previous writer on V213.
The HTTP regression first proves deletion is blocked, then simulates a missing
detail row in its disposable catalog. Replay, a fresh grant and a fresh start
fail closed while the command key and single audit fact survive.

The [local Postman scenario](../postman/README.md#formal-exam-attempt-adjustments-1071)
verifies documented HTTP behavior against the verified JAR, with an isolated
catalog and a fixture-only scoped authority.

### Formal exam deadline extensions (#1068)

Use JDK 17, the offline environment and disposable MySQL.

```sh
./mvnw -o test '-Dtest=QuizPublicationHttpMySqlIntegrationTest#formalDeadlineExtension*+formalPersonalDeadlineExtension*+formalD38ThroughHttp*'
python3 tools/testing/context_benchmark.py verify --workers 4 \
  --output /private/tmp/quizmaker-1068-verify-RUN
```

The HTTP/MySQL scenario checks that two active attempts keep their original
timing snapshots and use the new effective deadline only after explicit
inclusion. It retries an audit failure with the same command key and body.
The scheduled result already has committed work before the extension. The
old schedule produces a deferral and the worker releases at the new boundary.
The personal extension checks the independent exam cap and the dedicated
permission, with another learner on the same published version as a control.
The lock test observes the old expiry waiting on the deadline decision and
verifies a committed entrant on a separate assignment of the same revision.
The internal organizational scenario uses real publication, binding, start,
expiry and grading before testing denied early and successful manual release.
The review regressions reject missing and mismatched checkpoints, reach the
audit boundary after bulk timing and expiry-index writes, and verify rollback
from a fresh transaction. The same command then returns one extended, one
unchanged and one pending expiry. The real worker completes the elapsed attempt
and replay preserves the receipt counts. A separate check reads the first
post-extension scheduled registration from a new transaction and compares its
wake-up time with registration replay. The same-exam race checks durable start,
submission and release outcomes plus retries with identical and competing keys.

### Authenticated D38 reference exam (#668)

Use JDK 17, the offline test environment and disposable MySQL. Start with the
activation, selection and real HTTP checks.

```sh
./mvnw -o test '-Dtest=FormalExamStartActivationTest,RandomQuestionSelectionTest,QuizPublicationHttpMySqlIntegrationTest#formalD38*,AttemptStartMySqlIntegrationTest'
python3 tools/testing/context_benchmark.py verify --workers 4 \
  --output /private/tmp/quizmaker-668-verify-RUN
```

The HTTP fixture publishes the formal assignment with committed contracts for
its fixed bank of 40 items. The learner has attempt rights and a place in the
roster. Verify the 20 selected occurrence IDs in authored order and the five
family counts of 8, 4, 4, 2 and 2. Read one question at a time, deny next before
answering, and deny return to a previously answered question. Exact start,
advance and submit replays recover the original outcomes. A foreign learner
with attempt permissions cannot start or read the same assignment attempt.
For a rostered learner with start permission alone, verify that a denied start
leaves no binding, form, timer, expiry work, allowance guard or receipt. Grant
read permission and retry with the original key. After revoking read access,
the start receipt still replays under current start authority. The form is
unavailable. On a separate bank published through the regular authoring APIs,
two learners receive distinct selection contexts tied to their own committed
start commands. Each gets twenty distinct items from the same revision.

Grade the submission through the real formal worker. Its scheduled record must
reference the original release configuration after a newer one is published.
At one microsecond before the saved instant the result is absent. At the saved
instant the worker commits the release and the learner sees 14/20 and a pass.
Expire a second learner at the same boundary and verify a real 0/20 with an
explicit false pass flag. Both results omit per-item evidence and review. The
existing last-allowance, replay, caller rollback and independent-entrant tests
exercise the admission transaction, while the scheduled release suite covers
the underlying worker's failure and restart behavior.

In the same-attempt terminal race, hold the winner's real lifecycle lock.
When submit holds it, the deadline worker skips the busy row and subsequently
observes the committed voluntary result. When expiry holds it, observe the
participant request waiting on that MySQL row before allowing expiry to commit.
The submit returns a conflict. Read the terminal state, original accepted answer,
winning receipt and single finalization intent in a fresh transaction. Check
release uniqueness by counting the durable rows for each attempt. The preparation
age check rolls back a reached scheduled-registration insert, observes the
pending intent age across pages, then verifies one registration and a cleared
gauge after retry.

### Assignment participant capacity (#1065)

Run the scoped author, upgrade and canonical-start checks on disposable MySQL
with the offline environment and JDK 17.

```bash
./mvnw -o test '-Dtest=AssignmentDraftOpenApiTest,AssignmentSchemaMySqlIntegrationTest,AssignmentPublicationMySqlIntegrationTest,AttemptStartMySqlIntegrationTest#capacity*'
```

The start tests inspect committed seats, counts, receipts and attempts. They
hold a reached occupancy write while a new learner waits on the actual capacity
row and a learner on another assignment commits. They also cover an exact
concurrent retry, a reached write failure, caller rollback and both outcomes of
lost commit acknowledgement. The overage test checks separate fresh-commit and
exact-replay counters against one persisted overage attempt. The capacity
queries use indexed point lookups across roster sizes. The pre-existing
eligibility read still loads the captured roster. The Flyway fixture applies V196
to historical starts from V195 and checks both deduplication and preservation of
the immutable bindings. Finish with the full four-worker clean verification.

## Isolated context workers (#897)

The optional `context-forks` profile distributes active Spring-context suites and
standalone database companions across reusable JVMs. Each pool JVM has its own MySQL server
on loopback port `33901`–`33904`. Classes remain sequential inside that JVM; threads and
transactions created by individual concurrency tests are unchanged. The default Maven
commands still use the existing fast and shared-database serial executions.

Three suites run in a separate JVM after the pool finishes, reusing the first isolated MySQL
server. They include `LearningRetentionMySqlIntegrationTest`.
`LearningScheduleMySqlIntegrationTest` runs there so its database work cannot
overlap with `QuestionRevisionContractsMySqlIntegrationTest` in the pool.
`LegacyAnswerMembershipMySqlIntegrationTest` retains its concurrent participants,
2,048-answer fixture and rollback checks. The separate execution avoids other suites competing
for CPU during the large write-cost scenario. Scheduling alone is insufficient: a later
exclusive run committed 2,048 peer rows in 23.3 seconds, beyond the old 20-second Future budget.
#913 retains the three-second peer DB lock budget, uses a 120-second work/cleanup watchdog
and a 180-second whole-scenario watchdog, and records total time without a 60-second throughput
assertion. These are hang safeguards, not performance promises. Fresh observers must still
prove peer commit before reader release; timeout/cleanup cannot convert failure to success.
The original 38 cases remain, plus a real-lock negative control that must fail with MySQL 1205.
This scheduling exception does not serialize the test's own participants.

Within the opt-in profile, `ContextDatabaseLifecycle` closes cached JPA contexts after
each top-level suite, after transaction cleanup. A cached context must not survive while
a different create-drop context deletes its schema. Top-level `@JdbcTest` suites also close
their contexts to release their Hikari pools. Nested tests finish before this cleanup;
MVC contexts without JPA and the ordinary Maven execution retain their existing lifecycle.

`tools/testing/context-test-manifest.json` records context suites, database companions,
existing exclusions, and classes outside Surefire's default naming patterns. Its active
selection is mirrored by `context-suites.txt` for Surefire. `context-excludes.txt` excludes
both enclosing and nested discovery roots from the fast execution. `ContextTestManifestTest`
reconciles all lists against compiled inherited/meta/nested annotations and programmatic
contexts. Update the lists when adding or renaming a context/database suite. Ordinary
unit tests continue to enter the default selection automatically. Excluded provider suites
and the two existing `*IT` discovery gaps are not enabled by this profile.

The manifest's `exclusive_contexts` subset can include selected Spring suites and database
companions. It is mirrored by `context-exclusive-suites.txt` and
`context-exclusive-excludes.txt`. The full gate runs those classes only after the pool.
A context-only comparison selects Spring suites from both lanes. Separate reports, assignment
records and JaCoCo evidence prove the selected assignments are complete and disjoint.

All three JaCoCo agents instrument `uk.gegc.quizmaker.*` to avoid instrumenting
third-party libraries in each JVM. The merge still includes every execution.
The reports and coverage checks still use all application classes.
`MavenVerificationContractTest` checks the agent settings even during warmup.
`ContextTestManifestTest` also checks that every compiled production class,
including generated code, falls within the agent scope. Extend the agent scope
and both checks if a new production package is introduced outside this namespace.

Read `BaseIntegrationTest`, `DatabaseTestExecutionTagTest`, and
`MavenVerificationContractTest` before changing test isolation. Do not remove transaction
annotations, cleanup, or `@DirtiesContext` to improve timings. For example, a change to
Anna's attempt completion must still prove that Boris can write independently and that caller
rollback undoes every participating write. Preserve legacy old-REPEATABLE_READ tests; v2 has
explicit RC participation and unsupported-isolation refusal tests.

### Grouped Spring test selectors (#1160)

These suites share a Spring context only within one top-level class. Run a
whole group by its outer name or quote an individual nested selector in the shell.

```bash
./mvnw -o test '-Dtest=QuizHttpIntegrationTest$Reviews'
./mvnw -o test '-Dtest=TransactionalFeaturesIntegrationTest$Articles'
./mvnw -o test '-Dtest=QuizHttpIntegrationTest,OAuthAccountIntegrationTest,QuizGroupPersistenceTest,AuthTokenPersistenceTest,AnonymousAttemptIntegrationTest'
```

| Previous selector | Current selector |
| --- | --- |
| `AttemptControllerIntegrationTest` | `QuizHttpIntegrationTest$Attempts` |
| `AttemptReviewSimpleIntegrationTest` | `QuizHttpIntegrationTest$Reviews` |
| `QuizControllerIntegrationTest` | `QuizHttpIntegrationTest$Quizzes` |
| `QuestionControllerIntegrationTest` | `QuizHttpIntegrationTest$Questions` |
| `OAuthAccountControllerIntegrationTest` | `OAuthAccountIntegrationTest$Controller` |
| `OAuthAccountServiceIntegrationTest` | `OAuthAccountIntegrationTest$Service` |
| `QuizGroupRepositoryTest` | `QuizGroupPersistenceTest$Groups` |
| `QuizGroupMembershipRepositoryTest` | `QuizGroupPersistenceTest$Memberships` |
| `PasswordResetTokenRepositoryTest` | `AuthTokenPersistenceTest$PasswordReset` |
| `EmailVerificationTokenRepositoryTest` | `AuthTokenPersistenceTest$EmailVerification` |
| `ArticleRepositoryTest` | `TransactionalFeaturesIntegrationTest$Articles` |
| `BillingIntegrationTest` | `TransactionalFeaturesIntegrationTest$Billing` |
| `QuizAnalyticsSnapshotRepositoryTest` | `TransactionalFeaturesIntegrationTest$QuizAnalytics` |
| `QuizExportControllerIntegrationTest` | `TransactionalFeaturesIntegrationTest$QuizExport` |
| `QuizSingleChunkGenerationIntegrationTest` | `TransactionalFeaturesIntegrationTest$QuizGeneration` |
| `QuizGroupIntegrationTest` | `TransactionalFeaturesIntegrationTest$QuizGroups` |
| `RepetitionControllerQueryIntegrationTest` | `TransactionalFeaturesIntegrationTest$Repetition` |
| `AnonymousAttemptAnswerIntegrationTest` | `AnonymousAttemptIntegrationTest#anonymousSubmitAnswer*` |

The anonymous start and answer tests use the same setup before each method.
The other seventeen classes supply inherited cases for five JUnit containers.
The HTTP, OAuth and transactional feature groups use `OVERRIDE` so nested classes obtain the same
transactional configuration without inheriting the outer class's shutdown
callback. The JPA groups keep their distinct schema modes and explicitly
mark each set of cases transactional. `SharedRollbackContext` checks context
identity and rollback status before every test body. Outer cleanup, worker
isolation and the three resource-sensitive exclusive suites remain in place.

Keep differing mocks, profiles, properties, committed writes and independent
schema changes in separate suites. Register each nested selector in
`grouped_contexts`. A successful sibling or an empty parent report cannot
satisfy the evidence check. Compare invocations using the table above and
preserve every method name and parameter occurrence.

When combining a group with a `Class#method` selector, include the nested
classes explicitly, for example
`'-Dtest=TransactionalFeaturesIntegrationTest*,MavenVerificationContractTest#coverageScope_isLimitedToAgentExecutions'`.
Surefire applies the method filter to the nested class names and can silently
omit the group if only its outer name is listed. Check the per-class reports.

The article repository test restores Hibernate statistics in a `finally` block
because the session factory is shared. Keep `ArticleServiceImplIntegrationTest`
separate because some cases suspend the test transaction. The share link
controller also needs its own context for its test properties.

For a local comparison, time the preparation command separately on the same
populated Maven repository. Run the four-worker full verification below on each
revision with fresh output paths. Compare `verify/result.json` and the number of
Spring startup messages in `verify/maven.log`. Count the outer Surefire
containers once because their durations include their children.

Against `5e321be3` on one machine with JDK 17 and MySQL 8.4.13, warm preparation
took 66.96 s before and 4.59 s after. The same 233 test invocations used five
Spring startups instead of twelve. Their aggregate outer class duration fell
from 141.96 s to 67.09 s across four workers. The full benchmark including
database preparation took 1,510.86 s before and 1,490.67 s after, excluding
warmup and the separate packaged Flyway check. All 13,808 original invocations
ran, plus one Maven contract. With identical application bytecode, no source
line lost covered instructions or branches. Runner timings may differ.

### MySQL fixtures and SSE waits (#1160)

The follow-up used the same machine and compared against `00cd3dc7`. For a
sequential comparison, select `QuizPublicationHttpMySqlIntegrationTest`,
`QuizPublicationMySqlIntegrationTest`, `ResponseAcceptanceMySqlIntegrationTest`
and `ImmediateResultReleaseMySqlIntegrationTest` together on a fresh MySQL server.
Both runs used temporary local timers around the same fixture methods.

| Local measurement | Before | After |
| --- | ---: | ---: |
| Four classes, sum of Surefire durations | 575.88 s | 509.29 s |
| Setup and teardown in the three changed classes | 27.37 s | 18.10 s |
| Delayed acceptance, commit and rollback combined | 56.32 s | 0.22 s |
| Exhausted pool, actual acceptance deadline | 28.34 s | 28.28 s |
| Full four-worker verification including database setup | 1,490.67 s | 1,474.02 s |

The full runs used the ordinary build without timers. All 13,809 prior invocations
and the new rollback case passed. Application bytecode matched. Three more lines
were covered in `LiveSseTransport`, with no instruction or branch losses on any
source line. The four workers overlapped different classes in the two runs, so
the sequential savings do not directly predict CI wall time.

### Agent scope and transactional feature tests (#1160)

Against `27bd4cad`, one local four-worker run on JDK 17 and MySQL 8.4.13
gave the following timings. The full run includes database setup and
`clean verify`. Warmup and the packaged Flyway check run separately.

| Local measurement | Before | After |
| --- | ---: | ---: |
| 92 grouped cases, sum of outer Surefire durations | 71.81 s | 34.51 s |
| Spring startups across the full run | 199 | 193 |
| Four-worker phase, ending at the start of the exclusive phase | 1,154.81 s | 1,107.67 s |
| Full verification including database setup | 1,474.02 s | 1,421.49 s |

The worker assignments varied. Compare the elapsed pool time separately
from the sum of class durations. All 13,810 prior invocations passed, along
with two checks on the agent scope and two additional corrupt option cases.
The delivery tests now delete a specific first or last choice to exercise
both a position gap and a short contiguous list. Application bytecode and
coverage denominators matched. No line lost covered instructions or branches.

### Reusing MySQL test data (#1160)

In `LearningConformanceMySqlIntegrationTest`, four reversible corruption
scenarios can reuse one released incorrect answer. Each can create it through
the real writers. Its automatic result and history evidence must match before
use and after restoration. The case holds the fixture exclusively until its
cleanup checks pass. Multi-attempt, timing and other history scenarios still
create their own data. Each checksum comparison queries the current catalog
and reads all checksums again in one statement per table set.

In `QuizPublicationHttpMySqlIntegrationTest`, the first ordinary formal exam
creates all 40 true/false questions through HTTP. Subsequent exams retain only
the immutable question content and difficulty from that example. Each teacher
creates a fresh quiz and the first question via HTTP. The fixture persists the
remaining 39 questions in one transaction with new IDs and source authorities.
Check the ordered bank and ownership after commit. Publication, release and
assignment requests still run over HTTP. Custom and mixed banks keep their
original creation paths.

Run the two fixture controls independently on disposable MySQL.

```bash
./mvnw -o test '-Dtest=LearningConformanceMySqlIntegrationTest#groupedChecksumsMatchIndividualReadsForBothTableSets'
./mvnw -o test '-Dtest=QuizPublicationHttpMySqlIntegrationTest#formalExamDraftsKeepSeparateQuestionsAndOwnersForIdenticalContent'
```

One local sequential `clean test` run of these two suites and the three
cleanup suites above used JDK 17 and a fresh MySQL 8.4.13 instance on each
side of the comparison. All 409 invocations from `2f709ba2` passed along
with the two new controls. The connection count is the change in the MySQL
global `Connections` counter across each Maven run.

| Local measurement | Before | After |
| --- | ---: | ---: |
| Three cleanup suites, sum of Surefire durations | 65.81 s | 53.87 s |
| Learning conformance | 75.39 s | 58.50 s |
| Publication HTTP | 133.73 s | 114.45 s |
| Five suites, elapsed time including clean compilation | 344.91 s | 292.28 s |
| MySQL connections | 5,866 | 3,415 |

In the full four-worker verification the sum of those five class times
fell from 345.51 s to 290.21 s. Elapsed time including database setup
was effectively unchanged at 1,421.49 s and 1,421.23 s. In the final run,
the last worker to finish spent 665.61 s in `AttemptStartMySqlIntegrationTest`.
Classes moved between workers across runs. All 13,814 original invocations
and six new cases passed. Application bytecode matched, and no source line
lost covered instructions or branches in the merged JaCoCo report.

Three other sources of coverage depended on timing. The OAuth exchange test
invokes scheduled cleanup directly so crossing a particular minute is
irrelevant. The cancellation tests use a dependent future to exercise both
persisted job cancellation and a cancelled chunk in an active job. The
concurrent cancellation tests still run. The formal retake test advances
the test clock between grades. It verifies that the certificate references
the winning release even when an invalid, unpublished score and a lower
published score precede it. This makes the order independent of random IDs.

### Preparing exam attempts and certificates (#1160)

`AttemptStartMySqlIntegrationTest`, `FormalExamCertificateMySqlIntegrationTest`,
`FormalExamOpportunityMySqlIntegrationTest` and `CertificateLifecycleMySqlIntegrationTest`
each own a disposable catalog.
Cases run sequentially inside each class. The shared `AttemptStartFixture`
saves a question bank in one transaction. The 5- and 40-question controls verify one quiz read and one
commit, then check membership, type and owner from committed rows.
Formal exams still accept 20 answers and execute 19 navigation commands.
The next command uses the cursor and state version returned by the previous
command. The comparable-form retake test cross-checks all 20 deliveries.

Use the prepared exams in `CertificateLifecycleMySqlIntegrationTest` only when
an issued certificate is the starting point of a test. The first use of
each variant (one attempt, ordinary retake,
risk retake) builds the exam through the real services. `ExamRows`
captures committed rows inside the same catalog. Each reuse restores them
in a transaction with active foreign keys and triggers. When a new table
contributes to issuance, check the parent-before-child order and whether a
trigger already recreates its rows. Keep the ordinary setup for tests that
exercise the actual issue process. Run the controls on disposable MySQL.

```bash
./mvnw -o test '-Dtest=AttemptStartMySqlIntegrationTest#draftBanksCommitOnceAndLoadTheQuizOnceRegardlessOfSize,FormalExamCertificateMySqlIntegrationTest#formalRetakesCertifyOnlyTheBestValidReleasedGrade,FormalExamOpportunityMySqlIntegrationTest#realCertificateRetakesKeepTheComparableFormAndRestoreOnlyTheCurrentRiskPredecessor,CertificateLifecycleMySqlIntegrationTest#restoringIssuedExamDiscardsCorrectionsAndTheirAuthority+rollingBackAnExamRestoreLeavesNoPartialFixtureAndAllowsRetry'
```

Local comparison with `57079862` before splitting the class, on JDK 17 and MySQL 8.4.13. Each standalone
run used a fresh server and `clean test`. The method groups count the same
362 invocations. The class duration also includes setup, shutdown and the
five new checks. MySQL counters cover the entire standalone Maven run.

| Local measurement | Before | After |
| --- | ---: | ---: |
| 49 certificate lifecycle cases | 190.53 s | 31.33 s |
| 45 formal exam cases | 160.17 s | 127.79 s |
| Other 268 cases | 107.16 s | 96.44 s |
| Standalone class | 477.82 s | 278.50 s |
| Standalone Maven including compilation | 546.60 s | 346.59 s |
| MySQL `Com_select` | 497,461 | 246,972 |
| MySQL `Com_commit` | 36,266 | 18,433 |

With four isolated workers the class took 665.61 s before and 405.24 s
after. The parallel phase took 1,118.04 s and 1,054.66 s respectively.
The full verification including database setup went from 1,421.23 s to
1,368.13 s. Work on the other three workers overlapped the class.
All 13,820 prior invocations and five new checks passed. Application
bytecode and the instruction and branch counts on every covered line
matched across the two merged JaCoCo reports.

### Formal exam verification (#1163)

Map the original 45 invocations of `FormalExamMySqlIntegrationTest` by method name
and parameter index. `FormalExamCertificateMySqlIntegrationTest` keeps 27 cases
for issuance, release evidence and proof. `FormalExamOpportunityMySqlIntegrationTest`
keeps 18 for attempts, access, HTTP disclosure and finalization. The SQL
comparison still builds one and four real results. Each class owns its catalog.
Only the scheduler may run the two suites concurrently, on distinct workers.

The certificate suite reuses six committed states **before** release. They
cover delayed issuance with early score, recovery, two activities, a normal
retake, a risk retake with manual release and the risk retake for concurrent
proof. The manual release itself runs in each invocation. Use separate builders
for different policies, scores, scopes and approval histories. The first user
of each state runs the real commands. Subsequent invocations start in a clean
catalog and restore rows in one transaction. The fixture reconstructs the
test principal and clock only after commit. Release, evidence corruption,
replay, contention and fault injection still run independently.

On disposable MySQL, select the restore control alone and then the complete suites.

```bash
./mvnw -o test '-Dtest=FormalExamCertificateMySqlIntegrationTest#failedExamRestoreRollsBackAndRetryStartsBeforeRelease'
./mvnw -o test '-Dtest=FormalExamCertificateMySqlIntegrationTest,FormalExamOpportunityMySqlIntegrationTest,CertificateLifecycleMySqlIntegrationTest'
```

Use the **Formal exam operations** table in the Maven summary. Cells show call
counts and cumulative seconds, including failed calls in completed method windows.
Bank covers the formal question drafts, publication and binding. Answer and
navigation time the corresponding service calls. Submission covers the final
command of a 20-answer exam. Grading measures finalization. Capture and restore
measure copying committed rows and restoring them. A dash indicates no observation.
The columns overlap method and fixture time. Compare elapsed verification separately.

Local sequential measurements on MySQL 8.4.13, with the same timers in both
runs, include the new rollback control in the second run. The original 45
test methods and parameter combinations all ran. Each complete exam still
uses 20 answers and 19 advances.

| Operation | Calls before | Seconds before | Calls after | Seconds after |
| --- | ---: | ---: | ---: | ---: |
| Bank | 45 | 5.229 | 36 | 4.192 |
| Answer | 1,300 | 42.632 | 1,040 | 33.351 |
| Navigation | 1,235 | 47.446 | 988 | 37.105 |
| Submission | 65 | 2.461 | 52 | 1.938 |
| Grading | 65 | 1.885 | 52 | 1.458 |
| Capture | — | — | 6 | 2.174 |
| Restore, including one injected failure | — | — | 12 | 0.519 |

Method bodies took 114.86 s before and 94.80 s after. Surefire reported
148.74 s for the original class and 142.76 s for the two consecutive classes.
The difference between class time and the sum of individual test times
grew from 19.88 s to 34.66 s. This includes startup of the extra catalog
and Spring context. The smaller net gain matters for serial runs.

One local four-worker `clean verify` pair used disk-backed MySQL 8.4.13,
starting from `78167aea`. Measure the exam interval from the first class
start to the last class finish in Maven's timestamped log.

| Measurement in seconds | Before | After |
| --- | ---: | ---: |
| Original 45 invocations, sum of Surefire case times | 176.66 | 150.73 |
| Instrumented setup, all exam cases | 0.51 | 0.22 |
| Instrumented bodies, all exam cases | 153.75 | 129.80 |
| Instrumented cleanup, all exam cases | 22.26 | 25.09 |
| Exam class time, sum across workers | 197.79 | 201.29 |
| Elapsed exam interval | 197.80 | 171.21 |
| Four-worker context phase | 1,045.47 | 1,045.47 |
| Complete verification including database setup | 1,309.34 | 1,294.64 |

The 104.99 s certificate suite and 96.31 s opportunity suite overlapped
by 30.14 s on workers 4 and 1. Scheduling can change between runs.
The context phase finished at essentially the same time. Of the 14.70 s
difference overall, 9.42 s had already accrued before the first Surefire
execution. This pair establishes a shorter exam interval only.

All 13,830 original invocations and two new controls passed. Application
bytecode matched. No line lost covered instructions or branches in merged
JaCoCo coverage. The only additional branch was in unrelated AI cancellation
handling. Run the two certificate suites with a different JUnit method order
to check fixture independence. With random seed 1163 all 81 invocations passed.

### MySQL worker writes and per-class measurements (#1163)

The CI context workers use `disposable` writes on disk. This setting applies
only to the containers started by `context_benchmark.py prepare`. The ordinary
MySQL service, application, packaged Flyway checks and deployment retain
their settings. Local commands default to `durable`. To compare both profiles
on the same checkout, use fresh output directories and run sequentially.

```bash
output=$(mktemp -d)
python3 -B tools/testing/context_benchmark.py verify --workers 4 \
  --mysql-storage disk --mysql-writes durable --output "$output/durable"
python3 -B tools/testing/context_benchmark.py verify --workers 4 \
  --mysql-storage disk --mysql-writes disposable --output "$output/disposable"
```

| Profile | innodb_flush_log_at_trx_commit | sync_binlog |
| --- | ---: | ---: |
| durable | 1 | 1 |
| disposable | 2 | 0 |

The launcher checks both values, binary logging and disabled creator trust
on every worker before Maven starts. A mismatch fails preparation. See
`write_settings` in `resources.json`. The disposable profile defers disk
synchronization and can lose recent commits in a server or host crash.
Always select `durable` for tests of database crash recovery. To restore
durable writes in CI, use the `context_mysql_writes` dispatch input or set
the `CONTEXT_MYSQL_WRITES` repository variable for ordinary runs.
Storage selection is independent of log sync.

The **Isolated MySQL workers** summary shows the 20 slowest measured
classes. Each top-level class whose name contains `MySql` runs alone on its
worker. A separate observation connection samples Performance Schema
before setup and after teardown. The delta of `Questions` covers client
commands, including session management, less the sampling query. Transactions
count instrumented transaction events. Rollbacks count explicit SQL rollback
commands. Connections count server connection attempts. DDL counts create,
alter, drop, rename and truncate statements. Written bytes and accumulated
file wait time include InnoDB and binary log activity on that server.
Background work can cross class boundaries. Wait time can overlap across
threads and workers. Flyway counts and elapsed seconds come from successful
migration records for the same JVM during the class window. Missing or
incomplete measurements are omitted. No query text or arguments are collected.

Use `MySqlFixtureCleanup` for fixed, ordered teardown statements only.
Keep real command transactions, SQL observation, independent readers,
lock contenders and injected faults on their original data sources. Reset
fault hooks before cleanup. Retain the existing DDL boundary for immutable
rows. Skip a truncate only after checking the table is empty and has no
auto-increment column. The statement that checks the tables and the DDL
run on one connection in a quiescent private catalog. Do not share this
state between classes.

The structured form fixture binds at most 100 questions per group. Each
group inserts questions, source authorities and quiz links in parent-first
order. All groups commit together. The rollback control fails the sixth
statement for 102 questions and verifies the complete membership after retry.
The certificate fixture reads insertable columns once per private catalog.
Each capture still measures current row counts. Permission setup checks the
number of rows inserted against the number of requested names. An unknown
or repeated name rolls back the synthetic role.

Local measurements used the same diagnostics, JDK 17 and four disk-backed
MySQL 8.4.13 workers. The first two runs used the same test cases. The third
includes three fixture controls and one extra cancellation test.

| Measurement | Durable, `c3e251d6` | Disposable, `5710e376` | Disposable with batches, `60d90f0a` |
| --- | ---: | ---: | ---: |
| Clean verify including database setup, s | 1,318.49 | 1,189.26 | 1,171.67 |
| Maven, s | 1,307.60 | 1,178.11 | 1,160.75 |
| Four-worker phase, s | 1,068.19 | 938.59 | 922.99 |
| Exclusive phase, s | 123.33 | 123.76 | 122.20 |
| Applied migrations | 15,474 | 15,474 | 15,474 |
| Sum of Flyway execution times, s | 822.48 | 671.92 | 672.98 |
| Client commands across 82 classes | 2,679,348 | 2,679,177 | 2,664,778 |
| Connection attempts across 82 classes | 28,278 | 28,279 | 25,664 |
| DDL statements across 82 classes | 55,463 | 55,461 | 54,168 |
| File waits across 82 classes, s | 1,127.47 | 503.20 | 485.34 |
| Teardown across seven timed suites, s | 119.80 | 99.42 | 66.83 |
| Peak combined MySQL memory, MiB | 4,139 | 4,074 | 4,069 |
| Peak after subtracting inactive file cache, MiB | 3,578 | 3,689 | 3,808 |

The write profile accounted for 129.23 s of the observed 146.82 s difference.
The additional 17.59 s is a single local observation and may vary with
scheduling. Independent cleanup connections increased connection counts
in the start and submission suites. Structured form preparation alone
saved 1,352 connections. The measurements include worker background I/O.
Memory was sampled every three seconds. There were no worker OOM kills or
swap activity. Measure end-to-end time separately on the target runner.

The durable run missed one previously observed cancellation branch. The
batched run missed three lines handling an AI tracking read failure. Targeted
tests now exercise both outcomes directly. A separate final verification
on `3c83d9ef` took 1,146.82 s. All 13,832 invocations from `c1557b39` and
six additional checks passed. Application bytecode matched and no line lost
covered instructions or branches against the starting point or any of the
three measurements.

### Media conversions and MySQL storage (#1160)

`AudioVideoTranscribingConverterTest` can run independent invocations in
the existing four-thread JUnit pool. Each invocation has its own temporary
directory, clock and transport. Large WAVs and long recordings share the
`quizmaker.large-recording` resource lock. Keep the real FFmpeg and FFprobe
checks and the temporary file cleanup assertions. For class timings run
the class alone. When classes overlap, Surefire can put cases in another
suite's XML file. Compare all `testcase` class names, names and multiplicities
across the entire report directory.

The default MySQL storage is `disk`. To compare the two profiles locally,
run them in sequence with fresh output directories outside the checkout.

```bash
output=$(mktemp -d)
python3 -B tools/testing/context_benchmark.py verify --workers 4 \
  --mysql-storage disk --output "$output/disk"
python3 -B tools/testing/context_benchmark.py verify --workers 4 \
  --mysql-storage hybrid --output "$output/hybrid"
```

`--mysql-storage hybrid` requires two or four workers. The exclusive lane
reuses worker 1 for the 2,048-answer concurrency test. Its MySQL directory
reached 3.34 GiB locally, so keep that server on disk. Each other worker
uses a 1 GiB tmpfs at `/var/lib/mysql`, allocated on demand. Budget for up
to 3 GiB of data in addition to MySQL and JVM memory on a four-worker host.
The harness checks the filesystem type and capacity before Maven starts.
An unexpected mount fails the run. See `resources.json` for the worker
numbers and capacity.

Both profiles set `MALLOC_ARENA_MAX=2` inside each disposable MySQL
container to limit memory retained by glibc. Both use the same image,
server settings, migrations, isolation checks and merged coverage gate.
The packaged JAR upgrade and readiness checks keep their own disk storage
and process settings.

Local results with JDK 17, MySQL 8.4.13 and four workers on one machine.
The two final runs used the same source and image. Each profile was
measured once. Docker Desktop had 7.75 GiB of memory.

| Measurement | Before (`fa887fd0`) | Disk | Hybrid |
| --- | ---: | ---: | ---: |
| First test execution | 113.84 s | 49.80 s | 52.32 s |
| Four context workers | 1,054.66 s | 1,046.68 s | 870.50 s |
| Exclusive suites | 119.03 s | 120.43 s | 116.87 s |
| Maven clean verify | 1,357.12 s | 1,284.22 s | 1,109.65 s |
| Total including database setup and evidence checks | 1,368.13 s | 1,294.48 s | 1,120.34 s |
| Peak combined MySQL container memory | — | 4,198 MiB | 5,400 MiB |
| Peak after subtracting inactive file cache | — | 3,642 MiB | 4,812 MiB |
| Peak shared memory including tmpfs | — | 0 MiB | 1,141 MiB |
| Minimum available Docker VM memory | — | 1,963 MiB | 856 MiB |
| Peak sum of Java process RSS on the host | — | 7,643 MiB | 7,558 MiB |

Sampled cgroup v2 memory every three seconds and Java RSS every two
seconds. Each peak is independent. Short spikes may be missed and RSS
can count shared pages more than once. Neither final run recorded swap
use or OOM events in the test containers. Hybrid saved 174 s over disk
and used about 1.14 GiB more memory after subtracting inactive file cache.
Measure on the target runner before enabling it for ordinary builds.

All 105 media cases took 71.72 s alone before the change and 29.81 s and
29.97 s in two concurrent runs. An intermediate full run missed eight lines
that relied on a ten-minute scheduling boundary. `TokenCleanupSchedulersTest`
now exercises both expiry cutoffs directly. Both final runs passed all
13,825 original cases and those two checks. Their application bytecode
matched the baseline. The final JaCoCo reports agreed on instruction and
branch counts for every line, with no losses against the baseline.

### Live worker progress and fixed-plan diagnostics

With isolated context workers, the verification step keeps the detailed Maven output in the
existing log artifact. Actions emits a compact progress record each minute while workers are
active. Each record identifies the worker, current class and method, phase, completed top-level
classes and seconds since progress. The worker also marks Spring context shutdown.

After six minutes without a new event from a live worker, capture a sanitized JVM thread snapshot
and MySQL lock and transaction summaries from that worker's disposable database. Capture once per
unchanged event. Evidence includes thread states and stack method names, the blocker and waiter
thread IDs, pending metadata lock count, and transaction ages and states. The step keeps its Maven
exit status. The snapshots are included in the existing CI resource diagnostics artifact.

To compare an experimental fixed plan with an earlier successful local four-worker full verify:

~~~bash
python3 -B tools/testing/fixed_context_diagnostics.py \
  --baseline /private/tmp/quizmaker-full-verify/verify \
  --output /private/tmp/quizmaker-fixed-context
~~~

Use a fresh output directory and the JDK 17 and disposable MySQL setup from the existing launcher.
The experiment uses ports 34001 through 34004 by default. It assigns every pool class once using
saved Surefire durations, with ties resolved consistently by suite name and worker number. One JVM
per list runs against its own database. The fast and exclusive lanes use the existing suite
selection. The output records the planned order, checks it against the executed worker lists,
compares the test case inventory and outcomes with the baseline, and runs the existing JaCoCo
threshold check. The ordinary CI workflow uses its existing Surefire scheduler.

### Writing suites that remain reliable with multiple workers

Surefire assigns whole classes dynamically to available JVMs; there is no fixed class-to-worker
mapping. Each JVM runs its classes sequentially, but the predecessor of a class can change.
More workers also change CPU scheduling inside a test's own executors. A locally green run
does not prove independence from either class order or thread timing.

- **Own schema preparation.** Every class must run on an empty disposable server and after
  another class has closed a `create-drop` context. Do not rely on a predecessor's Flyway
  tables or on Hibernate `update` preserving non-entity tables, triggers and constraints.
  Tests needing these objects should use a generated, class-owned catalog with Flyway and
  Hibernate `validate`. Read `NormalizedDocumentOwnershipMySqlIntegrationTest` for dynamic
  datasource wiring and pool-close-before-drop cleanup. Always honor `TEST_MYSQL_PORT`;
  hard-coded port `3306` bypasses worker isolation. Never drop a shared catalog.
- **Prepare every selected scenario.** Apply required migrations in class setup, not in the
  first ordered test. For upgrade tests, capture pre-upgrade rows before migrating and keep
  assertions about preserved rows and repeated migration. `AssignmentSchemaMySqlIntegrationTest`
  demonstrates this while allowing rollback and concurrency methods to run independently.
- **Synchronize the state the assertion requires.** A Mockito invocation count proves that
  a method was entered, not that it returned, read a row, acquired a lock or committed.
  Place bounded latches/hooks after the real relevant event; delegate to the real method
  rather than manufacturing its result. For database lock claims, observe the lock/wait
  or the actual SQL boundary. Sleeps and larger timeouts do not establish ordering.
- **Cover the other valid order too.** In `SubscriptionMutationConcurrencyMySqlIntegrationTest`,
  one scenario waits until the competing command actually observes `IN_PROGRESS`. Another
  pauses after it captured an active provider snapshot, lets cancellation commit, and then
  resumes the stale command. Both must preserve cancellation. Merely delaying cancellation
  until the competitor reaches `WAIT` would hide the stale-snapshot bug exposed by CI.
- **Finish workers before cleanup.** Release all scenario barriers in `finally`, stop the
  executor and assert bounded `awaitTermination` before deleting rows or resetting mocks.
  `shutdownNow()` requests interruption; it does not prove that a worker has stopped.
  Reset hooks/counters between scenarios. Preserve committed fixtures, independent connections,
  actual transaction boundaries and fresh reads proving rollback before cleanup.
- **Keep isolation and assertions.** Do not mask a failure with retries, disabled scenarios,
  weaker expected outcomes, a new global lock or a smaller worker count. First distinguish a
  resource timeout from a broken ordering assumption or a genuine application race. Keep
  authorization negatives, exact-repeat checks and reached-write rollback assertions intact.

For a changed concurrent suite, run the specific failing method on a fresh database, then
the entire class and related feature tests. For a schema-lifecycle change, also run after a
destructive schema class in the same JVM and run relevant methods independently. Repeat the
deterministic interleavings before the full four-worker gate. Do not run concurrent Maven
commands against the same checkout's `target` directory.

```bash
./mvnw test '-Dtest=SubscriptionMutationConcurrencyMySqlIntegrationTest#cancellationRacingUpdateRejectsUpdateAfterTerminalState+cancellationCommittedBeforeUpdateClaimRejectsStaleSnapshot'
./mvnw test -Dtest=SubscriptionMutationConcurrencyMySqlIntegrationTest,SubscriptionMutationServiceImplTest,BillingSubscriptionMutationControllerWebMvcTest
python3 tools/testing/context_benchmark.py verify --workers 4 \
  --output /tmp/quizmaker-billing-full-verify
```

The scoped commands require the existing disposable test MySQL and fake test environment;
they do not enable `context-forks`. The launcher provisions isolated databases for the full
gate. Compare executed test identities, failures/skips and merged coverage evidence, not
just the green exit code. PR and post-merge `clean verify` remain required; scoped repetitions
are additional diagnostic evidence, not a replacement.

### Legacy on-time answer/completion race

`LegacyAttemptTimeoutMySqlIntegrationTest.onTimeAnswerAndCompletionKeepTheCommittedWinnerAndOneCompletionEvent`
keeps all six mode/order vectors and the real locked time check. Each gate/result has a
120-second watchdog inside one 180-second scenario budget, also applied to executor cleanup.
The JUnit timeout is a final backstop. These are test watchdogs, not application deadlines
or throughput requirements; a reached gate completes immediately.

A gate wait also observes its participant's future. An early exception keeps its original
cause; an early business rejection retains its reason, and even a successful return cannot
replace evidence that the required gate was reached. A timeout reports both participants'
last observed phases, future states, thread states and at most 24 stack frames each. Entering
locking SQL is identified separately from reaching the time check under the acquired lock.
The harness releases the held participant, interrupts both executors and checks termination
before clearing hooks; try-with-resources preserves the original failure if cleanup also fails.

`LegacyRaceWatchdogTest` tests those reporting/cleanup outcomes without starting Spring or
claiming database conformance. Repeat the real six-vector method on a fresh disposable MySQL,
then run the entire timeout class and related legacy isolation/answer-integrity suites before
the unchanged full four-worker verify. The increased budget does not establish that a CI
stall was resource pressure or rule out an application fault; use the newly retained cause
and phase/stack evidence if another failure occurs.

### Local commands

Prerequisites: JDK 17 in `JAVA_HOME`, Python 3, Docker, the pinned MySQL 8.4.13 image,
and cached Maven dependencies. Pull the image before offline testing. CI starts its
isolated context databases from the same image ID as its MySQL service.
The local execution launcher currently uses macOS `sandbox-exec` to deny external networking;
Linux CI uses the existing network namespace. The `prepare`, `check`, and `cleanup` commands
are platform-independent. The launcher uses checked-in fake environment values, never the
caller's provider credentials. Set no production connection overrides.

Run from the primary checkout root:

```bash
docker pull mysql:8.4.13@sha256:40cbe63f35f4ebcf8261d4bf3eceabce8a7d0043fef38b36315206a0c91a60ea
python3 -B -m unittest discover -s tools/testing -p 'test_*.py' -v
python3 tools/testing/context_benchmark.py inventory --check
python3 tools/testing/context_benchmark.py compare --scope contexts --workers 1,2,4 \
  --repeat-selected 1 --output /tmp/quizmaker-context-comparison
python3 tools/testing/context_benchmark.py verify --workers 1 --serial \
  --output /tmp/quizmaker-full-baseline
python3 tools/testing/context_benchmark.py compare --scope full --workers 1,2,4 \
  --repeat-selected 1 --output /tmp/quizmaker-full-comparison
```

Use a fresh output directory for every invocation. `compare --scope contexts` compiles once
and measures identical compiled tests; it is a scoped benchmark, not a release gate.
`verify` and `compare --scope full` execute complete `clean verify` runs. With the profile,
Maven runs the ordinary unit selection once, then the isolated context/database pool,
then the exclusive suite, merges coverage from every execution, and performs the existing
coverage checks and packaging.
The launcher additionally validates executed suites, unique server identities, and coverage
files before reporting success. Logs and resource ownership records survive `clean` outside
`target` and are copied to the selected output even when a run fails.

Use ordinary `./mvnw test -Dtest=...` for focused feature feedback. Do not combine `-Dtest`
with `context-forks`: Surefire selectors override include/exclude files and could execute
classes twice. The profile rejects this combination and the manual live-provider profile.
Worker counts are restricted to 1, 2, or 4. Provision independent servers before invoking the
profile directly; `-DforkCount=4` against a shared database is unsafe.

The local launcher records separate database setup, Maven execution, and total durations,
exact test identities, source/bytecode identity, and coverage differences. Class timings and
nested-container timings must not be summed as wall-clock time. Compare the same tree and
hardware with JaCoCo enabled. Missing covered lines or branch differences require investigation;
matching totals alone is insufficient. Choose two workers when four exhaust memory or run
slower. No automatic retries or relaxed checks compensate for resource shortages.

### Local measurements, 11 November 2026

Four full `clean verify` runs of this profile, based on `5450e297`, used identical source
and compiled application bytecode. Each run executed the same 9,575 test-case identifiers:
6,131 in the ordinary unit execution and 3,444 in the 243-suite context/database pool.
Every run passed with zero failures, errors, or skips; merged coverage checks and packaging
also passed. These measurements compare this profile at different worker counts, not the
ordinary no-profile execution or a GitHub runner.

| Workers | Complete Maven execution | Including database setup and evidence checks |
|---|---:|---:|
| 1 | 23:05.92 | 23:14.80 |
| 2 | 14:33.02 | 14:43.76 |
| 4 | 11:33.10 | 11:45.02 |
| 4, repeat with fresh databases | 11:26.84 | 11:38.34 |

Four workers reduced the full Maven duration by approximately 50%; two reduced it by 37%.
The total column excludes artifact copying and final resource cleanup. All 11 MySQL
instances had distinct server identities and were removed after their runs. The existing
development MySQL remained running. The launcher/CI helpers also passed 37 Python tests.

Environment: macOS, 10 host CPUs / 32 GiB RAM, JDK 17, JVM `-Xms256m -Xmx2g`,
Docker with 10 CPUs / 7.75 GiB, and MySQL 8.4.11 with 128 MiB buffer pools and server
REPEATABLE_READ. Every run resolved the same local MySQL image. A single observation during
the four-worker run showed approximately 3.4 GiB JVM RSS plus 2.6 GiB MySQL memory; this is
not a peak measurement and excludes Maven and other processes.

No source lines covered by the one-worker baseline were lost. Coverage was not bit-for-bit
identical: per-execution JaCoCo probes localized three scheduling-dependent differences to
the unchanged ordinary unit execution (`GenerationWorkDispatcherImpl:48`,
`ParentProcessMonitor:23,25,29`, and `AiQuizGenerationServiceImpl:223`). The repeated run
missed one baseline branch in the cancellation short-circuit, while all cancellation test
identifiers and assertions remained present. An additional admission-guard branch appeared
at `GenerationWorkServiceImpl:161` in the context execution. These variations are not newly
guaranteed coverage and must not be hidden by comparing rounded percentages alone.

On this machine, use the measured four-worker mode for a complete gate:

```bash
python3 tools/testing/context_benchmark.py verify --workers 4 \
  --output /tmp/quizmaker-full-verify
```

Choose a new output path for each run; use two workers on a more constrained machine until
measurements support four. Focused feature feedback still uses ordinary scoped tests.

### CI rollout and recovery

CI retains the serial baseline by default (`CONTEXT_TEST_WORKERS=0`). The workflow's manual
`context_workers` input supports 0/1/2/4 for measurements on the actual GitHub runner. A manual
run never publishes a deployment artifact. After repeated full-run evidence demonstrates an
improvement without lost tests/coverage, the repository variable `CONTEXT_TEST_WORKERS` may
select the measured 1/2/4 configuration for ordinary PR and post-merge runs. Do not infer that
four local workers are optimal on a smaller CI machine.

With two or four isolated workers, use the manual `context_mysql_storage`
input to compare `disk` and `hybrid`. Ordinary runs use the repository
variable `CONTEXT_MYSQL_STORAGE` when set and default to `disk`. Keep
`disk` if memory headroom or the time saving is insufficient. The serial
service database is unaffected by this setting.

The accelerated CI path provisions independent MySQL instances, bridges only their loopback
ports into the offline namespace, runs one full Maven `clean verify`, and validates context
evidence before uploading the tested JAR. Required checks, migration smoke, post-merge
verification, and deployment's exact successful-run/SHA artifact binding remain unchanged.
`context-verification` retains assignments, server identities, aggregate test and coverage
summaries and resource ownership/cleanup evidence. Detailed coverage, test reports and
the full verification log remain local to the runner.

To revert the optimization, set `CONTEXT_TEST_WORKERS` to `0` and use the ordinary full Maven
command locally. No application-data rollback is involved. If cleanup cannot reach Docker,
restore Docker and run `cleanup --output <run-resource-directory>` against the preserved
`resources.json`; it validates names and ownership labels before removing only that run's
containers and anonymous volumes. Never use a global prune for recovery.


## Online personal practice (#605)

Use the offline JDK 17 environment and disposable MySQL described above. Start with
`ResponseAcceptanceActivationTest`, `ResponseAcceptanceOpenApiTest` and
`ParticipantAttemptViewOpenApiContractTest` for the disabled defaults, strict hint request,
typed keys, withheld categories and replay examples. Run the following suites on the
same isolated setup before the four-worker full verification.

```bash
./mvnw -o test -Dtest=ResponseAcceptanceMySqlIntegrationTest,AttemptStartMySqlIntegrationTest,ParticipantAttemptViewMySqlIntegrationTest,LegacyCompatibilityHttpIntegrationTest
```

The internal #600 start feeds real hint, acceptance and participant reads. The tests cover
both owner and full editor, all five #701 families, mixed and rejected batches, current
permissions, assignment exclusion, saved navigation, lost commits and real lock waits.
The three-attempt control compares serialized reconnect and replay SELECT counts for one
and twenty accepted items. V190 preserves older command identities. Historical answers
remain locked without a new score. #609 repeats the learner journey through public start.

## Authoritative response writes and atomic batch (#629 / #907)

Use `ResponseAcceptanceMySqlIntegrationTest` for the real single/batch commands, five response
families, deterministic error order, strict limits, same-key replay, changed-key conflicts,
permission revocation, foreign owners/items, unknown commit and reached-write rollback. The
fixture runs all Flyway migrations and Hibernate `validate`. V112 is the bounded batch receipt
acknowledgement; V113/V114 and their growing target projections must be absent on this baseline.
Schema checks also prove receipt cascade removes the acknowledgement without deleting answers.

Independent first writes cover all single/single, single/batch and batch/batch combinations with
empty and populated response/receipt tables. Barriers are attached to the real accepted INSERT,
not a similar query. Held-reader/replay tests use populated 500-item forms; adjacent UUIDs and
same-revision answer/batch/form/start controls must finish before the holder is released. The
command owner is actual RC even on a server-default RR connection. Independent controls do not
replace same-attempt serialization tests. Lifecycle/version checks and joined RC rollback remain.

`AttemptSubmissionMySqlIntegrationTest` composes real batch acceptance with voluntary submission,
expiry, submitted-source provenance validation and automatic grading. It compares exact accepted
IDs and form-ordered grading output, checks omissions and replay, and confirms no legacy rows are
written. Existing single-response, draft, navigation, terminal, receipt and legacy RR suites remain.
SQL faults retain safe reason/classification before nested transaction logging, without raw answer
text in messages, cause, suppressed exceptions or TRACE rollback diagnostics.

```bash
./mvnw clean test -Dtest=ResponseAcceptanceActivationTest,ResponseAcceptanceOpenApiTest,ResponseAcceptanceMySqlIntegrationTest,AttemptSubmissionMySqlIntegrationTest
./mvnw test -Dtest=CommandReceiptMySqlIntegrationTest,NavigationMySqlIntegrationTest,DraftCommandMySqlIntegrationTest,AutomaticResultMySqlIntegrationTest,LegacyAnswerUniquenessMySqlIntegrationTest,LegacyAnswerMembershipMySqlIntegrationTest
./mvnw verify
```

Use the existing offline context launcher with four isolated MySQL workers for full verification;
full verify, coverage merging and post-merge checks are unchanged. The batch relationship-read
control uses three parent attempts and 1 versus 20 submitted items: the source SELECT count must
stay equal. It does not imply bounded bytes independent of quiz size; the whole quiz is still read.

`ResponseWriteCostProbe` is an opt-in diagnostic whose name is deliberately outside the default
Surefire patterns (listed in the manifest's `not_discovered`). Run only its measurement method on
a disposable, otherwise idle MySQL server, with the same fake/offline environment as integration
tests. It runs real standalone RC commands, 100/250/500 responses, single and batch, three samples
per size/mode. Fixture/start/delivery and verification queries are outside measured intervals.
It records application-thread statements (including driver isolation operations), rows, bytes,
global redo/binlog deltas and latency. No millisecond threshold gates correctness.

With JDK 17 in `JAVA_HOME`, the launcher owns one isolated MySQL container, applies the existing
offline test environment, checks all 18 samples per mode and removes its container on completion:

```bash
python3 tools/testing/response_write_cost.py --output /private/tmp/response-write-cost --compare-historical
```

The output directory must be new. Omit `--compare-historical` for current-code measurements only;
`--mysql-image` selects an already available local image. Logs, JSON samples, server configuration,
source fingerprint and cleanup evidence remain under that directory. For an already prepared
isolated local test server, the underlying invocation is
`./mvnw test '-Dtest=ResponseWriteCostProbe#measureWriteCost'`.

For the controlled historical write-cost comparison, extract only V113/V114 from `703bfbe3` into
a temporary directory and supply `-Dresponse.cost.historicalMigrations=/absolute/temporary/path`.
This optional mode applies those migrations only to the probe's newly created schema. Use the
same current RC command implementation and server configuration for both modes: the comparison
isolates cumulative projection storage/maintenance (including their bytes in existing stream
`SELECT *` reads), not every difference from the old branch. Never
place those files in application migration resources or run the diagnostic against a shared DB.
`RESPONSE_WRITE_COST` JSON lines contain no response payloads or credentials. Keep setup, logs,
version/configuration and all samples with the measurement result, not just the fastest sample.

The deployment inventory selected the unapplied path: the checked server had V111 as latest
successful history, no failures, no V112–V114 entries or target projection objects. Recheck any
additional environment separately; this is not permission to repair history or change checksums.
Allowance `start_ids`, whole-quiz read volume and legacy V108/analytics remain separate cost work.

### Recorded local write-cost evidence (15 November 2026)

Controlled comparison on current #907 commands based on master `f8e6b07c`: JDK 17 with JaCoCo,
Docker MySQL 8.4.11, server default RR / actual commands RC, 128 MiB buffer pool, 16 KiB pages,
binlog enabled with ROW/FULL. Three samples per mode/size; TRUE_FALSE forms with N questions,
N standalone single commands or one atomic N-item batch. Setup and verification SQL are excluded.
Values below are medians; MB means 1,000,000 bytes. This is growth evidence, not production capacity.

| Mode | N | Server statements | Rows sent | Wire MB | Redo MB | Binlog MB | Seconds |
|---|---:|---:|---:|---:|---:|---:|---:|
| single | 100 | 5,900 | 73,100 | 10.220 | 0.791 | 0.323 | 3.840 |
| single | 250 | 14,750 | 445,250 | 51.726 | 1.903 | 0.807 | 17.103 |
| single | 500 | 29,500 | 1,765,500 | 190.703 | 3.860 | 1.613 | 48.667 |
| batch | 100 | 1,151 | 1,228 | 0.628 | 0.371 | 0.194 | 0.465 |
| batch | 250 | 2,801 | 3,028 | 1.527 | 0.938 | 0.483 | 1.437 |
| batch | 500 | 5,551 | 6,028 | 3.025 | 1.951 | 0.964 | 2.878 |

The same code with historical V113/V114 installed only in the disposable schema:

| Mode | N | Historical redo MB | Current redo MB | Historical binlog MB | Current binlog MB | Historical seconds | Current seconds |
|---|---:|---:|---:|---:|---:|---:|---:|
| single | 100 | 3.951 | 0.791 | 13.278 | 0.323 | 4.158 | 3.840 |
| single | 250 | 18.849 | 1.903 | 81.753 | 0.807 | 18.929 | 17.103 |
| single | 500 | 66.769 | 3.860 | 325.872 | 1.613 | 50.986 | 48.667 |
| batch | 100 | 3.503 | 0.371 | 13.149 | 0.194 | 0.599 | 0.465 |
| batch | 250 | 17.874 | 0.938 | 81.429 | 0.483 | 2.053 | 1.437 |
| batch | 500 | 64.946 | 1.951 | 325.222 | 0.964 | 5.401 | 2.878 |

Current single-command binlog grows 5.00× for 5× as many answers; batch grows 4.97×. Redo grows
4.88× / 5.26× respectively. The historical growing JSON causes roughly 24.5× / 24.7× binlog growth
for the same 5× increase. Batch source relationship reads stay bounded, while the established
per-item lifecycle/trace protocol still has linear SQL work (11N + 51 server statements here).
It has not been replaced with a different trace/version protocol or a bulk-write API.

Whole-quiz rereads remain visible: 500 standalone answers return 1,765,500 rows / 190.7 MB, and
most of their latency remains even after projections are removed. This requires the separate
read-volume slice before large-quiz activation; it is not hidden by the constant SELECT-count gate.
The historical stream `SELECT *` also transfers the added metadata columns, reflected in raw wire
samples. No performance threshold replaces deterministic rollback/concurrency tests.

Local evidence: `/private/tmp/quizmaker-907-cost-final/{authoritative,historical}.json`, `medians.json`,
matching Maven logs, `baseline.json` and `db/cleanup.json`. The launcher completed all 36 samples,
verified unchanged source fingerprints and removed its owned server. Scoped verification on
MySQL 8.0.43 completed 287 tests with no failures/errors/skips (response HTTP/activation, real
acceptance and submission/expiry/grading suites).

Full `clean verify` on four isolated MySQL 8.4.11 workers completed **9,786 tests**, zero failures,
errors or skips, with **88.43% line / 67.90% branch** coverage (820.5 seconds for Maven). All previous
case identities remain except the two deadlock cases whose signature expands from `(int)` to
`(int, boolean)`: both original blocker-isolation cases are retained for singles and additionally
run for batches. The total increases by 57; the optional performance probe is absent from default
verification. Measurement and full-verify source fingerprints match. Worker assignment, merged
coverage, unchanged-source and cleanup checks passed. Evidence is retained under
`/private/tmp/quizmaker-907-complete/verify/`, including `result.json`, `comparison-to-906.json` and
`maven.log`. CI/full verify and post-merge checks are unchanged.
