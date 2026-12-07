# SpatialPet

SpatialPet 是运行在 PICO OS（Shared Space Volumetric）上的 3D 空间桌面宠物应用，通过本机 `relay-server` 实时同步桌面端 AI Coding Harness（**DeepSeek Harness (`dsh`)**、**Claude Code**、**Codex**）的工作状态。

## 让你的 AI Agent 一键安装

无需手动改配置文件。直接把本仓库路径或仓库地址发给你的 AI Agent（Claude Code / Codex / DeepSeek Harness），附带下面这句话即可：

> 请阅读这个仓库里的 `relay-server/INSTALL_AGENT.md`，按步骤帮我安装并接入 SpatialPet Relay，完成后告诉我头显需要连接的 WebSocket 地址。

或由你自己在仓库的 `relay-server/` 目录下执行以下 4 条命令（要求 Node.js 24+）：

```sh
cd relay-server
npm install
node ./bin/spatialpet-relay.mjs setup
node ./bin/spatialpet-relay.mjs start --daemon
node ./bin/spatialpet-relay.mjs doctor
```

- `setup` 默认以 `--tool auto` 自动探测本机已安装的 `~/.dsh/profiles/desktop`、`~/.claude` 和 `~/.codex`；修改任何已有配置前会自动备份为 `<file>.spatialpet.bak`。
- 如需只接入某一个工具，可指定 `--tool dsh`、`--tool claude-code` 或 `--tool codex`；预览改动不落盘可加 `--dry-run`。

## 仓库结构

| 目录 | 说明 |
| --- | --- |
| `spatial-app/` | PICO Spatial SDK（Kotlin + Jetpack Compose + SpatialUI）头显端应用 |
| `relay-server/` | 跨平台状态中继服务、统一 CLI、三大 Harness 接入器与 `/debug` 调试台 |
| `docs/` | 产品设计与架构文档 |
| `AssetsRef/` | 宠物模型与参考素材 |

## 支持的 AI Harness 与接入方式

| Harness | 工具 ID | 接入机制 |
| --- | --- | --- |
| DeepSeek Harness (`dsh`) | `dsh` | 纯 ESM Cordis 插件 (`spatialpet-hook.mjs`) + `cordis.patch.yml` |
| Claude Code | `claude-code` | `~/.claude/settings.json` `hooks` + `hook-forward.mjs` |
| OpenAI Codex | `codex` | `~/.codex/hooks.json` + `hook-forward.mjs`（自动过滤内部后台会话） |

## PICO 端连接与调试页

启动 `relay-server` 后，可通过以下地址连接或调试：

- **PICO 模拟器 WebSocket**：`ws://10.0.2.2:8765/ws`
- **PICO 真机 WebSocket**：`ws://<你的电脑局域网IP>:8765/ws`（运行 `node ./bin/spatialpet-relay.mjs status` 可查看本机局域网 IP）
- **网页调试台**：`http://127.0.0.1:8765/debug`

常用管理命令（在 `relay-server/` 下运行，详见 [relay-server/README.md](./relay-server/README.md)）：

```sh
npm run status      # 查看在线状态、已连接头显、Harness 接入状态与连接地址
npm run doctor      # 校验 Node 版本、依赖、服务健康与 WebSocket 自检
npm run stop        # 停止后台 relay-server 守护进程
npm run uninstall   # 安全移除 SpatialPet 注入配置并保留用户原有配置
```
