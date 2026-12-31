# QuizMaker: local HTTP test environment

A collection for repeatable Postman requests against the application in Docker
on your own computer. It uses real MySQL and the Flyway-managed schema. Nginx
exposes only `http://127.0.0.1:8080`; the application and MySQL share a separate
internal network. Management port `8081` and MySQL are not published to the host.

## Run the 44 regression folders in Postman Desktop

Use the idle [local Docker stack](#start-and-update-the-application) and the
verified backend JAR in `target/`. The CLI handles MySQL, fixture setup and
cleanup. **Postman Desktop** sends the application requests and evaluates the
tests in a single local run. Recovery and Configuration stays in the CLI.

1. From the repository root start the fixture process and leave its terminal open.

   ```sh
   python3 -B postman/fixtures/suite.py prepare
   ```

2. Wait for **Desktop ready**. On first use import
   `postman/data/QuizMaker.Desktop.postman_collection.json` into **Local Items**.
   Use **QuizMaker — Desktop Regression**. The original Local Docker collection
   remains available for individual scenarios. Repeat the import after a source
   collection or generator change. Replace only the generated Desktop copy.
3. In **Run → Functional → Local**, keep the default order and all **1,175**
   entries selected. Use one iteration, no data file and no delay. Enable
   **Turn off logs during run** and **Run collection without using stored cookies**.
   Disable **Keep variable values**, **Save cookies after collection run** and
   response persistence where available. Select **Start run** once. Do not use
   cloud runners, sync the run, or export its raw results.
4. When the run finishes or after stopping it, run this in a second terminal.

   ```sh
   python3 -B postman/fixtures/suite.py finish
   ```

The CLI waits for the original application to be healthy, removes its test
database, grants and local inputs, and reports the path to `summary.json`.
An interrupted run, failed assertion, incomplete folder, leaked session,
deadlock or lock timeout returns a nonzero status even if restoration succeeds.
The report counts the 1,087 distinct scenario steps separately from the 88 fixture
requests. Conditional cleanup, repeated polls and question creation in folder 70
can change the HTTP count.
Folder 37 skips its two fallback deletes after a successful bulk delete and
still verifies that both questions are absent. Start a fresh `prepare` for
each run. If the process is killed, use the recovery command below with the
private directory printed at startup.

The CLI binds to `127.0.0.1:17843` and accepts only the current step in the
prepared run. A one-time file in `~/Postman/files/quizmaker-desktop/` opens
the session. Keep Postman's working directory at `~/Postman/files`. No manual
password, file selection or environment import is needed. Desktop 12.41.3 may
lock **Persist responses for a session** on. In this mode the local session
can show disposable credentials and tokens even after CLI cleanup. When local
session retention is inappropriate, use the CLI regression workflow below.

Each folder starts with `QM Start` and ends with `QM Check`. These requests
prepare data just in time, observe login limits and verify database effects.
Time recorded for `127.0.0.1:17843` includes fixture work and any wait for
available sign-ins. For example, `/68/start` can spend most of a minute waiting
for the logins from folder 67 to leave the quota window before preparing its
two publications. The CLI prints the wait in seconds. Exclude these control
requests when assessing backend latency on port 8080.
Live and the multi-device races use additional local synchronization while
requests are running. A brief wait on an attempt row is deliberate. The
observer releases the row after establishing both requests overlap.

The Desktop JSON is generated from the primary collection, with no secrets
embedded. To refresh only the export use `python3 -B postman/fixtures/suite.py desktop`.
It does not start Docker or run Newman.

## Run both collections on one database

From the repository root, use the idle local Docker stack, one verified Java 17
backend JAR under `target/`, Python 3.11+ and Newman on PATH or cached locally as
`newman@6.2.1`. The fixture compiler uses the macOS JDK locator. Every invocation
creates a new catalog in the existing local MySQL container.

```sh
python3 -B postman/fixtures/suite.py all
```

| Command argument | Collection | Behavior |
| --- | --- | --- |
| `regression` | [QuizMaker — Local Docker](QuizMaker.postman_collection.json) | 44 folders on one running app, including Live, assignments, concurrent attempts and Adaptive publication |
| `recovery` | [QuizMaker — Recovery and Configuration](QuizMaker.Recovery.postman_collection.json) | 10 folders that need an app restart, a feature transition or a configuration tied to a generated revision |
| `all` | Both, in that order | One database, shared accounts and source quizzes, one summary and cleanup |

`--list` prints the plan without touching Docker. Repeat `--folder` to select a
subset, for example `all --folder 67 --folder 68 --reverse`. For 11 and 70,
select either the whole folder or one independent child per folder. For example,
`regression --folder 11.02 --folder 70.08` runs just the role lifecycle and
the retired topic scenario on fresh fixtures. Folder numbers stay
stable across collections. The CLI runs each folder in a separate Newman
process so transient credentials and request flow stay local to that scenario.
Import both JSON files for inspection in Postman. A plain desktop collection run
cannot perform the Docker transitions, Live host actions or MySQL observations.

Four sets of the six approved personas share one database. Each set owns the two
private source quizzes defined below. The original usernames remain available
to the legacy access checks. The runner prepares mutable resources such as
rooms, grants, deadlines and disposable publications just before their folder.
It accounts for login windows without changing server quotas. The test-only
Spring entry point loads the existing local assignment, recording and deferred
generation adapters from a temporary mount. External provider calls stay isolated.

| Recovery folder | What must survive or change |
| --- | --- |
| 42 | A queued Live response survives restart and scoring resumes after the host closes the round |
| 54 | The section start policy refers to a specific newly published revision |
| 55 | The same branch resumes after restart and remains inspectable while new starts are paused |
| 57 | A completed activity can be recovered after new assigned starts are disabled |
| 60 | The exam resumes on the same item and its released score survives a pause on new starts |
| 61 | Published grades and an imported question retain the original difficulty |
| 62–63 | Learning replays the original review or practice acknowledgement without duplicating progress |
| 64 | Ordinary practice works during Learning disablement, invalid settings fail safely and re-enabling preserves progress |
| 69 | A 45-minute attempt survives withdrawal of the increase, disabling the optional routes and replay after restart |

Folder **40** stays in regression because it checks replay with scoring already
enabled. Folder **42** also checks recovery after scoring is re-enabled and
therefore belongs to the second collection.

The CLI prints its private run directory. Inspect `summary.json` there for
folder outcomes, failed request names, counts, session checks and InnoDB
counter differences. A failed assertion leaves the overall exit status
nonzero and the other folders still run. On exit the runner restores the
original Compose profile, checks readiness, and removes its own database,
grant and private inputs. If interrupted before cleanup completes, rerun
`python3 -B postman/fixtures/suite.py cleanup --directory "$run_dir"` with
the exact printed directory. The existing individual fixture commands below
remain available for focused work.

## What server/local contains

`server/local/` defines this local test runtime. The `server` directory groups
container configurations; these files are used by the local Postman workflow,
not by a remote-server test or deployment workflow.

| File | Local purpose |
| --- | --- |
| `Dockerfile` | Packages the application JAR built from this checkout into a local container |
| `Dockerfile.dockerignore` | Restricts the build context to the JAR and local application configuration |
| `compose.yaml` | Starts the application, MySQL and Nginx, with local volumes and an internal application network |
| `application-local.properties` | Selects local settings, readiness checks, fake provider configuration and the existing no-op email provider |
| `nginx.conf` | Routes the localhost gateway to the application container |
| `.gitignore` | Excludes generated private fixture state and temporary files |

For example, a request follows Postman -> `127.0.0.1:8080` -> Nginx -> the local
application -> local MySQL. External providers stay isolated. The generated
`server/local/.env` holds local credentials and is excluded from Git.

## Start and update the application

From the primary checkout root, with Docker Desktop running:

```bash
./tools/local-api.sh up
./tools/local-api.sh status
```

Requires JDK 17, Python 3 and Docker Compose. On macOS, the script automatically
selects an installed JDK 17; set `JAVA_HOME` on other systems. The first build may
download Maven dependencies and base images. No Java dependencies are added.

Each `up` runs `clean package` with tests skipped, builds an image from the
resulting JAR and waits for all three containers to become healthy. It builds
the current checkout, including uncommitted changes; it does not run Git pull.
Finish concurrent edits in this checkout before building. The Git SHA is stored
in `org.opencontainers.image.revision`; changes under `src`, `pom.xml` or `.mvn`
add the `-dirty` suffix.

Local database passwords and application keys are generated on first startup in
`server/local/.env` with mode `600`. Git ignores this file. The script prevents
same-named credentials in the calling shell from overriding the generated
values. Keep this file with the existing Docker volumes: generating a new
password does not change the password of an already initialized MySQL instance.

## Postman collection and environment

Import the local collections and the matching environment if needed:

- `QuizMaker.postman_collection.json`: **QuizMaker — Local Docker** collection.
- `QuizMaker.Recovery.postman_collection.json` contains **QuizMaker — Recovery and Configuration**.
- `environments/Local-Docker.postman_environment.json`: the matching environment,
  with `baseUrl=http://127.0.0.1:8080` and an empty `accessFixtureData` placeholder.

See the [Postman import documentation](https://learning.postman.com/docs/getting-started/importing-and-exporting/importing-data/).
Select the environment, open the collection and choose **Run**. A routine smoke
check needs only **00 Smoke**, one iteration and no data file. Use the local
Collection Runner in the desktop application: a cloud runner cannot access your
computer's localhost.

The table covers both collections. Use `suite.py --list` for the execution order.
The per-folder instructions below describe standalone runs. The unified CLI
handles those setup, host action and cleanup steps automatically.

| Folder | Purpose |
| --- | --- |
| `00 Smoke` | Four requests that do not create user data |
| `10 Auth` | Repeatable registration, login, me and logout scenario |
| `11 Access` | Existing permissions, private quiz ownership and the teacher role grant and removal |
| `20 Quizzes and attempts` | Repeatable private quiz CRUD with five prepared questions |
| `21 Quiz revision publication` | OpenAPI coverage for completed feature #935: publication, exact replay and conflicts |
| `22 Publication ownership` | Independent child scenarios for quiz ownership and question-source authority during publication |
| `23 Custom Learning` | Issue #840: custom progression, mixed FSRS sessions, replay, timezone confirmation and practice |
| `24 Nested Learning` | Issue #841: independently runnable private-set structure, shared cycle views, deduplication, paging and ownership |
| `25 Question translations` | Issue #94: incomplete and complete author versions, exact replay and ownership |
| `26 Sectioned quiz authoring` | Issue #632: publish, replay and read section revisions with and without cases, check source validation and deny a foreign reader |
| `27 Rubric authoring` | Issue #636: save and publish rubric versions, replay and read history, reject an incompatible version and deny a foreign reader |
| `28 Live admission` | Issue #583: two-seat individual lobby, wrong-account grant, full lobby, exact replay and command conflict |
| `29 Live membership` | Issue #653: restore an existing membership, leave, remove as host, and check exact replay and denial after termination |
| `30 Live responses` | Issue #586: accept and replay one answer, reject a foreign grant, an expired round and a changed command |
| `31 Live snapshot and resume` | Issue #657 checks host and participant snapshots, cursor advancement and gap recovery |
| `32 Individual Live standings` | Issue #658: host preview and publication, hidden/released participant pages, grant isolation and exact replay |
| `33 Authorized question copy` | Issue #91 with an explicit copy grant, exact replay, revocation and guarded cleanup |
| `34 Live roster` | Issue #654 with individual host and participant views, paging, and current membership checks |
| `35 Private Flashcards` | Issue #497 with ordered private decks, shared owned attachments, immutable card history, and archive |
| `36 Bulk question updates` | Issue #90 checks partial success, retained tags, repeated input, and guarded cleanup |
| `37 Bulk question deletion` | Issue #89 checks atomic deletion, mixed-owner denial, exact retry, and guarded cleanup |
| `38 Live late admission` | Issue #1002 checks active-session join, missed-round visibility, reconnect, exact replay, and finished-session denial |
| `39 Live current question` | Issue #1003 reads a pinned question discovered from the participant snapshot and checks foreign grants, stale versions, and the saved deadline |
| `40 Individual Live scoring recovery` | Issue #1005 checks a score released by the worker before exact HTTP replay |
| `41 Individual Live event streaming` | Issue #1006 reads a committed SSE notification, checks subscription denial, and recovers from an event gap |
| `42 Individual Live conformance` | Issue #671 verifies the answer after restart, final scoring and exact replay |
| `43 Immutable HOTSPOT presentation` | Issue #818 checks saved forms across image revisions and an ungraded survey |
| `44 Assignment availability` | Issue #798 checks revocation, foreign scope, replay and the distinct emergency permission |
| `45 Transcription billing history` | Issue #308 checks filtering, invalid sources, anonymous access and logout |
| `46 Recording upload` | Issue #317 verifies a pending recording without starting transcription or generation |
| `47 Legacy practice feedback` | Issue #690 checks optional v1 feedback, atomic batches, scoring, review and answer keys using the prepared Java basics quiz |
| `48 Practice hints and feedback` | Issue #605 covers v2 authored hints, single and mixed batch feedback, replay, locks and reconnect in a disposable local catalog |
| `49 Generation validation` | Issue #455 checks private input errors for text, document and upload, including the required file in the multipart schema |
| `50 Formal exam publication` | Issue #1066 binds an exact formal policy and release rule, verifies the closing boundary, and exercises replay and scoped access |
| `51 Sectioned attempt completion` | Issue #1080 verifies a confirmed final section, exact replay, and terminal resume |
| `52 Public v2 practice` | Issue #609 checks public practice start with the published response and scoring rules |
| `53 Scenario publication and preview` | Issue #1074 publishes one immutable scenario and checks both preview branches, replay and author authority |
| `54 Sectioned attempt start and result` | Issues #1079 and #711 cover the revision-specific start policy, clock, delivery and result |
| `55 Assigned scenario start` | Issues #1075, #1077 and #670 cover a retained branch, protected inspection and restart |
| `56 Completion-only activity` | Issue #1063 publishes and previews a reflection, rejects an unissued notice, and completes one required question without retaining the response |
| `57 Assigned completion activity` | Issue #1072 publishes the rostered assignment, verifies scoped preview and start, and reopens one completed reflection |
| `58 Versioned scenario rules` | Issue #1076 rejects unreachable defaults and verifies routes by points and choice |
| `59 Shared quiz generation start allowance` | Issue #269 covers shared limits across input types, replay, independent authors and cancellation |
| `60 Formal exam D38` | Issue #668 verifies resume, release timing and a retained grade after pausing new exams |
| `61 Versioned question difficulty` | Issue #1067 checks exact grades, legacy author edits, publication replay and protected revision history |
| `62 Nested Learning review` | Issue #1083 checks shared progress and verifies that deleting a set releases its unfinished practice |
| `63 Learning history practice` | Issue #1084 verifies the two history selectors and exact practice replay |
| `64 Author publication to first Learning review` | Issue #1082 verifies the author-only publication, enrollment and first durable review |
| `65 Formal exam deadline extensions` | Issue #1068 checks an authorized extension, foreign denial, replay and the exam cap |
| `66 Formal exam attempt adjustments` | Issue #1071 covers an extra attempt, restoration, replay and denial of a duplicate restoration |
| `67 Practice concurrent submissions` | Two sessions race answers and submissions while a different participant makes progress independently |
| `68 Drafts and editable responses` | Two sessions edit the same item and compete with submission, with checks for stale drafts and unconfirmed proposals |
| `69 Formal exam extra time` | Issue #712 checks consent, revocation, private reads, restart and retained timing |
| `70 Adaptive quiz publication` | Issue #693 checks eight independent v2 author journeys from a fresh draft to coverage and publication |

Run **24 Nested Learning -> Private sets and shared due views** in the local
desktop Runner, one iteration, without iteration data. Use the same prepared
authors and unshared `accessFixtureData` as Custom Learning. Disable response
persistence, retained variable values and cookies; turn off Runner logs. Run the
whole child again with new UUIDs to verify repeatability; running its parent
executes the same independent scenario.

The scenario reads live discovery and the learning/quizzes/questions/auth
contracts first. It publishes a disposable two-question private quiz, enrolls
existing FSRS cycles, and checks that Biology -> Anatomy and an overlapping quiz
reference select the same cycles exactly once. It covers bounded continuation,
graph-stale cursors, exact/changed command replay, stale versions, ancestor-cycle
rejection, foreign-owner and unauthenticated denial, and unchanged schedules
after repeated reads. Deleting Biology retains Anatomy and its question cycle.
Only run-created sets and the guarded run quiz are removed; original prepared
questions are checked unchanged, both sessions are logged out and transient
values are cleared. The separate nested session scenario belongs to #1083.

The unrelated draft-create discrepancy **D-001** in
[tracker #938](https://github.com/Gegcuk/QuizMaker/issues/938) remains a visible
failed status assertion (documented 200, observed 201). Successful setup may
continue to issue checks and guarded cleanup; the assertion is not weakened.

Smoke checks `GET /api/v1/health`, `GET /api/v1/api-summary`,
`GET /v3/api-docs/auth` and unauthenticated `GET /api/v1/auth/me`.
Expected statuses are **200, 200, 200, 401**, with **12 passing assertions**.
For example, unauthenticated me returns `ProblemDetail` with `status=401`, while
public health returns only `{"status":"UP"}`. The application Docker healthcheck
separately checks MySQL and disk readiness.

The collection rejects destinations outside localhost:8080 and disables cookies
and redirects. Smoke uses `No Auth`; Auth sends Bearer credentials only where
needed. Keep tokens and user passwords out of exported files. After later
collection edits, export it back into this directory and review the diff before
committing.

## Private Flashcards (#497)

Use the local stack containing the verified Flashcards build and the existing
prepared reader and author accounts. The reader creates owned content with
ordinary authenticated access. The author is a separately authorized account
used for the wrong-owner checks.

1. Run `python3 -B postman/fixtures/flashcards.py prepare`. It checks the local
   contract and writes an ignored, private CLI environment at
   `postman/data/FlashcardRunner.private.json`.
2. Run **35 Private Flashcards** once with the bundled Postman CLI using that
   environment, redirect following disabled and payload uploads disabled.
   For the desktop Runner, use only the unshared local values and disable
   response persistence, retained values, cookies and Runner logs.
3. Run `python3 -B postman/fixtures/flashcards.py cleanup` even after a failed
   iteration. The helper matches the authenticated fixture owner, unique run
   marker and original command IDs before deleting synthetic data from the
   dedicated local Docker database. It verifies that the run's decks, cards and
   receipts are gone.
4. Repeat from preparation to cleanup with fresh identifiers.

The scenario reads live API discovery and the `flashcards` OpenAPI contract.
It covers exact and changed create retries, editing and reading an older
revision, ordering and stale continuation, attaching a card to two owned
decks, detaching one membership, wrong-owner reads and owner-readable archive.

## Immutable HOTSPOT presentation (#818)

On an idle dedicated local stack, use the approved backend tree and enable the internal
synthetic S3 route before running the scenario:

```sh
POSTMAN_HOTSPOT_ENABLED=true POSTMAN_HOTSPOT_STORAGE_ENDPOINT=http://gateway:8082 ./tools/local-api.sh up
docker exec quizmaker-postman-gateway-1 nginx -t
docker exec quizmaker-postman-gateway-1 nginx -s reload
```

Prepare the shared local personas with `./tools/local-api.sh fixtures`
if needed. Then run `python3 -B postman/fixtures/hotspot_presentation.py prepare`.
The fixture uses the application's real publication and start services and a synthetic image
storage adapter. It creates one isolated quiz, two graded attempts on different revisions and
an ungraded survey on the first revision.

Run **43 Immutable HOTSPOT presentation** with `postman/data/HotspotPresentationRunner.private.json`
as local iteration data. The scenario discovers the live contract, reads the older saved form,
the republished attempt and the survey, and checks that the unfinished review and answer key
return `409`. A different author receives `404` for the older attempt.
The returned image URL identifies the original retained object. The backend checks metadata
through the internal synthetic S3 route. The collection itself only calls the loopback API.

Run `python3 -B postman/fixtures/hotspot_presentation.py cleanup` after each run, including
failed runs. Repeat setup for the next run and keep the two private data files unshared.

## Assignment availability (#798)

Run **44 Assignment availability** against the verified backend JAR. The
fixture temporarily runs that JAR on the dedicated localhost stack with a
new MySQL catalog and exact synthetic assignment scope. Reserve the local
stack for the run. The existing catalog and volumes stay in place.

```bash
run_dir=$(mktemp -d /private/tmp/quizmaker-798-XXXXXX)
python3 -B postman/fixtures/assignment_availability.py prepare "$run_dir"
python3 -B postman/fixtures/assignment_availability.py seed "$run_dir"
```

Run all 12 requests once using `runner.private.json` from the scratch directory.
Use the collection's localhost guard and the Runner privacy settings described
above. The scenario discovers the `assignments` OpenAPI group, checks
`revokeAssignmentAvailability`, exercises authenticated and foreign-scope
access, verifies exact replay and changed-input conflict, and checks the
separate permission required by `emergencyCancelAssignment`.

```bash
python3 -B postman/fixtures/assignment_availability.py check "$run_dir"
python3 -B postman/fixtures/assignment_availability.py cleanup "$run_dir"
```

Run cleanup after a failed iteration as well. The helper restores the previous
localhost application and removes the disposable catalog. Start the next run
with a fresh catalog and command identity.

## Individual Live admission (#583)

Use the verified local build with the `live` OpenAPI group enabled by the Docker
profile. Prepare the standard local accounts and source questions with
`./tools/local-api.sh fixtures` if needed. From the checkout, run
`python3 -B tools/local_api_fixtures.py live-prepare` before each iteration.
The helper creates a private disposable quiz and publication, then prepares the
Live session and three scoped grants. The application serves every join request.
The backend MySQL tests exercise the host's internal grant issuance and revocation.

Use the private `postman/data/LiveAdmission.private.json` as the local-only
`liveAdmissionFixture` environment value. Reuse the existing unshared
`accessFixtureData` for the prepared accounts. Leave both Shared Values empty.
Run **28 Live admission** without iteration data using the desktop Runner or
the bundled Postman CLI with a local collection and environment. Disable
response persistence, retained variables, cookies, logs and results upload.
The script discovers the group and reads the live schema. It then checks an
anonymous request, a grant for a different account, rejection of trailing JSON
before admission, both seats, the third
participant's `FULL` conflict, exact replay at capacity and changed-command
conflict. It logs out the three sessions and clears the transient values.

After each run, including a failed run, use
`python3 -B tools/local_api_fixtures.py live-cleanup` and clear the local
`liveAdmissionFixture` value. The helper verifies the run UUID, host and marker
before removing the synthetic session, grants and memberships and soft-deleting
the disposable quiz. The prepared source questions and immutable publication
history are retained. Run prepare again for the second run to obtain a new UUID.

After the admission review fixes, two independent localhost runs on 6 December
2026 each completed 16 requests and 16 assertions with zero errors or skips.
Each cleanup removed exactly two
memberships, and all three logout assertions passed per run.

## Active-session Live admission (#1002)

Use the dedicated local build with Live admission, membership and resume
enabled. The local profile enables these operations. Run **38 Live late
admission** with one iteration, no iteration data, and cookies, redirects,
stored runner values, response persistence and results upload disabled.

1. Run `python3 -B postman/fixtures/live_responses.py prepare-late-admission`.
   It creates an open session and a finished session with grants for the same
   participant. Both sessions start without a membership. MySQL integration
   tests cover the actual host start and round writers.
2. Load `postman/data/LiveLateAdmission.private.json` into the unshared local
   `liveLateAdmissionFixture` value. Use the existing unshared
   `accessFixtureData` value for login.
3. Run the full folder. It checks API discovery and Live schemas, joins the
   open session, verifies that its first round stays hidden, reconnects, and
   replays the original join. It also verifies the scoped-grant and finished
   session denials.
4. Run `python3 -B postman/fixtures/live_responses.py cleanup-late-admission`
   and clear `liveLateAdmissionFixture` after each run. A successful run has
   one membership and zero responses before cleanup. Prepare fresh rooms and
   commands for the second run.

## Individual Live current question (#1003)

Use the dedicated local build with Live admission, resume and responses enabled.
In **39 Live current question**, run one iteration without iteration data.

1. Run `python3 -B postman/fixtures/live_responses.py prepare-current-question`.
   The helper publishes a disposable true/false quiz and prepares two sessions
   for the same reader, with one open window and one expired window.
2. Set the unshared local Value for `liveCurrentQuestionFixture` from
   `postman/data/LiveCurrentQuestion.private.json` and use the prepared local
   `accessFixtureData`. Keep redirects, cookies, response persistence and
   retained Runner values disabled.
3. Run the whole folder. It reads the live OpenAPI contract, obtains the
   round version and item from the participant snapshot, checks the safe
   presentation, and verifies denial with a foreign grant, stale version,
   expired window or missing bearer. It signs the reader out.
4. Run `python3 -B postman/fixtures/live_responses.py cleanup-current-question`
   and clear `liveCurrentQuestionFixture`. Repeat the whole run with fresh
   setup and guarded cleanup.

## Individual Live membership (#653)

Use a local build with `quizmaker.live.membership.enabled` and Live admission
enabled. Reuse the admission fixture setup and the same unshared environment
values described above. Run `python3 -B tools/local_api_fixtures.py live-prepare`
before each run. Select **29 Live membership** in the local Runner with one
iteration, no iteration data, no retained variables, and disabled cookies,
response persistence, logs, and results upload.

The folder reads live discovery and Swagger before signing in the host and two
participants. It restores the original membership and checks the saved time,
validates the documented version bound, and confirms that an unrelated grant or
a nonhost action is denied. One participant leaves, and the host removes the
other. Both commands replay the exact acknowledgement, both terminal members
are denied restoration, and the original join command cannot restore the removed
member. The folder logs out every session and clears the temporary values.

After each run, including a failed run, use the guarded `live-cleanup` command
and clear the local-only `liveAdmissionFixture` Value. Confirm the two run-owned
memberships were removed. Prepare a fresh fixture for the second run. Keep the
prepared source questions and the Shared Values intact.

The final local build completed two independent runs. Each executed 23 requests
and 23 assertions with no failures, skips, or script errors. Guarded cleanup
removed both run-owned memberships after each run.

## Individual Live responses (#586)

Use the dedicated local build with Live join and response routes enabled. Prepare
the standard local personas first if needed. For each independent run, prepare
fresh synthetic prerequisites with `python3 -B postman/fixtures/live_responses.py prepare`.
Copy the private fixture file `postman/data/LiveResponses.private.json` into the
local-only `liveResponseFixtureData` Value. Reuse the existing unshared
`accessFixtureData` for the participant login. Both Shared Values stay empty.

Run **30 Live responses** locally with one iteration and no iteration data.
Disable cookies, redirects, stored runner variables, response persistence, runner
logs and results upload. The scenario checks the real named `live` schema, an
anonymous request, a grant scoped to another session, a request after the saved
deadline, the current-round acknowledgement, exact replay and changed-command
conflict. An absent body and a JSON null body both return the documented bounded
400 problem with no parser diagnostics. The scenario logs out the participant and
erases transient values.

After every attempt, run `python3 -B postman/fixtures/live_responses.py cleanup`
and clear the local-only fixture Value. Cleanup checks the run's UUIDs, owner and
unique markers. A successful run has one persisted response and two synthetic
memberships before cleanup. The helper removes both test sessions and their rows,
then archives the disposable quiz and question. Published immutable history is
retained under the existing lifecycle. Prepare a fresh fixture for the second run.

The review-corrected local image passed two independent Postman CLI runs of 12
requests and 12 assertions each. Neither run had skipped checks or script errors. Each
cleanup removed one run-owned response and both synthetic memberships.

## Individual Live snapshot and resume (#657)

Build the localhost stack with Live admission and HTTP resume enabled. The
local profile enables both. Run **31 Live snapshot and resume** with cookies,
redirects, stored runner values, response persistence and results upload disabled.

1. Run `python3 -B postman/fixtures/live_responses.py prepare-resume`. This creates
   two disposable rooms and obtains participant cursors before opening their
   rounds. The fixture saves an outbox notification for one room and leaves a
   gap in the other. The host round writers have their own MySQL integration tests.
2. Load `postman/data/LiveResponses.private.json` into the unshared local
   `liveResponseFixtureData` Value. Use the existing unshared `accessFixtureData`
   Value for the prepared participant and host.
3. Run the complete folder. It checks discovery and live schemas, participant and
   host snapshots, exact replay, cursor advancement, gap recovery, and access
   denials. It signs out both accounts.
4. After each run, including a failed run, execute
   `python3 -B postman/fixtures/live_responses.py cleanup` and clear
   `liveResponseFixtureData`. Cleanup verifies run ownership and removes the
   disposable Live sessions, memberships and events. Use fresh fixtures for
   each iteration.

If authentication returns `429` during rapid consecutive runs, wait for the
indicated `Retry-After` and finish cleanup before preparing another fixture.

## Individual Live standings (#658)

Build the dedicated localhost stack with Live admission, responses and standings
enabled. The local profile enables them. Run **32 Individual Live standings**
with one iteration and cookies, redirects, retained runner values, response
persistence, logs and results upload disabled.

1. Run `python3 -B postman/fixtures/live_responses.py prepare-standings`.
   It creates two run-owned rooms and submits one real HTTP response. It then
   seeds the internal scoring and close facts and a second eligible member in
   the manual-release room. When the background worker has already scored the
   answer, setup preserves that score and uses its committed tie time. MySQL
   integration tests exercise the actual scorer and round closure services.
2. Load `postman/data/LiveResponses.private.json` into the unshared
   `liveResponseFixtureData` Value, with the existing unshared
   `accessFixtureData` Value. Both Shared Values stay empty.
3. The folder checks discovery, the named Live schemas, current account and
   grant scope, hidden standings before release, the host preview, rejection of
   a second JSON document before publication, exact replay and conflict, and
   the two released participant pages after finish. It signs out both users
   and clears transient values.
4. Execute `python3 -B postman/fixtures/live_responses.py cleanup` after every
   run and clear `liveResponseFixtureData`. Cleanup verifies run ownership
   before removing the publication, score, response and Live fixtures. Use a
   fresh fixture for a second independent run.

## Individual Live scoring recovery (#1005)

Build the dedicated local stack with scoring enabled for this scenario.

```bash
POSTMAN_LIVE_SCORING_ENABLED=true ./tools/local-api.sh up
python3 -B postman/fixtures/live_responses.py prepare-scoring
```

The disposable fixture submits the original answer through the Live response
route and records its receipt. It prepares the internal host's final close in
the local database. The application worker alone creates the score.

Load `postman/data/LiveScoring.private.json` into the local-only
`liveScoringFixtureData` Value, or use a local JSON iteration file with one
row whose `liveScoringFixtureData` is the JSON-encoded fixture string. Reuse
the unshared `accessFixtureData` Value for the prepared reader. Leave Shared
Values empty. Run **40 Individual Live scoring recovery** with one iteration
and a 500 ms request delay, with persistence, redirects, cookies, Runner logs,
and results upload disabled. The folder checks live discovery and schemas,
authentication, the automatically released one-point table, exact response
replay, and logout. A pending page is checked and polled before replay.

The bundled Postman CLI can run the same folder with a local collection and
environment file. Use `--delay-request 500 --ignore-redirects --no-report-events
--no-upload-request-bodies --no-upload-response-bodies --no-upload-headers`.
The requests disable cookies. Keep the environment file private and remove it
after the run.

After each run, execute `python3 -B postman/fixtures/live_responses.py cleanup-scoring`
and remove the local scenario value or private iteration file. Prepare a fresh
fixture for the second run. The scoring switch for the local stack defaults to
off for the other scenarios. With scoring enabled, the ordinary Live fixture
cleanup also removes its own queued work, scores, and standings data.

## Individual Live event streaming (#1006)

Use the prepared local accounts and the dedicated localhost stack:

```bash
POSTMAN_LIVE_SSE_ENABLED=true ./tools/local-api.sh up
python3 -B postman/fixtures/live_responses.py prepare-stream
```

Load `postman/data/LiveStream.private.json` as the unshared local
`liveStreamFixtureData` Value. Reuse the unshared `accessFixtureData` Value.
Run **41 Individual Live event streaming** with one iteration, no redirects
or cookies, and response persistence and results upload disabled. When the
Runner starts **07 Open the authorized event stream**, run
`python3 -B postman/fixtures/live_responses.py release-stream` in a second
terminal. The helper makes the fixture's original outbox event eligible for
dispatch and expires that run's grant so the open response ends. The Runner
checks the real SSE frame, denies the original expired grant, and recovers an
independent event gap through HTTP resume.

After every run, execute `python3 -B postman/fixtures/live_responses.py cleanup-stream`
and clear the local fixture Value. Prepare a new fixture for the next run.
The SSE and dispatch switches default to off in the local stack.

## Individual Live conformance (#671)

Run **42 Individual Live conformance** twice against the verified local build.
Use the supported offline Runner settings from the scoring scenario. Keep the
standard `accessFixtureData` locally. Create `liveConformanceFixtureData` as an
unshared local value and clear it when finished. For the CLI, supply both values
through a temporary private environment file.

1. Start the dedicated local application with scoring and dispatch disabled.
   Run `python3 -B postman/fixtures/live_responses.py prepare-conformance`. The
   helper records a cursor before the synthetic host opening and submits one
   real response through HTTP. The saved grant, cursor, original request and
   receipt are in `postman/data/LiveConformance.private.json`.
2. Restart only the application with `POSTMAN_LIVE_SCORING_ENABLED=true`,
   preserving the local MySQL volume and leaving dispatch disabled. Use the
   same verified image and configuration apart from the scoring switch.
3. Run the folder with the saved fixture, one iteration and a 500 ms request
   delay. It checks the original event and personal answer status after
   restart, and that the open game has no released standings. When **Q671 07
   Wait for the released table after local host close** starts, run
   `python3 -B postman/fixtures/live_responses.py finish-conformance` in a
   second terminal. The final close is seeded because host round control is
   internal. The application worker owns the score and the API owns the table
   and exact response replay. The MySQL conformance suite exercises the real
   host writer and retention worker.
4. After logout or a failed iteration, run
   `python3 -B postman/fixtures/live_responses.py cleanup-conformance`.
   Verify the run-owned response, membership and notices were removed and
   prepare a fresh room for the next run.

Use **41 Individual Live event streaming** for the separate SSE check through
the local Nginx proxy. Its fixture uses a finite stream so the Runner can
assert the delivered frame and then check HTTP recovery.

After loading the gateway configuration, run
`python3 -B postman/fixtures/check_live_proxy_logs.py`. It sends anonymous
synthetic requests and checks that the access log keeps the Live methods and
statuses while masking identifiers and request metadata. An ordinary health
request verifies that the existing access format is still active elsewhere.

## Individual Live roster (#654)

Use the verified localhost build with Live admission, membership and roster
enabled. The local profile enables those routes. Run `34 Live roster` for one
iteration with redirects, cookies, retained runner values, response persistence
and results upload disabled.

1. Run `python3 -B tools/local_api_fixtures.py live-prepare`. Use its
   `postman/data/LiveAdmission.private.json` in the unshared
   `liveAdmissionFixture` Value and the existing unshared `accessFixtureData`.
2. The scenario discovers the `live` OpenAPI group, checks both roster page
   schemas and requires `entries` in each. Two users join the room through HTTP.
   The host and participant views must agree on the pseudonyms across both
   pages. A foreign grant, an ended membership and the stale page version each
   exercise their documented problem response. The scenario signs out all three
   users and clears the transient values.
3. Run `python3 -B tools/local_api_fixtures.py live-cleanup` after every run and
   clear the local `liveAdmissionFixture` value. Check cleanup before preparing
   a fresh fixture for a second run. The team visibility transitions are covered
   by the MySQL application tests.

If cleanup login is rate limited, wait for `Retry-After` and repeat cleanup
before preparing another fixture.

## Authorized question copy (#91)

Run **33 Authorized question copy** twice against the verified localhost build
with the prepared private `accessFixtureData` local value. The scenario reads
discovery and the live `questions`, `quizzes` and `auth` contracts first.
It creates a uniquely marked source question in the prepared private draft.
The three command routes reject vendor JSON with `415`. The quiz author can
read the source, then receives permission to copy it. An exact retry returns
the same copy and provenance IDs. Reopening the question list and detail
identifies the copy with `copied: true` while preserving the original text.
After revocation, an older grant replay cannot restore permission and the
existing copy remains readable. The scenario verifies both identities before
deletion, checks the original draft question count after cleanup, and ends
both sessions. Each run generates fresh command IDs.

## Bulk question deletion (#89)

Run **37 Bulk question deletion** twice against the verified local build. Use the
local `accessFixtureData` value from `postman/data/Access.private.json` and the
`javaQuizId` from the `author_a` entry in `postman/data/Personas.private.json` as
`bulkQuestionAuthorQuizId`. Both prepared quizzes must be unpublished private
drafts without attempts or moderation locks.

The folder checks the live `questions` OpenAPI operation `bulkDeleteQuestions`
and its duplicate-ID error, creates three run-marked questions, and checks that a
mixed-owner batch leaves them visible. A valid batch deletes the two owned
questions, and an exact retry returns `404`. The folder checks the restored draft
counts, removes any remaining run question only after checking its marker and
draft, and logs out both authors.

## Bulk question updates (#90)

Run **36 Bulk question updates** with the local `accessFixtureData` value
created by the fixture helper. Set the local environment value
`bulkQuestionAuthorQuizId` to `javaQuizId` from the `author_a` entry in
`postman/data/Personas.private.json`. The scenario checks that both prepared
authors own their respective private drafts before it creates questions.

The folder reads discovery and the live Questions, Quizzes, and Auth specs
first. It creates two run-marked tags and three temporary questions. A mixed
request updates the author's two questions, gives the same `NOT_FOUND`
outcome for an inaccessible or missing question, and retains the existing
tag. Repeating the same request returns `UNCHANGED` for both authorized
questions. The folder also checks nullable options, duplicate IDs, padded
difficulty values, anonymous requests, and a signed-in reader without
`QUESTION_UPDATE`. The read after a padded value was rejected confirms the
question retains its previous difficulty.

Run the folder twice, one iteration each. Each run verifies the marker and
resource identity before deletion, checks the original question counts of
both drafts, and signs out all four local sessions.

## Transcription billing history (#308)

Run **45 Transcription billing history** with the Local Docker environment and
the same unshared `accessFixtureData` value as [11 Access](#repeatable-permission-checks-11-access).
Use one iteration without redirects, stored cookies, request logs or saved responses.
The eight requests discover `billing/getTransactions`, check its typed source filter,
reject anonymous access, sign in the prepared reader, query the first page with
`source=TRANSCRIPTION`, reject an invalid source and verify that logout revokes access.
The scenario clears its temporary login and access values and can run again immediately.

An empty page is valid for an account without recording charges. This read-only
billing scenario creates no reservation or payment. The [MySQL integration suite](../docs/testing-guide.md#transcription-billing-308)
checks a populated page against real transcription movements.

## Generation validation (#455)

Run **49 Generation validation** twice with the Local Docker environment, one
iteration per run. Use the prepared author and unshared `accessFixtureData`
from [11 Access](#repeatable-permission-checks-11-access). Set the working
directory to this repository's `postman/` directory so the upload can read
`fixtures/generation-notes.txt`. Disable redirects, cookies, saved responses,
retained variable values and Runner logs.

The folder discovers the auth and quizzes groups and checks the required
binary file part ([D-022](https://github.com/Gegcuk/QuizMaker/issues/938)).
The 18 requests include eleven invalid starts across all three generation
operations. They cover fractional counts, a numeric difficulty, an overlong
title, an out-of-range time per question and extra JSON after a valid
object, including an unfinished second object. Uploads send each setting once
in the form. Count errors must identify `questionsPerType` without returning
the submitted chapter title. The folder checks for HTTP 400 without private
input, compares the author's job count before and after, signs out and clears
its temporary variables.

## Shared quiz generation start allowance (#269)

Run **59 Shared quiz generation start allowance** against the verified JDK 17
JAR on the idle dedicated localhost stack.

```sh
run_dir=$(mktemp -d /private/tmp/quizmaker-269-postman-XXXXXX)
python3 -B postman/fixtures/generation_start_allowance.py run "$run_dir"
```

The helper captures live discovery and the Auth, Quizzes and Documents OpenAPI groups.
It prepares two synthetic authors with one processed document each in an
isolated catalog. Accepted jobs stay queued in the fixture, so the collection
can cancel them through the public API without dispatching any provider work.
Exercise document, text and multipart upload starts, then recover the first
job with its original key after the common allowance runs out. Check the
retry header and problem detail, changed-input conflict and a second author's
independent start. Busy text and upload commands with or without an idempotency
key return the documented conflict while the document job is queued. The document
list still contains only the original source. After cancellation, the original
commands can start with their existing keys. The helper checks committed jobs,
operation links, allowances, billing and the number of documents and chunks after
exhausted attempts. It restores the original localhost app and removes its
temporary catalog, grants, upload mount and private fixture files.

Use a new private directory for the second iteration. Use `contract` to
capture discovery and OpenAPI, or `cleanup` with the original directory after
an interruption.

## Practice hints and feedback (#605)

Reserve the idle local Docker stack and use the verified JDK 17 backend JAR in `target`.
This fixture temporarily mounts it on the dedicated localhost app with an isolated MySQL
catalog and the four practice adapters enabled. It compares the container JAR with the
verified artifact. Keep the original local image and volumes in place.

```bash
run_dir=$(mktemp -d /private/tmp/quizmaker-605-postman-XXXXXX)
python3 -B postman/fixtures/practice_feedback.py prepare "$run_dir"
python3 -B postman/fixtures/practice_feedback.py seed "$run_dir"
```

The fixture publishes a synthetic private quiz over HTTP and starts a personal attempt via
the internal #600 service. Public start belongs to #609. Use `runner.private.json` from
the scratch directory as the unshared local environment for one complete iteration of
**48 Practice hints and feedback**. Disable redirects, cookies, persisted responses,
retained variable values and Runner logs. Keep private environment values local.

The folder discovers `attempts-v2`, checks `requestPracticeHint`, `acceptAttemptResponse`,
`acceptAttemptResponseBatch` and `readParticipantAttempt`, then signs out. Replays keep the
same body and key. A changed answer or another hint on a locked item returns 409.
The mixed batch returns feedback in form order. Both choice questions omit `correct`
on distractors. The ordering question displays its three steps in reverse order. The
scenario checks the exact option IDs and solution order on acceptance, replay and
reconnect. All six item grades are restored while the total remains withheld.

```bash
python3 -B postman/fixtures/practice_feedback.py check "$run_dir"
python3 -B postman/fixtures/practice_feedback.py cleanup "$run_dir"
```

Run cleanup even after a failed iteration. It restores the original localhost application
and verifies removal of the disposable catalog. Use a fresh directory and fixture for each run.

## Public v2 practice (#609)

Run **52 Public v2 practice** on the idle localhost stack with the JDK 17 JAR from
the four-worker verification. The shared practice helper uses a fresh catalog,
publishes a synthetic quiz and prepares its exact #701 response/scoring bindings.
The fixture verifies that an unprepared revision produces `START_CONTRACT_UNAVAILABLE`
before applying the real internal publisher-owned bindings. The collection creates the attempt through the
`attempts-v2/startPublicPracticeAttempt` operation and reads the documented DTOs
and errors from the live spec. Use one iteration with redirects, cookies and
payload reporting disabled.

```bash
run_dir=$(mktemp -d /private/tmp/quizmaker-609-XXXXXX)
python3 -B postman/fixtures/practice_feedback.py prepare "$run_dir"
python3 -B postman/fixtures/practice_feedback.py seed "$run_dir"
postman collection run postman/QuizMaker.postman_collection.json \
  -e "$run_dir/runner.private.json" -i "52 Public v2 practice" \
  --delay-request 250 --working-dir "$run_dir" --no-insecure-file-read \
  --ignore-redirects --no-report-events --no-upload-request-bodies \
  --no-upload-response-bodies --no-upload-headers
python3 -B postman/fixtures/practice_feedback.py check "$run_dir"
python3 -B postman/fixtures/practice_feedback.py cleanup "$run_dir"
```

The scenario replays the original start, answer and submit bodies with their
original keys. One submitted answer earns zero and the other earns one. The
periodic processor publishes a total of `1/6`, and the released review preserves
four unanswered items. The fixture-only polling interval is one second. The
collection reports time from the submit acknowledgement to the first observed
release. The database check verifies one public binding, one result, one release
and zero legacy attempts. Repeat from a fresh scratch directory. Always run
cleanup, including after a failed assertion, to restore the local app and remove
the disposable catalog and private environment.

## Legacy practice feedback (#690)

Run **47 Legacy practice feedback** as a single folder with one iteration and
the same unshared local `accessFixtureData` value as **20 Quizzes and attempts**.
Disable cookies, redirects, saved responses, retained variables and Runner logs.
Use the private Java basics fixture with its original five questions.

The 24 requests check discovery and the live `attempts` and `quizzes`
specifications, including the `429` response and `Retry-After` header for shared
submissions. The scenario starts a fresh `ALL_AT_ONCE` attempt. A wrong answer
returns explicit `false` without the solution. Duplicates return `422`. A null
batch item and shared submissions without a cookie return `400`. A fresh read
confirms only the first answer was accepted. The corrected batch mixes compact
and full feedback. Completion counts each answer once. Default review includes
the submitted responses and the answer key excludes them.

Cleanup checks the owner, quiz, attempt ID, start time and first accepted
answer before deleting the run's attempt. The initial start timestamp can have
finer precision than the stored second. Subsequent reads must agree exactly.
The scenario verifies deletion through a fresh GET and signs out. The prepared
quiz and questions remain in place.

## Private recording upload (#317)

Run **46 Recording upload** against `media/uploadRecording`. Use an idle,
healthy localhost stack and the JDK 17 jar from the verified checkout.
The helper mounts that jar, checks its digest and supplies a disposable
MySQL catalog, a reader, a private filesystem store and a personal scope.
The inspection worker stays idle. Existing volumes and fixture accounts
remain in place.

1. From the repository root, use Python 3.11 or later and make the local `postman` CLI available on `PATH`. Run the entire scenario with one command.
   Use the same Compose settings that started the localhost app, including any
   Live scoring, SSE, or Hotspot overrides. The helper checks that the current
   settings and local image can reproduce the running app before preparing the run.

   ```bash
   run_dir=$(mktemp -d /private/tmp/quizmaker-317-XXXXXX)
   python3 -B postman/fixtures/recording_upload.py run "$run_dir"
   ```

2. Check the separate Postman, database, and cleanup outcomes. Expect 13 requests
   and at least 13 passing assertions. The helper
   restores the verified original application, checks that its temporary
   catalog and grant are absent, and removes its private working files. The
   caller's directory remains available for inspection. A fresh directory
   should have the same zero disk usage before and after each successful run.

   ```bash
   du -sk "$run_dir"
   ```

3. If cleanup reports failure, keep the directory until recovery completes.
   After restoring access to the original Docker stack or its image, or after
   the other fixture releases the stack, retry the cleanup for that directory.
   Restore matching Compose settings before retrying an app switch. Cleanup
   preserves files it cannot identify as this run's own. If catalog creation
   was unconfirmed, verify the catalog and grant separately before taking any
   manual action. A retry can finish after both are confirmed absent.
   Use a fresh directory for each new run.

   ```bash
   python3 -B postman/fixtures/recording_upload.py cleanup "$run_dir"
   ```

4. Inspect older directories individually before removing any files. Check
   the directory owner, the recording fixture label on the local app, and
   whether the specific disposable catalog and grant still exist. Leave
   directories with active or uncertain ownership for recovery. Avoid bulk
   cleanup by filename or prefix.

The 13 requests discover the contract, check anonymous access, sign in,
reject a malformed UUID, a missing boundary parameter, an unterminated file
part and a text file, accept a synthetic WAV, replay the same file and UUID,
reject changed bytes and verify session revocation. The two malformed forms
use raw bodies so the Runner cannot repair their framing.
The database check expects one private source, one pending inspection, zero
reservations and zero generation jobs. Recoverable interruption triggers
cleanup, and a failed assertion keeps its original exit status. If the scenario
passes and cleanup fails, the command exits unsuccessfully. Keep generated
files local.

Run the cleanup regression tests without starting Docker or Postman.

```bash
python3 -B -m unittest discover -s postman/fixtures -p test_recording_upload.py -v
```

## Repeatable Auth scenario

Open **10 Auth -> Run**, select **QuizMaker — Local Docker**, choose **Local** and
leave iteration data empty. Run all six requests in their original order. Use
two iterations to check repetition. Disable **Persist responses for a session**,
**Keep variable values** and **Save cookies after collection run**; enable
**Turn off logs during run** and **Run collection without using stored cookies**.

| Step | Request | Expected result |
| --- | --- | --- |
| 1 | `POST /api/v1/auth/register` | 201; unique new user with the existing registration roles |
| 2 | `POST /api/v1/auth/login` | 200; access/refresh tokens and positive lifetimes in milliseconds |
| 3 | `GET /api/v1/auth/me` | 200; the same UUID, username, email and roles |
| 4 | `POST /api/v1/auth/logout` | 204 with no response body |
| 5 | `GET /api/v1/auth/me` with the old access token | 401 ProblemDetail |
| 6 | `POST /api/v1/auth/refresh` with the old refresh token | 401 ProblemDetail |

One iteration has **15 assertions**; two have **30**. Smoke + Auth contain ten
requests and 27 assertions per iteration. `authRun*` exists only in run-scoped
`pm.variables`; passwords and JWTs are not persisted to environment/collection
variables, response examples or source JSON. The password is cleared after
login, and tokens after the last step. An assertion failure stops the chain.
Running a step without its prerequisites is rejected. See the
[Postman variable scope documentation](https://learning.postman.com/latest-v-12/docs/use/send-requests/variables/variables).

Each run creates a separate account, such as `qma_<unique-suffix>`. Logout revokes
the session; the account remains in the local database. There is no automatic
account deletion or registration-limit bypass. On `429`, respect `Retry-After`.
Email verification stays enabled: this uses the existing login behavior after
normal registration and the existing no-op email provider.

## Repeatable permission checks: 11 Access

Run both children with `python3 -B postman/fixtures/suite.py regression --folder 11`
or the full Desktop workflow. The second child requires the disposable suite.

### 01 Existing permissions and ownership

Uses prepared `qmfx_reader`, `qmfx_author_a` and `qmfx_admin` accounts. The target
is the PRIVATE DRAFT **HTTP basics** quiz owned by `qmfx_author_b`. This scenario
does not create users, roles or questions.

1. Refresh local data files if needed: `./tools/local-api.sh fixtures`.
2. Open **11 Access → 01 Existing permissions and ownership → Run**, select **QuizMaker — Local Docker** and **Local**.
3. In **Environments -> QuizMaker — Local Docker**, paste the contents of local
   `postman/data/Access.private.json` into the **Value** column for
   **accessFixtureData**. Leave **Shared Value** empty; show it using
   **Show as column -> Shared Value**. Do not use Share for this variable. Only
   the local value in this Postman installation is populated.
4. Return to Runner. Leave **Iteration data** empty, use **1 iteration** and run
   all 16 requests in their original order. Disable **Persist responses for a
   session**, **Keep variable values** and **Save cookies**; enable **Turn off
   logs during run** and **Run collection without using stored cookies**.
5. Choose **Rerun** to repeat. Multiple iterations reuse the prepared accounts
   and open/close fresh sessions each time.

On the installed Postman plan, attaching data files requires a subscription.
The local environment value lets this scenario run without data files. It
accepts a fixture object or a one-element array containing it. Missing or invalid
data stops the scenario before the first login.

Local Value is not synchronized to Postman Cloud; shared value is separate.
See [Postman environment variables](https://learning.postman.com/latest-v-12/docs/use/send-requests/variables/environment-variables).
The environment file in Git keeps `accessFixtureData.value` empty. Do not replace
this template with an export of a populated local environment.

| Check | Expected result and evidence |
| --- | --- |
| Administrator calls `GET /api/v1/admin/roles` | 200 with named roles and permissions. Each of the five built-in fixture roles has exactly one TRANSCRIPTION_CREATE grant. ROLE_USER lacks QUIZ_CREATE, ROLE_QUIZ_CREATOR has QUIZ_UPDATE without moderation permissions, and ROLE_ADMIN has ROLE_READ |
| Reader calls `POST /api/v1/quizzes` with a valid body | 403 ProblemDetail; the reader's own quiz totalElements is unchanged |
| Author A calls `PATCH /api/v1/quizzes/{id}` for B's private quiz | 403 ProblemDetail; administrator reads before and after, and every response field matches |

Each actor first logs in and confirms UUID, username, active status and exact
roles through `/auth/me`. Target identity and distinct owners are checked before
writes. A denial is not accepted as evidence if the actor is wrong, the quiz is
missing or the author has lost QUIZ_UPDATE. Reader pagination uses `size=1`.

Request 03 checks the initial grants from `admin` / `getAllRoles` (#1029). A deliberately
revoked permission stays revoked on restart. The scenario reports any difference
from the local fixture defaults without modifying grants.

A successful run has **37 assertions**. Three explicit logout requests run at
the end. Assertion failures route execution to cleanup; one failed logout does
not cancel the others. Negative cases check subsequent state even after an
unexpected successful HTTP status. Temporary `accessRun*` is cleared at the end;
tokens are not saved to environment or collection variables. Manually stopping
Runner or losing the API can prevent logout completion.

`Access.private.json` is generated from the same private state, has mode `600`
and is ignored by Git. The collection contains variable references and does not
write credentials to shared values. On another computer, populate local Value
from that computer's private file; do not import it as a shared environment,
collection or cloud dataset. If broken access control unexpectedly creates or
changes a quiz, the scenario reports the failure rather than concealing it by
automatically restoring fixtures.

### 02 Grant and revoke the teacher role

The suite supplies a separate reader from its second account pool. The scenario
checks the administrator and reader UUIDs through `auth / me`. It resolves
`ROLE_QUIZ_CREATOR` by name from `admin / getAllRoles` and checks the required
permissions before using `assignRoleToUser` and `removeRoleFromUser`. Each of
the three fresh reader sessions checks the exact roles and submits the same
`questions / createQuestion` request. Expect 403, 201 and 403 respectively.
Only the successful session may delete the question, after checking its ID
and run marker. The administrator removes the temporary grant before the
last login. The suite discards the entire test catalog even after a failure.

## Repeatable quiz lifecycle: 20 Quizzes and attempts

Uses `qmfx_author_a` from the existing local **Value** of `accessFixtureData`.
No additional passwords, UUIDs or data files are needed. The folder finds the
author's PRIVATE DRAFT **Java basics** quiz and checks its five questions against
`fixtures/question-sets.json`.

Open **20 Quizzes and attempts -> Run**, select **QuizMaker — Local Docker**,
**Local**, one iteration and all **19 requests** in their original order. Leave
**Iteration data** empty. Disable **Persist responses for a session**, **Keep
variable values**, **Save cookies after collection run** and **Stop run if an
error occurs**; enable **Turn off logs during run** and **Run collection without
using stored cookies**. Do not run individual steps: transient scenario state
enforces their order.

| Steps | Expected behavior |
| --- | --- |
| 01–04 | Login, verify author UUID/roles, find the source quiz and check five distinct prepared questions |
| 05 | Create a PRIVATE DRAFT named `Local CRUD <UUID>`; 201 |
| 06–10 | Link existing MCQ_SINGLE, MCQ_MULTI, TRUE_FALSE, FILL_GAP and ORDERING questions; 204 each |
| 11–12 | Read the new quiz and questions; verify owner, visibility, count, UUIDs and content |
| 13–14 | Update title, description, difficulty to MEDIUM and estimatedTime to 12; read back the saved changes |
| 90–92 | Recheck owner and unique title before deletion, DELETE 204, then GET 404 ProblemDetail |
| 93, 99 | Original questions/associations match their initial state; logout 204 and clear transient variables |

One successful run has **40 assertions**. **Rerun** creates a fresh quiz. Two full
consecutive desktop runs passed all 40 checks each. Original users, active quizzes,
questions and association rows matched their initial snapshots; zero active
fixture sessions or active scenario quizzes remained.

An assertion failure routes the chain to cleanup. Deletion permits only the UUID
created by this run, after checking its owner and one of the run's two unique
titles. Source and foreign fixture quizzes are explicitly excluded. Existing
questions are linked, never edited or deleted. The token and other `quizCrud*`
state stay in `pm.variables` and are cleared at logout. Manual Runner interruption
or an unavailable API can prevent deletion/logout completion.

Deletion uses the application's existing soft delete: the quiz disappears from
the API while its marked row remains in local MySQL. Tombstones are not purged.
External services are not called.

## OpenAPI and revision publication: 21 Quiz revision publication

[AGENTS.md](AGENTS.md) requires public OpenAPI from the local application before
requests and assertions. Paths, methods, authentication, parameters, constraints,
response schemas, errors and replay semantics come only from Swagger. Fixtures
are inputs. Implementation code may be read after a failed HTTP check or initial
run for diagnosis. A runtime discrepancy remains a visible contract failure;
observed behavior does not replace the expected result. Prioritize the latest
completed feature on the main branch with a merged PR, completed owning issue
and available contract; an unfinished branch does not count as published.

At preparation time, the selected completed feature in `master` was
[#935](https://github.com/Gegcuk/QuizMaker/issues/935), merged through
[PR #937](https://github.com/Gegcuk/QuizMaker/pull/937), with successful CI run 860.
The verified container revision was `1eb446d666a6a5a56c4ab3b7b2d1bc96d3ef9a27`.
Contracts came from `/api/v1/api-summary`, `/v3/api-docs/quizzes`,
`/v3/api-docs/questions` and `/v3/api-docs/auth`. The main operation is
`publishQuizRevision`: `POST /api/v1/quizzes/{quizId}/publications`, with named
`PublishQuizRevisionRequest` and `QuizRevisionPublicationResponse` schemas.

Open **21 Quiz revision publication -> Run**, use the same local environment,
one iteration and all **41 requests**, with no iteration data. It uses the
existing local `accessFixtureData` Value. Runner privacy settings match folder 20;
**Stop run if an error occurs** stays disabled so cleanup can run after failures.

The scenario downloads live Swagger and checks the operation, schemas,
authentication and errors. The author creates a unique PRIVATE quiz and links
five prepared Java questions. It then verifies:

- Missing Bearer and deliberately invalid Bearer both return **401**. Prepared
  `qmfx_reader` logs in and confirms active status, UUID and ROLE_USER before a
  denied private-quiz publication. The denial must be a documented 4xx with
  ProblemDetail; Swagger does not assign a separate status to the reader role.
- Missing commandId, malformed JSON/path UUID, a negative counter and empty
  question order return **400**; missing quiz returns **404**, and Content-Type
  `text/plain` returns **415**. Errors are checked as ProblemDetail. Duplicate
  question UUIDs must be rejected with documented **400/422**, because Swagger
  does not separately map duplicates between invalid fields and invalid order.
  The observed status is **400**. Incomplete nonempty order returns **422**.
- The owner's first publication after the negative cases, using
  expectedPublicationVersion=0, returns **200**, counter=1: denials created no
  publication and did not advance the counter. The response identifies an
  immutable quiz revision and five question revisions. Validation uses the named
  schema from live Swagger. Built-in Ajv is configured for int32/int64 numeric
  formats; scenario counters must stay exactly representable JavaScript integers.
  See the [Postman response validator documentation](https://learning.postman.com/docs/tests-and-scripts/write-scripts/postman-sandbox-reference/pm-response/).
- Exact replay of commandId and body returns the complete original acknowledgement,
  including identifier order.
- After a draft title change, a new command with stale counter=0 returns **409**.
  Reusing the original commandId with changed order also returns **409**.
- Counter=1 with reversed question order creates publication counter=2. Both old
  and new commands subsequently return their own original acknowledgements.
- Cleanup deletes only this run's draft, confirms absence from own quiz search,
  compares original questions with their initial snapshot, explicitly logs out
  reader and author, and clears `pubRun*`. One logout failure does not skip the
  other. An unexpected 4xx in a negative case retains a failed status assertion
  while allowing remaining cases; an unexpectedly accepted command, 5xx or
  invalid error shape routes execution to cleanup.

`publicationVersion` is the publication counter; `revisionSchemaVersion` is the
format version. Swagger does not promise reuse of question revision UUIDs across
different publications. The scenario checks ordered identifier stability for
each replay. This contract offers no separate public read of revision history
or content. Learning and hidden administrative operations are outside this
scenario.

**Confirmed OpenAPI discrepancy:** `POST /api/v1/quizzes` documents only **200**,
but successful creation returns **201**. It is **D-001** in
[discrepancy register #938](https://github.com/Gegcuk/QuizMaker/issues/938).
`Draft creation HTTP status matches live OpenAPI` deliberately reports this
failure. A valid successful creation lets later publication and cleanup checks
continue. This scenario does not fix the application or Swagger. After a
specification fix and container update, the assertion reads the new status from
live OpenAPI automatically.

The initial two full desktop runs of 29 requests produced **69 assertions:
68 passed, 1 failed** each, with zero script execution errors. D-001 was the only
failure; publication, replay, conflicts and cleanup passed. Original users,
active quizzes, questions and associations matched initial snapshots; no active
scenario quizzes or fixture sessions remained.

After expansion to 41 requests, two full desktop runs produced **102 assertions:
101 passed, 1 failed** each, with zero script errors. All **33 added assertions**
passed in both runs; D-001 remained. Reader denial returned documented **404**,
and the owner's subsequent first publication used counter=1. Fifteen scenario
controls checked step order, logout skipping without a session, independent
sessions, state clearing and protection of source/foreign fixture quizzes.
Each run creates unique commands and two publications. Existing retention keeps
immutable history after draft deletion; the scenario does not purge it. Original
fixtures and local Shared Value are preserved. Application/JPA paths are
unchanged. Earlier bounded SQL measurements below cover the indicated reads,
not the publication writer.

## Publication ownership: 22 Publication ownership

Uses `publishQuizRevision` in the `quizzes` group, plus `addQuestion`,
`getAllRoles`/`RoleDto`, authentication from `auth` and prepared-question reads
from `questions`.

Two independent child folders keep the section from becoming a flat list of
65 requests:

```text
22 Publication ownership
├── 01 Quiz ownership and moderation  (36 requests)
└── 02 Question source ownership      (29 requests)
```

Each child includes login, input verification, its own temporary quiz,
publications, guarded deletion and logout. Run a complete child or parent **22**
to execute both in sequence, for **65 requests**. Transient variables use separate
`ownRun*` and `srcRun*` prefixes, with unique transition request names. Completed
cleanup in the first child allows the second to run even after known D-001,
while the failed assertion stays visible. Invalid initial fixtures stop the run
before login or resource creation.

Folder 21 remains one cohesive 41-request scenario. Dependent phases without
their own setup/cleanup are not exposed as independently runnable folders.

Local `postman/data/Access.private.json` includes `authorBUsername`,
`authorBPassword`, `authorBUserId`, `moderatorUsername`, `moderatorPassword` and
`moderatorUserId`, while retaining reader, author A, administrator and source
HTTP-quiz fields. After refreshing fixtures, copy the full JSON into the existing
local `accessFixtureData` **Value** and leave **Shared Value** empty. The public
environment template stays empty. Account passwords and roles are not changed.

### 01 Quiz ownership and moderation

Open **22 Publication ownership -> 01 Quiz ownership and moderation -> Run**,
select **QuizMaker — Local Docker**, **Local**, one iteration and all **36
requests**. Leave iteration data empty. Use folder 21's Runner settings: disable
logs, saved responses, cookies and persisted values; keep **Stop run if an error
occurs** disabled so all four logout requests can run. Use **Rerun** to repeat.

| Steps | Check |
| --- | --- |
| 01–07 | Read live OpenAPI; log in A/B/admin and confirm distinct UUIDs, active status and exact roles |
| 07a–07b | Log in qmfx_moderator and confirm UUID, active status and only ROLE_MODERATOR |
| 08 | Live grants: authors have QUIZ_UPDATE without moderation; admin has QUIZ_ADMIN or QUIZ_MODERATE; moderator has QUIZ_MODERATE without QUIZ_ADMIN/QUESTION_ADMIN |
| 09–10 | B reads the prepared private HTTP quiz and five original questions; retain a content snapshot |
| 11–17 | A creates a unique PRIVATE DRAFT; administrator links B's prepared questions |
| 18–19 | B receives 404 ProblemDetail on A's quiz publication; every draft response field is unchanged |
| 20–21 | Administrator publishes at counter=1; acknowledgement matches the schema and A stays owner |
| 22–23 | B cannot replay the administrator's accepted command: 404; administrator receives the original exact acknowledgement |
| 24–26 | Moderator publishes the same quiz with reversed order at counter=2; A stays owner and exact replay is stable |
| 90–99 | A deletes only this run's quiz; original content/associations match; four independent logouts and `ownRun*` cleanup |

The prepared questions were originally authored by B. Administrator links them
to A's quiz through documented cross-owner reuse. B has author permissions and
source authority, isolating missing **quiz ownership**. Administrator succeeds
through the same publication route; counter one proves the earlier denial did
not publish. Replay additionally checks current authorization again.

The moderator uses existing **QUIZ_MODERATE**, which Swagger permits for both
cross-owner publication and reuse of another author's recorded sources. A new
command uses `expectedPublicationVersion=1` and the entire reversed question
order. Changed content must create publication **2** with a new `quizRevisionId`,
rather than potentially reuse identical current content. Replay retains every
acknowledged field and ordered UUID. Source content/questions are not edited.

As in folder 21, creation retains explicit **D-001** failure (Swagger 200, actual
201). Ownership checks continue after valid successful setup. Guarded cleanup
allows only this run's UUID after checking A's ownership and unique title, and
excludes the source HTTP quiz. Immutable history follows existing retention.

Before moderator coverage, two full desktop runs produced **68 assertions:
67 passed, 1 failed** each, with zero script errors. Only D-001 failed; no new
discrepancy was found. B received 404 initially and on administrator-command
replay; admin received 200 at counter=1 and the same replay acknowledgement.
Three logouts returned 204. Active quiz/question/association snapshots were
preserved; no active temporary quiz or fixture session remained. Five Python
fixture-export tests and 15 step-order/session/cleanup/deletion controls passed.

After adding the moderator, two full desktop runs of **36 requests** produced
**85 assertions: 84 passed, 1 failed** each, with zero script errors. All **17
added assertions** passed; only D-001 failed. Moderator received 200 at counter=2
with a new revision UUID, exact replay matched and A remained owner. Four logouts
returned 204. Initial active quiz/question/association snapshots and user count
were preserved; no active temporary quiz/session remained. Five Python export
tests and 15 additional controls for missing/colliding moderator identities,
step order, failed login, independent logout and final clearing passed.

### 02 Question source ownership

Open **22 Publication ownership -> 02 Question source ownership -> Run** with
no iteration data and the same local fixtures/Runner settings. Run all **29
requests** in order. It uses author A, author B and administrator; no new
accounts, roles or questions are created.

1. Live Swagger confirms recorded source ownership as a separate requirement.
   All three users confirm UUIDs, active status and roles. Live grants give A
   QUIZ_UPDATE without QUIZ_MODERATE, QUIZ_ADMIN or QUESTION_ADMIN.
2. B reads the prepared HTTP quiz and five questions. A creates a unique PRIVATE
   quiz named `Local source ownership <UUID>`; administrator links B's questions
   through documented `addQuestion`.
3. A reads the owned quiz, then receives **404 ProblemDetail** on publication:
   quiz ownership does not grant authority to publish another author's sources.
   Every draft response field must match the initial snapshot after denial.
4. Administrator publishes the same set with **200**, `publicationVersion=1`:
   the denial created no publication. A remains owner of the PRIVATE quiz.
   Administrator's exact replay returns the full original acknowledgement,
   including ordered question revision UUIDs.
5. A deletes only this run's quiz after verifying UUID, owner and unique title;
   source HTTP quiz is protected. Original content/associations match their
   initial snapshot. Three independent logouts close sessions and `srcRun*` is
   cleared. Publication history follows existing application retention.

Swagger promises that exact replay rechecks current **quiz** authority. This
scenario does not invent a separate source-authority replay denial for the owner
using an administrator's accepted command; the contract does not state that
guarantee. As in the sibling scenario, creation retains D-001, while valid
successful setup permits later assertions and cleanup.

A standalone desktop run produced **65 assertions: 64 passed, 1 failed**, with
zero script errors. Two full consecutive parent **22** runs executed all **65
requests** each: **150 assertions, 148 passed, 2 failed**, with zero script errors.
Both failures were D-001 at two independent temporary-quiz creations, not two
separate discrepancies. Both children reached logout, and the first child's
known failed assertion did not prevent the second from running. No additional
discrepancy was found.

In every run, A received 404 for B's sources, draft fields stayed unchanged and
administrator's first publication used counter=1 with stable replay. Initial
active quiz/question/association snapshots and user count were preserved. No
active temporary quizzes or fixture sessions remained. Fifteen existing quiz
ownership controls and 15 new controls passed: input validation, variable
isolation, transition order, protected source deletion, independent logout and
parent-run continuation after a reported failure.

Production Java/JPA paths are unchanged. These are functional checks of real
HTTP publication, ownership and replay with prepared sources.

## Repeatable question translations: 25 Question translations

Run the folder in the desktop Runner with the existing local, unshared
`accessFixtureData` Value for both prepared authors. Use one iteration with no
data file. Keep response persistence, logs, cookies and variable persistence off.
Keep **Stop run if an error occurs** off so guarded cleanup can finish.

The scenario reads live discovery and the questions, quizzes and auth specifications.
It links the prepared Java MCQ_SINGLE question to a disposable private draft and
publishes it through the ordinary author API. It reads the manifest, saves an
incomplete Spanish version, then fills in the missing text and saves a complete
version. A foreign author receives 404 on the exact read and replay. The exact
read and retry by the owner preserve the initial acknowledgement. A stale
version and a foreign field are rejected without changing the current version.
The scenario checks the live, named success and RFC 7807 schemas, including
nullable field keys and the problem instance URI reference.

The cleanup checks the run UUID, owner, unique title and private visibility
before deleting the disposable draft. It confirms absence from the owned search,
compares the original source question and logs out both authors. Immutable
publication and translation versions remain retained.

On 29 November 2026 at 15:02:35 and 15:03:22 UTC, each of two independent runs
completed **30 requests and 67 assertions**. Both had **66 passed, one failed,
zero skipped and zero script errors**. The sole failure was D-001. OpenAPI
documents 200 for quiz creation and the setup returned 201. The contract
assertion remains visible. D-004 records the translation contract fixes verified
by the passing schema checks. Read-only local counts confirmed two deleted
disposable drafts, two distinct source revisions with four translation versions
retained, and four logged-out sessions with zero active sessions from these runs.

Verified local image
`sha256:cd304795854da203d58d238094c961381398de0f0f54d33f390daf27b221fbe0`,
revision label `06b65f6d494ce4529d7e0e8b4bf768cc8f18a728-dirty`.
The host and container JAR SHA-256 is
`131138fe4145f28b52a423bbe1b286c03cc5c8f8a93f1231826d1b5b72b6dd06`.
The rebuilt class fingerprint matches the full four-worker gate's
`82fb823d672d6c38e23ca87eada39692ad59cf1e11d36161fdae52be3d963e21`.
The verified source fingerprint is
`2d0654f87e1c74190437912c02f738afb23ccbbf9c927bd7242a449baef68ab1`.
The separate host/container local configuration SHA-256 is
`b409fe610071371bbbf87aadcb62e9c04cb776e3d7595c4f55d95c72af9da1a7`.
The backend gate passed 11,150 tests, including exclusive suites and merged
coverage thresholds, with zero failures, errors or skips. See the
[discrepancy register #938](https://github.com/Gegcuk/QuizMaker/issues/938).

### Review correction recheck — 29 November 2026

The same folder checks the named `400` schema and response for an uppercase
language code. It also creates a disposable FILL_GAP question with a bank,
publishes it alongside the prepared question, and translates its template from
`{01}` to `{1}`. Saving with one bank field missing returns `INCOMPLETE`.
After all fields are supplied, a bank containing Lyon in place of the correct
answer Paris returns `422`. Correcting the bank with the same command saves
version two as `COMPLETE`. The image-only cases use retained image fixtures at
the publication and manifest boundary in the backend suite.

Both independent desktop runs at 15:52:03 and 15:52:20 UTC completed
**40 requests and 93 assertions: 92 passed, one failed, zero skipped and zero
script errors**. D-001 remains the sole failure. The `400` schema and response
checks for D-004 passed. The runs deleted both disposable drafts and both
disposable gap questions, preserved the prepared source and logged out all
four sessions. Read-only checks confirmed four retained publications and
eight retained translation versions.

Verified local image
`sha256:490a5aa4021b2402da772b3cc59156d47033a9d61deaba19d52d92e9156175dc`,
revision label `5eaf432469b3314df5a0df1547c84edf1ae296ea-dirty`.
The host and container JAR SHA-256 is
`30a8cc8a8993349a1a2216ba6402af60220dabdc59f7d7c4859bb61d795c25c5`.
The source and rebuilt class fingerprints match the full four-worker gate:
`516b76e4ba9bb4663c9bd1ba7b7af1c596a106bc42aafc46a89c2686242510d7`
and `caa42ef96e7a5035982090a4fabe79767f9aee4f9a0cabc209f9f9105718cf85`.
The separately verified local configuration checksum is unchanged from the
original run above. The full gate passed 11,156 tests, including exclusive
suites and merged coverage thresholds, with zero failures, errors or skips.

Local evidence:
`/private/tmp/quizmaker-94-reviewfix-postman-20261129/run-evidence.json` and
`/private/tmp/quizmaker-94-reviewfix-verify-20261129/verify/result.json`.

### Original option identity recheck — 29 November 2026

`Q94 31 Reject an answer moved to a distractor option` submits a complete
FILL_GAP bank with the same labels as the source and the Paris/Rome labels
swapped across their immutable option IDs. The API returns `422`. The same
command ID then saves version two with the translated answer `PARÍS` and its
original option labeled ` París `. The HTTP/MySQL regression also covers
independent saves under the `tr-TR` and `en` JVM locales.

The two independent desktop runs at 17:02:41 and 17:02:56 UTC each completed
**41 requests and 96 assertions: 95 passed, one failed, zero skipped and zero
script errors**. D-001 was the sole failure. D-004's named problem schema checks
passed. Both runs deleted their disposable quiz and gap question, preserved the
prepared source and logged out both authors. Read-only counts confirmed four
retained publications, eight retained translation versions and zero active
run sessions.

Verified local image
`sha256:76590e535c4b99c321ff18055ef5c74cfbf409cad6565960e9d79a7eb6eb9faa`,
revision label `4fbe34775f53f731c149ebcba01099a73eb3bdd2-dirty`.
The host and container JAR SHA-256 is
`3567bb3def34cb1ae53b8bd24d5e36f4a2ba7982c313494f3f7bdfed3f63a022`.
The source fingerprint `08f674e04eb4cb8394e9ef95b9fed4842f3f2bc1029e7588799319df2254406a`
and class fingerprint `af77abbebb5bd97e752e4779240e52dee6d83d34e8c43f7477920e0c313e2c4b`
match the full backend gate. The host and container local configuration checksum
matches the original run above. All 138 focused tests passed. The initial full
run hit a five-second timeout in a concurrent contract-read test. A rerun on the
same code passed all 11,158 tests with four workers, exclusive suites and merged
coverage thresholds, with zero failures, errors or skips.

Local evidence:
`/private/tmp/quizmaker-94-binding-postman-20261129/run-evidence.json` and
`/private/tmp/quizmaker-94-binding-verify-retry-20261129/verify/result.json`.

## Sectioned quiz authoring: 26 Sectioned quiz authoring

Run the whole folder in the desktop Runner with **QuizMaker — Local Docker**,
**Local**, one iteration, and all **40 requests**. Leave iteration data empty.
Use the existing local, unshared `accessFixtureData` Value. Apply the privacy
settings from folder 20, including disabling response persistence, retained
variables, saved cookies and logs, and running without stored cookies.

The folder checks API summary and live `quizzes` OpenAPI, then uses a disposable
private draft and prepared questions. It reads the implicit section of the flat
publication, publishes a reading case, verifies the exact acknowledgement replay
and `409` on changed input, and publishes a second revision. Fresh reads compare
the two passages and the preserved identities of the historical revision. The
sections-only command publishes format 2, replays the same acknowledgement and
reads the two saved sections with their original question order and emoji in a
100-code-point title and 1000-code-point instructions. The live
OpenAPI schema and HTTP API both reject an empty document range selection, an
extra direct source field, a negative document version, a negative range start,
a zero range end, an overlong title or instructions, an empty or whitespace-only
title and a whitespace-only direct passage. An independently authenticated
reader receives the documented `404`. The MySQL HTTP suite also covers publication
from saved document ranges.

The existing [D-001](https://github.com/Gegcuk/QuizMaker/issues/938) assertion
compares the live `createQuiz` success status with the observed response. A
usable setup response allows the scenario to continue. Cleanup checks the draft
UUID, owner and unique marker, preserves the published revisions and the
prepared questions, and explicitly logs out both sessions.

On 2 December 2026, two independent desktop runs at 23:18:06 and 23:18:28 UTC
each ran 27 requests and 77 assertions. Each had 76 passes, one D-001 failure,
zero skipped assertions and zero script errors. Read-only local counts confirmed
two deleted drafts, four revoked sessions and four retained case revisions. The
tested source fingerprint was
`78234c864eec8a82581e1ec0d5a8e7a3de62b247d7dbbc2438eaafb05a4e5452`.
The local image was
`sha256:3500726bc72a231ff770cb04e4d32dd23f0b449b71f8e61c5cb144d6a7e9f32e`
and its JAR SHA-256 was
`587b91d868b83bece47d36b28dac3ed1b4c5dedd423cf9f6568db9fd2738e900`.

On 3 December 2026, two independent desktop runs at 00:17:59 and 00:18:16 UTC
each ran 32 requests and 98 assertions. Each had 97 passes, one D-001 failure,
zero skipped assertions and zero script errors. Read-only local counts confirmed
two deleted drafts, four revoked sessions, two retained format-2 revisions and
four retained format-3 revisions. The source fingerprint matched the full
backend verification:
`c93b5e95bd346148d958ce7c28f41762571d56608203e10c5b1b3103745aee54`.
The local image was
`sha256:8d92258328cc86b117247c2c56ff17eb112acac8d7577f8e0be7b8468fcb79dc`
and its JAR SHA-256 was
`37e3dcb8ddf8993e94b48333b35402ac4b41fd330169e045ea66e0d6e6df5728`.

On 3 December 2026, two further desktop runs at 00:53:54 and 00:54:03 UTC
each ran 36 requests and 114 assertions. Each had 113 passes, one D-001 failure,
zero skipped assertions and zero script errors. The four lower-bound requests
all passed live schema rejection and HTTP `400` assertions. Both drafts were
deleted and all four sessions revoked. Two format-2 and four format-3 revisions
were retained. The backend-verified source fingerprint was
`416e7e250898032f359af3b9043d7cb043afdd8144ceea1abaf423fb217bcf80`.
The local image was
`sha256:b6234c1d12690878cc5775c1c0d3e30e2ef5d929ff223e3c10814ed97b23e427`
and its JAR SHA-256 was
`aeee218b3ed22d713ea5fa875b5c8fa00c6d7c706a666fbc0d937058ad1e2cf6`.

On 3 December 2026, two desktop runs at 01:29:47 and 01:29:56 UTC each ran
40 requests and 131 assertions. Each had 130 passes, one D-001 failure, zero
skipped assertions and zero script errors. Both runs retrieved the exact
text at the code-point limits and rejected overlong or whitespace-only inputs
where required by the contract. Both drafts were deleted, all four sessions
were revoked, and two format-2 and four format-3 revisions were retained.
The backend-verified source fingerprint was
`1b3d7f3a46167ee3280ffc00f8e7622a84f9aff6fb162b8316bb8104760e0e0b`.
The local image was
`sha256:f252265a79aca786a2f79a9ee1d3444e1afc7dea6fecfcbc54e64dd077e1d3e4`
and its JAR SHA-256 was
`8ec48911a2d9b11d837bfe0f0cee664cb4c7c184428e581f78e08e0077383aea`.

## Repeatable rubric publication: 27 Rubric authoring

Run the entire **27 Rubric authoring** folder in the desktop Runner with the
existing **QuizMaker — Local Docker** environment and unshared
`accessFixtureData` Value. Use **Local**, one iteration, no iteration data,
and all 29 requests. Apply the response, variable, cookie and logging settings
from folder 20.

The folder reads API discovery and the live `quizzes`, `questions` and `auth`
contracts. It creates a unique private quiz and an OPEN question, then publishes
the base revision. It saves and publishes two rubrics with the same criterion
identities and different weights. Replaying the first command and reading the
first publication both return the original acknowledgement. An incompatible
response version returns the documented 422 and the reader receives 404.
Cleanup checks the run quiz UUID, owner and title, and the question UUID, text
marker and association with that quiz. It removes the two mutable resources,
confirms their absence through the API and logs out both sessions.

On 4 December 2026, two independent desktop runs at 03:28:51 and 03:29:13 UTC
executed all 29 requests each. Both had 56 passing assertions, one failed
assertion, no skipped assertions and no script errors. The known
[D-001](https://github.com/Gegcuk/QuizMaker/issues/938) setup assertion remains
visible because `createQuiz` documents 200 and returned 201 twice. All rubric
and cleanup assertions passed. Read-only MySQL counts confirmed that both
quizzes and questions were soft-deleted, all four sessions were revoked and
four immutable rubric publications remained, two per run. No publication was
written for the incompatible drafts.
[D-001 recheck in #938](https://github.com/Gegcuk/QuizMaker/issues/938#issuecomment-7400164585)

The tested source fingerprint was
`7ffcf6e5656737483a696203ef13b6e42712a1447a951e7c6798f2cfc798d672`.
The local application image was
`sha256:5e17ecc7e356c89d697594d90b19f27e84328260770b995c8f7b9255c495fd62`
with JAR SHA-256
`cbde67f37271911e876b58a9c2e35c1ec28d32c5763e2d31d53293c9e7b082bc`.

The review corrections retain the same live paths and schemas. On the rebuilt
application, two independent direct HTTP smoke runs executed 25 requests each.
Rubric checks and cleanup passed, with D-001 reproduced in both runs.
The desktop Runner was unavailable for this rebuild. The 29-request desktop
results above apply to the original build. The corrected source fingerprint
was `38925b4f278a4469113b590687706821e1ef080cd43600336cee53dbf2fc346e`.
The corrected local image was
`sha256:c8e88dceafbb572d328747e977d94088a1470d0ad79071823fc262682bb060b1`.

## Prepared users and questions for future scenarios

With the local environment running:

```bash
./tools/local-api.sh fixtures
```

The command is restricted to the healthy `quizmaker-postman` Docker project,
`quizmaker_local` database and loopback gateway. It accepts no arbitrary database
or API destinations, follows no HTTP redirects and uses no system proxy.
It registers users through normal HTTP, then assigns the approved existing
roles and active flags through SQL only to these local fixture accounts: no
initial administrator is available to assign roles over HTTP. Application
permission mappings and the permission manifest are unchanged.

| Persona / username | Roles | Purpose |
| --- | --- | --- |
| `reader` / `qmfx_reader` | ROLE_USER | Can log in; cannot create questions/quizzes or read admin roles |
| `author_a` / `qmfx_author_a` | ROLE_USER + ROLE_QUIZ_CREATOR | Owns Java fixtures |
| `author_b` / `qmfx_author_b` | ROLE_USER + ROLE_QUIZ_CREATOR | Owns HTTP fixtures; foreign author for ownership checks |
| `moderator` / `qmfx_moderator` | ROLE_MODERATOR | Existing moderation permissions |
| `admin` / `qmfx_admin` | ROLE_ADMIN | Administrative permissions, including role reads |
| `disabled` / `qmfx_disabled` | ROLE_USER + ROLE_QUIZ_CREATOR; inactive | Login rejected with 401 |

No ROLE_SUPER_ADMIN is created. ROLE_ADMIN lacks SYSTEM_ADMIN; its name does not
grant access to every operational endpoint. Organization/tenant scenarios are
not modeled by these fixtures.

Definitions are in `fixtures/personas.json` and `fixtures/question-sets.json`.
Two **PRIVATE DRAFT** quizzes contain five questions each: A's **Java basics**
and B's **HTTP basics**. Both cover MCQ_SINGLE, MCQ_MULTI, TRUE_FALSE, FILL_GAP and
ORDERING. JSON includes hand-written request bodies and correct/incorrect answer
examples. AI, images and remote storage are not used. Attempt scenarios must
publish a quiz through the normal application operation first; seeding does not
publish fixtures.

Repeated `fixtures` preserves UUIDs/passwords and checks content, ownership,
private draft status and question count. Mismatches stop seeding instead of
overwriting user edits. The operation is not one transaction: state is saved
after each created object and an interrupted run can resume. Ambiguous matches
and unrelated accounts with matching usernames are never claimed.

Generated passwords/IDs are stored locally in `server/local/fixtures.private.json`
and `data/Personas.private.json`, both mode `600` and ignored by Git. Values are
not printed to the terminal. `data/Access.private.json` supplies local
`accessFixtureData` for **11 Access** and later scenarios. Refresh that Postman
value from the new private file after recreating fixture accounts or the database.

`Personas.private.json` is a JSON iteration-data array for future requests using
`{{username}}`, `{{password}}`, `{{userId}}`, `{{javaQuizId}}` and `{{httpQuizId}}`.
Attach it to local Runner **Iteration data** when a matching persona scenario is
available; current **10 Auth** does not need it. Do not import it as a shared
collection or environment.

Keep private state together with its database: without state, seeding neither
resets passwords nor claims existing accounts. Deleted/modified fixtures require
an explicit decision; there is no automatic repair, reset or deletion.

## Stop and diagnose

```bash
./tools/local-api.sh logs
./tools/local-api.sh stop
./tools/local-api.sh down
```

`stop` stops containers; `down` also removes containers and networks. Both keep
MySQL/uploads in `quizmaker-postman` volumes. If port `8080` is occupied, stop the
local process using it and retry. On migration failure, inspect logs: the script
does not run automatic Flyway repair or delete data. Local MySQL disables binlog
so migrations with stored functions can run as schema owner without global SUPER.

## Coverage boundaries

The application has no outbound internet access. It uses fake OpenAI, Stripe and
storage settings, the existing no-op email provider, empty Stripe Price IDs and
disabled local pack synchronization. Real root `.env` keys are not passed into
the container. Payments, provider OAuth, AI generation, email delivery and remote
media need a separate test environment with stubs or an agreed sandbox connection.

These checks do not replace the unit/integration suite. No JPA read paths are
added. Earlier MySQL `performance_schema.events_statements_summary_by_digest`
measurements found **11 SELECTs** for question pages containing one or five linked
questions, **9** for quiz details with one or five questions, and **9** for own
quiz pages with one or two items. Counts include authentication/permission reads
and exclude diagnostic MySQL client queries. Question SQL uses separate
pagination and two batched relationship loads; query count did not increase
within these fixtures. Evidence covers these local paths and sizes, not the
entire application.

Closest repository examples: `server/backend/Dockerfile`,
`server/backend/docker-compose.yml`, `docs/runbooks/health-probes.md`,
`shared/api/UtilityController`, `shared/config/SecurityConfig` and
`shared/api/docs/ApiDiscoveryController` under `src/main/java/uk/gegc/quizmaker`.

Auth references: `features/auth/api/AuthController`, `RegisterRequest`,
`LoginRequest`, `JwtResponse` and `features/auth/application/impl/AuthServiceImpl`.
Existing permissions: `src/main/resources/policy/role-permission-manifest.json`.
Question formats: `docs/question-contracts.md` and
`src/test/resources/question-contracts/baseline-v1-golden.json`.

Check local seeding safeguards without changing the database:

```bash
PYTHONPATH=tools python3 -B -m unittest tools/test_local_api_fixtures.py -v
```


## Custom review progression: 23 Custom Learning

The issue-branch implementation of [#840](https://github.com/Gegcuk/QuizMaker/issues/840)
adds custom review progression through the canonical Learning session commands.
This scenario deliberately targets that approved implementation before merge.
It requires `sessions-enabled`, `custom-plans-enabled` and the separate
`custom-reviews-enabled` opt-in. The dedicated local configuration enables all
three; enabling plan management alone preserves its earlier behavior.

Run the complete **23 Custom Learning** folder with **50 requests**, **Local**,
one iteration and no iteration data. Reuse the existing local, unshared
`accessFixtureData` Value with `qmfx_author_a` and `qmfx_author_b`; the public
export remains empty. Disable **Persist responses for a session**, **Keep
variable values**, **Save cookies after collection run** and **Stop run if an
error occurs**. Enable **Turn off logs during run** and **Run collection without
using stored cookies**. Respect `Retry-After` on a limited run; do not change
shared budgets or retry state-changing commands with new IDs automatically.

The plan uses the accepted local time `09:00:00.123456789`; the response, replay,
cycle read and timezone confirmation must consistently retain microsecond due
precision (`.123456Z`) while the plan definition keeps its original local time.

The first five requests read live discovery and the Learning, quizzes, questions
and auth specifications. Relevant Learning operations are `start`, `respond`,
`change`, `preview`, `confirm` and `cycle`. Named schemas are loaded from that
run's specification, retaining references and null unions. The scenario checks:

- Both active prepared author identities and their exact roles before writes.
- A unique private quiz reusing the original TRUE_FALSE and MCQ_SINGLE questions,
  followed by one immutable publication and a private finite calendar plan.
- One custom question and one FSRS peer in a saved due session; both responses
  advance once in saved order. Full-body exact replay returns the original
  custom acknowledgement; changed input with the same command returns 409.
- Another author cannot read the cycle (404). A timezone preview taken before
  the review conflicts after it (409), with the entire cycle unchanged.
- A response UUID reused with a fresh timezone preview returns 409. A new UUID
  confirms that same preview; exact confirmation replay preserves review count
  and stage. Extra practice leaves the whole schedule unchanged.
- An explicit early review completes the finite plan. Its acknowledgement has
  no pending due, the cycle reports completion, and custom due selection omits
  it. The FSRS peer's complete metadata remains unchanged.

Cleanup pauses only the newly created private plan, verifies the new quiz's UUID,
owner and exact unique title before deleting it, rechecks the original question
content/associations, and logs out both sessions independently. `l840Run*` state
is cleared at the end. Original fixtures are never edited or deleted. Existing
immutable publication, review and plan history remains under normal retention;
this is not a purge. A stopped/interrupted run can leave incomplete cleanup or
captured sessions and must be reported rather than silently erased.

The existing D-001 quiz creation assertion stays failed while OpenAPI declares
200 and runtime returns 201. A valid creation acknowledgement still permits
Learning checks and cleanup. Other top-level scenarios and their transitions are
unchanged. Quiz deletion's 404 is checked against the `getQuiz` description;
that operation does not publish a 404 response schema, so the separate Learning
group's schema is not applied to it. Learning errors validate their own live
ProblemDetail contract.

The initial exploratory run exposed missing OpenAPI 3.1 null alternatives in
Learning acknowledgements despite existing `nullable` annotations. The Learning
contract now expresses explicit null unions and RFC 7807 URI references. The
backend verification and local build are repeated after that correction; the
scenario's schema checks remain strict.


Verified on **23 November 2026** against the final local image
`sha256:4062e0ca9db0e63573406966baeacfa7afc3ed2342dfbd4415a733a9bde0ed1e`,
label `b7f39c91f7fd578fa9093a1b3ffa669eaac7f09a-dirty`.
The label alone is insufficient: the verification source fingerprint is
`01788b84557b30cc8816a7154879cc83827ea6e433f02db21216168867d6aa69`,
the rebuilt class fingerprint matches the full backend gate, and the host and
container JAR SHA-256 both equal
`25555cd98fc0351cd6c91d2b86f8433764d62158d772e516aac9b347eb8b0ed2`.
The separately checked local configuration SHA-256 is
`c5aafa0a9014389d6c13ead199b89f7183b1e2b3574f87de0ed7503777e233fe`;
`server/local` is outside the backend helper's source fingerprint.

Two complete desktop runs at **01:53:50** and **01:54:29 UTC** each executed
**49 requests** and **129 assertions: 128 passed, one failed, zero skipped, zero
script errors**. The sole failure was D-001. Every #840 behavior and strict
Learning schema check passed. The runs used fresh quiz/command/session IDs,
retained whole-body exact replays within each run, and completed guarded deletion,
original-question comparison, plan pause and both 204 logout requests. Local
read-only counts afterwards confirmed zero active fixture sessions/captures and
zero unpaused run-created plans, with four custom review events and two timezone
changes across the two runs. Both legacy repetition tables remained empty.
The exploratory run's separate plan was also paused through the public API after
identifying its unique marker and creation time. No immutable history was purged.

D-002 in [the discrepancy register](https://github.com/Gegcuk/QuizMaker/issues/938)
records the initial Learning nullability gap and its verified correction in
#840. D-001 remains unresolved with its original failed assertion. The final
backend gate executed 10,807 tests with no failures, errors or skips, including
four-worker context execution, exclusive suites and merged coverage thresholds.
Local evidence is retained in
`/private/tmp/quizmaker-840-verify-final4-20261123/verify/` and
`/private/tmp/quizmaker-840-evidence.json`; live contract snapshots are in
`/private/tmp/quizmaker-840-openapi-final/`.


### Review correction verification — 23 November 2026

The review corrections preserve accepted nanosecond local-time definitions while
normalizing due instants before state/history/receipt construction, coordinate
session inspection with completion/supersession, and return 409 for response/timezone
UUID collisions. The Q114 API trace now reaches its stage through real commands.
All 103 focused tests and the final full four-worker gate passed: **10,816 tests,
zero failures, errors or skips**. Existing FSRS interleaving tests now wait on real
coordination locks and retain their terminal-state, one-event and replay assertions.

The rebuilt local image is
`sha256:2a7087b7b767ec24adbcfec51375264fcce12571afdcf1c81b02363f58e2126a`,
label `88967d1fb42b96342f036e4e2dcbb69b764d08ac-dirty`, with source fingerprint
`425a272931de48404c870b6d6c0574a043acff93f674345dde2128160ceeb474`.
Host/container JAR SHA-256 matches
`b338914f550487c294eb35af2f7923756aad4bb8e66405d62faeb9532d8c9fd6`;
class fingerprints match the passing gate and the local configuration checksum
remains the separately verified value above. Live discovery and all four relevant
OpenAPI groups were read from this rebuilt application before the collection edit.

The updated **50-request** scenario passed JSON, JavaScript syntax, ordering,
cleanup-transition, local-only and transient-variable checks. At this revision,
its two desktop runs were **not performed**: Postman was running, but window control
repeatedly timed out after 20–60 seconds, and no supported Postman/Newman CLI was
installed. The earlier 49-request results describe the previous build and do not
establish execution of this revision. D-001 was not rechecked at runtime on
that image. No scenario requests or mutations were sent during that pending
stage; the pre-run baseline had zero active fixture sessions/captures.
The later recheck below resolves this execution gap against its named build.

Evidence: `/private/tmp/quizmaker-840-review-fixes-evidence.json`, backend reports
in `/private/tmp/quizmaker-840-review-fixes-verify2-20261123/verify/`, and live
contracts in `/private/tmp/quizmaker-840-review-fixes-openapi/`.

### Exhausted-quota conflict correction — 23 November 2026

An accepted response UUID reused for timezone confirmation, or vice versa, now
returns **409 even with zero command credit**. Admission checks the shared custom
key before quota refusal and again under the learner lock. Unused keys still
receive 429/Retry-After; exact original commands replay their entire acknowledgement.
FSRS and practice retain their existing namespaces and admission behavior.

The latest focused run passed **46 tests**, including 31 custom MySQL scenarios.
The full clean four-worker gate passed **10,824 tests**, with zero failures,
errors or skips, exclusive suites, merged coverage thresholds and completed
database cleanup. Real HTTP/MySQL tests spend credit through ordinary commands
using a controlled clock, race both writers for the last credit and commit an
identical peer between receipt/namespace reads. These timing conditions belong
to that deterministic layer; no new live budget endpoint or timing-dependent
Postman exhaustion loop is introduced. The existing 50-request scenario already
checks the unchanged public conflict contract.

The final local image is
`sha256:f47b1fbba829a24c6ff6f12c38e330d55f95070a9df32d97b252e4167c214fe3`,
label `14214754eca58651cf1ef43626d45c015bcf984f-dirty`, source fingerprint
`c75a0ea000725399970e705411c445dc7c425bf6a90eb071714ae4e1f66410d3`.
Rebuilt classes match the passing gate; host/container JAR SHA-256 is
`5e0e9dd8cf1d8d55dc48f9c14726747d28943a314a696925b0883de7fdce6be8`.
The separately checked host/container local configuration checksum remains
`c5aafa0a9014389d6c13ead199b89f7183b1e2b3574f87de0ed7503777e233fe`.
Live discovery and all four relevant OpenAPI groups were read from this build.

The matching collection was replaced in desktop Postman without importing an
environment. Two complete local runs at **18:51:37** and **18:52:24 UTC** each
executed **50 requests, 132 assertions: 131 passed, one D-001 failure, zero
skipped and zero script errors**. All Learning/schema/precision/replay checks
passed. The original D-001 assertion remains failed: quiz creation declares
200 but returns 201. No new discrepancy was found; D-002 nullability checks pass.
Responses, logs, cookies and variable persistence were disabled for both runs.

Both runs used fresh setup and completed guarded deletion, original-question and
association comparison, private-plan pause and both 204 logouts. Read-only counts
confirmed zero active fixture sessions/captures and zero unpaused run-created
plans. History grew by four GOOD events and two TIMEZONE events across the two
runs; both legacy repetition tables remain empty. Prepared fixtures and local
unshared environment values were preserved.

Evidence: `/private/tmp/quizmaker-840-quota-conflict-evidence.json`, backend reports
in `/private/tmp/quizmaker-840-quota-conflict-verify-20261123/verify/`, and live
contracts in `/private/tmp/quizmaker-840-quota-conflict-openapi/`.

## Formal exam publication (#1066)

Use the verified JAR in `target/` and the idle dedicated localhost stack.
The fixture runs the collection folder through local Newman 6.2.1 from the npm
cache. It loads the exact verified JAR, creates a disposable MySQL catalog, and
seeds synthetic users and a 40-question quiz. The exact author, audience and
assignment authority applies only to this fixture catalog. It publishes manual,
early scheduled and exact-deadline configurations through the author API.

```bash
run_dir=$(mktemp -d /private/tmp/quizmaker-1066-postman-XXXXXX)
python3 -B postman/fixtures/formal_assignment.py run "$run_dir"
```

The folder reads live discovery and the grouped OpenAPI before creating a
draft. It rejects a 17:00 release for an 18:00 exam close and a manual rule for
the personal assignment. It corrects the draft, publishes using the exact
18:00 rule, repeats the original publish
command and checks a conflicting replay and foreign-author denial. The draft
defaults to 30 `HARD` seats with the enforcement mode omitted. The #1065
extension saves a draft with 31 seats, checks the `CAPACITY_FIXED` publication
refusal and replays the original acknowledgement. It signs out both users and
clears run variables. The fixture verifies one durable publication with 30
`HARD` seats, one publication receipt and zero starts. It restores the previous
app configuration and removes the disposable catalog and private settings.

Use a fresh scratch directory for the second iteration. If the process is
interrupted before cleanup, run
`python3 -B postman/fixtures/formal_assignment.py cleanup "$run_dir"` against
the original directory. To capture only the live contract for analysis, use
`contract` in place of `run` with a fresh scratch directory.

## Sectioned attempt completion (#1080)

Run **51 Sectioned attempt completion** with the verified JDK 17 JAR and the idle
localhost stack. The fixture opens a disposable catalog and seeds one attempt
through the real section policy, form, participant, and timing services while
public section start is tracked by #1079.

```bash
run_dir=$(mktemp -d /private/tmp/quizmaker-1080-postman-XXXXXX)
python3 -B postman/fixtures/section_completion.py run "$run_dir"
```

The folder reads live discovery and OpenAPI, closes Grammar, opens Vocabulary,
checks the final action and rejects an unconfirmed finish. The next request
commits one submission. The exact replay returns the same acknowledgement,
changed input conflicts, and resume shows the terminal state. Logout clears the
session. The helper checks one committed submission and grading intent, restores
the app, and removes the disposable catalog. Use a fresh directory for a second
iteration. For an interrupted run, use `cleanup` with the original directory.

## Scenario publication and preview (#1074)

Run **53 Scenario publication and preview** against the verified JDK 17 JAR and
the idle dedicated localhost stack. The runner mounts the exact JAR, checks its
SHA-256, captures discovery and the live `quizzes` OpenAPI, and prepares two
synthetic authors and one flat publication in an isolated catalog.

```bash
run_dir=$(mktemp -d /private/tmp/quizmaker-1074-postman-XXXXXX)
python3 -B postman/fixtures/scenario_authoring.py run "$run_dir"
```

The folder checks the numeric scenario versions and error schemas in live OpenAPI.
It rejects an unsupported condition at its original edge index, publishes the
valid graph, and tries the advanced practice and default explanation branches.
It verifies terminal preview, rejection of a step from the other branch,
publication replay, a changed-input conflict, and foreign-author denial.
Both authors sign out. The SQL check requires one sealed scenario, one author
receipt, one flat publication and zero attempts. The runner restores the
previous app, removes its catalog and grants, and deletes private fixture
settings. Use a fresh run directory for the second iteration.

Use `contract` instead of `run` to capture the live contract without seeding
fixtures. After an interruption, use `cleanup` with the original run directory.

## Versioned scenario rules (#1076)

Run **58 Versioned scenario rules** with the verified JDK 17 JAR and the idle
localhost stack. Use Newman 6.2.1 on `PATH` or in the offline npm cache.

```bash
run_dir=$(mktemp -d /private/tmp/quizmaker-1076-postman-XXXXXX)
python3 -B postman/fixtures/scenario_authoring.py run "$run_dir"
```

The helper checks the mounted JAR and reads the live `quizzes` contract. The
scenario publishes a graded opening and an unscored Programming/Design choice.
It first rejects two publications with unreachable defaults. A universal point
condition covers the first default, and the rules for Programming and Design cover
every single-choice option in the second. It also rejects an exercise requiring
Design after a transition reserved for Programming.
It previews the advanced route with the required points, and the default with
either insufficient points or the other choice. Publication replay returns the
original revision. A fresh database read confirms one sealed version 2 scenario,
one unscored choice and zero attempts. The helper removes the disposable catalog
and grant and restores the previous app. Use a fresh private directory for each
run. For an interrupted run, use `cleanup` with the original directory.

## Sectioned attempt start and result (#1079, #711)

Use the verified JDK 17 JAR and the idle dedicated localhost stack.

```bash
run_dir=$(mktemp -d /private/tmp/quizmaker-1079-postman-XXXXXX)
python3 -B postman/fixtures/section_start.py run "$run_dir"
```

The helper reads the live `quizzes` and `attempts-v2` contracts, publishes a
synthetic flat quiz and a Grammar / Vocabulary revision with an atomic Grammar
case, and prepares the exact section policy and immutable question contracts.
It enables that one launch in the disposable catalog. The collection checks
anonymous denial, the first clock, exact start replay, changed-input conflict
and explicit delivery. It checks the Grammar passage and hidden future content,
rejects a repeated Grammar gap with its field diagnostic, and accepts the
corrected answer using the same command key. It then finishes Vocabulary and
repeats the exact finish command. The result read waits for the real worker and asserts the published
1/3 total, with item-level feedback and case text withheld. The SQL check covers
the ten-minute clock, two deliveries, one acceptance, one submission, one result
and one release event. The helper restores the original app and removes the
disposable catalog, grants and private fixture settings. Use a fresh run
directory for the second iteration.

Use `contract` instead of `run` to capture discovery and grouped OpenAPI.
Use `cleanup` with the original run directory after an interruption.

## Assigned scenario start, protected inspection and conformance (#1075, #1077, #670)

Run **55 Assigned scenario start** against the verified JDK 17 JAR and the idle
dedicated localhost stack.

```bash
run_dir=$(mktemp -d /private/tmp/quizmaker-1075-postman-XXXXXX)
python3 -B postman/fixtures/assigned_scenario.py run "$run_dir"
```

The runner verifies the mounted JAR, reads live discovery and OpenAPI, and
prepares a synthetic teacher, learner, outsider and published branching
revision in an isolated catalog. The folder previews the DNS route, publishes
the assignment, denies the outsider and checks the captured deadline and exact
start replay. The learner advances on the same revision and repeats the advance
with the original key and body. Resume shows the same form version and the two
delivered items in order. Before explicit
submission, the teacher reads the original graph and both pages of recorded
decisions, sees the winning DNS rule and terminal readiness, and confirms that
the learner cannot read the protected history. The grouped contracts declare
numeric paging controls and the scenario rejects a fractional limit (D-026).
After submission the teacher sees the saved terminal outcome and the learner's
review is pending. A fresh database read checks the single attempt, path,
submission and start receipt, two delivered items, and three decisions.

The runner also admits a separate synthetic retained graph whose second item
requires unsupported media. The learner answers its opening question. The
collection repeats that advance and checks `422 BRANCH_UNSUPPORTED` both times.
Resume preserves the participant view while the reported server time advances.
Fresh database reads confirm the
original version, item, decision and accepted answer.

The runner separately recreates the application after a live attempt returns
`APPENDED`. With the same key and body, the new container returns the original
acknowledgement. A fresh GET keeps the delivered order and form version, and the
learner answers and submits the same attempt. MySQL confirms the resumed attempt
has two delivered items, three decisions and one submission.

The runner then restarts the application with branch progress disabled and verifies that the
protected route and its submitted status are reproduced exactly.
The original start command recovers the same attempt and deadline. A new key
receives the documented HTTP 503 pause with `Retry-After: 900`. The database
counts remain stable. Every successful inspection has a durable audit fact
and delivery record. The runner restores the previous application and removes
its test catalog, grant and private fixtures. The saved Newman report retains
request and assertion results with UUIDs redacted.

Use a fresh private directory for each run. Use `contract` to capture live
OpenAPI without running the scenario, or `cleanup` with the original directory
to recover after an interruption.

## Formal exam D38 (#668)

Run **60 Formal exam D38** using the verified JDK 17 JAR and the idle dedicated
localhost stack. The fixture uses the `attempts-v2` formal start and participant
operations, reads the live API summary and grouped OpenAPI, and works in its own
disposable catalog.

```bash
run_dir=$(mktemp -d /private/tmp/quizmaker-668-postman-XXXXXX)
python3 -B postman/fixtures/formal_exam.py run "$run_dir"
```

The runner prepares a published synthetic exam with 40 true/false items for
focused HTTP coverage. The automated MySQL conformance test exercises the fixed
five-family D38 bank. The runner denies next before an answer, accepts the
first response and advances to the second question. It recreates the application
container with the same JAR and checks that the accepted response and all
twenty ordered item identities survived in MySQL. The folder then checks
roster access, exact start, answer and navigation replay, the same deadline
and second question, and submission of all 20 responses.
The result remains hidden before the scheduled instant and then exposes the
14/20 score and pass flag to the learner. Use a new private directory on each run.

The runner restarts the application with fresh starts paused after release. The
original key and body recover the same attempt, a different key returns the
documented pause, and the released result remains readable. The runner verifies
durable counts, signs out fixture sessions, restores the original application,
and removes the disposable catalog, grant and private environment files.
Use the same directory with `cleanup` if interrupted. Use `contract` to read the
live grouped API specifications without running the folder.

## Formal exam extra time (#712)

Use the verified JDK 17 JAR and the idle local Docker stack. The two folders
are independent. Run both for the compatibility check or select only 69
for the extra-time rehearsal.

```sh
python3 -B postman/fixtures/suite.py recovery --folder 60 --folder 69
```

Folder 69 uses the live `accommodations` and `attempts-v2` contracts. A
teacher grants +50% for a 30-minute exam. The learner previews and accepts
45 minutes. After the teacher revokes the grant, verify that replay and
resume preserve the attempt and deadline. The learner cannot read the
manager's record and the manager cannot inspect protected support data.
The positive support case runs in the MySQL HTTP suite with a separate
scoped authority.

The CLI then restarts the application without the optional routes and
resumes the original timer. A second learner on the same published roster
uses `startFormalExamAttempt` with a fresh key. Check HTTP 200, a new
attempt and exactly 1,800 seconds in the participant view and MySQL,
without a captured grant. The CLI restores the routes with new formal
starts paused, replays the first confirmation and checks both timers.
Check the private summary for complete requests, successful recovery and
no active sessions. The suite restores its starting configuration on exit.

## Completion-only activity (#1063)

Run **56 Completion-only activity** with the verified JDK 17 JAR and the idle localhost
stack. Use Newman 6.2.1 on the executable path or in the existing npm offline cache.

```bash
run_dir=$(mktemp -d /private/tmp/quizmaker-1063-postman-XXXXXX)
python3 -B postman/fixtures/completion_activity.py run "$run_dir"
```

The helper captures live discovery and the author and participant OpenAPI specifications.
It prepares a synthetic author and a two-question quiz in a disposable catalog. The
scenario publishes the reflection, previews and displays the applicable notice in the
response, rejects an unissued reference, then starts with the same key and the issued
notice. It answers the required question, leaves the optional question unanswered,
submits explicitly and recovers the original start receipt.

The SQL check verifies one saved publication, notice, start and participation with an
empty response payload, zero assessment allowances and zero scored submissions. The
helper restores the prior application and removes the owned catalog, temporary grant and
private fixture settings. Repeat with a fresh run directory. Use `contract` to capture
only the live specifications or `cleanup` with the original directory after interruption.

## Assigned completion activity (#1072)

Run **57 Assigned completion activity** with the verified JDK 17 JAR and the idle
dedicated localhost stack. The runner uses the existing local assignment authority fixture.

```bash
run_dir=$(mktemp -d /private/tmp/quizmaker-1072-postman-XXXXXX)
python3 -B postman/fixtures/assigned_completion_activity.py run "$run_dir"
```

The runner checks the mounted JAR, reads live API discovery and OpenAPI, and seeds a
published reflection and synthetic accounts in an isolated catalog. The folder captures
the roster and deadline, denies an outsider, presents the assigned notice and requires its
reference at launch. The learner answers the required question, skips the optional one and
confirms completion. Exact replay and reopening with a new key both recover the original
attempt. The runner checks durable participation without a retained answer or assessed
submission, then restarts with new assigned starts paused and verifies the original replay
and saved completion. It restores the previous application and removes the owned catalog,
grant and private fixture files. Repeat with a fresh directory. Use `contract` for OpenAPI
capture or `cleanup` with the original directory after an interruption.

## Versioned question difficulty (#1067)

Run **61 Versioned question difficulty** against the verified JDK 17 JAR and
the idle dedicated localhost stack. Use Newman 6.2.1 from the executable path
or the existing npm offline cache.

```bash
run_dir=$(mktemp -d /private/tmp/quizmaker-1067-postman-XXXXXX)
python3 -B postman/fixtures/question_difficulty.py run "$run_dir"
```

The helper verifies the mounted JAR, captures live API discovery and the
questions, quizzes and auth OpenAPI groups, and prepares two synthetic
authors, private quizzes and disposable import files in its own catalog. The folder creates
two questions at grades 5 and 1, edits the first prompt using the existing
legacy category, and checks that a different legacy category, a fractional
grade and a foreign author cannot replace the grade. It publishes the quiz,
records grade 2 on the first question and publishes again. The first command
replays with its original acknowledgement, and the author can read both
revisions in their saved order. The second author cannot read the history.

The owner can reload a detached question by ID. A second author receives
403. The same file reports a legacy category conflict in dry-run and write
modes. The second author cannot import a question outside their authoring
scope. Repeating the original import by content hash preserves the precise
grade and question ID.

The helper checks the committed rows and reads both revisions and the
imported question again after an application restart. It restores the original
localhost application and removes the disposable catalog, grant, import files
and private settings. Use a fresh
directory for each run. Use `contract` to capture OpenAPI only, or `cleanup`
with the original directory after an interruption.

## Nested Learning review (#1083)

Run **62 Nested Learning review** against the verified JDK 17 JAR and the idle
dedicated localhost stack. Use Newman 6.2.1 from the executable path or the offline
npm cache. Repeat with a fresh directory for each run.

```sh
run_dir=$(mktemp -d /private/tmp/quizmaker-1083-postman-XXXXXX)
python3 -B postman/fixtures/nested_learning.py run "$run_dir"
```

The fixture verifies the mounted JAR, enables the nested start only in its
disposable catalog, and reads live discovery and Learning OpenAPI. It prepares
two synthetic authors and two publications with independent copies of the same
question. The folder enrolls both publications, adds overlapping paths under
Biology, denies the other author, and starts from Anatomy. It resumes the saved
form, answers once, compares the exact acknowledgement on replay, and rejects
a changed response under the same command. Biology, Anatomy and the original
quiz then show the same next review instant. The copy remains due.
The folder starts an extra practice from Biology and checks that it blocks a
confirmed cycle restart. Deleting Biology denies resume and response for that
session. Submitting the same restart command then creates a new FSRS cycle.

The fixture restarts the same app, checks the completed form and repeats the
original HTTP response with the same command and saved item. A database check
requires one committed review, the released practice capture and an initial
replacement cycle alongside the unchanged copy. The original app image is
restored and the owned catalog, grant and private files are removed. Use
`contract` to read the contracts alone, or `cleanup` with the original directory
after an interruption.

## Learning history practice (#1084)

Run **63 Learning history practice** with the verified JDK 17 JAR, Newman 6.2.1
and the idle dedicated localhost stack. Use a fresh directory for each run.

```sh
run_dir=$(mktemp -d /private/tmp/quizmaker-1084-postman-XXXXXX)
python3 -B postman/fixtures/learning_history.py run "$run_dir"
```

The helper checks the mounted JAR, enables history and graded practice in an owned
disposable catalog, and reads live discovery and grouped OpenAPI. The folder rejects a start
with a duplicate selector or trailing JSON and answers an unseen question without enrollment.
It checks exact replay and changed input, and verifies
that new selection is empty. It then submits a real incorrect assessment answer, waits
for its release and starts a mistake practice session. A different author is denied
when resuming it. The helper checks three valid starts, one stored Learning answer and zero schedule writes,
replays the answer after restart, restores the original application and verifies catalog
and grant cleanup. Use `contract` to capture OpenAPI only, or `cleanup` with the same
directory after an interruption.

## Author publication to first Learning review (#1082)

Run **64 Author publication to first Learning review** against the verified JDK 17
JAR, Newman 6.2.1 and the idle dedicated localhost stack. Use a fresh private
directory for each of two complete runs:

```sh
run_dir=$(mktemp -d /private/tmp/quizmaker-1082-postman-XXXXXX)
python3 -B postman/fixtures/author_learning.py run "$run_dir"
```

The fixture checks the mounted JAR and reads live discovery and grouped OpenAPI.
It prepares one unpublished biology draft and a synthetic author in an empty
Learning catalog. The folder publishes the draft, enrolls the returned revision,
starts and resumes the form, commits the first review and replays the exact
response. A changed rating under the same command must return the documented
`409 application/problem+json`.

The fixture reads committed rows, disables Learning and completes ordinary
training on the same quiz. Enrollment fails with `503` when Learning is enabled
with an invalid batch bound. With the positive bound restored, the original
completed form and acknowledgement return and the review sequence remains one.
The fixture restores the original app and verifies removal of its catalog, grant
and private settings. After an interruption, run `cleanup` with the original run
directory. This verifies the author-only stage. Shared audience access and public
activation require the separate stage 2 evidence.

## Formal exam deadline extensions (#1068)

Run **65 Formal exam deadline extensions** with the verified JDK 17 JAR and the
idle localhost stack.

```sh
run_dir=$(mktemp -d /private/tmp/quizmaker-668-postman-1068-XXXXXX)
python3 -B postman/fixtures/formal_exam.py deadlines "$run_dir"
```

The fixture reads live discovery and the `assignments` and `attempts-v2` groups.
The scenario starts a published exam, checks the initial deadline, rejects a
foreign teacher and applies the authorized extension. It replays the original
command and rejects changed input under the same key. The participant sees the
adjusted deadline. The inclusive command reports one extended attempt and zero
unchanged or pending-expiry attempts. An individual extension keeps the exam cap. The fixture
checks the durable decisions and audit rows, restores the prior app and removes
its isolated catalog and private settings. Use a fresh directory for each run.
For interrupted runs, use `formal_exam.py cleanup` with the original directory.

## Formal exam attempt adjustments (#1071)

Run **66 Formal exam attempt adjustments** against the verified JDK 17 JAR
on the idle localhost stack. Use a new private directory for each iteration.

```sh
run_dir=$(mktemp -d /private/tmp/quizmaker-668-postman-1071-XXXXXX)
python3 -B postman/fixtures/formal_exam.py adjustments "$run_dir"
```

The fixture reads the live `assignments` and `attempts-v2` contracts and publishes
a disposable exam. The scenario grants one additional attempt before the first
start, restores the actual committed start against a documented incident and
replays both original commands. It checks foreign authority, changed input,
duplicate restoration and the one-active-attempt rule. The fixture verifies
one grant, one restoration, two audit facts and one start binding. It logs out
the temporary users, restores the previous application and removes the private
settings and catalog. After interruption, use `formal_exam.py cleanup` with the
original scratch directory.

## Practice concurrency and editable answers (#938)

Run **67 Practice concurrent submissions** and **68 Drafts and editable responses**
on the idle local Docker stack with a verified JDK 17 JAR in `target/`, Python 3.11+
and Newman installed locally or cached as `newman@6.2.1`. Each run temporarily
restarts the local app against a new MySQL catalog.

```sh
run_dir=$(mktemp -d /private/tmp/quizmaker-938-postman-XXXXXX)
python3 -B postman/fixtures/practice_concurrency.py run "$run_dir"
```

If the running app uses a Compose overlay for its environment, pass
`--profile /absolute/path/to/overlay.json` to restore it. Use `--folder 67` or
`--folder 68` to run one scenario. Use a fresh directory and `--reverse` to
reverse dispatch order and give submission a 150 ms head start in the final
edit race. Both transactions must still overlap. Either device can win.

The runner prepares local publications and the server-selected draft policies
for 68. Newman signs in twice as the owner and once as a different participant.
A MySQL observer holds the attempt row until it sees both requests waiting.
During the answer race the other participant must commit independently.
The runner compares committed rows with the HTTP results, checks InnoDB deadlock
and lock timeout counters, and keeps strict OpenAPI assertions even on errors.
It retains filtered Newman reports in the run directory and removes the temporary
credentials, grant and catalog. After interruption, use `cleanup` in place of
`run` with the same directory and profile. On `02ec4756` both folders exit
nonzero because of the 404 and 409 error media types tracked in
[D-031](https://github.com/Gegcuk/QuizMaker/issues/938#issuecomment-8030573940).

## Adaptive quiz publication (#693)

Run both access and publication scenarios against the verified JAR with the
local CLI, or use the complete Desktop workflow.

```sh
python3 -B postman/fixtures/suite.py regression --folder 11 --folder 70
```

Each child of **70 Adaptive quiz publication** has a new private draft from
the suite's HTTP seeder. This uses the same draft setup as the difficulty
fixture. Folders 21 and 22 retain the explicit check for D-001 on
`quizzes / createQuiz`. The runner checks the mounted JAR and reads
`/api/v1/api-summary` and the grouped OpenAPI before setup.

Postman signs in the owner, checks the account and draft, and repeats
`questions / createQuestion` for the bounded bank. It uses the returned IDs
in `quizzes / publishQuizRevision` and the acknowledged revision and counter
in `previewAdaptiveCoverage` and `publishAdaptiveConfiguration`. Each stage
awards 2, 3 or 5 points respectively, with four successes per promotion and
no reserves. A01–A07 use 10 easy, 16 medium and 12 hard questions except A02,
which needs 20 easy questions. A08 uses six easy questions.

| Child | Expected evidence |
| --- | --- |
| A01 | With a ten-answer easy limit, a 20-point score stop allows a finish on answer eight. Raising the pass mark and stop to 30 gives a 10–20 range. Publish the latter. |
| A02 | A 30-point pass mark without a score stop or stage limit. Both length bounds are 20. |
| A03 | Excluding one easy revision produces a gap at position 10. Publication returns 422 with the same gap. Restoring the bank permits publication. |
| A04 | On the complete bank, 81 points fails preview and publication with 422. Exactly 80 succeeds. |
| A05 | The original command replays the same ID. A different valid configuration under the same key conflicts with 409. The original still replays. |
| A06 | Changing the pass mark flags the old fingerprint as stale. Publication returns 409 until a fresh preview supplies the new fingerprint. |
| A07 | A different quiz creator gets 404 for preview and publication. The owner publishes the same command. |
| A08 | The administrator owns the private quiz and personal topic and can retire it with TAG_ADMIN. Retained bindings and replay survive retirement. A new explicit selection returns 422. The grade-only preview still counts five eligible questions and publishes successfully. |

The suite checks configuration and receipt counts for each quiz in MySQL.
There is one of each per draft, except A08 with two distinct publications.
Each scenario logs out its own sessions. The runner removes the disposable
catalog with its questions, topic and immutable history after the run.
No learner attempt or scoring endpoint is exercised.
