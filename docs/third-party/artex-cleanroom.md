# ARTEX implementation note

This note records the clean-room development method used for RE Probe 8's Hacking workspace, an original phone-local workflow inspired by
publicly documented ARTEX concepts: goals, intents, facts, target coverage, evidence-
backed findings, retest, and reports.

- Source reference: https://github.com/BaaRai/ARTEX (AGPL-3.0)
- No ARTEX source code, UI assets, skill files, or copied text are included in this
  repository.
- All Kotlin models, agent orchestration, tools, and Compose UI in the Hacking feature
  are original implementations written for RE Probe 8's Android runtime and approval
  model.
- The existing offline skills under `feature/hacking/src/main/assets/decepticon-skills/`
  remain derived from BitterSecurity/Decepticon under Apache-2.0 with their existing
  attribution in `docs/third-party/decepticon-NOTICE.md`.
