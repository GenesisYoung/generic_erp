package com.gsgd.generic_erp.service.purchase;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.gsgd.generic_erp.configuration.i18n.I18n;
import com.gsgd.generic_erp.configuration.i18n.LocalizedText;
import com.gsgd.generic_erp.dto.purchase.PlacementTaskView;
import com.gsgd.generic_erp.entity.customer.CustomerOrder;
import com.gsgd.generic_erp.entity.customer.PoCustomerLink;
import com.gsgd.generic_erp.entity.purchase.PlacementTask;
import com.gsgd.generic_erp.enums.NotifactionPriority;
import com.gsgd.generic_erp.enums.NotificationType;
import com.gsgd.generic_erp.enums.PlacementOrderType;
import com.gsgd.generic_erp.enums.PlacementSource;
import com.gsgd.generic_erp.enums.PlacementTaskStatus;
import com.gsgd.generic_erp.pmc.AuditJson;
import com.gsgd.generic_erp.pmc.AuditTaskEntity;
import com.gsgd.generic_erp.pmc.AuditTaskRepository;
import com.gsgd.generic_erp.pmc.AuditTypes;
import com.gsgd.generic_erp.repository.customer.CustomerOrderRepository;
import com.gsgd.generic_erp.repository.customer.PoCustomerLinkRepository;
import com.gsgd.generic_erp.repository.purchase.PlacementTaskRepository;
import com.gsgd.generic_erp.service.notification.NotificationRecipientResolver;
import com.gsgd.generic_erp.service.notification.NotificationRequestedEvent;
import com.gsgd.generic_erp.service.purchase.legacy.LegacyErpProperties;
import com.gsgd.generic_erp.service.purchase.legacy.LegacyPlacementSourceReader;
import com.gsgd.generic_erp.service.purchase.legacy.LegacyPlacementSourceRow;

import lombok.RequiredArgsConstructor;

/**
 * Purchase placement tasks: "place the purchase orders for order X within 2
 * calendar days". Sample orders (order no. YP...) and production orders
 * (P...) are kept apart ({@link PlacementOrderType}).
 * <ol>
 * <li>{@link #syncFromConfirmations()} (trigger {@code CONFIRMATION}, the
 * default since 2026-11-24): reads the purchase applications (采购申请) of
 * sample orders and the purchase plans (采购计划) of production orders from the
 * old ERP. A document that is not confirmed for purchase gets one OPEN task
 * per order it buys for, with a deadline of document date +
 * {@code deadline-days}. When the old ERP marks it confirmed, the task closes
 * ({@code doneSource = CONFIRMED}).</li>
 * <li>{@link #createFromVerifiedAudits()} (trigger {@code ORDER_AUDIT}, the
 * behaviour before 2026-11-24): every order audit round that is
 * VERIFIED gets one row. Result PASS makes an OPEN task with a deadline of
 * verification time + {@code deadline-days}, and tells the purchasing
 * department. Any other result, or a later round of an order that
 * already has a task, is stored as SKIPPED so it is not checked again.</li>
 * <li>{@link #closeLinked()}: an OPEN task closes at the first purchase order
 * that the old ERP links to its customer order (decided 2026-11-20).</li>
 * <li>{@link #remindAndEscalate()}: one "due soon" reminder
 * {@code remind-hours} before the deadline, and one overdue alert, both to
 * the purchasing department.</li>
 * </ol>
 * Tasks are not assigned to a purchaser here (removed 2026-11-30): purchase
 * orders get their purchaser in the old ERP, and the PO sync reads it.
 * <p>
 * Sample-order tasks are seen only by holders of {@value #SAMPLE_PERMISSION}
 * (the purchasing department; decided 2026-12-01): PMC staff see production
 * orders only, on the page and on their dashboard.
 */
@Service
@RequiredArgsConstructor
public class PlacementTaskService {

    private static final Logger log = LoggerFactory.getLogger(PlacementTaskService.class);
    /** The one role of the purchasing department. */
    static final String PURCHASER_ROLE = "purchaser";
    static final String BIZ_TYPE = "PLACEMENT_TASK";
    /**
     * Permission to see sample-order tasks (SAMPLE). Granted to the purchaser
     * role by V16; PMC does not hold it, so PMC never sees sample orders.
     */
    public static final String SAMPLE_PERMISSION = "data.purchaseOrder.sample";
    private static final List<PlacementTaskStatus> OPEN_ONLY = List.of(PlacementTaskStatus.OPEN);
    private static final List<PlacementTaskStatus> OPEN_AND_DONE = List.of(PlacementTaskStatus.OPEN,
            PlacementTaskStatus.DONE);

