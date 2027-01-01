#!/usr/bin/env python3
"""Switch the managed Nginx route between two running backend releases."""

import json
import os
from pathlib import Path
import re
import shutil
import signal
import subprocess
import sys
import time
from uuid import uuid4

import release_storage as storage


PORTS = {8080: 18443, 18080: 18444}
PROXY = ("sudo", "-n", "/usr/local/sbin/quizmaker-nginx-rollout")
PUBLIC_HOST = "www.quizzence.com"
PUBLIC_URL = f"https://{PUBLIC_HOST}/actuator/health/liveness"
API_SUMMARY_PATH = "/api/v1/api-summary"
READINESS_URL = "http://127.0.0.1:8081/actuator/health/readiness"
SHA = storage.SHA
CONTAINER = storage.CONTAINER
IMAGE = storage.IMAGE
HEALTH_ATTEMPTS = 108
POLL_SECONDS = 5
PROBE_SECONDS = 15
READINESS_SECONDS = 10


class RolloutError(Exception):
    """A bounded, safe diagnostic for an unsuccessful deployment operation."""


class ConfigurationRestoreError(RolloutError):
    """The previous restart settings may be incomplete."""


class RolloutInterrupted(RolloutError):
    """An interruption must not be reported as a cleanup warning."""


def run(args, operation, *, timeout=30):
    try:
        result = subprocess.run(args, capture_output=True, text=True, errors="replace", timeout=timeout)
    except (OSError, subprocess.TimeoutExpired):
        raise RolloutError(operation) from None
    if result.returncode:
        raise RolloutError(operation)
    return result.stdout.strip()


def proxy(action, *args):
    return run([*PROXY, action, *map(str, args)], f"Nginx {action} did not complete")


def routed_port():
    value = proxy("port")
    if value not in {str(port) for port in PORTS}:
        raise RolloutError("Nginx did not report a managed backend port")
    return int(value)


def port_container(port):
    inventory = run(["docker", "ps", "--no-trunc", "--format", "{{.ID}} {{.Ports}}"],
                    "Could not inspect published backend ports")
    matches = []
    for line in inventory.splitlines():
        container, _, bindings = line.partition(" ")
        for binding in bindings.split(", "):
            if re.search(rf":{port}->", binding):
                if binding != f"127.0.0.1:{port}->8080/tcp" or not CONTAINER.fullmatch(container):
                    raise RolloutError("Unexpected binding on a managed backend port")
                matches.append(container)
    if len(matches) > 1:
        raise RolloutError("Multiple containers claim a managed backend port")
    return matches[0] if matches else None


def container_state(container):
    state = run(["docker", "container", "inspect", "--format",
                 "{{.Id}} {{.Image}} {{.Config.Image}} {{.State.Running}} "
                 "{{if .State.Health}}{{.State.Health.Status}}{{else}}missing{{end}}", container],
                "Could not inspect backend container identity and readiness").split()
    if len(state) != 5 or state[0] != container or not IMAGE.fullmatch(state[1]):
        raise RolloutError("Invalid backend container metadata")
    return state[1:]


def ready(container):
    return container_state(container)[2:] == ["true", "healthy"]


def enable_restart(container):
    # Compose starts a one-off service without the service's restart policy.
    run(["docker", "update", "--restart", "unless-stopped", container],
        "Could not enable the backend restart policy on the candidate")
    policy = run(["docker", "container", "inspect", "--format", "{{.HostConfig.RestartPolicy.Name}}", container],
                 "Could not verify the candidate restart policy")
    if policy != "unless-stopped":
        raise RolloutError("Candidate does not have the backend restart policy")


def wait_for_ready(container):
    for _ in range(HEALTH_ATTEMPTS):
        _, _, running, health = container_state(container)
        if running != "true" or health in {"missing", "unhealthy"}:
            break
        if health == "healthy":
            return
        time.sleep(POLL_SECONDS)
    else:
        raise RolloutError("Candidate private readiness timed out")
    raise RolloutError("Candidate did not pass private readiness")


