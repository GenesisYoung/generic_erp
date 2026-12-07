package com.gsgd.generic_erp.service.dashboard;

import java.time.Clock;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.time.temporal.TemporalAdjusters;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.gsgd.generic_erp.dto.dashboard.GmDashboard;
import com.gsgd.generic_erp.dto.dashboard.PmcDashboard;
import com.gsgd.generic_erp.dto.dashboard.PurchasingDashboard;
import com.gsgd.generic_erp.entity.auth.User;
import com.gsgd.generic_erp.entity.purchase.LegacySyncState;
import com.gsgd.generic_erp.enums.CheckpointStatus;
import com.gsgd.generic_erp.enums.PlacementTaskStatus;
import com.gsgd.generic_erp.enums.PurchaseExceptionSeverity;
import com.gsgd.generic_erp.enums.PurchaseExceptionStatus;
import com.gsgd.generic_erp.enums.PurchaseOrderStatus;
import com.gsgd.generic_erp.repository.auth.UserRepository;

import jakarta.persistence.EntityManager;
import jakarta.persistence.TypedQuery;
import lombok.RequiredArgsConstructor;

/**
 * Read-only numbers for the PMC, purchasing and general manager dashboards. Everything is
 * counted in the database when asked (a few dozen small queries), so the
 * numbers are always current and there is nothing to keep in sync.
 */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class DashboardService {

    static final int DUE_SOON_HOURS = 12;
    static final int LIST_SIZE = 5;
    private static final List<String> AUDIT_CLOSED = List.of("VERIFIED", "CANCELLED");
    private static final List<PurchaseExceptionStatus> EXC_OPEN = List.of(PurchaseExceptionStatus.REPORTED,
            PurchaseExceptionStatus.ACKNOWLEDGED, PurchaseExceptionStatus.IN_PROGRESS,
            PurchaseExceptionStatus.PENDING_APPROVAL);
    private static final List<PurchaseOrderStatus> PO_ACTIVE = List.of(PurchaseOrderStatus.PLACED,
            PurchaseOrderStatus.PARTIALLY_RECEIVED);
    private static final String CUSTOMER_ORDER_SYNC_KEY = "CUSTOMER_ORDER";
    private static final String PURCHASE_ORDER_SYNC_KEY = "PURCHASE_ORDER";
    static final int AT_RISK_HORIZON_DAYS = 7;
    static final int AT_RISK_LIST_SIZE = 100;
    private static final List<PurchaseExceptionSeverity> SERIOUS = List.of(PurchaseExceptionSeverity.URGENT,
            PurchaseExceptionSeverity.HIGH);

    private final EntityManager em;
    private final UserRepository userRepository;
    private final Clock clock;

    // ----- PMC ----------------------------------------------------------------

    /**
     * @param seeSamples the caller holds {@code data.purchaseOrder.sample};
     *                   without it (PMC) placement numbers leave sample
     *                   orders out
     */
    public PmcDashboard pmc(boolean seeSamples) {
        String noSample = noSample(seeSamples);
        LocalDateTime now = LocalDateTime.now(clock);
        LocalDate today = now.toLocalDate();

        long pendingAudit = count("""
                select count(c) from CustomerOrder c where c.legacyClosed = false and c.legacyMrpDone = false
                  and not exists (select 1 from AuditTaskEntity t where t.orderNumber = c.orderNo)""", Map.of());
        long newToday = count("select count(c) from CustomerOrder c where c.firstSeenAt >= :d",
                Map.of("d", today.atStartOfDay()));
        LegacySyncState sync = em.find(LegacySyncState.class, CUSTOMER_ORDER_SYNC_KEY);

        Map<String, Long> auditsByStatus = new TreeMap<>();
        for (Object[] r : rows("select t.status, count(t) from AuditTaskEntity t where t.status not in :closed"
                + " group by t.status", Map.of("closed", AUDIT_CLOSED))) {
            auditsByStatus.put((String) r[0], (Long) r[1]);
        }
        long auditsOverdue = count("select count(t) from AuditTaskEntity t where t.status not in :closed"
                + " and t.effectiveDueAt < :now", Map.of("closed", AUDIT_CLOSED,
                        "now", now.atZone(clock.getZone()).toInstant()));
        long passed7 = count("select count(p) from PlacementTask p where p.auditResult = 'PASS'"
                + " and p.auditVerifiedAt >= :since" + noSample, Map.of("since", now.minusDays(7)));

        PurchasingDashboard.Placement p = placement(now, seeSamples);
        LocalDateTime since30 = now.minusDays(30);
        long done30 = count("select count(p) from PlacementTask p where p.status = :done and p.doneAt >= :since"
                + noSample, Map.of("done", PlacementTaskStatus.DONE, "since", since30));
        long onTime30 = count("select count(p) from PlacementTask p where p.status = :done and p.doneAt >= :since"
                + " and p.doneAt <= p.deadlineAt" + noSample,
                Map.of("done", PlacementTaskStatus.DONE, "since", since30));

        Map<String, Long> bySeverity = new LinkedHashMap<>();
        for (PurchaseExceptionSeverity s : PurchaseExceptionSeverity.values()) {
            bySeverity.put(s.name(), 0L);
        }
        for (Object[] r : rows("select e.severity, count(e) from PurchaseException e where e.status in :open"
                + " group by e.severity", Map.of("open", EXC_OPEN))) {
            bySeverity.put(((Enum<?>) r[0]).name(), (Long) r[1]);
        }
        Map<String, Long> byStatus = new LinkedHashMap<>();
        for (PurchaseExceptionStatus s : EXC_OPEN) {
            byStatus.put(s.name(), 0L);
        }
        for (Object[] r : rows("select e.status, count(e) from PurchaseException e where e.status in :open"
                + " group by e.status", Map.of("open", EXC_OPEN))) {
            byStatus.put(((Enum<?>) r[0]).name(), (Long) r[1]);
        }
        long excOpen = bySeverity.values().stream().mapToLong(Long::longValue).sum();
        long reported7 = count("select count(e) from PurchaseException e where e.reportedAt >= :since",
                Map.of("since", now.minusDays(7)));

        return new PmcDashboard(now,
                new PmcDashboard.CustomerOrders(pendingAudit, newToday, sync == null ? null : sync.getLastRunAt(),
                        sync == null ? null : sync.getLastStatus()),
                new PmcDashboard.Audits(auditsByStatus, auditsOverdue, passed7),
                new PmcDashboard.Placement(p.open(), p.overdue(), p.dueSoon(), done30,
                        done30 == 0 ? null : (double) onTime30 / done30),
                new PmcDashboard.Exceptions(excOpen, bySeverity, byStatus, reported7),
                overduePlacements(now, seeSamples),
                urgentExceptions());
    }

    // ----- purchasing ---------------------------------------------------------

    /**
     * @param userId the purchaser; ignored when {@code all} is true
     * @param all    purchasing manager: everyone's numbers plus the per-purchaser table.
     *               Placement counts always cover the whole department, since
     *               placement tasks are not assigned to purchasers.
     * @param seeSamples the caller holds {@code data.purchaseOrder.sample}
     */
    public PurchasingDashboard purchasing(Long userId, boolean all, boolean seeSamples) {
        LocalDateTime now = LocalDateTime.now(clock);
        LocalDate today = now.toLocalDate();
        Long scope = all ? null : userId;

        String poScope = scope == null ? "" : " and po.purchaserId = :u";
        Map<String, Object> base = scope == null ? Map.of() : Map.of("u", scope);

        long activeOrders = count("select count(po) from PurchaseOrder po where po.status in :active" + poScope,
                with(base, "active", PO_ACTIVE));
        long dueToday = count("""
                select count(c) from FollowUpCheckpoint c, PurchaseOrder po where po.id = c.purchaseOrderId
                  and c.status = :open and c.windowStart <= :d and c.windowEnd >= :d""" + poScope,
                with(with(base, "open", CheckpointStatus.OPEN), "d", today));
        long missed7 = count("""
                select count(c) from FollowUpCheckpoint c, PurchaseOrder po where po.id = c.purchaseOrderId
                  and c.status = :missed and c.windowEnd >= :since""" + poScope,
                with(with(base, "missed", CheckpointStatus.MISSED), "since", today.minusDays(7)));

        String excScope = scope == null ? ""
                : " and (e.reporterId = :u or exists (select 1 from PurchaseOrder po"
                        + " where po.id = e.purchaseOrderId and po.purchaserId = :u))";
        long excOpen = count("select count(e) from PurchaseException e where e.status in :open" + excScope,
                with(base, "open", EXC_OPEN));
        long excUrgent = count("select count(e) from PurchaseException e where e.status in :open"
                + " and e.severity = :urgent" + excScope,
                with(with(base, "open", EXC_OPEN), "urgent", PurchaseExceptionSeverity.URGENT));

        return new PurchasingDashboard(now, all, placement(now, seeSamples),
                new PurchasingDashboard.FollowUps(activeOrders, dueToday, missed7),
                new PurchasingDashboard.Exceptions(excOpen, excUrgent),
                all ? byPurchaser(now) : List.of());
    }

    // ----- general manager -----------------------------------------------------

    /**
     * The six decision-level parts of the general manager dashboard.
     *
     * @param seeSamples the caller holds {@code data.purchaseOrder.sample};
     *                   without it placement numbers leave sample orders out
     */
    public GmDashboard generalManager(boolean seeSamples) {
        LocalDateTime now = LocalDateTime.now(clock);
        LocalDate today = now.toLocalDate();

        // 1. customer orders at risk
        String lateWhere = """
                from CustomerOrder c, PoCustomerLink l, PurchaseOrder po
                where c.legacyClosed = false and c.deliveryDate is not null and c.deliveryDate <= :horizon
                  and l.customerOrderNo = c.orderNo and po.externalPoNo = l.poNo and po.status in :active
                  and po.expectedDeliveryDate is not null
                  and (po.expectedDeliveryDate < :today or po.expectedDeliveryDate > c.deliveryDate)""";
        Map<String, Object> lateParams = Map.of("horizon", today.plusDays(AT_RISK_HORIZON_DAYS), "active", PO_ACTIVE,
                "today", today);
        List<Object[]> risk = rows("select c.orderNo, c.customerName, c.deliveryDate, count(distinct po.id) "
                + lateWhere + " group by c.orderNo, c.customerName, c.deliveryDate order by c.deliveryDate, c.orderNo",
                lateParams);
        Map<String, List<String>> latePos = new HashMap<>();
        for (Object[] r : rows("select distinct c.orderNo, po.externalPoNo " + lateWhere
                + " order by c.orderNo, po.externalPoNo", lateParams)) {
            latePos.computeIfAbsent((String) r[0], k -> new java.util.ArrayList<>()).add((String) r[1]);
        }
        List<GmDashboard.AtRiskRow> riskRows = risk.stream().limit(AT_RISK_LIST_SIZE)
                .map(r -> new GmDashboard.AtRiskRow((String) r[0], (String) r[1], (LocalDate) r[2], (Long) r[3],
                        latePos.getOrDefault((String) r[0], List.of())))
                .toList();
        long riskPastDue = risk.stream().filter(r -> ((LocalDate) r[2]).isBefore(today)).count();

        // 2. overdue purchase orders
        Map<String, Object> overdueParams = Map.of("active", PO_ACTIVE, "today", today);
        String overdueWhere = " where po.status in :active and po.expectedDeliveryDate < :today";
        long activePos = count("select count(po) from PurchaseOrder po where po.status in :active",
                Map.of("active", PO_ACTIVE));
        long overduePos = count("select count(po) from PurchaseOrder po" + overdueWhere, overdueParams);
        TypedQuery<Object[]> sq = em.createQuery("""
                select coalesce(po.supplierName, po.supplierCode), count(po), min(po.expectedDeliveryDate)
                from PurchaseOrder po""" + overdueWhere + """
                 group by coalesce(po.supplierName, po.supplierCode)
                order by count(po) desc, min(po.expectedDeliveryDate)""", Object[].class);
        bind(sq, overdueParams);
        List<GmDashboard.SupplierRow> suppliers = sq.setMaxResults(LIST_SIZE).getResultList().stream()
                .map(r -> new GmDashboard.SupplierRow((String) r[0], (Long) r[1],
                        ChronoUnit.DAYS.between((LocalDate) r[2], today)))
                .toList();

        // 3. serious exceptions
        Map<String, Object> serious = Map.of("open", EXC_OPEN, "sev", SERIOUS);
        String seriousWhere = " from PurchaseException e where e.status in :open and e.severity in :sev";
        long excOpen = count("select count(e)" + seriousWhere, serious);
        long excUrgent = count("select count(e)" + seriousWhere + " and e.severity = :urgent",
                with(serious, "urgent", PurchaseExceptionSeverity.URGENT));
        long excPending = count("select count(e)" + seriousWhere + " and e.status = :pending",
                with(serious, "pending", PurchaseExceptionStatus.PENDING_APPROVAL));
        TypedQuery<LocalDateTime> oq = em.createQuery("select min(e.reportedAt)" + seriousWhere,
                LocalDateTime.class);
        bind(oq, serious);
        LocalDateTime oldest = oq.getSingleResult();

        // 4. order flow
        LocalDateTime monday = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)).atStartOfDay();
        long newThisWeek = count("select count(c) from CustomerOrder c where c.firstSeenAt >= :d",
                Map.of("d", monday));
        long noAudit = count("""
                select count(c) from CustomerOrder c where c.legacyClosed = false and c.legacyMrpDone = false
                  and not exists (select 1 from AuditTaskEntity t where t.orderNumber = c.orderNo)""", Map.of());
        long auditsOpen = count("select count(t) from AuditTaskEntity t where t.status not in :closed",
                Map.of("closed", AUDIT_CLOSED));
        long auditsOverdue = count("select count(t) from AuditTaskEntity t where t.status not in :closed"
                + " and t.effectiveDueAt < :now", Map.of("closed", AUDIT_CLOSED,
                        "now", now.atZone(clock.getZone()).toInstant()));
        PurchasingDashboard.Placement p = placement(now, seeSamples);

        // 5. discipline: last 30 days against the 30 days before
        GmDashboard.Discipline discipline = new GmDashboard.Discipline(
                onTimeRate(now.minusDays(30), now, seeSamples),
                onTimeRate(now.minusDays(60), now.minusDays(30), seeSamples),
                missedRate(today.minusDays(30), today), missedRate(today.minusDays(60), today.minusDays(30)));

        // 6. data freshness
        List<GmDashboard.SyncRow> syncs = java.util.stream.Stream.of(PURCHASE_ORDER_SYNC_KEY, CUSTOMER_ORDER_SYNC_KEY)
                .map(k -> {
                    LegacySyncState s = em.find(LegacySyncState.class, k);
                    return new GmDashboard.SyncRow(k, s == null ? null : s.getLastRunAt(),
                            s == null ? null : s.getLastStatus());
                })
                .toList();

        return new GmDashboard(now,
                new GmDashboard.AtRisk(risk.size(), riskPastDue, risk.size() - riskPastDue, AT_RISK_HORIZON_DAYS,
                        riskRows),
                new GmDashboard.OverduePurchaseOrders(overduePos, activePos, suppliers),
                new GmDashboard.SeriousExceptions(excOpen, excUrgent, excPending,
                        oldest == null ? null : ChronoUnit.DAYS.between(oldest.toLocalDate(), today),
                        urgentExceptions()),
                new GmDashboard.Flow(newThisWeek, noAudit + auditsOpen, auditsOverdue, p.open(), p.overdue(),
                        activePos, overduePos),
                discipline, syncs);
    }

    /** Placement tasks done in [from, to) closed by their deadline, 0..1; null when none were done. */
    private Double onTimeRate(LocalDateTime from, LocalDateTime to, boolean seeSamples) {
        Map<String, Object> params = Map.of("done", PlacementTaskStatus.DONE, "from", from, "to", to);
        String where = " from PlacementTask p where p.status = :done and p.doneAt >= :from and p.doneAt < :to"
                + noSample(seeSamples);
        long done = count("select count(p)" + where, params);
        long onTime = count("select count(p)" + where + " and p.doneAt <= p.deadlineAt", params);
        return done == 0 ? null : (double) onTime / done;
    }

    /** Checkpoints whose window ended in (from, to] that were MISSED, out of DONE + MISSED; null when none. */
    private Double missedRate(LocalDate from, LocalDate to) {
        Map<String, Object> params = Map.of("from", from, "to", to);
        String where = " from FollowUpCheckpoint c where c.windowEnd > :from and c.windowEnd <= :to";
        long missed = count("select count(c)" + where + " and c.status = :s",
                with(params, "s", CheckpointStatus.MISSED));
        long done = count("select count(c)" + where + " and c.status = :s",
                with(params, "s", CheckpointStatus.DONE));
        return missed + done == 0 ? null : (double) missed / (missed + done);
    }

    // ----- shared parts -------------------------------------------------------

    /**
     * Extra JPQL condition on {@code PlacementTask p} that leaves sample orders
     * out for callers who may not see them. The enum is written as a literal
     * because the queries' parameter maps are shared.
     */
    private static String noSample(boolean seeSamples) {
        return seeSamples ? "" : " and (p.orderType is null"
                + " or p.orderType <> com.gsgd.generic_erp.enums.PlacementOrderType.SAMPLE)";
    }

    /** Open placement tasks of the whole purchasing department. */
    private PurchasingDashboard.Placement placement(LocalDateTime now, boolean seeSamples) {
        String noSample = noSample(seeSamples);
        Map<String, Object> base = Map.of("open", PlacementTaskStatus.OPEN);
        long open = count("select count(p) from PlacementTask p where p.status = :open" + noSample, base);
        long overdue = count("select count(p) from PlacementTask p where p.status = :open and p.deadlineAt < :now"
                + noSample, with(base, "now", now));
        long dueSoon = count("select count(p) from PlacementTask p where p.status = :open and p.deadlineAt >= :now"
                + " and p.deadlineAt <= :soon" + noSample, with(with(base, "now", now), "soon", now.plusHours(DUE_SOON_HOURS)));
        return new PurchasingDashboard.Placement(open, overdue, dueSoon);
    }

    /** Overdue open placement tasks, nearest deadline first. */
    private List<PmcDashboard.PlacementRow> overduePlacements(LocalDateTime now, boolean seeSamples) {
        TypedQuery<Object[]> q = em.createQuery("select p.id, p.orderNo, p.deadlineAt from PlacementTask p"
                + " where p.status = :open and p.deadlineAt < :now" + noSample(seeSamples)
                + " order by p.deadlineAt, p.id", Object[].class);
        q.setParameter("open", PlacementTaskStatus.OPEN);
        q.setParameter("now", now);
        return q.setMaxResults(LIST_SIZE).getResultList().stream()
                .map(r -> new PmcDashboard.PlacementRow((Long) r[0], (String) r[1], (LocalDateTime) r[2]))
                .toList();
    }

    private List<PmcDashboard.ExceptionRow> urgentExceptions() {
        TypedQuery<Object[]> q = em.createQuery("""
                select e.id, e.exceptionNo, e.poNo, coalesce(e.supplierName, e.supplierCode), e.category,
                       e.severity, e.status, e.reportedAt
                from PurchaseException e where e.status in :open and e.severity in :sev
                order by e.severity desc, e.reportedAt desc""", Object[].class);
        q.setParameter("open", EXC_OPEN);
        q.setParameter("sev", List.of(PurchaseExceptionSeverity.HIGH, PurchaseExceptionSeverity.URGENT));
        return q.setMaxResults(LIST_SIZE).getResultList().stream()
                .map(r -> new PmcDashboard.ExceptionRow((Long) r[0], (String) r[1], (String) r[2], (String) r[3],
                        ((Enum<?>) r[4]).name(), ((Enum<?>) r[5]).name(), ((Enum<?>) r[6]).name(),
                        (LocalDateTime) r[7]))
                .toList();
    }

    /** One row per purchaser who has active orders, follow-ups or open exceptions. */
    private List<PurchasingDashboard.PurchaserRow> byPurchaser(LocalDateTime now) {
        LocalDate today = now.toLocalDate();
        Map<Long, long[]> m = new HashMap<>();
        java.util.function.BiConsumer<List<Object[]>, Integer> put = (rs, col) -> {
            for (Object[] r : rs) {
                if (r[0] != null) {
                    m.computeIfAbsent((Long) r[0], k -> new long[4])[col] = (Long) r[1];
                }
            }
        };
        put.accept(rows("select po.purchaserId, count(po) from PurchaseOrder po where po.status in :active"
                + " group by po.purchaserId", Map.of("active", PO_ACTIVE)), 0);
        put.accept(rows("""
                select po.purchaserId, count(c) from FollowUpCheckpoint c, PurchaseOrder po
                where po.id = c.purchaseOrderId and c.status = :open and c.windowStart <= :d and c.windowEnd >= :d
                group by po.purchaserId""", Map.of("open", CheckpointStatus.OPEN, "d", today)), 1);
        put.accept(rows("""
                select po.purchaserId, count(c) from FollowUpCheckpoint c, PurchaseOrder po
                where po.id = c.purchaseOrderId and c.status = :missed and c.windowEnd >= :since
                group by po.purchaserId""", Map.of("missed", CheckpointStatus.MISSED, "since", today.minusDays(7))), 2);
        put.accept(rows("""
                select po.purchaserId, count(e) from PurchaseException e, PurchaseOrder po
                where po.id = e.purchaseOrderId and e.status in :open group by po.purchaserId""",
                Map.of("open", EXC_OPEN)), 3);
        Map<Long, String> names = names(m.keySet());
        return m.entrySet().stream()
                .map(e -> new PurchasingDashboard.PurchaserRow(e.getKey(), names.get(e.getKey()), e.getValue()[0],
                        e.getValue()[1], e.getValue()[2], e.getValue()[3]))
                .sorted(java.util.Comparator.comparingLong(PurchasingDashboard.PurchaserRow::missedLast7Days)
                        .thenComparingLong(PurchasingDashboard.PurchaserRow::followUpsDueToday).reversed()
                        .thenComparing(PurchasingDashboard.PurchaserRow::purchaserId))
                .toList();
    }

    // ----- query helpers ------------------------------------------------------

    private long count(String jpql, Map<String, Object> params) {
        TypedQuery<Long> q = em.createQuery(jpql, Long.class);
        bind(q, params);
        return q.getSingleResult();
    }

    private List<Object[]> rows(String jpql, Map<String, Object> params) {
        TypedQuery<Object[]> q = em.createQuery(jpql, Object[].class);
        bind(q, params);
        return q.getResultList();
    }

    private static void bind(TypedQuery<?> q, Map<String, Object> params) {
        params.forEach(q::setParameter);
    }

    private static Map<String, Object> with(Map<String, Object> base, String key, Object value) {
        Map<String, Object> m = new HashMap<>(base);
        m.put(key, value);
        return m;
    }

    private Map<Long, String> names(Collection<Long> ids) {
        Set<Long> wanted = new LinkedHashSet<>();
        ids.stream().filter(Objects::nonNull).forEach(wanted::add);
        Map<Long, String> out = new HashMap<>();
        if (!wanted.isEmpty()) {
            for (User u : userRepository.findAllById(wanted)) {
                out.put(u.getId(), u.getDisplayName() == null || u.getDisplayName().isBlank() ? u.getUsername()
                        : u.getDisplayName());
            }
        }
        return out;
    }
}
