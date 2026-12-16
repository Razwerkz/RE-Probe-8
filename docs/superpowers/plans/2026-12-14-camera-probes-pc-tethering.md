# Camera Probes & PC Tethering (Milestone 5) Implementation Plan

> **Historical implementation plan:** superseded by later camera changes. NIR/UVC and PWM/LED modes were removed, PCB Loupe was renamed VIEWFINDER, and Wi-Fi AR now uses ARCore auto-pins plus torch intensity controls.

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task.

**Goal:** Turn Camera mode ACTIVE with a CameraX-based PCB loupe, OCR/barcode capture, NV low-light boost, NIR/UVC detector, and PWM/LED luminance viewer; add a loopback-only PC tethering HTTP bridge reachable from a workstation via `adb forward`.

**Architecture:** `:core:tether` is a pure Kotlin/JVM loopback HTTP server (health + Self-Diag snapshot) with unit tests. `:feature:camera` is an Android library using CameraX (Preview + ImageAnalysis), ML Kit bundled text/barcode recognition, and pure JVM-testable luminance/PWM/tuning helpers. The app wires CameraPlugin ACTIVE, hosts the tether server lifecycle, and exposes start/stop plus instructions in Settings.

**Tech Stack:** Kotlin 2.5.0, CameraX 1.6.2 (core/camera2/lifecycle/view), ML Kit text-recognition 16.0.1 + barcode-scanning 17.3.0, Compose BOM 2026.06.01, JUnit 4, raw loopback sockets.

**Spec:** `/home/razwerkz/Downloads/re_probe_8_opencode_handoff_plan.md` (Milestone 5).

## Global Constraints

- `compileSdk = 37`, `targetSdk = 37`, `minSdk = 31`; fixed 8-mode order.
- CAMERA runtime permission requested in UI; no camera binding without permission.
- All camera analysis is read-only; no capture files are written in M5; ML Kit processing is on-device/offline.
- NV low-light boost uses max exposure compensation + torch; reset on toggle off.
- PC tether binds 127.0.0.1 only (reachable via PC-side `adb forward`); no LAN exposure, no auth tokens required on loopback; endpoints limited to `/health` and `/snapshot`.
- No destructive tests against any PC; device tests use loopback, local discovery, and camera preview only.
- Build green after every task.

## Review Focus

- Camera permission/binding lifecycle: provider future, lifecycle unbind, analyzer close, recognizer close, rebind on mode/lens change.
- Luminance/PWM math with rowStride/pixelStride padding; safe empty/partial buffers; waveform cap.
- OCR/barcode ImageProxy close discipline (ML Kit async completion), rotation input, frame throttling; no leaked images.
- Exposure compensation range safety (empty range, clamp) and torch state reset.
- UVC/external camera availability check; clear failure text, no crash when absent.
- TetherServer: bind lifecycle/restart, Socket timeouts, malformed requests, GET-only, header completion, thread shutdown, loopback-only bind, JSON snapshot provider errors.
- App registry exactness: active modes USB, Network, Bluetooth, Camera, Self-Diag, Hacking, Inference; only RE stub.

---

### Task 1: `:core:tether` loopback HTTP server + tests

**Files:**
- Modify: `settings.gradle.kts`
- Create: `core/tether/build.gradle.kts`
- Create: `core/tether/src/main/kotlin/com/redline/reprobe8/tether/TetherServer.kt`
- Test: `core/tether/src/test/kotlin/com/redline/reprobe8/tether/TetherServerTest.kt`

**Interfaces:**
- Produces: `class TetherServer(private val port: Int = 8090, private val snapshotProvider: () -> String)` with `val isRunning: Boolean`, `val boundPort: Int`, `fun start(): Boolean`, `fun stop()`. Endpoints: `GET /health` -> 200 `{"status":"ok","service":"reprobe8-tether"}`, `GET /snapshot` -> 200 compact snapshot JSON (provider error -> 500 JSON), unknown path -> 404, non-GET -> 405.
- Binds only `127.0.0.1`; accepts loopback connections; sets client socket timeout; daemon accept thread; stop closes listener and joins briefly.

- [ ] Write failing tests using port 0: health 200 JSON, snapshot returns provider output, provider throw -> 500 JSON, unknown 404, POST 405, stop closes listener. RED -> implement -> GREEN -> commit `feat(tether): add loopback PC tethering HTTP server`.

---

### Task 2: `:feature:camera` module (pure helpers + CameraX/ML Kit screen + plugin)

