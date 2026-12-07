package com.gsgd.generic_erp.service.purchase;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;

import javax.sql.DataSource;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseBuilder;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseType;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean;
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;

import com.gsgd.generic_erp.configuration.security.PermissionChecker;
import com.gsgd.generic_erp.dto.purchase.PurchaseOrderTrackingDetail;
import com.gsgd.generic_erp.dto.purchase.PurchaseOrderTrackingRow;
import com.gsgd.generic_erp.dto.purchase.PurchaseOrderTrackingSummary;
import com.gsgd.generic_erp.entity.auth.User;
import com.gsgd.generic_erp.entity.purchase.FollowUpCheckpoint;
import com.gsgd.generic_erp.entity.purchase.FollowUpRecord;
import com.gsgd.generic_erp.entity.purchase.PurchaseException;
import com.gsgd.generic_erp.entity.purchase.PurchaseOrder;
import com.gsgd.generic_erp.enums.CheckpointStatus;
import com.gsgd.generic_erp.enums.FollowUpStage;
import com.gsgd.generic_erp.enums.MaterialStatus;
import com.gsgd.generic_erp.enums.PurchaseExceptionCategory;
import com.gsgd.generic_erp.enums.PurchaseExceptionSeverity;
import com.gsgd.generic_erp.enums.PurchaseExceptionStatus;
import com.gsgd.generic_erp.enums.PurchaseOrderStatus;
import com.gsgd.generic_erp.repository.auth.UserRepository;
import com.gsgd.generic_erp.repository.purchase.FollowUpCheckpointRepository;
import com.gsgd.generic_erp.repository.purchase.FollowUpRecordRepository;
import com.gsgd.generic_erp.repository.purchase.PurchaseExceptionRepository;
import com.gsgd.generic_erp.repository.purchase.PurchaseOrderRepository;
import com.gsgd.generic_erp.service.purchase.PurchaseOrderTrackingService.LatestFilter;

/**
 * The read-only tracking page's queries against a real (H2) database: every
 * order is visible regardless of purchaser, the newest follow-up wins, the
 * filters and counts agree, and sample orders (YP...) are hidden from callers
 * without the sample permission.
 */
@SpringJUnitConfig(PurchaseOrderTrackingIntegrationTest.Config.class)
class PurchaseOrderTrackingIntegrationTest {

    static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    static final LocalDate TODAY = LocalDate.of(2026, 12, 3);

    @Configuration
    @EnableTransactionManagement
    @EnableJpaRepositories(basePackageClasses = { PurchaseOrderRepository.class, UserRepository.class })
    @Import({ PurchaseOrderTrackingService.class, FollowUpRecordService.class, PurchaseOrderQueryService.class,
            PermissionChecker.class })
    static class Config {
        @Bean
        DataSource dataSource() {
            return new EmbeddedDatabaseBuilder().generateUniqueName(true).setType(EmbeddedDatabaseType.H2).build();
        }

        @Bean
        LocalContainerEntityManagerFactoryBean entityManagerFactory(DataSource ds) {
            var f = new LocalContainerEntityManagerFactoryBean();
            f.setDataSource(ds);
            f.setPackagesToScan("com.gsgd.generic_erp.entity.purchase", "com.gsgd.generic_erp.entity.auth",
                    "com.gsgd.generic_erp.pmc");
            f.setJpaVendorAdapter(new HibernateJpaVendorAdapter());
            f.setJpaPropertyMap(Map.of("hibernate.hbm2ddl.auto", "create-drop"));
            return f;
        }

        @Bean
        PlatformTransactionManager transactionManager(jakarta.persistence.EntityManagerFactory f) {
            return new JpaTransactionManager(f);
        }

        @Bean
        Clock clock() {
            return Clock.fixed(TODAY.atTime(10, 0).atZone(ZONE).toInstant(), ZONE);
        }
    }

