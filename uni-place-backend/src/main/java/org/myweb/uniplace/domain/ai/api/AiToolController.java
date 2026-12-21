package org.myweb.uniplace.domain.ai.api;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import lombok.RequiredArgsConstructor;
import org.myweb.uniplace.domain.ai.application.tool.AiToolExecutor;
import org.myweb.uniplace.domain.ai.application.tool.AiToolRequest;
import org.myweb.uniplace.domain.ai.application.tool.AiToolResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.*;

/**
 * AI Tool 실행 컨트롤러 — 내부 서버 간 통신 전용.
 *
 * Python tool_orchestrator → 여기서 DB 조회 → 결과 반환.
 *
 * [보안] 이 엔드포인트는 외부에 노출되면 안 됩니다.
 * SecurityConfig에서 내부 IP 또는 X-Internal-Token으로 보호하세요.
 */
@RestController
@RequestMapping("/v1/ai/tools")
@RequiredArgsConstructor
public class AiToolController {

    private final AiToolExecutor toolExecutor;
    @Value("${ai.internal.token:}")
    private String internalToken;

    @PostMapping("/execute")
    public ResponseEntity<AiToolResponse> execute(
        @RequestHeader(value = "X-Internal-Token", required = false) String callerToken,
        @RequestHeader(value = "X-AI-Actor", required = false) String actor,
        @RequestBody AiToolRequest request
    ) {
        if (!StringUtils.hasText(internalToken)) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).build();
        }
        if (callerToken == null || !MessageDigest.isEqual(
                internalToken.getBytes(StandardCharsets.UTF_8), callerToken.getBytes(StandardCharsets.UTF_8))) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }

        if (("query_my_data".equals(request.getTool()) || "recommend_room_service".equals(request.getTool()))
                && !matchesActor(actor, request.getUserId())) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(AiToolResponse.authRequired());
        }

        AiToolResponse response = toolExecutor.execute(request);

        if (!response.isSuccess() && "AUTH_REQUIRED".equals(response.getError())) {
            return ResponseEntity.status(401).body(response);
        }
        return ResponseEntity.ok(response);
    }

    private boolean matchesActor(String actor, String userId) {
        return StringUtils.hasText(userId)
            && Base64.getUrlEncoder().encodeToString(userId.getBytes(StandardCharsets.UTF_8)).equals(actor);
    }
}
