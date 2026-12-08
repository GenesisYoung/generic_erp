package com.gsgd.generic_erp.service.purchase.quotation;

import static com.gsgd.generic_erp.dto.purchase.QuotationViews.BOM_SOURCE_ORDER;
import static com.gsgd.generic_erp.dto.purchase.QuotationViews.BOM_SOURCE_STANDARD;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import com.gsgd.generic_erp.configuration.i18n.I18n;
import com.gsgd.generic_erp.dto.purchase.QuotationViews.BomDifference;
import com.gsgd.generic_erp.dto.purchase.QuotationViews.CalculateRequest;
import com.gsgd.generic_erp.dto.purchase.QuotationViews.OrderLine;
import com.gsgd.generic_erp.dto.purchase.QuotationViews.OrderSummary;
import com.gsgd.generic_erp.dto.purchase.QuotationViews.Plan;
import com.gsgd.generic_erp.dto.purchase.QuotationViews.Settings;
import com.gsgd.generic_erp.service.purchase.legacy.LegacyErpProperties;
import com.gsgd.generic_erp.service.purchase.legacy.LegacyQuotationReader;
import com.gsgd.generic_erp.service.purchase.legacy.LegacyQuotationReader.BomLineRow;
import com.gsgd.generic_erp.service.purchase.legacy.LegacyQuotationReader.OrderLineRow;
import com.gsgd.generic_erp.service.purchase.legacy.LegacyQuotationReader.PriceRow;

import lombok.RequiredArgsConstructor;

/**
 * Purchase quotations (报价方案): lists the orders that can be quoted (purchase
 * plan made, nothing bought yet) with their BOM status, and builds the
 * quotation plan of one order from its BOMs and the purchase strategy prices.
 * Nothing is written to the old ERP or stored here: a plan is calculated on
 * every request (the purchaser's supplier choices travel with the request).
 */
@Service
@RequiredArgsConstructor
public class QuotationService {

    private static final Logger log = LoggerFactory.getLogger(QuotationService.class);

    /** The order list is read again after this long (the old-ERP query is not cheap). */
    static final Duration CACHE_TTL = Duration.ofMinutes(5);

    public static final String BOM_BOTH = "BOTH";
    public static final String BOM_PRODUCT_ONLY = "PRODUCT_ONLY";
    public static final String BOM_PACKAGING_ONLY = "PACKAGING_ONLY";
    public static final String BOM_NONE = "NONE";

    private final ObjectProvider<LegacyQuotationReader> readerProvider;
    private final ObjectProvider<LegacyErpProperties> legacyProperties;
    private final QuotationSettingsService settingsService;

    @Value("${erp.purchase.zone:Asia/Shanghai}")
    private String zone = "Asia/Shanghai";

    @Value("${erp.purchase.quotation.packaging-class-prefixes:3}")
    private List<String> packagingClassPrefixes = List.of("3");

    /** List plans that are partly bought too (false = only plans with nothing bought yet). */
    /** A BOM part whose name contains one of these is discontinued (e.g. 雷达微波模块（永久停用）). */
    @Value("${erp.purchase.quotation.discontinued-markers:停用}")
    List<String> discontinuedMarkers = List.of("停用");

    @Value("${erp.purchase.quotation.include-partly-bought:true}")
    boolean includePartlyBought = true;

    /** "all": every open sales order is listed; "unbought": only orders whose plan is not fully bought. */
    @Value("${erp.purchase.quotation.order-scope:all}")
    String orderScope = "all";

    Clock clock = Clock.systemUTC();

    private volatile Snapshot snapshot;

    private record Snapshot(Instant readAt, Map<String, List<OrderLineRow>> byOrder) {
    }

    /** True when the old ERP is connected and the three quotation queries are set. */
    public boolean available() {
        LegacyQuotationReader r = readerProvider.getIfAvailable();
        return r != null && r.supported();
    }

