#!/usr/bin/env node
import { pathToFileURL } from "node:url";
import { manageService } from "../src/service.js";
import {
  getRelayStatus,
  runDoctor,
  runSetup,
  runUninstall,
  startRelay,
  stopRelay,
} from "../src/cli.js";

function parseFlags(args) {
  const flags = {};
  const positional = [];
  for (let i = 0; i < args.length; i++) {
    const arg = args[i];
    if (!arg.startsWith("--")) {
      positional.push(arg);
      continue;
    }
    const eq = arg.indexOf("=");
    if (eq !== -1) {
      flags[arg.slice(2, eq)] = arg.slice(eq + 1);
      continue;
    }
    const key = arg.slice(2);
    if (key === "dry-run" || key === "daemon" || key === "probe" || key === "help" || key === "json") {
      flags[key] = true;
    } else if (i + 1 < args.length) {
      flags[key] = args[++i];
    } else {
      flags[key] = true;
    }
  }
  return { flags, positional };
}

function printHelp() {
  console.log(`SpatialPet Relay CLI

Usage:
  spatialpet-relay <command> [options]

Commands:
  setup       Configure local AI Harness hooks/plugins
              [--tool auto|dsh|claude-code|codex|antigravity|all] [--profile desktop]
              [--url http://127.0.0.1:8765] [--dry-run]
  service     install | status | uninstall  (current user's login service)
              [--port 8765] [--host 0.0.0.0] [--dry-run] [--json]
  start       Start the relay server for this session only
              [--daemon] [--port 8765] [--host 0.0.0.0]
  stop        Stop the background relay daemon
  status      Show relay server, connected PICO clients, and integration status
              [--port 8765] [--profile desktop]
  doctor      Verify Node, dependencies, relay health, and Harness integrations
              [--port 8765] [--profile desktop] [--probe]
  uninstall   Remove SpatialPet hooks/plugins while preserving user configs
              [--tool all|dsh|claude-code|codex|antigravity] [--profile desktop] [--dry-run]
`);
}

function formatEndpoints(lanIps, port = 8765) {
  const lines = [
    `  Emulator WS : ws://10.0.2.2:${port}/ws`,
    ...lanIps.map((ip) => `  Headset WS  : ws://${ip}:${port}/ws`),
    `  Debug Page  : http://127.0.0.1:${port}/debug`,
  ];
  return lines.join("\n");
}

function printSetupSummary(summary) {
  const prefix = summary.dryRun ? "[dry-run] " : "";
  if (summary.results.length === 0) {
    console.log(`${prefix}No matching Harness directories detected.`);
    return;
  }
  console.log(`${prefix}SpatialPet Relay setup summary:`);
  for (const item of summary.results) {
    const state = item.changed ? (summary.dryRun ? "would update" : "configured") : "up-to-date";
    console.log(`  - ${item.tool}: ${state}`);
    if (item.pluginPath) console.log(`      plugin : ${item.pluginPath}`);
    if (item.patchPath) console.log(`      patch  : ${item.patchPath}`);
    if (item.configPath) console.log(`      config : ${item.configPath}`);
    if (item.backupPath) console.log(`      backup : ${item.backupPath}${item.backedUp ? " (created)" : ""}`);
  }
  const port = Number(new URL(summary.relayUrl).port || 8765);
  console.log("\nConnection endpoints:");
  console.log(formatEndpoints(summary.lanIps, port));
}

function printUninstallSummary(summary) {
  const prefix = summary.dryRun ? "[dry-run] " : "";
  console.log(`${prefix}SpatialPet Relay uninstall summary:`);
  for (const item of summary.results) {
    const state = item.changed ? (summary.dryRun ? "would remove" : "removed") : "not installed";
    console.log(`  - ${item.tool}: ${state}`);
  }
}

