# USB Host Descriptor Engine (Milestone 2) Implementation Plan

> **Historical implementation plan:** USB mode later gained permission-gated CDC/HID/MSC probes and a manual raw endpoint workbench.

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Turn the USB mode from a STUB into an ACTIVE, read-only USB Host Descriptor Engine that monitors OTG attach/detach and renders device → configuration → interface → endpoint trees with offline VID/PID/class lookup.

**Architecture:** A new `:feature:usb` Android library owns pure lookup/formatting code, an Android `UsbHostCollector` that maps `UsbManager`/`UsbDevice` descriptors into immutable snapshot models, and a Compose screen. `UsbPlugin` implements `:core:plugin-api`'s `ProbePlugin`; the app shell replaces the USB stub with this plugin while preserving the fixed 8-mode registry and PASSIVE_ONLY safety floor.

**Tech Stack:** Kotlin 2.5.0, AGP 9.5.3 / Gradle 9.9.4, Jetpack Compose (BOM 2026.06.01), Android USB host APIs, JUnit 4.

**Spec:** `/home/razwerkz/Downloads/re_probe_8_opencode_handoff_plan.md` (Section 3: Milestone 2 — USB Host Descriptor Engine).

## Global Constraints

- `applicationId = "com.redline.reprobe8"`, `compileSdk = 37`, `targetSdk = 37`, `minSdk = 31`.
- USB host hardware is optional: manifest already declares `android.hardware.usb.host` with `required="false"`; never block installation or launch when absent.
- Read-only/passive: enumerate descriptors only. Do not open devices, claim interfaces, send control transfers, or mutate device state in Milestone 2.
- No orientation locks, no `resizableActivity="false"`; the shell remains 2x4 folded / 4x2 unfolded via `WindowWidthSizeClass`.
- Dark Redline theme: charcoal `#0E0F12`, steel `#181A20`, crimson `#D9232E`; monospace telemetry labels.
- The 8-mode order is fixed: USB, Network, Bluetooth, Camera, Self-Diag, Hacking, RE, Inference.
- Keep the build green after every task.

## Review Focus

- USB attach/detach BroadcastReceiver registration flags and unregister lifecycle; a hotplug while the screen is open must refresh without leaking the receiver.
- Malformed/partial descriptors: `UsbDevice.getConfiguration`/`UsbInterface.getEndpoint` throwing or returning empty must degrade to a readable tree, not crash the screen.
- Unknown VID/PID and class codes must still render stable hex labels instead of empty text.
- No USB host feature and no attached device must show explicit empty/unavailable states rather than a blank screen.
- Permission state (`UsbManager.hasPermission`) must be shown as a distinct badge; no accidental request/open flow in M2.

---

### Task 1: `:feature:usb` module + offline USB lookup

**Files:**
- Modify: `settings.gradle.kts`
- Create: `feature/usb/build.gradle.kts`
- Create: `feature/usb/src/main/kotlin/com/redline/reprobe8/usb/UsbIds.kt`
- Test: `feature/usb/src/test/kotlin/com/redline/reprobe8/usb/UsbIdsTest.kt`

**Interfaces:**
- Produces:
  - `object UsbIds`
  - `fun vendorName(vendorId: Int): String?`
  - `fun productName(vendorId: Int, productId: Int): String?`
  - `fun displayName(vendorId: Int, productId: Int): String` — product name, else vendor name, else `"USB device"`
  - `fun formatVidPid(vendorId: Int, productId: Int): String` — `"VID_0403&PID_6001"` uppercase hex
  - `fun className(classCode: Int): String` — standard USB class names, unknown as `"CLASS 0xXX"`
  - `fun endpointDirection(address: Int): String` — `"IN"` when bit 7 of address is set, else `"OUT"`
  - `fun endpointType(attributes: Int): String` — CONTROL / ISOCHRONOUS / BULK / INTERRUPT from low 2 bits
- Consumes: nothing.

- [ ] **Step 1: Write the failing tests**

`UsbIdsTest.kt` must assert at least:
- FTDI `0x0403/0x6001` → vendor `"FTDI"`, product `"FT232R USB UART"`, display name includes FTDI.
- Arduino `0x2341/0x0043` → `"Arduino Uno"`.
- Unknown `0xFFFF/0x0001` → `displayName == "USB device"`, `formatVidPid == "VID_FFFF&PID_0001"`.
- class codes 0x00, 0x01, 0x02, 0x03, 0x08, 0x09, 0xE0, 0xFF map to their standard labels; `0x99` → `"CLASS 0x99"`.
- endpoint addresses 0x81 → IN, 0x02 → OUT; attributes 0x02 → BULK, 0x03 → INTERRUPT, 0x01 → ISOCHRONOUS, 0x00 → CONTROL.

- [ ] **Step 2: Run the tests and confirm RED**

Run: `./gradlew :feature:usb:testDebugUnitTest`
Expected: FAIL (module/code missing).

