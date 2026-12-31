package com.kb.security;

import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

class RequestIdFilterTest {

    private final RequestIdFilter filter = new RequestIdFilter();

    @Test
    void generatesRequestIdAndCleansUpMdc() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/kbs");
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicReference<String> observedMdc = new AtomicReference<>();

        filter.doFilter(request, response, (req, res) -> observedMdc.set(MDC.get(RequestIdFilter.MDC_KEY)));

        String headerId = response.getHeader(RequestIdFilter.HEADER_NAME);
        assertThat(headerId).isNotBlank().matches("^[a-f0-9]{16}$");
        assertThat(observedMdc.get()).isEqualTo(headerId);
        assertThat(request.getAttribute(RequestIdFilter.MDC_KEY)).isEqualTo(headerId);
        assertThat(MDC.get(RequestIdFilter.MDC_KEY)).isNull();
    }

    @Test
    void propagatesSafeIncomingRequestId() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/kbs");
        request.addHeader(RequestIdFilter.HEADER_NAME, "client-req_2026.01");
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, new MockFilterChain());

        assertThat(response.getHeader(RequestIdFilter.HEADER_NAME)).isEqualTo("client-req_2026.01");
        assertThat(MDC.get(RequestIdFilter.MDC_KEY)).isNull();
    }

    @Test
    void replacesUnsafeIncomingRequestId() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/kbs");
        request.addHeader(RequestIdFilter.HEADER_NAME, "bad\nid with spaces");
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, new MockFilterChain());

        String headerId = response.getHeader(RequestIdFilter.HEADER_NAME);
        assertThat(headerId).isNotEqualTo("bad\nid with spaces").matches("^[a-f0-9]{16}$");
    }
}
