-- Prepares a database for its new start after a restore. scripts/backup.sh runs it in each database,
-- before any service can connect. Elsewhere, for example in a cloud, run it yourself:
--
--   psql -v moment="2027-01-01 12:30:00+00" -f scripts/after-restore.sql <database>

-- PostgreSQL knows which events were sent, but the services that read them have forgotten the last
-- ones. So they are sent again. Who still knows an event ignores it, because it has the same ID.
SELECT to_regclass('platform.outbox_event') IS NOT NULL AS has_events \gset
\if :has_events
  UPDATE platform.outbox_event SET sent_at = NULL
  WHERE occurred_at > (SELECT max(occurred_at) - interval '1 day' FROM platform.outbox_event);

  INSERT INTO platform.audit_entry (actor, action, subject, details)
  VALUES ('system', 'database.restored', current_database(), 'To ' || :'moment');
\endif

-- Logouts and used reset codes may be forgotten as well. Everybody has to sign in again, so that
-- nobody can use something that was blocked.
SELECT to_regclass('identity.login_session') IS NOT NULL AS has_logins \gset
\if :has_logins
  DELETE FROM identity.login_session;
  DELETE FROM identity.password_reset;
\endif
