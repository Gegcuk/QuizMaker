"""Read-only Flyway facts shared by the offline upgrade and the production preflight."""
from hashlib import sha256
import re
import subprocess


class GateError(Exception):
    """Only bounded, non-sensitive diagnostics may cross this boundary."""


PROFILE = {"mysql": "8.4.13", "log_bin": True, "trust_creators": False,
           "grants": "schema-owner", "collation": "utf8mb4_unicode_ci"}
SQL_MODE = ("ONLY_FULL_GROUP_BY,STRICT_TRANS_TABLES,NO_ZERO_IN_DATE,NO_ZERO_DATE,"
            "ERROR_FOR_DIVISION_BY_ZERO,NO_ENGINE_SUBSTITUTION")
# The reviewed SQL/DELETE pairs for retired V30/V31 occur only on the installed database.
# Preserve their positions, checksums and exact history through the first release under this gate.
INITIAL_HISTORY = "0a2bfad39135cbcc6445a813360c828b3c7bc786a34bed8cf8c36e78c0758f46"
INITIAL = {"release": "39596c6f1f62fdd5cdb6c170aeb46efc8b873c07",
           "schema": {"version": 238, "count": 234,
                      "history": "7f7062c447e9912a4b590f1b1e6d05221813623332555f564b7ded3f4746035f"}}


def require(condition, message):
    if not condition:
        raise GateError(message)


def read_mysql(container, statements):
    # No secrets in argv, stdout diagnostics or the caller's environment.
    client = ('test "$MYSQL_DATABASE" = quizmakerdb; MYSQL_PWD="$MYSQL_PASSWORD" '
              'exec mysql -NBr --protocol=tcp -h127.0.0.1 --connect-timeout=5 '
              '-u"$MYSQL_USER" "$MYSQL_DATABASE"')
    result = subprocess.run(["docker", "exec", "-i", container, "sh", "-ec", client],
                            input="START TRANSACTION READ ONLY;\n" + statements + "\nCOMMIT;\n",
                            text=True, capture_output=True, timeout=30)
    require(result.returncode == 0, "MySQL read-only observation failed")
    return result.stdout.splitlines()


def profile(container):
    settings, *grants = read_mysql(container, """
SELECT VERSION(),@@log_bin,@@global.log_bin_trust_function_creators,@@collation_database,
       @@sql_mode,CURRENT_ROLE(),CURRENT_USER()=CONCAT(USER_NAME,'@%')
FROM (SELECT SUBSTRING_INDEX(USER(),'@',1) USER_NAME) AS identity_check;
SHOW GRANTS FOR CURRENT_USER();
""")
    require(settings.split("\t") == [PROFILE["mysql"], "1", "0", PROFILE["collation"],
                                     SQL_MODE, "NONE", "1"], "MySQL settings or identity mismatch")
    # Reject extra global grants, roles, other schemas and WITH GRANT OPTION as well as missing grants.
    require(len(grants) == 2 and sorted(line.partition(" TO ")[0] for line in grants) ==
            ["GRANT ALL PRIVILEGES ON `quizmakerdb`.*", "GRANT USAGE ON *.*"]
            and all(re.fullmatch(r"[^ ]+@[^ ]+", line.partition(" TO ")[2]) for line in grants),
            "MySQL runtime grants mismatch")
    return PROFILE


def snapshot(container, *, installed=False):
    profile(container)
    rows = read_mysql(container, """
SELECT installed_rank,version,type,script,description,checksum,success
FROM flyway_schema_history ORDER BY installed_rank;
""")
    return fingerprint(rows, installed=installed)


def fingerprint(rows, *, installed):
    if installed:
        require(sha256(("\n".join(rows[:242]) + "\n").encode()).hexdigest() == INITIAL_HISTORY,
                "Installed history through V238 differs from reviewed history")
    active = {}
    for rank, line in enumerate(rows, 1):
        ordinal, version, kind, script, description, checksum, success = line.split("\t")
        require(ordinal == str(rank) and success == "1" and version.isdecimal(), "Invalid Flyway history")
        if installed and rank <= 242 and version in {"30", "31"}:
            continue  # Already verified including both DELETE pairs by the immutable prefix above.
        number = int(version)
        require(kind == "SQL" and number not in active and re.fullmatch(r"-?\d+", checksum)
                and re.fullmatch(rf"V{number}__[a-zA-Z0-9_]+\.sql", script)
                and (installed and rank <= 242 or script.split("__", 1)[1][:-4].replace("_", " ") == description),
                "Unexpected Flyway metadata")
        if number > 238 or (installed and rank > 242):
            require(number > max(active, default=0), "Out-of-order migration")
        active[number] = f"{version}\t{script}\t{checksum}\n"
    require(active, "Empty Flyway history")
    digest = sha256("".join(active[k] for k in sorted(active)).encode()).hexdigest()
    return {"version": max(active), "count": len(active), "history": digest}


def check_datasource(compose, mysql_environment):
    """Only the same schema owner checked via MySQL may be used by the application."""
    app = compose["services"]["quizmaker-backend"]["environment"]
    database = dict(item.split("=", 1) for item in mysql_environment if "=" in item)
    require(app["SPRING_DATASOURCE_URL"] ==
            "jdbc:mysql://mysql:3306/quizmakerdb?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC"
            and app["SPRING_DATASOURCE_USERNAME"] == database["MYSQL_USER"]
            and app["SPRING_DATASOURCE_PASSWORD"] == database["MYSQL_PASSWORD"]
            and not any(key.startswith("SPRING_FLYWAY_") or key == "SPRING_APPLICATION_JSON" for key in app),
            "Candidate migration datasource differs from the checked identity")


def verify_stage(report, release, active, observed, *, after=False):
    require(report["format"] == 1 and report["ready"] is True and report["profile"] == PROFILE
            and report["release"] == release and report["baseline"]["release"] == active,
            "Release or environment changed since upgrade verification")
    expected = report["final"] if after else report["baseline"]["schema"]
    require(observed == expected, "Unexpected migrated schema" if after else "Stale serving schema")


def diagnosis(logs):
    """Never forward SQL text, stack traces or application log messages to Actions."""
    version = re.search(r"\bV(\d{1,9})__[\w-]+\.sql\b", logs)
    codes = re.findall(r"Error Code\s*:\s*(\d{1,5})\b", logs)
    category = next((label for marker, label in (
        ("FlywayValidateException", "flyway-validation"), ("FlywayMigrateException", "flyway-migration"),
        ("SchemaManagementException", "hibernate"), ("Flyway", "flyway")) if marker in logs), "startup")
    return f"{category} version={version[1] if version else 'unknown'} mysql={codes[-1] if codes else 'unknown'}"
