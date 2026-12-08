package com.gsgd.generic_erp.service.purchase.quotation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

import com.gsgd.generic_erp.dto.purchase.QuotationViews.OrderSummary;
import com.gsgd.generic_erp.dto.purchase.QuotationViews.Plan;
import com.gsgd.generic_erp.repository.purchase.QuotationRateRepository;
import com.gsgd.generic_erp.service.purchase.legacy.LegacyErpProperties;
import com.gsgd.generic_erp.service.purchase.legacy.LegacyQuotationReader;
import com.gsgd.generic_erp.service.purchase.legacy.LegacyQuotationReader.BomLineRow;
import com.gsgd.generic_erp.service.purchase.legacy.LegacyQuotationReader.OrderLineRow;
import com.gsgd.generic_erp.service.purchase.legacy.LegacyQuotationReader.PriceRow;

class QuotationServiceTest {

    final LegacyQuotationReader reader = mock(LegacyQuotationReader.class);
    final QuotationRateRepository repo = mock(QuotationRateRepository.class);

    @SuppressWarnings("unchecked")
    QuotationService service(LegacyQuotationReader r) {
        ObjectProvider<LegacyQuotationReader> rp = mock(ObjectProvider.class);
        when(rp.getIfAvailable()).thenReturn(r);
        ObjectProvider<LegacyErpProperties> pp = mock(ObjectProvider.class);
        when(pp.getIfAvailable()).thenReturn(new LegacyErpProperties());
        return new QuotationService(rp, pp, new QuotationSettingsService(repo));
    }

    static OrderLineRow line(String order, String lineId, String product, String productBom, String packBom,
            LocalDate planDate) {
        return new OrderLineRow(order, "C1", "Customer", LocalDate.of(2026, 11, 1), null, order, planDate, lineId,
                product, product + " name", null, BigDecimal.TEN, "PCS", productBom, packBom, null, null);
    }

    @Test
    void groupsLinesAndShowsBomStatus() {
        when(reader.supported()).thenReturn(true);
        when(reader.orderLines(any(), anyInt())).thenReturn(List.of(
                line("A-1", "L1", "P1", "B1", null, LocalDate.of(2026, 11, 20)),
                line("A-1", "L1", "P1", null, "K1", LocalDate.of(2026, 11, 21)), // same line, second plan line
                line("A-1", "L2", "P2", null, null, LocalDate.of(2026, 11, 20)),
                line("B-2", "L3", "P3", null, null, LocalDate.of(2026, 11, 22)),
                line("C-3", "L4", "P4", null, "K4", LocalDate.of(2026, 11, 19))));
        QuotationService s = service(reader);

        List<OrderSummary> all = s.orders("ALL", null, false);
        assertEquals(List.of("B-2", "A-1", "C-3"), all.stream().map(OrderSummary::orderNo).toList());
        OrderSummary a = all.get(1);
        assertEquals(2, a.lineCount());
        assertEquals("BOTH", a.bomStatus(), "BOM codes of a repeated line are merged");
        assertEquals(0, new BigDecimal("20").compareTo(a.totalQty()));

        assertEquals(List.of("B-2"), s.orders("WITHOUT", null, false).stream().map(OrderSummary::orderNo).toList());
        assertEquals(2, s.orders("WITH", null, false).size());
        assertEquals(List.of("C-3"), s.orders("PACKAGING_ONLY", null, false).stream().map(OrderSummary::orderNo)
                .toList());
        assertEquals(List.of("A-1"), s.orders(null, "p2 NAME", false).stream().map(OrderSummary::orderNo).toList());
        verify(reader, times(1)).orderLines(any(), anyInt());
    }

    @Test
    void buildsThePlanFromTheOldErp() {
        when(reader.supported()).thenReturn(true);
        when(reader.orderLines(any(), anyInt())).thenReturn(List.of(
                line("A-1", "L1", "P1", "B1", null, LocalDate.of(2026, 11, 20))));
        when(reader.bomLines(eq("A-1"), anyCollection())).thenReturn(List.of(new BomLineRow(null, "B1", "L1", "P1", BigDecimal.TEN, 1, 1,
                "M1", "Material", null, "PCS", "202", BigDecimal.ONE, true, null, null, null)));
        when(reader.prices(any())).thenReturn(List.of(new PriceRow("M1", "S1", "Supplier", new BigDecimal("100"),
                null, "RMB", null, null)));
        Plan p = service(reader).plan(" A-1 ", null);
        assertEquals(new BigDecimal("1000.00"), p.materialCost());
        assertEquals(1, p.lines().size());
    }

