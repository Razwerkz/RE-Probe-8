# Gemini Nano (AICore) Provider Implementation Plan

> **Historical implementation plan:** implementation may have advanced since this plan; treat current source and tests as authoritative.

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Add Gemini Nano on-device model support (ML Kit GenAI Direct Model Access) as the preferred Auto provider with llama.cpp/Qwen fallback, an explicit Settings provider selector, and provider-aware Inference and Hacking agent flows.

**Architecture:** `:core:llm` gains provider metadata, pure Auto/Nano/Local routing, a 4k context bucket, and an `AutoFallbackLlmClient`. New Android library `:core:nano` wraps ML Kit behind a fakeable `NanoBackend`, with pure request/response mapping, a `NanoModelManager` (stable/preview config probing, download state), and `NanoLlmClient : LlmClientApi`. `:app` persists provider mode, routes Inference/Hacking clients, and adds Settings status/download UI; Inference/Hacking show active provider/model and Hacking reads model/context/tool-calling metadata from the provider.

**Tech Stack:** Kotlin 2.5, AGP 9.5.3, Gradle 9.9.4, Compose, Coroutines/Flow, kotlinx.serialization, ML Kit `com.google.mlkit:genai-prompt:1.0.0` + `com.google.mlkit:genai-schema:1.0.0`, JUnit, MockWebServer/coroutines-test.

**Spec:** `/home/razwerkz/Projects/RE Probe 8/docs/superpowers/specs/2026-12-14-gemini-nano-provider-design.md`

## Global Constraints

- compileSdk = 37, targetSdk = 37, minSdk = 31; fixed 8-mode order unchanged; do not bump existing dependency versions except adding ML Kit GenAI 1.0.0.
- Default provider mode = `AUTO`: Gemini Nano when AVAILABLE else local llama.cpp; explicit `LOCAL_SERVER` and `GEMINI_NANO` override; explicit `GEMINI_NANO` never silently falls back.
- Auto Hacking uses Nano only when `FUNCTION_CALLING` is available; otherwise local llama.cpp/Qwen. Explicit Nano without tool calling blocks Hacking before any model request.
- All Hacking calls still pass through `EngagementSession.authorizeTool`; active tools keep single-use per-call approval; raw USB endpoint/RE teardown stay manual-only.
- Nano context is ~4,000 tokens total; respect runtime `getTokenLimit()`/`countTokens()`; input + maxOutputTokens must fit; use tighter tool result caps for <8192 context.
- ML Kit GenAI inference is foreground-only; handle `GenAiException` quota/background errors with clear messages; AICore owns model download files.
- Provider selector lives in Settings only; Inference model picker only picks active provider models and shows provider label/display name.
- Model config: single active Nano config; probe stable default first; if unavailable or lacking function calling while preview-fast is available with function calling, use preview-fast; no dual active Nano clients.
- Preserve existing llama.cpp HTTP client/base URL/tests and `ContextTrimmer` 8k/16k behavior.

## Review Focus

- Auto fallback must not mix partial Nano output with llama output: if Nano emits any event then fails, rethrow; cancellation must propagate without fallback.
- Nano tool history/schema fidelity: assistant tool calls and tool responses must round-trip with matching call ids/names and JSON argument types; unknown/malformed calls become tool text, never crashes or bypassed approvals.
- Token/context limits: input + output <= runtime token limit; oversized objectives/tool results trimmed without orphaning tool replies; insufficient remaining tokens gives clear error.
- Explicit provider fail-closed states: unavailable Nano, downloading Nano, and Nano without function calling must surface clear Settings-pointing errors/warnings and never silently run llama or tools.
- Provider switches and labels: Inference/Hacking display the active provider/model, switching provider resets Inference cleanly, and the local llama.cpp path still returns its 4 models and streams normally.

---

### Task 1: `:core:llm` Provider Metadata, Routing, 4k Context, Auto Fallback

**Files:**
- Modify: `core/llm/src/main/kotlin/com/redline/reprobe8/llm/LlmModels.kt`
- Modify: `core/llm/src/main/kotlin/com/redline/reprobe8/llm/ContextTrimmer.kt`
- Modify: `core/llm/src/main/kotlin/com/redline/reprobe8/llm/LlmClient.kt`
- Create: `core/llm/src/main/kotlin/com/redline/reprobe8/llm/LlmProviders.kt`
- Create: `core/llm/src/main/kotlin/com/redline/reprobe8/llm/AutoFallbackLlmClient.kt`
- Test: `core/llm/src/test/kotlin/com/redline/reprobe8/llm/LlmProvidersTest.kt`

