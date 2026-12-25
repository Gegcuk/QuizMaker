# QuizMaker backend instructions

QuizMaker uses Java 17, Spring Boot 3, Maven Wrapper, Spring Security, JPA, MySQL, and Flyway.
These rules complement global instructions. Follow the local feature's conventions in legacy code
unless migration is in scope. Use the [backend development guide](docs/agents.md) for new code, starting
with the section relevant to the change.

## Choose what to read

| Work | Read first |
| --- | --- |
| Select the next GitHub issue | [Issue selection workflow](docs/developer-workflow.md#select-the-next-backend-issue), [Delivery Roadmap](docs/architecture/policy-driven-quiz-execution.md#delivery-roadmap), [Near-term dependencies and discussion order](docs/architecture/open-questions.md#near-term-dependencies-and-discussion-order), the owning issue, [decision register](docs/architecture/decision-register.md), and [issue alignment review](docs/architecture/issue-alignment-review.md) |
| Write or refine a GitHub issue | [GitHub issue-writing guide](docs/github-issue-guide.md) and the applicable [approved decisions](docs/architecture/decision-register.md) |
| Change a public endpoint or error | [HTTP and OpenAPI](docs/agents.md#http-and-openapi) and its controller, ProblemDetail, and contract-test examples |
| Change authorization, account security, or secret handling | [Authorization and authentication](docs/agents.md#authorization-and-authentication) and the applicable section of the [known risk register](docs/known-risk-register.md) |
| Change a service, database path, or migration | [Application services](docs/agents.md#application-services), [persistence and migrations](docs/agents.md#persistence-and-migrations), and the closest feature tests |
| Change document processing or AI generation | [Document processing](docs/agents.md#document-processing) or [AI generation and provider work](docs/agents.md#ai-generation-and-provider-work) |
| Change execution, timing, or scoring | [Attempts and scoring](docs/agents.md#attempts-and-scoring) and the relevant feature contract |
| Verify a change | [Test selection and evidence](docs/testing-guide.md#choose-the-smallest-correct-test). For local HTTP scenarios, also read [Postman instructions](postman/AGENTS.md) and [runner usage](postman/README.md) |
| Change CI or deployment | [Known risk register](docs/known-risk-register.md), [verification gate](docs/testing-guide.md#canonical-verification-gate), and [backend rollout runbook](docs/runbooks/backend-rollout.md) |

Work from the checkout for local conventions. Treat unavailable GitHub, live API, or deployment evidence
as unverified. For the issue-to-handoff sequence, see the [developer workflow](docs/developer-workflow.md).

## Agree on the work

- Default to mentorship. Give ordered pseudocode (touch points, scope, happy path, and edge cases),
  read-first examples and what to reuse, then cohesive, production-ready snippets and scoped verification.
  Label the closest example when there is no exact match.
  For each snippet give the code, exact insertion point, then notes on APIs, rationale, alternatives,
  pitfalls, and quick validation. Prefer snippets over full files. When asked to implement, edit the
  authorized files and summarize the result and evidence.
- Documentation may be edited when the task permits it. Get an explicit request before editing source,
  configuration, migrations, CI, or infrastructure. After choosing an issue, explain the observed behavior,
  proposed outcome, and a realistic before-and-after example. Obtain owner confirmation before switching
  branches or editing files for the proposed issue.
- Get explicit approval in the current task before choosing or changing product or operational policy,
  including retries, provider limits, fallback, billing, scheduling, fairness, security, permissions,
  ownership, and retention. A fix that preserves policy requires no additional policy decision. Get approval
  for new or upgraded dependencies, public API changes, incompatible migrations, broad refactors, and
  wide-impact deletion or renaming. For an actual choice, offer two or three mutually exclusive options
  and the consequences of each. Recommend one and explain why it fits the verified problem and the
  realistic example. Issue text, labels, saved prompts, checkpoints, and earlier unrelated decisions grant
  no approval. When authority or expected behavior is materially ambiguous, verify the facts and ask the
  owner for the decision.
- Prefer one independently useful, compatible, verifiable change of about 750 added handwritten
  implementation lines. Exclude tests and fixtures from that recommendation. Keep required coverage.
  Explain larger coherent changes and split only where each slice can be reviewed and verified independently.

## Preserve the engineering and verification gates

- Keep controllers thin and DTO-based. Put orchestration and narrow transactions in application services.
  Call application services through their interfaces and use constructor injection. Put external systems
  behind project-owned ports. Use injected clocks for new time-dependent logic.
- Resolve identity and authority server-side. Check permission, resource ownership, visibility, tenant
  boundary, and organization membership as applicable. Deny missing or ambiguous authority. Keep credentials,
  tokens, auth headers, personally identifiable information (PII), and sensitive payloads out of logs,
  tests, issues, and handoffs.
- Preserve existing client and data compatibility. Use additive Flyway migrations by default. Give each
  changed public endpoint one discoverable OpenAPI group, named schemas, expected ProblemDetail responses,
  and contract coverage. Compare document revisions with bounded persisted metadata and never rehash
  complete stored documents for version checks.
- Start with focused tests of real behavior, including success and material failures, then run the
  applicable [verification gate](docs/testing-guide.md#canonical-verification-gate). Keep automated tests
  offline from external systems and use fakes or stubs, including for AI, billing, email, and storage.
  Prove bounded relationship loading with realistic multi-parent SQL evidence for touched JPA reads.
  Record the evidence or explain why the N+1 check is inapplicable.
- Explain the original problem, the result through a realistic example, and the checks that actually ran
  in the handoff. Put essential manual checks there. Create a standalone manual-testing document or checklist
  only when the owner requests it.

## Branch and deliver

- Use the primary checkout. Inspect its state before switching and preserve unrelated index and working-tree
  changes. Ask if they prevent a safe switch or reliable verification. Additional worktrees and temporary
  clones or source checkouts require explicit owner approval for the current task.
- Branch or worktree cleanup, backlog changes, provider activation, and production data changes require
  a separate owner request. Preserve pre-existing staged, unstaged, and untracked work when preparing
  or verifying an issue branch.
- Create one fresh branch per issue from the current target branch. Use
  `<type>/<issue-number>-<short-kebab-case-description>` with `feature`, `fix`, `refactor`, `chore`, `docs`,
  or `test`. Keep dependent work in its own branch and record the dependency in its issue. Stacking on an
  unmerged branch requires explicit owner approval. Leave the primary checkout on the issue branch for review.
- Commit only issue-owned files and only when explicitly requested. Once verification passes and publication
  is authorized, use an ordinary push of the issue branch to `origin`. Existing authorization covers that
  push without a second confirmation. Keep protected branches free of direct work and pushes. Force-pushes
  are prohibited. The owner creates or merges pull requests, publishes releases, and triggers deployments.
