#!/usr/bin/env python3
"""Tests all services together, as customers and employees use them.

    ./mvnw package -DskipTests && system-tests/test_atlas.py
    system-tests/test_atlas.py AtlasTests.test_kafka_is_down      runs only one test

It starts its own copy of Atlas with its own databases and ports, and deletes it afterwards. The
logs stay in target/system-tests. It cannot run at the same time as the load test, because both use
the same ports.
"""

import base64
import collections
import concurrent.futures
import datetime
import json
import pathlib
import shutil
import sys
import threading
import time
import unittest
import urllib.error
import urllib.parse
import uuid

sys.dont_write_bytecode = True
ROOT = pathlib.Path(__file__).resolve().parent.parent
sys.path[:0] = [str(ROOT / "load-test"), str(ROOT / "scripts")]
import restore  # noqa: E402
import run  # noqa: E402

LOGS = ROOT / "target/system-tests"
MAIL = "http://localhost:28025/api/v1"
PROVIDER = "http://localhost:28090/v1"
ADDRESS = {"recipient": "System Test", "line1": "1 Main St", "city": "Austin", "region": "TX",
           "postalCode": "78701", "country": "US"}
UNFINISHED = {"CREATED", "INVENTORY_RESERVED", "PAYMENT_AUTHORIZED", "CONFIRMED", "CANCELLING"}
# The money is held or taken in these states, and in no other.
PAID = {"FULFILLMENT_PENDING", "READY_TO_SHIP", "SHIPPED", "DELIVERED", "DELIVERY_FAILED"}
GONE = {"SHIPPED", "DELIVERED", "DELIVERY_FAILED"}
EVENT_STATUS = ["", "/services/catalog", "/services/fulfillment", "/services/inventory",
                "/services/payments", "/services/identity", "/services/notifications"]
Customer = collections.namedtuple("Customer", "email token")


def wait_until(what, condition, seconds=90):
    """Outages can also end the questions of the test, so an error only means "not yet"."""
    end, last = time.time() + seconds, None
    while time.time() < end:
        try:
            last = condition()
            if last:
                return last
        except OSError as error:
            last = error
        time.sleep(0.5)
    raise AssertionError(f"Not within {seconds} seconds: {what}. Last answer: {last}")


def together(actions):
    """Starts all of them at the same moment."""
    ready = threading.Barrier(len(actions))

    def act(action):
        ready.wait()
        return action()

    with concurrent.futures.ThreadPoolExecutor(len(actions)) as pool:
        return list(pool.map(act, actions))


