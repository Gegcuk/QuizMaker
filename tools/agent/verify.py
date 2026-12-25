#!/usr/bin/env python3
"""Run the backend Maven checks and record the Git tree that was tested."""

import argparse
import base64
from contextlib import contextmanager
from datetime import datetime, timezone
import fcntl
import hashlib
import json
import os
from pathlib import Path, PurePosixPath
import re
import shutil
import signal
import stat
import subprocess
import sys
import tempfile
import time
import xml.etree.ElementTree as ET


BUILD_DIRECTORIES = (".mvn", "src", ".github", "tools", "server/backend", "postman/fixtures")
BUILD_INPUTS = ("pom.xml", "mvnw", "mvnw.cmd", *BUILD_DIRECTORIES)
LOCAL_RESOURCES = ("src/main/resources/secret.properties", "src/main/resources/local-secret.properties")
PRIVATE_PATHS = (*LOCAL_RESOURCES, "uploads", "postman/data", "postman/.postman", "postman/postman",
                 ".aws", ".env", "temp", "target")
REPORT_VERSION = 2
CONCERNS = {
    "attempt-start": ("AttemptStartValidationTest",),
    "verification-contracts": ("MavenVerificationContractTest", "DatabaseTestExecutionTagTest",
                               "RealProviderTestExecutionContractTest", "LocalVerificationSpringConfigTest"),
}
TEST_CLASS = re.compile(r"(?:[A-Za-z_$][\w$]*\.)*[A-Za-z_$][\w$]*", re.ASCII)


class VerificationError(Exception):
    pass


class Interrupted(VerificationError):
    def __init__(self, signum):
        super().__init__("Verification was interrupted.")
        self.signum = signum


def git(cwd, *args, extra_env=None):
    env = {key: value for key, value in os.environ.items() if not key.startswith("GIT_")}
    env.update(GIT_OPTIONAL_LOCKS="0", GIT_LITERAL_PATHSPECS="1", **(extra_env or {}))
    process = subprocess.run(["git", *args], cwd=cwd, env=env, capture_output=True)
    if process.returncode:
        raise VerificationError(f"Git {args[0]} failed. Check the repository, index and working files.")
    return os.fsdecode(process.stdout)


def git_paths(root, *args):
    return set(git(root, *args).split("\0")) - {""}


def under(name, paths):
    return any(name == path or name.startswith(path + "/") for path in paths)


def private_path(name):
    return under(name, PRIVATE_PATHS) or PurePosixPath(name).name.startswith(".env.")


def selected_paths(root, includes):
    for name in includes:
        path = PurePosixPath(name)
        if (path.is_absolute() or ".." in path.parts or path.as_posix() != name
                or private_path(name) or not under(name, (*BUILD_INPUTS, "docs"))
                or not (root / path).is_file()):
            raise VerificationError("--include requires an existing, project-relative input file outside private paths.")

    untracked = git_paths(root, "ls-files", "--others", "--exclude-standard", "-z", "--", *BUILD_INPUTS)
    unexpected = sorted(untracked.difference(includes))
    if unexpected:
        raise VerificationError(f"Untracked build inputs need --include or staging. First path: {unexpected[0]!r}.")

    ignored = git_paths(root, "ls-files", "--others", "--ignored", "--exclude-standard", "-z", "--", *BUILD_INPUTS)
    if any(name not in LOCAL_RESOURCES and "__pycache__" not in PurePosixPath(name).parts for name in ignored):
        raise VerificationError("Ignored files in build input directories make verification incomplete. "
                                "Inspect them locally with git ls-files --others --ignored --exclude-standard.")
    if set(includes).intersection(ignored):
        raise VerificationError("--include cannot select ignored files.")


def tracked_files(root):
    entries = git_paths(root, "ls-files", "-v", "--stage", "-z")
    paths = set()
    for entry in entries:
        attributes, path = entry.split("\t", 1)
        flag, mode, _, stage = attributes.split()
        if flag != "H" or stage != "0" or mode not in ("100644", "100755") or private_path(path):
            raise VerificationError("The index contains an unsupported entry or a private path. "
                                    "Use a regular, fully populated index with resolved conflicts.")
        paths.add(path)
    return paths


