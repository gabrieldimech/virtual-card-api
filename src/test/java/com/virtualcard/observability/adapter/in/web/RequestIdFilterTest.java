package com.virtualcard.observability.adapter.in.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.MDC;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class RequestIdFilterTest {

    private final RequestIdFilter filter = new RequestIdFilter();
    private final MockHttpServletRequest request = new MockHttpServletRequest();
    private final MockHttpServletResponse response = new MockHttpServletResponse();
    private final AtomicReference<String> idDuringRequest = new AtomicReference<>();
    private final FilterChain chain = (req, res) -> idDuringRequest.set(MDC.get("requestId"));

    @Test
    void keepsTheCallersId() throws Exception {
        request.addHeader("X-Request-Id", "order-42.retry_1");

        filter.doFilter(request, response, chain);

        assertThat(idDuringRequest).hasValue("order-42.retry_1");
        assertThat(response.getHeader("X-Request-Id")).isEqualTo("order-42.retry_1");
        assertThat(MDC.get("requestId")).isNull();
    }

    @Test
    void createsAnIdWhenThereIsNone() throws Exception {
        filter.doFilter(request, response, chain);

        assertGeneratedId();
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "has space", "line\nbreak", "12345678901234567890123456789012345678901234567890123456789012345"})
    void replacesAnUnacceptableId(String received) throws Exception {
        request.addHeader("X-Request-Id", received);

        filter.doFilter(request, response, chain);

        assertGeneratedId();
    }

    @Test
    void clearsTheIdWhenTheRequestFails() {
        FilterChain failing = (req, res) -> {
            throw new ServletException("boom");
        };

        assertThatThrownBy(() -> filter.doFilter(request, response, failing)).hasMessage("boom");

        assertThat(MDC.get("requestId")).isNull();
    }

    private void assertGeneratedId() {
        String id = response.getHeader("X-Request-Id");
        assertThat(UUID.fromString(id)).hasToString(id);
        assertThat(idDuringRequest).hasValue(id);
    }
}