    /**
     * Orders that can be quoted, newest plan first.
     *
     * @param bom     ALL (or null), WITH (at least one BOM), WITHOUT (no BOM),
     *                or one of BOTH / PRODUCT_ONLY / PACKAGING_ONLY / NONE
     * @param keyword part of the order no., customer or product (ignoring case)
     */
    public List<OrderSummary> orders(String bom, String keyword, boolean refresh) {
        Map<String, List<OrderLineRow>> byOrder = load(refresh);
        String kw = keyword == null || keyword.isBlank() ? null : keyword.strip().toLowerCase(Locale.ROOT);
        List<OrderSummary> out = new ArrayList<>();
        for (List<OrderLineRow> rows : byOrder.values()) {
            OrderSummary s = summary(rows);
            if (matchesBom(s, bom) && (kw == null || matchesKeyword(rows, kw))) {
                out.add(s);
            }
        }
        // Newest sales order first; orders without a plan sort after those with one on the same day.
        out.sort(Comparator.comparing(OrderSummary::orderDate, Comparator.nullsLast(Comparator.reverseOrder()))
                .thenComparing(OrderSummary::planDate, Comparator.nullsLast(Comparator.reverseOrder()))
                .thenComparing(OrderSummary::orderNo, Comparator.reverseOrder()));
        return out;
    }

    /** The quotation plan of one order, with the purchaser's changes. */
    public Plan plan(String orderNo, CalculateRequest request) {
        if (orderNo == null || orderNo.isBlank()) {
            throw new QuotationException(400, "quotation.error.orderRequired");
        }
        LegacyQuotationReader reader = reader();
        List<OrderLineRow> rows = load(false).get(orderNo.strip());
        if (rows == null) {
            // Maybe it became eligible after the last read.
            rows = load(true).get(orderNo.strip());
        }
        if (rows == null) {
            throw new QuotationException(404, "quotation.error.orderNotFound", orderNo.strip());
        }
        CalculateRequest req = request == null ? new CalculateRequest(null, null, null, null) : request;
        String bomSource = bomSource(req.bomSource());
        List<BomLineRow> bomLines;
        List<PriceRow> prices;
        List<String> notes = new ArrayList<>();
        List<BomDifference> differences;
        try {
            List<String> lineIds = rows.stream().map(OrderLineRow::lineId).filter(Objects::nonNull).toList();
            bomLines = reader.bomLines(orderNo.strip(), lineIds);
            long leaves = bomLines.stream().filter(BomLineRow::leaf).count();
            long withMaterial = bomLines.stream().filter(b -> b.leaf() && b.materialCode() != null).count();
            long processed = bomLines.stream().filter(b -> b.processing() && !b.leaf()).count();
            log.info("Quotation: order {} -> {} BOM rows from the old ERP, {} leaf rows, {} leaf rows with a"
                    + " material code, {} outsourced processing parts (order lines {}, BOM codes {})",
                    orderNo.strip(), bomLines.size(), leaves, withMaterial, processed, rows.size(),
                    rows.stream().map(r -> r.productBomCode() + "/" + r.packagingBomCode()).toList());
            if (bomLines.isEmpty()) {
                log.warn("Quotation: no BOM rows for order {} (line ids {}). Check: {}", orderNo.strip(), lineIds,
                        diagnose(reader, orderNo.strip(), lineIds));
            }
            bomLines = withPackagingFallback(reader, orderNo.strip(), rows, bomLines, notes);
            BomChoice choice = withStandardBom(reader, rows, bomLines, bomSource, notes);
            bomLines = choice.rows();
            differences = choice.differences();
            Set<String> materials = new LinkedHashSet<>();
            for (BomLineRow b : bomLines) {
                if ((b.leaf() || b.processing()) && b.materialCode() != null) {
                    materials.add(b.materialCode());
                }
            }
            prices = reader.prices(materials);
        } catch (RuntimeException e) {
            log.warn("Quotation: reading the old ERP failed for order {}", orderNo, e);
            throw new QuotationException(502, "quotation.error.legacyRead");
        }
        checkManualPrices(req.manualPrices());
        if (req.marginRate() != null) {
            QuotationSettingsService.checkRate(req.marginRate());
        }
        Settings saved = settingsService.settings();
        Settings effective = new Settings(settingsService.withOverrides(saved.fees(), req.fees()),
                saved.marginTiers(), saved.priceCheckLow(), saved.priceCheckHigh());
        return QuotationCalculator.calculate(new QuotationCalculator.Input(summary(rows), lines(rows), bomLines,
                prices, effective, req.selections(), req.marginRate(), packagingClassPrefixes,
                LocalDateTime.now(clock.withZone(ZoneId.of(zone))), I18n.currentLocale(), req.manualPrices(),
                notes)).withBom(bomSource, differences);
    }