    private final PlacementTaskRepository taskRepository;
    private final AuditTaskRepository auditTaskRepository;
    private final AuditJson auditJson;
    private final PoCustomerLinkRepository linkRepository;
    private final CustomerOrderRepository customerOrderRepository;
    private final NotificationRecipientResolver recipientResolver;
    private final ApplicationEventPublisher events;
    private final Clock clock;
    /** Present only when the old ERP is connected (erp.legacy.enabled=true). */
    private final ObjectProvider<LegacyPlacementSourceReader> sourceReader;
    private final ObjectProvider<LegacyErpProperties> legacyProperties;

    /** CONFIRMATION (default): old-ERP confirmation status; ORDER_AUDIT: PMC order review PASS. */
    @Value("${erp.purchase.placement.trigger:CONFIRMATION}")
    private String trigger = "CONFIRMATION";

    @Value("${erp.purchase.placement.deadline-days:2}")
    private int deadlineDays = 2;

    @Value("${erp.purchase.placement.remind-hours:12}")
    private int remindHours = 12;

    /**
     * Sample-order tasks (purchase applications, and YTSC-... purchase plans).
     * On by default again since 2026-12-01; only holders of
     * {@value #SAMPLE_PERMISSION} see them. While off, no sample task is
     * created and open ones are closed as SKIPPED.
     */
    @Value("${erp.purchase.placement.sample-tasks-enabled:true}")
    private boolean sampleTasksEnabled = true;

    /** Order-number prefixes of sample orders that the old ERP keeps as purchase plans (YTSC-...). */
    @Value("${erp.purchase.placement.sample-order-prefixes:YTS}")
    private List<String> sampleOrderPrefixes = List.of("YTS");

    /** Thrown for a request the caller may not make or that does not fit the task's state. */
    public static class PlacementException extends RuntimeException {
        private static final long serialVersionUID = 1L;
        private final int status;

        public PlacementException(int status, String localizedMessage) {
            super(localizedMessage);
            this.status = status;
        }

        public int getStatus() {
            return status;
        }
    }

    /**
     * @param closed    tasks closed by a linked purchase order
     * @param confirmed tasks closed because the old ERP confirmed the document
     */
    public record RunResult(int created, int skipped, int closed, int confirmed, int reminded, int overdue) {
    }

    /** One scheduled pass: create, close, remind. */
    @Transactional
    public RunResult runOnce() {
        int[] made = usesConfirmations() ? syncFromConfirmations() : createFromVerifiedAudits();
        made[1] += skipSampleTasks();
        int closed = closeLinked();
        int[] alerts = remindAndEscalate();
        return new RunResult(made[0], made[1], closed, made.length > 2 ? made[2] : 0, alerts[0], alerts[1]);
    }

    /**
     * True when tasks come from old-ERP confirmations: trigger CONFIRMATION
     * and at least one of the two source queries is configured. Otherwise
     * (old ERP not connected, or queries not filled in yet) tasks still come
     * from order audits, so nothing stops while the queries are being set up.
     */
    boolean usesConfirmations() {
        if ("ORDER_AUDIT".equalsIgnoreCase(trigger)) {
            return false;
        }
        LegacyPlacementSourceReader reader = sourceReader.getIfAvailable();
        return reader != null && ((sampleTasksEnabled && reader.supports(PlacementOrderType.SAMPLE))
                || reader.supports(PlacementOrderType.PRODUCTION));
    }

    /** One old-ERP document for one order, after its lines are merged. */
    private record DocKey(String sourceNo, String orderNo) {
    }

    private static final class DocState {
        boolean confirmed = true;
        LocalDateTime date;
        String note;
        String firstPoNo;
    }

