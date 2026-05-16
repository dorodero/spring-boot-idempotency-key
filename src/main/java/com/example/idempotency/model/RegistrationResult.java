package com.example.idempotency.model;

/** tryRegister() の結果パターン。 */
public enum RegistrationResult {
    /** 新規登録成功 → リクエスト処理を続行する */
    REGISTERED,
    /** 同じキーが処理完了済み → キャッシュレスポンスを返す */
    ALREADY_COMPLETED,
    /** 同じキーが処理中 → 409 Conflict を返す */
    ALREADY_PROCESSING,
    /** 同じキーで異なるパラメータ → 400 Bad Request を返す */
    FINGERPRINT_MISMATCH
}
