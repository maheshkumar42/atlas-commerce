#!/usr/bin/env python3
"""Starts a small Kubernetes cluster in one Docker container, to try the deployment.

    scripts/cluster.py start       the cluster, with databases, Kafka and the payment simulator
    scripts/cluster.py password    shows how to sign in as administrator
    scripts/cluster.py stop        deletes the cluster with all of its data

Then scripts/deploy.py installs Atlas. It needs about 5 GB of memory for Docker. It changes nothing in
your other clusters or in ~/.kube: to use kubectl, pass "--kubeconfig target/cluster/atlas-cluster.yaml".
"""

import argparse
import base64
import json
import pathlib
import secrets
import subprocess
import sys
import time

ROOT = pathlib.Path(__file__).resolve().parent.parent
K3S = "rancher/k3s:v1.37.4-k3s1"


def run(*command, **options):
    done = subprocess.run(command, capture_output=True, text=True, **options)
    if done.returncode:
        raise RuntimeError(f"{' '.join(command)[:300]} failed:\n{(done.stderr or done.stdout)[-3000:]}")
    return done.stdout


class Cluster:
    def __init__(self, name="atlas-cluster", port=8088, api_port=6550, network=None, registries=None):
        self.name = name
        self.port = port
        self.api_port = api_port
        self.network = network
        # Content of the file with which k3s finds other registries.
        self.registries = registries
        self.kubeconfig = ROOT / "target/cluster" / f"{name}.yaml"

    def kubectl(self, *command, **options):
        return run("kubectl", "--kubeconfig", str(self.kubeconfig), *command, **options)

    def start(self):
        self.kubeconfig.parent.mkdir(parents=True, exist_ok=True)
        options = ["--network", self.network] if self.network else []
        if self.registries:
            file = self.kubeconfig.with_suffix(".registries")
            # It can contain a password.
            file.touch(mode=0o600)
            file.write_text(self.registries)
            options += ["--volume", f"{file}:/etc/rancher/k3s/registries.yaml:ro"]
        # Kubernetes in a container needs rights that we refuse to everything else ("privileged").
        run("docker", "run", "--detach", "--name", self.name, "--privileged", "--memory", "6g",
            "--tmpfs", "/run", "--tmpfs", "/var/run",
            "--volume", f"{self.name}:/var/lib/rancher/k3s",
            "--publish", f"127.0.0.1:{self.port}:80", "--publish", f"127.0.0.1:{self.api_port}:6443",
            *options, K3S, "server", "--disable", "metrics-server", "--node-name", self.name)
        self.wait(self.save_kubeconfig, "Kubernetes")
        self.wait(lambda: self.kubectl("get", "serviceaccount", "default"), "Kubernetes")
        for folder in ["atlas", "trial-data"]:
            self.kubectl("apply", "--filename", str(ROOT / f"deploy/{folder}/namespace.yaml"))
        self.create_secrets()
        manifests = run("kubectl", "kustomize", "--load-restrictor", "LoadRestrictionsNone",
                        str(ROOT / "deploy/trial-data"))
        self.kubectl("apply", "--filename", "-", input=manifests)
        try:
            self.kubectl("wait", "deployment", "--all", "--for", "condition=Available",
                         "--namespace", "atlas-data", "--timeout", "300s")
        except RuntimeError as error:
            raise RuntimeError(f"Something did not start within 5 minutes:\n{self.reasons()}") from error

    def reasons(self):
        """What Kubernetes says about everything that does not run."""
        found = [self.kubectl("get", "pods", "--all-namespaces", "--output", "wide"),
                 self.kubectl("get", "events", "--all-namespaces", "--field-selector", "type=Warning",
                              "--sort-by", ".lastTimestamp")[-5000:]]
        for pod in json.loads(self.kubectl("get", "pods", "--namespace", "atlas-data", "--output", "json"))["items"]:
            if not all(status["ready"] for status in pod["status"].get("containerStatuses", [{"ready": False}])):
                name = pod["metadata"]["name"]
                try:
                    found.append(self.kubectl("logs", name, "--namespace", "atlas-data", "--tail", "20"))
                except RuntimeError as error:
                    # It never started, so it has no log.
                    found.append(str(error))
        return "\n".join(found)

    def save_kubeconfig(self):
        config = run("docker", "exec", self.name, "cat", "/etc/rancher/k3s/k3s.yaml")
        self.kubeconfig.touch(mode=0o600)
        self.kubeconfig.write_text(config.replace("127.0.0.1:6443", f"127.0.0.1:{self.api_port}"))

    @staticmethod
    def wait(action, what, seconds=120):
        end = time.time() + seconds
        while True:
            try:
                return action()
            except RuntimeError:
                if time.time() > end:
                    print(f"{what} did not start within {seconds} seconds.", file=sys.stderr)
                    raise
                time.sleep(1)

    def create_secrets(self):
        key = subprocess.run(
            "openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 2>/dev/null"
            " | openssl pkcs8 -topk8 -nocrypt -outform DER",
            shell=True, capture_output=True, check=True).stdout
        database = secrets.token_hex(16)
        values = {
            "DB_PASSWORD": database,
            "JWT_PRIVATE_KEY": base64.b64encode(key).decode(),
            "CORE_SERVICE_SECRET": secrets.token_hex(32),
            "NOTIFICATION_SERVICE_SECRET": secrets.token_hex(32),
            "ADMIN_EMAIL": "admin@example.com",
            "ADMIN_PASSWORD": secrets.token_urlsafe(16),
        }
        self.create_secret("atlas", values)
        self.create_secret("atlas-data", {"DB_PASSWORD": database})

    def create_secret(self, namespace, values):
        # Not as arguments, because other programs could see those.
        secret = {"apiVersion": "v1", "kind": "Secret", "stringData": values,
                  "metadata": {"name": "atlas", "namespace": namespace}}
        self.kubectl("apply", "--filename", "-", input=json.dumps(secret))

    def secret(self, name):
        value = self.kubectl("get", "secret", "atlas", "--namespace", "atlas",
                             "--output", f"jsonpath={{.data.{name}}}")
        return base64.b64decode(value).decode()

    def stop(self):
        run("docker", "rm", "--force", "--volumes", self.name)
        run("docker", "volume", "rm", "--force", self.name)
        self.kubeconfig.unlink(missing_ok=True)
        self.kubeconfig.with_suffix(".registries").unlink(missing_ok=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__,
                                     formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("action", choices=["start", "password", "stop"])
    action = parser.parse_args().action
    cluster = Cluster()
    try:
        if action == "start":
            print("Starting the cluster. The first time, this takes a few minutes ...", flush=True)
            cluster.start()
            print("It runs. Install Atlas with: scripts/deploy.py")
        elif action == "password":
            print(f"{cluster.secret('ADMIN_EMAIL')}   {cluster.secret('ADMIN_PASSWORD')}")
        else:
            cluster.stop()
    except RuntimeError as error:
        sys.exit(str(error))


if __name__ == "__main__":
    main()
