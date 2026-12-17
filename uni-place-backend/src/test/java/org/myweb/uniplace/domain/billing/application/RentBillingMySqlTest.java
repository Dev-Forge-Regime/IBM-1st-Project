package org.myweb.uniplace.domain.billing.application;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.myweb.uniplace.domain.billing.api.dto.request.MonthlyChargeCreateRequest;
import org.myweb.uniplace.domain.billing.domain.entity.MonthlyCharge;
import org.myweb.uniplace.domain.billing.repository.MonthlyChargeRepository;
import org.myweb.uniplace.domain.notification.application.NotificationFactory;
import org.myweb.uniplace.global.exception.BusinessException;
import org.myweb.uniplace.global.exception.ErrorCode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

@DataJpaTest(showSql = false, properties = "billing.notice-cron=-")
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import({BillingOverdueScheduler.class, MonthlyChargeServiceImpl.class, NotificationFactory.class})
@Testcontainers(disabledWithoutDocker = true)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class RentBillingMySqlTest {
    @Container static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4");
    @Autowired JdbcTemplate jdbc;
    @Autowired MonthlyChargeService billing;
    @Autowired MonthlyChargeRepository charges;
    @Autowired BillingOverdueScheduler scheduler;
    @Autowired TransactionTemplate transactions;
    @MockitoBean Clock bookingClock;

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", MYSQL::getJdbcUrl);
        properties.add("spring.datasource.username", MYSQL::getUsername);
        properties.add("spring.datasource.password", MYSQL::getPassword);
    }

    @BeforeEach
    void prepare() {
        when(bookingClock.getZone()).thenReturn(ZoneId.of("Asia/Seoul"));
        when(bookingClock.instant()).thenReturn(Instant.parse("2040-02-28T15:00:00Z"));
        jdbc.update("delete from notification where code like 'BILL_%'");
        jdbc.update("delete from monthly_charge where contract_id=972011");
        jdbc.update("delete from contract where contract_id=972011");
        jdbc.update("""
            insert into contract (contract_id, user_id, room_id, contract_start, contract_end, rent_price,
                 payment_day, contract_st, lessor_nm, lessor_tel, lessor_addr, lessor_rrn)
            select 972011,'user1',room_id,'2040-01-01','2040-12-31',70000,31,'active',
                   'test','000','test','test' from rooms order by room_id limit 1
            """);
    }

    @Test
    void twoManualSubmissionsPreserveOneZeroChargeWithoutReminders() throws Exception {
        var request = new tools.jackson.databind.ObjectMapper().readValue("""
                {"contractId":972011,"billingDt":"2040-02","chargeType":"rent","price":0.00}
                """, MonthlyChargeCreateRequest.class);
        var conflicts = new AtomicInteger();
        concurrent(2, () -> {
            try {
                billing.create(request);
            } catch (BusinessException duplicate) {
                assertThat(duplicate.getErrorCode()).isEqualTo(ErrorCode.BILLING_CHARGE_EXISTS);
                conflicts.incrementAndGet();
            }
        });
        assertThat(conflicts.get()).isOne();
        scheduler.checkOverdueAndNotify();
        assertThat(chargeCount()).isOne();
        assertThat(billing.getByContract("user1", 972011)).hasSize(12);
        var february = charges.findByContractIdOrderByBillingDtDesc(972011).stream()
                .filter(c -> "2040-02".equals(c.getBillingDt())).findFirst().orElseThrow();
        assertThat(february.getPrice()).isZero();
        assertThat(notices(february.getChargeId())).isZero();
    }

    @Test
    void openingTheFirstInvoiceInMultipleTabsCreatesOneChargePerMonth() throws Exception {
        assertThatThrownBy(() -> billing.getByContract("user2", 972011)).isInstanceOf(BusinessException.class);
        assertThat(chargeCount()).isZero();
        concurrent(4, () -> assertThat(billing.getByContract("user1", 972011)).hasSize(12));
        assertThat(chargeCount()).isEqualTo(12);
    }

    @Test
    void theFirstReminderCreatesOnlyTheRelevantInvoiceEvenWithTwoWorkers() throws Exception {
        when(bookingClock.instant()).thenReturn(Instant.parse("2040-02-25T14:59:59Z"));
        scheduler.checkOverdueAndNotify();
        assertThat(chargeCount()).isZero();

        when(bookingClock.instant()).thenReturn(Instant.parse("2040-02-25T15:00:00Z"));
        concurrent(2, scheduler::checkOverdueAndNotify);
        var rows = charges.findByContractIdOrderByBillingDtDesc(972011);
        assertThat(rows).hasSize(1);
        var invoice = rows.getFirst();
        assertThat(invoice.getBillingDt()).isEqualTo("2040-02");
        assertThat(invoice.getPrice()).isEqualByComparingTo("70000");
        assertThat(notices(invoice.getChargeId())).isOne();

        when(bookingClock.instant()).thenReturn(Instant.parse("2040-02-28T15:00:00Z"));
        scheduler.checkOverdueAndNotify();
        assertThat(chargeCount()).isOne();
        assertThat(jdbc.queryForList("select code from notification where target_id=? order by notification_id",
                String.class, invoice.getChargeId())).containsExactly("BILL_REMINDER", "BILL_DUE_TODAY");
        assertThat(billing.getByContract("user1", 972011)).hasSize(12);
        assertThat(chargeCount()).isEqualTo(12);
    }

    @Test
    void approvedLeaseGetsItsFirstReminderAcrossTheYearBoundaryBeforeActivation() {
        jdbc.update("""
            update contract set contract_start='2041-01-01', contract_end='2041-12-31',
                contract_st='approved', payment_day=1 where contract_id=972011
            """);
        when(bookingClock.instant()).thenReturn(Instant.parse("2040-12-28T15:00:00Z"));
        scheduler.checkOverdueAndNotify();
        assertThat(charges.findByContractIdOrderByBillingDtDesc(972011)).singleElement().satisfies(row -> {
            assertThat(row.getBillingDt()).isEqualTo("2041-01");
            assertThat(notices(row.getChargeId())).isOne();
        });
    }

    @Test
    void issuingTheFirstPageDoesNotSkipTheRemainingContracts() {
        jdbc.update("""
            insert into contract (contract_id, user_id, room_id, contract_start, contract_end, rent_price,
                    payment_day, contract_st, lessor_nm, lessor_tel, lessor_addr, lessor_rrn)
            with recursive ids(n) as (select 1 union all select n+1 from ids where n<201)
            select 973000+n, user_id, room_id, contract_start, contract_end, rent_price, payment_day,
                    contract_st, lessor_nm, lessor_tel, lessor_addr, lessor_rrn
            from contract cross join ids where contract_id=972011
            """);
        try {
            scheduler.checkOverdueAndNotify();
            assertThat(jdbc.queryForObject("""
                select count(distinct c.contract_id) from monthly_charge c
                join rent_notice_receipt r on r.charge_id=c.charge_id and r.code='BILL_DUE_TODAY'
                where c.contract_id between 973001 and 973201
                """, Integer.class)).isEqualTo(201);
        } finally {
            jdbc.update("delete from monthly_charge where contract_id between 973001 and 973201");
            jdbc.update("delete from contract where contract_id between 973001 and 973201");
        }
    }

    @Test
    void aDueDayRunCanCatchUpWithoutAVisitOrAnAdvanceReminder() {
        charge(972022, "2040-02", "parking");
        scheduler.checkOverdueAndNotify();
        assertThat(chargeCount()).isEqualTo(2);
        assertThat(jdbc.queryForList("""
            select n.code from notification n join monthly_charge c on c.charge_id=n.target_id
            where c.contract_id=972011 and c.charge_type='rent'
            """, String.class)).containsExactly("BILL_DUE_TODAY");
    }

    @ParameterizedTest
    @ValueSource(strings = {"contract_st='cancelled'", "contract_st='requested'", "contract_st='ended'",
            "contract_start='2040-03-01'", "contract_end='2040-02-28'", "rent_type='stay'",
            "rent_price=0", "payment_day=32", "payment_day=0"})
    void neverIssuesAnIneligibleInvoice(String change) {
        jdbc.update("update contract set " + change + " where contract_id=972011");
        scheduler.checkOverdueAndNotify();
        assertThat(chargeCount()).isZero();
    }

    @Test
    void aVisitAndAReminderRespectTheSameTwelvePaymentDatesAcrossThirteenCalendarMonths() throws Exception {
        jdbc.update("""
            update contract set contract_start='2040-02-15', contract_end='2041-02-14' where contract_id=972011
            """);
        var first = new AtomicBoolean(true);
        concurrent(2, () -> {
            if (first.getAndSet(false)) scheduler.checkOverdueAndNotify();
            else billing.getByContract("user1", 972011);
        });
        var rows = charges.findByContractIdOrderByBillingDtDesc(972011);
        assertThat(rows).hasSize(12);
        assertThat(rows.getFirst().getBillingDt()).isEqualTo("2041-01");
        assertThat(rows.getLast().getBillingDt()).isEqualTo("2040-02");
        assertThat(notices(rows.getLast().getChargeId())).isOne();
    }

    @Test
    void aChangeAfterTheCandidateScanCannotIssueTheOldBillOrReplaceAnAdjustedOne() {
        LocalDate due = LocalDate.of(2040, 2, 29);
        jdbc.update("update contract set payment_day=1 where contract_id=972011");
        transactions.executeWithoutResult(tx -> scheduler.prepareInvoice(972011, due));
        assertThat(chargeCount()).isZero();
        jdbc.update("update contract set payment_day=31 where contract_id=972011");
        charge(972024, "2040-02", "rent");
        jdbc.update("update monthly_charge set charge_st='paid' where charge_id=972024");
        transactions.executeWithoutResult(tx -> scheduler.prepareInvoice(972011, due));
        scheduler.checkOverdueAndNotify();
        assertThat(charges.findByContractIdOrderByBillingDtDesc(972011)).singleElement().satisfies(row -> {
            assertThat(row.getChargeSt()).isEqualTo("paid");
            assertThat(row.getPrice()).isEqualByComparingTo("71000");
            assertThat(notices(row.getChargeId())).isZero();
        });
    }

    @Test
    void aMonthStartingBeforeTheLeaseIsNotBilledWhenItsPaymentDayHasPassed() {
        jdbc.update("""
            update contract set contract_start='2040-02-15', contract_end='2041-02-14', payment_day=1
            where contract_id=972011
            """);
        var rows = billing.getByContract("user1", 972011);
        assertThat(rows).hasSize(12);
        assertThat(rows.getFirst().getBillingDt()).isEqualTo("2041-02");
        assertThat(rows.getLast().getBillingDt()).isEqualTo("2040-03");
    }

    @Test
    void aStayStillShowsTheExplicitChargeWithoutAddingMonthlyRent() {
        jdbc.update("update contract set rent_type='stay' where contract_id=972011");
        charge(972023, "2040-02", "rent");
        scheduler.checkOverdueAndNotify();
        assertThat(notices(972023)).isZero();
        assertThat(billing.getByContract("user1", 972011)).singleElement()
                .satisfies(row -> assertThat(row.getPrice()).isEqualByComparingTo("71000"));
    }

    @Test
    void aReminderFollowsTheSeoulCalendarAndSurvivesDeletionAndReplay() throws Exception {
        charge(972012, "2040-02", "rent");
        when(bookingClock.instant()).thenReturn(Instant.parse("2040-02-25T14:59:59Z"));
        scheduler.checkOverdueAndNotify();
        assertThat(notices(972012)).isZero();
        when(bookingClock.instant()).thenReturn(Instant.parse("2040-02-25T15:00:00Z"));
        concurrent(2, scheduler::checkOverdueAndNotify);
        assertThat(notices(972012)).isOne();
        assertThat(jdbc.queryForObject("select url_path from notification where target_id=972012", String.class))
            .isEqualTo("/me?tab=myroom&sub=rent-payment&contractId=972011&chargeId=972012");
        jdbc.update("delete from notification where target_id=972012");
        scheduler.checkOverdueAndNotify();
        assertThat(notices(972012)).isZero();
        when(bookingClock.instant()).thenReturn(Instant.parse("2040-02-28T15:00:00Z"));
        concurrent(2, scheduler::checkOverdueAndNotify);
        assertThat(state(972012)).isEqualTo("unpaid");
        when(bookingClock.instant()).thenReturn(Instant.parse("2040-02-29T15:00:00Z"));
        concurrent(2, scheduler::checkOverdueAndNotify);
        assertThat(state(972012)).isEqualTo("overdue");
        assertThat(jdbc.queryForList("select code from notification where target_id=972012 order by notification_id",
            String.class)).containsExactly("BILL_DUE_TODAY", "BILL_OVERDUE");
    }

    @Test
    void listAndDetailPreserveAdjustedChargesAndExposeOnlyTheOwnersDueDates() {
        charge(972016, "2040-02", "rent");
        charge(972017, "2040-02", "parking");
        var all = billing.getByContract("user1", 972011);
        assertThat(all).hasSize(13);
        var feb = all.stream().filter(row -> row.getChargeId() == 972016).findFirst().orElseThrow();
        assertThat(feb.getPrice()).isEqualByComparingTo("71000");
        assertThat(feb.getDueDate()).isEqualTo("2040-02-29");
        assertThat(billing.getDetail("user1", 972016).getDueDate()).isEqualTo(feb.getDueDate());
        assertThat(billing.getDetail("user1", 972017).getDueDate()).isNull();
        assertThatThrownBy(() -> billing.getDetail("user2", 972016)).isInstanceOf(BusinessException.class);
        assertThat(charges.findAdminList(972011)).hasSize(13);
        assertThat(charges.findAdminList(null)).anyMatch(row -> row.getCharge().getChargeId() == 972016);
        jdbc.update("update contract set payment_day=32 where contract_id=972011");
        assertThat(billing.getDetail("user1", 972016).getDueDate()).isNull();
        scheduler.checkOverdueAndNotify();
        assertThat(notices(972016)).isZero();
    }

    @Test
    void anApprovalCommittedAfterTheCandidateScanWinsOverTheOverdueCheck() {
        charge(972018, "2040-01", "rent");
        var ids = charges.findNoticeCandidates(972017, "2040-02", MonthlyCharge.RENT_TYPES,
                org.springframework.data.domain.PageRequest.of(0, 10));
        assertThat(ids).contains(972018);
        jdbc.update("update monthly_charge set charge_st='paid' where charge_id=972018");
        transactions.executeWithoutResult(tx -> scheduler.checkCharge(972018, LocalDate.of(2040, 2, 1)));
        assertThat(state(972018)).isEqualTo("paid");
        assertThat(notices(972018)).isZero();
    }

    @Test
    void aRolledBackNoticeCanBeRetriedWithoutLosingTheOverdueTransition() {
        charge(972019, "2040-01", "rent");
        transactions.executeWithoutResult(tx -> {
            scheduler.checkCharge(972019, LocalDate.of(2040, 2, 1));
            tx.setRollbackOnly();
        });
        assertThat(state(972019)).isEqualTo("unpaid");
        assertThat(notices(972019)).isZero();
        scheduler.checkOverdueAndNotify();
        assertThat(state(972019)).isEqualTo("overdue");
        assertThat(notices(972019)).isOne();
    }

    @Test
    void legacyRentCodesKeepTheirAmountsAndDatesAcrossWorkerAndTenantLookups() {
        charge(972025, "2040-02", " MONTHLY_RENT ");
        charge(972026, "2040-03", "charge");
        jdbc.update("update monthly_charge set charge_st='paid' where charge_id=972026");
        scheduler.checkOverdueAndNotify();
        assertThat(chargeCount()).isEqualTo(2);
        assertThat(notices(972025)).isOne();
        assertThat(billing.getByContract("user1", 972011)).hasSize(12);
        assertThat(billing.getDetail("user1", 972025).getDueDate()).isEqualTo(LocalDate.of(2040, 2, 29));
        var paid = billing.getDetail("user1", 972026);
        assertThat(paid.getDueDate()).isEqualTo(LocalDate.of(2040, 3, 31));
        assertThat(paid.getPrice()).isEqualByComparingTo("71000");
        assertThat(paid.getChargeSt()).isEqualTo("paid");
        assertThat(paid.getChargeType()).isEqualTo("charge");
    }

    @Test
    void legacyDuplicateMonthsArePreservedWithoutSendingCollectionNotices() {
        charge(972020, "2040-01", "rent");
        charge(972021, "2040-01", "rent");
        scheduler.checkOverdueAndNotify();
        assertThat(notices(972020) + notices(972021)).isZero();
        assertThat(state(972020)).isEqualTo("unpaid");
        assertThat(state(972021)).isEqualTo("unpaid");
        assertThat(billing.getByContract("user1", 972011)).hasSize(13);
    }

    @Test
    void excludesOtherChargesAndIneligibleContracts() {
        charge(972013, "2040-02", "parking");
        charge(972014, "2040-02", "rent");
        jdbc.update("update monthly_charge set charge_st='paid' where charge_id=972014");
        scheduler.checkOverdueAndNotify();
        assertThat(state(972013)).isEqualTo("unpaid");
        assertThat(state(972014)).isEqualTo("paid");
        assertThat(notices(972013) + notices(972014)).isZero();
        charge(972015, "2040-01", "rent");
        jdbc.update("update contract set contract_st='cancelled' where contract_id=972011");
        scheduler.checkOverdueAndNotify();
        assertThat(state(972015)).isEqualTo("unpaid");
        assertThat(notices(972015)).isZero();
    }

    private void charge(int id, String month, String type) {
        jdbc.update("""
            insert into monthly_charge (charge_id, contract_id, charge_type, billing_dt, price)
            values (?,972011,?,?,71000)
            """, id, type, month);
    }

    private int chargeCount() {
        return jdbc.queryForObject("select count(*) from monthly_charge where contract_id=972011", Integer.class);
    }

    private String state(int id) {
        return jdbc.queryForObject("select charge_st from monthly_charge where charge_id=?", String.class, id);
    }

    private int notices(int id) {
        return jdbc.queryForObject("select count(*) from notification where target_id=? and code like 'BILL_%'", Integer.class, id);
    }

    private static void concurrent(int count, Runnable task) throws Exception {
        try (var pool = Executors.newFixedThreadPool(count)) {
            var start = new CountDownLatch(count);
            var calls = IntStream.range(0, count).mapToObj(i -> pool.submit(() -> {
                start.countDown();
                assertThat(start.await(10, TimeUnit.SECONDS)).isTrue();
                task.run();
                return null;
            })).toList();
            for (var call : calls) call.get(30, TimeUnit.SECONDS);
        }
    }
}
