#!/usr/bin/env python3
"""Updates Atlas in a real Kubernetes cluster while customers use it.

    system-tests/test_deployment.py --images ghcr.io/maheshkumar42/atlas --old main --new <commit>

It starts its own cluster, see scripts/cluster.py, and deletes it afterwards. CI runs this before a
version becomes "main".
"""

import argparse
import base64
import collections
import json
import pathlib
import sys
import threading
import time
import unittest
import urllib.error
import uuid

sys.dont_write_bytecode = True
ROOT = pathlib.Path(__file__).resolve().parent.parent
sys.path[:0] = [str(ROOT / "scripts"), str(ROOT / "load-test")]
import run  # noqa: E402
from cluster import Cluster  # noqa: E402
from deploy import Deployment, Failed  # noqa: E402

GATEWAY = "http://localhost:8089/api/v1"
ADDRESS = {"recipient": "System Test", "line1": "1 Main St", "city": "Austin", "region": "TX",
           "postalCode": "78701", "country": "US"}
options = argparse.Namespace()


def call(method, path, body=None, token=None, key=None):
    return run.call(method, path, body, token, {"Idempotency-Key": key or str(uuid.uuid4())}, GATEWAY)


class Customers:
    """They look at products and order all the time, and never try again after an error."""

    def __init__(self, test):
        self.test = test
        self.problems = []
        self.orders = []
        self.looks = 0
        self.stop = threading.Event()
        self.threads = [threading.Thread(target=self.repeat, args=(self.order, 1)),
                        threading.Thread(target=self.repeat, args=(self.order, 1)),
                        threading.Thread(target=self.repeat, args=(self.look, 0.1))]

    def __enter__(self):
        for thread in self.threads:
            thread.start()
        return self

    def __exit__(self, *_):
        # Some time after the update, because old copies stop only now.
        time.sleep(20)
        self.stop.set()
        for thread in self.threads:
            thread.join()

    def repeat(self, action, pause):
        customer = self.test.customer()
        while not self.stop.wait(pause):
            try:
                action(customer)
            except OSError as error:
                self.problems.append(f"{time.strftime('%H:%M:%S')} {action.__name__}: {error!r} "
                                     f"{getattr(error, 'msg', '')}")

    def look(self, customer):
        call("GET", "/products?size=5")
        call("GET", "/orders", token=customer)
        self.looks += 1

    def order(self, customer):
        cart = call("PUT", f"/cart/items/{self.test.sku}", {"quantity": 1}, customer)
        body = {"shippingAddress": ADDRESS, "paymentToken": "tok_approved",
                "expectedTotal": cart["totals"]["total"]["amount"]}
        self.orders.append(call("POST", "/orders", body, customer)["id"])


class DeploymentTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.cluster = Cluster("atlas-test-cluster", 8089, 6551, options.network, options.registries)
        cls.addClassCleanup(cls.cluster.stop)
        print("Starting the cluster ...", flush=True)
        cls.cluster.start()
        cls.old = cls.install(options.old)
        cls.cluster.wait(cls.answers, "Atlas")
        cls.admin = cls.login("admin@example.com", cls.cluster.secret("ADMIN_PASSWORD"))
        cls.employee = cls.hire()
        cls.sku = cls.add_product()

    @classmethod
    def install(cls, version, environment="normal", timeout=180):
        print(f"Installing {version} ...", flush=True)
        return Deployment(cls.cluster.kubeconfig, options.images,
                          f"system-tests/environments/{environment}", timeout).install(version)

    @staticmethod
    def answers():
        try:
            return call("GET", "/products")
        except OSError as error:
            raise RuntimeError(str(error)) from error

    @staticmethod
    def login(email, password):
        return call("POST", "/auth/login", {"email": email, "password": password})["accessToken"]

    @classmethod
    def customer(cls):
        email = f"{uuid.uuid4().hex}@example.com"
        password = uuid.uuid4().hex
        call("POST", "/auth/register", {"email": email, "password": password})
        return cls.login(email, password)

    @classmethod
    def hire(cls):
        email, password = f"{uuid.uuid4().hex}@example.com", uuid.uuid4().hex
        call("POST", "/auth/register", {"email": email, "password": password})
        token = cls.login(email, password)
        user = json.loads(base64.urlsafe_b64decode(token.split(".")[1] + "=="))["sub"]
        call("PUT", f"/users/{user}/roles",
             {"roles": ["INVENTORY_MANAGER", "ORDER_MANAGER"], "version": 0}, cls.admin)
        cls.employee_account = (email, password)
        return cls.login(email, password)

    @classmethod
    def add_product(cls):
        category = call("POST", "/categories", {"name": "Test"}, cls.employee)["id"]
        warehouse = call("POST", "/warehouses", {"code": "TEST", "name": "Test"}, cls.employee)["id"]
        call("POST", "/products", {"sku": "TEST-1", "name": "Test", "description": "", "price": 20,
                                   "categoryId": category}, cls.employee)
        call("POST", "/stock/receipts", {"warehouseId": warehouse, "sku": "TEST-1", "quantity": 100000,
                                         "reason": "Test"}, cls.employee)
        return "TEST-1"

    def images(self):
        """Which image each service uses, and how many copies are ready."""
        return {name: (deployment["spec"]["template"]["spec"]["containers"][0]["image"],
                       deployment["status"].get("readyReplicas"))
                for name, deployment in Deployment(self.cluster.kubeconfig, options.images).deployments().items()}

    def check(self, customers):
        """Nobody noticed anything, and every order is paid once and goes to the warehouse."""
        print(f"{len(customers.orders)} orders, {customers.looks} looks, "
              f"{len(customers.problems)} problems", flush=True)
        self.assertEqual([], customers.problems)
        self.assertGreater(len(customers.orders), 20)
        # Access tokens end after 10 minutes, and updates can take that long.
        employee = self.login(*self.employee_account)
        end = time.time() + 60
        while True:
            states = collections.Counter(
                call("GET", f"/managed-orders/{order}", token=employee)["state"] for order in customers.orders)
            if set(states) == {"FULFILLMENT_PENDING"}:
                break
            self.assertLess(time.time(), end, states)
            time.sleep(2)
        for order in customers.orders:
            self.assertEqual(["HELD"], [payment["state"] for payment in self.payments(order)], order)

    def payments(self, order):
        return json.loads(self.cluster.kubectl(
            "get", "--raw", "/api/v1/namespaces/atlas-data/services/payment-simulator:8090/proxy"
            f"/v1/authorizations?reference={order}"))

    def test_customers_notice_no_update(self):
        before = self.images()

        with self.subTest("a new version"), Customers(self) as customers:
            self.install(options.new)
        with self.subTest("a new version"):
            self.check(customers)
            new = self.images()
            self.assertEqual(options.new, self.version())

        with self.subTest("a version that does not start"), Customers(self) as customers:
            with self.assertRaises(Failed):
                self.install(options.new, "broken", 40)
        with self.subTest("a version that does not start"):
            self.check(customers)
            self.assertEqual(new, self.images())
            self.assertEqual(options.new, self.version())

        with self.subTest("the way back"), Customers(self) as customers:
            self.install(self.old)
        with self.subTest("the way back"):
            self.check(customers)
            self.assertEqual(before, self.images())
            self.assertEqual(self.old, self.version())

    def version(self):
        return Deployment(self.cluster.kubeconfig, options.images).versions()["version"]


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--images", required=True)
    parser.add_argument("--old", required=True)
    parser.add_argument("--new", required=True)
    parser.add_argument("--network", help="a Docker network for the cluster")
    parser.add_argument("--registries", type=lambda path: pathlib.Path(path).read_text(),
                        help="a registries.yaml for k3s")
    options = parser.parse_args()
    unittest.main(argv=sys.argv[:1], verbosity=2)
