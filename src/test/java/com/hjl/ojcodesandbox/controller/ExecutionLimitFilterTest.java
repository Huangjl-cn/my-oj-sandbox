package com.hjl.ojcodesandbox.controller;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import javax.servlet.FilterChain;
import javax.servlet.ServletException;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ExecutionLimitFilterTest {

    @Test
    void turnsAwayExecutionsBeyondTheLimitWithoutReadingThem() throws Exception {
        ExecutionLimitFilter filter = new ExecutionLimitFilter(1);
        MockHttpServletResponse busy = new MockHttpServletResponse();
        AtomicInteger reached = new AtomicInteger();

        // 第一个还在处理时第二个进来：直接 503，不往下走
        FilterChain first = (request, response) -> {
            reached.incrementAndGet();
            filter.doFilter(execute(), busy, (inner, innerResponse) -> reached.incrementAndGet());
        };
        MockHttpServletResponse ok = new MockHttpServletResponse();
        filter.doFilter(execute(), ok, first);

        assertEquals(200, ok.getStatus());
        assertEquals(503, busy.getStatus());
        assertTrue(busy.getContentAsString().contains("sandbox busy"));
        assertEquals(1, reached.get());

        // 处理完名额就还回去了
        MockHttpServletResponse next = new MockHttpServletResponse();
        filter.doFilter(execute(), next, (request, response) -> reached.incrementAndGet());
        assertEquals(200, next.getStatus());
        assertEquals(2, reached.get());
    }

    @Test
    void givesThePermitBackWhenTheRequestFails() throws Exception {
        ExecutionLimitFilter filter = new ExecutionLimitFilter(1);

        assertThrows(ServletException.class, () -> filter.doFilter(execute(), new MockHttpServletResponse(),
                (request, response) -> {
                    throw new ServletException("boom");
                }));

        MockHttpServletResponse next = new MockHttpServletResponse();
        filter.doFilter(execute(), next, (request, response) -> { });
        assertEquals(200, next.getStatus());
    }

    @Test
    void letsOtherPathsThroughEvenWhenFull() throws Exception {
        ExecutionLimitFilter filter = new ExecutionLimitFilter(1);
        AtomicInteger health = new AtomicInteger();

        filter.doFilter(execute(), new MockHttpServletResponse(), (request, response) ->
                filter.doFilter(new MockHttpServletRequest("GET", "/health"), new MockHttpServletResponse(),
                        (inner, innerResponse) -> health.incrementAndGet()));

        assertEquals(1, health.get());
    }

    @Test
    void countsTheV2EndpointToo() throws Exception {
        ExecutionLimitFilter filter = new ExecutionLimitFilter(1);
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(new MockHttpServletRequest("POST", "/v2/executeCode"), new MockHttpServletResponse(),
                (request, ignored) -> {
                    try {
                        filter.doFilter(new MockHttpServletRequest("POST", "/v2/executeCode"), response,
                                (inner, innerResponse) -> {
                                });
                    } catch (Exception e) {
                        throw new IllegalStateException(e);
                    }
                });

        assertEquals(503, response.getStatus());
    }

    @Test
    void rejectsANonPositiveLimit() {
        assertThrows(IllegalArgumentException.class, () -> new ExecutionLimitFilter(0));
    }

    private static MockHttpServletRequest execute() {
        return new MockHttpServletRequest("POST", "/executeCode");
    }
}
