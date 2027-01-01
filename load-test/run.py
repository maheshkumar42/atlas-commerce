#!/usr/bin/env python3
"""Measures how much load Atlas can take on this computer.

    ./mvnw package -DskipTests && load-test/run.py

It starts its own copy of Atlas with its own databases and ports, adds products and customers, and
then sends more and more customers until Atlas cannot keep up. In the end, it deletes everything that
it started. Your development data is not touched.

To compare two versions, run it for each with "--jars" and the folder of the other version. Close
other programs, and run each version at least twice, in turns: the numbers of one run can be wrong
by a factor of two when the computer is busy or has little free memory.
"""

import argparse
import base64
import collections
import concurrent.futures
import json
import os
import pathlib
import re
import secrets
import subprocess
import sys
import tempfile
import time
import urllib.error
import urllib.parse
import urllib.request
import uuid

HERE = pathlib.Path(__file__).resolve().parent
ROOT = HERE.parent
K6 = "grafana/k6:2.4.0"
SERVICES = {
    # Service: its port, the variable for the port, and its database.
    "gateway": (28080, "GATEWAY_PORT", None),
    "notification-service": (28081, "NOTIFICATION_SERVICE_PORT", "notifications"),
    "core": (28082, "CORE_PORT", "atlas"),
    "payment-service": (28083, "PAYMENT_SERVICE_PORT", "payments"),
    "fulfillment-service": (28084, "FULFILLMENT_SERVICE_PORT", "fulfillment"),
    "catalog-service": (28085, "CATALOG_SERVICE_PORT", "catalog"),
    "inventory-service": (28086, "INVENTORY_SERVICE_PORT", "inventory"),
    "identity-service": (28087, "IDENTITY_SERVICE_PORT", "identity"),
}
# With "--copies", these run in containers. The gateway always has one copy, because nothing shares
# the requests among several.
IN_CONTAINERS = ("gateway", "core", "catalog-service")
GATEWAY = "http://localhost:28080/api/v1"
CUSTOMERS = 400
SKUS = 40
# Atlas keeps up if requests rarely fail, and 95% are faster than these.
MOST_FAILED = 0.01
SLOWEST_MS = {"product": 200, "search": 500, "newest": 500, "cart": 500, "add": 500, "order": 1500}


def call(method, path, body=None, token=None, headers=None, base=GATEWAY):
    headers = {"Content-Type": "application/json", **(headers or {})}
    if token:
        headers["Authorization"] = "Bearer " + token
    data = None if body is None else json.dumps(body).encode()
    request = urllib.request.Request(base + path, data, headers, method=method)
    try:
        with urllib.request.urlopen(request, timeout=40) as answer:
            content = answer.read()
            return json.loads(content) if content else None
    except urllib.error.HTTPError as error:
        with error:
            error.msg = f"{method} {path}: {error.read().decode()[:300]}"
        raise


