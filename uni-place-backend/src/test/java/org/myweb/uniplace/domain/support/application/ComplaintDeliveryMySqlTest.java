package org.myweb.uniplace.domain.support.application;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.myweb.uniplace.domain.notification.application.NotificationService;
import org.myweb.uniplace.global.exception.BusinessException;
import org.springframework.data.domain.PageRequest;
import org.myweb.uniplace.domain.support.api.dto.request.ComplainCreateRequest;
import org.myweb.uniplace.domain.support.api.dto.request.ComplainReplyRequest;
import org.myweb.uniplace.domain.support.api.dto.request.ComplainUpdateRequest;
import org.myweb.uniplace.domain.support.domain.enums.ComplainImportance;
import org.myweb.uniplace.domain.support.infrastructure.ComplainAiClient;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@SpringBootTest(properties = {
    "storage.type=local", "spring.mail.username=fixture@example.invalid", "spring.mail.password=fixture",
    "spring.config.import=optional:file:/tmp/complaint-test-unset.properties",
    "payment.reconcile.enabled=false"
})
@Testcontainers(disabledWithoutDocker = true)
@DirtiesContext
class ComplaintDeliveryMySqlTest {
    @Container
    static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4")
        .withCommand("--log-bin-trust-function-creators=1");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", MYSQL::getJdbcUrl);
        properties.add("spring.datasource.username", MYSQL::getUsername);
        properties.add("spring.datasource.password", MYSQL::getPassword);
    }

    @Autowired ComplainService complaints;
    @Autowired ComplaintDeliveryQueue queue;
    @Autowired NotificationService notifications;
    @Autowired JdbcTemplate db;
    @Autowired TransactionTemplate transactions;
    @Autowired ObjectMapper json;
    @MockitoBean ComplainAiClient ai;

    @BeforeEach
    void recipients() {
        db.update("update users set user_st='inactive' where user_role='admin'");
        for (String id : List.of("firstAdmin", "secondAdmin", "removedAdmin")) {
            db.update("""
                insert into users (user_id,user_nm,user_email,user_pwd,user_birth,user_tel,user_role,user_st,delete_yn)
                values (?,?,?,'fixture','2000-01-01','000','admin','active',?)
                on duplicate key update user_st='active', user_role='admin'
                """, id, id, id + "@example.invalid", id.equals("removedAdmin") ? "Y" : "N");
        }
    }

    @Test
    void rolledBackComplaintNeverLeavesTheTransaction() {
        int id = transactions.execute(status -> {
            int created = submit("시설", "분류하지 않을 신고");
            verify(ai, after(300).never()).classify(any(), any());
            status.setRollbackOnly();
            return created;
        });
        verify(ai, after(300).never()).classify(any(), any());
        assertThat(db.queryForObject("select count(*) from complain where comp_id=?", Integer.class, id)).isZero();
        assertThat(pending(id)).isZero();
        assertThat(alerts(id)).isEmpty();
    }

    @Test
    void gasLeakReachesEveryActiveAdminWithoutWaitingForAi() {
        int id = submit("복도", "가스 냄새가 납니다");
        expectDelivery(id, "high", "COMP_URGENT");
        verifyNoInteractions(ai);
        assertThat(db.queryForObject("""
            select count(*) from notification where target='support' and target_id=?
              and (sender_id is not null or message like '%user1%' or message like '%가스%')
            """, Integer.class, id)).isZero();
    }

    @Test
    void oldAlertsHideTheSenderAndKeepTheirLinksOnlyForCurrentAdmins() {
        String receiver = "pastAdmin";
        db.update("""
            insert into users (user_id,user_nm,user_email,user_pwd,user_birth,user_tel,user_role,user_st,delete_yn)
            values (?,?,?,'fixture','2000-01-01','000','admin','active','N')
            """, receiver, receiver, receiver + "@example.invalid");
        try {
            db.update("""
                insert into notification (receiver_id,code,message,sender_id,target,target_id,url_path)
                values (?, 'COMP_NEW','compId=301, userId=user1','user1','support',null,null),
                       (?, 'COMP_URGENT','compId=302, userId=user1','user1','support',302,'/admin/support/complain/302'),
                       (?, 'COMP_REPLIED','reply',null,'support',303,'/support/complain/303')
                """, receiver, receiver, receiver);
            var page = PageRequest.of(0, 10);
            var inbox = notifications.my(receiver, page);
            assertThat(inbox.getUnreadCount()).isEqualTo(3);
            var rows = inbox.getNotifications().content();
            assertThat(rows).hasSize(3).allSatisfy(row -> {
                assertThat(row.getMessage()).doesNotContain("user1", "userId", "compId");
                assertThat(row.getSenderId()).isNull();
            });
            var urgent = rows.stream().filter(r -> r.getCode().equals("COMP_URGENT")).findFirst().orElseThrow();
            assertThat(urgent.getUrlPath()).isEqualTo("/admin/support/complain/302");
            assertThat(rows.stream().filter(r -> r.getCode().equals("COMP_NEW")).findFirst().orElseThrow()
                .getTargetId()).isEqualTo(301);
            db.update("update users set user_role='tenant' where user_id=?", receiver);
            var restricted = notifications.my(receiver, PageRequest.of(0, 1));
            assertThat(restricted.getNotifications().totalElements()).isOne();
            assertThat(restricted.getUnreadCount()).isOne();
            assertThat(notifications.myUnread(receiver, page).getNotifications().content())
                .singleElement().satisfies(r -> assertThat(r.getCode()).isEqualTo("COMP_REPLIED"));
            assertThatThrownBy(() -> notifications.markRead(receiver, urgent.getNotificationId()))
                .isInstanceOf(BusinessException.class);
            assertThat(notifications.markAllRead(receiver)).isOne();
            assertThat(notifications.deleteRead(receiver)).isOne();
            assertThat(notifications.my(receiver, page).getUnreadCount()).isZero();
            db.update("update users set user_role='admin' where user_id=?", receiver);
            assertThat(notifications.myUnread(receiver, page).getUnreadCount()).isEqualTo(2);
        } finally {
            db.update("delete from users where user_id=?", receiver);
        }
    }

    @Test
    void historicalQuestionAlertsRequireTheCurrentRoleAndKeepTheQuestionLink() {
        String receiver = "formerQnaAdmin";
        db.update("""
            insert into users (user_id,user_nm,user_email,user_pwd,user_birth,user_tel,user_role,user_st,delete_yn)
            values (?,?,?,'fixture','2000-01-01','000','admin','active','N')
            """, receiver, receiver, receiver + "@example.invalid");
        try {
            db.update("""
                insert into notification (receiver_id,code,message,sender_id,target,target_id,url_path)
                values (?, 'QNA_NEW','qnaId=401, userId=user1','user1','support',null,null),
                       (?, 'QNA_ANSWERED','qnaId=402, userId=user1','user1','support',null,'/support/qna/402')
                """, receiver, receiver);
            var page = PageRequest.of(0, 10);
            var rows = notifications.my(receiver, page).getNotifications().content();
            assertThat(rows).hasSize(2).allSatisfy(row -> {
                assertThat(row.getMessage()).doesNotContain("user1", "userId", "qnaId");
                assertThat(row.getSenderId()).isNull();
            });
            var question = rows.stream().filter(r -> r.getCode().equals("QNA_NEW")).findFirst().orElseThrow();
            assertThat(question.getTargetId()).isEqualTo(401);
            db.update("update users set user_role='tenant' where user_id=?", receiver);
            var restricted = notifications.my(receiver, page);
            assertThat(restricted.getUnreadCount()).isOne();
            assertThat(restricted.getNotifications().content()).singleElement()
                .satisfies(item -> assertThat(item.getUrlPath()).isEqualTo("/support/qna/402"));
            assertThatThrownBy(() -> notifications.markRead(receiver, question.getNotificationId()))
                    .isInstanceOf(BusinessException.class);
            assertThat(notifications.markAllRead(receiver)).isOne();
            assertThat(notifications.deleteRead(receiver)).isOne();
            assertThat(notifications.myUnread(receiver, page).getNotifications().content()).isEmpty();
            db.update("update users set user_role='admin' where user_id=?", receiver);
            assertThat(notifications.my(receiver, page).getUnreadCount()).isOne();
        } finally {
            db.update("delete from users where user_id=?", receiver);
        }
    }

    @Test
    void simultaneousIdenticalAnswersStoreOneNotificationAndPreserveSubsequentEdits() throws Exception {
        int id = submit("안전", "가스 냄새가 납니다");
        expectDelivery(id, "high", "COMP_URGENT");
        var reply = json.convertValue(java.util.Map.of("replyCtnt", "확인했습니다", "expectedReplyCtnt", "",
                "expectedCompSt", "received"), ComplainReplyRequest.class);
        var start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var replies = java.util.stream.IntStream.range(0, 2).mapToObj(i -> pool.submit(() -> {
                start.await(10, TimeUnit.SECONDS);
                return complaints.createReply(id, reply);
            })).toList();
            start.countDown();
            for (var response : replies) {
                assertThat(response.get(10, TimeUnit.SECONDS).getReplyCtnt()).isEqualTo("확인했습니다");
            }
        }
        assertThat(ownerNotices(id)).isOne();
        var revision = json.convertValue(java.util.Map.of("replyCtnt", "조치했습니다", "expectedReplyCtnt", "확인했습니다"),
                ComplainReplyRequest.class);
        complaints.createReply(id, revision);
        assertThatThrownBy(() -> complaints.createReply(id, reply))
                .isInstanceOf(BusinessException.class);
        assertThat(complaints.get(id).getReplyCtnt()).isEqualTo("조치했습니다");
        assertThat(ownerNotices(id)).isEqualTo(2);
    }

    @Test
    void failedReplyNotificationDoesNotLeaveAPartiallyResolvedComplaint() {
        int id = submit("안전", "가스 냄새가 납니다");
        expectDelivery(id, "high", "COMP_URGENT");
        var reply = json.convertValue(java.util.Map.of("replyCtnt", "확인했습니다"), ComplainReplyRequest.class);
        db.execute("""
            create trigger reject_reply before insert on notification for each row
            begin
                if new.code = 'COMP_REPLIED' then
                    signal sqlstate '45000' set message_text = 'reply insert failed';
                end if;
            end
            """);
        try {
            assertThatThrownBy(() -> complaints.createReply(id, reply)).hasStackTraceContaining("reply insert failed");
        } finally {
            db.execute("drop trigger reject_reply");
        }
        assertThat(complaints.get(id).getReplyCtnt()).isNull();
        assertThat(complaints.get(id).getReplyCk()).isEqualTo("N");
        assertThat(complaints.get(id).getCompSt().name()).isEqualTo("received");
        assertThat(ownerNotices(id)).isZero();
        complaints.createReply(id, reply);
        assertThat(ownerNotices(id)).isOne();
    }

    private int ownerNotices(int id) {
        return db.queryForObject("""
                select count(*) from notification where target='support' and code='COMP_REPLIED'
                    and receiver_id='user1' and target_id=? and url_path=?
                """, Integer.class, id, "/support/complain/" + id);
    }

    @Test
    void outageStillDeliversOrdinaryQuestionsAfterCommit() {
        when(ai.classify(any(), any())).thenReturn(null);
        int id = submit("문의", "가스 누출 경보기 점검 문의");
        expectDelivery(id, "medium", "COMP_NEW");
        verify(ai).classify("문의", "가스 누출 경보기 점검 문의");
    }

    @Test
    void remoteClassificationRunsOnlyAfterCommitAndWithoutAnOpenTransaction() {
        var result = new ComplainAiClient.AiClassifyResult(ComplainImportance.low, "안내".repeat(300));
        when(ai.classify(any(), any())).thenAnswer(call -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            return result;
        });
        int id = transactions.execute(status -> {
            int created = submit("문의", "택배 보관 위치");
            verify(ai, after(200).never()).classify(any(), any());
            assertThat(pending(created)).isOne();
            return created;
        });
        expectDelivery(id, "low", "COMP_NEW");
        assertThat(db.queryForObject("select char_length(ai_reason) from complain where comp_id=?", Integer.class, id))
            .isEqualTo(500);
        assertThat(queue.claim(id)).isNull();
    }

    @Test
    void deletedComplaintCannotBeDeliveredEvenWhenTheModelReturnsLate() throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        when(ai.classify(any(), any())).thenAnswer(call -> {
            entered.countDown();
            assertThat(release.await(10, TimeUnit.SECONDS)).isTrue();
            return new ComplainAiClient.AiClassifyResult(ComplainImportance.low, "fixture");
        });
        int id = submit("문의", "삭제할 내용");
        try {
            assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();
            complaints.delete(id);
        } finally {
            release.countDown();
        }
        assertThat(pending(id)).isZero();
        await().during(Duration.ofMillis(400)).atMost(Duration.ofSeconds(3))
            .untilAsserted(() -> assertThat(alerts(id)).isEmpty());
    }

    @Test
    void competingWorkersAndAnExpiredLeaseCannotPublishTwice() throws Exception {
        int id = pendingFixture();
        ComplaintDeliveryQueue.Claim first;
        try (var pool = Executors.newFixedThreadPool(2)) {
            var a = pool.submit(() -> queue.claim(id));
            var b = pool.submit(() -> queue.claim(id));
            var claims = java.util.stream.Stream.of(a.get(10, TimeUnit.SECONDS), b.get(10, TimeUnit.SECONDS))
                .filter(java.util.Objects::nonNull).toList();
            assertThat(claims).hasSize(1);
            first = claims.getFirst();
        }
        makeDue(id);
        var current = queue.claim(id);
        var result = new ComplainAiClient.AiClassifyResult(ComplainImportance.high, "fixture");
        queue.complete(first, result);
        assertThat(alerts(id)).isEmpty();
        queue.complete(current, result);
        queue.complete(current, result);
        expectDelivery(id, "high", "COMP_URGENT");
    }

    @Test
    void noActiveAdminLeavesWorkForReplayAndHistoricRowsAreNotSent() {
        db.update("update users set user_st='inactive' where user_role='admin'");
        int id = pendingFixture();
        var claim = queue.claim(id);
        var result = new ComplainAiClient.AiClassifyResult(ComplainImportance.high, "fixture");
        assertThatThrownBy(() -> queue.complete(claim, result)).isInstanceOf(IllegalStateException.class);
        assertThat(pending(id)).isOne();
        assertThat(alerts(id)).isEmpty();
        recipients();
        makeDue(id);
        queue.retryDue();
        expectDelivery(id, "high", "COMP_URGENT");
        assertThat(alerts(1)).isEmpty();
    }

    @Test
    void failedNotificationInsertRollsBackTheWholeDeliveryBeforeReplay() {
        int id = pendingFixture();
        var claim = queue.claim(id);
        db.execute("""
            create trigger reject_alert before insert on notification for each row
            begin
                if new.receiver_id = 'secondAdmin' then
                    signal sqlstate '45000' set message_text = 'fixture alert failed';
                end if;
            end
            """);
        try {
            assertThatThrownBy(() -> queue.complete(claim,
                new ComplainAiClient.AiClassifyResult(ComplainImportance.high, "fixture")))
                .hasStackTraceContaining("fixture alert failed");
        } finally {
            db.execute("drop trigger reject_alert");
        }
        assertThat(pending(id)).isOne();
        assertThat(alerts(id)).isEmpty();
        assertThat(importance(id)).isNull();
        makeDue(id);
        queue.retryDue();
        expectDelivery(id, "high", "COMP_URGENT");
    }

    @Test
    void escalatingAnAlreadyDeliveredQuestionDoesNotRepeatTheGeneralNotice() {
        int id = submit("문의", "점검 일정");
        expectDelivery(id, "medium", "COMP_NEW");
        var edit = json.convertValue(java.util.Map.of("compCtnt", "창고에 불이 났어요"), ComplainUpdateRequest.class);
        complaints.update(id, edit);
        await().atMost(Duration.ofSeconds(6)).untilAsserted(() -> {
            assertThat(importance(id)).isEqualTo(ComplainImportance.high);
            assertThat(alerts(id)).containsExactlyInAnyOrder(
                "firstAdmin:COMP_NEW", "secondAdmin:COMP_NEW", "firstAdmin:COMP_URGENT", "secondAdmin:COMP_URGENT");
            assertThat(pending(id)).isZero();
        });
        transactions.executeWithoutResult(status -> {
            complaints.update(id, edit);
            assertThat(pending(id)).isZero();
        });
        verify(ai, times(1)).classify(any(), any());
    }

    @Test
    void urgentEditPreemptsAnUnfinishedRequest() {
        int id = pendingFixture();
        db.update("update complain set comp_ctnt='일반 문의' where comp_id=?", id);
        var slow = queue.claim(id);
        var edit = json.convertValue(java.util.Map.of("compCtnt", "복도에서 가스 냄새가 납니다"), ComplainUpdateRequest.class);
        complaints.update(id, edit);
        expectDelivery(id, "high", "COMP_URGENT");
        queue.complete(slow, new ComplainAiClient.AiClassifyResult(ComplainImportance.low, "late"));
        expectDelivery(id, "high", "COMP_URGENT");
    }

    @Test
    void staleStatusChangePreservesConcurrentlySavedClassification() {
        int id = pendingFixture();
        var claim = queue.claim(id);
        transactions.executeWithoutResult(status -> {
            complaints.get(id); // Keep a stale entity in the current persistence context.
            var result = new ComplainAiClient.AiClassifyResult(ComplainImportance.high, "fixture");
            java.util.concurrent.CompletableFuture.runAsync(() -> queue.complete(claim, result))
                .orTimeout(10, TimeUnit.SECONDS).join();
            var update = json.convertValue(java.util.Map.of("compSt", "in_progress"), ComplainUpdateRequest.class);
            complaints.updateStatus(id, update);
        });
        expectDelivery(id, "high", "COMP_URGENT");
        assertThat(db.queryForObject("select comp_st from complain where comp_id=?", String.class, id))
            .isEqualTo("in_progress");
        assertThat(db.queryForObject("select ai_reason from complain where comp_id=?", String.class, id))
            .isEqualTo("fixture");
    }

    @Test
    void editedComplaintRequiresFreshClassification() {
        int id = pendingFixture();
        var claim = queue.claim(id);
        db.update("update complain set comp_ctnt='복도에 불이 났어요' where comp_id=?", id);
        queue.complete(claim, new ComplainAiClient.AiClassifyResult(ComplainImportance.low, "old result"));
        assertThat(alerts(id)).isEmpty();
        queue.retryDue();
        expectDelivery(id, "high", "COMP_URGENT");
    }

    // Simulate a process stopping after the initial transaction but before event handling.
    private int pendingFixture() {
        return transactions.execute(status -> {
            db.update("""
                insert into complain (user_id, comp_title, comp_ctnt, code, comp_st)
                values ('user1', '시설', '가스 냄새가 납니다', 'COMP_SAFETY', 'received')
                """);
            var id = db.queryForObject("select last_insert_id()", Integer.class);
            db.update("insert into complaint_notification_queue (comp_id,next_attempt_at) values (?,utc_timestamp(6))", id);
            return id;
        });
    }

    private void makeDue(int id) {
        db.update("update complaint_notification_queue set next_attempt_at=utc_timestamp(6) where comp_id=?", id);
    }

    private ComplainImportance importance(int id) {
        var level = db.queryForObject("select importance from complain where comp_id=?", String.class, id);
        return level == null ? null : ComplainImportance.valueOf(level);
    }

    private int pending(int id) {
        return db.queryForObject("select count(*) from complaint_notification_queue where comp_id=?", Integer.class, id);
    }

    private int submit(String title, String text) {
        var request = json.convertValue(java.util.Map.of("compTitle", title, "compCtnt", text, "code", "COMP_SAFETY"),
            ComplainCreateRequest.class);
        return complaints.create("user1", request).getCompId();
    }

    private void expectDelivery(int id, String level, String code) {
        await().atMost(Duration.ofSeconds(6)).untilAsserted(() -> {
            assertThat(db.queryForObject("select importance from complain where comp_id=?", String.class, id))
                .isEqualTo(level);
            assertThat(alerts(id)).containsExactly("firstAdmin:" + code, "secondAdmin:" + code);
            assertThat(pending(id)).isZero();
        });
    }

    private List<String> alerts(int id) {
        return db.queryForList("""
            select concat(receiver_id,':',code) from notification where target='support' and target_id=?
            and url_path=? order by receiver_id
            """, String.class, id, "/admin/support/complain/" + id);
    }
}
