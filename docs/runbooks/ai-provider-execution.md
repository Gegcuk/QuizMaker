# AI Provider Execution

Quiz generation separates job orchestration from provider work:

- `generationJobExecutor` runs durable FIFO job orchestration on `generation-job-*` threads.
- Legacy generation without a work record also uses `generationJobExecutor`;
  the older `aiTaskExecutor` remains available to unrelated asynchronous consumers.
- `aiProviderTaskExecutor` runs provider-bound chunk tasks on `ai-provider-*` threads.

Keeping these pools separate prevents an orchestration worker that waits for
chunk futures from occupying the workers required to complete those futures.
Provider work does not use `ForkJoinPool.commonPool`, HTTP request threads, or a
caller-runs rejection policy.

## Admission and deadline

New durable jobs receive an acceptance sequence in the same transaction as the
work record. A short MySQL singleton-row lock serializes sequence allocation and
admission. The oldest due work is claimed first, irrespective of owner or tier;
completion order can differ. Defaults admit four jobs globally, each with at most
two unfinished chunk tasks. A local executor has four workers and no task queue;
saturation leaves accepted work in MySQL for the next worker or recovery scan.
No managed job runs on the HTTP/event-publisher thread.

The first committed execution claim records `first_started_at` and `deadline_at`
(UTC instants, five minutes apart). Queue wait does not consume these five minutes.
Recovery keeps the original deadline. Every fallback, retry wait, redistribution,
and HTTP call checks the remaining time. The JDK HTTP transport uses the smaller
of its configured read timeout and remaining job time; expiry cancels the exchange
or closes its response stream, including when headers have already arrived.

At the cutoff, queued chunk tasks are evicted and no further provider call starts.
Validated output from completed types/attempts in an unfinished chunk is frozen;
repeated attempts for one type are not concatenated. Normal coverage reconciliation
still applies: strictly more than 80% may complete with partial output and the
existing tariff, while 80% or less fails and releases the reservation. Saving the
quiz and settling the result may finish after the AI deadline. For example, 81
accepted questions out of 100 can become a partial quiz; 80 cannot.

The existing allowance remains five provider dispatches per chunk/type fallback
invocation, shared across the structured client's retries and the three normal /
two reduced-count attempts. Redistribution retains its existing separate invocation
budgets. There is no aggregate `2 × planned batches` ceiling. The deadline can
interrupt remaining attempts, but never extends them or changes fallback eligibility.

## Generation input and failure reporting (#455)

The three `POST /api/v1/quizzes/generate-from-{text,upload,document}` operations
require `QUIZ_CREATE`. The text and upload paths process the source first. All
three paths use the owned document and the selected chunks. Only four request
values enter the trusted question templates.

| Value | Source and bounds |
| --- | --- |
| Question type | A supported `QuestionType` key, rendered by enum name |
| Number of questions | An integer from 1 to 10 per requested type and chunk. The server determines the count for each retry and redistribution. |
| Difficulty | A `Difficulty` enum. JSON requests default to `MEDIUM`. Upload requires a value. |
| Target language | An exact supported lowercase ISO 639-1 code. Omitted or null defaults to `en`. |

Titles, descriptions, filenames and chapter selectors are not trusted prompt
substitutions. The system message stays separate. Trusted instructions and
the question contract are rendered before appending source text between
unique, non-colliding markers. Unresolved required placeholders stop dispatch.
Text resembling instructions or placeholders inside the source remains data.
This separation reduces prompt injection risk. A model can still follow misleading
source text or generate factual errors. Local checks do not independently verify facts.

