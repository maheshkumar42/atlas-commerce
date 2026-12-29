-- Adds 200,000 products for performance measurements. Development only.
INSERT INTO catalog.category (id, name, version, created_at, updated_at)
SELECT gen_random_uuid(), 'Sample category ' || n, 0, now(), now()
FROM generate_series(1, 50) AS n;

WITH sample_category AS (
    SELECT id, row_number() OVER (ORDER BY name) AS position
FROM catalog.category
WHERE name LIKE 'Sample category %'
    )
INSERT INTO catalog.product (id, sku, name, description, price_amount, price_currency,
                             category_id, active, version, created_at, updated_at)
SELECT gen_random_uuid(),
       'SAMPLE-' || n,
       (ARRAY['Classic', 'Modern', 'Compact', 'Premium', 'Travel'])[1 + n % 5] || ' '
           || (ARRAY['Shirt', 'Lamp', 'Backpack', 'Kettle', 'Notebook', 'Chair', 'Watch'])[1 + n % 7]
           || ' ' || n,
       repeat('Sample description. ', 20),
       1 + (n * 7919 % 50000) / 100.0,
       'USD',
       sample_category.id,
       n % 20 <> 0,
       0,
       now() - n * INTERVAL '1 minute',
       now()
FROM generate_series(1, 200000) AS n
    JOIN sample_category ON sample_category.position = 1 + n % 50;

-- Refreshes the statistics PostgreSQL uses to choose a query plan.
ANALYZE catalog.category, catalog.product;