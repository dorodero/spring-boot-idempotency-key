# Spring Boot で実装する Idempotency-Key（冪等性キー）

## 冪等性とは？

**冪等性（べきとうせい）** とは、「同じ操作を何度繰り返しても、結果が変わらない」という性質のことです。

### なぜ必要なのか？

決済APIなどでネットワーク障害が起きると、こんな問題が発生します。

```
クライアント                        サーバー
    │                                  │
    │──── POST /注文 ─────────────────>│
    │                                  │ ← 注文処理中...
    │  タイムアウト！レスポンスが来ない  │
    │                                  │ ← 注文完了（でもクライアントは知らない）
    │
    │──── POST /注文 ─────────────────>│ ← 再送！
    │                                  │ ← 二重注文が発生してしまう
```

Idempotency-Key を使えばこれを防げます。

```
クライアント                        サーバー
    │                                  │
    │  Idempotency-Key: abc-123        │
    │──── POST /注文 ─────────────────>│ ← 処理してキャッシュ
    │                                  │
    │  タイムアウト！
    │
    │  Idempotency-Key: abc-123（同じ） │
    │──── POST /注文 ─────────────────>│ ← キャッシュを返すだけ
    │<─── 最初と同じレスポンス ─────────│   二重処理しない！
```

---

## 設計の参考：Stripe の Idempotency-Key

本実装は、決済サービス Stripe の公開ドキュメントで説明されている Idempotency-Key の設計を参考にしています。
Stripe による公式認定・保証を意味するものではありません。

| 仕様 | 内容 |
|---|---|
| 対象HTTPメソッド | POST のみ（GET/DELETE は元々冪等） |
| ヘッダー名 | `Idempotency-Key` |
| キーの文字数 | 最大 255 文字（推奨: UUID v4） |
| 有効期限（TTL） | 24 時間 |
| キャッシュ返却時のヘッダー | `Idempotent-Replayed: true` |
| 同じキーで違うパラメータ | **400** Bad Request（`idempotency_error`） |
| 処理中の重複リクエスト | **409** Conflict（`idempotency_key_in_use`） |
| 429（レートリミット）のキャッシュ | **しない**（再試行を妨げないため） |

---

## 処理フロー

```
POST リクエスト受信
       │
       ├─ Idempotency-Key ヘッダーなし
       │       └─→ そのまま通過（冪等性の対象外）
       │
       ├─ キーが空 or 255文字超
       │       └─→ 400 invalid_idempotency_key
       │
       │  Fingerprint = SHA-256(メソッド + URI + リクエストボディ)
       │
       ├─ 同じキー × 違うFingerprint（違うパラメータ）
       │       └─→ 400 idempotency_error
       │
       ├─ 同じキー × 同じFingerprint × PROCESSING中
       │       └─→ 409 idempotency_key_in_use
       │
       ├─ 同じキー × 同じFingerprint × COMPLETED（処理済み）
       │       └─→ キャッシュしたレスポンスを返す
       │           （Idempotent-Replayed: true ヘッダー付き）
       │
       └─ 未登録のキー → PROCESSING として登録
               │
               └─ ビジネスロジック実行
                       │
                       ├─ 429 の場合 → キャッシュしない（再試行可能にする）
                       └─ その他   → レスポンスをキャッシュ → COMPLETED
```

---

## ファイル構成と役割

```
src/main/java/com/example/idempotency/
│
├── IdempotencyApplication.java              ← アプリ起動クラス
│
├── filter/
│   ├── IdempotencyFilter.java               ← ★ 冪等性制御の中心
│   └── CachedBodyHttpServletRequest.java    ← リクエストボディを何度でも読む
│
├── model/
│   ├── ApiError.java                        ← Stripe形式のエラーレスポンス
│   ├── IdempotencyRecord.java               ← キー・状態・レスポンスの保存
│   ├── IdempotencyStatus.java               ← PROCESSING / COMPLETED
│   └── RegistrationResult.java              ← キー登録の結果パターン（4種）
│
├── service/
│   ├── IdempotencyService.java              ← キーの管理（保存・取得・削除）
│   └── OrderService.java                    ← 注文業務ロジック（冪等性を意識不要）
│
└── util/
    └── FingerprintCalculator.java           ← SHA-256でFingerprintを計算
```

---

## 各クラスの詳細解説

### IdempotencyFilter

すべてのリクエストを横断的に処理する **Servlet Filter** です。
コントローラーの前後に割り込んで冪等性の制御を行います。

```
クライアント → [IdempotencyFilter] → OrderController
                       ↑
              ここで判定・キャッシュ
```

