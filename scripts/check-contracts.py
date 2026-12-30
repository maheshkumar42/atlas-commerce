#!/usr/bin/env python3
"""Fails if a contract changed in a way that breaks a service that is already running.

    scripts/check-contracts.py <old commit>

New fields and new files are fine. Everything else needs a new version, because the sender and
the receiver are never deployed at the same moment.
"""

import json
import subprocess
import sys
from pathlib import Path


def git(*args):
    return subprocess.run(["git", *args], capture_output=True, text=True, check=True).stdout


def problems(old, new, sent, where=""):
    """Compares fields and types, but not values.

    A receiver may ignore a new field in what it gets. A new field in a request ("sent" is False)
    is different: older callers do not send it, so it must not appear.
    """
    if type(old) is not type(new) and not (
        isinstance(old, (int, float)) and isinstance(new, (int, float))
        and not isinstance(old, bool) and not isinstance(new, bool)
    ):
        yield f"{where or 'the file'} has another type"
    elif isinstance(old, dict):
        for name, value in old.items():
            if name in new:
                yield from problems(value, new[name], sent, f"{where}.{name}")
            else:
                yield f"{where}.{name} is missing"
        if not sent:
            yield from (f"{where}.{name} is new, and older callers do not send it"
                        for name in new.keys() - old.keys())
    elif isinstance(old, list) and old:
        if new:
            yield from problems(old[-1], new[-1], sent, f"{where}[]")
        else:
            yield f"{where} has no example any more"


def compare(old, new):
    # What the services agree on, and not only an example.
    for name in ("topic", "method", "path", "permission"):
        if old.get(name) != new.get(name):
            yield f".{name} changed"
    for name, sent in (("content", True), ("answer", True), ("request", False)):
        yield from problems(old.get(name, {}), new.get(name, {}), sent, f".{name}")


def main():
    old_commit = sys.argv[1] if len(sys.argv) > 1 else ""
    known = old_commit and subprocess.run(
        ["git", "cat-file", "-e", old_commit + "^{commit}"], capture_output=True
    ).returncode == 0
    if not known:
        print("There is no older version to compare with.")
        return 0

    failed = False
    files = [f for f in git("ls-tree", "-r", "--name-only", old_commit, "contracts").splitlines()
             if f.endswith(".json")]
    for file in files:
        old = json.loads(git("show", f"{old_commit}:{file}"))
        if not Path(file).exists():
            print(f"{file}: deleted. Is it certain that no running service still needs it?")
            continue
        for problem in compare(old, json.loads(Path(file).read_text())):
            print(f"{file}: {problem}")
            failed = True
    if failed:
        print("\nThis would break running services. contracts/README.md explains what to do.")
        return 1
    print(f"{len(files)} contracts are compatible.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
