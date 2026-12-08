package com.gsgd.generic_erp.dto.purchase;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * Request and response shapes of the purchase quotation (报价方案) API. All
 * rates are percentages (2.5 = 2.5%); amounts are in the purchase strategy's
 * currency (one currency per quotation; a warning says when prices mix).
 * Material prices INCLUDE tax (last purchase ORDSPHS2.PRICETAX, purchase
 * strategy PHSSPROMOT2.PRICE, typed-in prices).
 */
public final class QuotationViews {

    private QuotationViews() {
    }

    /** Fee rates, margin tiers and the unit price check band. */
    public record Settings(List<Fee> fees, List<MarginTier> marginTiers, BigDecimal priceCheckLow,
            BigDecimal priceCheckHigh) {
    }

    /**
     * One additional fee: code (QuotationFeeCode), base (QuotationFeeBase), rate.
     * For base FIXED, {@code ratePercent} is an amount per finished product.
     */
    public record Fee(String code, String base, BigDecimal ratePercent, boolean enabled) {
    }

    /**
     * Profit margin used when the order line quantity (pieces of one product)
     * is at least {@code minQty}, as on the manual sheet: 3,000 pieces or more
     * 10% (销售底价), fewer 15% (MOQ 1,000). The profit is a percentage of the
     * BOM cost per unit.
     */
    public record MarginTier(BigDecimal minQty, BigDecimal ratePercent) {
    }

    /**
     * BOM status of an order: BOTH (product + packaging BOM), PRODUCT_ONLY,
     * PACKAGING_ONLY or NONE.
     */
    public record OrderSummary(String orderNo, String customerCode, String customerName, LocalDate orderDate,
            LocalDate deliveryDate, String planNo, LocalDate planDate, int lineCount, BigDecimal totalQty,
            boolean hasProductBom, boolean hasPackagingBom, String bomStatus, int planLines,
            int planLinesBought) {
    }

    /**
     * One order line (product). {@code materialCost}: its priced BOM lines for
     * the whole line quantity; {@code bomUnitCost}: the BOM cost of ONE
     * finished product (sum of the unit total prices); {@code unitPrice}: the
     * quoted price of one product, calculated from bomUnitCost (see
     * {@link UnitCalc}); {@code totalPrice} = unitPrice x qty. Null on the way
     * in and when the line has no priced material.
     */
    public record OrderLine(String lineId, String productCode, String productName, String spec, BigDecimal qty,
            String unit, String productBomCode, String packagingBomCode, BigDecimal materialCost,
            BigDecimal totalPrice, BigDecimal unitPrice, BigDecimal bomUnitCost) {

        public OrderLine(String lineId, String productCode, String productName, String spec, BigDecimal qty,
                String unit, String productBomCode, String packagingBomCode) {
            this(lineId, productCode, productName, spec, qty, unit, productBomCode, packagingBomCode, null, null,
                    null, null);
        }
    }

    /**
     * The calculation for ONE finished product of an order line: every base
     * amount is per unit. bomUnitCost = productUnitCost + packagingUnitCost
     * (sums of the unit total prices); costBeforeProfit = bomUnitCost +
     * MATERIAL, FIXED and COST fees; profit = bomUnitCost x margin, the tier
     * chosen by the order line quantity ({@code marginTierMin} = the tier's
     * minimum quantity); unitPrice = costBeforeProfit + profit + PRICE fees;
     * totalPrice = unitPrice x qty.
     */
    public record UnitCalc(String lineId, String productCode, String productName, BigDecimal qty,
            BigDecimal productUnitCost, BigDecimal packagingUnitCost, BigDecimal bomUnitCost,
            List<FeeAmount> fees, BigDecimal costBeforeProfit, BigDecimal marginRate, BigDecimal marginTierMin,
            boolean marginOverridden, BigDecimal profit, BigDecimal unitPrice, BigDecimal totalPrice) {
    }

    /** A bought material, or the outsourced processing fee (委外加工费) of a part processed for us. */
    public static final String ITEM_MATERIAL = "MATERIAL";
    public static final String ITEM_PROCESSING = "PROCESSING";