def file_observations(root, paths):
    observations = {}
    for name in sorted(paths):
        path = root / name
        if path.resolve() != path:
            raise VerificationError("Verification inputs must not traverse symbolic links.")
        try:
            info = path.lstat()
        except FileNotFoundError:
            observations[name] = None
            continue
        if not stat.S_ISREG(info.st_mode):
            raise VerificationError("Verification inputs must be regular files.")
        observations[name] = metadata(info)
    return observations


def metadata(info):
    return info.st_dev, info.st_ino, info.st_mode, info.st_size, info.st_mtime_ns, info.st_ctime_ns


def directory_observations(root):
    observations = {}

    def interrupted(error):
        raise VerificationError("A build input directory changed or could not be read.") from error

    def observe(directory, required=False):
        try:
            info = directory.lstat()
        except FileNotFoundError as error:
            if required:
                interrupted(error)
            info = None
        if info is not None and not stat.S_ISDIR(info.st_mode):
            raise VerificationError("Build input directories must be regular directories.")
        observations[directory] = metadata(info) if info is not None else None
        return info is not None

    for name in BUILD_DIRECTORIES:
        directory = root / name
        # Observe existing ancestors so creation and removal of a missing input directory is visible.
        relative = Path(name)
        for parent in reversed(relative.parents):
            if parent != Path("."):
                observe(root / parent)
        if observe(directory):
            for folder, children, _ in os.walk(directory, onerror=interrupted):
                children[:] = [name for name in children if name != "__pycache__"]
                observe(Path(folder), required=True)
    return observations


def input_observations(root, paths):
    return file_observations(root, paths), directory_observations(root)


@contextmanager
def isolated_index(root):
    index = Path(git(root, "rev-parse", "--path-format=absolute", "--git-path", "index").rstrip("\n"))
    objects = git(root, "rev-parse", "--path-format=absolute", "--git-path", "objects").rstrip("\n")
    with tempfile.TemporaryDirectory(prefix="quizmaker-index-") as folder:
        temp = Path(folder)
        (temp / "objects/info").mkdir(parents=True)
        (temp / "objects/info/alternates").write_text(objects + "\n", encoding="utf-8")
        shutil.copyfile(index, temp / "index")
        yield {"GIT_INDEX_FILE": str(temp / "index"), "GIT_OBJECT_DIRECTORY": str(temp / "objects")}


def snapshot(root, includes):
    selected_paths(root, includes)
    initial_head = git(root, "rev-parse", "HEAD").strip()
    paths = tracked_files(root) | set(includes)
    observations = input_observations(root, paths)
    with isolated_index(root) as env:
        git(root, "add", "--update", "--", ".", extra_env=env)
        if includes:
            git(root, "add", "--", *includes, extra_env=env)
        tree = git(root, "write-tree", extra_env=env).strip()
    selected_paths(root, includes)
    if (paths != tracked_files(root) | set(includes) or observations != input_observations(root, paths)
            or initial_head != git(root, "rev-parse", "HEAD").strip()):
        raise VerificationError("Git inputs changed while the verification tree was being recorded.")
    return initial_head, tree, observations


def runtime_env(folder):
    # Pass repository-supported settings for local MySQL only. Leave provider/launch overrides out.
    keys = ("HOME", "PATH", "LANG", "LC_ALL", "TMPDIR", "JAVA_HOME", "MAVEN_USER_HOME", "TEST_MYSQL_PORT",
            "TEST_MYSQL_ADMIN_USERNAME", "TEST_MYSQL_ADMIN_PASSWORD", "SPRING_DATASOURCE_USERNAME",
            "SPRING_DATASOURCE_PASSWORD")
    env = {key: os.environ[key] for key in keys if key in os.environ}
    env.update(MAVEN_SKIP_RC="true", SPRING_PROFILES_ACTIVE="test", BILLING_PACK_SYNC_ENABLED="false",
               SPRING_CONFIG_LOCATION="optional:classpath:/;optional:classpath:/config/",
               QUIZMAKER_LOCAL_ENV_FILE=str(folder / "absent-dotenv"), AWS_EC2_METADATA_DISABLED="true",
               OPENAI_API_KEY="offline-test-fixture", STRIPE_SECRET_KEY="offline-test-fixture",
               STRIPE_WEBHOOK_SECRET="offline-test-fixture",
               JWT_SECRET=base64.b64encode(bytes(48)).decode("ascii"), TOKEN_PEPPER_SECRET="offline-test-fixture")
    return env


