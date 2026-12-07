package org.myweb.uniplace.domain.reservation.domain;

public final class TourContact {

    private TourContact() {
    }

    public static String normalize(String phone) {
        return phone == null ? null : phone.replace("-", "").replace(" ", "");
    }
}
