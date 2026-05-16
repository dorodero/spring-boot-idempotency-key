package com.example.idempotency.model;

public enum IdempotencyStatus {
    /** リクエスト処理中（他の並行リクエストは 409 を返す） */
    PROCESSING,
    /** 処理完了（レスポンスをキャッシュ済み） */
    COMPLETED
}
