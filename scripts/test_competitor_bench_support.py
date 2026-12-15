# @file_purpose Shared setup of the competitor benchmark unit tests: sys.path, eval file constants, _write helper (split from test_competitor_bench.py)
# @keywords competitor benchmark unittest support helpers sys.path eval opencv
import os
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.join(HERE, "competitor_bench"))

EVAL = os.path.join(HERE, "..", "eval_sets", "opencv.md")


def _write(path, text):
    with open(path, "w") as fh:
        fh.write(text)