**Interfaces:**
- Produces:
  - `const val GEMINI_NANO_MODEL_ID = "gemini-nano"`, `const val LOCAL_TOOL_MODEL_ID = "Qwen3.5-4B-IQ4_NL"`.
  - `enum class LlmProviderMode { AUTO, GEMINI_NANO, LOCAL_SERVER }` with `companion object { fun parseStored(raw: String?): LlmProviderMode }` defaulting to `AUTO`.
  - `enum class LlmProviderKind { GEMINI_NANO, LOCAL_SERVER }`.
  - `data class LlmProviderInfo(val id: String, val label: String, val activeModelId: String, val contextLimitTokens: Int, val toolCallingSupported: Boolean)`; `val LOCAL_LLM_PROVIDER_INFO`.
  - `data class ProviderSelection(val inference: LlmProviderKind, val hacking: LlmProviderKind)`; `fun selectProviders(mode: LlmProviderMode, nanoAvailable: Boolean, nanoToolCallingSupported: Boolean): ProviderSelection`.
  - `LlmClientApi.providerInfo: LlmProviderInfo` defaulting to `LOCAL_LLM_PROVIDER_INFO`.
  - `LlmModel.displayName: String? = null`; `ContextTrimmer.CONTEXT_4K = 4096`; `contextLimitFor(GEMINI_NANO_MODEL_ID) = 4096`; `LlmModel.contextLabel` returns `"4k"` for <=4096.
  - `class AutoFallbackLlmClient(primary: LlmClientApi, fallback: LlmClientApi, fallbackModelId: String = LOCAL_TOOL_MODEL_ID) : LlmClientApi`.

- [ ] **Step 1: Write failing tests in `LlmProvidersTest.kt`**

Cover:
- `LlmProviderMode.parseStored` handles each name and blank/unknown -> `AUTO`.
- `selectProviders`: AUTO with/without nanoAvailable and nanoToolCallingSupported (Inference uses Nano if available regardless of tools; Hacking uses Nano only if both true); GEMINI_NANO always Nano for both; LOCAL_SERVER always Local.
- `ContextTrimmer.contextLimitFor(GEMINI_NANO_MODEL_ID) == 4096`, `LlmModel(id=GEMINI_NANO_MODEL_ID, contextLimit=4096).contextLabel == "4k"`, Qwen/Gemma labels unchanged.
- `AutoFallbackLlmClient`:
  - primary throws `IOException("busy")` before any event -> fallback called with `request.copy(model = LOCAL_TOOL_MODEL_ID)`, emits fallback events, `providerInfo`/`fetchModels`/`checkHealth` delegate primary.
  - primary emits `ContentDelta("partial")` then throws -> error propagates and fallback request list stays empty.
  - primary throws `CancellationException` -> propagates, fallback not called.

- [ ] **Step 2: Run failing tests**

Run: `./gradlew :core:llm:testDebugUnitTest --tests "com.redline.reprobe8.llm.LlmProvidersTest"`
Expected: FAIL (unresolved provider types/AutoFallbackLlmClient).

- [ ] **Step 3: Implement provider types and routing in `LlmProviders.kt`, update models/trimmer/interface, implement `AutoFallbackLlmClient`**

`AutoFallbackLlmClient.streamChat` collects primary in a `flow { }`, tracks `emitted`; on non-cancellation exception with `!emitted`, collects `fallback.streamChat(request.copy(model = fallbackModelId))`; rethrows otherwise. `close()` stays no-op (interface default) because callers own underlying clients.

- [ ] **Step 4: Run tests to verify pass**

Run: `./gradlew :core:llm:testDebugUnitTest`
Expected: BUILD SUCCESSFUL; existing LlmClient tests still pass.

- [ ] **Step 5: Commit**

```bash
git add core/llm
git commit -m "feat(llm): add provider metadata routing and auto fallback client"
```

---

### Task 2: `:core:nano` Scaffold, Pure Types, Chat/Tool Mapper

**Files:**
- Modify: `gradle/libs.versions.toml`, `settings.gradle.kts`
- Create: `core/nano/build.gradle.kts`
- Create: `core/nano/src/main/kotlin/com/redline/reprobe8/nano/NanoTypes.kt`
- Create: `core/nano/src/main/kotlin/com/redline/reprobe8/nano/NanoChatMapper.kt`
- Test: `core/nano/src/test/kotlin/com/redline/reprobe8/nano/NanoChatMapperTest.kt`

