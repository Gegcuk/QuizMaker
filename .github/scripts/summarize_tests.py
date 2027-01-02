"""Summarize one Maven invocation; diagnostics never determine build success."""

import argparse
from pathlib import Path
import re


LANES = ("tests-parallel", "tests-db-serial", "tests-context", "tests-context-exclusive")
ANSI = re.compile(r"\x1b\[[0-?]*[ -/]*[@-~]")
MESSAGE = re.compile(r"^\s*(\d+)\s+\[(?:INFO|WARNING|WARN|ERROR)\]\s+(.*)$")
PLUGIN = re.compile(r"^--- .* \(([^)]+)\) @ .* ---$")
COUNTS = r"Tests run: (\d+), Failures: (\d+), Errors: (\d+), Skipped: (\d+)"
TOTAL = re.compile(COUNTS + r"\s*$")
SUITE = re.compile(COUNTS + r", Time elapsed: ([\d.,]+) s.*? -- in ([A-Za-z0-9_.$]{1,240})\s*$")
PHASES = re.compile(r"\[test-phases\] (uk\.gegc\.quizmaker\.[A-Za-z0-9_.$]{1,220})"
                    r" (\d{1,6}) (\d{1,10}) (\d{1,10}) (\d{1,10}) (\d{1,10})")
EXAM_STEPS = ("bank", "answer", "navigation", "submission", "grading", "capture", "restore")
EXAM = re.compile(r"\[exam-steps\] (uk\.gegc\.quizmaker\.[A-Za-z0-9_.$]{1,220}) ([0-9]{1,6})"
                  r"((?: [a-z]{1,12}=[0-9]{1,7}/[0-9]{1,10}){1,7})")
WORKER = r" ([0-9]{1,10}) (uk\.gegc\.quizmaker\.[A-Za-z0-9_.$]{1,220})"
MYSQL_BEGIN = re.compile(r"\[mysql-begin\]" + WORKER)
MYSQL_END = re.compile(r"\[mysql-end\]" + WORKER + r"( unavailable|(?: [0-9]{1,18}){7})")
MIGRATIONS = re.compile(r"^.{1,48} INFO +([0-9]{1,10}) --- .{1,160}DbMigrate +: Successfully applied "
                        r"([0-9]{1,6}) migrations? to schema .{1,200}\(execution time ([0-9]{2,5}):([0-5][0-9]\.[0-9]{3})s\)$")


def exam_cells(fields):
    cells = {}
    for field in fields.split():
        name, values = field.split("=")
        count, millis = map(int, values.split("/"))
        if name not in EXAM_STEPS or name in cells or not count:
            return None
        cells[name] = f"{count} / {millis / 1000:.3f}"
    return " | ".join(cells.get(name, "—") for name in EXAM_STEPS)


