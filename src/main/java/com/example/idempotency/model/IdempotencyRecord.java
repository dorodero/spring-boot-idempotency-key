package com.example.idempotency.model;

import java.time.Instant;
import java.util.Map;

/**
 * 冪等性キーに紐づくリクエスト処理結果を保持するレコード。
 *
 * fingerprint は「メソッド + エンドポイント + リクエストボディ」の SHA-256 ハッシュ。
 * 同じキーを異なるパラメータで再利用していないかをこれで検証する。
 */
public class IdempotencyRecord {

    private final String key;
    private final String fingerprint;
    private volatile IdempotencyStatus status;
    private int statusCode;
    private String contentType;
    private byte[] responseBody;
    private Map<String, String> responseHeaders;
    private final Instant createdAt;
    private final Instant expiresAt;

    public IdempotencyRecord(String key, String fingerprint, Instant expiresAt) {
        this.key = key;
        this.fingerprint = fingerprint;
        this.status = IdempotencyStatus.PROCESSING;
        this.createdAt = Instant.now();
        this.expiresAt = expiresAt;
    }

    public boolean isExpired() {
        return Instant.now().isAfter(expiresAt);
    }

    public void complete(int statusCode, String contentType,
                         byte[] responseBody, Map<String, String> responseHeaders) {
        this.statusCode = statusCode;
        this.contentType = contentType;
        this.responseBody = responseBody;
        this.responseHeaders = responseHeaders;
        this.status = IdempotencyStatus.COMPLETED;
    }

    public String getKey() { return key; }
    public String getFingerprint() { return fingerprint; }
    public IdempotencyStatus getStatus() { return status; }
    public int getStatusCode() { return statusCode; }
    public String getContentType() { return contentType; }
    public byte[] getResponseBody() { return responseBody; }
    public Map<String, String> getResponseHeaders() { return responseHeaders; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getExpiresAt() { return expiresAt; }
}
