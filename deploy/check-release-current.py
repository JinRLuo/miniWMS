"""Keep a queued release eligible when main advanced only outside the application."""

import json
import os
from pathlib import Path
import re
import subprocess
import sys


APPLICATION_PATHS = ("backend", "frontend")


def matches_application(built, latest):
    # Use the non-recursive root tree, not the compare API's bounded file list.
    if latest.get("truncated") is not False or not isinstance(latest.get("tree"), list):
        raise ValueError("GitHub did not return a complete root tree")
    trees = {entry["path"]: entry["sha"] for entry in latest["tree"] if entry["type"] == "tree"}
    return all(trees.get(path) == built[path] for path in APPLICATION_PATHS)


def is_current(tip):
    if not re.fullmatch(r"[0-9a-f]{40}", tip):
        raise ValueError("Expected the latest main commit SHA")
    root = Path(__file__).resolve().parent.parent
    built = {
        path: subprocess.check_output(["git", "rev-parse", "HEAD:" + path], cwd=root, text=True).strip()
        for path in APPLICATION_PATHS
    }
    latest = json.loads(subprocess.check_output(
        ["gh", "api", f"repos/{os.environ['GITHUB_REPOSITORY']}/git/trees/{tip}"], text=True))
    return matches_application(built, latest)


if __name__ == "__main__":
    print("true" if is_current(sys.argv[1]) else "false")
