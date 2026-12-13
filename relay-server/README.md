# Spatial Mochi Relay Server

桌面端开发工具通过 HTTP 上报状态，PICO 上的 Spatial Mochi 通过 WebSocket 接收状态。服务使用 Node.js 24 的原生 HTTP 模块和 `ws`，状态、连接和最近 100 条状态更新保存在内存中。

> 如需让 AI Agent 自动完成本机接入，可直接参考 [INSTALL_AGENT.md](./INSTALL_AGENT.md)。

## 快速接入与 CLI 管理

在本目录安装依赖并运行统一 CLI `spatialpet-relay`（也通过 `npm run <script>` 暴露）：

```sh
npm install
npm test
node ./bin/spatialpet-relay.mjs setup --dry-run   # 预览将接入的工具与文件变更
node ./bin/spatialpet-relay.mjs setup             # 自动探测并接入本地 Harness（自动生成 .spatialpet.bak 备份）
node ./bin/spatialpet-relay.mjs service install   # 立即启动并注册当前用户登录后自动启动
node ./bin/spatialpet-relay.mjs service status    # 检查 enabled、running、online 是否均为 true
node ./bin/spatialpet-relay.mjs status            # 查看在线状态、PICO 客户端、Harness 状态与连接地址
node ./bin/spatialpet-relay.mjs doctor --probe    # 自检 Node 版本、ws 依赖、WS 与 Hook 路由（不污染工具状态）
```

### 登录自启动与升级

请从固定目录安装，例如 `~/.spatialpet-relay/relay-server/`。服务和 Hook 会引用 Node 和脚本的绝对路径。移动目录或更换 Node 路径后重新执行 `setup` 和 `service install`。默认监听 TCP 8765，UDP 8766 用于发现，仅在可信局域网使用。

| 平台 | 当前用户的后台服务 | 异常退出后 |
| --- | --- | --- |
| Windows | 任务计划程序中的 Spatial Mochi Relay，登录后静默启动 | 每分钟重试，最多 10 次 |
| macOS | 用户 LaunchAgent `com.sprixel.spatialpet.relay` | launchd 重新启动 |
| Linux | systemd 用户服务 `spatialpet-relay.service` | 10 秒后重试 |

重启后需要登录该用户。头显保留原地址并自动重连，电脑 IP 变化时需重新扫描，建议在路由器上保留地址。默认日志位于 `~/.spatialpet-relay/relay.log`。

- `service install --dry-run` 预览配置。旧版用户先用 `status` 确认原进程属于本工具的 `start --daemon`，执行 `stop` 后再安装服务。其他进程占用端口时请先检查其来源。
- `service install` 会重新加载并启动服务。多个工具共用一个服务，后续新增工具只需执行 `setup --tool <工具 ID>`。使用自定义端口时，安装与查询均传入相同的 `--port`。
- `service uninstall` 停止并注销服务。`uninstall` 单独移除所有 Hook 和插件，指定 `--tool codex` 则只移除 Codex 接入。彻底卸载时依次执行两条命令。

### CLI 子命令参数说明

- **`setup [--tool auto|dsh|claude-code|codex|antigravity|all] [--profile desktop] [--url http://127.0.0.1:8765] [--dry-run]`**
  - `auto` 自动探测本机存在的 `~/.dsh/profiles/<profile>`、`~/.claude`、`~/.codex` 及 `~/.gemini/` 下的 Antigravity 配置（支持环境变量 `DSH_HOME` / `CLAUDE_HOME` / `CODEX_HOME` / `ANTIGRAVITY_HOME` / `HOME` 覆盖）。
  - 修改任何已有文件前若尚未存在 `.spatialpet.bak`，自动创建备份；重复执行保持幂等。
- **`start [--daemon] [--port 8765] [--host 0.0.0.0]`**
  - 前台或后台脱钩启动；若服务或目标端口 `/api/health` 已返回 SpatialPet Relay 健康响应则幂等提示不报错。服务默认监听 `0.0.0.0:8765`，也可通过 `HOST`、`PORT` 环境变量覆盖。
  - 状态文件（`relay.pid`、`relay.log`）默认位于 `~/.spatialpet-relay/`，可通过 `SPATIALPET_RELAY_HOME` 环境变量覆盖以实现隔离测试或多实例管理；`src/index.js` 也支持 `--log-file <path>` 或 `SPATIALPET_RELAY_LOG_FILE` 追加 stdout/stderr 日志。
  - **Windows 脱离 Job Object 常驻**：在 Windows 下执行 `start --daemon` 时，优先通过 PowerShell CIM/WMI (`Win32_Process.Create`，配合 `Win32_ProcessStartup` `ShowWindow = 0`) 由系统 `WmiPrvSE.exe` 直接孵化 `node.exe`（无控制台弹窗、天然脱离调用方 Agent 子进程的 `JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE` Job Object），并轮询 `/api/health` 就绪后返回；若精简环境 WMI 不可用则自动降级为 `detached spawn`。
