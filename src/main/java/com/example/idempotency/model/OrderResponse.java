package com.example.idempotency.model;

import java.math.BigDecimal;
import java.time.Instant;

public class OrderResponse {

    private String orderId;
    private String productId;
    private int quantity;
    private BigDecimal amount;
    private String status;
    private Instant createdAt;

    public OrderResponse(String orderId, String productId, int quantity,
                         BigDecimal amount, String status, Instant createdAt) {
        this.orderId = orderId;
        this.productId = productId;
        this.quantity = quantity;
        this.amount = amount;
        this.status = status;
        this.createdAt = createdAt;
    }

    public String getOrderId() { return orderId; }
    public String getProductId() { return productId; }
    public int getQuantity() { return quantity; }
    public BigDecimal getAmount() { return amount; }
    public String getStatus() { return status; }
    public Instant getCreatedAt() { return createdAt; }
}
