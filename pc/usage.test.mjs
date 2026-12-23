import assert from "node:assert/strict";
import { mkdtemp, rm, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { afterEach, beforeEach, test } from "node:test";
import { ReadError } from "./direct.mjs";
import { readUsage } from "./usage.mjs";

const clock = () => Date.parse("2030-01-10T01:00:00Z");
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
  assert.deepEqual(await readUsage(dir, { clock }), {
    skipped: [],
    failures: {},
    sources: { claude: "保存値", neon: "保存値", grok: "保存値" },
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
    const { services, skipped } = await readUsage(dir, { clock });
    assert.deepEqual(skipped, ["claude"]);
    assert.deepEqual(Object.keys(services), ["neon", "grok"]);
  });
}

const usage = (checkedAt, used = 60) => ({ checkedAt, windows: [{ id: "weekly", used, resetsAt: null }] });
const readGrok = async (grok) => {
  const { services, sources, failures } = await readUsage(dir, { direct: { grok }, clock });
  return { checkedAt: services.grok?.checkedAt, used: services.grok?.windows[0].used, source: sources.grok, failure: failures.grok };
};

test("直接取った値と保存値のうち、新しい方を使う", async () => {
  const newer = "2030-01-10T00:30:00.000Z";
  const older = "2030-01-09T23:30:00.000Z";
  assert.deepEqual(await readGrok(async () => usage(newer)), { checkedAt: newer, used: 60, source: "直接", failure: undefined });
  assert.deepEqual(await readGrok(async () => usage(older)), { checkedAt: CHECKED, used: 55, source: "保存値", failure: undefined });
});

test("直接取れなければ、保存値を元の取得時刻のまま使う", async () => {
  const saved = { checkedAt: CHECKED, used: 55, source: "保存値" };
  const fail = (error) => async () => {
    throw error;
  };
  assert.deepEqual(await readGrok(fail(new ReadError("時間切れ"))), { ...saved, failure: "時間切れ" });
  assert.deepEqual(await readGrok(fail(new Error("secret"))), { ...saved, failure: "値が不正" });
  assert.deepEqual(await readGrok(async () => usage("2030-01-10T00:30:00.000Z", 101)), { ...saved, failure: "値が不正" });
});

test("保存値がなくても、直接取れたサービスは返す", async () => {
  await rm(join(dir, "cursor.json"));
  const { services, skipped } = await readUsage(dir, { direct: { grok: async () => usage(CHECKED) }, clock });
  assert.deepEqual(skipped, []);
  assert.equal(services.grok.windows[0].used, 60);
});
