# Decepticon Local Kit (Phase 0) Implementation Plan

> **Historical implementation plan:** the Phase-0 scaffold later gained approved live tools, provider routing (Gemini Nano/Auto) and evidence-backed findings recorded from tool evidence.

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Fold the portable parts of Decepticon into the phone-local Hacking mode: curated offline skills, an authorization/approval model, a probe-tool contract, and an evidence-backed finding schema — with no Docker, no autonomous execution, and no PC dependency.

**Architecture:** A pure Kotlin/JVM `:core:agent` module owns the reusable models and invariants (skill catalog, scoped engagement state machine, approval authorization, tool specs, finding/evidence schema). A new `:feature:hacking` Android module bundles a curated Apache-2.0 Decepticon skill subset as assets, renders a Phase-0 Local Kit screen, and registers `HackingPlugin` as ACTIVE. The app shell wires it into the fixed 8-mode registry.

**Tech Stack:** Kotlin 2.5.0, AGP 9.5.3 / Gradle 9.9.4, Compose BOM 2026.06.01, kotlinx.serialization, JUnit 4.

**Spec:** `/home/razwerkz/Downloads/re_probe_8_opencode_handoff_plan.md` (Milestone 6 Hacking/RE context) plus the Decepticon repository `https://github.com/BitterSecurity/Decepticon` (Apache-2.0), commit `76849b10439139fd3e04c2dfab62aacfedc9da08`.

## Global Constraints

- `compileSdk = 37`, `targetSdk = 37`, `minSdk = 31`.
- Fixed 8-mode order: USB, Network, Bluetooth, Camera, Self-Diag, Hacking, RE, Inference.
- Decepticon runtime is NOT bundled: no Docker, LangGraph, LiteLLM, Postgres, Neo4j, Kali sandbox, C2, or Ghidra.
- Phase 0 is a local scaffold: skill browsing, scoped session creation, explicit approval state, tool catalog and finding schema — no active tool execution.
- Default safety mode remains `PASSIVE_ONLY`; any active tool leaf must require scope + human approval in the model.
- Curated skills are copied unmodified from Decepticon with Apache-2.0 attribution/NOTICE; no exploit, C2, phishing, cloud, AD, or post-exploitation playbooks.
- Phone-relevant skills only: Android, BLE/GATT, mobile-security recon, passive/API recon, reverse-engineering triage/firmware, finding protocol, OPSEC.
- Build green after every task; no network calls from the local kit.

## Review Focus

- Frontmatter parsing must survive missing fields, quoted values, and malformed assets; malformed skills are skipped, never crash the screen.
- Scope/authorization cannot be bypassed: active tools require APPROVED engagement, in-scope target, and explicit tool-call approval; read-only tools still require an approved engagement.
- Finding invariant: VERIFIED requires at least one evidence record and unique evidence IDs; JSON round-trips.
- Skill retrieval is deterministic and returns no unrelated skill for unknown queries.
- The Hacking screen must clearly state Phase 0 / no active execution and never imply Decepticon is running on the phone.
- All Decepticon-derived files carry attribution; app remains offline.

---

### Task 1: `:core:agent` module + offline skill catalog

**Files:**
- Modify: `settings.gradle.kts`
- Create: `core/agent/build.gradle.kts`
- Create: `core/agent/src/main/kotlin/com/redline/reprobe8/agent/skills/Skill.kt`
- Test: `core/agent/src/test/kotlin/com/redline/reprobe8/agent/skills/SkillCatalogTest.kt`

**Interfaces:**
- Produces:
  - `data class Skill(id: String, name: String, description: String, whenToUse: String, tags: List<String>, sourcePath: String, body: String)`
  - `object SkillParser { fun parse(sourcePath: String, markdown: String): Skill? }`
  - `class SkillCatalog(skills: List<Skill>) { fun all(): List<Skill>; fun search(query: String, limit: Int = 3): List<Skill> }`
- Consumes: nothing.

- [ ] **Step 1: Write the failing tests**

`SkillCatalogTest.kt` must cover:
- Parsing a Markdown skill with `---` frontmatter, `name`, `description`, `metadata.when_to_use`, and `tags`; body excludes frontmatter.
- Missing/malformed frontmatter returns null (or safe fallback) without throwing.
- Search `"ble gatt"` returns the BLE skill first; `"android apk"` returns the Android skill first; unknown query returns empty.
- `all()` preserves input order.
- Use inline sample skill strings in the test; no Android APIs.

- [ ] **Step 2: Run RED**

Run: `./gradlew :core:agent:test`
Expected: FAIL (module/types missing).

- [ ] **Step 3: Implement**

Create a Kotlin/JVM module with `kotlin.jvm`, `kotlin.serialization` not required yet, kotlinx-serialization-json only if needed later, and JUnit. Implement simple frontmatter parsing (line-oriented; quoted values; nested metadata keys; tags as comma list or bracket list) and deterministic token scoring over name/tags/description/whenToUse.

