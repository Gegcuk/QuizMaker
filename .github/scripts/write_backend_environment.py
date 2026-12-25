#!/usr/bin/env python3
"""Write private Compose settings received through the SSH action's environment."""

import json
import os
import re
import sys


PREFIX = "QM_DEPLOY_"


def write_environment(path, environment):
    release = environment.get("RELEASE_SHA", "")
    deployment = environment.get("DEPLOYMENT_ID", "")
    settings = {name.removeprefix(PREFIX): value for name, value in environment.items() if name.startswith(PREFIX)}
    if (not re.fullmatch(r"[a-f0-9]{40}", release) or not re.fullmatch(r"[0-9]+-[0-9]+", deployment)
            or not settings or "BACKEND_IMAGE" in settings
            or any(not re.fullmatch(r"[A-Z][A-Z_0-9]*", name) for name in settings)):
        raise ValueError("Invalid deployment settings")
    settings["BACKEND_IMAGE"] = f"quizmaker-backend:build-{release}-{deployment}"

    # A file created with mktemp must already exist. Do not follow a replacement symlink.
    descriptor = os.open(path, os.O_WRONLY | os.O_NOFOLLOW)
    with os.fdopen(descriptor, "w", encoding="utf-8", newline="\n") as output:
        os.fchmod(output.fileno(), 0o600)
        output.truncate()
        for name, value in sorted(settings.items()):
            # Compose interpolates double-quoted values and treats $$ as a literal dollar.
            encoded = json.dumps(value.replace("$", "$$"), ensure_ascii=False)
            output.write(f"{name}={encoded}\n")


if __name__ == "__main__":
    try:
        if len(sys.argv) != 2:
            raise ValueError("Expected a private output path")
        write_environment(sys.argv[1], os.environ)
    except (OSError, ValueError):
        sys.exit("Could not prepare private backend deployment settings.")
