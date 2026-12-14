package org.myweb.uniplace.domain.buildingaccess;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;

import static org.assertj.core.api.Assertions.assertThat;

@Testcontainers(disabledWithoutDocker = true)
class BuildingAccessMigrationMySqlTest {
    @Container static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4");

    @Test
    void upgradeResolvesEachSpaceTypeAndPreservesOwnersFilesAndTimestampsWithoutGrantingAccess() {
        var source = new DriverManagerDataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword());
        Flyway.configure().dataSource(source).target("29").load().migrate();
        var db = new JdbcTemplate(source);
        db.update("""
                INSERT INTO users(user_id,user_nm,user_email,user_pwd,user_birth,user_tel,user_role)
                VALUES ('migration-reader','Reader','v30@example.invalid','fixture','2000-01-01','01099992210','tenant')
                """);
        db.update("INSERT INTO building(building_id,building_nm,building_addr) VALUES (94001,'North','N'),(94002,'South','S')");
        db.update("""
                INSERT INTO rooms(room_id,room_no,floor,room_size,building_id,rent_price,delete_yn) VALUES
                (94001,11,1,30,94002,350000,'N'),(94002,12,1,30,94002,350000,'Y')
                """);
        db.update("INSERT INTO common_space(space_id,space_nm,building_id,space_floor) VALUES (94001,'Hall',94001,1)");
        db.update("""
                INSERT INTO files(file_id,file_parent_type,file_parent_id,file_path,origin_filename,rename_filename,file_size,file_type)
                VALUES (94001,'INSPECTION',0,'private','test.png','test.png',4,'png'),
                       (94002,'CONTRACT',94001,'private','test.pdf','test.pdf',4,'pdf')
                """);
        db.update("""
                INSERT INTO contract(contract_id,user_id,room_id,contract_start,contract_end,rent_price,payment_day,
                        lessor_nm,lessor_tel,lessor_addr,lessor_rrn,contract_pdf_file_id,updated_at)
                VALUES (94001,'migration-reader',94001,'2035-01-01','2035-06-01',350000,5,
                        'private','000','private','000000-0000000',94002,'2020-02-01 11:22:33')
                """);
        db.update("""
                INSERT INTO inspection(space_type,space_id,inspector_id,after_file_id,updated_at) VALUES
                ('building',94001,'migration-reader',94001,'2020-02-01 11:22:33'),
                ('room',94001,'migration-reader',94001,'2020-02-01 11:22:33'),
                ('common_space',94001,'migration-reader',94001,'2020-02-01 11:22:33'),
                ('room',94002,'migration-reader',94001,'2020-02-01 11:22:33'),
                ('building',94003,'migration-reader',94001,'2020-02-01 11:22:33')
                """);

        var latest = Flyway.configure().dataSource(source).load();
        latest.migrate();
        latest.validate();
        assertThat(db.queryForObject("SELECT COUNT(*) FROM building_delegation", Integer.class)).isZero();
        assertThat(db.queryForObject("""
                SELECT access_building_id FROM contract WHERE contract_id=94001 AND user_id='migration-reader'
                AND contract_pdf_file_id=94002 AND updated_at='2020-02-01 11:22:33'
                """, Integer.class)).isEqualTo(94002);
        assertThat(db.queryForList("""
                SELECT access_building_id FROM inspection WHERE after_file_id=94001 AND updated_at='2020-02-01 11:22:33'
                ORDER BY inspection_id
                """, Integer.class)).containsExactly(94001, 94002, 94001, null, null);
    }
}