class AtlasTests(unittest.TestCase):
    dashboards = False

    @classmethod
    def setUpClass(cls):
        shutil.rmtree(LOGS, ignore_errors=True)
        LOGS.mkdir(parents=True)
        # k6 runs as another user.
        LOGS.chmod(0o777)
        cls.atlas = run.Atlas(ROOT, LOGS, dashboards=cls.dashboards)
        cls.addClassCleanup(cls.delete_atlas)
        cls.atlas.start()
        cls.hire()
        cls.sign_in()
        cls.category = cls.work("POST", "/categories", {"name": "Test"})["id"]

    @classmethod
    def delete_atlas(cls):
        cls.atlas.stop()
        # Has the passwords of the copy.
        (LOGS / "compose.env").unlink(missing_ok=True)

    @classmethod
    def hire(cls):
        token = cls.atlas.customer("employee")
        user = json.loads(base64.urlsafe_b64decode(token.split(".")[1] + "=="))["sub"]
        roles = ["INVENTORY_MANAGER", "ORDER_MANAGER", "WAREHOUSE_MANAGER", "PAYMENT_ADMIN"]
        run.call("PUT", f"/users/{user}/roles", {"roles": roles, "version": 0},
                 cls.atlas.login("admin@example.com"))

    @classmethod
    def sign_in(cls):
        """Before each test, because access tokens end after 10 minutes, and all tests together take longer."""
        cls.admin = cls.atlas.login("admin@example.com")
        cls.employee = cls.atlas.login("customer-employee@example.com")

    @classmethod
    def work(cls, method, path, body=None):
        return run.call(method, path, body, cls.employee, {"Idempotency-Key": str(uuid.uuid4())})

    def setUp(self):
        self.sign_in()
        warehouse = {"code": "TEST-" + uuid.uuid4().hex[:12].upper(), "name": self._testMethodName[:60]}
        self.warehouse = self.work("POST", "/warehouses", warehouse)["id"]
        self.stock = {}
        self.orders = {}

    # What people do

    def product(self, units):
        sku = "TEST-" + uuid.uuid4().hex[:12].upper()
        product = {"sku": sku, "name": sku, "description": "", "price": 20, "categoryId": self.category}
        self.work("POST", "/products", product)
        self.work("POST", "/stock/receipts",
                  {"warehouseId": self.warehouse, "sku": sku, "quantity": units, "reason": "Test"})
        self.stock[sku] = units
        return sku

    def customer(self):
        name = uuid.uuid4().hex
        return Customer(f"customer-{name}@example.com", self.atlas.customer(name))

    def customers(self, count):
        with concurrent.futures.ThreadPoolExecutor(8) as pool:
            return list(pool.map(lambda _: self.customer(), range(count)))

    def fill_cart(self, customer, sku):
        """Returns what the customer has to send to order this cart."""
        cart = run.call("PUT", f"/cart/items/{sku}", {"quantity": 1}, customer.token)
        return {"shippingAddress": ADDRESS, "paymentToken": "tok_approved",
                "expectedTotal": cart["totals"]["total"]["amount"]}

    def order(self, customer, body, key=None):
        """Like a good client, it repeats a request without an answer, with the same key."""
        headers = {"Idempotency-Key": key or str(uuid.uuid4())}

        def send():
            try:
                return run.call("POST", "/orders", body, customer.token, headers)
            except urllib.error.HTTPError as error:
                if error.code < 500:
                    raise AssertionError(error.msg) from error
                raise

        order = wait_until("an answer to the order", send)
        self.orders[order["id"]] = customer
        return order

    def buy(self, sku):
        customer = self.customer()
        return self.order(customer, self.fill_cart(customer, sku))

    def open_shop(self):
        """Prepares what the customers of the load test need."""
        skus = [self.product(1_000_000) for _ in range(5)]
        self.stock.clear()  # k6 does not tell us what it ordered.
        data = {"customers": [person.token for person in self.customers(40)], "skus": skus,
                "products": [item["id"] for item in run.call("GET", "/products?size=20")["items"]],
                "words": ["test"]}
        (LOGS / "data.json").write_text(json.dumps(data))

    def state(self, order):
        return self.work("GET", f"/managed-orders/{order}")["state"]

    def wait_for_state(self, order, state):
        wait_until(f"order {order} is {state}", lambda: self.state(order) == state)

    def warehouse_work(self, order, *steps):
        """The last step can have a body, such as the tracking number."""
        found = wait_until("the parcel arrives in the warehouse", lambda: [
            parcel["id"] for parcel in
            self.work("GET", f"/shipments?warehouseId={self.warehouse}&size=100")["items"]
            if parcel["orderId"] == order])
        for step, body in steps:
            self.work("POST", f"/shipments/{found[0]}/{step}", body)

    def ship(self, order):
        self.warehouse_work(order, ("pick", None), ("pack", None))
        # Happens as soon as the order is paid.
        self.wait_for_state(order, "READY_TO_SHIP")
        wait_until("the parcel may leave", lambda: self.try_to_ship(order))
        self.wait_for_state(order, "SHIPPED")

    def try_to_ship(self, order):
        self.warehouse_work(order, ("ship", {"carrier": "DHL", "trackingNumber": "TRACK-1"}))
        return True

    def subjects(self, customer):
        query = urllib.parse.urlencode({"query": f"to:{customer.email}", "limit": 100})
        found = run.call("GET", "/search?" + query, base=MAIL)["messages"]
        return sorted(message["Subject"] for message in found)

    # Backups

    def make_backup(self):
        self.atlas.docker("--profile", "backup", "up", "--detach", "--wait", "backup")
        self.atlas.docker("exec", "-T", "backup", "backup", "now")

    def sql(self, database, command):
        return self.atlas.docker("exec", "-T", "postgres", "psql", "-v", "ON_ERROR_STOP=1", "-U", "atlas",
                                 "-d", database, "-Atc", command).strip()

    def kill(self, *services):
        for service in services:
            self.atlas.processes[service].kill()
            self.atlas.processes[service].wait()

    def restore(self, moment):
        """Stops all services that still run, and starts all of them afterwards."""
        for process in self.atlas.processes.values():
            process.terminate()
        for process in self.atlas.processes.values():
            process.wait(60)
        seconds = restore.Databases([*self.atlas.compose, "--profile", "restore"]).restore(moment)
        print(f"(away for {seconds:.0f} s) ", end="", file=sys.stderr, flush=True)
        for service in run.SERVICES:
            self.atlas.start_service(service, wait=False)
        for service in run.SERVICES:
            self.atlas.wait_for(service)

    # What must be true at the end of every test

    def check_books(self):
        states = {}

        def finished():
            states.update({order: self.state(order) for order in self.orders})
            return not UNFINISHED & set(states.values())

        wait_until("all orders are finished", finished, 180)
        self.check_events()
        self.check_money(states)
        self.check_stock(states)
        self.check_emails(states)

    def check_events(self):
        """Nothing waits, and nothing was given up."""
        for service in EVENT_STATUS:
            def quiet():
                status = run.call("GET", f"{service}/events/status", token=self.admin)
                return status["unsent"] == 0 and all(
                    consumer["waiting"] == 0 for consumer in status["consumers"])

            wait_until(f"all events of {service or 'the core'} are handled", quiet)
            self.assertEqual([], run.call("GET", f"{service}/events/dead-letters", token=self.admin))

    def check_money(self, states):
        """Asks the payment provider, and not our own payment service."""
        for order, state in states.items():
            payments = run.call("GET", f"/authorizations?reference={order}", base=PROVIDER)
            active = [payment for payment in payments if payment["state"] != "VOIDED"]
            self.assertEqual(1 if state in PAID else 0, len(active), (order, state, payments))
            for payment in active:
                self.assertEqual("CAPTURED" if state in GONE | {"READY_TO_SHIP"} else "HELD",
                                 payment["state"], (order, state))

    def check_stock(self, states):
        kept = collections.Counter(states.values())
        paid = sum(kept[state] for state in PAID)
        gone = sum(kept[state] for state in GONE)
        # Each test sells one product, and one unit per order.
        for sku, units in self.stock.items():
            def numbers():
                stock = self.work("GET", f"/stock/{sku}")["warehouses"][0]
                return {"available": stock["available"], "onHand": stock["onHand"]}

            expected = {"available": units - paid, "onHand": units - gone}
            self.assertEqual(expected["available"], numbers()["available"])
            # A job corrects this a moment after a parcel has left.
            wait_until(f"the stock is {expected}", lambda: numbers() == expected)
        self.assertEqual([], self.work("GET", "/stock/discrepancies"))

    def check_emails(self, states):
        for order, customer in self.orders.items():
            first = "We received your order" if states[order] in PAID else None
            if first:
                wait_until(f"an email about {order}", lambda: first in self.subjects(customer))
                self.assertEqual(1, self.subjects(customer).count(first), "one email per order")

    # The tests

    def test_from_the_cart_to_the_door(self):
        order = self.buy(self.product(5))
        customer = self.orders[order["id"]]
        self.assertEqual("CONFIRMED", order["state"])

        self.ship(order["id"])
        self.warehouse_work(order["id"], ("deliver", None))
        self.wait_for_state(order["id"], "DELIVERED")

        parcel = run.call("GET", f"/orders/{order['id']}/shipment", token=customer.token)
        self.assertEqual("TRACK-1", parcel["trackingNumber"])
        wait_until("the customer has all emails", lambda: self.subjects(customer) == [
            "We received your order", "Your order is on its way", "Your order was delivered"])
        today = time.strftime("%Y-%m-%d", time.gmtime())
        report = self.work("GET", f"/reports/sales?from={today}&to={today}")
        self.assertGreaterEqual(report[0]["captured"], order["totals"]["total"]["amount"])
        self.check_books()

    def test_a_lost_parcel_is_refunded(self):
        order = self.buy(self.product(5))
        self.ship(order["id"])

        self.warehouse_work(order["id"], ("fail", {"reason": "Lost"}))

        self.wait_for_state(order["id"], "DELIVERY_FAILED")
        total = order["totals"]["total"]["amount"]
        wait_until("the money is back", lambda: [total] == [
            float(payment["refunded"]) for payment in
            run.call("GET", f"/authorizations?reference={order['id']}", base=PROVIDER)])
        wait_until("the customer knows it", lambda: "We sent you a refund" in self.subjects(
            self.orders[order["id"]]))
        self.check_books()

    def test_forty_people_want_the_last_ten(self):
        sku = self.product(10)
        people = self.customers(40)
        carts = [self.fill_cart(person, sku) for person in people]

        orders = together([
            lambda person=person, cart=cart: self.order(person, cart)
            for person, cart in zip(people, carts)])

        self.assertEqual({"CONFIRMED": 10, "REJECTED": 30},
                         collections.Counter(order["state"] for order in orders))
        self.check_books()

    def test_ten_clicks_are_one_order(self):
        sku, person = self.product(20), self.customer()
        cart, key = self.fill_cart(person, sku), str(uuid.uuid4())

        orders = together([lambda: self.order(person, cart, key)] * 10)

        self.assertEqual(1, len({order["id"] for order in orders}))
        self.check_books()

    def test_any_service_can_crash_while_customers_order(self):
        sku = self.product(1000)
        for service in ["core", "payment-service", "inventory-service", "fulfillment-service",
                        "notification-service"]:
            with self.subTest(service), concurrent.futures.ThreadPoolExecutor(12) as pool:
                people = self.customers(12)
                carts = [self.fill_cart(person, sku) for person in people]
                orders = []
                for person, cart in zip(people, carts):
                    orders.append(pool.submit(self.order, person, cart))
                    if len(orders) == 6:
                        # No time to finish anything.
                        self.atlas.processes[service].kill()
                        self.atlas.processes[service].wait()
                    time.sleep(0.1)
                self.atlas.start_service(service)
                for order in orders:
                    self.assertNotIn(order.result()["state"], {"REJECTED", "CANCELLED"})
        self.check_books()

    def test_kafka_is_down(self):
        sku = self.product(5)
        self.atlas.docker("pause", "kafka")
        try:
            order = self.buy(sku)
            self.assertEqual("CONFIRMED", order["state"])
        finally:
            self.atlas.docker("unpause", "kafka")

        self.ship(order["id"])
        self.check_books()

    def test_the_payment_provider_is_down(self):
        sku = self.product(5)
        self.atlas.docker("pause", "payment-simulator")
        try:
            order = self.buy(sku)
            self.assertEqual("INVENTORY_RESERVED", order["state"], "the stock waits for the money")
        finally:
            self.atlas.docker("unpause", "payment-simulator")

        self.wait_for_state(order["id"], "FULFILLMENT_PENDING")
        self.check_books()

    def test_the_disk_of_the_databases_is_lost(self):
        sku = self.product(50)
        self.make_backup()
        orders = [self.buy(sku)["id"] for _ in range(5)]
        self.ship(orders[0])

        self.atlas.docker("kill", "postgres")
        self.atlas.docker("rm", "--force", "postgres")
        run.subprocess.run(["docker", "volume", "rm", "atlas-load-test_postgres-data"], check=True,
                           capture_output=True)
        self.restore("latest")

        self.assertEqual("SHIPPED", self.state(orders[0]), "not even the last change is lost")
        self.ship(orders[1])
        self.check_books()

    def test_back_to_the_moment_before_a_mistake(self):
        """What happened after this moment is forgotten by us, but not by Kafka and the provider."""
        sku = self.product(50)
        self.make_backup()
        packed = self.buy(sku)["id"]
        self.wait_for_state(packed, "FULFILLMENT_PENDING")
        # Nobody has read the newest events yet, and one order has no payment yet.
        self.kill("payment-service", "notification-service")
        unpaid = self.buy(sku)["id"]
        self.kill("core")
        self.warehouse_work(packed, ("pick", None), ("pack", None))
        wait_until("Kafka has all events", lambda: "0" == self.sql(
            "fulfillment", "SELECT count(*) FROM platform.outbox_event WHERE sent_at IS NULL"))
        moment = datetime.datetime.fromisoformat(self.sql("atlas", "SELECT clock_timestamp()"))

        self.atlas.start_service("payment-service")
        self.atlas.start_service("core")
        self.wait_for_state(unpaid, "FULFILLMENT_PENDING")
        self.wait_for_state(packed, "READY_TO_SHIP")
        wait_until("the money is taken", lambda: "CAPTURED" == run.call(
            "GET", f"/authorizations?reference={packed}", base=PROVIDER)[0]["state"])
        forgotten = self.buy(sku)["id"]
        self.sql("payments", "TRUNCATE payments.payment CASCADE")
        self.restore(moment)

        del self.orders[forgotten]
        with self.assertRaises(urllib.error.HTTPError) as answer:
            self.state(forgotten)
        self.assertEqual(404, answer.exception.code)
        # The provider has the money already, and must not take it again.
        self.wait_for_state(packed, "READY_TO_SHIP")
        wait_until("the parcel may leave", lambda: self.try_to_ship(packed))
        self.wait_for_state(unpaid, "FULFILLMENT_PENDING")
        self.check_books()

    def test_a_normal_day_is_fast_enough(self):
        """Finds only big mistakes, because computers differ. load-test/run.py measures properly."""
        self.open_shop()
        run.shop(LOGS, 3, 20)  # Java is slow at first.

        result = run.shop(LOGS, 3, 20)

        self.assertEqual([], result["reasons"])
        for kind, slowest in run.SLOWEST_MS.items():
            self.assertLess(result[kind]["p95"], 3 * slowest, kind)
        self.check_books()


if __name__ == "__main__":
    unittest.main(verbosity=2, durations=10)
