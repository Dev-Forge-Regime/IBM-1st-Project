package org.myweb.uniplace.domain.ai.api;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import org.myweb.uniplace.domain.ai.application.OrderFormNotificationService;
import org.myweb.uniplace.global.exception.BusinessException;
import org.myweb.uniplace.global.exception.ErrorCode;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
@RequestMapping("/v1/ai/order-notifications")
public class OrderFormNotificationController {
    private static final Pattern ACTION_ID = Pattern.compile("[0-9a-f]{64}");
    private static final Pattern REQUEST_ID = Pattern.compile("[0-9a-f]{32}");
    private final OrderFormNotificationService notifications;

    @Value("${ai.internal.token:}")
    private String internalToken;

    @PostMapping
    public ResponseEntity<ReceiptResponse> accept(
            @RequestHeader(value = "X-Internal-Token", required = false) String callerToken,
            @RequestBody OrderNotification request) {
        String expected = internalToken.strip();
        if (expected.isEmpty()) {
            throw new BusinessException(ErrorCode.AI_DOCUMENT_UNAVAILABLE);
        }
        if (callerToken == null || !MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8),
                callerToken.getBytes(StandardCharsets.UTF_8))) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED);
        }
        if (request.actionId() == null || !ACTION_ID.matcher(request.actionId()).matches()
                || request.requestId() == null || !REQUEST_ID.matcher(request.requestId()).matches()
                || request.ownerId() == null || request.ownerId().isBlank() || request.ownerId().length() > 50) {
            throw new BusinessException(ErrorCode.BAD_REQUEST);
        }
        notifications.accept(request.actionId(), request.requestId(), request.ownerId());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .body(new ReceiptResponse(request.actionId(), "accepted"));
    }

    public record OrderNotification(String actionId, String requestId, String ownerId) {}

    public record ReceiptResponse(String actionId, String status) {}
}
