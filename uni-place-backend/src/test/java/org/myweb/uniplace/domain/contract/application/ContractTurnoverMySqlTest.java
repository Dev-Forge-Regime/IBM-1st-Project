package org.myweb.uniplace.domain.contract.application;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.myweb.uniplace.domain.contract.api.dto.request.ContractCreateRequest;
import org.myweb.uniplace.domain.contract.api.dto.request.ContractUpdateRequest;
import org.myweb.uniplace.domain.contract.domain.enums.ContractStatus;
import org.myweb.uniplace.domain.contract.repository.ContractRepository;
import org.myweb.uniplace.domain.contract.repository.ResidentRepository;
import org.myweb.uniplace.domain.file.application.FileService;
import org.myweb.uniplace.domain.notification.application.NotificationService;
import org.myweb.uniplace.global.exception.BusinessException;
import org.myweb.uniplace.global.exception.ErrorCode;
import org.myweb.uniplace.global.security.AuthUser;
import org.myweb.uniplace.global.slack.SlackNotificationService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

@DataJpaTest(showSql = false, properties = "contract.status-transition-cron=-")
@Import(ContractServiceImpl.class)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Testcontainers(disabledWithoutDocker = true)
class ContractTurnoverMySqlTest {

    @Container
    static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4");
    private static final LocalDate TODAY = LocalDate.of(2035, 6, 1);
    private static final ZoneId KST = ZoneId.of("Asia/Seoul");
    private static final int ROOM = 712001;

