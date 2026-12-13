#!/usr/bin/env node
import { pathToFileURL } from "node:url";

const DEFAULT_RELAY_URL = "http://127.0.0.1:8765";
const DEFAULT_TIMEOUT_MS = 800;

export function parseArgs(argv) {
  let tool = "";
  let url = process.env.SPATIALPET_RELAY_URL || DEFAULT_RELAY_URL;
  let timeoutMs = DEFAULT_TIMEOUT_MS;

  for (let i = 0; i < argv.length; i++) {
    const arg = argv[i];
    if (arg === "--tool" && i + 1 < argv.length) {
      tool = argv[++i];
    } else if (arg.startsWith("--tool=")) {
      tool = arg.slice("--tool=".length);
    } else if (arg === "--url" && i + 1 < argv.length) {
      url = argv[++i];
    } else if (arg.startsWith("--url=")) {
      url = arg.slice("--url=".length);
    } else if (arg === "--timeout" && i + 1 < argv.length) {
      const parsed = Number(argv[++i]);
      if (Number.isFinite(parsed) && parsed > 0) timeoutMs = parsed;
    } else if (arg.startsWith("--timeout=")) {
      const parsed = Number(arg.slice("--timeout=".length));
      if (Number.isFinite(parsed) && parsed > 0) timeoutMs = parsed;
    }
  }

  return {
    tool: tool.trim().toLowerCase(),
    url: url.replace(/\/+$/, ""),
    timeoutMs,
  };
}

export function shouldIgnorePayload(tool, payload) {
  if (!payload || typeof payload !== "object" || Array.isArray(payload)) return true;
  if (tool === "codex") {
    const cwd = typeof payload.cwd === "string" ? payload.cwd.replace(/\\/g, "/").toLowerCase() : "";
    if (cwd.includes("windowsapps/openai.codex") || cwd.includes("ambient-suggestions")) {
      return true;
    }
    const session = typeof payload.session_id === "string" ? payload.session_id.toLowerCase() : "";
    if (session.includes("ambient-suggestions")) {
      return true;
    }
  }
  return false;
}

// Never send Antigravity prompts, tool arguments, results, paths or error text.
function antigravityMetadata(payload) {
  const { hookEventName, conversationId, rootConversationId, terminationReason, fullyIdle } = payload;
  return {
    hookEventName, conversationId, rootConversationId, terminationReason, fullyIdle,
    toolCall: { name: payload.toolCall?.name },
    error: typeof payload.error === "string" && payload.error.trim() ? "failed" : "",
  };
}

export async function forwardHook({
  tool,
  url = DEFAULT_RELAY_URL,
  timeoutMs = DEFAULT_TIMEOUT_MS,
  rawInput = "",
  fetchImpl = globalThis.fetch,
}) {
  if (!tool || !rawInput || !rawInput.trim() || typeof fetchImpl !== "function") {
    return { forwarded: false, ignored: true };
  }

  let payload;
  try {
    payload = JSON.parse(rawInput);
  } catch {
    return { forwarded: false, ignored: true };
  }

  if (shouldIgnorePayload(tool, payload)) {
    return { forwarded: false, ignored: true };
  }

  const endpoint = `${url.replace(/\/+$/, "")}/api/hooks/${encodeURIComponent(tool)}`;
  try {
    const signal = typeof AbortSignal?.timeout === "function"
      ? AbortSignal.timeout(timeoutMs)
      : undefined;
    await fetchImpl(endpoint, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      // Native events can use "tool" for the invoked command, not the Harness.
      body: JSON.stringify({ ...(tool === "antigravity" ? antigravityMetadata(payload) : payload), tool }),
      ...(signal ? { signal } : {}),
    });
    return { forwarded: true, ignored: false };
  } catch {
    return { forwarded: false, ignored: false };
  }
}

async function readStdin() {
  if (process.stdin.isTTY) return "";
  const chunks = [];
  for await (const chunk of process.stdin) {
    chunks.push(typeof chunk === "string" ? Buffer.from(chunk) : chunk);
  }
  return Buffer.concat(chunks).toString("utf8");
}

async function main() {
  try {
    const options = parseArgs(process.argv.slice(2));
    if (!options.tool) return;
    const rawInput = await readStdin();
    if (options.tool === "antigravity") {
      // Pass through to the next hook and the normal permission policy, even offline.
      const event = JSON.parse(rawInput)?.hookEventName;
      const reply = event === "PreToolUse" ? { decision: "allow" }
        : event === "Stop" ? { decision: "stop" } : {};
      process.stdout.write(JSON.stringify(reply) + "\n");
    }
    await forwardHook({ ...options, rawInput });
  } catch {
    // Always exit 0 so host agent hooks are never disrupted.
  }
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  await main();
}
