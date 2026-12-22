import { env as rawEnv, exports } from "cloudflare:workers";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import worker, { type Env } from "../src/index";
import { parseMuse, parsePc } from "../src/validate";
import config from "../wrangler.jsonc?raw";

const env = rawEnv as unknown as Required<Env>;
const NOW = Date.parse("2030-01-10T00:00:00Z");
const MINUTE = 60_000;
const HOUR = 60 * MINUTE;
const DAY = 24 * HOUR;
const at = (offset: number) => new Date(NOW + offset).toISOString();

type Json = Record<string, any>;

function send(path: string, init: { method?: string; key?: string; body?: unknown; headers?: HeadersInit } = {}, e: Env = env) {
  const headers = new Headers({ "content-type": "application/json", ...(init.headers as Record<string, string>) });
  if (init.key) headers.set("authorization", `Bearer ${init.key}`);
  const body = init.body === undefined || typeof init.body === "string" ? init.body : JSON.stringify(init.body);
  const request = new Request(`https://worker.example${path}`, { method: init.method ?? "POST", headers, body });
  return worker.fetch!(request as any, e) as Promise<Response>;
}
const postPc = (body: unknown) => send("/v1/pc", { key: env.PC_WRITE_KEY, body });
const postMuse = (body: unknown) => send("/v1/muse", { key: env.MUSE_WRITE_KEY, body });
const read = async () => (await send("/v1/usage", { method: "GET", key: env.READ_KEY })).json<Json>();

const claude = (used = 40, checkedAt = at(-MINUTE)) => ({
  checkedAt,
  windows: [
    { id: "5h", used, resetsAt: at(2 * HOUR) },
    { id: "weekly", used: 20, resetsAt: at(3 * DAY) },
  ],
});
const grok = (used = 50, checkedAt = at(-MINUTE)) => ({
  checkedAt,
  windows: [{ id: "weekly", used, resetsAt: at(2 * DAY) }],
});
const pc = (services: Json = { claude: claude() }) => ({ v: 1, services });
const muse = (over: Json = {}) => ({ v: 1, used: 30, resetsAt: at(4 * DAY), extraTokensLeft: 1_000_000, extraUsed: 60, ...over });

beforeEach(async () => {
  vi.useFakeTimers({ toFake: ["Date"], now: NOW });
  await Promise.all([env.USAGE.delete("pc"), env.USAGE.delete("muse")]);
});
afterEach(() => {
  vi.useRealTimers();
  vi.restoreAllMocks();
});

describe("鍵", () => {
  const routes = [
    ["POST", "/v1/pc", "PC_WRITE_KEY", pc()],
    ["POST", "/v1/muse", "MUSE_WRITE_KEY", muse()],
    ["GET", "/v1/usage", "READ_KEY", undefined],
  ] as const;
  const names = ["PC_WRITE_KEY", "MUSE_WRITE_KEY", "READ_KEY"] as const;

  for (const [method, path, right, body] of routes) {
    for (const name of names) {
      it(`${path} は ${name} で ${name === right ? "通る" : "通らない"}`, async () => {
        const response = await send(path, { method, key: env[name], body });
        expect(response.status).toBe(name === right ? 200 : 401);
      });
    }
    it(`${path} は鍵なし・違う鍵・URL の鍵で通らない`, async () => {
      expect((await send(path, { method, body })).status).toBe(401);
      expect((await send(path, { method, key: env[right] + "x", body })).status).toBe(401);
      expect((await send(`${path}?key=${env[right]}`, { method, body })).status).toBe(401);
    });
  }

  it("拒否した書き込みは保存しない", async () => {
    await send("/v1/pc", { key: env.MUSE_WRITE_KEY, body: pc() });
    expect(await read()).toMatchObject({ pc: null, muse: null });
  });

  it.each([
    ["鍵がない", { READ_KEY: undefined }],
    ["鍵が空", { READ_KEY: "" }],
    ["鍵が31文字", { READ_KEY: "r".repeat(31) }],
    ["鍵の末尾に改行", { READ_KEY: "r".repeat(40) + "\n" }],
    ["鍵の途中に空白", { READ_KEY: "r".repeat(20) + " " + "r".repeat(20) }],
    ["同じ鍵の使い回し", { READ_KEY: env.PC_WRITE_KEY }],
  ])("設定の誤り（%s）では動かない", async (_name, over) => {
    const broken = { ...env, ...over } as Env;
    expect((await send("/v1/pc", { key: env.PC_WRITE_KEY, body: pc() }, broken)).status).toBe(503);
  });
});

