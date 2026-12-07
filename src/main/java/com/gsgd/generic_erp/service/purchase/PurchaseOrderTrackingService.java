package com.gsgd.generic_erp.service.purchase;

import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Collectors;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.gsgd.generic_erp.dto.purchase.PurchaseOrderTrackingDetail;
import com.gsgd.generic_erp.dto.purchase.PurchaseOrderTrackingDetail.ExceptionBrief;
import com.gsgd.generic_erp.dto.purchase.PurchaseOrderTrackingRow;
import com.gsgd.generic_erp.dto.purchase.PurchaseOrderTrackingRow.LatestFollowUp;
import com.gsgd.generic_erp.dto.purchase.PurchaseOrderTrackingSummary;
import com.gsgd.generic_erp.entity.auth.User;
import com.gsgd.generic_erp.entity.purchase.FollowUpRecord;
import com.gsgd.generic_erp.entity.purchase.PurchaseException;
import com.gsgd.generic_erp.entity.purchase.PurchaseOrder;
import com.gsgd.generic_erp.enums.CheckpointStatus;
import com.gsgd.generic_erp.enums.MaterialStatus;
import com.gsgd.generic_erp.enums.PurchaseExceptionStatus;
import com.gsgd.generic_erp.enums.PurchaseOrderStatus;
import com.gsgd.generic_erp.repository.auth.UserRepository;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import jakarta.persistence.TypedQuery;

/**
 * Read-only purchase order tracking (采购订单跟踪) for departments other than
 * purchasing, such as PMC. Holders of {@code menu.purchaseTracking.read} see
 * every purchase order and its follow-up progress, but cannot change anything.
 * <p>
 * Sample purchase orders (numbers starting with one of
 * {@code erp.purchase.tracking.sample-po-prefixes}, YP by default) are listed
 * only to holders of {@code data.purchaseOrder.sample}, the same rule as for
 * sample placement tasks (decided 2026-12-01: only purchasers see sample
 * orders). A hidden order looks the same as a missing one.
 */
@Service
@Transactional(readOnly = true)
public class PurchaseOrderTrackingService {

    /** Permission that lets a caller see sample orders (granted to the purchaser role by V16). */
    public static final String SAMPLE_PERMISSION = "data.purchaseOrder.sample";

    /** Filter on the material status of an order's newest follow-up. */
    public enum LatestFilter {
        ON_TRACK, AT_RISK, DELAYED,
        /** No follow-up record yet. */
        NONE
    }

    /**
     * Narrows the list. {@code purchaser}: a user id, {@link #NO_PURCHASER}
     * for orders whose staff code matches no user, or null for everyone.
     * {@code overdueOnly}: ongoing orders past their expected delivery date.
     */
    public record Filter(boolean ongoingOnly, LatestFilter latest, String keyword, String purchaser,
            boolean overdueOnly) {
    }

    /** Value of {@link Filter#purchaser()} for orders without a matched purchaser. */
    public static final String NO_PURCHASER = "NONE";

    /** The statuses of an order that still waits for goods. */
    static final List<PurchaseOrderStatus> ONGOING = Arrays.stream(PurchaseOrderStatus.values())
            .filter(PurchaseOrderStatus::isActive).toList();

    private static final List<PurchaseExceptionStatus> OPEN_EXCEPTION = Arrays
            .stream(PurchaseExceptionStatus.values()).filter(PurchaseExceptionStatus::isOpen).toList();

    /** JPQL: no newer record of the same order than {@code r}. */
    private static final String NEWEST = "not exists (select 1 from FollowUpRecord r2 where r2.purchaseOrderId = r.purchaseOrderId"
            + " and (r2.followedUpAt > r.followedUpAt or (r2.followedUpAt = r.followedUpAt and r2.id > r.id)))";

    @PersistenceContext
    private EntityManager em;

    private final FollowUpRecordService followUpService;
    private final UserRepository userRepository;
    private final Clock clock;
    private final List<String> samplePrefixes;

    public PurchaseOrderTrackingService(FollowUpRecordService followUpService, UserRepository userRepository,
            Clock clock, @Value("${erp.purchase.tracking.sample-po-prefixes:YP}") String samplePrefixes) {
        this.followUpService = followUpService;
        this.userRepository = userRepository;
        this.clock = clock;
        this.samplePrefixes = Arrays.stream(samplePrefixes == null ? new String[0] : samplePrefixes.split(","))
                .map(String::strip).filter(p -> !p.isEmpty()).map(p -> p.toUpperCase(Locale.ROOT)).distinct()
                .toList();
    }

