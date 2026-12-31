-- For a search like "kettle 77", PostgreSQL expected 13 times more products than there are. So it
-- went through the newest products, which took 70 ms, instead of using the search index, which takes
-- less than 1 ms. With 10 times more samples, it knows better.
ALTER INDEX catalog.ix_product_name_search ALTER COLUMN 1 SET STATISTICS 1000;
ALTER INDEX catalog.ix_product_sku_search ALTER COLUMN 1 SET STATISTICS 1000;
ANALYZE catalog.product;
