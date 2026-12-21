package org.myweb.uniplace.domain.property.api;

import lombok.RequiredArgsConstructor;
import org.myweb.uniplace.domain.property.application.BuildingWeatherService;
import org.myweb.uniplace.domain.property.application.BuildingWeatherService.Weather;
import org.myweb.uniplace.global.response.ApiResponse;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
public class BuildingWeatherController {
    private final BuildingWeatherService weather;

    @GetMapping("/buildings/weather")
    public ResponseEntity<ApiResponse<Weather>> forecast(
            @RequestParam("nx") int nx, @RequestParam("ny") int ny) {
        if (nx < 1 || nx > 149 || ny < 1 || ny > 253) {
            return ResponseEntity.badRequest().build();
        }
        Weather result = weather.forecast(nx, ny);
        if (result == null) return ResponseEntity.noContent().build();
        return ResponseEntity.ok(ApiResponse.ok(result));
    }
}