    /**
     * One price a material can be bought at. {@code source} LAST_PURCHASE (the
     * material's most recent purchase order line: {@code purchaseDate},
     * {@code poNo}) or STRATEGY (purchase strategy 采购策略: {@code validFrom} /
     * {@code validTo}). {@code key} is what {@link CalculateRequest#selections}
     * names to choose it: {@link #LAST_PURCHASE_KEY} or the supplier code of a
     * strategy price.
     */
    public record SupplierPrice(String key, String source, String supplierCode, String supplierName,
            BigDecimal price, BigDecimal taxRate, String currency, LocalDate validFrom, LocalDate validTo,
            LocalDate purchaseDate, String poNo, String orderNo) {

        public static final String LAST_PURCHASE_KEY = "LAST_PURCHASE";
        public static final String ORDER_HISTORY_KEY = "ORDER_HISTORY";

        /** Without a sales order no. (only ORDER_HISTORY prices have one). */
        public SupplierPrice(String key, String source, String supplierCode, String supplierName, BigDecimal price,
                BigDecimal taxRate, String currency, LocalDate validFrom, LocalDate validTo, LocalDate purchaseDate,
                String poNo) {
            this(key, source, supplierCode, supplierName, price, taxRate, currency, validFrom, validTo, purchaseDate,
                    poNo, null);
        }

        /** A purchase strategy price. */
        public static SupplierPrice strategy(String supplierCode, String supplierName, BigDecimal price,
                BigDecimal taxRate, String currency, LocalDate validFrom, LocalDate validTo) {
            return new SupplierPrice(supplierCode, PRICE_SOURCE_STRATEGY, supplierCode, supplierName, price,
                    taxRate, currency, validFrom, validTo, null, null);
        }
    }

    public static final String PRICE_SOURCE_LAST_PURCHASE = "LAST_PURCHASE";
    /**
     * Price verification: the price paid on a purchase order line bought for
     * an earlier sales order of the same part ({@code orderNo}), newest order
     * first. Comes before LAST_PURCHASE (decided 2026-12-08).
     */
    public static final String PRICE_SOURCE_ORDER_HISTORY = "ORDER_HISTORY";
    public static final String PRICE_SOURCE_STRATEGY = "STRATEGY";
    /** Unit price typed in by the purchaser ({@link CalculateRequest#manualPrices}). */
    public static final String PRICE_SOURCE_MANUAL = "MANUAL";

    /**
     * One priced BOM line. {@code kind} PRODUCT or PACKAGING. {@code suppliers}:
     * the last purchase price first (when the material was bought before),
     * then the purchase strategy prices, cheapest first. Without a choice of
     * the purchaser the last purchase price is used, and the cheapest strategy
     * price only when there is none. {@code priceSource} says which one the
     * line uses (LAST_PURCHASE / STRATEGY / MANUAL, null without a price);
     * {@code lastPurchaseDate} / {@code lastPurchaseNo} are set when it is
     * LAST_PURCHASE or ORDER_HISTORY; {@code historyOrderNo} (the earlier sales
     * order) only for ORDER_HISTORY.
     * {@code cheapestPrice} is the cheapest strategy price. {@code priceCheck}:
     * OK, HIGH, LOW (selected price outside the band around a SECOND price:
     * the cheapest strategy price when the line uses the last purchase price,
     * otherwise {@code basePrice}, the last purchase price), NO_BASE (no second
     * price to compare with) or NO_PRICE (no price at all: the line counts as
     * 0 and the quotation is incomplete). {@code itemType}: MATERIAL (a bought part) or PROCESSING
     * (a part made for us by an outsourced processor from our materials: its
     * sub-parts are priced as materials and this line adds the processing
     * fee). {@code unitTotalPrice} = unitPrice x qtyPerUnit: its cost in ONE
     * finished product.
     */
    public record Item(String kind, String bomCode, String lineId, String productCode, Integer lineNo,
            Integer level,
            String materialCode, String materialName, String spec, String unit, String materialClass,
            BigDecimal qtyPerUnit, BigDecimal orderQty, BigDecimal totalQty, List<SupplierPrice> suppliers,
            String selectedKey, String selectedSupplierCode, String selectedSupplierName, BigDecimal unitPrice,
            BigDecimal amount, BigDecimal cheapestPrice, BigDecimal basePrice, String priceCheck,
            String priceSource, LocalDate lastPurchaseDate, String lastPurchaseNo, String itemType,
            BigDecimal unitTotalPrice, String historyOrderNo) {
    }

    /** {@code amount} = {@code baseAmount} x {@code ratePercent} / 100. */
    public record FeeAmount(String code, String base, BigDecimal ratePercent, BigDecimal baseAmount,
            BigDecimal amount) {
    }