class Atlas:
    """A copy of Atlas that exists only during the test."""

    def __init__(self, jars, folder, copies=0, cpus=0, dashboards=False):
        self.dashboards = dashboards
        self.copies = copies
        self.jars = jars
        self.folder = folder
        self.processes = {}
        self.password = secrets.token_urlsafe(16)
        key = subprocess.run(
            "openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 2>/dev/null"
            " | openssl pkcs8 -topk8 -nocrypt -outform DER",
            shell=True, capture_output=True, check=True,
        ).stdout
        self.settings = {
            "DB_USERNAME": "atlas",
            "DB_PASSWORD": secrets.token_hex(16),
            "JWT_PRIVATE_KEY": base64.b64encode(key).decode(),
            "CORE_SERVICE_SECRET": secrets.token_hex(32),
            "NOTIFICATION_SERVICE_SECRET": secrets.token_hex(32),
            "ADMIN_EMAIL": "admin@example.com",
            "ADMIN_PASSWORD": self.password,
            "COPY_CPUS": str(cpus),
        }
        for name in IN_CONTAINERS:
            self.settings[name.upper().replace("-", "_") + "_JAR"] = str(self.jar(name))
        env = folder / "compose.env"
        env.write_text("".join(f"{name}={value}\n" for name, value in self.settings.items()))
        self.compose = [
            "docker", "compose", "--project-name", "atlas-load-test", "--env-file", str(env),
            "--file", str(ROOT / "compose.yaml"), "--file", str(HERE / "compose.yaml"),
            "--profile", "monitoring", "--profile", "app", "--profile", "backup",
        ]

    def docker(self, *command, **options):
        done = subprocess.run([*self.compose, *command], capture_output=True, text=True, **options)
        if done.returncode:
            raise RuntimeError(f"docker compose {' '.join(command)} failed:\n{done.stderr[-2000:]}")
        return done.stdout

    def start(self):
        print("Starting Atlas ...", flush=True)
        self.docker("up", "--detach", "--wait",
                    "postgres", "redis", "kafka", "mail", "payment-simulator", "prometheus",
                    *(["tempo", "grafana"] if self.dashboards else []))
        # The others need its public key.
        self.start_service("identity-service")
        processes = [name for name in SERVICES if not self.copies or name not in IN_CONTAINERS]
        for name in processes:
            if name != "identity-service":
                self.start_service(name, wait=False)
        for name in processes:
            self.wait_for(name)
        if self.copies:
            self.start_containers()

    def start_containers(self):
        """Also replaces copies that have stopped."""
        self.docker("up", "--detach", "--wait", "--no-deps", "--no-recreate",
                    "--scale", f"core={self.copies}", "--scale", f"catalog-service={self.copies}",
                    *IN_CONTAINERS)

    def jar(self, name):
        jars = list((self.jars / name / "target").glob("atlas-*.jar"))
        if len(jars) != 1:
            sys.exit(f"Build Atlas first: ./mvnw package -DskipTests ({name} has no JAR file)")
        return jars[0].resolve()

    def start_service(self, name, wait=True):
        port, _, _ = SERVICES[name]
        env = {
            **os.environ,
            **self.settings,
            "SPRING_PROFILES_ACTIVE": "prod",
            # Not "localhost", because that means a forgotten setting in production.
            "REDIS_HOST": "127.0.0.1",
            "MAIL_HOST": "127.0.0.1",
            "KAFKA_SERVERS": "127.0.0.1:29092",
            "SPRING_DATA_REDIS_PORT": "26379",
            "MAIL_PORT": "21025",
            "PAYMENT_PROVIDER_URL": "http://127.0.0.1:28090",
            "METRICS_ENABLED": "true",
            "METRICS_URL": "http://127.0.0.1:29090/api/v1/otlp/v1/metrics",
            "MANAGEMENT_OTLP_METRICS_EXPORT_STEP": "5s",
            "TRACING_ENABLED": str(self.dashboards).lower(),
            "TRACING_URL": "http://127.0.0.1:24318/v1/traces",
            # All customers of the test have the same IP address.
            "ATLAS_RATELIMIT_REQUESTSPERMINUTE": "100000000",
            "ATLAS_RATELIMIT_AUTHREQUESTSPERMINUTE": "100000000",
        }
        for other, (other_port, port_name, database) in SERVICES.items():
            env[port_name] = str(other_port)
            env[other.upper().replace("-", "_") + "_URL"] = f"http://127.0.0.1:{other_port}"
            if database:
                url = "DB_URL" if other == "core" else other.split("-")[0].upper() + "_DB_URL"
                env[url] = f"jdbc:postgresql://127.0.0.1:25432/{database}"
        # Adds to the log of an earlier start.
        with open(self.folder / f"{name}.log", "a") as log:
            self.processes[name] = subprocess.Popen(
                # The same memory every time, so that results can be compared.
                ["java", "-Xms256m", "-Xmx256m", "-jar", str(self.jar(name))],
                env=env, cwd=self.folder, stdout=log, stderr=subprocess.STDOUT,
            )
        if wait:
            self.wait_for(name)

    def wait_for(self, name):
        end = time.time() + 120
        while time.time() < end:
            if self.processes[name].poll() is not None:
                break
            try:
                call("GET", "/actuator/health/readiness", base=f"http://localhost:{SERVICES[name][0]}")
                return
            except OSError:
                time.sleep(0.5)
        log = (self.folder / f"{name}.log").read_text()[-3000:]
        raise RuntimeError(f"{name} did not start:\n{log}")

    def login(self, email):
        return call("POST", "/auth/login", {"email": email, "password": self.password})["accessToken"]

    def customer(self, number):
        email = f"customer-{number}@example.com"
        call("POST", "/auth/register", {"email": email, "password": self.password})
        return self.login(email)

    def add_data(self):
        print("Adding 200,000 products and 400 customers ...", flush=True)
        with open(ROOT / "scripts" / "sample-products.sql") as products:
            self.docker("exec", "-T", "postgres", "psql", "-v", "ON_ERROR_STOP=1", "-q",
                        "-U", "atlas", "-d", "catalog", stdin=products)
        admin = self.login("admin@example.com")
        # Nobody can change their own roles.
        token = self.customer("manager")
        user = json.loads(base64.urlsafe_b64decode(token.split(".")[1] + "=="))["sub"]
        version = call("GET", f"/users/{user}", token=admin)["version"]
        call("PUT", f"/users/{user}/roles",
             {"roles": ["INVENTORY_MANAGER"], "version": version}, admin)
        manager = self.login("customer-manager@example.com")
        category = call("POST", "/categories", {"name": "Load test"}, manager)["id"]
        warehouse = call("POST", "/warehouses", {"code": "LOAD", "name": "Load test"}, manager)["id"]
        skus = [f"LOAD-{n}" for n in range(SKUS)]
        products = []
        for sku in skus:
            product = {"sku": sku, "name": sku, "description": "", "price": 20, "categoryId": category}
            products.append(call("POST", "/products", product, manager)["id"])
            receipt = {"warehouseId": warehouse, "sku": sku, "quantity": 1_000_000, "reason": "Load test"}
            call("POST", "/stock/receipts", receipt, manager, {"Idempotency-Key": str(uuid.uuid4())})
        for page in range(5):
            found = call("GET", f"/products?size=100&page={page}")["items"]
            products += [product["id"] for product in found]
        with concurrent.futures.ThreadPoolExecutor(8) as pool:
            customers = list(pool.map(self.customer, range(CUSTOMERS)))
        words = ["shirt", "lamp 12", "kettle 77", "watch 1500", "premium chair", "backpack 4"]
        self.data = {
            "customers": customers, "skus": skus, "products": products,
            "words": [urllib.parse.quote(word) for word in words],
        }
        (self.folder / "data.json").write_text(json.dumps(self.data))

    def processor_seconds(self):
        """How long each part of Atlas has used a processor since it started."""
        used = {}
        for name, process in self.processes.items():
            time_used = subprocess.run(["ps", "-o", "time=", "-p", str(process.pid)],
                                       capture_output=True, text=True, check=True).stdout
            seconds = 0.0
            for part in re.split("[:-]", time_used.strip()):
                seconds = seconds * 60 + float(part)
            used[name] = seconds
        containers = ["postgres", "kafka", "redis", "payment-simulator"]
        for name in containers + (list(IN_CONTAINERS) if self.copies else []):
            used[name] = 0.0
            for container in self.docker("ps", "--quiet", name).split():
                usage = subprocess.run(
                    ["docker", "exec", container, "cat", "/sys/fs/cgroup/cpu.stat"],
                    capture_output=True, text=True, check=True).stdout
                used[name] += int(usage.split()[1]) / 1_000_000
        return used

    def ask(self, query):
        answer = call("GET", "/api/v1/query?" + urllib.parse.urlencode({"query": query}),
                      base="http://localhost:29090")
        return {found["metric"].get("job", "")[len("atlas-"):]: float(found["value"][1])
                for found in answer["data"]["result"]}

    def stop(self):
        print("Deleting the copy ...", flush=True)
        for process in self.processes.values():
            process.terminate()
        for process in self.processes.values():
            process.wait(30)
        self.docker("down", "--volumes")


