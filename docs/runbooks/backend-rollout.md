# Backend rollout and rollback

The deployment job is serialized on `production-backend`. It orders releases against the image serving the managed Nginx route and uses the artifact from the exact successful CI attempt on `master`. Deployment scripts come from the workflow revision so they can package and deploy an earlier compatible CI revision. The image inputs, Compose file and MySQL initialization files come from the verified CI revision. The same container that passes private readiness and a loopback HTTPS probe receives ordinary traffic after Docker confirms `unless-stopped` and the deployer rechecks its bound port and readiness. A failed switch restores traffic to the previous running container and records the release as failed. MySQL stays on the existing healthy service throughout.

The SSH action runs with debug disabled. It transports settings separately from the logged commands. The remote writer creates the candidate dotenv in a private temporary file, and the workflow clears the transported settings from the shell environment before invoking Compose.

## Prepare the target host before enabling the workflow

1. On the deployment host, inspect the effective TLS virtual host, including every route that reaches the backend. Confirm the existing healthy instance publishes `127.0.0.1:8080`, the other backend port `18080` and probe ports `18443` and `18444` are free, and the stable MySQL service and external volume pass the existing deployment check. Run the isolated drill below with sufficient capacity for two instances. Compare the result with available resources on the target host and check that the previous and next releases can use the shared schema and run their background tasks in parallel.
2. As the Nginx operator, install `server/backend/nginx-backend-rollout.conf` in the HTTP include directory and install `server/backend/nginx-rollout-control.sh` as `/usr/local/sbin/quizmaker-nginx-rollout`, owned by `root`, mode `0755`. Create root-owned `/etc/nginx/quizmaker` and initialize `backend-active.conf` to `server 127.0.0.1:8080;` with mode `0644`. The deploy account needs noninteractive `sudo` for the installed control only. The control accepts fixed operations, two allowed backend ports and a bounded probe marker. Keep the executable, Nginx configuration, PID file and probe log under operator control. No deployment job replaces these files from the release bundle.
3. In the existing public TLS virtual host, point all backend proxy locations to `quizmaker_backend`. Preserve path handling, forwarding headers, access logs and other Nginx settings. Add the following access log to the liveness location and the location that serves `/api/v1/api-summary`, alongside the site's existing access log. The log holds only the probe marker, loopback upstream and response status. Include it in the host's Nginx log rotation.

   ```nginx
   location = /actuator/health/liveness {
       proxy_pass http://quizmaker_backend;
       access_log /var/log/nginx/quizmaker-rollout.log quizmaker_rollout if=$quizmaker_log_rollout_probe;
       # Retain the site's normal access log and existing proxy settings here.
   }
   ```

4. Add a separate loopback-only TLS virtual host for candidate liveness. Use the canonical site's certificate chain and private key paths. Retain the public and private probe boundaries from the [health probe contract](health-probes.md).

   ```nginx
   server {
       listen 127.0.0.1:18443 ssl;
       listen 127.0.0.1:18444 ssl;
       server_name www.quizzence.com;

       ssl_certificate /operator/path/to/fullchain.pem;
       ssl_certificate_key /operator/path/to/privkey.pem;

       location = /actuator/health/liveness {
           proxy_pass http://$quizmaker_probe_backend;
           access_log /var/log/nginx/quizmaker-rollout.log quizmaker_rollout if=$quizmaker_log_rollout_probe;
       }
       location / { return 404; }
   }
   ```

