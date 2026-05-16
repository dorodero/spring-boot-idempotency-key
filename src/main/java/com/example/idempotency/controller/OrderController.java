package com.example.idempotency.controller;

import com.example.idempotency.model.OrderRequest;
import com.example.idempotency.model.OrderResponse;
import com.example.idempotency.service.OrderService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

/**
 * 注文 REST API コントローラー。
 *
 * 冪等性の制御は IdempotencyFilter が担うため、
 * このコントローラーは通常通りビジネスロジックを書くだけでよい。
 *
 * 使い方:
 *   POST /api/orders
 *   Headers: Idempotency-Key: <UUID>
 *   Body: { "productId": "P001", "quantity": 2, "amount": 5000 }
 */
@RestController
@RequestMapping("/api/orders")
public class OrderController {

    private final OrderService orderService;

    public OrderController(OrderService orderService) {
        this.orderService = orderService;
    }

    @PostMapping
    public ResponseEntity<OrderResponse> createOrder(@Valid @RequestBody OrderRequest request) {
        OrderResponse response = orderService.createOrder(request);
        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }
}