    @Autowired
    PurchaseOrderTrackingService tracking;
    @Autowired
    PurchaseOrderRepository orders;
    @Autowired
    FollowUpRecordRepository records;
    @Autowired
    FollowUpCheckpointRepository checkpoints;
    @Autowired
    PurchaseExceptionRepository exceptions;
    @Autowired
    UserRepository users;

    long wang;

    @BeforeEach
    void setUp() {
        exceptions.deleteAll();
        records.deleteAll();
        checkpoints.deleteAll();
        orders.deleteAll();
        users.deleteAll();
        wang = users.save(User.builder().username("wang").displayName("王采购").password("x").build()).getId();
    }

    @Test
    void listsEveryOngoingOrderWithItsNewestFollowUp() {
        PurchaseOrder p1 = order("P2611001", PurchaseOrderStatus.PLACED, LocalDate.of(2026, 11, 1),
                LocalDate.of(2026, 12, 1));
        PurchaseOrder p2 = order("P2611002", PurchaseOrderStatus.PARTIALLY_RECEIVED, LocalDate.of(2026, 11, 5), null);
        order("P2611003", PurchaseOrderStatus.RECEIVED, LocalDate.of(2026, 11, 6), null);
        record(p1, MaterialStatus.ON_TRACK, LocalDateTime.of(2026, 11, 20, 9, 0), "first");
        record(p1, MaterialStatus.DELAYED, LocalDateTime.of(2026, 12, 2, 9, 0), "supplier short of glue");
        checkpoint(p1, CheckpointStatus.MISSED, LocalDate.of(2026, 11, 25));
        checkpoint(p1, CheckpointStatus.OPEN, LocalDate.of(2026, 12, 5));
        checkpoint(p1, CheckpointStatus.OPEN, LocalDate.of(2026, 12, 4));
        exception(p1, PurchaseExceptionStatus.IN_PROGRESS);
        exception(p1, PurchaseExceptionStatus.CLOSED);

        List<PurchaseOrderTrackingRow> rows = tracking.list(true, null, null, false, PageRequest.of(0, 20))
                .getContent();

        assertEquals(List.of("P2611002", "P2611001"), rows.stream().map(PurchaseOrderTrackingRow::poNo).toList());
        PurchaseOrderTrackingRow r1 = rows.get(1);
        assertEquals("王采购", r1.purchaserName());
        assertEquals(MaterialStatus.DELAYED, r1.latest().materialStatus());
        assertEquals("supplier short of glue", r1.latest().note());
        assertEquals("王采购", r1.latest().recordedByName());
        assertEquals(LocalDate.of(2026, 12, 4), r1.nextDueDate());
        assertEquals(1, r1.missedTasks());
        assertEquals(1, r1.openExceptions());
        assertTrue(r1.pastExpectedDate(), "expected 12-01, still waiting on 12-03");
        assertNull(rows.get(0).latest());
        assertFalse(rows.get(0).pastExpectedDate());
        assertEquals(p2.getId(), rows.get(0).id());

        assertEquals(3, tracking.list(false, null, null, false, PageRequest.of(0, 20)).getTotalElements());
    }

