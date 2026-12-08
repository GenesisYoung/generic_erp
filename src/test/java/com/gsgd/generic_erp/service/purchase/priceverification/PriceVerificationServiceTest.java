package com.gsgd.generic_erp.service.purchase.priceverification;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

import com.gsgd.generic_erp.dto.purchase.PriceVerificationViews.Part;
import com.gsgd.generic_erp.dto.purchase.PriceVerificationViews.PartPrices;
import com.gsgd.generic_erp.dto.purchase.PriceVerificationViews.VerifyRequest;
import com.gsgd.generic_erp.dto.purchase.QuotationViews.Item;
import com.gsgd.generic_erp.repository.purchase.QuotationRateRepository;
import com.gsgd.generic_erp.service.purchase.legacy.LegacyErpProperties;
import com.gsgd.generic_erp.service.purchase.legacy.LegacyQuotationReader;
import com.gsgd.generic_erp.service.purchase.legacy.LegacyQuotationReader.BomLineRow;
import com.gsgd.generic_erp.service.purchase.legacy.LegacyQuotationReader.LastPurchase;
import com.gsgd.generic_erp.service.purchase.legacy.LegacyQuotationReader.PartRow;
import com.gsgd.generic_erp.service.purchase.legacy.LegacyQuotationReader.PriceRow;
import com.gsgd.generic_erp.service.purchase.quotation.QuotationException;
import com.gsgd.generic_erp.service.purchase.quotation.QuotationSettingsService;

class PriceVerificationServiceTest {

    final LegacyQuotationReader reader = mock(LegacyQuotationReader.class);
    final QuotationRateRepository repo = mock(QuotationRateRepository.class);

    @SuppressWarnings("unchecked")
    PriceVerificationService service(LegacyQuotationReader r) {
        ObjectProvider<LegacyQuotationReader> rp = mock(ObjectProvider.class);
        when(rp.getIfAvailable()).thenReturn(r);
        ObjectProvider<LegacyErpProperties> pp = mock(ObjectProvider.class);
        when(pp.getIfAvailable()).thenReturn(new LegacyErpProperties());
        return new PriceVerificationService(rp, pp, new QuotationSettingsService(repo));
    }

    static PartRow partRow(String code, boolean semi) {
        return new PartRow(code, code + " name", "spec", "PCS", "501", "Lamps", 2, true, false, semi);
    }

    /** One BOM line of part F1: material, usage per ONE parent, leaf, tree keys. */
    static BomLineRow bom(String material, String clas, String qty, boolean leaf, String key, String parent,
            LastPurchase last) {
        return new BomLineRow(null, "PRODBOM", "F1", "F1", BigDecimal.ONE, 1, parent == null ? 1 : 2, material,
                material + " name", null, "PCS", clas, new BigDecimal(qty), leaf, last == null ? null
                        : new BigDecimal("2.00"), key, parent, last, false);
    }

    @Test
    void searchNeedsTwoCharactersAndTellsFinishedFromSemi() {
        when(reader.partsSupported()).thenReturn(true);
        when(reader.parts(eq("H58"), eq("ALL"), anyInt())).thenReturn(List.of(partRow("H58-1", false),
                partRow("H58-2", true)));
        when(reader.parts(eq("W2713"), eq("ALL"), anyInt())).thenReturn(List.of(
                // a finished lamp that is also a sub-part of a customer variant
                new PartRow("903-W2713H", "lamp", null, "PCS", "903", null, 2, true, false, true),
                new PartRow("CHA422-903-W2713H", "variant", null, "PCS", "903", null, 2, true, false, false),
                new PartRow("603-P00105", "kit", null, "PCS", null, null, 2, true, false, true),
                new PartRow("601-10931H", "PCBA", null, "PCS", "601", null, 3, true, false, false)));
        PriceVerificationService s = service(reader);

        QuotationException e = assertThrows(QuotationException.class, () -> s.search(" H ", null));
        assertEquals(400, e.getStatus());
        verify(reader, never()).parts(eq("H"), any(), anyInt());

        List<Part> parts = s.search(" H58 ", "whatever");
        assertEquals(List.of("FINISHED", "SEMI"), parts.stream().map(Part::kind).toList());
        assertEquals("SEMI", PriceVerificationService.normalizeKind("semi"));

        assertEquals(List.of("FINISHED", "FINISHED", "SEMI", "SEMI"),
                s.search("W2713", null).stream().map(Part::kind).toList(), "class 9xx finished, 6xx semi");
        assertEquals(List.of("903-W2713H", "CHA422-903-W2713H"),
                s.search("W2713", "FINISHED").stream().map(Part::code).toList());
    }

