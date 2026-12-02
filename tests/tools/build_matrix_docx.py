#!/usr/bin/env python3
"""Fill the adviser's PRO2 test-matrix template with the AISL-A test plan.

    python tests/tools/build_matrix_docx.py            (from THESIS/)

Input : tests/template/PRO2_Testing_Requirements_and_Test_Matrix.docx (adviser's file, untouched)
Output: tests/AISL-A_Test_Matrix_DRAFT.docx

Only PLANNED columns are filled: Test ID, Objective, Test case, Procedure, Expected result,
planned N, evidence folder. "Actual result", "Status" and video times stay EMPTY: they are
filled by hand from measured data only. Detailed procedures: tests/TEST_PLAN.md (keep the two
in step: same IDs, same criteria). '*' = criterion proposed by the team's reading of the SO
wording; agree on it before testing.

Needs python-docx (pip install python-docx).
"""
import copy
import sys
from pathlib import Path

import docx
from docx.oxml.ns import qn
from docx.shared import Pt

HERE = Path(__file__).resolve().parent
TEMPLATE = HERE.parent / "template" / "PRO2_Testing_Requirements_and_Test_Matrix.docx"
OUT = HERE.parent / "AISL-A_Test_Matrix_DRAFT.docx"

GROUP = "AISL-3-2526-C5"
TITLE = ("A Wearable-Vision Fusion System for Real-Time FSL Sign Recognition Using a CNN-LSTM "
         "Architecture with Gloss-to-Text Post-Processing")
NOTE = ("DRAFT test plan, 2026-11-28. Only planned columns are filled. Actual result, Status and "
        "Evidence video times are filled only from recorded data. N = planned number of trials. "
        "* = criterion proposed by the team from the SO wording, to be agreed before testing. "
        "Full procedures, instruments and tools: tests/TEST_PLAN.md in the project repository.")

