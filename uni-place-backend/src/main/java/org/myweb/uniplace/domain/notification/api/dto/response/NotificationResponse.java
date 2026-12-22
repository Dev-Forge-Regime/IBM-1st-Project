// 경로: org/myweb/uniplace/domain/notification/api/dto/response/NotificationResponse.java
package org.myweb.uniplace.domain.notification.api.dto.response;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.regex.Pattern;

import org.myweb.uniplace.domain.notification.domain.entity.Notification;

import lombok.Builder;
import lombok.Getter;

@Getter
@Builder
public class NotificationResponse {

    // JDBC serverTimezone=Asia/Seoul → LocalDateTime은 KST 값
    private static final ZoneId DB_ZONE = ZoneId.of("Asia/Seoul");

    private static final Pattern LEGACY_COMPLAINT_ID = Pattern.compile("\\bcompId\\s*=\\s*([1-9][0-9]{0,9})\\b");
    private static final Pattern LEGACY_QUESTION_ID = Pattern.compile("\\bqnaId\\s*=\\s*([1-9][0-9]{0,9})\\b");
    private static final Pattern LEGACY_PAYMENT_ID = Pattern.compile("\\bpaymentId\\s*=\\s*([1-9][0-9]{0,9})\\b");

    private Integer notificationId;
    private String receiverId;

    private String code;      // String code
    private String senderId;

    private String message;

    private String target;    // enum name
    private Integer targetId;
    private String urlPath;

    private String isRead;
    private Long isReadAtMs;
    private Long createdAtMs;

    public static NotificationResponse from(Notification n) {
        // Historical rows may contain an author ID even after the reply becomes anonymous.
        boolean reply = "BRD_REPLY".equals(n.getCode()) || "BRD_REREPLY".equals(n.getCode());
        String privateMessage = switch (n.getCode()) {
            case "COMP_URGENT" -> "즉시 확인이 필요한 긴급 민원이 접수되었습니다.";
            case "COMP_NEW" -> "새 민원이 접수되었습니다.";
            case "COMP_REPLIED" -> "접수하신 민원에 답변이 등록되었습니다.";
            case "QNA_NEW" -> "새 1:1 문의가 접수되었습니다.";
            case "QNA_ANSWERED" -> "1:1 문의에 답변이 등록되었습니다.";
            case "PAY_FAIL" -> "결제에 실패했습니다.";
            case "PAY_BATCH_FAIL" -> "결제 대사에 실패했습니다. 결제 상태를 확인해 주세요.";
            default -> null;
        };
        Integer targetId = n.getTargetId();
        // Preserve old links before removing the original message, which may include a user ID.
        if (privateMessage != null && targetId == null && n.getMessage() != null
                && (n.getUrlPath() == null || n.getUrlPath().isBlank())) {
            Pattern pattern = switch (n.getCode()) {
                case "QNA_NEW", "QNA_ANSWERED" -> LEGACY_QUESTION_ID;
                case "PAY_FAIL", "PAY_BATCH_FAIL" -> LEGACY_PAYMENT_ID;
                default -> LEGACY_COMPLAINT_ID;
            };
            var id = pattern.matcher(n.getMessage());
            if (id.find()) {
                long parsed = Long.parseLong(id.group(1));
                if (parsed <= Integer.MAX_VALUE) targetId = (int) parsed;
            }
        }
        return NotificationResponse.builder()
                .notificationId(n.getNotificationId())
                .receiverId(n.getReceiverId())
                .code(n.getCode())
                .senderId(reply || privateMessage != null ? null : n.getSenderId())
                .message(privateMessage == null ? n.getMessage() : privateMessage)
                .target(n.getTarget() != null ? n.getTarget().name() : null)
                .targetId(targetId)
                .urlPath(n.getUrlPath())
                .isRead(n.getIsRead())
                .isReadAtMs(toEpochMs(n.getIsReadAt()))
                .createdAtMs(toEpochMs(n.getCreatedAt()))
                .build();
    }

    private static Long toEpochMs(LocalDateTime ldt) {
        if (ldt == null) return null;
        return ldt.atZone(DB_ZONE).toInstant().toEpochMilli();
    }
}
