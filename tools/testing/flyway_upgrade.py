"""Exercise only the packaged release, using disposable MySQL with no outbound network."""
import argparse
from concurrent.futures import ThreadPoolExecutor
from contextlib import ExitStack, contextmanager
import hashlib
import json
import os
from pathlib import Path
import re
import secrets
import shutil
import subprocess
import sys
import tempfile
import time
from zipfile import BadZipFile, ZipFile

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / ".github/scripts"))
from flyway_release import LIMIT, check_baseline
from flyway_schema import (GateError, INITIAL, INSTALLED_V238, OBJECT_SQL, PROFILE, diagnosis_fields,
                           history_snapshot, physical_digest, physical_rows, profile, read_mysql, require, snapshot)
from verify_production_mysql import MYSQL_IMAGE

JAVA = "eclipse-temurin:17-jre-jammy@sha256:5a08413e590b6e5a47435cd77447bd965c76317a627dcc9b8239a43db5bde096"
CLEAN_V238 = "a110576eb79b006373690fc6ce6abe2f01d40a6078e9f782bc31d9f74696d563"
DB = "quizmakerdb"
RUNTIME = "quizmaker"
SQL_PATH = "src/main/resources/db/migration"
URL = "jdbc:mysql://127.0.0.1:3306/{}?allowPublicKeyRetrieval=true&useSSL=false&serverTimezone=UTC"


def docker(*args, env=None, sql=None, check=True, timeout=180):
    result = subprocess.run(["docker", *map(str, args)], env={**os.environ, **(env or {})},
                            capture_output=True, input=sql, text=True, timeout=timeout)
    if check and result.returncode:
        raise GateError(f"Isolated Docker {args[0]} failed (exit {result.returncode})")
    return result


def environment(values):
    return [part for name in values for part in ("-e", name)]


@contextmanager
def database():
    name = "qm-upgrade-" + secrets.token_hex(10)
    env = {"MYSQL_ROOT_PASSWORD": secrets.token_hex(24), "MYSQL_PASSWORD": secrets.token_hex(24),
           "MYSQL_USER": RUNTIME, "MYSQL_DATABASE": DB}
    docker("run", "-d", "--name", name, "--network", "none", "--pull", "never",
           *environment(env), MYSQL_IMAGE, "--collation-server=utf8mb4_unicode_ci",
           "--character-set-server=utf8mb4", "--innodb-buffer-pool-size=128M", env=env)
    try:
        for _ in range(120):
            try:
                read_mysql(name, "SELECT 1;")
                break
            except GateError:
                time.sleep(1)
        else:
            raise GateError("Disposable MySQL did not become ready")
        profile(name)
        yield name, env
    finally:
        docker("rm", "-fv", name)


def prepare(jar, fixture, baseline):
    sql = fixture / "migrations"
    libs = fixture / "lib"
    sql.mkdir()
    libs.mkdir()
    with ZipFile(jar) as z:
        for entry in z.namelist():
            if entry.startswith("BOOT-INF/lib/") and entry.endswith(".jar"):
                dest = libs / Path(entry).name
            elif entry.startswith("BOOT-INF/classes/db/migration/") and not entry.endswith("/"):
                name = Path(entry).name
                require(entry == "BOOT-INF/classes/db/migration/" + name and
                        re.fullmatch(r"V[1-9]\d*__[A-Za-z0-9_]+\.sql", name), "Unknown migration path")
                dest = sql / name
            else:
                continue
            require(not dest.exists(), "Duplicate packaged file")
            dest.write_bytes(z.read(entry))
    # Use only the immutable release's SQL for bootstrap. A changed file in a PR cannot
    # silently change both the fixture and the code under test.
    sha = baseline["release"]
    require(re.fullmatch("[a-f0-9]{40}", sha), "Invalid release")
    require(subprocess.run(["git", "merge-base", "--is-ancestor", sha, "HEAD"], cwd=ROOT,
                           capture_output=True).returncode == 0, "Serving release outside candidate history")
    tree = subprocess.check_output(["git", "ls-tree", "-r", sha, "--", SQL_PATH], cwd=ROOT, text=True)
    expected = {Path(line.split("\t")[1]).name: line.split()[2] for line in tree.splitlines()}
    versions = {int(p.name.split("__")[0][1:]): p for p in sql.iterdir()}
    start = baseline["schema"]["version"]
    old = [p for v, p in versions.items() if v <= start]
    require(len(old) == len(expected) == baseline["schema"]["count"] and len(versions) == len(list(sql.iterdir()))
            and start in versions, "Missing, duplicate or out-of-order migration")
    hashes = subprocess.check_output(["git", "hash-object", *old], cwd=ROOT, text=True).splitlines()
    require(dict(zip([p.name for p in old], hashes)) == expected, "Baseline migration bytes changed")
    subprocess.run(["javac", "-proc:none", "-cp", str(libs / "*"), "-d", fixture,
                    Path(__file__).with_name("UpgradeFixture.java")], check=True)
    return max(versions), len(versions)


