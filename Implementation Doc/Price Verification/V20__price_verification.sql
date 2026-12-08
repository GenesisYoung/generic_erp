-- =============================================================================
--  V20  Purchase price verification (采购价格核查), 2026-12-08. Re-runnable. No tables.
--  Runs after V19. Depends on nothing else (prices come from the old ERP).
--
--  Purchasers look up a finished or semi-finished part (成品 / 半成品) by its code,
--  without a sales order, and check the purchase prices of its standard BOM
--  (/purchase/price-verification, API /api/price-verification).
--
--  1. Permissions menu.priceVerification and menu.priceVerification.read.
--  2. Grant menu.priceVerification to the purchaser department role (one role per
--     department since V11; the old purchaser_manager name is covered too in case
--     V11 has not been run). Other people: grant it on the "By Permission" page.
--  3. Sidebar entry 'priceVerification', registered with the .read permission so it
--     shows up on the "By Permission" page.
--  4. Put the entry in the sidebar of every user who already has the quotation
--     entry, and of root (root passes every permission check, but its sidebar
--     lists only its own menu rows).
-- =============================================================================

-- 1. ---------------------------------------------------------------------------
INSERT INTO permission_tb (permission_code, is_enabled, create_date, permission_name)
SELECT seed.code, 1, CURDATE(), seed.name
FROM (
    SELECT 'menu.priceVerification'      AS code, 'Purchase Price Verification' AS name UNION ALL
    SELECT 'menu.priceVerification.read',         NULL
) AS seed
WHERE NOT EXISTS (SELECT 1 FROM permission_tb p WHERE p.permission_code = seed.code);

-- 2. ---------------------------------------------------------------------------
INSERT INTO role_permission_tb (role_id, permission_id, menu_id, created_by, create_time, create_date)
SELECT r.id, p.id, NULL, u.id, NOW(6), CURDATE()
FROM role_tb r
JOIN permission_tb p ON p.permission_code = 'menu.priceVerification'
CROSS JOIN user_tb u
WHERE r.role_name IN ('purchaser', 'purchaser_manager')
  AND u.username = 'root'
  AND NOT EXISTS (
      SELECT 1 FROM role_permission_tb rp
      WHERE rp.role_id = r.id AND rp.permission_id = p.id
  );

-- 3. ---------------------------------------------------------------------------
INSERT INTO navigation_menu_tb
    (parent_id, title_key, icon, route, color, permission_id, is_enabled, create_time)
SELECT NULL, 'priceVerification', 'mdi-tag-search-outline', '/purchase/price-verification', 'teal', p.id, 1, NOW()
FROM permission_tb p
WHERE p.permission_code = 'menu.priceVerification.read'
  AND NOT EXISTS (SELECT 1 FROM navigation_menu_tb m WHERE m.title_key = 'priceVerification')
LIMIT 1;

INSERT INTO menu_registered_permissions_record (menu_id, permission_id, create_date, permission_enabled)
SELECT m.id, p.id, NOW(6), 1
FROM navigation_menu_tb m
JOIN permission_tb p ON p.permission_code = 'menu.priceVerification.read'
WHERE m.title_key = 'priceVerification'
  AND NOT EXISTS (
      SELECT 1 FROM menu_registered_permissions_record r
      WHERE r.menu_id = m.id AND r.permission_id = p.id
  );

-- 4. ---------------------------------------------------------------------------
INSERT INTO user_nav_menu (nav_id, permission_id, user_id, is_enabled, create_date)
SELECT DISTINCT v.id, NULL, x.user_id, 1, NOW()
FROM navigation_menu_tb v
JOIN navigation_menu_tb q ON q.title_key = 'quotations'
JOIN user_nav_menu x      ON x.nav_id = q.id AND x.is_enabled = 1
WHERE v.title_key = 'priceVerification'
  AND NOT EXISTS (SELECT 1 FROM user_nav_menu y WHERE y.nav_id = v.id AND y.user_id = x.user_id);

INSERT INTO user_nav_menu (nav_id, permission_id, user_id, is_enabled, create_date)
SELECT m.id, NULL, u.id, 1, NOW()
FROM navigation_menu_tb m
CROSS JOIN user_tb u
WHERE m.title_key = 'priceVerification'
  AND u.username = 'root'
  AND NOT EXISTS (SELECT 1 FROM user_nav_menu x WHERE x.nav_id = m.id AND x.user_id = u.id);