5. Before the first automated switch, run `nginx -t`, reload the configuration and verify that public HTTPS still reaches the previous container. As the deploy account, run `sudo -n /usr/local/sbin/quizmaker-nginx-rollout check` and `sudo -n /usr/local/sbin/quizmaker-nginx-rollout workers`. The check rejects an unmanaged route or a configured `worker_shutdown_timeout`, which could close in-flight requests. Send a marked liveness probe and confirm the observed port:

   ```sh
   marker=$(python3 -c 'import uuid; print(uuid.uuid4().hex)')
   curl --fail --silent --show-error --max-time 15 \
     -H "X-QuizMaker-Rollout-Probe: $marker" https://www.quizzence.com/actuator/health/liveness
   sudo -n /usr/local/sbin/quizmaker-nginx-rollout verify "$marker" 8080
   ```

   Expect `{"status":"UP"}` and a successful `verify`. Repeat with a fresh marker for `/api/v1/api-summary` and expect HTTP 200 and the same upstream. Repeat the liveness probe against the private port with `--connect-to www.quizzence.com:443:127.0.0.1:18443` to verify the certificate, loopback listener and port mapping ahead of deployment. If the site routes through another host or either public marker cannot be matched, resolve the routing before permitting a switch. Retain the existing route if memory, the MySQL preflight, or restart compatibility is uncertain.

## Flyway release evidence (#1131)

The supported upgrade starts at the **one last verified serving release**. The
database maintainer owns the synthetic fixtures and reviews any exceptional
re-baseline. CI searches the latest 100 master deployment runs, including previous
attempts of a repeated run. The successful `Roll out CI-verified backend` step
with the latest completion time identifies the serving run and attempt. For
example, if attempt 1 deployed B and attempt 2 failed before switching, B still
serves. A newer rollout of C takes precedence even if B was retried afterwards.
Tied latest times or a missing report for the winning attempt block the build.
The recorded release is the CI source SHA. The deployment workflow revision and
the parent of a PR can both differ from that SHA.

