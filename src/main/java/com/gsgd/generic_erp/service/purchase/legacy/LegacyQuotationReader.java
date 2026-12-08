package com.gsgd.generic_erp.service.purchase.legacy;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;

/**
 * Reads what a purchase quotation (报价方案) needs from the old ERP: orders
 * whose purchase plan exists but nothing is bought yet, their order BOMs and
 * the supplier prices of the purchase strategy (采购策略). Read-only by
 * contract.
 */
public interface LegacyQuotationReader {

    /** True when all three queries are configured. */
    boolean supported();

    /** Order lines of plans dated on or after {@code since}, at most {@code limit}. */
    List<OrderLineRow> orderLines(LocalDate since, int limit);

    /**
     * BOM lines of one customer order. {@code lineIds} are the ERIs of its
     * order lines (ORDCORD2.ERI) as {@link #orderLines} read them; the query
     * selects by them, so it finds exactly the lines the order list showed.
     */
    List<BomLineRow> bomLines(String orderNo, Collection<String> lineIds);

    /**
     * Packaging lines for order lines that have no packaging BOM of their own
     * (no ORDBOM3 rows): the packaging BOM of the newest other order line of
     * the same product, else the product's standard packaging BOM (PKPRODBOM).
     * Same row shape as {@link #bomLines}, with {@code fallbackFrom} set.
     * Empty when the query is not configured.
     */
    default List<BomLineRow> packagingFallback(String orderNo, Collection<String> lineIds) {
        return List.of();
    }

    /**
     * One log line that says which server and database the application reads
     * and how many rows each step of the BOM lookup finds. Only called when
     * {@link #bomLines} returned nothing.
     */
    default String diagnose(String orderNo, Collection<String> lineIds) {
        return "";
    }

    /**
     * True when the part search and the standard BOM query of price
     * verification (采购价格核查) are configured.
     */
    default boolean partsSupported() {
        return false;
    }

    /**
     * Finished and semi-finished parts (成品 / 半成品: parts that have a
     * standard BOM) whose code, name or spec contains {@code keyword}, at most
     * {@code limit}. {@code kind}: ALL, FINISHED (not used inside another
     * BOM) or SEMI (used inside another BOM).
     */
    default List<PartRow> parts(String keyword, String kind, int limit) {
        return List.of();
    }

    /**
     * The standard BOM of one part (no sales order needed), in the same shape
     * as {@link #bomLines}: {@code lineId} and {@code productCode} are the
     * part code and {@code orderQty} is 1, so the quantities are per ONE part.
     */
    default List<BomLineRow> partBomLines(String partCode) {
        return List.of();
    }

    /**
     * One part that has a standard BOM. {@code madeType}: PRODUCT.MADETYPE
     * (0 bought, 2 made in-house, 3 outsourced processing). {@code usedAsComponent}:
     * it is a sub-part of another BOM, so it is a semi-finished part.
     */
    record PartRow(String code, String name, String spec, String unit, String partClass, String className,
            Integer madeType, boolean hasProductBom, boolean hasPackagingBom, boolean usedAsComponent) {
    }

    /** Valid supplier prices of the given materials (any order). */
    List<PriceRow> prices(Collection<String> materialCodes);

    /**
     * One customer order line that can be quoted. {@code planLines} and
     * {@code planLinesBought} count the lines of its purchase plan and how many
     * of them already have a purchase order line (null when not known).
     */
    record OrderLineRow(String orderNo, String customerCode, String customerName, LocalDate orderDate,
            LocalDate deliveryDate, String planNo, LocalDate planDate, String lineId, String productCode,
            String productName, String spec, BigDecimal qty, String unit, String productBomCode,
            String packagingBomCode, Integer planLines, Integer planLinesBought) {
    }

