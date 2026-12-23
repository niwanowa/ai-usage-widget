import { homedir } from "node:os";
import { join } from "node:path";
import { directReaders } from "./direct.mjs";
import { readUsage } from "./usage.mjs";

/**
 * 1回送り、終了コードを返す。
 * log に渡すのは、サービス名、値の取り方、決まった失敗の理由、HTTP の番号だけにする。取った値・鍵・URL・応答は出さない
 */
export async function send({ env, cacheDir, log, direct, fetch = globalThis.fetch, clock }) {
  const fail = (message) => {
    log(message);
    return 1;
  };
  const { PC_WRITE_KEY: key, WORKER_URL: url } = env;
  if (!key || !url?.startsWith("https://")) return fail("PC_WRITE_KEY か WORKER_URL がありません");
  // op run を通さずに動かすと、鍵の代わりに参照の文字列が入っている
  if (/:\/\/|\s/.test(key)) return fail("PC_WRITE_KEY が鍵ではありません");

  const { services, sources, failures, skipped } = await readUsage(cacheDir, { direct, clock });
  const failed = Object.entries(failures).map(([name, reason]) => `${name}（${reason}）`);
  if (failed.length) log(`直接取れない: ${failed.join(", ")}`);
  if (skipped.length) log(`読めないので飛ばす: ${skipped.join(", ")}`);
  const names = Object.keys(services).map((name) => `${name}（${sources[name]}）`);
  if (!names.length) return fail("送る値がありません");

  let response;
  try {
    response = await fetch(new URL("/v1/pc", url), {
      method: "POST",
      headers: {
        authorization: `Bearer ${key}`,
        "content-type": "application/json",
        // 名乗らない既定の値は、Worker の手前で止められることがある
        "user-agent": "ai-usage-widget/1.0",
      },
      body: JSON.stringify({ v: 1, services }),
      redirect: "error",
      signal: AbortSignal.timeout(30_000),
    });
  } catch {
    return fail("Worker に接続できません");
  }
  if (!response.ok) return fail(`送信失敗: HTTP ${response.status}`);
  log(`送信: ${names.join(", ")}`);
  return 0;
}

if (import.meta.main) {
  process.exitCode = await send({ env: process.env, cacheDir: join(homedir(), ".t3", "caches"), direct: directReaders(), log: console.log });
}
