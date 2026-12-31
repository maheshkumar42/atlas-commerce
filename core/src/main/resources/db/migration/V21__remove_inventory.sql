-- The inventory service has the stock now. Starting without it would be dangerous: units that are
-- held for open orders could be sold a second time.
DO $$
DECLARE
    has_data BOOLEAN := FALSE;
BEGIN
    IF to_regclass('inventory.warehouse') IS NOT NULL THEN
        -- Stock and reservations always belong to a warehouse.
        EXECUTE 'SELECT EXISTS (SELECT 1 FROM inventory.warehouse)' INTO has_data;
    END IF;
    IF has_data THEN
        RAISE EXCEPTION 'The stock has not been moved yet. Start the inventory service, run "scripts/move-service.sh inventory", and then start the core again.';
    END IF;
END;
$$;

-- Empty, or already renamed by the script.
DROP SCHEMA IF EXISTS inventory CASCADE;
