package com.beanvisionary.common;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * Identity of a chat request for deduplication and idempotency.
 * <p>
 * The requestId is chosen by the client, so it is only unique within its session: the same id sent from two sessions
 * is two different requests. Every deduplication key (gateway, ai-service, tool-service, MCP idempotency key) is built
 * from {@link #scope(String, String)}.
 */
public final class RequestKeys {

    private RequestKeys() {
    }

    /** {@code <sessionId>/<requestId>}; a missing session is {@code default}, as in the gateway. */
    public static String scope(String sessionId, String requestId) {
        return (sessionId == null || sessionId.isBlank() ? "default" : sessionId) + "/" + requestId;
    }

    /** SHA-256 of a payload (hex), used to detect a requestId reused for a different question. */
    public static String fingerprint(String payload) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest((payload == null ? "" : payload).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }
}