def probe(port, *, private=False, api=False):
    marker = uuid4().hex
    args = ["curl", "--fail", "--silent", "--show-error", "--max-time", str(PROBE_SECONDS),
            "--max-filesize", "1024", "--noproxy", "*", "--header", f"X-QuizMaker-Rollout-Probe: {marker}",
            "--write-out", "\n%{http_code}"]
    if private:
        args += ["--connect-to", f"{PUBLIC_HOST}:443:127.0.0.1:{PORTS[port]}"]
    if api:
        args += ["--output", os.devnull, "--max-filesize", str(1024 * 1024)]
        url = f"https://{PUBLIC_HOST}{API_SUMMARY_PATH}"
        healthy = run([*args, url], "HTTPS API routing probe failed", timeout=PROBE_SECONDS + 1) == "200"
    else:
        body, _, status = run([*args, PUBLIC_URL], "HTTPS liveness request failed",
                              timeout=PROBE_SECONDS + 1).rpartition("\n")
        try:
            healthy = status == "200" and json.loads(body) == {"status": "UP"}
        except ValueError:
            healthy = False
    if not healthy:
        raise RolloutError("HTTPS probe returned an unexpected response")
    # The access log records the upstream after the response completes.
    until = time.monotonic() + PROBE_SECONDS
    while True:
        try:
            proxy("verify", marker, port)
            return
        except RolloutInterrupted:
            raise
        except RolloutError:
            if time.monotonic() >= until:
                raise RolloutError("HTTPS probe did not establish the expected upstream") from None
            time.sleep(0.2)


def current_workers():
    entries = proxy("workers").splitlines()
    if not entries or any(not re.fullmatch(r"[1-9][0-9]*:[0-9]+ (active|draining)", line) for line in entries):
        raise RolloutError("Could not establish a previous Nginx worker generation")
    return dict(line.split() for line in entries)


def switch(port, previous_workers, *, allow_unobserved=False):
    proxy("switch", port)
    if previous_workers is None:
        return False
    until = time.monotonic() + PROBE_SECONDS
    while time.monotonic() < until:
        try:
            workers = current_workers()
        except RolloutInterrupted:
            raise
        except RolloutError:
            if allow_unobserved:
                return False
            raise
        accepting = {worker for worker, status in workers.items() if status == "active"}
        if accepting and accepting.isdisjoint(previous_workers):
            return True
        time.sleep(0.2)
    raise RolloutError("Nginx did not confirm a new accepting worker generation")


def remove(container):
    run(["docker", "stop", container], "Could not stop the drained backend")
    run(["docker", "rm", container], "Could not remove the stopped backend")


def wait_for_drain(old_workers, live_port, live_container):
    stable_workers = None
    until = time.monotonic() + HEALTH_ATTEMPTS * POLL_SECONDS
    while time.monotonic() < until:
        verify_drain_backend(live_port, live_container)
        try:
            workers = current_workers()
        except RolloutInterrupted:
            raise
        except RolloutError:
            print("Nginx worker drain could not be confirmed. Backend retained for operator follow-up.", flush=True)
            return None
        # An independent reload may have created workers after the pre-switch census.
        if not old_workers.keys().isdisjoint(workers) or "draining" in workers.values():
            stable_workers = None
        elif workers == stable_workers:
            return workers
        else:
            stable_workers = workers
        time.sleep(min(POLL_SECONDS, max(0, until - time.monotonic())))
    print("Previous Nginx workers are still draining. Backend retained for operator follow-up.", flush=True)
    return None


def remove_if_drained(container, drained_workers):
    if drained_workers is None:
        return False
    try:
        # Recheck the worker generation after the final live probes before removing anything.
        if current_workers() == drained_workers:
            remove(container)
            return True
    except RolloutInterrupted:
        raise
    except RolloutError:
        pass
    print("Backend retirement could not be confirmed. Inspect the retired slot before reuse.", flush=True)
    return False


def has_ready_route(port, container):
    return routed_port() == port and port_container(port) == container and ready(container)


def verify_private_readiness(container, failure):
    # Docker may still report healthy until its scheduled readiness checks fail.
    status = run(["docker", "exec", container, "curl", "--fail", "--silent", "--show-error", "--noproxy", "*",
                  "--max-time", str(READINESS_SECONDS), "--output", "/dev/null", "--write-out", "%{http_code}",
                  READINESS_URL], failure, timeout=READINESS_SECONDS + 1)
    if status != "200":
        raise RolloutError(failure)


def verify_drain_backend(port, container):
    if not has_ready_route(port, container):
        raise RolloutError("Live backend identity or readiness changed during Nginx worker drain")
    verify_private_readiness(container, "Live backend readiness probe failed during Nginx worker drain")


def verify_route(port, container):
    if not has_ready_route(port, container):
        raise RolloutError("Configured route and ready backend do not agree")
    probe(port)
    probe(port, api=True)
    if not has_ready_route(port, container):
        raise RolloutError("Backend identity or readiness changed during the HTTPS probe")


