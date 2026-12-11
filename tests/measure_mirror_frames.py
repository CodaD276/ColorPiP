"""Decode ColorPiP's 10-bit frame chart and complementary scan line on both surfaces."""
import argparse
import json
from pathlib import Path

import cv2
import numpy as np


def frame_id(image, right):
    height, width, _ = image.shape
    xs = ((np.arange(16) + 0.5) * width / 32 + right * width / 2).astype(int)
    upper = image[height // 3, xs, 1]
    lower = image[height * 2 // 3, xs, 1]
    if not np.all((upper < 48) | (upper > 207)) or not np.all((lower < 48) | (lower > 207)):
        return None
    bits = upper > 128
    if np.any(bits == (lower > 128)) or bits[:2].tolist() != [True, False]:
        return None
    if bits[-4:].tolist() != [False, True, False, True]:
        return None
    return sum(int(bit) << i for i, bit in enumerate(bits[2:12]))


def measure(path):
    capture = cv2.VideoCapture(str(path))
    ids, seen, mismatch = set(), set(), set()
    pairs = 0
    while True:
        ok, frame = capture.read()
        if not ok:
            break
        left = frame_id(frame, False)
        if left is None:
            continue
        seen.add(left)
        right = frame_id(frame, True)
        if right is not None:
            pairs += 1
            ids.add(left)
            if left != right:
                mismatch.add((left, right))
    capture.release()
    return dict(source_ids=len(seen), paired_distinct_ids=len(ids), recorded_pairs=pairs,
                mismatch_pairs=sorted(mismatch), paired_coverage=len(ids) / max(1, len(seen)))


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("videos", nargs="+", type=Path)
    args = parser.parse_args()
    print(json.dumps({p.name: measure(p) for p in args.videos}, indent=2))