def java(db, fixture, env, *command, background=False):
    flags = ["-d", "--name", db + "-app"] if background else ["--rm"]
    return docker("run", *flags, "--network", "container:" + db, "--pull", "never",
                  "-v", f"{fixture}:/fixture:ro", "--workdir", "/tmp", *environment(env), JAVA,
                  "java", "-Xmx768m", "-XX:ActiveProcessorCount=2", *command, env=env, check=background)


def datasource(env, admin=False):
    return {"SPRING_DATASOURCE_URL": URL.format(DB),
            "SPRING_DATASOURCE_USERNAME": "root" if admin else RUNTIME,
            "SPRING_DATASOURCE_PASSWORD": env["MYSQL_ROOT_PASSWORD" if admin else "MYSQL_PASSWORD"]}


def flyway(db, fixture, env, target, admin=False, operation="migrate"):
    return java(db, fixture, datasource(env, admin), "-cp", "/fixture:/fixture/lib/*",
                "UpgradeFixture", operation, str(target))


class UpgradeFailure(GateError):
    def __init__(self, logs, failed=()):
        self.fields = diagnosis_fields(logs)
        if len(failed) == 1 and re.fullmatch("[0-9]{1,9}", failed[0]):
            self.fields["version"] = failed[0]
        self.fields.update(failed_history=bool(failed), partial_ddl="possible" if failed else "unknown")
        super().__init__("V{version} {category} version={version} mysql={mysql} "
                         "failed_history={failed_history} partial_ddl={partial_ddl}".format(**self.fields))


def failure(db, logs):
    failed = read_mysql(db, "SELECT version FROM flyway_schema_history WHERE success=0;")
    return UpgradeFailure(logs, failed)


def combined_logs(result):
    # Keep a filename at the end of stdout separate from the first word of stderr.
    return result.stdout + "\n" + result.stderr


def check_flyway(result, *, db=None):
    if not result.returncode:
        return
    logs = combined_logs(result)
    if db is None:
        raise UpgradeFailure(logs)
    try:
        reason = failure(db, logs)
    except (GateError, OSError, subprocess.SubprocessError):
        # Bootstrap may have failed before Flyway created its history table.
        raise UpgradeFailure(logs) from None
    raise reason


