package org.myweb.uniplace.domain.property.repository;

import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.junit.jupiter.api.Test;
import org.myweb.uniplace.domain.file.application.FileService;
import org.myweb.uniplace.domain.property.api.BuildingController;
import org.myweb.uniplace.domain.property.api.dto.response.BuildingSummaryResponse;
import org.myweb.uniplace.domain.property.application.BuildingServiceImpl;
import org.myweb.uniplace.domain.property.application.RoomService;
import org.myweb.uniplace.domain.property.application.SpaceService;
import org.myweb.uniplace.global.storage.StorageService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

@DataJpaTest(showSql = false)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Testcontainers(disabledWithoutDocker = true)
class BuildingListingMySqlTest {
    @Container static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4");
    @Autowired BuildingRepository repository;
    @Autowired JdbcTemplate db;
    @Autowired EntityManagerFactory factory;

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", MYSQL::getJdbcUrl);
        registry.add("spring.datasource.username", MYSQL::getUsername);
        registry.add("spring.datasource.password", MYSQL::getPassword);
    }

    @Test void returnsOneVisibleImagePerBuildingBeforePagingWithoutLoadingPrivateEntities() {
        db.update("""
                INSERT INTO building(building_id,building_nm,building_addr,building_lessor_rrn,
                                     parking_capacity,exist_elv,delete_yn) VALUES
                (95001,'Gallery B','North','z',2,'Y','N'),
                (95002,'Gallery A','North','a',1,'N','N'),
                (95003,'Gallery C','North','x',5,'Y','Y')
                """);
        db.update("""
                INSERT INTO files(file_id,file_parent_type,file_parent_id,file_path,origin_filename,
                                  rename_filename,file_size,file_type,sort_order,delete_yn) VALUES
                (95101,'BUILDING',95001,'B/','a','a',1,'.png',0,'Y'),
                (95102,'BUILDING',95001,'B/','b','b',1,'.pdf',0,'N'),
                (95103,'BUILDING',95001,'B/','c','c',1,'.jpg',3,'N'),
                (95104,'BUILDING',95001,'B/','d','d',1,'.WEBP',2,'N'),
                (95105,'BUILDING',95001,'B/','e','e',1,'.png',2,'N'),
                (95106,'CONTRACT',95002,'C/','f','f',1,'.png',0,'N')
                """);
        var files = mock(FileService.class);
        var storage = mock(StorageService.class);
        when(storage.resolveViewUrl(95104, "B/", "d")).thenReturn("https://static.example.invalid/B/d");
        var service = new BuildingServiceImpl(repository, files, storage);
        var stats = factory.unwrap(SessionFactory.class).getStatistics();
        boolean enabled = stats.isStatisticsEnabled();
        stats.setStatisticsEnabled(true);
        try {
            long before = stats.getPrepareStatementCount();
            long loaded = stats.getEntityLoadCount();
            var page = service.searchPage(PageRequest.of(0, 2, Sort.Direction.DESC, "buildingId"));
            assertThat(stats.getPrepareStatementCount() - before).isEqualTo(2L);
            assertThat(stats.getEntityLoadCount() - loaded).isZero();
            assertThat(page.getContent()).extracting(BuildingSummaryResponse::getBuildingId).containsExactly(95002, 95001);
            assertThat(page.getContent().getFirst().getThumbFileId()).isNull();
            assertThat(page.getContent().getFirst().getThumbUrl()).isNull();
            var gallery = page.getContent().getLast();
            assertThat(gallery.getThumbFileId()).isEqualTo(95104);
            assertThat(gallery.getThumbUrl()).isEqualTo("https://static.example.invalid/B/d");
            verify(storage).resolveViewUrl(95104, "B/", "d");
            verifyNoMoreInteractions(storage);
            verifyNoInteractions(files);
        } finally {
            stats.setStatisticsEnabled(enabled);
        }
        var second = service.searchPageWithFilters(null, null, "GALLERY",
                PageRequest.of(1, 1, Sort.Direction.ASC, "buildingNm"));
        assertThat(second.getTotalElements()).isEqualTo(2);
        assertThat(second.getContent().getFirst().getBuildingId()).isEqualTo(95001);
        var filtered = service.searchPageWithFilters("Y", 2, "north", PageRequest.of(0, 10));
        assertThat(filtered.getContent()).extracting(BuildingSummaryResponse::getBuildingId).containsExactly(95001);
        var controller = new BuildingController(service, mock(RoomService.class), mock(SpaceService.class));
        var result = controller.list(1, 2, "buildingLessorRrn", "DESC");
        assertThat(result.getData().content()).extracting(BuildingSummaryResponse::getBuildingId)
                .containsExactly(95002, 95001);
    }
}
