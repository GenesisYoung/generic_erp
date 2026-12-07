-- =============================================================================
--  V19  General manager: Purchase Order Tracking in the sidebar (2026-12-07)
--  Runs after V17 (Purchase Order Tracking) and V18 (menu.gmDashboard).
--  Re-runnable. No tables.
--
--  The general manager should see which purchaser holds which purchase order
--  and its status. That is the Purchase Order Tracking page (/purchase/tracking).
--  The backend now lets holders of menu.gmDashboard read it too, so:
--  1. Register menu.gmDashboard on the Purchase Order Tracking menu, so every
--     holder of the general manager dashboard sees the sidebar entry.
--  2. Put the entry in the root account's sidebar (root passes every
--     permission check, but its sidebar lists only its own menu rows).
-- =============================================================================

-- 1. ---------------------------------------------------------------------------
INSERT INTO menu_registered_permissions_record (menu_id, permission_id, create_date, permission_enabled)
SELECT m.id, p.id, NOW(6), 1
FROM navigation_menu_tb m
JOIN permission_tb p ON p.permission_code = 'menu.gmDashboard'
WHERE m.title_key = 'purchaseTracking'
  AND NOT EXISTS (SELECT 1 FROM menu_registered_permissions_record r
                  WHERE r.menu_id = m.id AND r.permission_id = p.id);

-- 2. ---------------------------------------------------------------------------
INSERT INTO user_nav_menu (nav_id, permission_id, user_id, is_enabled, create_date)
SELECT m.id, NULL, u.id, 1, NOW()
FROM navigation_menu_tb m
CROSS JOIN user_tb u
WHERE m.title_key = 'purchaseTracking'
  AND u.username = 'root'
  AND NOT EXISTS (SELECT 1 FROM user_nav_menu x WHERE x.nav_id = m.id AND x.user_id = u.id);
