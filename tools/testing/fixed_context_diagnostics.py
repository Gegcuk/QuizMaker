#!/usr/bin/env python3
"""Run an opt-in fixed four-worker plan against an existing full verification inventory."""

import argparse
from collections import Counter
from concurrent.futures import ThreadPoolExecutor
from contextlib import contextmanager
import hashlib
import json
from pathlib import Path
import sys
from threading import Event, Thread
import time
import xml.etree.ElementTree as ET

import context_benchmark as benchmark

sys.path.insert(0, str(benchmark.ROOT / ".github/scripts"))
from ci_worker_progress import WorkerMonitor

WORKERS = 4
PROFILE = ["-Pcontext-forks", f"-Dcontext.workers={WORKERS}"]


def fixed_plan(classes, weights):
    if set(classes) != set(weights) or len(classes) != len(weights) or len(classes) < WORKERS:
        raise ValueError("Timing evidence must cover each pool class exactly once")
    shards = [[] for _ in range(WORKERS)]
    loads = [0] * WORKERS
    for name in sorted(classes, key=lambda value: (-weights[value], value)):
        index = min(range(WORKERS), key=lambda index: (loads[index], len(shards[index]), index))
        shards[index].append(name)
        loads[index] += weights[name]
    return [sorted(classes) for classes in shards]


def measured_weights(directory, classes):
    weights = Counter()
    for report in sorted(directory.rglob("TEST-*.xml")):
        suite = ET.parse(report).getroot()
        name = suite.attrib["name"].split("$", 1)[0]
        if name in classes:
            weights[name] += max(1, round(float(suite.attrib["time"]) * 1000))
    return weights


@contextmanager
def observe(progress, resources):
    stopped = Event()
    monitor = WorkerMonitor(progress, resources)

    def sample():
        while not stopped.wait(60):
            try:
                monitor.sample()
            except Exception:
                print("[ci-progress] unavailable", flush=True)

    thread = Thread(target=sample, name="ci-worker-progress", daemon=True)
    thread.start()
    try:
        yield
    finally:
        stopped.set()
        thread.join(timeout=1)


def run(output, baseline, image, port_base):
    previous = json.loads((baseline / "result.json").read_text())
    if previous["scope"] != "full" or any(previous["totals"][key] for key in ("failures", "errors", "skipped")):
        raise ValueError("Supply an earlier successful full verification as the baseline")
    data = benchmark.inventory()
    classes = sorted(set(data["contexts"] + data["database_companions"]) - set(data["exclusive_contexts"]))
    weights = measured_weights(baseline / "surefire-reports/context", set(classes))
    plan = fixed_plan(classes, weights)
    plan_hash = hashlib.sha256(json.dumps(plan, separators=(",", ":")).encode()).hexdigest()
    output.mkdir(parents=True, exist_ok=False)
    benchmark.write_json(output / "plan.json", {"workers": plan, "plan_sha256": plan_hash,
                         "estimated_ms": [sum(weights[name] for name in shard) for shard in plan]})

    source = benchmark.fingerprint()
    env = benchmark.safe_environment()
    env["TEST_MYSQL_PORT"] = str(port_base + 1)
    progress = output / "worker-progress"
    database = output / "database"
    common = [f"-Dquizmaker.tests.context-port-base={port_base}",
              f"-Dquizmaker.tests.progress.directory={progress}"]
    target = benchmark.ROOT / "target"
    started = time.monotonic()

    def run_worker(index, shard):
        includes = output / f"worker-{index}.txt"
        includes.write_text("\n".join(name.replace(".", "/") + ".java" for name in shard) + "\n")
        benchmark.maven(["-Pcontext-forks", "-Dcontext.workers=1", *common,
                         f"-Dcontext.worker.id={index}", f"-Dcontext.worker.port={port_base + index}",
                         f"-Dcontext.worker.reports={target / 'surefire-reports/context' / f'fixed-{index}'}",
                         f"-Dcontext.worker.temp=surefire-fixed-{index}", f"-Dcontext.includesFile={includes}",
                         "jacoco:prepare-agent@prepare-context-agent", "surefire:test@tests-context"],
                        output / f"worker-{index}/maven.log", env)

    with benchmark.databases(WORKERS, database, image, port_base), observe(progress, database / "resources.json"):
        print("Compiling once and running the ordinary fast lane", flush=True)
        benchmark.maven([*PROFILE, "clean", "process-test-classes", "surefire:test@tests-parallel"],
                        output / "fast/maven.log", env)
        print("Starting four fixed MySQL workers", flush=True)
        with ThreadPoolExecutor(max_workers=WORKERS) as executor:
            futures = [executor.submit(run_worker, index, shard) for index, shard in enumerate(plan, 1)]
            for future in futures:
                future.result()
        print("Running the exclusive lane, then merging and checking JaCoCo", flush=True)
        benchmark.maven([*PROFILE, *common, f"-Dcontext.exclusive.port={port_base + 1}",
                         "jacoco:prepare-agent@prepare-exclusive-context-agent",
                         "surefire:test@tests-context-exclusive", "jacoco:merge@merge-context-coverage",
                         "jacoco:report@report-context-coverage", "jacoco:check@check"],
                        output / "exclusive/maven.log", env)

    benchmark.check_coverage_log(output / "exclusive/maven.log")
    result = benchmark.check_evidence(WORKERS, "full")
    for index, expected in enumerate(plan, 1):
        assigned = (target / f"context-workers/worker-{index}.classes").read_text().splitlines()
        top_level = list(dict.fromkeys(name.split("$", 1)[0] for name in assigned))
        if top_level != expected:
            raise ValueError(f"Observed class order differs from fixed plan for worker {index}")
    if result["cases"] != previous["cases"] or result["totals"] != previous["totals"]:
        raise ValueError("The fixed run changed the executed cases or outcomes")
    if source != benchmark.fingerprint():
        raise ValueError("Source or configuration changed during the diagnostic run")
    result.update(commit=benchmark.command(["git", "rev-parse", "HEAD"], cwd=benchmark.ROOT),
                  source=source, plan_sha256=plan_hash, workers=WORKERS, scope="full",
                  total_seconds=round(time.monotonic() - started, 3),
                  missing_previously_covered_lines=sorted(set(previous["covered_lines"]) - set(result["covered_lines"])))
    benchmark.write_json(output / "result.json", result)
    print(json.dumps({key: result[key] for key in ("totals", "plan_sha256", "total_seconds")}), flush=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--baseline", required=True, type=Path, help="Earlier full verify evidence directory")
    parser.add_argument("--output", required=True, type=Path)
    parser.add_argument("--image", default="mysql:8.4")
    parser.add_argument("--port-base", type=int, default=34000, help="Workers use base+1 through base+4")
    args = parser.parse_args()
    if not 1024 <= args.port_base <= 65531:
        parser.error("port base must leave space for four valid test ports")
    run(args.output.resolve(), args.baseline.resolve(), args.image, args.port_base)


if __name__ == "__main__":
    main()
