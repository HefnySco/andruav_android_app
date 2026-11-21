#!/usr/bin/env python3
"""
Write a de_precland landing-target.json for a phone screen target
(AN-0208).

The phone's phone.show_marker action reports the physical edge of the
drawn marker as size_mm (see wiki/Screen-Landing-Target.md). This tool
turns that number into a single-marker layout:

  - one marker entry, centred at the target-frame origin;
  - object_points: the four marker corners in METERS, in the same
    corner order the stock landing-target.json uses (top-left,
    top-right, bottom-right, bottom-left with +x right and +y up).

Usage:
    mk_screen_layout.py --family tag36h11 --id 0 --size-mm 56.0 \
        [--position-mm X,Y,Z] [--out landing-target.json]

Print the layout to stdout or write it to --out. Copy the result to the
de_precland unit's landing-target.json (or merge the marker entry into
an existing board layout).
"""

import argparse
import json
import sys


def main():
    ap = argparse.ArgumentParser(description=__doc__,
                                 formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--family", required=True,
                    help="tag family shown on the screen (e.g. tag36h11)")
    ap.add_argument("--id", type=int, required=True, dest="marker_id",
                    help="marker id shown on the screen")
    ap.add_argument("--size-mm", type=float, required=True,
                    help="the drawn marker edge in mm, as show_marker reported")
    ap.add_argument("--position-mm", default="0,0,0",
                    help="marker centre in the target frame, mm (x,y,z)")
    ap.add_argument("--out", default="-",
                    help="output file path, or - for stdout")
    args = ap.parse_args()

    if args.size_mm <= 0:
        ap.error("--size-mm must be positive")

    try:
        px, py, pz = (float(v) for v in args.position_mm.split(","))
    except ValueError:
        ap.error("--position-mm must be X,Y,Z in mm")

    # corners in meters around the marker centre: TL, TR, BR, BL
    half = args.size_mm / 2000.0
    cx, cy = px / 1000.0, py / 1000.0
    corners = [
        [cx - half, cy + half, pz / 1000.0],
        [cx + half, cy + half, pz / 1000.0],
        [cx + half, cy - half, pz / 1000.0],
        [cx - half, cy - half, pz / 1000.0],
    ]

    layout = {
        "target_num": 0,
        "markers": [{
            "family": args.family,
            "id": args.marker_id,
            "size_mm": args.size_mm,
            "position_mm": {"x": px, "y": py, "z": pz},
            "orientation_quat": {"w": 1, "x": 0, "y": 0, "z": 0},
            "object_points": corners,
        }],
    }

    text = json.dumps(layout, indent=2) + "\n"
    if args.out == "-":
        sys.stdout.write(text)
    else:
        with open(args.out, "w") as fh:
            fh.write(text)
        print("wrote", args.out, file=sys.stderr)


if __name__ == "__main__":
    main()
