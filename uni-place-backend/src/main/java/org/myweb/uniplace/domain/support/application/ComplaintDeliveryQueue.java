package org.myweb.uniplace.domain.support.application;

import java.util.Objects;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.myweb.uniplace.domain.notification.application.NotificationService;
import org.myweb.uniplace.domain.notification.domain.enums.NotificationType;
import org.myweb.uniplace.domain.notification.domain.enums.TargetType;
import org.myweb.uniplace.domain.support.domain.enums.ComplainImportance;
import org.myweb.uniplace.domain.support.infrastructure.ComplainAiClient.AiClassifyResult;
import org.myweb.uniplace.domain.support.repository.ComplainRepository;
import org.myweb.uniplace.domain.user.domain.entity.User;
import org.myweb.uniplace.domain.user.domain.enums.UserRole;
import org.myweb.uniplace.domain.user.repository.UserRepository;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Slf4j
@Component
@RequiredArgsConstructor
public class ComplaintDeliveryQueue {
    private final JdbcTemplate db;
    private final ApplicationEventPublisher events;
    private final ComplainRepository complaints;
    private final NotificationService notifications;
    private final UserRepository users;

    record Submitted(int complaintId) {}
    record Claim(int id, int attempt, String title, String content) {}

    @Transactional(propagation = Propagation.MANDATORY)
    public void enqueue(int id) {
        // A newly urgent edit may preempt a slower classification of the original text.
        db.update("""
            insert into complaint_notification_queue (comp_id, next_attempt_at) values (?, utc_timestamp(6))
            on duplicate key update next_attempt_at = utc_timestamp(6)
            """, id);
        events.publishEvent(new Submitted(id));
    }

    @Scheduled(cron = "${support.complaints.retry-cron:*/30 * * * * *}")
    public void retryDue() {
        db.queryForList("""
            select comp_id from complaint_notification_queue where next_attempt_at <= utc_timestamp(6)
            order by next_attempt_at, comp_id limit 20
            """, Integer.class).forEach(id -> events.publishEvent(new Submitted(id)));
    }

    // Take a short lease before calling FastAPI. Competing workers must wait for expiry.
    @Transactional
    public Claim claim(int id) {
        int claimed = db.update("""
            update complaint_notification_queue
               set next_attempt_at = utc_timestamp(6) + interval 120 second, attempt = attempt + 1
             where comp_id = ? and next_attempt_at <= utc_timestamp(6)
            """, id);
        if (claimed == 0) return null;
        return db.queryForObject("""
            select q.attempt, c.comp_title, c.comp_ctnt
            from complaint_notification_queue q join complain c on c.comp_id = q.comp_id
            where q.comp_id = ?
            """, (rs, n) -> new Claim(id, rs.getInt(1), rs.getString(2), rs.getString(3)), id);
    }

    @Transactional
    public void complete(Claim claim, AiClassifyResult result) {
        var complaint = complaints.lockForDelivery(claim.id()).orElse(null);
        if (complaint == null) return;
        if (!Objects.equals(complaint.getCompTitle(), claim.title())
                || !Objects.equals(complaint.getCompCtnt(), claim.content())) {
            db.update("""
                update complaint_notification_queue set next_attempt_at = utc_timestamp(6)
                where comp_id = ? and attempt = ?
                """, claim.id(), claim.attempt());
            return;
        }

        // Deleting the matching attempt and storing all recipients' alerts commit together.
        // A late response from an expired attempt cannot acknowledge a newer one.
        int acknowledged = db.update("delete from complaint_notification_queue where comp_id = ? and attempt = ?",
            claim.id(), claim.attempt());
        if (acknowledged == 0) return;
        // A previously delivered complaint may only be escalated once, never sent as new twice.
        if (complaint.getImportance() != null && (complaint.getImportance() == ComplainImportance.high
                || result.importance() != ComplainImportance.high)) return;

        var recipients = users.findAllByUserRole(UserRole.admin).stream().filter(User::canLogin).toList();
        if (recipients.isEmpty()) {
            throw new IllegalStateException("No active complaint recipient");
        }
        complaint.applyAiClassification(result.importance(), result.reason());
        boolean urgent = result.importance() == ComplainImportance.high;
        var type = urgent ? NotificationType.COMP_URGENT : NotificationType.COMP_NEW;
        String message = switch (result.importance()) {
            case high -> "[긴급 민원] 즉시 확인이 필요한 민원이 접수되었습니다.";
            case medium -> "[일반 민원] 새 민원이 접수되었습니다.";
            case low -> "[문의/건의] 새 민원이 접수되었습니다.";
        };
        for (User admin : recipients) {
            notifications.notifyUser(admin.getUserId(), type.name(), message, complaint.getUserId(),
                TargetType.support, claim.id(), "/admin/support/complain/" + claim.id());
        }
        log.debug("Complaint delivery scheduled for persistence compId={} recipients={}", claim.id(), recipients.size());
    }
}
