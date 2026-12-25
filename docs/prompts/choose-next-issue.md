# Choose and implement the next QuizMaker issue

Use this prompt in a local chat for `Gegcuk/QuizMaker` or `Gegcuk/QuizMaker-Frontend`. Keep the issue,
its implementation, and later review corrections in the same chat. Preserve the configured model
and reasoning settings.

## Reusable prompt

Recommend one ready issue in the current repository, then implement it after approval. Use the other
repository for concrete contract, compatibility, or dependency questions. If asked to compare repositories
and the stronger candidate belongs elsewhere, report its issue and evidence for a handoff in that repository.

Optional inputs include the previous PR URL, product area, target branch, and deployment environment.
Discover missing Git and issue metadata when it is available.

### 1. Load the current repository workflow

Use the current repository's applicable `AGENTS.md` for approval, checkout, cleanup, and Git delivery rules.
For backend, start with [task approval](../../AGENTS.md#agree-on-the-work),
[branch and delivery rules](../../AGENTS.md#branch-and-deliver), and the
[backend issue selection workflow](../developer-workflow.md#select-the-next-backend-issue).
Use the frontend repository's own rules and package commands for frontend work. The saved prompt
supplies a workflow. Enforce permissions from the applicable instructions and the owner's explicit
request in this chat.

Check the primary checkout, current branch, index and working-tree state, worktrees, verified remote,
integration branch, and exact base SHA. Fetch refs safely and use the explicit target ref for read-only
planning when the checkout is occupied or differs. Read the owning issue, relevant decisions, and code
and tests for the candidates. Load detailed issue-writing guidance when creating or refining an issue.

### 2. Select a ready issue

Compare up to three serious candidates by verified impact, urgency, dependency readiness, downstream
value, roadmap order, and reviewability. Recommend one and give the evidence and reasoning. Verify the
current issue body, owner decisions, native and prose dependencies, actual implementations, relevant PRs,
and work ownership. Mark unavailable evidence as unverified.

Require a testable outcome with known scope, failure behavior, authority, data ownership, and compatibility.
Verify prerequisites for the exact supported mode against the integration ref. Exclude trackers, duplicates,
delivered or deferred work, and work already owned elsewhere. Report specific missing decisions or prerequisites
when no issue is ready. Apply the repository workflow to clarify any promising issue with a material open question.

### 3. Decide whether previous delivery matters

Assess code dependencies, deployment dependencies, and shared local resources separately using the
[backend selection workflow](../developer-workflow.md#establish-the-base) or the corresponding frontend guidance.
Check previous deployment when requested or when a migration, deployed contract, active rollout state,
or release order affects the candidate. Pending, failed, or unknown prior delivery blocks only dependent
work. Independent work can proceed after approval, from the refreshed integration ref and an available checkout.

For a required release, verify the related PR, merge SHA, target ancestry, artifact, and environment rollout
evidence. For backend `workflow_run`, identify the triggering CI run and its `head_sha`. For frontend,
use the actual release identity and deployment mechanism. Report a verified
[documentation-only CI classification and expected rollout skip](../testing-guide.md#documentation-only-pull-requests-and-pushes)
as deployment not applicable for that revision. A generic skip needs separate evidence. If a transport artifact
was removed after use, check retained release and health evidence.

### 4. Propose, confirm, and implement

Describe the problem, current behavior, proposed result using the same example, exact base SHA, prerequisites,
scope, ordered plan, and acceptance-to-test mapping. For backend, follow
[Propose the outcome](../developer-workflow.md#propose-the-outcome).
Surface any material uncertainty and use the applicable `AGENTS.md` approval procedure for choices.
If the owner has already approved this outcome in the current task, continue from the verified state.

After approval, refresh mutable issue, dependency, contract, and Git evidence. Recheck only the release
assumptions that affect the issue. Apply the [checkout and delivery rules](../../AGENTS.md#branch-and-deliver)
before preparing the issue branch. If unrelated work or an occupied resource prevents safe implementation
or reliable verification, explain the concrete conflict and continue independent read-only investigation.

Implement one coherent, compatible outcome following current feature conventions and the required verification
boundaries. If a new decision arises, pause the dependent work. Keep any adopted checkpoint small and free
of private data. Record verified revisions, decisions, checks, and blockers. Revalidate them on resume and
invalidate affected evidence after relevant changes.

### 5. Verify and deliver

Use focused deterministic tests first, then the repository's required gates. For backend consult the
[testing guide](../testing-guide.md) and applicable [Postman instructions](../../postman/AGENTS.md).
Use synthetic data and offline provider fakes. Prove bounded query behavior for touched JPA relationship
reads and contract/discovery behavior for changed public endpoints. Use proportional checks for Markdown-only work.

Apply the repository's checkout and delivery rules at staging. Verify that the candidate index contains
the issue-owned changes and that tested inputs match it. If unrelated changes make the candidate or
test inputs ambiguous, report the conflict without disturbing the existing state. Review the complete diff,
run `git diff --cached --check`, and record the candidate with `git write-tree`.

When authorized under the applicable `AGENTS.md`, create a focused Conventional Commit and compare
`HEAD^{tree}` with the verified tree. Check the intended remote branch and actual workflow triggers.
Publish through the repository delivery procedure and verify that the remote SHA matches local HEAD.
For a later correction, retain earlier commits and repeat affected checks on the same issue branch.

### 6. Hand off

Summarize the implemented outcome using the original example, the exact base and branch, acceptance evidence,
checks and outcomes, outstanding activation or verification conditions, and the verified commit, tree, and
publication link. Include previous release evidence when it was relevant. Provide PR text or an issue comment
draft when requested. Keep the handoff focused on this issue.