def verify_route_after_reload(port, container):
    # Without a worker census, the first request may reach the old accepting generation.
    until = time.monotonic() + PROBE_SECONDS
    while True:
        try:
            verify_route(port, container)
            return
        except RolloutInterrupted:
            raise
        except RolloutError:
            if time.monotonic() >= until:
                raise
            time.sleep(0.2)


def verify_capacity():
    required = os.environ.get("CANDIDATE_MIN_AVAILABLE_MEMORY_MB", "768")
    if not re.fullmatch(r"[1-9][0-9]*", required):
        raise RolloutError("CANDIDATE_MIN_AVAILABLE_MEMORY_MB must be a positive integer")
    memory = Path("/proc/meminfo").read_text(encoding="ascii")
    available = re.search(r"^MemAvailable:\s+(\d+) kB$", memory, re.MULTILINE)
    if available is None:
        raise RolloutError("Cannot determine available host memory")
    available_mb = int(available[1]) // 1024
    if available_mb < int(required):
        raise RolloutError(f"Insufficient capacity while live stays online ({available_mb} MiB available, {required} MiB required)")


def storage_preview(verified, port, container):
    serving = container_state(container)[:2]
    if serving[0] != verified.active.image:
        raise storage.StorageError("The serving image disagrees with the verified storage record")
    report = storage.preview(verified, serving[1], run)
    if not has_ready_route(port, container) or container_state(container)[:2] != serving:
        raise storage.StorageError("The serving image changed during preview")
    print(f"Backend release storage preview: {json.dumps(report, sort_keys=True)}", flush=True)


def record_storage(previous, active, port, container, retired):
    try:
        verified = storage.record_verified(storage.STATE_FILE, previous, active)
        if retired:
            storage_preview(verified, port, container)
        else:
            print("Backend release storage preview skipped: previous backend retirement is unconfirmed.",
                  flush=True)
    except RolloutInterrupted:
        raise
    except (RolloutError, storage.StorageError) as warning:
        print(f"Backend release storage preview skipped: {warning}.", flush=True)
    except OSError:
        print("Backend release storage preview skipped: could not save verified release identities.", flush=True)


def publish_release_alias(active):
    # The installed Compose file already points at the verified build, so alias failures
    # cannot change what restarting the service would run.
    try:
        aliases = set(run(["docker", "image", "ls", "--quiet", "--no-trunc", active.tag],
                          "Could not read the release alias").splitlines())
        if aliases == {active.image}:
            return
        if aliases:
            if len(aliases) != 1 or not IMAGE.fullmatch(next(iter(aliases))):
                raise RolloutError("Could not determine the image previously held by the release alias")
            displaced, = aliases
            run(["docker", "tag", displaced, storage.retained_tag(active.revision, displaced)],
                "Could not retain the previous build of this revision")
        run(["docker", "tag", active.image, active.tag], "Could not publish the verified release alias")
    except RolloutInterrupted:
        raise
    except RolloutError as warning:
        print(f"Backend release alias update warning: {warning}.", flush=True)


