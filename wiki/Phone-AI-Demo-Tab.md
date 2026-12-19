# Phone AI Demo tab — perception, heat pause, saved state (AN-0264/0266/0267, 15.1.21)

The **Demo** tab on the PHONE screen (`PhoneAiFragment`) controls the
native AI modules on the phone: `de_perceive`, `de_precland` and
`de_tracker`. This page gives the rows, how each row reaches the module
config, and the rules that decide whether the phone or the webclient wins.

The webclient side (EYE, CHIP, TRACK, class list, thermometer, with fake
camera scenario pictures) is in the webclient repo:
`droneengage_webclient_react/wiki/AI_Eye_Chip_Scenarios.md`. The user page
is `andruav_wiki/source/andruav-de-native.rst` ("The Demo Tab") and
`de-module-perceive.rst`.

<img src="images/andruav_demo_perception.jpeg" height="520" alt="Demo tab - Perception card"> <img src="images/andruav_demo_tracker.jpeg" height="520" alt="Demo tab - Precision Landing and Tracker cards">

*Huawei MNA-LX9, Andruav 15.1.21, 2026-12-19. Perception is disabled in
this picture; the tracker runs.*

## Rows

| Card | Row | Preference | Module config |
|---|---|---|---|
| each | ENABLE | module enable | a disabled module never starts; with all three disabled the frame bus releases the camera (the torch works again) |
| each | AUTO-START | module auto-start | starts with the native stack |
| Perception | FIRST START | `Preference.getPerceiveDefaultMode` (Off / All / List) + `getPerceiveDefaultClasses` | `DeConfigGenerator`: Off → `auto_enable_detection:false`; All → `true`, `auto_enable_classes:[]`; List → `true`, the labels (an empty list = All) |
| Perception | HEAT PAUSE | `getPerceiveThermalPauseFrom` (Critical 4 / Emergency 5 / Never 7) | `seedThermalPauseFrom` → `thermal.pause_from`; a change restarts the AI |
| Tracker | LOCK ZOOM | tracker lock zoom | the video zooms on the locked target |
| Tracker | ALGORITHM | `getTrackerAlgorithm` (KCF 2 / CSRT 7 / MIL 1 / Auto -1) | `DeConfigSync` regenerates the config and restarts `de_tracker` |

## Who wins: the phone or the webclient

`de_perceive` (2.0.6+, GL-0498) saves the last web choice in
`files/de_perceive/de_perceive.local` (plain JSON):

- `perceive_detecting` — int, detection on/off;
- `perceive_classes` — the encoded class list; empty = every class.

At start, **a saved state wins over the config default** that FIRST START
writes. Thus, before 15.1.21, a FIRST START list was ignored after any web
change: the web list (often "every class") came back at each start.

Rules (15.1.21):

1. A change of the FIRST START mode, or OK in its class dialog, calls
   `DeConfigGenerator.clearPerceiveSavedState(context)` **before** the
   preference write. It removes only the two keys
   (`withoutPerceiveSavedState`; other keys stay). The next start applies
   the phone choice. Cancel keeps everything.
2. **reset to default** in the webclient class list sends
   `perceive.restore`: the module applies the config default and clears its
   saved state itself.
3. The webclient never sends an empty class list to stop detection; it
   sends `{detecting:false}` (an empty list means every class).

Tests: `DeConfigGeneratorTest` —
`withoutPerceiveSavedStateDropsOnlyThePerceiveKeys`,
`withoutPerceiveSavedStateIgnoresAFileWithNoSavedState`,
`clearPerceiveSavedStateRewritesTheLocalFile`.

## Tracker AI driver (the web CHIP)

`de_tracker` (1.10.35+) saves `ai_priority` in `de_tracker.local` when the
web CHIP toggles it (`TrackingTarget_ACTION_TRACKING_AI_DRIVER_ENABLED` /
`_DISABLED`). The log shows `Write internal config file: de_tracker.local`.
The CHIP needs a running `de_perceive` with the EYE on; else the web shows
it grey.

## Heat

The heat governor of `de_perceive` reads the Android thermal status
(0 none … 6 shutdown). Levels 2, 3 and 4+ process 1 frame in 2, 3 and 4.
From `pause_from` the AI pauses (log: `thermal: critical (4) -> step 4
frame_stride=1 paused=true`).

The reference Huawei reports **critical (4) at about 39–40 °C**. With HEAT
PAUSE = Critical, the AI pauses about 5 s after each start in a warm room or
a closed case, and the web EYE goes grey ("thermal hold (critical)"). For
long tests use Emergency or Never.

The webclient thermometer shows the de_perceive heat level. Its
"temperature: not sent by the unit" line is normal on the DE phone build:
only the legacy Java websocket client sends the POW battery temperature.

## Phone checks (human)

1. HEAT PAUSE = Never. FIRST START = List, select `cat`, OK.
2. Start Perception. The web list shows only `cat` ticked.
3. Web: **unselect all**, then tick `dog`. The EYE comes on with only `dog`.
4. Press the CHIP. It goes green.

Steps 1–4 passed on the Huawei on 2026-12-19 (15.1.21, webclient
`da98609d`). Not yet checked by a human: the CHIP stays green after a
`de_tracker` restart.