# (id, objective, test case, procedure and conditions, expected result / pass criterion, N)
TESTS = [
    ("UT-01", "SO1", "Flex channels respond (each finger)",
     "Glove worn; app two-point calibration (open hand 3 s, tight fist 3 s); read flex_calibration from the take JSON",
     "Every finger changes ≥ 100 counts open → fist; no saturation flag in the open pose", "10 calibrations"),
    ("UT-02", "SO1", "IMU detected and live",
     "Power up, connect, rotate the glove about each axis; glove_log.py 20 s",
     "MPU:OK on every power-up; MPU-ok bit in 100 % of packets; all 6 axes respond", "10 power-ups"),
    ("UT-03", "SO1", "Sampling rate",
     "Glove worn, hand moving, host 1 m away; glove_log.py 60 s; rate from device timestamps",
     "Mean rate ≥ 50 Hz* (also report interval SD, max gap, lost packets)", "10 × 60 s"),
    ("UT-04", "SO1", "Analog low-pass filter cutoff",
     "Multimeter: each 10 kΩ resistor, each cap, each flex sensor flat and bent; f_c = 1/(2π (R_flex ∥ R) C)",
     "f_c ≤ 25 Hz on all 5 channels", "5 ch × 2 states"),
    ("UT-05", "SO1", "Static-hold variance after calibration",
     "Forearm on table, hand still; one 4 s take each: open, half-closed, fist; static_hold.py on _norm.csv",
     "SD of normalized flex ≤ 0.02 (2 % of open-to-fist range)*, every finger, every take", "10 takes × 3 poses"),
    ("PT-01", "SO1", "Sensor read + BLE latency",
     "(a) firmware PRINT_TIMING_US read time; (b) PING/PONG round trip ÷ 2 (glove_log.py --ping-every 0.2)",
     "p95 of read time + one-way BLE ≤ 20 ms*", "1,000 reads; 300 pings × 3"),
    ("IT-01", "SO1", "Glove → host packet integrity",
     "5-min stream, glove worn, host 1 m away; glove_log.py --seconds 300",
     "Every packet 29 bytes; 0 malformed; calibrated flag set after CAL:DONE", "5 × 5 min"),
    ("EH-01", "SO1", "BLE link lost and restored",
     "Host Bluetooth off for 10 s during a take, then back on",
     "No crash; take during the loss not saved as valid; reconnects ≤ 10 s*; Start blocked until recalibrated", "5"),
    ("EH-02", "SO1", "Glove power lost mid-take",
     "Unplug glove power during a take, wait 5 s, plug back in",
     "No crash; take aborted or flagged; glove re-advertises and recalibrates; recording resumes", "5"),
    ("EH-03", "SO1", "Flex sensor unplugged",
     "Unplug one finger's JST connector while streaming",
     "That finger's saturation flag set in 100 % of packets; clears when plugged back", "5 (1 per finger)"),
    ("EH-04", "SO1", "Bad calibration rejected",
     "Calibrate with a loose, half-closed fist",
     "Calibration rejected (a finger < 100 counts); Start stays blocked", "5"),
    ("UT-06", "SO2", "MediaPipe on phone = on PC",
     "Same saved frame through the phone (CPU) and the PC; compare_bench.py",
     "Max landmark difference ≤ 1 px*", "10 frames"),
    ("UT-07", "SO2–SO4", "Software unit tests",
     ":core:test and :app:testDebugUnitTest on the PC",
     "100 % pass (record test count and commit)", "all tests"),
    ("PT-02", "SO2", "Frame rate on the phone",
     "Handheld phone, signing, normal room light; quality.fps from each take JSON (take_stats.py)",
     "Mean ≥ 30 fps* (report the worst take)", "20 takes"),
    ("PT-03", "SO2", "Detection rate, full light",
     "≥ 500 lux at the hand (named lux meter), handheld, signing",
     "Detected frames ÷ all frames ≥ 90 %", "20 takes"),
    ("PT-04", "SO2", "Detection rate, low light",
     "≤ 50 lux at the hand, otherwise as PT-03", "Detected frames ÷ all frames ≥ 90 %", "20 takes"),
    ("PT-05", "SO2", "Detection rate, partial occlusion",
     "Standard occluder*, ≥ 70 % of the hand visible, otherwise as PT-03",
     "Detected frames ÷ all frames ≥ 90 %", "20 takes"),
    ("EH-05", "SO2", "Hand leaves the frame",
     "Hand out of frame for ~1 s during a take",
     "No crash; those frames saved with detected = 0 and g_valid = 0; shown in detected_frac", "5"),
    ("IT-02", "SO3", "Camera–glove sync, every take",
     "glove_matched_frac and glove_max_abs_dt_ms from every take JSON (take_stats.py)",
     "100 % of frames matched; every frame ≤ 10 ms from its glove sample*", "all takes"),
    ("IT-03", "SO3", "True alignment (tap test)",
     "Tap the gloved hand on the table in view; IMU spike vs camera frame of contact",
     "|offset| ≤ 1 camera frame (33 ms)*", "30 taps"),
    ("UT-08", "SO3", "Split and augmentation check",
     "Script over the train/test split files of every fold",
     "0 signers on both sides of any fold; augmentation (± 20 % time-warp, σ = 0.01 noise) on 0 test samples", "all folds"),
    ("ST-01", "SO3", "Dataset complete",
     "Count valid takes per sign × signer",
     "50 × 5 × 60 = 15,000 takes, all calibrated and passing the quality gate", "15,000"),
    ("ST-02", "SO3", "Interpreter verification",
     "Certified FSL interpreter reviews the takes",
     "Every take in the final set approved; rejected takes re-recorded", "all or sample*"),
    ("UT-09", "SO4", "Phone model = PyTorch model",
     "SignModelTest on the golden inputs",
     "Kotlin output equals PyTorch within the test tolerance", "4 models"),
    ("UT-10", "SO4", "Model size",
     "File size of each deployed model", "≤ 100 MB", "4 models"),
    ("ST-03", "SO4", "Top-1 accuracy, standard conditions",
     "Held-out test set, signers not seen in training", "≥ 85 % top-1", "≈ 3,000"),
    ("ST-04", "SO4", "Accuracy, worst case",
     "≤ 50 lux + cluttered background + camera 30° off-axis (protractor)",
     "Drop ≤ 15 percentage points vs ST-03", "500*"),
    ("PT-06", "SO4", "End-to-end latency",
     "App Timing log switch, live mode, glove worn, handheld; app_timing_stats.py",
     "Total ≤ 350 ms; sensor ≤ 20, vision ≤ 30, inference ≤ 200, render ≤ 50 ms (p95*)", "≥ 1,000*"),
    ("PT-07", "SO4", "5-minute continuous run",
     "Timing log for ≥ 5 min, live mode, glove worn, handheld, phone untouched",
     "Camera frame drop ≤ 5 %; no crash; app never left; PT-06 limits held", "5 runs"),
    ("EH-06", "SO4", "Idle hand / no sign",
     "60 s of resting or random hand movement in live mode",
     "“No sign” for ≥ 95 % of predictions*", "5 runs"),
    ("UT-11", "SO5", "T5 word error rate",
     "Held-out gloss–sentence pairs validated by the interpreter", "WER ≤ 30 %", "1,000 pairs"),
    ("IT-04", "SO5", "Recognizer → T5 → screen",
     "Scripted sign sequences in live mode", "A sentence shown for every sequence; no crash", "20*"),
    ("ST-05", "SO5", "TTS intelligibility",
     "5 non-signing evaluators rate TTS sentences from 1 to 5", "Mean rating ≥ 4/5", "5 × 20*"),
    ("ST-06", "SO6", "Ablation of 4 configurations",
     "Glove-only, vision-only, early fusion, late fusion; same splits; 5-fold CV hyperparameters",
     "Accuracy, F1, latency reported; McNemar p < 0.05 for late fusion vs each unimodal", "test set"),
    ("ST-07", "GO", "Live translation, handheld",
     "Signer wears the glove, holds the phone, signs each of the 50 signs",
     "≥ 85 % correct; text shown ≤ 350 ms", "50 × 3 signers × 2*"),
    ("RT-01", "All", "Software core set (regression)",
     "After every code change: UT-07 and UT-09", "100 % pass; commit recorded", "each change"),
    ("RT-02", "SO1", "Hardware core set (regression)",
     "After a firmware, PCB or enclosure change: UT-03, PT-01 (b), UT-05",
     "Same criteria as the full tests; firmware version recorded", "3 each"),
]