def rollout(release, expected_active, deployment_id, compose, publish_configuration, check_schema):
    proxy("check")
    previous_port = routed_port()
    previous = port_container(previous_port)
    if previous is None:
        raise RolloutError("No backend serves the managed route. Recover the existing release first.")
    active_probe = Path(__file__).with_name("read_active_backend_release.sh")
    observed = run(["bash", str(active_probe)], "Could not revalidate release order on the deployment host")
    if observed != f"QUIZMAKER_ACTIVE_RELEASE={expected_active}":
        raise RolloutError("The active release changed after release-order verification")
    verify_route(previous_port, previous)
    previous_image, *_ = container_state(previous)
    next_port, = PORTS.keys() - {previous_port}
    if port_container(next_port) is not None:
        raise RolloutError("The inactive slot is occupied. Confirm drain and recover the slot first.")
    verify_capacity()
    candidate_ref = storage.build_tag(release, deployment_id)
    loaded = run(["docker", "image", "inspect", "--format",
                  '{{.Id}} {{index .Config.Labels "org.opencontainers.image.revision"}}', candidate_ref],
                 "Could not verify the loaded deployment build").split()
    if len(loaded) != 2 or not IMAGE.fullmatch(loaded[0]) or loaded[1] != release:
        raise RolloutError("Loaded build does not match the verified CI release")
    active = storage.Release(release, loaded[0])
    check_schema(active.image, after=False)
    run([*compose, "run", "--rm", "--no-deps", "quizmaker-backend", "--config-preflight"],
        "Candidate configuration preflight failed", timeout=90)

    candidate = run([*compose, "run", "-d", "--no-deps",
                     "--name", f"quizmaker-backend-candidate-{deployment_id}",
                     "--publish", f"127.0.0.1:{next_port}:8080", "quizmaker-backend"],
                    "Could not start the candidate while preserving the live route", timeout=90)
    if not CONTAINER.fullmatch(candidate):
        raise RolloutError("Could not confirm the candidate container ID. Inspect the inactive slot before retry.")

    switching = False
    restore_configuration = None
    try:
        try:
            wait_for_ready(candidate)
        except RolloutInterrupted:
            raise
        except RolloutError as error:
            from flyway_schema import diagnosis
            try:
                output = subprocess.run(["docker", "logs", "--tail", "400", candidate], capture_output=True,
                                        text=True, errors="replace", timeout=10)
                detail = diagnosis(output.stdout + output.stderr)
            except (OSError, subprocess.TimeoutExpired):
                detail = "diagnosis unavailable"
            raise RolloutError(f"{error} ({detail})") from None
        check_schema(active.image, after=True)
        image, image_ref, *_ = container_state(candidate)
        if image != active.image or image_ref != candidate_ref or port_container(next_port) != candidate:
            raise RolloutError("Candidate does not match the verified CI release and port")
        probe(next_port, private=True)
        enable_restart(candidate)
        verify_route(previous_port, previous)
        old_workers = current_workers()
        if release != expected_active:
            run(["docker", "tag", previous_image, active.rollback_tag],
                "Could not record the previous backend image for rollback")
        if port_container(next_port) != candidate or not ready(candidate):
            raise RolloutError("Candidate identity or readiness changed before switching")
        verify_private_readiness(candidate, "The candidate did not pass private readiness before switching")
        print(f"Candidate verified. Switching from {expected_active} to {release}.", flush=True)
        switching = True
        switch(next_port, old_workers)
        verify_route(next_port, candidate)
        restore_configuration = publish_configuration()
        drained_workers = wait_for_drain(old_workers, next_port, candidate)
        verify_route(next_port, candidate)
        verify_private_readiness(candidate, "The candidate did not pass final private readiness")
    except RolloutError as failure:
        if not switching:
            try:
                if routed_port() == previous_port:
                    remove(candidate)
            except RolloutError:
                print("Candidate cleanup could not be confirmed. Inspect the inactive slot before retry.", flush=True)
            raise
        configuration_recovered = not isinstance(failure, ConfigurationRestoreError)
        if restore_configuration is not None:
            try:
                restore_configuration()
            except ConfigurationRestoreError:
                configuration_recovered = False
        try:
            try:
                candidate_workers = current_workers()
            except RolloutInterrupted:
                raise
            except RolloutError:
                candidate_workers = None
            if port_container(previous_port) != previous or not ready(previous):
                raise RolloutError("The previous backend cannot be verified for rollback")
            verify_private_readiness(previous, "The previous backend did not pass private readiness for rollback")
            generation_confirmed = switch(previous_port, candidate_workers, allow_unobserved=True)
            if generation_confirmed:
                verify_route(previous_port, previous)
            else:
                print("Nginx worker drain could not be confirmed. Both backends retained for operator follow-up.",
                      flush=True)
                verify_route_after_reload(previous_port, previous)
            if not configuration_recovered:
                raise RolloutError("Previous restart settings could not be restored")
            drained_workers = (wait_for_drain(candidate_workers, previous_port, previous)
                               if generation_confirmed else None)
            verify_route(previous_port, previous)
            verify_private_readiness(previous, "The restored backend did not pass final private readiness")
        except RolloutError as rollback_failure:
            raise RolloutError(f"Rollback could not be verified: {rollback_failure}. "
                               "Both backends retained for operator recovery.") from None
        print(f"Rollback verified. Public HTTPS is serving {expected_active}.", flush=True)
        remove_if_drained(candidate, drained_workers)
        raise

    print(f"Public HTTPS verified for CI release {release} on the original candidate.", flush=True)
    retired = remove_if_drained(previous, drained_workers)
    publish_release_alias(active)
    record_storage(storage.Release(expected_active, previous_image), active, next_port, candidate, retired)


def interrupted(_signum, _frame):
    raise RolloutInterrupted("Backend rollout interrupted")