    /**
     * Creates tasks for unconfirmed purchase applications (sample orders) and
     * purchase plans (production orders), and closes tasks whose document is
     * now confirmed. A document counts as confirmed only when every line read
     * for that order is confirmed. The section comes from the source: purchase
     * applications are sample orders (their POs are numbered YP...), purchase
     * plans are production orders (POs numbered P...). Returns {created,
     * skipped, confirmed}.
     */
    int[] syncFromConfirmations() {
        LegacyPlacementSourceReader reader = sourceReader.getIfAvailable();
        if (reader == null) {
            return new int[] { 0, 0, 0 };
        }
        LegacyErpProperties.PlacementSourceQueries cfg = Optional.ofNullable(legacyProperties.getIfAvailable())
                .map(LegacyErpProperties::getPlacementSource).orElseGet(LegacyErpProperties.PlacementSourceQueries::new);
        LocalDateTime now = LocalDateTime.now(clock);
        LocalDate since = now.toLocalDate().minusDays(cfg.getLookbackDays());
        int created = 0;
        int skipped = 0;
        int confirmed = 0;
        int reopened = 0;
        Map<PlacementOrderType, PlacementSource> sources = new EnumMap<>(PlacementOrderType.class);
        sources.put(PlacementOrderType.SAMPLE, PlacementSource.PURCHASE_APPLICATION);
        sources.put(PlacementOrderType.PRODUCTION, PlacementSource.PURCHASE_PLAN);
        for (Map.Entry<PlacementOrderType, PlacementSource> section : sources.entrySet()) {
            PlacementOrderType type = section.getKey();
            PlacementSource source = section.getValue();
            if (!reader.supports(type) || (type == PlacementOrderType.SAMPLE && !sampleTasksEnabled)) {
                continue;
            }
            Map<DocKey, DocState> docs = new LinkedHashMap<>();
            for (LegacyPlacementSourceRow r : reader.fetch(type, since, cfg.getBatchLimit())) {
                if (r.orderNo() == null || r.orderNo().isBlank() || r.sourceNo() == null || r.sourceNo().isBlank()) {
                    continue;
                }
                if (typeOf(type, r.orderNo()) == PlacementOrderType.SAMPLE && !sampleTasksEnabled) {
                    continue; // a sample order kept as a purchase plan (YTSC-...)
                }
                DocState d = docs.computeIfAbsent(new DocKey(r.sourceNo(), r.orderNo()), k -> new DocState());
                d.confirmed &= r.confirmed();
                if (r.sourceDate() != null && (d.date == null || r.sourceDate().isBefore(d.date))) {
                    d.date = r.sourceDate();
                }
                if (d.note == null && r.note() != null && !r.note().isBlank()) {
                    d.note = r.note().length() > 200 ? r.note().substring(0, 200) : r.note();
                }
                if (d.firstPoNo == null && r.firstPoNo() != null && !r.firstPoNo().isBlank()) {
                    d.firstPoNo = r.firstPoNo();
                }
            }
            if (docs.isEmpty()) {
                continue;
            }
            Map<DocKey, PlacementTask> existing = new HashMap<>();
            List<String> sourceNos = docs.keySet().stream().map(DocKey::sourceNo).distinct().toList();
            for (int i = 0; i < sourceNos.size(); i += 500) {
                for (PlacementTask t : taskRepository.findBySourceAndSourceNoIn(source,
                        sourceNos.subList(i, Math.min(i + 500, sourceNos.size())))) {
                    existing.put(new DocKey(t.getSourceNo(), t.getOrderNo()), t);
                }
            }
            for (Map.Entry<DocKey, DocState> e : docs.entrySet()) {
                DocKey key = e.getKey();
                DocState d = e.getValue();
                PlacementTask t = existing.get(key);
                PlacementOrderType rowType = typeOf(type, key.orderNo());
                if (t != null) {
                    if (!d.confirmed && t.getStatus() == PlacementTaskStatus.SKIPPED
                            && PlacementTask.SOURCE_SAMPLE_OFF.equals(t.getDoneSource())) {
                        // Closed while sample tasks were off (2026-11-30): open it again.
                        t.setStatus(PlacementTaskStatus.OPEN);
                        t.setOrderType(rowType);
                        t.setDoneAt(null);
                        t.setDoneSource(null);
                        taskRepository.save(t);
                        reopened++;
                        continue;
                    }
                    if (d.confirmed && t.getStatus() == PlacementTaskStatus.OPEN) {
                        t.setStatus(PlacementTaskStatus.DONE);
                        t.setDoneAt(now);
                        t.setDoneSource(PlacementTask.SOURCE_CONFIRMED);
                        t.setDonePoNo(d.firstPoNo);
                        taskRepository.save(t);
                        confirmed++;
                    }
                    continue;
                }
                if (d.confirmed) {
                    continue; // nothing to do, and no row needed
                }
                if (taskRepository.existsOpenAuditTask(key.orderNo())) {
                    skipped++; // the order still has an open task from its order audit
                    continue;
                }
                LocalDateTime start = d.date == null ? now : d.date;
                t = taskRepository.save(PlacementTask.builder()
                        .orderNo(key.orderNo())
                        .orderType(rowType)
                        .source(source)
                        .sourceNo(key.sourceNo())
                        .sourceNote(d.note)
                        .startedAt(start)
                        .deadlineAt(start.plusDays(deadlineDays))
                        .status(PlacementTaskStatus.OPEN)
                        .createdAt(now)
                        .build());
                created++;
                notifyDepartment(NotificationType.PO_PLACEMENT_DUE, NotifactionPriority.NORMAL,
                        LocalizedText.of("placement.notify.unconfirmedTitle", typeText(rowType), t.getOrderNo()),
                        LocalizedText.of("placement.notify.unconfirmedContent", typeText(rowType), t.getOrderNo(),
                                d.note != null ? d.note : LocalizedText.of("placement.source." + source.name()),
                                stamp(t.getDeadlineAt())),
                        t.getId());
            }
        }
        if (reopened > 0) {
            log.info("Reopened {} sample-order placement task(s) closed while sample tasks were off", reopened);
        }
        return new int[] { created, skipped, confirmed };
    }