describe("要求の形", () => {
  it("本文は 4096 バイトまで。文字数ではなくバイトで数える", async () => {
    const text = JSON.stringify(muse());
    const pad = (n: number) => text + " ".repeat(n - text.length);
    expect((await postMuse(pad(4097))).status).toBe(413);
    expect((await postMuse(JSON.stringify("あ".repeat(1400)))).status).toBe(413);
    expect((await postMuse(pad(4096))).status).toBe(200);
  });

  it("知らない道とメソッドを断る", async () => {
    expect((await send("/", { key: env.PC_WRITE_KEY, body: pc() })).status).toBe(404);
    expect((await send("/constructor", { key: env.PC_WRITE_KEY, body: pc() })).status).toBe(404);
    const wrong = await send("/v1/pc", { method: "GET", key: env.PC_WRITE_KEY });
    expect([wrong.status, wrong.headers.get("allow")]).toEqual([405, "POST"]);
  });

  it("JSON 以外と大きすぎる本文を断る", async () => {
    const headers = { "content-type": "text/plain" };
    expect((await send("/v1/muse", { key: env.MUSE_WRITE_KEY, body: muse(), headers })).status).toBe(415);
    expect((await postMuse("{")).status).toBe(400);
    expect((await postMuse("")).status).toBe(400);
    expect((await postMuse(JSON.stringify(muse()) + " ".repeat(4096))).status).toBe(413);
  });
});

describe("PC の値", () => {
  it("保存して、受信時刻はサーバーが付ける", async () => {
    expect((await postPc(pc({ claude: claude(), grok: grok() }))).status).toBe(200);
    expect(await read()).toEqual({
      v: 1,
      now: at(0),
      pc: { receivedAt: at(0), services: { claude: claude(), grok: grok() } },
      muse: null,
    });
  });

  it("送られなかったサービスは前の値を残す", async () => {
    await postPc(pc({ claude: claude(), grok: grok(50) }));
    vi.setSystemTime(NOW + 15 * MINUTE);
    await postPc(pc({ grok: grok(60, at(14 * MINUTE)) }));
    const { pc: saved } = await read();
    expect(saved.services.claude).toEqual(claude());
    expect(saved.services.grok.windows[0].used).toBe(60);
    expect(saved.receivedAt).toBe(at(15 * MINUTE));
  });

  it("前より古い取得時刻では上書きせず、受信時刻だけ進める", async () => {
    await postPc(pc({ claude: claude(40) }));
    vi.setSystemTime(NOW + 15 * MINUTE);
    const response = await postPc(pc({ claude: claude(10, at(-2 * MINUTE)) }));
    expect(await response.json()).toEqual({ ok: true, ignored: ["claude"] });
    const { pc: saved } = await read();
    expect(saved.services.claude.windows[0].used).toBe(40);
    expect(saved.receivedAt).toBe(at(15 * MINUTE));
  });

  it("リセット時刻のない枠と、時差つきの時刻を受け取る", async () => {
    const windows = [{ id: "weekly", used: 0, resetsAt: null }];
    expect((await postPc(pc({ grok: { checkedAt: "2030-01-10T08:59:00+09:00", windows } }))).status).toBe(200);
    expect((await read()).pc.services.grok).toEqual({ checkedAt: at(-MINUTE), windows });
  });

  const window = (over: Json) => ({ ...grok(), windows: [{ ...grok().windows[0], ...over }] });
  it.each<[string, unknown]>([
    ["本文が配列", []],
    ["本文が null", null],
    ["版が違う", { ...pc(), v: 2 }],
    ["未知の項目", { ...pc(), email: "x" }],
    ["サービスが空", pc({})],
    ["未知のサービス", pc({ other: grok() })],
    ["muse の混入", pc({ muse: muse() })],
    ["__proto__", '{"v":1,"services":{"__proto__":{}}}'],
    ["サービスの未知の項目", pc({ grok: { ...grok(), plan: "x" } })],
    ["ない枠", pc({ grok: window({ id: "5h" }) })],
    ["枠の重複", pc({ claude: { ...claude(), windows: [claude().windows[0], claude().windows[0]] } })],
    ["枠が空", pc({ grok: { ...grok(), windows: [] } })],
    ["負の値", pc({ grok: window({ used: -0.1 }) })],
    ["100 超", pc({ grok: window({ used: 100.1 }) })],
    ["文字の数値", pc({ grok: window({ used: "50" }) })],
    ["used なし", pc({ grok: window({ used: undefined }) })],
    ["resetsAt なし", pc({ grok: window({ resetsAt: undefined }) })],
    ["枠より先のリセット", pc({ grok: window({ resetsAt: at(8 * DAY) }) })],
    ["取得前に過ぎたリセット", pc({ grok: window({ resetsAt: at(-HOUR) }) })],
    ["未来の取得時刻", pc({ grok: grok(50, at(6 * MINUTE)) })],
    ["古すぎる取得時刻", pc({ grok: grok(50, at(-31 * DAY)) })],
    ["時差のない時刻", pc({ grok: grok(50, "2030-01-09T23:59:00") })],
    ["実在しない日付", pc({ grok: window({ resetsAt: "2030-02-30T00:00:00Z" }) })],
    ["一部だけ不正", pc({ claude: claude(), grok: window({ used: 101 }) })],
  ])("%s は断り、前の値を残す", async (_name, body) => {
    await postPc(pc({ claude: claude(40), grok: grok(50) }));
    const before = await read();
    vi.setSystemTime(NOW + 1);
    expect((await postPc(body)).status).toBe(422);
    expect({ ...(await read()), now: before.now }).toEqual(before);
  });
});

