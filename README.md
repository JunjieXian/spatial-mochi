<div align="center">

# Spatial Mochi

**A mini desktop pet for Shared Space on PICO OS 6 that mirrors your computer's AI coding assistant status in real time.**

English | [简体中文](./docs/README.zh-CN.md)

[![PICO OS 6](https://img.shields.io/badge/PICO_OS-6_Shared_Space-5B6CFF?style=flat-square)](#)
[![PICO Spatial SDK](https://img.shields.io/badge/Spatial_SDK-6.3.4-3B82F6?style=flat-square)](#)
[![Kotlin](https://img.shields.io/badge/Kotlin-2.1.20_%2B_Compose-7F52FF?style=flat-square&logo=kotlin&logoColor=white)](#)
[![Node.js](https://img.shields.io/badge/Node.js-24%2B-339933?style=flat-square&logo=nodedotjs&logoColor=white)](#)
[![Protocol](https://img.shields.io/badge/Sync-WebSocket_%2B_HTTP_%2B_UDP-0EA5E9?style=flat-square)](#)
[![License: MIT](https://img.shields.io/badge/License-MIT-F59E0B?style=flat-square)](#-license)

<br />

<img src="./docs/images/preview-overview.png" alt="Spatial Mochi running in a PICO OS 6 Shared Space Volumetric container" width="88%" />

</div>

---

## ✨ Highlights

- **🦊 3D desktop pets in a miniature scene.** Chibi-style pets share a miniature scene in a PICO OS 6 Shared Space Volumetric container. The floating toolbar at the bottom hides automatically.
- **🐾 Multi-pets in one scene.** Assign each pet to an AI coding assistant and follow their activity side by side. You can add pet more than once.
- **🎭 Nine expressive states with smooth crossfades.** The pet animates six AI harness lifecycle states (`idle`, `thinking`, `working`, `waiting`, `done`, `error`) and owning interaction states.
- **💬 Animated overhead status bubble.** A bubble above the pet updates in real time with status icons (`💭`, `⚡`, `✋`, `✨`, `😵`, `💖`, `💤`), a short task summary, and animations such as bouncing dots while thinking, a spinning arc while working, a pulse while waiting, a shake on error, a bounce when happy, and a drifting icon when sleepy.
- **🖐️ Spatial touch, pinch to grab, and gravity.** Tap the pet to trigger a `happy` reaction. Pinch and drag to pick it up (`held`), then let go and watch it fall naturally. The pet turns to face you when idle.
- **📡 Automatic LAN discovery.** On the headset, open **Settings → Connection** and tap **Scan** to find the relay server on your computer. Discovery uses UDP broadcasts on port `8766`, with `/api/health` probes on the `/24` subnet and a priority check of `10.0.2.2` on the emulator. You can also enter an IP address or a `ws://` URL manually.

---

## 🤖 Agent-First Setup (Recommended)

Give **DeepSeek Harness**, **Claude Code**, **Codex**, or **Antigravity** the repository URL or the path to your local clone, along with the prompt below. Your agent handles setup without manual configuration edits or a browser-based debug console.

> Please install Spatial Mochi by following [`https://github.com/JunjieXian/spatial-mochi/blob/main/relay-server/INSTALL_AGENT.md`](https://github.com/JunjieXian/spatial-mochi/blob/main/relay-server/INSTALL_AGENT.md), verify the setup with `doctor --probe` and `status`, and tell me how to connect my PICO headset.

Once setup is complete on your computer, connect from your PICO headset.

1. Open **Spatial Mochi** and tap the **Settings (⚙️)** button on the floating capsule toolbar at the bottom.
2. Open the **Connection** tab and make sure your headset and computer are on the same Wi-Fi network. Tap **Scan** and select your computer to connect, or enter the IP address your agent provided.

---

## 🚀 Manual Quick Start (Relay Server)

Install [Node.js 24+](https://nodejs.org/) on Windows, macOS, or Linux.

```sh
cd relay-server
npm install
node ./bin/spatialpet-relay.mjs setup --dry-run  # Preview which tools will be checked and which settings will change
node ./bin/spatialpet-relay.mjs setup            # Integrate local harnesses and create .spatialpet.bak backups
node ./bin/spatialpet-relay.mjs service install  # Start now and at user login after reboot
node ./bin/spatialpet-relay.mjs service status   # Check enabled, running and online
node ./bin/spatialpet-relay.mjs doctor --probe   # Check Node.js, the ws dependency, service health, WebSocket, and hook routing
node ./bin/spatialpet-relay.mjs status           # Show relay status, connected headsets, and the computer's LAN IPv4 address
```

Keep the relay and Node in a stable location. The service runs after sign-in via Task Scheduler, launchd or systemd --user. If upgrading from a previous `start --daemon`, verify and stop that daemon first. Use a trusted LAN and reserve the computer's IP for automatic reconnect. Each character follows its selected `tool` ID, such as `dsh`, `codex`, `claude-code` or `antigravity`.

### Connect from Spatial Mochi

- **PICO headset on the same Wi-Fi network.** Open **Settings → Connection → Scan** to discover the relay via UDP port `8766` and a `/24` subnet scan. You can also use the LAN IP address from `status` to enter an address such as `ws://192.168.1.20:8765/ws`.
- **PICO emulator.** Connects to `ws://10.0.2.2:8765/ws` by default.

### Common Relay Commands

```sh
# Run from the relay-server/ directory
node ./bin/spatialpet-relay.mjs status     # Show tool status, client connections, and the LAN IP address
node ./bin/spatialpet-relay.mjs service uninstall  # Stop the service and remove automatic startup
node ./bin/spatialpet-relay.mjs uninstall  # Safely remove the added hooks and plugins while preserving existing settings
npm test                                 # Run the relay server's unit tests
```

<details>
<summary>CLI options and environment variables</summary>

- `setup [--tool auto|dsh|claude-code|codex|antigravity|all] [--profile desktop] [--url http://127.0.0.1:8765] [--dry-run]`
- `start [--daemon] [--port 8765] [--host 0.0.0.0]` supports the `HOST`, `PORT`, `SPATIALPET_DISCOVERY_PORT`, and `SPATIALPET_RELAY_HOME` environment variables.
- `uninstall [--tool all|dsh|claude-code|codex|antigravity] [--profile desktop] [--dry-run]`
- To simulate status updates manually, open the optional local console at `http://127.0.0.1:8765/debug`. The relay server README documents the full HTTP and WebSocket protocol. [Relay server README](./relay-server/README.md)

</details>

---

## 📄 License

This project is open source under the [**MIT License**](./LICENSE).

The chibi 3D characters and their personalities are based on unofficial, fan-made personifications of large language models from Chinese-speaking online communities. We adapted materials collected in the [shuaizenge/ai-girls](https://github.com/shuaizenge/ai-girls.git) repository and used AI to help create the character designs and skeletal animations.

These character assets are intended only for open-source technical exchange and personal, noncommercial use. **The characters are unofficial. They neither represent the views of any AI provider nor serve as official mascots.**
