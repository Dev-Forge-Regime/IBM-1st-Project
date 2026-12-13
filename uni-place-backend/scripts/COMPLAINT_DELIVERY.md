# 민원 분류와 관리자 알림 운영 지침

## 배포 전

1. Flyway V27을 적용한 MySQL 8.4 복제 환경에서 검사한다. `complaint_notification_queue`는 새 민원과 수정으로 새롭게 긴급해진 민원을 추적한다. 이전에 등록한 분류 미완료 민원을 자동으로 다시 보내지 않는다.
2. 새 버전에서 관리자 수신·확인을 검증한 뒤 접수 트래픽을 전환한다. 구버전 인스턴스로 접수된 민원은 작업 기록이 없으므로 전환 중 접수 건은 따로 대조한다.
3. 관리자 수신 대상은 로그인 가능한 활성 관리자 계정이다. 알림을 성공으로 세는 지점은 관리자별 인앱 알림의 DB 저장이다. 실제 열람, 당직자 확인, 사고 대응 완료는 별도 운영 절차로 추적한다.

## 동작과 장애 복구

- 민원과 알림 작업을 한 트랜잭션에서 기록한다. 저장이 롤백되면 두 행이 모두 사라지며 비동기 작업도 시작하지 않는다. 민원 삭제 시 미처리 작업은 외래 키로 삭제된다.
- 커밋 직후 비동기 처리를 시도한다. 명확한 가스 누출·화재·감전·의식 소실 등의 정해진 문구는 Spring에서 직접 긴급으로 처리한다. 일반 문의의 AI 응답을 받지 못하면 담당자 확인이 필요한 일반 민원으로 보낸다. 이 규칙은 모든 표현을 포괄하지 못한다.
- 작업을 가져온 뒤 DB 트랜잭션 밖에서 AI를 호출한다. 처리 권한은 120초간 유효하다. 시간이 지나 다른 실행자가 작업을 다시 가져가면 이전 실행 결과를 적용하지 않는다. 응답을 기다리는 동안 내용이 수정되면 최신 내용으로 다시 분류한다.
- 권한 있는 관리자가 없거나 알림 기록이 실패하면 처리 완료를 취소하고 작업을 보존한다. 주기적 재시도는 기본 30초마다 기한이 지난 작업을 최대 20개씩 읽는다. 처리 권한이 끝나고 다음 주기를 기다리는 시간과 서비스 지연이 추가될 수 있다. `support.complaints.retry-cron` 값이 `-`이면 주기적 복구가 중지된다.
- 이미 일반 알림을 보낸 건이라도 수정으로 명확한 긴급 문구가 새로 생기면 긴급 알림을 한 번 더 보낸다. 이미 긴급으로 분류된 신고의 반복 수정과 단순 문구 수정은 다시 알리지 않는다. 별개의 사고는 새 민원으로 접수한다.
- 재시도 후 성공하면 분류 결과·모든 수신자 알림 저장과 대기 기록 삭제가 함께 확정된다. 재시도 단위는 민원 ID다. 사용자가 별도로 두 번 제출해 두 ID가 생성된 상황은 구분하지 않는다.

## 담당자 점검

대기 건수와 반복 시도를 아래 읽기 전용 쿼리로 확인한다. 민원 본문과 사용자 정보는 출력하지 않는다.

```sql
SELECT COUNT(*) AS pending,
       COALESCE(SUM(next_attempt_at <= UTC_TIMESTAMP(6)), 0) AS due,
       COALESCE(MAX(attempt), 0) AS most_attempts,
       MIN(next_attempt_at) AS earliest_next_attempt_utc
FROM complaint_notification_queue;
```

대기가 증가하거나 같은 건이 반복되면 활성 관리자 계정, 알림 테이블 저장 오류, 스케줄 설정과 AI 연결 상태를 확인한다. 앱 로그의 `Complaint delivery pending`과 민원 번호로 원인을 찾는다. 긴급 신고 가능성이 있으면 담당자가 접수 목록을 직접 확인한다. 장애를 해소한 뒤 자동 재시도를 관찰한다. 수동 알림 생성 또는 대기 행 삭제로 처리 여부를 추정하지 않는다.

복귀 시에는 V27 작업을 읽을 수 있는 처리 인스턴스를 유지하고, 전환 시점의 대기 건을 대조한다. 작업 테이블을 비우거나 삭제하지 않는다.

## 재현

JDK 21과 Docker를 준비한 뒤 `uni-place-backend`에서 실행한다. Docker가 없으면 두 MySQL 검사 클래스가 생략될 수 있으므로 XML의 `skipped`가 0인지 확인한다.

```bash
bash gradlew test --rerun --tests '*ComplaintPriorityTest' --tests '*ComplaintDeliveryMySqlTest' --tests '*BillingReconciliationMySqlTest'
grep '<testsuite ' build/test-results/test/TEST-*.xml
```

두 저장소의 상위 디렉터리에서는 FastAPI의 테스트 의존성이 설치된 Python 3.11 환경을 사용한다. 작업 트리 이름이 다르면 두 경로를 바꾼다.

```bash
set -e
for mode in false true; do
  (cd uniplace-ai && LEGACY_EXECUTE_ENABLED="$mode" python -m unittest discover -s tests)
  (cd uniplace-ai && LEGACY_EXECUTE_ENABLED="$mode" python tests/run_spring_wire_contract.py ../IBM-1st-Project/uni-place-backend --no-daemon --max-workers=2)
done
(cd IBM-1st-Project/uni-place-frontend && npm ci && npm test -- --maxWorkers=2)
```