    @Autowired JdbcTemplate jdbc;
    @Autowired ContractRepository contracts;
    @Autowired ResidentRepository residents;
    @Autowired ContractServiceImpl service;
    @MockitoBean FileService files;
    @MockitoBean ContractImageService images;
    @MockitoBean NotificationService notifications;
    @MockitoBean SlackNotificationService slack;
    @MockitoBean Clock clock;

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", MYSQL::getJdbcUrl);
        registry.add("spring.datasource.username", MYSQL::getUsername);
        registry.add("spring.datasource.password", MYSQL::getPassword);
    }

    @BeforeEach
    void setUp() {
        when(clock.withZone(KST)).thenReturn(Clock.fixed(Instant.parse("2035-05-31T15:00:00Z"), KST));
        jdbc.update("""
            INSERT INTO users (user_id, user_nm, user_email, user_pwd, user_birth, user_tel, user_role) VALUES
            ('outgoing', 'old', 'old@example.invalid', 'fixture', '2000-01-01', '000', 'tenant'),
            ('incoming', 'new', 'new@example.invalid', 'fixture', '2000-01-01', '001', 'user')
            """);
        jdbc.update("INSERT INTO building (building_id, building_nm, building_addr) VALUES (711001, 'test', 'test')");
        jdbc.update("""
            INSERT INTO rooms (room_id, building_id, room_no, floor, room_size, rent_price, room_st)
            VALUES (?, 711001, 101, 2, 23, 100, 'contracted')
            """, ROOM);
    }

    @ParameterizedTest
    @ValueSource(strings = {"outgoing", "incoming"})
    void keepsRoomOccupiedOnRenewalOrChangeOfTenant(String nextUser) {
        contract(713001, "outgoing", TODAY.minusYears(1), TODAY.minusDays(1), "active");
        contract(713002, nextUser, TODAY, TODAY.plusYears(1), "approved");

        service.runContractStatusTransition();
        contracts.flush();
        service.runContractStatusTransition();
        contracts.flush();

        assertThat(jdbc.queryForList("SELECT contract_st FROM contract WHERE room_id=? ORDER BY contract_id",
            String.class, ROOM)).containsExactly("ended", "active");
        assertThat(roomStatus()).isEqualTo("contracted");
        assertThat(jdbc.queryForList("SELECT contract_id FROM residents WHERE building_id=711001", Integer.class))
            .containsExactly(713002);
        assertThat(jdbc.queryForList("SELECT user_id FROM users WHERE user_id IN ('outgoing','incoming') AND user_role='tenant'",
            String.class)).containsExactly(nextUser);
        assertThat(contracts.findSpaceBookingContract(nextUser, 711001, TODAY).orElseThrow().getContractId())
            .isEqualTo(713002);
    }

    @Test
    void lastTenantDayIsBookableAndConflictsInBothDirectionsButNextDayCanBeRequested() {
        LocalDate firstDay = TODAY.minusMonths(1);
        contract(713001, "outgoing", firstDay, TODAY, "active");
        service.runContractStatusTransition();
        assertThat(contracts.findSpaceBookingContract("outgoing", 711001, TODAY)).isPresent();
        assertThat(contracts.findSpaceBookingContract("outgoing", 711001, TODAY.plusDays(1))).isEmpty();
        var statuses = List.of(ContractStatus.active);
        assertThat(contracts.existsOverlappedContract(ROOM, firstDay.minusDays(10), firstDay, statuses)).isTrue();
        assertThat(contracts.existsOverlappedContractByUser("outgoing", TODAY, TODAY.plusDays(10), statuses)).isTrue();
        assertThat(contracts.existsOverlappedContractByUser("outgoing", TODAY.plusDays(1), TODAY.plusDays(10), statuses))
            .isFalse();

        var request = requestStartingToday();
        signIn("incoming");
        try {
            assertThatThrownBy(() -> service.createContract(request)).isInstanceOfSatisfying(BusinessException.class,
                ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.CONTRACT_OVERLAP));
            request.setContractStart(TODAY.plusDays(1));
            assertThat(service.createContract(request).getContractStatus()).isEqualTo(ContractStatus.requested);
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void concurrentApplicationsForTheSameDatesCommitExactlyOneContract() throws Exception {
        // The workers need committed fixtures and separate service transactions.
        var start = new CyclicBarrier(2);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var first = pool.submit(() -> applyTogether("incoming", start));
            var second = pool.submit(() -> applyTogether("outgoing", start));
            assertThat(List.of(first.get(30, TimeUnit.SECONDS), second.get(30, TimeUnit.SECONDS)))
                .containsExactlyInAnyOrder("requested", "CONTRACT_OVERLAP");
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM contract WHERE room_id=?", Integer.class, ROOM))
                .isEqualTo(1);
        } finally {
            jdbc.update("DELETE FROM contract WHERE room_id=?", ROOM);
            jdbc.update("DELETE FROM rooms WHERE room_id=?", ROOM);
            jdbc.update("DELETE FROM building WHERE building_id=711001");
            jdbc.update("DELETE FROM users WHERE user_id IN ('outgoing','incoming')");
        }
    }

    private String applyTogether(String userId, CyclicBarrier start) throws Exception {
        signIn(userId);
        try {
            start.await(10, TimeUnit.SECONDS);
            return service.createContract(requestStartingToday()).getContractStatus().name();
        } catch (BusinessException ex) {
            return ex.getErrorCode().name();
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    private ContractCreateRequest requestStartingToday() {
        return ContractCreateRequest.builder().roomId(ROOM).contractStart(TODAY)
            .contractEnd(TODAY.plusMonths(1)).paymentDay(1).lessorAddr("test").lessorNm("test")
            .lessorRrn("test").lessorTel("000").build();
    }

    private void signIn(String userId) {
        var principal = new AuthUser(userId, "user");
        SecurityContextHolder.getContext().setAuthentication(
            new UsernamePasswordAuthenticationToken(principal, null, principal.getAuthorities()));
    }

    @ParameterizedTest
    @ValueSource(strings = {"contracted", "repair", "cleaning", "reserved"})
    void moveOutReleasesOnlyContractedRooms(String status) {
        jdbc.update("UPDATE rooms SET room_st=? WHERE room_id=?", status, ROOM);
        contract(713001, "outgoing", TODAY.minusMonths(1), TODAY.minusDays(1), "active");
        service.runContractStatusTransition();
        contracts.flush();
        assertThat(roomStatus()).isEqualTo(status.equals("contracted") ? "available" : status);
        assertThat(residents.existsByContractIdAndUserId(713001, "outgoing")).isFalse();
    }

    @Test
    void cancellingOneOfTwoLegacyActiveContractsDoesNotVacateAnotherTenantsRoom() {
        contract(713001, "outgoing", TODAY.minusMonths(1), TODAY, "active");
        contract(713002, "incoming", TODAY, TODAY.plusMonths(1), "active");
        service.updateContractForAdmin(713001, ContractUpdateRequest.builder()
            .contractStatus(ContractStatus.cancelled).build());
        contracts.flush();
        assertThat(roomStatus()).isEqualTo("contracted");
        assertThat(residents.existsByContractIdAndUserId(713002, "incoming")).isTrue();
    }

    @Test
    void expiredRequestAndPrematureActivationCannotCreateResidents() {
        contract(713001, "incoming", TODAY.minusMonths(1), TODAY.minusDays(1), "requested");
        contract(713002, "incoming", TODAY.plusDays(1), TODAY.plusMonths(1), "requested");
        assertThatThrownBy(() -> service.updateContractForAdmin(713001,
            ContractUpdateRequest.builder().contractStatus(ContractStatus.approved).build()))
            .isInstanceOfSatisfying(BusinessException.class, ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.BAD_REQUEST));
        assertThatThrownBy(() -> service.updateContractForAdmin(713002,
            ContractUpdateRequest.builder().contractStatus(ContractStatus.active).build()))
            .isInstanceOfSatisfying(BusinessException.class, ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.BAD_REQUEST));
        assertThat(service.updateContractForAdmin(713002, ContractUpdateRequest.builder()
            .contractStatus(ContractStatus.approved).build()).getContractStatus()).isEqualTo(ContractStatus.approved);
        contracts.flush();
        assertThat(jdbc.queryForList("SELECT user_id FROM residents WHERE building_id=711001", String.class)).isEmpty();
    }

    private void contract(int id, String userId, LocalDate start, LocalDate end, String status) {
        jdbc.update("""
            INSERT INTO contract (contract_id, user_id, room_id, contract_start, contract_end, rent_price, payment_day,
                contract_st, lessor_nm, lessor_tel, lessor_addr, lessor_rrn)
            VALUES (?, ?, ?, ?, ?, 100, 1, ?, 'fixture', '000', 'test', 'test')
            """, id, userId, ROOM, start, end, status);
        if (status.equals("active")) {
            jdbc.update("INSERT INTO residents (building_id, contract_id, user_id) VALUES (711001, ?, ?)", id, userId);
        }
    }

    private String roomStatus() {
        return jdbc.queryForObject("SELECT room_st FROM rooms WHERE room_id=?", String.class, ROOM);
    }
}