    @Test
    void listsAllOrdersOrOnlyUnboughtPlans() {
        OrderLineRow nothing = withPlan(line("A-1", "L1", "P1", "B1", null, LocalDate.of(2026, 11, 20)), 2, 0);
        OrderLineRow partly1 = withPlan(line("B-1", "L1", "P1", "B1", null, LocalDate.of(2026, 11, 21)), 4, 1);
        OrderLineRow partly2 = withPlan(line("B-1", "L2", "P2", "B2", null, LocalDate.of(2026, 11, 21)), 4, 1);
        OrderLineRow full = withPlan(line("C-1", "L1", "P1", "B1", null, LocalDate.of(2026, 11, 22)), 3, 3);
        when(reader.supported()).thenReturn(true);
        OrderLineRow noPlan = withPlan(line("D-1", "L1", "P1", "B1", null, null), 0, 0);
        when(reader.orderLines(any(), anyInt())).thenReturn(List.of(nothing, partly1, partly2, full, noPlan));
        QuotationService s = service(reader);
        // Default scope "all": every open sales order, with or without a plan.
        assertEquals(List.of("C-1", "B-1", "A-1", "D-1"),
                s.orders(null, null, true).stream().map(OrderSummary::orderNo).toList());
        s.orderScope = "unbought";
        List<OrderSummary> all = s.orders(null, null, true);
        assertEquals(List.of("B-1", "A-1"), all.stream().map(OrderSummary::orderNo).toList());
        assertEquals(4, all.get(0).planLines());
        assertEquals(1, all.get(0).planLinesBought());
        s.includePartlyBought = false;
        assertEquals(List.of("A-1"), s.orders(null, null, true).stream().map(OrderSummary::orderNo).toList());
    }

    static OrderLineRow withPlan(OrderLineRow r, int lines, int bought) {
        return new OrderLineRow(r.orderNo(), r.customerCode(), r.customerName(), r.orderDate(), r.deliveryDate(),
                r.planNo(), r.planDate(), r.lineId(), r.productCode(), r.productName(), r.spec(), r.qty(), r.unit(),
                r.productBomCode(), r.packagingBomCode(), lines, bought);
    }

    @Test
    void unknownOrderAndOldErpOff() {
        when(reader.supported()).thenReturn(true);
        when(reader.orderLines(any(), anyInt())).thenReturn(List.of());
        QuotationException e = assertThrows(QuotationException.class, () -> service(reader).plan("Z-9", null));
        assertEquals(404, e.getStatus());
        assertEquals(503, assertThrows(QuotationException.class, () -> service(null).orders(null, null, false))
                .getStatus());
    }

    @Test
    void manualPricesMustBeZeroOrMoreWithAtMostSixDecimals() {
        QuotationService.checkManualPrices(null);
        QuotationService.checkManualPrices(java.util.Map.of("A", new java.math.BigDecimal("0.123456"),
                "B", java.math.BigDecimal.ZERO));
        assertThrows(QuotationException.class, () -> QuotationService.checkManualPrices(
                java.util.Map.of("A", new java.math.BigDecimal("-1"))));
        assertThrows(QuotationException.class, () -> QuotationService.checkManualPrices(
                java.util.Map.of("A", new java.math.BigDecimal("0.1234567"))));
    }

    static BomLineRow pack(String lineId, String product, String material, String from) {
        return new BomLineRow("PACKAGING", from, lineId, product, BigDecimal.TEN, 1, 1, material, material, null,
                "PCS", "301", BigDecimal.ONE, true, null, "F" + lineId + ":" + material, null, null, false, from);
    }

