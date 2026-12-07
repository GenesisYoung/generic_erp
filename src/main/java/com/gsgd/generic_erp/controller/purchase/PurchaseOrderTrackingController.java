package com.gsgd.generic_erp.controller.purchase;

import java.util.Locale;
import java.util.Map;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.gsgd.generic_erp.configuration.i18n.I18n;
import com.gsgd.generic_erp.configuration.security.PermissionChecker;
import com.gsgd.generic_erp.dto.purchase.PurchaseOrderTrackingRow;
import com.gsgd.generic_erp.service.purchase.PurchaseOrderTrackingService;
import com.gsgd.generic_erp.service.purchase.PurchaseOrderTrackingService.LatestFilter;
import com.gsgd.generic_erp.util.BasicResponse;

import lombok.RequiredArgsConstructor;

/**
 * Read-only purchase order tracking ({@code /api/purchase-tracking}) for
 * departments other than purchasing, such as PMC. Only GET endpoints: the
 * permission {@code menu.purchaseTracking.read} never allows saving a
 * follow-up. Sample orders are listed only to holders of
 * {@code data.purchaseOrder.sample}.
 */
@RestController
@RequestMapping("/api/purchase-tracking")
@RequiredArgsConstructor
public class PurchaseOrderTrackingController {

    private static final int MAX_PAGE_SIZE = 100;

    private final PurchaseOrderTrackingService service;
    private final PermissionChecker perm;

    /**
     * A page of purchase orders with their newest follow-up, newest order date
     * first, plus counts over all ongoing orders.
     *
     * @param scope   ONGOING (default: placed or partly received) or ALL
     * @param latest  ON_TRACK, AT_RISK, DELAYED or NONE (not followed up yet); empty = any
     * @param keyword part of the order number, supplier name or supplier code
     * @param purchaser a purchaser's user id, or NONE for orders without a matched purchaser
     * @param overdue true = only ongoing orders past their expected delivery date
     */
    @PreAuthorize("@perm.has('menu.purchaseTracking.read') or @perm.has('menu.gmDashboard')")
    @GetMapping
    public BasicResponse list(@RequestParam(defaultValue = "ONGOING") String scope,
            @RequestParam(required = false) String latest,
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String purchaser,
            @RequestParam(defaultValue = "false") boolean overdue,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        LatestFilter latestFilter = null;
        if (latest != null && !latest.isBlank()) {
            try {
                latestFilter = LatestFilter.valueOf(latest.strip().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException e) {
                return new BasicResponse(400, I18n.t("tracking.error.badFilter", latest), null);
            }
        }
        boolean ongoingOnly = !"ALL".equalsIgnoreCase(scope == null ? "" : scope.strip());
        boolean seeSamples = perm.has(PurchaseOrderTrackingService.SAMPLE_PERMISSION);
        if (purchaser != null && !purchaser.isBlank()
                && !PurchaseOrderTrackingService.NO_PURCHASER.equalsIgnoreCase(purchaser.strip())
                && !purchaser.strip().matches("\\d{1,18}")) {
            return new BasicResponse(400, I18n.t("tracking.error.badFilter", purchaser), null);
        }
        Page<PurchaseOrderTrackingRow> result = service.list(
                new PurchaseOrderTrackingService.Filter(ongoingOnly, latestFilter, keyword, purchaser, overdue),
                seeSamples, PageRequest.of(Math.max(page, 0), Math.min(Math.max(size, 1), MAX_PAGE_SIZE)));
        return new BasicResponse(200, I18n.t("common.ok"), Map.of(
                "content", result.getContent(),
                "totalElements", result.getTotalElements(),
                "totalPages", result.getTotalPages(),
                "page", result.getNumber(),
                "summary", service.summary(seeSamples)));
    }

    /** One order: follow-up tasks, records, lines and exceptions. 404 when missing or not visible. */
    @PreAuthorize("@perm.has('menu.purchaseTracking.read') or @perm.has('menu.gmDashboard')")
    @GetMapping("/{id}")
    public BasicResponse detail(@PathVariable Long id) {
        return service.detail(id, perm.has(PurchaseOrderTrackingService.SAMPLE_PERMISSION))
                .map(d -> new BasicResponse(200, I18n.t("common.ok"), d))
                .orElseGet(() -> new BasicResponse(404, I18n.t("purchase.error.orderNotFound"), null));
    }
}
