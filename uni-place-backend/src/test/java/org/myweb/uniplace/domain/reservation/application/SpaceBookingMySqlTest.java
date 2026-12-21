package org.myweb.uniplace.domain.reservation.application;

import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import java.time.Clock;
import java.time.ZoneId;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.transaction.TestTransaction;
import org.myweb.uniplace.global.exception.GlobalExceptionHandler;
import org.myweb.uniplace.global.response.ApiResponse;
import org.myweb.uniplace.domain.ai.application.gateway.dto.AiGatewayRequest;
import org.myweb.uniplace.domain.ai.application.gateway.dto.AiGatewayResponse;
import org.myweb.uniplace.domain.ai.application.usecase.CommonSpaceRecommendUseCase;
import org.myweb.uniplace.domain.ai.domain.AiIntent;
import org.myweb.uniplace.domain.property.repository.SpaceRepository;
import org.myweb.uniplace.domain.contract.repository.ContractRepository;
import org.hibernate.SessionFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.myweb.uniplace.domain.reservation.repository.SpaceReservationRepository;
import org.myweb.uniplace.domain.file.application.FileService;
import org.myweb.uniplace.domain.notification.application.NotificationService;
import org.myweb.uniplace.domain.notification.domain.enums.TargetType;
import org.myweb.uniplace.domain.reservation.api.dto.request.CreateSpaceReservationRequest;
import org.myweb.uniplace.domain.reservation.api.dto.response.SpaceReservableResponse;
import org.myweb.uniplace.domain.reservation.domain.enums.SpaceReservationStatus;
import org.myweb.uniplace.domain.reservation.domain.policy.ReservationValidator;
import org.myweb.uniplace.domain.reservation.domain.policy.SpaceReservationConflictPolicyImpl;
import org.myweb.uniplace.global.exception.BusinessException;
import org.myweb.uniplace.global.exception.ErrorCode;
import org.myweb.uniplace.global.security.AuthUser;
import org.myweb.uniplace.global.slack.SlackNotificationService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

@DataJpaTest(showSql = false)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import({SpaceSlotAvailability.class, SpaceReservationServiceImpl.class, ReservationValidator.class,
        SpaceReservationConflictPolicyImpl.class})
