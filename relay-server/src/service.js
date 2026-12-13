import { execFileSync } from "node:child_process";
import { existsSync, mkdirSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { homedir } from "node:os";
import path from "node:path";
import { setTimeout as delay } from "node:timers/promises";
import { fileURLToPath } from "node:url";
import { checkRelayHealth, resolvePaths } from "./cli.js";

const entry = fileURLToPath(new URL("./index.js", import.meta.url));
const label = "com.sprixel.spatialpet.relay";
const marker = "Managed by Spatial Mochi Relay";
const unit = "spatialpet-relay.service";

function xml(value) {
  return value.replaceAll("&", "&amp;").replaceAll("<", "&lt;").replaceAll(">", "&gt;");
}

function systemdArg(value) {
  return JSON.stringify(value.replaceAll("%", "%%").replaceAll("$", () => "$$"));
}

// The task is visible in Task Scheduler and runs as the signed-in user, without elevation.
// Task Scheduler monitors the foreground process. Keep its default 72-hour limit disabled.
const taskScript = String.raw`
$ErrorActionPreference = 'Stop'
$user = [Security.Principal.WindowsIdentity]::GetCurrent()
$name = 'Spatial Mochi Relay - ' + $user.User.Value
$task = Get-ScheduledTask -TaskPath '\' | Where-Object { $_.TaskName -eq $name }
if ($task -and $task.Description -ne $env:MOCHI_MARKER) { throw 'Task name already in use' }
if ($task -and $task.State -eq 'Running' -and $env:MOCHI_ACTION -in 'install','uninstall') {
  Stop-ScheduledTask -InputObject $task
  Start-Sleep -Seconds 2
}
if ($env:MOCHI_ACTION -eq 'uninstall') {
  if ($task) {
    Unregister-ScheduledTask -InputObject $task -Confirm:$false
  }
} elseif ($env:MOCHI_ACTION -eq 'install') {
  $action = New-ScheduledTaskAction -Execute "$PSHOME\powershell.exe" -Argument $env:MOCHI_COMMAND
  $trigger = New-ScheduledTaskTrigger -AtLogOn -User $user.Name
  $principal = New-ScheduledTaskPrincipal -UserId $user.Name -LogonType Interactive -RunLevel Limited
  $settings = New-ScheduledTaskSettingsSet -ExecutionTimeLimit ([TimeSpan]::Zero) -StartWhenAvailable -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries -RestartCount 10 -RestartInterval (New-TimeSpan -Minutes 1) -MultipleInstances IgnoreNew
  Register-ScheduledTask -TaskName $name -Description $env:MOCHI_MARKER -Action $action -Trigger $trigger -Principal $principal -Settings $settings -Force | Out-Null
  Start-ScheduledTask -TaskName $name -TaskPath '\'
} elseif ($task) {
  @{ enabled = $task.Settings.Enabled -and $task.Triggers[0].Enabled; running = $task.State -eq 'Running' } | ConvertTo-Json -Compress
}
`;

export function servicePlan({ platform = process.platform, home = homedir(), env = process.env,
  executable = process.execPath, server = entry, port = 8765, host = "0.0.0.0" } = {}) {
  if (!Number.isInteger(port) || port < 1 || port > 65535) throw new Error("Invalid relay port");
  const log = path.resolve(resolvePaths(env).relayStateDir, "relay.log");
  const args = [executable, server, "--host", host, "--port", String(port),
    "--discovery-port", env.SPATIALPET_DISCOVERY_PORT || "8766", "--log-file", log];
  if (args.some(arg => /[\r\n\0]/.test(arg))) throw new Error("Invalid service argument");
  if (platform === "win32") {
    if (args.some(arg => arg.includes('"'))) throw new Error("Invalid Windows service argument");
    args.push("--watch-parent");
    const quoted = args.map(arg => "'" + arg.replaceAll("'", "''") + "'").join(" ");
    return { manager: "Task Scheduler", command:
      '-NoProfile -NonInteractive -WindowStyle Hidden -Command "& ' + quoted + '; exit $LASTEXITCODE"' };
  }
  if (platform === "linux") {
    const config = env.XDG_CONFIG_HOME || path.join(home, ".config");
    return { manager: "systemd", file: path.join(config, "systemd/user", unit), content:
`# ${marker}
[Unit]
Description=Spatial Mochi Relay

[Service]
ExecStart=${args.map(systemdArg).join(" ")}
Restart=on-failure
RestartSec=10

[Install]
WantedBy=default.target
` };
  }
  if (platform === "darwin") {
    return { manager: "launchd", file: path.join(home, "Library/LaunchAgents", label + ".plist"), content:
`<?xml version="1.0" encoding="UTF-8"?>
<!-- ${marker} -->
<plist version="1.0"><dict>
<key>Label</key><string>${label}</string>
<key>ProgramArguments</key><array>
${args.map(arg => "  <string>" + xml(arg) + "</string>").join("\n")}
</array>
<key>RunAtLoad</key><true/>
<key>KeepAlive</key><dict><key>SuccessfulExit</key><false/></dict>
<key>ThrottleInterval</key><integer>10</integer>
</dict></plist>
` };
  }
  throw new Error("No supported login service manager for " + platform);
}

function execute(file, args, extraEnv = {}) {
  return execFileSync(file, args, { windowsHide: true, encoding: "utf8", timeout: 20000,
    env: { ...process.env, ...extraEnv }, stdio: ["ignore", "pipe", "pipe"] }).trim();
}

function manage(plan, action, run) {
  if (plan.manager === "Task Scheduler") {
    const output = run("powershell.exe", ["-NoProfile", "-NonInteractive", "-Command", taskScript], {
      MOCHI_MARKER: marker, MOCHI_COMMAND: plan.command, MOCHI_ACTION: action,
    });
    return output ? JSON.parse(output) : { enabled: false, running: false };
  }

  const { file, content } = plan;
  const exists = existsSync(file);
  if (exists && !readFileSync(file, "utf8").includes(marker)) {
    throw new Error("Refusing to replace an unrelated service at " + file);
  }
  if (!exists && action !== "install") return { enabled: false, running: false };
  if (action === "install") {
    mkdirSync(path.dirname(file), { recursive: true });
    writeFileSync(file, content, { mode: 0o600 });
  }
  if (plan.manager === "systemd") {
    const ctl = (...args) => run("systemctl", ["--user", ...args]);
    if (action === "status") {
      const state = ctl("show", unit, "--property=UnitFileState,ActiveState");
      return { enabled: exists && state.includes("UnitFileState=enabled"), running: state.includes("ActiveState=active") };
    }
    if (action === "install") {
      ctl("daemon-reload");
      ctl("enable", unit);
      ctl("restart", unit);
    } else if (exists) {
      ctl("disable", "--now", unit);
      rmSync(file);
      ctl("daemon-reload");
    }
  } else {
    const domain = "gui/" + process.getuid();
    const target = domain + "/" + label;
    const loaded = run("launchctl", ["list"]).split("\n").find(line => line.endsWith("\t" + label));
    if (action === "status") return { enabled: exists && Boolean(loaded), running: /^\d+\s/.test(loaded || "") };
    if (loaded) run("launchctl", ["bootout", target]);
    if (action === "install") {
      run("launchctl", ["enable", target]);
      run("launchctl", ["bootstrap", domain, file]);
    } else if (exists) rmSync(file);
  }
}

export async function manageService(action, options = {}, run = execute) {
  if (!["install", "status", "uninstall"].includes(action)) throw new Error("Expected service install|status|uninstall");
  const plan = servicePlan(options);
  if (options.dryRun) return { action, dryRun: true, ...plan };
  const port = options.port ?? 8765;
  if (action === "install" && await checkRelayHealth(port) && !manage(plan, "status", run).running) {
    throw new Error("Relay already online. Stop the previous relay before installing the login service.");
  }
  if (action !== "status") manage(plan, action, run);
  const deadline = Date.now() + 12000;
  do {
    const state = manage(plan, "status", run);
    const online = Boolean(await checkRelayHealth(port));
    const result = { manager: plan.manager, ...state, port, online };
    if (action === "status" || (action === "uninstall" ? !state.enabled && !state.running :
      state.enabled && state.running && online)) return result;
    if (Date.now() >= deadline) throw new Error("Service verification failed: " + JSON.stringify(result));
    await delay(400);
  } while (true);
}