    /**
     * One BOM line. {@code bomKind} is PRODUCT, PACKAGING or null (then the
     * material class decides). {@code qtyPerUnit} is the quantity per ONE
     * parent ({@code parentKey}); the calculator multiplies it up the tree
     * ({@code lineKey} / {@code parentKey}) to get the quantity per finished
     * product. {@code orderQty} is the order line quantity. {@code basePrice}
     * is the price including tax of the material's most recent purchase order
     * line, {@code lastPurchase} where it comes from (null when not known).
     * {@code processing}: a part with sub-parts that an outsourced processor
     * makes for us (PRODUCT.MADETYPE = 3): its processing fee is priced too.
     * {@code boughtParent}: a bought part (PRODUCT.MADETYPE = 0, not virtual)
     * that has sub-lines. Only its sub-lines are priced, so the quotation warns
     * about it (order 26398: the discontinued radar module 602-100229 held the
     * driver and wires as sub-lines, and its own cost was left out).
     */
    record BomLineRow(String bomKind, String bomCode, String lineId, String productCode, BigDecimal orderQty,
            Integer lineNo, Integer level, String materialCode, String materialName, String spec, String unit,
            String materialClass, BigDecimal qtyPerUnit, boolean leaf, BigDecimal basePrice, String lineKey,
            String parentKey, LastPurchase lastPurchase, boolean processing, String fallbackFrom,
            boolean boughtParent, OrderHistory orderHistory) {

        public BomLineRow(String bomKind, String bomCode, String lineId, String productCode, BigDecimal orderQty,
                Integer lineNo, Integer level, String materialCode, String materialName, String spec, String unit,
                String materialClass, BigDecimal qtyPerUnit, boolean leaf, BigDecimal basePrice, String lineKey,
                String parentKey, LastPurchase lastPurchase, boolean processing, String fallbackFrom,
                boolean boughtParent) {
            this(bomKind, bomCode, lineId, productCode, orderQty, lineNo, level, materialCode, materialName, spec,
                    unit, materialClass, qtyPerUnit, leaf, basePrice, lineKey, parentKey, lastPurchase, processing,
                    fallbackFrom, boughtParent, null);
        }

        public BomLineRow(String bomKind, String bomCode, String lineId, String productCode, BigDecimal orderQty,
                Integer lineNo, Integer level, String materialCode, String materialName, String spec, String unit,
                String materialClass, BigDecimal qtyPerUnit, boolean leaf, BigDecimal basePrice, String lineKey,
                String parentKey, LastPurchase lastPurchase, boolean processing, String fallbackFrom) {
            this(bomKind, bomCode, lineId, productCode, orderQty, lineNo, level, materialCode, materialName, spec,
                    unit, materialClass, qtyPerUnit, leaf, basePrice, lineKey, parentKey, lastPurchase, processing,
                    fallbackFrom, false);
        }

        /** This line moved to another order line, BOM kind and key prefix (the standard BOM of an order line). */
        public BomLineRow relocate(String newBomKind, String newLineId, String newProductCode,
                BigDecimal newOrderQty, String keyPrefix) {
            return new BomLineRow(newBomKind, bomCode, newLineId, newProductCode, newOrderQty, lineNo, level,
                    materialCode, materialName, spec, unit, materialClass, qtyPerUnit, leaf, basePrice,
                    lineKey == null ? null : keyPrefix + lineKey, parentKey == null ? null : keyPrefix + parentKey,
                    // The part's own order history is for price verification only, not for a quotation.
                    lastPurchase, processing, fallbackFrom, boughtParent, null);
        }

        /**
         * @param fallbackFrom set only on packaging lines borrowed because the
         *                     order line has no packaging BOM: the earlier order
         *                     no. they come from, or PKPRODBOM (standard BOM)
         */
        public BomLineRow(String bomKind, String bomCode, String lineId, String productCode, BigDecimal orderQty,
                Integer lineNo, Integer level, String materialCode, String materialName, String spec, String unit,
                String materialClass, BigDecimal qtyPerUnit, boolean leaf, BigDecimal basePrice, String lineKey,
                String parentKey, LastPurchase lastPurchase, boolean processing) {
            this(bomKind, bomCode, lineId, productCode, orderQty, lineNo, level, materialCode, materialName, spec,
                    unit, materialClass, qtyPerUnit, leaf, basePrice, lineKey, parentKey, lastPurchase, processing,
                    null, false);
        }

        public BomLineRow(String bomKind, String bomCode, String lineId, String productCode, BigDecimal orderQty,
                Integer lineNo, Integer level, String materialCode, String materialName, String spec, String unit,
                String materialClass, BigDecimal qtyPerUnit, boolean leaf, BigDecimal basePrice, String lineKey,
                String parentKey) {
            this(bomKind, bomCode, lineId, productCode, orderQty, lineNo, level, materialCode, materialName, spec,
                    unit, materialClass, qtyPerUnit, leaf, basePrice, lineKey, parentKey, null, false, null, false);
        }

        public BomLineRow(String bomKind, String bomCode, String lineId, String productCode, BigDecimal orderQty,
                Integer lineNo, Integer level, String materialCode, String materialName, String spec, String unit,
                String materialClass, BigDecimal qtyPerUnit, boolean leaf, BigDecimal basePrice, String lineKey,
                String parentKey, LastPurchase lastPurchase) {
            this(bomKind, bomCode, lineId, productCode, orderQty, lineNo, level, materialCode, materialName, spec,
                    unit, materialClass, qtyPerUnit, leaf, basePrice, lineKey, parentKey, lastPurchase, false, null,
                    false);
        }
    }

    /**
     * Price verification: the price INCLUDING tax of the newest purchase order
     * line bought for an earlier sales order ({@code orderNo}) of the part
     * being checked, with its supplier, PO date and PO no.
     */
    record OrderHistory(BigDecimal price, String supplierCode, String supplierName, LocalDate date, String poNo,
            String orderNo, BigDecimal taxRate, String currency) {
    }

    /** The most recent purchase order line of a material: supplier, date, PO no., tax rate %, currency. */
    record LastPurchase(String supplierCode, String supplierName, LocalDate date, String poNo, BigDecimal taxRate,
            String currency) {
    }

    /**
     * One supplier's price for one material. {@code processing}: an outsourced
     * processing fee (委外加工, PHSSPROMOT1.SPTYPE = 1), not the price of the
     * whole part.
     */
    record PriceRow(String materialCode, String supplierCode, String supplierName, BigDecimal price,
            BigDecimal taxRate, String currency, LocalDate validFrom, LocalDate validTo, boolean processing) {

        public PriceRow(String materialCode, String supplierCode, String supplierName, BigDecimal price,
                BigDecimal taxRate, String currency, LocalDate validFrom, LocalDate validTo) {
            this(materialCode, supplierCode, supplierName, price, taxRate, currency, validFrom, validTo, false);
        }
    }
}
