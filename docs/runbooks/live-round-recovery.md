# Live round recovery

The individual Live recovery worker closes an open round whose stored deadline
has passed. If a 30-second round opens at 10:00:00 and processing resumes at
10:00:45, its effective close time is 10:00:30. The worker preserves accepted
responses and uses the same round version and lock as host commands. The host
still opens the next round.

## Configuration

Keep the worker off until the applicable Live conformance and activation checks
in [#671](https://github.com/Gegcuk/QuizMaker/issues/671) pass. V163 is additive.
During a rolling update, reconciliation can find an older writer's transition
and rebuild its index entry from the journal. It also repairs a missing or
incorrect deadline when the indexed version already matches. Recovery latency
can include the time needed to revisit that session. V163 retains
`ix_live_recovery_missing` for the first recovery worker, which names it in its
bootstrap query. Use a forward fix after enabling recovery and preserve
transition and response history.

An approved installation needs all three worker properties.

- `quizmaker.live.recovery.enabled=true`
- `quizmaker.live.recovery.batch-size` from 1 to 100. One poll examines up to this
  many sessions for index repair and up to this many due rounds in separate scans.
- `quizmaker.live.recovery.poll-delay` as a positive duration of at least 1 ms,
  for example `PT1S`. Select the interval from measured database and worker
  capacity. There is no default interval or new participant timing guarantee.

Avoid manually editing the work columns. MySQL time and the stored deadline
determine eligibility even when a worker or client clock differs. Phase changes
update the work index in the same transaction in current writers. Each pass
captures its upper key before paging and starts over when it reaches that key.
A busy session can be retried on the next pass even as later deadlines arrive.
Scan positions can be lost safely on a restart. The saved system command survives
a failed closure, and an exact command receipt remains in the transition journal
after success.

## Operations signals

- `quizmaker.live.recovery` counts scan outcomes, index reconstructions, processed
  deadlines, conflicts, busy work and failures by operation, outcome and format.
- `quizmaker.live.recovery.lag` measures observed age of a due candidate when a
  worker attempts it. The committed outcome proves a closure. The delay alone
  does not prove a closure or an extension of the answer window.
- `quizmaker.live.snapshot.read` reports unavailable or unsupported committed
  state by outcome and format. Participant snapshots read the current committed
  facts directly, so there is no background snapshot queue to drain.

Repeated unavailable outcomes warrant checking MySQL connectivity and transaction
health. An unsupported version warrants checking the running writer versions and
the stored transition format. Preserve the authoritative records when investigating.
After restoring the dependency, observe a successful ordinary scan. Metrics and
worker logs omit session IDs, participant IDs, credentials and answer content.

The snapshot source uses current account and membership authority and needs a
standalone read transaction. Callers can read before starting their own
transaction or after it completes. The opt-in HTTP recovery operations use the
same participant projection and also offer a host view.

## Ordinary early close

The internal host command `LiveRoundService.closeEarly` uses the current opening
version. `ANSWERS_PENDING` means an eligible active member still owes an answer.
For example, if Vera answered and Boris lost his connection, Anna must wait for
Boris's answer, his committed departure, or an authorized removal before closing
early. An empty waiting set permits the explicit command. `ROUND_DUE` means the
saved deadline was reached. Use the existing due-close path. After an unknown
commit outcome, repeat the same command ID and expected version with current host
authority. `quizmaker.live.round` reports `host_close_early` with bounded outcome
and format tags.

V173 widens the round journal constraint for `HOST_CLOSE_EARLY`. Existing
transition rows and the previous write shapes remain valid. Upgrade every round
reader and writer before invoking the new command. Earlier application versions
cannot interpret that operation once written. After the first early-close row,
use a forward fix that understands `HOST_CLOSE_EARLY` and preserves the journal,
recovery index and outbox. The integrated activation gate is #671.

## Committed round notifications

V165 adds the internal #587 outbox. A current writer queues one notification
when it opens or closes a round. A transport outage leaves the committed round
intact. The dispatch head and retry budget survive process restart. Standings
and participant reads continue to use their existing sources.

`quizmaker.live.outbox.enabled` defaults to off. An explicitly enabled worker
requires a `LiveEventTransport` bean. Delivery runs on its own scheduler thread,
so a blocked adapter leaves the default scheduler available for round recovery.
Its `batch-size` defaults to 16 and accepts 1–100 heads per poll. Its `poll-delay`
defaults to 1000 milliseconds. Each claim
allows 30 seconds for the adapter to finish. An abandoned claim becomes eligible
after the lease and the applicable backoff. A stale worker cannot acknowledge
a new claim. For an uncertain handoff, the adapter must reconcile or deduplicate
using the original event ID, including across adapter restarts. Exhaustion after
an uncertain handoff preserves that uncertainty in the reason code.

Use the following signals in installations where dispatch has been enabled:

- `quizmaker.live.outbox.delivery` counts accepted publications, retries,
  uncertain retries, stale claims and dead letters by bounded outcome and reason.
  The `format` tag is `1` for validated v1 events, `unsupported` for unreadable
  versions and `unknown` when the event record is missing.
  Use the dead-letter count to track observed transitions.
- Alert while `quizmaker.live.outbox.quarantine.present` is `1`. The worker
  reads persisted quarantine state after polling, even when it finds no work.
  The signal survives restart and loss of a quarantine commit acknowledgement.
  V166 indexes the lookup. The stream row retains its reason and quarantine
  time for an authorized database investigation.
- `quizmaker.live.outbox.pending.streams` counts streams with a head, capped at
  1001, including quarantined streams. `quizmaker.live.outbox.oldest.seconds`
  records the age of the oldest head. A growing backlog or rising age warrants
  checking the adapter and storage. `quizmaker.live.outbox.publish.lag.seconds`
  measures age from the saved MySQL enqueue time. The acknowledgement takes
  the MySQL time sample after acquiring the claim lock, then records it after
  commit.

For `unsupported_format` or `missing_event`, verify the running writer and
consumer revisions and retained round evidence. For a permanent, exhausted or
uncertain transport failure, verify adapter health and the downstream acceptance
receipt. Keep the affected stream stopped until an authorized recovery path is
available. Preserve the event and domain evidence for diagnosis. Metrics and
worker logs omit event, session and participant IDs, credentials and content.

Before public activation, roll out the additive schema and all current round
writers, verify audience authorization and adapter deduplication, and prove
snapshot recovery for historical gaps in #657. Confirm enforcement of the
approved 90-day raw Live event lifecycle from #664 independently of the shorter
client resume window. #671 owns that activation evidence. Use a forward fix
while preserving committed evidence if a rollout needs recovery.

## HTTP snapshot and resume

`quizmaker.live.resume.enabled` defaults to off. Local verification also enables
`quizmaker.live.join.enabled`. See the `live` OpenAPI group for participant and
host paths, headers, and response schemas. A browser installation with its own
CORS allowlist must allow `X-Live-Resume-Cursor`. Instances serving the same
traffic derive the cursor signing key from the existing auth rate-limit key.
If that key rotates, existing cursors fall back to a new authorized snapshot.

A resume response always includes current state. `REPLAY` carries at most 64
ordered notifications. `SNAPSHOT` carries an empty event list, including after
cursor expiry at 15 minutes, an older writer's gap, or an unsupported outbox format.
Use `quizmaker.live.resume.read` by `outcome` and `format` to identify resets,
gaps, oversized windows, unavailable reads and denied requests. Database failures
during access checks or replay record `unavailable` for both roles. An unsupported
format in the latest authoritative round transition returns HTTP 503 and records
`unsupported_transition_version`. An unsupported outbox event records
`unsupported_version` and returns the current snapshot. The summary
`quizmaker.live.resume.oldest.event.lag.seconds` measures the age of the first
event in each nonempty replay using MySQL's UTC clock at the start of the replay
query. The short cursor window does not delete events.

## Individual Live event stream (#1006)

The SSE transport serves one Live application instance. Enable
`quizmaker.live.sse.enabled` together with `quizmaker.live.join.enabled`,
`quizmaker.live.resume.enabled` and `quizmaker.live.outbox.enabled` for local
verification. The SSE switch defaults to off. Apply V175 before enabling the
adapter. Existing outbox rows and their writers remain compatible with the
nullable acceptance timestamp.

Open the participant or host `GET .../events` route in the `live` OpenAPI
group. Send the existing bearer and participant grant in headers. A browser
client can use streaming Fetch to set both headers. On the `:ready` comment,
request the corresponding snapshot or resume endpoint to reconcile events
committed while connecting. Events carry the outbox ID, round sequence, format
version and type. Use HTTP resume on reconnect or a gap. SSE has no historical
replay. The transport closes connections after access expires or is removed,
when it cannot verify access, or when a connection falls behind its bounded
queue. Heartbeat comments keep idle streams alive and allow the server to
detect disconnection. A reverse proxy must forward the stream without buffering.
Subscription, heartbeat, and delivery checks use short database transactions.
An idle HTTP stream releases the database connection to the pool.
Closing an HTTP response runs on a writer or closer, so a slow flush does not
hold the dispatcher. The heartbeat retries a close if the closer is at capacity.

The adapter records acceptance on the existing outbox row before handing the
notification to connected clients. A locked pending row gives way to other
rooms and follows the existing dispatch retry schedule. The adapter bounds
its wait for acceptance inside the claim lease. If that wait expires during
an uncertain commit, the worker cannot emit a late frame and the next attempt
uses the original event ID to reconcile the durable outcome. A locked row
without a committed acceptance marker is uncertain, including when retries
exhaust and the stream is quarantined with `UNKNOWN_OUTCOME`. Retrying the
same accepted ID acknowledges the same acceptance without another send. A
crash between acceptance and the socket write can leave a missing notification.
Snapshot/resume reads the
authoritative state and the retained outbox independently. Disabling streaming
and its dispatch worker leaves those facts and queued events in storage.

Inspect `quizmaker.live.sse.connection` by bounded outcome and the existing
outbox backlog, lag and quarantine signals. Connection metrics carry no room,
event or user identifiers. #671 owns the deployment and activation proof,
including proxy behavior, real composed recovery and rollback. #1007 owns
the raw event lifecycle.

## Raw Live event retention (#1007)

V176 adds the age index, a persisted scan position and an audited registry of
holds scoped to one Live session. With #1052, also apply V235 and satisfy
the [managed recovery prerequisites](../architecture/policy-driven-quiz-execution.md#live-outcome-retention-and-recovery-1052)
before enabling
`quizmaker.live.event-retention.enabled`, which defaults to off. Older round
writers and the SSE adapter can continue to use the outbox after the additive
migration. #671 owns the combined rollout proof. Enable cleanup only once
authorized operators have a working way to manage holds in that installation.

The worker examines up to 32 raw events per poll on its own scheduler, with a
ten-second delay between polls. A raw event becomes eligible 90 days after
`queued_at` on the UTC MySQL clock. Deletion requires the dispatcher to have
acknowledged that sequence and no active session hold. A transport acceptance
marker alone is insufficient. An outstanding claim, unresolved handoff or
quarantined queue continues to retain its event until resolved. Keep the existing
transport retry and recovery procedure for these streams. The worker revisits busy
and protected rows after wrapping its saved scan position. Each scan keeps its
original age boundary so newly eligible rows cannot delay a wrap indefinitely.
Committed round, response, score, result and release facts keep their
respective lifecycles.

The internal hold commands require an active operator with the explicitly granted
`LIVE_EVENT_HOLD_MANAGE` permission in this installation. Grant it through a
dedicated non-default role outside the canonical role manifest. Startup
reconciliation resets managed roles such as `ROLE_ADMIN` and `ROLE_SUPER_ADMIN`
to their manifest permissions.

1. After applying V176, use a read-only database connection to look up the
   installation's permission ID with
   `SELECT permission_id FROM permissions WHERE permission_name = 'LIVE_EVENT_HOLD_MANAGE'`.
2. With `ROLE_CREATE`, create a role via `POST /api/v1/admin/roles` using
   `{"roleName":"LIVE_EVENT_HOLD_OPERATOR","description":"Manage Live event holds","isDefault":false}`.
   Reuse the existing dedicated role if it has already been provisioned. Use its
   returned `roleId` for the next two requests.
3. With `ROLE_ASSIGN`, add the permission via
   `POST /api/v1/admin/roles/{roleId}/permissions/{permissionId}`. Assign
   that role to each approved active operator with
   `POST /api/v1/admin/users/{userId}/roles/{roleId}`. Keep the role limited to
   this permission.
4. After restart, use `GET /api/v1/admin/roles/{roleId}` with `ROLE_READ` to
   verify that the permission remains attached. Confirm that the installation's
   hold command can be invoked as the assigned operator. Use a dedicated
   operator account and tooling that works independently of `GET /api/v1/auth/me`.
   That endpoint currently rejects custom role names when mapping them to the
   public role enum. Verify the chosen workflow before enabling cleanup.

Each hold has a `LEGAL` or `SECURITY` reason and a UTC expiry. Multiple holds can protect the
same session. An operator can extend an active hold or release it early. Use a
distinct command ID for each change and keep the original command ID and input
when retrying. The change and the audit record commit together, including the
operator, operation, reason and expiry.

Observe `quizmaker.live.event.retention.events` by `examined`, `expired`,
`held` and `blocked`, and `quizmaker.live.event.retention.oldest.seconds` for
the age of the oldest raw event at or past the cutoff. A blocked event may be
busy or required for delivery. A counter failure leaves the committed cleanup
and the other counters intact. Compare an increasing age with the existing
delivery and quarantine signals. A missing sequence in an authorized
HTTP resume returns the current snapshot with an empty events array and a new
cursor. If recovery or operator hold controls are impaired, disable the
retention worker and use a forward fix. The snapshot remains available from
committed state when notification history has already expired.

## Individual response scoring (#1005)

Each newly accepted individual response and its scoring work commit together.
The acknowledgement stays available to an authorized exact retry while scoring
proceeds independently. The worker uses the accepted response ID and its
pinned revision. It can score an accepted answer after its member has left.
Standings continue to apply the saved release rule.

Keep `quizmaker.live.scoring.enabled` off until the applicable #671 activation
checks pass. Roll out V174 and all response writers before enabling the worker.
The dedicated scheduler processes up to 16 due answers with a one-second delay
between polls. It uses the database clock and reschedules a failed item after
30 seconds. Unsupported versions remain pending and retain the scorer's
separate `unsupported_version` outcome. Fix the unavailable scoring contract
or invalid evidence through its owning path. A busy response leaves other due
work eligible. No attempt limit or synchronous release deadline applies.

The worker commits the score and removes its work in the same READ_COMMITTED
transaction. A separate bounded primary-key scan recovers previously accepted
unscored responses, retaining the scan position across a restart. Enable only
after writers predating V174 have finished their transactions. If a rollback
reinstalls an older writer, disable the worker during rollback. Once all writers
are upgraded again, reset the scan checkpoint (`after_response_id=NULL`,
`rescan_required=FALSE`, `complete=FALSE` on the singleton row in `live_scoring_backfill`) before
re-enabling. Existing scores and pending work remain authoritative.

Use `quizmaker.live.round.scoring` outcome and algorithm dimensions for scorer
failures and `quizmaker.live.standings.scoring.lag.seconds` for the oldest
unscored response reported by a standings read. Check queue age and capacity
under the real activation load. Disable the worker independently to contain a
scoring incident. Accepted responses and scores remain available for recovery.

Worker warnings identify the failed stage as `SCORE`, `REMOVE`, `COMMIT`, or
`RETRY`. Unexpected scoring failures, work-removal failures and uncertain score
commits leave the worker free to process other answers in the same poll. If
recording the retry delay fails, the answer stays eligible for the next poll.
That poll can resume the normal 30-second deferral when storage recovers.
Warnings omit response IDs, scores and exception details.
The scoring and worker transaction callbacks also replace private exceptions
before Spring writes rollback diagnostics, including at DEBUG.

## Individual Live conformance (#671)

Run the composed MySQL flow and the Live OpenAPI contract on JDK 17 with the
offline test environment and a disposable MySQL server:

```bash
./mvnw -o test '-Dtest=QuizPublicationMySqlIntegrationTest#liveIndividualConformance*,LiveAdmissionOpenApiContractTest'
```

The composed flow uses the real host services, participant controllers, outbox
dispatcher, SSE adapter and scoring and retention workers. It verifies the
ordered replay from the original cursor, then the same authoritative snapshot
after a notification is removed at the retention boundary. Retrying the
original answer returns its receipt and the same persisted score. Before the
final close and scoring completion, the `END_OF_SESSION` standings response is
`PENDING` and omits entries and version. After scoring, the two equal-point
participants have tie times of 40 and 50 seconds. The test identifies each
participant by the pseudonym marked `self` in their own roster. The late
entrant's missed first round contributes zero time. A second test checks the
last seat, removal against reconnect, response retries and the host/recovery
close race with committed rows observed from independent connections.

Before enabling individual Live in an installation, verify that all writers
and readers support the installed Flyway schema through V176. Confirm the
installed scheduler and outbox-aware writers, one authorized SSE stream through
the installation's proxy, and recovery through HTTP when delivery is disabled.
Observe `quizmaker.live.recovery.lag`, `quizmaker.live.outbox.pending.streams`,
`quizmaker.live.outbox.oldest.seconds`, `quizmaker.live.outbox.quarantine.present`,
and `quizmaker.live.standings.scoring.lag.seconds` under the planned rollout load.
Verify the operator can manage a scoped retention hold before enabling cleanup.
For a rollback rehearsal, keep the same synthetic individual session and
database throughout. With streaming and dispatch disabled, commit round
transitions, read them through HTTP snapshot and resume, and privately record
the pending head, event IDs and sequences. In the test fixture, defer the saved
head while re-enabling streaming and dispatch. Open an authorized SSE connection
and make the head eligible after the connection reports `:ready`. Verify that
the connection receives the saved events once, in sequence, and that the durable
acknowledged version reaches the last saved sequence. Compare the authorized
snapshot and accepted response receipt before and after delivery. Keep scoring
and retention switchable independently. Follow the version-specific rollback
and forward-fix steps above when reverting writers. Team and guest admission
have separate activation gates.
