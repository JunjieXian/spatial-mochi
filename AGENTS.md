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

## SpatialPet Project Notes

### Repository Layout

- `./spatial-app/` contains the Kotlin/Gradle Android project, app sources, tests, and Gradle wrapper. Keep the machine-specific Android SDK settings in `spatial-app/local.properties`.
- `./relay-server/` is reserved for the V3 relay between the desktop harness and SpatialPet on the headset.
- `./docs/` and `./AssetsRef/` hold the product documentation and reference assets. Local captures stay in `./captures/`.
- PICO CLI manages `.agents/`, `.pico-env.json`, and the platform guidance at the repository root.

### Current State
- **App**: `SpatialPet` (Kotlin + Jetpack Compose + PICO Spatial SDK BOM `6.3.4`) loads the Deepseek toon GLB and supports taps and pinch-drag in Shared Space.
- **Default Space Mode**: **Shared Space Volumetric** (`DefaultWindowContainer` + `Form.Volumetric`, `materialbackground = 0`, `volumebasepanel = 1`, `captionbar = 1` auto-hide, no Full Space `Stage`). Gradle synchronizes the container size and unit from `spatial-app/editor-scene/UserSettings/EditorContainerSettings.json` at build time and uses `app/src/main/assets/scenes/editor-container-size.properties` inside `spatial-app` as its last valid snapshot for builds without usable Editor settings. The Editor stores `volumeSize` in dp at 1250 dp per meter. Gradle converts the values to meters for `Meter` and writes integer dp for `DevicePoint` or `Dp`. SpatialPet uses the raw snapshot values at the same scale until the view reports measured bounds.
- **Package / Application ID**: `com.sprixel.spatialpet`.
- **Existing Assets**: `AssetsRef/` and `docs/prd.md` are preserved untouched.

### ECS Architecture

One pet root owns three independent components in `pet/components/`. Each runtime module reads its own component. `PetSceneGlue` owns the entity lifetime and connects events across the modules.

- `LocomotionComponent` exposes `moveSpeed` (0.24 m/s), `gravity` (4.2 m/s²), and `gravityEnabled` (true). `LocomotionSystem` handles movement targets, bounded drag, gravity, and shortest-arc yaw. `SpatialViewBounds.kt` measures the intersection of the view and window, using a 1 mm floor clearance and a conservative yaw envelope.
- `AgentStateComponent` exposes `configPath` (`pets/deepseek.json`) and `initialState` (`IDLE`). `AgentStateSystem` loads and normalizes the GLB, selects clips, and returns timed `HAPPY` reactions to the latest remote base state after 1.8 seconds. An uninterrupted remote `DONE` plays `Wave` for 3.0 seconds and returns to `IDLE`. Profiles under `spatial-app/app/src/main/assets/pets/` declare the GLB path, target height, default clip, and per-state clip mappings. Deepseek uses `models/deepseek_pet_toon.glb` at 0.10 m, with `Idle` as the fallback for blank mappings.
- `InteractionComponent` exposes `touchEnabled` and `grabEnabled` (both true). `InteractionHandler` owns hit registration, the rapid-tap window, grab lifetime, and conversion from view-local pixels to spatial meters.
- `HomePage` registers the ECS classes and uses separate `pointerInput` blocks for tap and drag. Taps request `HAPPY`. Grab switches to `HELD` and release restores the latest remote base state. Idle pets turn toward the latest viewpoint. `PetRetryCapsule` appears only after load failure.

