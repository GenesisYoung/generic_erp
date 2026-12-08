package com.gsgd.generic_erp.enums;

/**
 * What a quotation fee is calculated on (all amounts per finished product).
 * <ul>
 * <li>{@code MATERIAL}: a percentage of the product + packaging material cost.</li>
 * <li>{@code COST}: a percentage of the material cost plus every MATERIAL and FIXED fee.</li>
 * <li>{@code PRICE}: a percentage of the cost before profit plus profit.</li>
 * <li>{@code FIXED}: a fixed amount per finished product (for example 装配费 2.2); the fee's
 * {@code ratePercent} holds that amount, not a percentage.</li>
 * </ul>
 */
public enum QuotationFeeBase {
    MATERIAL, COST, PRICE, FIXED
}