def shop(folder, orders, seconds, copies=0):
    """Runs k6, and returns the numbers for each kind of request."""
    if copies:
        network, gateway = ["--network", "atlas-load-test_default"], "http://gateway:8080"
    else:
        # Docker on Linux does not know this name.
        network = ["--add-host", "host.docker.internal:host-gateway"]
        gateway = "http://host.docker.internal:28080"
    output = subprocess.run(
        [
            "docker", "run", "--rm", "--memory", "512m", *network,
            "--volume", f"{HERE}:/test:ro", "--volume", f"{folder}:/run/",
            "--env", f"URL={gateway}/api/v1",
            "--env", f"ORDERS={orders}", "--env", f"DURATION={seconds}s",
            K6, "run", "--quiet", "--summary-export", "/run/summary.json", "/test/shop.js",
        ],
        check=True, capture_output=True, text=True,
    ).stderr
    metrics = json.loads((folder / "summary.json").read_text())["metrics"]
    result = {}
    for name in SLOWEST_MS:
        times = metrics[f"http_req_duration{{name:{name}}}"]
        failed = metrics[f"http_req_failed{{name:{name}}}"]
        result[name] = {
            "median": round(times["med"]), "p95": round(times["p(95)"]), "p99": round(times["p(99)"]),
            "failed": failed["value"],
        }
    result["requests"] = round(metrics["http_reqs"]["count"] / seconds)
    result["reasons"] = collections.Counter(re.findall(r"FAILED (.*?)\"", output)).most_common(5)
    result["dropped"] = metrics.get("dropped_iterations", {}).get("count", 0)
    return result