### Key Files
- `spatial-app/app/src/main/AndroidManifest.xml`: Declares `LaunchActivity` and Shared Space Volumetric `WindowContainer` metadata (`style="2"`, `materialbackground="0"`, `volumebasepanel="1"`) with Gradle placeholders for the Editor-derived size and unit.
- `spatial-app/app/src/main/java/com/sprixel/spatialpet/platform/SpatialApplication.kt`: Application entry calling `launch(::mainApp)`.
- `spatial-app/app/src/main/java/com/sprixel/spatialpet/platform/LaunchActivity.kt`: Extends `SpatialLaunchActivity`.
- `spatial-app/app/src/main/java/com/sprixel/spatialpet/Main.kt`: Configures `DefaultWindowContainer` wrapped in `PicoTheme { HomePage() }`.
- `spatial-app/app/src/main/java/com/sprixel/spatialpet/content/HomePage.kt`: Registers and unregisters the three components and two systems, hosts the `SpatialView`, and renders the retry capsule.
- `spatial-app/gradle/libs.versions.toml` and `spatial-app/app/build.gradle.kts` declare the PICO Spatial BOM `6.3.4` (`spatial-core`, `spatial-ui-*`, `spatial-ui-sense`, `spatial-ui-tracking`), AGP `8.13.2`, Kotlin `2.1.20`, and `compileSdk`/`minSdk`/`targetSdk = 35`.

### SpatialUI-Only Rule (Mandatory)
- Build **all** 2D UI exclusively with SpatialUI (`com.pico.spatial.ui.design.*`) wrapped in `PicoTheme`, using `PicoTheme.colorScheme` and `PicoTheme.typography`.
- **Material / Material3 is forbidden**: do not import or add `androidx.compose.material`, `androidx.compose.material3`, `MaterialTheme`, or `Scaffold`.

### Spatial Editor Component Sync

Run from the repository root after applying the same session-local JDK 21 setup used for Gradle. Keep `--dry-run` to validate the Kotlin declarations and inspect Editor fields. Omit it when explicitly syncing definitions to the Editor project.

```powershell
foreach ($component in "LocomotionComponent", "AgentStateComponent", "InteractionComponent") {
    pico-cli editor sync component --component $component --app-root .\spatial-app --editor-project .\spatial-app\editor-scene --dry-run --format json
}
```

### Build, Test, Install, and Run (Windows PowerShell)

For quick local iteration after Spatial Editor exports, double-click `emulator-build-and-run.bat` at the repository root (or run `.\emulator-build-and-run.bat -NoPause`, optionally with `-WithTests` or `-Device <serial>`). It configures JDK 21 for the session, checks `editor-scene.bundle` and `EditorContainerSettings.json`, builds `assembleDebug`, and hot-installs/launches on an online PICO device or emulator.

From the repository root, set JDK 21 for the current PowerShell session and run Gradle from `spatial-app/`.

```powershell
$env:JAVA_HOME = "C:\Users\78158\AppData\Local\Programs\Android Studio\jbr"
$env:PATH = "$env:JAVA_HOME\bin;$env:PATH"
Push-Location .\spatial-app
try {
    .\gradlew.bat testDebugUnitTest assembleDebug
} finally {
    Pop-Location
}
```

The debug APK is `spatial-app/app/build/outputs/apk/debug/app-debug.apk` relative to the repository root. Run the following from that root when emulator validation is needed.

```powershell
pico-cli emulator start --avd Pico_Emulator_6_3 --version 6.3 --format json -y
pico-cli app install .\spatial-app\app\build\outputs\apk\debug\app-debug.apk --device emulator-5554
pico-cli app launch com.sprixel.spatialpet --activity .platform.LaunchActivity --device emulator-5554
pico-cli emulator stop --avd Pico_Emulator_6_3 --format json
```

### PICO CLI Project and Workspace Roots

Use `--project "D:\Projects\PicoOS6\SpatialPet\spatial-app" --workspace-root "D:\Projects\PicoOS6\SpatialPet"` for project configuration, detection, and diagnostics. PICO CLI reads the Android project from `--project` and manages the agent resources under `--workspace-root`. Use the same session-local JDK 21 setup as for Gradle.

```powershell
$spatialProject = "D:\Projects\PicoOS6\SpatialPet\spatial-app"
$spatialWorkspace = "D:\Projects\PicoOS6\SpatialPet"
pico-cli project configure --platform spatial --project $spatialProject --workspace-root $spatialWorkspace --agent-tool antigravity codex --yes --format json
pico-cli project detect --project $spatialProject --workspace-root $spatialWorkspace --format json
pico-cli doctor --project $spatialProject --workspace-root $spatialWorkspace --agent-tool antigravity codex --platform spatial --format json
```
