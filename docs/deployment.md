# Deployment

Atlas runs in Kubernetes. Customers can keep ordering while a new version is installed.

## Try it

You need Docker with about 5 GB of free memory, `kubectl` and Python 3.12. This starts a cluster in one
container, with its own databases:

```bash
scripts/cluster.py start
scripts/deploy.py
```

Atlas then answers at http://localhost:8088/api/v1/products. Sign in with what this shows:

```bash
scripts/cluster.py password
```

In this cluster, all customers seem to have the same IP address, so they share the limit of 300 requests per
minute.

Install another version, go back to the one before, or see what runs:

```bash
scripts/deploy.py <commit>
scripts/deploy.py --back
scripts/deploy.py --show
```

Delete the cluster and its data with `scripts/cluster.py stop`.

## From a commit to production

Every push gets a quick run of CI, which tests the services that changed. Only a full run makes a new version. It
starts every Monday, or with "Run workflow" on GitHub, or with this:

```bash
gh workflow run ci.yml
```

1. It tests each service, and then all services together.
2. It publishes [images](services.md#published-images), and looks for known security problems.
3. It installs the last version in a new cluster, and updates it while customers order. Then it tries a version
   that does not start, and the way back.
4. Only then, the new version gets the tag `main`.
5. Somebody runs `scripts/deploy.py`. There is no permanent environment that CI could update by itself.

## How an update works

`scripts/deploy.py` replaces one service after the other, and only those that changed:

1. A new copy starts. It changes the database first, if it has to.
2. When it is ready, it gets requests. The old copy still works.
3. The old copy leaves the list of addresses, but works for 15 more seconds, because others still know it.
4. It finishes its requests, and stops.

If a new copy does not become ready within 3 minutes, the old one just stays. The services that were already
replaced go back as well.

## Rules for changes

During an update, and after going back, the **old program works with the new database**. So:

- Add tables and columns first. New columns have a default, or can be empty.
- Delete or rename only in a later version, when no running version uses the old name.
- The same is true for what services send each other. [contracts](../contracts/README.md) explains it.

Going back does not change the database back.

## Files

| Path | Content |
|---|---|
| `deploy/atlas` | Atlas itself, with two copies of each service |
| `deploy/atlas/settings.env` | All addresses. Nothing secret |
| `deploy/trial` | The same with fewer copies, for a small cluster |
| `deploy/trial-data` | Databases, Kafka and the payment simulator, only for trying |

## In production

- Use databases and a Kafka with several copies, and write their addresses into `settings.env`. The databases
  need [backups](backup.md#in-production) that can go back to any moment.
- Create the secret `atlas` in the namespace `atlas`, for example from a password manager. `scripts/cluster.py`
  shows which values it needs.
- Set `TRUSTED_PROXIES` to the addresses of your ingress, see [Security](security.md#proxies), and use HTTPS there.
- `scripts/deploy.py --kubeconfig <file> --environment deploy/atlas` installs it there.
