import assert from "node:assert/strict";
import { mkdir, mkdtemp, readFile, rm, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { after, before, test } from "node:test";
import { ReadError, directReaders, findAgy } from "./direct.mjs";

const RESET = "2030-01-12T00:00:00Z";
let dir;
before(async () => {
  dir = await mkdtemp(join(tmpdir(), "direct-"));
});
after(() => rm(dir, { recursive: true, maxRetries: 5 }));

let count = 0;
async function read(service, mode, timeout = 20_000) {
  const recordFile = join(dir, `${(count += 1)}.jsonl`);
  const command = [process.execPath, join(import.meta.dirname, "fake-cli.mjs"), service, mode, recordFile];
  const result = await directReaders({ commands: { [service]: command }, timeout })
    [service]()
    .then((usage) => ({ usage }), (error) => ({ error }));
  const records = (await readFile(recordFile, "utf8")).trim().split("\n").map((line) => JSON.parse(line));
  return { ...result, started: records[0], received: records.slice(1).map((r) => r.received) };
}
const isRunning = (pid) => {
  try {
    return process.kill(pid, 0);
  } catch {
    return false;
  }
};

const expected = {
  claude: [
    { id: "5h", used: 10.9, resetsAt: null },
    { id: "weekly", used: 30, resetsAt: RESET },
  ],
  neon: [
    { id: "5h", used: 0, resetsAt: null },
    { id: "weekly", used: 25, resetsAt: RESET },
  ],
  grok: [{ id: "weekly", used: 21, resetsAt: RESET }],
};
for (const [service, windows] of Object.entries(expected)) {
  test(`${service}: 決めた枠だけを、取り始めた時刻つきで返し、プロセスを残さない`, async () => {
    const from = Date.now();
    const { usage, started } = await read(service, "ok");
    assert.deepEqual(usage.windows, windows);
    const checkedAt = Date.parse(usage.checkedAt);
    assert.ok(checkedAt >= from && checkedAt <= Date.now());
    assert.equal(isRunning(started.pid), false);
  });

  test(`${service}: 答えが返らなければ、時間切れにしてプロセスを止める`, async () => {
    const { error, started } = await read(service, "hang", 3_000);
    assert.ok(error instanceof ReadError);
    assert.equal(error.message, "時間切れ");
    assert.equal(isRunning(started.pid), false);
  });

  for (const mode of ["exit", "garbage"]) {
    test(`${service}: ${mode} でも、受け取った文字を理由に入れない`, async () => {
      const { error } = await read(service, mode, 5_000);
      assert.ok(error instanceof ReadError);
      assert.doesNotMatch(error.message, /secret|[a-z]/i);
    });
  }
}

test("質問は送らない", async () => {
  assert.deepEqual((await read("claude", "ok")).received, ["initialize", "get_usage"]);
  assert.deepEqual((await read("grok", "ok")).received, ["initialize", "_x.ai/billing"]);
  assert.deepEqual((await read("neon", "ok")).started.args, ["usage", "--json"]);
});

test("grok に断られたときと、週の枠でなくなったときは失敗にする", async () => {
  assert.equal((await read("grok", "denied")).error.message, "取得を断られた");
  assert.equal((await read("grok", "monthly")).error.message, "形が違う");
});

test("neon の残りの割合が数値でないか、範囲を外れたら失敗にする", async () => {
  for (const value of ["null", '"0.75"', "false", "75", "-1"]) {
    assert.equal((await read("neon", `fraction:${value}`)).error?.message, "形が違う", value);
  }
  assert.equal((await read("neon", "fraction:0")).usage.windows[1].used, 100);
});

test("鍵を子プロセスに渡さず、自動更新を止める", async () => {
  Object.assign(process.env, { PC_WRITE_KEY: "k", OP_SERVICE_ACCOUNT_TOKEN: "t", WORKER_URL: "u" });
  try {
    for (const service of Object.keys(expected)) {
      const { env } = (await read(service, "ok")).started;
      for (const name of ["PC_WRITE_KEY", "OP_SERVICE_ACCOUNT_TOKEN", "WORKER_URL"]) assert.ok(!env.includes(name), `${service} ${name}`);
      for (const name of ["AGY_CLI_DISABLE_AUTO_UPDATE", "GROK_DISABLE_AUTOUPDATER", "DISABLE_AUTOUPDATER"]) assert.ok(env.includes(name));
    }
  } finally {
    for (const name of ["PC_WRITE_KEY", "OP_SERVICE_ACCOUNT_TOKEN", "WORKER_URL"]) delete process.env[name];
  }
});

for (const service of Object.keys(expected)) {
  test(`${service}: コマンドがなければ、起動できないと分かり、送信ごと落ちない`, async () => {
    const commands = { [service]: [join(dir, "missing.exe")] };
    await assert.rejects(directReaders({ commands })[service](), { message: "起動できない" });
    // 拾われない失敗があれば、ここでテストが落ちる
    await new Promise((resolve) => setTimeout(resolve, 200));
  });
}

test("agy は公式の置き場所、なければ T3 Code が使っている版を探す", async () => {
  const home = join(dir, "home");
  await assert.rejects(findAgy(home), { message: "agy が見つからない" });

  const root = join(home, ".t3", "tools", "antigravity-acp", "win32-x64");
  for (const release of ["old", "new"]) {
    await mkdir(join(root, "versions", release), { recursive: true });
    await writeFile(join(root, "versions", release, "agy.exe"), "");
    await writeFile(join(root, "active.json"), JSON.stringify({ releaseId: release }));
    assert.equal(await findAgy(home), join(root, "versions", release, "agy.exe"));
  }

  const official = join(home, "AppData", "Local", "agy", "bin");
  await mkdir(official, { recursive: true });
  await writeFile(join(official, "agy.exe"), "");
  assert.equal(await findAgy(home), join(official, "agy.exe"));
});
