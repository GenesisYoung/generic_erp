package com.gsgd.generic_erp.dto.purchase;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import com.gsgd.generic_erp.dto.purchase.QuotationViews.Item;

/**
 * Request and response shapes of purchase price verification (采购价格核查,
 * {@code /api/price-verification}). A purchaser looks up a finished or
 * semi-finished part by its code, without a sales order, and checks the
 * purchase prices of its standard BOM. The BOM lines are priced exactly like
 * a quotation ({@link Item}): last purchase price first (with its date and PO
 * no.), the cheapest valid purchase strategy price only when the material was
 * never bought, or a price typed in by hand. Prices INCLUDE tax. Nothing is
 * stored.
 */
public final class PriceVerificationViews {

    private PriceVerificationViews() {
    }

    /** FINISHED (成品: not used inside another BOM) or SEMI (半成品: used inside another BOM). */
    public static final String KIND_FINISHED = "FINISHED";
    public static final String KIND_SEMI = "SEMI";

    /**
     * One part that has a standard BOM. {@code madeType}: 0 bought, 2 made
     * in-house, 3 outsourced processing (PRODUCT.MADETYPE).
     */
    public record Part(String code, String name, String spec, String unit, String partClass, String className,
            Integer madeType, String kind, boolean hasProductBom, boolean hasPackagingBom) {
    }

    /**
     * The priced standard BOM of ONE part. {@code productItems} /
     * {@code packagingItems}: every bought line (qtyPerUnit = usage in one
     * part, unitTotalPrice = unit price x usage). {@code productUnitCost} +
     * {@code packagingUnitCost} = {@code bomUnitCost}, the material cost of
     * one part (null when nothing has a price). {@code priceCheckLow} /
     * {@code priceCheckHigh}: the band (e.g. 0.8 to 1.2) a price must stay in
     * around the last purchase price to be OK.
     */
    public record PartPrices(Part part, List<Item> productItems, List<Item> packagingItems,
            BigDecimal productUnitCost, BigDecimal packagingUnitCost, BigDecimal bomUnitCost, String currency,
            int missingPriceCount, int priceWarningCount, BigDecimal priceCheckLow, BigDecimal priceCheckHigh,
            List<String> warnings, LocalDateTime generatedAt) {
    }

    /**
     * Changes the purchaser makes on the page, for this check only.
     * {@code selections}: material code to the key of the price to use
     * (LAST_PURCHASE or a strategy supplier code). {@code manualPrices}:
     * material code to a unit price including tax typed in by hand.
     */
    public record VerifyRequest(Map<String, String> selections, Map<String, BigDecimal> manualPrices) {
    }
}
