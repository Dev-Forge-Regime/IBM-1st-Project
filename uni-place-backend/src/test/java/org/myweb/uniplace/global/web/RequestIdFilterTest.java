package org.myweb.uniplace.global.web;

import jakarta.servlet.ServletException;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RequestIdFilterTest {
    private final RequestIdFilter filter = new RequestIdFilter();

    @Test
    void returnsTheRequestIdAndRestoresThePreviousContextOnFailure() {
        var request = new MockHttpServletRequest("GET", "/rooms");
        var response = new MockHttpServletResponse();
        request.addHeader(RequestIdFilter.HEADER, "browser-trace_1");

        try (var ignored = MDC.putCloseable(RequestIdFilter.MDC_KEY, "outer")) {
            assertThatThrownBy(() -> filter.doFilter(request, response, (incoming, outgoing) -> {
                assertThat(MDC.get(RequestIdFilter.MDC_KEY)).isEqualTo("browser-trace_1");
                throw new ServletException("synthetic failure");
            })).isInstanceOf(ServletException.class);
            assertThat(MDC.get(RequestIdFilter.MDC_KEY)).isEqualTo("outer");
        }
        assertThat(response.getHeader(RequestIdFilter.HEADER)).isEqualTo("browser-trace_1");
    }

    @Test
    void replacesMissingMalformedAndDuplicateHeaders() throws Exception {
        var missing = new MockHttpServletRequest();
        var malformed = new MockHttpServletRequest();
        malformed.addHeader(RequestIdFilter.HEADER, "a".repeat(65));
        var duplicate = new MockHttpServletRequest();
        duplicate.addHeader(RequestIdFilter.HEADER, "first");
        duplicate.addHeader(RequestIdFilter.HEADER, "second");

        for (var request : new MockHttpServletRequest[]{missing, malformed, duplicate}) {
            var response = new MockHttpServletResponse();
            filter.doFilter(request, response, (incoming, outgoing) ->
                    assertThat(MDC.get(RequestIdFilter.MDC_KEY)).matches("[a-f0-9-]{36}"));
            assertThat(response.getHeader(RequestIdFilter.HEADER)).matches("[a-f0-9-]{36}");
            assertThat(MDC.get(RequestIdFilter.MDC_KEY)).isNull();
        }
    }
}
