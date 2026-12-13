import assert from "node:assert/strict";
import { execSync } from "node:child_process";
import { on } from "node:events";
import { pathToFileURL } from "node:url";
import { WebSocket } from "ws";
import { existsSync, mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { createServer } from "node:net";
import { tmpdir } from "node:os";
import path from "node:path";
import { test } from "node:test";
import {
  inspectIntegrations,
  resolvePaths,
  removeDshPatchFromYaml,
  runDoctor,
  runSetup,
  runUninstall,
  startRelay,
  stopRelay,
  upsertDshPatchYaml,
} from "../src/cli.js";

function createIsolatedHomes(t) {
  const root = mkdtempSync(path.join(tmpdir(), "spatialpet-relay-test-"));
  t.after(() => rmSync(root, { recursive: true, force: true }));

  const env = {
    ...process.env,
    HOME: root,
    USERPROFILE: root,
    DSH_HOME: path.join(root, ".dsh"),
    CLAUDE_HOME: path.join(root, ".claude"),
    CODEX_HOME: path.join(root, ".codex"),
    ANTIGRAVITY_HOME: path.join(root, ".gemini"),
    SPATIALPET_RELAY_HOME: path.join(root, ".spatialpet-relay"),
  };

  mkdirSync(path.join(env.DSH_HOME, "profiles", "desktop"), { recursive: true });
  mkdirSync(env.CLAUDE_HOME, { recursive: true });
  mkdirSync(env.CODEX_HOME, { recursive: true });

  return { root, env };
}

test("setup creates one-time backups, merges detected tools idempotently, and uninstall restores cleanly", (t) => {
  const { env } = createIsolatedHomes(t);

  const dshPatchPath = path.join(env.DSH_HOME, "profiles", "desktop", "cordis.patch.yml");
  const originalDshPatch = [
    "# User patch",
    "- id: agent-default-model",
    '  name: "@deepseek-ai/dsh-agent-default-model"',
    "  config:",
    "    model: deepseek-flash",
    "- id: settings",
    '  disabled: !!js "!ctx.get(\'profileContext\')"',
    "",
  ].join("\n");
  writeFileSync(dshPatchPath, originalDshPatch, "utf8");

  const claudeSettingsPath = path.join(env.CLAUDE_HOME, "settings.json");
  const originalClaude = {
    theme: "dark",
    hooks: {
      PreToolUse: [
        { matcher: "Bash", hooks: [{ type: "command", command: "echo user-pre", timeout: 5 }] },
      ],
    },
  };
  writeFileSync(claudeSettingsPath, `${JSON.stringify(originalClaude, null, 2)}\n`, "utf8");

  const codexHooksPath = path.join(env.CODEX_HOME, "hooks.json");
  const originalCodex = {
    hooks: {
      Stop: [{ hooks: [{ type: "command", command: "echo user-stop", timeout: 5 }] }],
    },
  };
  writeFileSync(codexHooksPath, `${JSON.stringify(originalCodex, null, 2)}\n`, "utf8");

  // Dry run must not mutate or back up anything
  const dry = runSetup({ tool: "auto", dryRun: true, env });
  assert.deepEqual(dry.selected, ["dsh", "claude-code", "codex"]);
  assert.equal(existsSync(`${dshPatchPath}.spatialpet.bak`), false);
  assert.equal(readFileSync(dshPatchPath, "utf8"), originalDshPatch);

  // First real setup
  const first = runSetup({ tool: "auto", env });
  assert.equal(first.results.every((item) => item.changed && item.backedUp), true);
  assert.equal(readFileSync(`${dshPatchPath}.spatialpet.bak`, "utf8"), originalDshPatch);
  assert.equal(JSON.parse(readFileSync(`${claudeSettingsPath}.spatialpet.bak`, "utf8")).theme, "dark");
  assert.ok(existsSync(`${codexHooksPath}.spatialpet.bak`));

  const dshAfterFirst = readFileSync(dshPatchPath, "utf8");
  const claudeAfterFirst = readFileSync(claudeSettingsPath, "utf8");
  const codexAfterFirst = readFileSync(codexHooksPath, "utf8");
  assert.match(dshAfterFirst, /id: spatialpet-hook/);
  assert.match(dshAfterFirst, /disabled: !!js "!ctx\.get\('profileContext'\)"/);
  assert.ok(existsSync(path.join(env.DSH_HOME, "profiles", "desktop", "spatialpet-hook.mjs")));

  // Second setup is strictly idempotent and preserves original backup
  const second = runSetup({ tool: "auto", env });
  assert.equal(second.results.every((item) => !item.changed && !item.backedUp), true);
  assert.equal(readFileSync(dshPatchPath, "utf8"), dshAfterFirst);
  assert.equal(readFileSync(claudeSettingsPath, "utf8"), claudeAfterFirst);
  assert.equal(readFileSync(codexHooksPath, "utf8"), codexAfterFirst);

  // Uninstall removes SpatialPet entries and preserves user entries
  const removed = runUninstall({ tool: "all", env });
  assert.deepEqual(removed.results.filter(item => item.changed).map(item => item.tool), first.selected);
  assert.equal(existsSync(env.ANTIGRAVITY_HOME), false);
  assert.equal(existsSync(path.join(env.DSH_HOME, "profiles", "desktop", "spatialpet-hook.mjs")), false);
  assert.equal(readFileSync(dshPatchPath, "utf8"), originalDshPatch);
  assert.deepEqual(JSON.parse(readFileSync(claudeSettingsPath, "utf8")), originalClaude);
  assert.deepEqual(JSON.parse(readFileSync(codexHooksPath, "utf8")), originalCodex);
});

test("Antigravity uses a named global group and preserves other hooks on setup and removal", (t) => {
  const { env } = createIsolatedHomes(t);
  const file = path.join(env.ANTIGRAVITY_HOME, "config", "hooks.json");
  mkdirSync(path.dirname(file), { recursive: true });
  const original = { "orca-status": { Stop: [{ type: "command", command: "echo done" }] } };
  writeFileSync(file, JSON.stringify(original));
  const load = () => JSON.parse(readFileSync(file, "utf8"));
  const status = () => inspectIntegrations(resolvePaths(env)).antigravity;
  assert.ok(runSetup({ env, dryRun: true }).selected.includes("antigravity"));
  assert.deepEqual(load(), original);
  assert.equal(existsSync(file + ".spatialpet.bak"), false);
  const first = runSetup({ env, tool: "agy" });
  assert.deepEqual(first.selected, ["antigravity"]);
  assert.deepEqual(JSON.parse(readFileSync(file + ".spatialpet.bak", "utf8")), original);
  assert.deepEqual(load()["orca-status"], original["orca-status"]);
  assert.equal(status().configured, true);
  assert.equal(runSetup({ env, tool: "antigravity" }).results[0].changed, false);
  const group = load()["spatialpet-relay"];
  assert.equal(group.PreToolUse[0].matcher, "*");
  assert.match(group.PreToolUse[0].hooks[0].command, /--tool antigravity/);
  assert.equal(group.Stop[0].command, group.PreInvocation[0].command);
  group.enabled = false;
  writeFileSync(file, JSON.stringify({ ...original, "spatialpet-relay": group }));
  assert.equal(status().configured, false);
  runUninstall({ env, tool: "all", dryRun: true });
  assert.ok(load()["spatialpet-relay"]);
  runUninstall({ env, tool: "antigravity" });
  assert.deepEqual(load(), original);
  assert.equal(runUninstall({ env, tool: "agy" }).results[0].changed, false);
  writeFileSync(file, JSON.stringify({ "spatialpet-relay": original["orca-status"] }));
  assert.throws(() => runSetup({ env, tool: "antigravity" }), /already in use/);
  assert.throws(() => runUninstall({ env, tool: "antigravity" }), /already in use/);
});

test("cordis.patch.yml helper handles empty arrays and shared insert blocks", () => {
  const emptyResult = upsertDshPatchYaml("# empty\n[]\n", { relayUrl: "http://127.0.0.1:8765" });
  assert.match(emptyResult, /- insert:/);
  assert.equal(removeDshPatchFromYaml(emptyResult), "# empty\n[]\n");

  const sharedInsert = [
    "- insert:",
    "    - id: other-plugin",
    '      name: "@local/other"',
    "    - id: spatialpet-hook",
    '      name: "./spatialpet-hook.mjs"',
    "      config:",
    '        relayUrl: "http://127.0.0.1:8765"',
    "",
  ].join("\n");
  const stripped = removeDshPatchFromYaml(sharedInsert);
  assert.match(stripped, /id: other-plugin/);
  assert.doesNotMatch(stripped, /id: spatialpet-hook/);
});

async function getFreePort() {
  return new Promise((resolve, reject) => {
    const srv = createServer();
    srv.listen(0, "127.0.0.1", () => {
      const { port } = srv.address();
      srv.close((err) => (err ? reject(err) : resolve(port)));
    });
  });
}

test("installed hooks publish independent Harness IDs to one multi-character socket", async (t) => {
  const { env } = createIsolatedHomes(t);
  const port = await getFreePort();
  const url = "http://127.0.0.1:" + port;
  mkdirSync(path.join(env.ANTIGRAVITY_HOME, "antigravity-cli"), { recursive: true });
  runSetup({ tool: "auto", url, env });
  await startRelay({ daemon: true, port, host: "127.0.0.1", env });
  const socket = new WebSocket("ws://127.0.0.1:" + port + "/ws");
  t.after(async () => {
    socket.terminate();
    await stopRelay({ env });
  });
  const events = on(socket, "message", { signal: AbortSignal.timeout(10000) });
  const next = async () => JSON.parse((await events.next()).value[0]);
  assert.deepEqual(await next(), { type: "snapshot", tools: {} });
  const { createHookController } = await import(pathToFileURL(
    path.join(env.DSH_HOME, "profiles", "desktop", "spatialpet-hook.mjs")));
  createHookController({ relayUrl: url }).onAgentStatus({ status: "running" });
  const dsh = await next();
  assert.equal(dsh.tool, "dsh");
  assert.equal(dsh.state, "thinking");
  for (const [tool, file] of [["codex", path.join(env.CODEX_HOME, "hooks.json")],
    ["claude-code", path.join(env.CLAUDE_HOME, "settings.json")]]) {
    const { command } = JSON.parse(readFileSync(file, "utf8")).hooks.PreToolUse[0].hooks[0];
    execSync(command, { env, windowsHide: true, timeout: 5000,
      input: JSON.stringify({ hook_event_name: "PreToolUse", tool: "dsh", tool_name: "shell" }) });
    const update = await next();
    assert.equal(update.type, "state_update");
    assert.equal(update.tool, tool);
    assert.equal(update.state, "working");
  }
  const agy = JSON.parse(readFileSync(path.join(env.ANTIGRAVITY_HOME, "config", "hooks.json"), "utf8"))["spatialpet-relay"];
  const reply = execSync(agy.PreToolUse[0].hooks[0].command, { env, windowsHide: true, timeout: 5000,
    input: JSON.stringify({ hookEventName: "PreToolUse", conversationId: "a1", tool: "codex",
      toolCall: { name: "ask_question", args: { questions: ["private"] } } }) });
  assert.deepEqual(JSON.parse(reply), { decision: "allow" });
  const update = await next();
  assert.equal(update.tool, "antigravity");
  assert.equal(update.state, "waiting");
  assert.equal(update.sessionId, "a1");
  const { tools } = await (await fetch(url + "/api/status")).json();
  assert.equal(tools.dsh.state, "thinking");
  assert.equal(tools.codex.state, "working");
  assert.deepEqual(Object.keys(tools).sort(), ["antigravity", "claude-code", "codex", "dsh"]);
  const report = await runDoctor({ port, probe: true, env });
  assert.equal(report.ok, true, JSON.stringify(report.checks));
  assert.ok(report.checks.some(check => check.detail.includes("/api/hooks/antigravity")));
  assert.equal(report.status.recentEventsCount, 4);
});

test("daemon start, idempotent re-start, doctor --probe, and stop work on isolated state dir", async (t) => {
  const { env } = createIsolatedHomes(t);
  runSetup({ tool: "dsh", env });
  const port = await getFreePort();

  t.after(async () => {
    await stopRelay({ env }).catch(() => {});
  });

  const started = await startRelay({ daemon: true, port, host: "127.0.0.1", env });
  assert.equal(started.alreadyRunning, false);
  assert.ok(started.pid > 0);
  assert.equal(started.health.ok, true);

  const secondStart = await startRelay({ daemon: true, port, host: "127.0.0.1", env });
  assert.equal(secondStart.alreadyRunning, true);
  assert.equal(secondStart.pid, started.pid);

  const report = await runDoctor({ port, probe: true, env });
  assert.equal(report.ok, true, JSON.stringify(report.checks));
  assert.deepEqual(report.status.tools, {});
  assert.equal(report.status.recentEventsCount, 0);

  const stopped = await stopRelay({ env });
  assert.equal(stopped.stopped, true);
  assert.equal(stopped.pid, started.pid);

  const secondStop = await stopRelay({ env });
  assert.equal(secondStop.stopped, false);
});
