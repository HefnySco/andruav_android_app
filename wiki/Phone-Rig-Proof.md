# Phone rig proof — a real phone in front of the monitor

A real Android phone sits on a fixed stand in front of a monitor. The
monitor renders the simulated vehicle camera. The phone's own camera
watches the render, so the phone's real modules (de_perceive, de_tracker,
de_precland) close the loop on the SITL vehicle without flight. AN-0212.

This page is the rig guide: hardware, software, parameters, calibration,
and the measured results.

## Hardware

- **Phone**: Huawei MNA-LX9 (nova), Android 12 (API 31), serial
  `8KB0223630004018`, Andruav app 15.0.33. The reference phone from
  DISC-05: Snapdragon 8+ Gen 1, 7.5 GB RAM, Camera2 FULL with
  MANUAL_SENSOR (focus and exposure can lock).
- **Monitor**: desk monitor, browser full screen (F11), monitor mode.
- **Stand**: the phone sits square to the monitor. The rendered image
  fills the phone camera frame. All four green corner brackets of the
  monitor page sit inside the frame.
- Phone on USB to the bench host (`adb` for config and frame capture;
  `adb reverse` for the FC link).

## Simulated side

- SITL copter `quad1`, sysid 50, at 1x speed (DroneEngage timers use
  wall-clock time). ArduPilot SITL on the bench host.
- Sim: `./sim studio quadcopter --world rig_field` in droneengage_studio.
- World `worlds/rig_field.yaml`: origin is the SITL home
  (-35.363262, 149.165237). Entities:
  - `pad_rig` — tag36h11 pad ~7 m north-east of home, board edge 0.8 m.
  - `pad_rig_aruco` — DICT_5X5_100 board at ~4 m.
  - `walker` — a person that patrols a ~12 x 8 m rectangle at 0.8 m/s.
  - `car_1` — a parked photo-billboard car.
- Monitor: Mavlink3DMap2 `index_4w.html` in monitor mode
  (`render=monitor&unit=cam1`) fed by the world stream and the MAVLink
  pose feed. See `Mavlink3DMap2/wiki/MONITOR.md` for the URL format.
  The page draws the sim camera image letterboxed on black, four green
  corner brackets, and the `frame_no` strip in the bottom 8 px.
- Render cadence measured on the bench: median 35 ms, worst 57 ms
  (~29 fps), from `frame_meta` events on the world stream.

## SITL parameters

| Param | Value | Why |
|---|---|---|
| `PLND_ENABLED` | 1 | precision landing on |
| `PLND_TYPE` | 1 | LANDING_TARGET position acceptor |
| `SERIAL5_PROTOCOL` | 2 (MAVLink) | phone's FC link |
| speedup | 1.0 | wall-clock timers |

Serial map (TCP on the bench host): serial0 `20006` pilot/GCS, serial5
`20011` the phone's FC link behind `fcb_proxy` `20017`, FCB `20016` the
host de_mavlink.

## Phone side

- Unit id `camm1`, Andruav app on the local stack: auth server
  `10.181.115.200:19408`, comm over `adb reverse` or LAN.
- Native modules inside the app: `de_comm`, `de_mavlink`, `de_perceive`,
  `de_tracker`, `de_precland`. All register on the app bus
  (`s2s` port 60000).
- `de_comm` unit name `camm1`. `de_mavlink` FCB URI reaches the bench
  `fcb_proxy` (`--listen 20017 --target 127.0.0.1:20011`), which bridges
  to SITL serial5 and captures msgid 149 to a log.
- `de_perceive`: LiteRT backend, camera `back` 640x480, frame bus
  `frame_bus.sock`, track confirm after 3 hits, thermal governor on.
- `de_mavlink` `precland` gate: `enabled: true`, `allow_auto_land`,
  `max_target_age_ms: 300`, `max_send_hz: 10`, `min_tags: 1` — 6537
  `PRECLAND_TARGET` from de_precland becomes MAVLink 149
  `LANDING_TARGET` only while the gate allows it (allowed modes and
  NAV_LAND items).
