-- V21: purchase quotation (报价方案) follows the purchasing department's manual quotation sheet.
-- Run after V20. Safe to run twice.
--
-- Decided 2026-12-08 after comparing the system export of order 26413-W3 with the manual sheet
-- of order 26177 (same product FL43-50W-CCT, system 20.67 vs manual 31.86 RMB per unit):
--   * 装卸费 LOADING 2.5% is replaced by 装配费 ASSEMBLY, a FIXED amount of 2.2 per unit
--     (base FIXED: rate_percent holds the amount per unit, not a percentage);
--   * freight 0.4% of material cost; management 15%, loss 1%, development 2% unchanged;
--   * tax back to 6% of the material cost (reverses the 0% chosen on 2026-11-26);
--   * profit is a percentage of the material cost, by ORDER LINE QUANTITY:
--     3,000 pieces or more = 10% (销售底价), fewer = 15% (MOQ 1,000).
--     min_amount now holds the minimum quantity (pieces) of a margin tier.
-- Saved rates are overwritten with these values; edit them afterwards on the settings page.

-- 1. Fees: drop the saved fee rows and write the new defaults.
DELETE FROM quotation_rate_tb WHERE kind = 'FEE';
INSERT INTO quotation_rate_tb (kind, code, base, rate_percent, min_amount, sort_order, is_enabled, updated_at)
VALUES
    ('FEE', 'SHIPPING',      'MATERIAL', 0.4000, NULL, 0, b'1', NOW(6)),
    ('FEE', 'ASSEMBLY',      'FIXED',    2.2000, NULL, 1, b'1', NOW(6)),
    ('FEE', 'MANAGEMENT',    'MATERIAL', 15.0000, NULL, 2, b'1', NOW(6)),
    ('FEE', 'MATERIAL_LOSS', 'MATERIAL', 1.0000, NULL, 3, b'1', NOW(6)),
    ('FEE', 'DEVELOPMENT',   'MATERIAL', 2.0000, NULL, 4, b'1', NOW(6)),
    ('FEE', 'TAX',           'MATERIAL', 6.0000, NULL, 5, b'1', NOW(6));

-- 2. Margin tiers by order line quantity.
DELETE FROM quotation_rate_tb WHERE kind = 'MARGIN';
INSERT INTO quotation_rate_tb (kind, code, base, rate_percent, min_amount, sort_order, is_enabled, updated_at)
VALUES
    ('MARGIN', NULL, NULL, 15.0000, 0.00,    0, b'1', NOW(6)),
    ('MARGIN', NULL, NULL, 10.0000, 3000.00, 1, b'1', NOW(6));