- [ ] **Step 4: Run GREEN**

Run: `./gradlew :core:agent:test`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add settings.gradle.kts core/agent
git commit -m "feat(agent): add offline skill catalog for local kit"
```

---

### Task 2: Scoped engagement, approval gate, tool contract, findings/evidence

**Files:**
- Create: `core/agent/src/main/kotlin/com/redline/reprobe8/agent/engagement/Engagement.kt`
- Create: `core/agent/src/main/kotlin/com/redline/reprobe8/agent/tools/ProbeTool.kt`
- Create: `core/agent/src/main/kotlin/com/redline/reprobe8/agent/findings/Finding.kt`
- Test: `core/agent/src/test/kotlin/com/redline/reprobe8/agent/engagement/EngagementTest.kt`
- Test: `core/agent/src/test/kotlin/com/redline/reprobe8/agent/findings/FindingTest.kt`
- Test: `core/agent/src/test/kotlin/com/redline/reprobe8/agent/tools/ToolRegistryTest.kt`

**Interfaces:**
- Produces:
  - `data class EngagementScope(targets: List<String>, authorizationRef: String, note: String = "")` with `fun isInScope(target: String): Boolean`
  - `enum class EngagementStatus { DRAFT, AWAITING_APPROVAL, APPROVED, PAUSED, COMPLETED, ABORTED }`
  - `class EngagementSession private constructor(...)` with `create(scope): EngagementSession?`, `submitForApproval()`, `approve()`, `pause()`, `resume()`, `abort()`, `complete()`, `authorizeTool(tool: ProbeToolSpec, target: String?): ToolAuthorization`, `approveToolCall(toolId: String, target: String?): Boolean`
  - `enum class ToolRisk { READ_ONLY, ACTIVE, DESTRUCTIVE }`
  - `enum class ToolAvailability { AVAILABLE, PLANNED }`
  - `data class ProbeToolSpec(id, title, description, risk, availability, requiredPermissions, inputHint)`
  - `sealed interface ToolAuthorization { data object Allowed; data class NeedsApproval(val toolId, val target); data class Denied(val reason) }`
  - `class ToolRegistry(tools: List<ProbeToolSpec>) { fun all(): List<ProbeToolSpec>; fun find(id): ProbeToolSpec? }`
  - `enum class FindingSeverity { INFORMATIONAL, LOW, MEDIUM, HIGH, CRITICAL }`
  - `enum class FindingVerificationStatus { UNVERIFIED, VERIFIED, FALSE_POSITIVE }`
  - `enum class FindingReportStatus { DRAFT, COMPLETE }`
  - `@Serializable data class EvidenceRecord(id: String, summary: String, artifactPath: String? = null)`
  - `@Serializable data class Finding(...)` with `id`, `title`, `severity`, `severityRationale`, `verificationStatus`, `reportStatus`, `cwe`, `location`, `evidence`, `discoveredAtEpochMs`
  - `fun validateFinding(finding: Finding): List<String>` returning empty for valid
- Consumes: Skill not needed.

- [ ] **Step 1: Write failing tests**

Cover:
- Scope requires at least one target and a non-blank authorization reference; target matching is case-insensitive and exact.
- Read-only tool denied before engagement approval; allowed after approval and in-scope target.
- Active/destructive tool needs explicit per-tool approval even after engagement approval; out-of-scope target is denied; approval does not apply to a different tool/target.
- State transitions: DRAFT→AWAITING_APPROVAL→APPROVED→PAUSED→APPROVED; abort/complete terminal; invalid transitions return false/no-op.
- ToolRegistry lists specs and finds by id; PLANNED tools remain visible but not executable semantics.
- Finding with VERIFIED but no evidence is invalid; duplicate evidence IDs invalid; a valid finding JSON round-trips through kotlinx.serialization.
- Severity/status enums round-trip.

- [ ] **Step 2: Run RED**

Run: `./gradlew :core:agent:test`
Expected: FAIL.

- [ ] **Step 3: Implement**

Implement immutable-friendly session with explicit mutable state for Phase 0; no Android dependencies. `authorizeTool` returns `Denied` when not APPROVED or target out of scope, `Allowed` for READ_ONLY in-scope, and `NeedsApproval` for active/destructive until `approveToolCall` records the exact tool/target pair. `validateFinding` enforces VERIFIED evidence + unique evidence IDs.

- [ ] **Step 4: Run GREEN**

Run: `./gradlew :core:agent:test`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add core/agent
git commit -m "feat(agent): add scoped engagement, tools and finding schema"
```

---

### Task 3: Hacking feature, curated Decepticon assets, Phase-0 UI and ACTIVE registry

