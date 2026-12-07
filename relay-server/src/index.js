import { mkdirSync, openSync, writeSync } from "node:fs";
import { networkInterfaces } from "node:os";
import path from "node:path";
import { createRelayServer } from "./server.js";

function parseServerArgs(argv, env = process.env) {
  let host = env.HOST || "0.0.0.0";
  let port = Number(env.PORT || 8765);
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
    } else if (arg === "--log-file" && i + 1 < argv.length) {
      logFile = argv[++i];
    } else if (arg.startsWith("--log-file=")) {
      logFile = arg.slice("--log-file=".length);
    }
  }

  return { host, port, logFile: logFile.trim() };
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

const { host, port, logFile } = parseServerArgs(process.argv.slice(2));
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

server.on("error", (error) => {
  console.error(`SpatialPet Relay could not start: ${error.message}`);
  process.exitCode = 1;
});

server.listen(port, host, () => {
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
});
