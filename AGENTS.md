<!-- pico-cli:plugin-context:pico-spatial-agentic-tools:start -->
## Plugin Context

### Spatial Accessibility Runtime Fast Path

For gameplay or a business goal, load the `spatial-accessibility` Skill directly.
Reject requests requiring real-time reactions before code, device queries or dispatch.
Unknown scenes fail closed. A supplied source-proven static initial state uses one goal
call without an extra setup query; cosmetic NPC movement alone does not reject the task.

For a clear single action, when project instructions already declare the CLI entry, device,
package, target and action arguments, use this fast path:
- execute exactly one declared `interact act` command, one `interact route` command for a
  Contract-declared cross-surface target, or one `interact batch` command for multiple
  ordered actions;
- do not read additional plugin context, invoke a Skill, inspect source, query first, call
  `--help`, or repeat a performed mutation;
- use `--action <string-key>` and `--arguments '<json-object>'`; never use `--args`,
  `--key`, or put JSON after `--action`;
- append `--refresh never --compact --format json` for local transform actions;
- return dispatch results separately from application goal completion; `performed` is not
  completion evidence.

Exact single-action shape:

```bash
pico-cli interact act --device <serial> --package <package> \
  --semantic-id <semantic-id> --action <string-key> \
  --arguments '<json-object>' --refresh never --compact --format json
```

Exact cross-surface shape:

```bash
pico-cli interact route --device <serial> --project <app-project> \
  --component <contract-id> --action <string-key> \
  --arguments '<json-object>' --compact --format json
```

For development, authoring, audit, unknown targets or arguments, ambiguity, or runtime failure, read `./PICO-SPATIAL-AGENTIC-TOOLS.AGENTS.md` for the full PICO Spatial plugin guidance.
<!-- pico-cli:plugin-context:pico-spatial-agentic-tools:end -->

## Spatial Mochi Project Guide

### Overview & Identity

- **Application Name**: `Spatial Mochi` (`app_name` in `res/values/strings.xml` and `res/values-zh/strings.xml`)
- **Gradle Root / Module**: `spatial-app` / `:app`
- **Package / Application ID**: `com.sprixel.spatialpet` (kept stable for package and protocol compatibility)
- **Space Mode**: **Shared Space Volumetric** (`DefaultWindowContainer` + `Form.Volumetric`, `style="2"`, `materialbackground="0"`, `volumebasepanel="1"`, `captionbar="1"` auto-hide, no Full Space `Stage`).

### Repository Layout

- `./spatial-app/`: Android/Kotlin/SpatialUI client project (`app/`), Gradle build logic (`buildSrc/`), Spatial Editor scene project (`editor-scene/`), and Gradle wrapper. Machine-specific Android SDK configuration belongs in `spatial-app/local.properties` (git-ignored).
- `./relay-server/`: Standalone Node.js 24 (`ESM`) desktop relay service, Harness integration adapters (`dsh`, `claude-code`, `codex`), UDP LAN discovery responder, CLI (`bin/spatialpet-relay.mjs`), web debug console (`debug/`), and Node test suite (`test/`).
- `./docs/`: Bilingual documentation (`docs/README.zh-CN.md`) and visual/logo assets (`docs/images/`).
- `./scripts/` and `./emulator-build-and-run.bat`: Windows helper scripts for building, installing, and launching the debug APK onto a connected PICO device or emulator.
- Root `.agents/`, `.pico-env.json`, and `PICO-SPATIAL-AGENTIC-TOOLS.AGENTS.md` are managed by `pico-cli` (git-ignored).

---

### Technology Stack

#### 1. Android Client (`spatial-app/`)
- **Toolchain**: AGP `8.13.2`, Kotlin `2.1.20` (with Compose compiler plugin), `compileSdk`/`minSdk`/`targetSdk = 35`, ABI filter `arm64-v8a`, Java 11 bytecode target (Gradle requires JDK 21 to run).
- **PICO Spatial SDK**: BOM `6.3.4` (`spatial-core`, `spatial-ui-platform`, `spatial-ui-foundation`, `spatial-ui-design`, `spatial-ui-sense`, `spatial-ui-tracking`).
- **Networking & Testing**: `okhttp` `4.12.0`, `junit` `4.13.2`, `org.json:json`.
- **Editor-to-Gradle Sync**:
  - `spatial-app/buildSrc/src/main/java/com/sprixel/gradle/EditorVolumeSize.java` and `spatial-app/app/build.gradle.kts` synchronize `editor-scene/Build/editor-scene.bundle` to `app/src/main/assets/scenes/editor-scene.bundle` before builds when present.
  - Container size and unit are read from `editor-scene/UserSettings/EditorContainerSettings.json` (converted at `1250 dp` per meter for `Meter`, or integer dp for `DevicePoint`/`Dp`) and persisted to `app/src/main/assets/scenes/editor-container-size.properties` as a fallback snapshot, injected into `AndroidManifest.xml` placeholders (`${editorVolumeDefaultSize}`, `${editorVolumeDefaultSizeUnit}`).
