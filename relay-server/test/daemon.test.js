import assert from "node:assert/strict";
import { spawn } from "node:child_process";
import { once } from "node:events";
import { existsSync, mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { createServer } from "node:net";
import { tmpdir } from "node:os";
import path from "node:path";
import { test } from "node:test";
import { fileURLToPath } from "node:url";
import {
  buildWindowsWmiLaunchPlan,
  getRelayStatus,
  isProcessAlive,
  quoteWindowsCommandArg,
  readPidFile,
  runDoctor,
  startRelay,
  stopRelay,
} from "../src/cli.js";
import { createRelayServer } from "../src/server.js";
import { manageService, servicePlan } from "../src/service.js";

const PACKAGE_ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), "..");
const INDEX_ENTRY = path.join(PACKAGE_ROOT, "src", "index.js");

test("login service plans preserve the executable, settings and paths without relying on PATH", async (t) => {
  const { root, env } = createTempStateEnv(t);
  const opts = { home: root, env: { ...env, XDG_CONFIG_HOME: root, SPATIALPET_DISCOVERY_PORT: "9876" },
    host: "127.0.0.1", port: 9021, executable: "/user's tools/node", server: "/pets & apps/index.js" };
  const windows = servicePlan({ ...opts, platform: "win32" });
  assert.match(windows.command, /'\/user''s tools\/node'/);
  assert.match(windows.command, /--watch-parent/);
  assert.match(windows.command, /-WindowStyle Hidden/);
  const mac = servicePlan({ ...opts, platform: "darwin" });
  assert.match(mac.content, /pets &amp; apps/);
  assert.match(mac.content, /SuccessfulExit/);
  const linux = servicePlan({ ...opts, platform: "linux" });
  assert.match(linux.content, /Restart=on-failure/);
  for (const text of [windows.command, mac.content, linux.content]) {
    for (const part of ["9021", "127.0.0.1", "9876", "relay.log"]) assert.ok(text.includes(part));
    assert.ok(!text.includes("--daemon"));
  }
  const preview = await manageService("install", { ...opts, platform: "linux", dryRun: true },
    () => assert.fail("preview must not run system commands"));
  assert.equal(existsSync(preview.file), false);
  assert.throws(() => servicePlan({ port: 0 }), /Invalid relay port/);
});

test("user service checks the OS registration separately from a live daemon", async (t) => {
  const { root, env } = createTempStateEnv(t);
  const server = createRelayServer().listen(0, "127.0.0.1");
  await once(server, "listening");
  t.after(() => new Promise(resolve => server.close(resolve)));
  const opts = { platform: "linux", env: { ...env, XDG_CONFIG_HOME: root }, port: server.address().port };
  const file = servicePlan(opts).file;
  const run = () => assert.fail("must not register or stop an unrelated service");
  const state = await manageService("status", opts, run);
  assert.equal(state.enabled, false);
  assert.equal(state.online, true);
  await assert.rejects(manageService("install", opts, run), /already online/);
  mkdirSync(path.dirname(file), { recursive: true });
  writeFileSync(file, "unrelated");
  await assert.rejects(manageService("uninstall", opts, run), /unrelated service/);
  assert.equal(readFileSync(file, "utf8"), "unrelated");
});

function createTempStateEnv(t) {
  const root = mkdtempSync(path.join(tmpdir(), "spatialpet-daemon-test-"));
  t.after(() => rmSync(root, { recursive: true, force: true }));
  const relayHome = path.join(root, "relay state with spaces");
  mkdirSync(relayHome, { recursive: true });
  return {
    root,
    relayHome,
    env: {
      ...process.env,
      HOME: root,
      USERPROFILE: root,
      DSH_HOME: path.join(root, ".dsh"),
      CLAUDE_HOME: path.join(root, ".claude"),
      CODEX_HOME: path.join(root, ".codex"),
      SPATIALPET_RELAY_HOME: relayHome,
    },
  };
}

async function getFreePort() {
  return new Promise((resolve, reject) => {
    const srv = createServer();
    srv.listen(0, "127.0.0.1", () => {
      const { port } = srv.address();
      srv.close((err) => (err ? reject(err) : resolve(port)));
    });
  });
}

