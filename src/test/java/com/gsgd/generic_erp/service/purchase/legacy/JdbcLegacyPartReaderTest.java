package com.gsgd.generic_erp.service.purchase.legacy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/** The price verification queries: parameters bound, rows mapped, LIKE text escaped. */
class JdbcLegacyPartReaderTest {

    private static final String PARTS = """
            SELECT code AS part_code, name AS part_name, '' AS spec, 'PCS' AS unit, '501' AS part_class,
                   'Lamps' AS class_name, 2 AS made_type, 1 AS has_product_bom, 0 AS has_packaging_bom,
                   semi AS used_as_component
            FROM parts
            WHERE code LIKE :pattern ESCAPE '\\'
              AND (:kind = 'ALL' OR (:kind = 'SEMI' AND semi = 1) OR (:kind = 'FINISHED' AND semi = 0))
              AND :limit > 0 AND :keyword IS NOT NULL AND :prefix IS NOT NULL
            ORDER BY code
            """;
    private static final String BOM = """
            SELECT NULL AS bom_kind, 'PRODBOM' AS bom_code, :partCode AS line_id, :partCode AS product_code,
                   1 AS order_qty, 1 AS line_no, 1 AS bom_level, 'M1' AS material_code, 'name' AS material_name,
                   '' AS spec, 'PCS' AS unit, '202' AS material_class, 2 AS qty_per_unit, 1 AS leaf,
                   NULL AS base_price, 'P1' AS line_key, NULL AS parent_key,
                   2.5 AS hist_price, 'S7' AS hist_supplier_code, 'S7 Ltd' AS hist_supplier_name,
                   DATE '2026-10-05' AS hist_purchase_date, 'P26-3' AS hist_po_no, '26398-W1' AS hist_order_no,
                   13 AS hist_tax_rate, 'RMB' AS hist_currency
            FROM parts WHERE code = :partCode
            """;
    private static final String PRICE = "SELECT 1 AS material_code FROM parts WHERE code IN (:materialCodes)";

    @Test
    void searchesPartsAndReadsTheirBom() {
        DriverManagerDataSource ds = new DriverManagerDataSource("jdbc:h2:mem:part_rows;DB_CLOSE_DELAY=-1");
        JdbcTemplate t = new JdbcTemplate(ds);
        t.execute("CREATE TABLE IF NOT EXISTS parts (code VARCHAR(40), name VARCHAR(40), semi INT)");
        t.execute("DELETE FROM parts");
        t.update("INSERT INTO parts VALUES ('H58-150W', 'Lamp', 0), ('H58-150W_A', 'Body', 1), ('X1', 'x', 0)");
        JdbcLegacyQuotationReader reader = new JdbcLegacyQuotationReader(t, null, null, PRICE, PARTS, BOM);

        assertTrue(reader.partsSupported());
        assertEquals(List.of("H58-150W", "H58-150W_A"),
                reader.parts("H58", "ALL", 50).stream().map(LegacyQuotationReader.PartRow::code).toList()
                        .stream().filter(c -> c.startsWith("H58")).toList());
        assertEquals(List.of("H58-150W_A"),
                reader.parts("150W_", "ALL", 50).stream().map(LegacyQuotationReader.PartRow::code).toList(),
                "_ is a plain character, not a LIKE wildcard");
        List<LegacyQuotationReader.PartRow> semi = reader.parts("H58", "SEMI", 50);
        assertEquals(1, semi.size());
        assertTrue(semi.get(0).usedAsComponent());
        assertFalse(semi.get(0).hasPackagingBom());

        List<LegacyQuotationReader.BomLineRow> bom = reader.partBomLines(" X1 ");
        assertEquals(1, bom.size());
        assertEquals("X1", bom.get(0).lineId());
        assertEquals("26398-W1", bom.get(0).orderHistory().orderNo());
        assertEquals("S7 Ltd", bom.get(0).orderHistory().supplierName());
        assertEquals(List.of(), reader.partBomLines(" "));
    }

    @Test
    void escapesLikeWildcards() {
        assertEquals("a\\%b\\_c\\[d\\\\", JdbcLegacyQuotationReader.escapeLike("a%b_c[d\\"));
    }

    @Test
    void offWithoutTheQueries() {
        JdbcTemplate t = new JdbcTemplate(new DriverManagerDataSource("jdbc:h2:mem:part_off"));
        assertFalse(new JdbcLegacyQuotationReader(t, null, null, PRICE).partsSupported());
    }
}
