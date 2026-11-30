package com.beanvisionary.tool;

import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import io.micrometer.tracing.propagation.Propagator;
import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.transport.customizer.McpSyncHttpClientRequestCustomizer;
import io.modelcontextprotocol.common.McpTransportContext;
import org.springframework.ai.mcp.customizer.McpClientCustomizer;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.HashMap;
import java.util.Map;

/**
 * Propagates the current trace (W3C {@code traceparent}) to the MCP server.
 * <p>
 * The MCP client sends HTTP requests from its own threads, so the trace context is captured on the calling thread
 * by a transport context provider and written as headers by a request customizer.
 */
@Configuration
public class McpTracingConfig {

    static final String TRACE_HEADERS = "trace-headers";

    @Bean
    McpClientCustomizer<McpClient.SyncSpec> traceContextCapture(ObjectProvider<Tracer> tracer,
                                                                ObjectProvider<Propagator> propagator) {
        return (name, spec) -> spec.transportContextProvider(() -> {
            Tracer t = tracer.getIfAvailable();
            Propagator p = propagator.getIfAvailable();
            Span span = t == null ? null : t.currentSpan();
            if (span == null || p == null) {
                return McpTransportContext.EMPTY;
            }
            Map<String, String> headers = new HashMap<>();
            p.inject(span.context(), headers, Map::put);
            return McpTransportContext.create(Map.of(TRACE_HEADERS, headers));
        });
    }

    @Bean
    McpSyncHttpClientRequestCustomizer traceHeaders() {
        return (builder, method, uri, body, context) -> {
            if (context != null && context.get(TRACE_HEADERS) instanceof Map<?, ?> headers) {
                headers.forEach((k, v) -> builder.setHeader(k.toString(), v.toString()));
            }
        };
    }
}
