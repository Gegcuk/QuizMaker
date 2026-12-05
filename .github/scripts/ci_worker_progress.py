"""Compact snapshots of the current isolated test workers, with bounded stall evidence."""

import json
import os
from pathlib import Path
import re
import subprocess
import tempfile
import time


SLOT = re.compile(r"(context(?:-exclusive)?)-([1-4])\.state")
IDENTIFIER = re.compile(r"[A-Za-z_$][\w.$]{0,240}", re.ASCII)
PHASES = {"class_setup", "test_setup", "test", "test_cleanup", "finished",
          "context_close_start", "context_close_end", "context_close_failed"}
ATTACH_TIMEOUT_SECONDS = 6
MAX_DUMP_CHARS = 512 * 1024
DEFAULT_STALL_SECONDS = 360
MYSQL_SNAPSHOT = """
SELECT 'row_wait',REQUESTING_THREAD_ID,BLOCKING_THREAD_ID
FROM performance_schema.data_lock_waits
ORDER BY REQUESTING_THREAD_ID,BLOCKING_THREAD_ID LIMIT 25;
SELECT 'metadata_pending',COUNT(*) FROM performance_schema.metadata_locks WHERE LOCK_STATUS='PENDING';
SELECT 'active_connections',COUNT(*) FROM performance_schema.threads
WHERE TYPE='FOREGROUND' AND PROCESSLIST_COMMAND <> 'Sleep';
SELECT 'transaction',trx_mysql_thread_id,trx_state,TIMESTAMPDIFF(SECOND,trx_started,NOW())
FROM information_schema.innodb_trx ORDER BY trx_started LIMIT 25;
"""


def worker_state(path):
    match = SLOT.fullmatch(path.name)
    if match is None:
        return None
    try:
        with path.open(encoding="utf-8") as stream:
            contents = stream.read(1025)
            modified = os.fstat(stream.fileno()).st_mtime
        if len(contents) > 1024:
            return None
        pid, sequence, completed, suite, method, phase = contents.strip().split("\t")
        if (not all(re.fullmatch(r"\d{1,18}", part) for part in (pid, sequence, completed))
                or not 1 < int(pid) < 2**31 or not IDENTIFIER.fullmatch(suite)
                or (method != "-" and not IDENTIFIER.fullmatch(method)) or phase not in PHASES):
            return None
        return {"lane": match[1], "worker": int(match[2]), "pid": int(pid), "sequence": int(sequence),
                "completed_classes": int(completed), "suite": suite, "method": method, "phase": phase,
                "modified": modified}
    except (OSError, ValueError):
        return None


def read_command(args):
    try:
        with tempfile.TemporaryFile() as capture:
            result = subprocess.run(args, stdin=subprocess.DEVNULL, stdout=capture,
                                    stderr=subprocess.DEVNULL, timeout=ATTACH_TIMEOUT_SECONDS)
            if result.returncode:
                return None
            capture.seek(0)
            return capture.read(MAX_DUMP_CHARS).decode("utf-8", errors="replace")
    except (OSError, subprocess.TimeoutExpired):
        return None


def thread_snapshot(raw):
    if raw is None:
        return {"available": False}
    threads = []
    for line in raw.splitlines():
        if line.startswith('"'):
            if len(threads) >= 80:
                break
            if " tid=" in line and " nid=" in line:
                threads.append({"frames": []})
            else:
                break
        elif threads:
            state = re.search(r"java\.lang\.Thread\.State: ([A-Z_]+)", line)
            frame = re.match(r"\s+at ([\w.$/<>-]{1,240})\(", line, re.ASCII)
            if state:
                threads[-1]["state"] = state[1]
            elif frame and len(threads[-1]["frames"]) < 16:
                threads[-1]["frames"].append(frame[1])
    return {"available": bool(threads), "threads": threads,
            "java_deadlock": bool(re.search(r"^Found .*Java-level deadlock", raw, re.MULTILINE))}


def mysql_snapshot(raw):
    if raw is None:
        return {"available": False}
    result = {"available": True, "row_waits": [], "transactions": []}
    for line in raw.splitlines():
        kind, *fields = line.split("\t")
        if kind in {"metadata_pending", "active_connections"} and len(fields) == 1 and fields[0].isdigit():
            result[kind] = int(fields[0])
        if kind == "row_wait" and len(fields) == 2 and all(field.isdigit() for field in fields):
            result["row_waits"].append([int(field) for field in fields])
        if (kind == "transaction" and len(fields) == 3 and fields[0].isdigit() and fields[2].isdigit()
                and fields[1] in {"RUNNING", "LOCK WAIT", "ROLLING BACK", "COMMITTING"}):
            result["transactions"].append([int(fields[0]), fields[1], int(fields[2])])
    return result


def capture_mysql(resources, worker):
    try:
        state = json.loads(resources.read_text(encoding="utf-8"))
        run = state["run_id"]
        if not re.fullmatch(r"[a-f0-9]{32}", run):
            return {"available": False}
        container = f"qm-context-{run}-{worker}"
        if container not in state["containers"]:
            return {"available": False}
    except (OSError, TypeError, KeyError, ValueError):
        return {"available": False}
    label = read_command(["docker", "inspect", "--format",
                          '{{index .Config.Labels "quizmaker.context-run"}}', container])
    if label is None or label.strip() != run:
        return {"available": False}
    return mysql_snapshot(read_command([
        "docker", "exec", container, "sh", "-c",
        'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" exec mysql -h127.0.0.1 -uroot -Nse "$1"',
        "mysql", MYSQL_SNAPSHOT,
    ]))


def live_process(pid):
    proc = Path(f"/proc/{pid}")
    try:
        if Path("/proc").is_dir():
            return proc.stat().st_uid == os.getuid() and (proc / "comm").read_text().strip() == "java"
        os.kill(pid, 0)  # Check process existence on a local macOS diagnostic run.
        return True
    except OSError:
        return False


class WorkerMonitor:
    def __init__(self, directory, resources, stall_seconds=DEFAULT_STALL_SECONDS):
        self.directory = Path(directory)
        self.resources = Path(resources)
        self.stall_seconds = stall_seconds
        self.captured = {}

    def sample(self, now=None):
        now = time.time() if now is None else now
        states = {}
        for path in sorted(self.directory.glob("*.state")):
            worker = worker_state(path)
            if not worker or not live_process(worker["pid"]):
                continue
            index = worker["worker"]
            if index not in states or states[index]["modified"] < worker["modified"]:
                states[index] = worker
        progress = []
        for index, worker in states.items():
            idle = max(0, round(now - worker.pop("modified")))
            status = {k: v for k, v in worker.items() if k not in {"pid", "sequence"}}
            status["seconds_since_progress"] = idle
            progress.append(status)
            identity = worker["pid"], worker["sequence"]
            if idle < self.stall_seconds or self.captured.get(index) == identity:
                continue
            self.captured[index] = identity
            snapshot = {**status, "pid": worker["pid"]}
            jcmd = Path(os.environ.get("JAVA_HOME", "")) / "bin" / "jcmd"
            snapshot["jvm"] = thread_snapshot(read_command([str(jcmd), str(worker["pid"]), "Thread.print", "-l"]))
            snapshot["mysql"] = capture_mysql(self.resources, index)
            name = f"stall-{worker['lane']}-{index}-{identity[0]}-{identity[1]}.json"
            (self.directory / name).write_text(json.dumps(snapshot, indent=2) + "\n", encoding="utf-8")
            status["snapshot"] = name
        if progress:
            print("[ci-progress] " + json.dumps(progress, separators=(",", ":")), flush=True)
