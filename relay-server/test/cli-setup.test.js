import assert from "node:assert/strict";
import { existsSync, mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { createServer } from "node:net";
import { tmpdir } from "node:os";
import path from "node:path";
import { test } from "node:test";
import {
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
    SPATIALPET_RELAY_HOME: path.join(root, ".spatialpet-relay"),
  };

  mkdirSync(path.join(env.DSH_HOME, "profiles", "desktop"), { recursive: true });
  mkdirSync(env.CLAUDE_HOME, { recursive: true });
  mkdirSync(env.CODEX_HOME, { recursive: true });

  return { root, env };
}

test("setup creates one-time backups, merges all 3 tools idempotently, and uninstall restores cleanly", (t) => {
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
  assert.equal(removed.results.every((item) => item.changed), true);
  assert.equal(existsSync(path.join(env.DSH_HOME, "profiles", "desktop", "spatialpet-hook.mjs")), false);
  assert.equal(readFileSync(dshPatchPath, "utf8"), originalDshPatch);
  assert.deepEqual(JSON.parse(readFileSync(claudeSettingsPath, "utf8")), originalClaude);
  assert.deepEqual(JSON.parse(readFileSync(codexHooksPath, "utf8")), originalCodex);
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