    /** ORDER (default) or STANDARD; anything else is refused. */
    static String bomSource(String value) {
        if (value == null || value.isBlank() || BOM_SOURCE_ORDER.equalsIgnoreCase(value.strip())) {
            return BOM_SOURCE_ORDER;
        }
        if (BOM_SOURCE_STANDARD.equalsIgnoreCase(value.strip())) {
            return BOM_SOURCE_STANDARD;
        }
        throw new QuotationException(400, "quotation.error.bomSource");
    }

    /** The BOM rows to price and the differences between the order BOM and the standard BOM. */
    record BomChoice(List<BomLineRow> rows, List<BomDifference> differences) {
    }

    /**
     * Compares the product part of each order line's order BOM with the
     * standard BOM of its product (decided 2026-12-08: the quotation follows
     * the order BOM, flags every difference and can switch to the standard
     * BOM). With {@code source} STANDARD the order BOM's product rows of each
     * line that has a standard BOM are replaced by the standard BOM's; the
     * packaging rows always stay. Adds notes for: differences, lines without a
     * standard BOM, bought parts with sub-lines that are left unpriced, and
     * discontinued parts in the BOM that is priced.
     */
    BomChoice withStandardBom(LegacyQuotationReader reader, List<OrderLineRow> rows, List<BomLineRow> bomLines,
            String source, List<String> notes) {
        Locale locale = I18n.currentLocale();
        boolean standard = BOM_SOURCE_STANDARD.equals(source);
        Map<String, List<BomLineRow>> standardByProduct = new HashMap<>();
        List<BomDifference> differences = new ArrayList<>();
        List<BomLineRow> out = new ArrayList<>();
        Set<String> replaced = new HashSet<>();
        List<String> withoutStandard = new ArrayList<>();
        boolean readFailed = false;
        for (OrderLineRow line : rows) {
            if (line.lineId() == null || line.productCode() == null) {
                continue;
            }
            List<BomLineRow> std = standardByProduct.get(line.productCode());
            if (std == null && !readFailed) {
                try {
                    std = reader.partBomLines(line.productCode()).stream()
                            .filter(b -> !"PACKAGING".equalsIgnoreCase(b.bomKind())
                                    && !"PKPRODBOM".equalsIgnoreCase(b.bomCode()))
                            .toList();
                } catch (RuntimeException e) {
                    log.warn("Quotation: reading the standard BOM of {} failed", line.productCode(), e);
                    readFailed = true;
                    std = null;
                }
                if (std != null) {
                    standardByProduct.put(line.productCode(), std);
                }
            }
            if (std == null || std.isEmpty()) {
                if (!readFailed && !withoutStandard.contains(line.productCode())) {
                    withoutStandard.add(line.productCode());
                }
                continue;
            }
            List<BomLineRow> orderProduct = bomLines.stream()
                    .filter(b -> line.lineId().equals(b.lineId()) && isProductRow(b)).toList();
            List<BomLineRow> lineStandard = std.stream().map(b -> b.relocate("PRODUCT", line.lineId(),
                    line.productCode(), line.qty(), "S" + line.lineId() + "/")).toList();
            if (!orderProduct.isEmpty()) {
                differences.addAll(BomComparison.compare(line.lineId(), line.productCode(), orderProduct,
                        lineStandard));
            }
            if (standard) {
                replaced.add(line.lineId());
                out.addAll(lineStandard);
            }
        }
        List<BomLineRow> priced = new ArrayList<>();
        for (BomLineRow b : bomLines) {
            if (!(replaced.contains(b.lineId()) && isProductRow(b))) {
                priced.add(b);
            }
        }
        priced.addAll(out);
        if (!replaced.isEmpty()) {
            notes.add(I18n.t(locale, "quotation.warn.standardBom"));
        }
        if (readFailed) {
            notes.add(I18n.t(locale, "quotation.warn.standardBomUnavailable"));
        } else if (!withoutStandard.isEmpty()) {
            notes.add(I18n.t(locale, "quotation.warn.noStandardBom", String.join(", ", withoutStandard)));
        }
        if (!differences.isEmpty()) {
            notes.add(I18n.t(locale, standard ? "quotation.warn.bomDiffersStandard" : "quotation.warn.bomDiffers",
                    String.valueOf(differences.size())));
        }
        List<String> boughtParents = priced.stream().filter(BomLineRow::boughtParent).map(BomLineRow::materialCode)
                .filter(Objects::nonNull).distinct().toList();
        if (!boughtParents.isEmpty()) {
            notes.add(I18n.t(locale, "quotation.warn.boughtParent", String.join(", ", boughtParents)));
        }
        List<String> discontinued = priced.stream().filter(this::discontinued)
                .map(b -> b.materialCode() + (b.materialName() == null ? "" : " " + b.materialName()))
                .distinct().toList();
        if (!discontinued.isEmpty()) {
            notes.add(I18n.t(locale, "quotation.warn.discontinued", String.join(", ", discontinued)));
        }
        if (standard) {
            // Keep the order lines in order: rows of line 1 (product, then packaging), line 2, ...
            Map<String, Integer> lineOrder = new HashMap<>();
            for (int i = 0; i < rows.size(); i++) {
                lineOrder.putIfAbsent(rows.get(i).lineId(), i);
            }
            List<BomLineRow> sorted = new ArrayList<>(priced);
            sorted.sort(Comparator.comparing((BomLineRow b) -> lineOrder.getOrDefault(b.lineId(), Integer.MAX_VALUE))
                    .thenComparing(b -> isProductRow(b) ? 0 : 1));
            priced = sorted;
        }
        return new BomChoice(priced, differences);
    }

