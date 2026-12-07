# Live round recovery

The individual Live recovery worker closes an open round whose stored deadline
has passed. If a 30-second round opens at 10:00:00 and processing resumes at
10:00:45, its effective close time is 10:00:30. The worker preserves accepted
responses and uses the same round version and lock as host commands. The host
still opens the next round.

## Configuration

Keep the worker off until the applicable Live conformance and activation checks
in [#671](https://github.com/Gegcuk/QuizMaker/issues/671) pass. Enable it only when
all Live writers use the recovery-aware transition writer. V163 is additive.
Older sessions are indexed from committed facts without recalculating deadlines.
This migration does not change retention. Use a forward fix after enabling
recovery and preserve transition and response history.

An approved installation needs all three worker properties.

- `quizmaker.live.recovery.enabled=true`
- `quizmaker.live.recovery.batch-size` from 1 to 100. One pass examines up to this
  many older sessions and up to this many due rounds in separate scans.
- `quizmaker.live.recovery.poll-delay` as a positive duration of at least 1 ms,
  for example `PT1S`. Select the interval from measured database and worker
  capacity. There is no default interval or new participant timing guarantee.

Avoid manually editing the work columns. MySQL time and the stored deadline
determine eligibility even when a worker or client clock differs. Phase changes
update the work index in the same transaction. A busy session is deferred until
a later pass. Scan positions advance past failures and wrap at the end; they can
be lost safely on a restart. The saved system command survives a failed closure,
and an exact command receipt remains in the transition journal after success.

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

The snapshot source is an internal input for #657. It uses current account and
membership authority. The public snapshot, cursor and reconnect contract and its
disclosure checks still belong to #657 and #671.