    /**
     * The section of a task: {@code type} from its source, except that a
     * sample order kept as a purchase plan (order no. YTSC-..., PLANTYPE 1)
     * is a sample order.
     */
    PlacementOrderType typeOf(PlacementOrderType type, String orderNo) {
        return type != PlacementOrderType.SAMPLE && isSampleOrderNo(orderNo) ? PlacementOrderType.SAMPLE : type;
    }

    private static LocalizedText typeText(PlacementOrderType type) {
        return LocalizedText.of("placement.type." + type.name());
    }

    /** Returns {created OPEN, stored SKIPPED}. */
    int[] createFromVerifiedAudits() {
        int created = 0;
        int skipped = 0;
        LocalDateTime now = LocalDateTime.now(clock);
        for (String auditId : taskRepository.findVerifiedAuditIdsWithoutTask()) {
            Optional<AuditTaskEntity> found = auditTaskRepository.findById(auditId);
            if (found.isEmpty()) {
                continue;
            }
            AuditTaskEntity e = found.get();
            AuditTypes.Task doc;
            try {
                doc = auditJson.read(e.document, AuditTypes.Task.class);
            } catch (RuntimeException ex) {
                // An unreadable document will not become readable: store it as SKIPPED once.
                log.warn("Audit task {} has an unreadable document; no placement task", e.id);
                doc = new AuditTypes.Task();
            }
            LocalDateTime verifiedAt = verifiedAt(doc, e).orElse(now);
            boolean pass = "PASS".equals(doc.verificationResult);
            boolean duplicate = pass && taskRepository.existsByOrderNoAndStatusIn(e.orderNumber, OPEN_AND_DONE);
            PlacementOrderType orderType = typeOf(PlacementOrderType.PRODUCTION, e.orderNumber);
            boolean sampleOff = orderType == PlacementOrderType.SAMPLE && !sampleTasksEnabled;
            PlacementTask t = taskRepository.save(PlacementTask.builder()
                    .auditTaskId(e.id)
                    .auditRound(e.round)
                    .orderNo(e.orderNumber)
                    .orderType(orderType)
                    .source(PlacementSource.ORDER_AUDIT)
                    .sourceNo(e.id)
                    .startedAt(verifiedAt)
                    .auditResult(doc.verificationResult)
                    .auditVerifiedAt(verifiedAt)
                    .deadlineAt(verifiedAt.plusDays(deadlineDays))
                    .status(pass && !duplicate && !sampleOff ? PlacementTaskStatus.OPEN : PlacementTaskStatus.SKIPPED)
                    .createdAt(now)
                    .build());
            if (t.getStatus() == PlacementTaskStatus.OPEN) {
                created++;
                notifyDepartment(NotificationType.PO_PLACEMENT_DUE, NotifactionPriority.NORMAL,
                        LocalizedText.of("placement.notify.newTitle", t.getOrderNo()),
                        LocalizedText.of("placement.notify.newContent", t.getOrderNo(), stamp(t.getDeadlineAt())),
                        t.getId());
            } else {
                skipped++;
            }
        }
        return new int[] { created, skipped };
    }

