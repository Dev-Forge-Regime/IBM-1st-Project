#!/usr/bin/env bash
# Requires Docker, JDK 21, npm ci and Chromium. --room-service needs FastAPI callbacks through the Vite proxy.
set -euo pipefail
cd "$(dirname "$0")/.."
frontend=$PWD
backend=$frontend/../uni-place-backend
results=$(mktemp -d "${TMPDIR:-/tmp}/uniplace-booking.XXXXXX")
echo "Test logs: $results"
export AI_FASTAPI_BASE_URL=${AI_FASTAPI_BASE_URL:-http://127.0.0.1:3107}
export AI_INTERNAL_TOKEN=booking-fixture-internal-token
test_filter=(--grep-invert '@ai-offline|@room-service')
if [[ ${1:-} == --contracts ]]; then
    test_filter=(--grep @contracts)
elif [[ ${1:-} == --room-service ]]; then
    test_filter=(--grep @room-service)
    curl --max-time 5 -fsS "$AI_FASTAPI_BASE_URL/openapi.json" -o /dev/null
elif [[ ${BOOKING_E2E_AI_OFFLINE:-0} == 1 ]]; then
    test_filter=(--grep @ai-offline)
else
    curl --max-time 5 -fsS "$AI_FASTAPI_BASE_URL/openapi.json" -o /dev/null
fi
(cd "$backend" && bash gradlew bootJar)
container=$(docker run -d --rm -p 127.0.0.1::3306 -e MYSQL_RANDOM_ROOT_PASSWORD=yes \
    -e MYSQL_DATABASE=booking_e2e -e MYSQL_USER=booking_e2e -e MYSQL_PASSWORD=local-booking-e2e-only mysql:8.4)
spring_pid=
vite_pid=
cleanup() {
    if [[ -n $vite_pid ]]; then kill "$vite_pid" 2>/dev/null || true; fi
    if [[ -n $spring_pid ]]; then kill "$spring_pid" 2>/dev/null || true; fi
    docker stop "$container" >/dev/null
}
trap cleanup EXIT
db() { docker exec -i -e MYSQL_PWD=local-booking-e2e-only "$container" mysql --default-character-set=utf8mb4 --protocol=TCP -ubooking_e2e -N -B booking_e2e "$@"; }
port=$(docker port "$container" 3306/tcp)
for ((i=0; i<90; i++)); do
    if db -e 'SELECT 1' >/dev/null 2>&1; then break; fi
    sleep 1
done
db -e 'SELECT 1' >/dev/null
export DB_URL="jdbc:mysql://127.0.0.1:${port##*:}/booking_e2e?allowPublicKeyRetrieval=true&useSSL=false&serverTimezone=Asia/Seoul"
export DB_USERNAME=booking_e2e DB_PASSWORD=local-booking-e2e-only
export SLACK_WEBHOOK_URL= MAIL_USERNAME=local@example.invalid MAIL_PASSWORD=local APP_ENV_FILE="$results/test.env"
export APP_UPLOAD_DIR="$results/uploads" SERVER_PORT=0 SERVER_ADDRESS=127.0.0.1
jar=$(find "$backend/build/libs" -name '*.jar' ! -name '*-plain.jar' -print -quit)
(cd "$results" && exec java -Duser.timezone=Asia/Seoul -Xmx768m -jar "$jar") >"$results/spring.log" 2>&1 &
spring_pid=$!
for ((i=0; i<240; i++)); do
    if grep -q 'Started Application in' "$results/spring.log"; then break; fi
    kill -0 "$spring_pid" || { tail -30 "$results/spring.log"; exit 1; }
    sleep 1
done
spring_port=$(sed -n 's/.*Tomcat started on port \([0-9]*\).*/\1/p' "$results/spring.log" | tail -1)
if [[ -z $spring_port ]] || ! grep -q 'Started Application in' "$results/spring.log"; then
    echo "Spring did not start within 240 seconds. See $results/spring.log" >&2
    exit 1
fi
db < e2e/booking-tenants.sql
if [[ ${1:-} == --room-service ]]; then
    db < e2e/room-service-history.sql
fi
FRONTEND_PROXY_TARGET="http://127.0.0.1:$spring_port" VITE_BACKEND_BASE_URL=/api \
    node_modules/.bin/vite --host 127.0.0.1 --port 14174 --strictPort >"$results/vite.log" 2>&1 &
vite_pid=$!
for ((i=0; i<30; i++)); do
    if [[ -f $results/vite.log ]] && grep -q 'Local:' "$results/vite.log"; then break; fi
    kill -0 "$vite_pid" || { cat "$results/vite.log"; exit 1; }
    sleep 1
done
grep -q 'Local:' "$results/vite.log"
node_modules/.bin/playwright test e2e/booking-conflict.spec.js --workers=1 --output="$results/playwright" "${test_filter[@]}"
if [[ ${1:-} == --room-service ]]; then
    stock=$(db -e "SELECT stock FROM product_building_stock WHERE prod_id=976890 AND building_id=1")
    [[ $stock == 10 ]] || { echo "Unexpected room service stock: $stock"; exit 1; }
    exit 0
fi
if [[ ${BOOKING_E2E_AI_OFFLINE:-0} != 1 ]]; then
    checkout=$(db -e "SELECT o.order_st, s.order_st, o.total_price, stock.stock FROM orders o
        LEFT JOIN room_service_order s ON s.parent_order_id=o.order_id
        JOIN product_building_stock stock ON stock.prod_id=976890 AND stock.building_id=1
        WHERE o.user_id='booking-cart'")
    [[ $checkout == $'cancelled\tcancelled\t7000\t10' ]] || { echo "Unexpected checkout state: $checkout"; exit 1; }
    echo "Verified one cancelled order and restored building stock after checkout retry."
fi
if [[ ${1:-} == --contracts ]]; then
    review=$(db < ../DB/contract_rent_type_audit.sql)
    [[ $review == *$'976801\tended\tstay\tmonthly_rent'* && $review != *'976802'* ]] || {
        echo "The contract review query returned unexpected records"; exit 1;
    }
    leases=$(db -e "SELECT GROUP_CONCAT(rent_type ORDER BY contract_id) FROM contract WHERE user_id='booking-review'")
    [[ $leases == 'stay,monthly_rent' ]] || { echo "Review changed a contract type"; exit 1; }
    bills=$(db -e "SELECT COUNT(*), SUM(price), MIN(contract_id) FROM monthly_charge
        WHERE contract_id IN (976801,976802) AND charge_type='rent'")
    [[ $bills == $'1\t70000\t976802' ]] || { echo "Unexpected rent charges: $bills"; exit 1; }
    echo "Verified both original lease types and a single 70,000 won rent invoice."
    adjusted=$(db -e "SELECT GROUP_CONCAT(CONCAT(billing_dt,'=',price) ORDER BY billing_dt)
        FROM monthly_charge WHERE contract_id=976803 AND charge_type='rent'")
    [[ $adjusted == '2040-02=0,2040-03=71000' ]] || { echo "Unexpected adjusted rent: $adjusted"; exit 1; }
    exit 0
fi
if [[ ${BOOKING_E2E_AI_OFFLINE:-0} == 1 ]]; then
    state=$(db -e "SELECT sr_st FROM space_reservations WHERE user_id = 'booking-dates'")
    [[ $state == cancelled ]] || { echo "Unexpected offline booking state: $state"; exit 1; }
    echo "MySQL verified booking and cancellation with the AI service offline."
    tour=$(db -e "SELECT building_id, room_id, tour_st FROM room_reservation WHERE tour_contact_normalized = '01099908205'")
    [[ $tour == $'8000\t9001\tcancelled' ]] || { echo "Unexpected visit booking state: $tour"; exit 1; }
    echo "MySQL verified the visit booked and cancelled in the 51st building."
    exit 0
fi
# Both tenants booked the same slot across the cancellation, and only one reservation remains active.
state=$(db -e "SELECT COUNT(*), COUNT(DISTINCT user_id), COUNT(DISTINCT space_id,sr_start_at,sr_end_at),
    SUM(sr_st = 'cancelled'), SUM(sr_st IN ('requested','confirmed'))
    FROM space_reservations WHERE user_id IN ('booking-a','booking-b')")
[[ $state == $'2\t2\t1\t1\t1' ]] || { echo "Unexpected booking counts: $state"; exit 1; }
echo "MySQL verified two tenants, one slot, one cancellation and one active booking."

notice_counts=$(db -e "SELECT COUNT(*), COUNT(DISTINCT n.receiver_id), SUM(n.receiver_id = r.user_id)
    FROM notification n JOIN space_reservations r ON n.target_id = r.reservation_id
    WHERE n.target = 'space' AND n.code = 'SP_CAN' AND r.user_id IN ('booking-a','booking-b')")
recipient_count=$(db -e "SELECT 1 + COUNT(*) FROM users WHERE user_role = 'admin' AND delete_yn <> 'Y'")
[[ $notice_counts == "$recipient_count"$'\t'"$recipient_count"$'\t1' ]] || {
    echo "Unexpected cancellation notification counts: $notice_counts"; exit 1;
}
echo "MySQL verified one cancellation notice per recipient after a retry."

# Compare the stored MySQL wall times with the dates of the contract, independently of JDBC.
boundaries=$(db -e "SELECT COUNT(*),
    SUM(r.sr_start_at = TIMESTAMP(c.contract_start, '10:00:00') AND r.sr_end_at = TIMESTAMP(c.contract_start, '12:00:00')),
    SUM(r.sr_start_at = TIMESTAMP(c.contract_end, '18:00:00') AND r.sr_end_at = TIMESTAMP(c.contract_end, '20:00:00'))
    FROM space_reservations r JOIN contract c ON c.user_id = r.user_id
    WHERE r.user_id = 'booking-dates' AND DATE(r.sr_start_at) IN (c.contract_start, c.contract_end)")
[[ $boundaries == $'2\t1\t1' ]] || { echo "Unexpected boundary bookings: $boundaries"; exit 1; }
echo "MySQL verified bookings on both contract boundaries with their Korean local times."


retry_state=$(db -e "SELECT COUNT(DISTINCT r.reservation_id), COUNT(DISTINCT req.idempotency_key),
    COUNT(n.notification_id), COUNT(DISTINCT n.receiver_id), SUM(n.receiver_id = r.user_id)
    FROM space_reservations r JOIN contract c ON c.user_id = r.user_id
    JOIN space_reservation_requests req ON req.reservation_id = r.reservation_id
    JOIN notification n ON n.target_id = r.reservation_id AND n.target = 'space' AND n.code = 'SP_REQ'
    WHERE r.user_id = 'booking-dates' AND r.sr_start_at = TIMESTAMP(c.contract_start + INTERVAL 1 DAY, '18:00:00')")
[[ $retry_state == $'1\t1\t'"$recipient_count"$'\t'"$recipient_count"$'\t1' ]] || {
    echo "Unexpected booking retry counts: $retry_state"; exit 1;
}
echo "MySQL verified one booking, one request key and one booking notice per recipient after a lost response."

tour_state=$(db -e "SELECT COUNT(*), COUNT(DISTINCT room_id,tour_start_at,tour_end_at),
    SUM(tour_st = 'cancelled'), SUM(tour_st = 'confirmed')
    FROM room_reservation WHERE tour_tel IN ('010-9990-0001','010-9990-0002')")
[[ $tour_state == $'2\t1\t1\t1' ]] || { echo "Unexpected tour booking counts: $tour_state"; exit 1; }
if [[ -n ${TOUR_PIN_WRITE_KEY:-} ]]; then
    protected_tours=$(db -e "SELECT COUNT(*) FROM room_reservation
        WHERE tour_tel IN ('010-9990-0001','010-9990-0002')
          AND tour_pwd IS NULL AND tour_pin_token IS NOT NULL")
    [[ $protected_tours == 2 ]] || { echo "The new tour bookings did not use protected PINs"; exit 1; }
    echo "MySQL verified that both new tour bookings stored a verification token and no plaintext PIN."
fi
tour_notices=$(db -e "SELECT COUNT(*), COUNT(DISTINCT n.receiver_id)
    FROM notification n JOIN room_reservation t ON n.target_id = t.tour_id
    WHERE n.target = 'tour' AND n.code = 'TOUR_CAN' AND t.tour_tel IN ('010-9990-0001','010-9990-0002')")
admin_count=$(db -e "SELECT COUNT(*) FROM users WHERE user_role = 'admin' AND delete_yn <> 'Y'")
[[ $tour_notices == "$admin_count"$'\t'"$admin_count" ]] || {
    echo "Unexpected tour cancellation notification counts: $tour_notices"; exit 1;
}
echo "MySQL verified that the cancelled tour released its slot and sent one cancellation notice per recipient."

tour_retries=$(db -e "SELECT COUNT(*), COUNT(req.idempotency_key), SUM(t.tour_st = 'cancelled')
    FROM room_reservation t LEFT JOIN tour_reservation_requests req ON req.tour_id = t.tour_id
    WHERE REPLACE(t.tour_tel, '-', '') = '01099908014'")
[[ $tour_retries == $'2\t2\t1' ]] || { echo "Unexpected tour retry counts: $tour_retries"; exit 1; }
tour_retry_notices=$(db -e "SELECT COUNT(*) FROM notification n JOIN room_reservation t ON n.target_id = t.tour_id
    WHERE n.target = 'tour' AND n.code = 'TOUR_REQ' AND REPLACE(t.tour_tel, '-', '') = '01099908014'")
[[ $tour_retry_notices == $((2 * admin_count)) ]] || {
    echo "Unexpected number of tour notices after retry: $tour_retry_notices"; exit 1;
}
echo "MySQL verified one tour and one request notice per administrator for each retried booking."

contact_bookings=$(db -e "SELECT COUNT(*), SUM(tour_st IN ('requested','confirmed')), SUM(tour_st = 'cancelled')
    FROM room_reservation WHERE tour_contact_normalized = '01099908017'")
[[ $contact_bookings == $'4\t3\t1' ]] || { echo "Unexpected contact booking counts: $contact_bookings"; exit 1; }
contact_lock=$(db -e "SELECT COUNT(*) FROM tour_contact_booking_locks WHERE contact_key = UNHEX(SHA2('01099908017', 256))")
[[ $contact_lock == 1 ]] || { echo "Unexpected contact lock count: $contact_lock"; exit 1; }
echo "MySQL verified one lock for all booking formats of the same tour contact."
