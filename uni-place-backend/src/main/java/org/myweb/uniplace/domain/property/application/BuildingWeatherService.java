package org.myweb.uniplace.domain.property.application;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

@Service
public class BuildingWeatherService {
    private static final String ENDPOINT = "https://apis.data.go.kr/1360000/VilageFcstInfoService_2.0/getUltraSrtFcst";
    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("yyyyMMdd");
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HHmm");
    private static final int MAX_REQUESTS_PER_ISSUE = 128;
    private final String key;
    private final Clock clock;
    private final HttpClient client;
    private final ObjectMapper json;
    private final Map<Grid, Lookup> forecasts = new HashMap<>();
    private LocalDateTime currentIssue;
    private int requests;

    public record Weather(int temperature, int feelsLike, int humidity, int precipitation, int sky) {}
    private record Grid(int nx, int ny) {}
    private record Lookup(LocalDateTime retryAt, CompletableFuture<Weather> result) {}

    @Autowired
    public BuildingWeatherService(@Value("${KMA_KEY:}") String key, ObjectMapper json) {
        this(key, json, Clock.systemUTC(), HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(2)).followRedirects(HttpClient.Redirect.NEVER).build());
    }

    BuildingWeatherService(String key, ObjectMapper json, Clock clock, HttpClient client) {
        this.key = key.trim();
        this.json = json;
        this.clock = clock;
        this.client = client;
    }

    public Weather forecast(int nx, int ny) {
        if (key.isEmpty()) return null;
        LocalDateTime issue;
        Grid grid = new Grid(nx, ny);
        Lookup lookup;
        boolean load = false;
        synchronized (forecasts) {
            LocalDateTime now = LocalDateTime.ofInstant(clock.instant(), SEOUL);
            // KMA issues an ultra-short forecast at HH:30 and publishes it by HH:45.
            issue = now.minusMinutes(45).truncatedTo(ChronoUnit.HOURS).plusMinutes(30);
            if (!issue.equals(currentIssue)) {
                forecasts.clear();
                currentIssue = issue;
                requests = 0;
            }
            lookup = forecasts.get(grid);
            if (lookup == null || (lookup.result().isDone() && lookup.result().getNow(null) == null
                    && !now.isBefore(lookup.retryAt()))) {
                if (requests >= MAX_REQUESTS_PER_ISSUE) return null;
                requests++;
                lookup = new Lookup(now.plusMinutes(1), new CompletableFuture<>());
                forecasts.put(grid, lookup);
                load = true;
            }
        }
        if (load) {
            Weather result = null;
            try {
                result = fetch(grid, issue);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            } catch (IOException | RuntimeException unavailable) {
                // A transport error can include the full URL with the private service key.
            } finally {
                lookup.result().complete(result);
            }
        }
        return lookup.result().join();
    }

    private Weather fetch(Grid grid, LocalDateTime issue) throws IOException, InterruptedException {
        URI uri = URI.create(ENDPOINT + "?serviceKey=" + URLEncoder.encode(key, StandardCharsets.UTF_8)
                + "&numOfRows=60&pageNo=1&dataType=JSON&base_date=" + DAY.format(issue)
                + "&base_time=" + TIME.format(issue) + "&nx=" + grid.nx() + "&ny=" + grid.ny());
        HttpRequest request = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(4)).GET().build();
        var response = client.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (response.statusCode() != 200) return null;
        JsonNode payload = json.readTree(response.body()).path("response");
        if (!"00".equals(payload.at("/header/resultCode").asString(""))) return null;
        LocalDateTime target = issue.plusMinutes(30);
        Map<String, String> values = new HashMap<>();
        for (JsonNode item : payload.at("/body/items/item")) {
            if (DAY.format(target).equals(item.path("fcstDate").asString(""))
                    && TIME.format(target).equals(item.path("fcstTime").asString(""))) {
                values.put(item.path("category").asString(""), item.path("fcstValue").asString(""));
            }
        }
        if (!values.keySet().containsAll(Set.of("T1H", "WSD", "REH", "PTY", "SKY"))) return null;
        double temperature = Double.parseDouble(values.get("T1H"));
        double windKmh = Double.parseDouble(values.get("WSD")) * 3.6;
        int humidity = Integer.parseInt(values.get("REH"));
        int precipitation = Integer.parseInt(values.get("PTY"));
        int sky = Integer.parseInt(values.get("SKY"));
        if (!Double.isFinite(temperature) || Math.abs(temperature) > 100 || !Double.isFinite(windKmh)
                || windKmh < 0 || humidity < 0 || humidity > 100 || precipitation < 0 || precipitation > 7
                || (sky != 1 && sky != 3 && sky != 4)) return null;
        double feels = temperature;
        if (temperature <= 10 && windKmh >= 4.8) {
            feels = 13.12 + 0.6215 * temperature + (0.3965 * temperature - 11.37) * Math.pow(windKmh, 0.16);
        }
        return new Weather((int) Math.round(temperature), (int) Math.round(feels), humidity, precipitation, sky);
    }
}
