package org.myweb.uniplace.domain.commerce.application;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;

import static org.assertj.core.api.Assertions.assertThat;

@DataJpaTest(showSql = false)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import(ProductServiceImpl.class)
@Testcontainers(disabledWithoutDocker = true)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class ProductStockMySqlTest {

    @Container
    private static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4");

    @Autowired private JdbcTemplate jdbc;
    @Autowired private ProductService products;
    @Autowired private PlatformTransactionManager transactionManager;

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", MYSQL::getJdbcUrl);
        properties.add("spring.datasource.username", MYSQL::getUsername);
        properties.add("spring.datasource.password", MYSQL::getPassword);
    }

    @Test
    void restorationReadsTheStockAfterAConcurrentPurchaseCommits() throws Exception {
        jdbc.update("""
            insert into product_building_stock (prod_id, building_id, stock)
            values (1, 1, 10) on duplicate key update stock=10
            """);
        var transactions = new TransactionTemplate(transactionManager);
        var restoring = new CountDownLatch(1);
        var restored = new CountDownLatch(1);
        try (var executor = Executors.newSingleThreadExecutor()) {
            var restoration = transactions.execute(status -> {
                products.decreaseBuildingStock(1, 1, 4);
                var pending = executor.submit(() -> transactions.executeWithoutResult(other -> {
                    restoring.countDown();
                    products.restoreBuildingStock(1, 1, 2);
                    restored.countDown();
                }));
                assertThat(await(restoring, 5, TimeUnit.SECONDS)).isTrue();
                assertThat(await(restored, 500, TimeUnit.MILLISECONDS)).isFalse();
                return pending;
            });
            restoration.get(10, TimeUnit.SECONDS);
        }
        assertThat(jdbc.queryForObject("""
            select stock from product_building_stock where prod_id=1 and building_id=1
            """, Integer.class)).isEqualTo(8);
    }

    private static boolean await(CountDownLatch latch, long wait, TimeUnit unit) {
        try {
            return latch.await(wait, unit);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError(e);
        }
    }
}