    @Test
    void filtersByNewestStatusAndKeywordAndCountsAgree() {
        PurchaseOrder a = order("P2611001", PurchaseOrderStatus.PLACED, LocalDate.of(2026, 11, 1), null);
        PurchaseOrder b = order("P2611002", PurchaseOrderStatus.PLACED, LocalDate.of(2026, 11, 2), null);
        order("P2611003", PurchaseOrderStatus.PLACED, LocalDate.of(2026, 11, 3), null);
        // a was at risk, then back on track: only the newest counts.
        record(a, MaterialStatus.AT_RISK, LocalDateTime.of(2026, 11, 10, 9, 0), null);
        record(a, MaterialStatus.ON_TRACK, LocalDateTime.of(2026, 11, 12, 9, 0), null);
        record(b, MaterialStatus.AT_RISK, LocalDateTime.of(2026, 11, 12, 9, 0), null);

        assertEquals(List.of("P2611002"), nos(tracking.list(true, LatestFilter.AT_RISK, null, false,
                PageRequest.of(0, 20)).getContent()));
        assertEquals(List.of("P2611001"), nos(tracking.list(true, LatestFilter.ON_TRACK, null, false,
                PageRequest.of(0, 20)).getContent()));
        assertEquals(List.of("P2611003"), nos(tracking.list(true, LatestFilter.NONE, null, false,
                PageRequest.of(0, 20)).getContent()));
        assertEquals(List.of("P2611002"), nos(tracking.list(true, null, "supplier p2611002", false,
                PageRequest.of(0, 20)).getContent()));
        assertEquals(0, tracking.list(true, null, "100%", false, PageRequest.of(0, 20)).getTotalElements(),
                "% is plain text, not a wildcard");

        PurchaseOrderTrackingSummary s = tracking.summary(false);
        assertEquals(3, s.ongoing());
        assertEquals(1, s.onTrack());
        assertEquals(1, s.atRisk());
        assertEquals(0, s.delayed());
        assertEquals(1, s.notFollowedUp());
    }

    @Test
    void filtersByPurchaserAndOverdueAndCountsPerPurchaser() {
        order("P2611001", PurchaseOrderStatus.PLACED, LocalDate.of(2026, 11, 1), TODAY.minusDays(3)); // overdue
        order("P2611002", PurchaseOrderStatus.PLACED, LocalDate.of(2026, 11, 2), TODAY.plusDays(3));
        PurchaseOrder nobody = order("P2611003", PurchaseOrderStatus.PLACED, LocalDate.of(2026, 11, 3),
                TODAY.minusDays(1)); // overdue, staff code matches no user
        nobody.setPurchaserId(null);
        orders.save(nobody);
        order("P2611004", PurchaseOrderStatus.RECEIVED, LocalDate.of(2026, 11, 4), TODAY.minusDays(9)); // done

        PageRequest p = PageRequest.of(0, 20);
        assertEquals(List.of("P2611001", "P2611002"), nos(tracking.list(
                new PurchaseOrderTrackingService.Filter(true, null, null, String.valueOf(wang), false), false, p)
                .getContent()));
        assertEquals(List.of("P2611003"), nos(tracking.list(
                new PurchaseOrderTrackingService.Filter(true, null, null, "none", false), false, p).getContent()));
        assertEquals(List.of("P2611001", "P2611003"), nos(tracking.list(
                new PurchaseOrderTrackingService.Filter(false, null, null, null, true), false, p).getContent()),
                "overdue = ongoing and past the expected date, even when ALL orders are asked for");

        PurchaseOrderTrackingSummary s = tracking.summary(false);
        assertEquals(2, s.overdue());
        assertEquals(2, s.byPurchaser().size());
        PurchaseOrderTrackingSummary.PurchaserCount first = s.byPurchaser().get(0);
        assertEquals(wang, first.purchaserId());
        assertEquals("王采购", first.name());
        assertEquals(2, first.ongoing());
        assertEquals(1, first.overdue());
        assertNull(s.byPurchaser().get(1).purchaserId());
        assertEquals(1, s.byPurchaser().get(1).overdue());
    }

    @Test
    void sampleOrdersOnlyForHoldersOfTheSamplePermission() {
        PurchaseOrder sample = order("YP2611001", PurchaseOrderStatus.PLACED, LocalDate.of(2026, 11, 1), null);
        order("P2611002", PurchaseOrderStatus.PLACED, LocalDate.of(2026, 11, 2), null);

        assertEquals(List.of("P2611002"), nos(tracking.list(true, null, null, false, PageRequest.of(0, 20))
                .getContent()));
        assertEquals(1, tracking.summary(false).ongoing());
        assertTrue(tracking.detail(sample.getId(), false).isEmpty());

        assertEquals(List.of("P2611002", "YP2611001"), nos(tracking.list(true, null, null, true,
                PageRequest.of(0, 20)).getContent()));
        assertEquals(2, tracking.summary(true).ongoing());
        assertTrue(tracking.detail(sample.getId(), true).isPresent());
    }