- Lock the phone camera exposure and focus before runs (cuts flicker
  and moire on the LCD pixels). Put the app on the Huawei battery allow
  list so background modules stay up.

## Rig bring-up

1. Start the sim: `./sim studio quadcopter --world rig_field`.
2. Start `fcb_proxy`: `python3 engine/fcb_proxy.py --unit camm1
   --listen 20017 --target 127.0.0.1:20011 --ctrl 20018`.
3. Start the world stream and MAVLink feed for the monitor page
   (`/tmp/rig_world_stream.py`, `/tmp/rig_mavfeed.py`).
4. Open the monitor URL in a browser, full screen.
5. Put the phone on the stand. Aim it so the four green corner brackets
   sit inside the camera frame.
6. Check `camm1` online on the comm server (`./sim ctl -s quadcopter
   status` lists `camm1`, `quad1`, and the webclient GCS).

## Calibration

1. Press **C** on the monitor page: the feed swaps for a checkerboard
   page (10 x 7 squares, 9 x 6 inner corners — the same board
   `gen_test_images` writes).
2. Measure one displayed square edge in mm on the monitor.
3. Run the phone's `de_precland CALIBRATE` with
   `--square-size-m <mm/1000>` and tilt the monitor through the usual
   checkerboard poses.
4. Press C — the feed returns. Calibration writes
   `camera_registry.json` for `cam0` (intrinsics for 640x480, mount
   pitch -90 deg).

## Results on the bench (2026-11-22)

### Dock — 5 landings

`fly_landings.py` on the pilot port: GUIDED takeoff to 12 m, goto the
pad, mode LAND. Five runs, `landings.jsonl`:

- 5/5 disarmed after touchdown.
- Touchdown error vs pad truth: **0.011–0.035 m** (all under 0.3 m).
- Pad offset from home ~7 m (>= 4 m required).
- `lt_frames.jsonl`: 1333 msgid-149 frames captured at the fcb_proxy —
  five ~33 s bursts at ~8 Hz, one burst per descent. The phone drove
  every landing.
- Later closed-loop landings (guided -> waypoint -> LAND) added
  touchdown errors of 0.022 / 0.015 / 0.022 / 0.022 / 0.011 m, each
  with 41-89 msgid-149 frames at the proxy during the descent
  (`lt_video*.jsonl`). One early run descended with the phone link
  down and landed 2.1 m off — rejected as evidence; it is why the
  gate rejects targets when the link is dead and why `a:2 f:0`
  (LOCKED, nominal) on message 6538 is checked before a run.

### See — person observation

- `6546` observations from `camm1` carry `cls person` with stable track
  ids and conf ~0.90–0.92 while the rendered walker moves.
- The mission `detect.detected` event fires for `person` (see journal
  `see_run_d87bf5a9`), so the detection reaches the op layer.
- The same frames also show `tv` and `cell phone` detections — the
  phone YOLO reads the rendered monitor.

### Lock — moving target

- `visual_tracker.lock` on `camm1` held `trk:376` for **103.8 s**
  (required 60 s) while the walker patrolled — journal
  `6a7aa93c-a423-45d9-8f56-26fd8aa46050.log`: lock at 1795358117024,
  `watch.done` + `visual_tracker.unlock` at 1795358220807.
- The tracker and the precland gate are mutually exclusive: release
  tracker control (`visual_tracker.stop` on the `visual_tracker`
  namespace, capability `VIS_TRK_PRO`) before a precision-landing run,
  or the gate rejects targets as `tracker actively controlling`.

### Rates and latency (upper limits)

