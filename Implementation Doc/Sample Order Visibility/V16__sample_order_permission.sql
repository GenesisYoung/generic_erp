-- =============================================================================
--  V16  Sample orders for purchasers only (2026-12-01)
--
--  Sample-order placement tasks (purchase applications, YTSC-... plans) are on
--  again, but only users holding data.purchaseOrder.sample see them: on the
--  Purchase Placement page (sample-order tab), on both dashboards and when
--  closing a task by hand. PMC does not get the permission, so PMC staff see
--  production orders only.
--
--  1. New permission data.purchaseOrder.sample.
--  2. Granted to the purchaser role (one role per department, V11).
--  ROOT passes every check and needs no row. Run once; safe to run again.
--  To give one more user the permission, grant it to their department's role
--  or add it on the user's permissions.
-- =============================================================================

-- 1. Permission. ----------------------------------------------------------------
INSERT INTO permission_tb (permission_code, is_enabled, create_date, permission_name)
SELECT 'data.purchaseOrder.sample', 1, CURDATE(), 'Sample Orders'
WHERE NOT EXISTS (SELECT 1 FROM permission_tb p WHERE p.permission_code = 'data.purchaseOrder.sample');

-- 2. Grant to the purchasing department's role. --------------------------------
INSERT INTO role_permission_tb (role_id, permission_id, menu_id, created_by, create_time, create_date)
SELECT r.id, p.id, NULL, u.id, NOW(6), CURDATE()
FROM role_tb r
JOIN permission_tb p ON p.permission_code = 'data.purchaseOrder.sample'
CROSS JOIN user_tb u
WHERE r.role_name = 'purchaser'
  AND u.username = 'root'
  AND NOT EXISTS (
      SELECT 1 FROM role_permission_tb rp
      WHERE rp.role_id = r.id AND rp.permission_id = p.id
  );

-- Check: who holds it now (through their department's role).
-- SELECT r.role_name, p.permission_code
-- FROM role_permission_tb rp
-- JOIN role_tb r       ON r.id = rp.role_id
-- JOIN permission_tb p ON p.id = rp.permission_id
-- WHERE p.permission_code = 'data.purchaseOrder.sample';
