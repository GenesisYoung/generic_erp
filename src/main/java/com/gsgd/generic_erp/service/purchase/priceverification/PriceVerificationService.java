package com.gsgd.generic_erp.service.purchase.priceverification;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import com.gsgd.generic_erp.configuration.i18n.I18n;
import com.gsgd.generic_erp.dto.purchase.PriceVerificationViews;
import com.gsgd.generic_erp.dto.purchase.PriceVerificationViews.Part;
import com.gsgd.generic_erp.dto.purchase.PriceVerificationViews.PartPrices;
import com.gsgd.generic_erp.dto.purchase.PriceVerificationViews.VerifyRequest;
import com.gsgd.generic_erp.dto.purchase.QuotationViews.OrderLine;
import com.gsgd.generic_erp.dto.purchase.QuotationViews.OrderSummary;
import com.gsgd.generic_erp.dto.purchase.QuotationViews.Plan;
import com.gsgd.generic_erp.dto.purchase.QuotationViews.Settings;
import com.gsgd.generic_erp.dto.purchase.QuotationViews.UnitCalc;
import com.gsgd.generic_erp.service.purchase.legacy.LegacyErpProperties;
import com.gsgd.generic_erp.service.purchase.legacy.LegacyQuotationReader;
import com.gsgd.generic_erp.service.purchase.legacy.LegacyQuotationReader.BomLineRow;
import com.gsgd.generic_erp.service.purchase.legacy.LegacyQuotationReader.PartRow;
import com.gsgd.generic_erp.service.purchase.legacy.LegacyQuotationReader.PriceRow;
import com.gsgd.generic_erp.service.purchase.quotation.QuotationCalculator;
import com.gsgd.generic_erp.service.purchase.quotation.QuotationException;
import com.gsgd.generic_erp.service.purchase.quotation.QuotationService;
import com.gsgd.generic_erp.service.purchase.quotation.QuotationSettingsService;

import lombok.RequiredArgsConstructor;

/**
 * Purchase price verification (采购价格核查): find a finished or
 * semi-finished part by its code (no sales order needed) and price its
 * standard BOM (PRODBOM / PKPRODBOM in the old ERP) with the quotation rules,
 * for ONE part. It reuses {@link QuotationCalculator}, so a material gets the
 * same price here as on a quotation: the last purchase price first, else the
 * cheapest valid purchase strategy price, else a price typed in by hand.
 * Fees and profit are not part of this check. Nothing is written anywhere.
 */
@Service
@RequiredArgsConstructor
public class PriceVerificationService {

    private static final Logger log = LoggerFactory.getLogger(PriceVerificationService.class);

    /** A shorter keyword would match too many parts. */
    static final int MIN_KEYWORD = 2;

    private final ObjectProvider<LegacyQuotationReader> readerProvider;
    private final ObjectProvider<LegacyErpProperties> legacyProperties;
    private final QuotationSettingsService settingsService;

    @Value("${erp.purchase.zone:Asia/Shanghai}")
    private String zone = "Asia/Shanghai";

    @Value("${erp.purchase.quotation.packaging-class-prefixes:3}")
    private List<String> packagingClassPrefixes = List.of("3");

    /**
     * Part classes (PRODUCT.CLAS, else the part code) that are finished goods
     * (成品) and semi-finished goods (半成品). Codes follow their class: 903-W2713H
     * is a finished lamp, 601 PCBA / 602 module / 603 kit / 604 accessory pack
     * are semi-finished (order 26xxx BOM checked 2026-12-08). Being a sub-part of
     * another BOM does NOT make a part semi-finished: 903-W2713H is a sub-part
     * of the customer variant CHA422-903-W2713H. Parts matching neither list fall
     * back to that rule.
     */
    @Value("${erp.purchase.price-verification.finished-prefixes:9}")
    List<String> finishedPrefixes = List.of("9");

    @Value("${erp.purchase.price-verification.semi-prefixes:6}")
    List<String> semiPrefixes = List.of("6");

    Clock clock = Clock.systemUTC();

    /** True when the old ERP is connected and the part queries are set. */
    public boolean available() {
        LegacyQuotationReader r = readerProvider.getIfAvailable();
        return r != null && r.partsSupported();
    }

    /**
     * Parts with a standard BOM whose code, name or spec contains the keyword;
     * an exact code match comes first, then codes starting with it.
     *
     * @param kind ALL (or null), FINISHED or SEMI
     */
    public List<Part> search(String keyword, String kind) {
        String kw = keyword == null ? "" : keyword.strip();
        if (kw.length() < MIN_KEYWORD) {
            throw new QuotationException(400, "priceVerification.error.keywordShort", String.valueOf(MIN_KEYWORD));
        }
        String k = normalizeKind(kind);
        LegacyQuotationReader reader = reader();
        LegacyErpProperties props = legacyProperties.getIfAvailable();
        int limit = props == null ? 50 : props.getQuotation().getPartSearchLimit();
        try {
            // The kind is decided here (by class), so the query reads every kind and this filters.
            return reader.parts(kw, "ALL", limit * 4).stream().map(this::part)
                    .filter(p -> "ALL".equals(k) || k.equals(p.kind())).limit(limit).toList();
        } catch (RuntimeException e) {
            log.warn("Price verification: searching parts in the old ERP failed for '{}'", kw, e);
            throw new QuotationException(502, "quotation.error.legacyRead");
        }
    }

