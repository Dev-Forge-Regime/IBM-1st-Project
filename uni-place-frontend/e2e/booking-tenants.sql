-- The runner creates an empty, disposable booking_e2e database and applies Flyway first.
SET time_zone = '+09:00';

INSERT INTO users (user_id, user_nm, user_email, user_pwd, user_birth, user_tel, user_role, first_sign)
SELECT id, id, CONCAT(id, '@example.invalid'),
       '$2b$10$D13LblwPGo7BI.zjNDqZ5uvfOLWxRSKCA6pr97gZI0J1z7vAYNupW',
       '2000-01-01', tel, 'tenant', 'N'
FROM (SELECT 'booking-a' id, '01000000001' tel UNION ALL SELECT 'booking-b', '01000000002'
      UNION ALL SELECT 'booking-dates', '01000000003'
      UNION ALL SELECT 'booking-chat', '01000000004'
      UNION ALL SELECT 'booking-chat-other', '01000000005'
      UNION ALL SELECT 'booking-deep', '01000000006'
      UNION ALL SELECT 'booking-filter', '01000000008'
      UNION ALL SELECT 'booking-review', '01000000010'
      UNION ALL SELECT 'booking-bill', '01000000011'
      UNION ALL SELECT 'booking-cart', '01000000012'
      UNION ALL SELECT 'booking-payment', '01000000013'
      UNION ALL SELECT 'booking-filter-other', '01000000009') tenants;

INSERT INTO users (user_id, user_nm, user_email, user_pwd, user_birth, user_tel, user_role, first_sign)
VALUES ('booking-admin', 'Booking admin', 'booking-admin@example.invalid',
        '$2b$10$D13LblwPGo7BI.zjNDqZ5uvfOLWxRSKCA6pr97gZI0J1z7vAYNupW',
        '2000-01-01', '01000000007', 'admin', 'N');

-- Synthetic identifier for comparing public and administrator property responses.
UPDATE building SET building_lessor_rrn = '000000-1234567' WHERE building_id = 1;

INSERT INTO board(board_id, board_title, user_id, board_ctnt, code, anonymity, read_count, reply_ck)
VALUES (976811, 'Private community fixture', 'booking-a', '<strong>Anonymous post</strong>',
        'BOARD_FREE', 'Y', 99001, 'Y');
INSERT INTO reply(reply_id, board_id, user_id, reply_ctnt, anonymity)
VALUES (976812, 976811, 'booking-b', 'Anonymous answer', 'Y');

-- Push the contracted buildings out of the first page of the public directory.
INSERT INTO building (building_id, building_nm, building_addr)
WITH RECURSIVE directory_ids(building_id) AS (
    SELECT 8000 UNION ALL SELECT building_id + 1 FROM directory_ids WHERE building_id < 8050
)
SELECT building_id, CONCAT('Directory fixture ', building_id), '테스트 주소'
FROM directory_ids;

-- Tour links must work outside both the 50-building and 200-room list pages.
INSERT INTO rooms (room_id, building_id, room_no, floor, room_size, rent_price, room_st)
WITH RECURSIVE tour_room_numbers(room_no) AS (
    SELECT 1 UNION ALL SELECT room_no + 1 FROM tour_room_numbers WHERE room_no < 202
)
SELECT 9000 + room_no, 8000, room_no, 1, 20.00, 100000,
       IF(room_no = 202, 'contracted', 'available')
FROM tour_room_numbers;

INSERT INTO rooms (room_id, building_id, room_no, floor, room_size, rent_price, room_st)
VALUES (9250, 8050, 1, 1, 20.00, 100000, 'available');

-- The same room was offered as a short stay before the current monthly lease.
INSERT INTO contract (contract_id, user_id, room_id, contract_start, contract_end, rent_price, payment_day,
                      rent_type, contract_st, lessor_nm, lessor_tel, lessor_addr, lessor_rrn)
VALUES (976801, 'booking-review', 9202, '2020-02-01', '2020-02-29', 40000, 1,
        'stay', 'ended', 'Review', '000', 'Review', 'test'),
       (976802, 'booking-review', 9202, CURDATE(), CURDATE() + INTERVAL 15 DAY, 70000,
        DAY(CURDATE() + INTERVAL 3 DAY), 'monthly_rent', 'active', 'Review', '000', 'Review', 'test'),
       (976803, 'booking-bill', 9202, '2040-02-15', '2040-03-31', 70000, 31,
        'monthly_rent', 'approved', 'Billing', '000', 'Billing', 'test');

