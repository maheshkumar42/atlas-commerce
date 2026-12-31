#!/usr/bin/env python3
"""Shows what customers notice while a part of Atlas does not answer.

    ./mvnw package -DskipTests && load-test/outages.py

Like run.py, it uses a separate copy of Atlas that is deleted afterwards. It freezes one part after
the other. That is worse than a part that has stopped: connections still open, but no answer comes.
Compare two versions with "--jars" and the folder of the other version.
"""

import argparse
import collections
import pathlib
import random
import signal
import statistics
import sys
import tempfile
import threading
import time
import urllib.error
import uuid

sys.dont_write_bytecode = True
import run  # noqa: E402

ADDRESS = {"recipient": "Load Test", "line1": "1 Main St", "city": "Austin", "region": "TX",
           "postalCode": "78701", "country": "US"}
# Part to freeze: requests per second of each kind.
OUTAGES = {
    "redis": {"product": 20, "orders": 5},
    "catalog-service": {"cart": 20, "orders": 10},
    "core": {"cart": 100, "product": 20},
    "payment-simulator": {"order": 3, "orders": 5},
    "postgres": {"cart": 5, "product": 10},
}
SECONDS = 20


class Traffic:
    def __init__(self, atlas):
        self.data = atlas.data
        self.answers = []
        self.sent = 0

    def product(self, _):
        run.call("GET", "/products/" + random.choice(self.data["products"]))

    def cart(self, customer):
        run.call("GET", "/cart", token=customer)

    def orders(self, customer):
        run.call("GET", "/orders", token=customer)

    def order(self, customer):
        cart = run.call("GET", "/cart", token=customer)
        body = {"shippingAddress": ADDRESS, "paymentToken": "tok_approved",
                "expectedTotal": cart["totals"]["total"]["amount"]}
        headers = {"Idempotency-Key": str(uuid.uuid4())}
        return run.call("POST", "/orders", body, customer, headers)["state"]

    def request(self, kind, customer):
        start = time.time()
        try:
            result = getattr(self, kind)(customer) or "answered"
        except urllib.error.HTTPError as error:
            result = f"HTTP {error.code}"
        except OSError as error:
            result = type(error).__name__
        self.answers.append((kind, time.time() - start, result))

    def send(self, rates, seconds):
        """Sends at a fixed rate, also while earlier requests still wait."""
        plan = sorted((number / rate, kind) for kind, rate in rates.items()
                      for number in range(rate * seconds))
        start, threads = time.time(), []
        for when, kind in plan:
            time.sleep(max(0.0, start + when - time.time()))
            customer = self.data["customers"][self.sent % len(self.data["customers"])]
            self.sent += 1
            threads.append(threading.Thread(target=self.request, args=(kind, customer)))
            threads[-1].start()
        for thread in threads:
            thread.join()

    def show(self):
        for kind in sorted({answer[0] for answer in self.answers}):
            times = sorted(answer[1] for answer in self.answers if answer[0] == kind)
            results = collections.Counter(answer[2] for answer in self.answers if answer[0] == kind)
            print(f"  {kind:8} median {statistics.median(times):6.2f} s"
                  f"   95% {times[int(len(times) * 0.95)]:6.2f} s   longest {times[-1]:6.2f} s   "
                  + ", ".join(f"{count} {result}" for result, count in results.most_common()),
                  flush=True)


def freeze(atlas, part):
    if part in atlas.processes:
        atlas.processes[part].send_signal(signal.SIGSTOP)
    else:
        atlas.docker("pause", part)


def repair(atlas, part):
    if part in atlas.processes:
        atlas.processes[part].send_signal(signal.SIGCONT)
    else:
        atlas.docker("unpause", part)


def fill_carts(atlas):
    for customer in atlas.data["customers"]:
        run.call("PUT", "/cart/items/" + random.choice(atlas.data["skus"]), {"quantity": 2}, customer)


def seconds_until_fine(atlas):
    start = time.time()
    while time.time() - start < 120:
        traffic = Traffic(atlas)
        traffic.send({"product": 10, "cart": 10}, 1)
        if all(answer[2] == "answered" for answer in traffic.answers):
            return round(time.time() - start) - 1
    return "more than 120"


def main():
    parser = argparse.ArgumentParser(description=__doc__,
                                     formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--jars", type=pathlib.Path, default=run.ROOT, help="folder of the version to test")
    parser.add_argument("--parts", default=",".join(OUTAGES), help="what to freeze, one after the other")
    options = parser.parse_args()
    parts = options.parts.split(",")
    if not set(parts) <= set(OUTAGES):
        parser.error("choose from " + ", ".join(OUTAGES))

    with tempfile.TemporaryDirectory(prefix="atlas-load-", ignore_cleanup_errors=True) as name:
        atlas = run.Atlas(options.jars.resolve(), pathlib.Path(name).resolve())
        try:
            atlas.start()
            atlas.add_data()
            print("Warming up ...", flush=True)
            Traffic(atlas).send({"product": 20, "cart": 5, "orders": 5, "order": 1}, SECONDS)
            for part in parts:
                fill_carts(atlas)
                print(f"\nWithout {part}:", flush=True)
                traffic = Traffic(atlas)
                freeze(atlas, part)
                try:
                    traffic.send(OUTAGES[part], SECONDS)
                finally:
                    repair(atlas, part)
                traffic.show()
                print(f"  Everything worked again {seconds_until_fine(atlas)} seconds after the repair.")
        finally:
            atlas.stop()


if __name__ == "__main__":
    main()
