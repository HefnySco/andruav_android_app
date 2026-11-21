# Screen Landing Target (AN-0208)

The phone screen can be a precision-landing target. A ground phone shows
a full-screen marker tag; a vehicle phone or module running `de_precland`
finds it with its downward camera and lands on it.

## The bus surface

Two actions in the `phone` namespace, next to the existing output
resources (AN-0107):

| Action | Params | Result |
|---|---|---|
| `phone.show_marker` | `family` (string, required), `id` (int, required), `size_mm` (number, optional) | `{family, id, marker_px, size_mm}` |
| `phone.hide_marker` | none | `{hidden: true}` |

- `family`: one of `tag36h11`, `DICT_4X4_50`, `DICT_5X5_100`
  (the compare is case-insensitive). `tag36h11` matches the stock
  de_precland `landing-target.json` board.
- `id`: the marker index inside the family; the invoke errors when it
  is out of range (tag36h11 has 587 ids, `DICT_4X4_50` has 50,
  `DICT_5X5_100` has 100).
- `size_mm`: the largest marker edge the caller allows, in mm. Absent
  means "as large as the screen fits".
- The result `size_mm` is the **physical edge of the drawn marker**
  (data grid + black border), computed from the panel's `xdpi`.
  `marker_px` is the same edge in pixels. These are the numbers the
  layout tool needs.

The screen goes to full brightness, stays on, and shows the tag even on
a locked phone (same mechanism as the screen strobe). One white cell of
quiet zone is kept around the tag - a tag that fills the screen
edge-to-edge never resolves in the detector.

Example, on the bus (`bus_agent.py invoke` over de_comm):

    invoke phone show_marker '{"family":"tag36h11","id":0}'
    -> {"family":"tag36h11","id":0,"marker_px":976,"size_mm":56.0}

`show_marker` and the screen strobe share the same full-screen
activity: a marker launch while the strobe runs replaces the strobe
view, and a strobe launch while the marker shows replaces the marker.
`hide_marker` is idempotent and never kills a running strobe.

## Making the de_precland layout for the screen

de_precland reads `landing-target.json`: per marker it needs `family`,
`id`, `position_mm` (the marker centre in the target frame, mm) and
`object_points` (the four tag corners in the target frame, **meters**).

`wiki/tools/mk_screen_layout.py` writes that file from the numbers
`show_marker` reports:

    python3 mk_screen_layout.py --family tag36h11 --id 0 --size-mm 56.0 \
        --out landing-target.json

Steps:

1. On the ground phone, invoke `show_marker` and note the `size_mm` in
   the reply (or pass `size_mm` and read the value the phone settled
   on).
2. Run `mk_screen_layout.py` with the family, id and that `size_mm`.
3. Copy the result to the vehicle unit as its `landing-target.json`,
   or merge the marker entry into an existing multi-marker board.

A single marker centered at the origin (`position_mm 0,0,0`) is the
usual case for a phone lying flat under the vehicle. Use
`--position-mm X,Y,Z` when the screen marker is offset inside a bigger
board frame.

Note on brightness and glare (AN-0194 open question): a screen at full
brightness saturates nearby; when the vehicle is high, the tag can be
small on the sensor. Keep the phone out of direct sun, prefer a bigger
marker (leave `size_mm` out) and keep the camera exposure sane.
