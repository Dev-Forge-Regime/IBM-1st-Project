package org.myweb.uniplace.domain.ai.application;

import lombok.RequiredArgsConstructor;
import org.myweb.uniplace.domain.notification.application.NotificationService;
import org.myweb.uniplace.domain.notification.domain.enums.NotificationType;
import org.myweb.uniplace.domain.notification.domain.enums.TargetType;
import org.myweb.uniplace.domain.user.domain.entity.User;
import org.myweb.uniplace.domain.user.domain.enums.UserRole;
import org.myweb.uniplace.domain.user.repository.UserRepository;
import org.myweb.uniplace.global.exception.BusinessException;
import org.myweb.uniplace.global.exception.ErrorCode;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class OrderFormNotificationService {
    private final JdbcTemplate jdbc;
    private final UserRepository users;
    private final NotificationService notifications;

    @Transactional
    public void accept(String actionId, String requestId, String ownerId) {
        // Read the stored ID under a shared lock. MySQL can match a differently cased lookup key.
        if (users.findLockedByUserId(ownerId).filter(User::canLogin)
                .filter(user -> user.getUserRole() == UserRole.admin && ownerId.equals(user.getUserId())).isEmpty()) {
            throw new BusinessException(ErrorCode.FORBIDDEN);
        }
        jdbc.update("""
            INSERT INTO ai_order_notification_receipt (action_id, owner_id, request_id) VALUES (?, ?, ?)
            ON DUPLICATE KEY UPDATE action_id = action_id
            """, actionId, ownerId, requestId);
        var receipts = jdbc.query("""
            SELECT owner_id, request_id, delivered_at IS NOT NULL
            FROM ai_order_notification_receipt WHERE action_id = ? FOR UPDATE
            """, (row, index) -> new Receipt(row.getString(1), row.getString(2), row.getBoolean(3)), actionId);
        if (receipts.isEmpty()) {
            throw new BusinessException(ErrorCode.AI_ORDER_REQUEST_CONFLICT);
        }
        Receipt receipt = receipts.getFirst();
        if (!ownerId.equals(receipt.ownerId()) || !requestId.equals(receipt.requestId())) {
            throw new BusinessException(ErrorCode.AI_ORDER_REQUEST_CONFLICT);
        }
        if (receipt.delivered()) {
            return;
        }
        notifications.notifyUser(ownerId, NotificationType.ORDER_FORM_READY.name(), "발주서가 준비되었습니다.",
            null, TargetType.order, null, "/admin/roomservice?orderRequestId=" + requestId);
        jdbc.update("""
            UPDATE ai_order_notification_receipt SET delivered_at = UTC_TIMESTAMP(6) WHERE action_id = ?
            """, actionId);
    }

    private record Receipt(String ownerId, String requestId, boolean delivered) {}
}