    /** Rows of the product BOM (order BOM ORDBOM2 or standard PRODBOM), not of a packaging BOM. */
    private static boolean isProductRow(BomLineRow b) {
        return !"PACKAGING".equalsIgnoreCase(b.bomKind());
    }

    private boolean discontinued(BomLineRow b) {
        if (b.materialName() == null) {
            return false;
        }
        for (String m : discontinuedMarkers) {
            if (m != null && !m.isBlank() && b.materialName().contains(m.strip())) {
                return true;
            }
        }
        return false;
    }

    /**
     * Order lines without a packaging BOM of their own borrow one (the newest
     * other order of the same product, else the standard packaging BOM), so
     * the quotation is not missing packaging cost; each borrowed source and
     * each line still without packaging gets a note.
     */
    static List<BomLineRow> withPackagingFallback(LegacyQuotationReader reader, String orderNo,
            List<OrderLineRow> rows, List<BomLineRow> bomLines, List<String> notes) {
        Set<String> withPackaging = new HashSet<>();
        for (BomLineRow b : bomLines) {
            if ("PACKAGING".equalsIgnoreCase(b.bomKind()) && b.lineId() != null) {
                withPackaging.add(b.lineId());
            }
        }
        List<String> missing = rows.stream().map(OrderLineRow::lineId)
                .filter(id -> id != null && !withPackaging.contains(id)).distinct().toList();
        if (missing.isEmpty()) {
            return bomLines;
        }
        List<BomLineRow> borrowed;
        try {
            borrowed = reader.packagingFallback(orderNo, missing);
        } catch (RuntimeException e) {
            log.warn("Quotation: reading the packaging BOM fallback failed for order {}", orderNo, e);
            borrowed = List.of();
        }
        Map<String, Set<String>> productsBySource = new LinkedHashMap<>();
        Set<String> covered = new HashSet<>();
        for (BomLineRow b : borrowed) {
            covered.add(b.lineId());
            productsBySource.computeIfAbsent(b.fallbackFrom() == null ? "" : b.fallbackFrom(),
                    k -> new LinkedHashSet<>()).add(b.productCode());
        }
        Locale locale = I18n.currentLocale();
        productsBySource.forEach((source, products) -> notes.add("PKPRODBOM".equals(source)
                ? I18n.t(locale, "quotation.warn.packagingStandard", String.join(", ", products))
                : I18n.t(locale, "quotation.warn.packagingFromOrder", source, String.join(", ", products))));
        List<String> none = rows.stream().filter(r -> missing.contains(r.lineId()) && !covered.contains(r.lineId()))
                .map(OrderLineRow::productCode).filter(Objects::nonNull).distinct().toList();
        if (!none.isEmpty()) {
            notes.add(I18n.t(locale, "quotation.warn.noPackaging", String.join(", ", none)));
        }
        if (borrowed.isEmpty()) {
            return bomLines;
        }
        log.info("Quotation: order {} borrowed {} packaging BOM rows for {} line(s) without one ({})", orderNo,
                borrowed.size(), covered.size(), productsBySource.keySet());
        List<BomLineRow> out = new ArrayList<>(bomLines);
        out.addAll(borrowed);
        return out;
    }

