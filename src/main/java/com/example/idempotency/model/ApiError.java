package com.example.idempotency.model;

/**
 * Stripe と同形式のエラーレスポンス。
 *
 * JSON 例:
 * {
 *   "error": {
 *     "type": "idempotency_error",
 *     "code": "idempotency_key_in_use",
 *     "message": "..."
 *   }
 * }
 */
public class ApiError {

    private final ErrorDetail error;

    private ApiError(ErrorDetail error) {
        this.error = error;
    }

    public ErrorDetail getError() {
        return error;
    }

    public record ErrorDetail(String type, String code, String message) {}

    // --- ファクトリメソッド ---

    /** 同じキーを異なるパラメータで再利用した場合（Stripeの設計を参考: 400） */
    public static ApiError idempotencyKeyMismatch() {
        return new ApiError(new ErrorDetail(
                "idempotency_error",
                "idempotency_error",
                "Keys for idempotent requests can only be used with the same parameters "
                + "they were first used with. Try again with a new idempotency key."
        ));
    }

    /** 同じキーのリクエストが処理中（Stripeの設計を参考: 409） */
    public static ApiError idempotencyKeyInUse(String key) {
        return new ApiError(new ErrorDetail(
                "idempotency_error",
                "idempotency_key_in_use",
                "An idempotent request is already in progress for key: " + key
                + ". Please try again after the current request completes."
        ));
    }

    /** Idempotency-Key ヘッダーの値が不正（400） */
    public static ApiError invalidIdempotencyKey(String message) {
        return new ApiError(new ErrorDetail(
                "invalid_request_error",
                "invalid_idempotency_key",
                message
        ));
    }
}