| Leg | Value | Basis |
|---|---|---|
| monitor render | ~24-29 fps | `frame_meta` events (35 ms median) and CDP `requestAnimationFrame` sample 118/5003.8 ms on the page (headless run) |
| phone frame bus | 30 fps | camera config; unique frames ~15 fps during captures |
| `6546` emit | ~2.5-3 Hz in obs sample | obs `tm_capture` intervals 333-400 ms |
| `LANDING_TARGET` emit | ~4-8 Hz in LAND | fcb_proxy capture periods 135-265 ms |
| capture -> `6546` | median 15 ms, p95 31 ms, max 45 ms | AN-0202 probe, BOOTTIME |
| capture -> `LANDING_TARGET` | median 21 ms, p95 33 ms, max 56 ms | AN-0202 probe |
| host-side change -> phone camera frame | **<= ~0.78 s** (first visible ~0.58 s) | yaw-step event, see below |
| **monitor -> `6546`** | **<= ~1.2 s** | change->capture bound (~0.78 s) + max obs interval 400 ms + emit/transit ~50 ms |
| **monitor -> `LANDING_TARGET`** | **<= ~1.0 s** | change->capture bound (~0.78 s) + precland detect+gate <= ~150 ms + proxy transit <= ~50 ms |

Event measurement (2026-11-22, seq5): a `CONDITION_YAW` step sent at
host time 1795363223.064 during a GUIDED hover rotated the rendered
down-camera view. The first phone frame with the changed scene was
captured at est. 1795363223.65-3.85 (phone frame-bus `tm` clock, mapped
to host time through the fastest captured `LANDING_TARGET` whose
`time_usec` shares the phone clock — transit spread <= ~25 ms). So a
host-side change reaches the phone camera in <= ~0.78 s end to end,
including command->SITL->telemetry->render->display->exposure. The
pure display->capture part is smaller; the monitor->6546 and
monitor->LT figures add the measured phone pipeline legs on top, so
they are conservative upper bounds.

Note the bound is for the real chain the phone sees. A CDP screencast
of a headless chrome instance renders the same URL but is a separate
render loop — do not time it against the physical display.

### Thermal

- `6545` phone health: 30 deg C at start, 38 deg C after ~17 min.
- `de_perceive/thermal_feed.json` `temp10`: **40.0-41.0 deg C** after
  >30 min of continuous rig runs (active feed, sampled repeatedly).
- Battery 73–76 %, charging, Wi-Fi ~-50 dBm.

### Full user loop

- `camm1` shows online on the comm server beside `quad1` and the
  webclient `GCSWEB_quadcopter` (`./sim ctl -s quadcopter status`).
- A human GCS can send LAND or track commands over the same bus the ops
  use (opmsg 1094/1093).
- AN-0217 makes that loop a repeatable webclient scenario — see
  `Phone-Rig-User-Loop.md` and `droneengage_studio/docs/RIG_DEMO.md`.

### Closed-loop landing video

`/tmp/an0212/closed_loop_landing.mp4` (~56.7 s, 1754x632): the monitor
render beside the phone's real camera view of that same monitor, for
the landing that produced 89 captured msgid-149 frames and a 0.022 m
touchdown error. Attached to AN-0212.

### Evidence index

- `/tmp/an0212/landings.jsonl` — landing series with touchdown errors
- `/tmp/an0212/lt_frames.jsonl`, `/tmp/an0212/lt_video*.jsonl` —
  msgid-149 captures (sysid 50, compid 191; `time_usec` on the phone
  monotonic clock)
- `/tmp/an0212/obs_lat2.jsonl` — live 6546 samples
- `/tmp/an0212/seq5sel/`, `/tmp/an0212/seq5_tm.log` — yaw-step frames
- `/tmp/an0212/camera_registry.json`, `/tmp/an0212/de_mavlink_phone.json`,
  `/tmp/an0212/camm1_caps*.json` — phone config snapshots
- phone journal `6a7aa93c-a423-45d9-8f56-26fd8aa46050.log` — lock run

## Not verified

- No flight. All motion is SITL.
- The phone camera sees LCD pixels, not a real scene — moire and panel
  refresh add noise a real camera on a real drone would not see.
- The `frame_no` strip decodes on the phone side, but only cells 1-14
  are reliable — cells 0 and 15 sit next to the green corner brackets
  and read as mid-levels. Frame identity therefore resolves modulo
  2^14 on those frames, enough for ordering checks but not used for
  the latency bounds above.
