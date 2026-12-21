# 민원 접수와 관리자 알림 복구

## 배포 순서

1. MySQL 8.4 복제 환경에서 Flyway V34를 검증한다. 새 테이블 `complaint_notification_queue`에는 민원 번호, 다음 처리 시각과 시도 횟수만 저장한다. 과거 미분류 민원은 알림 이력이 불분명해 일괄 재전송하지 않는다.
2. V34 적용 후 새 Spring 인스턴스가 민원을 접수하도록 전환한다. 이전 버전에서 접수한 건은 재시도 작업이 없으므로 전환 시간대의 접수 기록을 대조한다.
3. 합성 계정으로 민원을 접수해 활성 관리자별로 인앱 알림 한 건과 올바른 상세 링크를 확인한다. 관리자의 실제 열람과 현장 대응은 별도로 확인한다.

## 처리 규칙

- 접수와 작업 저장은 같은 트랜잭션에서 끝난다. 롤백되면 AI 호출과 알림 생성이 취소된다. 민원 삭제 시 미처리 작업은 외래 키로 함께 삭제된다.
- 명확한 사고 신고 문구는 모델 응답을 기다리지 않고 긴급으로 표시한다. 표현에 따라 감지되지 않을 수 있다. 일반 분류 호출이 실패하면 담당자 확인이 필요한 일반 민원으로 알린다.
- 알림 기록, 분류 결과 반영, 대기 작업 삭제를 함께 커밋한다. 한 명에게라도 저장이 실패하거나 활성 관리자가 없으면 작업을 보존한다.
- 실행자는 작업을 가져온 뒤 DB 트랜잭션을 종료하고 AI를 호출한다. 120초가 지나면 다른 실행자가 다시 가져갈 수 있다. 뒤늦은 응답은 더 최근의 시도를 완료 처리할 수 없다.
- 기존 내용이 바뀌면 이전 응답을 폐기한다. 일반 민원이 명확한 긴급 신고로 바뀌면 최초 긴급 알림을 추가한다. 반복 수정으로 같은 긴급 알림을 다시 보내지 않는다. 별도로 접수한 민원은 서로 다른 번호로 처리한다.

## 지연 점검

기본 설정은 30초마다 실행 시각이 지난 작업을 최대 20개 조회한다. `support.complaints.retry-cron=-`은 주기적 복구만 중지한다. 시각은 UTC 기준이다.

```sql
SELECT COUNT(*) AS pending,
       COALESCE(SUM(next_attempt_at <= UTC_TIMESTAMP(6)), 0) AS due,
       COALESCE(MAX(attempt), 0) AS most_attempts,
       MIN(next_attempt_at) AS earliest_next_attempt_utc
FROM complaint_notification_queue;
```

대기 건이 지속되면 활성 관리자, 알림 저장 오류, 스케줄 설정 및 `Complaint delivery pending` 로그를 확인한다. 긴급 신고 가능성이 있으면 담당자가 접수 목록을 직접 확인한다. 장애 복구 후에는 재시도 결과를 관찰한다. 이전 버전으로 복귀할 때도 대기 테이블과 V34 호환 처리 인스턴스를 유지한다.

## 회귀 검사

JDK 21과 Docker를 준비한 뒤 `uni-place-backend`에서 실행한다. Docker가 없으면 MySQL 검사가 생략될 수 있으므로 테스트 결과의 `skipped`를 확인한다.

```bash
bash gradlew test --tests '*ComplaintPriorityTest' --tests '*ComplaintDeliveryMySqlTest' \
  --tests '*SupportPrivacyMySqlTest' --tests '*AiDataContractMySqlTest'
```