def start(db, env, fixture):
    config = datasource(env)
    config.update({key: secrets.token_hex(48) for key in
                   ("JWT_SECRET", "TOKEN_PEPPER_SECRET", "RESET_TOKEN_PEPPER", "VERIFICATION_TOKEN_PEPPER")})
    config.update(SPRING_PROFILES_ACTIVE="prod", OPENAI_API_KEY="offline", AWS_EC2_METADATA_DISABLED="true",
                  APP_EMAIL_PROVIDER="noop", APP_EMAIL_FROM="test@example.invalid", SMTP_HOST="localhost",
                  SMTP_PORT="9", SMTP_USERNAME="offline", SMTP_PASSWORD="offline",
                  STRIPE_SECRET_KEY="sk_test_offline", STRIPE_WEBHOOK_SECRET="whsec_offline",
                  STRIPE_PUBLISHABLE_KEY="pk_test_offline", STRIPE_PRICE_SMALL="", STRIPE_PRICE_MEDIUM="",
                  STRIPE_PRICE_LARGE="", STRIPE_PRICE_SUBSCRIPTION="", BILLING_PACK_SYNC_ENABLED="false",
                  FRONTEND_BASE_URL="https://example.invalid", APP_MEDIA_ENDPOINT="http://127.0.0.1:9",
                  APP_MEDIA_ACCESS_KEY="offline", APP_MEDIA_SECRET_KEY="offline",
                  APP_MEDIA_CDN_BASE_URL="http://127.0.0.1:9")
    name = db + "-app"
    java(db, fixture, config, "-jar", "/fixture/app.jar",
         "--spring.config.additional-location=file:/fixture/application-prod.properties", background=True)
    try:
        deadline = time.monotonic() + 180
        while time.monotonic() < deadline:
            probe = docker("exec", name, "curl", "-fsS", "--max-time", "3",
                           "http://127.0.0.1:8081/actuator/health/readiness", check=False)
            if not probe.returncode and json.loads(probe.stdout).get("status") == "UP":
                return
            if docker("inspect", "-f", "{{.State.Running}}", name).stdout.strip() != "true":
                logs = docker("logs", "--tail", "600", name)
                raise failure(db, combined_logs(logs))
            time.sleep(2)
        raise GateError("Readiness timed out")
    finally:
        docker("rm", "-fv", name)


def fixture_sql(db, statement):
    docker("exec", "-i", db, "sh", "-ec",
           'MYSQL_PWD="$MYSQL_PASSWORD" exec mysql -u"$MYSQL_USER" "$MYSQL_DATABASE"', sql=statement)


def restore_v238_ownership(db):
    """Recreate just the pinned historical programs with the synthetic schema owner as definer."""
    require(re.fullmatch("qm-upgrade-[0-9a-f]{20}", db), "Expected an isolated upgrade fixture")
    require(objects(db, DB) in (CLEAN_V238, INSTALLED_V238), "Unrecognized V238 program source")
    # MySQL 8.4 emits creation mode, charset, collation and trigger order with the definitions.
    programs = docker("exec", db, "sh", "-ec",
                      'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" exec mysqldump -uroot --no-create-info --no-data '
                      '--routines --triggers --add-drop-trigger --set-gtid-purged=OFF --skip-comments '
                      '--skip-lock-tables --no-tablespaces "$MYSQL_DATABASE"').stdout
    # Only the pinned V238 CREATE headers are rewritten, before any candidate SQL runs.
    programs = re.sub(r"(?m)^(CREATE |/\*!50003 CREATE\*/ /\*!50017 )DEFINER=`root`@`(?:localhost|%)`",
                      rf"\g<1>DEFINER=`{RUNTIME}`@`%`", programs)
    admin_query(db, f"USE {DB};\n" + programs)
    require(read_mysql(db, """
SELECT COUNT(*) FROM information_schema.routines
WHERE routine_schema=DATABASE() AND definer<>CURRENT_USER();
SELECT COUNT(*) FROM information_schema.triggers
WHERE trigger_schema=DATABASE() AND definer<>CURRENT_USER();
""") == ["0", "0"], "V238 programs must belong to the application user")


