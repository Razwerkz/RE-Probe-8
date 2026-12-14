# Decepticon skill attribution

These Markdown skill files are copied unmodified from
BitterSecurity/Decepticon (https://github.com/BitterSecurity/Decepticon),
commit 76849b10439139fd3e04c2dfab62aacfedc9da08, under the Apache License 2.0.

The Decepticon runtime (Docker, LangGraph, LiteLLM, Neo4j, Postgres, sandbox,
C2, Ghidra) is NOT bundled. RE Probe 8 stores only the curated knowledge
files and implements its own local, human-approved Phase 0 scaffold.

Source mappings:
- mobile-android.md           <- packages/decepticon/decepticon/skills/standard/mobile/android/SKILL.md
- iot-ble-gatt.md             <- packages/decepticon/decepticon/skills/standard/iot/ble-gatt/SKILL.md
- recon-mobile-security.md    <- packages/decepticon/decepticon/skills/standard/recon/mobile-security/SKILL.md
- recon-passive.md            <- packages/decepticon/decepticon/skills/standard/recon/passive-recon/SKILL.md
- recon-web-api-enumeration.md<- packages/decepticon/decepticon/skills/standard/recon/web-recon/api-enumeration/SKILL.md
- reverser-triage.md          <- packages/decepticon/decepticon/skills/standard/reverser/triage/SKILL.md
- reverser-android-malware.md <- packages/decepticon/decepticon/skills/standard/reverser/android-malware/SKILL.md
- reverser-firmware.md        <- packages/decepticon/decepticon/skills/standard/reverser/firmware/SKILL.md
- shared-finding-protocol.md  <- packages/decepticon/decepticon/skills/shared/finding-protocol/SKILL.md
- shared-opsec.md             <- packages/decepticon/decepticon/skills/shared/opsec/SKILL.md

License text: docs/third-party/decepticon-LICENSE.txt