def install(staged_compose, staged_env):
    # Replace only after the candidate has served the external probe. Keep the active files
    # recoverable if the second replacement or the SSH call is interrupted.
    live = (Path("docker-compose.yml"), Path(".env"))
    backups = tuple(staged_compose.parent / f"previous-{path.name.lstrip('.')}" for path in live)
    try:
        for original, backup in zip(live, backups):
            shutil.copyfile(original, backup)
            backup.chmod(0o600)
    except OSError:
        raise RolloutError("Could not preserve the previous Compose settings") from None

    def restore():
        try:
            for backup, original in zip(backups, live):
                backup.replace(original)
        except OSError:
            raise ConfigurationRestoreError("Could not restore the previous Compose settings") from None

    try:
        staged_compose.replace(live[0])
        staged_env.replace(live[1])
    except (OSError, RolloutError):
        restore()
        raise RolloutError("Could not install the verified Compose settings") from None
    return restore


def main():
    if sys.argv[1:] == ["--preview-storage"]:
        port = routed_port()
        container = port_container(port)
        if container is None:
            raise RolloutError("No backend serves the managed route")
        verify_route(port, container)
        verify_private_readiness(container, "The serving backend did not pass private readiness")
        storage_preview(storage.read_verified(storage.STATE_FILE), port, container)
        return

    from verify_production_mysql import GuardError, candidate_compose_options, compose_file_settings

    release = os.environ.get("RELEASE_SHA", "")
    expected_active = os.environ.get("EXPECTED_ACTIVE_SHA", "")
    deployment_id = os.environ.get("DEPLOYMENT_ID", "")
    if (not SHA.fullmatch(release) or not SHA.fullmatch(expected_active)
            or not re.fullmatch(r"[0-9]+-[0-9]+", deployment_id) or len(sys.argv) != 3):
        raise RolloutError("Invalid release, deployment identity or verified previous release")
    staged_env, mysql = Path(sys.argv[1]), sys.argv[2]
    staged_compose = Path(__file__).with_name("docker-compose.yml")
    try:
        options = candidate_compose_options(Path.cwd(), staged_compose, compose_file_settings(Path(".env")))
    except GuardError:
        raise RolloutError("Could not resolve the verified candidate Compose settings") from None
    compose = ["docker", "compose", "--env-file", str(staged_env), *options]
    selected = run([*compose, "ps", "--all", "--quiet", "mysql"], "Could not verify the existing MySQL service")
    if not CONTAINER.fullmatch(mysql) or selected != mysql:
        raise RolloutError("Candidate Compose settings no longer select the verified MySQL instance")
    signal.signal(signal.SIGTERM, interrupted)
    signal.signal(signal.SIGHUP, interrupted)
    signal.signal(signal.SIGINT, interrupted)
    from flyway_schema import GateError, check_datasource, snapshot, verify_stage

    def check_schema(image, *, after):
        try:
            report = json.loads(Path(__file__).with_name("flyway-upgrade.json").read_bytes())
            if not after:
                config = run([*compose, "config", "--format", "json"], "Cannot resolve migration identity")
                environment = run(["docker", "inspect", "--format", "{{json .Config.Env}}", mysql],
                                  "Cannot check MySQL identity")
                check_datasource(json.loads(config), json.loads(environment))
                digest = run(["docker", "run", "--rm", "--network", "none", "--no-healthcheck",
                              "--entrypoint", "sha256sum", image, "/app/app.jar"],
                             "Cannot verify image JAR digest")
                if digest.split() != [report["jar"], "/app/app.jar"]:
                    raise RolloutError("Loaded JAR differs from the CI upgrade candidate")
            observed = snapshot(mysql, installed=True)
            verify_stage(report, release, expected_active, observed, after=after)
            print(f"Verified {'final' if after else 'serving'} physical schema and Flyway history V{observed['version']}", flush=True)
        except GateError as exc:
            raise RolloutError(f"Flyway release gate: {exc}") from None
        except (OSError, ValueError, TypeError, KeyError, subprocess.SubprocessError):
            raise RolloutError("Flyway evidence or MySQL observation unavailable") from None

    rollout(release, expected_active, deployment_id, compose, lambda: install(staged_compose, staged_env),
            check_schema)


if __name__ == "__main__":
    try:
        main()
    except RolloutError as failure:
        sys.exit(f"Backend rollout failed: {failure}")
    except storage.StorageError as failure:
        sys.exit(f"Backend release storage preview skipped: {failure}")
    except (OSError, ValueError):
        sys.exit("Backend rollout failed: local deployment evidence is unavailable")