    /**
     * A page of orders, newest order date first.
     *
     * @param ongoingOnly true = only orders still waiting for goods (placed or partly received)
     * @param latest      only orders whose newest follow-up has this material status
     *                    (or, for NONE, that have none); null = no filter
     * @param keyword     part of the order number, supplier name or supplier code; blank = no filter
     * @param seeSamples  the caller holds {@link #SAMPLE_PERMISSION}
     */
    public Page<PurchaseOrderTrackingRow> list(boolean ongoingOnly, LatestFilter latest, String keyword,
            boolean seeSamples, Pageable pageable) {
        return list(new Filter(ongoingOnly, latest, keyword, null, false), seeSamples, pageable);
    }

    /**
     * A page of orders, newest order date first.
     *
     * @throws IllegalArgumentException when {@code filter.purchaser()} is neither a number nor {@link #NO_PURCHASER}
     */
    public Page<PurchaseOrderTrackingRow> list(Filter filter, boolean seeSamples, Pageable pageable) {
        boolean ongoingOnly = filter.ongoingOnly() || filter.overdueOnly();
        LatestFilter latest = filter.latest();
        String keyword = filter.keyword();
        Map<String, Object> params = new HashMap<>();
        StringBuilder where = new StringBuilder(" where 1 = 1");
        visible(where, params, seeSamples);
        if (ongoingOnly) {
            where.append(" and po.status in :ongoing");
            params.put("ongoing", ONGOING);
        }
        String purchaser = filter.purchaser() == null ? "" : filter.purchaser().strip();
        if (NO_PURCHASER.equalsIgnoreCase(purchaser)) {
            where.append(" and po.purchaserId is null");
        } else if (!purchaser.isEmpty()) {
            where.append(" and po.purchaserId = :pid");
            params.put("pid", Long.valueOf(purchaser));
        }
        if (filter.overdueOnly()) {
            where.append(" and po.expectedDeliveryDate < :today");
            params.put("today", LocalDate.now(clock));
        }
        if (keyword != null && !keyword.isBlank()) {
            // locate() instead of LIKE, so % and _ typed by the user are plain text.
            where.append(" and (locate(:kw, lower(po.externalPoNo)) > 0 or locate(:kw, lower(po.supplierName)) > 0"
                    + " or locate(:kw, lower(po.supplierCode)) > 0)");
            params.put("kw", keyword.strip().toLowerCase(Locale.ROOT));
        }
        if (latest == LatestFilter.NONE) {
            where.append(" and not exists (select 1 from FollowUpRecord r where r.purchaseOrderId = po.id)");
        } else if (latest != null) {
            where.append(" and exists (select 1 from FollowUpRecord r where r.purchaseOrderId = po.id"
                    + " and r.materialStatus = :ms and " + NEWEST + ")");
            params.put("ms", MaterialStatus.valueOf(latest.name()));
        }

        TypedQuery<Long> count = em.createQuery("select count(po) from PurchaseOrder po" + where, Long.class);
        TypedQuery<PurchaseOrder> select = em.createQuery(
                "select po from PurchaseOrder po" + where + " order by po.orderDate desc, po.id desc",
                PurchaseOrder.class);
        params.forEach((k, v) -> {
            count.setParameter(k, v);
            select.setParameter(k, v);
        });
        long total = count.getSingleResult();
        List<PurchaseOrder> orders = select.setFirstResult((int) pageable.getOffset())
                .setMaxResults(pageable.getPageSize()).getResultList();
        return new PageImpl<>(rows(orders), pageable, total);
    }

