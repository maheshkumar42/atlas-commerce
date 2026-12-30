-- The payment service has the payments now. Starting without them would be dangerous: an unfinished
-- order would hold the money of its customer a second time.
DO $$
DECLARE
    has_data BOOLEAN := FALSE;
BEGIN
    IF to_regclass('payments.payment') IS NOT NULL THEN
        EXECUTE 'SELECT EXISTS (SELECT 1 FROM payments.payment)
                     OR EXISTS (SELECT 1 FROM payments.reconciliation)' INTO has_data;
    END IF;
    IF has_data THEN
        RAISE EXCEPTION 'The payments have not been moved yet. Start the payment service, run scripts/move-payments.sh, and then start the core again.';
    END IF;
END;
$$;

-- Empty, or already renamed by the script.
DROP SCHEMA IF EXISTS payments CASCADE;