    static String normalizeKind(String kind) {
        if (kind == null || kind.isBlank()) {
            return "ALL";
        }
        String k = kind.strip().toUpperCase(Locale.ROOT);
        return switch (k) {
            case PriceVerificationViews.KIND_FINISHED, PriceVerificationViews.KIND_SEMI -> k;
            default -> "ALL";
        };
    }

    Part part(PartRow r) {
        return new Part(r.code(), r.name(), r.spec(), r.unit(), r.partClass(), r.className(), r.madeType(),
                kind(r), r.hasProductBom(), r.hasPackagingBom());
    }

    /** FINISHED or SEMI: by class (else code) prefix, else by whether another BOM uses the part. */
    String kind(PartRow r) {
        for (String key : new String[] { r.partClass(), r.code() }) {
            if (startsWithAny(key, finishedPrefixes)) {
                return PriceVerificationViews.KIND_FINISHED;
            }
            if (startsWithAny(key, semiPrefixes)) {
                return PriceVerificationViews.KIND_SEMI;
            }
        }
        return r.usedAsComponent() ? PriceVerificationViews.KIND_SEMI : PriceVerificationViews.KIND_FINISHED;
    }

    private static boolean startsWithAny(String s, List<String> prefixes) {
        if (s == null || prefixes == null) {
            return false;
        }
        for (String p : prefixes) {
            if (p != null && !p.isBlank() && s.startsWith(p.strip())) {
                return true;
            }
        }
        return false;
    }

    /** The priced standard BOM of one part, with the purchaser's choices. */
    public PartPrices prices(String partCode, VerifyRequest request) {
        if (partCode == null || partCode.isBlank()) {
            throw new QuotationException(400, "priceVerification.error.partRequired");
        }
        String code = partCode.strip();
        LegacyQuotationReader reader = reader();
        VerifyRequest req = request == null ? new VerifyRequest(null, null) : request;
        QuotationService.checkManualPrices(req.manualPrices());
        Part part;
        List<BomLineRow> bomLines;
        List<PriceRow> prices;
        try {
            part = reader.parts(code, "ALL", 20).stream().filter(r -> code.equalsIgnoreCase(r.code())).findFirst()
                    .map(this::part).orElse(null);
            bomLines = reader.partBomLines(code);
            Set<String> materials = new LinkedHashSet<>();
            for (BomLineRow b : bomLines) {
                if ((b.leaf() || b.processing()) && b.materialCode() != null) {
                    materials.add(b.materialCode());
                }
            }
            prices = reader.prices(materials);
            log.info("Price verification: part {} -> {} standard BOM rows, {} priced materials, {} strategy prices",
                    code, bomLines.size(), materials.size(), prices.size());
        } catch (RuntimeException e) {
            log.warn("Price verification: reading the old ERP failed for part {}", code, e);
            throw new QuotationException(502, "quotation.error.legacyRead");
        }
        if (part == null && bomLines.isEmpty()) {
            throw new QuotationException(404, "priceVerification.error.partNotFound", code);
        }
        if (part == null) {
            part = new Part(code, null, null, null, null, null, null, PriceVerificationViews.KIND_FINISHED, true,
                    false);
        }
        Settings saved = settingsService.settings();
        Locale locale = I18n.currentLocale();
        OrderSummary order = new OrderSummary(code, null, null, null, null, null, null, 1, BigDecimal.ONE,
                part.hasProductBom(), part.hasPackagingBom(), null, 0, 0);
        OrderLine line = new OrderLine(code, code, part.name(), part.spec(), BigDecimal.ONE, part.unit(),
                part.hasProductBom() ? code : null, part.hasPackagingBom() ? code : null);
        Plan plan = QuotationCalculator.calculate(new QuotationCalculator.Input(order, List.of(line), bomLines,
                prices, saved, req.selections(), null, packagingClassPrefixes,
                LocalDateTime.now(clock.withZone(ZoneId.of(zone))), locale, req.manualPrices()));
        UnitCalc unit = plan.units() == null || plan.units().isEmpty() ? null : plan.units().get(0);
        List<String> warnings = new ArrayList<>();
        if (bomLines.isEmpty()) {
            warnings.add(I18n.t(locale, "priceVerification.warn.noBom"));
        }
        // The quotation's "this order has no BOM" text does not fit a part; ours is above.
        String orderNoBom = I18n.t(locale, "quotation.warn.noBom");
        plan.warnings().stream().filter(w -> !w.equals(orderNoBom)).forEach(warnings::add);
        return new PartPrices(part, plan.productItems(), plan.packagingItems(),
                unit == null ? null : unit.productUnitCost(), unit == null ? null : unit.packagingUnitCost(),
                unit == null ? null : unit.bomUnitCost(), plan.currency(), plan.missingPriceCount(),
                plan.priceWarningCount(), saved.priceCheckLow(), saved.priceCheckHigh(), warnings,
                plan.generatedAt());
    }

    private LegacyQuotationReader reader() {
        LegacyQuotationReader r = readerProvider.getIfAvailable();
        if (r == null || !r.partsSupported()) {
            throw new QuotationException(503, "priceVerification.error.legacyOff");
        }
        return r;
    }
}