def prerequisites(root, env):
    java = str(Path(env["JAVA_HOME"]) / "bin/java") if env.get("JAVA_HOME") else shutil.which("java")
    if not java or not os.access(java, os.X_OK):
        raise VerificationError("JDK 17 is unavailable. Set JAVA_HOME to an installed JDK 17.")
    version = subprocess.run([java, "-version"], env=env, capture_output=True, text=True, errors="replace")
    match = re.search(r'version "(17(?:\.[\w.+-]+)?)"', version.stderr)
    if version.returncode or not match:
        raise VerificationError("JDK 17 is required. Set JAVA_HOME to an installed JDK 17.")

    wrapper = root / ".mvn/wrapper/maven-wrapper.properties"
    distribution = re.search(r"^distributionUrl\s*=\s*(\S+/apache-maven-([\d.]+)-bin\.zip)\s*$",
                             wrapper.read_text(encoding="utf-8"), re.MULTILINE)
    if not distribution:
        raise VerificationError("The Maven wrapper distribution could not be identified for an offline run.")
    # Match the checked-in script-only Maven wrapper's distribution cache key.
    cache_key = 0
    for byte in distribution[1].encode("ascii"):
        cache_key = (31 * cache_key + byte) % (1 << 32)
    cache = Path(env["MAVEN_USER_HOME"]) if env.get("MAVEN_USER_HOME") else Path.home() / ".m2"
    maven = cache / "wrapper/dists" / f"apache-maven-{distribution[2]}" / f"{cache_key:x}" / "bin/mvn"
    if not os.access(maven, os.X_OK):
        raise VerificationError("The pinned Maven distribution is missing from the wrapper cache. "
                                "Populate the cache before running offline.")
    return {"python": sys.version.split()[0], "java": match[1], "maven": distribution[2],
            "git": git(root, "--version").strip()}


def check_reports(root, selectors, started_ns):
    totals = dict(tests=0, failures=0, errors=0, skipped=0)
    executed = set()
    try:
        for report in (root / "target/surefire-reports").rglob("TEST-*.xml"):
            if report.stat().st_mtime_ns < started_ns:
                continue
            suite = ET.parse(report).getroot()
            counts = {key: int(suite.attrib[key]) for key in totals}
            if suite.tag != "testsuite" or any(count < 0 for count in counts.values()):
                raise ValueError("invalid test counts")
            for key, count in counts.items():
                totals[key] += count
            if counts["tests"] > counts["skipped"]:
                package, separator, class_name = suite.attrib["name"].rpartition(".")
                while class_name:
                    executed.update((package + separator + class_name, class_name))
                    class_name = class_name.rpartition("$")[0]
    except (ET.ParseError, KeyError, OSError, ValueError):
        return None, False
    complete = totals["tests"] > totals["skipped"] and set(selectors) <= executed
    return (totals if totals["tests"] else None), complete


def diagnostic(log):
    patterns = (
        (r"Compilation failure|COMPILATION ERROR", "Compilation failed. Check the compiler errors in the log."),
        (r"No tests matching pattern", "The selected test classes did not match a runnable suite."),
        (r"Communications link failure|Connection refused|Access denied for user|Unable to obtain connection",
         "A database connection failed. Check the local MySQL service and test configuration."),
        (r"offline mode|Could not resolve dependencies|PluginResolutionException",
         "Maven could not resolve a required artifact offline. Check the Maven cache and the log."),
        (r"There are test failures", "Test failures were reported. Inspect Surefire output and the full log."),
        (r"Coverage checks have not been met", "The JaCoCo coverage gate failed. Inspect the full log."),
    )
    found = set()
    with log.open(encoding="utf-8", errors="replace") as stream:
        for line in stream:
            found.update(message for pattern, message in patterns if re.search(pattern, line, re.IGNORECASE))
    return next((message for _, message in patterns if message in found), "Maven failed. See the full log.")


