# Backup

What happens if the databases are lost, or a mistake destroys data.

| Question | Answer |
|---|---|
| What is saved? | All databases together: every order, payment, user and event |
| How much can get lost? | Less than a second of changes, if the disk of the databases breaks |
| How long does a restore take? | About half a minute for 700 MB, and a minute more until all services are ready |
| How far can we go back? | To any moment of the last 7 days |

## Start it

If your databases are older than this feature, they first need a user for backups. This is safe to run again:

```bash
docker compose exec -T postgres bash -s < scripts/create-databases.sh
```

Then start the backup, and see to which times you can go back:

```bash
docker compose --profile backup up -d
scripts/restore.py --list
```

## How it works

```mermaid
flowchart LR
    db[(PostgreSQL)] -- "once a day: all files" --> base
    db -- "at once: every change" --> wal
    subgraph backup[One backup]
        base[Files]
        wal[Changes]
    end
    backup -- "files, then changes until a moment" --> restored[(Restored databases)]
```

- PostgreSQL writes each change into a log before anything else. `pg_receivewal` copies this log all the time.
- A new backup is restored at once in a corner, and every row is read. Only then it counts, and the oldest one
  is deleted. A backup that nobody has tested is only a hope.
- The alert [BackupsFail](runbooks.md#backupsfail) comes if nothing has been saved for 15 minutes, or if there is no
  new backup for a day. It needs `METRICS_ENABLED=true`.
- `BACKUP_EVERY_SECONDS` and `BACKUPS_TO_KEEP` in `.env` change how often, and how many.

## Restore

After a lost disk, go to the last saved change:

```bash
scripts/restore.py latest
```

After a mistake, go to the moment before it, in the time of your computer:

```bash
scripts/restore.py "2027-01-01 12:30"
```

Stop services that run outside of Docker first. The program stops the others, and starts them again.

The current files are not deleted. They stay in the volume of the databases, in a folder
`before-restore-<time>`. When everything is fine, delete it, because it needs as much space as the databases:

```bash
docker compose exec postgres sh -c 'rm -r /var/lib/postgresql/before-restore-*'
```

## After a restore

If you went back to `latest`, there is nothing to do. Otherwise, the world knows things that Atlas has
forgotten. The program already took care of these:

| What | How |
|---|---|
| Events that a service has forgotten | The events of the last day are sent again. Who knows one already ignores it |
| Events of forgotten orders | They stay in Kafka, but the services skip them |
| Cached products | The cache is empty |
| Logouts | Everybody has to sign in again |
| Money that the provider already holds or took | Atlas asks with the same key as the first time, so nothing happens twice |

People have to do the rest:

1. **Forgotten orders.** Wait 5 minutes, and then compare with the provider: `POST /api/v1/payment-reconciliations`.
   `UNKNOWN_TO_US` is money of an order that we have forgotten. Release it at the provider, and ask the customer
   to order again.
2. **Refunds.** `DIFFERENT` can mean that the provider already sent a refund that we have forgotten.
   Look there before you send one again.
3. **Parcels.** The warehouse compares its shelves with Atlas, and repeats steps that are missing.
4. **Passwords and roles.** Changes after this moment are gone, also when somebody lost their rights. Repeat
   those first.
5. **Emails.** Some customers may get an email a second time.
6. **Reports.** Do not rebuild them. This would also count the forgotten orders, which are still in Kafka.

## Not saved

- **Kafka.** If it is lost, nothing stops, because events wait in the databases. But the reports can no longer be
  rebuilt from the beginning.
- **Redis, traces and metrics.** We can live without them.
- **`.env`.** The services need the passwords from the time of the backup. Keep them in a password manager.

## In production

Here, the backups are on the same computer as the databases, so a lost computer loses both. In production:

- Store them in another place, encrypted, where nobody can delete them early.
- Database services of a cloud can go back to any moment as well. If each database has its own server, restore all of
  them to the same time.
- Stop all services first. Then run `scripts/after-restore.sql` in each database, and let the services skip the events
  in Kafka, as `skip_events` in `scripts/restore.py` does.
- Practise it a few times each year, with a clock. CI does it after every change, but it does not know your data.
