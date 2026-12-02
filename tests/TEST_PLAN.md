# AISL-A test plan (draft 2026-11-28)

Written to answer the adviser's *PRO2 Testing, Validation, and Demonstration Requirements*
(Dr. Cabatuan, received 2026-11-28, `D:\Downloads\PRO2_Testing_Requirements_and_Test_Matrix.docx`).
The filled-in matrix is `tests/AISL-A_Test_Matrix_DRAFT.docx`, built by
`tests/tools/build_matrix_docx.py` from the same test list as this file.

**Nothing in this plan or in the matrix is a measured result.** The "Actual result", "Status"
and video columns are blank and are filled only from data recorded during the tests.

Pass criteria come from the specific objectives (SO1–SO6) in the latest manuscript
(`Documents/Thesis Manuscripts/...latest.docx`, §1.4.2). Where the SO wording leaves a choice
open (which statistic, what tolerance), this plan proposes one and marks it with **\***. The
team must agree on every \* item **before** running the test (adviser rule A: "Set a
measurable pass criterion before testing"), then remove the \*.

## 0. Before any test

- Record the **version** of everything in `tests/<ID>/<date>_<label>/notes.md`: git commit of
  `THESIS` (`git rev-parse --short HEAD`), app versionName/APK file name, firmware file + date
  flashed, PCB (perfboard or carrier v1), enclosure (V2/V3), phone model + Android version.
- Raw data goes in `tests/<ID>/<date>_<label>/` (see `tests/README.md`). Never edit raw files.
- Film the test as one **unedited** take: glove and phone/PC screen in the same shot, a paper card
  with the Test ID, date and version visible at the start. Write the video timestamp of each test
  into the matrix.
- Failed tests stay in the report: fill "Failed Tests and Corrective Actions", fix, re-run, and
  record the new version.

## 1. Pre-test design check (calculation, not a measurement)

**UT-04 is expected to fail with the parts as designed.** The flex inputs are a divider (flex
sensor to 3V3, 10 kΩ to GND) with a 0.1 µF cap on the ADC node (HANDOFF §8, BOM
`hardware/pcb/v1/fab/BOM.csv`: C1–C5 = 100 nF). The cap sees the two resistors in parallel, so
the cutoff is f_c = 1 / (2π · (R_flex ∥ 10 kΩ) · C):

| R_flex (nominal, not measured) | R_flex ∥ 10 k | f_c with 0.1 µF | with 1 µF | with 2.2 µF |
|---|---|---|---|---|
| 10 k (4.5" sensor, flat) | 5.0 k | 318 Hz | 31.8 Hz | 14.5 Hz |
| 25 k (2.2" sensor, flat) | 7.1 k | 223 Hz | 22.3 Hz | 10.1 Hz |
| 50 k (bent) | 8.3 k | 191 Hz | 19.1 Hz | 8.7 Hz |
| open circuit | 10.0 k | 159 Hz | 15.9 Hz | 7.2 Hz |

So with 0.1 µF the cutoff is **about 160–320 Hz, not ≤ 25 Hz**. To reach ≤ 25 Hz on every
finger needs C ≥ 1.3 µF if any sensor is a 10 k type (C ≥ 0.9 µF for 25 k types). A **2.2 µF
ceramic** in the same 5 mm-pitch disc/radial footprint gives about 7–15 Hz and needs no PCB change.
Side effect for PT-01: a first-order filter delays slow signals by about τ = R·C (2.2 µF × 5–10 k
= 11–22 ms), which counts against the 20 ms latency budget. The team (Paulo for the circuit)
decides the cap value; then UT-04 measures the real R and C values. The resistances above are the
rough figures from HANDOFF §13.12, not from a datasheet or a meter.

## 2. Tests

Format per test: objective · what is tested · procedure and conditions · pass criterion · N ·
tool / data · tooling status.

### SO1: glove and acquisition pipeline

**UT-01 · Flex channels respond (each finger).** Glove worn. Run the app's two-point calibration
(Cal button: open hand 3 s, tight fist 3 s), then record one take. Repeat with a fresh
calibration. Read `flex_calibration.open/closed` from each take JSON.
Pass: every finger changes ≥ 100 counts from open to fist (the app's own acceptance rule,
HANDOFF decision 11), and no finger's saturation flag is set in the open pose. N = 10
calibrations. Tool: `tools/take_stats.py` (prints the per-finger calibrated range).

**UT-02 · IMU detected and live.** Power the glove 10 times. Each time, connect, then rotate the
glove about each axis. Pass: `MPU:OK` on every power-up, MPU-ok bit = 1 in 100 % of packets, all
six axes change when the glove is rotated. N = 10 power-ups. Tool: `tools/glove_log.py
--seconds 20`, `tools/glove_stats.py`.

**UT-03 · Sampling rate.** Glove worn, hand moving normally, host 1 m away. Log 60 s.
Sampling rate = samples the glove made (`seq` steps) / (last − first device timestamp); the
received rate and lost packets (from `seq` gaps) are reported next to it, plus interval mean, SD,
max. Pass: mean sampling rate ≥ 50 Hz. \* Decide before testing whether a
measured 49.9 Hz counts as a pass (the firmware's nominal period is exactly 20 ms, so the result
depends on the ESP32 clock and on stalls). N = 10 runs of 60 s (~30,000 packets). Host: PC with
`tools/glove_log.py`; cross-check `quality.glove_hz` in phone take JSONs with `take_stats.py`.

**UT-04 · Analog low-pass filter cutoff.** Unpowered glove. With a multimeter, measure each 10 kΩ
resistor, each filter cap (capacitance mode), and each flex sensor flat and fully bent. Compute
f_c for each channel at its lowest R_flex ∥ R. Pass: f_c ≤ 25 Hz on all 5 channels. N = 5
channels × 2 bend states. Instrument: name the multimeter model. See §1: fails with 0.1 µF.

**UT-05 · Static-hold variance after calibration.** Glove worn, forearm resting on the table,
hand still. Two-point calibration, then one 4 s take holding each pose: open, half-closed, fist.
Analyse the normalized take (`data_norm/.../*_norm.csv`, flex already scaled so open = 0 and
fist = 1). Pass: \* SD of each finger's normalized flex ≤ 0.02 (= 2 % of the open-to-fist range,
the reading of "≤ 2 % of full-scale range" proposed here) in every take. N = 10 takes per pose.
Tool: `tools/static_hold.py`.

**PT-01 · Sensor read + transmission latency.** (a) Firmware read time: flash the firmware with
`PRINT_TIMING_US = true`, glove streaming, copy 1,000 lines from the USB serial monitor (the
`read_us` value = 5 ADC reads + MPU read). (b) BLE one-way latency ≈ PING/PONG round-trip / 2:
`glove_log.py --ping-every 0.2`, 300 pings per session. Pass: \* p95 of (read time + one-way BLE)
≤ 20 ms. Report N, mean, SD, p95, max of each part. N = 1,000 reads; 300 pings × 3 sessions.
Note: RTT/2 assumes a symmetric link; the analog filter delay (§1) is reported separately.
Phone takes also log `glove.round_trip_latency_session` (cross-check with `take_stats.py`).

**IT-01 · Glove → host packet integrity.** 5-minute session, glove worn, host 1 m away. Pass: every
packet is 29 bytes, 0 malformed packets, the calibrated flag is set after `CAL:DONE`. N = 5
sessions. Tool: `glove_log.py --seconds 300`, `glove_stats.py`.

**EH-01 · BLE link lost and restored.** During a take, switch the host's Bluetooth off for 10 s
(or walk out of range), then back on. Pass: no crash; the take recorded during the loss is not
saved as valid glove data; the glove reconnects \* ≤ 10 s after the link is back (automatically
or with one tap); Start stays blocked until the user recalibrates (decision 11). N = 5.
Video. Tool for the PC version: `glove_log.py --reconnect` logs disconnect/reconnect times.

**EH-02 · Glove power lost mid-take.** Unplug the glove's power during a take, wait 5 s, plug it
back. Pass: app does not crash; the take is aborted or flagged; the glove re-advertises and
re-calibrates on boot; recording resumes after recalibration. N = 5. Video.

**EH-03 · Flex sensor unplugged.** Unplug one flex sensor's JST connector while streaming (one
finger per trial). Pass: that finger's saturation flag (bit 2–6 of `flags`) is set in 100 % of
packets while unplugged, and clears when re-plugged. \* Also check whether the app warns; if not,
record it as a limitation. N = 5 (one per finger).

**EH-04 · Bad calibration rejected.** Do the calibration with a loose fist (fingers only half
closed). Pass: calibration rejected (some finger < 100 counts) and Start stays blocked. N = 5.

### SO2: hand landmark module

**UT-06 · MediaPipe on the phone = MediaPipe on the PC.** Save frames with the app's GPU/CPU
bench, run `MediaPipe/compare_bench.py`. Pass: \* max landmark difference phone CPU vs PC ≤ 1 px.
N = 10 frames.

**UT-07 · Software unit tests (parity, normalization, models).** `:core:test` and
`:app:testDebugUnitTest` (commands in HANDOFF §3). Pass: 100 % of tests pass. N = all tests in
the suite at that commit (record the count). Runs on the PC, no glove needed.

**PT-02 · Frame rate on the phone.** Handheld phone (intended use), signing, normal room light.
Read `quality.fps` from each take JSON. Pass: \* mean ≥ 30 fps over the takes (report the worst
take too). N = 20 takes. Name the phone. Risk: pilot takes ran ~21–28 fps (HANDOFF §5).

**PT-03 / PT-04 / PT-05 · Detection rate in three conditions.** Same as PT-02, in (PT-03) full
light ≥ 500 lux, (PT-04) low light ≤ 50 lux, (PT-05) partial occlusion with ≥ 70 % of the hand
visible. Measure lux at the hand with a named lux meter (a phone lux app is less accurate: say
which one). \* Define the occlusion setup before testing (for example a card of fixed width over
the ring and little finger, photographed for the report). Detection rate = detected frames /
all frames, pooled over the takes (`take_stats.py` prints it). Pass: ≥ 90 % in each condition.
N = 20 takes per condition.

**EH-05 · Hand leaves the frame.** Move the hand out of the frame for ~1 s during a take. Pass: no
crash; those frames are saved with `detected = 0` and `g_valid = 0`; the take's
`quality.detected_frac` shows it. N = 5.

### SO3: dataset

**IT-02 · Camera–glove sync on every take.** For every dataset take, read `quality.glove_matched_frac`
and `quality.glove_max_abs_dt_ms`. Pass: \* 100 % of frames matched and every frame within
10 ms of its glove sample (half the 20 ms glove period). N = all takes. Tool: `take_stats.py`.

**IT-03 · True camera–glove alignment (tap test).** Tap the gloved hand on the table in view; the
IMU spike should line up with the camera frame of contact. Pass: \* |offset| ≤ 1 camera frame
(33 ms at 30 fps). N = 30 taps. Tool **not built yet** (needs a way to find the contact frame).

**UT-08 · Split and augmentation check.** Script over the training split files. Pass: 0 signers in
both the train and the test side of any fold (Stratified Group K-fold); augmentation (time-warp
± 20 %, Gaussian noise σ = 0.01) applied to 0 test samples. N = all folds. Tool **not built yet**
(depends on Andrei's training code).

**ST-01 · Dataset complete.** Count valid takes per sign × signer. Pass: 50 signs × 5 signers ×
60 = 15,000 takes, each with two-point calibration and passing the quality gate. N = 15,000.

**ST-02 · Interpreter verification.** The certified FSL interpreter reviews the takes. Pass: every
take in the final set approved; rejected takes re-recorded. \* Decide whether the interpreter
reviews all takes or a sample, and how many.

### SO4: fusion model on the phone

**UT-09 · Phone model output = PyTorch output.** `SignModelTest` in `:core:test`. Pass: test passes
(Kotlin forward pass equals the PyTorch reference within the test's tolerance). N = every model
× the golden inputs. Note: SO4 says "PyTorch with INT8 quantization"; the app currently runs the
models in plain Kotlin from `.aislm` files with float weights. The team should either change the
SO wording or add INT8; the test checks whatever is deployed.

**UT-10 · Model size.** File size of each deployed model. Pass: ≤ 100 MB. N = 4 configurations.

**ST-03 · Top-1 accuracy, standard conditions.** Held-out test set (signers not seen in training).
Pass: ≥ 85 % top-1. N = test set size (20 % of 15,000 ≈ 3,000).

**ST-04 · Accuracy, worst case (dim + cluttered + 30° offset).** Record a test set in ≤ 50 lux,
cluttered background, camera 30° off-axis (measured with a protractor). Pass: accuracy drop
≤ 15 percentage points vs ST-03. \* N to be decided (for example 10 takes per sign = 500).

**PT-06 · End-to-end latency with breakdown.** Inference screen, the model under test, Live mode,
glove worn and calibrated, handheld. Turn on the **Timing log** switch (top right), sign
continuously, turn it off; copy `files/testlog/<name>/` off the phone (adb command in
`tools/app_timing_stats.py`) and run `app_timing_stats.py <folder>`. Pass: \* the p95 of each part
meets SO4: vision preprocessing (conversion + MediaPipe) ≤ 30 ms, model inference (window build +
model) ≤ 200 ms, output rendering (result ready → screen drawn) ≤ 50 ms, total (camera exposure →
drawn) ≤ 350 ms; sensor acquisition = BLE round trip ÷ 2 (measured by the app at log start and
stop) ≤ 20 ms. \* N ≥ 1,000 results (≈ 5 min of live mode at one result per 0.3 s).
What the log can and cannot see: the total also contains the camera's own delay (exposure → app,
~115–130 ms median on the pilot phones, `capture_to_analyzer`) and the wait for the next live
window (live mode runs every 300 ms, so 0–300 ms), which are not in the SO4 breakdown; the
display adds ~1–2 screen refreshes after the draw (not measured). **Expected risk:** with a 300 ms
live period plus ~125 ms camera delay the total p95 will likely exceed 350 ms; corrective options
are a shorter live period (window build + model showed 15–31 ms per result on the pilot phone,
HANDOFF §14) and reporting the camera delay separately.

**PT-07 · 5-minute continuous run.** Same setup as PT-06, log for ≥ 5 minutes without touching the
phone. Pass: run ≥ 5 min, log closed normally (no crash), app never left the screen, camera frame
drop ≤ 5 % (estimated from gaps in the exposure timestamps at the camera's 30 fps, interruptions
> 1 s counted in), PT-06 limits held. Also reported: glove packets lost, reconnects, BLE RTT at
start and end. N = 5 runs. Command: `app_timing_stats.py <folder> --min-minutes 5
--max-frame-drop-pct 5`.

**EH-06 · No sign / idle hand.** 60 s of resting or random hand movement in live mode. Pass: \* the
app shows no sign (or "no sign") for ≥ 95 % of predictions. Needs the "no sign" class or a
confidence rule (HANDOFF §6 item 7d); expected to fail until then. N = 5 runs.

### SO5: gloss-to-text

**UT-11 · T5 word error rate.** Held-out 1,000 gloss–sentence pairs validated by the interpreter.
Pass: WER ≤ 30 %. N = 1,000.

**IT-04 · Recognizer → T5 → screen.** \* 20 scripted sign sequences in live mode. Pass: a sentence
is shown for 20/20 sequences, no crash.

**ST-05 · TTS intelligibility.** 5 non-signing evaluators rate TTS sentences 1–5. Pass: mean
≥ 4/5. \* Number of sentences per evaluator to be decided (for example 20).

### SO6: ablation

**ST-06 · Four configurations compared.** (a) glove-only, (b) vision-only, (c) early fusion,
(d) late fusion, same splits, hyperparameters from 5-fold CV on the training set. Report
accuracy, F1, inference latency each. Pass: McNemar's test p < 0.05 for late fusion vs each
unimodal model, with late fusion more accurate. N = test set.

### General objective: whole system

**ST-07 · Live translation, handheld.** Signer wears the glove, holds the phone, signs each of the
50 signs. Pass: ≥ 85 % correct (SO4) and text shown within 350 ms (GO). \* N = 50 signs × 3
signers × 2 reps. Video.

### Regression

**RT-01 · Software core set.** After every code change: UT-07 + UT-09 (+ regenerate golden files
if the normalization changed). Pass: 100 % pass. Record the commit.

**RT-02 · Hardware core set.** After every firmware, PCB or enclosure change: UT-03, PT-01 (b) and
UT-05 with N = 3 each. Pass: same criteria as the full tests. Record the firmware version.

## 3. Tooling status (2026-11-28)

| Tool | Status |
|---|---|
| `tools/take_stats.py` (take JSON → per-take table + N/mean/SD/min/max) | Written; run on the 2026-10-28 pilot takes only to check that it works (those numbers are **not** test results: old version, not test conditions) |
| `tools/static_hold.py` (UT-05) | Written; run on pilot `_norm.csv` signing takes only to check that it works |
| `tools/glove_stats.py` | Written; checked on a synthetic log with known answers (rate 50.000 Hz, 2 lost, 1 malformed, 2.0 s reconnect, p95 = numpy-style interpolation): all correct |
| `tools/glove_log.py` (UT-02/03, PT-01 b, IT-01, EH-01) | Written; run with no glove powered: scans, reports "not found", writes the files. **Connecting and logging not yet run against the real glove** |
| Firmware `PRINT_TIMING_US` flag (PT-01 a) | Added, off by default; compiles with the flag off and on (arduino-cli, `esp32:esp32:esp32`); **not flashed** |
| `tools/build_matrix_docx.py` | Builds `tests/AISL-A_Test_Matrix_DRAFT.docx` from the adviser's template (checked by rendering through Word) |
| App timing log (PT-06, PT-07): "Timing log" switch on the Inference screen, `android/app/.../TestLog.kt` | Built 2026-11-28; unit tests pass on the PC (file layout, derived times, switch on/off); APK built; **not yet run on a phone** (none was connected) |
| `tools/app_timing_stats.py` (PT-06, PT-07) | Written; checked on a synthetic log with known answers (3 dropped frames = 1.24 %, 2 s interruption counted separately, p95 interpolation, glove loss 0.99 %): all correct |
| Tap-test analysis (IT-03) | Not built |
| Split / augmentation check (UT-08) | Not built (needs the training code) |
