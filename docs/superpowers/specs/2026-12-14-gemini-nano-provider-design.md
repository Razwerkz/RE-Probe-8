# Gemini Nano (AICore) Provider — Design Document

## Intent and Why

RE Probe 8 currently talks only to a llama.cpp server the user runs in Termux on
the phone (`http://127.0.0.1:8080/v1`, Qwen3.5 / Gemma GGUF models). On the
target Pixel 10 Pro Fold, Android already ships AICore and Gemini Nano 4. ML
Kit's GenAI Direct Model Access API (`com.google.mlkit:genai-prompt`) exposes
that system model to apps with no Termux setup, no GGUF download and no local
HTTP server.

We want Gemini Nano to be the preferred on-device model when it is actually
available, while keeping the existing llama.cpp/Qwen path as a first-class
fallback. The user approved this recommendation:

- default provider mode is **Auto**: use Gemini Nano when available, otherwise
  use the local llama.cpp server;
- Settings offers an explicit provider selector between Auto, Gemini Nano and
  Local server (llama.cpp); the Inference model picker only selects among the
  active provider's models and shows which provider is active;
- Hacking's agent loop keeps its own scope/approval model and uses Gemini
  Nano's experimental function calling when available, falling back to the
  local server otherwise.

Verified device facts (Pixel 10 Pro Fold, Android 17 / API 37):

- `com.google.android.aicore` `26.11.12.4` is installed; feature
  `com.google.android.feature.AICORE_GMS_ONBOARDED` is present; bootloader is
  locked/green.
- Google's ML Kit GenAI device list includes Pixel 10 Pro Fold under Gemini
  Nano 4 for direct model access and agents.
- Our app has `minSdk = 31` (ML Kit requires 26+) and Kotlin 2.5 (requires
  2.0+).

## Goals

1. Add a `:core:nano` Android library that wraps ML Kit Direct Model Access
   (`GenerativeModel`) behind the app's existing `LlmClientApi` and exposes
   Gemini Nano status, model download, base-model name, token limit and feature
   availability (including function calling).
2. Add a persisted provider preference to Settings:
   - `AUTO` (default)
   - `GEMINI_NANO`
   - `LOCAL_SERVER`
3. Resolve the effective provider as follows:
   - `LOCAL_SERVER`: always use the existing `LlmClient` (llama.cpp HTTP).
   - `GEMINI_NANO`: always use the Nano client; never silently fall back. If
     unavailable, requests fail with an actionable message naming Settings →
     Gemini Nano (AICore); Inference/Hacking headers show the Nano status.
     No cross-screen navigation/callback is added to the plugin contract for
     this; the message and status label are sufficient.
   - `AUTO`: use Gemini Nano when its feature status is `AVAILABLE`; otherwise
     use the local llama.cpp client. For Hacking tool calling, Nano is used
     only when function calling is also reported available; otherwise Auto uses
     the local server for Hacking while Inference may still use Nano.
   - In Auto, if a Nano stream fails before producing any event (for example
     `BUSY`, battery quota exceeded or feature became unavailable), retry the
     same request on the local llama.cpp client with the local tool model
     (Qwen3.5-4B-IQ4_NL). If Nano already emitted output, surface the error
     instead of mixing partial answers.
   - In explicit `GEMINI_NANO` mode with `toolCallingSupported == false`,
     Hacking refuses to run: the screen shows a warning and disables Run, and
     `HackingAgent` also returns a clear error before any model request. It
     never runs tools without model-mediated tool calling.
4. Make Inference work with either provider:
   - Model picker/context usage reflects the active provider's model
     (Gemini Nano is a single model, ~4k context on current devices, queried at
     runtime via `getTokenLimit()`).
   - Streaming Nano text and thoughts map to the existing `ContentDelta`,
     `ReasoningDelta` and `Completed` events; thinking mode is enabled for
     Nano tool requests (and only if the device reports thinking-mode support
     for inference if enabled there).
