# USB Class-Aware Probes (Milestone 3) Implementation Plan

> **Historical implementation plan:** current copy clarifies that raw endpoint transfers can send OUT payloads and CDC performs DTR/RTS control-line setup.

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task.

**Goal:** Extend the read-only USB Host Descriptor Engine with explicit, permission-gated Serial/CDC monitoring, HID input monitoring, read-only Mass Storage inquiry/capacity probes, and a manual human-approved raw endpoint workbench.

**Architecture:** Keep pure protocol/routing logic in `:feature:usb` for JVM tests; add a thin Android `UsbProbeEngine` that opens an already user-authorized `UsbDevice`, claims one interface, performs bounded read-only operations with timeouts, and releases it. The existing USB screen gains per-device permission request and probe actions plus a raw-transfer dialog with an explicit confirmation gate. No automation, no writes to storage media, no background transfers.

**Tech Stack:** Kotlin 2.5.0, Android USB host APIs, Compose BOM 2026.06.01, JUnit 4.

**Spec:** `/home/razwerkz/Downloads/re_probe_8_opencode_handoff_plan.md` (Milestone 3).

## Global Constraints

- `compileSdk = 37`, `targetSdk = 37`, `minSdk = 31`; fixed 8-mode order; PASSIVE_ONLY default.
- USB permission must be granted through `UsbManager.requestPermission`; never open a device without it.
- CDC and HID probes are read-only (no bulk/OUT data except CDC DTR control line setup). Mass Storage is read-only: INQUIRY + READ CAPACITY only; no READ/WRITE block data.
- Raw endpoint transfers are manual, one at a time, with an explicit confirmation checkbox and 2s timeout; no agent can invoke them.
- Claim exactly one interface at a time; always release/close in `finally`; detach updates the screen.
- Run blocking USB work on `Dispatchers.IO`; never on the Compose main thread.
- If no USB host device is attached, the existing no-device state remains valid; hardware acceptance is limited by available OTG hardware.

## Review Focus

- Permission bypass: no probe/transfer button enabled without `hasPermission`.
- Endpoint selection must match CDC data (class 0x0A), HID (0x03), MSC (0x08), and direction/type correctly.
- MSC CBW/CSW length and little-endian fields; no writes; capacity math.
- Raw hex input validation and confirmation; timeout paths; resources released on errors.
- UI cannot crash when descriptors are malformed, device detaches mid-probe, or transfer times out.

---

### Task 1: Pure class routing, Bulk-Only Transport, and raw transfer validation

**Files:**
- Create: `feature/usb/src/main/kotlin/com/redline/reprobe8/usb/UsbClassRouter.kt`
- Create: `feature/usb/src/main/kotlin/com/redline/reprobe8/usb/MassStorageProtocol.kt`
- Create: `feature/usb/src/main/kotlin/com/redline/reprobe8/usb/RawTransfer.kt`
- Test: `feature/usb/src/test/kotlin/com/redline/reprobe8/usb/UsbClassRouterTest.kt`
- Test: `feature/usb/src/test/kotlin/com/redline/reprobe8/usb/MassStorageProtocolTest.kt`
- Test: `feature/usb/src/test/kotlin/com/redline/reprobe8/usb/RawTransferTest.kt`

**Interfaces:**
- Produces:
  - `object UsbClassRouter` with `fun findCdcDataInterface(device: UsbDeviceDescriptor): UsbInterfaceDescriptor?`, `fun findHidInterface(device): UsbInterfaceDescriptor?`, `fun findMassStorageInterface(device): UsbInterfaceDescriptor?`, `fun bulkEndpoints(interfaceDescriptor): Pair<UsbEndpointDescriptor?, UsbEndpointDescriptor?>`, `fun interruptInEndpoint(interfaceDescriptor): UsbEndpointDescriptor?`
  - `object MassStorageProtocol` with `fun buildInquiryCbw(tag: Int, lun: Int = 0): ByteArray`, `fun buildReadCapacityCbw(tag: Int, lun: Int = 0): ByteArray`, `fun parseCsw(bytes: ByteArray): MscCsw`, `fun parseInquiry(data: ByteArray): MscInquiry`, `fun parseReadCapacity(data: ByteArray): MscCapacity`
  - `data class MscCsw(val signature: Int, val tag: Int, val residue: Int, val status: Int)`
  - `data class MscInquiry(val vendor: String, val product: String, val revision: String)`
  - `data class MscCapacity(val lastLba: Long, val blockSize: Long) { val capacityBytes: Long }`
  - `object RawTransfer` with `fun parseHexPayload(text: String): Result<ByteArray>`, `fun isSupportedEndpoint(endpoint: UsbEndpointDescriptor): Boolean`, `fun describeTransfer(endpoint, payload): String`
- BOT constants: CBW signature `0x43425355`, CSW signature `0x53425355`; CBW 31 bytes; INQUIRY CDB 6 bytes (`12 00 00 00 24 00`), READ CAPACITY(10) CDB 10 bytes (`25 00 00 00 00 00 00 00 00 00`); CSW 13 bytes little-endian; capacity = `(lastLba + 1) * blockSize`.