**Interfaces:**
- Produces pure types:
  - `enum class NanoFeatureStatus { UNAVAILABLE, DOWNLOADABLE, DOWNLOADING, AVAILABLE }`
  - `enum class NanoReleaseStage { STABLE, PREVIEW }`, `enum class NanoPreference { FULL, FAST }`
  - `data class NanoModelConfig(val releaseStage: NanoReleaseStage = STABLE, val preference: NanoPreference = FULL)` with `STABLE_DEFAULT` and `PREVIEW_FAST`.
  - `data class NanoCapabilities(status, config, baseModelName: String? = null, tokenLimit: Int = 4096, functionCalling: Boolean = false, thinking: Boolean = false, error: String? = null)`
  - `sealed interface NanoDownloadEvent { Started(totalBytes); Progress(downloadedBytes, totalBytes); Completed; Failed(message) }`
  - `enum class NanoRole { USER, MODEL }`; `sealed interface NanoPart { Text(text); FunctionCall(id, name, argumentsJson); FunctionResponse(id, name, responseText) }`
  - `data class NanoContent(role, parts)`; `data class NanoToolDeclaration(name, description, parametersSchema: JsonObject)`
  - `data class NanoGenerateRequest(systemInstruction: String? = null, contents: List<NanoContent>, tools: List<NanoToolDeclaration> = emptyList(), maxOutputTokens: Int, enableThinking: Boolean = false)`
  - `data class NanoFunctionCall(id: String?, name: String, argumentsJson: String)`
  - `sealed interface NanoStreamEvent { ThoughtDelta(text); TextDelta(text); ToolCalls(calls: List<NanoFunctionCall>) }`
  - `class NanoException(val code: String? = null, val retryDelayMs: Long? = null, message: String) : Exception(message)`; `object NanoErrorCodes { const val BUSY = "BUSY"; const val BATTERY_QUOTA = "PER_APP_BATTERY_USE_QUOTA_EXCEEDED"; const val BACKGROUND_BLOCKED = "BACKGROUND_USE_BLOCKED" }`.
- Produces mapper: `object NanoChatMapper { fun toGenerateRequest(request: ChatRequest, enableThinking: Boolean = false): NanoGenerateRequest }`.

- [ ] **Step 1: Scaffold module and write failing tests**

`core/nano/build.gradle.kts`: Android library, namespace `com.redline.reprobe8.nano`, compileSdk 37, minSdk 31, Java 17, `testOptions { unitTests.isReturnDefaultValues = true }`; dependencies `implementation(project(":core:llm"))`, `implementation(libs.mlkit.genai.prompt)`, `implementation(libs.mlkit.genai.schema)`, `implementation(libs.kotlinx.serialization.json)`, `implementation(libs.kotlinx.coroutines.android)`, `testImplementation(libs.junit)`, `testImplementation(libs.kotlinx.coroutines.test)`. Add version `mlkitGenai = "1.0.0"` and catalog entries `mlkit-genai-prompt`, `mlkit-genai-schema`. Add `include(":core:nano")` to settings.

Tests in `NanoChatMapperTest`:
- system messages combine into `systemInstruction`; blank system omitted; user message -> USER TextPart.
- plain assistant content -> MODEL TextPart.
- assistant with `LlmToolCall`s -> MODEL content with `FunctionCall` parts preserving id/name/arguments JSON (blank arguments normalized `"{}"`? Keep as supplied; tests pin `"{}"` for empty).
- consecutive tool messages -> one USER content with `FunctionResponse` parts; names resolved from preceding assistant tool call by `toolCallId`; unknown/null id falls back to `"unknown_tool"`; response text preserved.
- tools map to `NanoToolDeclaration` with name/description/schema object; `enableThinking` argument forwards; `maxOutputTokens` forwards request.maxTokens.
- tool call history containing non-JSON/blank arguments does not crash mapper (keeps raw string).

- [ ] **Step 2: Run failing tests**

Run: `./gradlew :core:nano:testDebugUnitTest --tests "com.redline.reprobe8.nano.NanoChatMapperTest"`
Expected: FAIL (types/mapper missing).

- [ ] **Step 3: Implement types and `NanoChatMapper`**

Mapper scans assistant messages to build `callId -> functionName`; groups adjacent tool messages; `responseText = message.content`. Tool declarations pass `function.parameters` JsonObject directly.

- [ ] **Step 4: Run passing tests**

