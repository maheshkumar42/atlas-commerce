-- The fulfillment service has the shipments now. Starting without them would be dangerous: orders
-- on their way to the customer could be packed and sent a second time.
DO $$
DECLARE
    has_data BOOLEAN := FALSE;
BEGIN
    IF to_regclass('fulfillment.shipment') IS NOT NULL THEN
        EXECUTE 'SELECT EXISTS (SELECT 1 FROM fulfillment.shipment)' INTO has_data;
    END IF;
    IF has_data THEN
        RAISE EXCEPTION 'The shipments have not been moved yet. Start the fulfillment service, run "scripts/move-service.sh fulfillment", and then start the core again.';
    END IF;
END;
$$;

-- Empty, or already renamed by the script.
DROP SCHEMA IF EXISTS fulfillment CASCADE;