- [ ] **Step 1: Write failing tests** for interface selection (CDC 0x0A data, HID 0x03, MSC 0x08, bulk IN/OUT, interrupt IN), CBW byte layout and signatures, CSW parse (status/residue/tag), INQUIRY text parse, capacity math, hex parsing (spaces/`0x`/odd nibble/empty), supported endpoint types (bulk/interrupt only).
- [ ] **Step 2: RED** `./gradlew :feature:usb:testDebugUnitTest`.
- [ ] **Step 3: Implement** pure code with `ByteArray`/`ByteBuffer` little-endian, Locale.US formatting; no Android imports.
- [ ] **Step 4: GREEN** same command.
- [ ] **Step 5: Commit** `feat(usb): add class routing and mass storage protocol helpers`.

---

### Task 2: Permission-gated probe engine + USB screen actions

**Files:**
- Create: `feature/usb/src/main/kotlin/com/redline/reprobe8/usb/UsbProbeEngine.kt`
- Modify: `feature/usb/src/main/kotlin/com/redline/reprobe8/usb/UsbScreen.kt`
- Test: compile/tests; hardware-limited smoke in Task 3.

**Interfaces:**
- Produces `class UsbProbeEngine(context: Context)` with suspend functions:
  - `suspend fun monitorCdc(device: UsbDevice, timeoutMs: Int = 2_000): ProbeResult`
  - `suspend fun monitorHid(device: UsbDevice, timeoutMs: Int = 2_000): ProbeResult`
  - `suspend fun inquireMassStorage(device: UsbDevice, timeoutMs: Int = 2_000): ProbeResult`
  - `sealed interface ProbeResult { data class Success(val title: String, val lines: List<String>); data class Failure(val message: String) }`
- UI: each permitted device shows `CDC MONITOR`, `HID MONITOR`, `MSC INQUIRY`, `RAW ENDPOINT` actions as applicable; output dialog with monospace lines; permission button when denied; `REQUEST USB ACCESS` uses `UsbManager.requestPermission` with a mutable explicit PendingIntent and refreshes on the permission broadcast.
- CDC: find class-0x0A interface, claim, set DTR/RTS via control transfer, bulk read one buffer (up to 64 bytes), release. No bulk OUT payload.
- HID: find class-0x03 interface, claim, read one interrupt IN report, release.
- MSC: find class-0x08 interface, claim, send CBW + INQUIRY, read data + CSW, send CBW + READ CAPACITY, read data + CSW, release; never send a data-block read/write.
- All blocking calls on IO; catch/return failure; close connection in `finally`.

- [ ] **Step 1: Update pure tests only if new pure seams appear; compile RED for missing engine/UI.**
- [ ] **Step 2: Run `./gradlew :feature:usb:testDebugUnitTest :app:assembleDebug` and confirm RED/compile errors.**
- [ ] **Step 3: Implement engine + UI.**
- [ ] **Step 4: GREEN/assemble** command above.
- [ ] **Step 5: Device smoke** with no OTG device: screen unchanged, permission/probe buttons absent, no crash; commit `feat(usb): add permission-gated class-aware probes`.

---

### Task 3: Manual raw endpoint workbench

**Files:**
- Modify: `feature/usb/src/main/kotlin/com/redline/reprobe8/usb/UsbProbeEngine.kt`
- Modify: `feature/usb/src/main/kotlin/com/redline/reprobe8/usb/UsbScreen.kt`
- Test: `feature/usb/src/test/kotlin/com/redline/reprobe8/usb/RawTransferTest.kt` (extend from Task 1 if needed).

**Interfaces:**
- Engine adds `suspend fun rawTransfer(device: UsbDevice, endpointAddress: Int, directionIn: Boolean, payload: ByteArray, timeoutMs: Int = 2_000): ProbeResult`.
- UI adds `RAW ENDPOINT` dialog: permission must be granted; select an interface/endpoint from the descriptor tree; direction inferred from address; hex input for OUT; receive length for IN; explicit `I understand this is a manual USB transfer` checkbox; execute button disabled until confirmed. No automatic invocation.
- Bulk/interrupt only; claim/select interface, transfer with 2s timeout, release.
- Result dialog shows endpoint address, direction, bytes transferred, response hex.

- [ ] **Step 1: Add/extend failing tests for hex validation, endpoint support, and confirmation gating UI state (pure helper for `canRunRaw` if extracted).**
- [ ] **Step 2: RED.**
- [ ] **Step 3: Implement transfer + dialog.**
- [ ] **Step 4: GREEN + assemble.**
- [ ] **Step 5: Device smoke (no device available: USB screen still stable; raw action only appears for permitted devices). Commit `feat(usb): add manual raw endpoint workbench`.**

---

## Verification
- Full suite: `./gradlew :core:diagnostics:test :core:plugin-api:test :core:llm:testDebugUnitTest :core:agent:test :feature:inference:testDebugUnitTest :feature:self-diag:testDebugUnitTest :feature:usb:testDebugUnitTest :feature:hacking:testDebugUnitTest :app:testDebugUnitTest :app:assembleDebug`
- USB screen remains stable with no OTG device; with an authorized OTG device, permission → class probe → result dialog works and no storage writes occur. Hardware acceptance is contingent on a USB OTG device being available.