def installed_fixture(db, fixture):
    """Only replay the reviewed differences in our disposable V238 bootstrap database."""
    require(re.fullmatch("qm-upgrade-[0-9a-f]{20}", db), "Expected an isolated upgrade fixture")
    commit = "acf2444deadeca672b0f71f722b26047d680a9a3"
    path = f"{SQL_PATH}/V44__add_missing_quiz_title_unique_constraint.sql"
    v44 = subprocess.check_output(["git", "show", f"{commit}:{path}"], text=True, cwd=ROOT)
    # The historical procedure remains defined. Do not run its CALL or cleanup.
    title = v44[v44.index("DELIMITER //"):v44.index("-- Execute the procedure")]
    v108 = (fixture / "migrations/V108__maintain_and_backfill_legacy_answer_membership.sql").read_text()
    # Recreate only the five definitions under their installed creation mode.
    answers = v108[v108.index("DROP TRIGGER"):v108.index("-- Rebuild from stored facts")]
    admin_query(db, f"""
USE quizmakerdb;
CREATE UNIQUE INDEX idx_tx_idempotency_key ON token_transactions (idempotency_key);
ALTER TABLE quiz_moderation_audit DROP FOREIGN KEY fk_qma_quiz, DROP FOREIGN KEY fk_qma_moderator;
ALTER TABLE quiz_moderation_audit ADD CONSTRAINT fk_quiz_moderation_audit_moderator
  FOREIGN KEY (moderator_id) REFERENCES users(user_id) ON DELETE SET NULL;
ALTER TABLE assignment_stop_commands MODIFY COLUMN bulk_assignment_id BINARY(16)
  GENERATED ALWAYS AS (IF(operation=_ascii'CANCEL_ALL' AND resumes_id IS NULL, assignment_id, NULL)) STORED,
  DROP CHECK chk_assignment_stop_resume,
  ADD CONSTRAINT chk_assignment_stop_resume CHECK (resumes_id IS NULL OR (
    operation = _utf8mb4'CANCEL_ALL' AND resumes_id <> id AND last_attempt_id IS NULL
    AND cancelled_count = 0 AND skipped_count = 0 AND complete = FALSE));
{title}
SET SESSION sql_mode=CONCAT('IGNORE_SPACE,',@@sql_mode);
{answers}
DELIMITER ;
""")
    restore_v238_ownership(db)


def admin_query(db, sql):
    return docker("exec", "-i", db, "sh", "-ec",
                  'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" exec mysql --comments -NBr -uroot', sql=sql).stdout


def object_rows(db, schema):
    # Independent inventory for the administrative clean install and the two pinned anchors.
    return physical_rows(admin_query(db, f"USE {schema};\n" + OBJECT_SQL).splitlines())


def objects(db, schema):
    return physical_digest(object_rows(db, schema))


def runtime_snapshot(db, rows):
    # Use CD's actual schema-owner probe. Administrative inventory is only a completeness check.
    observed = snapshot(db)
    require(observed["objects"] == physical_digest(rows), "Runtime and admin schema observations differ")
    return observed


def clean_install(fixture, version):
    # MySQL qualifies local view references with the database name. Isolate by container,
    # keeping the same catalog name without editing view SQL, literals or external references.
    with database() as (db, env):
        check_flyway(flyway(db, fixture, env, version, admin=True))
        return object_rows(db, DB)


def check_delta(clean, installed, delta):
    # Both directions matter. A known difference disappearing also requires review.
    require((clean - installed, installed - clean) == delta, "Unexpected physical schema differences")


def replay(db, env, fixture, source, *, installed):
    check_flyway(flyway(db, fixture, env, 238, admin=True))
    clean = object_rows(db, DB)
    require(physical_digest(clean) == CLEAN_V238, "Pristine V238 differs from reviewed schema")
    anchor = clean
    if installed:
        installed_fixture(db, fixture)
        anchor = object_rows(db, DB)
        require(physical_digest(anchor) == INSTALLED_V238, "Installed V238 fixture differs")
    else:
        restore_v238_ownership(db)
    # Only V238 needs privileged bootstrap. Later releases must replay as the runtime owner.
    before = anchor
    if source["version"] > 238:
        check_flyway(flyway(db, fixture, env, source["version"]))
        before = object_rows(db, DB)
    observed = runtime_snapshot(db, before)
    require(all(observed[key] == source[key] for key in ("version", "count", "history")),
            "Recreated Flyway baseline differs")
    if installed:
        require(observed["objects"] == source["objects"], "Serving physical schema differs")
    return before, (clean - anchor, anchor - clean)


