package com.gsgd.generic_erp.dto.purchase;

import java.time.LocalDate;
import java.time.LocalDateTime;

import com.gsgd.generic_erp.enums.MaterialStatus;
import com.gsgd.generic_erp.enums.PurchaseOrderStatus;

/**
 * One purchase order on the read-only tracking page (采购订单跟踪) that other
 * departments, such as PMC, use to follow purchasing progress.
 *
 * @param latest              the newest follow-up record; null when nobody has followed the order up yet
 * @param nextDueDate         last day of the earliest open follow-up task; null when none is open
 * @param missedTasks         follow-up tasks whose window ended with no follow-up
 * @param openExceptions      purchasing exceptions on the order that are not resolved or closed
 * @param pastExpectedDate    the order still waits for goods after its expected delivery date
 */
public record PurchaseOrderTrackingRow(
        Long id,
        String poNo,
        String supplierCode,
        String supplierName,
        String purchaserName,
        PurchaseOrderStatus status,
        LocalDate orderDate,
        LocalDate expectedDeliveryDate,
        LatestFollowUp latest,
        LocalDate nextDueDate,
        long missedTasks,
        long openExceptions,
        boolean pastExpectedDate) {

    /** The newest follow-up of an order, as the purchaser wrote it. */
    public record LatestFollowUp(
            LocalDateTime followedUpAt,
            String recordedByName,
            MaterialStatus materialStatus,
            LocalDate supplierPromisedDate,
            boolean missingOrderFound,
            String note) {
    }
}
