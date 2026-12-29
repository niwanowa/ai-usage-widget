# ai-usage-widget

複数の AI サービスの残量を Android のホーム画面にまとめて表示する、個人用のウィジェット。開発中。

- [設計](design/design.md)
- `worker/`: 残量の最新値を受け取って返す Cloudflare Worker
- [`pc/`](pc/README.md): PC で Claude・Gemini・Grok の残量を取り、Worker に送るスクリプト
- [`android/`](android/README.md): Worker から残量を読み取って表示する Android アプリ

## Worker

```sh
cd worker
npm ci
npm test
npm run typecheck
```

手元で動かすときは、`worker/.dev.vars` に次の3本の鍵を書いてから `npm run dev` を実行する。このファイルは Git に入らない。

```
PC_WRITE_KEY=（32文字以上）
MUSE_WRITE_KEY=（32文字以上、ほかと違うもの）
READ_KEY=（32文字以上、ほかと違うもの）
```

### デプロイ

1. KV の ID だけを `worker/.kv-namespace-id` に書く。このファイルは Git に入らない
2. `npm run deploy` を実行する
3. 初回は `wrangler secret put` で3本の鍵を登録する。登録するまで Worker は 503 を返す

`wrangler.jsonc` にある KV の ID は仮の値なので、`wrangler deploy` を直接使うと失敗する。仮の値にしているのは、実際の ID を公開リポジトリに入れないため。

### 送る形

次の値は例。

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