| Observation | What to check |
| --- | --- |
| HTTP 400 for trailing JSON | Send exactly one JSON object in the text or document request body, or in the upload field `questionsPerType`. Trailing whitespace is allowed. A second object, even an incomplete one, is rejected before the key is recorded or tokens are reserved. Correct the request and reuse the same key. |
| HTTP 400 before acceptance | Send integer counts such as `{"MCQ_SINGLE":2}` and use enum names such as `MEDIUM`. Fractional counts and numeric enum ordinals fail before reservation. Multipart settings also enforce the 100-character title, 500-character description and 1–10 minutes per question limits. Errors omit rejected values and parser diagnostics. |
| HTTP 202 or missing acknowledgement | Poll `GET /api/v1/quizzes/generation-status/{jobId}` as the owner. For a lost start response, retry with the original idempotency key and identical input. Changed input with the same key conflicts. |
| No content matched the selection | An estimate can use one chunk when a valid selector matches none. For example, selecting index 5 from a document containing only index 0 can return 202 and reserve tokens. The worker rechecks the selection, fails the job before provider dispatch and releases the reservation. Retrying with the same key and input returns the failed job. Use a new key for a corrected selection. |
| No usable output | Check source suitability and generation settings. Compare bounded provider, invalid response and validation categories. A single bad question can be dropped while valid questions survive. |
| Insufficient coverage or deadline reached | Inspect the optional coverage counts and the original execution deadline. Exactly 80% fails. Saving and settlement can continue after expiry for sufficient validated output. |
| Cancelled or interrupted work | Check the committed job status before retrying. Use [finalization recovery](quiz-generation-finalization.md) for pending reservation release or interrupted execution. |
| Unrecognized failure, including historical diagnostics | The owner sees a generic failure on both status and listing. Historical rows remain unchanged. Investigate using bounded outcomes and authorized job correlation. |

Use `status` for lifecycle decisions. The wording of `errorMessage` is for
display. The generation worker uses server-authored reasons for failure and
reservation release. Never paste request bodies, filenames, prompts, generated
questions, provider bodies or exception chains into incident reports. Binding,
ORM and transport diagnostics can include these even at DEBUG. Keep detailed
request logging disabled. Do not put job IDs or source identifiers in metric labels.

Only a confirmed output-language mismatch rejects an item on language grounds.
Inconclusive, unsupported and failed checks are reported separately and consume
no extra provider attempt by themselves. The validation and replacement rules
belong to #444. The regression checks for #455 cover their reporting.

## Configuration

| Property | Default | Unit | Meaning |
| --- | ---: | --- | --- |
| `quiz.jobs.execution.max-active-jobs` | `4` | jobs | Global concurrent unexpired work leases; also local worker count. |
| `quiz.jobs.execution.max-concurrent-chunks` | `2` | chunks/job | Maximum unfinished chunk tasks for one job. |
| `quiz.jobs.execution.scan-seconds` | `10` | seconds | Retry interval for durable waiting/recoverable work. |

These initial limits are not a production throughput promise. All backend instances
must use the same limits. Provider pool sizes below remain independently bounded.

| Property | Production environment variable | Default | Unit | Meaning |
| --- | --- | ---: | --- | --- |
| `async.ai.provider.core-pool-size` | `ASYNC_AI_PROVIDER_CORE_POOL_SIZE` | `8` | workers | Provider workers kept available. |
| `async.ai.provider.max-pool-size` | `ASYNC_AI_PROVIDER_MAX_POOL_SIZE` | `16` | workers | Hard local maximum of concurrent chunk tasks. |
| `async.ai.provider.queue-capacity` | `ASYNC_AI_PROVIDER_QUEUE_CAPACITY` | `50` | tasks | Tasks waiting behind active workers. |
| `async.ai.provider.keep-alive-seconds` | `ASYNC_AI_PROVIDER_KEEP_ALIVE_SECONDS` | `60` | seconds | Idle lifetime for workers above the core size. |
| `async.ai.provider.await-termination-seconds` | `ASYNC_AI_PROVIDER_AWAIT_TERMINATION_SECONDS` | `30` | seconds | Graceful shutdown wait for accepted tasks. |

Startup fails when the core size is below one, the maximum is below the core
size, the queue is negative, or a timeout is negative. Keep the provider maximum
conservative until measured latency and provider `429` data justify a change.
Increasing it can increase provider rate-limit pressure, memory use, outbound
connections, and concurrent database progress updates.

All production environment variables are optional and have the table defaults,
so an existing deployment `.env` remains compatible. Change them together only
after observing production pressure; invalid bounds fail application startup
instead of silently creating an unsafe executor.

## Generated-question schema delivery

`OpenAiConfig` selects schema delivery from the configured `ChatModel` adapter:

