package org.myweb.uniplace.domain.contract.application;

import jakarta.persistence.EntityManager;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.myweb.uniplace.domain.ai.application.gateway.dto.AiGatewayRequest;
import org.myweb.uniplace.domain.ai.application.gateway.dto.AiGatewayResponse;
import org.myweb.uniplace.domain.ai.application.usecase.CommonSpaceRecommendUseCase;
import org.myweb.uniplace.domain.ai.domain.AiIntent;
import org.myweb.uniplace.domain.contract.domain.enums.ContractStatus;
import org.myweb.uniplace.domain.contract.repository.ContractRepository;
import org.myweb.uniplace.domain.notification.application.NotificationService;
import org.myweb.uniplace.domain.property.repository.SpaceRepository;
import org.myweb.uniplace.domain.reservation.application.SpaceSlotAvailability;
import org.myweb.uniplace.global.security.JwtProvider;
import org.myweb.uniplace.global.slack.SlackNotificationService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {
        "ai.internal.token=handover-test-key", "storage.type=local",
        "spring.mail.username=handover@example.invalid", "spring.mail.password=fixture",
        "payment.reconcile.enabled=false", "contract.status-transition-cron=-",
        "spring.config.import=optional:file:/tmp/uniplace-handover-test-unset.properties"
})
@AutoConfigureMockMvc
@Testcontainers(disabledWithoutDocker = true)
@Transactional
class ContractHandoverMySqlTest {
    private static final int ROOM = 974001;
    private static final int SPACE = 974002;
    private static final String OLD = "handover-old";
    private static final String NEXT = "handover-next";
    private static final LocalDate FIRST_DAY = LocalDate.of(2031, 1, 1);
    private static final LocalDate LAST_DAY = FIRST_DAY.minusDays(1);
    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private static final byte[] RECEIPT = "synthetic payment summary".getBytes(StandardCharsets.UTF_8);
    private static final String BOOKINGS = "/space-reservations";

