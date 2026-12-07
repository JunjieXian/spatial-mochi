import assert from "node:assert/strict";
import { spawnSync } from "node:child_process";
import path from "node:path";
import { test } from "node:test";
import { fileURLToPath } from "node:url";
import { forwardHook, parseArgs, shouldIgnorePayload } from "../bin/hook-forward.mjs";

const hookForwardPath = path.resolve(path.dirname(fileURLToPath(import.meta.url)), "../bin/hook-forward.mjs");

test("hook-forward parses arguments and filters internal Codex desktop sessions", () => {
  assert.deepEqual(
    parseArgs(["--tool", "codex", "--url=http://127.0.0.1:9000/", "--timeout", "400"]),
    { tool: "codex", url: "http://127.0.0.1:9000", timeoutMs: 400 },
  );

  assert.equal(shouldIgnorePayload("codex", { cwd: "C:\\Program Files\\WindowsApps\\OpenAI.Codex_1.0\\app" }), true);
  assert.equal(shouldIgnorePayload("codex", { cwd: "D:/Users/me/ambient-suggestions/run" }), true);
  assert.equal(shouldIgnorePayload("codex", { cwd: "D:\\Projects\\MyApp", hook_event_name: "PreToolUse" }), false);
  assert.equal(shouldIgnorePayload("claude-code", { cwd: "C:\\WindowsApps\\OpenAI.Codex" }), false);
});

test("hook-forward posts valid payloads and ignores failures safely", async () => {
  const calls = [];
  const res = await forwardHook({
    tool: "claude-code",
    url: "http://127.0.0.1:8765",
    rawInput: JSON.stringify({ hook_event_name: "PreToolUse", tool_name: "Bash" }),
    fetchImpl: async (url, init) => {
      calls.push({ url, body: JSON.parse(init.body) });
      return { ok: true };
    },
  });
  assert.deepEqual(res, { forwarded: true, ignored: false });
  assert.equal(calls.length, 1);
  assert.equal(calls[0].url, "http://127.0.0.1:8765/api/hooks/claude-code");

  const ignoredCodex = await forwardHook({
    tool: "codex",
    rawInput: JSON.stringify({ hook_event_name: "Stop", cwd: "C:\\WindowsApps\\OpenAI.Codex\\internal" }),
    fetchImpl: async () => {
      throw new Error("Should not fetch ignored session");
    },
  });
  assert.deepEqual(ignoredCodex, { forwarded: false, ignored: true });

  const failedNetwork = await forwardHook({
    tool: "codex",
    rawInput: JSON.stringify({ hook_event_name: "Stop", cwd: "D:\\Projects\\App" }),
    fetchImpl: async () => {
      throw new Error("ECONNREFUSED");
    },
  });
  assert.deepEqual(failedNetwork, { forwarded: false, ignored: false });
});

test("hook-forward CLI always exits 0 even when relay is unreachable or stdin is invalid", () => {
  const badTarget = spawnSync(
    process.execPath,
    [hookForwardPath, "--tool", "codex", "--url", "http://127.0.0.1:1", "--timeout", "150"],
    { input: JSON.stringify({ hook_event_name: "Stop", cwd: "D:\\Projects\\App" }), encoding: "utf8" },
  );
  assert.equal(badTarget.status, 0);

  const badJson = spawnSync(
    process.execPath,
    [hookForwardPath, "--tool", "claude-code"],
    { input: "{not-json", encoding: "utf8" },
  );
  assert.equal(badJson.status, 0);
});
