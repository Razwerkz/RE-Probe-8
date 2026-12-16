# Network & Bluetooth Probes (Milestone 4) Implementation Plan

> **Historical implementation plan:** all eight modes are now ACTIVE; live throttle countdown and permission metadata were later cleaned up.

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task.

**Goal:** Turn Network and Bluetooth modes into ACTIVE, manual, permission-gated probe modules: local TCP/HTTP/TLS/mDNS/SSDP inspection and BLE scanning with a 4-per-30s throttle plus a read-only GATT explorer.

**Architecture:** Each feature is an Android library with pure JVM-testable helpers (parsers, target/SSDP handling, scan throttle, UUID/property labels) plus a thin Android probe engine and a Compose screen. Plugins implement `ProbePlugin`; the app shell swaps the Network and Bluetooth stubs for active plugins. All actions are user-initiated, permission-gated, and time-bounded.

**Tech Stack:** Kotlin 2.5.0, OkHttp (HTTP/TLS), Android NsdManager/BluetoothLeScanner/BluetoothGatt, Compose BOM 2026.06.01, JUnit 4.

**Spec:** `/home/razwerkz/Downloads/re_probe_8_opencode_handoff_plan.md` (Milestone 4).

## Global Constraints

- `compileSdk = 37`, `targetSdk = 37`, `minSdk = 31`; fixed 8-mode order.
- Manual, one-shot probes only; no background/automatic scans; no destructive actions against any PC or network.
- Network actions gated on `ACCESS_LOCAL_NETWORK` (runtime request via Activity Result); BLE actions gated on `BLUETOOTH_SCAN`/`BLUETOOTH_CONNECT`/`ACCESS_FINE_LOCATION`.
- BLE scanner must enforce a 4-starts-per-30s throttle guard using a monotonic clock; denied scans show remaining wait.
- GATT explorer is read-only: discover services/characteristics/descriptors; no writes or notifications.
- Network probes use short timeouts (2–5 s); SSDP/mDNS bounded discovery windows; no port hopping/brute force.
- No raw socket payloads or destructive traffic; device testing targets phone localhost and passive local discovery only.

## Review Focus

- Permission gating in UI and engine; missing permission returns clean failure, never crashes.
- Throttle correctness at the 4/30s boundary and cooldown reset; UI cannot bypass it.
- SSDP/TLS parsing robustness; malformed packets; timeout/cancellation cleanup of sockets, NsdManager, BLE scanner and GATT callbacks.
- BLE scan lifecycle (stopScan, callback cleanup, Bluetooth off, no adapter) and GATT disconnect/close on all paths.
- HTTP/TLS probe uses OkHttp timeouts and reports cert subject/issuer/expiry; no cleartext to non-loopback hosts.
- App registry exactness: active modes become USB, Network, Bluetooth, Self-Diag, Hacking, Inference; stubs Camera, RE.

---

### Task 1: `:feature:network` module (pure helpers, engine, screen, plugin)

**Files:**
- Modify: `settings.gradle.kts`
- Create: `feature/network/build.gradle.kts`
- Create: `feature/network/src/main/kotlin/com/redline/reprobe8/network/NetworkModels.kt`
- Create: `feature/network/src/main/kotlin/com/redline/reprobe8/network/NetworkProbeEngine.kt`
- Create: `feature/network/src/main/kotlin/com/redline/reprobe8/network/NetworkScreen.kt`
- Create: `feature/network/src/main/kotlin/com/redline/reprobe8/network/NetworkPlugin.kt`
- Test: `feature/network/src/test/kotlin/com/redline/reprobe8/network/NetworkModelsTest.kt`

