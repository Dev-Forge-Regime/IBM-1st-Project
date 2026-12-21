-- Only used in the disposable database started by compare.sh.
SET time_zone = '+09:00';
SET @day = CURDATE() + INTERVAL 7 DAY;

INSERT INTO users (user_id,user_nm,user_email,user_pwd,user_birth,user_tel,user_role,first_sign)
VALUES ('timing-tenant','Timing','timing@example.invalid',
        '$2b$10$D13LblwPGo7BI.zjNDqZ5uvfOLWxRSKCA6pr97gZI0J1z7vAYNupW',
        '2000-01-01','01099999355','tenant','N');

CREATE TEMPORARY TABLE numbers (n INT PRIMARY KEY);
INSERT INTO numbers WITH RECURSIVE sequence_numbers(n) AS (
    SELECT 1 UNION ALL SELECT n + 1 FROM sequence_numbers WHERE n < 50
) SELECT n FROM sequence_numbers;
INSERT INTO building (building_id, building_nm, building_addr, building_lessor_rrn, exist_elv, parking_capacity)
SELECT 800000+n, CONCAT('Directory ', n), 'Synthetic address', 'private-marker', 'Y', 4 FROM numbers;
INSERT INTO rooms (room_id,room_no,floor,room_size,building_id,rent_price)
VALUES (810001,101,1,30,800001,100);
INSERT INTO contract (user_id,room_id,contract_start,contract_end,rent_price,payment_day,
                      contract_st,lessor_nm,lessor_tel,lessor_addr,lessor_rrn)
VALUES ('timing-tenant',810001,CURDATE(),@day,100,1,'active','Test','000','Test','private-marker');

INSERT INTO common_space (space_id,space_nm,building_id,space_capacity,space_floor)
SELECT 810000+n, CONCAT('Meeting ', n), 800001, 8, 2 FROM numbers;
INSERT INTO space_reservations (building_id,space_id,user_id,sr_start_at,sr_end_at,sr_no_people,sr_st)
SELECT 800001, s.space_id, 'timing-tenant',
       TIMESTAMPADD(HOUR,h.hr,TIMESTAMPADD(DAY,1-n,@day)),
       TIMESTAMPADD(HOUR,h.hr+2,TIMESTAMPADD(DAY,1-n,@day)),1,h.st
FROM common_space s CROSS JOIN numbers
CROSS JOIN (
    SELECT 10 hr, 'requested' st UNION ALL SELECT 12,'confirmed'
    UNION ALL SELECT 14,'cancelled' UNION ALL SELECT 16,'ended'
) h
WHERE s.building_id=800001 AND n<=30;

INSERT INTO files(file_id,file_parent_type,file_parent_id,file_path,origin_filename,
                  rename_filename,file_size,file_type,sort_order,delete_yn)
SELECT parent.file_id + n*10 + f.num, parent.kind, parent.parent_id+n, 'fixture/', 'file', 'file',
       8, f.ext, f.pos, f.deleted
FROM numbers CROSS JOIN (
    SELECT 900000 file_id, 'BUILDING' kind, 800000 parent_id UNION ALL SELECT 910000,'SPACE',810000
) parent CROSS JOIN (
    SELECT 1 num, '.png' ext, 0 pos, 'Y' deleted UNION ALL SELECT 2,'.pdf',0,'N'
    UNION ALL SELECT 3,'.png',3,'N' UNION ALL SELECT 4,'.WEBP',1,'N'
    UNION ALL SELECT 5,'.jpg',1,'N' UNION ALL SELECT 6,'.jpeg',2,'N'
) f;
SELECT @day;