def problems(result):
    found = [f"{name} is too slow" for name, slowest in SLOWEST_MS.items()
             if result[name]["p95"] > slowest]
    found += [f"{name} fails" for name in SLOWEST_MS if result[name]["failed"] > MOST_FAILED]
    if result["dropped"]:
        found.append("customers had to wait")
    return found


def show(orders, result):
    print(f"\n{orders} orders and {result['requests']} requests per second")
    print(f"  {'':10}{'median':>9}{'95%':>9}{'99%':>9}{'failed':>9}")
    for name in SLOWEST_MS:
        row = result[name]
        print(f"  {name:10}{row['median']:>6} ms{row['p95']:>6} ms{row['p99']:>6} ms{row['failed']:>9.1%}")
    cpu = "  ".join(f"{name} {used:.1f}" for name, used in
                    sorted(result["cpu"].items(), key=lambda item: -item[1]) if used >= 0.05)
    print(f"  Processors in use: {cpu}")
    waiting = "  ".join(f"{name} {n:.0f}" for name, n in result["waiting"].items() if n)
    print(f"  Requests waiting for a database connection: {waiting or 'none'}")
    for reason, count in result["reasons"]:
        print(f"  {count} times: {reason}")
    print(f"  Result: {', '.join(result['problems']) or 'Atlas keeps up'}", flush=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__,
                                     formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--jars", type=pathlib.Path, default=ROOT, help="folder of the version to test")
    parser.add_argument("--copies", type=int, default=0,
                        help="run so many copies of the core and the catalog service, in containers")
    parser.add_argument("--cpus", type=float, default=0,
                        help="processors for each of these copies, so that they are the limit, and not"
                        " this computer")
    parser.add_argument("--orders", default="5,10,20,30,40,60,80,120", help="orders per second, step by step")
    parser.add_argument("--seconds", type=int, default=15, help="how long each step takes")
    parser.add_argument("--warm-up", type=int, default=75, help="seconds before the first step")
    parser.add_argument("--save", type=pathlib.Path, help="writes all numbers to this JSON file")
    options = parser.parse_args()

    with tempfile.TemporaryDirectory(prefix="atlas-load-", ignore_cleanup_errors=True) as name:
        folder = pathlib.Path(name).resolve()
        # k6 runs as another user.
        folder.chmod(0o777)
        atlas = Atlas(options.jars.resolve(), folder, options.copies, options.cpus)
        results = {}
        try:
            atlas.start()
            atlas.add_data()
            # Java compiles code only when it is used often. Without this, a request takes 5 times longer.
            print(f"Warming up for {options.warm_up} seconds ...", flush=True)
            shop(folder, 15, options.warm_up, options.copies)
            for orders in map(int, options.orders.split(",")):
                before, start = atlas.processor_seconds(), time.time()
                result = shop(folder, orders, options.seconds, options.copies)
                after, passed = atlas.processor_seconds(), time.time() - start
                result["cpu"] = {name: round((after[name] - before[name]) / passed, 2) for name in after}
                window = f"[{options.seconds}s]"
                result["waiting"] = atlas.ask(
                    f"max by (job) (max_over_time(hikaricp_connections_pending{window}))")
                result["problems"] = problems(result)
                results[orders] = result
                show(orders, result)
                if result["problems"]:
                    break
            good = [orders for orders, result in results.items() if not result["problems"]]
            print(f"\nAtlas keeps up with {max(good, default=0)} orders per second.")
        finally:
            atlas.stop()
    if options.save:
        options.save.write_text(json.dumps(results, indent=2) + "\n")


if __name__ == "__main__":
    main()
