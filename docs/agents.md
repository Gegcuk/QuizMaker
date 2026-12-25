# Backend development guide

Start with the [repository instructions](../AGENTS.md). This guide provides implementation conventions and
examples by area. Match the closest existing code and tests in the affected feature.

## HTTP and OpenAPI

- Keep controllers focused on request validation, lightweight request shaping, response mapping, and status
  codes. Delegate through an application service interface. New controllers have no repository dependency.
- Use named DTOs at the HTTP boundary. Prefer record DTOs in `api/dto`, Jakarta constraints on their components,
  and `@Valid` on the request boundary. Stable response fields and enclosing shapes are part of the contract.
  Use MapStruct interfaces in `infra/mapping` for straightforward mapping and manual mappers for complex
  transformations. Use one consistent mapping per DTO/entity pair.
- Map expected failures to ProblemDetail in the appropriate existing global or feature advice. Keep exception
  internals and stack traces out of responses. Reuse the
  [global handler](../src/main/java/uk/gegc/quizmaker/shared/api/advice/GlobalExceptionHandler.java),
  [problem builder](../src/main/java/uk/gegc/quizmaker/shared/api/problem/ProblemDetailBuilder.java), and
  [billing advice](../src/main/java/uk/gegc/quizmaker/features/billing/api/BillingErrorHandler.java) as examples
  of shared construction and feature-owned mappings.
- Read `/api/v1/api-summary` and the relevant `/v3/api-docs/<group>` before changing an existing contract.
  Assign each public operation to exactly one logical group in
  [OpenApiGroupConfig](../src/main/java/uk/gegc/quizmaker/shared/config/OpenApiGroupConfig.java). Verify group
  discovery and operation membership. Use named request/response models and typed page/list envelopes.
  Specify auth, permissions, ownership, visibility, validation, pagination, filters, sorting, units, enums,
  nullability, idempotency, and partial failures where relevant. Include schema-valid examples and RFC 7807
  ProblemDetail responses for expected errors.
- When changing question creation or generation inputs, check `/api/v1/questions/schemas/{type}` for the
  supported type-specific content contract.
- Call out client-visible request, response, status, and error changes. Cover compatibility and any approved
  contract change in focused tests. See [public response acceptance contract tests](../src/test/java/uk/gegc/quizmaker/features/attempt/api/ResponseAcceptanceOpenApiTest.java)
  for discovery, named schemas, and documented response assertions.
- When an existing use case streams progress or a bounded export, use its `SseEmitter` or
  `ResponseBodyEmitter` pattern. Dispatch long-running work through the owning service or executor.

## Authorization and authentication

- Check route rules in [SecurityConfig](../src/main/java/uk/gegc/quizmaker/shared/config/SecurityConfig.java)
  and use the feature's existing endpoint convention, including
  [PermissionAspect](../src/main/java/uk/gegc/quizmaker/shared/security/aspect/PermissionAspect.java)
  for `@RequirePermission`. Prefer `@PreAuthorize` on shared sensitive service methods. Use existing
  permission names and avoid duplicate checks unless a separate boundary requires them.
- Resolve caller identity and scoped authority independently of request-supplied subject, organization,
  owner, role, or permission identifiers. Roles collect permissions. Enforce resource ownership,
  visibility, current membership, and tenant boundaries in addition to action permission. Exercise
  unauthenticated, insufficient-permission, wrong-owner, wrong-organization, and private-resource paths
  as applicable. Examples and tests retain the production authority checks at the boundary they exercise.
- Keep token handling in the owning auth component, such as
  [JwtTokenService](../src/main/java/uk/gegc/quizmaker/features/auth/infra/security/JwtTokenService.java).
  Verify expiry and applicable audience. Resolve client IP through the project trusted-proxy utility.
  Rate-limit by operation and suitable stable subjects to resist client-controlled key rotation and
  avoid blocking unrelated users. Verify ProblemDetail and `Retry-After` where the limiter provides it.
