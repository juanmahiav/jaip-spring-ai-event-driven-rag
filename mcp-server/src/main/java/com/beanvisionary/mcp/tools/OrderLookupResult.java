package com.beanvisionary.mcp.tools;

/** Result of {@code lookupOrder}. {@code order} is null when {@code found} is false. */
public record OrderLookupResult(String orderId, boolean found, Order order) {
}
