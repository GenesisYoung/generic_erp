package com.gsgd.generic_erp.enums;

import java.math.BigDecimal;

/**
 * The additional fees of a quotation (报价附加费用) with their default rate
 * and base. Since 2026-12-08 the defaults follow the purchasing department's
 * manual quotation sheet (e.g. order 26177): every percentage is taken of the
 * material cost, and assembly (装配费) is a fixed amount per unit. The rates
 * are edited on the quotation settings page.
 */
public enum QuotationFeeCode {
    SHIPPING("0.4", QuotationFeeBase.MATERIAL),
    /**
     * 装配费, two versions chosen on the settings page (or per quotation): a
     * fixed amount per finished product (base FIXED, default 2.2, as on the
     * manual sheet) or the old way, a percentage of the material cost (base
     * MATERIAL, {@link #ASSEMBLY_PERCENT_DEFAULT} like the earlier 装卸费).
     */
    ASSEMBLY("2.2", QuotationFeeBase.FIXED),
    MANAGEMENT("15", QuotationFeeBase.MATERIAL),
    MATERIAL_LOSS("1", QuotationFeeBase.MATERIAL),
    DEVELOPMENT("2", QuotationFeeBase.MATERIAL),
    /** 6% of the material cost, as on the manual sheet (was 0 from 2026-11-26 to 2026-12-08). */
    TAX("6", QuotationFeeBase.MATERIAL);

    /** Default rate of 装配费 when it is a percentage of the material cost (the old 装卸费 2.5%). */
    public static final BigDecimal ASSEMBLY_PERCENT_DEFAULT = new BigDecimal("2.5");

    private final BigDecimal defaultRate;
    private final QuotationFeeBase defaultBase;

    QuotationFeeCode(String defaultRate, QuotationFeeBase defaultBase) {
        this.defaultRate = new BigDecimal(defaultRate);
        this.defaultBase = defaultBase;
    }

    /** Percent, or for a FIXED fee the amount per finished product. */
    public BigDecimal defaultRate() {
        return defaultRate;
    }

    public QuotationFeeBase defaultBase() {
        return defaultBase;
    }
}