    /** Counts over the ongoing orders the caller may track, by the newest follow-up's material status. */
    public PurchaseOrderTrackingSummary summary(boolean seeSamples) {
        Map<String, Object> params = new HashMap<>();
        StringBuilder where = new StringBuilder(" where po.status in :ongoing");
        params.put("ongoing", ONGOING);
        visible(where, params, seeSamples);

        TypedQuery<Long> ongoing = em.createQuery("select count(po) from PurchaseOrder po" + where, Long.class);
        TypedQuery<Object[]> byStatus = em.createQuery("select r.materialStatus, count(r)"
                + " from FollowUpRecord r, PurchaseOrder po" + where
                + " and po.id = r.purchaseOrderId and " + NEWEST + " group by r.materialStatus", Object[].class);
        params.forEach((k, v) -> {
            ongoing.setParameter(k, v);
            byStatus.setParameter(k, v);
        });
        Map<MaterialStatus, Long> counts = new EnumMap<>(MaterialStatus.class);
        for (Object[] row : byStatus.getResultList()) {
            counts.put((MaterialStatus) row[0], ((Number) row[1]).longValue());
        }
        TypedQuery<Object[]> perPurchaser = em.createQuery("select po.purchaserId, count(po),"
                + " sum(case when po.expectedDeliveryDate < :today then 1 else 0 end)"
                + " from PurchaseOrder po" + where + " group by po.purchaserId", Object[].class);
        params.forEach(perPurchaser::setParameter);
        perPurchaser.setParameter("today", LocalDate.now(clock));
        List<Object[]> purchaserRows = perPurchaser.getResultList();
        Map<Long, String> purchaserNames = names(purchaserRows.stream().map(r -> (Long) r[0]).toList());
        List<PurchaseOrderTrackingSummary.PurchaserCount> byPurchaser = purchaserRows.stream()
                .map(r -> new PurchaseOrderTrackingSummary.PurchaserCount((Long) r[0],
                        r[0] == null ? null : purchaserNames.get((Long) r[0]), ((Number) r[1]).longValue(),
                        r[2] == null ? 0 : ((Number) r[2]).longValue()))
                .sorted(Comparator.comparingLong(PurchaseOrderTrackingSummary.PurchaserCount::ongoing).reversed()
                        .thenComparing(c -> c.purchaserId() == null ? Long.MAX_VALUE : c.purchaserId()))
                .toList();
        long overdue = byPurchaser.stream().mapToLong(PurchaseOrderTrackingSummary.PurchaserCount::overdue).sum();
        long total = ongoing.getSingleResult();
        long onTrack = counts.getOrDefault(MaterialStatus.ON_TRACK, 0L);
        long atRisk = counts.getOrDefault(MaterialStatus.AT_RISK, 0L);
        long delayed = counts.getOrDefault(MaterialStatus.DELAYED, 0L);
        return new PurchaseOrderTrackingSummary(total, onTrack, atRisk, delayed,
                Math.max(0, total - onTrack - atRisk - delayed), overdue, byPurchaser);
    }

    /** One order with its follow-up tasks, records, lines and exceptions. Empty when missing or hidden. */
    public Optional<PurchaseOrderTrackingDetail> detail(Long id, boolean seeSamples) {
        return Optional.ofNullable(id).map(i -> em.find(PurchaseOrder.class, i))
                .filter(po -> seeSamples || !isSample(po))
                .map(po -> new PurchaseOrderTrackingDetail(followUpService.followUpsOf(po),
                        names(List.of(po.getPurchaserId())).get(po.getPurchaserId()), exceptions(po.getId())));
    }

    /** True when the order number starts with a sample-order prefix (ignoring case). */
    boolean isSample(PurchaseOrder po) {
        String no = po.getExternalPoNo() == null ? "" : po.getExternalPoNo().toUpperCase(Locale.ROOT);
        return samplePrefixes.stream().anyMatch(no::startsWith);
    }

    /** Adds the condition that hides sample orders from callers without {@link #SAMPLE_PERMISSION}. */
    private void visible(StringBuilder where, Map<String, Object> params, boolean seeSamples) {
        if (seeSamples) {
            return;
        }
        for (int i = 0; i < samplePrefixes.size(); i++) {
            where.append(" and locate(:sp").append(i).append(", upper(po.externalPoNo)) <> 1");
            params.put("sp" + i, samplePrefixes.get(i));
        }
    }