def run_candidate(db, env, fixture, version, count, control, delta, progress):
    print(progress["variant"], "bootstrap and runtime snapshot verified", flush=True)
    progress.update(stage="seeding")
    fixture_sql(db, "INSERT INTO categories(category_id,category_name) VALUES "
                "(UNHEX(REPEAT('AA',16)), 'Synthetic upgrade category');")
    first = None
    launches = ("startup",) if progress["variant"] == "clean" else ("startup", "restart")
    for launch in launches:
        progress.update(stage=launch)
        start(db, env, fixture)
        progress.update(stage="verification")
        rows = object_rows(db, DB)
        final = runtime_snapshot(db, rows)
        check_delta(control, rows, delta)
        require(final["version"] == version and final["count"] == count, "Unexpected final version")
        require(read_mysql(db, "SELECT COUNT(*) FROM categories WHERE category_id=UNHEX(REPEAT('AA',16)) "
                           "AND category_name='Synthetic upgrade category';") == ["1"], "Fixture changed")
        if first is None:
            first = final
            check_flyway(flyway(db, fixture, env, version, operation="validate"))
        else:
            require(final == first, "Schema changed on restart")
        print(progress["variant"], launch, "readiness UP, runtime snapshot verified", flush=True)
    return first


def prepare_variant(resources, fixture, source, installed):
    db, env = resources.enter_context(database())
    rows, delta = replay(db, env, fixture, source, installed=installed)
    return db, env, rows, delta


def upgrade(fixture, baseline, version, count, progress=None):
    progress = {} if progress is None else progress
    source = baseline["schema"]
    # Each worker owns a separate stack. Always join the pool before removing either database,
    # including when another worker failed while its sibling was still starting MySQL.
    with ExitStack() as pristine_db, ExitStack() as installed_db, ThreadPoolExecutor(max_workers=3) as pool:
        control_job = pool.submit(clean_install, fixture, version)
        pristine_job = pool.submit(prepare_variant, pristine_db, fixture, source, False)
        installed_job = pool.submit(prepare_variant, installed_db, fixture, source, True)

        progress.update(variant="clean", stage="control")
        control = control_job.result()
        progress.update(stage="bootstrap")
        clean_db, clean_env, pristine, unchanged = pristine_job.result()
        progress.update(variant="installed")
        db, env, before, delta = installed_job.result()
        check_delta(pristine, before, delta)

        # Only copy diagnostics from the job being collected. A sibling must not overwrite its stage.
        clean_state = {"variant": "clean"}
        installed_state = {"variant": "installed"}
        clean_job = pool.submit(run_candidate, clean_db, clean_env, fixture, version, count,
                                control, unchanged, clean_state)
        installed_job = pool.submit(run_candidate, db, env, fixture, version, count,
                                    control, delta, installed_state)
        try:
            clean = clean_job.result()
        finally:
            progress.update(clean_state)
        try:
            final = installed_job.result()
        finally:
            progress.update(installed_state)
        require(final["history"] == clean["history"], "Migration histories diverged")
        return final


