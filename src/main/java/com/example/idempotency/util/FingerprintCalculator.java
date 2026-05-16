package com.example.idempotency.util;

import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * リクエストの一意性を表す Fingerprint を計算するユーティリティ。
 *
 * Fingerprint = SHA-256( method + ":" + uri + ":" + requestBody )
 *
 * Stripe はこの Fingerprint をサーバー側で保持し、
 * 同じ Idempotency-Key で別のパラメータが来た場合にエラーを返す。
 */
@Component
public class FingerprintCalculator {

    public String calculate(String method, String requestUri, byte[] body) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            String input = method + ":" + requestUri + ":";
            digest.update(input.getBytes(StandardCharsets.UTF_8));
            if (body != null && body.length > 0) {
                digest.update(body);
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException e) {
            // SHA-256 は Java 標準で必ず存在するため実際には発生しない
            throw new IllegalStateException("SHA-256 アルゴリズムが利用できません", e);
        }
    }
}
