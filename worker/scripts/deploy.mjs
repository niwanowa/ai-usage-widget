// 実 ID 入りの設定を Git 管理外の wrangler.local.jsonc に作り、それを使ってデプロイする
import { spawnSync } from "node:child_process";
import { readFileSync, writeFileSync } from "node:fs";
import { dirname, resolve } from "node:path";
import { fileURLToPath } from "node:url";

const root = resolve(dirname(fileURLToPath(import.meta.url)), "..");
const id = readFileSync(resolve(root, ".kv-namespace-id"), "utf8").trim();
if (!/^[0-9a-f]{32}$/.test(id)) throw new Error(".kv-namespace-id に KV の ID がありません");

const source = readFileSync(resolve(root, "wrangler.jsonc"), "utf8");
const config = source.replace("SET_BY_DEPLOY_SCRIPT", id);
if (config === source) throw new Error("wrangler.jsonc に仮の ID がありません");
writeFileSync(resolve(root, "wrangler.local.jsonc"), config);

const wrangler = resolve(root, "node_modules/wrangler/bin/wrangler.js");
const args = [wrangler, "deploy", "--config", "wrangler.local.jsonc", ...process.argv.slice(2)];
process.exit(spawnSync(process.execPath, args, { cwd: root, stdio: "inherit" }).status ?? 1);
