package com.beanvisionary.mcp.tools;

import java.util.List;

public record Order(String orderId, String status, double total, List<OrderItem> items) {
}
