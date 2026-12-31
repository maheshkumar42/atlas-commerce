-- The catalog service has the products now. Starting without them would empty the shop: nobody
-- could see, buy or change a product.
DO $$
DECLARE
    has_data BOOLEAN := FALSE;
BEGIN
    IF to_regclass('catalog.category') IS NOT NULL THEN
        -- Every product has a category, so this finds products too.
        EXECUTE 'SELECT EXISTS (SELECT 1 FROM catalog.category)' INTO has_data;
    END IF;
    IF has_data THEN
        RAISE EXCEPTION 'The products have not been moved yet. Start the catalog service, run "scripts/move-service.sh catalog", and then start the core again.';
    END IF;
END;
$$;

-- Empty, or already renamed by the script.
DROP SCHEMA IF EXISTS catalog CASCADE;