**なぜ Filter を使うのか？**

Spring MVC の `@Controller` や `@Service` に手を加えることなく、
フィルターとして横断的に冪等性を注入できるからです。
業務ロジック（OrderService）は冪等性を一切意識しなくてよくなります。

---

### CachedBodyHttpServletRequest

通常の HTTP リクエストは **InputStream を一度しか読めません**。
（本を1ページ読んだら戻れないイメージ）

Fingerprint 計算でボディを読んだ後、コントローラーでも同じボディを読ませるために、
このクラスでボディを **byte[] にメモリ上へコピー** しておきます。

```java
// NG: 2回目の read() で空が返る
request.getInputStream().read(); // 読み切る
request.getInputStream().read(); // 空！

// OK: このクラスを使えば何度でも読める
CachedBodyHttpServletRequest cached = new CachedBodyHttpServletRequest(request);
cached.getInputStream().read(); // ← フィルターで読む（Fingerprint計算）
cached.getInputStream().read(); // ← コントローラーでも読める
```

---

### FingerprintCalculator

**Fingerprint（指紋）** = リクエストの一意な識別子です。

```
Fingerprint = SHA-256( メソッド + ":" + URI + ":" + リクエストボディ )

例:
  SHA-256( "POST:/api/orders:{"productId":"P001","quantity":2}" )
  → "a3f8c2d1e7b9..."
```

同じキーが来たとき、このFingerprintを比較することで
「本当に同じリクエストなのか」を判断します。

---

### IdempotencyRecord

1つの Idempotency-Key に紐づくデータを保持します。

```
IdempotencyRecord {
  key         : "550e8400-e29b-41d4-a716-446655440000"  ← クライアントが送ったキー
  fingerprint : "a3f8c2d1e7b9..."                       ← リクエストの指紋
  status      : PROCESSING → COMPLETED                  ← 状態遷移
  statusCode  : 201                                      ← キャッシュしたHTTPステータス
  contentType : "application/json"
  responseBody: { "orderId": "order-001", ... }          ← キャッシュしたボディ
  expiresAt   : 2026-05-17T11:30:00Z                    ← 24時間後
}
```

---

### IdempotencyService

キーの登録・取得・削除を担います。
現在は **ConcurrentHashMap（メモリ内）** で動作しますが、
本番環境では **Redis** に置き換えることで複数サーバー間でも動作します。

```
tryRegister(key, fingerprint) の戻り値

  REGISTERED          → 新規キー。リクエストを処理する
  ALREADY_COMPLETED   → 処理済み。キャッシュを返す
  ALREADY_PROCESSING  → 処理中。409を返す
  FINGERPRINT_MISMATCH → 違うパラメータ。400を返す
```

---

### ApiError（Stripe形式のエラー）

エラーレスポンスは Stripe と同じ形式で返します。

```json
{
  "error": {
    "type": "idempotency_error",
    "code": "idempotency_error",
    "message": "Keys for idempotent requests can only be used with the same parameters they were first used with."
  }
}
```

---

## 実際の動作例（curl コマンド）

### 1. 通常の注文（1回目）

```bash
curl -X POST http://localhost:8080/api/orders \
  -H "Idempotency-Key: 550e8400-e29b-41d4-a716-446655440000" \
  -H "Content-Type: application/json" \
  -d '{"productId":"P001","quantity":2,"amount":5000}'
```

```json
// レスポンス（201 Created）
{
  "orderId": "f47ac10b-58cc-4372-a567-0e02b2c3d479",
  "productId": "P001",
  "quantity": 2,
  "amount": 5000,
  "status": "CREATED"
}
```

---

### 2. 同じキーで再送（キャッシュ返却）

```bash
curl -X POST http://localhost:8080/api/orders \
  -H "Idempotency-Key: 550e8400-e29b-41d4-a716-446655440000" \
  -H "Content-Type: application/json" \
  -d '{"productId":"P001","quantity":2,"amount":5000}'
```

```
// レスポンスヘッダー
Idempotent-Replayed: true   ← キャッシュから返したことを示す

// レスポンスボディ（201 Created）
{
  "orderId": "f47ac10b-58cc-4372-a567-0e02b2c3d479",  ← 同じ orderId！
  ...
}
```

---

### 3. 同じキー × 違うパラメータ（400エラー）

```bash
curl -X POST http://localhost:8080/api/orders \
  -H "Idempotency-Key: 550e8400-e29b-41d4-a716-446655440000" \
  -H "Content-Type: application/json" \
  -d '{"productId":"P999","quantity":99,"amount":999999}'  ← 違う内容
```

