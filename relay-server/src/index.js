import { mkdirSync, openSync, writeSync } from "node:fs";
import { networkInterfaces } from "node:os";
import path from "node:path";
import { createDiscoveryResponder, DEFAULT_DISCOVERY_PORT } from "./discovery.js";
import { createRelayServer } from "./server.js";

function parseDiscoveryPort(rawValue, fallback = DEFAULT_DISCOVERY_PORT) {
  if (rawValue === undefined || rawValue === null || String(rawValue).trim() === "") {
    return fallback;
  }
  const parsed = Number(rawValue);
  return Number.isInteger(parsed) ? parsed : fallback;
}

function isLoopbackHost(host) {
  const normalized = String(host || "").trim().toLowerCase();
  return normalized === "127.0.0.1" || normalized === "::1" || normalized === "localhost";
}

function parseServerArgs(argv, env = process.env) {
  let host = env.HOST || "0.0.0.0";
  let port = Number(env.PORT || 8765);
  let discoveryPort = parseDiscoveryPort(env.SPATIALPET_DISCOVERY_PORT, DEFAULT_DISCOVERY_PORT);
  let logFile = env.SPATIALPET_RELAY_LOG_FILE || "";

  for (let i = 0; i < argv.length; i++) {
    const arg = argv[i];
    if (arg === "--host" && i + 1 < argv.length) {
      host = argv[++i];
    } else if (arg.startsWith("--host=")) {
      host = arg.slice("--host=".length);
    } else if (arg === "--port" && i + 1 < argv.length) {
      port = Number(argv[++i]);
    } else if (arg.startsWith("--port=")) {
      port = Number(arg.slice("--port=".length));
    } else if (arg === "--discovery-port" && i + 1 < argv.length) {
      discoveryPort = parseDiscoveryPort(argv[++i], discoveryPort);
    } else if (arg.startsWith("--discovery-port=")) {
      discoveryPort = parseDiscoveryPort(arg.slice("--discovery-port=".length), discoveryPort);
    } else if (arg === "--log-file" && i + 1 < argv.length) {
      logFile = argv[++i];
    } else if (arg.startsWith("--log-file=")) {
      logFile = arg.slice("--log-file=".length);
    }
  }

  return { host, port, discoveryPort, logFile: logFile.trim() };
}

function redirectOutputToLogFile(logFilePath) {
  const resolved = path.resolve(logFilePath);
  mkdirSync(path.dirname(resolved), { recursive: true });
  const fd = openSync(resolved, "a");

  const writeToFd = (chunk, encoding, callback) => {
    const cb = typeof encoding === "function" ? encoding : callback;
    const enc = typeof encoding === "string" ? encoding : "utf8";
    try {
      const buf = typeof chunk === "string"
        ? Buffer.from(chunk, enc)
        : Buffer.isBuffer(chunk) || ArrayBuffer.isView(chunk)
          ? chunk
          : Buffer.from(String(chunk), enc);
      writeSync(fd, buf);
      if (typeof cb === "function") cb();
      return true;
    } catch {
      if (typeof cb === "function") cb();
      return false;
    }
  };

  process.stdout.write = writeToFd;
  process.stderr.write = writeToFd;
  return fd;
}

const { host, port, discoveryPort, logFile } = parseServerArgs(process.argv.slice(2));
// Task Scheduler stops its PowerShell action without stopping the console child.
// Release the port when the task ends, including during service upgrades.
if (process.platform === "win32" && process.argv.includes("--watch-parent")) {
  const parent = process.ppid;
  setInterval(() => {
    try {
      process.kill(parent, 0);
    } catch (error) {
      if (error.code === "ESRCH") process.exit(0);
    }
  }, 500).unref();
}
if (logFile) {
  redirectOutputToLogFile(logFile);
  process.on("uncaughtException", (error) => {
    console.error(error);
    process.exit(1);
  });
  process.on("unhandledRejection", (reason) => {
    console.error(reason);
    process.exit(1);
  });
}

const server = createRelayServer();
let discoveryResponder = null;

server.on("error", (error) => {
  console.error(`SpatialPet Relay could not start: ${error.message}`);
  process.exitCode = 1;
});

server.on("close", () => {
  discoveryResponder?.close();
});

for (const signal of ["SIGINT", "SIGTERM"]) {
  process.on(signal, () => {
    Promise.resolve(discoveryResponder?.close()).finally(() => {
      server.close(() => process.exit(0));
    });
  });
}

server.listen(port, host, async () => {
  const address = server.address();
  const lan = Object.values(networkInterfaces()).flat()
    .filter(({ family, internal }) => family === "IPv4" && !internal)
    .map(({ address: ip }) => ip);
  const endpoints = host === "0.0.0.0" || host === "::" ? ["localhost", ...new Set(lan)] : [host];
  console.log(`SpatialPet Relay listening on ${address.address}:${address.port}`);
  for (const endpoint of endpoints) {
    const hostname = endpoint.includes(":") ? `[${endpoint}]` : endpoint;
    console.log(`  WS    ws://${hostname}:${address.port}/ws`);
    console.log(`  Debug http://${hostname}:${address.port}/debug`);
  }

  if (discoveryPort > 0 && !isLoopbackHost(host)) {
    discoveryResponder = createDiscoveryResponder({ wsPort: address.port, discoveryPort });
    const result = await discoveryResponder.start();
    if (result.bound) {
      console.log(`  UDP   udp://0.0.0.0:${result.port} (LAN discovery)`);
    } else {
      console.warn(`SpatialPet Relay UDP LAN discovery unavailable on port ${discoveryPort}: ${result.error?.message}`);
    }
  }
});