- [ ] **Step 3: Create the module and implement `UsbIds`**

Create an Android library module with namespace `com.redline.reprobe8.usb`, compileSdk 37, minSdk 31, `testOptions.unitTests.isReturnDefaultValues = true`, JUnit test dependency. Add `include(":feature:usb")` to settings. Implement a curated offline Kotlin database (vendors: Google, Samsung, FTDI, Silicon Labs, Arduino, STMicroelectronics, Espressif, WCH, Prolific, Apple, Logitech, Realtek, Raspberry Pi, Nordic, pid.codes; products: FT232R, CP210x, CH340, Arduino Uno, ST-Link, ESP32-S2/S3 CDC, plus a few common vendor products) with the signatures above.

- [ ] **Step 4: Run the tests and confirm GREEN**

Run: `./gradlew :feature:usb:testDebugUnitTest`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add settings.gradle.kts feature/usb
git commit -m "feat(usb): add feature module and offline USB id lookup"
```

---

### Task 2: Descriptor snapshot models, tree formatting, and report snapshot

**Files:**
- Create: `feature/usb/src/main/kotlin/com/redline/reprobe8/usb/UsbDescriptorModels.kt`
- Test: `feature/usb/src/test/kotlin/com/redline/reprobe8/usb/UsbDescriptorModelsTest.kt`

**Interfaces:**
- Consumes: `UsbIds` from Task 1.
- Produces:
  - `data class UsbEndpointDescriptor(address: Int, direction: String, type: String, maxPacketSize: Int, interval: Int)`
  - `data class UsbInterfaceDescriptor(id: Int, alternateSetting: Int, classCode: Int, subClass: Int, protocol: Int, className: String, endpoints: List<UsbEndpointDescriptor>)`
  - `data class UsbConfigurationDescriptor(id: Int, interfaces: List<UsbInterfaceDescriptor>)`
  - `data class UsbDeviceDescriptor(deviceId: Int, vendorId: Int, productId: Int, vendorName: String?, productName: String?, manufacturerName: String?, serialNumber: String?, version: String?, deviceClassName: String, permissionsGranted: Boolean, configurations: List<UsbConfigurationDescriptor>)` with `val displayName: String`
  - `data class UsbHostSnapshot(hostSupported: Boolean, devices: List<UsbDeviceDescriptor>, collectedAtEpochMs: Long)`
  - `fun formatUsbDeviceTree(device: UsbDeviceDescriptor): String` — stable, line-oriented tree with device, configuration, interface class, and endpoint direction/type/address lines
- Consumes/uses no Android types so it is JVM-testable.

- [ ] **Step 1: Write the failing tests**

`UsbDescriptorModelsTest.kt` must assert:
- A sample FTDI device with one config/one interface (class 0xFF vendor-specific)/two endpoints (0x81 interrupt IN, 0x02 bulk OUT) formats lines containing `VID_0403&PID_6001`, `FT232R USB UART`, `IF 0`, `CLASS 0xFF`, `EP 0x81 IN INTERRUPT`, `EP 0x02 OUT BULK`.
- `displayName` prefers product name, then manufacturer name, then `"USB device"`.
- `permissionsGranted=false` yields an `ACCESS DENIED` tree line, true yields `ACCESS GRANTED`.
- Empty configurations/interfaces still produce a valid device line and no `IF` lines.

- [ ] **Step 2: Run tests and confirm RED**

Run: `./gradlew :feature:usb:testDebugUnitTest`
Expected: FAIL because the models/formatter are missing.

- [ ] **Step 3: Implement the models and formatter**

Use the exact signatures above. Keep `formatUsbDeviceTree` deterministic (no timestamps) and use `UsbIds.formatVidPid`, product/vendor names, and endpoint helpers. Endpoint line format: `EP 0x81 IN INTERRUPT max=64 interval=10`.

- [ ] **Step 4: Run tests and confirm GREEN**

Run: `./gradlew :feature:usb:testDebugUnitTest`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add feature/usb
git commit -m "feat(usb): model and format USB descriptor trees"
```

---

### Task 3: Android USB collector, Compose screen, plugin, and ACTIVE registry wiring

**Files:**
- Create: `feature/usb/src/main/kotlin/com/redline/reprobe8/usb/UsbHostCollector.kt`
- Create: `feature/usb/src/main/kotlin/com/redline/reprobe8/usb/UsbScreen.kt`
- Create: `feature/usb/src/main/kotlin/com/redline/reprobe8/usb/UsbPlugin.kt`
- Modify: `feature/usb/build.gradle.kts`
- Modify: `settings.gradle.kts` (only if not already done in Task 1)
- Modify: `app/build.gradle.kts`
- Modify: `app/src/main/kotlin/com/redline/reprobe8/AppPlugins.kt`
- Modify: `app/src/main/kotlin/com/redline/reprobe8/MainActivity.kt`
- Modify: `app/src/test/kotlin/com/redline/reprobe8/AppShellContractTest.kt`
- Test: `feature/usb/src/test/kotlin/com/redline/reprobe8/usb/UsbHostMappingTest.kt` if a pure mapping seam is added; otherwise rely on Task 1/2 tests and app tests.

