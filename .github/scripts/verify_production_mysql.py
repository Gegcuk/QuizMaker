#!/usr/bin/env python3
"""Carry the production Compose selection forward and verify the existing MySQL service."""

import json
import os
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
COMPOSE_SETTINGS = ("COMPOSE_FILE", "COMPOSE_PATH_SEPARATOR")
BASE_FILES = ("compose.yaml", "compose.yml", "docker-compose.yml", "docker-compose.yaml")
OVERRIDE_FILES = ("compose.override.yml", "compose.override.yaml", "docker-compose.override.yml",
                  "docker-compose.override.yaml")


class GuardError(Exception):
    """A deployment precondition failed before MySQL or backend startup."""


def docker(args, operation):
    result = subprocess.run(["docker", *args], capture_output=True, text=True, errors="replace")
    if result.returncode:
        # Compose output can contain resolved environment values, including secrets.
        raise GuardError(f"Docker could not {operation}")
    return result.stdout


def compose(env_file, args, operation, options=()):
    return docker(["compose", "--env-file", str(env_file), *options, *args], operation)


def compose_file_settings(env_file, options=()):
    environment = compose(env_file, ["config", "--environment"], "read the Compose file selection", options)
    settings = {}
    for line in environment.splitlines():
        key, _, value = line.partition("=")
        if key in COMPOSE_SETTINGS:
            if key in settings:
                raise GuardError("The Compose file selection is ambiguous")
            settings[key] = value
    return settings


def candidate_compose_options(project_dir, staged_compose, settings):
    installed_compose = project_dir / "docker-compose.yml"
    selection = settings.get("COMPOSE_FILE")
    if selection:
        files = selection.split(settings.get("COMPOSE_PATH_SEPARATOR", os.pathsep))
    else:
        # Follow Compose's default base and override precedence in the production directory.
        base = next((name for name in BASE_FILES if (project_dir / name).is_file()), None)
        override = next((name for name in OVERRIDE_FILES if (project_dir / name).is_file()), None)
        files = [name for name in (base, override) if name]
    if not files or Path(os.path.abspath(project_dir / files[0])) != installed_compose:
        raise GuardError("The installed docker-compose.yml must be the first production Compose file")
    if staged_compose.samefile(installed_compose):
        raise GuardError("A separate candidate Compose file is required")
    if any((project_dir / override).resolve() == installed_compose.resolve() for override in files[1:]):
        raise GuardError("The installed docker-compose.yml appears more than once in the Compose selection")

    options = ["--project-directory", str(project_dir), "-f", str(staged_compose.resolve())]
    for override in files[1:]:
        options.extend(["-f", override])
    return options


def mysql_container(env_file, options=()):
    containers = compose(env_file, ["ps", "--all", "--quiet", "mysql"],
                         "find the existing MySQL service container", options).split()
    if len(containers) != 1 or not re.fullmatch(r"[0-9a-f]{12,64}", containers[0]):
        raise GuardError("Expected one existing MySQL service container; recover the database separately")
    return containers[0]


def configured_volume(env_file, options):
    config = json.loads(compose(env_file, ["config", "--format", "json"], "resolve the MySQL service", options))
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


def verify(current_env, candidate_env, staged_compose):
    if current_env.samefile(candidate_env):
        raise GuardError("A separate candidate environment file is required")
    settings = compose_file_settings(current_env)
    options = candidate_compose_options(current_env.parent.resolve(), staged_compose, settings)
    if settings:
        with candidate_env.open("a", encoding="utf-8") as candidate:
            for key, value in settings.items():
                escaped = value.replace("'", "\\'")
                candidate.write(f"\n{key}='{escaped}'\n")
        if compose_file_settings(candidate_env, options) != settings:
            raise GuardError("The candidate did not preserve the production Compose file selection")

    volume = configured_volume(candidate_env, options)
    container = mysql_container(current_env)
    if mysql_container(candidate_env, options) != container:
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
    state = current["State"]
    status = state.get("Status")
    if status == "running":
        if (state.get("Health") or {}).get("Status") != "healthy":
            raise GuardError("The running MySQL container must be healthy")
    elif status == "exited":
        exit_code = state.get("ExitCode")
        if (type(exit_code) is not int or exit_code != 0
                or state.get("OOMKilled") is not False or state.get("Error") != ""):
            raise GuardError("The MySQL container did not stop cleanly; recover the database separately")
    else:
        raise GuardError("The verified MySQL container must be healthy or stopped normally")
    return container, status


def main():
    if len(sys.argv) != 4:
        print("Usage: verify_production_mysql.py CURRENT_ENV CANDIDATE_ENV STAGED_COMPOSE", file=sys.stderr)
        return 1
    try:
        container, status = verify(Path(sys.argv[1]), Path(sys.argv[2]), Path(sys.argv[3]))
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
