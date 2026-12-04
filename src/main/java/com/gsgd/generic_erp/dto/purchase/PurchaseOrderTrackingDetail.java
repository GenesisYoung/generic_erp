package com.gsgd.generic_erp.dto.purchase;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import com.gsgd.generic_erp.enums.PurchaseExceptionCategory;
import com.gsgd.generic_erp.enums.PurchaseExceptionSeverity;
import com.gsgd.generic_erp.enums.PurchaseExceptionStatus;

/**
 * Everything the read-only tracking page shows about one order: the same
 * follow-up data the purchaser sees (tasks, records, lines), the purchaser's
 * name and the order's purchasing exceptions (open ones first).
 */
public record PurchaseOrderTrackingDetail(
        PurchaseOrderFollowUps followUps,
        String purchaserName,
        List<ExceptionBrief> exceptions) {

    /** A purchasing exception reported on the order. */
    public record ExceptionBrief(
            Long id,
            String exceptionNo,
            PurchaseExceptionCategory category,
            PurchaseExceptionSeverity severity,
            PurchaseExceptionStatus status,
            String description,
            LocalDate impactDate,
            LocalDateTime reportedAt) {
    }
}
