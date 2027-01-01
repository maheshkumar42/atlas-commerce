#!/usr/bin/env python3
"""Puts all databases back to an earlier moment, on this computer.

    scripts/restore.py --list                       to which times we can go back
    scripts/restore.py latest                       the last saved change, for example after a lost disk
    scripts/restore.py "2027-01-01 12:30"           before a mistake, in the time of this computer

It stops Atlas, restores the databases, and starts Atlas again. All databases go back to the same
moment, so they still fit together. The current files stay next to the new ones, so nothing is lost
if you chose the wrong time. docs/backup.md says what to do afterwards.
"""

import argparse
import datetime
import pathlib
import subprocess
import sys
import time

ROOT = pathlib.Path(__file__).resolve().parent.parent
SERVICES = {"gateway", "core", "notification-service", "payment-service", "fulfillment-service",
            "catalog-service", "inventory-service", "identity-service"}
COMPOSE = ["docker", "compose", "--project-directory", str(ROOT), "--profile", "app", "--profile", "backup",
           "--profile", "restore", "--profile", "monitoring"]


class Failed(Exception):
    pass


class Databases:
    def __init__(self, compose):
        self.compose = compose

    def docker(self, *command):
        done = subprocess.run([*self.compose, *command], capture_output=True, text=True,
                              stdin=subprocess.DEVNULL)
        if done.returncode:
            raise Failed(f"docker compose {' '.join(command)[:200]} failed:\n"
                         f"{(done.stderr or done.stdout)[-2000:]}")
        return done.stdout

    def backups(self):
        """The first and the last moment of each backup."""
        found = self.docker("run", "--rm", "--no-deps", "-T", "restore", "list")
        times = [[datetime.datetime.fromisoformat(time) for time in line.split()] for line in found.splitlines()]
        # Without any change since the backup, the last one is older than the backup.
        return [(first, max(first, last)) for first, last in times]

    def running(self):
        return set(self.docker("ps", "--services", "--status", "running").split())

    def check_that_nobody_else_writes(self):
        """Services that run outside of Docker, for example in an IDE."""
        found = self.docker("exec", "-T", "postgres", "sh", "-c", """psql -U "$POSTGRES_USER" -d postgres -Atc "
            SELECT DISTINCT datname FROM pg_stat_activity
            WHERE application_name = 'PostgreSQL JDBC Driver' ORDER BY 1" """).split()
        if found:
            raise Failed("Some services run outside of Docker. Stop them first. They use these databases: "
                         + ", ".join(found))

    def restore(self, moment):
        """Returns how many seconds the databases were away. The moment is a time, or "latest"."""
        if moment != "latest":
            moment = moment.astimezone(datetime.UTC).strftime("%Y-%m-%dT%H:%M:%S.%fZ")
        running = self.running()
        if "kafka" not in running:
            raise Failed("Kafka must run, because we have to tell it which events to skip. "
                         "Start it with: docker compose up -d --wait kafka")
        services = sorted(running & SERVICES)
        if services:
            self.docker("stop", *services)
        start = time.time()
        try:
            if "postgres" in running:
                self.check_that_nobody_else_writes()
                # It sends its last changes to the backup before it stops.
                self.docker("stop", "--timeout", "120", "postgres")
            self.docker("run", "--rm", "--no-deps", "-T", "restore", "restore", moment)
            self.skip_events()
            if "redis" in running:
                # It may remember something that no longer exists.
                self.docker("exec", "-T", "redis", "redis-cli", "FLUSHALL")
        finally:
            # Also if something failed. Then these are the old files.
            self.docker("up", "--detach", "--wait", "--no-deps", "--no-recreate", "postgres")
            seconds = time.time() - start
            if services:
                self.docker("up", "--detach", "--no-deps", "--no-recreate", *services)
        return seconds

    def skip_events(self):
        """Kafka still has events from the time that did not happen. Nobody may read them now. The
        ones from before are sent again, see after-restore.sql."""
        def kafka(program, *options):
            return self.docker("exec", "-T", "kafka", f"/opt/kafka/bin/{program}.sh",
                               "--bootstrap-server", "kafka:19092", *options)

        topics = [topic for topic in kafka("kafka-topics", "--list").split() if topic.startswith("atlas.")]
        if not topics:
            return
        # Not "--all-topics", because that leaves out partitions from which nobody has read yet.
        named = [option for topic in topics for option in ("--topic", topic)]
        for _ in range(60):
            output = kafka("kafka-consumer-groups", "--all-groups", *named,
                           "--reset-offsets", "--to-latest", "--execute")
            # A service that crashed counts as active for up to 45 seconds.
            if "inactive" not in output:
                return
            time.sleep(2)
        raise Failed(f"Somebody still reads events:\n{output}")


def main():
    parser = argparse.ArgumentParser(description=__doc__,
                                     formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("moment", nargs="?", help='"latest" or a time')
    parser.add_argument("--list", action="store_true", help="shows to which times we can go back")
    parser.add_argument("--yes", action="store_true", help="does not ask")
    options = parser.parse_args()
    databases = Databases(COMPOSE)
    try:
        if options.list:
            for first, last in databases.backups():
                print(f"from {first.astimezone():%Y-%m-%d %H:%M:%S}   until {last.astimezone():%Y-%m-%d %H:%M:%S}")
            return
        if not options.moment:
            parser.error("Say to which time, or latest")
        moment, text = "latest", "the last saved change"
        if options.moment != "latest":
            # Without a time zone, it is the time of this computer.
            moment = datetime.datetime.fromisoformat(options.moment).astimezone()
            text = f"{moment:%Y-%m-%d %H:%M:%S %Z}"
        print(f"All databases go back to {text}. Atlas stops for a few minutes.")
        if not options.yes and input("Continue? [y/N] ").strip().lower() != "y":
            sys.exit("Nothing was changed.")
        seconds = databases.restore(moment)
        print(f"Done. The databases were away for {seconds:.0f} seconds. Now follow docs/backup.md, "
              'from "After a restore".')
    except (Failed, ValueError) as error:
        sys.exit(str(error))


if __name__ == "__main__":
    main()