    @Container static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4");
    @TempDir static Path uploads;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", MYSQL::getJdbcUrl);
        registry.add("spring.datasource.username", MYSQL::getUsername);
        registry.add("spring.datasource.password", MYSQL::getPassword);
        registry.add("file.upload-path", uploads::toString);
    }

    @Autowired JdbcTemplate db;
    @Autowired EntityManager em;
    @Autowired ContractServiceImpl transitions;
    @Autowired ContractRepository contracts;
    @Autowired SpaceRepository spaces;
    @Autowired SpaceSlotAvailability availability;
    @Autowired JwtProvider jwt;
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @MockitoBean Clock bookingClock;
    @MockitoBean NotificationService notifications;
    @MockitoBean SlackNotificationService slack;
    private int building;

    @BeforeEach
    void prepareRoom() {
        when(bookingClock.getZone()).thenReturn(SEOUL);
        when(bookingClock.instant()).thenReturn(LAST_DAY.atTime(9, 0).atZone(SEOUL).toInstant());
        building = db.queryForObject("SELECT MIN(building_id) FROM building WHERE delete_yn='N'", Integer.class);
        db.update("""
                INSERT INTO users(user_id,user_nm,user_email,user_pwd,user_birth,user_tel,user_role) VALUES
                (?, 'First', 'first@example.invalid', 'fixture', '1991-01-01', '01077881101', 'tenant'),
                (?, 'Next', 'next@example.invalid', 'fixture', '1991-01-02', '01077881102', 'user')
                """, OLD, NEXT);
        db.update("""
                INSERT INTO rooms(room_id,room_no,floor,room_size,building_id,rent_price,room_st)
                VALUES (?,9740,9,32,?,100,'contracted')
                """, ROOM, building);
        db.update("""
                INSERT INTO common_space(space_id,space_nm,building_id,space_capacity,space_floor)
                VALUES (?,'Handover space',?,3,9)
                """, SPACE, building);
        db.update("""
                INSERT INTO contract(user_id,room_id,contract_start,contract_end,rent_price,payment_day,
                                     contract_st,lessor_nm,lessor_tel,lessor_addr,lessor_rrn)
                VALUES (?,?,?,?,100,1,'active','Fixture','000','Fixture','fixture')
                """, OLD, ROOM, LAST_DAY.minusMonths(1), LAST_DAY);
    }

    @Test
    void endDateIsInclusiveForBothContractRequestsAndSpaceBookings() throws Exception {
        var statuses = List.of(ContractStatus.active, ContractStatus.approved, ContractStatus.requested);
        assertThat(contracts.existsOverlappedContract(ROOM, LAST_DAY, FIRST_DAY.plusMonths(1), statuses)).isTrue();
        assertThat(contracts.existsOverlappedContract(ROOM, FIRST_DAY, FIRST_DAY.plusMonths(1), statuses)).isFalse();
        assertThat(contracts.existsOverlappedContractByUser(OLD, LAST_DAY, FIRST_DAY, statuses)).isTrue();
        assertThat(contracts.existsOverlappedContract(ROOM, LAST_DAY.minusMonths(2), LAST_DAY.minusMonths(1), statuses))
                .isTrue();
        var owner = bearer(OLD, "tenant");
        assertRecommended(OLD, LAST_DAY, true);
        assertRecommended(OLD, FIRST_DAY, false);
        reserve(owner, FIRST_DAY, 403);
        reserve(owner, LAST_DAY, 200);
    }

    @ParameterizedTest
    @CsvSource({"contracted,available", "repair,repair", "cleaning,cleaning", "reserved,reserved"})
    void endingTheLastLeaseOnlyReleasesContractedRooms(String before, String after) {
        db.update("UPDATE rooms SET room_st=? WHERE room_id=?", before, ROOM);
        when(bookingClock.instant()).thenReturn(FIRST_DAY.atStartOfDay(SEOUL).toInstant());
        transitions.runContractStatusTransition();
        em.flush();
        assertThat(db.queryForObject("SELECT room_st FROM rooms WHERE room_id=?", String.class, ROOM))
                .isEqualTo(after);
    }

    @Test
    void sameRoomHandoverKeepsTheNewLeaseAndLeavesPaymentsWithThePreviousOwner() throws Exception {
        // A future booking already existed when the original lease was shortened.
        db.update("UPDATE contract SET contract_end=? WHERE user_id=?", FIRST_DAY.plusMonths(1), OLD);
        String oldToken = bearer(OLD, "tenant");
        String previousBooking = reserve(oldToken, FIRST_DAY, 200);
        String link = uploadReceipt();
        db.update("""
                INSERT INTO payment(payment_id,user_id,service_goods_id,target_type,target_id,total_price,
                                    captured_price,provider,merchant_uid,payment_st,paid_at)
                VALUES (974003,?,1,'order',1,10000,10000,'fixture','handover-payment','paid',?)
                """, OLD, LAST_DAY.atTime(8, 0));
        em.flush();
        em.clear();
        db.update("UPDATE contract SET contract_end=? WHERE user_id=?", LAST_DAY, OLD);
        db.update("""
                INSERT INTO contract(user_id,room_id,contract_start,contract_end,rent_price,payment_day,
                                     contract_st,lessor_nm,lessor_tel,lessor_addr,lessor_rrn)
                VALUES (?,?,?,?,100,1,'approved','Fixture','000','Fixture','fixture')
                """, NEXT, ROOM, FIRST_DAY, FIRST_DAY.plusMonths(1));
        var midnight = FIRST_DAY.atStartOfDay(SEOUL).toInstant();
        when(bookingClock.instant()).thenReturn(midnight.minusSeconds(1));
        transitions.runContractStatusTransition();
        assertThat(contracts.findSpaceBookingContract(OLD, building, LAST_DAY)).isPresent();
        assertThat(contracts.findSpaceBookingContract(NEXT, building, FIRST_DAY)).isEmpty();

        when(bookingClock.instant()).thenReturn(midnight);
        transitions.runContractStatusTransition();
        em.flush();
        em.clear();
        assertThat(db.queryForObject("SELECT room_st FROM rooms WHERE room_id=?", String.class, ROOM))
                .isEqualTo("contracted");
        assertThat(db.queryForObject("SELECT user_role FROM users WHERE user_id=?", String.class, OLD)).isEqualTo("user");
        assertThat(contracts.findSpaceBookingContract(NEXT, building, FIRST_DAY)).isPresent();
        assertRecommended(OLD, FIRST_DAY, false);
        reserve(oldToken, FIRST_DAY, 403);

        String nextToken = bearer(NEXT, "tenant");
        String ownerToken = bearer(OLD, "user");
        String cancel = BOOKINGS + "/cancel/" + previousBooking;
        mvc.perform(put(cancel).header("Authorization", nextToken))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.errorCode").value("SPACE_RSV_403"));
        assertSlot(nextToken, false);
        mvc.perform(put(cancel).header("Authorization", ownerToken))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.srSt").value("cancelled"));
        assertSlot(nextToken, true);
        assertRecommended(NEXT, FIRST_DAY, true);
        assertThat(reserve(nextToken, FIRST_DAY, 200)).isNotEqualTo(previousBooking);
        // A delayed retry from the former tenant must not reopen the new tenant's slot.
        mvc.perform(put(cancel).header("Authorization", ownerToken))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.srSt").value("cancelled"));
        assertSlot(nextToken, false);

        mvc.perform(get("/payments/my/974003").header("Authorization", ownerToken))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.paymentId").value(974003));
        mvc.perform(get("/payments/my/974003").header("Authorization", nextToken)).andExpect(status().isForbidden());
        mvc.perform(get(link).header("Authorization", ownerToken))
                .andExpect(status().isOk()).andExpect(content().bytes(RECEIPT));
        mvc.perform(get(link).header("Authorization", nextToken)).andExpect(status().isForbidden());
    }

    private String bearer(String id, String role) {
        return "Bearer " + jwt.createAccessToken(id, role);
    }

    private String uploadReceipt() throws Exception {
        var file = new MockMultipartFile("files", "payment_summary_handover.xlsx",
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", RECEIPT);
        var response = mvc.perform(multipart("/v1/ai/files/upload").file(file)
                        .header("X-Internal-Token", "handover-test-key").param("fileParentType", "AI_DOCUMENT")
                        .param("fileParentId", "0").param("documentOwnerId", OLD))
                .andExpect(status().isOk()).andReturn().getResponse();
        return json.readTree(response.getContentAsString()).at("/data/files/0/downloadUrl").asText();
    }

    private Map<String, Object> slot(LocalDate day) {
        return Map.of("buildingId", building, "spaceId", SPACE, "srStartAt", day.atTime(10, 0).toString(),
                "srEndAt", day.atTime(12, 0).toString(), "srNoPeople", 1);
    }

    private String reserve(String token, LocalDate day, int expected) throws Exception {
        var response = mvc.perform(post(BOOKINGS).header("Authorization", token)
                        .contentType("application/json").content(json.writeValueAsBytes(slot(day))))
                .andExpect(status().is(expected)).andReturn().getResponse();
        return json.readTree(response.getContentAsString()).at("/data/reservationId").asText();
    }

    private void assertSlot(String token, boolean bookable) throws Exception {
        var response = mvc.perform(get(BOOKINGS + "/spaces/" + SPACE).header("Authorization", token)
                        .param("buildingId", String.valueOf(building)).param("date", FIRST_DAY.toString()))
                .andExpect(status().isOk()).andReturn().getResponse();
        var slots = json.readTree(response.getContentAsString()).at("/data/availableSlots");
        assertThat(slots.valueStream().anyMatch(s -> s.get("startAt").asText().startsWith(FIRST_DAY + "T10:00")))
                .isEqualTo(bookable);
    }

    private void assertRecommended(String userId, LocalDate day, boolean allowed) {
        var useCase = new CommonSpaceRecommendUseCase(outgoing -> {
            var items = (List<?>) outgoing.getSlots().get("items");
            if (allowed) {
                assertThat(items).hasSize(1);
                assertThat(((Map<?, ?>) items.getFirst()).get("start_at")).isEqualTo(day.atTime(10, 0).toString());
            } else {
                assertThat(items).isEmpty();
                assertThat(outgoing.getSlots()).containsEntry("no_active_contract", true);
            }
            return AiGatewayResponse.builder().answer("checked").build();
        }, spaces, contracts, availability);
        useCase.execute(AiGatewayRequest.builder().intent(AiIntent.COMMON_SPACE_RECOMMEND)
                .userId(userId).slots(slot(day)).build());
    }
}