**Files:**
- Modify: `settings.gradle.kts`
- Create: `feature/hacking/build.gradle.kts`
- Create: `feature/hacking/src/main/assets/decepticon-skills/*.md` (curated subset)
- Create: `feature/hacking/src/main/assets/decepticon-skills/NOTICE.md`
- Create: `feature/hacking/src/main/kotlin/com/redline/reprobe8/hacking/HackingPlugin.kt`
- Create: `feature/hacking/src/main/kotlin/com/redline/reprobe8/hacking/HackingScreen.kt`
- Modify: `app/build.gradle.kts`
- Modify: `app/src/main/kotlin/com/redline/reprobe8/AppPlugins.kt`
- Modify: `app/src/main/kotlin/com/redline/reprobe8/MainActivity.kt`
- Modify: `app/src/test/kotlin/com/redline/reprobe8/AppShellContractTest.kt`
- Create: `docs/third-party/decepticon-NOTICE.md`
- Copy license: `docs/third-party/decepticon-LICENSE.txt`

**Interfaces:**
- Consumes: `SkillCatalog`, `EngagementSession`, `ProbeToolSpec`, `ToolRegistry`, `Finding` models.
- Produces:
  - `@Composable fun HackingScreen(modifier: Modifier = Modifier)`
  - `class HackingPlugin : ProbePlugin` with `mode = ProbeMode.HACKING`, `status = ACTIVE`, summary mentioning `Local Agent Kit / Decepticon`, requiredPermissions `DeclaredPermissions.ALL`.
- App active modes become `[USB, SELF_DIAG, HACKING, INFERENCE]`; stubs `[NETWORK, BLUETOOTH, CAMERA, RE]`.

**Asset policy:** copy exactly 10 unmodified skill files from Decepticon commit `76849b10439139fd3e04c2dfab62aacfedc9da08`:
`standard/mobile/android`, `standard/iot/ble-gatt`, `standard/recon/mobile-security`, `standard/recon/passive-recon`, `standard/recon/web-recon/api-enumeration`, `standard/reverser/triage`, `standard/reverser/android-malware`, `standard/reverser/firmware`, `shared/finding-protocol`, `shared/opsec`. Do not add exploit/C2/phishing/AD/cloud/post-exploit skills. Include Apache-2.0 NOTICE and source URL/commit/path mapping.

**UI details:**
- Header `LOCAL AGENT KIT // HACKING`, `PHASE 0 · SCAFFOLD`, `PASSIVE ONLY / NO ACTIVE EXECUTION`.
- `SKILLS`: load assets, show name/description/tags; tap expands full Markdown in a monospace panel; skip malformed assets.
- `ENGAGEMENT`: target and authorization-reference fields + confirmation checkbox; `CREATE SCOPED SESSION` → AWAITING_APPROVAL; `APPROVE` → APPROVED; show state badge; no tool execution.
- `TOOLS`: read-only/active/planned registry preview with approval badges; no run buttons in Phase 0.
- `FINDINGS`: empty state plus schema summary (severity, verification, evidence IDs).
- Offline only; no network calls.

- [ ] **Step 1: Update app contract tests first**

Expect active `[USB, SELF_DIAG, HACKING, INFERENCE]`, stubs `[NETWORK, BLUETOOTH, CAMERA, RE]`; pass a real `HackingPlugin()`; assert Hacking summary and ACTIVE status.
- [ ] **Step 2: Run RED**

Run: `./gradlew :app:testDebugUnitTest`
Expected: FAIL.
- [ ] **Step 3: Implement**

Create the feature/module/assets/UI/plugin; update registry specs. Use `Context.assets.open` with an explicit asset list; parse via `SkillParser`; build `SkillCatalog`. Use local Compose state for the Phase-0 session. Add app dependency/settings and plugin argument.
- [ ] **Step 4: Run feature + app tests + assemble**

Run: `./gradlew :core:agent:test :feature:hacking:testDebugUnitTest :app:testDebugUnitTest :app:assembleDebug`
Expected: PASS.
- [ ] **Step 5: Device smoke**

Install and launch; Hacking card ACTIVE, screen shows skills, scope form, tool catalog, no-execution notice; Back returns home. No crash.
- [ ] **Step 6: Commit**

```bash
git add feature/hacking app settings.gradle.kts docs/third-party
git commit -m "feat(hacking): add phone-local Decepticon skills and agent kit scaffold"
```

---

## Verification

- Full suite: `./gradlew :core:diagnostics:test :core:plugin-api:test :core:llm:testDebugUnitTest :core:agent:test :feature:inference:testDebugUnitTest :feature:self-diag:testDebugUnitTest :feature:usb:testDebugUnitTest :feature:hacking:testDebugUnitTest :app:testDebugUnitTest :app:assembleDebug`
- Review focus: malformed assets, scope/approval bypass, finding invariants, attribution, Phase-0 safety banner.
