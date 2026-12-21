package org.myweb.uniplace.domain.property.repository;

import java.math.BigDecimal;

public record BuildingListing(
        Integer buildingId, String buildingNm, String buildingAddr, String buildingDesc,
        String landCategory, BigDecimal buildSize, String buildingUsage, String existElv,
        Integer parkingCapacity, Integer fileId, String directory, String filename) {}
