// 出力はサービス名と HTTP の番号だけにする。キャッシュの中身・鍵・URL は出さない
import { homedir } from "node:os";
import { join } from "node:path";
import { readUsage } from "./usage.mjs";

function fail(message) {
  console.log(message);
  process.exit(1);
}

const { PC_WRITE_KEY, WORKER_URL } = process.env;
if (!PC_WRITE_KEY || !WORKER_URL?.startsWith("https://")) fail("PC_WRITE_KEY か WORKER_URL がありません");

const { services, skipped } = await readUsage(join(homedir(), ".t3", "caches"));
if (skipped.length) console.log(`読めないので飛ばす: ${skipped.join(", ")}`);
const names = Object.keys(services);
if (!names.length) fail("送る値がありません");

let response;
try {
  response = await fetch(new URL("/v1/pc", WORKER_URL), {
    method: "POST",
    headers: {
      authorization: `Bearer ${PC_WRITE_KEY}`,
      "content-type": "application/json",
      // 名乗らない既定の値は、Worker の手前で止められることがある
      "user-agent": "ai-usage-widget/1.0",
    },
    body: JSON.stringify({ v: 1, services }),
    redirect: "error",
    signal: AbortSignal.timeout(30_000),
  });
} catch {
  fail("Worker に接続できません");
}
if (!response.ok) fail(`送信失敗: HTTP ${response.status}`);
console.log(`送信: ${names.join(", ")}`);
