"""Resolve the last actual rollout, then bind CI evidence to the exact downloaded JAR."""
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
    return (set(schema) == {"version", "count", "history"}
            and type(schema["version"]) is int and schema["version"] >= 238
            and type(schema["count"]) is int and 234 <= schema["count"] <= schema["version"]
            and re.fullmatch("[0-9a-f]{64}", schema["history"]))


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


def last_serving():
    # A successful workflow may be docs-only or superseded. Check the actual step
    # in the exact CD attempt. Never interpret the workflow revision as the deployed SHA.
    inventory = api("workflows/deploy-backend.yml/runs?branch=master&event=workflow_run&per_page=100")
    for run in sorted(inventory["workflow_runs"], key=lambda r: r["updated_at"], reverse=True):
        if run["status"] != "completed" or run["conclusion"] == "skipped":
            continue
        require(run["path"] == ".github/workflows/deploy-backend.yml" and run["event"] == "workflow_run"
                and run["head_branch"] == "master", "Unexpected deployment source")
        number, attempt = run["id"], run["run_attempt"]
        jobs = api(f"runs/{number}/attempts/{attempt}/jobs?per_page=100")
        require(jobs["total_count"] == len(jobs["jobs"]), "Incomplete deployment inventory")
        for job in jobs["jobs"]:
            if job["name"] != "deploy-backend":
                continue
            require(job["run_id"] == number and job["run_attempt"] == attempt, "Wrong deployment attempt")
            if any(s["name"] == "Roll out CI-verified backend" and s["conclusion"] == "success"
                   for s in job.get("steps", [])):
                return serving_report(number, attempt)
    raise GateError("No verified serving release in recent deployment history")


def verify(report, source, active, jar):
    require(type(report["run"]) is int and type(report["attempt"]) is int
            and report["format"] == 1 and report["ready"] is True and report["profile"] == PROFILE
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
