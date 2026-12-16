<div align="center">

# Spatial Mochi

**A miniature office for your AI coding assistants in PICO OS 6 Shared Space.**

English · [简体中文](./docs/README.zh-CN.md)

![PICO OS 6](https://img.shields.io/badge/PICO_OS-6_Shared_Space-5B6CFF?style=flat-square)
![PICO Spatial SDK](https://img.shields.io/badge/Spatial_SDK-6.3.4-3B82F6?style=flat-square)
![Kotlin](https://img.shields.io/badge/Kotlin-2.1.20_%2B_Compose-7F52FF?style=flat-square&logo=kotlin&logoColor=white)
![Node.js](https://img.shields.io/badge/Node.js-24.x-339933?style=flat-square&logo=nodedotjs&logoColor=white)
![Protocol](https://img.shields.io/badge/Sync-WebSocket_%2B_HTTP_%2B_UDP-0EA5E9?style=flat-square)
![License: MIT](https://img.shields.io/badge/License-MIT-F59E0B?style=flat-square)

<img src="./docs/images/preview-overview.png" alt="Spatial Mochi characters, workstations, and lounge in PICO Shared Space" width="90%" />

</div>

Spatial Mochi brings activity from your desktop coding tools into your headset. Up to four chibi characters share an office. Glance at a monitor to see which tool is active, read the bubble above a character to see what it’s doing, and watch for it to turn toward you when it needs approval.

[Quick start](#quick-start) · [Troubleshooting](#troubleshooting) · [Build from source](#build-from-source) · [Relay guide (Chinese)](./relay-server/README.md)

## How the office works

| Tool state | What you see |
| --- | --- |
| Thinking `thinking` | Animated dots appear in the character’s bubble. |
| Working `working` | The character walks to its desk and faces the monitor. When the tool provides task details, the bubble shows up to three lines of text. |
| Waiting `waiting` | The character stays at its desk and turns toward you. Respond on your computer. When work resumes, the character turns back to the monitor. |
| Done `done` | A brief completion message appears. Once idle, the character picks a free spot at random from five lounge anchors, walks there, and faces the direction set by the anchor. |
| Idle `idle` | Pinch and drag a character to move it, then release it to let it land. A completed task triggers just one trip to the lounge. |
| Error `error` | The character shows an error and moves toward the front of the scene if there’s room. |

**Desk monitors** show the connected tool’s logo and status, including when the relay is connecting or offline. **Task summaries** appear only during work. Interactions vary by character. For example, tap DeepSeek for a happy reaction or leave it idle for five minutes to see it doze off.

## Quick start

Run Spatial Mochi on a PICO headset or emulator and one shared relay on your computer. If you need an APK, follow [Build from source](#build-from-source).

### 1. Install the desktop relay

Choose one of the two methods below. Use a trusted LAN and keep the relay off the public internet. Pick a permanent directory because both the service and the tool integrations use absolute paths.

**Ask your coding assistant**

Share the repository URL or your local checkout path with your assistant and paste this prompt.

> Follow https://github.com/JunjieXian/spatial-mochi/blob/main/relay-server/INSTALL_AGENT.md to install Spatial Mochi Relay on my computer and connect my installed coding tools. Run `doctor --probe` and `status`, then tell me which tools are configured and which LAN address to enter on my headset.

**Install manually**

Install [Node.js 24.x](https://nodejs.org/) on Windows, macOS, or Linux. Run these commands from the repository root.

```sh
cd relay-server
npm ci
node ./bin/spatialpet-relay.mjs setup --dry-run
node ./bin/spatialpet-relay.mjs setup
node ./bin/spatialpet-relay.mjs service install
node ./bin/spatialpet-relay.mjs service status
node ./bin/spatialpet-relay.mjs doctor --probe
node ./bin/spatialpet-relay.mjs status
```

Review the `--dry-run` output before continuing. By default, `setup` detects installed tools and backs up existing configuration files before changing them. To configure a single tool, add an option such as `--tool codex` to both `setup` commands. The service starts immediately and runs again when you sign in.

### 2. Connect the headset and assign characters

1. Connect your headset and computer to the same LAN. From the bottom toolbar in Spatial Mochi, open **Settings → Connection → Scan** and select your computer.
2. Open **Settings → Pet → Add character** and pick a character and a tool. You can also change an existing character’s binding. Characters occupy desks 1–4 in list order.
3. Start a real task in the connected tool on your computer. Check the corresponding monitor and bubble to verify that the headset receives updates.

| Default character | Desktop tool | `--tool` value |
| --- | --- | --- |
| DeepSeek | DeepSeek Harness | `dsh` |
| Claude Code | Claude Code | `claude-code` |
| Codex | OpenAI Codex | `codex` |
| Gemini | Google Antigravity | `antigravity` |

You can add the same character more than once. Updates are keyed by tool ID. Characters bound to the same tool mirror its status and cannot distinguish separate sessions of that tool.

## Troubleshooting

| Symptom | What to check |
| --- | --- |
| Your computer doesn’t appear in a scan | Run `npm run status` in `relay-server/`. Use the reported LAN IP to connect manually, for example `ws://192.168.1.20:8765/ws`. Check client isolation and firewall settings. The relay uses TCP `8765` for connections and UDP `8766` for discovery by default. |
| The emulator won’t connect | The default address is `ws://10.0.2.2:8765/ws`. If the relay runs on a different computer, use that computer’s LAN IP. |
| The headset connects but the character stays idle | Check the `petId → tool` bindings in `status`. Start a new coding session and run a task. Restart the tool if it hasn’t reloaded the configuration. A successful `doctor --probe` checks the route but doesn’t confirm that a real event arrived. |

Use the [local debug console](http://127.0.0.1:8765/debug) on your computer to simulate state changes. See the [installation checklist](./relay-server/INSTALL_AGENT.md) and [relay protocol guide (Chinese)](./relay-server/README.md) for more options.

<details>
<summary>Maintenance and removal</summary>

Run these commands from `relay-server/` to stop the service, remove automatic startup, and uninstall the tool integrations.

```sh
node ./bin/spatialpet-relay.mjs service uninstall
node ./bin/spatialpet-relay.mjs uninstall
```

To remove only one integration, keep the service running and use `node ./bin/spatialpet-relay.mjs uninstall --tool codex`. When upgrading from `start --daemon`, use `status` to identify the old relay process before stopping it with `node ./bin/spatialpet-relay.mjs stop`.

</details>

## Build from source

Use JDK 21 and Android SDK Platform 35. Set `sdk.dir` in `local.properties` at the repository root. From that directory, run the command for your platform.

```sh
# Windows PowerShell
.\gradlew.bat testDebugUnitTest assembleDebug

# macOS / Linux
./gradlew testDebugUnitTest assembleDebug
```

Install `app/build/outputs/apk/debug/app-debug.apk` on a PICO OS 6 headset or emulator. To test the relay separately, run `npm test` in `relay-server/` after installing dependencies.

### Edit the office

Open [editor-scene.spatialproject](./editor-scene/editor-scene.spatialproject) in Spatial Editor. Scale `Environment` in [Default.usda](./editor-scene/Sources/Scenes/Default.usda) to resize the office while keeping characters at their original size. Characters and `Environment` are siblings under `Root`.

- `Worker_01` through `Worker_04` are children of the desk pads and set each character’s position and facing direction.
- `Screen_01` through `Screen_04` are children of the monitors and position the status panels.
- `Relax_01` through `Relax_05` under `Root_Relax` set the lounge positions and facing directions.

After editing, pack the scene to `editor-scene/Build/editor-scene.bundle` and rebuild with Gradle. If that file is absent, the app uses the [bundled scene](./app/src/main/assets/scenes/editor-scene.bundle) checked into the repository.

## 📄 License

This project is open source under the [**MIT License**](./LICENSE).

The chibi 3D characters and their personalities are based on unofficial, fan-made personifications of large language models from Chinese-speaking online communities. We adapted materials collected in the [shuaizenge/ai-girls](https://github.com/shuaizenge/ai-girls.git) repository and used AI to help create the character designs and skeletal animations.

These character assets are intended only for open-source technical exchange and personal, noncommercial use. **The characters are unofficial. They neither represent the views of any AI provider nor serve as official mascots.**
