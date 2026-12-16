<div align="center">

# Spatial Mochi

**在 PICO OS 6 共享空间里，给 AI 编程助手安排一间迷你办公室。**

[English](../README.md) · 简体中文

![PICO OS 6](https://img.shields.io/badge/PICO_OS-6_Shared_Space-5B6CFF?style=flat-square)
![PICO Spatial SDK](https://img.shields.io/badge/Spatial_SDK-6.3.4-3B82F6?style=flat-square)
![Kotlin](https://img.shields.io/badge/Kotlin-2.1.20_%2B_Compose-7F52FF?style=flat-square&logo=kotlin&logoColor=white)
![Node.js](https://img.shields.io/badge/Node.js-24.x-339933?style=flat-square&logo=nodedotjs&logoColor=white)
![Protocol](https://img.shields.io/badge/Sync-WebSocket_%2B_HTTP_%2B_UDP-0EA5E9?style=flat-square)
![License: MIT](https://img.shields.io/badge/License-MIT-F59E0B?style=flat-square)

<img src="./images/preview-overview.png" alt="Spatial Mochi 迷你办公室中的角色、工位与休息区" width="90%" />

</div>

Spatial Mochi 把电脑上编程助手的工作状态同步到头显。最多 4 个 Q 版角色可以同时出现在办公室里。看工位屏幕就能知道哪个工具在运行，看角色头顶的气泡可以了解它正在做什么。需要你确认时，角色会转身看向你。

[快速上手](#快速上手) · [连接排查](#连接排查) · [从源码构建](#从源码构建) · [中继服务文档](../relay-server/README.md)

## 办公室里会发生什么

| 助手状态 | 你会看到什么 |
| --- | --- |
| 思考 `thinking` | 头顶气泡显示跳动的思考点。 |
| 工作 `working` | 角色走到自己的工位，转向电脑。工具提供任务信息时，气泡最多显示三行摘要。 |
| 等待 `waiting` | 角色留在工位，转向你等待确认。在电脑端处理请求后，恢复工作的角色会转回电脑。 |
| 完成 `done` | 角色短暂提示完成。回到闲置时，它会从 5 个休息点中随机选择一个空位，走过去并按该位置的朝向站好。 |
| 闲置 `idle` | 可以捏住角色拖动，松手后自然落地。只有完成任务后才会自动去休息一次。 |
| 出错 `error` | 角色显示错误提示，并在有空间时走到前方提醒你。 |

**工位屏幕**显示绑定工具的图标和状态，连接中或离线时显示连接情况。**任务摘要**只在工作时出现。角色的互动动作因模型而异，例如轻点 DeepSeek 会让它开心，连续闲置 5 分钟后它会打盹。

## 快速上手

需要两端配合。头显或模拟器运行 Spatial Mochi，电脑运行一个共享的中继服务（Relay）。如果还没有 APK，可先按[构建说明](#从源码构建)生成安装包。

### 1. 在电脑上安装 Relay

两种安装方式任选一种。请使用可信局域网，避免把 Relay 暴露到公网。服务和工具接入配置会引用本机绝对路径，请选择固定目录。

**让编程助手安装**

把仓库地址或本地路径连同下面这段话发给编程助手。

> 请按照 https://github.com/JunjieXian/spatial-mochi/blob/main/relay-server/INSTALL_AGENT.md 在我的电脑上安装 Spatial Mochi Relay，接入已安装的编程工具。执行 `doctor --probe` 和 `status`，告诉我已接入哪些工具，以及头显应该连接的局域网地址。

**手动安装**

Windows、macOS 和 Linux 均可使用 [Node.js 24.x](https://nodejs.org/)。在仓库根目录执行以下命令。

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

先查看 `--dry-run` 的预览。默认的 `setup` 会自动识别工具，并在修改已有配置前创建备份。只接入一个工具时，可给两条 `setup` 命令都加上 `--tool codex` 等参数。服务安装后立即启动，以后随当前用户登录启动。

### 2. 连接头显并绑定角色

1. 让头显和电脑接入同一局域网。在 Spatial Mochi 底部工具栏打开 **设置 → 连接 → 扫描**，选择你的电脑。
2. 打开 **设置 → 宠物 → 添加角色**，选择外观和对接工具。已有角色也可以修改绑定。角色按列表顺序对应 1 至 4 号工位。
3. 在电脑上让已绑定的工具执行一次真实任务。观察对应工位的状态和角色气泡，确认消息已经到达头显。

| 默认角色 | 电脑端工具 | `--tool` 参数 |
| --- | --- | --- |
| DeepSeek | DeepSeek Harness | `dsh` |
| Claude Code | Claude Code | `claude-code` |
| Codex | OpenAI Codex | `codex` |
| Gemini | Google Antigravity | `antigravity` |

同一外观可以重复添加。状态按工具 ID 同步，绑定同一工具的多个角色会显示相同的工具状态，无法借此区分该工具的不同会话。

## 连接排查

| 现象 | 处理方法 |
| --- | --- |
| 扫描不到电脑 | 在 `relay-server/` 运行 `npm run status`，用输出的局域网 IP 手动连接，例如 `ws://192.168.1.20:8765/ws`。检查局域网设备隔离和防火墙。默认连接使用 TCP `8765`，自动发现使用 UDP `8766`。 |
| 模拟器连不上 | 默认地址为 `ws://10.0.2.2:8765/ws`。如果 Relay 在另一台电脑上，请改用那台电脑的局域网 IP。 |
| 已连接但角色没反应 | 核对 `status` 中的 `petId → tool` 绑定。开启新的编程会话并执行任务。若工具未加载新配置，重启该工具。仅通过 `doctor --probe` 不能证明真实事件已经上报。 |

可以在电脑上打开[本地调试台](http://127.0.0.1:8765/debug)模拟状态变化。更多接入选项、协议及卸载步骤见 [Relay 文档](../relay-server/README.md)和[安装检查清单（英文）](../relay-server/INSTALL_AGENT.md)。

<details>
<summary>维护与卸载命令</summary>

在 `relay-server/` 目录运行。彻底卸载时先停止并注销服务，再移除工具接入配置。

```sh
node ./bin/spatialpet-relay.mjs service uninstall
node ./bin/spatialpet-relay.mjs uninstall
```

只移除一个工具时，保留服务并执行 `node ./bin/spatialpet-relay.mjs uninstall --tool codex`。如果从旧版 `start --daemon` 升级，请先用 `status` 确认进程归属，再用 `node ./bin/spatialpet-relay.mjs stop` 停止旧进程。

</details>

## 从源码构建

使用 JDK 21 和 Android SDK Platform 35，在本机 `local.properties` 中配置 `sdk.dir`。从仓库根目录运行以下命令。

```sh
# Windows PowerShell
.\gradlew.bat testDebugUnitTest assembleDebug

# macOS / Linux
./gradlew testDebugUnitTest assembleDebug
```

将生成的 `app/build/outputs/apk/debug/app-debug.apk` 安装到 PICO OS 6 设备或模拟器。要单独测试 Relay，请在已安装依赖的 `relay-server/` 目录执行 `npm test`。

### 调整办公室

用 Spatial Editor 打开 [editor-scene.spatialproject](../editor-scene/editor-scene.spatialproject)。

- `Worker_01` 至 `Worker_04` 位于脚垫下，决定角色的工位和朝向。
- `Screen_01` 至 `Screen_04` 位于显示器下，决定状态面板的位置和朝向。
- `Root_Relax` 下的 `Relax_01` 至 `Relax_05` 决定休息位置和朝向。

修改后将场景打包到 `editor-scene/Build/editor-scene.bundle`，再运行 Gradle 构建。若该文件不存在，应用使用仓库中已有的 [场景包](../app/src/main/assets/scenes/editor-scene.bundle)。

## 📄 许可证

本项目基于 [**MIT License**](../LICENSE) 开源。

本项目中的 Q 版 3D 角色形象与人设均源自中文互联网社区对各家大模型的非官方拟人化二创。项目引用了 [shuaizenge/ai-girls](https://github.com/shuaizenge/ai-girls.git) 开源仓库中整理的素材，并在 AI 辅助下进行了二次创作与骨骼动画制作。

这些角色素材仅供开源技术交流与非商业性质的个人体验。**角色不代表任何 AI 厂商的官方立场，也不是其官方吉祥物。**
