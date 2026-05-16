package com.example.idempotency.service;

import com.example.idempotency.model.OrderRequest;
import com.example.idempotency.model.OrderResponse;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.UUID;

/** 注文業務ロジック（冪等性の制御はフィルター側で行う）。 */
@Service
public class OrderService {

    public OrderResponse createOrder(OrderRequest request) {
        // 実際にはDBへの保存や外部サービス呼び出しが入る
        // ここでは UUID を発行してそのまま返す
        String orderId = UUID.randomUUID().toString();

        return new OrderResponse(
                orderId,
                request.getProductId(),
                request.getQuantity(),
                request.getAmount(),
                "CREATED",
                Instant.now()
        );
    }
}
