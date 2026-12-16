# Recovering confirmed answers and balances after server loss

Anna sees that her exam answer was saved. Her teacher sees a credit of 100 tokens on
a balance of 20. The working server and its entire disk disappear. The operator must
recover the same answer, its examination context and exactly one credit. Restoring
yesterday's backup could lose both writes and bring back a personal training record
Anna has since erased.

[Q74](decision-register.md#single-server-confirmed-data-durability) requires both
confirmed facts to survive this failure. [Q65](decision-register.md#exceptional-material-and-backup-lifecycle)
requires replay before restored access. The [deployment decision](decision-register.md#deployment-separation-readiness)
keeps the current VPS. No provider, budget, move or Q75 restoration time has been
selected. [#845](https://github.com/Gegcuk/QuizMaker/issues/845) compares options and
specifies a rehearsal. The [local exercise](#local-exercise) tests assumptions with
synthetic data. Production durability remains unverified.

## What must survive

Use two independent observations. A test client outside the failed host records which
operations were acknowledged and the expected synthetic results. A fresh observer
reads the recovered stores **before** any command retry. The client is an oracle only.
Never repair missing rows from it. Distinguish application commit, receipt of the reply
and visibility through an authorized read. A method return inside a larger transaction,
a flush, a log line and a healthy replacement container cannot establish all three.

| Owner and boundary | Evidence to recover and verify |
| --- | --- |
| Attempts [#543 and #907](policy-driven-quiz-execution.md#authoritative-response-inventory) | Compare the exact accepted response ID, normalized answer and contract version in `attempt_accepted_response` (V95) to the captured item, option order, question revision, form, subject, assignment version where applicable, policy, lifecycle version and trace. Preserve any submission, grade and release links. `AcceptedSubmissionResponseFinalizer` reads accepted references. A draft, cached view or command receipt cannot replace an answer. |
| Commands [#599](policy-driven-quiz-execution.md#implemented-canonical-command-receipts-599) | `ResponseAcceptanceService.Command` returns `Result` mapped to `AcceptedResponseAcknowledgement`. `ResponseBatchAcceptanceService.BatchCommand` returns `BatchResult` mapped to `ResponseBatchAcknowledgement`. Recover the unexpired V91 receipt and, for a batch, the V112 ordered result together with all accepted rows. Receipt expiry never removes accepted evidence. |
| Billing [checkout settlement](../runbooks/checkout-session-idempotency.md) | `StripeWebhookServiceImpl` supplies verified `CheckoutSessionSettlementCommand` facts. `CheckoutSessionSettlementServiceImpl` locks the server-created payment. For this new paid session, verify `SUCCEEDED`, one V61 session marker, the event receipt, one session-keyed `PURCHASE` in `token_transactions` and the corresponding `balances` row. Confirm 120 available and unchanged reserved tokens with no intervening operations. Check the owner's fresh balance and transaction history. |
| Media [#818](https://github.com/Gegcuk/QuizMaker/issues/818) | Follow each required saved binding to its immutable original. [S3SavedImageStorage](../../src/main/java/uk/gegc/quizmaker/features/media/infra/storage/S3SavedImageStorage.java) checks retained version metadata, length and MIME type. Also demonstrate retrieval of the exact synthetic object. Metadata alone cannot prove readability. Never substitute the latest image or regenerate an original from the source. |
| Family custodians and installation operations [#664](retention-and-erasure.md#implementation-owners) | Recover the independently retained deletion history, proof of its coverage and the original deadlines. Preserve unrelated personal records, required formal evidence, protected shared originals and current access restrictions. An old snapshot's own deletion log cannot cover later removals. |

**Scope of the existing writers.** The single and batch v2 controllers are disabled by
default. Their practice fixtures exercise acceptance.
[#668](https://github.com/Gegcuk/QuizMaker/issues/668) must supply the real authenticated
timed assignment for the exam rehearsal. Keep the [v2 transaction boundary](../testing-guide.md#authoritative-response-writes-and-atomic-batch-629--907)
at READ_COMMITTED, including joined calls. Check the outer commit. For legacy traffic
exercise `AttemptServiceImpl.submitAnswer` and `submitBatch`, their original
`AnswerSubmissionDto` results and owner detail reads separately. Preserve V108
membership and legacy transaction and retry semantics. Never infer a v2 receipt or
formal classification for a legacy row.

## Compare failure domains

The [backend Compose file](../../server/backend/docker-compose.yml) places MySQL 8.0
and uploads on local volumes. The [setup script](../../server/backend/server-setup.sh)
schedules a daily dump and a separate archive of `/app/uploads` under
`/var/backups/quizmaker`. They have different capture times. That script supplies
no independent copy, consistent DB/object manifest or deletion coverage. These are
repository defaults. Verify actual mounts, object stores, backup jobs and recovery
credentials on the selected installation.

| Layout | At the instant of acknowledgement | After the working server and disk are lost |
| --- | --- | --- |
| Current VPS with local archives | The database can commit locally. Uploads and archives may share its disk. | Neither the answer nor the credit is recoverable from that disk. Even a surviving external image cannot reconstruct them. Stop if there is no independent recovery source. |
| VPS with periodic off-host backup, a comparison control | A backup or asynchronous log shipment can lag both commits. | Recover only to the last verified consistent point. In the gap after the last shipment both facts can be lost. Reject the Q74 claim even if the backup restores cleanly. |
| Managed MySQL with synchronous standby in another zone, independent object store and evidence archive | Require proof that a successful commit survives losing the writer and its disk. Include required object publication and independently recoverable deletion records. | Recover both facts conditionally. Reconnect to the verified writer, check the last acknowledged transactions after failover and reconcile exact object versions and evidence. Test writer loss separately from loss of the application VPS. A stale read replica cannot certify recovery. |
| Self-managed single-primary InnoDB Cluster on three independent hosts with separate storage and evidence archive | Verify group membership, write consistency, durable flushes and independent placement at commit, including during degraded operation. | Recover both facts conditionally. Fence the lost primary, use the surviving majority and verify the elected writer's applied transactions. Rejoin a replacement only from verified state. Without quorum or complete evidence keep the affected service closed. |

For the managed example, [RDS Multi-AZ with one standby](https://docs.aws.amazon.com/AmazonRDS/latest/UserGuide/Concepts.MultiAZSingleStandby.html)
provides synchronous replication across zones. Verify the actual engine, storage,
failover and degraded-write guarantees with the provider. For the self-managed example,
[three members tolerate one failure](https://dev.mysql.com/doc/refman/8.4/en/group-replication-fault-tolerance.html).
Evaluate [`AFTER` consistency](https://dev.mysql.com/doc/refman/8.4/en/group-replication-configuring-consistency-guarantees.html)
for the cost of waiting for online members to apply writes. Check
[redo and binary log durability](https://dev.mysql.com/doc/refman/8.4/en/replication-options-binary-log.html#sysvar_sync_binlog)
(`innodb_flush_log_at_trx_commit=1`, `sync_binlog=1`) and that disks honor flushes.
Quorum alone gives no proof of durable bytes. These are comparison references.
Validate the selected versions under #460 before relying on them.

**Confirmation rule for the rehearsal.** Count a response as acknowledged when the
independent client receives the success reply following the outer commit. For the
teacher, observe a settled purchase and the changed balance through a fresh read.
An external payment success alone does not establish a local credit. In each
candidate, isolate the replication path before a second write. If the application
still acknowledges it, require the same survival proof after loss. Record a refusal,
timeout or unknown outcome separately. Do not promote a layout on the strength of
tests where no write was acknowledged.

**Common dependencies.** Keep frontend and backend replaceable via configured
endpoints. A second backend or a load balancer adds no data copy. Preserve job claims,
retry budgets, receipts, outstanding reservations, notification progress and recovery
checkpoints outside process memory. Avoid sticky-session dependencies. Replicating
deletion or corruption to all members also explains why protected backups are needed.

The independent store must contain each required original **before** confirming a
dependent publication. Stream through the owning port outside database transactions.
Record a stable key and immutable version, verify publication, then commit the binding
in a short transaction. Reconcile an uncertain copy by its exact generation. Keep
temporary recordings separate from paid transcripts and retained exam originals.
Use bounded version metadata for comparisons without rereading whole documents.
A missing required generation blocks certification of that dependency. Preserve the
existing unavailable-media and restricted-review behavior.

### Cost comparison for the same workload

Collect one month's peak concurrent submissions, commit latency, write volume,
database and index GiB, retained object GiB by version, backup changes, inter-zone
traffic, restore throughput and operator hours. Compare quotes for the same region,
engine, support and workload. Separate one-time migration and rehearsal costs.

| Option | Recurring items to price | Operational work and tradeoff |
| --- | --- | --- |
| Single VPS | Existing instance and disk, plus off-host bytes, requests and transfer for the backup control | Lowest component count. The operator rebuilds the server and cannot close the unshipped interval from a snapshot. |
| Managed | Application host plus a Multi-AZ database quote, storage, I/O and any transfer or standby charges outside that quote | Provider operates failover. Measure cross-zone commit latency, validate standby behavior and rehearse reconnects. Avoid counting bundled capacity twice. |
| Self-managed | Application host plus three DB nodes, three durable disks, replication traffic, routing and monitoring | Budget for patching, quorum incidents, member rebuilds, on-call time and slow-member write latency. Verify independent host and disk placement. |

Include object versions, backup storage, independently retained evidence, key recovery,
rehearsal restores and operator hours in both estimates. For example, with a synthetic
50 GiB database, three full members need 150 GiB for the data alone, before logs,
headroom, backups or a member rebuild. For a managed quote, ask which copies are
included in the billed 50 GiB. Compare cost per month at the same usable capacity.
Report monthly totals, peak temporary capacity and measured time to safe reopening
separately. Compare those measurements before selecting a budget or recovery target.

## Recovery procedure and installation rehearsal

Run only on an isolated, disposable installation with synthetic data and fake provider
events. Prepare the exact deployment, migration inventory and engine compatibility
evidence from #427, #430 and #460 for this rehearsal. They do not block comparing
designs. No production data, live provider requests or destructive production tests
are needed.

1. **Establish the recovery point.** The operator records the build,
   compatible schema and Flyway history, writer lineage and a consistent database
   position. Bind the snapshot to a versioned manifest of required object generations
   and per-family replay positions. Keep authenticated copies of the manifest,
   configuration and a tested means of recovering keys outside the failed host.
   Exercise loss of access to the key service. An unreadable backup fails the drill.
2. **Create evidence with real writers.** On each layout capture a backup before
   Anna's answer and the teacher's purchase. Observe the two commits from a separate
   client. Cut power or isolate the working node and make its storage unavailable
   immediately after each acknowledgement in separate runs. Run both orders, including
   loss after both. Do not wait for the next backup or a convenient replica catch-up.
   In a separate restore run capture a snapshot containing both facts, Anna's old
   practice and another learner's history. Erase only the eligible practice through
   #699 at T, then lose the host. Include a personal source and a protected shared
   control when #844 is integrated.
3. **Isolate recovery.** Fence the former writer and stale clients. Keep traffic,
   caches, scheduled work, payment processing and outbound notifications isolated.
   Start with fresh processes and no access to the original disk. Use the layout's
   surviving writer or restore the verified snapshot and continuous logs to a
   consistent position. Reconcile schema history before starting a compatible build.
   Stop on an unknown version, gap or divergent writer. Never guess migration history.
4. **Verify before replaying user commands.** Compare the independent client record
   with fresh database reads and exact original versions. Include current identity,
   grants, revocations and release state. Distinguish a lost acknowledgement from a
   lost committed write. A retry that inserts an acknowledged answer or credits the
   balance again hides a failed restore. Preserve the evidence of that failure.
5. **Replay authorized erasures under isolation.** Follow the [coverage rules](#deletion-coverage)
   below. Restart during replay and repeat it after success. Verify the affected
   reads remain blocked while evidence is incomplete, including after another restart.
   Verify other records remain intact. Recheck the recovery position and applicable
   restrictions before exposing any data.
6. **Verify safe resumption.** Exercise authorized reads in isolation, then same-command
   retries and denied controls. Check that no duplicate grade, charge, notification
   or worker dispatch occurred. Reconcile ambiguous work before resuming consumers.
   Record the time from loss through the last successful check. No automatic exam
   extension, new attempt or payment adjustment follows. Keep failed scopes isolated,
   retain independent evidence and repeat from a clean verified source after repair.

### Deletion coverage

A snapshot can contain rows that a later command erased. A journal stored only in
the restored database loses exactly that later history. Each family needs a bounded
record of the committed action and a way to establish **how far the history must
extend** independently of the restored copy.

- In both replicated designs, commit a database erasure with its family record,
  checkpoint and required audit in the same transaction on independently durable
  storage. Keep a recoverable history outside the snapshot being rolled back, for
  example a separately retained stream of committed changes with verified positions.
  For an object operation, preserve intent before acting and reconcile the exact
  generation after an uncertain reply. Never treat intent alone as completed erasure.
- Obtain an authenticated checkpoint from the fenced surviving writer or independent
  commit history. Bind the installation, family, scope, schema, database lineage,
  snapshot position and required end position to the exact ordered deletion facts,
  including each target version and original erasure time. Match the snapshot's
  trusted identity and verify every position after its starting point through the
  required end. Even an empty interval needs positive evidence. Two valid exports
  of equal length can describe different deletions. A checksum supplied only by
  the exporter cannot establish which history to apply. Block access on any gap.
- Resolve each stable resource ID across all its versions within the authorized
  scope. Remove exactly one matching version. An older, newer, mixed or duplicate
  version blocks the affected scope without changing any row. If the ID is absent,
  require verified absence in that snapshot or a committed replay checkpoint for
  the same action and history. Otherwise keep the scope closed for reconciliation.
  Commit database changes with replay progress. If interrupted, resume from the
  last committed position.
  Never let a restored checkpoint override later evidence. Verify all relevant
  representations, including derived copies and caches. Keep a changed binding or
  uncertain scope closed pending reconciliation. Apply the [family rules](retention-and-erasure.md#command-and-progress)
  for preservation conflicts. A scheduling hold cannot undo a committed erasure.
- Preserve the actual working erasure time T. At T + 7 days a replacement backup
  excludes the erased scope and the old affected copies have 23 days left.
  [#1058](https://github.com/Gegcuk/QuizMaker/issues/1058) verifies absence by
  T + 30 days across usable copies, including applicable restore logs. Keep unverified
  backup removal pending and report overdue cases. Replay success alone never proves
  physical removal or authorizes deletion of unrelated backups.

[#699](https://github.com/Gegcuk/QuizMaker/issues/699) owns real core database replay
and read guards, including histories with no files. #844 owns personal sources,
#832 exceptional originals, #851 account coordination and #1057 temporary recordings.
Each [family owner](retention-and-erasure.md#delivery-boundaries) must demonstrate its
own restore path. #1058 starts with #699 and requires a selected installation. A
local family test can proceed independently of the infrastructure decision.

### Failure injections and pass criteria

| Scenario | Required observation and proof owner |
| --- | --- |
| OUTCOME-01, loss immediately after confirmation | Operations records which nodes and disks were lost. Attempts and Billing independently verify the acknowledged transactions before retry. Check both writes, a single write and the last unshipped interval. Reject any layout that loses an acknowledged fact. |
| Commit reply lost, or transaction rolled back | Exercise both outcomes through #543/#907 while receipts are valid. Reuse the same principal, key, attempt, item, expected version and body, including batch request order. A committed operation replays the original IDs and version. A rolled-back operation can commit once if still eligible. Verify no partial batch, second trace or lifecycle increment. Changed input conflicts. Revoked authority denies even exact replay. |
| Uncertain payment, duplicate delivery or changed facts | Billing checks `SettlementResult` against the recovered marker and ledger. The same event yields `DUPLICATE_EVENT`, another verified paid event for that settled session yields `ALREADY_SETTLED`. An eligible rolled-back settlement can return `CREDITED` once. A new event with mismatched payment facts cannot credit. Reconcile unavailable provider evidence through the existing checkout flow. |
| OUTCOME-02, stale backup after erasure | #699 verifies Anna's erased practice stays absent after two replays. Her exam and another owner's history survive. #844 verifies exact source versions. #1058 checks subsequent backup exclusion, the unchanged deadline and actual removal from the older copy. |
| RESTORE-EVIDENCE, absent, truncated, stale or foreign coverage | Operations and each family withhold restored access. Fail after mutation before checkpoint commit. Fresh reads after rollback and restart must show no false completion. Restore the independently retained evidence and retry. An authorized unaffected record becomes readable only after the checks pass. |
| RESTORE-EVIDENCE, two valid one-action exports | The operator swaps the exports while keeping the independent checkpoint. Reject another lineage, a different snapshot interval, a changed target or a shifted erasure time. The original deadline is unchanged. |
| OUTCOME-02, ambiguous versions | #699 restores a snapshot before an edit, one with a newer version and one with duplicate rows. Each blocks access without removing either version. Verify exact removal, independently proven absence and a committed repeat separately. |
| Missing original, unknown version or wrong authority | Media and Attempts verify the exact retained version. Withhold certification on mismatch. Exercise direct, list, resume, replay and review paths as applicable. Require server-resolved identity, scoped permission, ownership, organization, visibility and release independently. Test a permitted wrong owner and a grant in another organization. |

Reuse [ResponseAcceptanceMySqlIntegrationTest](../testing-guide.md#authoritative-response-writes-and-atomic-batch-629--907)
for transaction and retry fixtures and `CheckoutSessionSettlementServiceIntegrationTest`
for concurrent paid events and snapshot mismatch. Use the existing
`ResponseAcceptanceException` and `ResponseBatchException` failure mappings.
Invalid or stale new requests leave no effects. Keep `UNKNOWN_OUTCOME`,
`IN_PROGRESS`, `RETRYABLE`, `UNAVAILABLE` and `CORRUPT` distinguishable internally.
Existing HTTP failures and disclosure rules remain in force. Recovery adds no public
endpoint or offline mutation.

The operator records the layout, versions, failure checkpoint, old and recovered positions,
counts of missing or duplicate effects, replay coverage, oldest pending age, backup
verification, restore duration and final access decision in a restricted rehearsal report.
Use bounded metrics by strategy, family, phase and outcome. Alert the recovery operator
on missing evidence, overdue removal or a failed check. Keep identifiers, answers,
customer data, private paths and credentials out of telemetry. Retain required scoped
audit through #698.

## Local exercise

From the repository root, run these commands with Python 3 and no provider access.

1. `python3 -m doctest -v docs/architecture/durability-and-recovery.md`
2. `python3 -m doctest -v docs/architecture/retention-and-erasure.md`

Expect zero failures. These are deterministic specification examples. The first
models which writes reached each location at acknowledgement. The second writes
synthetic recovery artifacts to temporary files and discards the simulated server.
Separate directories on one disk represent failure domains only in this exercise.
The examples do not run MySQL, Spring, replication or a backup service.

### OUTCOME-01

A snapshot precedes both writes. In the two replicated layouts the model assumes
the named copies applied both transactions before acknowledgement. Remove the
writer immediately, without a final synchronization. A deliberately lagging
standby tests what happens if that assumption fails.

```pycon
>>> from copy import deepcopy
>>> __debug__
True
>>> copies = {"vps": (), "backup": (), "managed": ("standby",), "cluster": ("b", "c")}
>>> def settle(db, session):
...     if session not in db["settled"]:
...         db["settled"].append(session)
...         db["purchases"].append([session, 100])
...         db["available"] += 100
>>> def lose_writer(layout, writes, lag=()):
...     db = {"answers": [], "available": 20, "settled": [], "purchases": []}
...     snapshot = deepcopy(db) if layout == "backup" else None
...     replicas = {site: deepcopy(db) for site in copies[layout]}
...     for write in writes:
...         if write == "answer":
...             db["answers"].append(["item-2", "revision-3", "accepted-1", "option-5"])
...         elif write == "credit":
...             settle(db, "session-1")
...         else:
...             raise ValueError("unknown write")
...         for site in replicas:
...             if site not in lag:
...                 replicas[site] = deepcopy(db)
...     del db
...     return list(replicas.values()) or [snapshot]
>>> def observed(db):
...     if db is None:
...         return False, False
...     answer = db["answers"] == [["item-2", "revision-3", "accepted-1", "option-5"]]
...     credit = (db["available"] == 120 and db["settled"] == ["session-1"]
...               and db["purchases"] == [["session-1", 100]])
...     return answer, credit
>>> both = ["answer", "credit"]
>>> for layout in copies:
...     print(layout, [observed(db) for db in lose_writer(layout, both)])
vps [(False, False)]
backup [(False, False)]
managed [(True, True)]
cluster [(True, True), (True, True)]
>>> for layout in ("managed", "cluster"):
...     for writes in (both[:1], both[1:], both, both[::-1]):
...         for db in lose_writer(layout, writes):
...             assert observed(db) == ("answer" in writes, "credit" in writes)
...             settle(db, "session-1")
...             settle(db, "session-1")
...             assert observed(db) == ("answer" in writes, True)
>>> observed(lose_writer("managed", both, lag=("standby",))[0])
(False, False)
>>> partial = lose_writer("managed", both)[0]
>>> partial["purchases"].clear()
>>> observed(partial)
(True, False)
>>> partial["answers"][0][-1] = "option-6"
>>> observed(partial)
(False, False)

```

### OUTCOME-02 and RESTORE-EVIDENCE

The snapshot predates the erasure of one practice. The model treats `writer-position`
as authenticated evidence from the surviving writer, separate from the replaceable
`journal` and `coverage` export. The writer records the digest of the tiny ordered
deletion facts at commit. The snapshot inventory can also prove that a resource was
created later. Recovery reads only surviving files. The model assumes authenticated
snapshot metadata and atomic replay checkpoints. A real installation must prove
these assumptions and the freshness of the independent evidence after primary loss.
No document bytes enter the digest.

```pycon
>>> import json
>>> import re
>>> from datetime import datetime, timedelta
>>> from hashlib import sha256
>>> from pathlib import Path
>>> from tempfile import TemporaryDirectory
>>> def resource(ref):
...     match = re.fullmatch(r"(practice-[1-9][0-9]*)@[1-9][0-9]*", ref)
...     if not match:
...         raise ValueError("ambiguous practice reference")
...     return match[1]
>>> def capture(survivor, erase=True, *, lineage="history-a", start=40,
...             target="practice-1@2", when="2026-12-01T16:00:00+00:00", created_later=False):
...     with TemporaryDirectory() as server:
...         primary = Path(server) / "working"
...         db = lose_writer("managed", both)[0]
...         db.update(scope="site-a/core/v1", lineage=lineage, start=start,
...                   history=["practice-1@2", "practice-2@1"], image="diagram@3")
...         if created_later:
...             db["history"].remove(target)
...         inventory = {resource(ref) for ref in db["history"]}
...         (survivor / "diagram@3").write_bytes(b"synthetic original")
...         primary.write_bytes(json.dumps(db).encode())
...         (survivor / "snapshot").write_bytes(primary.read_bytes())
...         actions = []
...         if erase:
...             if created_later:
...                 db["history"].append(target)
...             db["history"].remove(target)
...             actions.append([start + 1, target, when])
...             primary.write_bytes(json.dumps(db).encode())
...         interval = [db["scope"], lineage, start, start + len(actions)]
...         committed = json.dumps(actions).encode()
...         witness = dict(interval=interval, digest=sha256(committed).hexdigest(),
...                        absent=[resource(target)] if resource(target) not in inventory else [])
...         (survivor / "writer-position").write_bytes(json.dumps(witness).encode())
...         (survivor / "journal").write_bytes(committed)
...         (survivor / "coverage").write_bytes(json.dumps(interval).encode())
...     assert not primary.exists()

```

The example commits a single interval at a time. Its replay checkpoint covers
that exact interval and digest. Reading a different version never authorizes its
removal. All checks run on a private copy before any recovered state is returned.

```pycon
>>> def restore(survivor):
...     try:
...         db = json.loads((survivor / "snapshot").read_bytes())
...         data = (survivor / "journal").read_bytes()
...         interval = json.loads((survivor / "coverage").read_bytes())
...         witness = json.loads((survivor / "writer-position").read_bytes())
...         scope, lineage, start, end = interval
...         if interval != witness["interval"] or scope != "site-a/core/v1":
...             return "blocked"
...         if (scope, lineage, start) != (db["scope"], db["lineage"], db["start"]):
...             return "blocked"
...         digest = sha256(data).hexdigest()
...         if digest != witness["digest"]:
...             return "blocked"
...         actions = json.loads(data)
...         if len(actions) != end - start:
...             return "blocked"
...         checkpoint = [interval, digest]
...         repeated = db.get("replayed") == checkpoint
...         if "replayed" in db and not repeated:
...             return "blocked"
...         by_id = {resource(ref): ref for ref in db["history"]}
...         if len(by_id) != len(db["history"]):
...             return "blocked"
...         deadlines = {}
...         for expected, (position, target, when) in enumerate(actions, start + 1):
...             if position != expected:
...                 return "blocked"
...             key = resource(target)
...             absent = key in witness["absent"]
...             if key in by_id:
...                 if by_id[key] != target or repeated or absent:
...                     return "blocked"
...                 db["history"].remove(target)
...             elif not (repeated or absent):
...                 return "blocked"
...             deadlines[target] = datetime.fromisoformat(when) + timedelta(days=30)
...         if not all(observed(db)) or db["image"] != "diagram@3":
...             return "blocked"
...         if (survivor / "diagram@3").read_bytes() != b"synthetic original":
...             return "blocked"
...         if actions:
...             db["replayed"] = checkpoint
...         return db, deadlines
...     except (OSError, ValueError, TypeError, KeyError, IndexError):
...         return "blocked"
>>> def rehearsal(root):
...     capture(root)
...     old = json.loads((root / "snapshot").read_bytes())
...     assert old["history"] == ["practice-1@2", "practice-2@1"]
...     recovered, deadlines = restore(root)
...     assert recovered["history"] == ["practice-2@1"] and observed(recovered) == (True, True)
...     week_later = datetime.fromisoformat("2026-12-08T16:00:00+00:00")
...     assert deadlines["practice-1@2"] - week_later == timedelta(days=23)
...     snapshot = root / "snapshot"
...     snapshot.write_bytes(json.dumps(recovered).encode())
...     assert restore(root) == (recovered, deadlines)
...     snapshot.write_bytes(json.dumps(old).encode())
...     for name in ("journal", "coverage", "writer-position", "diagram@3"):
...         saved = (root / name).rename(root / "offline")
...         assert restore(root) == "blocked"
...         (root / name).write_bytes(b"[]")
...         assert restore(root) == "blocked"
...         saved.replace(root / name)
...     assert restore(root) == (recovered, deadlines)
...     for change in (dict(image="diagram@4"), dict(scope="site-b/core/v1"),
...                    dict(scope="site-a/core/v2"), dict(lineage="history-b"),
...                    dict(start=39), dict(answers=[]), dict(available=20)):
...         snapshot.write_bytes(json.dumps(dict(old, **change)).encode())
...         assert restore(root) == "blocked"
...     snapshot.write_bytes(json.dumps(old).encode())
...     coverage = root / "coverage"
...     original = coverage.read_bytes()
...     wrong = json.loads(original)
...     wrong[0] = "site-b/core/v1"
...     coverage.write_bytes(json.dumps(wrong).encode())
...     assert restore(root) == "blocked"
...     coverage.write_bytes(original)
...     assert restore(root) == (recovered, deadlines)
...     other = root / "empty-interval"
...     other.mkdir()
...     capture(other, erase=False)
...     assert restore(other) == (old, {})
...     for name in ("coverage", "journal"):
...         (root / name).write_bytes((other / name).read_bytes())
...     assert restore(root) == "blocked"
>>> with TemporaryDirectory() as independent:
...     rehearsal(Path(independent))

```

The empty interval keeps both histories on its own timeline. Substituting that
internally consistent export on the timeline with a committed deletion fails
against the surviving writer's position.

#### Two valid exports with one deletion each

Both histories must restore successfully on their own. Replace only the journal
and coverage statement. Even a matching lineage and interval cannot authorize
deleting the other practice or moving the deadline from 31 December to 7 January.

```pycon
>>> def swap_export(**changes):
...     with TemporaryDirectory() as tmp:
...         original, donor = Path(tmp) / "original", Path(tmp) / "donor"
...         original.mkdir()
...         donor.mkdir()
...         capture(original)
...         capture(donor, **changes)
...         for folder in (original, donor):
...             assert len(json.loads((folder / "journal").read_bytes())) == 1
...             assert restore(folder) != "blocked"
...         assert restore(original)[1]["practice-1@2"].isoformat() == "2026-12-31T16:00:00+00:00"
...         donor_db, limits = restore(donor)
...         if "target" in changes:
...             assert donor_db["history"] == ["practice-1@2"]
...         if "when" in changes:
...             assert limits["practice-1@2"].isoformat() == "2027-01-07T16:00:00+00:00"
...         for name in ("coverage", "journal"):
...             (original / name).write_bytes((donor / name).read_bytes())
...         return restore(original)
>>> swap_export(lineage="history-b", target="practice-2@1")
'blocked'
>>> swap_export(lineage="history-b")
'blocked'
>>> swap_export(start=41)
'blocked'
>>> swap_export(target="practice-2@1")
'blocked'
>>> swap_export(when="2026-12-08T16:00:00+00:00")
'blocked'

```

#### Exact version and replay

Anna erased `practice-1@2`. The second practice must survive. An empty lookup
alone cannot distinguish an incomplete snapshot from a prior successful replay.
The last control captures a complete snapshot before the first practice existed.

```pycon
>>> def check_versions(root):
...     capture(root)
...     snapshot = root / "snapshot"
...     old = json.loads(snapshot.read_bytes())
...     applied, deadlines = restore(root)
...     assert applied["history"] == ["practice-2@1"]
...     for versions in ([], ["practice-1@1"], ["practice-1@3"],
...                      ["practice-1@2", "practice-1@2"], ["practice-1@2", "practice-1@3"]):
...         candidate = dict(old, history=versions + ["practice-2@1"])
...         snapshot.write_bytes(json.dumps(candidate).encode())
...         assert restore(root) == "blocked"
...         assert json.loads(snapshot.read_bytes()) == candidate
...     snapshot.write_bytes(json.dumps(applied).encode())
...     assert restore(root) == (applied, deadlines)
...     wrong = dict(applied, replayed=[applied["replayed"][0], "different-digest"])
...     snapshot.write_bytes(json.dumps(wrong).encode())
...     assert restore(root) == "blocked"
...     snapshot.write_bytes(json.dumps(dict(old, replayed=applied["replayed"])).encode())
...     assert restore(root) == "blocked"
...     capture(root, created_later=True)
...     assert json.loads(snapshot.read_bytes())["history"] == ["practice-2@1"]
...     assert restore(root) == (applied, deadlines)
>>> with TemporaryDirectory() as independent:
...     check_versions(Path(independent))

```

Only the [installation rehearsal](#recovery-procedure-and-installation-rehearsal)
can establish actual commit durability and protected application reads.
