#!/usr/bin/env python3
"""Runs all tests, and shows which code they never run.

    scripts/coverage.py                  runs the tests, which takes some minutes
    scripts/coverage.py --lines core     also lists each line of one module that no test runs

The pages in target/coverage show the same in color. A line that runs is not always checked by a
test, and an error in the middle of a line makes it look as if it never ran.
"""

import argparse
import pathlib
import re
import subprocess
import sys
import xml.etree.ElementTree

ROOT = pathlib.Path(__file__).resolve().parent.parent
RESULT = ROOT / "target/coverage"
VERSION = "0.8.14"


def run(*command):
    subprocess.run(command, cwd=ROOT, check=True)


def run_tests():
    RESULT.mkdir(parents=True)
    log = RESULT / "tests.log"
    print("Running all tests ...", flush=True)
    with log.open("w") as output:
        tests = subprocess.run(
            ["./mvnw", f"org.jacoco:jacoco-maven-plugin:{VERSION}:prepare-agent", "test"],
            cwd=ROOT, stdout=output, stderr=subprocess.STDOUT)
    if tests.returncode:
        sys.exit(f"Some tests failed. See {log}")


def report(module, recordings):
    """Reads what the tests recorded. All services together test the platform."""
    folder = RESULT / module
    folder.mkdir(parents=True, exist_ok=True)
    run("java", "-jar", str(next((RESULT / "tool").glob("*.jar"))), "report", *map(str, recordings),
        "--classfiles", str(ROOT / module / "target/classes"),
        "--sourcefiles", str(ROOT / module / "src/main/java"),
        "--html", str(folder), "--xml", str(folder / "report.xml"), "--quiet")
    text = (folder / "report.xml").read_text()
    return xml.etree.ElementTree.fromstring(re.sub("<!DOCTYPE[^>]*>", "", text))


def share(result, kind):
    counter = next(c for c in result.findall("counter") if c.get("type") == kind)
    missed, covered = int(counter.get("missed")), int(counter.get("covered"))
    return f"{covered / (missed + covered):7.1%}"


def show_lines(module, result):
    for package in result.findall("package"):
        for file in package.findall("sourcefile"):
            numbers = [int(line.get("nr")) for line in file.findall("line") if line.get("ci") == "0"]
            path = ROOT / module / "src/main/java" / package.get("name") / file.get("name")
            if numbers and path.exists():
                lines = path.read_text().splitlines()
                print(f"\n{path.relative_to(ROOT)}")
                for number in numbers:
                    print(f"  {number}: {lines[number - 1].strip()}")


def main():
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--lines", metavar="MODULE", help="list the lines of this module")
    parser.add_argument("--keep", action="store_true", help="use the recordings of the last run")
    options = parser.parse_args()
    if not options.keep:
        run("./mvnw", "--quiet", "clean")
        run_tests()
        run("./mvnw", "--quiet", "--non-recursive",
            "org.apache.maven.plugins:maven-dependency-plugin:3.8.1:copy",
            f"-Dartifact=org.jacoco:org.jacoco.cli:{VERSION}:jar:nodeps",
            f"-DoutputDirectory={RESULT / 'tool'}")
    recordings = sorted(ROOT.glob("*/target/jacoco.exec"))
    print(f"{'':22}  lines  branches")
    for module in ["platform", *(file.parent.parent.name for file in recordings)]:
        mine = recordings if module == "platform" else [ROOT / module / "target/jacoco.exec"]
        result = report(module, mine)
        print(f"{module:20} {share(result, 'LINE')}  {share(result, 'BRANCH')}")
        if module == options.lines:
            missing = result
    if options.lines:
        show_lines(options.lines, missing)
    print(f"\nOpen {RESULT}/<module>/index.html for details.")


if __name__ == "__main__":
    main()