**Interfaces:**
- Produces:
  - `data class HostPort(val host: String, val port: Int)` and `object NetworkTargetParser { fun parseHostPort(text: String, defaultPort: Int = 80): Result<HostPort> }`
  - `data class SsdpResponse(val statusLine: String, val headers: Map<String, String>)` and `object SsdpParser { fun parse(packet: String): SsdpResponse? }`
  - `data class ProbeOutput(val title: String, val lines: List<String>)` (or equivalent)
  - `class NetworkProbeEngine(context: Context)` with suspend `probeTcp(host, port, timeoutMs=2000)`, `probeHttpTls(url, timeoutMs=4000)`, `discoverMdns(timeoutMs=3000)`, `discoverSsdp(timeoutMs=3000)` returning `Result`/typed output.
  - `class NetworkPlugin : ProbePlugin` ACTIVE, summary naming TCP/HTTP/TLS/mDNS/SSDP, requiredPermissions includes INTERNET + ACCESS_LOCAL_NETWORK + ACCESS_FINE_LOCATION? (use INTERNET, ACCESS_LOCAL_NETWORK), Content → `NetworkScreen`.
- UI: permission request for `ACCESS_LOCAL_NETWORK` via `rememberLauncherForActivityResult`; target host/port fields; buttons `TCP PROBE`, `HTTP/TLS PROBE`, `MDNS DISCOVERY`, `SSDP DISCOVERY`; status badge `MANUAL / READ-ONLY PROBES`; results dialog; failures readable.
- Pure tests: host:port parsing (IPv4/hostname, invalid port, default port), SSDP parse (valid/malformed, case-insensitive headers), URL Tls formatter if extracted.

- [ ] **Step 1: Write failing `NetworkModelsTest`; Step 2: RED `./gradlew :feature:network:testDebugUnitTest`; Step 3: implement module/engine/UI/plugin; Step 4: GREEN + `:app:assembleDebug`; Step 5: commit `feat(network): add network probe module`.**
- Engine specifics: TCP `Socket().connect(InetSocketAddress(host, port), timeout)`; HTTP/TLS OkHttp client with connect/read timeouts and `followRedirects(false)` or true? Use no redirects to stay scoped; report status, selected headers, TLS peer cert subject/issuer/notAfter via `Handshake.peerCertificates.firstOrNull() as? X509Certificate`; mDNS via `NsdManager.discoverServices(serviceType, PROTOCOL_DNS_SD, listener)` with `_services._dns-sd._udp` / timeout and `stopServiceDiscovery`; SSDP UDP `M-SEARCH * HTTP/1.1` to `239.255.255.250:1900` with `ST: ssdp:all`, `MAN: "ssdp:discover"`, `MX: 1`, receive until timeout, parse via `SsdpParser`, dedupe by USN/location. All cleanup in finally; engine fails cleanly without permission.

---

### Task 2: `:feature:bluetooth` module (throttle, GATT labels, engine, screen, plugin)

**Files:**
- Modify: `settings.gradle.kts`
- Create: `feature/bluetooth/build.gradle.kts`
- Create: `feature/bluetooth/src/main/kotlin/com/redline/reprobe8/bluetooth/BleModels.kt`
- Create: `feature/bluetooth/src/main/kotlin/com/redline/reprobe8/bluetooth/BleProbeEngine.kt`
- Create: `feature/bluetooth/src/main/kotlin/com/redline/reprobe8/bluetooth/BluetoothScreen.kt`
- Create: `feature/bluetooth/src/main/kotlin/com/redline/reprobe8/bluetooth/BluetoothPlugin.kt`
- Test: `feature/bluetooth/src/test/kotlin/com/redline/reprobe8/bluetooth/BleModelsTest.kt`

