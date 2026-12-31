-- The identity service has the accounts now. Without them, nobody could sign in.
DO $$
DECLARE
    has_data BOOLEAN := FALSE;
BEGIN
    IF to_regclass('identity.user_account') IS NOT NULL THEN
        -- Everything else belongs to an account, or is only a count of failed logins.
        EXECUTE 'SELECT EXISTS (SELECT 1 FROM identity.user_account)' INTO has_data;
    END IF;
    IF has_data THEN
        RAISE EXCEPTION 'The accounts have not been moved yet. Start the identity service, run "scripts/move-service.sh identity", and then start the core again.';
    END IF;
END;
$$;

-- Empty, or already renamed by the script.
DROP SCHEMA IF EXISTS identity CASCADE;