- **3D Launcher Icon**: Split 3-layer icon (`icon_3d_layer_0..2.png`, `icon_3d_sdf_0..2.png`, `res/values/drawables_3d.xml`) plus `res/mipmap-xxxhdpi/ic_spatial_launcher.png` fallback referenced in `AndroidManifest.xml`.

#### 2. Desktop Relay Server (`relay-server/`)
- **Runtime**: Node.js `>= 24` (`"type": "module"`), `ws` (`^8.18.0`), native `http` and `dgram` modules, built-in `node --test` runner.
- **Services**:
  - HTTP + WebSocket server (default port `8765`, `/api/status`, `/api/hooks/:adapter`, `/api/health`, `/ws`, `/debug`).
  - UDP LAN discovery responder (default port `8766`, `spatialpet_discover` -> `spatialpet_relay`).
  - Harness integrations in `integrations/` and `bin/hook-forward.mjs` for DeepSeek Harness (`dsh`), Claude Code (`claude-code`), and OpenAI Codex (`codex`).

---

### Architecture Overview

#### 1. ECS Pet Runtime (`spatial-app/app/src/main/java/com/sprixel/spatialpet/pet/`)
- **Components (`pet/components/`)**:
  - `LocomotionComponent`: `moveSpeed` (`0.24f` m/s), `gravity` (`4.2f` m/s²), `gravityEnabled` (`true`).
  - `AgentStateComponent`: `configPath` (`"pets/deepseek.json"`), `initialState` (`"IDLE"`), `harnessTool` (`""`).
  - `InteractionComponent`: `touchEnabled` (`true`), `grabEnabled` (`true`).
- **Scene Orchestration (`pet/scene/`)**:
  - `PetSceneGlue` loads `asset://scenes/editor-scene.bundle` (`Default` scene), binds the pet entity and head-mounted status bubble panel, owns ECS/system lifetime, and bridges interaction events, settings updates, and relay status updates.
  - `SpatialViewBounds` computes the bounded floor/container movement envelope from view and window bounds.
- **State Machine & Animation (`pet/state/`, `pet/config/`)**:
  - `PetState` defines 6 Harness lifecycle states (`idle`, `thinking`, `working`, `waiting`, `done`, `error`) and 3 interaction states (`held`, `happy`, `sleepy`), with transient durations (`done` and `happy` default to `3.0f` seconds).
  - `PetAnimationStateMachine` and `AgentStateSystem` handle GLB loading/normalization, NLA clip selection and crossfading, transient state fallback to the latest remote base state, and idle-to-sleepy transitions.
  - `PetProfileCatalog` / `PetProfileConfig` read pet definitions from `app/src/main/assets/pets/*.json` (GLB path, `targetHeightMeters`, `defaultAnimation`, `defaultHarnessTool`, and per-state clip mappings).
