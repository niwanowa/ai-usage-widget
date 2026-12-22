import assert from "node:assert/strict";
import { spawnSync } from "node:child_process";
import { existsSync } from "node:fs";
import { mkdtemp, readFile, rm, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { after, before, test } from "node:test";

let dir;
before(async () => (dir = await mkdtemp(join(tmpdir(), "run-"))));
after(() => rm(dir, { recursive: true }));

/** op の代わりに script を動かす。null なら、ないファイルを指す */
async function run(name, script) {
  const opScript = join(dir, `${name}.ps1`);
  const logFile = join(dir, `${name}.log`);
  if (script !== null) await writeFile(opScript, script);
  await writeFile(logFile, "前回 終了コード 0\n送信: grok\n");
  const { status } = spawnSync(
    "powershell.exe",
    ["-NoProfile", "-NonInteractive", "-ExecutionPolicy", "Bypass", "-File", join(import.meta.dirname, "run.ps1")].concat(
      ["-OpScript", opScript, "-LogFile", logFile],
    ),
  );
  assert.ok(existsSync(logFile));
  return { status, log: await readFile(logFile, "utf8") };
}

const onWindows = { skip: process.platform !== "win32" };

test("成功したら、その出力を残す", onWindows, async () => {
  const { status, log } = await run("ok", "Write-Output 'sent'; exit 0");
  assert.equal(status, 0);
  assert.match(log, /終了コード 0\r?\nsent/);
});

const failures = {
  "スクリプトがない": ["missing", null, /終了コード 1\r?\nop か node を実行できません/],
  "例外で止まる": ["throw", "throw 'secret'", /終了コード 1\r?\nop か node を実行できません/],
  "標準エラーに書いて終わる": ["stderr", "[Console]::Error.WriteLine('secret'); exit 3", /終了コード 3\r?\nop か node を実行できません/],
  "終了コードを返さない": ["nocode", "$null", /終了コード 1\r?\nop か node を実行できません/],
  "send.mjs が失敗を出力する": ["http", "Write-Output 'HTTP 429'; exit 1", /終了コード 1\r?\nHTTP 429/],
};
for (const [name, [file, script, expected]] of Object.entries(failures)) {
  test(`${name}ときは失敗を残し、前回の成功も例外の文も残さない`, onWindows, async () => {
    const { status, log } = await run(file, script);
    assert.notEqual(status, 0);
    assert.match(log, expected);
    assert.doesNotMatch(log, /前回|終了コード 0|grok|secret/);
  });
}
