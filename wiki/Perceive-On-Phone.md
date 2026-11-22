# Perceive On Phone — FPS and capture→6546 latency (AN-0201)

`de_perceive` runs as a native module inside the app on a real phone.
It reads frames from the app's frame bus, runs the YOLO ONNX backend,
and publishes one 6546 observation frame per processed frame. A Studio
scenario in `droneengage_studio` (`tests/android/android_perceive_step.yaml`)
drives the unchanged `perceive_step.deop` mission against this phone
unit: the `perceive` step invokes `perceive.configure` on the phone's
`perceive_back` advert, the phone-side obs stream feeds de_comm's
static geo projector, and the step completes from the resulting
`detect.detected` exactly like the Linux mast does in
`tests/sar/p4b10_m_perceive_step.yaml`.

Reference phone: **Huawei MNA-LX9 (nova), Android 12**, Andruav app
15.0.29, de_perceive 1.0.5.0, backend `onnx` (ONNX Runtime Mobile,
XNNPACK CPU EP), model `yolo11n.onnx`, track `confirm_hits: 3`.

## Measured numbers

Input is the headless frame-bus replay (`replay_fps: 10`, 640x480 NV21)
of an MP4 built from the module's own test image
(`droneengage_yolo_ai_generic/test/data/test-image-640x640.jpg`, two
people), because a bench camera sees no real person.

| Metric | Value | How |
|---|---|---|
| Frame-bus production | 12.6 fps (79.3 ms mean interval) | `rate <sock> 40` on the bus socket |
| 6546 obs emission | ~9.5 obs/s (105.3 ms mean period) | bus broadcast sniffer counting matched `mt:6546` |
| **capture→6546 latency** | **144 ms mean, 105–187 ms** (n=285, median 143, stdev 23) | per-obs `now_us - tm_capture` on the phone's CLOCK_BOOTTIME |
| Inference CPU | ~150–360 % of one big core | `ps` on `:de_perceive` while detecting |

"capture" is the producer's `tm_capture` stamped at frame commit, so
the number covers ring lag + preprocess + inference + track + publish +
bus hop to de_comm - all on the same phone clock, nothing estimated.
The lag is inference-bound: at ~9.5 obs/s the module drains the newest
ring slot each iteration and falls ~1–2 commits behind the 12.6 fps
producer.

## Reproduce

1. Feed the bus a person MP4 and keep the module paused for the mission
   (the 'quiet' gate then holds and the obs stream visibly starts at the
   perceive step):
   `de_override/andruav_phone/framebus.config.json` →
   `{"enabled":true,"headless":true,"width":640,"height":480,"fps":15,"slot_count":4,"replay_file":".../an0201_person.mp4","replay_fps":10}`
   and `de_override/de_perceive/de_perceive.config.module.json` →
   `"auto_enable_detection": false`. Force-stop + relaunch the app.
2. Run the scenario:
   `cd droneengage_studio && ./sim try tests/android/android_perceive_step.yaml`
   — 10 PASS, 0 FAIL (run d891cd08, package sha256:46f9ea62…, persons
   detected ~4.5 s after `perceive.configure`, `watch.done` → `OP_END`
   → `perceive.restore`).
3. For ambient numbers set `"auto_enable_detection": true` instead.
   `sniff2 6546 30` on the module bus prints `tm_capture` and
   `lat_ms` per obs; `rate` prints the production fps. Both tiny tools
   live next to `fbpeek`/`fbprobe` in the app's `files/` dir; source in
   the AN-0201 TeamEngage log.