- **Locomotion & Interaction (`pet/locomotion/`, `pet/interaction/`)**:
  - `LocomotionSystem` handles movement targets, bounded dragging, gravity, and shortest-arc yaw (idle pets turn toward the user's viewpoint).
  - `InteractionHandler` handles hit registration, rapid taps (`HAPPY`), pinch-grab (`HELD`), release fallback, and pixel-to-meter conversion.

#### 2. Relay Sync & LAN Discovery (`pet/network/`)
- `RelayWebSocketClient`, `PetRelaySyncBridge`, and `RelayProtocol` maintain the WebSocket connection, send `register` payloads, and map incoming tool `snapshot`/`state_update` events to `PetState`.
- `RelayLanDiscovery` discovers desktop relays via UDP broadcast (`8766`), `/24` `/api/health` subnet probes, and emulator loopback (`10.0.2.2`).
- `RelayConfig` loads defaults from `app/src/main/assets/relay_config.json`; `RelayAddressParser` validates host/IP/WebSocket URLs; `HarnessToolOption` defines supported Harness identifiers.

#### 3. UI & Settings (`content/`, `ui/`, `settings/`)
- `Main.kt` configures `DefaultWindowContainer` inside `PicoTheme { HomePage() }`.
- `HomePage.kt` registers/unregisters ECS components and systems, hosts `SpatialView`, and coordinates `PetFloatingControls` (`PetControlBar` + `ToolbarFocusController`), `PetHeadBubble`, and `SettingsSheet`.
- `SettingsSheet` / `SettingsSections` provide tabs for Pet selection & Harness binding, Relay Connection & LAN scan, Display Language (`zh`/`en`), and About (`app_name`, version, GitHub repo link).
- `AppSettingsRepository` (`SharedPreferencesKeyValueStore`) persists `AppSettings` (`selectedPetConfigPath`, `selectedHarnessTool`, `petHarnessTools`, `relayServerUrl`, `relayEnabled`, `language`), paired with `AppLanguage` and `AppLocaleProvider`.

---

### Development Rules & Conventions

1. **SpatialUI-Only Rule (Mandatory)**:
   - Build **all** 2D UI exclusively with SpatialUI (`com.pico.spatial.ui.design.*`) wrapped in `PicoTheme`, using `PicoTheme.colorScheme` and `PicoTheme.typography`.
   - **Material / Material3 is forbidden**: never import or add `androidx.compose.material`, `androidx.compose.material3`, `MaterialTheme`, or `Scaffold`.
2. **ECS & Spatial Editor Compatibility**:
   - Keep `LocomotionComponent`, `AgentStateComponent`, and `InteractionComponent` annotated with `@JsonType` and implement `clone()` when adding or modifying fields.
   - Validate Editor-exposed component changes from the repository root with:
     ```bash
     pico-cli editor sync component --component <ComponentName> --app-root ./spatial-app --editor-project ./spatial-app/editor-scene --dry-run --format json
     ```
3. **Identifier & Wire Protocol Stability**:
   - Preserve `applicationId` (`com.sprixel.spatialpet`) and relay wire identifiers (`pico-spatialpet`, `spatialpet-relay`, `spatialpet_discover`, `spatialpet_relay`) across `spatial-app` and `relay-server` unless intentionally migrating both sides and their tests together.
4. **Localization & Resources**:
   - Keep `spatial-app/app/src/main/res/values/strings.xml` and `spatial-app/app/src/main/res/values-zh/strings.xml` synchronized for all user-facing strings.
   - Keep `spatial-app/app/src/main/AndroidManifest.xml` icon metadata (`@mipmap/ic_spatial_launcher`, `@array/icon_3d_list`, `@array/icon_sdf_list`) and `res/values/drawables_3d.xml` consistent when updating launcher artwork.
5. **Launcher Entry Points**:
   - `spatial-app/app/src/main/java/com/sprixel/spatialpet/platform/SpatialApplication.kt` (`launch(::mainApp)`) and `LaunchActivity.kt` (`SpatialLaunchActivity`) are the entry points declared in `AndroidManifest.xml`.

---

### Build, Test, and CLI Commands

Run all commands relative to the repository root after cloning/forking. Ensure **JDK 21** is active (`JAVA_HOME`/`PATH`), **Android SDK Platform 35** is configured in `spatial-app/local.properties`, and **Node.js 24+** is installed for `relay-server`.

#### Android Client (`spatial-app/`)
```sh
# From ./spatial-app (use .\gradlew.bat on Windows)
./gradlew testDebugUnitTest assembleDebug
```
Debug APK output: `spatial-app/app/build/outputs/apk/debug/app-debug.apk`.

#### Relay Server (`relay-server/`)
```sh
# From ./relay-server
npm install
npm test
```

#### PICO CLI Workspace Setup (from repository root)
```sh
pico-cli project configure --platform spatial --project ./spatial-app --workspace-root . --yes --format json
pico-cli project detect --project ./spatial-app --workspace-root . --format json
pico-cli doctor --project ./spatial-app --workspace-root . --platform spatial --format json
```
