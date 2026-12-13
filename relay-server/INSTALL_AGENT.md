# Spatial Mochi Relay — AI Agent Installation & Operations Checklist

Install one shared relay for the current desktop user and configure the requested Harness integrations. The relay starts now and automatically after this user signs in following a reboot. Explain that it listens on the local network (TCP 8765, UDP discovery 8766) and use it on a trusted LAN. Never expose it to the public internet.

## 1. Safety Boundaries (Mandatory)

1. Only pull or download the `relay-server/` folder from the repository. Never build the Android/Spatial app (`app/` / `./gradlew`), and do not install Android Studio, JDK, or Gradle on the user's machine.
2. **Do not modify any code** unless the user explicitly requests development or debugging.
3. **Never force-kill the user's desktop Agent processes** (e.g., `DeepSeek Harness.exe`), and never read or print any credential files (such as `~/.dsh/.credentials.yaml`).
4. If the user only asks to integrate a specific tool (e.g., `--tool dsh`), pass only that `--tool` value; otherwise, use the default `--tool auto` to automatically detect existing local directories.

## 2. Execution Steps

Keep `relay-server/` and its dependencies in a **permanent user-owned directory**, for example `~/.spatialpet-relay/relay-server/`. Do not install from a temporary clone, disposable worktree or download cache. Update this copy in place. Run the commands below from that directory as the desktop user. The service and hooks reference absolute paths. Repeat setup and service installation if Node or the relay moves.

### Step 1: Prerequisite Check

```sh
node -v
```

Verify that the Node.js major version is `>= 24`. If Node.js is not installed or its version is below 24, stop and prompt the user to upgrade to Node.js 24.x.

### Step 2: Install Dependencies

```sh
npm ci
```

### Step 3: Preview and Configure Harness Hooks / Plugins

Preview first (without modifying any files):

```sh
node ./bin/spatialpet-relay.mjs setup --dry-run
```

After confirming the target tools are correct, run the actual integration (append `--tool auto|dsh|claude-code|codex|antigravity|all` as needed):

```sh
node ./bin/spatialpet-relay.mjs setup
```

For Google Antigravity alone, pass `--tool antigravity` to both setup commands. The installer manages only the named `spatialpet-relay` group in `~/.gemini/config/hooks.json`, shared by the App, CLI and IDE. Leave other groups intact. Do not write these events into Gemini CLI or Antigravity settings.json. When upgrading a running relay that predates Antigravity support, reinstall the login service once to load the new adapter.

### Step 4: Install the login service

Use one service for all tools. Preview the service and check for an older installation.

```sh
node ./bin/spatialpet-relay.mjs service install --dry-run
node ./bin/spatialpet-relay.mjs service status
node ./bin/spatialpet-relay.mjs status
```

If the relay is online but the login service is not running, identify the existing launcher first. For a verified old `start --daemon` installation, run `node ./bin/spatialpet-relay.mjs stop` once and confirm the port is free. If another manager owns it, report the conflict instead of killing a process. Skip reinstallation when simply adding a tool to an already healthy, current service.

```sh
node ./bin/spatialpet-relay.mjs service install
```

This registers and starts a Task Scheduler task on Windows, a LaunchAgent on macOS or a systemd user service on Linux. It runs in the background and requests restart on failure. Run in a signed-in desktop session with access to the user service manager. If registration fails, report the error. A temporary `start --daemon` does not survive reboot. For a custom port, use the same `--port` on all CLI commands and match the hook URL and headset endpoint.

### Step 5: Verify Service and Integration Status

```sh
node ./bin/spatialpet-relay.mjs service status
node ./bin/spatialpet-relay.mjs doctor --probe
node ./bin/spatialpet-relay.mjs status
```

Require `enabled`, `running` and `online` all true and all doctor checks OK. Check each requested integration in `status`. Repeat these read-only checks after the next sign-in if requested. Do not reboot the user's computer. Logs default to `~/.spatialpet-relay/relay.log`.

### Step 6: Check multi-character routing

Use the existing `tool` field, with one stable ID per Harness. DeepSeek Harness uses `dsh`, OpenAI Codex uses `codex`, and Claude Code uses `claude-code`. Google Antigravity uses `antigravity` (CLI alias `agy`). Do not use the character name, session ID or a command such as Bash as the tool ID.

With the headset connected, inspect `status` for the registered `petId->tool` pairs. After real Harness activity, check the tool states against those bindings. For example, a `state_update` carrying `"tool":"codex"` updates only characters bound to Codex. Several characters can share that binding. The non-mutating doctor probe does not prove that a real event has arrived. Report untested paths separately.

## 3. Report Results to the User

After completing the steps above, clearly provide the user with the following information:

1. **Installed directory, login service status, integrated tool IDs** and the locations of backup files (`*.spatialpet.bak`). Automatic reconnect requires the saved address to remain reachable. Recommend a DHCP reservation on the LAN if the computer's IP changes frequently.
2. **Whether a client restart is required**:
   - **DeepSeek Harness (`dsh`)**: Although the `cordis.patch.yml` profile has HMR watching enabled, if the desktop client has not picked up the newly added local plugin or is running an existing session, recommend that the user restart `DeepSeek Harness.exe` once to ensure the plugin takes full effect.
   - **Claude Code / Codex**: New configurations are picked up automatically when starting a new session or on the next hook trigger.
   - **Antigravity**: Check `/hooks` in the CLI or Customizations → Hooks in the IDE for `spatialpet-relay`. Start a new session if it has not reloaded. Confirm `doctor --probe` reports the Antigravity route and `status` reports the integration as configured.
3. **PICO Connection Endpoints**:
   - PICO Emulator: `ws://10.0.2.2:8765/ws`
   - PICO Physical Device: `ws://<LAN IP from status output>:8765/ws`
4. **Uninstall Commands** (so the user can revert at any time):
   ```sh
   node ./bin/spatialpet-relay.mjs service uninstall
   node ./bin/spatialpet-relay.mjs uninstall
   ```
   To remove only one tool, use just `uninstall --tool codex` (or its equivalent) and keep the shared service running.