- Password reset/change, email verification, refresh, and logout need explicit token/session invalidation
  semantics and tested enforcement. Use the same injected clock for token creation, validation, expiry,
  and cleanup. Consult the [known risk register](known-risk-register.md) for auth and security work.
- Use parameterized structured logging and supported correlation IDs. Keep passwords, tokens, auth headers,
  secrets, personally identifiable information (PII), and sensitive payloads out of logs. If session
  correlation is necessary, use a salted fingerprint.
- Check the boundaries implicated by the use case, including abuse limits, quotas, audit, redaction,
  upload validation, SSRF protection, idempotency, and replay. Prove the applicable denials and validation
  failures through the supported entry point.

## Application services

- Use the feature-first layout under `features/<feature>/{api,application,domain,infra}` and
  `shared/**` for cross-cutting code. Keep repositories focused on persistence, business logic in
  the application or domain, and controller orchestration limited to HTTP concerns.
- Put service interfaces consumed by controllers, schedulers, listeners, or other features in
  `application` and Spring implementations in `application/impl`. Use constructor injection.
  Keep interfaces cohesive. Use `@Validated` where service entry points have method constraints.
- Own transactions at the application boundary. Keep them narrow and use read-only transactions where
  supported for queries. Follow the use case's transaction participation and rollback contract.
  [Quiz revision publication](../src/main/java/uk/gegc/quizmaker/features/quiz/application/impl/QuizRevisionPublicationServiceImpl.java)
  illustrates a versioned command with current access checks and an atomic receipt.
- Model real variation with a Strategy, Factory, or provider Adapter when warranted. Prefer small methods
  with explicit domain names. Use small immutable application/domain events when direct cross-feature calls
  create cycles or high coupling. Introduce interfaces at actual boundaries and keep DTOs, value objects,
  mapper helpers, and stateless utilities simple.
- Place project-owned ports around AI, email, payment, storage, transcription, URL retrieval, and other
  external systems. Keep network waits outside write transactions as required by the use case.
- Use `Instant.now(clock)` and explicit zones for business time. See
  [ClockConfig](../src/main/java/uk/gegc/quizmaker/shared/config/ClockConfig.java) for the application default
  (`app.timezone`, UTC by default) and the explicit `utcClock` and `systemClock` alternatives.
  Calculate TTLs and cutoffs with `Instant` arithmetic and convert at the boundary.

## Persistence and migrations

- Follow local repository placement. For new features prefer `domain/repository` interfaces consistently.
  Keep queries declarative and test custom predicates and projections. Use projections for summaries and
  list views. Default to `Page<T>` internally and use `Slice<T>` when avoiding the count query has a
  concrete benefit. Use bounded sizes and stable order for pageable reads.
- Default associations to LAZY, keep both sides of managed relationships consistent, fetch what the
  use case needs inside its transaction, and avoid relying on OSIV to load relationships. Use `@Version`
  where concurrent edits require optimistic locking. Prefer value objects for domain concepts, explicitly
  define entity equality, and avoid Lombok `@Data` on entities. Use `Optional` only as a return type.
  Keep it out of fields and parameters.
- Audit each touched JPA list, aggregate, mapper, and serialization path. With realistic multiple parents
  and children, capture SQL or assert a bounded statement count across fixture sizes. A fetch annotation
  alone cannot prove query behavior. Verify applicable index use, rows read, and execution plans where
  volume warrants it. See [retained-image query-count tests](../src/test/java/uk/gegc/quizmaker/features/media/application/RetainedImageMySqlIntegrationTest.java).
  Cache read-mostly values only with an explicit invalidation rule.
