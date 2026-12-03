package com.gsgd.generic_erp.dto.purchase;

/**
 * Counts over the ongoing purchase orders (placed or partly received) the
 * caller may track, by the material status of each order's newest follow-up.
 *
 * @param notFollowedUp ongoing orders with no follow-up record yet
 */
public record PurchaseOrderTrackingSummary(
        long ongoing,
        long onTrack,
        long atRisk,
        long delayed,
        long notFollowedUp) {
}