    /** A typed-in price must be a number of at most 6 decimals and below 100,000,000 (0 = none). */
    public static void checkManualPrices(Map<String, BigDecimal> prices) {
        if (prices == null) {
            return;
        }
        for (BigDecimal p : prices.values()) {
            if (p != null && (p.signum() < 0 || p.scale() > 6 || p.compareTo(new BigDecimal("100000000")) >= 0)) {
                throw new QuotationException(400, "quotation.error.manualPrice");
            }
        }
    }

    private static String diagnose(LegacyQuotationReader reader, String orderNo, List<String> lineIds) {
        try {
            return reader.diagnose(orderNo, lineIds);
        } catch (RuntimeException e) {
            return "the check query failed: " + e.getMessage();
        }
    }

    private LegacyQuotationReader reader() {
        LegacyQuotationReader r = readerProvider.getIfAvailable();
        if (r == null || !r.supported()) {
            throw new QuotationException(503, "quotation.error.legacyOff");
        }
        return r;
    }

    private Map<String, List<OrderLineRow>> load(boolean refresh) {
        Snapshot s = snapshot;
        Instant now = clock.instant();
        if (!refresh && s != null && Duration.between(s.readAt(), now).compareTo(CACHE_TTL) < 0) {
            return s.byOrder();
        }
        LegacyQuotationReader reader = reader();
        LegacyErpProperties props = legacyProperties.getIfAvailable();
        int lookback = props == null ? 90 : props.getQuotation().getLookbackDays();
        int limit = props == null ? 5000 : props.getQuotation().getBatchLimit();
        LocalDate since = LocalDate.now(clock.withZone(ZoneId.of(zone))).minusDays(lookback);
        List<OrderLineRow> rows;
        try {
            rows = reader.orderLines(since, limit);
        } catch (RuntimeException e) {
            log.warn("Quotation: reading eligible orders from the old ERP failed", e);
            throw new QuotationException(502, "quotation.error.legacyRead");
        }
        Map<String, List<OrderLineRow>> byOrder = group(rows.stream().filter(this::eligible).toList());
        snapshot = new Snapshot(now, byOrder);
        return byOrder;
    }

    /** Rows per order no., each order line once (a line can come from two plan lines). */
    static Map<String, List<OrderLineRow>> group(List<OrderLineRow> rows) {
        Map<String, Map<String, OrderLineRow>> tmp = new LinkedHashMap<>();
        for (OrderLineRow r : rows) {
            if (r.orderNo() == null) {
                continue;
            }
            String key = r.lineId() != null ? r.lineId() : r.productCode() + "|" + tmp.size();
            tmp.computeIfAbsent(r.orderNo(), k -> new LinkedHashMap<>()).merge(key, r, QuotationService::merge);
        }
        Map<String, List<OrderLineRow>> out = new LinkedHashMap<>();
        tmp.forEach((k, v) -> out.put(k, List.copyOf(v.values())));
        return out;
    }

    /**
     * With order-scope "all", every row. Otherwise: has a plan that is not fully bought; with
     * includePartlyBought off, nothing bought at all.
     */
    boolean eligible(OrderLineRow r) {
        if (!"unbought".equalsIgnoreCase(orderScope)) {
            return true;
        }
        if (r.planLines() != null && r.planLines() == 0) {
            return false;
        }
        if (r.planLines() == null || r.planLinesBought() == null) {
            return true;
        }
        int bought = r.planLinesBought();
        return includePartlyBought ? bought < r.planLines() : bought == 0;
    }