    @Test
    void linesWithoutPackagingBorrowAnEarlierOrdersOrTheStandardPackagingBom() {
        List<OrderLineRow> rows = List.of(line("O-1", "L1", "P1", "B1", "B1", null),
                line("O-1", "L2", "P2", "B2", null, null), line("O-1", "L3", "P3", "B3", null, null),
                line("O-1", "L4", "P4", "B4", null, null));
        List<BomLineRow> own = List.of(pack("L1", "P1", "BOX1", null));
        when(reader.packagingFallback(eq("O-1"), eq(List.of("L2", "L3", "L4")))).thenReturn(List.of(
                pack("L2", "P2", "BOX2", "26177"), pack("L3", "P3", "BOX3", "PKPRODBOM")));
        List<String> notes = new java.util.ArrayList<>();

        List<BomLineRow> out = QuotationService.withPackagingFallback(reader, "O-1", rows, own, notes);

        assertEquals(3, out.size());
        assertEquals(3, notes.size(), notes.toString());
        assertTrue(notes.get(0).contains("26177") && notes.get(0).contains("P2"), notes.get(0));
        assertTrue(notes.get(1).contains("PKPRODBOM") && notes.get(1).contains("P3"), notes.get(1));
        assertTrue(notes.get(2).contains("P4"), "a line still without packaging is named");
    }

    @Test
    void aFailingFallbackQueryDoesNotStopTheQuotation() {
        List<OrderLineRow> rows = List.of(line("O-1", "L2", "P2", "B2", null, null));
        when(reader.packagingFallback(any(), any())).thenThrow(new IllegalStateException("bad SQL"));
        List<String> notes = new java.util.ArrayList<>();
        assertEquals(List.of(), QuotationService.withPackagingFallback(reader, "O-1", rows, List.of(), notes));
        assertEquals(1, notes.size());
    }

    // Order 26398-W53 (checked on the old ERP 2026-12-08): the order BOM still has the discontinued radar
    // module 602-100229 as a bought parent of 排针 and 驱动, and LED 111-A65021; the standard BOM has radar
    // module 102-400027 next to them and LED 111-A65002.
    static BomLineRow bom(String bomCode, String key, String parent, String material, String name, String qty,
            boolean leaf, boolean boughtParent) {
        return new BomLineRow("PRODBOM".equals(bomCode) ? null : "PRODUCT", bomCode, "PRODBOM".equals(bomCode)
                ? "CHA422-903-W2713H" : "L1", "CHA422-903-W2713H", BigDecimal.ONE, 1, 1, material, name, null,
                "PCS", "1", new BigDecimal(qty), leaf, null, key, parent, null, false, null, boughtParent);
    }

    static List<BomLineRow> orderBom26398() {
        return List.of(
                bom("0D92", "o1", null, "903-W2713H", "WP27-20W", "1", false, false),
                bom("0D92", "o2", "o1", "601-10931H", "PCBA LED灯板", "1", false, false),
                bom("0D92", "o3", "o2", "111-A65021", "灯珠", "72", true, false),
                bom("0D92", "o4", "o1", "602-100229", "雷达微波模块（永久停用）", "1", false, true),
                bom("0D92", "o5", "o4", "209-D00035", "贴片排针", "1", true, false),
                bom("0D92", "o6", "o4", "101-SF0001", "驱动", "1", true, false),
                new BomLineRow("PACKAGING", "0D92", "L1", "CHA422-903-W2713H", BigDecimal.ONE, 1, 1, "301-W27001",
                        "白盒", null, "PCS", "3", BigDecimal.ONE, true, null, "k1", null));
    }

    static List<BomLineRow> standardBom26398() {
        return List.of(
                bom("PRODBOM", "s1", null, "903-W2713H", "WP27-20W", "1", false, false),
                bom("PRODBOM", "s2", "s1", "601-10931H", "PCBA LED灯板", "1", false, false),
                bom("PRODBOM", "s3", "s2", "111-A65002", "灯珠", "72", true, false),
                bom("PRODBOM", "s4", "s1", "102-400027", "雷达微波模块", "1", true, false),
                bom("PRODBOM", "s5", "s1", "209-D00035", "贴片排针", "1", true, false),
                bom("PRODBOM", "s6", "s1", "101-SF0001", "驱动", "1", true, false),
                new BomLineRow("PACKAGING", "PKPRODBOM", "CHA422-903-W2713H", "CHA422-903-W2713H", BigDecimal.ONE,
                        1, 1, "302-000001", "外箱", null, "PCS", "3", BigDecimal.ONE, true, null, "k9", null));
    }

