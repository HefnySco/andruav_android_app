# Andruav-AP Wiki

Technical deep-dives into recent engineering work on this repository. For a
chronological, commit-referenced summary, see [`../CHANGELOG.md`](../CHANGELOG.md).

## Pages

- [Architecture Migration](Architecture-Migration.md) — collapsing `ClientLib`'s AIDL/Binder
  layer to direct in-process calls; EventBus 2→3 and GreenDAO 2→3 runtime migrations.
- [Android OS Compatibility](Android-OS-Compatibility.md) — the permission-handling rewrite
  (non-blocking, Andruav-protocol `ERROR` reporting) and the API 24–34 compatibility audit
  (Bluetooth, notifications, scoped storage, foreground services).
- [FPV & WebRTC Streaming](FPV-Streaming.md) — the foreground `FPVStreamingService`,
  Picture-in-Picture, and the signaling race condition that could drop the first video
  track on connect.
- [UI Theme System](UI-Theme-System.md) — the dark "magnetic" theme's color palette,
  shared drawables, and the established per-screen restyle pattern.
- [Dependency Upgrades](Dependency-Upgrades.md) — full before/after version table with the
  reasoning behind each target version, plus what `enableJetifier` fixes and why.
- [GPS Injection](GPS-Injection.md) — feeding the phone's GNSS fix to the flight controller as
  `GPS_INPUT`: data path, 10 Hz timing, field mapping, the EKF3/arming checks it must pass, and
  SITL testing.
- [Perceive On Phone](Perceive-On-Phone.md) — `de_perceive` (ONNX) as a native app module:
  measured frame-bus FPS and capture→6546 latency on the reference phone (AN-0201).
- [Phone AI Demo Tab](Phone-AI-Demo-Tab.md) — the Demo tab rows (FIRST START, HEAT PAUSE, tracker
  ALGORITHM), how they reach the module config, the saved-state rule (phone vs webclient), the
  CHIP `ai_priority` save and the heat pause on the reference phone (15.1.21).
- [Precision Landing On Phone](Precision-Landing-On-Phone.md) — `de_precland` → `de_mavlink`
  → `LANDING_TARGET` into SITL, gate-open vs gate-disabled proof, and measured
  capture→LANDING_TARGET latency on the reference phone (AN-0209).