- Put ordered, additive Flyway migrations in
  [src/main/resources/db/migration](../src/main/resources/db/migration). Exercise representative existing
  data, old/new writer compatibility, constraints, backfills, and rollout/forward-fix behavior as applicable.
  Use the [migration tests guidance](testing-guide.md#repository-and-migration-tests).

## Document processing

- Compare persisted versions, immutable revision IDs, storage generations or ETags, or trusted checksums
  already computed at ingestion. Keep integrity/idempotency digests separate from version control. When a
  digest is needed, compute it once during streaming ingestion, persist it, and reuse it. Request, save,
  publish, and completion paths must not reread full bytes or extracted text to compare versions.
- Check actual MIME before parsing and follow the feature's unsupported-media ProblemDetail (such as 415).
  Use the feature's sanitization for HTML. Keep extraction/chunking logic side-effect free where possible
  and cover it with golden and boundary cases. Preserve page, heading, and offset metadata. Match the current
  page, section/heading, and bounded size-based chunking behavior through
  [chunker tests](../src/test/java/uk/gegc/quizmaker/features/documentProcess/application/DocumentChunkerTest.java)
  and [upload media-type tests](../src/test/java/uk/gegc/quizmaker/controller/DocumentControllerFileTypeTest.java).
  Respect the configured size limits and avoid splitting tokens at a fallback boundary.

## AI generation and provider work

- Follow the approved [generation policy](architecture/decision-register.md#related-approved-generation-policy),
  [provider execution runbook](runbooks/ai-provider-execution.md), and
  [generation coverage contract](quiz-generation-coverage.md). Preserve each requested question family and
  validate strictly against the versioned [question contracts](question-contracts.md). Schema validation
  failures stay within the currently approved attempt budget and requested type. Resolve prompt, type, and
  schema from the trusted generation context. Use deterministic parsing for a given payload and contract
  version. Check the
  [schema drift tests](../src/test/java/uk/gegc/quizmaker/features/ai/infra/schema/QuestionSchemaRegistryDriftGuardsTest.java)
  and the closest handler tests.
- Claim authorized work in a short transaction with bounded version checks. Stream the input and invoke the
  provider outside that transaction. Recheck claim, version, and authority before committing the outcome and
  any required durable event. Provider calls, retry waits, and backoff stay outside the transaction. Verify
  this inside a blocked fake provider and use a fresh transaction to prove durable effects or rollback.
  An async method can still run in a transaction, and self-invocation bypasses Spring transaction advice.
- Reuse the owning rate, admission, and persisted budget boundaries. Distinguish temporary and permanent
  failure from unknown acceptance. Reconcile uncertain outcomes before repeating paid work. Follow the
  owning feature's error and billing contract. Preserve the existing progress contract for streaming jobs
  and verify changes against the grouped OpenAPI.

## Attempts and scoring

Use the [execution architecture and its feature evidence](architecture/policy-driven-quiz-execution.md).
Keep domain scoring deterministic and free of I/O. Supply versioned inputs from the application boundary.
Preserve captured revisions, approved lifecycles, and compatibility boundaries. Follow the feature transaction and lock order in
start, resume, submit, and result changes. Reuse the
[canonical start integration tests](../src/test/java/uk/gegc/quizmaker/features/attempt/start/AttemptStartMySqlIntegrationTest.java)
for guidance on real writes, replay, conflicts, and rollback.

## Tests

Use the [testing guide](testing-guide.md) for test layer selection, supported runtime, exact commands,
and required evidence. Prefer JUnit 5 for pure rules, MVC slices or standalone MockMvc for HTTP, JPA slices
for repository behavior, and real MySQL integration for constraints, transactions, and lock interleavings.
Use `BaseIntegrationTest` only when the full context is relevant. Round-trip stable wire DTOs with Jackson
when serialization is the behavior under test. Use provider doubles that can produce the actual response
and failure shapes, and make each test independent of test execution order.
Cover validation, authorization, compatibility, failure, and idempotency at the affected boundary. Assert
observable behavior and persisted effects where relevant.

Use the [test naming and structure guidance](testing-guide.md#naming-and-structure), AssertJ, parameterized
cases for input matrices, and small builders or scoped fixtures. Make database seeding local to the
scenario. Demonstrate actual effects with fresh reads when testing rollback or concurrent writes. Use
[TestClockConfig](../src/test/java/uk/gegc/quizmaker/config/TestClockConfig.java) or controlled clocks
for fixed-time tests. Use reached synchronization points for overlap and compare timestamps at the
precision the database or contract supports.