    /** Keeps the first row of an order line but fills BOM codes found on a duplicate. */
    private static OrderLineRow merge(OrderLineRow a, OrderLineRow b) {
        return new OrderLineRow(a.orderNo(), a.customerCode(), a.customerName(), a.orderDate(), a.deliveryDate(),
                a.planNo() != null ? a.planNo() : b.planNo(),
                a.planDate() == null || (b.planDate() != null && b.planDate().isAfter(a.planDate()))
                        ? b.planDate() : a.planDate(),
                a.lineId(), a.productCode(), a.productName(), a.spec(), a.qty(), a.unit(),
                a.productBomCode() != null ? a.productBomCode() : b.productBomCode(),
                a.packagingBomCode() != null ? a.packagingBomCode() : b.packagingBomCode(),
                a.planLines() != null ? a.planLines() : b.planLines(),
                a.planLinesBought() != null ? a.planLinesBought() : b.planLinesBought());
    }

    static OrderSummary summary(List<OrderLineRow> rows) {
        OrderLineRow first = rows.get(0);
        boolean product = rows.stream().anyMatch(r -> r.productBomCode() != null);
        boolean packaging = rows.stream().anyMatch(r -> r.packagingBomCode() != null);
        BigDecimal qty = rows.stream().map(r -> r.qty() == null ? BigDecimal.ZERO : r.qty())
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        LocalDate planDate = rows.stream().map(OrderLineRow::planDate).filter(d -> d != null)
                .max(Comparator.naturalOrder()).orElse(null);
        String planNo = rows.stream().map(OrderLineRow::planNo).filter(p -> p != null).findFirst().orElse(null);
        // Plan line counts per plan (repeated on every row of that plan), added up over the plans.
        Map<String, int[]> perPlan = new LinkedHashMap<>();
        for (OrderLineRow r : rows) {
            if (r.planLines() != null) {
                perPlan.putIfAbsent(r.planNo() == null ? "" : r.planNo(),
                        new int[] {r.planLines(), r.planLinesBought() == null ? 0 : r.planLinesBought()});
            }
        }
        int planLines = perPlan.values().stream().mapToInt(a -> a[0]).sum();
        int planLinesBought = perPlan.values().stream().mapToInt(a -> a[1]).sum();
        String status = product && packaging ? BOM_BOTH : product ? BOM_PRODUCT_ONLY
                : packaging ? BOM_PACKAGING_ONLY : BOM_NONE;
        return new OrderSummary(first.orderNo(), first.customerCode(), first.customerName(), first.orderDate(),
                first.deliveryDate(), planNo, planDate, rows.size(), qty, product, packaging, status, planLines,
                planLinesBought);
    }

    static List<OrderLine> lines(List<OrderLineRow> rows) {
        return rows.stream().map(r -> new OrderLine(r.lineId(), r.productCode(), r.productName(), r.spec(),
                r.qty(), r.unit(), r.productBomCode(), r.packagingBomCode())).toList();
    }

    static boolean matchesBom(OrderSummary s, String bom) {
        if (bom == null || bom.isBlank() || "ALL".equalsIgnoreCase(bom)) {
            return true;
        }
        String b = bom.toUpperCase(Locale.ROOT);
        return switch (b) {
            case "WITH" -> !BOM_NONE.equals(s.bomStatus());
            case "WITHOUT" -> BOM_NONE.equals(s.bomStatus());
            default -> b.equals(s.bomStatus());
        };
    }

    private static boolean matchesKeyword(List<OrderLineRow> rows, String kw) {
        for (OrderLineRow r : rows) {
            for (String s : new String[] { r.orderNo(), r.customerCode(), r.customerName(), r.productCode(),
                    r.productName(), r.planNo() }) {
                if (s != null && s.toLowerCase(Locale.ROOT).contains(kw)) {
                    return true;
                }
            }
        }
        return false;
    }
}
