# SpatialPet Relay — AI Agent 安装与运维清单

本文档面向 **Claude Code / Codex / DeepSeek Harness (`dsh`)** 等自主编码 Agent。请严格按顺序执行以下检查与命令；所有安装/卸载操作均保持幂等，并在修改已有用户配置文件前自动创建 `.spatialpet.bak` 备份。

## 1. 安全边界（必须遵守）

1. **禁止修改 `spatial-app/` 代码**，除非用户明确要求调试头显端。
2. **禁止强杀用户的桌面端 Agent 进程**（例如 `DeepSeek Harness.exe`），也禁止读取或打印任何密钥文件（如 `~/.dsh/.credentials.yaml`）。
3. 如果用户只要求接入特定工具（如 `--tool dsh`），只传该 `--tool`；未指定时使用默认的 `--tool auto` 自动探测本机存在的目录。

## 2. 执行步骤

在仓库的 `relay-server/` 目录下执行：

### Step 1：前置检查

```sh
node -v
```

确认 Node.js 主版本 `>= 24`。若未安装或版本低于 24，停止并提示用户升级 Node.js 24.x。

### Step 2：安装依赖

```sh
npm install
```

### Step 3：预览并配置 Harness Hook/插件

先预览（不修改任何文件）：

```sh
node ./bin/spatialpet-relay.mjs setup --dry-run
```

确认目标工具无误后执行实际接入（按需附加 `--tool auto|dsh|claude-code|codex|all`）：

```sh
node ./bin/spatialpet-relay.mjs setup
```

### Step 4：后台启动 Relay 服务

```sh
node ./bin/spatialpet-relay.mjs start --daemon
```

> **Windows 常驻与隔离说明**：
> - 在 Windows 下由 AI Agent 子进程调用 `start --daemon` 时，CLI 会自动通过 WMI `Win32_Process.Create`（`ShowWindow = 0`）直接孵化 `node.exe` 并附带 `--log-file`，使其脱离父进程可能携带的 `JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE` Windows Job Object，不会在命令结束后被连带杀死；若 WMI 不可用则自动降级为 `detached spawn`。
> - 默认状态目录为 `~/.spatialpet-relay/`（含 `relay.pid` 与 `relay.log`），可通过 `SPATIALPET_RELAY_HOME` 环境变量覆盖以进行隔离测试或多实例运行；`start` / `stop` / `status` / `doctor` 会自动清理已失效的过期 `relay.pid`。

### Step 5：验证服务与接入状态

```sh
node ./bin/spatialpet-relay.mjs doctor --probe
node ./bin/spatialpet-relay.mjs status
```

确认所有 `doctor` 检查项均返回 `[OK]`，并从 `status` 输出中读取本机局域网 IPv4 地址。

## 3. 向用户汇报结果

完成上述步骤后，清晰向用户提供以下信息：

1. **已接入的工具列表**及备份文件位置（`*.spatialpet.bak`）。
2. **是否需要重启客户端**：
   - **DeepSeek Harness (`dsh`)**：虽然 profile `cordis.patch.yml` 启用了 HMR 监听，但如果桌面端未加载到新插入的本地插件或正在运行旧会话，建议用户重启一次 `DeepSeek Harness.exe` 以确保插件完全生效。
   - **Claude Code / Codex**：新建会话或下次触发 hook 时自动读取新配置。
3. **PICO 端连接地址**：
   - PICO 模拟器：`ws://10.0.2.2:8765/ws`
   - PICO 真机：`ws://<status 输出的局域网 IP>:8765/ws`
   - 本地调试页：`http://127.0.0.1:8765/debug`
4. **卸载命令**（方便用户随时还原）：
   ```sh
   node ./bin/spatialpet-relay.mjs uninstall
   node ./bin/spatialpet-relay.mjs stop
   ```
