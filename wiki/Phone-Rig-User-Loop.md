# Phone rig — the human-GCS user loop

AN-0217. A human operator flies the bench phone rig through the
webclient: roster check, track command on the rendered `walker`, and a
precision landing through phone-generated `LANDING_TARGET`. The full
repeatable scenario — server setup, commands, webclient steps, pass
criteria, and the video shot list — lives in
`droneengage_studio/docs/RIG_DEMO.md`. This page covers the phone side
only. Rig internals: `droneengage_studio/docs/PHONE_RIG.md`. Measured
evidence: `Phone-Rig-Proof.md`.

## What the phone contributes

- Unit `camm1` registers on the sim's comm server in the **same team**
  as the human's GCS account. A unit in another team never reaches the
  webclient roster.
- The webclient roster exposes three capabilities the demo drives:
  `perceive_back` (the back-camera `de_perceive` detector),
  `visual_tracker_back` (`de_tracker` on that camera), and
  `precision_landing` (`de_precland`).
- The human's lock command lands as a `visual_tracker.lock` invoke.
  The tracker reports the held id as `trk:<id>` in its capability
  state.
- The human's landing command opens the `de_mavlink` gate while the
  precland status is locked. The phone then emits MAVLink
  `LANDING_TARGET` (msgid 149) into SITL serial5 through `fcb_proxy`.

## Phone setup for the demo

1. App settings: unit name `camm1`, Mission Server = bench host comm
   server, login = the unit account in the GCS team.
2. Modules up: `de_comm`, `de_mavlink`, `de_perceive`, `de_tracker`,
   `de_precland` — the same stack `Phone-Rig-Proof.md` lists.
3. `de_mavlink` FC target points at the bench host's `fcb_proxy`
   listen port (rig default 20017) so `LANDING_TARGET` reaches SITL
   serial5.
4. Seat the phone square to the monitor; all four green corner
   brackets inside the camera frame. Lock exposure and focus.
5. Calibrate `de_precland` against the monitor checkerboard (key `C`)
   once per seating.
6. Battery allow list + charger for runs longer than a few minutes.

## What a good run looks like on the phone

- `6546` person observations flow while `quad1` flies over the field.
- `visual_tracker_back` state shows `lock=trk:<id>` for the dwell.
- `precision_landing` state shows `locked` → `stabilized` over the
  pad, and `fcb_proxy` logs msgid-149 frames at ~4–8 Hz during the
  descent.
