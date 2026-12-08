/* =============================================================================
   Price verification (采购价格核查): read-only checks of the old ERP standard BOM
   tables before the page is trusted. SELECT only, NOLOCK, nothing is changed.
   Run in SSMS against the old ERP database and send the result grids (CSV).
   No subquery sits inside an aggregate or GROUP BY (SQL Server error 130).

   Assumptions the application makes (erp.legacy.quotation.part-query /
   part-bom-query in application.yml):
     A. PRODBOM is the standard product BOM: one row per parent -> sub-part,
        PRODBOM.MPROD = PRODUCT.CODE of the parent, SUBPROD = the sub-part.
     B. PRODBOM.QTY is the usage per ONE parent (like ORDBOM2.QTY); BOMQTY is not.
     C. A sub-part that has its own PRODBOM rows is opened further (semi-finished).
     D. PKPRODBOM is the standard packaging BOM (MPROD = finished product).
     E. 半成品 = a part that is a SUBPROD somewhere; 成品 = a parent that is never one.
   ============================================================================= */

/* ---- P1. Sizes and how many parents (A, E) -------------------------------- */
SELECT 'PRODBOM rows' AS item, COUNT(*) AS value FROM PRODBOM WITH (NOLOCK)
UNION ALL SELECT 'PRODBOM parents (MPROD)', COUNT(DISTINCT MPROD) FROM PRODBOM WITH (NOLOCK)
UNION ALL SELECT 'PKPRODBOM rows', COUNT(*) FROM PKPRODBOM WITH (NOLOCK)
UNION ALL SELECT 'PKPRODBOM parents (MPROD)', COUNT(DISTINCT MPROD) FROM PKPRODBOM WITH (NOLOCK);

/* ---- P2. Does MPROD / SUBPROD match PRODUCT.CODE? (A) --------------------- */
SELECT
    COUNT(*)                     AS prodbom_rows,
    SUM(f.mprod_found)           AS mprod_is_product_code,
    SUM(f.subprod_found)         AS subprod_is_product_code,
    SUM(f.proderi_is_mprod)      AS proderi_points_to_mprod
FROM (
    SELECT
        CASE WHEN m.CODE IS NULL THEN 0 ELSE 1 END AS mprod_found,
        CASE WHEN s.CODE IS NULL THEN 0 ELSE 1 END AS subprod_found,
        CASE WHEN pe.CODE = b.MPROD THEN 1 ELSE 0 END AS proderi_is_mprod
    FROM PRODBOM b WITH (NOLOCK)
    LEFT JOIN PRODUCT m  WITH (NOLOCK) ON m.CODE = b.MPROD
    LEFT JOIN PRODUCT s  WITH (NOLOCK) ON s.CODE = b.SUBPROD
    LEFT JOIN PRODUCT pe WITH (NOLOCK) ON pe.ERI = b.PRODERI
) f;

/* ---- P3. Finished vs semi-finished parents and their class / MADETYPE (E) - */
SELECT f.kind, RTRIM(LEFT(p.CLAS, 1)) AS class_first_digit, p.MADETYPE, COUNT(*) AS parents
FROM (
    SELECT DISTINCT b.MPROD,
           CASE WHEN u.SUBPROD IS NULL THEN 'FINISHED' ELSE 'SEMI' END AS kind
    FROM PRODBOM b WITH (NOLOCK)
    LEFT JOIN (SELECT DISTINCT SUBPROD FROM PRODBOM WITH (NOLOCK)) u ON u.SUBPROD = b.MPROD
) f
LEFT JOIN PRODUCT p WITH (NOLOCK) ON p.CODE = f.MPROD
GROUP BY f.kind, LEFT(p.CLAS, 1), p.MADETYPE
ORDER BY f.kind, 2, 3;

/* ---- P4. One recent order: standard BOM vs order BOM (B, C) ----------------
   For the newest order line with an order BOM: its order BOM lines (ORDBOM2)
   next to the PRODBOM rows of the same product. Same sub-parts and the same
   QTY mean the standard BOM can be priced like the order BOM.               */
DECLARE @prod varchar(40), @bom varchar(40);
SELECT TOP 1 @prod = RTRIM(cl.PROD), @bom = RTRIM(b1.CODE)
FROM ORDCORD2 cl WITH (NOLOCK)
JOIN ORDBOM1 b1 WITH (NOLOCK) ON b1.SRCERI = cl.ERI
WHERE EXISTS (SELECT 1 FROM PRODBOM pb WITH (NOLOCK) WHERE pb.MPROD = cl.PROD)
ORDER BY cl.SDATE DESC;

SELECT 'ORDBOM2' AS source, @prod AS product, l.LVL, l.SERIAL, RTRIM(l.MPROD) AS parent,
       RTRIM(l.SUBPROD) AS sub_part, l.QTY, l.BOMQTY, l.RATE, l.VIRTUAL
FROM ORDBOM1 b WITH (NOLOCK) JOIN ORDBOM2 l WITH (NOLOCK) ON l.MASTERI = b.ERI
WHERE b.CODE = @bom
UNION ALL
SELECT 'PRODBOM', @prod, NULL, pb.SERIAL, RTRIM(pb.MPROD), RTRIM(pb.SUBPROD), pb.QTY, pb.BOMQTY, pb.RATE,
       pb.VIRTUAL
FROM PRODBOM pb WITH (NOLOCK)
WHERE pb.MPROD = @prod
   OR pb.MPROD IN (SELECT x.SUBPROD FROM PRODBOM x WITH (NOLOCK) WHERE x.MPROD = @prod)
ORDER BY 1, 5, 4;

/* ---- P5. Value spread of QTY, BOMQTY, RATE, VIRTUAL (B) -------------------- */
SELECT 'BOMQTY' AS col, CAST(BOMQTY AS varchar(30)) AS value, COUNT(*) AS rows_
FROM PRODBOM WITH (NOLOCK) GROUP BY BOMQTY
UNION ALL SELECT 'VIRTUAL', CAST(VIRTUAL AS varchar(30)), COUNT(*) FROM PRODBOM WITH (NOLOCK) GROUP BY VIRTUAL
UNION ALL SELECT 'RATE', CAST(RATE AS varchar(30)), COUNT(*) FROM PRODBOM WITH (NOLOCK) GROUP BY RATE
UNION ALL SELECT 'QTY<=0', CAST(CASE WHEN QTY <= 0 THEN 1 ELSE 0 END AS varchar(30)), COUNT(*)
          FROM PRODBOM WITH (NOLOCK) GROUP BY CASE WHEN QTY <= 0 THEN 1 ELSE 0 END
ORDER BY 1, 3 DESC;

/* ---- P6. Depth of the deepest tree (C); 12 levels are opened at most ------- */
WITH t AS (
    SELECT b.MPROD AS root, b.SUBPROD, 1 AS lvl
    FROM PRODBOM b WITH (NOLOCK)
    WHERE NOT EXISTS (SELECT 1 FROM PRODBOM u WITH (NOLOCK) WHERE u.SUBPROD = b.MPROD)
    UNION ALL
    SELECT t.root, c.SUBPROD, t.lvl + 1
    FROM t JOIN PRODBOM c WITH (NOLOCK) ON c.MPROD = t.SUBPROD
    WHERE t.lvl < 15
)
SELECT lvl, COUNT(*) AS rows_ FROM t GROUP BY lvl ORDER BY lvl
OPTION (MAXRECURSION 20);