def drift_regressions(db):
    history = history_snapshot(db)
    original = objects(db, DB)
    fixture_sql(db, "CREATE TABLE upgrade_probe (id INT PRIMARY KEY, parent_id INT, INDEX (parent_id));")
    try:
        require(original != objects(db, DB), "Extra table went undetected")
        actions = set()
        for update, delete in (("RESTRICT", "RESTRICT"), ("CASCADE", "RESTRICT"), ("RESTRICT", "CASCADE")):
            fixture_sql(db, f"""ALTER TABLE upgrade_probe ADD CONSTRAINT fk_probe
                FOREIGN KEY (parent_id) REFERENCES upgrade_probe(id) ON UPDATE {update} ON DELETE {delete};""")
            actions.add(objects(db, DB))
            fixture_sql(db, "ALTER TABLE upgrade_probe DROP FOREIGN KEY fk_probe;")
        require(len(actions) == 3 and history == history_snapshot(db), "FK action drift went undetected")
    finally:
        fixture_sql(db, "DROP TABLE upgrade_probe;")
    require(original == objects(db, DB), "Physical schema not restored")
    print("Detected unrecorded DDL and changes to both FK actions", flush=True)


def view_probe(db):
    # Use independent, still-empty regression containers. MySQL adds catalog qualifiers itself.
    fixture_sql(db, "CREATE TABLE view_source (id INT); CREATE VIEW view_probe AS SELECT id FROM view_source;")
    try:
        rows = physical_rows(read_mysql(db, OBJECT_SQL))
        require(rows == object_rows(db, DB), "View inventory differs for the runtime user")
        fixture_sql(db, "ALTER VIEW view_probe AS SELECT id FROM view_source WHERE id > 0;")
        require(rows != physical_rows(read_mysql(db, OBJECT_SQL)), "Changed view definition went undetected")
        return physical_digest(rows)
    finally:
        fixture_sql(db, "DROP VIEW view_probe; DROP TABLE view_source;")


def historical_upgrade(fixture, version, table):
    with database() as (db, env):
        view = view_probe(db)
        start_version = 236 if version == 238 else version - 1
        check_flyway(flyway(db, fixture, env, start_version, admin=True), db=db)
        if version == 238:
            check_flyway(flyway(db, fixture, env, 237), db=db)
            require(history_snapshot(db)["version"] == 237, "Compatible upgrade V236 to V237 failed")
            require(read_mysql(db, "SELECT COUNT(*) FROM information_schema.routines "
                               "WHERE routine_schema=DATABASE() AND routine_type='PROCEDURE' AND "
                               "routine_name='scenario_insert_questions_with_topics';") == ["1"],
                    "V237 procedure missing")
            drift_regressions(db)
            print("V236 to V237: schema owner upgrade succeeded", flush=True)
        failure_result = flyway(db, fixture, env, version)
        require(failure_result.returncode, f"V{version} unexpectedly succeeded")
        logs = combined_logs(failure_result)
        reason = failure(db, logs)
        line = re.search(r"Line\s*:\s*(\d{1,9})\b", logs)
        script, = (fixture / "migrations").glob(f"V{version}__*.sql")
        lines = script.read_text().splitlines()
        position = int(line[1]) if line else 0
        if not (reason.fields["failed_history"] and reason.fields["version"] == str(version)
                and reason.fields["mysql"] == "1419" and 1 <= position <= len(lines)
                and lines[position - 1].startswith("CREATE TRIGGER ")):
            reason.fields["line"] = position or "unknown"
            raise reason
        require(read_mysql(db, f"""
SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name='{table}';
SELECT COUNT(*) FROM information_schema.triggers WHERE trigger_schema=DATABASE() AND event_object_table='{table}';
""") == ["1", "0"], "Expected committed table and missing trigger")
        retry = flyway(db, fixture, env, version)
        require(retry.returncode, "Failed history did not prevent retry")
        if "FlywayValidateException" not in combined_logs(retry):
            check_flyway(retry, db=db)
        print(f"Expected rejection: {reason}, partial DDL confirmed, retry refused", flush=True)
        return view


