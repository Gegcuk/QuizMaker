# QuizMaker Developer Workflow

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