INSERT INTO contract (user_id, room_id, contract_start, contract_end, rent_price, payment_day,
                      contract_st, lessor_nm, lessor_tel, lessor_addr, lessor_rrn)
SELECT u.user_id, r.room_id, CURDATE() - INTERVAL 1 DAY, CURDATE() + INTERVAL 1 MONTH,
       100, 1, 'active', 'Test', '000', 'Test', 'test'
FROM (SELECT 'booking-a' user_id, 1 room_num UNION ALL SELECT 'booking-b', 2
      UNION ALL SELECT 'booking-chat', 4 UNION ALL SELECT 'booking-chat-other', 5
      UNION ALL SELECT 'booking-cart', 6) u
JOIN (SELECT room_id, ROW_NUMBER() OVER (ORDER BY room_id) room_num
      FROM rooms WHERE building_id = 1) r USING (room_num);

INSERT INTO product(prod_id,prod_nm,prod_price,prod_stock,code,prod_desc)
SELECT 976890, 'Room checkout fixture', 3500, 10, code, 'test' FROM product ORDER BY prod_id LIMIT 1;
INSERT INTO product_building_stock(prod_id,building_id,stock) VALUES (976890,1,10);

-- The order has no direct payment link until the provider confirms capture.
INSERT INTO orders(order_id,user_id,order_st,total_price)
VALUES (976894,'booking-payment','ordered',3500);
INSERT INTO order_items(order_item_id,order_id,prod_id,building_id,order_quantity,order_price)
VALUES (976894,976894,976890,1,1,3500);
INSERT INTO room_service_order(order_id,parent_order_id,user_id,room_id,total_price,order_st)
VALUES (976894,976894,'booking-payment',9202,3500,'requested');
INSERT INTO payment(payment_id,user_id,service_goods_id,target_type,target_id,total_price,provider,
                    merchant_uid,payment_st,approval_requested_at)
VALUES (976894,'booking-payment',1,'order',976894,3500,'fixture','booking-awaiting-confirmation','disputed',NOW());

-- Future boundaries keep all four UI dates selectable. Other tests use their own two tenants.
INSERT INTO contract (user_id, room_id, contract_start, contract_end, rent_price, payment_day,
                      contract_st, lessor_nm, lessor_tel, lessor_addr, lessor_rrn)
SELECT 'booking-dates', room_id, CURDATE() + INTERVAL 10 DAY, CURDATE() + INTERVAL 12 DAY,
       100, 1, 'active', 'Test', '000', 'Test', 'test'
FROM rooms WHERE building_id = 1 ORDER BY room_id LIMIT 1 OFFSET 2;

-- A large building where the only 40-person slot is beyond both initial pages.
INSERT INTO contract (user_id, room_id, contract_start, contract_end, rent_price, payment_day,
                      contract_st, lessor_nm, lessor_tel, lessor_addr, lessor_rrn)
SELECT 'booking-deep', room_id, CURDATE() - INTERVAL 1 DAY, CURDATE() + INTERVAL 1 MONTH,
       100, 1, 'active', 'Test', '000', 'Test', 'test'
FROM rooms WHERE building_id = 2 ORDER BY room_id LIMIT 1;

INSERT INTO common_space (space_id, space_nm, building_id, space_capacity, space_floor)
WITH RECURSIVE space_numbers(space_id) AS (
    SELECT 6000 UNION ALL SELECT space_id + 1 FROM space_numbers WHERE space_id < 6072
)
SELECT space_id, CONCAT('대형 건물 테스트 공간 ', space_id), 2, IF(space_id <= 6021, 40, 8), 1
FROM space_numbers;

-- Fully occupy the first 21 capacity-matching spaces for that contract date.
INSERT INTO space_reservations (building_id, space_id, user_id, sr_start_at, sr_end_at, sr_no_people, sr_st)
SELECT 2, s.space_id, c.user_id,
       TIMESTAMPADD(HOUR, hours.start_hour, TIMESTAMPADD(DAY, 4, c.contract_start)),
       TIMESTAMPADD(HOUR, hours.start_hour + 2, TIMESTAMPADD(DAY, 4, c.contract_start)),
       1, 'confirmed'
FROM common_space s
CROSS JOIN (SELECT 8 AS start_hour UNION ALL SELECT 10 UNION ALL SELECT 12
            UNION ALL SELECT 14 UNION ALL SELECT 16 UNION ALL SELECT 18) hours
JOIN contract c ON c.user_id = 'booking-deep'
WHERE s.space_id BETWEEN 6001 AND 6021;

