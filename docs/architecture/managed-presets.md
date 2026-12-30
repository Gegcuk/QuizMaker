# Managed quiz presets

Anna publishes a 45-minute exam preset. Ivan starts an exam with version 1.
Anna edits the draft to 60 minutes and publishes version 2. **Ivan still has
45 minutes.** A new unbound exam using the latest eligible version gets 60.
An assignment pinned to version 1 keeps 45 even for a learner starting tomorrow.
Anna cannot retire version 1 while either binding needs it.

This is the [#680 decision record](https://github.com/Gegcuk/QuizMaker/issues/680)
for [policy resolution](https://github.com/Gegcuk/QuizMaker/issues/474) in
[#472](https://github.com/Gegcuk/QuizMaker/issues/472). The example describes
the intended behavior once those consumers support managed versions. The
[executable examples](#executable-examples) separate publication, selection
and the rules captured at start.

## What exists today

| Boundary | Current behavior and compatibility requirement |
| --- | --- |
| [Practice catalogue](../../src/main/java/uk/gegc/quizmaker/features/attempt/application/impl/AttemptPresetServiceImpl.java) | The only advertised practice preset is the immutable, platform-owned `FREE_PRACTICE/v1`. Unknown references fail. Keep its [golden definition](../../src/test/resources/attempt-presets/free-practice-v1.json) and explicit legacy mapping. |
| [Ordinary start](../../src/main/java/uk/gegc/quizmaker/features/attempt/application/impl/AttemptStartServiceImpl.java) | The ordinary flat public practice path binds that preset for an eligible owner or full editor. The mapper can return `ChoiceRequired` for supplied alternatives. A real source of creator-authorized choices and the take-only start still belong to #833. |
| [Resolver](../../src/main/java/uk/gegc/quizmaker/features/attempt/application/impl/AttemptPolicyResolverImpl.java) and [snapshots](policy-driven-quiz-execution.md#immutable-resolved-policy-snapshot-storage-518) | Typed choices, per-field provenance and immutable evidence already exist. A supported Java value alone cannot authorize an override or activate a mode. |
| [AssignmentContract.PolicyReference](../../src/main/java/uk/gegc/quizmaker/features/assignment/domain/model/AssignmentContract.java) | V109 was extended by V192, V199 and [V201](../../src/main/resources/db/migration/V201__bind_assigned_completion_activities.sql). Both drafts and published assignments constrain version 1 to `FREE_PRACTICE`, `FORMAL_EXAM`, `ASSIGNED_SCENARIO` or `ASSIGNED_COMPLETION_ACTIVITY` with their matching settings. Reject a managed reference until both validation and storage support it. |

## Ownership and visibility

[D34](decision-register.md#d34), approved 20 August 2026, keeps control with
the publisher of each resource. Check the authenticated actor, installation,
current resource authority and applicable membership on every operation,
including list, preview and replay. Resolve the owner on the server.

| Scope | Who can see published versions | Who can publish and retire |
| --- | --- | --- |
| `PLATFORM` | Global visibility | An authorized platform administrator with publication authority |
| `ORGANIZATION` | Current members with the dedicated preset permission in the owning organization | A current member with the dedicated publication permission there |
| `PERSONAL_AUTHOR` | Private to the owner by default | That owner within their authorized resources |

Keep drafts within their author's authorized scope. Apply the same visibility
filter before pagination and on direct lookup. An inaccessible private version
must look absent. A public definition grants no editing or launch rights.
Personal presets cannot bypass organization limits or be shared across scopes.
An authorized learner receives only the permitted launch choices, never access
to the underlying private catalogue.

## Resolution and preview

The owner approved [A03](decision-register.md#a03), [A04](decision-register.md#a04)
and [A05](decision-register.md#a05) on 20 August 2026. The limits below apply to
managed presets. [A02](decision-register.md#a02) and [D06](decision-register.md#d06)
preserve the built-in practice version. When a client omits preferences, keep
the selected preset and authorized author values.

1. Establish the [authorized launch context](policy-driven-quiz-execution.md#authorized-launch-context)
   before applying preferences. Resolve the exact published definition and
   content revision. Enforce platform safety, immutable structure, assignment,
   audience and approved accommodation constraints throughout composition.
2. **Author, A03.** Start from the published values. Accept only supported
   typed fields explicitly allowed for this actor and version. Eligible fields
   are total duration, attempt count, question count or percentage, question
   and option ordering, participant capacity mode and value, permitted disclosure
   categories, review window and practice hints. Validate bounds and combinations.
   An omitted field inherits its value. Reject an unlisted field or arbitrary
   policy JSON. No override can change identity, access, capability scope,
   immutable content, schema or algorithm versions, integrity checks, command
   identity or failure semantics.
3. **Participant, A04.** In practice, accept only choices allowed by both
   the preset and the author. Question order can be `AUTHORED` or
   `SHUFFLED_PER_ATTEMPT`. Option shuffling respects pinned options,
   `shuffleAllowed`, authored order and case blocks. Hints can be on or off
   within the [authored hint rules](https://github.com/Gegcuk/QuizMaker/issues/687).
   A requested count must be an integer from 1 to 100, within the allowed
   range and no greater than the eligible bank or either maximum. Reject
   invalid types and out-of-range requests.
   Formal presets expose no participant overrides by default. No participant
   can alter access, timing, grading, pass thresholds,
   attempts, release, review visibility or [answer retries](decision-register.md#d12).
4. Validate the complete result centrally. Record the effective values, exact
   versions, canonical representation, hash and source of each field in the
   attempt snapshot. An explicit permitted choice has participant provenance
   even if it restores the preset value. Omission keeps the preceding source.
   Reject duplicate sources, duplicate settings within one source and
   unsupported versions.

### Preview findings

For the same revision, version, constraints and authorized inputs, the canonical
resolver must give the same findings and effective hash on success. Return only
bounded corrective fields appropriate to the caller. Audit moderator access.
Preview creates no attempt, form, snapshot, clock, allowance use or publication.

| Situation | Consequence |
| --- | --- |
| Valid policy with a local restriction, such as one pinned option under permitted shuffling | A warning can explain why that option stays fixed. Preserve the constraint. The policy is still valid. |
| Forbidden override, invalid combination, excessive count or unsupported version | Hard error. No usable result or partial publication. A warning can never authorize a prohibited value. |
| Missing authority, wrong organization or invisible resource | Deny without confirming private existence. Return no findings or hash. |
| Unavailable evidence, stale inputs or failed mandatory audit | Stop. Refresh authoritative inputs before acting. A previous preview cannot authorize publication or start. |

Keep candidate identities, answer keys, accommodation reasons and internal
provenance out of responses. Recheck all relevant inputs at commit, including
any concurrent deprecation or withdrawal.

## Version lifecycle

[A05](decision-register.md#a05) preserves the meaning of historical attempts.
The preset owner maintains draft revisions, immutable publications and lifecycle
history. Assignments own their exact references. Attempts own resolved snapshots.
Review, certificate and retention owners supply protected-use evidence.

| Operation | Required effect |
| --- | --- |
| Edit and publish | Check expected draft revision and publication authority. Validate, canonicalize and hash once per publication. Uniquely bind the scoped preset ID and version to the definition, draft revision, owner and provenance. Concurrent identical submissions of that revision converge on one publication. Names are display fields. |
| Supersede | Record one exact published successor of the same preset in the same scope. Reject self-links, cycles and conflicting successors. Preserve the old definition and hash. |
| Deprecate | Mark the version outdated. Preserve authorized inspection, historical identity and exact bindings. |
| Select | For a new unbound use the server selects the latest eligible published, non-retired version. An assignment keeps its exact binding. A resumed attempt uses its saved snapshot. Never repair a missing, corrupt or unsupported saved version by substituting another. Raise an operational incident. |
| Retire | Recheck current publication authority and prove the absence of protected attempts, assignments, reviews, certificates, retained evidence, legacy dependencies and active holds. Missing, incomplete, stale or unavailable proof blocks retirement. Keep history and remove the version from future selection. Age alone never qualifies. |

Serialize the final use check with every writer acquiring a reference to that
version. If binding commits first, retirement fails. If retirement commits
first, the new binding fails. Check the prior lifecycle state under the same
transaction so competing transitions cannot both win. Reuse publication
authority for retirement as specified in [#708](https://github.com/Gegcuk/QuizMaker/issues/708).
No administrator may bypass a protected use. A live assignment pointing to a
retired version contradicts the retirement proof. Stop execution and report
the inconsistency. Keep the original definition available for authorized
historical inspection without substituting the successor.

Bind the actor's command key to the operation, scope, expected revision and
canonical input. Check current authority before returning an acknowledgement.
An exact retry returns the original committed outcome after
restart, even if the draft has advanced. A changed request under the same key
conflicts. A fresh stale edit also conflicts. Commit the change, receipt and
[required audit evidence](policy-driven-quiz-execution.md#internal-execution-audit-evidence-and-export-698)
together. Roll back on failure. Reconcile an uncertain commit using that same
identity before repeating work. Denial and replay add no applied transition.

Use additive storage and indexed, scoped lookups. Follow the
[retention and hold rules](retention-and-erasure.md#delivery-boundaries).
Never infer a version for legacy rows. During partial rollout keep unsupported
operations disabled. On rollback stop new managed changes, retain earlier
definitions and readers, and repair forward without rewriting history.

## Launch and compatibility

The [21 October launch decision](decision-register.md#access-aware-start) and
[22 October refinements](decision-register.md#full-rights-practice-authority)
in 2026 distinguish choosing an authorized policy from changing its settings.
For example, a learner can choose an offered timed assessment without having
permission to edit its duration.

Follow the [#600 receipt contract](policy-driven-quiz-execution.md#dark-atomic-authenticated-all-start-600).
Check current account and resource authority before looking up a receipt.
Compare the original request, including whether a selection was supplied.
On an exact retry, verify continued access to the **saved** policy before
returning the original acknowledgement. Resolve today's alternatives only
for a fresh command. Changing the selection or launch context under the same
key conflicts even if both requests would select the same policy.

| Situation | Decision and effects |
| --- | --- |
| LAUNCH-01 · ordinary owner or full editor | Require current authority over this quiz's questions **and** correct answers. A role, metadata edit or partial grant is insufficient. Default to untimed practice. Withhold the solution until immutable acceptance, then immediately show that item's verdict, score, correct answer and available explanation. Keep other items protected. |
| LAUNCH-02 · take-only learner | No permitted policy means no start. Preserve an unambiguous supported launch. For [multiple ambiguous choices](decision-register.md#ambiguous-ordinary-policy-selection), return only safe authorized alternatives. Create no placeholder, attempt, form, snapshot, allowance use, clock or start event. A successful selection starts exactly once. |
| LAUNCH-03 · formal assignment | Enforce the saved assignment version, limits, timing and release, even for the owner. An ordinary practice request cannot override it or satisfy the assignment. |
| LAUNCH-04 · stale offer | Recheck current access and the exact chosen policy at start. Deny a revoked selection even if one other choice remains. A concurrent revocation and start must serialize. No partial writes. |
| LAUNCH-05 · legacy `TIMED` | With the [quiz timer explicitly disabled](decision-register.md#legacy-timed-with-disabled-timer), map only an unambiguous authorized untimed choice. Ignore inactive duration. Never drop required timing or infer permission from the mode. Unknown or invalid configuration cannot supply a default. |
| LAUNCH-06 · active timer | Use the captured timer across edits, reconnect and retries. Reconcile the original command before another start. Only the saved policy may permit a pause. Untimed practice requires a separately authorized new attempt. |

### Future HTTP contracts

These operation and schema names are proposals for the owning issues. Keep
each operation in one [OpenAPI group](../../src/main/java/uk/gegc/quizmaker/shared/config/OpenApiGroupConfig.java).
Verify full and grouped schemas, examples and `/api/v1/api-summary` on delivery.

| Group and owner | Operations and schemas | Required checks |
| --- | --- | --- |
| `quizzes` · [#665](https://github.com/Gegcuk/QuizMaker/issues/665) | `createPresetDraft`, `readPresetDraft`, `updatePresetDraft` with `PresetDraftInput` and `PresetDraft`. `publishPreset` uses `PublishPresetRequest` → `PublishedPresetVersion`. | Exact scope, typed definition and expected draft revision for edit and publication. Idempotent writes. |
| `quizzes` · #665 | `listPresetVersions` → `PresetVersionPage` and `readPresetVersion` → `PublishedPresetVersion` | Bound the page size. Order by stable preset ID and version. Recheck access on every page. Bind cursors to scope and lifecycle filters. Never resolve by display name. |
| `quizzes` · [#666](https://github.com/Gegcuk/QuizMaker/issues/666) | `previewPresetCompatibility` uses `PresetPreviewRequest` → `PresetPreviewFindings` | Exact revision, preset version and authorized constraints. Read-only, no start command. Restrict author and moderator detail independently. |
| `quizzes` · #708 | `supersedePresetVersion`, `deprecatePresetVersion`, `retirePresetVersion` use `PresetTransitionRequest` → `PresetTransitionReceipt` | Version, expected lifecycle state, command identity and exact successor for supersession. No bulk retirement. |
| `attempts-v2` · [#833](https://github.com/Gegcuk/QuizMaker/issues/833) | `resolveLaunchChoices` → `LaunchPolicyChoices` and `startSelectedAttempt` with `SelectedAttemptRequest` → `SelectedAttemptReceipt` | Safe alternatives for one authorized launch. Recheck the selected version on the canonical idempotent start. |

The proposed RFC 7807 `ProblemDetail` mapping covers malformed input (400), missing authentication
(401), denied operations (403), concealed or absent resources (same 404),
conflicting replay or stale revision (409), invalid policy input (422),
corrupt persisted evidence (500) and unavailable authority, audit, storage or
uncertain commit (503). Return a bounded reason for a protected version without
identifying its dependents. Finalize paths, DTOs and operation-specific errors
in the owning issues. [R01](open-questions.md#oq-r01) leaves the exact choice
response and legacy mapping on the wire open.

Preserve v1 requests, successes and errors. The [public practice operation](../../src/main/java/uk/gegc/quizmaker/features/attempt/api/PublicPracticeStartController.java)
remains an explicit v2 opt-in. Keep ambiguous launches disabled for clients
without choice support. Web and iOS clients use the same server decisions.
Managed authoring, preview, selection and new starts require online authority.
After disconnect, refresh access and reconcile pending commands with their
original keys. A cached preview or offline package grants no managed operation.

## Delivery and verification

The [#474 tracker](https://github.com/Gegcuk/QuizMaker/issues/474) separates
the built-in path (#515–#518) from managed capabilities. #680 supplies the
decision for #665, #666 and #708. Once #665 supplies immutable publications,
preview and lifecycle changes can be verified independently.

| Owner | Evidence required before enabling that behavior |
| --- | --- |
| #665 | Match the built-in golden fixture, `AttemptPolicyResolverTest`, `PolicySnapshotMySqlIntegrationTest` and `AssignmentContractTest`. Test all scopes with authorized and denied MVC controls. On MySQL race duplicate publication, inject a failure after insert, reopen after lost acknowledgement and measure bounded SQL across owners and versions. |
| #666 | Compare deterministic previews with actual resolution. Exercise unknown versions, concurrent changes, denied moderator access, redaction and audit failure. Count zero execution writes. |
| #708 | Map actual references and holds before enabling retirement. On independent MySQL connections prove both retirement/binding orders, stale transition, rollback after a reached write, exact replay after restart and no duplicate audit effect. |
| [#609](https://github.com/Gegcuk/QuizMaker/issues/609), #833 and [#668](https://github.com/Gegcuk/QuizMaker/issues/668) | Reuse `LegacyPracticeMappingTest` and `ResponseAcceptanceMySqlIntegrationTest` for LAUNCH-01 and compatibility. Exercise LAUNCH-02/04/05 through real selected starts and revocation races. Prove LAUNCH-03/06 with formal assignment and timer evidence in `AttemptStartMySqlIntegrationTest`. Check MVC, OpenAPI, legacy and client fixtures before activation. |

The preset service owner monitors bounded operation, schema version, outcome
and latency. Escalate corrupt definitions or snapshot mismatches to execution
operations. Keep identifiers, keys, personal data, answers and private settings
out of logs and metric labels. Rehearse disabling new operations while existing
bindings remain readable and executable. Verify client recovery before rollout.

## Executable examples

Run `python3 -B -m doctest -v docs/architecture/managed-presets.md` from the
repository root. These examples share synthetic facts in reading order.
Labels describe expected decisions independently of their HTTP representation.
The implementation issues supply real authorization, transaction and race tests.

### Publication and protected use

The publication example uses one preset, one actor and a single organization
grant. The actor belongs to both organizations but may publish only in A.
The draft advances from revision 7 to 8. Durations here are in minutes.

```pycon
>>> def authorized(scope, owner, actor, platform=False, memberships=(), grants=()):
...     if not actor:
...         return False
...     if scope == "PLATFORM":
...         return platform
...     if scope == "ORGANIZATION":
...         return owner in memberships and owner in grants
...     return scope == "PERSONAL_AUTHOR" and owner == actor
>>> def publisher(org):
...     return authorized("ORGANIZATION", org, "author", memberships={"A", "B"}, grants={"A"})
>>> publisher("A"), publisher("B"), authorized("ORGANIZATION", "A", "author", grants={"A"})
(True, False, False)
>>> [authorized("PERSONAL_AUTHOR", "author", a) for a in ("author", "other")]
[True, False]
>>> [authorized("PLATFORM", None, "admin", platform=p) for p in (False, True)]
[False, True]
>>> authorized("PERSONAL_AUTHOR", None, None), authorized("unknown", "author", "author")
(False, False)
>>> versions, receipts, published = {}, {}, {}
>>> draft = (7, 45)
>>> def publish(org, key, revision, minutes, audit=True):
...     if not publisher(org):
...         return "denied"
...     if key in receipts:
...         original, version = receipts[key]
...         return version if original == (revision, minutes) else "conflict"
...     if (revision, minutes) != draft:
...         return "stale"
...     if not audit:
...         return "unavailable"
...     if revision not in published:
...         published[revision] = len(versions) + 1
...         versions[published[revision]] = minutes
...     version = published[revision]
...     receipts[key] = (draft, version)
...     return version
>>> publish("A", "first", 7, 45), publish("A", "other", 7, 45), publish("A", "first", 7, 60)
(1, 1, 'conflict')
>>> assignment = 1
>>> snapshot = (assignment, versions[assignment])
>>> draft = (8, 60)
>>> publish("A", "first", 7, 45), publish("A", "late", 7, 45)
(1, 'stale')
>>> publish("A", "next", 8, 60, audit=False), "next" in receipts, len(versions)
('unavailable', False, 1)
>>> publish("A", "next", 8, 60), publish("B", "next", 8, 60), len(versions)
(2, 'denied', 2)
>>> successors, deprecated, retired = {}, set(), set()
>>> def supersede(old, new):
...     if old not in versions or new not in versions or old >= new or old in successors:
...         return "conflict"
...     successors[old] = new
...     return "recorded"
>>> supersede(1, 1), supersede(1, 2), supersede(2, 1)
('conflict', 'recorded', 'conflict')
>>> deprecated.add(1)
>>> def inspect_version(version):
...     return versions.get(version, "unavailable")
>>> def select(eligible, bound=None):
...     if bound is not None:
...         return "unavailable" if bound in retired else inspect_version(bound)
...     return inspect_version(max(eligible - retired, default=None))
>>> snapshot, select({2}, assignment), select({1, 2}), select({2}, 99)
((1, 45), 45, 60, 'unavailable')
>>> select(set()), select({2, 99})
('unavailable', 'unavailable')

```

The operator first sees two protected uses, Ivan's attempt and the pinned
assignment. An absent reference inventory or unknown hold blocks retirement.
After both uses end, consider a new assignment competing with retirement.
Each call below models one committed operation under the same version lock.
The two orders describe the required outcomes for #708's MySQL race tests.

```pycon
>>> references = {1: {"attempt", "assignment"}}
>>> def bind(version, reference):
...     if version not in references or select({version}) == "unavailable":
...         return "blocked"
...     references[version].add(reference)
...     return "bound"
>>> def retire(org, version, held):
...     if not publisher(org):
...         return "denied"
...     uses = references.get(version)
...     if version not in versions or uses is None or uses or held is not False:
...         return "blocked"
...     retired.add(version)
...     return "retired"
>>> retire("A", 1, False), retire("A", 2, False)
('blocked', 'blocked')
>>> references[1].clear()
>>> retire("A", 1, True), retire("A", 1, None)
('blocked', 'blocked')
>>> retire("B", 1, False), retired
('denied', set())
>>> bind(1, "new assignment"), retire("A", 1, False), select({2}, 1)
('bound', 'blocked', 45)
>>> references[1].remove("new assignment")
>>> retire("A", 1, False), bind(1, "late assignment"), references[1]
('retired', 'blocked', set())
>>> select({1}), select({2}, 1), select({1, 2})
('unavailable', 'unavailable', 60)
>>> inspect_version(1), successors[1], 1 in deprecated
(45, 2, True)

```

### Overrides and preview

For this practice version the preset permits hints, the author switches them
off and may allow the learner to restore them. A pinned option stays fixed.
Here the author and preset permit counts up to 20 and 30 respectively.

```pycon
>>> def author_settings(changes):
...     supported = {"hints": {"on", "off"}}
...     if any(value not in supported.get(field, set()) for field, value in changes.items()):
...         return "forbidden override"
...     return (changes["hints"], "author") if "hints" in changes else ("on", "preset")
>>> author_settings({}), author_settings({"hints": "off"})
(('on', 'preset'), ('off', 'author'))
>>> author_settings({"hints": "off", "access": "public"}), author_settings({"unknown": 1})
('forbidden override', 'forbidden override')
>>> def preview(choice, allowed, count, bank, pinned=False, author_max=20, preset_max=30):
...     if type(count) is not int or not 1 <= count <= min(100, bank, author_max, preset_max):
...         return "invalid count"
...     if choice is not None and choice not in (allowed & {"on", "off"}):
...         return "forbidden override"
...     hints = author_settings({"hints": "off"}) if choice is None else (choice, "participant")
...     return hints, "pinned option stays fixed" if pinned else "valid"
>>> preview(None, set(), 20, 21)
(('off', 'author'), 'valid')
>>> preview("on", {"off"}, 10, 20)
'forbidden override'
>>> preview("on", {"on", "off"}, 10, 20, pinned=True)
(('on', 'participant'), 'pinned option stays fixed')
>>> [preview(None, set(), n, bank) for n, bank in [(0, 20), (21, 40), (10, 9)]]
['invalid count', 'invalid count', 'invalid count']
>>> [preview(None, set(), n, 20) for n in (True, False, 1.5, 10.0, "10", None)]
['invalid count', 'invalid count', 'invalid count', 'invalid count', 'invalid count', 'invalid count']
>>> [preview(None, set(), n, 110, author_max=110, preset_max=110) for n in (100, 101)]
[(('off', 'author'), 'valid'), 'invalid count']

```

### LAUNCH-01 and LAUNCH-02 · Choose before starting

Each label below stands for an exact policy version. The two practice offers
have different identities even when both are untimed. The server supplies
current rights and grants. The synthetic store uses one row per committed
start to represent its attempt, form, snapshot, allowance charge when required,
clock if timed and start event. A choice response never enters that store.
Each distinct key represents an independent eligible learner or opportunity.
Repeated keys refer to the same learner and opportunity throughout.
Within that scope the only varying request fields are the route and optional
selection. Current grants and server time are independent inputs. For the
assignment route the server supplies exactly one bound policy. Times below
are minutes from a fixed origin.

```pycon
>>> from collections import namedtuple
>>> Rules = namedtuple("Rules", "minutes feedback limit")
>>> practice = Rules(None, "after acceptance", None)
>>> policies = {"default": practice, "A": practice, "B": practice,
...             "exam": Rules(20, "after release", 1)}
>>> full_rights = {"owner", "full editor"}
>>> launch_rights = full_rights | {"take only"}
>>> def ordinary(right, available, selected=None):
...     if right not in launch_rights:
...         return "denied"
...     if selected is not None:
...         return selected if selected in available else "denied"
...     if right in full_rights:
...         return "default"
...     if not available:
...         return "denied"
...     return available[0] if len(available) == 1 else "choose"
>>> def disabled_timer(available, right="take only"):
...     decision = ordinary(right, available)
...     if decision in {"denied", "choose"}:
...         return decision
...     if decision not in policies or policies[decision].minutes is not None:
...         return "unsupported"
...     return decision
>>> CommittedStart = namedtuple("CommittedStart", "request policy rules deadline")
>>> starts = {}
>>> def start(key, right, available, selected=None, *, route="ordinary", now=0):
...     if right not in launch_rights:
...         return "denied"
...     if route == "assignment" and len(available) != 1:
...         return "denied"
...     request = (route, selected)
...     saved = starts.get(key)
...     if saved is not None:
...         if saved.request != request:
...             return "conflict"
...         default_grant = (route != "assignment" and selected is None
...                          and right in full_rights and saved.policy == "default")
...         return "replay" if default_grant or saved.policy in available else "denied"
...     if route == "ordinary":
...         decision = ordinary(right, available, selected)
...     elif route == "assignment":
...         bound = available[0]
...         decision = bound if selected in (None, bound) else "denied"
...     elif route == "legacy TIMED" and selected is None:
...         decision = disabled_timer(available, right)
...     else:
...         return "unsupported"
...     if decision in {"denied", "choose", "unsupported"}:
...         return decision
...     if decision not in policies:
...         return "unsupported"
...     rules = policies[decision]
...     deadline = None if rules.minutes is None else now + rules.minutes
...     starts[key] = CommittedStart(request, decision, rules, deadline)
...     return "created"
>>> offers = ("A", "exam")
>>> [ordinary(role, offers) for role in ("owner", "full editor", "metadata editor")]
['default', 'default', 'denied']
>>> start("owner run", "owner", offers)
'created'
>>> rules = starts["owner run"].rules
>>> def solution_visible(rules, accepted):
...     return accepted and rules.feedback == "after acceptance"
>>> rules.minutes, [solution_visible(rules, accepted) for accepted in (False, True)]
(None, [False, True])
>>> before = starts.copy()
>>> start("selection", "take only", offers), starts == before
('choose', True)
>>> selected = ("selection", "take only", offers, "exam")
>>> start(*selected), start(*selected), len(starts) - len(before)
('created', 'replay', 1)
>>> starts["selection"].rules.minutes
20

```

Ivan starts at minute 10 with only the exam available. The acknowledgement
is lost. At minute 15 the author also offers practice. A fresh request would
need a choice. The original request still refers to the exam due at minute 30.
Explicitly selecting that same exam changes the original request.

```pycon
>>> start("lost ack", "take only", ("exam",), now=10)
'created'
>>> original = starts["lost ack"]
>>> original.policy, original.deadline
('exam', 30)
>>> before = starts.copy()
>>> start("fresh", "take only", offers, now=15)
'choose'
>>> start("lost ack", "take only", offers, now=15)
'replay'
>>> starts["lost ack"] is original, starts["lost ack"].deadline - 15
(True, 15)
>>> start("lost ack", "take only", offers, "exam", now=15)
'conflict'
>>> start("selection", "take only", ("exam",))
'conflict'
>>> start("lost ack", "take only", ("A",)), starts == before
('denied', True)
>>> start("owner run", "take only", offers), starts == before
('denied', True)

```

### LAUNCH-03 and LAUNCH-04 · Assignment and revocation

An assignment's immutable binding takes precedence over ordinary eligibility.
Reject a proposed replacement. The same editor can still start the assignment
under its own rules. For an ordinary launch, losing the selected grant or all
access between offer and start must leave the store unchanged.

```pycon
>>> editor_default = ordinary("full editor", offers)
>>> start("assigned", "full editor", ("exam",), editor_default, route="assignment")
'denied'
>>> "assigned" in starts
False
>>> start("bound", "full editor", ("exam",), route="assignment")
'created'
>>> starts["bound"].rules
Rules(minutes=20, feedback='after release', limit=1)
>>> before = starts.copy()
>>> start("stale", "take only", ("A",), "exam")
'denied'
>>> start("lost", "none", offers, "exam"), starts == before
('denied', True)
>>> start("selection", "none", offers, "exam"), starts == before
('denied', True)
>>> start("valid", "take only", offers, "exam")
'created'

```

### LAUNCH-05 and LAUNCH-06 · Legacy timing and replay

For a new legacy `TIMED` request below, the quiz timer is explicitly off.
First resolve the authorized alternatives, without discarding one merely
because this mapper cannot handle it. A required timer prevents this untimed
mapping. A route change cannot replace an already captured timed start.

```pycon
>>> before = starts.copy()
>>> [disabled_timer(items) for items in [(), ("A",), ("A", "B"), offers, ("exam",)]]
['denied', 'A', 'choose', 'choose', 'unsupported']
>>> starts == before, start("legacy", "take only", ("A",), route="legacy TIMED")
(True, 'created')
>>> starts["legacy"].deadline is None
True
>>> start("legacy", "take only", ("A", "B"), route="legacy TIMED")
'replay'
>>> before = starts.copy()
>>> start("selection", "take only", offers, "A")
'conflict'
>>> start("selection", "take only", ("exam",), "exam", route="assignment")
'conflict'
>>> start(*selected), starts == before, starts["selection"].rules.minutes
('replay', True, 20)

```