def run_process(root, command, env, log):
    with log.open("wb") as stream:
        with subprocess.Popen(command, cwd=root, env=env, stdout=stream, stderr=subprocess.STDOUT,
                              start_new_session=True) as process:
            try:
                return process.wait()
            except Interrupted:
                try:
                    os.killpg(process.pid, signal.SIGTERM)
                    process.wait(timeout=5)
                except (ProcessLookupError, subprocess.TimeoutExpired):
                    pass
                finally:
                    try:
                        os.killpg(process.pid, signal.SIGKILL)
                    except ProcessLookupError:
                        pass
                raise


def write_report(path, result):
    temp = path.with_suffix(".tmp")
    temp.write_text(json.dumps(result, indent=2) + "\n", encoding="utf-8")
    temp.replace(path)


def report_summary(report_path, result):
    print(f"Verification: {result['status']} ({result['elapsed_seconds']:.2f}s)")
    if result.get("tree"):
        print(f"Candidate tree: {result['tree']}")
    if result.get("maven_exit_code") is not None:
        print(f"Maven exit code: {result['maven_exit_code']}")
    if result.get("test_counts"):
        print(", ".join(f"{key}: {value}" for key, value in result["test_counts"].items()))
    if result.get("diagnostic"):
        print(result["diagnostic"])
    if result.get("log"):
        print(f"Maven log: {result['log']}")
    print(f"Report: {report_path}")


@contextmanager
def artifact_directory(root):
    storage = Path(tempfile.gettempdir()).resolve() / f"quizmaker-verification-{os.getuid()}"
    storage.mkdir(mode=0o700, exist_ok=True)
    info = storage.lstat()
    if not stat.S_ISDIR(info.st_mode) or info.st_uid != os.getuid() or info.st_mode & 0o077:
        raise VerificationError("The verification output directory is not private to the current user.")
    name = hashlib.sha256(os.fsencode(root)).hexdigest()
    with (storage / f"{name}.lock").open("a", encoding="utf-8") as lock:
        try:
            fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BlockingIOError as error:
            raise VerificationError("Another verification is using this repository's Maven build directory.") from error
        yield Path(tempfile.mkdtemp(dir=storage, prefix="run-"))


def verify(root, args, selectors, folder):
    report = folder / "report.json"
    log = folder / "maven.log"
    settings = folder / "settings.xml"
    settings.write_text("<settings />\n", encoding="utf-8")
    command = ["./mvnw", "-o", "-B", "-s", str(settings), "-gs", str(settings),
               "-Plocal-verification-evidence", "clean", args.action]
    if selectors:
        command.append("-Dtest=" + ",".join(selectors))
    result = {"schema_version": REPORT_VERSION, "repository": str(root), "status": "running", "command": command,
              "included_paths": args.include, "selectors": list(selectors), "started_at": datetime.now(timezone.utc).isoformat(),
              "maven_exit_code": None, "test_counts": None, "tree": None, "log": None}
    started = time.monotonic()
    exit_code = 1
    write_report(report, result)
    print(f"Verification in progress. Report: {report}", flush=True)
    try:
        before = snapshot(root, args.include)
        result["base"], result["tree"], _ = before
        env = runtime_env(folder)
        result["tool_versions"] = prerequisites(root, env)
        result["log"] = str(log)
        write_report(report, result)
        started_ns = time.time_ns()
        maven_exit = run_process(root, command, env, log)
        result["maven_exit_code"] = maven_exit
        exit_code = maven_exit if maven_exit >= 0 else 128 - maven_exit
        counts, complete = check_reports(root, selectors, started_ns)
        result["test_counts"] = counts
        if maven_exit < 0:
            result.update(status="interrupted", diagnostic="Maven was terminated by a signal. See the full log.")
        elif maven_exit:
            result.update(status="failed", diagnostic=diagnostic(log))
        elif not complete or not counts or counts["failures"] or counts["errors"]:
            result.update(status="incomplete", diagnostic="Fresh Surefire reports do not confirm a passing test run "
                                                            "for every selected class. Inspect the log and reports.")
            exit_code = 1
        else:
            result["status"] = "passed"
        try:
            matches = before == snapshot(root, args.include)
        except (VerificationError, OSError):
            matches = False
        if not matches:
            result.update(status="stale", diagnostic="Verification inputs changed during the run. Run the checks again.")
            exit_code = exit_code or 1
    except Interrupted as error:
        result.update(status="interrupted", diagnostic=str(error))
        exit_code = 128 + error.signum
    except VerificationError as error:
        result.update(status="unavailable", diagnostic=str(error))
        exit_code = exit_code or 1
    except (OSError, ValueError):
        result.update(status="incomplete", diagnostic="Could not read verification inputs or write local evidence.")
        exit_code = exit_code or 1
    result["elapsed_seconds"] = round(time.monotonic() - started, 3)
    try:
        write_report(report, result)
    except OSError:
        print("Could not finalize the verification report.", file=sys.stderr)
        return exit_code or 1
    report_summary(report, result)
    return exit_code


