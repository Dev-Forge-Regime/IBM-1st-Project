package org.myweb.uniplace.domain.billing.api;

import jakarta.persistence.EntityManager;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.myweb.uniplace.global.security.JwtProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
    "storage.type=local", "spring.mail.username=fixture@example.invalid", "spring.mail.password=fixture",
    "billing.notice-cron=-", "contract.status-transition-cron=-", "payment.reconcile.enabled=false",
    "spring.config.import=optional:file:/tmp/uniplace-charge-test-unset.properties"
})
@AutoConfigureMockMvc
@Testcontainers(disabledWithoutDocker = true)
@Transactional
class AdminMonthlyChargeMySqlTest {
    private static final String CHARGES = "/admin/monthly-charges";
    @Container static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4");
    @Autowired JdbcTemplate jdbc;
    @Autowired MockMvc mvc;
    @Autowired JwtProvider jwt;
    @Autowired EntityManager entities;
    private String admin;

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", MYSQL::getJdbcUrl);
        properties.add("spring.datasource.username", MYSQL::getUsername);
        properties.add("spring.datasource.password", MYSQL::getPassword);
    }

    @BeforeEach
    void lease() {
        jdbc.update("""
            insert into users(user_id,user_nm,user_email,user_pwd,user_birth,user_tel,user_role)
            values ('charge-admin','Test','billing@example.invalid','fixture','2000-01-01','01090001268','admin')
            """);
        jdbc.update("""
            insert into contract(contract_id,user_id,room_id,contract_start,contract_end,rent_price,payment_day,
                                 contract_st,lessor_nm,lessor_tel,lessor_addr,lessor_rrn)
            select 975001,'user1',room_id,'2040-02-15','2040-04-14',70000,31,'approved','Test','000','Test','test'
              from rooms order by room_id limit 1
            """);
        admin = token("charge-admin", "admin");
    }

    @Test
    void onlyCurrentAdministratorsCanViewOrRegisterChargesAndManagePayments() throws Exception {
        mvc.perform(get(CHARGES)).andExpect(status().isUnauthorized());
        mvc.perform(post(CHARGES).contentType("application/json").content("{}")).andExpect(status().isUnauthorized());
        for (String denied : List.of(token("user1", "tenant"), token("guest", "guest"),
                token("charge-admin", "tenant"), token("user1", "admin"))) {
            register(denied, "rent", "2040-02", "70000").andExpect(status().isForbidden());
        }
        mvc.perform(get(CHARGES).header("Authorization", admin)).andExpect(status().isOk());
        jdbc.update("update users set user_role='tenant' where user_id='charge-admin'");
        entities.clear();
        for (String path : List.of(CHARGES, CHARGES + "/1", "/admin/payments", "/admin/payments/1",
                "/admin/refunds", "/admin/refunds/1/order-items")) {
            mvc.perform(get(path).header("Authorization", admin)).andExpect(status().isForbidden());
        }
        mvc.perform(post("/admin/refunds/1").header("Authorization", admin)
                .contentType("application/json").content("{}")).andExpect(status().isForbidden());
        register(admin, "rent", "2040-02", "70000").andExpect(status().isForbidden());
        assertThat(count()).isZero();
    }

    @Test
    void acceptsWholeWonAndPreservesAdjustmentsWhenTheTenantFirstVisits() throws Exception {
        mvc.perform(get("/admin/contracts?contractId=975001").header("Authorization", admin))
                .andExpect(jsonPath("$.data.content[0].paymentDay").value(31));
        register(admin, " RENT ", "2040-02", "0")
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.chargeType").value("rent"))
                .andExpect(jsonPath("$.data.price").value(0)).andExpect(jsonPath("$.data.dueDate").value("2040-02-29"));
        register(admin, "rent", "2040-03", "999999999999")
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.price").value(999999999999L));
        register(admin, "manage_fee", "2040-02", "1000")
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.dueDate").isEmpty());
        mvc.perform(get("/monthly-charges?contractId=975001").header("Authorization", token("user1", "tenant")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.length()").value(3));
        assertThat(count()).isEqualTo(3);
    }

    @Test
    void retryingWithADifferentPriceOrAliasCannotReplaceTheOriginalRent() throws Exception {
        register(admin, "rent", "2040-02", "72000").andExpect(status().isOk());
        for (String type : List.of("rent", " Rent ", "monthly_rent", "charge")) {
            register(admin, type, "2040-02", "0").andExpect(status().isConflict())
                    .andExpect(jsonPath("$.errorCode").value("BILLING_CHARGE_EXISTS"));
        }
        assertThat(jdbc.queryForList("select price from monthly_charge where contract_id=975001", Integer.class))
                .containsExactly(72000);
    }

    @ParameterizedTest
    @ValueSource(strings = {" MONTHLY_RENT ", "Charge", " ReNT "})
    void cannotReissueRentAlreadyPaidUnderAnOlderName(String type) throws Exception {
        jdbc.update("""
            insert into monthly_charge(contract_id,charge_type,billing_dt,price,charge_st)
            values (975001,?,'2040-02',68000,'paid')
            """, type);
        register(admin, "rent", "2040-02", "72000").andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("BILLING_CHARGE_EXISTS"));
        assertThat(count()).isOne();
    }

    @ParameterizedTest
    @ValueSource(strings = {"\"chargeSt\":\"paid\"", "\"chargeSt\":\"overdue\"", "\"paymentId\":555"})
    void cannotRegisterPaymentStateWithAnInvoice(String extra) throws Exception {
        mvc.perform(post(CHARGES).header("Authorization", admin).contentType("application/json").content("""
                {"contractId":975001,"chargeType":"rent","billingDt":"2040-02","price":100,%s}
                """.formatted(extra))).andExpect(status().isBadRequest());
        assertThat(count()).isZero();
    }

    @ParameterizedTest
    @ValueSource(strings = {"-1", "0.5", "9999.99", "1000000000000", "null"})
    void refusesAmountsThatCannotBeStoredExactly(String price) throws Exception {
        register(admin, "rent", "2040-02", price).andExpect(status().isBadRequest());
        assertThat(count()).isZero();
    }

    @ParameterizedTest
    @ValueSource(strings = {"2040-00", "2040-13", "2040-2", "2040-02-01", "0000-02", "2040-01", "2040-04"})
    void refusesInvalidMonthsAndDueDatesOutsideTheLease(String month) throws Exception {
        register(admin, "rent", month, "70000").andExpect(status().isBadRequest());
        assertThat(count()).isZero();
    }

    @ParameterizedTest
    @ValueSource(strings = {"contract_st='requested'", "contract_st='cancelled'", "contract_st='ended'",
            "rent_type='stay'", "payment_day=0", "payment_day=32", "rent_price=0"})
    void rechecksTheLeaseAtRegistration(String change) throws Exception {
        jdbc.update("update contract set " + change + " where contract_id=975001");
        register(admin, "rent", "2040-02", "70000").andExpect(status().isBadRequest());
        assertThat(count()).isZero();
    }

    private ResultActions register(String token, String type, String month, String price) throws Exception {
        return mvc.perform(post(CHARGES).header("Authorization", token).contentType("application/json").content("""
                {"contractId":975001,"chargeType":"%s","billingDt":"%s","price":%s}
                """.formatted(type, month, price)));
    }

    private String token(String id, String role) {
        return "Bearer " + jwt.createAccessToken(id, role);
    }

    private int count() {
        return jdbc.queryForObject("select count(*) from monthly_charge where contract_id=975001", Integer.class);
    }
}
