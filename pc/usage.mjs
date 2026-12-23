import { readFile } from "node:fs/promises";
import { join } from "node:path";
import { ReadError } from "./direct.mjs";
import { parsePc } from "../worker/src/validate.ts";

const WINDOW_MINUTES = { "5h": 300, weekly: 10080 };

/** 送る名前ごとの、T3 Code のキャッシュと枠の id */
const SOURCES = {
  claude: { file: "claudeAgent.json", windows: { "5h": "five_hour", weekly: "seven_day" } },
  neon: { file: "antigravity.json", windows: { "5h": "gemini-5h", weekly: "gemini-weekly" } },
  grok: { file: "cursor.json", windows: { weekly: "autoPercentUsed" } },
};

function toUsage(cache, windows) {
  const limits = cache.usageLimits;
  return {
    // ファイルの更新時刻や cache.checkedAt ではなく、T3 Code が使用量を取った時刻
    checkedAt: limits.checkedAt,
    windows: Object.entries(windows).map(([id, sourceId]) => {
      const window = limits.windows.find((w) => w.id === sourceId);
      if (window?.windowDurationMins !== WINDOW_MINUTES[id]) throw new Error("window changed");
      return { id, used: window.usedPercent, resetsAt: window.resetsAt ?? null };
    }),
  };
}

/**
 * 直接取った値と T3 Code の保存値のうち、取得時刻が新しい方を返す。
 * 片方が読めなければもう片方を使い、どちらも読めないサービスは skipped に入れる
 */
export async function readUsage(cacheDir, { direct = {}, clock = Date.now } = {}) {
  // 1つでも不正だと Worker は全体を断るので、同じ検証を先に1つずつ通す
  const check = (service, usage) => parsePc({ v: 1, services: { [service]: usage } }, clock())[service];

  const results = await Promise.all(
    Object.entries(SOURCES).map(async ([service, { file, windows }]) => {
      let read, failure, saved;
      try {
        if (direct[service]) read = check(service, await direct[service]());
      } catch (error) {
        failure = error instanceof ReadError ? error.message : "値が不正";
      }
      // 直接取っている間に T3 Code が更新することもあるので、保存値は後で読む
      try {
        saved = check(service, toUsage(JSON.parse(await readFile(join(cacheDir, file), "utf8")), windows));
      } catch {}
      const useDirect = read && !(saved?.checkedAt > read.checkedAt);
      return { service, usage: useDirect ? read : saved, source: useDirect ? "直接" : "保存値", failure };
    }),
  );
  const found = results.filter((r) => r.usage);
  return {
    services: Object.fromEntries(found.map((r) => [r.service, r.usage])),
    sources: Object.fromEntries(found.map((r) => [r.service, r.source])),
    failures: Object.fromEntries(results.filter((r) => r.failure).map((r) => [r.service, r.failure])),
    skipped: results.filter((r) => !r.usage).map((r) => r.service),
  };
}