@Testcontainers(disabledWithoutDocker = true)
class SpaceBookingMySqlTest {
    @Container static final MySQLContainer mysql = new MySQLContainer("mysql:8.4");
    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", mysql::getJdbcUrl);
        r.add("spring.datasource.username", mysql::getUsername);
        r.add("spring.datasource.password", mysql::getPassword);
    }

    @Autowired SpaceReservationService reservations;
    @Autowired JdbcTemplate jdbc;
    @Autowired SpaceRepository spaceRepository;
    @Autowired ContractRepository contracts;
    @Autowired SpaceSlotAvailability availability;
    @Autowired EntityManager entityManager;
    @Autowired EntityManagerFactory entityManagerFactory;
    @Autowired SpaceReservationRepository bookings;
    @MockitoBean FileService files;
    @MockitoBean NotificationService notifications;
    @MockitoBean SlackNotificationService slack;

    private static final AuthUser TENANT = new AuthUser("booking-test", "tenant");
    private final LocalDateTime start = LocalDate.now().plusDays(7).atTime(10, 0);
    private int building, space, room;

    @BeforeEach void setUp() {
        int[] ids = jdbc.queryForObject("""
                SELECT c.building_id, c.space_id, r.room_id FROM common_space c
                JOIN rooms r ON r.building_id=c.building_id
                JOIN building b ON b.building_id=c.building_id
                WHERE b.delete_yn='N' AND c.space_capacity >= 1
                ORDER BY c.space_id, r.room_id LIMIT 1
                """, (rs, n) -> new int[]{rs.getInt(1), rs.getInt(2), rs.getInt(3)});
        building = ids[0]; space = ids[1]; room = ids[2];
        jdbc.update("""
                INSERT INTO users (user_id,user_nm,user_email,user_pwd,user_birth,user_tel,user_role)
                VALUES ('booking-test','Test','booking@example.invalid','unused','2000-01-01','000','tenant')
                """);
    }

    private void addContract() {
        jdbc.update("""
                INSERT INTO contract (user_id,room_id,contract_start,contract_end,rent_price,payment_day,
                        contract_st,lessor_nm,lessor_tel,lessor_addr,lessor_rrn)
                VALUES ('booking-test',?,?,?,100,1,
                        'active','Test','000','Test','test')
                """, room, LocalDate.now().minusDays(1), LocalDate.now().plusYears(1));
    }

    private CreateSpaceReservationRequest request() {
        return CreateSpaceReservationRequest.builder().buildingId(building).spaceId(space)
                .srStartAt(start).srEndAt(start.plusHours(2)).srNoPeople(1).build();
    }

    private List<LocalDateTime> available() {
        return reservations.reservableSpaces(TENANT, building, start.toLocalDate(), Pageable.unpaged()).stream()
                .filter(s -> s.getSpaceId().equals(space)).findFirst().orElseThrow()
                .getAvailableSlots().stream().map(SpaceReservableResponse.TimeSlotResponse::getStartAt).toList();
    }

    @Test void slotDisappearsWhenRequestedAndReturnsWhenCancelled() {
        addContract();
        assertThat(available()).contains(start, start.plusHours(2));
        var booking = reservations.create(TENANT, request());
        assertThat(booking.getSrSt()).isEqualTo(SpaceReservationStatus.requested);
        assertThat(available()).doesNotContain(start).contains(start.plusHours(2));
        reservations.cancel(TENANT, booking.getReservationId());
        assertThat(available()).contains(start);
    }

    @Test void timetableUsesOnlyTheRequestedSpaceFieldsAndKeepsLiteralNameFilters() {
        addContract();
        for (int i = 0; i < 51; i++) {
            jdbc.update("""
                    INSERT INTO common_space (space_id,space_nm,building_id,space_capacity,space_floor)
                    VALUES (?,?,?, ?,1)
                    """, 81000 + i, i == 50 ? "Study_50%" : "StudyX500", building, i == 50 ? null : 6);
        }
        var day = start.toLocalDate();
        var stats = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        boolean enabled = stats.isStatisticsEnabled();
        stats.setStatisticsEnabled(true);
        try {
            for (int size : List.of(5, 50)) {
                entityManager.clear();
                long before = stats.getPrepareStatementCount();
                var page = reservations.reservableSpaces(TENANT, building, day, "   ",
                        PageRequest.of(0, size, Sort.Direction.DESC, "spaceId"));
                long statements = stats.getPrepareStatementCount() - before;
                assertThat(statements).isLessThanOrEqualTo(5L);
                assertThat(page.getContent()).hasSize(size);
                assertThat(page.getTotalElements()).isGreaterThan(50L);
                var first = page.getContent().getFirst();
                assertThat(first.getSpaceId()).isEqualTo(81050);
                assertThat(first.getBuildingId()).isEqualTo(building);
                assertThat(first.getSpaceCapacity()).isNull();
                assertThat(first.getAvailableSlots()).hasSize(6);
            }
        } finally {
            stats.setStatisticsEnabled(enabled);
        }
        var filtered = reservations.reservableSpaces(TENANT, building, day, "  stUDy_50%  ", Pageable.unpaged());
        assertThat(filtered.getContent()).extracting(SpaceReservableResponse::getSpaceId).containsExactly(81050);
        assertThat(reservations.reservableSpace(TENANT, building, 81050, day))
                .usingRecursiveComparison().isEqualTo(filtered.getContent().getFirst());
        verifyNoInteractions(files);
    }

    @Test void requestLookupReadsAStoredBookingWithoutRecreatingIt() {
        String key = "e".repeat(32);
        int reservationId = 987603;
        var other = new AuthUser("booking-lookup-other", "tenant");
        jdbc.update("""
                INSERT INTO users (user_id,user_nm,user_email,user_pwd,user_birth,user_tel,user_role)
                VALUES (?, 'Other', 'lookup-other@example.invalid', 'unused', '2000-01-01', '001', 'tenant')
                """, other.getUserId());
        jdbc.update("""
                INSERT INTO space_reservations
                    (reservation_id,building_id,space_id,user_id,sr_start_at,sr_end_at,sr_no_people,sr_st)
                VALUES (?, ?, ?, ?, ?, ?, 2, 'confirmed')
                """, reservationId, building, space, TENANT.getUserId(), start, start.plusHours(2));
        jdbc.update("""
                INSERT INTO space_reservation_requests (user_id,idempotency_key,reservation_id) VALUES (?, ?, ?)
                """, TENANT.getUserId(), key, reservationId);

        var existing = reservations.findByRequestKey(TENANT, key);
        assertThat(existing.getReservationId()).isEqualTo(reservationId);
        assertThat(existing.getSrSt()).isEqualTo(SpaceReservationStatus.confirmed);
        assertThat(existing.getSrStartAt()).isEqualTo(start);
        assertThatThrownBy(() -> reservations.findByRequestKey(other, key)).isInstanceOfSatisfying(BusinessException.class,
                error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.SPACE_RESERVATION_NOT_FOUND));
        assertThatThrownBy(() -> reservations.findByRequestKey(TENANT, "invalid")).isInstanceOfSatisfying(BusinessException.class,
                error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.BAD_REQUEST));

        jdbc.update("UPDATE space_reservations SET sr_st = 'cancelled' WHERE reservation_id = ?", reservationId);
        entityManager.clear();
        assertThat(reservations.findByRequestKey(TENANT, key).getSrSt()).isEqualTo(SpaceReservationStatus.cancelled);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM space_reservation_requests WHERE user_id = ?",
                Integer.class, TENANT.getUserId())).isEqualTo(1);
        verifyNoInteractions(notifications, slack);
    }

    @Test void loadsThreeSpacesInOneReservationQueryAndKeepsConflictsIsolated() {
        addContract();
        reservations.create(TENANT, request());
        var spaceIds = jdbc.queryForList("""
                SELECT space_id FROM common_space WHERE building_id=? ORDER BY space_id LIMIT 3
                """, Integer.class, building);
        assertThat(spaceIds).hasSize(3).contains(space);
        int other = spaceIds.stream().filter(id -> id != space).findFirst().orElseThrow();
        // Imported reservations may overlap midnight, even though new reservations use fixed slots.
        jdbc.update("""
                INSERT INTO space_reservations
                    (building_id,space_id,user_id,sr_start_at,sr_end_at,sr_no_people,sr_st)
                VALUES (?,?,'booking-test',?,?,1,'confirmed'), (?,?,'booking-test',?,?,1,'cancelled')
                """, building, other, start.minusDays(1).withHour(23), start.withHour(9),
                building, other, start, start.plusHours(2));

        var stats = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        boolean wasEnabled = stats.isStatisticsEnabled();
        stats.setStatisticsEnabled(true);
        long before = stats.getPrepareStatementCount();
        try {
            var bySpace = availability.forDay(spaceIds, start.toLocalDate());
            assertThat(stats.getPrepareStatementCount() - before).isEqualTo(1);
            assertThat(bySpace).containsOnlyKeys(spaceIds);
            assertThat(bySpace.get(space)).extracting(SpaceReservableResponse.TimeSlotResponse::getStartAt)
                    .doesNotContain(start).contains(start.minusHours(2));
            assertThat(bySpace.get(other)).extracting(SpaceReservableResponse.TimeSlotResponse::getStartAt)
                    .doesNotContain(start.minusHours(2)).contains(start);
        } finally {
            stats.setStatisticsEnabled(wasEnabled);
        }
    }

    @Test void recommendedTimesRemainBookableAfterAnotherReservation() {
        addContract();
        reservations.create(TENANT, request());
        var bookable = available();
        var useCase = new CommonSpaceRecommendUseCase(outgoing -> {
            assertThat(outgoing.getSlots()).doesNotContainKeys("user_reservation_history", "contract_end", "contract_building_nm");
            var items = (List<?>) outgoing.getSlots().get("items");
            assertThat(items).as("recommendation for building %s, has contract %s, space %s", building,
                    !outgoing.getSlots().containsKey("no_active_contract"), space).hasSize(1);
            var candidate = (Map<?, ?>) items.get(0);
            var slots = (List<?>) candidate.get("available_slots");
            assertThat(slots).isNotEmpty();
            for (Object value : slots) {
                var slot = (Map<?, ?>) value;
                var from = LocalDateTime.parse(slot.get("start_at").toString());
                assertThat(bookable).contains(from);
                assertThat(from).isAfter(start);
                assertThat(slot.get("end_at")).isEqualTo(from.plusHours(2).toString());
            }
            return AiGatewayResponse.builder().answer("checked").build();
        }, spaceRepository, contracts, availability);
        var reply = useCase.execute(AiGatewayRequest.builder().intent(AiIntent.COMMON_SPACE_RECOMMEND)
                .userId(TENANT.getUserId()).slots(Map.of("buildingId", building, "spaceId", space,
                        "srStartAt", start.toString(), "srEndAt", start.plusHours(2).toString())).build());
        assertThat(reply.getAnswer()).isEqualTo("checked");
    }

    @Test void recommendsAnEveningSlotBeyondTheFirstTwentySuitableSpaces() {
        addContract();
        int openSpace = 76000;
        var evening = start.withHour(18);
        var spaceIds = IntStream.rangeClosed(openSpace, openSpace + 21).boxed().toList();
        for (int id : spaceIds) {
            jdbc.update("""
                    INSERT INTO common_space (space_id,space_nm,building_id,space_capacity,space_floor)
                    VALUES (?, ?, ?, 500, 1)
                    """, id, "추천 테스트 공간 " + id, building);
            jdbc.update("""
                    INSERT INTO space_reservations
                        (building_id,space_id,user_id,sr_start_at,sr_end_at,sr_no_people,sr_st)
                    VALUES (?, ?, ?, ?, ?, 1, 'confirmed')
                    """, building, id, TENANT.getUserId(), start, start.plusHours(2));
            if (id != openSpace) {
                jdbc.update("""
                        INSERT INTO space_reservations
                            (building_id,space_id,user_id,sr_start_at,sr_end_at,sr_no_people,sr_st)
                        VALUES (?, ?, ?, ?, ?, 1, 'confirmed')
                        """, building, id, TENANT.getUserId(), evening, evening.plusHours(2));
            }
        }
        var inactive = List.of(SpaceReservationStatus.cancelled, SpaceReservationStatus.ended);
        assertThat(bookings.findActiveInDayRange(spaceIds, inactive, start.toLocalDate().atStartOfDay(),
                start.toLocalDate().plusDays(1).atStartOfDay())).hasSize(43);
        assertThat(bookings.findActiveInDayRange(spaceIds, inactive, evening, evening.plusHours(2))).hasSize(21);

        var useCase = new CommonSpaceRecommendUseCase(outgoing -> {
            var items = (List<?>) outgoing.getSlots().get("items");
            assertThat(items).hasSize(1);
            var selected = (Map<?, ?>) items.getFirst();
            assertThat(selected.get("space_id")).isEqualTo(openSpace);
            assertThat(selected.get("available_slots")).isEqualTo(List.of(Map.of(
                    "start_at", evening.toString(), "end_at", evening.plusHours(2).toString())));
            return AiGatewayResponse.builder().answer("checked").build();
        }, spaceRepository, contracts, availability);
        var response = useCase.execute(AiGatewayRequest.builder().intent(AiIntent.COMMON_SPACE_RECOMMEND)
                .userId(TENANT.getUserId()).slots(Map.of("buildingId", building, "srNoPeople", 500,
                    "date", start.toLocalDate().toString(), "usagePattern", "evening")).build());
        assertThat(response.getAnswer()).isEqualTo("checked");
        assertThat(reservations.reservableSpace(TENANT, building, openSpace, start.toLocalDate()).getAvailableSlots())
                .extracting(SpaceReservableResponse.TimeSlotResponse::getStartAt).contains(evening);
    }

    @Test void concurrentRequestsPersistOneBookingAndReleaseTheSlotOnCancellation() throws Exception {
        addContract();
        TestTransaction.flagForCommit();
        TestTransaction.end(); // Independent service transactions must see the fixture.
        var pool = Executors.newFixedThreadPool(2);
        try {
            var startTogether = new CyclicBarrier(2);
            var errors = new GlobalExceptionHandler();
            Callable<String> submit = () -> {
                startTogether.await(10, TimeUnit.SECONDS);
                ResponseEntity<ApiResponse<Void>> rejected;
                try {
                    reservations.create(TENANT, request());
                    return "created";
                } catch (BusinessException e) {
                    rejected = errors.handleBusiness(e);
                } catch (DataIntegrityViolationException e) {
                    rejected = errors.handleDataIntegrityViolation(e);
                }
                assertThat(rejected.getStatusCode().value()).isEqualTo(409);
                return rejected.getBody().getErrorCode();
            };
            var first = pool.submit(submit);
            var second = pool.submit(submit);
            assertThat(List.of(first.get(20, TimeUnit.SECONDS), second.get(20, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder("created", "SPACE_RSV_409");
            var ids = jdbc.queryForList("SELECT reservation_id FROM space_reservations WHERE user_id=?",
                    Integer.class, TENANT.getUserId());
            assertThat(ids).hasSize(1);
            reservations.cancel(TENANT, ids.get(0));
            assertThat(reservations.create(TENANT, request()).getReservationId()).isNotEqualTo(ids.get(0));
        } finally {
            pool.shutdownNow();
            pool.awaitTermination(10, TimeUnit.SECONDS);
            deleteCommittedBookingFixtures();
        }
    }

    @Test void concurrentRetriesShareOneBookingAndNotifications() throws Exception {
        addContract();
        String key = "90253e72c74543d48bdd8a80fa719488";
        TestTransaction.flagForCommit();
        TestTransaction.end();

        var pool = Executors.newFixedThreadPool(2);
        try {
            // A rejected submission rolls back its request row, so the key can still be used.
            assertThatThrownBy(() -> reservations.create(TENANT, requestWithKey(key, start.plusYears(2))))
                    .isInstanceOfSatisfying(BusinessException.class,
                            e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.SPACE_RESERVATION_BUILDING_MISMATCH));
            assertThat(jdbc.queryForObject("""
                    SELECT COUNT(*) FROM space_reservation_requests WHERE user_id=?
                    """, Integer.class, TENANT.getUserId())).isZero();

            var ready = new CyclicBarrier(2);
            Callable<Integer> create = () -> {
                ready.await(10, TimeUnit.SECONDS);
                return reservations.create(TENANT, requestWithKey(key, start)).getReservationId();
            };
            var first = pool.submit(create);
            var retry = pool.submit(create);
            int id = first.get(15, TimeUnit.SECONDS);
            assertThat(retry.get(15, TimeUnit.SECONDS)).isEqualTo(id);
            assertThat(jdbc.queryForList("SELECT reservation_id FROM space_reservations WHERE user_id=?",
                    Integer.class, TENANT.getUserId())).containsExactly(id);
            assertThat(jdbc.queryForObject("""
                    SELECT reservation_id FROM space_reservation_requests WHERE user_id=? AND idempotency_key=?
                    """, Integer.class, TENANT.getUserId(), key)).isEqualTo(id);
            verify(notifications).notifyUser(eq(TENANT.getUserId()), eq("SP_REQ"), anyString(), isNull(),
                    eq(TargetType.space), eq(id), anyString());
            verify(notifications).notifyAdmins(eq("SP_REQ"), anyString(), eq(TENANT.getUserId()),
                    eq(TargetType.space), eq(id), anyString());
            verify(slack).sendSpaceReservationAlert(eq(id), eq(TENANT.getUserId()), anyString(), anyString());

            assertThatThrownBy(() -> reservations.create(TENANT, requestWithKey(key, start.plusHours(2))))
                    .isInstanceOfSatisfying(BusinessException.class,
                            e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.SPACE_RESERVATION_REQUEST_KEY_CONFLICT));
            reservations.cancel(TENANT, id);
            var cancelled = reservations.create(TENANT, requestWithKey(key, start));
            assertThat(cancelled.getReservationId()).isEqualTo(id);
            assertThat(cancelled.getSrSt()).isEqualTo(SpaceReservationStatus.cancelled);
            assertThat(reservations.create(TENANT, requestWithKey("b".repeat(32), start)).getReservationId())
                    .isNotEqualTo(id);
        } finally {
            pool.shutdownNow();
            pool.awaitTermination(10, TimeUnit.SECONDS);
            deleteCommittedBookingFixtures();
        }
    }

    private CreateSpaceReservationRequest requestWithKey(String key, LocalDateTime startsAt) {
        return CreateSpaceReservationRequest.builder().buildingId(building).spaceId(space)
                .srStartAt(startsAt).srEndAt(startsAt.plusHours(2)).srNoPeople(1).idempotencyKey(key).build();
    }

    @Test void overlappingCancellationRetryAndAdminConfirmationSendOnlyCancellationNotices() throws Exception {
        addContract();
        int id = reservations.create(TENANT, request()).getReservationId();
        var adminId = jdbc.queryForObject("""
                SELECT user_id FROM users WHERE user_role='admin' AND user_st='active' AND delete_yn='N'
                ORDER BY user_id LIMIT 1
                """, String.class);
        AuthUser admin = new AuthUser(adminId, "admin");
        TestTransaction.flagForCommit();
        TestTransaction.end();

        var inCancellation = new CountDownLatch(1);
        var mayCommit = new CountDownLatch(1);
        var followupsStarted = new CountDownLatch(2);
        doAnswer(invocation -> {
            inCancellation.countDown();
            assertThat(mayCommit.await(10, TimeUnit.SECONDS)).isTrue();
            return null;
        }).when(notifications).notifyUser(eq(TENANT.getUserId()), eq("SP_CAN"), anyString(), isNull(),
                eq(TargetType.space), eq(id), anyString());

        var pool = Executors.newFixedThreadPool(3);
        try {
            var first = pool.submit(() -> reservations.cancel(TENANT, id));
            assertThat(inCancellation.await(10, TimeUnit.SECONDS)).isTrue();
            var retry = pool.submit(() -> {
                followupsStarted.countDown();
                return reservations.cancel(TENANT, id);
            });
            var confirmation = pool.submit(() -> {
                followupsStarted.countDown();
                assertThatThrownBy(() -> reservations.adminConfirm(admin, id))
                        .isInstanceOfSatisfying(BusinessException.class,
                                e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.SPACE_RESERVATION_CANNOT_CANCEL));
            });
            assertThat(followupsStarted.await(10, TimeUnit.SECONDS)).isTrue();
            assertThatThrownBy(() -> confirmation.get(250, TimeUnit.MILLISECONDS))
                    .isInstanceOf(TimeoutException.class);
            mayCommit.countDown();

            var original = first.get(10, TimeUnit.SECONDS);
            var retried = retry.get(10, TimeUnit.SECONDS);
            confirmation.get(10, TimeUnit.SECONDS);
            assertThat(original.getSrSt()).isEqualTo(SpaceReservationStatus.cancelled);
            assertThat(retried).usingRecursiveComparison().isEqualTo(original);
            assertThat(reservations.cancel(TENANT, id).getSrSt()).isEqualTo(SpaceReservationStatus.cancelled);
            assertThat(jdbc.queryForObject("SELECT sr_st FROM space_reservations WHERE reservation_id=?", String.class, id))
                    .isEqualTo("cancelled");
            assertThat(available()).contains(start);
            verify(notifications).notifyUser(eq(TENANT.getUserId()), eq("SP_CAN"), anyString(), isNull(),
                    eq(TargetType.space), eq(id), anyString());
            verify(notifications).notifyAdmins(eq("SP_CAN"), anyString(), eq(TENANT.getUserId()),
                    eq(TargetType.space), eq(id), anyString());
            verify(notifications, never()).notifyUser(eq(TENANT.getUserId()), eq("SP_CFM"), anyString(), eq(adminId),
                    eq(TargetType.space), eq(id), anyString());
        } finally {
            mayCommit.countDown();
            pool.shutdownNow();
            pool.awaitTermination(10, TimeUnit.SECONDS);
            deleteCommittedBookingFixtures();
        }
    }

    private void deleteCommittedBookingFixtures() {
        jdbc.update("DELETE FROM space_reservations WHERE user_id=?", TENANT.getUserId());
        jdbc.update("DELETE FROM contract WHERE user_id=?", TENANT.getUserId());
        jdbc.update("DELETE FROM users WHERE user_id=?", TENANT.getUserId());
    }

    @Test void databaseRejectsASecondActiveRowEvenWithoutAServicePrecheck() {
        addContract();
        int id = reservations.create(TENANT, request()).getReservationId();
        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO space_reservations
                    (building_id,space_id,user_id,sr_start_at,sr_end_at,sr_no_people,sr_st)
                SELECT building_id,space_id,user_id,sr_start_at,sr_end_at,sr_no_people,'confirmed'
                FROM space_reservations WHERE reservation_id=?
                """, id)).isInstanceOfSatisfying(DataIntegrityViolationException.class, error -> {
                    var response = new GlobalExceptionHandler().handleDataIntegrityViolation(error);
                    assertThat(response.getStatusCode().value()).isEqualTo(409);
                    assertThat(response.getBody().getErrorCode()).isEqualTo("SPACE_RSV_409");
                });
    }

    @Test void slotsCloseAtTheExactStartInSeoul() {
        var zone = ZoneId.of("Asia/Seoul");
        var clock = Clock.fixed(start.atZone(zone).toInstant(), zone);
        var slots = new SpaceSlotAvailability(bookings, clock);
        assertThat(slots.canStillBook(start.plusNanos(1))).isTrue();
        assertThat(slots.canStillBook(start)).isFalse();
        assertThat(slots.canStillBook(start.minusNanos(1))).isFalse();
        assertThat(slots.forDay(List.of(space), start.toLocalDate()).get(space))
                .extracting(SpaceReservableResponse.TimeSlotResponse::getStartAt)
                .doesNotContain(start.minusHours(2), start).contains(start.plusHours(2));
    }

    @ParameterizedTest
    @CsvSource({"user,active,N", "tenant,inactive,N", "tenant,active,Y"})
    void ineligibleAccountsReceiveNeitherAvailabilityNorRecommendations(String role, String status, String deleted) {
        addContract();
        jdbc.update("UPDATE users SET user_role=?, user_st=?, delete_yn=? WHERE user_id=?",
                role, status, deleted, TENANT.getUserId());
        assertThatThrownBy(this::available).isInstanceOfSatisfying(BusinessException.class,
                e -> assertThat(e.getErrorCode().getStatus().value()).isEqualTo(403));
        var recommend = new CommonSpaceRecommendUseCase(outgoing -> {
            assertThat(outgoing.getSlots()).containsEntry("items", List.of()).containsEntry("no_active_contract", true);
            return AiGatewayResponse.builder().build();
        }, spaceRepository, contracts, availability);
        recommend.execute(AiGatewayRequest.builder().intent(AiIntent.COMMON_SPACE_RECOMMEND)
                .userId(TENANT.getUserId()).slots(Map.of("buildingId", building, "srStartAt", start.toString())).build());
    }

    @Test void repeatedRequestIsRejected() {
        addContract();
        reservations.create(TENANT, request());
        assertThatThrownBy(() -> reservations.create(TENANT, request()))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.SPACE_RESERVATION_TIME_CONFLICT));
    }

    @Test void bookingContractUsesTheRequestedBuildingEvenWhenAnotherContractStartedLater() {
        addContract();
        var other = jdbc.queryForMap("""
                SELECT building_id, room_id FROM rooms WHERE building_id <> ? ORDER BY room_id LIMIT 1
                """, building);
        jdbc.update("""
                INSERT INTO contract (user_id, room_id, contract_start, contract_end, rent_price, payment_day,
                        contract_st, lessor_nm, lessor_tel, lessor_addr, lessor_rrn)
                VALUES ('booking-test', ?, ?, ?, 100, 1, 'active', 'Test', '000', 'Test', 'test')
                """, other.get("room_id"), start.toLocalDate(), start.toLocalDate());
        var day = start.toLocalDate();
        var user = TENANT.getUserId();
        int otherBuilding = ((Number) other.get("building_id")).intValue();
        assertThat(contracts.findSpaceBookingContract(user, building, day).orElseThrow()
                .getRoom().getBuilding().getBuildingId()).isEqualTo(building);
        assertThat(contracts.findSpaceBookingContract(user, null, day).orElseThrow()
                .getRoom().getBuilding().getBuildingId()).isEqualTo(otherBuilding);
        assertThat(contracts.findSpaceBookingContract(user, otherBuilding, day.plusDays(1))).isEmpty();
        jdbc.update("UPDATE contract SET contract_st='ended' WHERE user_id=? AND room_id=?",
                user, other.get("room_id"));
        assertThat(contracts.findSpaceBookingContract(user, otherBuilding, day)).isEmpty();
    }

    @Test void tenantNeedsAnActiveContractAtTheBuilding() {
        assertThatThrownBy(() -> reservations.create(TENANT, request()))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.SPACE_RESERVATION_BUILDING_MISMATCH));
    }

    @Test void ownersCanManageExistingBookingsAfterTheirContractEnds() {
        addContract();
        var original = reservations.create(TENANT, request());
        jdbc.update("UPDATE contract SET contract_st='ended' WHERE user_id=?", TENANT.getUserId());

        assertThat(reservations.myReservations(TENANT, null, Pageable.unpaged()).getContent())
                .extracting(booking -> booking.getReservationId()).containsExactly(original.getReservationId());
        assertThatThrownBy(this::available).isInstanceOfSatisfying(BusinessException.class,
                e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.SPACE_RESERVATION_BUILDING_MISMATCH));
        assertThat(reservations.cancel(TENANT, original.getReservationId()).getSrSt())
                .isEqualTo(SpaceReservationStatus.cancelled);
    }

    @Test void inactiveOwnersCannotReadOrCancelTheirBookings() {
        addContract();
        var original = reservations.create(TENANT, request());
        jdbc.update("UPDATE users SET user_st='inactive' WHERE user_id=?", TENANT.getUserId());
        entityManager.clear();

        assertThatThrownBy(() -> reservations.myReservations(TENANT, null, Pageable.unpaged()))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.SPACE_RESERVATION_USER_INACTIVE));
        assertThatThrownBy(() -> reservations.myReservations(TENANT, SpaceReservationStatus.requested, Pageable.unpaged()))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.SPACE_RESERVATION_USER_INACTIVE));
        assertThatThrownBy(() -> reservations.cancel(TENANT, original.getReservationId()))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.SPACE_RESERVATION_USER_INACTIVE));
        assertThat(bookings.findById(original.getReservationId()).orElseThrow().getSrSt())
                .isEqualTo(SpaceReservationStatus.requested);
    }

    @Test void ordinaryAccountCannotRequestATenantAmenity() {
        jdbc.update("UPDATE users SET user_role='user' WHERE user_id='booking-test'");
        assertThatThrownBy(() -> reservations.create(new AuthUser("booking-test", "user"), request()))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.SPACE_RESERVATION_TENANT_ONLY));
    }
}