**Interfaces:**
- Consumes: `ProbePlugin`, `ProbeMode.USB`, `PluginStatus.ACTIVE`, `UsbHostSnapshot`, `UsbDeviceDescriptor`, `formatUsbDeviceTree`.
- Produces:
  - `class UsbHostCollector(context: Context) { fun collect(): UsbHostSnapshot }`
  - `@Composable fun UsbScreen(modifier: Modifier = Modifier)`
  - `class UsbPlugin : ProbePlugin` with `mode = ProbeMode.USB`, `status = ACTIVE`, summary naming the Host Descriptor Engine, `requiredPermissions = emptyList()`, Content → `UsbScreen`.
- App `defaultPlugins` adds `usbPlugin: ProbePlugin` and uses it in the first slot; active modes become USB, Self-Diag, Inference; stubs become Network, Bluetooth, Camera, Hacking, RE.

**Android collector details:**
- `UsbManager` from `Context.USB_SERVICE`; `packageManager.hasSystemFeature(PackageManager.FEATURE_USB_HOST)` for host support.
- Map every `UsbManager.deviceList` device read-only; wrap manufacturer/product/serial and each configuration/interface/endpoint in `runCatching` with safe fallbacks.
- Use `UsbDevice.configurationCount`/`getConfiguration`, `UsbConfiguration.interfaceCount`/`getInterface`, `UsbInterface.endpointCount`/`getEndpoint`.
- `permissionsGranted = usbManager.hasPermission(device)` for display only; do not request/open/claim.

**Screen details:**
- Dark Redline theme, `safeDrawingPadding`, scrollable column.
- Header `USB HOST DESCRIPTOR ENGINE`, `REFRESH` button, OTG support badge, and `PASSIVE ONLY / READ-ONLY` note.
- Empty state: `No USB device attached. Connect an OTG device or adapter.`
- Device card: display/vendor names, `VID_xxxx&PID_xxxx`, device class, permission badge, expandable descriptor tree via `formatUsbDeviceTree`.
- Register a `BroadcastReceiver` for `UsbManager.ACTION_USB_DEVICE_ATTACHED` and `ACTION_USB_DEVICE_DETACHED` with `ContextCompat.registerReceiver(..., RECEIVER_EXPORTED)`; refresh on each event and unregister in `onDispose`. Guard unregister with `runCatching`.
- Collector run on `Dispatchers.IO`; guard collection with `runCatching` and show a readable error state instead of crashing.

- [ ] **Step 1: Update app contract tests first**

In `AppShellContractTest`, pass a real `UsbPlugin()` to `defaultPlugins`, assert the active list is `[USB, SELF_DIAG, INFERENCE]`, and the STUB list is `[NETWORK, BLUETOOTH, CAMERA, HACKING, RE]`. Add an assertion that `UsbPlugin.summary` is non-blank and status is ACTIVE.
- [ ] **Step 2: Run app tests and confirm RED**

Run: `./gradlew :app:testDebugUnitTest`
Expected: FAIL (UsbPlugin/defaultPlugins signature missing).

- [ ] **Step 3: Implement collector, screen, plugin, and wiring**

Implement the files above. Add `androidx.core:core-ktx` to the feature module for `ContextCompat`, plus Compose dependencies already used by sibling features. Add the app dependency and plugin argument.
- [ ] **Step 4: Run app + feature tests and assemble**

Run: `./gradlew :feature:usb:testDebugUnitTest :app:testDebugUnitTest :app:assembleDebug`
Expected: PASS.
- [ ] **Step 5: Install and device-smoke-test**

Run:
```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell am start -n com.redline.reprobe8/.MainActivity
```
Open USB from the shell; verify it is ACTIVE, shows the OTG/no-device state without crashing, and returns home with Back. (If an OTG USB device is available, attach it and confirm the descriptor card/tree appears.)
- [ ] **Step 6: Commit**

```bash
git add feature/usb app settings.gradle.kts
git commit -m "feat(usb): host descriptor engine and active USB mode"
```

---

## Verification

- Full suite: `./gradlew :core:diagnostics:test :core:plugin-api:test :core:llm:testDebugUnitTest :feature:inference:testDebugUnitTest :feature:self-diag:testDebugUnitTest :feature:usb:testDebugUnitTest :app:testDebugUnitTest :app:assembleDebug`
- USB acceptance: USB card is ACTIVE; USB screen shows host-supported state, empty state when no device, refresh works, Back returns home; if an OTG device is attached, VID/PID and descriptor tree render with no permission prompt/open activity.
- Review focus items are covered by tests or explicit empty/fallback states.
