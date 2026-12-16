# RE, Hacking Agentic Tools & REA Bridge (Milestone 6) Implementation Plan

> **Historical implementation plan:** Hacking now supports Gemini Nano/Auto provider routing and evidence-backed findings; REA requires a loopback MCP bridge (local or a PC bridge tunneled with adb reverse).

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development or superpowers:executing-plans.

**Goal:** Complete the 8-mode roadmap: RE mode ACTIVE with hex/struct/string teardown + REA MCP HTTP bridge, and Hacking mode wired to real local probe tools driven by Qwen3.5-4B tool calling with human approval.

**Architecture:** `:core:rea` pure JVM MCP streamable-HTTP client (initialize/session/tools list/call, JSON or SSE responses) with MockWebServer tests. `:feature:re` Android library with pure `ReEngine` (hex dumper, magic detection, ELF/PE/DEX/ZIP/PNG struct teardown, strings extraction) + SAF file picker UI + REA bridge section + RePlugin. `:core:llm` extended for OpenAI-style tools/tool_calls streaming with MockWebServer tests. `:feature:hacking` wires local tool executors (USB descriptors, Self-Diag snapshot, TCP probe, BLE scan/GATT) to the existing engagement/approval model and adds a Qwen3.5-4B agent loop that requires explicit approval for active tool calls.

**Spec:** `/home/razwerkz/Downloads/re_probe_8_opencode_handoff_plan.md` (Milestone 6).

## Global Constraints
- compileSdk/targetSdk 37, minSdk 31; fixed 8-mode order; all 8 modes ACTIVE after M6.
- RE mode is read-only/local; file size cap; no writes; REA bridge is optional (PC `rea mcp --http --port 8765`, reachable via `adb reverse`), loopback default.
- Hacking tools cannot bypass scope/approval: active tools need approved engagement + single-use per-call approval; read-only need approved engagement; out-of-scope targets denied. Raw USB endpoint stays manual-only (not exposed to agent).
- Agent model fixed to `Qwen3.5-4B-IQ4_NL`; max 3 tool rounds; failures surface as tool text; no silent execution.
- No destructive tests against the PC; device tests only localhost, saved sample file, mock loopback MCP server.

## Review Focus
- MCP session header handling, JSON vs SSE response parsing, initialize/initialized order, error bodies, timeout/cleanup.
- Binary parsing bounds safety on truncated/malformed files; hex offsets; string extraction memory cap.
- LLM tool-call streaming accumulation (ids/names/argument fragments), tool message serialization, backward compatibility for existing chat calls.
- Agent approval loop: denied/needs-approval/allowed paths, session expiry, unknown tools, argument parse errors, round cap, UI state stuck guards.
- Registry: all 8 active in exact order; REA/webp/etc.

## Tasks
1. `:core:rea` MCP client + tests (initialize session id, SSE/JSON parse, tools list/call, errors).
2. `:core:llm` tool calling extension + tests (request tools, SSE tool_calls, Completed toolCalls, tool messages).
3. `:feature:re` pure ReEngine + tests, ReScreen (SAF picker, hex/struct/strings, REA bridge), RePlugin.
4. `:feature:hacking` real tool adapters + Qwen agent loop/approval UI + plugin client wiring.
5. App registry wiring (all 8 ACTIVE), full tests, device acceptance (sample binary via SAF, mock REA MCP over adb reverse, agent tool call with Qwen if server available), review.
