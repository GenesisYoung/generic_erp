package com.gsgd.generic_erp.dto.purchase;

import java.util.List;

/**
 * Counts over the ongoing purchase orders (placed or partly received) the
 * caller may track, by the material status of each order's newest follow-up.
 *
 * @param notFollowedUp ongoing orders with no follow-up record yet
 * @param overdue       ongoing orders past their expected delivery date
 * @param byPurchaser   ongoing and overdue orders per purchaser, most ongoing first
 */
public record PurchaseOrderTrackingSummary(
        long ongoing,
        long onTrack,
        long atRisk,
        long delayed,
        long notFollowedUp,
        long overdue,
        List<PurchaserCount> byPurchaser) {

    /**
     * @param purchaserId null for orders whose old-ERP staff code matches no user
     * @param name        display name; null when purchaserId is null or the user is gone
     */
    public record PurchaserCount(Long purchaserId, String name, long ongoing, long overdue) {
    }
}
