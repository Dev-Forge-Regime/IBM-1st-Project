package org.myweb.uniplace.domain.property.application;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.myweb.uniplace.domain.property.api.BuildingWeatherController;
import org.springframework.http.HttpStatus;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.time.Instant;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class BuildingWeatherServiceTest {
    private static final String FORECAST = """
            {"response":{"header":{"resultCode":"00","detail":"private-fixture"},"body":{"items":{"item":[
              {"fcstDate":"20261214","fcstTime":"0000","category":"T1H","fcstValue":"37"},
              {"fcstDate":"20261215","fcstTime":"0000","category":"T1H","fcstValue":"-2"},
              {"fcstDate":"20261215","fcstTime":"0000","category":"REH","fcstValue":"50"},
              {"fcstDate":"20261215","fcstTime":"0000","category":"SKY","fcstValue":"4"},
              {"fcstDate":"20261215","fcstTime":"0000","category":"WSD","fcstValue":"3"},
              {"fcstDate":"20261215","fcstTime":"0000","category":"PTY","fcstValue":"7"},
              {"fcstDate":"20261215","fcstTime":"0100","category":"REH","fcstValue":"90"}
            ]}}}}
            """;

    private final Clock clock = mock(Clock.class);
    private final HttpClient client = mock(HttpClient.class);
    private final ObjectMapper json = new ObjectMapper();

    private BuildingWeatherController controller(String key) {
        return new BuildingWeatherController(new BuildingWeatherService(key, json, clock, client));
    }

    @SuppressWarnings("unchecked")
    private HttpResponse<String> reply(String content) {
        HttpResponse<String> result = mock(HttpResponse.class);
        when(result.statusCode()).thenReturn(200);
        when(result.body()).thenReturn(content);
        return result;
    }

    @Test
    void boundsAndUnconfiguredServiceDoNotCallTheProvider() {
        var resource = controller("private-fixture");
        for (int[] grid : new int[][]{{0, 127}, {150, 127}, {60, -1}, {60, 254}}) {
            assertThat(resource.forecast(grid[0], grid[1]).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        }
        assertThat(controller("").forecast(60, 127).getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        verifyNoInteractions(client);
    }

    @Test
    void selectsTheSeoulForecastAcrossMidnightAndOnlyExposesWeatherFields() throws Exception {
        when(clock.instant()).thenReturn(Instant.parse("2026-12-14T15:44:59Z"));
        var first = reply(FORECAST);
        var next = reply(FORECAST.replace("0100", "0200").replace("0000", "0100"));
        when(client.<String>send(any(), any())).thenReturn(first).thenReturn(next);
        var resource = controller("private-fixture+/=");
        var response = resource.forecast(60, 127);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        var payload = response.getBody();
        assertThat(payload.getData()).isEqualTo(new BuildingWeatherService.Weather(-2, -6, 50, 7, 4));
        assertThat(json.writeValueAsString(payload)).doesNotContain("private-fixture", "serviceKey", "fcstDate");
        assertThat(resource.forecast(60, 127).getBody().getData()).isEqualTo(payload.getData());
        when(clock.instant()).thenReturn(Instant.parse("2026-12-14T15:45:00Z"));
        assertThat(resource.forecast(60, 127).getBody().getData()).isEqualTo(payload.getData());
        var requests = ArgumentCaptor.forClass(HttpRequest.class);
        verify(client, times(2)).send(requests.capture(), any());
        assertThat(requests.getAllValues().getFirst().uri().toString())
                .startsWith("https://apis.data.go.kr/1360000/VilageFcstInfoService_2.0/getUltraSrtFcst?")
                .contains("serviceKey=private-fixture%2B%2F%3D", "base_date=20261214&base_time=2330&nx=60&ny=127");
        assertThat(requests.getValue().uri().getQuery()).contains("base_date=20261215&base_time=0030");
    }

    @Test
    void incompleteAndFailedForecastsStayPrivateAndCanRecover() throws Exception {
        when(clock.instant()).thenReturn(Instant.parse("2026-12-14T15:05:00Z"));
        var invalid = reply(FORECAST.replace("T1H", "WSD"));
        var valid = reply(FORECAST);
        when(client.<String>send(any(), any())).thenThrow(new IOException("serviceKey=private-fixture"))
                .thenReturn(invalid).thenReturn(valid);
        var resource = controller("private-fixture");
        assertThat(resource.forecast(60, 127).getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(resource.forecast(60, 127).getBody()).isNull();
        verify(client).send(any(), any());
        when(clock.instant()).thenReturn(Instant.parse("2026-12-14T15:06:00Z"));
        assertThat(resource.forecast(60, 127).getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        when(clock.instant()).thenReturn(Instant.parse("2026-12-14T15:07:00Z"));
        assertThat(resource.forecast(60, 127).getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    @Test
    void limitsDistinctLookupsAndKeepsServingCachedGridsUntilTheNextIssue() throws Exception {
        when(clock.instant()).thenReturn(Instant.parse("2026-12-14T15:05:00Z"));
        var response = reply(FORECAST);
        when(client.<String>send(any(), any())).thenReturn(response);
        var resource = controller("private-fixture");
        for (int ny = 1; ny <= 128; ny++) {
            assertThat(resource.forecast(60, ny).getStatusCode()).isEqualTo(HttpStatus.OK);
        }
        assertThat(resource.forecast(60, 129).getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(resource.forecast(60, 127).getStatusCode()).isEqualTo(HttpStatus.OK);
        verify(client, times(128)).send(any(), any());
    }

    @Test
    void sharesOneLookupAcrossConcurrentRequests() throws Exception {
        when(clock.instant()).thenReturn(Instant.parse("2026-12-14T15:05:00Z"));
        var response = reply(FORECAST);
        var ready = new CountDownLatch(8);
        when(client.<String>send(any(), any())).thenAnswer(call -> {
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            return response;
        });
        var resource = controller("private-fixture");
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var calls = java.util.stream.IntStream.range(0, 8).mapToObj(i -> pool.submit(() -> {
                ready.countDown();
                return resource.forecast(60, 127).getStatusCode();
            })).toList();
            for (var call : calls) assertThat(call.get(7, TimeUnit.SECONDS)).isEqualTo(HttpStatus.OK);
        }
        verify(client).send(any(), any());
    }
}