def check(root, args):
    data = json.loads(args.report.read_text(encoding="utf-8"))
    if (not isinstance(data, dict) or data.get("schema_version") != REPORT_VERSION or data.get("repository") != str(root)
            or data.get("status") != "passed" or data.get("maven_exit_code") != 0
            or not isinstance(data.get("included_paths"), list)
            or not all(isinstance(value, str) for value in data["included_paths"])):
        raise VerificationError("The report is not passing verification evidence for this checkout.")
    _, current, _ = snapshot(root, data["included_paths"])
    if current != data.get("tree"):
        raise VerificationError("Evidence is stale. The working tree differs from the tested candidate.")
    if args.against == "index":
        with isolated_index(root) as env:
            candidate = git(root, "write-tree", extra_env=env).strip()
    elif args.against == "head":
        candidate = git(root, "rev-parse", "HEAD^{tree}").strip()
    else:
        candidate = current
    if candidate != current:
        raise VerificationError(f"Evidence does not match the requested {args.against} tree.")
    print(f"Evidence matches {args.against}: {current}")


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    actions = parser.add_subparsers(dest="action", required=True)
    scoped = actions.add_parser("test", help="run explicitly selected Maven test classes")
    scoped.add_argument("classes", nargs="*", help="simple or fully qualified Java test class names")
    scoped.add_argument("--concern", choices=CONCERNS)
    release = actions.add_parser("verify", help="run the complete local Maven verification gate")
    for action in (scoped, release):
        action.add_argument("--include", action="append", default=[], metavar="PATH",
                            help="include an intended, untracked project input")
    recheck = actions.add_parser("check", help="validate passing evidence against the current checkout")
    recheck.add_argument("report", type=Path)
    recheck.add_argument("--against", choices=("worktree", "index", "head"), default="worktree")
    args = parser.parse_args(argv)
    selectors = ()
    if args.action == "test":
        if bool(args.classes) == bool(args.concern):
            parser.error("select explicit test classes or one --concern")
        selectors = CONCERNS.get(args.concern) or tuple(args.classes)
        if not all(TEST_CLASS.fullmatch(name) for name in selectors):
            parser.error("select exact Java test class names")
    try:
        root = Path(git(Path.cwd(), "rev-parse", "--show-toplevel").rstrip("\n")).resolve()
        if args.action == "check":
            check(root, args)
            return 0
        with artifact_directory(root) as folder:
            return verify(root, args, selectors, folder)
    except Interrupted as error:
        print(error, file=sys.stderr)
        return 128 + error.signum
    except VerificationError as error:
        print(error, file=sys.stderr)
        return 1
    except (OSError, ValueError):
        print("Could not access the Git checkout, report or local verification files.", file=sys.stderr)
        return 1


def interrupt(signum, _frame):
    raise Interrupted(signum)


if __name__ == "__main__":
    signal.signal(signal.SIGTERM, interrupt)
    signal.signal(signal.SIGINT, interrupt)
    sys.exit(main())