Run: `./gradlew :core:nano:testDebugUnitTest`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add gradle/libs.versions.toml settings.gradle.kts core/nano
git commit -m "feat(nano): add core nano module types and chat mapper"
```

---

### Task 3: Nano Backend Boundary and Model Manager

**Files:**
- Create: `core/nano/src/main/kotlin/com/redline/reprobe8/nano/NanoBackend.kt`
- Create: `core/nano/src/main/kotlin/com/redline/reprobe8/nano/NanoModelManager.kt`
- Test: `core/nano/src/test/kotlin/com/redline/reprobe8/nano/NanoModelManagerTest.kt`

**Interfaces:**
- Produces:
  - `interface NanoBackend { suspend fun probe(config: NanoModelConfig): NanoCapabilities; fun download(config: NanoModelConfig): Flow<NanoDownloadEvent>; suspend fun countTokens(config: NanoModelConfig, request: NanoGenerateRequest): Int; fun generate(config: NanoModelConfig, request: NanoGenerateRequest): Flow<NanoStreamEvent>; fun close() {} }`
  - `data class NanoModelState(capabilities: NanoCapabilities? = null, downloading: Boolean = false, downloadedBytes: Long? = null, totalBytes: Long? = null, error: String? = null)` with `status`, `isAvailable`, `activeConfig`, `toolCallingSupported`, `baseModelName`, `tokenLimit`.
  - `class NanoModelManager(backend: NanoBackend, stableConfig: NanoModelConfig = STABLE_DEFAULT, previewConfig: NanoModelConfig = PREVIEW_FAST)` with `val state: StateFlow<NanoModelState>`, `suspend fun refresh(): NanoModelState`, `suspend fun download(): NanoModelState`, `fun close()`.

- [ ] **Step 1: Write failing `NanoModelManagerTest` with a `FakeNanoBackend`**

Pin selection/download behavior:
- stable AVAILABLE + functionCalling true -> active stable; preview not probed.
- stable AVAILABLE + no functionCalling, preview AVAILABLE + functionCalling -> active preview.
- stable UNAVAILABLE, preview AVAILABLE -> active preview.
- stable UNAVAILABLE, preview UNAVAILABLE -> capabilities stable UNAVAILABLE, error/status preserved.
- stable DOWNLOADABLE -> active stable DOWNLOADABLE.
- stable UNAVAILABLE + preview DOWNLOADABLE -> active preview DOWNLOADABLE (download targets preview).
- download flow Started/Progress/Completed updates `downloading/downloadedBytes/totalBytes`, calls probe refresh after completion, clears downloading; Failed sets error and clears downloading.
- probe throwing yields UNAVAILABLE capabilities with error message rather than throwing.
- `close()` delegates to backend.

- [ ] **Step 2: Run failing tests**

Run: `./gradlew :core:nano:testDebugUnitTest --tests "com.redline.reprobe8.nano.NanoModelManagerTest"`
Expected: FAIL.

- [ ] **Step 3: Implement `NanoBackend` and `NanoModelManager`**

Use a `Mutex` to avoid overlapping refresh/download state updates. `refresh()` probes stable, probes preview only when stable not (AVAILABLE with functionCalling), applies selection rules above, updates `_state` (preserving error null on success). `download()` picks `capabilities.config`, sets `downloading = true`, collects backend events with `collectLatest`? Use plain collect; on Completed calls `refresh()`; on Failed sets `error` and `downloading=false`; returns final `_state.value`.

- [ ] **Step 4: Run passing tests**

Run: `./gradlew :core:nano:testDebugUnitTest`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add core/nano
git commit -m "feat(nano): add backend boundary and model manager"
```

---

### Task 4: `NanoLlmClient` Streaming, Token Cap, Errors

**Files:**
- Create: `core/nano/src/main/kotlin/com/redline/reprobe8/nano/NanoErrorMapper.kt`
- Create: `core/nano/src/main/kotlin/com/redline/reprobe8/nano/NanoLlmClient.kt`
- Test: `core/nano/src/test/kotlin/com/redline/reprobe8/nano/NanoLlmClientTest.kt`

**Interfaces:**
- Consumes: `NanoBackend`, `NanoModelManager`, `NanoChatMapper`, `NanoTypes`.
- Produces:
  - `object NanoErrorMapper { fun userMessage(error: Throwable): String }`.
  - `class NanoLlmClient(backend: NanoBackend, manager: NanoModelManager) : LlmClientApi` with `providerInfo.id = "gemini-nano"`, `label = "Gemini Nano (AICore)"`, `activeModelId = GEMINI_NANO_MODEL_ID`, runtime token limit/tool-calling capability from manager state.

- [ ] **Step 1: Write failing `NanoLlmClientTest`**