def summarize(lines):
    lanes, suites, phases, exams = {}, [], {}, {}
    windows, mysql = {}, {}
    active, last_ms, outcome = None, 0, "not recorded"
    for line in lines:
        line = ANSI.sub("", line).strip()
        if active in ("tests-context", "tests-context-exclusive"):
            if begin := MYSQL_BEGIN.fullmatch(line):
                windows[begin[1]] = (begin[2], 0, 0.0)
                continue
            if end := MYSQL_END.fullmatch(line):
                window = windows.pop(end[1], None)
                if window and window[0] == end[2] and end[3] != " unavailable":
                    questions, transactions, rollbacks, connections, ddl, written, wait = map(int, end[3].split())
                    migrated = f"{window[1]} / {window[2]:.3f}" if window[1] else "—"
                    mysql[active, end[2]] = (f"{questions} | {transactions} | {rollbacks} | {connections} | "
                                              f"{ddl} | {written / 1_000_000:.2f} | {wait / 1000:.3f} | {migrated}")
                continue
            if windows and "Successfully applied" in line and (migration := MIGRATIONS.fullmatch(line)):
                pid = migration[1]
                if pid in windows:
                    name, count, elapsed = windows[pid]
                    windows[pid] = (name, count + int(migration[2]), elapsed + int(migration[3]) * 60 + float(migration[4]))
                continue
        phase = PHASES.fullmatch(line)
        if phase and active:
            phases[active, phase[1]] = tuple(map(int, phase.groups()[1:]))
            continue
        exam = EXAM.fullmatch(line)
        if exam and active:
            cells = exam_cells(exam[3])
            if cells:
                exams[active, exam[1], int(exam[2])] = cells
            continue
        match = MESSAGE.match(line)
        if not match:
            continue
        last_ms, message = int(match[1]), match[2].strip()
        plugin = PLUGIN.match(message)
        finished = message in ("BUILD SUCCESS", "BUILD FAILURE")
        if plugin or finished:
            windows.clear()
            if active is not None:
                lanes[active]["end"] = last_ms
                active = None
            if finished:
                outcome = message.removeprefix("BUILD ")
            elif plugin[1] in LANES:
                active = plugin[1]
                lanes[active] = {"start": last_ms, "end": None, "counts": None}
            continue
        if active is None:
            continue
        total, suite = TOTAL.fullmatch(message), SUITE.fullmatch(message)
        if total:
            lanes[active]["counts"] = tuple(map(int, total.groups()))
        elif suite:
            suites.append((float(suite[5].replace(",", "")), suite[6], active))

    output = [
        "### Maven test timings", "",
        f"Maven result recorded in log: **{outcome}**.",
        "Diagnostic only; the Maven exit code remains authoritative.", "",
        "| Execution | Elapsed, s | Tests | Failures | Errors | Skipped | Report |",
        "|---|---:|---:|---:|---:|---:|---|",
    ]
    for name in LANES:
        lane = lanes.get(name)
        if lane is None:
            output.append(f"| {name} | — | — | — | — | — | not observed |")
            continue
        end = lane["end"] if lane["end"] is not None else last_ms
        elapsed = max(0, end - lane["start"]) / 1000
        duration = f"{elapsed:.3f}" if lane["end"] is not None else f">= {elapsed:.3f}"
        counts = " | ".join(map(str, lane["counts"])) if lane["counts"] is not None else "— | — | — | —"
        status = "reported" if lane["end"] is not None and lane["counts"] is not None else "partial"
        output.append(f"| {name} | {duration} | {counts} | {status} |")

    output += ["", "### Slowest Surefire classes/containers", "",
               "| Class/container | Execution | Reported time, s |", "|---|---|---:|"]
    ranked = sorted(suites, key=lambda item: (-item[0], item[1]))
    for seconds, name, lane in ranked[:20]:
        output.append(f"| {name} | {lane} | {seconds:.3f} |")
    if not suites:
        output.append("| No class timing records found | — | — |")
    measured = [(name, lane, phases[lane, name]) for _, name, lane in ranked if (lane, name) in phases]
    breakdown = []
    if measured:
        output += ["", "### Database test phases", "",
                   "| Class | Cases | Setup, s | Body, s | Cleanup, s | Of body spent building fixtures, s |",
                   "|---|---:|---:|---:|---:|---:|"]
        for name, lane, (count, setup, body, cleanup, fixtures) in measured[:20]:
            output.append(f"| {name} | {count} | {setup / 1000:.3f} | {body / 1000:.3f} | "
                          f"{cleanup / 1000:.3f} | {fixtures / 1000:.3f} |")
            cells = exams.get((lane, name, count))
            if cells:
                breakdown.append(f"| {name} | {count} | {cells} |")
        output += ["", "Only complete method windows in instrumented suites are shown. Class startup and",
                   "shutdown are excluded. Fixture time measures selected builders within the test body."]
    if breakdown:
        output += ["", "### Formal exam operations", "",
                   "| Class | Cases | " + " | ".join(step.title() for step in EXAM_STEPS) + " |",
                   "|---|---:|" + "---:|" * len(EXAM_STEPS), *breakdown, "",
                   "Each cell shows calls / total seconds for observed operations in complete windows.",
                   "Dashes mean unobserved. These times overlap the body and fixture columns above."]
    observed = [(name, mysql[lane, name]) for _, name, lane in ranked if (lane, name) in mysql]
    if observed:
        output += ["", "### Isolated MySQL workers", "",
                   "| Class | Questions | Transactions | Rollback commands | Connections | DDL | Written, MB | File waits, s | Migrations / s |",
                   "|---|---:|---:|---:|---:|---:|---:|---:|---:|",
                   *(f"| {name} | {cells} |" for name, cells in observed[:20]),
                   "", "Server deltas include setup and cleanup. File I/O covers InnoDB and binary logs.",
                   "Wait times can overlap. Flyway shows successful migrations / elapsed seconds from matching logs.",
                   "A dash means no matching migration record. Missing windows are omitted."]
    output += ["", "Execution time includes Surefire startup and shutdown. An unfinished execution",
               "shows only the observed interval. Class/container times may overlap, especially",
               "for nested or parallel tests; do not sum them as wall-clock time.",
               "Missing data is not a successful or empty test run.", ""]
    return "\n".join(output)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("log", type=Path)
    args = parser.parse_args()
    try:
        with args.log.open(encoding="utf-8", errors="replace") as lines:
            report = summarize(lines)
    except OSError:
        report = "### Maven test timings\n\nVerification log unavailable; no test result inferred.\n"
    print(report)


if __name__ == "__main__":
    main()
