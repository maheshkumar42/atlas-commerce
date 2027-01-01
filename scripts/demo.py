#!/usr/bin/env python3
"""Shows how Atlas handles the hard parts of selling something, in about 3 minutes.

    ./mvnw package -DskipTests && scripts/demo.py

It starts its own copy of Atlas, plays nine short scenes, and deletes the copy. It needs Java 25,
Python 3.12 and Docker with 3 GB of free memory, but no settings. docs/scenarios.md explains each scene.

With "--dashboards", you can watch it in Grafana at http://localhost:23000. After the scenes, customers go on
buying for 3 minutes, and the copy stays until you press Enter.
"""

import argparse
import collections
import contextlib
import pathlib
import sys
import time
import urllib.error
import uuid

sys.dont_write_bytecode = True
ROOT = pathlib.Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "system-tests"))
from test_atlas import LOGS, PROVIDER, AtlasTests, run, together, wait_until  # noqa: E402

OUTBOXES = ["atlas", "payments", "fulfillment"]


def say(text):
    print("   " + text, flush=True)


class Demo(AtlasTests):
    """Uses the helpers of the system tests: people who register, buy, pack and check the books."""

    def play(self):
        self.setUp()
        # The check at the end counts one product. Only the second scene needs another one.
        self.sku = self.product(1000)
        scenes = [self.purchase, self.last_item, self.impatient_customer, self.lost_answer, self.provider_down,
                  self.kafka_down, self.repeated_events, self.curious_customer, self.balance]
        for number, scene in enumerate(scenes, 1):
            print(f"\n{number}. {scene.__doc__}", flush=True)
            scene()

    def holds(self, order):
        """How often the payment provider holds or took the money of this order."""
        found = run.call("GET", f"/authorizations?reference={order}", base=PROVIDER)
        return sum(payment["state"] != "VOIDED" for payment in found)

    def busy_day(self):
        print("\nNow customers keep buying for 3 minutes. Watch them at http://localhost:23000", flush=True)
        self.open_shop()
        run.shop(LOGS, 3, 180)
        print("\nTo follow the first order through all services, choose Explore in Grafana, and search for:")
        print(f'   {{ .order.id = "{self.first}" }}')
        print("Then click the trace ID in the row of atlas-gateway.", flush=True)
        input("Press Enter to delete the copy. ")

    def purchase(self):
        """A customer buys a shirt"""
        order = self.buy(self.sku)
        self.first = order["id"]
        say(f"The order is {order['state']}: the stock is reserved, and the money is held, but not taken.")
        self.ship(order["id"])
        say("The warehouse packed it. Only then, Atlas took the money, and the parcel left.")
        self.warehouse_work(order["id"], ("deliver", None))
        self.wait_for_state(order["id"], "DELIVERED")
        say("It arrived. The customer got an email about each step.")

    def last_item(self):
        """100 customers want the last item, at the same moment"""
        others = self.stock, self.orders
        self.stock, self.orders = {}, {}
        sku = self.product(1)
        people = self.customers(100)
        carts = [self.fill_cart(person, sku) for person in people]
        orders = together([lambda person=person, cart=cart: self.order(person, cart)
                           for person, cart in zip(people, carts)])
        states = collections.Counter(order["state"] for order in orders)
        self.assertEqual({"CONFIRMED": 1, "REJECTED": 99}, states)
        self.check_books()
        self.stock, self.orders = others
        say("1 order is confirmed, and 99 are rejected. Nobody paid for something that we do not have.")

    def impatient_customer(self):
        """A customer clicks ten times on the button"""
        person = self.customer()
        cart = self.fill_cart(person, self.sku)
        key = str(uuid.uuid4())
        orders = {order["id"] for order in together([lambda: self.order(person, cart, key)] * 10)}
        self.assertEqual(1, len(orders))
        self.assertEqual(1, self.holds(*orders))
        say("All ten requests got the same order, and the money is held once.")

    def lost_answer(self):
        """The money is held, but the answer gets lost, and then the order service crashes"""
        person = self.customer()
        cart = {**self.fill_cart(person, self.sku), "paymentToken": "tok_lost_response"}
        self.lost = self.order(person, cart)["id"]
        self.kill("core")
        self.assertEqual(1, self.holds(self.lost))
        self.atlas.start_service("core")
        say("The provider holds the money, but Atlas does not know it. So it does not guess.")
        say(f"After the crash, the order is still there: {self.state(self.lost)}. We look again at the end.")

    def provider_down(self):
        """The payment provider does not answer at all"""
        with self.frozen("payment-simulator"):
            start = time.time()
            self.waiting = self.buy(self.sku)["id"]
            say(f"The order is saved after {time.time() - start:.0f} seconds, and its stock is reserved.")
            start = time.time()
            run.call("GET", "/products")
            say(f"Everything else goes on. The list of products took {1000 * (time.time() - start):.0f} ms.")

    def kafka_down(self):
        """Kafka, which carries the news between the services, does not answer"""
        with self.frozen("kafka"):
            order = self.buy(self.sku)
            self.assertEqual("CONFIRMED", order["state"])
            say("The order is confirmed anyway. Its events wait in the database.")
        customer = self.orders[order["id"]]
        wait_until("the email arrives", lambda: self.subjects(customer))
        say("Kafka is back, and the customer has the email. No event was lost.")

    def repeated_events(self):
        """Every event of this demonstration is sent a second time"""
        self.check_events()
        for database in OUTBOXES:
            self.sql(database, "UPDATE platform.outbox_event SET sent_at = NULL")
        count = sum(int(self.sql(database, "SELECT count(*) FROM platform.outbox_event")) for database in OUTBOXES)
        self.check_events()
        say(f"The services ignored all {count}, because they know their IDs. The last scene would find a mistake.")

    def curious_customer(self):
        """A customer tries to see the order of somebody else"""
        order = next(iter(self.orders))
        for what, path, token in [("The order of somebody else", f"/orders/{order}", self.customer().token),
                                  ("The work list of the order managers", "/managed-orders/stuck", self.customer().token),
                                  ("The same order without signing in", f"/orders/{order}", None)]:
            with self.assertRaises(urllib.error.HTTPError) as answer:
                run.call("GET", path, token=token)
            self.assertIn(answer.exception.code, {401, 403, 404})
            say(f"{what}: {answer.exception.code}")

    def balance(self):
        """Do the books balance?"""
        say("Waiting for the two orders that had a problem. A job tries again after about a minute ...")
        for order in (self.lost, self.waiting):
            self.wait_for_state(order, "FULFILLMENT_PENDING")
            self.assertEqual(1, self.holds(order))
        say("Both are confirmed, and their money is held exactly once.")
        self.check_books()
        say(f"Compared {len(self.orders)} orders with the payment provider, the stock and the emails: all correct.")

    @contextlib.contextmanager
    def frozen(self, part):
        """Worse than a part that has stopped: connections stay open, but no answer comes."""
        self.atlas.docker("pause", part)
        try:
            yield
        finally:
            self.atlas.docker("unpause", part)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--dashboards", action="store_true", help="shows everything in Grafana as well")
    Demo.dashboards = parser.parse_args().dashboards
    try:
        Demo.setUpClass()
        demo = Demo()
        demo.play()
        print("\nAll scenes went well. To see how many customers Atlas can serve, run load-test/run.py.")
        if Demo.dashboards:
            demo.busy_day()
    finally:
        Demo.doClassCleanups()