describe("Muse の値", () => {
  it("保存する。追加トークンは省ける", async () => {
    expect((await postMuse(muse())).status).toBe(200);
    expect((await read()).muse).toEqual({
      receivedAt: at(0), used: 30, resetsAt: at(4 * DAY), extraTokensLeft: 1_000_000, extraUsed: 60,
    });
    vi.setSystemTime(NOW + HOUR);
    expect((await postMuse(muse({ extraTokensLeft: undefined, extraUsed: undefined }))).status).toBe(200);
    expect((await read()).muse).toMatchObject({ extraTokensLeft: null, extraUsed: null });
  });

  it.each<[string, unknown]>([
    ["PC の形", pc()],
    ["受信時刻の自己申告", muse({ receivedAt: at(0) })],
    ["100 超", muse({ used: 101 })],
    ["used が null", muse({ used: null })],
    ["過去のリセット", muse({ resetsAt: at(-HOUR) })],
    ["8日先のリセット", muse({ resetsAt: at(8 * DAY) })],
    ["日付だけ", muse({ resetsAt: "2030-01-14" })],
    ["追加分の使用率が 100 超", muse({ extraUsed: 101 })],
    ["負のトークン", muse({ extraTokensLeft: -1 })],
    ["小数のトークン", muse({ extraTokensLeft: 1.5 })],
    ["大きすぎるトークン", muse({ extraTokensLeft: 1e13 })],
  ])("%s は断り、前の値を残す", async (_name, body) => {
    await postMuse(muse());
    expect((await postMuse(body)).status).toBe(422);
    expect((await read()).muse.used).toBe(30);
  });
});

describe("直せるエラー", () => {
  it.each<[string, () => Promise<Response>, string]>([
    ["muse の未知の項目", () => postMuse({ ...muse(), resetAt: "secretvalue" }), "body: has an unknown field (allowed: v, used, resetsAt, extraTokensLeft, extraUsed)"],
    ["muse のリセット", () => postMuse(muse({ resetsAt: at(8 * DAY) })), "resetsAt: must be within 168 hours after now"],
    ["追加トークン", () => postMuse(muse({ extraTokensLeft: -1 })), "extraTokensLeft: must be a whole number from 0 to 1000000000000"],
    ["使用率", () => postMuse(muse({ used: 101 })), "used: must be a number from 0 to 100"],
    ["枠の名前", () => postPc(pc({ grok: { ...grok(), windows: [{ id: "secretvalue", used: 1, resetsAt: null }] } })), "services.grok.windows[0].id: must be one of: weekly"],
  ])("%s", async (_name, post, error) => {
    const response = await post();
    expect(response.status).toBe(422);
    expect(await response.json()).toEqual({ error });
  });
});

