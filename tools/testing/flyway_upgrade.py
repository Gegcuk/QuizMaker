"""Exercise only the packaged release, using disposable MySQL with no outbound network."""
import argparse
from contextlib import contextmanager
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
from zipfile import ZipFile

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / ".github/scripts"))
from flyway_schema import GateError, INITIAL, PROFILE, diagnosis, profile, read_mysql, require, snapshot
from verify_production_mysql import MYSQL_IMAGE

JAVA = "eclipse-temurin:17-jre-jammy@sha256:5a08413e590b6e5a47435cd77447bd965c76317a627dcc9b8239a43db5bde096"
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


def datasource(env, admin=False, schema=DB):
    return {"SPRING_DATASOURCE_URL": URL.format(schema),
            "SPRING_DATASOURCE_USERNAME": "root" if admin else RUNTIME,
            "SPRING_DATASOURCE_PASSWORD": env["MYSQL_ROOT_PASSWORD" if admin else "MYSQL_PASSWORD"]}


def flyway(db, fixture, env, target, admin=False, schema=DB, operation="migrate"):
    return java(db, fixture, datasource(env, admin, schema), "-cp", "/fixture:/fixture/lib/*",
                "UpgradeFixture", operation, str(target))


def failure(db, logs):
    failed = read_mysql(db, "SELECT version FROM flyway_schema_history WHERE success=0;")
    version = failed[0] if len(failed) == 1 and failed[0].isdecimal() else "unknown"
    return GateError(f"V{version} {diagnosis(logs)} failed_history={bool(failed)} "
                     f"partial_ddl={'possible' if failed else 'unknown'}")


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
                raise failure(db, logs.stdout + logs.stderr)
            time.sleep(2)
        raise GateError("Readiness timed out")
    finally:
        docker("rm", "-fv", name)


def fixture_sql(db, statement):
    docker("exec", "-i", db, "sh", "-ec",
           'MYSQL_PWD="$MYSQL_PASSWORD" exec mysql -u"$MYSQL_USER" "$MYSQL_DATABASE"', sql=statement)


def upgrade(fixture, baseline, version, count):
    with database() as (db, env):
        require(flyway(db, fixture, env, baseline["schema"]["version"], admin=True).returncode == 0,
                "Baseline bootstrap failed")
        require(snapshot(db) == baseline["schema"], "Recreated Flyway baseline differs")
        print("Bootstrap verified", baseline["schema"]["version"], flush=True)
        expected = clean_install(db, env, fixture, version)
        fixture_sql(db, "INSERT INTO categories(category_id,category_name) VALUES "
                    "(UNHEX(REPEAT('AA',16)), 'Synthetic upgrade category');")
        for attempt in (1, 2):
            start(db, env, fixture)
            final = snapshot(db)
            require(final["version"] == version and final["count"] == count, "Unexpected final version")
            require(read_mysql(db, "SELECT COUNT(*) FROM categories WHERE category_id=UNHEX(REPEAT('AA',16)) "
                               "AND category_name='Synthetic upgrade category';") == ["1"], "Fixture changed")
            require(objects(db, DB) == expected, "Physical schema differs from packaged clean installation")
            if attempt == 1:
                first = final
                require(flyway(db, fixture, env, version, operation="validate").returncode == 0,
                        "Strict Flyway validation failed")
            require(final == first, "History changed on restart")
            print("Readiness UP, launch", attempt, flush=True)
        return final


def admin_query(db, sql):
    return docker("exec", "-i", db, "sh", "-ec",
                  'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" exec mysql -NBr -uroot', sql=sql).stdout


def objects(db, schema):
    # Database names, definers and generated timestamps differ between legitimate installations.
    rows = admin_query(db, f"""
USE {schema};
SELECT table_name,column_name,column_type,is_nullable,column_default,extra,generation_expression,collation_name
FROM information_schema.columns WHERE table_schema=DATABASE() ORDER BY table_name,ordinal_position;
SELECT table_name,index_name,seq_in_index,non_unique,column_name,sub_part,index_type,expression
FROM information_schema.statistics WHERE table_schema=DATABASE() ORDER BY table_name,index_name,seq_in_index;
SELECT table_name,constraint_name,column_name,referenced_table_name,referenced_column_name
FROM information_schema.key_column_usage WHERE table_schema=DATABASE() ORDER BY table_name,constraint_name,ordinal_position;
SELECT constraint_name,check_clause FROM information_schema.check_constraints
WHERE constraint_schema=DATABASE() ORDER BY constraint_name;
SELECT trigger_name,action_timing,event_manipulation,event_object_table,action_statement
FROM information_schema.triggers WHERE trigger_schema=DATABASE() ORDER BY trigger_name;
SELECT routine_name,routine_type,routine_definition FROM information_schema.routines
WHERE routine_schema=DATABASE() ORDER BY routine_type,routine_name;
""")
    require(rows, "No schema objects")
    return hashlib.sha256(rows.encode()).hexdigest()