-- Older confirmed reservations fall behind the first page of newer completed reservations.
INSERT INTO space_reservations (building_id, space_id, user_id, sr_start_at, sr_end_at, sr_no_people, sr_st)
SELECT s.building_id, s.space_id, owners.user_id, TIMESTAMP(CURDATE() - INTERVAL owners.days_ago DAY, '08:00:00'),
       TIMESTAMP(CURDATE() - INTERVAL owners.days_ago DAY, '10:00:00'), 1, 'confirmed'
FROM common_space s
CROSS JOIN (
    SELECT 'booking-filter' user_id, 20 days_ago UNION ALL SELECT 'booking-filter', 19
    UNION ALL SELECT 'booking-filter-other', 18
) owners
WHERE s.space_id = 1;

-- One guest's pending tour sorts behind 12 completed rows. The other guest reuses the test PIN.
INSERT INTO room_reservation (tour_id, building_id, room_id, tour_start_at, tour_end_at, tour_nm, tour_tel, tour_st, tour_pwd)
VALUES (96001, 1, 1, TIMESTAMP(CURDATE() + INTERVAL 41 DAY, '09:00:00'),
        TIMESTAMP(CURDATE() + INTERVAL 41 DAY, '10:00:00'), '테스트 방문자', '010-9990-8011', 'requested', '7152'),
       (96002, 1, 1, TIMESTAMP(CURDATE() + INTERVAL 42 DAY, '09:00:00'),
        TIMESTAMP(CURDATE() + INTERVAL 42 DAY, '10:00:00'), '다른 테스트 방문자', '010-9990-8012', 'requested', '7152');

INSERT INTO room_reservation (tour_id, building_id, room_id, tour_start_at, tour_end_at, tour_nm, tour_tel, tour_st, tour_pwd)
WITH RECURSIVE completed_tours(offset_days) AS (
    SELECT 1 UNION ALL SELECT offset_days + 1 FROM completed_tours WHERE offset_days < 12
)
SELECT 96002 + offset_days, 1, 1, TIMESTAMP(CURDATE() - INTERVAL offset_days DAY, '09:00:00'),
       TIMESTAMP(CURDATE() - INTERVAL offset_days DAY, '10:00:00'), '테스트 방문자', '010-9990-8011', 'ended', '7152'
FROM completed_tours;

-- This historical duration overlaps a modern slot for the same contact in another room.
INSERT INTO room_reservation (building_id, room_id, tour_start_at, tour_end_at, tour_nm, tour_tel, tour_st, tour_pwd)
VALUES (8000, 9003, TIMESTAMP(DATE(UTC_TIMESTAMP() + INTERVAL 9 HOUR) + INTERVAL 29 DAY, '09:30:00'),
        TIMESTAMP(DATE(UTC_TIMESTAMP() + INTERVAL 9 HOUR) + INTERVAL 29 DAY, '10:00:00'),
        '이전 방문 시간 검증', '010-9990-8017', 'confirmed', '3150');

INSERT INTO room_reservation (tour_id, building_id, room_id, tour_start_at, tour_end_at, tour_nm, tour_tel, tour_st, tour_pwd)
VALUES (96100, 8000, 9001, TIMESTAMP(CURDATE() - INTERVAL 1 DAY, '11:00:00'),
        TIMESTAMP(CURDATE() - INTERVAL 1 DAY, '12:00:00'), '지난 방문 검증', '010-9990-8210', 'requested', '8210'),
       (96101, 8000, 9202, TIMESTAMP(CURDATE() + INTERVAL 40 DAY, '11:00:00'),
        TIMESTAMP(CURDATE() + INTERVAL 40 DAY, '12:00:00'), '계약된 방 방문 검증', '010-9990-8211', 'cancelled', '8211');

INSERT INTO space_reservations (building_id, space_id, user_id, sr_start_at, sr_end_at, sr_no_people, sr_st)
WITH RECURSIVE fixture_days(days_ago) AS (
    SELECT 1 UNION ALL SELECT days_ago + 1 FROM fixture_days WHERE days_ago < 12
)
SELECT s.building_id, s.space_id, 'booking-filter',
       TIMESTAMP(CURDATE() - INTERVAL fixture_days.days_ago DAY, '08:00:00'),
       TIMESTAMP(CURDATE() - INTERVAL fixture_days.days_ago DAY, '10:00:00'), 1, 'ended'
FROM common_space s CROSS JOIN fixture_days
WHERE s.space_id = 1;
