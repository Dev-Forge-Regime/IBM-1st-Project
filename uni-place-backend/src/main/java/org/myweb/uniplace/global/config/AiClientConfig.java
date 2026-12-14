package org.myweb.uniplace.global.config;

import java.io.IOException;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import lombok.extern.slf4j.Slf4j;
import org.myweb.uniplace.domain.ai.application.gateway.AiGatewayProperties;
import org.myweb.uniplace.global.web.RequestIdFilter;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

@Configuration
@EnableConfigurationProperties(AiGatewayProperties.class)
@Slf4j
public class AiClientConfig {

    @Bean
    @Qualifier("aiRestClient")
    public RestClient aiRestClient(AiGatewayProperties properties) {
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(properties.getConnectTimeoutMillis());
        requestFactory.setReadTimeout(properties.getReadTimeoutSeconds() * 1000);

        return RestClient.builder()
            .baseUrl(properties.getBaseUrl())
            .requestFactory(requestFactory)
            .requestInterceptor((request, body, execution) -> {
                String requestId = MDC.get(RequestIdFilter.MDC_KEY);
                if (requestId == null) {
                    requestId = RequestIdFilter.newId();
                }
                request.getHeaders().set(RequestIdFilter.HEADER, requestId);
                long started = System.nanoTime();
                try {
                    var response = execution.execute(request, body);
                    log.info("ai_http request_id={} method={} status={} headers_ms={}",
                            requestId, request.getMethod(), response.getStatusCode().value(),
                            TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started));
                    return response;
                } catch (IOException | RuntimeException ex) {
                    log.warn("ai_http request_id={} method={} error_type={} elapsed_ms={}",
                            requestId, request.getMethod(), ex.getClass().getSimpleName(),
                            TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started));
                    throw ex;
                }
            })
            .build();
    }

    @Bean
    @Qualifier("aiRecommendationRestClient")
    public RestClient aiRecommendationRestClient(
        @Qualifier("aiRestClient") RestClient aiRestClient, AiGatewayProperties properties
    ) {
        var requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(properties.getRecommendationConnectTimeoutMillis());
        requestFactory.setReadTimeout(properties.getRecommendationReadTimeoutMillis());
        return aiRestClient.mutate().requestFactory(requestFactory).build();
    }

    @Bean
    @Qualifier("aiInspectionRestClient")
    public RestClient aiInspectionRestClient(
        @Qualifier("aiRestClient") RestClient aiRestClient
    ) {
        // Interrupting a queued inspection cancels the JDK exchange waiting for FastAPI.
        var client = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1) // Uvicorn does not support the h2c upgrade.
                .connectTimeout(Duration.ofSeconds(2)).build();
        var requestFactory = new JdkClientHttpRequestFactory(client);
        requestFactory.setReadTimeout(Duration.ofSeconds(25));
        return aiRestClient.mutate().requestFactory(requestFactory).build();
    }
}
