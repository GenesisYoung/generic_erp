package com.gsgd.generic_erp.dto.dashboard;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/**
 * Decision-level numbers for the general manager dashboard (permission
 * {@code menu.gmDashboard}; root passes every check). Only six parts, on
 * purpose: customer orders at risk, overdue purchase orders, serious
 * exceptions, the order flow, team discipline and data freshness.
 */
public record GmDashboard(
        LocalDateTime generatedAt,
        AtRisk atRisk,
        OverduePurchaseOrders overduePurchaseOrders,
        SeriousExceptions exceptions,
        Flow flow,
        Discipline discipline,
        List<SyncRow> syncs) {

    /**
     * Open customer orders due within {@code horizonDays} days (or already past
     * due) with at least one late purchase order. A purchase order is late for
     * the order when it is still active and either its expected delivery date
     * has passed or it is expected after the order's delivery date.
     */
    /**
     * @param pastDue orders whose delivery date has already passed
     * @param dueSoon orders due from today up to {@code horizonDays} days ahead
     * @param top     every order at risk (at most {@code AT_RISK_LIST_SIZE}), earliest delivery date first
     */
    public record AtRisk(long count, long pastDue, long dueSoon, int horizonDays, List<AtRiskRow> top) {
    }

    /**
     * @param latePoNos the late purchase orders that buy for this customer order
     */
    public record AtRiskRow(String orderNo, String customerName, LocalDate deliveryDate, long latePurchaseOrders,
            List<String> latePoNos) {
    }

    /** Active orders (PLACED, PARTIALLY_RECEIVED) whose expected delivery date has passed. */
    public record OverduePurchaseOrders(long overdue, long active, List<SupplierRow> topSuppliers) {
    }

    /** @param maxDaysLate days since the oldest expected delivery date of the supplier's overdue orders */
    public record SupplierRow(String supplier, long overdueOrders, long maxDaysLate) {
    }

    /**
     * Open URGENT and HIGH exceptions.
     *
     * @param oldestOpenDays age in days of the oldest one; null when none is open
     */
    public record SeriousExceptions(long open, long urgent, long pendingApproval, Long oldestOpenDays,
            List<PmcDashboard.ExceptionRow> top) {
    }

    /**
     * Where orders wait, from left to right.
     *
     * @param newThisWeek     customer orders first synced since Monday
     * @param inReview        open orders without an audit plus open audit tasks
     * @param reviewOverdue   open audit tasks past their due time
     * @param toPlace         open placement tasks
     * @param placeOverdue    open placement tasks past their deadline
     * @param activePurchaseOrders  active purchase orders
     * @param overduePurchaseOrders active purchase orders past their expected delivery date
     */
    public record Flow(long newThisWeek, long inReview, long reviewOverdue, long toPlace, long placeOverdue,
            long activePurchaseOrders, long overduePurchaseOrders) {
    }

    /**
     * Last 30 days against the 30 days before. Rates are 0..1, null when there
     * was nothing to measure.
     *
     * @param onTimePlacement share of placement tasks done by their deadline
     * @param missedFollowUps share of follow-up checkpoints (ended DONE or MISSED) that were missed
     */
    public record Discipline(Double onTimePlacement, Double onTimePlacementBefore, Double missedFollowUps,
            Double missedFollowUpsBefore) {
    }

    /** @param key PURCHASE_ORDER or CUSTOMER_ORDER; status OK, FAILED or null when it never ran */
    public record SyncRow(String key, LocalDateTime lastRunAt, String status) {
    }
}