describe("受け取れる形", () => {
  it.each(["2030-01-12T00:00:00.123456Z", "2030-01-12T09:00:00.1234+09:00", "2030-01-12T00:00:00.123456789Z"])(
    "小数秒が4桁以上の時刻 %s", async (resetsAt) => {
      expect((await postMuse(muse({ resetsAt }))).status).toBe(200);
      expect((await read()).muse.resetsAt).toBe(at(2 * DAY + 123));
    });

  it("pc と muse は互いに上書きしない。neon も受け取る", async () => {
    await postPc(pc({ neon: claude(15) }));
    await postMuse(muse({ extraUsed: null }));
    vi.setSystemTime(NOW + 15 * MINUTE);
    await postPc(pc({ neon: claude(25, at(14 * MINUTE)) }));
    const saved = await read();
    expect(saved.pc.services.neon.windows[0].used).toBe(25);
    expect(saved.muse).toMatchObject({ used: 30, extraTokensLeft: 1_000_000, extraUsed: null });
  });

  it.each([NaN, Infinity, -Infinity])("%s は断る", (used) => {
    expect(() => parseMuse(muse({ used }), NOW)).toThrow("used:");
    expect(() => parseMuse(muse({ extraTokensLeft: used }), NOW)).toThrow("extraTokensLeft:");
    expect(() => parsePc(pc({ claude: claude(used) }), NOW)).toThrow("used:");
  });
});

it("公開する設定ファイルに KV の実 ID を入れない", () => {
  expect(config).toContain('"id": "SET_BY_DEPLOY_SCRIPT"');
  expect(config).not.toMatch(/[0-9a-f]{32}|account_id/);
});

describe("書き込み回数の歯止め", () => {
  it.each([
    ["PC", 5 * MINUTE, () => postPc(pc())],
    ["Muse", 10 * MINUTE, () => postMuse(muse())],
  ])("%s は間隔が短いと 429、過ぎれば通る", async (_name, interval, post) => {
    expect((await post()).status).toBe(200);
    vi.setSystemTime(NOW + interval - 1000);
    const early = await post();
    expect([early.status, early.headers.get("retry-after")]).toEqual([429, "1"]);
    vi.setSystemTime(NOW + interval);
    expect((await post()).status).toBe(200);
  });
});

describe("漏えい防止", () => {
  it("失敗時の応答とログに、本文・未知の項目名・鍵を出さない", async () => {
    const logs = (["log", "info", "warn", "error", "debug"] as const).map((m) => vi.spyOn(console, m));
    const failing = {
      ...env,
      USAGE: { get: async () => null, put: async (_k: string, v: string) => { throw new Error(v + env.PC_WRITE_KEY); } },
    } as unknown as Env;
    const responses = [
      await postMuse(muse({ secretname: "secretvalue" })),
      await postMuse("secretvalue"),
      await send("/v1/muse", { key: "secretvalue", body: muse() }),
      await send("/v1/pc", { key: env.PC_WRITE_KEY, body: pc() }, failing),
    ];
    expect(responses.map((r) => r.status)).toEqual([422, 400, 401, 503]);
    for (const response of responses) {
      expect(await response.text()).not.toMatch(/secret|test-only|checkedAt/);
      expect(response.headers.get("cache-control")).toBe("no-store");
    }
    for (const log of logs) expect(log).not.toHaveBeenCalled();
  });

  it("公開された入口からも同じ結果になる", async () => {
    const entry = (exports as unknown as { default: Fetcher }).default;
    expect((await entry.fetch("https://worker.example/v1/usage")).status).toBe(401);
  });
});
