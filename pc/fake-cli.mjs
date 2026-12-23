// direct.test.mjs が claude・agy・grok の代わりに動かす。受け取ったものを記録し、mode に応じて答える
import { appendFileSync } from "node:fs";
import { createInterface } from "node:readline";

const [service, mode, recordFile, ...args] = process.argv.slice(2);
const record = (value) => appendFileSync(recordFile, `${JSON.stringify(value)}\n`);
record({ pid: process.pid, args, env: Object.keys(process.env) });

const RESET = "2030-01-12T00:00:00Z";
const print = (value) => process.stdout.write(`${JSON.stringify(value)}\n`);

if (mode === "hang") setInterval(() => {}, 1000);
else if (mode === "exit") process.exitCode = 3;
else if (mode === "garbage") print("secret");
else if (service === "neon") {
  const buckets = [
    { id: "gemini-weekly", window: "weekly", remaining_fraction: mode.startsWith("fraction:") ? JSON.parse(mode.slice(9)) : 0.75, reset_time: RESET },
    { id: "gemini-5h", window: "5h", remaining_fraction: 1, reset_time: "1970-01-01T00:00:00Z" },
  ];
  print({ status: "SUCCESS", command: { name: "usage", data: { groups: [{ name: "x" }, { buckets }] } } });
} else {
  createInterface({ input: process.stdin }).on("line", (line) => {
    const message = JSON.parse(line);
    record({ received: message.method ?? message.request?.subtype ?? message.type });
    if (service === "grok") {
      print({ jsonrpc: "2.0", method: "_x.ai/notice", params: {} });
      if (mode === "denied" && message.method === "_x.ai/billing") {
        return print({ jsonrpc: "2.0", id: message.id, error: { code: -32000, message: "secret" } });
      }
      const type = mode === "monthly" ? "USAGE_PERIOD_TYPE_MONTHLY" : "USAGE_PERIOD_TYPE_WEEKLY";
      return print({ jsonrpc: "2.0", id: message.id, result: { config: { creditUsagePercent: 21, currentPeriod: { type, end: RESET } } } });
    }
    const response =
      message.request?.subtype === "get_usage"
        ? {
            session: {},
            rate_limits_available: true,
            rate_limits: {
              five_hour: { utilization: 11, utilization_precise: 10.9, resets_at: null },
              seven_day: { utilization: 30, resets_at: RESET },
            },
          }
        : { commands: [], models: [], account: {} };
    print({ type: "control_response", response: { subtype: "success", request_id: message.request_id, response } });
  });
}
