# 수납·계약 대조

Flyway V26 또는 V27을 적용한 MySQL 8.4 복제본에서 일일 계약 전환이 끝난 뒤 조회한다. 세 파일은 전체 이력을 읽는 SELECT 문이다. 쓰기가 없는 동일 시점의 복제본에서 읽기 전용 계정으로 실행한다. 결과는 원거래와 계약서를 확인할 때만 사용한다. 자동 정정이나 결제사 재요청은 수행하지 않는다.

```bash
# uni-place-backend에서 실행한다. snapshot은 복제본 전용 MySQL 로그인 경로다.
mysql --login-path=snapshot uniplace < scripts/audit_payments.sql
mysql --login-path=snapshot uniplace < scripts/audit_payment_recovery.sql
mysql --login-path=snapshot uniplace < scripts/audit_room_occupancy.sql
```

- 결제별 첫 이상 사유를 표시한다. `paid` 월세는 연결된 납부 청구 합계와 수납액을 대조한다. 부분 환불 중에도 청구 합계는 원래 수납액과 같아야 한다. 결제 요청액과 수납액이 다르면 `CAPTURE_MISMATCH`로 표시한다.
- 월세 단건은 `target_id`와 연결된 청구 ID가 같아야 한다. 묶음은 `PaymentTargets`가 참조하는 `MCB:목록`, `MCB:제공사:목록`, 재납부용 `MCB:제공사~이전결제번호:목록`을 읽는다. 저장된 청구 ID 집합과 실제 연결된 집합을 순서와 관계없이 양쪽으로 대조한다. 대표 청구가 빠졌거나 같은 금액의 다른 청구가 연결된 경우도 `CHARGE_ID_MISMATCH`가 된다. 양의 정수 목록으로 해석할 수 없는 비표준 키는 `UNKNOWN_CHARGE_IDS`로 따로 검토한다.
- 월세 청구 중 하나라도 해당 계약자와 결제 사용자가 다르면 `CHARGE_OWNER_MISMATCH`, 주문 결제에 월세 청구가 연결되면 `CHARGE_TARGET_MISMATCH`로 표시한다. 사용자 ID와 결제 요청 키는 결과에 출력하지 않는다. 결제 연결 자체가 없는 청구는 이 조회에 포함되지 않는다. 결제의 대상 기록과 청구 연결이 함께 바뀐 경우에는 원거래 자료가 필요하다.
- 주문·월세의 `done` 환불만 더한다. 0원 또는 음수는 `INVALID_REFUND_AMOUNT`, 누락은 `UNKNOWN_REFUND`로 표시하고 합계는 비워 둔다. 유효한 환불 합계가 수납액을 넘으면 `OVER_REFUND`다. `cancelled`인데 수납액만큼의 완료 환불 기록이 없거나 청구가 남은 경우도 확인한다.
- 방 조회는 실행 시점의 한국 날짜를 사용한다. 복제본이 과거 자료라면 복제 시점과 조회 기준일 차이에 주의한다. 삭제되지 않은 건물과 방에서 시작일과 종료일을 모두 포함하는 `active` 계약을 센다. 공실의 활성 계약, 계약된 방의 활성 계약 누락, 상태와 관계없이 활성 계약 중복을 표시한다.

## 복구 시 확인할 결제와 환불

`audit_payment_recovery.sql`은 결제 ID, 환불 ID, 주문 품목 ID와 검토 사유만 제공한다. 한 결제에서 여러 건이 나올 수 있다. 실제 결제사 응답과 대조하기 전에는 이 결과만으로 승인·취소·환불을 다시 요청하지 않는다.

| 검토 사유 | 조치 |
| --- | --- |
| `READY_WITHOUT_MARKER`, `PENDING_WITHOUT_MARKER` | 준비 상태는 미시도 건일 수도 있다. V23에서 이전한 건은 승인 요청 시각이 비어 있을 수 있으므로 시도 이력·콜백·결제사 이력부터 확인한다. |
| `APPROVAL_UNRESOLVED`, `PAYMENT_DISPUTED` | 승인 확인 중이거나 분쟁 상태다. 결제사 원거래의 금액과 주문을 대조한다. |
| `REFUND_WITHOUT_MARKER`, `REFUND_STATUS_UNKNOWN` | 요청 식별값이나 상태가 누락된 건이다. 결제사 취소 이력과 완료 금액을 수동 확인한다. |
| `REFUND_UNRESOLVED`, `REFUND_SETTLEMENT_PENDING` | 전자는 외부 결과 확인이 필요하다. 후자는 결제사 확인 시각이 이미 있어 내부 반영 여부부터 대조한다. |
| `REFUND_PAYMENT_MISSING`, `REFUND_RECEIPT_MISSING` | 각각 상위 결제 또는 환불 기록이 없다. 백업과 복원 범위를 확인하고 쓰기 재개를 보류한다. |
| `REFUND_ITEM_MISSING`, `REFUND_ITEM_WRONG_ORDER`, `REFUND_ITEM_OVER_QUANTITY` | 완료 환불의 주문 품목이 없거나 소속이 다르거나 동일 결제의 품목별 누적 수량이 주문 수량을 넘었다. 수량 초과는 관련 환불별로 표시한다. 재고 복원 이력도 대조한다. |

## 재현

전체 검증과 복귀 절차는 [결제 이전·복구 리허설](PAYMENT_RECOVERY.md)을 따른다. 아래는 확정 금액과 점유만 검사하는 명령이다. JDK 21과 Docker가 필요하며 결과에서 `skipped="0"`을 확인한다.

```bash
bash gradlew test --rerun --tests '*BillingReconciliationMySqlTest'
grep '<testsuite ' build/test-results/test/TEST-*BillingReconciliationMySqlTest.xml
```
