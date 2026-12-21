package org.myweb.uniplace.domain.commerce.api.dto.request;

import java.util.List;

public record CartBatchRequest(Integer buildingId, List<Item> items, String expectedRevision, boolean replaceExisting) {
    public record Item(Integer prodId, Integer quantity) {}
}