async function getGuaranteedDeadPid() {
  const child = spawn(process.execPath, ["-e", "process.exit(0)"], { stdio: "ignore" });
  const deadPid = child.pid;
  await once(child, "exit");
  // Wait briefly in case Windows kernel retains exit handle momentarily
  for (let i = 0; i < 20 && isProcessAlive(deadPid); i++) {
    await new Promise((resolve) => setTimeout(resolve, 25));
  }
  assert.equal(isProcessAlive(deadPid), false);
  return deadPid;
}

test("quoteWindowsCommandArg and buildWindowsWmiLaunchPlan safely escape paths with spaces and quotes", () => {
  assert.equal(quoteWindowsCommandArg("--port"), "--port");
  assert.equal(
    quoteWindowsCommandArg('C:\\Program Files\\nodejs\\node.exe'),
    '"C:\\Program Files\\nodejs\\node.exe"',
  );
  assert.equal(
    quoteWindowsCommandArg('C:\\My Dir\\sub\\'),
    '"C:\\My Dir\\sub\\\\"',
  );
  assert.equal(
    quoteWindowsCommandArg('val"with quotes'),
    '"val\\"with quotes"',
  );

  const plan = buildWindowsWmiLaunchPlan({
    execPath: "C:\\Program Files\\nodejs\\node.exe",
    serverEntryPath: "D:\\My Workspace\\Spatial Pet\\relay-server\\src\\index.js",
    cwd: "D:\\My Workspace\\Spatial Pet\\relay-server",
    host: "127.0.0.1",
    port: 18765,
    logFile: "C:\\Users\\Alice Smith\\.spatialpet-relay\\relay.log",
  });

  assert.equal(
    plan.commandLine,
    '"C:\\Program Files\\nodejs\\node.exe" "D:\\My Workspace\\Spatial Pet\\relay-server\\src\\index.js" --host 127.0.0.1 --port 18765 --log-file "C:\\Users\\Alice Smith\\.spatialpet-relay\\relay.log"',
  );
  assert.match(plan.script, /New-CimInstance -ClassName Win32_ProcessStartup -Property @\{ ShowWindow = \[uint16\]0 \} -ClientOnly/);
  assert.match(plan.script, /Invoke-CimMethod -ClassName Win32_Process -MethodName Create/);
  assert.ok(plan.powershellArgs.includes("-EncodedCommand"));
  const decoded = Buffer.from(plan.powershellArgs.at(-1), "base64").toString("utf16le");
  assert.equal(decoded, plan.script);
});

test("readPidFile, status, doctor, stop, and start automatically clean stale relay.pid", async (t) => {
  const { relayHome, env } = createTempStateEnv(t);
  const pidFile = path.join(relayHome, "relay.pid");
  const deadPid = await getGuaranteedDeadPid();
  const port = await getFreePort();

  // 1. status & doctor auto-clean stale PID
  writeFileSync(pidFile, JSON.stringify({ pid: deadPid, host: "127.0.0.1", port }), "utf8");
  const status = await getRelayStatus({ env });
  assert.equal(status.online, false);
  assert.equal(status.pid, null);
  assert.equal(status.stalePid, deadPid);
  assert.equal(status.stalePidCleaned, true);
  assert.match(status.stalePidNote, new RegExp(String(deadPid)));
  assert.equal(existsSync(pidFile), false);

  writeFileSync(pidFile, JSON.stringify({ pid: deadPid, host: "127.0.0.1", port }), "utf8");
  const report = await runDoctor({ env });
  assert.equal(existsSync(pidFile), false);
  const healthCheck = report.checks.find((c) => c.name === "relay-health");
  assert.equal(healthCheck.ok, false);
  assert.match(healthCheck.detail, /Removed stale relay\.pid/);

  // 2. stop auto-cleans stale PID
  writeFileSync(pidFile, JSON.stringify({ pid: deadPid, host: "127.0.0.1", port }), "utf8");
  const stopResult = await stopRelay({ env });
  assert.equal(stopResult.stopped, false);
  assert.equal(stopResult.reason, "stale-pid-cleaned");
  assert.equal(stopResult.pid, deadPid);
  assert.equal(existsSync(pidFile), false);

  // 3. readPidFile cleans invalid content
  writeFileSync(pidFile, "not-a-valid-pid", "utf8");
  const invalidState = readPidFile(pidFile, { cleanStale: true });
  assert.equal(invalidState.alive, false);
  assert.equal(invalidState.cleaned, true);
  assert.equal(existsSync(pidFile), false);

  // 4. start cleans stale PID and starts cleanly
  t.after(async () => {
    await stopRelay({ env }).catch(() => {});
  });
  writeFileSync(pidFile, JSON.stringify({ pid: deadPid, host: "127.0.0.1", port }), "utf8");
  const started = await startRelay({ daemon: true, port, host: "127.0.0.1", env });
  assert.equal(started.alreadyRunning, false);
  assert.equal(started.stalePidCleaned, deadPid);
  assert.ok(started.pid > 0 && started.pid !== deadPid);
  assert.equal(existsSync(pidFile), true);
  assert.equal(existsSync(started.logFile), true);
});

