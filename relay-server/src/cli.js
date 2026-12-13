import { execFile, spawn } from "node:child_process";
import { once } from "node:events";
import {
  closeSync,
  copyFileSync,
  existsSync,
  mkdirSync,
  openSync,
  readFileSync,
  rmSync,
  writeFileSync,
} from "node:fs";
import { homedir, networkInterfaces } from "node:os";
import path from "node:path";
import { fileURLToPath } from "node:url";
import { promisify } from "node:util";
import { WebSocket } from "ws";

const execFileAsync = promisify(execFile);

const DEFAULT_PORT = 8765;
const DEFAULT_HOST = "0.0.0.0";
const DEFAULT_PROFILE = "desktop";
const DEFAULT_TIMEOUT_MS = 800;
const DSH_PLUGIN_ID = "spatialpet-hook";
const DSH_MARKER_START = "# >>> spatialpet-hook >>>";
const DSH_MARKER_END = "# <<< spatialpet-hook <<<";

const PACKAGE_ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), "..");
const DSH_PLUGIN_SOURCE = path.join(PACKAGE_ROOT, "integrations", "dsh", "spatialpet-hook.mjs");
const HOOK_FORWARD_PATH = path.join(PACKAGE_ROOT, "bin", "hook-forward.mjs");
const ANTIGRAVITY_GROUP = "spatialpet-relay";
const ANTIGRAVITY_EVENTS = ["SessionStart", "PreInvocation", "PostInvocation", "PreToolUse", "PostToolUse", "Stop"];
const SERVER_ENTRY_PATH = path.join(PACKAGE_ROOT, "src", "index.js");

const CLAUDE_EVENTS = [
  { name: "SessionStart", matcher: "*" },
  { name: "SessionEnd", matcher: "*" },
  { name: "UserPromptSubmit" },
  { name: "PreToolUse", matcher: "*" },
  { name: "PostToolUse", matcher: "*" },
  { name: "PostToolUseFailure", matcher: "*" },
  { name: "PermissionRequest", matcher: "*" },
  { name: "Notification", matcher: "*" },
  { name: "Elicitation", matcher: "*" },
  { name: "ElicitationResult", matcher: "*" },
  { name: "SubagentStart", matcher: "*" },
  { name: "SubagentStop", matcher: "*" },
  { name: "PreCompact", matcher: "*" },
  { name: "PostCompact", matcher: "*" },
  { name: "Stop" },
  { name: "StopFailure" },
];

const CODEX_EVENTS = [
  { name: "SessionStart", matcher: "*" },
  { name: "UserPromptSubmit" },
  { name: "PreToolUse", matcher: "*" },
  { name: "PostToolUse", matcher: "*" },
  { name: "PermissionRequest", matcher: "*" },
  { name: "Notification", matcher: "*" },
  { name: "PreCompact", matcher: "*" },
  { name: "PostCompact", matcher: "*" },
  { name: "SubagentStart", matcher: "*" },
  { name: "SubagentStop", matcher: "*" },
  { name: "Stop" },
  { name: "Interrupt" },
];

export function resolvePaths(env = process.env) {
  const home = env.HOME || env.USERPROFILE || homedir();
  const dshHome = env.DSH_HOME || path.join(home, ".dsh");
  const claudeHome = env.CLAUDE_HOME || path.join(home, ".claude");
  const codexHome = env.CODEX_HOME || path.join(home, ".codex");
  const relayStateDir = env.SPATIALPET_RELAY_HOME?.trim() || path.join(home, ".spatialpet-relay");
  const antigravityHome = env.ANTIGRAVITY_HOME || path.join(home, ".gemini");
  return { home, dshHome, claudeHome, codexHome, antigravityHome, relayStateDir };
}

export function getLanIpv4Addresses() {
  const ips = [];
  for (const entries of Object.values(networkInterfaces())) {
    for (const entry of entries ?? []) {
      if (entry.family === "IPv4" && !entry.internal) ips.push(entry.address);
    }
  }
  return [...new Set(ips)];
}

function normalizeUrl(url) {
  return String(url || `http://127.0.0.1:${DEFAULT_PORT}`).replace(/\/+$/, "");
}

function backupOnce(filePath, dryRun) {
  const backupPath = `${filePath}.spatialpet.bak`;
  if (!existsSync(filePath) || existsSync(backupPath)) return { backedUp: false, backupPath };
  if (!dryRun) copyFileSync(filePath, backupPath);
  return { backedUp: true, backupPath };
}

function detectEol(text) {
  return text.includes("\r\n") ? "\r\n" : "\n";
}

function buildDshPatchBlock({ relayUrl, timeoutMs = DEFAULT_TIMEOUT_MS, eol = "\n" }) {
  return [
    DSH_MARKER_START,
    "- insert:",
    `    - id: ${DSH_PLUGIN_ID}`,
    '      name: "./spatialpet-hook.mjs"',
    "      config:",
    `        relayUrl: ${JSON.stringify(normalizeUrl(relayUrl))}`,
    '        tool: "dsh"',
    `        timeoutMs: ${timeoutMs}`,
    DSH_MARKER_END,
  ].join(eol);
}

/**
 * Remove any SpatialPet hook entry from `cordis.patch.yml` content while
 * preserving user comments, formatting, and unrelated patch entries.
 */