Cover:
- `providerInfo` reflects runtime capabilities (4096 default; 6000 when capabilities says 6000; toolCallingSupported true/false).
- `fetchModels()` returns single `LlmModel(id=GEMINI_NANO_MODEL_ID, displayName="Gemini Nano (AICore)")`; status LOADED when AVAILABLE else UNLOADED; calls manager refresh when capabilities null.
- `healthFlow` emits OFFLINE then ONLINE as manager state changes; `checkHealth` refreshes and maps AVAILABLE -> ONLINE, DOWNLOADABLE/UNAVAILABLE -> OFFLINE.
- `streamChat` maps backend `ThoughtDelta` -> `ReasoningDelta`, `TextDelta` -> `ContentDelta`, `ToolCalls` -> `ToolCallDelta` per call + `Completed(toolCalls=..., finishReason="tool_calls", truncated=false)`; no tool calls -> `finishReason="stop"`.
- Tool call mapping: preserves call id when non-null; synthesizes `call_0` when null; embeds argumentsJson as `LlmToolCall.function.arguments`; blank arguments -> `"{}"`.
- Tool request when `functionCalling=false`: throws `IOException` containing `"function calling"` and `"Settings"` before calling backend.
- Unavailable capabilities: throws `IOException` containing status and `"Settings"` before countTokens/generate.
- Token cap: capabilities tokenLimit 4096, request maxTokens 1024, backend countTokens returns 3500 -> captured generate request `maxOutputTokens == 596`; countTokens 4096 -> throws `IOException` mentioning context limit.
- `NanoException` codes map via NanoErrorMapper: BUSY/retryDelay text, battery quota, background blocked, generic; `streamChat` surfaces these as `IOException` with friendly message; cancellation propagates.
- `enableThinking` passed to mapper only when tools present AND capabilities.thinking true (verify via captured generate request `enableThinking`).

- [ ] **Step 2: Run failing tests**

Run: `./gradlew :core:nano:testDebugUnitTest --tests "com.redline.reprobe8.nano.NanoLlmClientTest"`
Expected: FAIL.

- [ ] **Step 3: Implement `NanoErrorMapper` and `NanoLlmClient`**

`streamChat`:
1. Read/refresh manager state as needed; if capabilities null or status != AVAILABLE throw `IOException("Gemini Nano is not available (...); open Settings → Gemini Nano (AICore) to download or update it.")`.
2. If request.tools non-empty and !capabilities.functionCalling throw `IOException("Gemini Nano function calling is not available on this device; switch provider to Auto or Local server in Settings → Gemini Nano (AICore).")`.
3. Build `NanoChatMapper.toGenerateRequest(request, enableThinking = request.tools.isNotEmpty() && caps.thinking)`.
4. `inputTokens = backend.countTokens(config, base)`; `remaining = caps.tokenLimit - inputTokens`; if `remaining <= 0` throw `IOException("Gemini Nano context limit exceeded ($inputTokens/${caps.tokenLimit} tokens).")`; cap `maxOutputTokens = request.maxTokens.coerceIn(1, remaining)` and also `<= caps.tokenLimit`.
5. Collect `backend.generate(config, capped)` inside flow; map events and accumulate `toolCalls`, contentChars, reasoningChars; emit `Completed` once at end. Catch `CancellationException` rethrow, other `Throwable` -> throw `IOException(NanoErrorMapper.userMessage(error))` (preserve existing `IOException` message if already from backend? wrap still friendly).
`healthFlow` maps manager.state via `map`; `checkHealth` refreshes then maps.

- [ ] **Step 4: Run passing tests**

