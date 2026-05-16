package com.example.idempotency.filter;

import com.example.idempotency.model.ApiError;
import com.example.idempotency.model.IdempotencyRecord;
import com.example.idempotency.model.RegistrationResult;
import com.example.idempotency.service.IdempotencyService;
import com.example.idempotency.util.FingerprintCalculator;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.*;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.util.ContentCachingResponseWrapper;

import java.io.IOException;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;

/**
 * Stripeの設計を参考にしたの Idempotency-Key フィルター。
 *
 * ┌──────────────────────────────────────────────────────────┐
 * │  リクエスト受信                                            │
 * │       │                                                   │
 * │       ├─ ヘッダーなし or POST 以外 → そのまま通過           │
 * │       │                                                   │
 * │       ├─ キー長 > 255 → 400 invalid_idempotency_key       │
 * │       │                                                   │
 * │       │  Fingerprint = SHA-256(method + uri + body)       │
 * │       │                                                   │
 * │       ├─ FINGERPRINT_MISMATCH  → 400 idempotency_error   │
 * │       ├─ ALREADY_PROCESSING   → 409 idempotency_key_in_use│
 * │       ├─ ALREADY_COMPLETED    → キャッシュ返却             │
 * │       │    (Idempotent-Replayed: true)                    │
 * │       └─ REGISTERED → 処理実行 → キャッシュ保存 → 返却     │
 * │             ※ 429 はキャッシュしない（Stripeの設計を参考にした）         │
 * └──────────────────────────────────────────────────────────┘
 */
@Component
public class IdempotencyFilter implements Filter {

    private static final Logger log = LoggerFactory.getLogger(IdempotencyFilter.class);
    static final String IDEMPOTENCY_KEY_HEADER = "Idempotency-Key";
    static final String IDEMPOTENT_REPLAYED_HEADER = "Idempotent-Replayed";
    static final int MAX_KEY_LENGTH = 255;

    private final IdempotencyService idempotencyService;
    private final FingerprintCalculator fingerprintCalculator;
    private final ObjectMapper objectMapper;

    public IdempotencyFilter(IdempotencyService idempotencyService,
                             FingerprintCalculator fingerprintCalculator,
                             ObjectMapper objectMapper) {
        this.idempotencyService = idempotencyService;
        this.fingerprintCalculator = fingerprintCalculator;
        this.objectMapper = objectMapper;
    }

    @Override
    public void doFilter(ServletRequest servletRequest, ServletResponse servletResponse,
                         FilterChain chain) throws IOException, ServletException {

        HttpServletRequest request = (HttpServletRequest) servletRequest;
        HttpServletResponse response = (HttpServletResponse) servletResponse;

        // POST 以外 or ヘッダーなしはそのまま通過
        String idempotencyKey = request.getHeader(IDEMPOTENCY_KEY_HEADER);
        if (!HttpMethod.POST.matches(request.getMethod()) || idempotencyKey == null) {
            chain.doFilter(request, response);
            return;
        }

        // --- バリデーション ---
        idempotencyKey = idempotencyKey.trim();
        if (idempotencyKey.isBlank() || idempotencyKey.length() > MAX_KEY_LENGTH) {
            writeError(response, HttpServletResponse.SC_BAD_REQUEST,
                    ApiError.invalidIdempotencyKey(
                            "Idempotency-Key は 1〜255 文字で指定してください。"));
            return;
        }

        // --- リクエストボディをキャッシュ（コントローラーでも読めるように） ---
        CachedBodyHttpServletRequest cachedRequest = new CachedBodyHttpServletRequest(request);

        // --- Fingerprint 計算 ---
        String fingerprint = fingerprintCalculator.calculate(
                request.getMethod(),
                request.getRequestURI(),
                cachedRequest.getCachedBody()
        );

        log.debug("冪等性チェック: key={}, fingerprint={}", idempotencyKey, fingerprint);

        // --- キー登録試行 ---
        RegistrationResult result = idempotencyService.tryRegister(idempotencyKey, fingerprint);

        switch (result) {
            case FINGERPRINT_MISMATCH -> {
                // 同じキーを異なるパラメータで使用している（Stripe: 400）
                writeError(response, HttpServletResponse.SC_BAD_REQUEST,
                        ApiError.idempotencyKeyMismatch());
                return;
            }
            case ALREADY_PROCESSING -> {
                // 並行リクエスト（Stripe: 409）
                writeError(response, HttpServletResponse.SC_CONFLICT,
                        ApiError.idempotencyKeyInUse(idempotencyKey));
                return;
            }
            case ALREADY_COMPLETED -> {
                // キャッシュ済みレスポンスを返す
                IdempotencyRecord record = idempotencyService.find(idempotencyKey);
                if (record != null) {
                    log.info("キャッシュレスポンス返却: key={}", idempotencyKey);
                    writeCachedResponse(response, record);
                    return;
                }
                // キャッシュが消えていた場合は新規処理（フォールスルー）
            }
            case REGISTERED -> { /* 処理続行 */ }
        }

        // --- レスポンスをラップしてキャプチャ ---
        ContentCachingResponseWrapper wrappedResponse = new ContentCachingResponseWrapper(response);

        try {
            chain.doFilter(cachedRequest, wrappedResponse);
        } catch (Exception e) {
            log.error("リクエスト処理中に例外発生: key={}", idempotencyKey, e);
            throw e;
        }

        int statusCode = wrappedResponse.getStatus();

        // 429 はキャッシュしない（Stripeの設計を参考にした: レートリミットは冪等性対象外）
        if (statusCode != 429) {
            byte[] responseBody = wrappedResponse.getContentAsByteArray();
            Map<String, String> headers = captureHeaders(wrappedResponse);

            idempotencyService.complete(
                    idempotencyKey,
                    statusCode,
                    wrappedResponse.getContentType(),
                    responseBody,
                    headers
            );
        }

        // 実際のレスポンスに書き出す（これを忘れるとレスポンスが空になる）
        wrappedResponse.copyBodyToResponse();
    }

    private void writeCachedResponse(HttpServletResponse response,
                                     IdempotencyRecord record) throws IOException {
        response.setStatus(record.getStatusCode());
        if (record.getContentType() != null) {
            response.setContentType(record.getContentType());
        }
        response.setHeader(IDEMPOTENT_REPLAYED_HEADER, "true");

        for (Map.Entry<String, String> header : record.getResponseHeaders().entrySet()) {
            response.setHeader(header.getKey(), header.getValue());
        }
        if (record.getResponseBody() != null && record.getResponseBody().length > 0) {
            response.getOutputStream().write(record.getResponseBody());
        }
    }

    private void writeError(HttpServletResponse response, int status,
                             ApiError error) throws IOException {
        response.setStatus(status);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding("UTF-8");
        objectMapper.writeValue(response.getWriter(), error);
    }

    private Map<String, String> captureHeaders(HttpServletResponse response) {
        Map<String, String> headers = new HashMap<>();
        Collection<String> headerNames = response.getHeaderNames();
        for (String name : headerNames) {
            if (!"Content-Type".equalsIgnoreCase(name)) {
                headers.put(name, response.getHeader(name));
            }
        }
        return headers;
    }
}
