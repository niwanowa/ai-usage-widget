import { InvalidInput, parseMuse, parsePc, type MuseUsage, type ServiceId, type Services } from "./validate";

export interface Env {
  USAGE: KVNamespace;
  PC_WRITE_KEY?: string;
  MUSE_WRITE_KEY?: string;
  READ_KEY?: string;
}

interface PcRecord {
  receivedAt: string;
  services: Services;
}
interface MuseRecord extends MuseUsage {
  receivedAt: string;
}

const MAX_BODY_BYTES = 4096;
const MIN_KEY_LENGTH = 32;
/** 鍵が漏れたり送り側が壊れたりしても、KV 無料枠の書き込み回数を使い切りにくくする */
const MIN_INTERVAL_MS = { pc: 5 * 60_000, muse: 10 * 60_000 };

/** 別の拠点での書き込みが見えるまでの遅れを、KV で選べる最短（秒）にする */
const KV_READ = { type: "json", cacheTtl: 30 } as const;

const ROUTES = {
  "/v1/pc": { method: "POST", key: "PC_WRITE_KEY", handle: savePc },
  "/v1/muse": { method: "POST", key: "MUSE_WRITE_KEY", handle: saveMuse },
  "/v1/usage": { method: "GET", key: "READ_KEY", handle: readUsage },
} as const;

class HttpError extends Error {
  constructor(
    readonly status: number,
    message: string,
    readonly headers: Record<string, string> = {},
  ) {
    super(message);
  }
}

function json(body: unknown, status = 200, headers: Record<string, string> = {}): Response {
  return Response.json(body, { status, headers: { "cache-control": "no-store", ...headers } });
}

async function sameSecret(a: string, b: string): Promise<boolean> {
  const encoder = new TextEncoder();
  // 長さの違いも時間に出ないよう、ハッシュにしてから比べる
  const [x, y] = await Promise.all([a, b].map((s) => crypto.subtle.digest("SHA-256", encoder.encode(s))));
  return crypto.subtle.timingSafeEqual(x!, y!);
}

async function authorize(request: Request, env: Env, keyName: "PC_WRITE_KEY" | "MUSE_WRITE_KEY" | "READ_KEY") {
  const keys = [env.PC_WRITE_KEY, env.MUSE_WRITE_KEY, env.READ_KEY];
  // 設定もれ・貼り付け時の空白・同じ鍵の使い回しがあれば動かさない
  if (keys.some((key) => !key || key.length < MIN_KEY_LENGTH || /\s/.test(key)) || new Set(keys).size !== keys.length) {
    throw new HttpError(503, "unavailable");
  }
  const given = /^Bearer (\S+)$/i.exec(request.headers.get("authorization") ?? "")?.[1] ?? "";
  if (!(await sameSecret(given, env[keyName]!))) {
    throw new HttpError(401, "unauthorized", { "www-authenticate": "Bearer" });
  }
}

async function readBody(request: Request): Promise<unknown> {
  const type = request.headers.get("content-type")?.split(";")[0]?.trim().toLowerCase();
  if (type !== "application/json") throw new HttpError(415, "content-type must be application/json");

  const chunks: Uint8Array[] = [];
  let size = 0;
  // Content-Length は信用せず、読みながら数える
  for await (const chunk of request.body ?? []) {
    size += chunk.byteLength;
    if (size > MAX_BODY_BYTES) throw new HttpError(413, "body is too large");
    chunks.push(chunk);
  }
  try {
    return JSON.parse(new TextDecoder("utf-8", { fatal: true }).decode(await new Blob(chunks).arrayBuffer()));
  } catch {
    throw new HttpError(400, "body is not valid JSON");
  }
}

function checkInterval(previous: { receivedAt: string } | null, now: number, interval: number): void {
  if (!previous) return;
  const wait = Date.parse(previous.receivedAt) + interval - now;
  if (wait > 0) throw new HttpError(429, "too soon", { "retry-after": String(Math.ceil(wait / 1000)) });
}

async function savePc(request: Request, env: Env): Promise<Response> {
  const now = Date.now();
  const incoming = parsePc(await readBody(request), now);
  const previous = await env.USAGE.get<PcRecord>("pc", KV_READ);
  checkInterval(previous, now, MIN_INTERVAL_MS.pc);

  const services: Services = { ...previous?.services };
  const ignored: ServiceId[] = [];
  for (const id of Object.keys(incoming) as ServiceId[]) {
    const saved = services[id];
    // 取得時刻が前回より古い値では上書きしない
    if (saved && Date.parse(incoming[id]!.checkedAt) < Date.parse(saved.checkedAt)) ignored.push(id);
    else services[id] = incoming[id];
  }
  const record: PcRecord = { receivedAt: new Date(now).toISOString(), services };
  await env.USAGE.put("pc", JSON.stringify(record));
  return json({ ok: true, ignored });
}

async function saveMuse(request: Request, env: Env): Promise<Response> {
  const now = Date.now();
  const usage = parseMuse(await readBody(request), now);
  checkInterval(await env.USAGE.get<MuseRecord>("muse", KV_READ), now, MIN_INTERVAL_MS.muse);
  const record: MuseRecord = { receivedAt: new Date(now).toISOString(), ...usage };
  await env.USAGE.put("muse", JSON.stringify(record));
  return json({ ok: true });
}

async function readUsage(_request: Request, env: Env): Promise<Response> {
  const [pc, muse] = await Promise.all([
    env.USAGE.get<PcRecord>("pc", KV_READ),
    env.USAGE.get<MuseRecord>("muse", KV_READ),
  ]);
  return json({ v: 1, now: new Date().toISOString(), pc, muse });
}

export default {
  async fetch(request, env): Promise<Response> {
    try {
      const { pathname } = new URL(request.url);
      if (!Object.hasOwn(ROUTES, pathname)) throw new HttpError(404, "not found");
      const route = ROUTES[pathname as keyof typeof ROUTES];
      if (request.method !== route.method) throw new HttpError(405, "method not allowed", { allow: route.method });
      await authorize(request, env, route.key);
      return await route.handle(request, env);
    } catch (error) {
      if (error instanceof HttpError) return json({ error: error.message }, error.status, error.headers);
      if (error instanceof InvalidInput) return json({ error: error.message }, 422);
      // 中身に本文や鍵が混ざりうるので、記録も応答もしない
      return json({ error: "unavailable" }, 503);
    }
  },
} satisfies ExportedHandler<Env>;
