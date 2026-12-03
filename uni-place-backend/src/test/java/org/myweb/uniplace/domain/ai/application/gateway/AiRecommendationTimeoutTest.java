package org.myweb.uniplace.domain.ai.application.gateway;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.myweb.uniplace.domain.ai.application.gateway.dto.AiGatewayRequest;
import org.myweb.uniplace.domain.ai.domain.AiIntent;
import org.myweb.uniplace.domain.user.repository.UserRepository;
import org.myweb.uniplace.global.config.AiClientConfig;
import org.myweb.uniplace.global.exception.BusinessException;
import org.myweb.uniplace.global.exception.ErrorCode;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

class AiRecommendationTimeoutTest {
    @Test
    void stopsWaitingForAnUnresponsiveRecommendationWithoutRetrying() throws Exception {
        var config = new AiGatewayProperties();
        config.setReadTimeoutSeconds(10);
        config.setRecommendationReadTimeoutMillis(200);
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var calls = new AtomicInteger();
        var release = new CountDownLatch(1);
        server.createContext(config.getCommonSpaceRecommendPath(), exchange -> {
            try (exchange) {
                calls.incrementAndGet();
                exchange.getRequestBody().readAllBytes();
                release.await(4, TimeUnit.SECONDS);
                exchange.sendResponseHeaders(204, -1);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
            }
        });
        server.start();
        try {
            config.setBaseUrl("http://127.0.0.1:" + server.getAddress().getPort());
            var factory = new AiClientConfig();
            var client = factory.aiRestClient(config);
            var recommendations = factory.aiRecommendationRestClient(client, config);
            var gateway = new AiGatewayImpl(client, recommendations, config, mock(UserRepository.class), "");
            var request = AiGatewayRequest.builder().intent(AiIntent.COMMON_SPACE_RECOMMEND).build();

            long started = System.nanoTime();
            assertThatThrownBy(() -> gateway.execute(request))
                .isInstanceOfSatisfying(BusinessException.class,
                    error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.AI_RECOMMENDATION_UNAVAILABLE));
            assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(2));
            assertThat(calls.get()).isEqualTo(1);
        } finally {
            release.countDown();
            server.stop(0);
        }
    }
}
