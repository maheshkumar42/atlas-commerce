-- The notification service has the emails since it left the core. Only their old tables are here.
DO $$
DECLARE
    has_data BOOLEAN := FALSE;
BEGIN
    IF to_regclass('notifications.notification') IS NOT NULL THEN
        EXECUTE 'SELECT EXISTS (SELECT 1 FROM notifications.notification)
                     OR EXISTS (SELECT 1 FROM notifications.order_customer)' INTO has_data;
    END IF;
    IF has_data THEN
        RAISE EXCEPTION 'The database of the core still has old emails. Run "scripts/delete-old-copies.sh --delete", which first checks that the notification service has them. Then start the core again.';
    END IF;
END;
$$;

-- Empty, or already deleted by the script.
DROP SCHEMA IF EXISTS notifications CASCADE;
