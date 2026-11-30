-- =============================================================================
--  待评审客户订单 lists only orders the old ERP has NOT run MRP for yet
--  (requested 2026-11-30: the order audit comes before MRP).
--  Adds legacy_customer_order_tb.legacy_mrp_done. Re-runnable.
--
--  Hibernate (ddl-auto: update) also adds the column on startup; this script is
--  for environments where ddl-auto is off. Existing rows start at 0 and the next
--  customer order sync (every 15 minutes, last 60 days) fills in the real value.
-- =============================================================================

SET @db := DATABASE();

SET @sql := IF((SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = @db
                AND TABLE_NAME = 'legacy_customer_order_tb' AND COLUMN_NAME = 'legacy_mrp_done') = 0,
    'ALTER TABLE legacy_customer_order_tb ADD COLUMN legacy_mrp_done BIT(1) NOT NULL DEFAULT b''0'' AFTER legacy_closed',
    'SELECT 1');
PREPARE s FROM @sql; EXECUTE s; DEALLOCATE PREPARE s;
