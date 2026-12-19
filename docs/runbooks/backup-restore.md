# Backup and restore (MySQL)

The demo stack keeps all durable state in MySQL (`mysql-data` volume, three schemas: `auth_db`, `booking_db`,
`renter_db`). Redis holds only rate-limit buckets, OAuth one-time codes and Notification de-duplication keys
(all with TTLs); RabbitMQ holds in-flight messages that the outbox can re-publish. Neither needs a backup for
correctness: losing Redis at worst lets a duplicate notification through, and undelivered events are still `PENDING`
in `outbox_events`.

**Verified on the compose stack on 2026-12-19:** the dump commands below produced `auth_db` 26 KB, `booking_db` 86 MB
and `renter_db` 4.8 MB. `booking_db` was then restored into a scratch schema, and the row counts matched the source
for `bookings`, `payments`, `room_inventory`, `refunds`, `flyway_schema_history` and `outbox_events`. The scratch
schema was dropped afterwards. Restoring over a live schema was not exercised.

## Backup (logical, consistent per schema)

```bash
mkdir -p backups/$(date +%F)
for db in auth_db booking_db renter_db; do
  docker compose exec -T mysql sh -c 'exec mysqldump -uroot -p"$MYSQL_ROOT_PASSWORD" \
      --single-transaction --routines --triggers --set-gtid-purged=OFF --databases '"$db" \
      > backups/$(date +%F)/$db.sql
done
```

* `--single-transaction` gives a consistent InnoDB snapshot without locking writers.
* Each schema is dumped on its own. Services never join across schemas, so per-schema snapshots taken a few seconds apart
  are acceptable: cross-service state converges through events (the consumers are idempotent and tolerate gaps).
* Dumps contain personal data (e-mails, encrypted KYC fields). Store them encrypted, never in the repository
  (`backups/` is not tracked).

## Restore

1. Stop the service that owns the schema so nothing writes during the restore. Leave the others running:
   `docker compose stop booking`.
2. Restore:
   `docker compose exec -T mysql sh -c 'exec mysql -uroot -p"$MYSQL_ROOT_PASSWORD"' < backups/<date>/booking_db.sql`
   The dump contains `CREATE DATABASE IF NOT EXISTS` and drops and recreates each table.
3. Start the service: `docker compose start booking`. Flyway validates the history table. A newer application version
   applies only the migrations that are missing.
4. Reconcile after the restore:
   * Events published after the backup are gone from the restored outbox. Consumers already applied them, so nothing
     is replayed. Events that were still `PENDING` at backup time are published again. Consumers ignore them through
     `processed_events` or Redis `SET NX`.
   * Bookings, payments or payout lines created after the backup are lost from that schema, and the read models in
     Renter may now be ahead of Booking. Compare `booking_db.bookings` with `renter_db.booking_records` for the gap
     window (`docs/runbooks/inventory-mismatch.md` has the inventory check), and replay or fix by hand.
   * Payment providers remain the source of truth for money received. Compare provider reports with `payments` for the
     gap window. Automated reconciliation is not implemented (FINAL_REPORT).

## Production notes

Use a managed MySQL with automated backups and point-in-time recovery (binlog). Use the logical dumps above only as an
extra export. Test restores regularly. RPO and RTO targets have not been defined for this project.