5. Make Hacking's agent loop work with either provider:
   - `HackingAgent` stops hard-coding `Qwen3.5-4B-IQ4_NL`: read model id,
     context limit and tool-calling capability from provider metadata. If
     `toolCallingSupported` is false it returns an actionable error before any
     model request.
   - Convert our tool specs to ML Kit `FunctionDeclaration` schemas and Nano
     `FunctionCall`s back into our `LlmToolCall` JSON arguments.
   - Convert the existing assistant-tool-call and tool-result history into
     ML Kit `FunctionCallPart` / `FunctionResponsePart` turns.
   - Keep the existing 3-round loop, `EngagementSession` scope checks and
     single-use per-call human approval for active tools untouched.
   - Use tighter output caps and context trimming for Nano's smaller window.
6. Add Settings UI for provider choice and Gemini Nano status:
   - Show current status (`AVAILABLE`, `DOWNLOADABLE`, `DOWNLOADING`,
     `UNAVAILABLE`), active base model name, token limit and tool-calling
     availability.
   - Offer a Download action when downloadable and progress while downloading;
     AICore owns the model files.
   - Show effective provider in Auto when it differs from the requested one
     (for example, "Gemini Nano unavailable — using llama.cpp").
7. Keep the local llama.cpp server path, base-URL setting and all existing
   models/tests working unchanged.

## Non-Goals

- No `com.google.mlkit:genai-agent` / `AgentRunner` integration. The docs mark
  agentic workflows as preview and tied to the AICore Developer Preview
  program; we orchestrate tool calls ourselves.
- No AICore Developer Preview requirement for the normal path.
- No cloud/network Gemini API, Firebase AI Logic, or API keys.
- No multimodal camera integration, image description, speech, embeddings,
  summarization/rewriting/decisions task APIs in this change.
- No new top-level mode: the 8-mode order stays fixed.
- No Termux process management or GGUF file handling.
- No change to Decepticon skills, findings schema, raw USB endpoint rules, or
  the approval model.
- No instrumentation test suite framework addition beyond existing JVM tests
  and manual device acceptance.

## Constraints and Known Platform Limits

- ML Kit Direct Model Access artifact: `com.google.mlkit:genai-prompt:1.0.0`;
  function-calling schemas: `com.google.mlkit:genai-schema:1.0.0`. Kotlin 2.0+
  and minSdk 26+ required (already satisfied). Function calling is experimental
  and requires `@OptIn(ExperimentalGenAiApi::class)` and Gemini Nano 4 with
  `Feature.FUNCTION_CALLING` in `getAvailableFeatures()`.
- Context window is typically ~4,000 tokens including input + output. Query
  `getTokenLimit()` and use `countTokens` (or conservative character budget) so
  input + requested `maxOutputTokens` fits; never exceed the limit. Output >
  4k tokens is unsupported.
- AICore enforces per-app quotas: handle `GenAiException` codes `BUSY`,
  `PER_APP_BATTERY_USE_QUOTA_EXCEEDED`, `BACKGROUND_USE_BLOCKED`, download and
  service errors with clear messages and optional `retryDelay`.
- GenAI inference is foreground-only; do not run it from background work.
- Devices with unlocked bootloaders or without AICore/Gemini Nano return
  `UNAVAILABLE`; `DOWNLOADABLE` means the model can be fetched with
  `GenerativeModel.download()` or the AICore app.
- Streaming tool calls are not token-streamed: ML Kit emits complete
  `FunctionCall` objects in the final response; our adapter emits tool-call
  events from that final response.
- Model configuration strategy: one active Nano configuration at a time.
  Probe the default stable client (`Generation.getClient()`) first. If it is
  `UNAVAILABLE`, or if it is available but lacks `Feature.FUNCTION_CALLING`
  while a preview-fast client (`ModelReleaseStage.PREVIEW`,
  `ModelPreference.FAST`) checks out as available with function calling, use
  that preview-fast config as the single active Nano config (chat and tools
  share it; report its base model name/token limit/features; downloads target
  it). If neither works, report the stable status/capability. Do not require
  preview enrollment and do not run two coexisting Nano clients.
