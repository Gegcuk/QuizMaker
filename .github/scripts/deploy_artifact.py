"""Verify a backend CI attempt and identify or clean up its transport artifact."""

import argparse
from dataclasses import dataclass
import json
import os
from pathlib import Path
import re
import subprocess


class ArtifactError(Exception):
    """A failure that can be reported without including GitHub response bodies."""


def valid_id(value):
    # GitHub's download action reads numeric IDs in JavaScript.
    return type(value) is int and 0 < value <= 2**53 - 1


@dataclass(frozen=True)
class SourceRun:
    repository: str
    repository_id: int
    run_id: int
    attempt: int
    sha: str

    @classmethod
    def from_event(cls):
        try:
            event = json.loads(Path(os.environ["GITHUB_EVENT_PATH"]).read_text(encoding="utf-8"))
            run = event["workflow_run"]
            repository = os.environ["GITHUB_REPOSITORY"]
            repository_id = event["repository"]["id"]
            if (event["repository"]["full_name"] == repository
                    and valid_id(repository_id)
                    and run["repository"]["id"] == run["head_repository"]["id"] == repository_id
                    and run["event"] == "push" and run["head_branch"] == "master"
                    and run["status"] == "completed" and run["conclusion"] == "success"
                    and valid_id(run["id"]) and valid_id(run["run_attempt"])
                    and re.fullmatch(r"[0-9a-f]{40}", run["head_sha"])):
                return cls(repository, repository_id, run["id"], run["run_attempt"], run["head_sha"])
        except (KeyError, OSError, TypeError, ValueError):
            pass
        raise ArtifactError("Could not verify the triggering CI run and attempt.")

    @property
    def artifact_name(self):
        return f"quizmaker-backend-jar-{self.run_id}-{self.attempt}-{self.sha}"

    def verify_artifact(self, artifact):
        expected_run = {
            "id": self.run_id,
            "repository_id": self.repository_id,
            "head_repository_id": self.repository_id,
            "head_branch": "master",
            "head_sha": self.sha,
        }
        metadata = artifact.get("workflow_run")
        if (artifact.get("name") != self.artifact_name or not isinstance(metadata, dict)
                or any(metadata.get(key) != value for key, value in expected_run.items())):
            raise ArtifactError("Artifact metadata does not match the triggering CI attempt.")

    def artifacts(self, *, name=None):
        endpoint = f"/repos/{self.repository}/actions/runs/{self.run_id}/artifacts?per_page=100"
        if name is not None:
            endpoint += f"&name={name}"
        return github_inventory(endpoint, "artifacts")


def github_inventory(endpoint, collection):
    response = github_api("--paginate", "--slurp", endpoint)
    if response.returncode:
        raise ArtifactError(f"Could not list {collection} for the triggering CI run.")
    try:
        pages = json.loads(response.stdout)
        if not isinstance(pages, list) or not pages:
            raise ValueError
        total_count = pages[0]["total_count"]
        if type(total_count) is not int or total_count < 0:
            raise ValueError
        inventory = {}
        for page in pages:
            page_count = page["total_count"]
            entries = page[collection]
            if type(page_count) is not int or page_count != total_count or not isinstance(entries, list):
                raise ValueError
            for entry in entries:
                entry_id = entry["id"]
                if not valid_id(entry_id) or entry_id in inventory:
                    raise ValueError
                inventory[entry_id] = entry
        if len(inventory) != total_count:
            raise ValueError
        return inventory
    except (KeyError, TypeError, ValueError):
        raise ArtifactError(f"GitHub returned an incomplete or inconsistent inventory of CI {collection}.") from None


def github_api(*arguments):
    try:
        return subprocess.run(["gh", "api", *arguments], capture_output=True, text=True, timeout=30)
    except (OSError, subprocess.TimeoutExpired, UnicodeError):
        raise ArtifactError("GitHub Actions API did not return a confirmed response.") from None


def verified_job(source, jobs, name):
    matches = [job for job in jobs if job.get("name") == name]
    if len(matches) != 1:
        raise ArtifactError(f"Expected exactly one {name} job from the triggering CI attempt.")
    job, = matches
    if (not valid_id(job.get("run_id")) or job["run_id"] != source.run_id
            or not valid_id(job.get("run_attempt")) or job["run_attempt"] != source.attempt
            or job.get("head_sha") != source.sha or job.get("status") != "completed"):
        raise ArtifactError(f"The {name} job does not match the completed CI attempt.")
    return job


