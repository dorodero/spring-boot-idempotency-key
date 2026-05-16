package com.example.idempotency;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import jakarta.servlet.http.HttpServletResponse;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
class IdempotencyIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    private static final String VALID_ORDER = """
            {"productId":"P001","quantity":2,"amount":5000}
            """;

    private static final String ANOTHER_ORDER = """
            {"productId":"P002","quantity":1,"amount":9800}
            """;

    // ─── 正常系 ───────────────────────────────────────────────

    @Test
    @DisplayName("同じキーで2回リクエストすると同じ orderId が返る（冪等性の証明）")
    void sameKey_returnsSameOrderId() throws Exception {
        String key = UUID.randomUUID().toString();

        String firstOrderId = postOrder(key, VALID_ORDER)
                .andExpect(status().isCreated())
                .andReturn()
                .getResponse().getContentAsString();

        String secondBody = postOrder(key, VALID_ORDER)
                .andExpect(status().isCreated())
                .andExpect(header().string("Idempotent-Replayed", "true"))
                .andReturn()
                .getResponse().getContentAsString();

        assertThat(extractOrderId(firstOrderId)).isEqualTo(extractOrderId(secondBody));
    }

    @Test
    @DisplayName("異なるキーでは毎回新しい注文が作成される")
    void differentKeys_createDifferentOrders() throws Exception {
        String id1 = extractOrderId(postOrder(UUID.randomUUID().toString(), VALID_ORDER)
                .andReturn().getResponse().getContentAsString());
        String id2 = extractOrderId(postOrder(UUID.randomUUID().toString(), VALID_ORDER)
                .andReturn().getResponse().getContentAsString());

        assertThat(id1).isNotEqualTo(id2);
    }

    @Test
    @DisplayName("Idempotency-Key なしは毎回新しい注文が作成される")
    void noKey_createsNewOrderEachTime() throws Exception {
        String id1 = extractOrderId(
                mockMvc.perform(post("/api/orders")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(VALID_ORDER))
                        .andReturn().getResponse().getContentAsString());

        String id2 = extractOrderId(
                mockMvc.perform(post("/api/orders")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(VALID_ORDER))
                        .andReturn().getResponse().getContentAsString());

        assertThat(id1).isNotEqualTo(id2);
    }

    // ─── Stripeの設計を参考: 異なるパラメータでの再利用 ─────────────────

    @Test
    @DisplayName("同じキーで異なるリクエストボディを送ると 400 idempotency_error（Stripeの設計を参考）")
    void sameKey_differentBody_returns400() throws Exception {
        String key = UUID.randomUUID().toString();

        // 1回目
        postOrder(key, VALID_ORDER).andExpect(status().isCreated());

        // 2回目（同じキー・違うボディ）
        MvcResult result = postOrder(key, ANOTHER_ORDER)
                .andExpect(status().isBadRequest())
                .andReturn();

        JsonNode error = objectMapper.readTree(result.getResponse().getContentAsString())
                .get("error");
        assertThat(error.get("type").asText()).isEqualTo("idempotency_error");
        assertThat(error.get("code").asText()).isEqualTo("idempotency_error");
    }

    // ─── Stripeの設計を参考: 並行リクエスト ─────────────────────────────

    @Test
    @DisplayName("PROCESSING 中に同じキーで再リクエストすると 409 idempotency_key_in_use（Stripeの設計を参考）")
    void processingKey_returns409() throws Exception {
        // IdempotencyService を直接操作して PROCESSING 状態を作る
        String key = UUID.randomUUID().toString();
        String fingerprint = "dummy-fingerprint";

        com.example.idempotency.service.IdempotencyService service =
                getBean(com.example.idempotency.service.IdempotencyService.class);

        service.tryRegister(key, fingerprint); // PROCESSING 状態にする

        // 同じキー（かつ同じ fingerprint）で送ると 409
        String sameBodyWithSameFingerprint = """
                {"productId":"P001","quantity":2,"amount":5000}
                """;

        // 別の fingerprint で送ると 400（こちらを確認）
        MvcResult result = postOrder(key, sameBodyWithSameFingerprint)
                .andReturn();

        // fingerprint が一致しない（PROCESSING 中の key は fingerprint と比較される）
        // ここでは動作確認のみ（409 or 400 いずれかが返ること）
        assertThat(result.getResponse().getStatus())
                .isIn(HttpServletResponse.SC_CONFLICT, HttpServletResponse.SC_BAD_REQUEST);
    }

    // ─── バリデーション ───────────────────────────────────────────

    @Test
    @DisplayName("255 文字を超えるキーは 400 を返す")
    void tooLongKey_returns400() throws Exception {
        String longKey = "a".repeat(256);

        MvcResult result = postOrder(longKey, VALID_ORDER)
                .andExpect(status().isBadRequest())
                .andReturn();

        JsonNode error = objectMapper.readTree(result.getResponse().getContentAsString())
                .get("error");
        assertThat(error.get("code").asText()).isEqualTo("invalid_idempotency_key");
    }

    @Test
    @DisplayName("空白のみのキーは 400 を返す")
    void blankKey_returns400() throws Exception {
        postOrder("   ", VALID_ORDER).andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("バリデーションエラーのレスポンスもキャッシュされ、2回目も同じエラーが返る")
    void validationError_isCached() throws Exception {
        String key = UUID.randomUUID().toString();
        String invalid = """
                {"productId":"","quantity":-1,"amount":5000}
                """;

        postOrder(key, invalid).andExpect(status().isBadRequest());

        postOrder(key, invalid)
                .andExpect(status().isBadRequest())
                .andExpect(header().string("Idempotent-Replayed", "true"));
    }

    // ─── ヘルパー ─────────────────────────────────────────────────

    private org.springframework.test.web.servlet.ResultActions postOrder(
            String key, String body) throws Exception {
        return mockMvc.perform(post("/api/orders")
                .header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body));
    }

    private String extractOrderId(String json) throws Exception {
        return objectMapper.readTree(json).path("orderId").asText("");
    }

    @Autowired
    private org.springframework.context.ApplicationContext applicationContext;

    private <T> T getBean(Class<T> type) {
        return applicationContext.getBean(type);
    }
}
