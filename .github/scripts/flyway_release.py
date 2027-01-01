"""Resolve the last actual rollout, then bind CI evidence to the exact downloaded JAR."""
from datetime import datetime
import hashlib
import io
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import zipfile

from deploy_artifact import ArtifactError, SourceRun
from flyway_schema import GateError, INITIAL, PROFILE, require

# The last verified rollout before introduction of serving reports. Never use this
# as a fallback for a later deployment whose evidence has disappeared.
SEED = (53053041668, 1)
LIMIT = 4096


def api(path, binary=False):
    repo = os.environ["GITHUB_REPOSITORY"]
    result = subprocess.run(["gh", "api", f"repos/{repo}/actions/{path}"],
                            capture_output=True, timeout=45)
    require(result.returncode == 0, "Could not verify Actions release inventory")
    return result.stdout if binary else json.loads(result.stdout)


def valid_schema(schema):
    return (set(schema) == {"version", "count", "history", "objects"}
            and type(schema["version"]) is int and schema["version"] >= 238
            and type(schema["count"]) is int and 234 <= schema["count"] <= schema["version"]
            and all(re.fullmatch("[0-9a-f]{64}", schema[key]) for key in ("history", "objects")))


def check_baseline(record):
    require(set(record) == {"release", "schema"} and valid_schema(record["schema"]) and
            re.fullmatch("[0-9a-f]{40}", record["release"]), "Invalid serving report")
    return record


def serving_report(run, attempt):
    if (run, attempt) == SEED:
        return INITIAL
    name = f"flyway-serving-{run}-{attempt}"
    result = api(f"runs/{run}/artifacts?name={name}")
    require(result["total_count"] == len(result["artifacts"]) == 1,
            "Missing or ambiguous serving report; refresh the baseline")
    item, = result["artifacts"]
    require(item["name"] == name and item["expired"] is False and 0 < item["size_in_bytes"] <= LIMIT
            and item["workflow_run"]["id"] == run, "Invalid or expired serving report")
    data = api(f"artifacts/{item['id']}/zip", binary=True)
    require(item["digest"] == "sha256:" + hashlib.sha256(data).hexdigest(), "Serving archive digest mismatch")
    with zipfile.ZipFile(io.BytesIO(data)) as archive:
        require(archive.namelist() == ["serving.json"] and archive.getinfo("serving.json").file_size <= LIMIT,
                "Invalid serving archive")
        return check_baseline(json.loads(archive.read("serving.json")))


def deployment_jobs(number):
    # 'latest' would discard earlier successful attempts of a re-run workflow.
    page, seen, total = 1, 0, None
    while True:
        result = api(f"runs/{number}/jobs?filter=all&per_page=100&page={page}")
        if total is None:
            total = result["total_count"]
        jobs = result["jobs"]
        seen += len(jobs)
        require(total == result["total_count"] and seen <= total and (seen == total or len(jobs) == 100),
                "Incomplete deployment inventory")
        yield from jobs
        if seen == total:
            return
        page += 1


def timestamp(value):
    # Actions reports second-resolution UTC timestamps.
    return datetime.strptime(value, "%Y-%m-%dT%H:%M:%SZ")


def last_serving():
    inventory = api("workflows/deploy-backend.yml/runs?branch=master&event=workflow_run&per_page=100")
    switches = []
    for run in sorted(inventory["workflow_runs"], key=lambda r: timestamp(r["updated_at"]), reverse=True):
        # updated_at bounds the search but a failed retry can move an old switch to the top.
        if switches and timestamp(run["updated_at"]) < max(switches)[0]:
            break
        if run["run_attempt"] == 1 and run["conclusion"] == "skipped":
            continue
        require(run["path"] == ".github/workflows/deploy-backend.yml" and run["event"] == "workflow_run"
                and run["head_branch"] == "master", "Unexpected deployment source")
        number = run["id"]
        for job in deployment_jobs(number):
            if job["name"] != "deploy-backend":
                continue
            attempt = job["run_attempt"]
            require(job["run_id"] == number and 1 <= attempt <= run["run_attempt"], "Wrong deployment attempt")
            for step in job.get("steps", []):
                if step["name"] == "Roll out CI-verified backend" and step["conclusion"] == "success":
                    require(step["status"] == "completed" and step["completed_at"], "Unconfirmed rollout time")
                    switches.append((timestamp(step["completed_at"]), number, attempt))
    require(switches, "No verified serving release in recent deployment history")
    switches.sort(reverse=True)
    when, number, attempt = switches[0]
    require(len(switches) == 1 or when > switches[1][0], "Ambiguous latest rollout")
    return serving_report(number, attempt)


def verify(report, source, active, jar):
    require(type(report["run"]) is int and type(report["attempt"]) is int
            and report["format"] == 2 and report["ready"] is True and report["profile"] == PROFILE
            and report["release"] == source.sha and report["run"] == source.run_id
            and report["attempt"] == source.attempt, "Wrong or incomplete CI attempt evidence")
    require(report["jar"] == hashlib.sha256(jar.read_bytes()).hexdigest(), "CI JAR digest mismatch")
    baseline = check_baseline(report["baseline"])
    require(baseline["release"] == active, "Serving release changed since CI; rebuild against current baseline")
    final = report["final"]
    require(valid_schema(final) and (final == baseline["schema"] or (
        final["version"] > baseline["schema"]["version"] and final["count"] > baseline["schema"]["count"])),
        "Unexpected upgrade result")
    return {"release": source.sha, "schema": final}


def main():
    if sys.argv[1] == "baseline":
        record = last_serving()
        Path(sys.argv[2]).write_text(json.dumps(record) + "\n")
        print(f"Last verified release {record['release']}, V{record['schema']['version']}")
    elif sys.argv[1] == "bind":
        source = SourceRun.from_event()
        directory = Path("deployment-artifact")
        jar, = directory.glob("QuizMaker-*.jar")
        evidence = directory / "flyway-upgrade.json"
        require(evidence.stat().st_size <= LIMIT, "Upgrade evidence too large")
        report = json.loads(evidence.read_bytes())
        serving = verify(report, source, os.environ["EXPECTED_ACTIVE_SHA"], jar)
        Path("deployment/flyway-upgrade.json").write_text(json.dumps(report))
        Path("serving.json").write_text(json.dumps(serving) + "\n")
        print(f"Verified JAR and upgrade evidence for {source.sha} through V{report['final']['version']}")
    else:
        raise GateError("Unknown release operation")


if __name__ == "__main__":
    try:
        main()
    except (GateError, ArtifactError) as exc:
        sys.exit(f"Flyway evidence rejected: {exc}")
    except (OSError, ValueError, KeyError, TypeError, zipfile.BadZipFile, subprocess.SubprocessError):
        sys.exit("Flyway evidence is missing, unreadable or malformed")
