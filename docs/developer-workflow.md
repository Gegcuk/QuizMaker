# QuizMaker Developer Workflow

For a specific issue, start at [Orient and validate](#orient-and-validate).

## Select the next backend issue

### Establish the base

- Identify the primary checkout, remote, integration branch, current branch and HEAD, worktrees, and
  staged, unstaged, and relevant untracked changes. Fetch refs safely and record the exact integration
  SHA. Use that explicit ref for read-only planning when the checkout differs. Preserve the index,
  local working files, and private Postman workspace. Apply the [checkout rules](../AGENTS.md#branch-and-deliver).
- Read applicable `AGENTS.md` files, the [issue selection references](../AGENTS.md#choose-what-to-read),
  relevant feature architecture, and [test evidence](testing-guide.md#choose-the-smallest-correct-test).
  Check current issue bodies, owner comments and discussions, native and written dependencies, PRs, and
  linked implementations. Trace references to [#472](https://github.com/Gegcuk/QuizMaker/issues/472)
  or a documentation branch to the exact reviewed revision or available snapshot.
  Identify conflicting or unverifiable sources. Consult frontend work for a concrete backend contract,
  compatibility, or dependency question. Keep private payloads, credentials, and production data out of evidence.

Evaluate code dependencies, deployment dependencies, and local resource ownership separately.

| Prior work | How to proceed |
| --- | --- |
| Independent PR or CI still running | Plan against the integration ref. After approval, refresh it and start when the primary checkout is available. |
| Merged prerequisite awaiting deployment | Proceed if the next issue is independent of an applied migration, deployed contract, rollout state, or release ordering. |
| Verified documentation-only change | Record deployment as not applicable for that revision. Use the refreshed integration ref for independent work. |
| Required code exists only on an unmerged branch | Prefer another ready issue and identify the missing prerequisite. Follow the [branch rules](../AGENTS.md#branch-and-deliver) if considering a stacked branch. |
| Another task owns the checkout, index, build output, database, or Postman stack | Plan read-only against explicit refs. Coordinate use of the occupied resource before implementation or verification. |
| Prior CI or deployment failed | Determine the impact on the base, contract, and verification. Continue independent work where safe. |

Check deployment when requested or when it affects readiness. Trace the merged PR and SHA through target
ancestry, the triggering CI revision, the artifact, and the rollout evidence. For `workflow_run`, use the
triggering run's `head_sha`. Report CI success, deployment, and feature activation as separate facts. For a
documentation-only revision, verify the [CI classification and expected skip](testing-guide.md#documentation-only-pull-requests-and-pushes).
For other skips, use the workflow evidence to establish the release state and any unresolved dependency.
Pending, failed, or unknown delivery blocks only work that depends on the missing evidence.

### Evaluate candidates

- Apply the [Definition of Ready](github-issue-guide.md#definition-of-ready). Verify that each outcome has
  testable acceptance criteria, explicit scope and exclusions, an accountable data owner, authorization and
  privacy rules, failure and applicable offline behavior, API and data changes, compatibility, sequencing,
  and settled decisions. Distinguish each issue's acceptance criteria from later integrations and gates.
- Trace direct and transitive prerequisites through the actual writers, readers, and consumers for each
  mandatory operation and supported mode on the target ref. A closed issue needs backing implementation
  evidence. A future consumer can be a later integration when the internal outcome is independently useful
  and testable. Identify its current consumer and whether the feature is active.
- Exclude trackers, duplicates, delivered or deferred work, incomplete issues, and work owned by an active
  PR, branch, or chat. Resolve material ownership uncertainty. Compare up to three serious backend candidates
  by impact, urgency, readiness, downstream value, roadmap order, and reviewability. Recommend one and
  explain why it is timely. If none is ready, report specific blockers and the needed refinements. Keep
  selection read-only.

### Propose the outcome

Give the owner a concise proposal in Russian. Use English for repository artifacts, GitHub updates,
commit messages, and Postman content. Preserve exact identifiers, paths, commands, and error codes.
Keep the proposal and in-scope review corrections in the same issue conversation.

1. Link the issue and explain who needs the outcome. Identify a defect, a missing capability, or preventive hardening.
2. Show what happens today through a realistic example tied to code, tests, or runtime evidence.
3. Follow the same person through the proposed outcome and reuse that example in the handoff.
4. Give the exact base SHA, verified prerequisites, controlling decisions, and any dependency on prior work.
5. Give ordered pseudocode for foundation, wiring, behavior, tests, and documentation. Name likely files,
   scope boundaries, and the closest examples to read first, with what to reuse and which failure each step prevents.
6. Identify affected contracts, compatibility, activation limits, and owned follow-ups.
7. Map each acceptance criterion and material risk to evidence. Name reusable tests and applicable Postman checks.

Apply the [task and policy approval rules](../AGENTS.md#agree-on-the-work). Surface public contract, data,
dependency, security, infrastructure, and cross-feature changes that need a decision. Batch independent
questions. After approval, refresh the base and mutable prerequisites, recheck checkout ownership, and
continue within the approved scope. If a new decision is required, pause the work that depends on it.

### Plan evidence for material risks

For each applicable risk, state the user or operator scenario, the invariant, and the assertion that would
expose a violation. Reuse existing evidence where it covers the actual boundary. A pure calculation may
only need golden cases and boundary cases.

| Risk | Evidence to plan |
| --- | --- |
| First command, replay, and conflict | Distinguish new, exact retry, and changed input under one command ID. Check identity, scope, captured version, authorization, closure and quota precedence, and durable receipts and effects. |
| Authorization and visibility | Trace commands, reads, lists, resume, replay, and workers as applicable. Pair a denial with a successful control through the same path. Test concurrent grant or revocation when authority must hold through commit. |
| Transactions and contention | Identify isolation, lock order, and authoritative rows. Use real MySQL connections, committed fixtures, and reached barriers to prove conflicting work serializes and independent work commits before a held transaction releases. Distinguish row waits, timeouts, and deadlocks. |
| Rollback and uncertain commit | Inject a fault at a reached write checkpoint and check durable state from a fresh transaction. Where supported, exercise caller rollback and retries after both committed and rolled-back outcomes when acknowledgement is lost. |
| Privacy | Check authorized responses and redaction on success, failure, and replay, including exception chains, logs, metrics, and events where applicable. Prove the relevant path was reached. |
| Historical facts and recovery | Distinguish captured versions from current access. Check supported historical formats, drift in both directions, and which fact is authoritative. Exercise replay and serving guards against a committed pre-deletion snapshot where relevant. |
| Time, background work, migrations, and database cost | Cover clock and precision boundaries, worker progress and restart, representative existing data, and bounded relationship loading or scale evidence on touched database paths. |

Use the [testing guide](testing-guide.md) and [Postman instructions](../postman/AGENTS.md) for the checks
owned by the approved issue.

## Orient and validate

1. Choose the relevant references in the [repository instructions](../AGENTS.md#choose-what-to-read).
2. Read the current issue, its actual prerequisites, and the closest feature implementation and tests.
   Trace the user-visible behavior or reproduce the reported defect. Check for delivery elsewhere,
   open decisions, concurrent work, and client or rollout dependencies.
3. Use the [definition of ready](github-issue-guide.md#definition-of-ready) to identify one testable
   outcome, its scope, authority, failure behavior, compatibility, and activation prerequisites. If the
   outcome already exists, report the supporting code or tests and identify any remaining work.
4. Apply the [task approval rules](../AGENTS.md#agree-on-the-work) before changing the implementation.

## Plan and implement the outcome

Describe the happy path, important failures, and which paths or contracts the change touches.
Identify current data ownership and authorize access through the appropriate resource boundary.
For a public change, plan the request, response, status/error shape, exact OpenAPI group, compatibility
fixtures, and applicable Postman coverage. For persistence, plan request validation, constraints, transaction
participation, concurrency, migration and recovery evidence. Include billing, privacy, and visibility
when affected.

Implement in dependency order. Start with any required additive constraints, then model the invariants,
wire persistence or external ports, implement the application service, and expose the DTOs and HTTP
boundary. Verify that the feature's normal entry point reaches the implementation. Keep the change focused
and use the [backend development guide](agents.md) for area-specific conventions and maintained examples.

## Verify the candidate

Run the smallest tests that prove the changed behavior. Pick the layer from the
[testing guide](testing-guide.md#choose-the-smallest-correct-test), then apply the
[verification gate](testing-guide.md#canonical-verification-gate) for the affected behavior.
Reproduce the original failure where practical and check the corresponding successful control.
Review the complete candidate diff and verify authorization denials, compatibility, and failure effects
where relevant. Use the [documentation-only checks](testing-guide.md#documentation-only-pull-requests-and-pushes)
for prose-only work.

For changed HTTP behavior, compare the real response with the grouped OpenAPI and check discovery.
Use the [Postman instructions](../postman/AGENTS.md) and [local runner guide](../postman/README.md) where
applicable. Confirm the local serving build and run the affected scenarios against that build.

## Deliver and hand off

Follow the [branch and delivery rules](../AGENTS.md#branch-and-deliver).
Before publishing, check the candidate diff and verification inputs for secrets, personally identifiable
information (PII), and sensitive payloads. Keep private run artifacts out of the diff and the handoff.

Explain what the user or operator experiences after the change, using the same example as the proposal
where possible. Record actual evidence, including applicable failures, skips, and pending activation
conditions. Put indispensable manual checks in the handoff and follow the
[repository rule for standalone manual testing documents](../AGENTS.md#preserve-the-engineering-and-verification-gates).
