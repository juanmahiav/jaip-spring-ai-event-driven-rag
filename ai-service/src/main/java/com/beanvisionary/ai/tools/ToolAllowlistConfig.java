package com.beanvisionary.ai.tools;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.mcp.McpToolFilter;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.List;
import java.util.Set;

/**
 * Least privilege at prompt level: only allowlisted MCP tools are offered to the model. tool-service enforces the
 * same allowlist again before executing, so a hallucinated tool name is rejected and audited.
 */
@Configuration
public class ToolAllowlistConfig {

    private static final Logger log = LoggerFactory.getLogger(ToolAllowlistConfig.class);

    @Bean
    McpToolFilter allowlistedTools(@Value("${app.tools.allowed}") List<String> allowed) {
        // Blank entries are ignored, so an empty allowlist offers no tools to the model.
        Set<String> names = allowed.stream().map(String::trim).filter(n -> !n.isEmpty())
                .collect(java.util.stream.Collectors.toUnmodifiableSet());
        return (connection, tool) -> {
            boolean ok = names.contains(tool.name());
            if (!ok) {
                log.info("MCP tool '{}' hidden from the model: not in app.tools.allowed", tool.name());
            }
            return ok;
        };
    }
}