def deployment_decision(source):
    jobs_endpoint = (f"/repos/{source.repository}/actions/runs/{source.run_id}"
                     f"/attempts/{source.attempt}/jobs?per_page=100")
    jobs = github_inventory(jobs_endpoint, "jobs").values()
    build = verified_job(source, jobs, "build-and-test")
    if build.get("conclusion") == "success":
        return "build-verified"
    if build.get("conclusion") != "skipped":
        raise ArtifactError("The triggering CI attempt did not complete a qualifying build.")

    classifier = verified_job(source, jobs, "classify-changes")
    steps = classifier.get("steps")
    if classifier.get("conclusion") == "success" and isinstance(steps, list):
        markers = [step for step in steps if isinstance(step, dict)
                   and step.get("name") == "Confirm documentation-only change"]
        if len(markers) == 1 and markers[0].get("status") == "completed" and markers[0].get("conclusion") == "success":
            return "documentation-only"
    raise ArtifactError("The triggering CI attempt skipped build-and-test without a confirmed documentation-only diff.")


def parse_active_release(ssh_output):
    prefix = "QUIZMAKER_ACTIVE_RELEASE="
    observations = [line.removeprefix(prefix) for line in ssh_output.splitlines() if line.startswith(prefix)]
    if len(observations) != 1:
        raise ArtifactError("Expected one active backend observation from the deployment host.")
    active, = observations
    if active != "none" and not re.fullmatch(r"[0-9a-f]{40}", active):
        raise ArtifactError("The deployment host did not report a valid active backend SHA.")
    return active


def release_order(source, active):
    if active == "none":
        print("No running backend was found on the deployment host.")
        return "deploy"

    try:
        bases = subprocess.run(["git", "merge-base", "--all", source.sha, active],
                               capture_output=True, text=True, timeout=30, check=True).stdout.splitlines()
    except (OSError, subprocess.SubprocessError, UnicodeError):
        raise ArtifactError("Could not verify ancestry between the candidate and running backend.") from None
    if bases == [active]:
        print(f"Candidate {source.sha} can deploy with {active} active.")
        return "deploy"
    if bases == [source.sha]:
        print(f"Candidate {source.sha} was superseded by active release {active}.")
        return "superseded"
    raise ArtifactError("The candidate and running backend are not on the same release lineage.")


def select_artifact(source):
    matches = [artifact for artifact in source.artifacts(name=source.artifact_name).values()
               if artifact.get("name") == source.artifact_name]
    if len(matches) != 1 or matches[0].get("expired") is not False:
        raise ArtifactError("Expected one unexpired backend artifact from the triggering CI attempt.")
    artifact, = matches
    source.verify_artifact(artifact)
    return artifact["id"]


def cleanup_artifact(source, artifact_id):
    # Confirm absence against the complete inventory for the source run.
    artifact = source.artifacts().get(artifact_id)
    if artifact is None:
        return "already absent"
    source.verify_artifact(artifact)
    endpoint = f"/repos/{source.repository}/actions/artifacts/{artifact_id}"
    response = github_api("--include", "--method", "DELETE", endpoint)
    status_line = response.stdout.partition("\n")[0]
    status = re.match(r"HTTP/\S+ (\d{3})(?:\s|$)", status_line)
    if response.returncode == 0 and status and status[1] == "204":
        return "deleted"
    if status and status[1] == "404" and artifact_id not in source.artifacts():
        return "already absent"
    code = f" (HTTP {status[1]})" if status else ""
    raise ArtifactError(f"Could not confirm deletion of the consumed artifact{code}.")


def write_output(name, value):
    with Path(os.environ["GITHUB_OUTPUT"]).open("a", encoding="utf-8") as output:
        output.write(f"{name}={value}\n")


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("operation", choices=("eligibility", "order", "select", "cleanup"))
    operation = parser.parse_args(argv).operation
    try:
        source = SourceRun.from_event()
        if operation == "eligibility":
            decision = deployment_decision(source)
            print(f"Source CI run {source.run_id}, attempt {source.attempt}, SHA {source.sha}: {decision}")
            write_output("decision", decision)
        elif operation == "order":
            active = parse_active_release(os.environ.get("ACTIVE_RELEASE_OBSERVATION", ""))
            decision = release_order(source, active)
            write_output("decision", decision)
            if decision == "deploy":
                write_output("active_sha", active)
        elif operation == "select":
            write_output("artifact_id", select_artifact(source))
        else:
            consumed_id = os.environ.get("CONSUMED_ARTIFACT_ID", "")
            if not re.fullmatch(r"[1-9][0-9]{0,15}", consumed_id) or not valid_id(int(consumed_id)):
                raise ArtifactError("No verified consumed artifact ID was supplied for cleanup.")
            write_output("outcome", cleanup_artifact(source, int(consumed_id)))
    except ArtifactError as error:
        if operation != "cleanup":
            print(f"::error::{error}")
            return 1
        print(f"::warning::{error}")
        write_output("outcome", "warning")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