```json
// レスポンス（400 Bad Request）
{
  "error": {
    "type": "idempotency_error",
    "code": "idempotency_error",
    "message": "Keys for idempotent requests can only be used with the same parameters they were first used with. Try again with a new idempotency key."
  }
}
```

---

### 4. 処理中の重複リクエスト（409エラー）

```json
// レスポンス（409 Conflict）
{
  "error": {
    "type": "idempotency_error",
    "code": "idempotency_key_in_use",
    "message": "An idempotent request is already in progress for key: 550e8400-..."
  }
}
```

---

## 設定項目（application.yml）

```yaml
idempotency:
  ttl-hours: 24  # キーの有効期限（時間）。デフォルト24時間
```

---

## 本番環境への移行：Redis化

現在はメモリ内（1サーバーのみ対応）ですが、
複数サーバーで動かすには **Redis** に切り替えます。

### 手順

**① pom.xml に追加**

```xml
<dependency>
  <groupId>org.springframework.boot</groupId>
  <artifactId>spring-boot-starter-data-redis</artifactId>
</dependency>
```

**② application.yml に追加**

```yaml
spring:
  data:
    redis:
      host: localhost
      port: 6379
```

**③ IdempotencyService の ConcurrentHashMap を RedisTemplate に置き換え**

```java
// 変更前
private final ConcurrentHashMap<String, IdempotencyRecord> store = new ConcurrentHashMap<>();

// 変更後
@Autowired
private RedisTemplate<String, IdempotencyRecord> redisTemplate;
```

Redis の `SET key value EX 86400 NX`（有効期限付き・存在しない場合のみ登録）コマンドが、
`ConcurrentHashMap.putIfAbsent()` と同等の原子的な操作を提供します。

---

## アーキテクチャ図

```
クライアント（スマホ/ブラウザ）
        │
        │  POST /api/orders
        │  Idempotency-Key: abc-123
        ↓
┌─────────────────────────────────────────────┐
│              Spring Boot App                 │
│                                              │
│  ┌──────────────────────────────────────┐   │
│  │         IdempotencyFilter            │   │
│  │  ┌────────────────────────────────┐  │   │
│  │  │ 1. キー・Fingerprint チェック  │  │   │
│  │  │ 2. キャッシュあり → 即返却     │  │   │
│  │  │ 3. なし → 処理続行            │  │   │
│  │  └────────────────────────────────┘  │   │
│  └──────────────┬───────────────────────┘   │
│                 ↓                            │
│  ┌──────────────────────────────────────┐   │
│  │         OrderController              │   │
│  │  POST /api/orders → OrderService     │   │
│  └──────────────────────────────────────┘   │
│                 ↓                            │
│  ┌──────────────────────────────────────┐   │
│  │         IdempotencyService           │   │
│  │    ConcurrentHashMap（開発環境）      │   │
│  │    Redis（本番環境）                  │   │
│  └──────────────────────────────────────┘   │
└─────────────────────────────────────────────┘
```

---

## まとめ

| ポイント | 説明 |
|---|---|
| **業務ロジックを汚さない** | `OrderService` は冪等性を意識しない。Filter が横断的に処理 |
| **Fingerprint で安全性確保** | 同じキーの流用を SHA-256 で検出（Stripe の設計を参考） |
| **エラー形式を Stripe に寄せた** | フロントエンドが同じエラーハンドリングで対応可能 |
| **Redis 化が容易** | `IdempotencyService` だけ変更すれば本番対応できる |
| **429 はキャッシュしない** | レートリミットエラーはクライアントに再試行させるため |

---

## 参考文献

本実装の設計にあたり、以下の Stripe 公式ドキュメントを参考にしました。

| ドキュメント | 参照した内容 |
|---|---|
| [Idempotent requests](https://docs.stripe.com/api/idempotent_requests) | キー仕様（最大255文字・UUID v4推奨）、対象メソッド（POSTのみ）、TTL（24時間）、レスポンスのキャッシュ仕様 |
| [Designing robust and predictable APIs with idempotency](https://stripe.com/blog/idempotency) | 冪等性の設計思想、分散システムにおけるネットワーク障害への対応方針 |
| [Errors](https://docs.stripe.com/api/errors) | `idempotency_error` の定義、409 Conflict の発生条件 |
| [Advanced error handling](https://docs.stripe.com/error-low-level) | HTTPレベルのエラー分類（4xx / ネットワークエラー / 5xx） |

> **注意:** 上記ドキュメントの内容は随時更新される可能性があります。最新の仕様は各リンク先を直接ご確認ください。