function printStatus(status) {
  console.log(`Relay Server : ${status.online ? "ONLINE" : "OFFLINE"} (port ${status.port}${status.pid ? `, PID ${status.pid}` : ""})`);
  if (status.stalePidNote) {
    console.log(`PID Cleanup  : ${status.stalePidNote}`);
  }
  if (status.health) {
    console.log(`Uptime       : ${status.health.uptimeMs} ms | WS clients: ${status.health.wsClients} | Recent events: ${status.recentEventsCount}`);
  }
  console.log("\nHarness Integrations:");
  for (const [tool, info] of Object.entries(status.integrations)) {
    const label = info.configured ? "configured" : info.present ? "detected (not configured)" : "not detected";
    console.log(`  - ${tool}: ${label}`);
  }
  const tools = Object.values(status.tools);
  console.log("\nTool States:");
  if (tools.length === 0) {
    console.log("  (none reported yet)");
  } else {
    for (const item of tools) {
      console.log(`  - ${item.tool}: ${item.state}${item.detail ? ` (${item.detail})` : ""}`);
    }
  }
  console.log("\nConnected PICO / WS Clients:");
  if (status.clients.length === 0) {
    console.log("  (none)");
  } else {
    for (const client of status.clients) {
      const pets = client.pets?.map((p) => `${p.petId}->${p.tool}`).join(", ") || "none";
      console.log(`  - ${client.clientId} (registered=${client.registered}, pets=${pets})`);
    }
  }
  console.log("\nConnection Endpoints:");
  console.log(formatEndpoints(status.lanIps, status.port));
}

async function main() {
  const [command, ...rest] = process.argv.slice(2);
  const { flags, positional } = parseFlags(rest);
  if (!command || command === "--help" || command === "-h" || flags.help) {
    printHelp();
    return;
  }

  const port = flags.port ? Number(flags.port) : Number(process.env.PORT || 8765);
  const host = typeof flags.host === "string" ? flags.host : (process.env.HOST || "0.0.0.0");
  const profile = typeof flags.profile === "string" ? flags.profile : "desktop";
  const url = typeof flags.url === "string" ? flags.url : `http://127.0.0.1:${port}`;

  switch (command) {
    case "service": {
      const result = await manageService(positional[0], { port, host, dryRun: Boolean(flags["dry-run"]) });
      console.log(JSON.stringify(result, null, flags.json ? 0 : 2));
      break;
    }
    case "setup": {
      const summary = runSetup({
        tool: typeof flags.tool === "string" ? flags.tool : "auto",
        profile,
        url,
        dryRun: Boolean(flags["dry-run"]),
      });
      if (flags.json) console.log(JSON.stringify(summary, null, 2));
      else printSetupSummary(summary);
      break;
    }
    case "start": {
      const result = await startRelay({ daemon: Boolean(flags.daemon), port, host });
      if (flags.daemon || result.alreadyRunning) {
        if (flags.json) {
          console.log(JSON.stringify(result, null, 2));
        } else {
          if (result.stalePidNote) {
            console.log(result.stalePidNote);
          }
          if (result.alreadyRunning) {
            console.log(`SpatialPet Relay is already running (port ${result.port}${result.pid ? `, PID ${result.pid}` : ""}).`);
          } else {
            console.log(`SpatialPet Relay daemon started (PID ${result.pid}, port ${result.port}).`);
            console.log(`Log file: ${result.logFile}`);
          }
        }
      }
      break;
    }
    case "stop": {
      const result = await stopRelay();
      if (flags.json) {
        console.log(JSON.stringify(result, null, 2));
      } else if (result.stopped) {
        console.log(`Stopped SpatialPet Relay daemon (PID ${result.pid}).`);
      } else {
        console.log(`SpatialPet Relay daemon is not running (${result.reason}).`);
        if (result.note) console.log(result.note);
      }
      break;
    }
    case "status": {
      const status = await getRelayStatus({ port: flags.port ? port : undefined, profile });
      if (flags.json) console.log(JSON.stringify(status, null, 2));
      else printStatus(status);
      break;
    }
    case "doctor": {
      const report = await runDoctor({
        port: flags.port ? port : undefined,
        profile,
        probe: Boolean(flags.probe),
      });
      if (flags.json) {
        console.log(JSON.stringify(report, null, 2));
      } else {
        for (const check of report.checks) {
          console.log(`[${check.ok ? "OK" : "FAIL"}] ${check.name}: ${check.detail}`);
        }
      }
      if (!report.ok) process.exitCode = 1;
      break;
    }
    case "uninstall": {
      const summary = runUninstall({
        tool: typeof flags.tool === "string" ? flags.tool : "all",
        profile,
        dryRun: Boolean(flags["dry-run"]),
      });
      if (flags.json) console.log(JSON.stringify(summary, null, 2));
      else printUninstallSummary(summary);
      break;
    }
    default:
      console.error(`Unknown command: ${command}`);
      printHelp();
      process.exitCode = 1;
  }
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  await main();
}