    /**
     * While sample-order tasks are off, closes the OPEN ones as SKIPPED so they
     * leave the page, the dashboards and the reminders: SAMPLE tasks, and
     * tasks whose order number is a sample order's (YTSC-..., a purchase plan
     * with PLANTYPE 1). Returns how many.
     */
    int skipSampleTasks() {
        if (sampleTasksEnabled) {
            return 0;
        }
        List<PlacementTask> open = new ArrayList<>(taskRepository.findByStatusAndOrderType(
                PlacementTaskStatus.OPEN, PlacementOrderType.SAMPLE));
        for (PlacementTask t : taskRepository.findByStatus(PlacementTaskStatus.OPEN)) {
            if (t.getOrderType() != PlacementOrderType.SAMPLE && isSampleOrderNo(t.getOrderNo())) {
                open.add(t);
            }
        }
        LocalDateTime now = LocalDateTime.now(clock);
        for (PlacementTask t : open) {
            t.setStatus(PlacementTaskStatus.SKIPPED);
            t.setDoneAt(now);
            t.setDoneSource(PlacementTask.SOURCE_SAMPLE_OFF);
        }
        taskRepository.saveAll(open);
        return open.size();
    }

    private boolean isSampleOrderNo(String orderNo) {
        if (orderNo == null) {
            return false;
        }
        String no = orderNo.strip().toUpperCase(java.util.Locale.ROOT);
        return sampleOrderPrefixes.stream().map(String::strip).filter(s -> !s.isEmpty())
                .anyMatch(s -> no.startsWith(s.toUpperCase(java.util.Locale.ROOT)));
    }

    /** Closes OPEN tasks whose customer order has a linked purchase order. */
    int closeLinked() {
        List<PlacementTask> open = taskRepository.findByStatus(PlacementTaskStatus.OPEN);
        if (open.isEmpty()) {
            return 0;
        }
        Map<String, List<PoCustomerLink>> links = linksByOrder(open.stream().map(PlacementTask::getOrderNo).toList());
        LocalDateTime now = LocalDateTime.now(clock);
        int closed = 0;
        for (PlacementTask t : open) {
            List<PoCustomerLink> found = links.getOrDefault(t.getOrderNo(), List.of());
            if (found.isEmpty()) {
                continue;
            }
            PoCustomerLink first = found.stream()
                    .min(Comparator.comparing(PoCustomerLink::getPoDate,
                            Comparator.nullsLast(Comparator.naturalOrder())).thenComparing(PoCustomerLink::getPoNo))
                    .orElseThrow();
            t.setStatus(PlacementTaskStatus.DONE);
            t.setDoneAt(now);
            t.setDoneSource(PlacementTask.SOURCE_LINKED_PO);
            t.setDonePoNo(first.getPoNo());
            closed++;
        }
        taskRepository.saveAll(open);
        return closed;
    }

    /** Returns {reminders sent, overdue alerts sent}. */
    int[] remindAndEscalate() {
        LocalDateTime now = LocalDateTime.now(clock);
        List<PlacementTask> dueSoon = taskRepository.findDueSoonNotReminded(now, now.plusHours(remindHours));
        for (PlacementTask t : dueSoon) {
            t.setRemindedAt(now);
            publish(NotificationType.PO_PLACEMENT_DUE, NotifactionPriority.HIGH,
                    LocalizedText.of("placement.notify.dueTitle", t.getOrderNo()),
                    LocalizedText.of("placement.notify.dueContent", t.getOrderNo(), stamp(t.getDeadlineAt())),
                    t.getId(), department());
        }
        List<PlacementTask> overdue = taskRepository.findOverdueNotNotified(now);
        for (PlacementTask t : overdue) {
            t.setOverdueNotifiedAt(now);
            publish(NotificationType.PO_PLACEMENT_DUE, NotifactionPriority.ERGENT,
                    LocalizedText.of("placement.notify.overdueTitle", t.getOrderNo()),
                    LocalizedText.of("placement.notify.overdueContent", t.getOrderNo(), stamp(t.getDeadlineAt())),
                    t.getId(), department());
        }
        taskRepository.saveAll(dueSoon);
        taskRepository.saveAll(overdue);
        return new int[] { dueSoon.size(), overdue.size() };
    }

