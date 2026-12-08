package com.gsgd.generic_erp.service.purchase.quotation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.gsgd.generic_erp.dto.purchase.QuotationViews.Fee;
import com.gsgd.generic_erp.dto.purchase.QuotationViews.MarginTier;
import com.gsgd.generic_erp.dto.purchase.QuotationViews.Settings;
import com.gsgd.generic_erp.entity.purchase.QuotationRate;
import com.gsgd.generic_erp.repository.purchase.QuotationRateRepository;

class QuotationSettingsServiceTest {

    final QuotationRateRepository repo = mock(QuotationRateRepository.class);
    final QuotationSettingsService service = new QuotationSettingsService(repo);

    @Test
    void emptyTableMeansTheAgreedDefaults() {
        when(repo.findAllByOrderByKindAscSortOrderAscIdAsc()).thenReturn(List.of());
        Settings s = service.settings();
        assertEquals(6, s.fees().size());
        assertEquals(new BigDecimal("0.4"), s.fees().get(0).ratePercent());
        assertEquals("FIXED", s.fees().get(1).base(), "assembly is a fixed amount per unit");
        assertEquals("MATERIAL", s.fees().get(5).base(), "tax is on the material cost");
        assertEquals(new BigDecimal("6"), s.fees().get(5).ratePercent());
        assertEquals(2, s.marginTiers().size());
        assertEquals(new BigDecimal("3000"), s.marginTiers().get(1).minQty());
        assertEquals(new BigDecimal("10"), s.marginTiers().get(1).ratePercent());
    }

    @Test
    void savedRatesWin() {
        when(repo.findAllByOrderByKindAscSortOrderAscIdAsc()).thenReturn(List.of(
                QuotationRate.builder().kind("FEE").code("TAX").base("PRICE").ratePercent(new BigDecimal("13"))
                        .enabled(false).build(),
                QuotationRate.builder().kind("MARGIN").minAmount(BigDecimal.ZERO).ratePercent(new BigDecimal("20"))
                        .enabled(true).build()));
        Settings s = service.settings();
        Fee tax = s.fees().stream().filter(f -> f.code().equals("TAX")).findFirst().orElseThrow();
        assertEquals(new BigDecimal("13"), tax.ratePercent());
        assertEquals(false, tax.enabled());
        assertEquals(1, s.marginTiers().size());
    }

    @Test
    void rejectsBadInput() {
        List<MarginTier> tiers = List.of(new MarginTier(BigDecimal.ZERO, BigDecimal.TEN));
        assertThrows(QuotationException.class, () -> service.update(new Settings(
                List.of(new Fee("FREIGHT", "MATERIAL", BigDecimal.ONE, true)), tiers, null, null), 1L));
        assertThrows(QuotationException.class, () -> service.update(new Settings(
                List.of(new Fee("TAX", "MATERIAL", new BigDecimal("101"), true)), tiers, null, null), 1L));
        assertThrows(QuotationException.class, () -> service.update(new Settings(List.of(), List.of(
                new MarginTier(BigDecimal.ONE, BigDecimal.TEN), new MarginTier(new BigDecimal("1.00"), BigDecimal.ONE)),
                null, null), 1L));
        assertThrows(QuotationException.class, () -> service.update(new Settings(List.of(), List.of(), null, null), 1L));
        assertThrows(QuotationException.class, () -> service.update(new Settings(
                List.of(new Fee("ASSEMBLY", "FIXED", new BigDecimal("-1"), true)), tiers, null, null), 1L));
    }

    @Test
    void fixedFeeMayExceedOneHundred() {
        List<MarginTier> tiers = List.of(new MarginTier(BigDecimal.ZERO, BigDecimal.TEN));
        service.update(new Settings(List.of(new Fee("ASSEMBLY", "FIXED", new BigDecimal("150"), true)), tiers,
                null, null), 1L);
        verify(repo).saveAll(anyList());
    }

    @Test
    void savesAndOverridesPerQuotation() {
        when(repo.findAllByOrderByKindAscSortOrderAscIdAsc()).thenReturn(List.of());
        service.update(new Settings(List.of(new Fee("TAX", "PRICE", new BigDecimal("6"), true)),
                List.of(new MarginTier(new BigDecimal("3000"), BigDecimal.TEN), new MarginTier(BigDecimal.ZERO,
                        new BigDecimal("15"))), null, null), 7L);
        verify(repo).deleteAllInBatch();
        verify(repo).saveAll(anyList());

        List<Fee> saved = service.settings().fees();
        List<Fee> out = service.withOverrides(saved, List.of(new Fee("SHIPPING", "PRICE", new BigDecimal("3"), false)));
        Fee loading = out.stream().filter(f -> f.code().equals("SHIPPING")).findFirst().orElseThrow();
        assertEquals(new BigDecimal("3"), loading.ratePercent());
        assertEquals("MATERIAL", loading.base(), "the base is not changed per quotation");
        assertEquals(false, loading.enabled());
    }

    @Test
    void assemblyFeeIsEitherAPercentageOrAFixedAmount() {
        List<MarginTier> tiers = List.of(new MarginTier(BigDecimal.ZERO, BigDecimal.TEN));
        // Old version: 2.5% of the material cost.
        service.update(new Settings(List.of(new Fee("ASSEMBLY", "MATERIAL", new BigDecimal("2.5"), true)), tiers,
                null, null), 1L);
        assertThrows(QuotationException.class, () -> service.update(new Settings(
                List.of(new Fee("ASSEMBLY", "PRICE", BigDecimal.ONE, true)), tiers, null, null), 1L));
        assertThrows(QuotationException.class, () -> service.update(new Settings(
                List.of(new Fee("ASSEMBLY", "MATERIAL", new BigDecimal("150"), true)), tiers, null, null), 1L),
                "a percentage stays within 0-100");
        assertThrows(QuotationException.class, () -> service.update(new Settings(
                List.of(new Fee("TAX", "FIXED", BigDecimal.ONE, true)), tiers, null, null), 1L),
                "only the assembly fee can be a fixed amount");
    }

    @Test
    void assemblyVersionCanBeChosenPerQuotation() {
        when(repo.findAllByOrderByKindAscSortOrderAscIdAsc()).thenReturn(List.of());
        List<Fee> saved = service.settings().fees();
        List<Fee> out = service.withOverrides(saved, List.of(
                new Fee("ASSEMBLY", "MATERIAL", new BigDecimal("2.5"), true),
                new Fee("TAX", "PRICE", new BigDecimal("6"), true)));
        Fee assembly = out.stream().filter(f -> f.code().equals("ASSEMBLY")).findFirst().orElseThrow();
        assertEquals("MATERIAL", assembly.base());
        assertEquals(new BigDecimal("2.5"), assembly.ratePercent());
        Fee tax = out.stream().filter(f -> f.code().equals("TAX")).findFirst().orElseThrow();
        assertEquals("MATERIAL", tax.base(), "other fees keep their saved base");
        assertThrows(QuotationException.class, () -> service.withOverrides(saved,
                List.of(new Fee("ASSEMBLY", "COST", BigDecimal.ONE, true))));
    }
}
