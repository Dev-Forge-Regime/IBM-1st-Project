# 수납·계약 대조

Flyway V26 또는 V27을 적용한 MySQL 8.4 복제본에서 일일 계약 전환이 끝난 뒤 조회한다. 두 파일은 전체 이력을 읽는 SELECT 문이다. 읽기 전용 계정으로 실행하고, 결과는 담당자가 원거래와 계약서를 확인할 때만 사용한다. 자동 정정이나 결제사 재요청은 수행하지 않는다.

```bash
# uni-place-backend에서 실행한다. snapshot은 복제본 전용 MySQL 로그인 경로다.
mysql --login-path=snapshot uniplace < scripts/audit_payments.sql
mysql --login-path=snapshot uniplace < scripts/audit_room_occupancy.sql
```

- 결제별 첫 이상 사유를 표시한다. `paid` 월세는 연결된 납부 청구 합계와 수납액을 대조한다. 부분 환불 중에도 청구 합계는 원래 수납액과 같아야 한다. 금액이 동일한 다른 청구가 잘못 연결된 경우는 별도로 청구 ID를 대조한다.
- 주문·월세의 `done` 환불만 더한다. 금액이 하나라도 비어 있으면 `UNKNOWN_REFUND`, 수납액을 넘으면 `OVER_REFUND`다. `cancelled`인데 수납액만큼의 완료 환불 기록이 없거나 청구가 남은 경우도 확인한다. 결제 승인 보류·분쟁과 미확정 환불은 결제사 이력과 별도로 대조한다.
- 방 조회는 실행 시점의 한국 날짜를 사용한다. 복제본이 과거 자료라면 복제 시점과 조회 기준일 차이에 주의한다. 삭제되지 않은 건물과 방에서 시작일과 종료일을 모두 포함하는 `active` 계약을 센다. 공실의 활성 계약, 계약된 방의 활성 계약 누락, 상태와 관계없이 활성 계약 중복을 표시한다.

JDK 21과 Docker가 있는 환경에서 `bash gradlew test --tests '*BillingReconciliationMySqlTest'`로 합성 자료 검사를 실행한다.