- Existing project pins: compileSdk/targetSdk 37, minSdk 31, AGP 9.5.3,
  Gradle 9.9.4, Kotlin 2.5.0, Compose BOM 2026.06.01. Do not bump unrelated
  versions.
- Tests must be runnable on the JVM without AICore: keep ML Kit interaction
  behind a small interface/fake boundary and put conversion logic in pure
  Kotlin classes.

## Parts of the How Already Decided

### Provider abstraction and routing

- Add provider metadata to `:core:llm`:
  - `enum class LlmProviderMode { AUTO, GEMINI_NANO, LOCAL_SERVER }`.
  - `data class LlmProviderInfo(id, label, activeModelId, contextLimitTokens,
    toolCallingSupported)` with a default value on `LlmClientApi` describing
    the existing local server/Qwen3.5-4B tool model so existing fakes and
    tests remain source-compatible.
  - Stable app model id for Nano: `"gemini-nano"`; display label
    `"Gemini Nano (AICore)"`. `LlmModel` may gain an optional `displayName`
    (default null preserves current picker behavior). Context label logic gains
    a 4k bucket for context limits <= 4096.
  - `ContextTrimmer.contextLimitFor("gemini-nano") = 4096` and 4k constant;
    existing Qwen/Gemma limits unchanged.
- Add `AutoFallbackLlmClient` (in `:core:llm`) wrapping a primary and fallback
  `LlmClientApi` and a fallback model id. It delegates status/models to the
  primary and, in `streamChat`, forwards primary events; if the primary throws
  before emitting any event (and not on cancellation), it retries the request
  on the fallback with `model = fallbackModelId`. If an event was already
  emitted, it rethrows. It exposes the primary's `LlmProviderInfo`.
- `:core:nano` provides:
  - `NanoModelManager` (Android/AICore boundary) with an injectable backend
    interface: status refresh, download progress flow, feature capability,
    base model name, token limit; probes stable then optional preview-fast as
    above and exposes the single active config's state as `StateFlow`.
  - `NanoLlmClient` implementing `LlmClientApi`:
    - `providerInfo` = Nano id/label/model id, runtime token limit, runtime
      tool-calling capability.
    - `checkHealth`/`healthFlow` map `FeatureStatus.AVAILABLE` to `ONLINE`,
      everything else/errors to `OFFLINE`.
    - `fetchModels` returns the single Nano `LlmModel` even when unavailable
      (status reflects availability) so explicit Gemini Nano mode does not
      crash/fall back to Qwen models.
    - `streamChat` maps our request/messages/tools to ML Kit, streams
      thought/text deltas, maps final `FunctionCall`s to `LlmToolCall`s in
      `Completed`, handles tool history reconstruction, enforces token
      budget/output cap, and maps `GenAiException` to readable failures.
- App wiring:
  - `SettingsRepository` persists `llmProviderMode` (default `AUTO`).
  - `MainActivity` owns the shared llama `LlmClient` and `NanoModelManager` /
    `NanoLlmClient`; polls/refreshes Nano status (5s foreground health cadence
    or equivalent) and chooses the Inference client and Hacking client per the
    resolution rules above. In Auto, wrap Nano with
    `AutoFallbackLlmClient(primary = nano, fallback = llama, fallbackModelId =
    Qwen3.5-4B-IQ4_NL)`; in explicit modes use the chosen client directly.
  - Plugins continue to receive `LlmClientApi`; `InferenceScreen` keys its
    ViewModel by client identity, so switching provider resets the chat cleanly.
  - Home LLM status reflects the effective provider (Online when active
    Nano is available or active llama server is online).
  - `SettingsSheet` gets provider chips/selector plus Nano status/download
    controls; base URL field stays under the local-server section.
  - Hacking screen shows the active agent model/provider instead of a hard-coded
    Qwen string.