    static List<OrderLineRow> order26398() {
        return List.of(new OrderLineRow("26398-W53", "C1", "Customer", LocalDate.of(2026, 11, 17), null, null,
                null, "L1", "CHA422-903-W2713H", "WP27-20W", null, new BigDecimal("100"), "PCS", "0D92", "0D92",
                null, null));
    }

    @Test
    void theOrderBomIsComparedWithTheStandardBomAndStaysTheDefault() {
        when(reader.partBomLines("CHA422-903-W2713H")).thenReturn(standardBom26398());
        List<String> notes = new java.util.ArrayList<>();
        QuotationService.BomChoice c = service(reader).withStandardBom(reader, order26398(), orderBom26398(),
                "ORDER", notes);

        assertEquals(orderBom26398(), c.rows(), "the order BOM is priced unchanged");
        assertEquals(List.of("MISSING_IN_ORDER 111-A65002", "MISSING_IN_ORDER 102-400027",
                "NOT_IN_STANDARD 111-A65021"),
                c.differences().stream().map(d -> d.type() + " " + d.materialCode()).toList(),
                "排针 and 驱动 only moved to another parent: not a difference");
        assertEquals(0, new BigDecimal("72").compareTo(c.differences().get(0).standardQtyPerUnit()));
        assertEquals(3, notes.size(), notes.toString());
        assertTrue(notes.get(0).contains("3"), "differences counted: " + notes.get(0));
        assertTrue(notes.get(1).contains("602-100229"), "bought parent left unpriced: " + notes.get(1));
        assertTrue(notes.get(2).contains("602-100229"), "discontinued part: " + notes.get(2));
    }

    @Test
    void theQuotationCanSwitchToTheStandardBomKeepingTheOrdersPackaging() {
        when(reader.partBomLines("CHA422-903-W2713H")).thenReturn(standardBom26398());
        List<String> notes = new java.util.ArrayList<>();
        QuotationService.BomChoice c = service(reader).withStandardBom(reader, order26398(), orderBom26398(),
                "STANDARD", notes);

        assertEquals(List.of("903-W2713H", "601-10931H", "111-A65002", "102-400027", "209-D00035", "101-SF0001",
                "301-W27001"), c.rows().stream().map(BomLineRow::materialCode).toList(),
                "standard product rows, then the order's own packaging; PKPRODBOM is not used");
        BomLineRow radar = c.rows().get(3);
        assertEquals("L1", radar.lineId());
        assertEquals("PRODUCT", radar.bomKind());
        assertEquals(0, new BigDecimal("100").compareTo(radar.orderQty()));
        assertEquals("SL1/s1", radar.parentKey());
        assertEquals(3, c.differences().size());
        assertTrue(notes.stream().noneMatch(n -> n.contains("602-100229")),
                "the stale order BOM is no longer priced: " + notes);
    }

    @Test
    void withoutAStandardBomTheOrderBomIsUsedAndSaysSo() {
        List<String> notes = new java.util.ArrayList<>();
        QuotationService.BomChoice c = service(reader).withStandardBom(reader, order26398(), orderBom26398(),
                "STANDARD", notes);
        assertEquals(orderBom26398(), c.rows());
        assertTrue(notes.get(0).contains("CHA422-903-W2713H"), notes.toString());

        when(reader.partBomLines(any())).thenThrow(new IllegalStateException("down"));
        List<String> notes2 = new java.util.ArrayList<>();
        assertEquals(orderBom26398(), service(reader).withStandardBom(reader, order26398(), orderBom26398(),
                "STANDARD", notes2).rows(), "a failing standard BOM query does not stop the quotation");
    }

    @Test
    void theBomSourceIsOrderOrStandard() {
        assertEquals("ORDER", QuotationService.bomSource(null));
        assertEquals("STANDARD", QuotationService.bomSource(" standard "));
        assertThrows(QuotationException.class, () -> QuotationService.bomSource("OTHER"));
    }
}