- **`stop` / `status` / `doctor [--probe]` / `uninstall [--tool all|dsh|claude-code|codex|antigravity] [--profile desktop] [--dry-run]`**
  - `start`、`stop`、`status`、`doctor` 均会自动检测并清理已死亡进程的失效 `relay.pid`。

### 四种 Harness 接入细节

| 工具 | 接入文件 | 机制与特性 |
| --- | --- | --- |
| **DeepSeek Harness (`dsh`)** | `~/.dsh/profiles/<profile>/spatialpet-hook.mjs`<br>`~/.dsh/profiles/<profile>/cordis.patch.yml` | 零依赖纯 ESM Cordis 插件，监听 `agent/status`、`agent/error`、`session/event`、`tools/result` 与非阻塞 `user-questions/request`；内建 `done`/`error` 后 3000ms 防 `idle` 冲刷保护窗口，网络失败静默不阻塞宿主。 |
| **Claude Code** | `~/.claude/settings.json` | 注入指向 `bin/hook-forward.mjs --tool claude-code` 的 `hooks` 项，涵盖 `SessionStart`、`UserPromptSubmit`、`PreToolUse`、`PostToolUse`、`PostToolUseFailure`、`PermissionRequest`、`Notification`、`Elicitation`、`ElicitationResult`、`SubagentStart`、`SubagentStop`、`PreCompact`、`PostCompact`、`Stop`、`StopFailure`、`SessionEnd`。 |
| **OpenAI Codex** | `~/.codex/hooks.json` | 注入指向 `bin/hook-forward.mjs --tool codex` 的 `hooks` 项，支持新版 `hooks.json` `hook_event_name` 事件并自动过滤 `WindowsApps/OpenAI.Codex` / `ambient-suggestions` 等内部后台会话；同时兼容旧版 `notify` JSON。 |
| **Google Antigravity** | `~/.gemini/config/hooks.json` | App、CLI 与 IDE 共用独立的 `spatialpet-relay` 分组。工具 ID 为 `antigravity`，别名为 `agy` 和 `google-antigravity`。 |

单独接入可执行 `node ./bin/spatialpet-relay.mjs setup --tool antigravity`。使用旧版服务时，更新后重新执行 `service install` 以加载新适配器。通过 Antigravity CLI 的 `/hooks` 检查分组。环境变量 `ANTIGRAVITY_HOME` 指向替代 `~/.gemini` 的根目录。