    @Test
    void detailHasRecordsTasksAndOpenExceptionsFirst() {
        PurchaseOrder po = order("P2611001", PurchaseOrderStatus.PLACED, LocalDate.of(2026, 11, 1), null);
        record(po, MaterialStatus.AT_RISK, LocalDateTime.of(2026, 11, 20, 9, 0), "late paint");
        checkpoint(po, CheckpointStatus.OPEN, LocalDate.of(2026, 12, 5));
        exception(po, PurchaseExceptionStatus.CLOSED);
        exception(po, PurchaseExceptionStatus.REPORTED);

        PurchaseOrderTrackingDetail d = tracking.detail(po.getId(), false).orElseThrow();

        assertEquals("王采购", d.purchaserName());
        assertEquals(1, d.followUps().records().size());
        assertEquals("late paint", d.followUps().records().get(0).note());
        assertEquals(1, d.followUps().checkpoints().size());
        assertEquals(List.of(PurchaseExceptionStatus.REPORTED, PurchaseExceptionStatus.CLOSED),
                d.exceptions().stream().map(PurchaseOrderTrackingDetail.ExceptionBrief::status).toList());
        assertTrue(tracking.detail(-1L, true).isEmpty());
    }

    private static List<String> nos(List<PurchaseOrderTrackingRow> rows) {
        return rows.stream().map(PurchaseOrderTrackingRow::poNo).sorted().toList();
    }

    private PurchaseOrder order(String no, PurchaseOrderStatus status, LocalDate orderDate, LocalDate expected) {
        return orders.save(PurchaseOrder.builder()
                .sourceSystem("LEGACY_ERP")
                .externalPoNo(no)
                .supplierName("Supplier " + no)
                .purchaserId(wang)
                .status(status)
                .orderDate(orderDate)
                .expectedDeliveryDate(expected)
                .createdAt(orderDate.atTime(8, 0))
                .build());
    }

    private void record(PurchaseOrder po, MaterialStatus status, LocalDateTime at, String note) {
        records.save(FollowUpRecord.builder()
                .purchaseOrderId(po.getId())
                .recordedBy(wang)
                .materialStatus(status)
                .missingOrderFound(false)
                .note(note)
                .followedUpAt(at)
                .build());
    }

    private void checkpoint(PurchaseOrder po, CheckpointStatus status, LocalDate windowEnd) {
        checkpoints.save(FollowUpCheckpoint.builder()
                .purchaseOrderId(po.getId())
                .stage(FollowUpStage.NOTIFY)
                .seq((int) (checkpoints.count() + 1))
                .windowStart(windowEnd.minusDays(1))
                .windowEnd(windowEnd)
                .status(status)
                .createdAt(LocalDateTime.of(2026, 11, 1, 8, 0))
                .build());
    }

    private void exception(PurchaseOrder po, PurchaseExceptionStatus status) {
        LocalDateTime now = LocalDateTime.of(2026, 11, 28, 9, 0).plusMinutes(exceptions.count());
        exceptions.save(PurchaseException.builder()
                .exceptionNo("EX-" + Instant.now().toEpochMilli() + "-" + exceptions.count())
                .purchaseOrderId(po.getId())
                .poNo(po.getExternalPoNo())
                .reporterId(wang)
                .category(PurchaseExceptionCategory.DELAY)
                .severity(PurchaseExceptionSeverity.NORMAL)
                .description("late")
                .status(status)
                .reportedAt(now)
                .updatedAt(now)
                .build());
    }
}
