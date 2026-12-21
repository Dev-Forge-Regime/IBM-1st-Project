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
        boolean urgent = "COMP_URGENT".equals(n.getCode());
        boolean complaint = urgent || "COMP_NEW".equals(n.getCode());
        String message = n.getMessage();
        Integer targetId = n.getTargetId();
        if (complaint) {
            // Old alerts embedded the sender and complaint number in their text.
            if (targetId == null && message != null && (n.getUrlPath() == null || n.getUrlPath().isBlank())) {
                var id = LEGACY_COMPLAINT_ID.matcher(message);
                if (id.find()) {
                    long parsed = Long.parseLong(id.group(1));
                    if (parsed <= Integer.MAX_VALUE) targetId = (int) parsed;
                }
            }
            message = urgent ? "즉시 확인이 필요한 긴급 민원이 접수되었습니다." : "새 민원이 접수되었습니다.";
        }
        return NotificationResponse.builder()
                .notificationId(n.getNotificationId())
                .receiverId(n.getReceiverId())
                .code(n.getCode())
                .senderId(reply || complaint ? null : n.getSenderId())
                .message(message)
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