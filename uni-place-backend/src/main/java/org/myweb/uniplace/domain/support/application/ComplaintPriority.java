package org.myweb.uniplace.domain.support.application;

import java.util.regex.Pattern;

final class ComplaintPriority {
    private ComplaintPriority() {}

    // Mirror the immediate safety checks in uniplace-ai. Urgent reports never wait on the network.
    private static final Pattern IMMEDIATE = Pattern.compile(
        "가스냄새가?(?:계속)?(?:납|났|난다|나(?:요|고|서|는|네요)|심|진동|느껴|[.!]|$)"
        + "|가스가?(?:새(?:요|고|는|어|나와)|샙니다|누(?:출|설)이?(?:의심|발생|사고|됐|되고|중|입니다|[.!]|$))"
        + "|화재가?발생(?!시|대비|예방|훈련|하지않|안|여부)|불이?(?:났|붙었)(?!을때|을경우)"
        + "|감전(?:됐|되었|당했)|의식이?없(?:어|습|는|고|다)");
    private static final Pattern NEGATED_SMELL = Pattern.compile("^(?:가스냄새)?가?(?:안나|안납|나지않|없)");
    private static final Pattern WHITESPACE = Pattern.compile("(?U)\\s+");

    static boolean urgent(String title, String content) {
        String heading = WHITESPACE.matcher(title == null ? "" : title).replaceAll("");
        String detail = WHITESPACE.matcher(content == null ? "" : content).replaceAll("");
        if (NEGATED_SMELL.matcher(detail).find()) {
            heading = heading.replaceFirst("가스냄새가?[.!]?$", "");
        }
        return IMMEDIATE.matcher(heading).find() || IMMEDIATE.matcher(detail).find();
    }
}
