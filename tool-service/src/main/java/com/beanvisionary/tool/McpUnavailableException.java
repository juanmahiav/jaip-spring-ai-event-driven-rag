package com.beanvisionary.tool;

/** Tool discovery failed: the MCP server could not be reached, so an unknown tool name proves nothing. */
public class McpUnavailableException extends RuntimeException {

    public McpUnavailableException(String message) {
        super(message);
    }
}
