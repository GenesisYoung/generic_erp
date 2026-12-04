package com.gsgd.generic_erp.controller.purchase;

import java.util.Map;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.gsgd.generic_erp.configuration.i18n.I18n;
import com.gsgd.generic_erp.configuration.security.PermissionChecker;
import com.gsgd.generic_erp.configuration.security.UserDetail;
import com.gsgd.generic_erp.dto.purchase.PlacementCompleteRequest;
import com.gsgd.generic_erp.dto.purchase.PlacementTaskView;
import com.gsgd.generic_erp.enums.PlacementOrderType;
import com.gsgd.generic_erp.service.purchase.PlacementTaskService;
import com.gsgd.generic_erp.service.purchase.PlacementTaskService.PlacementException;
import com.gsgd.generic_erp.util.BasicResponse;

import lombok.RequiredArgsConstructor;

/**
 * Purchase placement tasks (采购下单任务, {@code /api/placement-tasks}): place
 * the purchase orders of an order within 2 days. Production orders (P...)
 * and sample orders (YP..., YTSC-...) are separate sections ({@code type}).
 * Sample orders are listed only to holders of
 * {@code data.purchaseOrder.sample} (purchasers; PMC staff do not see them,
 * decided 2026-12-01) and while
 * {@code erp.purchase.placement.sample-tasks-enabled} is true.
 * Anyone with {@code menu.purchaseOrder.update} can take a task or give it to
 * a department colleague. Holders of {@code data.purchaseOrder.all} see every
 * task; everyone else sees their department's tasks and unassigned ones.
 */
@RestController
@RequestMapping("/api/placement-tasks")
@RequiredArgsConstructor
public class PlacementTaskController {

    private static final int MAX_PAGE_SIZE = 100;

    private final PlacementTaskService service;
    private final PermissionChecker perm;

    /**
     * A page of tasks, nearest deadline first.
     *
     * @param openOnly true (default): open tasks only; false: open and done
     * @param type     PRODUCTION or SAMPLE; empty = both. Callers who may not
     *                 see sample orders always get production orders. The
     *                 response also carries the open count of each section
     *                 (no SAMPLE count for those callers).
     */
    @PreAuthorize("@perm.has('menu.purchaseOrder.read')")
    @GetMapping
    public BasicResponse list(@RequestParam(defaultValue = "true") boolean openOnly,
            @RequestParam(required = false) String type,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        PlacementOrderType orderType;
        try {
            orderType = type == null || type.isBlank() ? null
                    : PlacementOrderType.valueOf(type.strip().toUpperCase(java.util.Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return new BasicResponse(400, I18n.t("placement.error.badType"), null);
        }
        Sort sort = openOnly ? Sort.by("deadlineAt").ascending().and(Sort.by("id").ascending())
                : Sort.by("createdAt").descending().and(Sort.by("id").descending());
        PageRequest p = PageRequest.of(Math.max(page, 0), Math.min(Math.max(size, 1), MAX_PAGE_SIZE), sort);
        boolean seeSamples = perm.has(PlacementTaskService.SAMPLE_PERMISSION);
        Page<PlacementTaskView> result = service.list(openOnly, orderType, seeSamples, p);
        return new BasicResponse(200, I18n.t("common.ok"), Map.of(
                "content", result.getContent(),
                "totalElements", result.getTotalElements(),
                "totalPages", result.getTotalPages(),
                "page", result.getNumber(),
                "openCounts", service.openCounts(seeSamples)));
    }

    /**
     * Closes an open task with a PO number typed by hand, for when the old ERP
     * has no link from the PO to the customer order.
     */
    @PreAuthorize("@perm.has('menu.purchaseOrder.update')")
    @PostMapping("/{id}/complete")
    public BasicResponse complete(@AuthenticationPrincipal UserDetail me, @PathVariable Long id,
            @RequestBody PlacementCompleteRequest body) {
        try {
            return new BasicResponse(200, I18n.t("common.ok"), service.completeManually(id,
                    body == null ? null : body.poNo(), me.getUser().getId(),
                    perm.has(PlacementTaskService.SAMPLE_PERMISSION)));
        } catch (PlacementException e) {
            return new BasicResponse(e.getStatus(), e.getMessage(), null);
        }
    }
}
