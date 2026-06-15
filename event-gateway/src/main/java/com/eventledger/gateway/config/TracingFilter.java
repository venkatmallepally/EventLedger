package com.eventledger.gateway.config;

import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import jakarta.servlet.*;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.MDC;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.io.IOException;

/**
 * Servlet filter that exposes the current Micrometer trace ID in:
 * - SLF4J MDC (so every log line in this request carries traceId)
 * - X-Trace-Id response header (so callers can correlate)
 */
@Component
@Order(1)
public class TracingFilter implements Filter {

    private final Tracer tracer;

    public TracingFilter(Tracer tracer) {
        this.tracer = tracer;
    }

    @Override
    public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
            throws IOException, ServletException {

        Span span = tracer.currentSpan();
        String traceId = (span != null) ? span.context().traceId() : "none";

        MDC.put("traceId", traceId);
        try {
            if (response instanceof HttpServletResponse httpResp) {
                httpResp.setHeader("X-Trace-Id", traceId);
            }
            chain.doFilter(request, response);
        } finally {
            MDC.remove("traceId");
        }
    }
}
