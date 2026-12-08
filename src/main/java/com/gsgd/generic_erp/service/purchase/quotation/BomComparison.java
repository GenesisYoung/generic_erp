package com.gsgd.generic_erp.service.purchase.quotation;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.gsgd.generic_erp.dto.purchase.QuotationViews;
import com.gsgd.generic_erp.dto.purchase.QuotationViews.BomDifference;
import com.gsgd.generic_erp.service.purchase.legacy.LegacyQuotationReader.BomLineRow;

/**
 * Compares the order BOM of an order line with the standard BOM of its
 * product (产品资料 > 产品BOM). The order BOM is a copy made for the order and
 * can be changed for it, or be older than the standard BOM: order 26398 still
 * had the discontinued radar module 602-100229 and LED 111-A65021 where the
 * standard BOM has 102-400027 and 111-A65002 (checked 2026-12-08).
 *
 * <p>Only the parts the quotation prices are compared (bought parts and
 * outsourced processing), by material code, with the quantity per ONE
 * finished product (usage multiplied up the tree), so a part that only moved
 * to another parent is not a difference.
 */
public final class BomComparison {

    private BomComparison() {
    }

    /**
     * The differences of one order line.
     *
     * @param orderRows    the order line's PRODUCT rows of the order BOM
     * @param standardRows the product's standard BOM rows (PRODBOM part only)
     */
    public static List<BomDifference> compare(String lineId, String productCode, List<BomLineRow> orderRows,
            List<BomLineRow> standardRows) {
        Map<String, Part> order = pricedParts(orderRows);
        Map<String, Part> standard = pricedParts(standardRows);
        List<BomDifference> out = new ArrayList<>();
        for (Part s : standard.values()) {
            Part o = order.get(s.code);
            if (o == null) {
                out.add(new BomDifference(lineId, productCode, QuotationViews.DIFF_MISSING_IN_ORDER, s.code, s.name,
                        s.spec, null, s.qty));
            } else if (o.qty.compareTo(s.qty) != 0) {
                out.add(new BomDifference(lineId, productCode, QuotationViews.DIFF_QTY, s.code, s.name, s.spec,
                        o.qty, s.qty));
            }
        }
        for (Part o : order.values()) {
            if (!standard.containsKey(o.code)) {
                out.add(new BomDifference(lineId, productCode, QuotationViews.DIFF_NOT_IN_STANDARD, o.code, o.name,
                        o.spec, o.qty, null));
            }
        }
        return out;
    }

    private static final class Part {
        final String code;
        final String name;
        final String spec;
        BigDecimal qty = BigDecimal.ZERO;

        Part(String code, String name, String spec) {
            this.code = code;
            this.name = name;
            this.spec = spec;
        }
    }

    /** Priced parts by material code, quantity per ONE finished product, in BOM order. */
    private static Map<String, Part> pricedParts(List<BomLineRow> rows) {
        Map<String, BomLineRow> byKey = new HashMap<>();
        for (BomLineRow r : rows) {
            if (r.lineKey() != null) {
                byKey.put(r.lineKey(), r);
            }
        }
        Map<String, Part> out = new LinkedHashMap<>();
        for (BomLineRow r : rows) {
            if (r.materialCode() == null || !(r.leaf() || r.processing())) {
                continue;
            }
            Part p = out.computeIfAbsent(r.materialCode(), c -> new Part(c, r.materialName(), r.spec()));
            p.qty = p.qty.add(perUnit(r, byKey)).stripTrailingZeros();
        }
        return out;
    }

    /** Usage multiplied up the parent chain (a missing usage counts as 1, a loop stops). */
    static BigDecimal perUnit(BomLineRow r, Map<String, BomLineRow> byKey) {
        BigDecimal q = r.qtyPerUnit() == null ? BigDecimal.ONE : r.qtyPerUnit();
        Set<String> seen = new HashSet<>();
        String parent = r.parentKey();
        while (parent != null && seen.add(parent)) {
            BomLineRow p = byKey.get(parent);
            if (p == null) {
                break;
            }
            q = q.multiply(p.qtyPerUnit() == null ? BigDecimal.ONE : p.qtyPerUnit());
            parent = p.parentKey();
        }
        return q;
    }
}