    /**
     * The quotation plan of one order. Fees, margin and price are calculated
     * per finished product of each order line ({@code units}, base amounts per
     * unit). The order figures add them up: fees, costBeforeProfit, profit and
     * totalPrice = sum over the lines of the per-unit amount x qty;
     * materialCost = productMaterialCost + packagingMaterialCost (whole
     * order); unitPrice = totalPrice / total order quantity. marginRate and
     * marginTierMin are those of the first line (each line has its own in
     * {@code units}).
     */
    public record Plan(OrderSummary order, List<OrderLine> lines, List<Item> productItems,
            List<Item> packagingItems, BigDecimal productMaterialCost, BigDecimal packagingMaterialCost,
            BigDecimal materialCost, List<FeeAmount> fees, BigDecimal costBeforeProfit, BigDecimal marginRate,
            BigDecimal marginTierMin, boolean marginOverridden, BigDecimal profit, BigDecimal totalPrice,
            BigDecimal unitPrice, String currency, int missingPriceCount, int priceWarningCount,
            List<String> warnings, LocalDateTime generatedAt, List<UnitCalc> units, String bomSource,
            List<BomDifference> bomDifferences) {

        /** A plan priced from the order BOM, not yet compared with the standard BOM. */
        public Plan(OrderSummary order, List<OrderLine> lines, List<Item> productItems, List<Item> packagingItems,
                BigDecimal productMaterialCost, BigDecimal packagingMaterialCost, BigDecimal materialCost,
                List<FeeAmount> fees, BigDecimal costBeforeProfit, BigDecimal marginRate, BigDecimal marginTierMin,
                boolean marginOverridden, BigDecimal profit, BigDecimal totalPrice, BigDecimal unitPrice,
                String currency, int missingPriceCount, int priceWarningCount, List<String> warnings,
                LocalDateTime generatedAt, List<UnitCalc> units) {
            this(order, lines, productItems, packagingItems, productMaterialCost, packagingMaterialCost,
                    materialCost, fees, costBeforeProfit, marginRate, marginTierMin, marginOverridden, profit,
                    totalPrice, unitPrice, currency, missingPriceCount, priceWarningCount, warnings, generatedAt,
                    units, BOM_SOURCE_ORDER, List.of());
        }

        /** The same plan with the BOM it was priced from and its differences from the other BOM. */
        public Plan withBom(String source, List<BomDifference> differences) {
            return new Plan(order, lines, productItems, packagingItems, productMaterialCost, packagingMaterialCost,
                    materialCost, fees, costBeforeProfit, marginRate, marginTierMin, marginOverridden, profit,
                    totalPrice, unitPrice, currency, missingPriceCount, priceWarningCount, warnings, generatedAt,
                    units, source, List.copyOf(differences));
        }
    }

    /** The product part of the quotation comes from the order BOM (ORDBOM1/ORDBOM2, default). */
    public static final String BOM_SOURCE_ORDER = "ORDER";
    /** The product part of the quotation comes from the standard BOM (产品资料 > 产品BOM, PRODBOM). */
    public static final String BOM_SOURCE_STANDARD = "STANDARD";

    /** A priced part of the standard BOM that the order BOM does not have. */
    public static final String DIFF_MISSING_IN_ORDER = "MISSING_IN_ORDER";
    /** A priced part of the order BOM that the standard BOM does not have (an added or swapped part). */
    public static final String DIFF_NOT_IN_STANDARD = "NOT_IN_STANDARD";
    /** A part in both BOMs with a different quantity per finished product. */
    public static final String DIFF_QTY = "QTY";

    /**
     * One difference between the order BOM and the standard BOM of an order
     * line's product, compared on the parts that are priced (bought parts
     * and outsourced processing). Quantities are per ONE finished product
     * (null where the BOM does not have the part). {@code type}: one of the
     * DIFF_ constants.
     */
    public record BomDifference(String lineId, String productCode, String type, String materialCode,
            String materialName, String spec, BigDecimal orderQtyPerUnit, BigDecimal standardQtyPerUnit) {
    }

    /**
     * Changes the purchaser makes on the quotation page. {@code selections}:
     * material code to the {@link SupplierPrice#key} of the price to use
     * (LAST_PURCHASE or a strategy supplier code; missing = last purchase,
     * else cheapest strategy price). {@code manualPrices}: material code to a
     * unit price including tax typed in by the purchaser, for a material
     * without any price; it wins over every other price (0 or less = none). {@code fees}: rate
     * overrides by code for this quotation only. {@code marginRate}: fixed
     * margin instead of the tier (null = tier). {@code bomSource}: ORDER
     * (or null) prices the product part from the order BOM, STANDARD from the
     * standard BOM (产品资料 > 产品BOM); packaging always comes from the order.
     */
    public record CalculateRequest(Map<String, String> selections, List<Fee> fees, BigDecimal marginRate,
            Map<String, BigDecimal> manualPrices, String bomSource) {

        public CalculateRequest(Map<String, String> selections, List<Fee> fees, BigDecimal marginRate) {
            this(selections, fees, marginRate, null, null);
        }

        public CalculateRequest(Map<String, String> selections, List<Fee> fees, BigDecimal marginRate,
                Map<String, BigDecimal> manualPrices) {
            this(selections, fees, marginRate, manualPrices, null);
        }
    }
}