def regressions(fixture, progress=None):
    cases = ((222, "assignment_accommodation_grant_versions"),
             (236, "topic_tags"), (238, "quiz_adaptive_configurations"))
    with ThreadPoolExecutor(max_workers=3) as pool:
        jobs = {version: pool.submit(historical_upgrade, fixture, version, table) for version, table in cases}
        views = set()
        for version, job in jobs.items():
            try:
                views.add(job.result())
            except Exception:
                # Only the collector identifies the failing case. Workers never share diagnostics.
                if progress is not None:
                    progress["scenario"] = f"V{version}"
                raise
    require(len(views) == 1, "Identical views differ across isolated MySQL containers")
    print("Matched identical views across containers and detected changed definitions", flush=True)


def save_report(path, report, started):
    encoded = json.dumps({**report, "seconds": int(time.monotonic() - started)}, sort_keys=True) + "\n"
    require(len(encoded.encode()) <= LIMIT, "Upgrade report exceeds 4 KiB")
    path.write_text(encoded)
    print(encoded, end="")


def run_check(args):
    failure_path = args.output.with_name("flyway-upgrade-failed.json")
    require(not args.output.exists() and args.output != failure_path, "Use a fresh evidence path")
    started = time.monotonic()
    progress = {"stage": "input"}
    evidence = {}
    try:
        release = os.getenv("GITHUB_SHA") or subprocess.check_output(
            ["git", "rev-parse", "HEAD"], cwd=ROOT, text=True).strip()
        require(re.fullmatch("[a-f0-9]{40}", release), "Invalid candidate SHA")
        evidence.update(release=release, run=int(os.getenv("GITHUB_RUN_ID", 0)),
                        attempt=int(os.getenv("GITHUB_RUN_ATTEMPT", 0)))
        require(not os.getenv("GITHUB_ACTIONS") or args.baseline, "CI requires a serving report")
        evidence["baseline"] = check_baseline(json.loads(args.baseline.read_text()) if args.baseline else INITIAL)
        progress.update(stage="package")
        jar, = (ROOT / "target").glob("QuizMaker-*.jar")
        with tempfile.TemporaryDirectory(prefix="flyway-upgrade-") as tmp:
            fixture = Path(tmp)
            copy = fixture / "app.jar"
            shutil.copyfile(jar, copy)
            evidence["jar"] = hashlib.sha256(copy.read_bytes()).hexdigest()
            shutil.copyfile(ROOT / "server/backend/application-prod.properties", fixture / "application-prod.properties")
            version, count = prepare(copy, fixture, evidence["baseline"])
            evidence["regressions"] = args.regressions
            if args.regressions:
                progress.update(stage="regressions")
                regression_start = time.monotonic()
                regressions(fixture, progress)
                print(f"Historical regressions completed in {time.monotonic() - regression_start:.1f}s", flush=True)
            final = upgrade(fixture, evidence["baseline"], version, count, progress)
    except Exception as exc:
        # Never include exception text, SQL, environment, log lines or unvalidated input.
        details = exc.fields if isinstance(exc, UpgradeFailure) else {
            "category": "verification" if isinstance(exc, GateError) else "environment",
            "version": "unknown", "mysql": "unknown"}
        save_report(failure_path, {**evidence, **progress, **details,
                                   "format": "flyway-failure-v1", "ready": False}, started)
        raise
    save_report(args.output, {**evidence, "format": 2, "final": final, "profile": PROFILE,
                              "ready": True}, started)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--java-image", action="store_true", help="Print the pinned offline Java runtime")
    parser.add_argument("--baseline", type=Path, help="Verified last serving report (local default: initial V238)")
    parser.add_argument("--regressions", action="store_true", help="Also reproduce historical MySQL 1419 failures")
    parser.add_argument("--output", type=Path, default=ROOT / "target/flyway-upgrade.json")
    args = parser.parse_args()
    if args.java_image:
        print(JAVA)
        return
    run_check(args)


if __name__ == "__main__":
    try:
        main()
    except GateError as exc:
        sys.exit(f"Flyway upgrade rejected: {exc}")
    except (BadZipFile, OSError, ValueError, TypeError, KeyError, subprocess.SubprocessError):
        sys.exit("Flyway upgrade failed: invalid input or unavailable sandbox")
