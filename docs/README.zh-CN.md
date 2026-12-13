<div align="center">

# Spatial Mochi

**运行在 PICO OS 6 共享空间（Shared Space）中的 Mini 桌宠，实时同步电脑端 AI Coding 助手的工作状态。**

[English](../README.md) | 简体中文

[![PICO OS 6](https://img.shields.io/badge/PICO_OS-6_Shared_Space-5B6CFF?style=flat-square)](#)
[![PICO Spatial SDK](https://img.shields.io/badge/Spatial_SDK-6.3.4-3B82F6?style=flat-square)](#)
[![Kotlin](https://img.shields.io/badge/Kotlin-2.1.20_%2B_Compose-7F52FF?style=flat-square&logo=kotlin&logoColor=white)](#)
[![Node.js](https://img.shields.io/badge/Node.js-24%2B-339933?style=flat-square&logo=nodedotjs&logoColor=white)](#)
[![Protocol](https://img.shields.io/badge/Sync-WebSocket_%2B_HTTP_%2B_UDP-0EA5E9?style=flat-square)](#)
[![License: MIT](https://img.shields.io/badge/License-MIT-F59E0B?style=flat-square)](#许可证)

<br />

<img src="./images/preview-overview.png" alt="Spatial Mochi 在 PICO OS 6 Shared Space Volumetric 容器中的运行效果" width="88%" />

</div>

---

## ✨ 核心亮点

- **🦊 3D 桌宠与桌面微缩场景** — Q 版桌宠生活在 PICO OS 6 共享空间的微缩场景中，底部悬浮胶囊工具栏会自动隐藏。
- **🐾 多桌宠共存** — 同一场景可容纳多只桌宠，每只都能独立绑定一个 AI 编程助手。
- **🎭 9 态生动表情动作与平滑 Cross-Fade** — 完整覆盖 6 种 AI Harness 工作生命周期状态（`idle`、`thinking`、`working`、`waiting`、`done`、`error`）与 独立的交互拓展状态。
- **💬 头顶动态状态气泡** — 在宠物头顶实时浮现状态气泡（`💭`、`⚡`、`✋`、`✨`、`😵`、`💖`、`💤`），搭配专属微动效（思考点跳动、工作旋转弧、等待脉冲、出错抖动、开心弹跳、打盹飘浮）与任务详情摘要。
- **🖐️ 空间触碰、捏合抓取与真实重力落地** — 轻点宠物会开心地触发 `happy` 回应；捏合拖拽进入 `held` 提拎状态，松手后在自然落回；待机时还会自动朝向你转身。
- **📡 局域网自动发现，免手输 IP** — 在头显端「设置 → 连接」点击**扫描**，即可通过 UDP `8766` 广播（辅以 `/24` 网段 `/api/health` 探测及模拟器 `10.0.2.2` 优先检测）一键发现电脑端中继服务，也支持手动输入 IP 或 `ws://` 地址。

---

## 🤖 Agent-First 零门槛安装（推荐）

无需手动修改任何配置文件，也不必打开调试网页。直接把本仓库地址或本地路径发给你的 **DeepSeek Harness**、**Claude Code**、**Codex** 或 **Antigravity**，附上下面这句话即可：

> 帮我安装 [`https://github.com/JunjieXian/spatial-mochi/relay-server/INSTALL_AGENT.md`](https://github.com/JunjieXian/spatial-mochi/blob/main/relay-server/INSTALL_AGENT.md)，并用 `doctor --probe` 与 `status` 自检后告诉我头显端需要的连接信息。

电脑端就绪后，在 PICO 头显上完成连接：
1. 打开 **Spatial Mochi**，点击底部胶囊栏的 **设置（⚙️）** 按钮。
2. 进入 **连接** 标签页 → 确保头显与电脑在同一 Wi-Fi 下，点击 **扫描** 并选择你的电脑自动连上，或者手动输入agent安装好后的连接ip。

---

## 🚀 手动快速上手（Relay Server）

**环境要求：** Windows / macOS / Linux 下安装 [Node.js 24+](https://nodejs.org/)。

```sh
cd relay-server
npm install
node ./bin/spatialpet-relay.mjs setup --dry-run   # 预览将探测的工具与配置改动
node ./bin/spatialpet-relay.mjs setup             # 自动接入本机 Harness（自动生成 .spatialpet.bak 备份）
node ./bin/spatialpet-relay.mjs service install   # 立即启动并注册当前用户登录自启动
node ./bin/spatialpet-relay.mjs service status    # 确认 enabled、running、online 均为 true
node ./bin/spatialpet-relay.mjs doctor --probe    # 校验 Node、ws 依赖、健康状态、WS 与 Hook 路由
node ./bin/spatialpet-relay.mjs status            # 查看在线状态、已连头显与本机局域网 IPv4
```

请在固定目录安装，重启电脑并登录后服务会自动运行。旧版用户请先确认并停止之前通过 `start --daemon` 启动的进程。建议使用可信局域网，并在路由器上为电脑保留 IP，方便头显自动重连。每个角色按绑定的 `tool` 标识接收状态，例如 `dsh`、`codex`、`claude-code`、`antigravity`。

### 在 Spatial Mochi 头显端连接

- **PICO 真机（同局域网 Wi-Fi）：** 在应用内打开 **设置 → 连接 → 扫描**（自动通过 UDP `8766` 与 `/24` 网段探测），或手动输入 `status` 输出的局域网 IP（如 `ws://192.168.1.20:8765/ws`）。
- **PICO 模拟器：** 默认开箱即连 `ws://10.0.2.2:8765/ws`。

### 常用运维命令

```sh
# 在 relay-server/ 目录下执行
node ./bin/spatialpet-relay.mjs status            # 查看工具状态、客户端连接与局域网 IP
node ./bin/spatialpet-relay.mjs service uninstall # 停止服务并取消登录自启动
node ./bin/spatialpet-relay.mjs uninstall         # 安全移除注入的 Hook/插件并保留原有配置
npm test                                          # 运行 relay-server 单元测试
```

<details>
<summary>CLI 参数与环境变量说明</summary>

- `setup [--tool auto|dsh|claude-code|codex|antigravity|all] [--profile desktop] [--url http://127.0.0.1:8765] [--dry-run]`
- `start [--daemon] [--port 8765] [--host 0.0.0.0]`（支持 `HOST`、`PORT`、`SPATIALPET_DISCOVERY_PORT`、`SPATIALPET_RELAY_HOME` 环境变量）
- `uninstall [--tool all|dsh|claude-code|codex|antigravity] [--profile desktop] [--dry-run]`
- 如需本地人工模拟推送状态，可访问可选网页控制台 `http://127.0.0.1:8765/debug`（完整 HTTP / WebSocket 协议参见 [relay-server/README.md](../relay-server/README.md)）。

</details>

---

## 📄 许可证

本项目基于 [**MIT License**](../LICENSE) 开源。

本项目中的 Q 版 3D 角色形象与人设均源自中文互联网社区对各家大模型的非官方拟人化二创。项目引用了 [shuaizenge/ai-girls](https://github.com/shuaizenge/ai-girls.git) 开源仓库中整理的素材，并在 AI 辅助下进行了二次创作与骨骼动画制作。

这些角色素材仅供开源技术交流与非商业性质的个人体验。**角色不代表任何 AI 厂商的官方立场，也不是其官方吉祥物。**