    @Test
    void pricesTheStandardBomOfOnePart() {
        when(reader.partsSupported()).thenReturn(true);
        when(reader.parts(eq("F1"), eq("ALL"), anyInt())).thenReturn(List.of(partRow("F1", false)));
        LastPurchase last = new LastPurchase("S9", "Last supplier", LocalDate.of(2026, 11, 2), "P26-1", null,
                "RMB");
        when(reader.partBomLines("F1")).thenReturn(List.of(
                // semi-finished sub-part used twice, with one leaf material used 3 times inside it
                bom("SEMI1", "201", "2", false, "P1", null, null),
                bom("M1", "202", "3", true, "P1/2", "P1", last),
                // packaging material, class 3xx
                bom("BOX", "301", "1", true, "P3", null, null)));
        when(reader.prices(any())).thenReturn(List.of(
                new PriceRow("M1", "S1", "Strategy supplier", new BigDecimal("1.50"), null, "RMB", null, null),
                new PriceRow("BOX", "S2", "Box supplier", new BigDecimal("0.40"), null, "RMB", null, null)));

        PartPrices p = service(reader).prices(" F1 ", null);

        assertEquals("F1 name", p.part().name());
        Item m1 = p.productItems().get(0);
        assertEquals("LAST_PURCHASE", m1.priceSource(), "the last purchase price comes first");
        assertEquals(LocalDate.of(2026, 11, 2), m1.lastPurchaseDate());
        assertEquals(0, new BigDecimal("6").compareTo(m1.qtyPerUnit()), "2 x 3 per finished part");
        assertEquals(0, new BigDecimal("12").compareTo(m1.unitTotalPrice()));
        Item box = p.packagingItems().get(0);
        assertEquals("STRATEGY", box.priceSource(), "never bought: the strategy price");
        assertEquals(0, new BigDecimal("12.4").compareTo(p.bomUnitCost()));
        assertEquals("HIGH", m1.priceCheck(), "last purchase 2.00 vs cheapest strategy 1.50");
        assertEquals(1, p.warnings().size(), p.warnings().toString());
    }

    @Test
    void aPriceFromAnEarlierOrderOfThePartComesFirst() {
        when(reader.partsSupported()).thenReturn(true);
        when(reader.parts(eq("F1"), eq("ALL"), anyInt())).thenReturn(List.of(partRow("F1", false)));
        LastPurchase last = new LastPurchase("S9", "Last supplier", LocalDate.of(2026, 11, 20), "P26-9", null,
                "RMB");
        LegacyQuotationReader.OrderHistory hist = new LegacyQuotationReader.OrderHistory(new BigDecimal("1.80"),
                "S7", "Order supplier", LocalDate.of(2026, 10, 5), "P26-3", "26398-W1", null, "RMB");
        BomLineRow m1 = bom("M1", "202", "2", true, "P1", null, last);
        when(reader.partBomLines("F1")).thenReturn(List.of(new BomLineRow(m1.bomKind(), m1.bomCode(), m1.lineId(),
                m1.productCode(), m1.orderQty(), m1.lineNo(), m1.level(), m1.materialCode(), m1.materialName(),
                m1.spec(), m1.unit(), m1.materialClass(), m1.qtyPerUnit(), true, m1.basePrice(), m1.lineKey(),
                m1.parentKey(), last, false, null, false, hist)));
        when(reader.prices(any())).thenReturn(List.of());

        Item i = service(reader).prices("F1", null).productItems().get(0);
        assertEquals("ORDER_HISTORY", i.priceSource());
        assertEquals("26398-W1", i.historyOrderNo());
        assertEquals("P26-3", i.lastPurchaseNo());
        assertEquals(LocalDate.of(2026, 10, 5), i.lastPurchaseDate());
        assertEquals(0, new BigDecimal("1.80").compareTo(i.unitPrice()));
        assertEquals(List.of("ORDER_HISTORY", "LAST_PURCHASE"), i.suppliers().stream().map(o -> o.key()).toList());
        assertEquals("OK", i.priceCheck(), "1.80 vs last purchase 2.00 is within 80-120%");

        // The purchaser can still pick the last purchase price.
        Item picked = service(reader).prices("F1", new VerifyRequest(Map.of("M1", "LAST_PURCHASE"), null))
                .productItems().get(0);
        assertEquals("LAST_PURCHASE", picked.priceSource());
        assertNull(picked.historyOrderNo());
    }

    @Test
    void choicesAndTypedPricesAreApplied() {
        when(reader.partsSupported()).thenReturn(true);
        when(reader.parts(eq("F1"), eq("ALL"), anyInt())).thenReturn(List.of());
        when(reader.partBomLines("F1")).thenReturn(List.of(bom("M9", "202", "1", true, "P9", null, null)));
        when(reader.prices(any())).thenReturn(List.of());

        PartPrices p = service(reader).prices("F1", new VerifyRequest(null, Map.of("M9", new BigDecimal("3.3"))));
        assertEquals("MANUAL", p.productItems().get(0).priceSource());
        assertEquals(0, new BigDecimal("3.3").compareTo(p.bomUnitCost()));
        assertNull(p.part().name(), "the part was not in the search, but its BOM was found");
    }

    @Test
    void unknownPartAndOldErpOff() {
        when(reader.partsSupported()).thenReturn(true);
        when(reader.parts(any(), any(), anyInt())).thenReturn(List.of());
        when(reader.partBomLines("X")).thenReturn(List.of());
        assertEquals(404, assertThrows(QuotationException.class, () -> service(reader).prices("X", null)).getStatus());
        assertEquals(400, assertThrows(QuotationException.class, () -> service(reader).prices(" ", null)).getStatus());

        when(reader.partsSupported()).thenReturn(false);
        assertEquals(503, assertThrows(QuotationException.class, () -> service(reader).search("H58", null))
                .getStatus());
    }

    @Test
    void oldErpFailureIsA502() {
        when(reader.partsSupported()).thenReturn(true);
        when(reader.parts(any(), any(), anyInt())).thenThrow(new IllegalStateException("down"));
        assertEquals(502, assertThrows(QuotationException.class, () -> service(reader).search("H58", null))
                .getStatus());
    }
}