**Files:**
- Modify: `settings.gradle.kts`, `gradle/libs.versions.toml`
- Create: `feature/camera/build.gradle.kts`
- Create: `feature/camera/src/main/kotlin/com/redline/reprobe8/camera/CameraModels.kt`
- Create: `feature/camera/src/main/kotlin/com/redline/reprobe8/camera/CameraScreen.kt`
- Create: `feature/camera/src/main/kotlin/com/redline/reprobe8/camera/CameraPlugin.kt`
- Test: `feature/camera/src/test/kotlin/com/redline/reprobe8/camera/CameraModelsTest.kt`

**Interfaces:**
- Produces:
  - `enum class CameraMode(val label: String, val description: String)` order `PCB_LOUPE`, `OCR_BARCODE`, `LOW_LIGHT`, `NIR_UVC`, `PWM_VIEWER`.
  - `enum class CameraLens(val label: String) { BACK, FRONT, EXTERNAL }`.
  - `data class LuminanceStats(val average: Double, val peak: Double)`.
  - `object LuminanceAnalyzer { fun analyzeYPlane(data: ByteArray, width: Int, height: Int, rowStride: Int, pixelStride: Int = 1, sampleStep: Int = 4): LuminanceStats }`.
  - `class PwmTrace(capacity: Int = 120) { fun add(sample: Double); fun samples(): List<Double>; fun normalizedPoints(): List<Float> }`.
  - `object CameraTuning { fun exposureIndexForBoost(range: IntRange?, boost: Boolean): Int? }`.
  - `@Composable fun CameraScreen(modifier: Modifier = Modifier)`.
  - `class CameraPlugin : ProbePlugin` ACTIVE, CAMERA permission, summary mentions loupe/OCR/barcode/low-light/NIR/UVC/PWM.
- UI: runtime CAMERA permission; CameraX Preview + ImageAnalysis bound to lifecycle; mode chips; lens chips REAR/FRONT/UVC-EXTERNAL with availability; PCB loupe zoom slider + torch; OCR/barcode overlay results via ML Kit with ImageProxy closed on task completion; NV low-light boost toggle applying max exposure + torch and resetting on off; NIR/UVC view showing live luminance stats, external camera availability, and external preview when selected; PWM view drawing luminance trace on Canvas; explicit error text on bind failure. `UVC / EXTERNAL` unavailable shows clear message.
- Pure tests: rowStride/pixelStride luminance average/peak, empty buffers; PwmTrace capacity/order/normalization/clamp; exposure boost range handling.

- [ ] Tests RED `:feature:camera:testDebugUnitTest` -> implement -> GREEN + app assemble -> commit `feat(camera): add camera probe module`.

---

### Task 3: App wiring (Camera ACTIVE, Settings PC Tethering) + device acceptance

**Files:**
- Modify: `app/build.gradle.kts`, `app/src/main/kotlin/com/redline/reprobe8/AppPlugins.kt`, `MainActivity.kt`, `app/src/main/kotlin/com/redline/reprobe8/ui/SettingsSheet.kt`, `app/src/test/kotlin/com/redline/reprobe8/AppShellContractTest.kt`.

- Update `defaultPlugins` with `cameraPlugin`; active becomes `[USB, NETWORK, BLUETOOTH, CAMERA, SELF_DIAG, HACKING, INFERENCE]`; stubs `[RE]`; tests updated first (RED).
- App hosts `TetherServer(8090)` with snapshot provider = compact Self-Diag ProbeReport (HostTelemetryCollector + buildSelfDiagReport); stops on dispose; SettingsSheet shows PC Tethering status, START/STOP, and `adb forward tcp:8090 tcp:8090` / curl instructions.
- Full suite + assembleDebug; install on Pixel. Acceptance (non-destructive): Camera permission dialog granted; Camera screen binds preview without crash, mode chips switch (PCB loupe zoom/torch, low-light toggle, OCR/barcode screen no crash, PWM trace updates, NIR stats update; UVC external shows availability/message). Start PC tethering in Settings; on host run `adb forward tcp:8090 tcp:8090`, `curl http://127.0.0.1:8090/health` -> ok JSON, `/snapshot` -> compact ProbeReport JSON; stop and confirm connection refused; remove adb forward.
- Commit.

## Verification
Full suite including `:core:tether:test`, `:feature:camera:testDebugUnitTest`, `:app:testDebugUnitTest`, `:app:assembleDebug`.
