package com.gsgd.generic_erp.controller.purchase;

import java.util.Map;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.gsgd.generic_erp.configuration.i18n.I18n;
import com.gsgd.generic_erp.dto.purchase.PriceVerificationViews.VerifyRequest;
import com.gsgd.generic_erp.service.purchase.priceverification.PriceVerificationService;
import com.gsgd.generic_erp.service.purchase.quotation.QuotationException;
import com.gsgd.generic_erp.util.BasicResponse;

import lombok.RequiredArgsConstructor;

/**
 * Purchase price verification (采购价格核查, {@code /api/price-verification}):
 * search finished and semi-finished parts by code and check the purchase
 * prices of their standard BOM, without a sales order. Needs
 * {@code menu.priceVerification.read}. The part code travels as a query
 * parameter because old-ERP codes may contain characters that do not fit a
 * path segment.
 */
@RestController
@RequestMapping("/api/price-verification")
@RequiredArgsConstructor
public class PriceVerificationController {

    private final PriceVerificationService service;

    /** Whether the old ERP is connected for price verification. */
    @PreAuthorize("@perm.has('menu.priceVerification.read')")
    @GetMapping("/status")
    public BasicResponse status() {
        return new BasicResponse(200, I18n.t("common.ok"), Map.of("available", service.available()));
    }

    /** Parts with a standard BOM matching the keyword; kind = ALL, FINISHED or SEMI. */
    @PreAuthorize("@perm.has('menu.priceVerification.read')")
    @GetMapping("/parts")
    public BasicResponse parts(@RequestParam(required = false) String keyword,
            @RequestParam(required = false) String kind) {
        try {
            return new BasicResponse(200, I18n.t("common.ok"), service.search(keyword, kind));
        } catch (QuotationException e) {
            return new BasicResponse(e.getStatus(), e.getMessage(), null);
        }
    }

    /** The priced standard BOM of one part; the body carries supplier choices and typed-in prices. */
    @PreAuthorize("@perm.has('menu.priceVerification.read')")
    @PostMapping("/prices")
    public BasicResponse prices(@RequestParam String partCode, @RequestBody(required = false) VerifyRequest body) {
        try {
            return new BasicResponse(200, I18n.t("common.ok"), service.prices(partCode, body));
        } catch (QuotationException e) {
            return new BasicResponse(e.getStatus(), e.getMessage(), null);
        }
    }
}
