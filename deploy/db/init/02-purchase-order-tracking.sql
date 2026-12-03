-- Runs after 01-schema-and-seed.sql on a new, empty database volume.
-- Same content as "Implementation Doc/Purchase Order Tracking/V17__purchase_order_tracking.sql".
-- =============================================================================
--  V17  Purchase order tracking for other departments (2026-12-03)
--
--  Until now only purchasers could see how a purchase order is progressing.
--  The new read-only page "Purchase Order Tracking" (采购订单跟踪, route
--  /purchase/tracking) lists every purchase order with its newest follow-up,
--  next follow-up date, missed follow-ups and open exceptions. Its permission
--  menu.purchaseTracking.read never allows saving a follow-up.
--
--  1. New permissions menu.purchaseTracking and menu.purchaseTracking.read.
--  2. Granted to the PMC department's role (pmc; before V11 pmc_manager and
--     pmc_clerk). To let another department track orders, add
--     menu.purchaseTracking.read to that department's role on the Role
--     Management page. To give or take it from one user only, use the
--     "By Permission" page on the Purchase Order Tracking menu.
--  3. Sidebar entry, registered with the permission, so everyone holding it
--     sees the menu.
--  Sample orders (PO numbers YP...) stay visible only to holders of
--  data.purchaseOrder.sample (V16, purchasers).
--  ROOT passes every check and needs no row. Run once; safe to run again.
-- =============================================================================

-- 1. Permissions. ---------------------------------------------------------------
INSERT INTO permission_tb (permission_code, is_enabled, create_date, permission_name)
SELECT seed.code, 1, CURDATE(), seed.name
FROM (
    SELECT 'menu.purchaseTracking'      AS code, 'Purchase Order Tracking' AS name UNION ALL
    SELECT 'menu.purchaseTracking.read',         NULL
) AS seed
WHERE NOT EXISTS (SELECT 1 FROM permission_tb p WHERE p.permission_code = seed.code);

-- 2. Grant to the PMC department's role. ----------------------------------------
INSERT INTO role_permission_tb (role_id, permission_id, menu_id, created_by, create_time, create_date)
SELECT r.id, p.id, NULL, u.id, NOW(6), CURDATE()
FROM role_tb r
JOIN permission_tb p ON p.permission_code = 'menu.purchaseTracking.read'
CROSS JOIN user_tb u
WHERE r.role_name IN ('pmc', 'pmc_manager', 'pmc_clerk')
  AND u.username = 'root'
  AND NOT EXISTS (
      SELECT 1 FROM role_permission_tb rp
      WHERE rp.role_id = r.id AND rp.permission_id = p.id
  );

-- 3. Sidebar entry (frontend route /purchase/tracking, i18n key purchaseTracking)
--    and its registration, so holders of the permission see it. -----------------
INSERT INTO navigation_menu_tb
    (parent_id, title_key, icon, route, color, permission_id, is_enabled, create_time)
SELECT NULL, 'purchaseTracking', 'mdi-truck-fast-outline', '/purchase/tracking', 'indigo', p.id, 1, NOW()
FROM permission_tb p
WHERE p.permission_code = 'menu.purchaseTracking.read'
  AND NOT EXISTS (SELECT 1 FROM navigation_menu_tb m WHERE m.title_key = 'purchaseTracking')
LIMIT 1;

INSERT INTO menu_registered_permissions_record (menu_id, permission_id, create_date, permission_enabled)
SELECT m.id, p.id, NOW(6), 1
FROM navigation_menu_tb m
JOIN permission_tb p ON p.permission_code = 'menu.purchaseTracking.read'
WHERE m.title_key = 'purchaseTracking'
  AND NOT EXISTS (
      SELECT 1 FROM menu_registered_permissions_record r
      WHERE r.menu_id = m.id AND r.permission_id = p.id
  );

-- Check: which roles hold it now, and the menu registration.
-- SELECT r.role_name, p.permission_code
-- FROM role_permission_tb rp
-- JOIN role_tb r       ON r.id = rp.role_id
-- JOIN permission_tb p ON p.id = rp.permission_id
-- WHERE p.permission_code LIKE 'menu.purchaseTracking%';
-- SELECT m.id, m.title_key, m.route, p.permission_code
-- FROM menu_registered_permissions_record x
-- JOIN navigation_menu_tb m ON m.id = x.menu_id
-- JOIN permission_tb p      ON p.id = x.permission_id
-- WHERE m.title_key = 'purchaseTracking';
