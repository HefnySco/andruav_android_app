# Precision Landing On Phone — SITL proof and bench numbers (AN-0209)

`de_precland` and `de_mavlink` run as native modules inside the app on a
real phone. `de_precland` reads frames from the app's frame bus, detects
the tag board, and publishes 6537 `PRECLAND_TARGET` messages. The
phone-side `de_mavlink` applies the safety gate, converts each accepted
target to a MAVLink `LANDING_TARGET` (msgid 149, `MAV_FRAME_BODY_FRD`),
and sends it to the flight controller.

Two Studio scenarios in `droneengage_studio` prove the path end to end
against a SITL copter, with no flight:

- `tests/android/android_precland_land.yaml` — gate open. The
  `pl_copter_land` mission flies a SITL copter; the fcb proxy captures
  msgid 149 on the wire.
- `tests/android/android_precland_gate.yaml` — gate closed. Same
  mission on `cls: android_copter` (stock de_mavlink config,
  `precland.enabled: false`). Every 6537 is rejected; zero msgid 149
  frames reach the FC.

## Bench substitution

There is no printed tag board and the phone is not moved. The app's
frame-bus producer replays `precland_target.mp4` (640x480) instead of
the live camera, so `de_precland` runs real detection on real decoded
frames. Reported range/RMSE are properties of the replayed clip, not of
a physical setup.

## Measured numbers

Reference phone: **Huawei MNA-LX9, Android 12**, app 15.0.30,
de_precland 1.3.11.0, de_mavlink 7.5.17.0. Replay source
`precland_target.mp4` (640x480, replay_fps 30).

| Metric | Value | How |
|---|---|---|
| Detection rate | median 21.7 fps (17.3–24.1) | `b` field of 6538 PRECLAND_STATUS, n=613 over 330 s |
| 6537 PRECLAND_TARGET rate | 7.19 Hz | bus sniff, n=2278 over 317 s |
| Target range | median 1.421 m (1.419–1.421) | `d` field of 6538 |
| RMSE | median 7.51 px (7.38–7.56) | `c` field of 6538 / `e` of 6537 |
| Tags per lock | 6 (occasionally 5) | `n` field of 6537 |
| capture→6537 on bus | median 20 ms, p95 33 ms, max 55 ms | BOOTTIME receipt − `t` |
| **capture→LANDING_TARGET emit** | **median 21.1 ms, p95 33.1 ms, max 55.8 ms** (n=641) | logcat emit stamp − REALTIME↔BOOTTIME offset − `time_usec` |

Latency method: `LANDING_TARGET.time_usec` carries the frame's capture
stamp (CLOCK_BOOTTIME µs). Pairing the k-th `PRECLAND LANDING_TARGET`
logcat line (REALTIME) with the k-th captured frame and subtracting the
REALTIME↔BOOTTIME offset (drift ≤ 1 µs over the window) gives the
capture→emit latency on a single clock. The logcat write happens just
after `sendNative`, so the numbers include a small logging delay and
are slightly conservative. de_mavlink's own processing adds ~1 ms over
the capture→6537 leg.

## Scenario results

`./sim try tests/android/android_precland_land.yaml` — 5 PASS:

- `precision_landing.enable` invoke reached the phone's PRECLAND1 owner.
- 10 `PRECLAND gate closed` rejections during the AUTO wp legs (gate
  stays closed until the NAV_LAND item — the gate is not a pass-through).
- 641 `PRECLAND LANDING_TARGET` sends, 641 msgid-149 frames in the fcb
  proxy capture at 7.12 Hz.
- Copter disarmed after landing.

`./sim try tests/android/android_precland_gate.yaml` — 5 PASS:

- Same mission on `cls: android_copter` (stock config,
  `precland.enabled: false`). The phone still streams 6537; every one
  is rejected with `PRECLAND gate closed: precland disabled`.
- Zero msgid 149 frames in the capture; the copter lands dumb at the
  nominal point and disarms.

## Device preset the scenarios rely on

Same one-time preset as AN-0201, plus the FCB endpoint:

- App prefs: unit name `camm1`, Mission Server `<host>:62018`, login
  `sim@sim.droneengage.com`/`sim1234`, local server ON (cloud off),
  FCB TCP `<host>:8160`. The device supervisor restarts remote modules
  with argv generated from these prefs (DeConfigWriter), racing the
  sim's pushed config — the scenario pins server/auth/fcb ports to the
  same values via `transport.port: 62008` + seeded leases in
  `~/.cache/de_sim/last_ports.json` (`auth.https`→62018,
  `unit.camm1.de_comm`→60000, `unit.camm1.fcb_proxy`→8160), so either
  starter lands the same `camm1` unit on the same endpoints.
- Frame-bus replay as above (`precland_target.mp4`, `replay_fps: 30`)
  in `de_override/andruav_phone/` and the workdir copy — a stale
  workdir file shadows the override while the producer keeps running.

## Not verified

- No physical tag board and no phone movement: absolute pose accuracy
  against a real board is unverified; RMSE here is replay-clip RMSE.
- No flight: arming, wp legs, and landing are all SITL.
- The Wi-Fi LAN leg (de_mavlink → fcb_proxy) is exercised but not
  separately timed; the reported latency ends at the phone-side emit.
