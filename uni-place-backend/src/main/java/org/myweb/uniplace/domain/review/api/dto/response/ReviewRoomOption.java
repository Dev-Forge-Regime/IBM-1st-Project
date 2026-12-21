package org.myweb.uniplace.domain.review.api.dto.response;

/** A resident's room and their own review, if already written. */
public record ReviewRoomOption(Integer roomId, String buildingNm, Integer roomNo, Integer reviewId) {}