    // ----- user actions -------------------------------------------------------

    /**
     * Closes the task with a PO number typed by hand, for when the old ERP link
     * is missing (about 15% of PO lines have none). Allowed for everyone with
     * {@code menu.purchaseOrder.update} (checked by the controller). A
     * sample-order task is "not found" for a caller who may not see samples.
     *
     * @param seeSamples the caller holds {@value #SAMPLE_PERMISSION}
     */
    @Transactional
    public PlacementTaskView completeManually(Long taskId, String poNo, Long userId, boolean seeSamples) {
        PlacementTask t = openTask(taskId, seeSamples);
        String po = poNo == null ? "" : poNo.strip();
        if (po.isEmpty() || po.length() > 50) {
            throw new PlacementException(400, I18n.t("placement.error.poNoRequired"));
        }
        t.setStatus(PlacementTaskStatus.DONE);
        t.setDoneAt(LocalDateTime.now(clock));
        t.setDoneSource(PlacementTask.SOURCE_MANUAL);
        t.setDonePoNo(po);
        t.setDoneBy(userId);
        taskRepository.save(t);
        return views(List.of(t)).get(0);
    }

    // ----- reads --------------------------------------------------------------

    /**
     * Every task of the section, for everyone who can read purchase orders.
     *
     * @param seeSamples the caller holds {@value #SAMPLE_PERMISSION}; without
     *                   it (PMC) only production orders are listed, whatever
     *                   {@code type} asks for
     */
    @Transactional(readOnly = true)
    public Page<PlacementTaskView> list(boolean openOnly, PlacementOrderType type, boolean seeSamples,
            Pageable pageable) {
        List<PlacementTaskStatus> statuses = openOnly ? OPEN_ONLY : OPEN_AND_DONE;
        // OTHER tasks (neither prefix) are listed with the production orders.
        List<PlacementOrderType> types = !showsSamples(seeSamples)
                ? List.of(PlacementOrderType.PRODUCTION, PlacementOrderType.OTHER)
                : type == null ? List.of(PlacementOrderType.values())
                        : type == PlacementOrderType.SAMPLE ? List.of(PlacementOrderType.SAMPLE)
                                : List.of(PlacementOrderType.PRODUCTION, PlacementOrderType.OTHER);
        Page<PlacementTask> page = taskRepository.findByStatusInAndOrderTypeIn(statuses, types, pageable);
        List<PlacementTaskView> views = views(page.getContent());
        return page.map(t -> views.get(page.getContent().indexOf(t)));
    }

    /**
     * Open tasks per section (SAMPLE, PRODUCTION; OTHER counts as PRODUCTION).
     * SAMPLE is left out when the caller may not see sample orders, which also
     * tells the page not to show the sample-order tab.
     */
    @Transactional(readOnly = true)
    public Map<PlacementOrderType, Long> openCounts(boolean seeSamples) {
        boolean samples = showsSamples(seeSamples);
        Map<PlacementOrderType, Long> out = new EnumMap<>(PlacementOrderType.class);
        out.put(PlacementOrderType.PRODUCTION, 0L);
        if (samples) {
            out.put(PlacementOrderType.SAMPLE, 0L);
        }
        for (Object[] r : taskRepository.countOpenByOrderType()) {
            PlacementOrderType t = r[0] == PlacementOrderType.SAMPLE ? PlacementOrderType.SAMPLE
                    : PlacementOrderType.PRODUCTION;
            if (t == PlacementOrderType.SAMPLE && !samples) {
                continue;
            }
            out.merge(t, (Long) r[1], Long::sum);
        }
        return out;
    }

    /** Sample orders are shown when they are switched on and the caller may see them. */
    private boolean showsSamples(boolean seeSamples) {
        return sampleTasksEnabled && seeSamples;
    }