- `OpenAiChatModel` uses `OPENAI_STRICT`: the request-specific schema is sent as
  OpenAI `JSON_SCHEMA` with `strict=true`, retaining the existing
  `max-completion-tokens` setting. The schema body is not duplicated in the prompt.
  Spring AOP proxies, including JDK, class-based, and nested proxies, retain this
  mode by resolving the underlying adapter class.
- Other adapters use `PROMPT_SCHEMA`: the complete schema from
  `QuestionSchemaRegistry`, including the requested type and difficulty, is added
  to the trusted system message. No OpenAI-specific request options are attached;
  the adapter retains its own configured defaults. Non-AOP custom wrappers that
  do not expose an `OpenAiChatModel` also take this path.

This is adapter selection, not a remote capability probe or provider switch.
An OpenAI-compatible URL alone does not change the selected mode. The configured
OpenAI endpoint/model must support strict JSON Schema; unsupported model/schema
errors never trigger a prompt-only downgrade. Adding or activating another
provider remains a separate configuration/dependency change.

In both modes the user document remains in the existing untrusted-source
delimiters, separately from schema instructions. Existing response parsing,
question-content validation, requested type/difficulty checks, cancellation,
provider-attempt accounting, and job coverage/billing rules remain in force.
Prompt instructions do not provide provider-enforced schema adherence.
See the [official Structured Outputs guide](https://developers.openai.com/api/docs/guides/structured-outputs)
for the strict-format contract and supported-schema limitations.

Schema lookup, serialization, or strict-option preparation failure stops the
affected structured-client call with the safe `SCHEMA_PREPARATION` category.
The call is not dispatched, consumes no provider-attempt permit, emits no
provider-usage event, and is not retried inside the structured client. Existing
outer job orchestration/failure handling remains unchanged. In particular, a
preparation error cannot cause an unconstrained paid call. Serializer/provider
exception details and user content are not included in errors or logs.

For example, generating ten multiple-choice questions through an adapter without
OpenAI strict support now supplies the full response schema in the system
message. If schema preparation fails for the OpenAI adapter, that invocation
stops before contacting the provider instead of silently omitting its options.

Offline coverage uses the real Spring AI `ChatClient` with local `ChatModel`
fakes and packaged prompts. `OpenAiSchemaDeliveryConfigurationTest` verifies
Spring wiring for direct and proxied adapters and the serialized HTTP request
through the native OpenAI adapter with a local transport stub;
`SpringAiStructuredClientSchemaDeliveryTest` covers all nine
question families in both modes, preparation failures, accounting, cancellation,
and malformed output. `SpringAiStructuredClientPromptPrivacyTest` checks DEBUG
log redaction in both modes. Run these alongside the existing structured-output
and token-limit tests before the complete Maven verification gate.

## Work And Batching

One executor task owns one document chunk. Within that task, generation remains
sequential by requested question type. One structured-client request asks for
the full requested count for that type and chunk; the scheduler does not create
one provider request per question. Types remain sequential inside each chunk. Results are consumed as chunks finish,
so a slow first chunk does not prevent a free slot from starting the next one.

## Saturation

The provider executor has a bounded queue and uses `AbortPolicy`. When both the
workers and queue are full:

1. the rejected task does not run on the submitting thread;
2. no provider call is made for that rejected chunk task;
3. its future fails with `AiProviderCapacityException`;
4. the generation workflow applies its existing coverage policy to any valid
   output that did complete;
5. insufficient coverage follows the existing failed-generation and reservation
   release path, so invalid or missing output is not charged as successful work.

This is post-acceptance protection. The generation endpoints and their `202`
contract are unchanged. Existing generation-status responses expose optional
`queuePosition`, `jobsAhead`, and `queuePositionAsOf` fields; see
[owner-visible FIFO admission position](quiz-generation-finalization.md#owner-visible-fifo-admission-position).
They report a snapshot of waiting admission order, not an estimated start or
completion time. Recovery can increase a waiting position, and clients must
handle null when the optional observation is unavailable. Database failure
during acceptance rolls back the command; after
acceptance, scan/dispatch failures retain work for retry. Provider `429`, `5xx`,
malformed responses and transport errors retain their existing classification and
fallback rules, bounded by the job deadline.

## Shutdown And Recovery

The dispatcher stops claiming new jobs during shutdown. Active orchestration keeps
the existing 30-second graceful wait; any interrupted durable execution retains its
persisted deadline. Legacy dispatch without a work record uses explicit rejection
and the existing stale-job cleanup if the generation executor is saturated.

The provider executor stops accepting new tasks during application shutdown and
waits up to the configured termination period for accepted tasks. The durable work service recovers expired leases using the persisted request,
source revision, execution fence and original deadline. Expired work without a
checkpoint fails and releases its reservation; an existing checkpoint continues
through the established finalization recovery path without calling AI again.

If saturation appears after deployment:

1. Confirm the bounded warning `AI provider task rejected: bounded executor capacity exhausted`.
2. Inspect thread names and counts; provider work must use `ai-provider-*`.
3. Compare generation arrival rate, provider latency, `429` responses, and queue
   pressure before changing limits.
4. Inspect the durable outstanding count/oldest age and deadline logs before
   changing the four-job/two-chunk limits.

## Signals and offline evidence

`quiz.generation.execution.waiting` and `.active` measure the durable queue and
unexpired claims. `.outstanding` / `.oldest.seconds` retain backlog visibility;
`.queue.wait` measures acceptance-to-first-claim time. `.deadlines` counts observed
AI cutoffs once per execution; `.operations{outcome="deadline_before_recovery"}`
counts expired recovery candidates. `quiz.generation.admission.deferred` counts
local saturation. Existing provider-attempt records and executor instrumentation
remain the source for provider usage, errors and active worker pressure.

### Interrupted provider attempts (#451)

Every managed provider start records the worker's execution fence inside the
existing job lock. Reconciliation checks one page of up to 50 attempts on
the existing `quiz.jobs.execution.scan-seconds` cadence. It records an unknown
outcome after a verified takeover, lease expiry, or completed execution.
Rows without a fence require a terminal job and no active lease. A locked job
is skipped until a subsequent sweep. Recorded terminal reports can resolve an
unknown outcome once, including reports from the original worker after a takeover.
Unresolved attempts keep the job's provider usage `INCOMPLETE` (or
`LEGACY_REVIEW` where already assigned). Customer settlement uses the saved tariff.

- `quiz.generation.provider.usage{outcome="unknown"}` counts newly classified
  attempts. `outcome="reconciled"` counts unknown attempts that receive a terminal
  fact. Normal dispatch, failure and report outcomes keep their existing counters.
- `quiz.generation.provider.usage.unknown.backlog` reports unresolved unknown
  attempts. A value of 50 means at least 50. The oldest age under
  `quiz.generation.provider.usage.oldest{state="unknown"}` starts at classification.
  `state="unresolved"` measures age since the oldest unresolved dispatch started.
- The warning `Provider usage reconciliation could not complete` identifies a
  failed scan. The next scheduled run retries the same page.

Investigate when the unknown backlog is above zero. Use the job and attempt IDs
from the read-only queries below to match available accounting evidence.
Preserve unconfirmed outcomes for review. A confirmed provider report establishes
provider usage. Customer settlement follows the job's saved tariff.

```sql
SELECT BIN_TO_UUID(job_id) AS job_id, BIN_TO_UUID(provider_attempt_id) AS provider_attempt_id,
       COALESCE(precise_started_at, recorded_at) AS started_at, unknown_at
FROM quiz_generation_provider_usage
WHERE record_state = 'STARTED' AND unknown_at IS NOT NULL
ORDER BY unknown_at, id
LIMIT 50;
```

If the unresolved age is high and the unknown backlog is empty, look for older
legacy starts. Set `@inspect_before` to the cutoff you are investigating in the
database session's time zone. These rows still require evidence that execution ended.

```sql
SELECT BIN_TO_UUID(job_id) AS job_id, BIN_TO_UUID(provider_attempt_id) AS provider_attempt_id,
       recorded_at
FROM quiz_generation_provider_usage
WHERE record_state = 'STARTED' AND unknown_at IS NULL AND execution_fence IS NULL
  AND recorded_at < @inspect_before
ORDER BY recorded_at, id
LIMIT 50;
```

When `quiz.generation.provider.usage{outcome="conflict"}` rises, look up the first
conflicting terminal report per attempt. The accepted amount remains in
`provider_llm_tokens`. The report can appear in this query even when the job's
provider usage reads `COMPLETE`. A terminal report with a missing start counts
toward `outcome="failure"`. To investigate a known job, add
`AND job_id = UUID_TO_BIN(@job_id)` after setting `@job_id` to its UUID.

```sql
SELECT BIN_TO_UUID(job_id) AS job_id, BIN_TO_UUID(provider_attempt_id) AS provider_attempt_id,
       record_state, provider_llm_tokens, conflicting_record_state, conflicting_provider_llm_tokens,
       first_conflict_at
FROM quiz_generation_provider_usage
WHERE first_conflict_at IS NOT NULL
ORDER BY first_conflict_at DESC, id DESC
LIMIT 50;
```

`V137__reconcile_interrupted_provider_attempts.sql` and V138 add nullable
columns with `ALGORITHM=INSTANT`. V138 builds both indexes with
`ALGORITHM=INPLACE, LOCK=NONE` and installs the existing lifecycle and conflict
rules as row guards. If MySQL cannot honor the requested mode, the migration
fails. MySQL can still wait for exclusive metadata access when it changes
the table definition. [MySQL online DDL limitations](https://dev.mysql.com/doc/refman/8.0/en/innodb-online-ddl-limitations.html)

The migrations preserve the persisted state vocabulary during rollout. A pending row with
`unknown_at` is logically `UNKNOWN`, and the previous writer can still submit a
terminal report for it. The marker remains as audit evidence after a terminal
report. Use `precise_started_at` for new intervals and fall back to `recorded_at`
for historical starts. The original column retains its second precision for
older writers and the indexed backlog scan. If a historical interval appears
negative, treat its duration as unknown.

### Offline evidence

Offline tests exercise 1/5/25 jobs through the real dispatcher, execution context,
orchestration and provider scheduler with a fake AI port. Latches require an initial
wave of `min(jobs, 4) × 2` calls, assert peaks of at most four jobs/eight calls and
two calls per job, and require every job to complete within ten seconds after
release. These are deterministic local correctness thresholds, not capacity claims.
MySQL tests independently verify FIFO ordering, cross-thread admission, recovery,
legacy migration and bounded relationship queries. Local HTTP tests cover header
and response-body stalls, plus a request prepared before and dispatched after expiry.

## Migration, rollout and privacy

`V80__generation_fifo_and_deadline.sql` adds scalar work metadata and the admission
counter. Existing work is ordered by its recorded acceptance time and UUID for
ties; timestamps alone cannot reconstruct a historical tie. New acceptance order
is exact. Rows with `executions > 0` are exempt from the new deadline because their
actual first execution time was not recorded. Existing never-started rows and new
rows acquire the deadline on their first execution. Legacy jobs without a work
record retain their existing lifecycle.

Apply the additive migration and replace all old execution instances before
relying on global admission/deadline guarantees: old binaries do not honor the
new gate. A mixed-version rolling window cannot enforce the new limits. Reverting
the application leaves the additive columns/table intact but disables the new
guarantees; do not drop work metadata to perform rollback.

The admission scan reads scalar IDs; source validation compares persisted revision
metadata without reading/hashing document content. Multi-owner/multi-chunk MySQL
tests verify the bounded fetch plan used by generation. Logs and metric tags do
not contain prompts, generated answers or credentials. Use job IDs only for log
correlation, never metric dimensions.

## Transcription monitoring (#312)

`TranscriptionMetrics` accepts observations from the recording workflow. The
Micrometer adapter registers each meter on first use. The existing
`quizmaker.transcription.invocation` timer counts service calls including lookups
and replays. The new meters require the stage producer in #846 and committed
billing evidence from #308. Until then, missing series are expected. This change
leaves Actuator access and the recording API unchanged.

All names below start with `quizmaker.transcription.`. Read timer durations in
the exporter's time unit. Each distribution provides a sample count and sum.

| Suffix | Measure | Dimensions |
| --- | --- | --- |
| `source.seconds` | Selected audio length in seconds per stored offer, including fractions | None |
| `provider.duration` | Attempt timer, including observed failures before dispatch | `attempt`, `dispatch`, `outcome`, `usage` |
| `provider.tokens` | Distribution of reported provider tokens per confirmed dispatch with usage evidence | `attempt` |
| `stage.duration` | Time from first execution through waits and retries to the terminal result | `outcome` = `DELIVERED`, `DEFINITIVE_FAILURE`, `CANCELLED` |
| `billing.tokens` | Distribution of whole user tokens, taken directly from the stored offer or committed ledger debit | `fact` = `offered`, `settled` |
| `billing.outcomes` | Counter of observations without a committed debit | `outcome` = `INSUFFICIENT_FUNDS`, `EXPIRED`, `RESERVED`, `PENDING`, `UNKNOWN`, `RELEASED` |
| `replays` | Counter of repeats identified by the producer | `event` = `provider`, `stage`, `offer`, `billing`, `settlement` |

For each provider attempt, `INITIAL` and `PLATFORM_RETRY` distinguish original
work from a platform-funded retry. Dispatch is `DISPATCHED`, `NOT_DISPATCHED` or
`UNKNOWN`. Outcome is `TRANSCRIPT`, `UNKNOWN_ACCEPTANCE` or a typed
[`MediaTranscriptionService.Failure`](../../src/main/java/uk/gegc/quizmaker/features/conversion/application/MediaTranscriptionService.java).
Only explicit nonnegative provider usage with confirmed dispatch has
`usage=reported`. An explicit zero is a sample. `usage=absent` contributes no
sample. The current provider result alone carries no token count. Keep monetary
cost, provider tokens and the user's billing tokens separate.

For example, Anna's 1,820-second lecture at an illustrative ten tokens per minute
produces one 304-token offer. With 100 tokens available, confirmation produces
`INSUFFICIENT_FUNDS`. A top-up and reservation still produce no settlement.
A temporary rejection and a successful platform retry contribute two attempt
times. Delivery ends the stage timer. Only the committed debit contributes a
304-token settlement. Generation has a separate price and confirmation.

### Alert interpretation

- Over the same observation window, sum the increases in `provider.duration`
  counts for `dispatch=DISPATCHED`. Divide known rejections (`INVALID_INPUT`,
  `TEMPORARY_FAILURE`, `PERMANENT_FAILURE`) by known rejections plus `TRANSCRIPT`.
  A zero denominator means insufficient evidence. Compare temporary failures and
  retry traffic with the normal baseline, separating input problems from outages.
- Track `UNKNOWN_ACCEPTANCE` (including uncertain handoff) and billing `UNKNOWN`
  separately. Sustained growth calls for checking authoritative reconciliation
  evidence. A counter measures observations, so it cannot show current backlog
  or authorize retries, settlement or release.
- To track mean completion time, divide the increase in the `stage.duration`
  sum by the increase in its count for `outcome=DELIVERED` over the same window.
  Skip windows with no deliveries. This timer groups stages only by outcome.
  `source.seconds` measures offers, including those that never reach execution.
  These series cannot group completed stages by source length. A shift from
  five-minute recordings to hour-long lectures can raise the mean even when
  provider performance is unchanged. Check attempt times, retries and failures
  before attributing a rise to the provider.
- Check for lost usage reports when `usage=absent` grows on
  successful dispatches. Verify recovery in subsequent windows.
- Offers can expire, be refused or settle much later. Compare totals for trends
  only. Investigate a suspected duplicate charge using the ledger. Keep recording,
  owner, track, offer, provider request IDs and content out of alert labels.

The stage supplies `FIRST` for a new fact and `REPLAY` for a known repeat.
Only the replay counter changes for a known repeat. The adapter stores no IDs
and cannot detect an unmarked duplicate. A registry failure may drop all or part
of an observation. The first such failure per adapter logs
`Could not record a transcription metric` without exception details. Check the
registry and exporter before interpreting missing data. Thresholds and paging
remain deployment decisions.