    private List<PurchaseOrderTrackingRow> rows(List<PurchaseOrder> orders) {
        if (orders.isEmpty()) {
            return List.of();
        }
        List<Long> ids = orders.stream().map(PurchaseOrder::getId).toList();
        LocalDate today = LocalDate.now(clock);

        Map<Long, FollowUpRecord> newest = new HashMap<>();
        em.createQuery("select r from FollowUpRecord r where r.purchaseOrderId in :ids and " + NEWEST,
                FollowUpRecord.class).setParameter("ids", ids).getResultList()
                .forEach(r -> newest.merge(r.getPurchaseOrderId(), r,
                        (a, b) -> Comparator.comparing(FollowUpRecord::getId).compare(a, b) >= 0 ? a : b));

        Map<Long, LocalDate> nextDue = new HashMap<>();
        Map<Long, Long> missed = new HashMap<>();
        for (Object[] row : em.createQuery("select c.purchaseOrderId, c.status, min(c.windowEnd), count(c)"
                + " from FollowUpCheckpoint c where c.purchaseOrderId in :ids and c.status in :st"
                + " group by c.purchaseOrderId, c.status", Object[].class)
                .setParameter("ids", ids)
                .setParameter("st", List.of(CheckpointStatus.OPEN, CheckpointStatus.MISSED)).getResultList()) {
            Long poId = (Long) row[0];
            if (row[1] == CheckpointStatus.OPEN) {
                nextDue.put(poId, (LocalDate) row[2]);
            } else {
                missed.put(poId, ((Number) row[3]).longValue());
            }
        }

        Map<Long, Long> openExceptions = new HashMap<>();
        for (Object[] row : em.createQuery("select e.purchaseOrderId, count(e) from PurchaseException e"
                + " where e.purchaseOrderId in :ids and e.status in :open group by e.purchaseOrderId", Object[].class)
                .setParameter("ids", ids).setParameter("open", OPEN_EXCEPTION).getResultList()) {
            openExceptions.put((Long) row[0], ((Number) row[1]).longValue());
        }

        List<Long> userIds = new ArrayList<>();
        orders.forEach(po -> userIds.add(po.getPurchaserId()));
        newest.values().forEach(r -> userIds.add(r.getRecordedBy()));
        Map<Long, String> names = names(userIds);

        return orders.stream().map(po -> {
            FollowUpRecord r = newest.get(po.getId());
            LatestFollowUp latest = r == null ? null
                    : new LatestFollowUp(r.getFollowedUpAt(), names.get(r.getRecordedBy()), r.getMaterialStatus(),
                            r.getSupplierPromisedDate(), r.isMissingOrderFound(), r.getNote());
            boolean late = po.getStatus().isActive() && po.getExpectedDeliveryDate() != null
                    && po.getExpectedDeliveryDate().isBefore(today);
            return new PurchaseOrderTrackingRow(po.getId(), po.getExternalPoNo(), po.getSupplierCode(),
                    po.getSupplierName(), names.get(po.getPurchaserId()), po.getStatus(), po.getOrderDate(),
                    po.getExpectedDeliveryDate(), latest,
                    po.getStatus().isActive() ? nextDue.get(po.getId()) : null,
                    missed.getOrDefault(po.getId(), 0L), openExceptions.getOrDefault(po.getId(), 0L), late);
        }).toList();
    }

    private List<ExceptionBrief> exceptions(Long purchaseOrderId) {
        return em.createQuery("select e from PurchaseException e where e.purchaseOrderId = :id"
                + " order by e.reportedAt desc, e.id desc", PurchaseException.class)
                .setParameter("id", purchaseOrderId).getResultList().stream()
                // Open ones first, each group newest first (the query order is kept).
                .sorted(Comparator.comparing((PurchaseException e) -> e.getStatus() == null || !e.getStatus().isOpen()))
                .map(e -> new ExceptionBrief(e.getId(), e.getExceptionNo(), e.getCategory(), e.getSeverity(),
                        e.getStatus(), e.getDescription(), e.getImpactDate(), e.getReportedAt()))
                .toList();
    }

    private Map<Long, String> names(Collection<Long> userIds) {
        List<Long> ids = userIds.stream().filter(Objects::nonNull).distinct().toList();
        // A HashMap, because callers look up null ids (orders without a matched purchaser)
        // and Map.of() throws on get(null).
        Map<Long, String> out = new HashMap<>();
        if (!ids.isEmpty()) {
            userRepository.findAllById(ids).forEach(u -> out.putIfAbsent(u.getId(), FollowUpRecordService.displayName(u)));
        }
        return out;
    }
}
