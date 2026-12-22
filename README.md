# ai-usage-widget

複数の AI サービスの残量を、Android のホーム画面にまとめて出す個人用ウィジェット。開発中です。

- [設計](design/design.md)
- `worker/`: 残量の最新値を受け取って返す Cloudflare Worker

## Worker

```sh
cd worker
npm ci
npm test
npm run typecheck
```

手元で動かすときは、`worker/.dev.vars` に3本の鍵を書いて `npm run dev`。このファイルは Git に入らない。

```
PC_WRITE_KEY=（32文字以上）
MUSE_WRITE_KEY=（32文字以上、ほかと違うもの）
READ_KEY=（32文字以上、ほかと違うもの）
```

### デプロイ

1. KV の ID だけを `worker/.kv-namespace-id` に書く（Git に入らない）
2. `npm run deploy`
3. 初回は `wrangler secret put` で3本の鍵を入れる。入れるまで Worker は 503 を返す

`wrangler.jsonc` の KV の ID は仮の値で、`wrangler deploy` を直接使うと失敗する。実 ID を公開リポに入れないため。

### 送る形

値は例:

```jsonc
// POST /v1/pc
{
  "v": 1,
  "services": {
    "claude": {
      "checkedAt": "2030-01-10T00:00:00Z",
      "windows": [
        { "id": "5h", "used": 28, "resetsAt": "2030-01-10T02:30:00Z" },
        { "id": "weekly", "used": 42, "resetsAt": "2030-01-14T05:00:00Z" }
      ]
    }
  }
}

// POST /v1/muse（extraTokensLeft と extraUsed は省ける）
{ "v": 1, "used": 20, "resetsAt": "2030-01-13T05:00:00+09:00", "extraTokensLeft": 500000000, "extraUsed": 50 }
```
