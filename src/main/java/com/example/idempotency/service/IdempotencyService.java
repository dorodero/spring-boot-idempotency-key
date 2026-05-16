package com.example.idempotency.service;

import com.example.idempotency.model.IdempotencyRecord;
import com.example.idempotency.model.IdempotencyStatus;
import com.example.idempotency.model.RegistrationResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 冪等性キーの管理サービス。
 *
 * Stripeの設計を参考にした構成:
 *   - キーは「メソッド + エンドポイント + ボディ」の Fingerprint とセットで保存
 *   - 同じキーを異なるパラメータで再利用すると FINGERPRINT_MISMATCH を返す
 *   - TTL は 24 時間（設定変更可）
 *   - PROCESSING 中の並行リクエストは ALREADY_PROCESSING を返す（→ 409）
 *
 * 本番: ConcurrentHashMap の代わりに Redis を使うことで
 *        複数インスタンス間での冪等性保証が可能。
 */
@Service
public class IdempotencyService {

    private static final Logger log = LoggerFactory.getLogger(IdempotencyService.class);

    @Value("${idempotency.ttl-hours:24}")
    private long ttlHours;

    private final ConcurrentHashMap<String, IdempotencyRecord> store = new ConcurrentHashMap<>();

    /**
     * キー登録を試みる。
     *
     * @param key         Idempotency-Key ヘッダーの値
     * @param fingerprint リクエストの Fingerprint（SHA-256）
     * @return RegistrationResult（処理の続行方法を表す）
     */
    public RegistrationResult tryRegister(String key, String fingerprint) {
        Instant expiresAt = Instant.now().plus(Duration.ofHours(ttlHours));
        IdempotencyRecord newRecord = new IdempotencyRecord(key, fingerprint, expiresAt);

        // putIfAbsent: キーが存在しなければ追加して null を返す、存在すれば既存を返す
        IdempotencyRecord existing = store.putIfAbsent(key, newRecord);

        if (existing == null) {
            log.debug("冪等性キー新規登録: key={}", key);
            return RegistrationResult.REGISTERED;
        }

        // 有効期限切れなら新規として扱う
        if (existing.isExpired()) {
            store.put(key, newRecord);
            log.debug("冪等性キー再登録（期限切れ）: key={}", key);
            return RegistrationResult.REGISTERED;
        }

        // Fingerprint 不一致 → 同じキーで異なるパラメータを送信している（Stripe: 400）
        if (!existing.getFingerprint().equals(fingerprint)) {
            log.warn("Fingerprint 不一致: key={}", key);
            return RegistrationResult.FINGERPRINT_MISMATCH;
        }

        if (existing.getStatus() == IdempotencyStatus.PROCESSING) {
            log.warn("並行リクエスト検出: key={}", key);
            return RegistrationResult.ALREADY_PROCESSING;
        }

        log.debug("キャッシュ済みレスポンスあり: key={}", key);
        return RegistrationResult.ALREADY_COMPLETED;
    }

    /**
     * ALREADY_COMPLETED の場合にキャッシュ済みレコードを取得する。
     */
    public IdempotencyRecord find(String key) {
        IdempotencyRecord record = store.get(key);
        return (record != null && !record.isExpired()) ? record : null;
    }

    /**
     * 処理完了としてレスポンスをキャッシュに保存する。
     * tryRegister() で REGISTERED を得た場合のみ呼び出すこと。
     */
    public void complete(String key, int statusCode, String contentType,
                         byte[] responseBody, Map<String, String> responseHeaders) {
        IdempotencyRecord record = store.get(key);
        if (record != null) {
            record.complete(statusCode, contentType, responseBody, responseHeaders);
            log.debug("冪等性レスポンスキャッシュ完了: key={}, status={}", key, statusCode);
        }
    }

    /** 有効期限切れレコードを1時間ごとに削除する。 */
    @Scheduled(fixedRate = 3_600_000)
    public void cleanExpired() {
        int removed = 0;
        for (Map.Entry<String, IdempotencyRecord> entry : store.entrySet()) {
            if (entry.getValue().isExpired()) {
                store.remove(entry.getKey());
                removed++;
            }
        }
        if (removed > 0) {
            log.info("期限切れ冪等性レコード削除: {}件", removed);
        }
    }
}
