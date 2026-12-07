package org.myweb.uniplace.domain.property.api.dto.response;

import java.util.regex.Pattern;

final class LessorRrnMask {
    private static final Pattern FORMAT = Pattern.compile("([0-9]{6})-?(?:[0-9]{7}|\\*{7})");

    private LessorRrnMask() {
    }

    static String mask(String value) {
        if (value == null) {
            return null;
        }
        var matcher = FORMAT.matcher(value.strip());
        return matcher.matches() ? matcher.group(1) + "-*******" : null;
    }
}