# objective -> (target, test IDs); measured result / status / video stay empty
OBJECTIVES = [
    ("SO1", "≥ 50 Hz; filter ≤ 25 Hz; static hold ≤ 2 % of full scale; read + link ≤ 20 ms",
     "UT-01–05, PT-01, IT-01, EH-01–04, RT-02"),
    ("SO2", "≥ 30 fps; detection ≥ 90 % at ≥ 500 lux, ≤ 50 lux and ≥ 70 % visible",
     "UT-06, UT-07, PT-02–05, EH-05"),
    ("SO3", "15,000 synced takes (50 × 5 × 60), interpreter-verified, group split, train-only augmentation",
     "IT-02, IT-03, UT-08, ST-01, ST-02"),
    ("SO4", "≥ 85 % top-1; ≤ 15 pp worst-case drop; ≤ 100 MB; ≤ 350 ms; ≤ 5 % frame drop over 5 min",
     "UT-09, UT-10, ST-03, ST-04, PT-06, PT-07, EH-06"),
    ("SO5", "WER ≤ 30 % on 1,000 pairs; TTS rating ≥ 4/5 (5 evaluators)", "UT-11, IT-04, ST-05"),
    ("SO6", "Late fusion better than each unimodal model, McNemar α = 0.05", "ST-06"),
    ("GO", "50 FSL signs recognized live, text within 350 ms", "ST-07"),
]


def set_cell(cell, text, bold=False):
    """Replace a cell's text, keeping the template's 9 pt run size."""
    paras = cell.paragraphs
    for p in paras[1:]:
        p._p.getparent().remove(p._p)
    p = paras[0]
    for r in list(p.runs):
        r._r.getparent().remove(r._r)
    run = p.add_run(text)
    run.font.size = Pt(9)
    run.bold = bold


def find_para(doc, startswith):
    for p in doc.paragraphs:
        if p.text.startswith(startswith):
            return p
    sys.exit(f"template changed: no paragraph starting with {startswith!r}")


def main():
    doc = docx.Document(str(TEMPLATE))

    # Header line: Group / Title / Version
    head = find_para(doc, "Group:")
    runs = head.runs
    runs[1].text = GROUP + "   "
    runs[3].text = TITLE + "   "
    # runs[5] (version) stays blank: the version is recorded per test

    # Note under the prefix line
    prefix = find_para(doc, "Test ID prefixes")
    note = copy.deepcopy(prefix._p)
    prefix._p.addnext(note)
    note_runs = note.findall(qn("w:r"))
    for r in note_runs[1:]:
        note.remove(r)
    note_runs[0].find(qn("w:t")).text = NOTE
    rpr = note_runs[0].find(qn("w:rPr"))
    rpr.insert(0, rpr.makeelement(qn("w:i"), {}))

    # Remove the examples (paragraph + table), as the template asks
    examples = find_para(doc, "Examples (delete before submitting)")
    ex_table = examples._p.getnext()
    assert ex_table.tag == qn("w:tbl"), "examples table not where expected"
    ex_table.getparent().remove(ex_table)
    examples._p.getparent().remove(examples._p)

    # Test matrix: replace the template's blank rows with one row per test
    tables = doc.tables
    matrix, summary = tables[0], tables[1]
    assert matrix.rows[0].cells[0].text.strip() == "Test ID"
    blank = copy.deepcopy(matrix.rows[1]._tr)
    for row in list(matrix.rows)[1:]:
        matrix._tbl.remove(row._tr)
    for tid, obj, case, proc, expect, n in TESTS:
        tr = copy.deepcopy(blank)
        matrix._tbl.append(tr)
        cells = matrix.rows[-1].cells
        evidence = f"tests/{tid}/"
        for c, text in zip(cells, [tid, obj, case, proc, expect, "", n, "", evidence]):
            set_cell(c, text, bold=(c is cells[0]))

    # Objectives summary: fill target + test IDs, add SO6 and GO rows
    assert summary.rows[0].cells[0].text.strip() == "Objective"
    blank = copy.deepcopy(summary.rows[1]._tr)
    for row in list(summary.rows)[1:]:
        summary._tbl.remove(row._tr)
    for obj, target, ids in OBJECTIVES:
        summary._tbl.append(copy.deepcopy(blank))
        cells = summary.rows[-1].cells
        for c, text in zip(cells, [obj, target, "", ids, "", ""]):
            set_cell(c, text, bold=(c is cells[0]))

    doc.save(str(OUT))
    print(f"wrote {OUT} ({len(TESTS)} tests, {len(OBJECTIVES)} objectives)")


if __name__ == "__main__":
    main()
