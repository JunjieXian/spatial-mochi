# Spatial Mochi Relay — AI Agent Installation & Operations Checklist

This document is intended for autonomous coding agents such as **Claude Code / Codex / DeepSeek Harness (`dsh`)**. Please execute the following checks and commands strictly in order. All install and uninstall operations are idempotent and automatically create a `.spatialpet.bak` backup before modifying any existing user configuration files.

## 1. Safety Boundaries (Mandatory)

1. Only pull or download the `relay-server/` folder from the repository. Never build the Android/Spatial app (`app/` / `./gradlew`), and do not install Android Studio, JDK, or Gradle on the user's machine.
2. **Do not modify any code** unless the user explicitly requests development or debugging.
3. **Never force-kill the user's desktop Agent processes** (e.g., `DeepSeek Harness.exe`), and never read or print any credential files (such as `~/.dsh/.credentials.yaml`).
4. If the user only asks to integrate a specific tool (e.g., `--tool dsh`), pass only that `--tool` value; otherwise, use the default `--tool auto` to automatically detect existing local directories.

## 2. Execution Steps

Run the following commands from the repository's `relay-server/` directory:

### Step 1: Prerequisite Check

```sh
node -v
```

Verify that the Node.js major version is `>= 24`. If Node.js is not installed or its version is below 24, stop and prompt the user to upgrade to Node.js 24.x.

### Step 2: Install Dependencies

```sh
npm install
```

### Step 3: Preview and Configure Harness Hooks / Plugins

Preview first (without modifying any files):

```sh
node ./bin/spatialpet-relay.mjs setup --dry-run
```

After confirming the target tools are correct, run the actual integration (append `--tool auto|dsh|claude-code|codex|all` as needed):

```sh
node ./bin/spatialpet-relay.mjs setup
```

### Step 4: Start the Relay Service in the Background

```sh
node ./bin/spatialpet-relay.mjs start --daemon
```

> **Windows Background Persistence & Isolation Notes**:
>
> - When `start --daemon` is invoked from an AI Agent subprocess on Windows, the CLI automatically spawns `node.exe` directly with `--log-file` via WMI `Win32_Process.Create` (`ShowWindow = 0`). This detaches it from any `JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE` Windows Job Object inherited from the parent process, preventing it from being terminated when the command exits. If WMI is unavailable, it automatically falls back to `detached spawn`.
> - The default state directory is `~/.spatialpet-relay/` (containing `relay.pid` and `relay.log`), which can be overridden via the `SPATIALPET_RELAY_HOME` environment variable for isolated testing or multi-instance runs. `start` / `stop` / `status` / `doctor` automatically clean up stale `relay.pid` files.

### Step 5: Verify Service and Integration Status

```sh
node ./bin/spatialpet-relay.mjs doctor --probe
node ./bin/spatialpet-relay.mjs status
```

Confirm that all `doctor` checks return `[OK]`, and read the machine's local LAN IPv4 address from the `status` output.

## 3. Report Results to the User

After completing the steps above, clearly provide the user with the following information:

1. **List of integrated tools** and the locations of backup files (`*.spatialpet.bak`).
2. **Whether a client restart is required**:
   - **DeepSeek Harness (`dsh`)**: Although the `cordis.patch.yml` profile has HMR watching enabled, if the desktop client has not picked up the newly added local plugin or is running an existing session, recommend that the user restart `DeepSeek Harness.exe` once to ensure the plugin takes full effect.
   - **Claude Code / Codex**: New configurations are picked up automatically when starting a new session or on the next hook trigger.
3. **PICO Connection Endpoints**:
   - PICO Emulator: `ws://10.0.2.2:8765/ws`
   - PICO Physical Device: `ws://<LAN IP from status output>:8765/ws`
4. **Uninstall Commands** (so the user can revert at any time):
   ```sh
   node ./bin/spatialpet-relay.mjs uninstall
   node ./bin/spatialpet-relay.mjs stop
   ```
