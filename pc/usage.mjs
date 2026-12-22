import { readFile } from "node:fs/promises";
import { join } from "node:path";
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

/** 読めない・形が違うサービスは skipped に入れ、残りだけを返す */
export async function readUsage(cacheDir, now = Date.now()) {
  const services = {};
  const skipped = [];
  for (const [service, { file, windows }] of Object.entries(SOURCES)) {
    try {
      const usage = toUsage(JSON.parse(await readFile(join(cacheDir, file), "utf8")), windows);
      // 1つでも不正だと Worker は全体を断るので、同じ検証を先に1つずつ通す
      services[service] = parsePc({ v: 1, services: { [service]: usage } }, now)[service];
    } catch {
      skipped.push(service);
    }
  }
  return { services, skipped };
}