Run: `./gradlew :core:nano:testDebugUnitTest`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add core/nano
git commit -m "feat(nano): add Nano LlmClient streaming token cap and errors"
```

---

### Task 5: ML Kit GenAI Backend Adapter

**Files:**
- Create: `core/nano/src/main/kotlin/com/redline/reprobe8/nano/MlKitNanoBackend.kt`
- Create: `core/nano/src/main/kotlin/com/redline/reprobe8/nano/MlKitToolSchemaMapper.kt`
- Test (if ML Kit model classes instantiate on JVM; otherwise verify via compile and Task 8 device test): `core/nano/src/test/kotlin/com/redline/reprobe8/nano/MlKitToolSchemaMapperTest.kt`

**Interfaces:**
- Consumes: `NanoBackend`, `NanoModelConfig`, `NanoCapabilities`, `NanoDownloadEvent`, `NanoGenerateRequest`, `NanoStreamEvent`, `NanoException`, `NanoErrorCodes`.
- Produces: `class MlKitNanoBackend : NanoBackend`; optional pure-ish `object MlKitToolSchemaMapper { fun toFunctionDeclaration(tool: NanoToolDeclaration): FunctionDeclaration }` (or internal from `MlKitNanoBackend`).

- [ ] **Step 1: Verify actual ML Kit 1.0.0 API signatures in the downloaded artifacts**

Add dependencies via Task 2 catalog, run a compile probe or inspect `~/.gradle/caches/.../genai-prompt-1.0.0`/`genai-schema-1.0.0` with `javap` to confirm exact names for: `Feature.FUNCTION_CALLING`, thinking feature constant, `DownloadStatus` subclasses/fields, `StreamingCallback` package/methods or `generateContentStream` thought output, `GenAiException.errorCode`/retryDelay, `CountTokensResponse` property, `FunctionSchema`/`FunctionType` constructors, `FunctionArgValue` subclasses, `SystemInstruction`, `Content` builders, `enableThinking`, `setTools`, `GenerateContentRequest.Builder.setSystemInstruction/systemInstruction`. Write down chosen signatures in code.

- [ ] **Step 2: Implement schema and request mapping in `MlKitToolSchemaMapper.kt` / `MlKitNanoBackend.kt`**

Map Nano types to ML Kit:
- Config -> `generationConfig { modelConfig = modelConfig { releaseStage/preference... } }`, cache clients per config.
- `probe`: `checkStatus()` -> `NanoFeatureStatus`; when AVAILABLE query `getBaseModelName()`, `getTokenLimit()`, `getAvailableFeatures()` -> functionCalling/thinking booleans; catch `GenAiException`/exceptions -> UNAVAILABLE `NanoCapabilities` with mapped error, never throw on probe.
- `download`: map `GenerativeModel.download()` `DownloadStatus` subtypes to `NanoDownloadEvent`.
- `countTokens`: build ML Kit request and call `countTokens`; return token count.
- `generate`: build ML Kit `GenerateContentRequest` with system instruction, contents (`TextPart`, `FunctionCallPart(FunctionCall(name, argsMap, id))`, `FunctionResponsePart(id, name, mapOf("result" to responseText))`), tools (`@OptIn(ExperimentalGenAiApi::class) setTools(declarations)`), `maxOutputTokens`, `enableThinking`; stream thoughts/text via resolved API; convert final `candidate.functionCalls` (`FunctionArgValue` -> JSON object string) to `NanoStreamEvent.ToolCalls`.
- Convert `FunctionArgValue` subtypes recursively to JSON values; parse `argumentsJson`/JSON schema to `FunctionArgValue`/`FunctionSchema`; unsupported schema type -> throw `NanoException(message = "Unsupported tool schema type ...")`.
- Map `GenAiException` error codes to `NanoException(codeName, retryDelayMs, message)` using `NanoErrorCodes` names where available.
- Schema mapper test if ML Kit classes work in JVM tests: tool declaration with string/integer/required maps to expected `FunctionDeclaration` name/description/schema properties/required; unsupported type throws. If classes cannot instantiate under JVM unit tests, document that in the task commit and rely on compile + device acceptance.

- [ ] **Step 3: Compile module and run unit tests**

Run: `./gradlew :core:nano:compileDebugKotlin :core:nano:testDebugUnitTest`
Expected: BUILD SUCCESSFUL.

- [ ] **Step 4: Commit**

```bash
git add core/nano
git commit -m "feat(nano): add ML Kit GenAI backend adapter"
```

---

### Task 6: Provider Persistence, Settings UI, App Client Routing

**Files:**
- Modify: `app/src/main/kotlin/com/redline/reprobe8/data/SettingsRepository.kt`
- Modify: `app/src/main/kotlin/com/redline/reprobe8/ui/SettingsSheet.kt`
- Modify: `app/src/main/kotlin/com/redline/reprobe8/MainActivity.kt`
- Modify: `app/build.gradle.kts` (add `implementation(project(":core:nano"))`)
- Modify: `app/src/main/kotlin/com/redline/reprobe8/AppPlugins.kt` (optional helper label tests/defaultPlugins unchanged)
- Test: `app/src/test/kotlin/com/redline/reprobe8/AppShellContractTest.kt` (keep existing; add pure provider-label/selection assertions if helpers added)

**Interfaces:**
- Consumes: `LlmProviderMode`, `selectProviders`, `AutoFallbackLlmClient`, `NanoBackend`/`NanoModelManager`/`NanoLlmClient`, `MlKitNanoBackend`.
- Produces:
  - `SettingsRepository.llmProviderMode: Flow<LlmProviderMode>` default `AUTO`; `suspend fun setLlmProviderMode(mode: LlmProviderMode)` backed by preference key `"llm_provider_mode"`.
  - `SettingsSheet(..., providerMode: LlmProviderMode, effectiveProviderLabel: String, nanoState: NanoModelState, onSelectProviderMode: (LlmProviderMode) -> Unit, onDownloadNano: () -> Unit, onRefreshNano: () -> Unit)`.
  - MainActivity creates shared local+nano clients and routes Inference/Hacking clients; UI shows Nano status/download/progress/error.

- [ ] **Step 1: Implement repository persistence and extend SettingsSheet UI**

Add provider preference flow/setter; parse stored mode with `LlmProviderMode.parseStored`. In SettingsSheet add a top "LLM PROVIDER" section: three selectable chips (AUTO, GEMINI NANO, LOCAL SERVER), effective provider line, Nano status/model/token/tool-calling lines, REFRESH button, DOWNLOAD button when DOWNLOADABLE (and progress percent when DOWNLOADING), error line; keep local base URL section and tether section unchanged. Use existing Redline colors/components.

- [ ] **Step 2: Wire MainActivity**

- Remember `NanoBackend = MlKitNanoBackend()`, `NanoModelManager`, `NanoLlmClient`, local `LlmClient(llmBaseUrl)`.
- Collect `providerMode` and `nanoState` with `collectAsStateWithLifecycle(initialValue = ...)`.
- `LaunchedEffect(nanoManager) { while (isActive) { nanoManager.refresh(); delay(5_000) } }`; `DisposableEffect(nanoManager) { onDispose { nanoManager.close() } }`.
- Compute `selection = selectProviders(providerMode, nanoState.isAvailable, nanoState.toolCallingSupported)`.
- `autoClient = remember(localLlmClient, nanoClient) { AutoFallbackLlmClient(nanoClient, localLlmClient) }`; choose `inferenceClient` / `hackingClient`: NANO in AUTO -> `autoClient`, NANO in GEMINI_NANO -> `nanoClient`, LOCAL -> `localLlmClient`.
- Build plugins with `InferencePlugin(inferenceClient)` and `HackingPlugin(hackingClient)`; health flow from `inferenceClient`.
- Settings callbacks update repository, refresh/download Nano in `scope.launch`.
- Effective label: e.g. `AUTO -> "Auto → Gemini Nano (AICore)"` when Nano chosen, `"Auto → Local server (llama.cpp) (Gemini Nano unavailable)"` when not; explicit modes show provider; use for SettingsSheet.

- [ ] **Step 3: Compile and run app tests**

Run: `./gradlew :app:compileDebugKotlin :app:testDebugUnitTest`
Expected: BUILD SUCCESSFUL.

- [ ] **Step 4: Commit**

```bash
git add app
git commit -m "feat(app): add provider settings and auto Nano routing"
```

---

### Task 7: Provider-Aware Inference and Hacking

**Files:**
- Modify: `feature/hacking/src/main/kotlin/com/redline/reprobe8/hacking/HackingAgent.kt`
- Modify: `feature/hacking/src/main/kotlin/com/redline/reprobe8/hacking/HackingScreen.kt`
- Modify: `feature/hacking/src/main/kotlin/com/redline/reprobe8/hacking/HackingPlugin.kt`
- Modify: `feature/inference/src/main/kotlin/com/redline/reprobe8/inference/InferenceScreen.kt`
- Modify: `feature/inference/src/main/kotlin/com/redline/reprobe8/inference/InferenceViewModel.kt` (only if needed for provider/display)
- Test: `feature/hacking/src/test/kotlin/com/redline/reprobe8/hacking/HackingAgentTest.kt`
- Test: `feature/inference/src/test/kotlin/com/redline/reprobe8/inference/InferenceViewModelTest.kt`

**Interfaces:**
- Consumes: `LlmClientApi.providerInfo`, `GEMINI_NANO_MODEL_ID`, `LOCAL_TOOL_MODEL_ID`, `LlmModel.displayName`, `ContextTrimmer`.
- Produces:
  - `HackingAgent` uses `client.providerInfo.activeModelId` in `ChatRequest`/logs; if `!providerInfo.toolCallingSupported` returns `"<label> does not support tool calling on this device; switch provider to Auto or Local server in Settings."` before any request; context input budget = `contextLimitTokens - 1024 - (if contextLimit <= 4096 then 512 else 1024)` tokens; tool caps: 1500 chars/tool & 3500 chars/round when contextLimit < 8192, else existing 6000/12000; trim with `ContextTrimmer.trim(rebuilt, modelId, budgetTokens = inputBudget)`.
  - HackingScreen shows `client.providerInfo.label` in header/agent detail, warns and disables RUN when `!client.providerInfo.toolCallingSupported`.
  - HackingPlugin summary mentions Qwen3.5-4B or Gemini Nano.
  - Inference Screen model picker uses `model.displayName ?: model.id` and shows provider label from `client.providerInfo.label`; model context label supports 4k.

- [ ] **Step 1: Write failing Hacking / Inference tests**

- Extend `HackingAgentTest.ScriptedClient` to accept `providerInfo: LlmProviderInfo = LOCAL_LLM_PROVIDER_INFO`.
- Add tests:
  - Nano provider (`activeModelId=GEMINI_NANO_MODEL_ID`, `contextLimitTokens=4096`, `toolCallingSupported=true`): first request model is `"gemini-nano"`, log contains `"asking gemini-nano"`; oversized 5000-char tool result fed back is capped at 1500 chars with `"truncated 3500 chars"`; huge objective trimmed so sent message estimate <= `4096 - 1024 - 512`.
  - `toolCallingSupported=false`: result contains `"tool calling"` and `"Settings"`, no client requests, no tool execution.
- Add InferenceViewModel test: fake client returns Nano model (`id=GEMINI_NANO_MODEL_ID`, contextLimit 4096, displayName); state context usage label ends `/ 4k`; long history trimmed within `ContextTrimmer.safeContextBudgetFor(GEMINI_NANO_MODEL_ID)`.

- [ ] **Step 2: Run failing tests**

Run: `./gradlew :feature:hacking:testDebugUnitTest :feature:inference:testDebugUnitTest`
Expected: new tests FAIL.

- [ ] **Step 3: Implement provider-aware HackingAgent and UI**

Read `providerInfo` at start of `run`; compute budget/caps; use model id in system/log/request; early tool-calling guard. Update `HackingScreen` to derive provider label/tool support and pass into composables/buttons; update `HackingPlugin.summary`. Update `InferenceScreen` picker/menu/provider label; update `InferenceViewModel` only if tests require model context handling (ContextTrimmer/LlmModel already cover).

- [ ] **Step 4: Run all affected tests**

Run: `./gradlew :feature:hacking:testDebugUnitTest :feature:inference:testDebugUnitTest :app:testDebugUnitTest`
Expected: all pass, existing Hacking tests still pass because default providerInfo is local Qwen 16k.

- [ ] **Step 5: Commit**

```bash
git add feature/hacking feature/inference
git commit -m "feat(hacking,inference): make agent and UI provider-aware"
```

---

### Task 8: Full Verification, Device Acceptance, Review Prep

**Files:**
- Verify: all modules; no source changes unless verification finds bugs (fix via failing test + commit).
- Update: `docs/superpowers/plans/2026-12-14-gemini-nano-provider.md` checkboxes/notes as executed.

- [ ] **Step 1: Run full JVM suite and debug assembly**

Run:
```bash
./gradlew :core:diagnostics:test :core:plugin-api:test :core:llm:testDebugUnitTest :core:agent:test :core:tether:test :core:rea:test :core:nano:testDebugUnitTest :feature:inference:testDebugUnitTest :feature:self-diag:testDebugUnitTest :feature:usb:testDebugUnitTest :feature:network:testDebugUnitTest :feature:bluetooth:testDebugUnitTest :feature:camera:testDebugUnitTest :feature:hacking:testDebugUnitTest :feature:re:testDebugUnitTest :app:testDebugUnitTest :app:assembleDebug
```
Expected: BUILD SUCCESSFUL; all tests pass.

- [ ] **Step 2: Device acceptance on Pixel 10 Pro Fold**

Install debug APK; verify:
- Settings → LLM PROVIDER shows Auto selected; refresh until Nano status resolves; if DOWNLOADABLE, tap Download and verify progress then AVAILABLE; record base model name, token limit, tool-calling flag.
- Auto/Nano Inference: prompt "Reply with exactly NANO-OK"; verify streaming response, model label "Gemini Nano (AICore)", context usage `/ 4k`. Switch to LOCAL SERVER: verify model picker still shows the 4 llama.cpp models, send prompt and verify streamed reply; switch back AUTO.
- Auto/Nano Hacking: approved scope `127.0.0.1`, objective calling `selfdiag.snapshot`; verify trace says asking `gemini-nano` (or Auto fallback if Nano unavailable/fails, surface error if explicit), tool result + summary; active `net.tcp_probe` to `127.0.0.1:8080` still shows approval dialog with scope/target/args and rejected/approved behavior works.
- Explicit `GEMINI_NANO` with unavailable/unsupported conditions verified via unit tests (cannot disable AICore on device); verify unsupported tool-calling warning path via code review/tests.
- Confirm no leftover adb reverse/forwards or test files.

- [ ] **Step 3: Fresh-context whole-branch review, fix Critical/Important, merge, push**

Dispatch fresh reviewer against base `main` and feature branch, fix review findings with tests, run full suite, fast-forward merge to `main`, push to origin.