def clean_install(db, env, fixture, version):
    admin_query(db, "CREATE DATABASE control CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;")
    require(flyway(db, fixture, env, version, admin=True, schema="control").returncode == 0,
            "Packaged administrative control failed")
    return objects(db, "control")


def regressions(fixture):
    for version, table in ((222, "assignment_accommodation_grant_versions"),
                           (236, "topic_tags"), (238, "quiz_adaptive_configurations")):
        with database() as (db, env):
            start_version = 236 if version == 238 else version - 1
            require(flyway(db, fixture, env, start_version, admin=True).returncode == 0,
                    "Historical fixture failed")
            if version == 238:
                require(flyway(db, fixture, env, 237).returncode == 0 and snapshot(db)["version"] == 237,
                        "Compatible upgrade V236 to V237 failed")
                require(read_mysql(db, "SELECT COUNT(*) FROM information_schema.routines "
                                   "WHERE routine_schema=DATABASE() AND routine_type='PROCEDURE' AND "
                                   "routine_name='scenario_insert_questions_with_topics';") == ["1"],
                        "V237 procedure missing")
                print("V236 to V237: schema owner upgrade succeeded", flush=True)
            failure_result = flyway(db, fixture, env, version)
            logs = failure_result.stdout + failure_result.stderr
            reason = failure(db, logs)
            line = re.search(r"Line\s*:\s*(\d+)", logs)
            script, = (fixture / "migrations").glob(f"V{version}__*.sql")
            require(failure_result.returncode and f"V{version} " in str(reason) and "mysql=1419 " in str(reason)
                    and line and script.read_text().splitlines()[int(line[1]) - 1].startswith("CREATE TRIGGER "),
                    f"V{version} trigger regression mismatch: {reason}, line {line[1] if line else 'unknown'}")
            require(read_mysql(db, f"""
SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name='{table}';
SELECT COUNT(*) FROM information_schema.triggers WHERE trigger_schema=DATABASE() AND event_object_table='{table}';
""") == ["1", "0"], "Expected committed table and missing trigger")
            retry = flyway(db, fixture, env, version)
            require(retry.returncode and "FlywayValidateException" in retry.stdout + retry.stderr,
                    "Failed history did not prevent retry")
            print(f"Expected rejection: {reason}, partial DDL confirmed, retry refused", flush=True)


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
    require(not os.getenv("GITHUB_ACTIONS") or args.baseline, "CI requires a serving report")
    baseline = json.loads(args.baseline.read_text()) if args.baseline else INITIAL
    require(not args.output.exists(), "Use a fresh evidence path")
    jar, = (ROOT / "target").glob("QuizMaker-*.jar")
    started = time.monotonic()
    with tempfile.TemporaryDirectory(prefix="flyway-upgrade-") as tmp:
        fixture = Path(tmp)
        copy = fixture / "app.jar"
        shutil.copyfile(jar, copy)
        shutil.copyfile(ROOT / "server/backend/application-prod.properties", fixture / "application-prod.properties")
        version, count = prepare(copy, fixture, baseline)
        if args.regressions:
            regressions(fixture)
        final = upgrade(fixture, baseline, version, count)
        report = {"format": 1, "baseline": baseline, "final": final, "profile": PROFILE,
                  "release": os.getenv("GITHUB_SHA") or subprocess.check_output(
                      ["git", "rev-parse", "HEAD"], cwd=ROOT, text=True).strip(),
                  "run": int(os.getenv("GITHUB_RUN_ID", 0)), "attempt": int(os.getenv("GITHUB_RUN_ATTEMPT", 0)),
                  "jar": hashlib.sha256(copy.read_bytes()).hexdigest(), "ready": True,
                  "seconds": int(time.monotonic() - started)}
        encoded = json.dumps(report, sort_keys=True)
        require(len(encoded.encode()) < 4096, "Upgrade report exceeds 4 KiB")
        print(encoded)
        args.output.write_text(encoded + "\n")


if __name__ == "__main__":
    try:
        main()
    except GateError as exc:
        sys.exit(f"Flyway upgrade rejected: {exc}")
    except (OSError, ValueError, TypeError, KeyError, subprocess.SubprocessError):
        sys.exit("Flyway upgrade failed: invalid input or unavailable sandbox")
