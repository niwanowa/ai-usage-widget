import { spawn, spawnSync } from "node:child_process";
import { once } from "node:events";
import { access, readFile } from "node:fs/promises";
import { homedir, tmpdir } from "node:os";
import { join } from "node:path";
import { createInterface } from "node:readline";

const TIMEOUT = 40_000;
const MAX_OUTPUT = 1024 * 1024;

/** message はログに出る。相手から受け取った文字列を入れないこと */
export class ReadError extends Error {}

// 書き込み用の鍵や op のトークンを渡さないよう、動くのに要る変数だけを選ぶ
const PASSED_ENV = new Set(
  ["SystemRoot", "windir", "ComSpec", "PATH", "PATHEXT", "TEMP", "TMP", "USERNAME", "USERPROFILE", "HOMEDRIVE", "HOMEPATH"]
    .concat(["HOME", "APPDATA", "LOCALAPPDATA", "ProgramData", "ProgramFiles", "ProgramFiles(x86)"])
    .map((name) => name.toUpperCase()),
);
function childEnv() {
  return {
    ...Object.fromEntries(Object.entries(process.env).filter(([name]) => PASSED_ENV.has(name.toUpperCase()))),
    // agy は起動のたびに自分を更新しうる。T3 Code が入れたものを書き換えると、T3 Code で使えなくなる
    AGY_CLI_DISABLE_AUTO_UPDATE: "true",
    GROK_DISABLE_AUTOUPDATER: "1",
    DISABLE_AUTOUPDATER: "1",
  };
}

async function stop(child) {
  if (!child.pid || child.exitCode !== null || child.signalCode !== null) return;
  const exited = once(child, "exit");
  // kill だけでは、孫のプロセスが残ることがある
  if (process.platform === "win32") {
    spawnSync("taskkill.exe", ["/PID", String(child.pid), "/T", "/F"], { windowsHide: true, stdio: "ignore", timeout: 10_000 });
  }
  child.kill("SIGKILL");
  await Promise.race([exited, new Promise((resolve) => setTimeout(resolve, 5_000).unref())]);
}

/** work に渡した launch で起動したプロセスを、成功・失敗・時間切れのどれでも止めてから戻る */
async function withProcess(timeout, work) {
  const children = [];
  const { promise: failed, reject } = Promise.withResolvers();
  const launch = (command, args, env = childEnv()) => {
    const child = spawn(command, args, { cwd: tmpdir(), env, windowsHide: true, stdio: ["pipe", "pipe", "ignore"] });
    children.push(child);
    child.on("error", () => reject(new ReadError("起動できない")));
    child.stdin.on("error", () => {});
    return child;
  };
  const timer = setTimeout(() => reject(new ReadError("時間切れ")), timeout);
  try {
    return await Promise.race([work(launch), failed]);
  } finally {
    clearTimeout(timer);
    await Promise.all(children.map(stop));
  }
}

const percent = (value) => {
  // 直すのは計算の誤差だけ。大きく外れた値は、単位などが変わったものとして扱う
  if (typeof value !== "number" || !(value > -1 && value < 101)) throw new ReadError("形が違う");
  return Math.min(100, Math.max(0, value));
};

/** Agent SDK の残量取得。質問は送らない */
async function claude({ command, timeout }) {
  let query;
  try {
    ({ query } = await import("@anthropic-ai/claude-agent-sdk"));
  } catch {
    throw new ReadError("SDK がない");
  }
  return withProcess(timeout, async (launch) => {
    const checkedAt = new Date().toISOString();
    const session = query({
      // 何も送らないまま開いておく入力
      prompt: (async function* () {
        await new Promise(() => {});
      })(),
      options: {
        cwd: tmpdir(),
        env: childEnv(),
        pathToClaudeCodeExecutable: command[0],
        spawnClaudeCodeProcess: ({ args, env }) => launch(command[0], [...command.slice(1), ...args], env),
        persistSession: false,
        settingSources: [],
        strictMcpConfig: true,
        tools: [],
      },
    });
    (async () => {
      for await (const _ of session);
    })().catch(() => {});
    try {
      const { rate_limits: limits } = await session.usage_EXPERIMENTAL_MAY_CHANGE_DO_NOT_RELY_ON_THIS_API_YET({ skipBehaviors: true });
      const window = (id, source) => ({
        id,
        used: percent(source?.utilization_precise ?? source?.utilization),
        resetsAt: source.resets_at ?? null,
      });
      return { checkedAt, windows: [window("5h", limits?.five_hour), window("weekly", limits?.seven_day)] };
    } finally {
      session.close();
    }
  });
}