**Interfaces:**
- Produces:
  - `class BleScanThrottle(maxStarts: Int = 4, windowMs: Long = 30_000L) { fun tryAcquire(nowMs: Long): Boolean; fun retryAfterMs(nowMs: Long): Long; fun remainingStarts(nowMs: Long): Int }`
  - `object GattNames { fun serviceName(uuid: String): String; fun characteristicName(uuid: String): String; fun describeProperties(properties: Int): String }`
  - `data class BleScanDevice(val name: String?, val address: String, val rssi: Int, val serviceUuids: List<String>)`
  - `data class BleScanResult(val devices: List<BleScanDevice>, val elapsedMs: Long)`
  - `class BleProbeEngine(context: Context)` with suspend `scanBle(timeoutMs: Long = 5000L): BleScanOutcome`, suspend `exploreGatt(address: String, timeoutMs: Long = 6000L): BleGattOutcome` (or device lookup + operations), returning Success(list of lines) / Failure.
  - `class BluetoothPlugin : ProbePlugin` ACTIVE, summary naming BLE scanner + 4/30s guard + read-only GATT explorer, requiredPermissions SCAN/CONNECT/FINE_LOCATION, Content → `BluetoothScreen`.
- UI: permission request for `BLUETOOTH_SCAN`, `BLUETOOTH_CONNECT`, `ACCESS_FINE_LOCATION`; status badge; `SCAN BLE` button guarded by `BleScanThrottle` using `SystemClock.elapsedRealtime()`; displays scan list (name/address/RSSI/UUID count) with `EXPLORE GATT` per device; GATT output dialog listing services/characteristics/descriptors with names/properties; read-only notice; throttle remaining/cooldown text.
- Engine specifics: `BluetoothManager.adapter` null/disabled failure; `BluetoothLeScanner.startScan(null, ScanSettings, callback)` with timeout stopScan in finally; collect `ScanResult` into map keyed by address; GATT `device.connectGatt(context, false, callback, TRANSPORT_LE)` -> onConnectionStateChange connected -> `discoverServices()`; onServicesDiscovered collect `BluetoothGattService`/characteristics/descriptors; always `disconnect()`+`close()`; suspend via `suspendCancellableCoroutine` with `AtomicBoolean` guard and timeout; invoke callbacks on main thread? BLE APIs require callback handling; use Handler(Looper.getMainLooper()) where needed; no writes.
- Pure tests: throttle 4 allowed, 5th denied with retryAfter >0, allowed after 30s boundary, window slide; GATT names for standard UUIDs (0x1800 Generic Access, 0x180F Battery, 0x2A00 Device Name, unknown short/full UUID fallback); property description for READ/WRITE/NOTIFY/INDICATE bits.

---

### Task 3: App registry wiring + device acceptance

**Files:**
- Modify: `app/build.gradle.kts`
- Modify: `app/src/main/kotlin/com/redline/reprobe8/AppPlugins.kt`
- Modify: `app/src/main/kotlin/com/redline/reprobe8/MainActivity.kt`
- Modify: `app/src/test/kotlin/com/redline/reprobe8/AppShellContractTest.kt`

- Update `defaultPlugins` to take `networkPlugin` and `bluetoothPlugin`; active list becomes `[USB, NETWORK, BLUETOOTH, SELF_DIAG, HACKING, INFERENCE]`; stubs `[CAMERA, RE]`.
- AppSM test update; full suite + assembleDebug.
- Install on Pixel; grant runtime permissions as needed; verify:
  - Network screen visible, permission request works, TCP probe to `127.0.0.1:8080` (local LLM server) succeeds, HTTP/TLS probe to `http://127.0.0.1:8080/health` returns 200, SSDP/mDNS discovery bounded and non-crashing (short windows); no probes against the PC.
  - Bluetooth screen visible, permission request works; scan returns BLE devices or clean empty state; a second/5th scan within 30s hits throttle; GATT explore on a discovered device lists services or fails cleanly; no crash.
- Device test is non-destructive: only phone localhost, passive discovery, and standard BLE scan/GATT service discovery.

---

## Verification
- Full suite: `./gradlew :core:diagnostics:test :core:plugin-api:test :core:llm:testDebugUnitTest :core:agent:test :feature:inference:testDebugUnitTest :feature:self-diag:testDebugUnitTest :feature:usb:testDebugUnitTest :feature:hacking:testDebugUnitTest :feature:network:testDebugUnitTest :feature:bluetooth:testDebugUnitTest :app:testDebugUnitTest :app:assembleDebug`