test("startRelay is idempotent when target port /api/health is already served externally", async (t) => {
  const { relayHome, env } = createTempStateEnv(t);
  const pidFile = path.join(relayHome, "relay.pid");
  const srv = createRelayServer();
  await new Promise((resolve) => srv.listen(0, "127.0.0.1", resolve));
  t.after(() => new Promise((resolve) => srv.close(resolve)));

  const { port } = srv.address();
  const result = await startRelay({ daemon: true, port, host: "127.0.0.1", env });
  assert.equal(result.alreadyRunning, true);
  assert.equal(result.pid, null);
  assert.equal(result.port, port);
  assert.equal(result.health.ok, true);
  assert.equal(existsSync(pidFile), false);
});

test("index.js appends stdout/stderr logs to --log-file including paths with spaces", async (t) => {
  const { root } = createTempStateEnv(t);
  const logDir = path.join(root, "logs with spaces");
  const logFile = path.join(logDir, "relay output.log");
  mkdirSync(logDir, { recursive: true });
  writeFileSync(logFile, "PREVIOUS LOG LINE\n", "utf8");

  const port = await getFreePort();
  const child = spawn(
    process.execPath,
    [INDEX_ENTRY, "--host", "127.0.0.1", "--port", String(port), "--log-file", logFile],
    { cwd: PACKAGE_ROOT, stdio: "ignore" },
  );
  t.after(() => {
    try { child.kill("SIGTERM"); } catch {}
  });

  let healthy = false;
  for (let i = 0; i < 40; i++) {
    try {
      const res = await fetch(`http://127.0.0.1:${port}/api/health`);
      if (res.status === 200) {
        healthy = true;
        break;
      }
    } catch {}
    await new Promise((resolve) => setTimeout(resolve, 100));
  }
  assert.equal(healthy, true);

  const logContent = readFileSync(logFile, "utf8");
  assert.match(logContent, /^PREVIOUS LOG LINE\n/);
  assert.match(logContent, new RegExp(`SpatialPet Relay listening on 127\\.0\\.0\\.1:${port}`));
  assert.match(logContent, /WS\s+ws:\/\/127\.0\.0\.1:/);
});

test("startRelay falls back to detached spawn when WMI is disabled", async (t) => {
  const { env } = createTempStateEnv(t);
  const port = await getFreePort();
  const fallbackEnv = { ...env, SPATIALPET_RELAY_DISABLE_WMI: "1" };

  t.after(async () => {
    await stopRelay({ env: fallbackEnv }).catch(() => {});
  });

  const started = await startRelay({ daemon: true, port, host: "127.0.0.1", env: fallbackEnv });
  assert.equal(started.alreadyRunning, false);
  assert.equal(started.launchMethod, "spawn");
  assert.equal(started.health.ok, true);
  assert.ok(isProcessAlive(started.pid));
});
