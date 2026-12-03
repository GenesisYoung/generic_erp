-- =============================================================================
--  General manager dashboard (总经理看板). Re-runnable. No tables.
--  (Numbered V18 because V16 = sample-order visibility and V17 is kept for the
--  order tracking permission being built in parallel; it depends on neither.)
--
--  Adds the permission menu.gmDashboard. Whoever holds it sees the general
--  manager dashboard on the home page (/) instead of their department's
--  dashboard. Root passes every permission check, so root needs no grant.
--  To give it to a general manager account that is not root, grant
--  menu.gmDashboard to that person's department role, or to the person on the
--  "By Permission" page (it is registered on the Home menu).
-- =============================================================================

INSERT INTO permission_tb (permission_code, is_enabled, create_date, permission_name)
SELECT 'menu.gmDashboard', 1, CURDATE(), 'General Manager Dashboard'
WHERE NOT EXISTS (SELECT 1 FROM permission_tb p WHERE p.permission_code = 'menu.gmDashboard');

INSERT INTO menu_registered_permissions_record (menu_id, permission_id, permission_enabled, create_date)
SELECT n.id, p.id, 1, NOW(6)
FROM navigation_menu_tb n
JOIN permission_tb p ON p.permission_code = 'menu.gmDashboard'
WHERE n.title_key = 'home'
  AND NOT EXISTS (SELECT 1 FROM menu_registered_permissions_record r
                  WHERE r.menu_id = n.id AND r.permission_id = p.id);
