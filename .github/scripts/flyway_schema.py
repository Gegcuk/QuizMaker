"""Read-only Flyway facts shared by the offline upgrade and the production preflight."""
from hashlib import sha256
import json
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
INSTALLED_V238 = "e53a55109b23bef23eefa44e69a7b15d9f654d8e6118a3fc5fe241a83be24a63"
INITIAL = {"release": "39596c6f1f62fdd5cdb6c170aeb46efc8b873c07",
           "schema": {"version": 238, "count": 234,
                      "objects": INSTALLED_V238,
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


# Keep names, ordering within each object, FK actions and stored program bodies/modes.
# Exclude per-installation identities, table statistics, timestamps and AUTO_INCREMENT counters.
OBJECT_SQL = """
SELECT JSON_ARRAY('table',table_name,table_type,engine,table_collation)
FROM information_schema.tables WHERE table_schema=DATABASE();
SELECT JSON_ARRAY('column',table_name,column_name,ordinal_position,column_type,is_nullable,
                  column_default,extra,generation_expression,collation_name)
FROM information_schema.columns WHERE table_schema=DATABASE();
SELECT JSON_ARRAY('index',table_name,index_name,seq_in_index,non_unique,column_name,sub_part,
                  index_type,expression,collation,is_visible)
FROM information_schema.statistics WHERE table_schema=DATABASE();
SELECT JSON_ARRAY('key',table_name,constraint_name,ordinal_position,column_name,
                  IF(referenced_table_schema=DATABASE(),'local',referenced_table_schema),
                  referenced_table_name,referenced_column_name)
FROM information_schema.key_column_usage WHERE table_schema=DATABASE();
SELECT JSON_ARRAY('fk',table_name,constraint_name,referenced_table_name,unique_constraint_name,
                  update_rule,delete_rule,match_option)
FROM information_schema.referential_constraints WHERE constraint_schema=DATABASE();
SELECT JSON_ARRAY('check',t.table_name,c.constraint_name,t.enforced,c.check_clause)
FROM information_schema.check_constraints c JOIN information_schema.table_constraints t
  ON t.constraint_schema=c.constraint_schema AND t.constraint_name=c.constraint_name
 AND t.constraint_type='CHECK' WHERE c.constraint_schema=DATABASE();
SELECT JSON_ARRAY('trigger',event_object_table,trigger_name,action_timing,event_manipulation,
                  action_order,action_statement,sql_mode)
FROM information_schema.triggers WHERE trigger_schema=DATABASE();
SELECT JSON_ARRAY('routine',routine_name,routine_type,dtd_identifier,security_type,is_deterministic,
                  sql_data_access,sql_mode,routine_definition)
FROM information_schema.routines WHERE routine_schema=DATABASE();
SELECT JSON_ARRAY('parameter',specific_name,routine_type,ordinal_position,parameter_mode,
                  parameter_name,dtd_identifier,collation_name)
FROM information_schema.parameters WHERE specific_schema=DATABASE();
SELECT JSON_ARRAY('view',table_name,check_option,security_type,view_definition)
FROM information_schema.views WHERE table_schema=DATABASE();
SELECT JSON_ARRAY('event',event_name,event_type,interval_value,interval_field,status,event_definition)
FROM information_schema.events WHERE event_schema=DATABASE();
"""


def physical_digest(rows):
    return sha256("\n".join(sorted(rows)).encode()).hexdigest()


def physical_rows(lines):
    # JSON arrays retain position, embedded newlines and SQL NULLs without delimiters in SQL values.
    rows = set()
    for line in lines:
        row = json.loads(line)
        if row[0] in ("routine", "trigger", "view", "event"):
            definition = row[6] if row[0] == "trigger" else row[-1]
            require(definition is not None, "Object definition not visible")
        rows.add(json.dumps(row, separators=(",", ":")))
    require(rows and len(rows) == len(lines), "Empty or ambiguous physical schema")
    return rows


def snapshot(container, *, installed=False):
    history = history_snapshot(container, installed=installed)
    return {**history, "objects": physical_digest(physical_rows(read_mysql(container, OBJECT_SQL)))}


def history_snapshot(container, *, installed=False):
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
    require(report["format"] == 2 and report["ready"] is True and report["profile"] == PROFILE
            and report["release"] == release and report["baseline"]["release"] == active,
            "Release or environment changed since upgrade verification")
    expected = report["final"] if after else report["baseline"]["schema"]
    require(re.fullmatch("[a-f0-9]{64}", expected.get("objects", "")), "Missing physical schema evidence")
    stage = "migrated" if after else "serving"
    require(observed.get("objects") == expected["objects"], f"Unexpected {stage} physical schema")
    require(observed == expected, f"Unexpected {stage} Flyway history")


def diagnosis_fields(logs):
    """Never forward SQL text, stack traces or application log messages to Actions."""
    version = re.search(r"\bV(\d{1,9})__[\w-]+\.sql\b", logs)
    codes = re.findall(r"Error Code\s*:\s*(\d{1,5})\b", logs)
    category = next((label for marker, label in (
        ("FlywayValidateException", "flyway-validation"), ("FlywayMigrateException", "flyway-migration"),
        ("SchemaManagementException", "hibernate"), ("Flyway", "flyway")) if marker in logs), "startup")
    return {"category": category, "version": version[1] if version else "unknown",
            "mysql": codes[-1] if codes else "unknown"}


def diagnosis(logs):
    return "{category} version={version} mysql={mysql}".format(**diagnosis_fields(logs))
