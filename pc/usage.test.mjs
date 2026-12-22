import assert from "node:assert/strict";
import { mkdtemp, rm, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { afterEach, beforeEach, test } from "node:test";
import { readUsage } from "./usage.mjs";

const NOW = Date.parse("2030-01-10T01:00:00Z");
const CHECKED = "2030-01-10T00:00:00.000Z";
const window = (id, windowDurationMins, usedPercent, resetsAt) => ({ id, windowDurationMins, usedPercent, resetsAt });
const cache = (...windows) => ({
  checkedAt: "2030-01-10T00:59:00.000Z",
  auth: { email: "secret" },
  usageLimits: { checkedAt: CHECKED, windows },
});
const claude = () =>
  cache(window("five_hour", 300, 28, "2030-01-10T02:30:00.000Z"), window("seven_day", 10080, 42.5, "2030-01-14T05:00:00.000Z"));
const neon = () => cache(window("3p-5h", 300, 99), window("gemini-5h", 300, 0), window("gemini-weekly", 10080, 30, "2030-01-15T01:00:00.000Z"));
const grok = () => cache(window("autoPercentUsed", 10080, 55, "2030-01-14T03:00:00.000Z"), window("totalPercentUsed", 10080, 60));

let dir;
const put = (name, value) => writeFile(join(dir, name), typeof value === "string" ? value : JSON.stringify(value));
beforeEach(async () => {
  dir = await mkdtemp(join(tmpdir(), "usage-"));
  await put("claudeAgent.json", claude());
  await put("antigravity.json", neon());
  await put("cursor.json", grok());
});
afterEach(() => rm(dir, { recursive: true }));

test("決めた枠だけを、使用量の取得時刻つきで取り出す", async () => {
  assert.deepEqual(await readUsage(dir, NOW), {
    skipped: [],
    services: {
      claude: {
        checkedAt: CHECKED,
        windows: [
          { id: "5h", used: 28, resetsAt: "2030-01-10T02:30:00.000Z" },
          { id: "weekly", used: 42.5, resetsAt: "2030-01-14T05:00:00.000Z" },
        ],
      },
      neon: {
        checkedAt: CHECKED,
        windows: [
          { id: "5h", used: 0, resetsAt: null },
          { id: "weekly", used: 30, resetsAt: "2030-01-15T01:00:00.000Z" },
        ],
      },
      grok: { checkedAt: CHECKED, windows: [{ id: "weekly", used: 55, resetsAt: "2030-01-14T03:00:00.000Z" }] },
    },
  });
});

const broken = {
  ファイルがない: () => rm(join(dir, "claudeAgent.json")),
  書きかけ: () => put("claudeAgent.json", '{"usageLimits":'),
  使用量がない: () => put("claudeAgent.json", { checkedAt: CHECKED }),
  枠が足りない: () => put("claudeAgent.json", cache(claude().usageLimits.windows[0])),
  枠の長さが違う: () => put("claudeAgent.json", cache(window("five_hour", 600, 1), window("seven_day", 10080, 1))),
  使用率が数値でない: () => put("claudeAgent.json", cache(window("five_hour", 300, "28"), window("seven_day", 10080, 1))),
  取得時刻がない: () => put("claudeAgent.json", { ...claude(), usageLimits: { windows: claude().usageLimits.windows } }),
  取得時刻が30日より前: () =>
    put("claudeAgent.json", { usageLimits: { ...claude().usageLimits, checkedAt: "2029-12-01T00:00:00.000Z" } }),
};
for (const [name, damage] of Object.entries(broken)) {
  test(`${name}サービスだけを飛ばす`, async () => {
    await damage();
    const { services, skipped } = await readUsage(dir, NOW);
    assert.deepEqual(skipped, ["claude"]);
    assert.deepEqual(Object.keys(services), ["neon", "grok"]);
  });
}
