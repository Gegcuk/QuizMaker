"""Identify documentation-only PR and push diffs from complete local Git history."""

import argparse
import os
from pathlib import PurePosixPath
import re
import subprocess


MARKUP_SUFFIXES = {".md", ".rst", ".adoc"}
DOC_SUFFIXES = MARKUP_SUFFIXES | {
    ".txt", ".png", ".jpg", ".jpeg", ".gif", ".svg", ".webp", ".pdf",
}


def is_documentation(filename):
    path = PurePosixPath(filename)
    suffix = path.suffix.lower()
    if len(path.parts) == 1:
        return suffix in MARKUP_SUFFIXES
    if path.parts[0] == "docs":
        return suffix in DOC_SUFFIXES
    if filename == ".github/PULL_REQUEST_TEMPLATE.md":
        return True
    return (
        path.parts[:2] in {
            (".github", "ISSUE_TEMPLATE"),
            (".github", "PULL_REQUEST_TEMPLATE"),
        }
        and suffix == ".md"
    )


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("event", choices=("pull_request", "push"))
    parser.add_argument("base")
    parser.add_argument("head")
    args = parser.parse_args()
    if any(re.fullmatch(r"[0-9a-fA-F]{40}|[0-9a-fA-F]{64}", sha) is None
           for sha in (args.base, args.head)):
        parser.error("expected complete base and head commit SHAs")

    base = f"{args.base}^{{commit}}"
    head = f"{args.head}^{{commit}}"
    try:
        if args.event == "pull_request":
            # A criss-cross history can have multiple best merge bases.
            bases = subprocess.check_output(["git", "merge-base", "--all", base, head], text=True).splitlines()
            if len(bases) != 1:
                raise SystemExit("Expected a single PR merge base")
            base, = bases

        # Compare the two push tips directly. Disable renames to include both paths of a move.
        # Include gitlink changes even if repository configuration ignores submodule diffs.
        changed = subprocess.check_output([
            "git", "diff", "--no-ext-diff", "--no-renames", "--ignore-submodules=none",
            "--name-only", "-z", base, head, "--",
        ])
    except subprocess.CalledProcessError:
        raise SystemExit("Could not inspect the complete Git diff") from None
    paths = [os.fsdecode(path) for path in changed.split(b"\0") if path]
    docs_only = bool(paths) and all(is_documentation(path) for path in paths)
    # Output is written only after a complete successful diff. Errors never skip tests.
    print(f"docs_only={str(docs_only).lower()}")


if __name__ == "__main__":
    main()
