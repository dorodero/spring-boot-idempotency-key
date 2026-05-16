package com.example.idempotency.model;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;
import java.math.BigDecimal;

public class OrderRequest {

    @NotBlank(message = "商品IDは必須です")
    private String productId;

    @Positive(message = "数量は1以上を指定してください")
    private int quantity;

    @Positive(message = "金額は0より大きい値を指定してください")
    private BigDecimal amount;

    public String getProductId() { return productId; }
    public void setProductId(String productId) { this.productId = productId; }

    public int getQuantity() { return quantity; }
    public void setQuantity(int quantity) { this.quantity = quantity; }

    public BigDecimal getAmount() { return amount; }
    public void setAmount(BigDecimal amount) { this.amount = amount; }
}
