// 경로: org/myweb/uniplace/domain/property/repository/BuildingRepository.java
package org.myweb.uniplace.domain.property.repository;

import java.util.List;
import java.util.Optional;

import org.myweb.uniplace.domain.property.domain.entity.Building;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

@Repository
public interface BuildingRepository extends JpaRepository<Building, Integer> {

    // ✅ 단건 조회 - 삭제되지 않은 건물만 (일반 사용자용)
    Optional<Building> findByBuildingIdAndDeleteYn(Integer buildingId, String deleteYn);

    // ✅ 이름 검색 - 삭제되지 않은 건물만 (RoomService.resolveBuildingByName 에서 사용)
    List<Building> findByBuildingNmAndDeleteYn(String buildingNm, String deleteYn);

    // MySQL 8.0.14+ can stop each lateral lookup at the first active image.
    // Keep the count independent of the number of attachments.
    String FILTERS = """
         where b.deleteYn = 'N'
           and (:existElv is null or b.existElv = :existElv)
           and (:minParking is null or b.parkingCapacity >= :minParking)
           and (:keyword is null or :keyword = ''
                or lower(b.buildingNm)   like lower(concat('%', :keyword, '%'))
                or lower(b.buildingAddr) like lower(concat('%', :keyword, '%')))
        """;

    @Query(value = """
        select new org.myweb.uniplace.domain.property.repository.BuildingListing(
            b.buildingId, b.buildingNm, b.buildingAddr, b.buildingDesc, b.landCategory,
            b.buildSize, b.buildingUsage, b.existElv, b.parkingCapacity,
            thumb.id, thumb.directory, thumb.filename)
          from Building b
          left join lateral (
            select f.fileId as id, f.filePath as directory, f.renameFilename as filename
              from UploadFile f
             where f.fileParentType = 'BUILDING' and f.fileParentId = b.buildingId and f.deleteYn = 'N'
               and lower(f.fileType) in ('.png', '.jpg', '.jpeg', '.gif', '.webp')
             order by f.sortOrder, f.fileId
             limit 1
          ) thumb
        """ + FILTERS, countQuery = "select count(b) from Building b " + FILTERS)
    Page<BuildingListing> searchWithFilters(
            @Param("existElv") String existElv,
            @Param("minParking") Integer minParking,
            @Param("keyword") String keyword,
            Pageable pageable);
}