/** agy usage --json。質問は送らない */
async function neon({ command, timeout }) {
  return withProcess(timeout, async (launch) => {
    const checkedAt = new Date().toISOString();
    const child = launch(command[0], [...command.slice(1), "usage", "--json"]);
    child.stdin.end();
    const closed = once(child, "close");
    // 起動に失敗すると、待つ前に失敗しうる。拾わないと送信ごと落ちる
    closed.catch(() => {});
    const chunks = [];
    let size = 0;
    for await (const chunk of child.stdout) {
      size += chunk.length;
      if (size > MAX_OUTPUT) throw new ReadError("出力が大きすぎる");
      chunks.push(chunk);
    }
    if ((await closed)[0] !== 0) throw new ReadError("取得を断られた");
    const buckets = JSON.parse(Buffer.concat(chunks).toString("utf8")).command.data.groups.flatMap((group) => group.buckets ?? []);
    const window = (id, bucketId) => {
      const bucket = buckets.find((b) => b.id === bucketId && b.window === id);
      // null を引くと 0 として計算され、「残り 0%」になってしまう
      if (typeof bucket?.remaining_fraction !== "number") throw new ReadError("形が違う");
      const used = percent((1 - bucket.remaining_fraction) * 100);
      // まだ使っていない枠は、リセット時刻がないか 1970年になる
      const untouched = !bucket.reset_time || Date.parse(bucket.reset_time) === 0;
      return { id, used, resetsAt: untouched ? null : bucket.reset_time };
    };
    return { checkedAt, windows: [window("5h", "gemini-5h"), window("weekly", "gemini-weekly")] };
  });
}

/** grok agent stdio の x.ai/billing。セッションは作らず、質問も送らない */
async function grok({ command, timeout }) {
  return withProcess(timeout, async (launch) => {
    const checkedAt = new Date().toISOString();
    const child = launch(command[0], [...command.slice(1), "agent", "--no-leader", "stdio"]);
    const lines = createInterface({ input: child.stdout })[Symbol.asyncIterator]();
    let id = 0;
    const call = async (method, params) => {
      id += 1;
      child.stdin.write(`${JSON.stringify({ jsonrpc: "2.0", id, method, params })}\n`);
      for (;;) {
        const { value, done } = await lines.next();
        if (done) throw new ReadError("途中で終わった");
        const message = JSON.parse(value);
        // 通知や、向こうからの依頼は読み飛ばす
        if (message.id !== id || message.method) continue;
        if (message.error) throw new ReadError("取得を断られた");
        return message.result;
      }
    };
    await call("initialize", { protocolVersion: 1, clientCapabilities: {}, clientInfo: { name: "ai-usage-widget", version: "1.0" } });
    const { config } = await call("_x.ai/billing", {});
    // 週の枠でなくなったら、形が違うものとして扱う
    if (config.currentPeriod.type !== "USAGE_PERIOD_TYPE_WEEKLY") throw new ReadError("形が違う");
    return { checkedAt, windows: [{ id: "weekly", used: percent(config.creditUsagePercent), resetsAt: config.currentPeriod.end }] };
  });
}

/** 公式の置き場所を先に見て、なければ T3 Code が今使っている版を探す。版ごとにフォルダが変わる */
export async function findAgy(home) {
  const official = join(home, "AppData", "Local", "agy", "bin", "agy.exe");
  if (await access(official).then(() => true, () => false)) return official;
  const root = join(home, ".t3", "tools", "antigravity-acp", "win32-x64");
  try {
    const { releaseId } = JSON.parse(await readFile(join(root, "active.json"), "utf8"));
    const found = join(root, "versions", releaseId, "agy.exe");
    await access(found);
    return found;
  } catch {
    throw new ReadError("agy が見つからない");
  }
}

const READERS = { claude, neon, grok };

/** サービスごとの、直接読む関数。command を渡すと、起動するコマンドを変えられる */
export function directReaders({ home = homedir(), commands = {}, timeout = TIMEOUT } = {}) {
  const find = {
    claude: () => join(home, ".local", "bin", "claude.exe"),
    neon: () => findAgy(home),
    grok: () => join(home, ".grok", "bin", "grok.exe"),
  };
  return Object.fromEntries(
    Object.entries(READERS).map(([service, read]) => [
      service,
      async () => {
        try {
          return await read({ command: commands[service] ?? [await find[service]()], timeout });
        } catch (error) {
          throw error instanceof ReadError ? error : new ReadError("形が違う");
        }
      },
    ]),
  );
}
