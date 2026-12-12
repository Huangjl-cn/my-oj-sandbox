package com.hjl.ojcodesandbox.controller;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import javax.servlet.Filter;
import javax.servlet.FilterChain;
import javax.servlet.ServletException;
import javax.servlet.ServletRequest;
import javax.servlet.ServletResponse;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.concurrent.Semaphore;

/**
 * 同时处理的执行请求最多 codesandbox.max-concurrent-requests 个（默认 4），多出来的直接返回 503，不读请求体。
 *
 * <p>排在验签之前：验签要先把请求体（最多 40MB）读进内存，沙箱的堆只有 192MB，不能来多少接多少。
 * 后端正常最多同时发 2 个（判题和标程运行共用 2 个名额），后端等超时了、沙箱这边还在跑的时候会多几个；
 * 后端把 503 当作沙箱暂时没给出结果，提交退回排队，等一会儿再派。
 */
@Component
@Order(0)
public class ExecutionLimitFilter implements Filter {

    private static final String EXECUTE_PATH = "/executeCode";

    private static final String EXECUTE_V2_PATH = "/v2/executeCode";

    private final Semaphore permits;

    public ExecutionLimitFilter(@Value("${codesandbox.max-concurrent-requests:4}") int maxConcurrentRequests) {
        if (maxConcurrentRequests <= 0) {
            throw new IllegalArgumentException("codesandbox.max-concurrent-requests 必须 > 0");
        }
        this.permits = new Semaphore(maxConcurrentRequests);
    }

    @Override
    public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
            throws IOException, ServletException {
        String path = ((HttpServletRequest) request).getRequestURI();
        if (!EXECUTE_PATH.equals(path) && !EXECUTE_V2_PATH.equals(path)) {
            chain.doFilter(request, response);
            return;
        }
        if (!permits.tryAcquire()) {
            HttpServletResponse httpResponse = (HttpServletResponse) response;
            httpResponse.setStatus(HttpServletResponse.SC_SERVICE_UNAVAILABLE);
            httpResponse.setContentType("application/json;charset=UTF-8");
            httpResponse.getWriter().write("{\"code\":503,\"message\":\"sandbox busy\"}");
            return;
        }
        try {
            chain.doFilter(request, response);
        } finally {
            permits.release();
        }
    }
}