The first anchor is [CD 53053041668, attempt 1](https://github.com/Gegcuk/QuizMaker/actions/runs/53053041668)
at `39596c6f` and V238. Its 242 history records include the two historical SQL and
DELETE pairs for each of V30 and V31. CD first verifies a fixed hash over that
exact prefix, including rank, script, description, type, checksum and success.
It then compares the 234 active migrations plus any later SQL against the
replayable history ordered by version. Only the reviewed retired entries are
excluded from that comparison. Failed rows, changed checksums, unexpected
deletions and non-increasing new versions stop the rollout.

A separate SHA-256 fingerprint identifies the physical schema. The installed V238
anchor has the additional unique index `token_transactions.idx_tx_idempotency_key`,
the historical `AddQuizTitleConstraint` procedure, one quiz FK instead of two
equivalent FKs in `quiz_moderation_audit` and a different moderator FK name.
The delete and update rules match the clean installation. The installed schema
also uses an ASCII literal in `assignment_stop_commands.bulk_assignment_id`
and `IGNORE_SPACE` in three answer triggers and two V108 routines. The fixture
recreates these differences only in disposable MySQL. Both anchors are pinned.
Changing or removing a known difference requires reviewing the fixture and the
resulting fingerprints. Never substitute the clean fingerprint for a failed
observation of the installed database.

The installed V238 application account owns all six procedures, six functions
and 114 triggers. Both CI upgrade paths reproduce application ownership in
disposable databases and use CD's runtime account checks before startup and
after readiness. If `Object definition not visible` appears, compare the counts
of routines, readable definitions and matching definers in `information_schema`
as the application account. Confirm the serving identity and investigate the
ownership difference before retrying. Keep routine bodies out of incident logs.
The check never grants extra privileges or changes production definers.

The `regressions` flag in CI evidence describes the additional historical
cases. Every full build must still verify the packaged candidate on both
the clean and installed upgrade paths, including a restart on the installed
path. A failed parallel check prevents publication. See the
[selection rules](../testing-guide.md#required-flyway-upgrade-check-1131).

1. The existing one-day CI transfer archive contains the JAR and a small
   `flyway-upgrade.json`. The deployment tools check the source run and attempt,
   release, digest, MySQL profile, readiness and observed serving SHA before
   building the image. CI publishes no release archive for a PR.
2. Inside the production concurrency group, the guard rechecks the route and
   the existing MySQL container and volume. Before starting the application it
   compares the image JAR digest, resolved datasource, schema-owner grants,
   MySQL 8.4.13 settings, binary logging enabled, creator trust disabled and
   read-only observations of Flyway history and physical objects with CI. After
   private readiness both final fingerprints must match before switching the route.
   An extra table left by interrupted DDL blocks rollout even with no failed
   history row. History-only reports cannot authorize a deployment.
3. Only after successful rollout does CD publish `flyway-serving-<run>-<attempt>`
   containing a single `serving.json` with the release and verified schema identity.
   This tiny report follows the repository artifact lifetime independently of
   the transfer archive, which is removed after successful delivery. The next
   build checks the deployment attempt, archive digest, size and file identity.
   Do not include database dumps or application logs in either archive.

### When verification stops

- For an incompatible migration, read the small `flyway-upgrade-failed.json`
  in the failed CI attempt. Use the failed version, MySQL category and
  [local upgrade check](../testing-guide.md#required-flyway-upgrade-check-1131).
  A green administrative install cannot override a failed application upgrade.
- If a different release reached production while CI was running, rerun the
  full CI check against the latest verified report. A skipped or superseded
  release needs no new report. Retrying CD with stale evidence cannot qualify it.
- A failed upload after a successful switch, an expired report or a missing
  source commit requires a fresh observation. Verify the actual serving SHA,
  successful CD run and attempt, current grants, settings and strict Flyway
  validation. Compare the schema to a replay from that immutable commit.
  After operator review, update the exact seed run/attempt and matching initial
  release and schema in `flyway_release.py` and `flyway_schema.py` through review.
  Keep the V238 prefix guard unless a separately reviewed reconciliation
  establishes a new history. Repeat the full check. Never reuse an older
  successful report for a later rollout.
- For failed history, unknown schema drift or partial DDL, preserve the serving
  backend and use the backup and isolated restore process in
  [#430](https://github.com/Gegcuk/QuizMaker/issues/430). Verify any reconciled
  state before declaring a new anchor. No automatic repair or rollback of DDL
  occurs. A switch rollback protects traffic only.

## Observe a switch or recover an interrupted job

1. Confirm the triggering CI run, exact artifact and old/new release identities in the job output. A candidate must have the expected immutable image revision and return `UP` through the loopback TLS listener for its slot. The job probes private readiness again immediately before the switch. After switching, the job waits for a new accepting Nginx generation and verifies the public probe against the matching upstream and the original candidate's container ID.
2. The old worker generation keeps serving its in-flight requests after the switch. During the wait for all draining workers, including ones started by an intervening reload, the deployer checks the serving container's identity and probes its private readiness endpoint on each poll. A failed check starts rollback without waiting for the old requests to finish. Before retiring the old container, the deployer runs the final public HTTPS checks and then makes a fresh private readiness request. A worker or cleanup warning leaves the inactive container for review.
3. The rollback restores the previous Compose and environment files and checks the previous container's identity and private readiness before reloading the route. The deployer checks private readiness again after the final marked public probes, regardless of worker observation. If the worker list is unavailable before or just after the reload, it retains both containers because it cannot confirm the drain. **Rollback verified** means the previous settings, public route and private readiness were confirmed. The release remains failed. If the outcome is unverified or the job was interrupted, pause other rollouts, retain both containers and run a fresh marked public probe. Compare the exact upstream with `docker ps` published ports and the running image revision. An on-disk route or image tag alone does not establish which instance is serving traffic.
4. To restore the previous route after confirming its container is still healthy, run `sudo -n /usr/local/sbin/quizmaker-nginx-rollout switch <previous-port>`. Verify the new Nginx worker generation and repeat the marked public probe with the previous port. If restoration is still uncertain, keep both containers and escalate with the release SHAs, probe stage and bounded outcome. If the report mentions retained restart settings, reconcile the private files with the identified serving release before resuming deployments. Keep these files out of reports.
5. For deferred retirement, confirm the current route and healthy backend from another marked probe. Confirm there are no draining workers left and identify the exact inactive container by loopback binding and image. Then stop and remove only that inactive container by ID. Leave MySQL, shared volumes, images and unrelated containers in place.

Each deployment loads a unique `quizmaker-backend:build-<sha>-<cd-run-id>-<attempt>` tag and publishes that verified build reference in Compose. A retry of SHA C can load C2 while C still serves. If C2 fails, restarting from the restored settings still resolves to C. The `quizmaker-backend:<sha>` alias is updated only after the final HTTPS and readiness probes. The deployer retains the image previously referenced by that alias under `retained-<sha>-<image-id>`. If updating the alias fails, check the build reference in the installed configuration and the image ID serving the route. The verified build remains available through its own tag.

## Preview backend image retention

The deployment job reports `Backend release storage preview` after verified HTTPS, private readiness and confirmed retirement of the old container. The report lists distinct image IDs, recognized backend tags and protection reasons. It is an inventory of references. Candidate counts do not estimate reclaimable bytes because images can share layers.

1. In the rollout log, identify the active image and `verified-rollback` image. A successful A → B → C → C leaves C active and preserves B. The deployer records the previous image ID verified by the switch and tags it as `quizmaker-backend:rollback-<full-active-sha>`. The release-check script also recognizes existing 12-character rollback tags. A repeat of the first rollout with missing evidence skips the preview until a subsequent distinct rollout records a verified pair.
2. Review the protected IDs. Stopped containers protect their images too. References from other repositories, unknown tags and ambiguous revisions also protect images. Docker can report the managed repository's own digest alongside its tags. Check `eligible` for recognized obsolete references, including distinct image IDs built from the same SHA. Image and tag removal stays disabled in this stage.
3. To repeat the preview between deployments, use a copy of the reviewed scripts on the deployment host. Run as the deploy account from the normal deployment directory, using the existing Docker and Nginx privileges.

   ```sh
   cd /var/www/quizmaker-backend
   python3 -B /path/to/reviewed-source/server/backend/rollout_backend.py --preview-storage
   ```

   Expect matching fresh route and readiness probes, an unchanged inventory across both reads, and the same protected IDs if the references are unchanged. If the report is skipped, keep the images and reconcile the serving image and the saved `backend-release-storage.json` with verified rollout evidence. A tag or timestamp alone cannot establish which release served traffic. Keep the state file across deployments and failed attempts. Preview failures after a healthy automated rollout are warnings.

## Measure deployment storage on an isolated host

1. Use a disposable Linux Docker host with the intended storage driver, filesystems and representative release layers. Stage only the verified application bundle and synthetic fixtures. Identify the actual directories used for the temporary transfer archive, extracted bundle and Docker storage. If Docker uses a separate snapshot store, include its filesystem too.
2. On the isolated host, substitute the real disposable directories for the placeholders and run the following before transfer and throughout transfer, extraction, `docker load`, handoff and interrupted-load recovery. Label samples by phase and capture interval minima as well as the boundary samples.

   ```sh
   transfer_dir=/path/to/transfer
   bundle_dir=/path/to/extracted-bundle
   docker_root=$(docker info --format '{{.DockerRootDir}}')
   stat -c '%d %n' "$transfer_dir" "$bundle_dir" "$docker_root"
   df -PB1 "$transfer_dir" "$bundle_dir" "$docker_root"
   docker system df -v
   ```

   For each filesystem, subtract the minimum available bytes from that filesystem's pre-transfer available bytes. When multiple directories resolve to the same device, use one observed minimum across the overlapping phases. When they use different devices, keep each device's result separate. Compare archive size, tar size and new layer allocations to explain the peak. Do not add bytes already present at a later checkpoint a second time. Record sampling limitations and unrelated writes separately.
3. On the isolated host, run `docker history --no-trunc <candidate-image>` and confirm only one JAR-sized layer. Confirm UID/GID 1001, a writable uploads directory and the normal readiness check. Run three distinct releases and repeat the third. Record the protected IDs and the image/tag inventory before and after preview. Force a subsequent switch to fail after candidate traffic is observed. Verify the prior route serves again, the previously verified rollback ID is preserved, and the failed rollout publishes no storage preview.
4. Remove only the drill's disposable inputs and inspect recovery after interrupting an owned transfer or load. Keep the measured peaks, the failure checkpoints and the proposed free-space reserve with the release evidence. Obtain release-owner approval of the numeric reserve before introducing capacity refusal or historical image deletion. Inspect shared caches separately from release references.

## Isolated drill

Run against disposable services, with dedicated container names, ports, storage and synthetic data. Record the tested source tree and image identities. Hold one representative request across the switch with a reached barrier, continue sending new requests, and verify the held request committed once. Check pre-switch refusal, a failure after candidate traffic was observed, and restored traffic on the same prior instance. Verify a failed rollback check leaves both instances available. Check that MySQL keeps the same instance and that probe diagnostics expose only operation, identity and outcome. Preserve the resulting local report with the release evidence.

See the [25 December 2026 drill record](#25-december-2026-drill-record), [final route validation drill](#final-route-validation-drill), [drain and rollback observation drill](#drain-and-rollback-observation-drill) and [private readiness at switch and retirement](#private-readiness-at-switch-and-retirement) for the review regressions and their observed results.

### 25 December 2026 drill record

This drill verified the review corrections to [#427](https://github.com/Gegcuk/QuizMaker/issues/427) on an isolated local Docker host. Docker Compose was `5.7.0`, the MySQL image was the pinned `8.4.13`, and the SSH probe used `drone-ssh` `1.7.3`.

Workflow revision [`.github/workflows/deploy-backend.yml` at `7074e299`](https://github.com/Gegcuk/QuizMaker/blob/7074e29912fc2bd37131e523b3c7983d181781c3/.github/workflows/deploy-backend.yml), Git blob `a4e50389eab4794a549fadad32aa76a0434715f1`. The release labels below were assigned locally for the drills.

| Drill | Previous A | Candidate B | Later candidate C |
|---|---|---|---|
| Nginx reload race | `f381765849454baa83dec36b5566456600000000` | `1626682d2e17433a8d4591a816748c5a00000000` | `65211e147ba248af84daa1ea6acef09d00000000` |
| Verified JAR | `d2f24f5678324572bd443be92fab17ec00000000` | `3a8168a1985e4264ae85b0935b13258f00000000` | `7e976c3ed43b4fd4a0332f594126282500000000` |

| Scenario | Evidence |
|---|---|
| Real `docker compose run` and restart | The one-off candidate passed HTTP readiness and published the expected loopback port. Its original restart policy was `no`. The rollout's update and inspect verified `unless-stopped` on that same container. After PID 1 terminated, Docker incremented the restart count. The same ID recovered readiness and HTTP 200 on the same port. |
| Extra reload during the forward switch | The original captured workers exited before a POST entered a worker from an intervening reload. After traffic switched, that worker was observed draining and the old container stayed up. The held POST returned HTTP 200 and inserted one row in MySQL. The client also received 79 successful requests across the switch. |
| Extra reload during rollback | The candidate served traffic before the forced external failure. An extra reload put the held POST on another worker. After the route returned to the same previous container, the candidate stayed up until the POST returned HTTP 200 and inserted one row. A separate unverified-rollback case retained both containers. |
| Candidate lost before switch | The regression test reaches the final switch decision after the rollback image has been tagged. A missing port binding and an unhealthy candidate each stop before Nginx changes routes. |
| Private settings in SSH logs | The pinned SSH binary ran the actual workflow script against a disposable SSH host with synthetic settings. Both success and an injected MySQL preflight refusal reached the file check. All 90 values arrived, the staged dotenv was mode `0600`, and the commands were logged without values or shell tracing. Temporary dotenv files were removed in both cases. |
| Verified backend JAR | Two QuizMaker instances returned 111 successful API discovery responses during the switch. A later attempt reached the candidate API, then a controlled failure restored the same previous container. MySQL retained its container identity and start time. |

The Nginx race drill used the installed rollout control and synthetic HTTP handlers writing to a real MySQL instance. The Compose restart drill separately exercised the actual port-discovery and restart-policy operations. The SSH drill used local stubs for production Docker and MySQL preflight. Containers and networks created for these drills were removed after verification.

The four-worker `clean verify` completed 13,425 tests with zero failures, errors or skips. Merged JaCoCo coverage was 91.14% line and 72.17% branch, meeting both gates. The verified source fingerprint was `93ccea973e1b93d41a6bd11bde2540cdf0a39be3e2ed4e85bc997fc8f93f6465`. The JAR used in the container rehearsal had SHA-256 `3a2b7901c70e1920469dffde06a0bdeed4156a0999c749f4ca82da79ff282977`.

### Final route validation drill

The 25 December 2026 follow-up used the same workflow revision and real Nginx routing with synthetic HTTP handlers and MySQL `8.4.13`. Fixture release A was `61d7ea473bf846fb8aa48ef7aa74f66200000000` and B was `9074ed6c02f444c9bf0972b3e003a74100000000`.

| Scenario | Evidence |
|---|---|
| Final candidate liveness fails | B served HTTPS and its Compose and environment files were installed. A held POST on A completed with HTTP 200 and committed exactly one row. After the workers drained, B returned HTTP 503. The rollout failed, restored both previous files and reverified the same A container. |
| Final restored-route liveness fails | A passed the first checks after rollback. The final HTTPS request then returned HTTP 503. The rollout reported an unverified rollback, retained both containers and left the previous restart settings installed. |
| Worker or cleanup failure | The regression tests reach the real rollout and final route verification. A worker census failure or an inactive-container removal failure produces a warning when the live candidate remains healthy. A failed final candidate check still rolls back when worker observation is unavailable. |
| Verified JAR continuity and rollback | The switch returned 109 successful API-discovery responses. An injected failure immediately after the later candidate served its final API probe triggered a verified rollback to the same previous container. MySQL kept the same container ID and startup timestamp. |

The verified JAR drill used fixture release A `317f08a0efe944c1a1b13ae3b36e952a00000000`, candidate B `a4de94bc196a43939a9c3f3287142be800000000` and later candidate C `36b29b67a27f4767832de521bda15da000000000`. Release labels identify the isolated containers. Their JAR was the same verified artifact. The isolated containers and networks were removed after the drills.

The follow-up four-worker `clean verify` completed 13,425 tests with zero failures, errors or skips. Merged JaCoCo coverage was 91.14% line and 72.17% branch, meeting both gates. The verified source fingerprint was `7854297cadf5e8d1dca5b41b83dbdc39351259a3fc3a60a7778633c5c27b26ec`. The packaged JAR had SHA-256 `4c43aaee3e18c860bdc0cb1d31b72dae900d944901156862f3d598a17fe14f06`. The tested rollout script had SHA-256 `7f711e9bb1bde6e165be47f35553930e42b764eac222c904ec724c0bc274de51`.

### Drain and rollback observation drill

The 25 December 2026 follow-up used the same workflow revision and isolated Nginx and MySQL `8.4.13`. The synthetic handlers used release A `969a31dcae544313949df46d9beabc3600000000`, B `fcdae4eb5b874cf2b627643cc2d0943400000000` and C `3bff1c30f8b7457db6aed2bd2df4be0700000000`.

| Scenario | Evidence |
|---|---|
| Candidate readiness fails with a request in flight | A worker from an intervening Nginx reload still held the POST on A. After B began serving HTTPS and its restart settings were installed, B's private readiness returned HTTP 503 while Docker still reported `healthy`. With a 0.5-second poll on this fixture, the rollout issued the rollback 0.87 seconds after the fault while the POST was still open. The same A container and both previous files were verified. The POST returned HTTP 200 and inserted exactly one row. |
| Worker observation fails during drain and before rollback | Two consecutive worker census errors occurred after C began serving traffic. The rollout failed, reloaded Nginx once to serve A, verified the restored public HTTPS route, restored the previous files and retained both containers. The held POST on C returned HTTP 200 and inserted exactly one row. |
| Verified JAR loses database access | The successful switch returned 111 API-discovery responses. In the next rollout, the serving candidate's isolated MySQL account was locked and its sessions were closed after it passed private readiness. Its next readiness check failed in the drain loop. With worker observation made unavailable, the rollout reported failure, restored HTTPS to the same previous container and retained both instances. The previous instance still had database access. |

The verified JAR drill used fixture releases A `bdba1ad81a914851a5fbf21770b2357000000000`, B `7c93d3aa6f674767a10c21b6b24c3faf00000000` and C `c2a65ae3b73a4ab5945f59e15a371ec900000000`. The release labels identify the isolated containers. All instances used the same verified artifact. MySQL kept the same container ID and startup timestamp throughout the drills. The isolated containers and networks were removed after verification.

The four-worker `clean verify` completed 13,425 tests with zero failures, errors or skips. Merged JaCoCo coverage was 91.14% line and 72.17% branch, meeting both gates. The verified source fingerprint was `0e12cf00752c250302e8cb64a1de43c5631256df8dc97a63c734a1b1a040e5be` and the packaged JAR had SHA-256 `09b265f7706a3d1cd0e4f77fc5b77b3f8c9ca3e207997100ad3e077d9e4bde6f`. The tested rollout script had SHA-256 `4a2f2e7222bcd0accca767261396a15ea4732bc1e012966a90526f1cbdc1e2e3`.

### Private readiness at switch and retirement

The 25 December 2026 follow-up used the same workflow revision, isolated Nginx and MySQL `8.4.13`, and Docker's scheduled healthchecks. The drill locked each affected instance's own MySQL account to fail private readiness without affecting the other instance or restarting MySQL.

| Scenario | Evidence |
|---|---|
| Before the switch | B returned HTTP 503 on private readiness while Docker still reported `healthy`. The job failed before the reload. A kept its route and settings. |
| After the candidate's final HTTPS checks | C served HTTP 200 on liveness and API discovery, but the DB-backed request and private readiness returned HTTP 503 while Docker reported `healthy`. The job failed and restored the same healthy A container, Compose file and environment file. |
| After the restored instance's final HTTPS checks | The rollback restored D and confirmed the worker drain. Liveness and API discovery remained HTTP 200 while private readiness and the DB-backed request returned HTTP 503. The job reported an unverified rollback and retained both containers. |
| Healthy switch | The switch from A to D returned 47 successful API discovery responses. A held POST completed with HTTP 200 and inserted exactly one row in MySQL. |

The synthetic handler fixture releases were A `49b759cd9362443588858559c8dbcdbd00000000`, B `82e3549fb3a044d8b96b98d973298daf00000000`, C `4dd213dd26354d298c33bd075827129c00000000`, D `0341ca7e86b1446091a7f7b40a4ef76100000000` and E `fe97a41f0fb5410ca218bd2fd8a685b500000000`.

The same three failure cases passed using the verified backend JAR. The healthy JAR switch returned 106 successful API discovery responses. The JAR fixture releases were A `89315e6fd0c34e24a8dc95a202733e4100000000`, B `4dfbf1cf425940f2940e4ecfde69747e00000000`, C `0fbfa6512108415eb65c7e0481731eba00000000`, D `cea132efe3a2470786f6862dc25b577400000000` and E `6073c222a9d042a699937b9b302e503f00000000`. MySQL kept the same container ID and startup timestamp in each drill. The isolated containers and networks were removed after verification.

The four-worker `clean verify` completed 13,425 tests with zero failures, errors or skips. Merged JaCoCo coverage was 91.14% line and 72.17% branch, meeting both gates. The verified source fingerprint was `91f24d6ac0bcf10bcccaaa012c37ecb4f3bf0bc8977e77c9739884d89b1681ff` and the packaged JAR had SHA-256 `fdd92e10b5645c93fe3c77dc265488f55ca7a604143fd1eb9231fe6c48187014`. The rollout script had SHA-256 `25b7a46786433baa672656a7bce2689ea566424feb0ec30f9876619e21d97ec1`.