### Nano request/response mapping

- System messages combine into `SystemInstruction`.
- User messages become `Content(USER, TextPart)`.
- Assistant messages become `Content(MODEL, TextPart)` or, when `toolCalls`
  exist, `Content(MODEL)` with a `FunctionCallPart(FunctionCall(name,
  argumentsMap, id))` per call (and optional text part).
- Tool messages become `Content(USER, FunctionResponsePart(id, name, response =
  mapOf("result" to content)))`; resolve the function name by scanning the
  preceding assistant tool-call messages. Grouping consecutive tool replies is
  acceptable.
- Tool schemas convert from our JSON-schema `LlmToolSpec` (`type`, `properties`,
  `required`, descriptions; string/integer/number/boolean/array/object subsets)
  to ML Kit `FunctionDeclaration`/`FunctionSchema`; if the schema uses an
  unsupported construct, fail with a clear tool schema error rather than
  silently dropping it.
- Function arg values convert both ways recursively between
  `FunctionArgValue` subtypes and JSON values; `LlmToolCall.function.arguments`
  is a JSON object string as HackingAgent expects.
- Nano call ids: preserve `FunctionCall.id`; if null, synthesize a stable id per
  call and keep prior call id/name mapping recoverable from message history.
- Token budget: cap `maxOutputTokens` to fit `tokenLimit - inputTokens` (using
  `countTokens` where practical; leave a safety reserve); if input alone
  cannot fit, return a clear context-limit failure. HackingAgent trims and caps
  tool results before sending. For context limit < 8192, use tighter tool-output
  caps (target ~1500 chars/tool, ~3500 chars/round vs 6000/12000 for large
  models) and reserve output/tool-schema budget in its trimming helper.
- Thinking mode: enable for Nano requests with tools when the device supports
  it (improves function calling); stream thought text as `ReasoningDelta` and
  answer text as `ContentDelta`. Plain Nano chat may leave it off unless
  supported and useful; document the final choice and surface no bogus
  truncation flags.

### Safety

- All Hacking tool calls still go through `EngagementSession.authorizeTool`;
  active tools still require per-call human approval in
  `AgentApprovalRequest`; unknown/denied/malformed calls become tool text.
- Raw USB endpoint workbench and RE binary teardown remain manual-only and are
  not exposed to Nano or Qwen.
- Explicit `GEMINI_NANO` mode is fail-closed (no silent fallback to llama).
- Auto fallback only occurs before any streamed event so outputs never mix.

## Left to the Builder

- Exact ML Kit class/constructor signatures (schema builders, `DownloadStatus`
  subtypes, `StreamingCallback` vs `generateContentStream` for thoughts, error
  code accessors) must be verified against the resolved `1.0.0` artifacts and
  reference docs.
- Choose the cleanest fakeable boundary shape inside `:core:nano` and which
  intermediate data classes make the mapper unit-testable.
- Decide whether thinking mode is enabled for plain Inference Nano chat after
  testing latency/token usage on the Pixel.
- Decide the exact Nano tool-result caps and input budget reserve that keep
  3-round Hacking runs inside the runtime token limit; verify with real
  `countTokens`/device runs.
- Implement status/download UI details and any minor styling consistent with
  the existing Redline dark theme.
- Update the module registry (`settings.gradle.kts`), version catalog, app
  dependencies, `AppShellContractTest`/`NoopLlmClient` for new defaults, and
  documentation/plan files.
- Add JVM tests for provider metadata, Auto fallback semantics, Nano
  request/response/tool/schema mapping, error/status/token-cap behavior,
  HackingAgent provider-aware limits/trimming/logging, Inference 4k context
  label, and settings mode parsing; plus device acceptance on the Pixel 10 Pro
  Fold (status/model name/tool feature, download or available state, Nano
  Inference streaming, Nano Hacking read-only tool call and active-tool
  approval/rejection, explicit Local server path still working, Auto selection
  behavior).
