# SpatialPet Relay Server

桌面端开发工具通过 HTTP 上报状态，PICO 上的 SpatialPet 通过 WebSocket 接收状态。服务使用 Node.js 24 的原生 HTTP 模块和 `ws`，状态、连接和最近 100 条状态更新保存在内存中。

## 启动

在本目录安装依赖、启动服务并运行测试。

```sh
npm install
npm start
npm test
```

服务默认监听 `0.0.0.0:8765`，可通过 `HOST` 和 `PORT` 环境变量覆盖。启动时会输出当前可用的 WebSocket 和调试页地址。头显接入时选用与头显同一局域网的电脑 IP。服务支持跨域请求，供可信本地网络调试。

HTTP API 使用 HTTP/1.1。Node.js 24.9 及以上会让尝试升级到 h2c 的客户端继续使用 HTTP/1.1。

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

把工具生成的 JSON 原样 POST 到对应适配器。Claude Code 可在 Hook 命令中将传入的标准输入通过 `--data-binary @-` 转发。Codex CLI notify 可由接收 JSON 参数的脚本 POST。dsh 可上报标准状态或生命周期事件。需要模拟自定义工具时，可在 JSON 中提供 `tool` 覆盖默认工具。

```sh
# Claude Code Hook，PreToolUse → working
curl -X POST http://localhost:8765/api/hooks/claude-code \
  -H 'Content-Type: application/json' \
  -d '{"hook_event_name":"PreToolUse","tool_name":"Bash","session_id":"claude-1"}'

# Codex CLI notify，agent-turn-complete → done
curl -X POST http://localhost:8765/api/hooks/codex \
  -H 'Content-Type: application/json' \
  -d '{"type":"agent-turn-complete","thread_id":"codex-1"}'

# DeepSeek Harness，turn-started → thinking
curl -X POST http://localhost:8765/api/hooks/dsh \
  -H 'Content-Type: application/json' \
  -d '{"event":"turn-started","sessionId":"dsh-1"}'
```

Claude Code 读取 `hook_event_name` 或 `event`，将生命周期事件映射到基础 Harness 六态，例如 `Stop` 和 `SubagentStop` 都映射到 `done`。Codex 依次检查 `type`、`event`、`status`、`state`。dsh 依次检查 `state`、`status`、`event`、`type`。Codex 和 dsh 的 `state` 字段支持全部九个标准状态，无效值返回 HTTP 400。两者也可通过 `status` 上报标准状态或已知生命周期事件。如果没有识别到任何状态或事件，提供无效的 `status` 会返回 HTTP 400。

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