[Antigravity 生命周期 Hook](https://antigravity.google/docs/hooks) 使用 `hookEventName`。会话开始为 `idle`，模型调用前后为 `thinking`，调用工具时为 `working`，调用 `ask_question` 时为 `waiting`。工具成功后恢复思考，失败时显示 `error`。停止时，取消回到空闲，后台任务未结束时保持工作，正常结束为 `done`。转发器只发送状态所需的元数据，省略提示词、工具参数、结果和错误原文。

HTTP API 使用 HTTP/1.1。Node.js 24.9 及以上会让尝试升级到 h2c 的客户端继续使用 HTTP/1.1。头显接入时选用与头显同一局域网的电脑 IP（模拟器使用 `ws://10.0.2.2:8765/ws`）。

## HTTP

| 方法和路径 | 用途 |
| --- | --- |
| `POST /api/status` | 接收标准状态，返回 `ok: true` 和 `status` 并广播更新。状态对象包含 `tool`、`state`、`detail`、`event`、`sessionId` 和 `updatedAt`。 |
| `POST /api/hooks/:adapter` | 接收原生 Hook。已识别的事件返回同样的状态响应，未识别的原生事件返回 `{ "ok": true, "ignored": true }`。 |
| `GET /api/status` | 返回 `ok`、按工具索引的 `tools`、连接列表 `clients` 和按接收顺序排列的 `recentEvents`。 |
| `GET /api/health` | 返回 `ok`、`uptimeMs` 和 `wsClients`。 |
| `GET /debug` | 打开调试台。 |
| `GET /debug/protocol.js` | 获取调试台使用的协议模块，包含 `HARNESS_STATES`、`INTERACTION_STATES`、`STATES` 和 `STATE_GROUPS`。 |

| 状态分组 | 标准状态 |
| --- | --- |
| 基础 Harness 6 态 | `idle`、`thinking`、`working`、`waiting`、`done`、`error` |
| 交互拓展 3 态 | `held`、`happy`、`sleepy` |

状态会先去除首尾空白再转为小写，例如 `" Done "` → `"done"`、`"HELD"` → `"held"`。标准状态仅接受表中的九态。空状态、非字符串、未定义状态或空工具返回 HTTP 400。

`detail`、`event`、`sessionId` 是可选字符串，默认空字符串。`timestamp` 是可选的 Unix 毫秒时间戳，须为 JavaScript 安全整数，对应响应的 `updatedAt`，省略时使用服务接收时间。

工具 ID 先去除首尾空白并转为小写，再将连续的空白、下划线和连字符归并为一个连字符，最后去掉首尾连字符。`deepseek` 和 `deepseek-harness` 归为 `dsh`，`openai-codex` 和 `codex-cli` 归为 `codex`，`claude` 和 `claudecode` 归为 `claude-code`。其他非空工具 ID 可以直接使用。

```sh
curl -X POST http://localhost:8765/api/status \
  -H 'Content-Type: application/json' \
  -d '{"tool":"dsh","state":"working","detail":"Running tests","event":"tool-call","sessionId":"desktop-1","timestamp":1733490000000}'
```

### 原生 Hook 接入示例

原生 Hook 以 URL 中的适配器为准，原始事件里的 `tool` 不再覆盖来源。推送和快照均使用 `tool` 标识 Harness，分别为 `dsh`、`codex`、`claude-code`、`antigravity`。每个角色只应用自己绑定工具的状态。自定义工具请通过 `POST /api/status` 指定 `tool`。

```sh
# Claude Code Hook，PreToolUse → working
curl -X POST http://localhost:8765/api/hooks/claude-code \
  -H 'Content-Type: application/json' \
  -d '{"hook_event_name":"PreToolUse","tool_name":"Bash","session_id":"claude-1"}'

# Codex hooks.json，PreToolUse → working；旧版 notify agent-turn-complete → done
curl -X POST http://localhost:8765/api/hooks/codex \
  -H 'Content-Type: application/json' \
  -d '{"hook_event_name":"PreToolUse","tool_name":"shell","session_id":"codex-1"}'

# DeepSeek Harness，Cordis turn/end → done / error / idle
curl -X POST http://localhost:8765/api/hooks/dsh \
  -H 'Content-Type: application/json' \
  -d '{"event":"turn/end","reason":{"kind":"completed"},"sessionId":"dsh-1"}'
```

Claude Code 读取 `hook_event_name` 或 `event`，将生命周期事件映射到基础 Harness 六态。Codex 依次检查 `hook_event_name`、`type`、`event`、`status`、`state`。dsh 兼容原生 Cordis 事件（`turn/start`、`step/start`、`tool/call`、`tools/pre-execute`、`tool/result`、`tools/result`、`approval/asked`、`approval/request`、`user-questions/request`、`approval/decided`、`agent/error`、`turn/end`、`agent/status`）与标准九态。Codex 和 dsh 的 `state` 字段支持全部九个标准状态，无效值返回 HTTP 400。

## WebSocket

连接示例为 `ws://<局域网IP>:8765/ws?client=pico-spatialpet&tools=dsh,codex`。省略 `tools` 时订阅全部工具，显式传入空值时订阅空列表。服务先发 `snapshot`，后续每条 `state_update` 只更新一个工具。

```jsonl
{"type":"snapshot","tools":{"dsh":{"tool":"dsh","state":"idle","detail":"","event":"","sessionId":"","updatedAt":1733490000000}}}
{"type":"state_update","tool":"codex","state":"working","detail":"Running tests","event":"tool-call","sessionId":"","updatedAt":1733490001000}
```

客户端连接后可以发送注册信息。`GET /api/status` 的每个连接包含 `clientId`、`connectedAt`、`subscribedTools`、`pets` 和 `registered`，其中 `subscribedTools: null` 表示订阅全部工具，`registered` 表示已收到有效注册。`client=debug` 的连接还会收到 `clients_update` 及当前完整连接列表，调试页据此显示已注册的客户端。

```json
{"type":"register","clientId":"pico-spatialpet","pets":[{"petId":"deepseek","tool":"dsh"}]}
```

支持原生 WebSocket ping/pong 帧。发送 `{"type":"ping","timestamp":1733490001000}` 也会收到带相同时间戳的 JSON `pong`。

## 调试台

打开 `http://localhost:8765/debug` 查看 WebSocket 连接、客户端数量和桌宠工具绑定。每张工具卡都按「基础 Harness 状态」和「交互拓展状态」提供九个发送按钮，也可附带 Detail 或模拟原生 Hook。用「新增自定义 Tool」添加其他工具，底部事件流会显示实时推送，可随时清空。