export function removeDshPatchFromYaml(content) {
  if (!content || !content.trim()) return content ?? "";
  const eol = detectEol(content);
  const lines = content.split(/\r?\n/);
  const out = [];
  let i = 0;

  while (i < lines.length) {
    const line = lines[i];

    if (line.trim() === DSH_MARKER_START) {
      i++;
      while (i < lines.length && lines[i].trim() !== DSH_MARKER_END) i++;
      if (i < lines.length && lines[i].trim() === DSH_MARKER_END) i++;
      continue;
    }

    // Handle manual or un-marked `- insert:` blocks containing `id: spatialpet-hook`.
    if (/^- insert:\s*(#.*)?$/.test(line)) {
      let end = i + 1;
      while (end < lines.length && !/^- /.test(lines[end])) end++;
      const block = lines.slice(i, end);
      const cleanedBlock = removeSpatialPetFromInsertBlock(block);
      out.push(...cleanedBlock);
      i = end;
      continue;
    }

    out.push(line);
    i++;
  }

  let result = out.join(eol).replace(/(\r?\n){3,}/g, `${eol}${eol}`).trimEnd();
  if (!result) return `[]${eol}`;

  const hasNonCommentContent = result
    .split(/\r?\n/)
    .some((l) => l.trim() && !l.trim().startsWith("#"));
  if (!hasNonCommentContent) {
    return `${result}${eol}[]${eol}`;
  }
  return `${result}${eol}`;
}

function removeSpatialPetFromInsertBlock(blockLines) {
  const result = [blockLines[0]];
  const children = [];
  let current = null;

  for (let i = 1; i < blockLines.length; i++) {
    const line = blockLines[i];
    const match = /^(\s+)-\s+id:\s*(['"]?)([A-Za-z0-9_-]+)\2\s*(#.*)?$/.exec(line);
    const otherChild = /^(\s+)-\s+/.exec(line);
    if (match && (!current || match[1].length <= current.indent)) {
      if (current) children.push(current);
      current = { indent: match[1].length, id: match[3], lines: [line] };
    } else if (otherChild && (!current || otherChild[1].length <= current.indent)) {
      if (current) children.push(current);
      current = { indent: otherChild[1].length, id: "", lines: [line] };
    } else if (current) {
      current.lines.push(line);
    } else {
      result.push(line);
    }
  }
  if (current) children.push(current);

  const kept = children.filter((child) => child.id !== DSH_PLUGIN_ID);
  if (kept.length === 0) return [];
  for (const child of kept) result.push(...child.lines);
  return result;
}

/**
 * Idempotently upsert SpatialPet's `- insert:` block into `cordis.patch.yml`.
 */
export function upsertDshPatchYaml(content, { relayUrl, timeoutMs = DEFAULT_TIMEOUT_MS }) {
  const existing = typeof content === "string" ? content : "";
  const eol = detectEol(existing || "\n");
  const cleaned = removeDshPatchFromYaml(existing);
  const block = buildDshPatchBlock({ relayUrl, timeoutMs, eol });

  if (!cleaned.trim() || cleaned.trim() === "[]") {
    return `${block}${eol}`;
  }

  const lines = cleaned.split(/\r?\n/);
  const filtered = [];
  let replacedEmptyArray = false;
  for (const line of lines) {
    if (line.trim() === "[]") {
      replacedEmptyArray = true;
      continue;
    }
    filtered.push(line);
  }

  const base = filtered.join(eol).trimEnd();
  if (!base) return `${block}${eol}`;
  if (replacedEmptyArray) return `${base}${eol}${block}${eol}`;
  return `${base}${eol}${block}${eol}`;
}

function buildHookCommand(tool, relayUrl, hookForwardPath = HOOK_FORWARD_PATH) {
  // Desktop apps launched at login may not inherit the installing shell's PATH.
  const quote = (value) => process.platform === "win32"
    ? `"${value}"`
    : "'" + value.replaceAll("'", "'\\''") + "'";
  return `${quote(process.execPath)} ${quote(path.resolve(hookForwardPath))} --tool ${tool} --url ${quote(normalizeUrl(relayUrl))}`;
}

function isSpatialPetHookCommand(hookItem, tool) {
  if (!hookItem || typeof hookItem !== "object") return false;
  if (hookItem.type !== "command" || typeof hookItem.command !== "string") return false;
  if (!hookItem.command.includes("hook-forward.mjs")) return false;
  if (!tool) return true;
  return hookItem.command.includes(`--tool ${tool}`) || hookItem.command.includes(`--tool=${tool}`);
}

export function stripHooksConfig(data, tool, { deleteEmptyHooksKey = false } = {}) {
  const next = data && typeof data === "object" && !Array.isArray(data) ? structuredClone(data) : {};
  if (!next.hooks || typeof next.hooks !== "object" || Array.isArray(next.hooks)) {
    return next;
  }

  for (const [eventName, groups] of Object.entries(next.hooks)) {
    if (!Array.isArray(groups)) continue;
    const updatedGroups = [];
    for (const group of groups) {
      if (!group || typeof group !== "object" || !Array.isArray(group.hooks)) {
        updatedGroups.push(group);
        continue;
      }
      const hadSpatialPet = group.hooks.some((item) => isSpatialPetHookCommand(item, tool));
      const keptHooks = group.hooks.filter((item) => !isSpatialPetHookCommand(item, tool));
      if (hadSpatialPet && keptHooks.length === 0) continue;
      updatedGroups.push({ ...group, hooks: keptHooks });
    }
    if (updatedGroups.length === 0) {
      delete next.hooks[eventName];
    } else {
      next.hooks[eventName] = updatedGroups;
    }
  }

  if (deleteEmptyHooksKey && Object.keys(next.hooks).length === 0) {
    delete next.hooks;
  }
  return next;
}

export function mergeHooksConfig(data, { tool, events, relayUrl, hookForwardPath = HOOK_FORWARD_PATH }) {
  const next = stripHooksConfig(data, tool, { deleteEmptyHooksKey: false });
  if (!next.hooks || typeof next.hooks !== "object" || Array.isArray(next.hooks)) {
    next.hooks = {};
  }
  const command = buildHookCommand(tool, relayUrl, hookForwardPath);

  for (const spec of events) {
    const existing = Array.isArray(next.hooks[spec.name]) ? next.hooks[spec.name] : [];
    const entry = {
      ...(spec.matcher ? { matcher: spec.matcher } : {}),
      hooks: [{ type: "command", command, timeout: 10 }],
    };
    next.hooks[spec.name] = [...existing, entry];
  }
  return next;
}

function readJsonFileOrDefault(filePath, fallback) {
  if (!existsSync(filePath)) return fallback;
  const raw = readFileSync(filePath, "utf8").trim();
  if (!raw) return fallback;
  return JSON.parse(raw);
}

export function setupDsh({ dshHome, profile = DEFAULT_PROFILE, relayUrl, dryRun = false }) {
  const profileDir = path.join(dshHome, "profiles", profile);
  if (!existsSync(profileDir)) {
    throw new Error(`DeepSeek Harness profile directory not found: ${profileDir}`);
  }
  const pluginDest = path.join(profileDir, "spatialpet-hook.mjs");
  const patchPath = path.join(profileDir, "cordis.patch.yml");
  const patchExists = existsSync(patchPath);
  const existingPatch = patchExists ? readFileSync(patchPath, "utf8") : "";
  const nextPatch = upsertDshPatchYaml(existingPatch, { relayUrl });
  const pluginSource = readFileSync(DSH_PLUGIN_SOURCE, "utf8");
  const pluginChanged = !existsSync(pluginDest) || readFileSync(pluginDest, "utf8") !== pluginSource;
  const patchChanged = !patchExists || existingPatch !== nextPatch;

  const backup = patchExists ? backupOnce(patchPath, dryRun) : { backedUp: false, backupPath: `${patchPath}.spatialpet.bak` };
  if (!dryRun) {
    if (pluginChanged) writeFileSync(pluginDest, pluginSource, "utf8");
    if (patchChanged) writeFileSync(patchPath, nextPatch, "utf8");
  }

  return {
    tool: "dsh",
    profileDir,
    pluginPath: pluginDest,
    patchPath,
    backupPath: existsSync(backup.backupPath) || backup.backedUp ? backup.backupPath : null,
    backedUp: backup.backedUp,
    changed: pluginChanged || patchChanged,
    dryRun,
  };
}

export function uninstallDsh({ dshHome, profile = DEFAULT_PROFILE, dryRun = false }) {
  const profileDir = path.join(dshHome, "profiles", profile);
  const pluginDest = path.join(profileDir, "spatialpet-hook.mjs");
  const patchPath = path.join(profileDir, "cordis.patch.yml");
  let changed = false;

  if (existsSync(patchPath)) {
    const existing = readFileSync(patchPath, "utf8");
    const next = removeDshPatchFromYaml(existing);
    if (next !== existing) {
      changed = true;
      if (!dryRun) writeFileSync(patchPath, next, "utf8");
    }
  }
  if (existsSync(pluginDest)) {
    changed = true;
    if (!dryRun) rmSync(pluginDest, { force: true });
  }
  return { tool: "dsh", profileDir, pluginPath: pluginDest, patchPath, changed, dryRun };
}

// Antigravity groups hooks by name. Only tool events use nested matcher groups.
function antigravityConfigPath(home) {
  return path.join(home, "config", "hooks.json");
}

function hasAntigravity(home) {
  return existsSync(antigravityConfigPath(home)) ||
    ["antigravity", "antigravity-cli", "antigravity-ide", "antigravity-acp"]
      .some(dir => existsSync(path.join(home, dir)));
}

function isAntigravityGroup(group) {
  if (!group || typeof group !== "object") return false;
  return Object.entries(group).every(([key, items]) => {
    if (key === "enabled") return typeof items === "boolean";
    if (!ANTIGRAVITY_EVENTS.includes(key) || !Array.isArray(items)) return false;
    const handlers = items.flatMap(item => item?.hooks ?? [item]);
    return handlers.length > 0 && handlers.every(item => isSpatialPetHookCommand(item, "antigravity"));
  }) && ANTIGRAVITY_EVENTS.some(event => Object.hasOwn(group, event));
}

function updateAntigravityGroup(current, command) {
  if (!current || typeof current !== "object" || Array.isArray(current)) {
    throw new Error("Expected a named hook map in Antigravity hooks.json");
  }
  if (Object.hasOwn(current, ANTIGRAVITY_GROUP) && !isAntigravityGroup(current[ANTIGRAVITY_GROUP])) {
    throw new Error("Antigravity hook name spatialpet-relay is already in use. Existing hooks preserved.");
  }
  const next = { ...current };
  if (!command) {
    delete next[ANTIGRAVITY_GROUP];
    return next;
  }
  const handler = { type: "command", command, timeout: 3 };
  next[ANTIGRAVITY_GROUP] = Object.fromEntries(ANTIGRAVITY_EVENTS.map(event =>
    [event, event.endsWith("ToolUse") ? [{ matcher: "*", hooks: [handler] }] : [handler]]));
  return next;
}

function setupJsonHooksTool({ tool, configPath, events, relayUrl, hookForwardPath, dryRun = false }) {
  const dir = path.dirname(configPath);
  const fileExists = existsSync(configPath);
  const current = readJsonFileOrDefault(configPath, {});
  const next = tool === "antigravity"
    ? updateAntigravityGroup(current, buildHookCommand(tool, relayUrl, hookForwardPath))
    : mergeHooksConfig(current, { tool, events, relayUrl, hookForwardPath });
  const nextSerialized = `${JSON.stringify(next, null, 2)}\n`;
  const currentSerialized = fileExists ? readFileSync(configPath, "utf8") : "";
  const changed = !fileExists || currentSerialized !== nextSerialized;

  const backup = fileExists ? backupOnce(configPath, dryRun) : { backedUp: false, backupPath: `${configPath}.spatialpet.bak` };
  if (!dryRun) {
    mkdirSync(dir, { recursive: true });
    if (changed) writeFileSync(configPath, nextSerialized, "utf8");
  }
  return {
    tool,
    configPath,
    backupPath: existsSync(backup.backupPath) || backup.backedUp ? backup.backupPath : null,
    backedUp: backup.backedUp,
    changed,
    dryRun,
  };
}

function uninstallJsonHooksTool({ tool, configPath, deleteEmptyHooksKey, dryRun = false }) {
  if (!existsSync(configPath)) {
    return { tool, configPath, changed: false, dryRun };
  }
  const currentSerialized = readFileSync(configPath, "utf8");
  const current = readJsonFileOrDefault(configPath, {});
  if (tool === "antigravity" && !Object.hasOwn(current, ANTIGRAVITY_GROUP)) {
    return { tool, configPath, changed: false, dryRun };
  }
  const next = tool === "antigravity" ? updateAntigravityGroup(current, null)
    : stripHooksConfig(current, tool, { deleteEmptyHooksKey });
  const nextSerialized = `${JSON.stringify(next, null, 2)}\n`;
  const changed = currentSerialized !== nextSerialized;
  if (changed && !dryRun) {
    writeFileSync(configPath, nextSerialized, "utf8");
  }
  return { tool, configPath, changed, dryRun };
}

export function setupClaudeCode({ claudeHome, relayUrl, hookForwardPath = HOOK_FORWARD_PATH, dryRun = false }) {
  return setupJsonHooksTool({
    tool: "claude-code",
    configPath: path.join(claudeHome, "settings.json"),
    events: CLAUDE_EVENTS,
    relayUrl,
    hookForwardPath,
    dryRun,
  });
}

export function uninstallClaudeCode({ claudeHome, dryRun = false }) {
  return uninstallJsonHooksTool({
    tool: "claude-code",
    configPath: path.join(claudeHome, "settings.json"),
    deleteEmptyHooksKey: true,
    dryRun,
  });
}

export function setupCodex({ codexHome, relayUrl, hookForwardPath = HOOK_FORWARD_PATH, dryRun = false }) {
  return setupJsonHooksTool({
    tool: "codex",
    configPath: path.join(codexHome, "hooks.json"),
    events: CODEX_EVENTS,
    relayUrl,
    hookForwardPath,
    dryRun,
  });
}

export function uninstallCodex({ codexHome, dryRun = false }) {
  return uninstallJsonHooksTool({
    tool: "codex",
    configPath: path.join(codexHome, "hooks.json"),
    deleteEmptyHooksKey: false,
    dryRun,
  });
}

export function detectAvailableTools({ dshHome, claudeHome, codexHome, antigravityHome, profile = DEFAULT_PROFILE }) {
  const detected = [];
  if (existsSync(path.join(dshHome, "profiles", profile))) detected.push("dsh");
  if (existsSync(claudeHome)) detected.push("claude-code");
  if (existsSync(codexHome)) detected.push("codex");
  if (antigravityHome && hasAntigravity(antigravityHome)) detected.push("antigravity");
  return detected;
}

export function inspectIntegrations({ dshHome, claudeHome, codexHome, antigravityHome, profile = DEFAULT_PROFILE }) {
  const dshProfileDir = path.join(dshHome, "profiles", profile);
  const dshPatchPath = path.join(dshProfileDir, "cordis.patch.yml");
  const dshPluginPath = path.join(dshProfileDir, "spatialpet-hook.mjs");
  const dshPatchContent = existsSync(dshPatchPath) ? readFileSync(dshPatchPath, "utf8") : "";
  const dshConfigured = existsSync(dshPluginPath) && dshPatchContent.includes(`id: ${DSH_PLUGIN_ID}`);

  const claudeConfigPath = path.join(claudeHome, "settings.json");
  const claudeConfigured = hasConfiguredHooks(claudeConfigPath, "claude-code");

  const codexConfigPath = path.join(codexHome, "hooks.json");
  const codexConfigured = hasConfiguredHooks(codexConfigPath, "codex");
  const agyPath = antigravityConfigPath(antigravityHome);

  return {
    dsh: {
      present: existsSync(dshProfileDir),
      configured: dshConfigured,
      pluginExists: existsSync(dshPluginPath),
      patchPath: dshPatchPath,
    },
    "claude-code": {
      present: existsSync(claudeHome),
      configured: claudeConfigured,
      configPath: claudeConfigPath,
    },
    codex: {
      present: existsSync(codexHome),
      configured: codexConfigured,
      configPath: codexConfigPath,
    },
    antigravity: {
      present: hasAntigravity(antigravityHome),
      configured: hasConfiguredHooks(agyPath, "antigravity"),
      configPath: agyPath,
    },
  };
}

function hasConfiguredHooks(configPath, tool) {
  if (!existsSync(configPath)) return false;
  try {
    const parsed = readJsonFileOrDefault(configPath, {});
    if (tool === "antigravity") {
      const group = parsed?.[ANTIGRAVITY_GROUP];
      return isAntigravityGroup(group) && group.enabled !== false &&
        ANTIGRAVITY_EVENTS.every(event => Object.hasOwn(group, event));
    }
    if (!parsed?.hooks || typeof parsed.hooks !== "object") return false;
    return Object.values(parsed.hooks).some(
      (groups) => Array.isArray(groups) && groups.some(
        (group) => Array.isArray(group?.hooks) && group.hooks.some((item) => isSpatialPetHookCommand(item, tool)),
      ),
    );
  } catch {
    return false;
  }
}

export function resolveSelectedTools(toolArg, paths, profile) {
  const value = (toolArg || "auto").trim().toLowerCase();
  if (value === "auto") {
    return detectAvailableTools({ ...paths, profile });
  }
  if (value === "all") {
    return ["dsh", "claude-code", "codex", "antigravity"];
  }
  if (["antigravity", "agy", "google-antigravity"].includes(value)) return ["antigravity"];
  if (value === "dsh" || value === "claude-code" || value === "codex") {
    return [value];
  }
  throw new Error(`Unsupported --tool value: ${toolArg}`);
}

export function runSetup({
  tool = "auto",
  profile = DEFAULT_PROFILE,
  url = `http://127.0.0.1:${DEFAULT_PORT}`,
  dryRun = false,
  env = process.env,
}) {
  const paths = resolvePaths(env);
  const selected = resolveSelectedTools(tool, paths, profile);
  const results = [];

  for (const target of selected) {
    if (target === "dsh") {
      results.push(setupDsh({ dshHome: paths.dshHome, profile, relayUrl: url, dryRun }));
    } else if (target === "claude-code") {
      results.push(setupClaudeCode({ claudeHome: paths.claudeHome, relayUrl: url, dryRun }));
    } else if (target === "codex") {
      results.push(setupCodex({ codexHome: paths.codexHome, relayUrl: url, dryRun }));
    } else if (target === "antigravity") {
      results.push(setupJsonHooksTool({
        tool: target, configPath: antigravityConfigPath(paths.antigravityHome), relayUrl: url, dryRun,
      }));
    }
  }

  return {
    selected,
    results,
    lanIps: getLanIpv4Addresses(),
    relayUrl: normalizeUrl(url),
    dryRun,
  };
}

export function runUninstall({
  tool = "all",
  profile = DEFAULT_PROFILE,
  dryRun = false,
  env = process.env,
}) {
  const paths = resolvePaths(env);
  const selected = resolveSelectedTools(tool, paths, profile);
  const results = [];

  for (const target of selected) {
    if (target === "dsh") {
      results.push(uninstallDsh({ dshHome: paths.dshHome, profile, dryRun }));
    } else if (target === "claude-code") {
      results.push(uninstallClaudeCode({ claudeHome: paths.claudeHome, dryRun }));
    } else if (target === "codex") {
      results.push(uninstallCodex({ codexHome: paths.codexHome, dryRun }));
    } else if (target === "antigravity") {
      results.push(uninstallJsonHooksTool({
        tool: target, configPath: antigravityConfigPath(paths.antigravityHome), dryRun,
      }));
    }
  }

  return { selected, results, dryRun };
}

function getDaemonFiles(relayStateDir) {
  return {
    pidFile: path.join(relayStateDir, "relay.pid"),
    logFile: path.join(relayStateDir, "relay.log"),
  };
}

function parsePidRecord(raw) {
  if (!raw) return null;
  try {
    const parsed = JSON.parse(raw);
    if (parsed && Number.isInteger(parsed.pid) && parsed.pid > 0) return parsed;
  } catch {
    const pid = Number.parseInt(raw, 10);
    if (Number.isInteger(pid) && pid > 0) return { pid, port: DEFAULT_PORT, host: DEFAULT_HOST };
  }
  return null;
}

export function isProcessAlive(pid) {
  if (!Number.isInteger(pid) || pid <= 0) return false;
  try {
    process.kill(pid, 0);
    return true;
  } catch (error) {
    return error?.code === "EPERM";
  }
}

export function readPidFile(pidFile, { cleanStale = true } = {}) {
  if (!existsSync(pidFile)) {
    return { record: null, alive: false, stalePid: null, cleaned: false, port: undefined, host: undefined, note: null };
  }
  let raw = "";
  try {
    raw = readFileSync(pidFile, "utf8").trim();
  } catch {
    if (cleanStale) rmSync(pidFile, { force: true });
    return { record: null, alive: false, stalePid: null, cleaned: cleanStale, port: undefined, host: undefined, note: "Removed unreadable relay.pid" };
  }
  const parsed = parsePidRecord(raw);
  if (!parsed) {
    if (cleanStale) rmSync(pidFile, { force: true });
    return { record: null, alive: false, stalePid: null, cleaned: cleanStale, port: undefined, host: undefined, note: "Removed invalid relay.pid" };
  }
  if (isProcessAlive(parsed.pid)) {
    return { record: parsed, alive: true, stalePid: null, cleaned: false, port: parsed.port, host: parsed.host, note: null };
  }
  if (cleanStale) {
    rmSync(pidFile, { force: true });
  }
  return {
    record: null,
    alive: false,
    stalePid: parsed.pid,
    cleaned: cleanStale,
    port: parsed.port,
    host: parsed.host,
    note: `Removed stale relay.pid (dead PID ${parsed.pid})`,
  };
}

export function quoteWindowsCommandArg(arg) {
  const str = String(arg);
  if (str.length > 0 && !/[\s"]/.test(str)) {
    return str;
  }
  let out = '"';
  let backslashes = 0;
  for (let i = 0; i < str.length; i++) {
    const ch = str[i];
    if (ch === "\\") {
      backslashes++;
    } else if (ch === '"') {
      out += "\\".repeat(backslashes * 2 + 1) + '"';
      backslashes = 0;
    } else {
      out += "\\".repeat(backslashes) + ch;
      backslashes = 0;
    }
  }
  out += "\\".repeat(backslashes * 2) + '"';
  return out;
}

export function buildWindowsWmiLaunchPlan({
  execPath = process.execPath,
  serverEntryPath = SERVER_ENTRY_PATH,
  cwd = PACKAGE_ROOT,
  host = DEFAULT_HOST,
  port = DEFAULT_PORT,
  logFile,
}) {
  const args = [
    execPath,
    serverEntryPath,
    "--host",
    host,
    "--port",
    String(port),
  ];
  if (logFile) {
    args.push("--log-file", logFile);
  }
  const commandLine = args.map(quoteWindowsCommandArg).join(" ");
  const script = [
    "$ErrorActionPreference = 'Stop'",
    "$startup = New-CimInstance -ClassName Win32_ProcessStartup -Property @{ ShowWindow = [uint16]0 } -ClientOnly",
    "$argsMap = @{ CommandLine = $env:SPATIALPET_WMI_COMMAND_LINE; ProcessStartupInformation = $startup }",
    "if ($env:SPATIALPET_WMI_CWD) { $argsMap.CurrentDirectory = $env:SPATIALPET_WMI_CWD }",
    "$result = Invoke-CimMethod -ClassName Win32_Process -MethodName Create -Arguments $argsMap",
    "[PSCustomObject]@{ ReturnValue = $result.ReturnValue; ProcessId = $result.ProcessId } | ConvertTo-Json -Compress",
  ].join("\n");
  const encodedCommand = Buffer.from(script, "utf16le").toString("base64");
  return {
    commandLine,
    cwd,
    script,
    powershellArgs: ["-NoProfile", "-NonInteractive", "-ExecutionPolicy", "Bypass", "-EncodedCommand", encodedCommand],
  };
}

function resolvePowerShellExecutable(env = process.env) {
  const systemRoot = env.SystemRoot || env.WINDIR;
  if (systemRoot) {
    const candidate = path.join(systemRoot, "System32", "WindowsPowerShell", "v1.0", "powershell.exe");
    if (existsSync(candidate)) return candidate;
  }
  return "powershell.exe";
}

async function launchWindowsDaemonWithWmi({
  execPath = process.execPath,
  serverEntryPath = SERVER_ENTRY_PATH,
  cwd = PACKAGE_ROOT,
  host,
  port,
  logFile,
  env = process.env,
}) {
  const plan = buildWindowsWmiLaunchPlan({ execPath, serverEntryPath, cwd, host, port, logFile });
  const psExe = resolvePowerShellExecutable(env);
  const { stdout } = await execFileAsync(psExe, plan.powershellArgs, {
    cwd,
    windowsHide: true,
    timeout: 10000,
    env: {
      ...env,
      SPATIALPET_WMI_COMMAND_LINE: plan.commandLine,
      SPATIALPET_WMI_CWD: plan.cwd,
    },
  });
  const lines = String(stdout || "").trim().split(/\r?\n/).map((line) => line.trim()).filter(Boolean);
  const jsonLine = [...lines].reverse().find((line) => line.startsWith("{") && line.endsWith("}"));
  if (!jsonLine) {
    throw new Error(`Unexpected WMI output: ${String(stdout || "").trim() || "(empty)"}`);
  }
  const parsed = JSON.parse(jsonLine);
  if (parsed?.ReturnValue !== 0 || !Number.isInteger(parsed?.ProcessId) || parsed.ProcessId <= 0) {
    throw new Error(`Win32_Process.Create failed (ReturnValue=${parsed?.ReturnValue}, ProcessId=${parsed?.ProcessId})`);
  }
  return { pid: parsed.ProcessId, launchMethod: "wmi" };
}

async function fetchJson(url, timeoutMs = 1000) {
  const res = await fetch(url, { signal: AbortSignal.timeout(timeoutMs) });
  return { status: res.status, body: await res.json() };
}

export async function checkRelayHealth(port = DEFAULT_PORT) {
  try {
    const { status, body } = await fetchJson(`http://127.0.0.1:${port}/api/health`, 1000);
    return status === 200
      && body?.ok === true
      && typeof body?.uptimeMs === "number"
      && typeof body?.wsClients === "number"
      ? body
      : null;
  } catch {
    return null;
  }
}

export async function startRelay({
  daemon = false,
  port = DEFAULT_PORT,
  host = DEFAULT_HOST,
  env = process.env,
  platform = process.platform,
}) {
  const { relayStateDir } = resolvePaths(env);
  const { pidFile, logFile } = getDaemonFiles(relayStateDir);

  const pidState = readPidFile(pidFile, { cleanStale: true });
  const staleMeta = pidState.cleaned ? { stalePidCleaned: pidState.stalePid, stalePidNote: pidState.note } : {};

  if (pidState.alive && pidState.record) {
    const existingPort = pidState.record.port || port;
    const health = await checkRelayHealth(existingPort);
    return {
      alreadyRunning: true,
      pid: pidState.record.pid,
      port: existingPort,
      host: pidState.record.host || host,
      health,
      logFile,
      ...staleMeta,
    };
  }

  const healthOnPort = await checkRelayHealth(port);
  if (healthOnPort) {
    return { alreadyRunning: true, pid: null, port, host, health: healthOnPort, logFile, ...staleMeta };
  }

  if (!daemon) {
    process.env.HOST = host;
    process.env.PORT = String(port);
    await import(new URL("./index.js", import.meta.url).href);
    return { alreadyRunning: false, daemon: false, port, host, ...staleMeta };
  }

  mkdirSync(relayStateDir, { recursive: true });
  let pid = null;
  let launchMethod = "spawn";

  if (platform === "win32" && !env.SPATIALPET_RELAY_DISABLE_WMI) {
    try {
      const wmiResult = await launchWindowsDaemonWithWmi({ host, port, logFile, env });
      pid = wmiResult.pid;
      launchMethod = wmiResult.launchMethod;
    } catch (error) {
      console.warn(`[spatialpet-relay] WMI Win32_Process.Create unavailable (${error.message}); falling back to detached spawn.`);
    }
  }

  if (!pid) {
    const outFd = openSync(logFile, "a");
    const child = spawn(process.execPath, [SERVER_ENTRY_PATH, "--host", host, "--port", String(port)], {
      cwd: PACKAGE_ROOT,
      detached: true,
      windowsHide: true,
      stdio: ["ignore", outFd, outFd],
      env: { ...env, HOST: host, PORT: String(port) },
    });
    closeSync(outFd);
    child.unref();
    pid = child.pid;
    launchMethod = "spawn";
  }

  if (!Number.isInteger(pid) || pid <= 0) {
    throw new Error(`Failed to spawn SpatialPet Relay daemon. Check log: ${logFile}`);
  }

  const record = { pid, host, port, launchMethod, startedAt: new Date().toISOString() };
  writeFileSync(pidFile, `${JSON.stringify(record, null, 2)}\n`, "utf8");

  const deadline = Date.now() + 5000;
  let health = null;
  while (Date.now() < deadline) {
    if (!isProcessAlive(pid)) {
      rmSync(pidFile, { force: true });
      throw new Error(`Relay daemon exited prematurely. Check log: ${logFile}`);
    }
    health = await checkRelayHealth(port);
    if (health) break;
    await new Promise((resolve) => setTimeout(resolve, 150));
  }

  if (!health) {
    if (!isProcessAlive(pid)) {
      rmSync(pidFile, { force: true });
    }
    throw new Error(`Relay daemon did not become healthy on port ${port}. Check log: ${logFile}`);
  }
  return { alreadyRunning: false, daemon: true, pid, port, host, launchMethod, health, logFile, pidFile, ...staleMeta };
}

export async function stopRelay({ env = process.env } = {}) {
  const { relayStateDir } = resolvePaths(env);
  const { pidFile } = getDaemonFiles(relayStateDir);
  const pidState = readPidFile(pidFile, { cleanStale: true });
  if (!pidState.alive || !pidState.record) {
    if (pidState.cleaned && pidState.stalePid) {
      return { stopped: false, reason: "stale-pid-cleaned", pid: pidState.stalePid, note: pidState.note };
    }
    return { stopped: false, reason: "not-running", ...(pidState.note ? { note: pidState.note } : {}) };
  }
  const record = pidState.record;

  process.kill(record.pid, "SIGTERM");
  const deadline = Date.now() + 3000;
  while (Date.now() < deadline && isProcessAlive(record.pid)) {
    await new Promise((resolve) => setTimeout(resolve, 80));
  }
  if (isProcessAlive(record.pid)) {
    throw new Error(`Timed out waiting for relay PID ${record.pid} to exit`);
  }
  rmSync(pidFile, { force: true });
  return { stopped: true, pid: record.pid, port: record.port || DEFAULT_PORT };
}

export async function getRelayStatus({ port, profile = DEFAULT_PROFILE, env = process.env } = {}) {
  const paths = resolvePaths(env);
  const { pidFile, logFile } = getDaemonFiles(paths.relayStateDir);
  const pidState = readPidFile(pidFile, { cleanStale: true });
  const effectivePort = port ?? pidState.record?.port ?? pidState.port ?? DEFAULT_PORT;

  let health = null;
  let statusPayload = null;
  try {
    const h = await fetchJson(`http://127.0.0.1:${effectivePort}/api/health`, 1000);
    if (h.status === 200 && h.body?.ok === true && typeof h.body?.uptimeMs === "number") {
      health = h.body;
    }
    const s = await fetchJson(`http://127.0.0.1:${effectivePort}/api/status`, 1000);
    if (s.status === 200) statusPayload = s.body;
  } catch {
    // Offline
  }

  return {
    online: Boolean(health?.ok),
    port: effectivePort,
    pid: pidState.alive ? pidState.record.pid : null,
    stalePid: pidState.stalePid,
    stalePidCleaned: pidState.cleaned,
    stalePidNote: pidState.note,
    logFile,
    health,
    tools: statusPayload?.tools ?? {},
    clients: statusPayload?.clients ?? [],
    recentEventsCount: statusPayload?.recentEvents?.length ?? 0,
    integrations: inspectIntegrations({ ...paths, profile }),
    lanIps: getLanIpv4Addresses(),
  };
}

export async function runDoctor({ port, profile = DEFAULT_PROFILE, probe = false, env = process.env } = {}) {
  const checks = [];
  const [nodeMajor] = process.versions.node.split(".").map(Number);
  checks.push({
    name: "node-version",
    ok: nodeMajor >= 24,
    detail: `Node.js ${process.versions.node} (requires >= 24)`,
  });

  checks.push({
    name: "ws-dependency",
    ok: typeof WebSocket === "function",
    detail: typeof WebSocket === "function" ? "ws module loaded" : "ws module missing",
  });

  const status = await getRelayStatus({ port, profile, env });
  const staleSuffix = status.stalePidNote ? ` (${status.stalePidNote})` : "";
  checks.push({
    name: "relay-health",
    ok: status.online,
    detail: (status.online
      ? `Online on port ${status.port} (uptime ${status.health.uptimeMs}ms, wsClients=${status.health.wsClients})`
      : `Offline on port ${status.port}`) + staleSuffix,
  });

  const integrations = status.integrations;
  const configuredTools = Object.entries(integrations).filter(([, info]) => info.configured).map(([name]) => name);
  checks.push({
    name: "harness-integrations",
    ok: configuredTools.length > 0,
    detail: configuredTools.length > 0
      ? `Configured: ${configuredTools.join(", ")}`
      : "No Harness integration configured yet",
  });

  if (status.online) {
    const wsProbeOk = await probeWebSocket(status.port);
    checks.push({
      name: "websocket-probe",
      ok: wsProbeOk,
      detail: wsProbeOk ? "WS snapshot + ping/pong verified (no state mutation)" : "WS probe failed",
    });

    if (probe) {
      for (const tool of configuredTools) {
        const ok = await probeHookRoute(status.port, tool);
        checks.push({
          name: "hook-route-probe",
          ok,
          detail: `POST /api/hooks/${tool} ${ok ? "verified (ignored probe)" : "failed"}`,
        });
      }
    }
  }

  return {
    ok: checks.every((check) => check.ok),
    checks,
    status,
  };
}

async function probeWebSocket(port) {
  const ws = new WebSocket(`ws://127.0.0.1:${port}/ws?client=doctor-probe&tools=`);
  try {
    await once(ws, "open", { signal: AbortSignal.timeout(1500) });
    const snapshot = await nextWsJson(ws);
    if (snapshot?.type !== "snapshot") return false;
    ws.send(JSON.stringify({ type: "ping", timestamp: Date.now() }));
    const pong = await nextWsJson(ws);
    return pong?.type === "pong";
  } catch {
    return false;
  } finally {
    try { ws.terminate(); } catch {}
  }
}

async function nextWsJson(ws) {
  const [data] = await once(ws, "message", { signal: AbortSignal.timeout(1500) });
  return JSON.parse(data.toString("utf8"));
}

async function probeHookRoute(port, tool) {
  try {
    const res = await fetch(`http://127.0.0.1:${port}/api/hooks/${tool}`, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ event: "doctor-probe-ignored" }),
      signal: AbortSignal.timeout(1000),
    });
    if (res.status !== 200) return false;
    const body = await res.json();
    return body?.ok === true && body?.ignored === true;
  } catch {
    return false;
  }
}
