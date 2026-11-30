# GEMINI.md

Read [`AGENTS.md`](AGENTS.md) before changing anything. It contains the project rules,
the device context (Fire TV Stick 4K 1st gen, Android 7.1 / API 25, 32-bit), the allowed
stack, and the verified playback flow.

Supporting documentation:
- [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md) — structure and components.
- [`docs/RESEARCH.md`](docs/RESEARCH.md) — data sources and technical findings.

One-line summary: a plain-Java Android app specialized in football that discovers the
day's matches, shows them with crests and Ecuador time, and plays them on-device with
ExoPlayer 1.8.1 without relying on external servers.
