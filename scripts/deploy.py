#!/usr/bin/env python3
"""Installs a version of Atlas in a Kubernetes cluster, or updates it, while customers use it.

    scripts/deploy.py                the newest published version
    scripts/deploy.py <commit>       this version, newer or older
    scripts/deploy.py --back         the version before the current one
    scripts/deploy.py --show         what runs now

One service after the other is replaced, and only those that changed. If one does not start, all that
were already replaced go back, and the program ends with an error. Without "--kubeconfig", it uses the
cluster of scripts/cluster.py, and never the one that kubectl would choose.
"""

import argparse
import json
import pathlib
import shutil
import subprocess
import sys

sys.dont_write_bytecode = True
ROOT = pathlib.Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "scripts"))
from cluster import Cluster, run  # noqa: E402

# Those that others call go first.
SERVICES = ["catalog-service", "identity-service", "inventory-service", "payment-service",
            "fulfillment-service", "notification-service", "core", "gateway"]
NAME = "app.kubernetes.io/name"


class Failed(Exception):
    pass


class Deployment:
    def __init__(self, kubeconfig, images, environment="deploy/trial", timeout=180):
        self.kubeconfig = str(kubeconfig)
        self.images = images
        self.environment = environment
        self.timeout = timeout
        self.work = ROOT / "target/deploy"

    def kubectl(self, *command, **options):
        return run("kubectl", "--kubeconfig", self.kubeconfig, "--namespace", "atlas", *command, **options)

    def versions(self):
        found = json.loads(self.kubectl("get", "configmap", "deployed", "--ignore-not-found",
                                        "--output", "json") or "{}")
        return found.get("data", {})

    def deployments(self):
        found = json.loads(self.kubectl("get", "deployments", "--output", "json"))["items"]
        return {deployment["metadata"]["name"]: deployment for deployment in found}

    def digest(self, service, version):
        """A tag can move. This cannot, and it is the same if a service did not change."""
        return run("docker", "buildx", "imagetools", "inspect", f"{self.images}-{service}:{version}",
                   "--format", "{{.Manifest.Digest}}").strip()

    def resolve(self, version):
        """Finds the commit that is now "main", because that tag will soon mean another version."""
        if version != "main":
            return version
        newest = {service: self.digest(service, "main") for service in SERVICES}
        branch = "origin/main" if self.known("origin/main") else "HEAD"
        for commit in run("git", "rev-list", "--max-count", "300", branch, cwd=ROOT).split():
            try:
                if all(self.digest(service, commit) == digest for service, digest in newest.items()):
                    return commit
            except RuntimeError:
                # Nothing was published for this commit, for example because only full runs of CI publish.
                continue
        print('I do not know the commit of "main". Maybe "git fetch" helps.', file=sys.stderr)
        return version

    @staticmethod
    def known(name):
        return subprocess.run(["git", "cat-file", "-e", name], cwd=ROOT, capture_output=True).returncode == 0

    def files(self, version):
        """Settings belong to a version too, so an old version comes with its old ones."""
        shutil.rmtree(self.work, ignore_errors=True)
        self.work.mkdir(parents=True)
        if not self.known(f"{version}:{self.environment}"):
            return ROOT
        archive = self.work / "files.tar"
        run("git", "archive", "--output", str(archive), version, "deploy",
            str(pathlib.PurePath(self.environment).parent), cwd=ROOT)
        run("tar", "-xf", str(archive), "-C", str(self.work))
        return self.work

    def manifests(self, version):
        source = self.files(version) / self.environment
        folder = self.work / "version"
        folder.mkdir()
        (folder / "kustomization.yaml").write_text(json.dumps({
            "apiVersion": "kustomize.config.k8s.io/v1beta1",
            "kind": "Kustomization",
            "resources": [str(source.relative_to(folder, walk_up=True))],
            "images": [{"name": service, "newName": f"{self.images}-{service}",
                        "digest": self.digest(service, version)} for service in SERVICES],
        }))
        return run("kubectl", "kustomize", str(folder))

    def apply(self, manifests, selector):
        self.kubectl("apply", "--filename", "-", "--selector", selector, input=manifests)

    def wait(self, service):
        self.kubectl("rollout", "status", f"deployment/{service}", "--timeout", f"{self.timeout}s")

    def install(self, version):
        """Returns the version that runs now."""
        version = self.resolve(version)
        before = self.deployments()
        manifests = self.manifests(version)
        self.apply(manifests, f"!{NAME}")
        if not before:
            # Nobody uses it yet, so all can start at the same time.
            self.apply(manifests, NAME)
        replaced = []
        for service in SERVICES:
            old = before.get(service)
            try:
                self.apply(manifests, f"{NAME}={service}")
                if old and self.deployments()[service]["spec"]["template"] == old["spec"]["template"]:
                    print(f"{service}: unchanged", flush=True)
                    continue
                if old:
                    replaced.append((service, old["metadata"]["annotations"]["deployment.kubernetes.io/revision"]))
                self.wait(service)
                print(f"{service}: runs", flush=True)
            except RuntimeError as error:
                print(f"{service}: FAILED\n{error}\n{self.reasons(service)}", file=sys.stderr, flush=True)
                self.go_back(replaced)
                raise Failed(f"{version} was not installed.") from error
        self.remember(version)
        return version

    def reasons(self, service):
        """What Kubernetes says, and the end of the log of the newest copy, which does not start."""
        try:
            events = json.loads(self.kubectl("get", "events", "--field-selector", "type=Warning",
                                             "--output", "json"))["items"]
            found = {event["message"][:500] for event in events
                     if event["involvedObject"]["name"].startswith(service)}
            pods = json.loads(self.kubectl("get", "pods", "--selector", f"{NAME}={service}",
                                           "--output", "json"))["items"]
            if pods:
                newest = max(pods, key=lambda pod: pod["metadata"]["creationTimestamp"])
                found.add(self.kubectl("logs", newest["metadata"]["name"], "--tail", "5")[-3000:])
            return "\n".join(sorted(found))
        except RuntimeError as error:
            return f"No reasons found: {error}"

    def go_back(self, replaced):
        for service, revision in reversed(replaced):
            print(f"{service}: goes back", flush=True)
            self.kubectl("rollout", "undo", f"deployment/{service}", "--to-revision", revision)
            self.wait(service)

    def remember(self, version):
        now = self.versions()
        if version != now.get("version"):
            data = {"version": version, "previous": now.get("version", "")}
            self.kubectl("apply", "--filename", "-", input=json.dumps({
                "apiVersion": "v1", "kind": "ConfigMap", "metadata": {"name": "deployed"}, "data": data}))


def main():
    parser = argparse.ArgumentParser(description=__doc__,
                                     formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("version", nargs="?", default="main")
    parser.add_argument("--back", action="store_true")
    parser.add_argument("--show", action="store_true")
    parser.add_argument("--kubeconfig", default=Cluster().kubeconfig)
    parser.add_argument("--images", default="ghcr.io/maheshkumar42/atlas")
    parser.add_argument("--environment", default="deploy/trial",
                        help="deploy/atlas has two copies of everything")
    options = parser.parse_args()
    deployment = Deployment(options.kubeconfig, options.images, options.environment)
    try:
        versions = deployment.versions()
        if options.show:
            print(f"Version: {versions.get('version')}\nBefore:  {versions.get('previous')}")
            return
        version = options.version
        if options.back:
            version = versions.get("previous") or sys.exit("There is no earlier version.")
        version = deployment.install(version)
        print(f"Atlas runs in version {version}.")
    except (RuntimeError, Failed) as error:
        sys.exit(str(error))


if __name__ == "__main__":
    main()
