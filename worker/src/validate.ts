const MINUTE = 60_000;
const HOUR = 60 * MINUTE;
const DAY = 24 * HOUR;

/** 送り側とサーバーの時計のずれとして許す幅 */
const CLOCK_SKEW = 5 * MINUTE;
const MAX_AGE = 30 * DAY;
const MAX_EXTRA_TOKENS = 1e12;

const WINDOW_LENGTH = { "5h": 5 * HOUR, weekly: 7 * DAY } as const;
type WindowId = keyof typeof WINDOW_LENGTH;

const SERVICE_WINDOWS = {
  claude: ["5h", "weekly"],
  neon: ["5h", "weekly"],
  grok: ["weekly"],
} as const satisfies Record<string, readonly WindowId[]>;
export type ServiceId = keyof typeof SERVICE_WINDOWS;

export interface UsageWindow {
  id: WindowId;
  used: number;
  /** まだ使っていない枠では、リセット時刻がないことがある */
  resetsAt: string | null;
}
export interface ServiceUsage {
  checkedAt: string;
  windows: UsageWindow[];
}
export type Services = Partial<Record<ServiceId, ServiceUsage>>;
export interface MuseUsage {
  used: number;
  resetsAt: string;
  extraTokensLeft: number | null;
  /** 追加トークンの使用率。棒を描くのに使う */
  extraUsed: number | null;
}

/** message は応答に出る。受け取った値や未知の項目名を入れないこと */
export class InvalidInput extends Error {}

function fail(path: string, reason: string): never {
  throw new InvalidInput(`${path}: ${reason}`);
}

function object(value: unknown, path: string, allowed: readonly string[]): Record<string, unknown> {
  if (typeof value !== "object" || value === null || Array.isArray(value)) fail(path, "must be an object");
  if (Object.keys(value).some((key) => !allowed.includes(key))) {
    fail(path, `has an unknown field (allowed: ${allowed.join(", ")})`);
  }
  return value as Record<string, unknown>;
}

function version(value: unknown): void {
  if (value !== 1) fail("v", "must be 1");
}

function percent(value: unknown, path: string): number {
  if (typeof value !== "number" || !(value >= 0 && value <= 100)) fail(path, "must be a number from 0 to 100");
  return value;
}

const ISO_TIME = /^(\d{4})-(\d{2})-(\d{2})T\d{2}:\d{2}(:\d{2}(\.\d{1,9})?)?(Z|[+-]\d{2}:\d{2})$/;

function time(value: unknown, path: string): number {
  const match = typeof value === "string" ? ISO_TIME.exec(value) : null;
  const ms = match ? Date.parse(match[0]) : NaN;
  // Date.parse は 2月30日 を 3月2日 と読むので、日付が実在するかも確かめる
  const day = match ? new Date(Date.UTC(Number(match[1]), Number(match[2]) - 1, Number(match[3]))) : null;
  if (Number.isNaN(ms) || day?.getUTCDate() !== Number(match?.[3])) {
    fail(path, "must be an ISO 8601 time with a time zone");
  }
  return ms;
}

function resetTime(value: unknown, path: string, base: number, baseName: string, length: number): string {
  const ms = time(value, path);
  if (ms < base - CLOCK_SKEW || ms > base + length + CLOCK_SKEW) {
    fail(path, `must be within ${length / HOUR} hours after ${baseName}`);
  }
  return new Date(ms).toISOString();
}

function usageWindow(value: unknown, path: string, service: ServiceId, checkedAt: number): UsageWindow {
  const input = object(value, path, ["id", "used", "resetsAt"]);
  const id = SERVICE_WINDOWS[service].find((known) => known === input.id);
  if (!id) fail(`${path}.id`, `must be one of: ${SERVICE_WINDOWS[service].join(", ")}`);
  return {
    id,
    used: percent(input.used, `${path}.used`),
    resetsAt:
      input.resetsAt === null
        ? null
        : resetTime(input.resetsAt, `${path}.resetsAt`, checkedAt, "checkedAt", WINDOW_LENGTH[id]),
  };
}

function serviceUsage(value: unknown, service: ServiceId, now: number): ServiceUsage {
  const path = `services.${service}`;
  const input = object(value, path, ["checkedAt", "windows"]);
  const checkedAt = time(input.checkedAt, `${path}.checkedAt`);
  if (checkedAt > now + CLOCK_SKEW) fail(`${path}.checkedAt`, "must not be in the future");
  if (checkedAt < now - MAX_AGE) fail(`${path}.checkedAt`, `must be within the last ${MAX_AGE / DAY} days`);

  const list = input.windows;
  if (!Array.isArray(list) || list.length === 0 || list.length > SERVICE_WINDOWS[service].length) {
    fail(`${path}.windows`, `must have 1 to ${SERVICE_WINDOWS[service].length} items`);
  }
  const windows = list.map((item, i) => usageWindow(item, `${path}.windows[${i}]`, service, checkedAt));
  if (new Set(windows.map((w) => w.id)).size !== windows.length) fail(`${path}.windows`, "has a duplicate id");
  return { checkedAt: new Date(checkedAt).toISOString(), windows };
}

export function parsePc(body: unknown, now: number): Services {
  const input = object(body, "body", ["v", "services"]);
  version(input.v);
  const ids = Object.keys(SERVICE_WINDOWS) as ServiceId[];
  const given = object(input.services, "services", ids);
  const services: Services = {};
  for (const id of ids) {
    if (Object.hasOwn(given, id)) services[id] = serviceUsage(given[id], id, now);
  }
  if (Object.keys(services).length === 0) fail("services", `must have at least one of: ${ids.join(", ")}`);
  return services;
}

export function parseMuse(body: unknown, now: number): MuseUsage {
  const input = object(body, "body", ["v", "used", "resetsAt", "extraTokensLeft", "extraUsed"]);
  version(input.v);
  const extra = input.extraTokensLeft ?? null;
  if (extra !== null && !(Number.isInteger(extra) && (extra as number) >= 0 && (extra as number) <= MAX_EXTRA_TOKENS)) {
    fail("extraTokensLeft", `must be a whole number from 0 to ${MAX_EXTRA_TOKENS}`);
  }
  return {
    used: percent(input.used, "used"),
    resetsAt: resetTime(input.resetsAt, "resetsAt", now, "now", WINDOW_LENGTH.weekly),
    extraTokensLeft: extra as number | null,
    extraUsed: input.extraUsed == null ? null : percent(input.extraUsed, "extraUsed"),
  };
}
