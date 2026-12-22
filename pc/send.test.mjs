import assert from "node:assert/strict";
import { mkdtemp, rm, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { after, before, test } from "node:test";
import { send } from "./send.mjs";

const KEY = "k".repeat(40);
const ENV = { PC_WRITE_KEY: KEY, WORKER_URL: "https://worker.example" };
const GROK = { checkedAt: "2030-01-10T00:00:00.000Z", windows: [{ id: "weekly", used: 55, resetsAt: null }] };

let cacheDir, emptyDir;
before(async () => {
  cacheDir = await mkdtemp(join(tmpdir(), "send-"));
  emptyDir = await mkdtemp(join(tmpdir(), "send-"));
  const windows = [{ id: "autoPercentUsed", windowDurationMins: 10080, usedPercent: 55 }];
  await writeFile(join(cacheDir, "cursor.json"), JSON.stringify({ auth: "secret", usageLimits: { checkedAt: GROK.checkedAt, windows } }));
});
after(() => Promise.all([cacheDir, emptyDir].map((dir) => rm(dir, { recursive: true }))));

async function run({ respond = async () => Response.json({ ok: true }), ...options } = {}) {
  const calls = [];
  const lines = [];
  const code = await send({
    env: ENV,
    cacheDir,
    now: Date.parse("2030-01-10T01:00:00Z"),
    log: (line) => lines.push(line),
    fetch: (url, init) => {
      calls.push({ url: String(url), ...init });
      return respond();
    },
    ...options,
  });
  return { code, calls, log: lines.join("\n") };
}

test("読めたサービスだけを、鍵をヘッダーに入れて送る", async () => {
  const { code, calls, log } = await run();
  assert.equal(code, 0);
  assert.equal(log, "読めないので飛ばす: claude, neon\n送信: grok");
  assert.equal(calls.length, 1);
  assert.equal(calls[0].url, "https://worker.example/v1/pc");
  assert.equal(calls[0].redirect, "error");
  assert.equal(calls[0].headers.authorization, `Bearer ${KEY}`);
  assert.equal(calls[0].headers["user-agent"], "ai-usage-widget/1.0");
  assert.deepEqual(JSON.parse(calls[0].body), { v: 1, services: { grok: GROK } });
});

test("設定が正しくなければ送らない", async () => {
  const bad = [
    { ...ENV, PC_WRITE_KEY: undefined },
    { ...ENV, PC_WRITE_KEY: "ref://vault/item/field" },
    { ...ENV, PC_WRITE_KEY: `${KEY} ` },
    { ...ENV, WORKER_URL: undefined },
    { ...ENV, WORKER_URL: "http://worker.example" },
  ];
  for (const env of bad) {
    const { code, calls, log } = await run({ env });
    assert.deepEqual([code, calls.length], [1, 0]);
    assert.doesNotMatch(log, /kkk|vault|example/);
  }
});

test("送る値がなければ送らない", async () => {
  const { code, calls } = await run({ cacheDir: emptyDir });
  assert.deepEqual([code, calls.length], [1, 0]);
});

test("失敗しても、応答・鍵・URL を出さない", async () => {
  const rejected = await run({ respond: async () => new Response(`${KEY} body`, { status: 429 }) });
  assert.equal(rejected.code, 1);
  assert.match(rejected.log, /送信失敗: HTTP 429$/);
  const offline = await run({
    respond: async () => {
      throw new Error(`https://worker.example ${KEY}`);
    },
  });
  assert.equal(offline.code, 1);
  assert.match(offline.log, /Worker に接続できません$/);
  for (const { log } of [rejected, offline]) assert.doesNotMatch(log, /kkk|body|example/);
});
