// Repository
// 경로: org/myweb/uniplace/domain/property/repository/SpaceRepository.java
package org.myweb.uniplace.domain.property.repository;

import java.util.Optional;
import org.myweb.uniplace.domain.property.domain.entity.CommonSpace;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Slice;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

@Repository
public interface SpaceRepository extends JpaRepository<CommonSpace, Integer> {

    Optional<CommonSpace> findBySpaceIdAndBuilding_BuildingId(Integer spaceId, Integer buildingId);

    // The building has already been authorized. No space options or attachments are needed.
    record ScheduleSpace(Integer spaceId, String spaceNm, Integer spaceCapacity) {}

    Page<ScheduleSpace> findByBuilding_BuildingId(Integer buildingId, Pageable pageable);

    Optional<ScheduleSpace> findScheduleBySpaceIdAndBuilding_BuildingId(Integer spaceId, Integer buildingId);

    Page<ScheduleSpace> findByBuilding_BuildingIdAndSpaceNmContainingIgnoreCase(
            Integer buildingId, String spaceNm, Pageable pageable);

    @Query("""
            select s from CommonSpace s
            where s.building.buildingId = :buildingId
              and (:people is null or s.spaceCapacity is null or s.spaceCapacity >= :people)
            order by s.spaceId desc
            """)
    Slice<CommonSpace> findBookingCandidates(@Param("buildingId") Integer buildingId,
            @Param("people") Integer people, Pageable pageable);

    @Query(
        value = """
            select s
              from CommonSpace s
              join s.building b
             where
                   (:buildingId is null or b.buildingId = :buildingId)
               and (:buildingNm is null or :buildingNm = '' or lower(b.buildingNm) like lower(concat('%', :buildingNm, '%')))
               and (:buildingAddr is null or :buildingAddr = '' or lower(b.buildingAddr) like lower(concat('%', :buildingAddr, '%')))
               and (:minParkingCapacity is null or b.parkingCapacity >= :minParkingCapacity)

               and (:spaceNm is null or :spaceNm = '' or lower(s.spaceNm) like lower(concat('%', :spaceNm, '%')))
               and (:spaceFloor is null or s.spaceFloor = :spaceFloor)

               and (:minSpaceCapacity is null or s.spaceCapacity >= :minSpaceCapacity)
               and (:maxSpaceCapacity is null or s.spaceCapacity <= :maxSpaceCapacity)

               and (:spaceOptions is null or :spaceOptions = '' or lower(s.spaceOptions) like lower(concat('%', :spaceOptions, '%')))
            """,
        countQuery = """
            select count(s)
              from CommonSpace s
              join s.building b
             where
                   (:buildingId is null or b.buildingId = :buildingId)
               and (:buildingNm is null or :buildingNm = '' or lower(b.buildingNm) like lower(concat('%', :buildingNm, '%')))
               and (:buildingAddr is null or :buildingAddr = '' or lower(b.buildingAddr) like lower(concat('%', :buildingAddr, '%')))
               and (:minParkingCapacity is null or b.parkingCapacity >= :minParkingCapacity)

               and (:spaceNm is null or :spaceNm = '' or lower(s.spaceNm) like lower(concat('%', :spaceNm, '%')))
               and (:spaceFloor is null or s.spaceFloor = :spaceFloor)

               and (:minSpaceCapacity is null or s.spaceCapacity >= :minSpaceCapacity)
               and (:maxSpaceCapacity is null or s.spaceCapacity <= :maxSpaceCapacity)

               and (:spaceOptions is null or :spaceOptions = '' or lower(s.spaceOptions) like lower(concat('%', :spaceOptions, '%')))
            """
    )
    Page<CommonSpace> searchWithFilters(
            @Param("buildingId") Integer buildingId,
            @Param("buildingNm") String buildingNm,
            @Param("buildingAddr") String buildingAddr,
            @Param("minParkingCapacity") Integer minParkingCapacity,

            @Param("spaceNm") String spaceNm,
            @Param("spaceFloor") Integer spaceFloor,

            @Param("minSpaceCapacity") Integer minSpaceCapacity,
            @Param("maxSpaceCapacity") Integer maxSpaceCapacity,

            @Param("spaceOptions") String spaceOptions,

            Pageable pageable
    );
    int countByBuilding_BuildingId(Integer buildingId);
}
