#!/usr/bin/env python3
"""Carry the production Compose selection forward and verify the existing MySQL service."""

import json
from pathlib import Path
import re
import subprocess
import sys


MYSQL_IMAGE = "mysql:8.4.13@sha256:40cbe63f35f4ebcf8261d4bf3eceabce8a7d0043fef38b36315206a0c91a60ea"
AMD64_MANIFEST = "sha256:5f6879400661ce93f2d9080c9855cb8b3e2a65b1a509986abb21e78f44268b00"
DIGESTS = {MYSQL_IMAGE.split("@", 1)[1], AMD64_MANIFEST}
REPOSITORIES = ("mysql", "docker.io/library/mysql")
IMAGE_REFERENCES = {ref for repository in REPOSITORIES
                    for ref in (f"{repository}{MYSQL_IMAGE.removeprefix('mysql')}",
                                f"{repository}@{AMD64_MANIFEST}")}
REPO_DIGESTS = {f"{repository}@{digest}" for repository in REPOSITORIES for digest in DIGESTS}
DATA_DIRECTORY = "/var/lib/mysql"


class GuardError(Exception):
    """A deployment precondition failed before MySQL or backend startup."""


def docker(args, operation):
    result = subprocess.run(["docker", *args], capture_output=True, text=True, errors="replace")
    if result.returncode:
        # Compose output can contain resolved environment values, including secrets.
        raise GuardError(f"Docker could not {operation}")
    return result.stdout


def compose(env_file, args, operation):
    return docker(["compose", "--env-file", str(env_file), *args], operation)


def compose_file_selection(env_file):
    environment = compose(env_file, ["config", "--environment"], "read the Compose file selection")
    selections = [line.removeprefix("COMPOSE_FILE=") for line in environment.splitlines()
                  if line.startswith("COMPOSE_FILE=")]
    if len(selections) > 1:
        raise GuardError("The Compose file selection is ambiguous")
    return next(iter(selections), "")


def mysql_container(env_file):
    containers = compose(env_file, ["ps", "--all", "--quiet", "mysql"],
                         "find the existing MySQL service container").split()
    if len(containers) != 1 or not re.fullmatch(r"[0-9a-f]{12,64}", containers[0]):
        raise GuardError("Expected one existing MySQL service container; recover the database separately")
    return containers[0]


def configured_volume(env_file):
    config = json.loads(compose(env_file, ["config", "--format", "json"], "resolve the MySQL service"))
    service = config.get("services", {}).get("mysql", {})
    if service.get("image") not in IMAGE_REFERENCES:
        raise GuardError("Compose must select the approved MySQL 8.4.13 image")
    mounts = [mount for mount in service.get("volumes", []) if mount.get("target") == DATA_DIRECTORY]
    if len(mounts) != 1 or mounts[0].get("type") != "volume" or mounts[0].get("read_only", False):
        raise GuardError("Compose must configure one writable named MySQL data volume")
    volume = config.get("volumes", {}).get(mounts[0].get("source"), {})
    if volume.get("external") is not True or not volume.get("name"):
        raise GuardError("Compose must select the migrated external MySQL data volume")
    return volume["name"]


def verify(current_env, candidate_env):
    if current_env.samefile(candidate_env):
        raise GuardError("A separate candidate environment file is required")
    selection = compose_file_selection(current_env)
    if selection:
        with candidate_env.open("a", encoding="utf-8") as candidate:
            escaped = selection.replace("'", "\\'")
            candidate.write(f"\nCOMPOSE_FILE='{escaped}'\n")
        if compose_file_selection(candidate_env) != selection:
            raise GuardError("The candidate did not preserve the production Compose file selection")

    volume = configured_volume(candidate_env)
    container = mysql_container(current_env)
    if mysql_container(candidate_env) != container:
        raise GuardError("The candidate Compose configuration selects a different MySQL service container")
    current, = json.loads(docker(["inspect", "--type", "container", container],
                                 "inspect the existing MySQL container"))
    mounts = [mount for mount in current["Mounts"] if mount.get("Destination") == DATA_DIRECTORY]
    if (len(mounts) != 1 or mounts[0].get("Type") != "volume" or mounts[0].get("Name") != volume
            or mounts[0].get("RW") is not True):
        raise GuardError("The configured external volume differs from the existing MySQL data mount")
    image, = json.loads(docker(["image", "inspect", current["Image"]], "inspect the existing MySQL image"))
    if (image.get("Os") != "linux" or image.get("Architecture") != "amd64"
            or not REPO_DIGESTS.intersection(image.get("RepoDigests") or [])):
        raise GuardError("The existing container is not backed by the approved amd64 MySQL 8.4.13 image")
    status = current["State"]["Status"]
    if status not in {"running", "exited"}:
        raise GuardError("The verified MySQL container must be running or stopped normally")
    return container, status


def main():
    if len(sys.argv) != 3:
        print("Usage: verify_production_mysql.py CURRENT_ENV CANDIDATE_ENV", file=sys.stderr)
        return 1
    try:
        container, status = verify(Path(sys.argv[1]), Path(sys.argv[2]))
    except GuardError as error:
        print(f"MySQL deployment preflight failed: {error}", file=sys.stderr)
        return 1
    except (OSError, ValueError, KeyError, TypeError, AttributeError):
        print("MySQL deployment preflight failed: configuration or Docker metadata unavailable", file=sys.stderr)
        return 1
    print(container, status)
    return 0


if __name__ == "__main__":
    sys.exit(main())