    List<PlacementTaskView> views(List<PlacementTask> tasks) {
        if (tasks.isEmpty()) {
            return List.of();
        }
        List<String> orderNos = tasks.stream().map(PlacementTask::getOrderNo).distinct().toList();
        Map<String, List<PoCustomerLink>> links = linksByOrder(orderNos);
        Map<String, CustomerOrder> orders = customerOrderRepository.findByOrderNoIn(orderNos).stream()
                .collect(Collectors.toMap(CustomerOrder::getOrderNo, o -> o, (a, b) -> a));
        LocalDateTime now = LocalDateTime.now(clock);
        List<PlacementTaskView> out = new ArrayList<>();
        for (PlacementTask t : tasks) {
            List<PoCustomerLink> l = links.getOrDefault(t.getOrderNo(), List.of());
            CustomerOrder o = orders.get(t.getOrderNo());
            out.add(new PlacementTaskView(t.getId(), t.getOrderNo(),
                    t.getOrderType() == null ? PlacementOrderType.PRODUCTION : t.getOrderType(),
                    t.getSource() == null ? PlacementSource.ORDER_AUDIT : t.getSource(),
                    t.getSource() == null || t.getSource() == PlacementSource.ORDER_AUDIT ? null : t.getSourceNo(),
                    t.getSourceNote(),
                    o == null ? null : o.getCustomerName(),
                    t.getAuditRound(), t.getAuditVerifiedAt(),
                    t.getStartedAt() == null ? t.getAuditVerifiedAt() : t.getStartedAt(), t.getDeadlineAt(),
                    Duration.between(now, t.getDeadlineAt()).toHours(), t.getStatus(), t.getDoneAt(), t.getDoneSource(),
                    t.getDonePoNo(),
                    l.stream().map(PoCustomerLink::getPoNo).distinct().sorted().toList(),
                    (int) l.stream().map(PoCustomerLink::getCustomerLineLegacyId).distinct().count(),
                    o == null ? null : o.getLineCount()));
        }
        return out;
    }

    // ----- helpers ------------------------------------------------------------

    private PlacementTask openTask(Long id, boolean seeSamples) {
        PlacementTask t = taskRepository.findById(id)
                .filter(x -> seeSamples || x.getOrderType() != PlacementOrderType.SAMPLE)
                .orElseThrow(() -> new PlacementException(404, I18n.t("placement.error.notFound")));
        if (t.getStatus() != PlacementTaskStatus.OPEN) {
            throw new PlacementException(409, I18n.t("placement.error.notOpen"));
        }
        return t;
    }

    private Map<String, List<PoCustomerLink>> linksByOrder(List<String> orderNos) {
        return linkRepository.findByCustomerOrderNoIn(orderNos).stream()
                .collect(Collectors.groupingBy(PoCustomerLink::getCustomerOrderNo));
    }

    /** Time of the last PASS/FAIL verification record, in the business zone. */
    private Optional<LocalDateTime> verifiedAt(AuditTypes.Task doc, AuditTaskEntity e) {
        List<AuditTypes.Submission> subs = doc.submissions == null ? List.of() : doc.submissions;
        for (int s = subs.size() - 1; s >= 0; s--) {
            List<AuditTypes.Verification> records = subs.get(s).verificationRecords;
            if (records == null) {
                continue;
            }
            for (int i = records.size() - 1; i >= 0; i--) {
                AuditTypes.Verification v = records.get(i);
                if (v.verifiedAt() != null && v.result() != null && v.result().equals(doc.verificationResult)) {
                    return Optional.of(LocalDateTime.ofInstant(v.verifiedAt(), clock.getZone()));
                }
            }
        }
        if (e.completedAt != null) {
            return Optional.of(LocalDateTime.ofInstant(e.completedAt, clock.getZone()));
        }
        log.warn("Audit task {} is VERIFIED but has no verification time; using now", e.id);
        return Optional.empty();
    }

    /** Every member of the purchasing department (role {@value #PURCHASER_ROLE}). */
    private Set<Long> department() {
        return recipientResolver.usersWithRoles(List.of(PURCHASER_ROLE));
    }

    private void notifyDepartment(NotificationType type, NotifactionPriority priority, LocalizedText title,
            LocalizedText content, Long bizId) {
        publish(type, priority, title, content, bizId, department());
    }

    private void publish(NotificationType type, NotifactionPriority priority, LocalizedText title,
            LocalizedText content, Long bizId, Set<Long> to) {
        if (!to.isEmpty()) {
            events.publishEvent(NotificationRequestedEvent.localized(type, priority, title, content, BIZ_TYPE,
                    bizId, to));
        }
    }

    /** "2026-11-22 14:30": language-neutral, so it can be stored as an argument. */
    private static String stamp(LocalDateTime t) {
        return t.toString().replace('T', ' ').substring(0, 16);
    }
}
