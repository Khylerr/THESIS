# AISL-A — Project Handoff (read this first)

> **For any AI or person picking this up (Codex or any other AI assistant, Sol, teammates):** this file is the
> single source of truth for what exists, how to run it, what was decided and why, and what's
> next. **Update it whenever you make progress** (status, decisions, changelog at the bottom).
> Keep it short and factual; dates as YYYY-MM-DD.

Last updated: 2026-12-02

---

## 1. Project in one paragraph

Undergrad thesis (group AISL-3-2526-C5, adviser Dr. Melvin K. Cabatuan, team lead JP = Juan
Porferio S. Napiza): **AISL-A**, a wearable-vision fusion system for real-time **Filipino Sign
Language (FSL)** recognition. Inputs: a camera running **MediaPipe Hands** (21 landmarks × x,y,z)
plus a **sensor glove** on the signing (right) hand: ESP32 + 5 flex sensors + MPU6050 IMU,
streaming over **BLE at 50 Hz**. Model (to be trained): 1D-CNN-BiLSTM (after Lu et al., 2023) →
gloss → fine-tuned T5 gloss-to-text. **Scope limitation: one-handed signs only.** End product is
like "Google Translate for signers": the user holds the phone in one hand (front camera) and
signs with the gloved hand. JP prefers casual, direct replies and confident decisions.

## 2. Repository map (`THESIS/`, git, branch `android-app`)

| Path | What |
|---|---|
| `MediaPipe/fslRecorder.py` | Desktop take recorder (webcam + MediaPipe + BLE glove). 3 s countdown, 4 s takes, CSV + JSON per take. Run in the venv. |
| `MediaPipe/aisl_norm.py` | Shared config loader + **cross-device normalization** (spec v3). No pandas/numpy. |
| `MediaPipe/normalize_takes.py` | `data/<signer>/*.csv` → `data_norm/<signer>/*_norm.csv` (training input). |
| `MediaPipe/make_golden.py` | Generates `shared/golden/` from the real Python/pandas code (reference for Kotlin tests). |
| `MediaPipe/compare_bench.py` | Runs PC MediaPipe on a frame saved by the app's GPU test and compares landmarks. |
| `MediaPipe/ble_check.py` | BLE glove diagnostics (desktop). |
| `MediaPipe/hand_landmarker.task` | **The** MediaPipe model (sha256 `fbc2a300…7cde1`). Used by desktop AND app. |
| `MediaPipe/data/S01/` | Pilot takes (old model — see §7). |
| `shared/mediapipe_config.json` | MediaPipe settings for BOTH platforms (version, model hash, thresholds, `num_hands`). |
| `shared/golden/` | Reference outputs; Kotlin `GoldenTest` must reproduce them bit for bit. |
| `android/` | Kotlin app: `:core` (pure Kotlin, parity-tested) + `:app` (CameraX, MediaPipe Tasks, BLE, UI). Two screens: recorder (`MainActivity`) and **Inference** (`InferenceActivity`, 2026-11-20, §14; its "Timing log" switch writes test logs via `TestLog.kt`, §15.4). See `android/README.md`. |
| `models/` | Sign classifiers (2026-11-20, §14): the four PyTorch checkpoints from Andrei in `checkpoints/`, `export_models.py` (→ `shared/models/*.aislm`), `make_model_golden.py` (PyTorch reference for the Kotlin tests), `forensics/`, `README.md`. |
| `shared/models/*.aislm` | The models in the app's own format (weights + input spec), bundled into the APK. Generated; edit `models/export_models.py`, not these. |
| `shared/golden/sign_model/` | PyTorch reference outputs for `SignModelTest`. |
| `hardware/pcb/v1/` | **Glove carrier PCB v1** (2026-11-18): generator scripts `build_carrier_pcb.py` (board) and `build_schematic.py` (schematic), KiCad 9 project with **board + matching schematic**, schematic PDF/PNG in `schematic/`, Gerber zip, BOM, STEP, renders, DRC/ERC/parity reports, `README.md`. Designed only, not built. See §13.7 and §13.10. |
| `hardware/enclosure/` | Enclosure V1/V2 for the old perfboard (Blender, STLs, renders), see §9. `v3/` = enclosure for carrier PCB v1 (2026-11-18), not printed: **`v3/freecad/` is the master** (FreeCAD script, .FCStd, STEP, the 2 print STLs, drawing, print zip, §13.9); `v3/*.blend`, `v3/build_enclosure_v3.py` and the previews are the Blender version, pictures only (§13.8). |
| `hand_sign_glove_ble/hand_sign_glove_ble.ino` | **Current glove firmware** (BLE, 50 Hz, binary packets with device timestamp). |
| `tests/` | **Adviser's test matrix + evidence** (2026-11-28, §15): `TEST_PLAN.md` (37 tests, procedures, pass criteria), `AISL-A_Test_Matrix_DRAFT.docx` (adviser's template filled with the plan, no results), `tools/` (take_stats, static_hold, glove_log, glove_stats, build_matrix_docx), `template/` (adviser's original). Raw data per run in `tests/<ID>/<date>_<label>/`. |
| `hand_sign_glove_code/` | Old Bluetooth Classic firmware (text lines). Not used by the app. |
| `Glove kicad/` | Schematic (`glove/glove.kicad_sch`, **KiCad 10 format**) + symbols, footprints and STEP models of ESP32-DevKitC-32D and MPU6050 module. `glove.kicad_pcb` is an empty stub. **This is the old schematic (caps to 3V3, no connectors): superseded on 2026-11-18 by `hardware/pcb/v1/aisl_glove_carrier.kicad_sch`**, kept untouched as the team's original. Its netlist is in §13.1. |

Outside the repo (`D:\College\Thesis\`): manuscripts, progress reports, ethics forms, diagrams
(incl. `Diagrams and Mockups/AISL-A App — Wireframe Mockup.png`).

## 3. How to run things

**Desktop recorder** (Windows, VS Code): edit the `Config` block in `fslRecorder.py`
(signer, signs, reps), run with `MediaPipe\venv\Scripts\python.exe` (mediapipe 0.10.14, pandas,
bleak). Glove must not be connected to a phone at the same time (BLE = one central).

**Normalize takes** (any Python, no pandas): `python MediaPipe/normalize_takes.py`.

**Golden files** (after changing `aisl_norm.py` or recorder sync/quality code):
`cd MediaPipe; venv\Scripts\python.exe make_golden.py`, then run the Kotlin tests.

**Android app** — open `android/` in Android Studio (Gradle JVM = 21; the bundled 25 is too new
for Gradle 8.11.1). From a terminal (what the AI uses):
```bash
cd THESIS/android
export JAVA_HOME="$(cygpath -w ~/.jdks/jbr-21.0.11)"
G=$(ls -d ~/.gradle/wrapper/dists/gradle-8.11.1-bin/*/gradle-8.11.1 | head -1)
"$G/bin/gradle" --console=plain :core:test :app:assembleDebug
"$LOCALAPPDATA/Android/Sdk/platform-tools/adb.exe" install -r app/build/outputs/apk/debug/app-debug.apk
```
(No `gradlew` scripts in the repo; Android Studio uses `gradle/wrapper/gradle-wrapper.properties`.)
In Git Bash, prefix adb commands that take `/sdcard/...` paths with `MSYS_NO_PATHCONV=1`.

App files on the device: `Android/data/com.aisla.app/files/data/<signer>/` (raw take CSV + JSON),
`files/data_norm/<signer>/` (normalized), `files/bench/` (GPU test).
Xiaomi devices: Developer options → enable **Install via USB** or installs fail.

## 4. Key decisions (and why) — don't silently undo these

1. **Same MediaPipe everywhere.** Android only has the MediaPipe *Tasks* API, which cannot load
   the old lite model (missing metadata). So desktop was switched from `mp.solutions.hands`
   (lite) to Tasks `HandLandmarker` with the same `hand_landmarker.task`, version 0.10.14, VIDEO
   mode, CPU, thresholds 0.4. Both sides read `shared/mediapipe_config.json` and refuse to start
   if the model sha256 differs. **Verified:** same frame → phone CPU vs PC landmarks within 0.01 px.
2. **CPU, not GPU.** GPU delegate on the Pad 6 was faster but up to 23 px off vs CPU/PC and
   flipped a label. Data must stay comparable → CPU only.
3. **`num_hands: 1`** (2026-10-28): all signs are one-handed; with 2, MediaPipe runs the slow
   palm detector every frame looking for a 2nd hand. PC: 24 → 11.6 ms/frame. CSV keeps the
   **Other hand not recorded at all** (`log_other = False` / `LOG_OTHER = false`): raw take CSV
   = 79 columns: `frame, t_sec, detected, hand_conf, x0…z20, flex1…flex5, acc_x/y/z, gyro_x/y/z,
   glove_dt_ms`.
4. **Input image identical in geometry:** frames are upright + **mirrored** before MediaPipe on
   both platforms (webcam: `cv2.flip`; phone: rotate by CameraX rotation, then flip — both lenses).
5. **Handedness labels:** Tasks labels were opposite to the legacy API on bare-hand images
   (20/24), so `invert_handedness_label: true`. **Uncertain with gloves** (one gloved frame
   disagreed). Harmless: hand picking uses position (`hand_mode = "assume"`), labels only feed
   the `mediapipe_label_mismatch_frac` stat. Check that stat on real takes; flip the flag if ≈1.
6. **No pandas on the phone:** pandas `merge_asof` (nearest, 40 ms tolerance), rounding, CSV text
   and quality stats are ported to Kotlin (`android/core`) and golden-tested bit for bit.
7. **Cross-device normalization (spec v3)** — `aisl_norm.py` = `Normalizer.kt`:
   landmarks → pixels (x·W, y·H, z·W) → wrist-centered → ÷ palm size (mean 3D wrist→MCP 5/9/13/17)
   = 63 shape values + 2 position values (wrist vs image center ÷ min(W,H)) + valid flags + 11
   glove values (flex normalized with the two-point calibration, decision 11; IMU raw); resampled to a fixed **30 Hz × 4 s = 120-step** grid. **79 columns** (`t, g_valid, 65 hand values, glove_valid, 11 glove values`); v2 dropped
   the other hand (v1 had 145); v3 added the flex calibration.
   Webcam vs portrait-phone framing of the same take: shape features equal within 4e-16.
   **Train only on `_norm.csv`, never raw landmarks across devices.**
11. **Two-point flex calibration (2026-10-28):** before the first take (and after any glove
    reconnect / BOOT re-zero) the signer holds the hand **open** 3 s (this also sends `CAL`, zeroing
    flex + IMU) then a **tight fist** 3 s; the last 1 s of each is averaged. Every finger must change
    by ≥ 100 counts. Saved in each take JSON as `flex_calibration` {open, closed, time, method};
    raw CSV keeps raw counts. Normalized flex = (v − open)/(closed − open): ~0 open, ~1 fist, not
    clipped. Takes without it get `glove_valid = 0` (never mix raw and normalized flex). Desktop: key
    C; app: Cal button; Start is blocked until valid.
8. **Record full 4 s takes, not key frames.** Key frames (if wanted) are extracted later as an
   experiment; the BiLSTM needs motion.
9. **Timestamps:** phone uses the sensor exposure timestamp (exact) on `elapsedRealtimeNanos`;
   desktop stamps when OpenCV returns the frame (late by the unmeasured webcam latency).
   Glove samples are mapped to the host clock via `ClockMapper` (min arrival−device offset).
10. **App screen shows the analyzed frame itself** (no separate CameraX Preview), so landmarks
    always line up on every device.

## 5. Current status (2026-10-28)

- Desktop recorder on Tasks API: works (smoke-tested headless). Not yet used for a real session.
- Android app: builds, installs, runs on Galaxy A56 (Android 17) and **Xiaomi Pad 6 (Android 14)**.
  BLE glove connects (50 Hz), IMU OK, live glove values shown, SYNC gap ~1 ms, landmarks aligned.
- Kotlin parity tests: 9/9 pass (`:core:test`).
- **Speed:** Pad 6 ~44 ms/frame MediaPipe (~20 fps) — but measured while throttled (battery 4 %,
  big cores capped at 1.29/2.42 GHz). 1-hand speedup not yet confirmed on a charged, cool tablet.
- No real take recorded on the phone yet (data folder empty).
- Current enclosure is **V2** in `hardware/enclosure/v2/`, based on user hardware photos
  and **9 × 6 × 3 cm** supplied dimensions. One perfboard carries ESP32/dividers and an
  overhanging MPU6050; no separate IMU shelf. **122 × 86 × 42 mm body**, with strap loops
  on the **short ends** (146 × 86 × 42 mm overall), removable corner-support cradle,
  corner USB/button access and long-side wire exit. Large AISL-A lid engraving removed.
  IMU access: 26 × 14 mm opening on the opposite (-X) short end, aligned to the modeled MPU.
  Blend, three checked STLs, renders, ZIP and assembly notes provided. V1 preserved.
  Fit remains provisional: user dimensions interpreted conservatively as main board/stack;
  total overhang span, feature offsets and mounting-hole positions still need measurement.
- **2026-11-07 enclosure report figures:** `hardware/enclosure/v2/report_renders_2026-11-07/`
  has six report views (assembled, exploded, internal layout, USB end, IMU end and dimensioned
  top/front), white-background PNGs with 300 dpi metadata, a combined four-panel figure,
  captions/paragraph, camera source and a separate Blender project. Original V2 geometry
  verified unchanged. Figures describe a CAD design with schematic electronics; physical fit pending.
- **First phone takes (2026-10-28, Pad 6, front cam, 1 hand):** `MediaPipe/data_phone/S01/`
  (`S01_hello_rep01`, `S01_thank-you_rep01`; tablet's own normalized copies in
  `data_phone/norm/`; other-hand columns stripped after recording). 27–28 fps (passes the 27 fps gate), 100 % hand detected,
  glove 50 Hz, 100 % frames synced, max frame–glove gap ≤ 10 ms, 0 packets lost, BLE RTT
  ~25 ms. Only warning: vision ~32 ms/frame (> 20 ms SO1). PC `aisl_norm` on these raw CSVs
  reproduces the tablet's `_norm.csv` exactly (values and text).
  These were **test takes without wearing the glove** (not ergonomic yet), so glove/IMU values
  are not meaningful; don't use them for training. (b) `mediapipe_label_mismatch_frac` 0.91 in one take,
  0.00 in the other → handedness labels unreliable with the glove (keep `hand_mode = assume`).
- **Nothing Phone A059 (Android 16), 2026-10-28, glove worn, first calibrated takes:**
  `MediaPipe/data_phone_nothing/S01/` (hello, home ×2, thank-you ×2; phone's own normalized
  copies in `norm_from_phone/`). Glove 50 Hz, 100 % synced, ≤ 10 ms gaps, 0 lost; **IMU live**
  (acc up to ~6 m/s², gyro ~3 rad/s). Two-point calibration works and PC normalization equals
  the phone's exactly. Issues: ~21 fps (vision ~39 ms) → "low fps" warnings; **F3 (middle)
  calibrated range only 358 counts** but reached ~1500 while signing → normalized F3 up to 3.4
  (fist during calibration not tight on F3, or sensor shifts) — recalibrate with a tight fist;
  F1/F2/F4 hit a constant max in the fist (likely ADC saturation) → ~1.0, fine.
- Git: branch **`android-app` on GitHub** (`Khylerr/THESIS`, commit `cb487f85`, based on GitHub
  `main` incl. Paulo's `ble` commit) — **PR #1** https://github.com/Khylerr/THESIS/pull/1 (open). **`MediaPipe/venv` is tracked in git**
  (6.5k files); local venv upgrades (opencv 5, jaxlib) have files > 100 MB that GitHub rejects,
  so on JP's PC the venv is hidden from git (`skip-worktree` + `.git/info/exclude`). Never commit
  the venv; long-term, remove it from the repo (team decision: `git pull` would delete it locally).
  Local `main` has 2 old unpushed commits (venv + S01 takes, already contained in `android-app`);
  backup of the pre-squash branch: local `android-app-backup-with-venv`. Uncommitted: `hardware/` (Sol).
  APK for sharing: `D:\College\Thesis\AISL-A_app_2026-10-28.apk` (debug build, not in git).
- **2026-11-18 glove PCB:** carrier PCB v1 exists as design files only (`hardware/pcb/v1/`,
  §13.7): 68 × 46.5 mm, DRC clean, Gerbers ready. It now has a matching schematic in the same
  KiCad project (§13.10): ERC 0, KiCad schematic-parity 0 issues. **Ordered from Aivon on
  2026-11-21** (5 boards, order `H2P-Y1R-AI41281S`, §13.11); waiting for Aivon's production
  file to confirm (received and checked 2026-11-21: same board, §13.13; JP still has to
  click "The file is correct"), then delivery. **Enclosure V3** for this PCB is modelled (`hardware/enclosure/v3/`,
  §13.8–13.9): 74 × 58.9 × 29.4 mm, not printed. Master = FreeCAD model in
  `hardware/enclosure/v3/freecad/` (print from its `exports/`). Enclosure V2 only fits the perfboard.
- **2026-11-20 sign models + Inference screen (§14):** the app now has a second screen that
  runs Andrei's four CNN-BiLSTM checkpoints (7 signs: B, E, F, L, R, U, i-love-you) live or on
  a 4 s take, with a model picker; unimodal models switch the unused input off. Forward pass in
  plain Kotlin, equal to PyTorch within 2.7e-6. Kotlin tests: `:core:test` 17/17,
  `:app:testDebugUnitTest` 10/10 (screen tests on the JVM). Debug APK:
  `D:\College\Thesis\AISL-A_app_2026-11-20.apk`, installed on the Nothing Phone A059 on 2026-11-20
  (vision-only model seen running live; glove models not tried yet). **Accuracy
  not measured**; three settings of the models are inferred, not confirmed (§14.2, §14.4).
  Git: all of this is uncommitted on branch `android-app`.
- **2026-11-06 CV review:** Verified JP's role as AISL-A thesis team lead and summarized the
  recorder prototype and pilot synchronization results in his one-page Computer Engineering OJT CV.

- **2026-12-02b 12-sign models (§22):** Sorry, Thank-you and Ñ added (12 classes); only the `aug60`
  five are in the app (9 models in the picker with the 4 Nov 16 ones). APK
  `D:\College\Thesis\AISL-A_app_2026-12-02b.apk` (not on a phone, not released, not committed).
  Vision-only is now clearly weakest (93.9 % of 377 held-out windows vs 100 % glove / fused).

- **2026-12-02 I/J models (§21):** ten 9-class FE checkpoints (B E F I J L R U i-love-you,
  `aug60` + `raw` variants) exported and in the app; 7-class FE set dropped from the app list.
  Tests 115/119 pass, APK `D:\College\Thesis\AISL-A_app_2026-12-02.apk` (not on a phone, not
  released). Vision-only is 99 % on held-out windows: I vs J is NOT shown to need the IMU yet;
  the dataset is needed for per-class proof.

- **2026-12-01 ethics round 3 (§16):** URERB asked only for compensation changes (minor
  modifications). Revised consent forms v4, recruitment letter v3, Form 6A v3, proposal v3 and a new
  Form 7A v3 are in `Documents/2026-291_Ethics_Resubmission_2_Files/`. Form 7A is now signed
  (Andrei + Dr. Cabatuan, received 2026-12-01 13:25) and Form 6A is signed (October signatures
  placed on the v3 page 6); both are in both zips. Only the upload is pending.

- **2026-12-02 Chapter 5 (Methodology) survey + draft (§20):** the team's Ch5 draft was checked
  against proposal v3, Ch3/Ch4 and the repo. Output:
  `D:\College\Thesis\Claude outputs\Chapter5_Methodology_survey_and_initial_draft_2026-12-02.md`
  (survey + paste-ready intro, Table 5.1, §5.1, §5.2). **Applied the same day as Ch5 Draft v2**
  (§20.1): `Chapter5_Methodology_v2_2026-12-02_tracked.docx` (Word tracked changes, author
  field = the AI tool) and `..._clean.docx` in the same folder; the team's original in Downloads is untouched.
  Figures 5.1 and 5.5 redrawn with the corrected numbers and swapped in (`Ch5_figures_v2\`).

## 6. Next steps (in order)

0. **Ethics (due 2026-12-01):** Forms 7A and 6A v3 are signed and in the zips. Andrei uploads
   `Documents/2026-291_Ethics_Resubmission_2_Files/` as a Resubmission. JP to confirm the PHP 500
   token decisions in §16.3.
1. Once the glove is wearable, record a take wearing it and check flex + IMU change during the
   sign (MPU placement: back-of-hand vs wrist box, §9).
2. Record the same sign on the desktop recorder and compare with `data_phone/S01` (normalized
   curves) → figure for the report.
3. Re-record S01 with the updated desktop recorder and/or phone (old takes used the lite model).
4. Check `mediapipe_label_mismatch_frac` on real takes (decision 5).
   **Protocol draft (2026-10-28):** camera-to-participant distance **1.2 m** (lens to chest;
   allowed 1.0–1.5 m), camera at chest/shoulder height, centered, floor marked. Reason: seated
   signing space (~0.8 m tall × 0.9–1.0 m wide) fits a 640×480 frame for typical webcam/phone
   FOVs at ≥ ~1.0–1.3 m; hand stays ≥ ~70 px (MediaPipe reliable < 2 m; 100 % at 2 m, 77.5 % at
   3 m in Putri et al. 2025; Reimer et al. 2023: 1.75 cm error < 0.75 m vs 4.7 cm at 2.75 m);
   SL datasets use 1.5–2.5 m at higher resolution. Still to do: confirm webcam model/FOV with a
   framing check; decide on a handheld (0.4–0.6 m) test set since the app is used handheld.
5. Webcam latency tap test (tap glove on table in view; IMU spike vs video frame).
6. Glove enclosure (§9): measure full span including MPU overhang, corner mounting holes,
   USB/button offsets and populated stack. Trial-print `hardware/enclosure/v2/exports/`,
   use the latest lid without the AISL-A name, check board retention, wiring/apron clearance
   and short-end strap fit. Check the new opposite-end IMU opening against the actual module;
   finalize fit.
   For the progress report, use the dated report-render folder's four-view figure/captions;
   keep its provisional CAD/physical-fit wording until a trial print is verified.
7. ~~Train CNN-BiLSTM on `_norm.csv`; export TFLite; add live recognition~~ First models exist
   and run in the app's Inference screen since 2026-11-20 (§14; plain Kotlin instead of TFLite).
   Still to do from this item: the wireframe UI (Connect Glove / Live Translation / Settings,
   TTS) and the gloss-to-text (T5) step.
   **T5 (2026-11-28):** the team's T5-small (`FSL_T5_Project` zip from Drive, 1.6 GB unzipped,
   mostly 2 training checkpoints + optimizer state) is exported to int8 ONNX in
   `models/t5_onnx/` = **92 MB total** (encoder 34 + decoder 56 + tokenizer 2.3), under the SO's
   100 MB limit. **The model needs the input prefix `"translate gloss to English: "`** (training
   notebook `TestT5Small.ipynb`, from JP 2026-11-28): with it 20/20 training glosses exact (fp32
   and int8, greedy and beam); without it 16/20. **In the app** (`T5Activity`, "Test gloss →
   sentence (T5, no glove)" on the recorder screen; `android/README.md` "T5 screen").
   Release `app-2026-11-28` (commit `6d38aff8`) was WITHOUT the prefix (JP's phone: 17/20, 36 ms
   per gloss, loads in 0.8 s). **Current: release `app-2026-11-28b`** (commit `c4a9dd76`,
   https://github.com/Khylerr/THESIS/releases/tag/app-2026-11-28b): prefix, word pad (tap the
   30 words), the notebook's vocab validation, its 5 held-out glosses, "Run all" with training /
   unseen scores. Not yet run on a phone (expected training 20/20, unseen 3/5).
   **Bigger dataset** in `models/t5_data/` (1,572 unique pairs over the same 30 words, honest
   train/val/test split, `TrainT5Small_v2.ipynb` for Colab, `train_t5_local.py` for a PC).
   **The app's model is now "T5-small v2"** (JP: "Yes, swap it in"): t5-small trained on that
   dataset (3 epochs, CPU, source weights in `models/t5_v2_src`, git-ignored), int8 in
   `models/t5_onnx/` = 95.0 MB (decimal; encoder 35.6 + decoder 58.5 + vocab 0.9). Test set
   236/236 exact for fp32 AND int8; notebook held-out 5/5; originals 20/20. The notebook's model
   (63/236) is in git at `6d38aff8`. **Current release: `app-2026-11-28c`** (commit `fb57305b`,
   https://github.com/Khylerr/THESIS/releases/tag/app-2026-11-28c), not yet run on a phone.
   Next: (a) JP: install 28c, "Run all" (expect 20/20 and 5/5; top line says "T5-small v2");
   (b) tell the T5 owner (`TrainT5Small_v2.ipynb` reproduces v2 on Colab).
   **Sign → gloss → sentence chain (stand-in, 2026-11-28):** the 7 signs map to words
   (`core/.../SignGloss.kt`, chosen by JP: i-love-you HELLO, U YOU, E ME, B HOW, R HAPPY, F GO,
   L HOME); on the Inference screen every sure 4 s take adds its word to captions over the
   picture (`SentenceStrip`) and T5 v2 translates them. **Current release: `app-2026-11-28d`**
   (commit `4be5d2a1` = this + the test-matrix session's timing log, committed together on
   JP's "release both"; https://github.com/Khylerr/THESIS/releases/tag/app-2026-11-28d), not
   yet run on a phone. Demo: 4 s take per sign, e.g. E, R, F, L → "I am happy and going home."
   When the real sign vocabulary arrives: replace the `SignGloss` table.
   **Next for the models, in order:** (a) JP: install the new APK, open "Test a trained model",
   try each model in "4 s take" mode with the 7 signs and note what it answers; (b) get the
   training notebook from Andrei and compare with §14.2 (padding, pooling, masks, scaling); if
   anything differs, change `models/export_models.py` and re-run the three steps in
   `models/README.md`; (c) retrain the unimodal models with the corrected column split
   (vision = columns 1–66, glove = 67–78) and without the `t` column if the team agrees;
   (d) add a "no sign" class or a confidence rule before using live mode for translation.
8. Later: upgrade MediaPipe (16 KB page support) — bump config, `app/build.gradle.kts`,
   and `pip install mediapipe==X` together, regenerate golden files.
9. Before adding implementation details to the OJT CV, confirm JP's individual contributions.
   Keep team pilot sync metrics separate from recognition accuracy.
10. **Glove PCB + enclosure V3 (requested by JP 2026-11-18, §13).** Do this **before** the real
    data collection (steps 1–3), because the IMU position must not change once training takes
    exist. This supersedes step 6 (V2 trial print) unless the team decides to keep the perfboard.
    - Done 2026-11-18: carrier PCB v1 designed, DRC clean, Gerbers/STEP/renders exported
      (§13.7, `hardware/pcb/v1/`).
    - **Next, JP/team:** do the paper fit check and the MPU orientation check (§13.7
      "Unverified" list); say whether the IMU under the DevKit is OK; agree caps-to-GND with
      Paulo; pick the fab; buy the parts in `hardware/pcb/v1/fab/BOM.csv`.
    - Done 2026-11-18: enclosure V3 modelled round that PCB, checks clean, STLs exported
      (§13.8, `hardware/enclosure/v3/`). JP confirmed the IMU stays under the DevKit and
      picked Aivon (China) as the fab.
    - **Next, JP/team (in this order):** (1) paper fit check of the PCB; (2) order 5 boards
      from Aivon with `hardware/pcb/v1/fab/aisl_glove_carrier_gerbers.zip` and the settings
      in the PCB README; (3) buy the BOM parts; (4) trial-print the V3 base from
      `hardware/enclosure/v3/freecad/exports/01_base.stl`, test one screw and the USB plug,
      then print the lid. (Enclosure redone in FreeCAD on 2026-11-18, §13.9: done.)
    - Done 2026-11-18: schematic redrawn to match the PCB (§13.10,
      `hardware/pcb/v1/aisl_glove_carrier.kicad_sch`, PDF in `hardware/pcb/v1/schematic/`).
    - **Still open, AI:** add wire
      strain relief to V3; adjust V3 after the first trial print; regenerate V3 if the PCB
      changes after the fit check.
11. **Adviser's testing requirements (2026-11-28, §15).** Plan and draft matrix done, no test
    run yet. Before testing, the team must: (a) agree on every criterion marked `*` in
    `tests/TEST_PLAN.md` and remove the `*`; (b) decide the flex filter cap (0.1 µF gives
    ~160–320 Hz, SO1 wants ≤ 25 Hz; 2.2 µF in the same footprint gives ~7–15 Hz, §15);
    (c) get a lux meter and a multimeter with capacitance mode. App timing log for PT-06/07 built
    2026-11-28 (§15.4), not yet run on a phone: first thing to try when a phone is plugged in.
    AI still to build: tap-test analysis (IT-03), split check (UT-08, needs Andrei's code).
    First tests to run once the glove is assembled: UT-01..05, PT-01, IT-01, EH-01..04 (SO1),
    then PT-02..05 (SO2).

12. **Robustness evidence for the adviser (2026-12-01, §17).** App side built (§17.6), not yet
    tried on a phone. Next: (a) JP installs `AISL-A_app_2026-12-01.apk` and runs the filming
    checklist in §17.7; (b) team records movement signs + V, Andrei retrains, re-export;
    (c) get the dataset from Andrei for an offline accuracy-per-condition table.
11. **Glove feature engineering / spec v4 (proposal, §18, 2026-11-27; done differently on 2026-12-01, see §17: features are computed after normalization, spec v3 files unchanged):** JP/Andrei to review §18
    and pick which derived glove features (up to +27 → 38 glove features) to adopt, plus
    per-channel z-scoring, vision modality dropout, and optional dual-branch Conv1d fusion. Once
    approved, implement in `MediaPipe/aisl_norm.py` + `Normalizer.kt` together, regenerate
    `shared/golden/`, and verify `:core:test`.

13. **App UI pass + Sensor check (2026-12-01, §19).** Released as test build `app-2026-12-01b`
    with open findings. Next: fix §19.2 items 1, 2, 5, 6 first (data honesty + misleading
    headline), then the rest; read the stopped unit tester's test files; try the build on a phone
    with the glove and validate the Sensor-check thresholds on real data.

14. **Chapter 5 methodology (2026-12-02, §20, §20.1).** Draft v2 is applied as a tracked-changes
    docx: `D:\College\Thesis\Claude outputs\Chapter5_Methodology_v2_2026-12-02_tracked.docx`.
    Team: review/accept the changes in Word (or paste into the Google Doc), answer the
    `[CONFIRM]`/`[DECIDE]` items left in the text (list in §20.1; Figures 5.1 and 5.5 are already
    redrawn, and so is 5.7), fill Appendix [X] (PRO2 test matrix), and
    update Ch3/Ch4 to the ESP32 + phone design. Decide the SO1 filter fix (2.2 µF + DLPF 21 Hz, or
    reword SO1).

15. **I and J (2026-12-02, §21).** 9-class models are in the app (APK `AISL-A_app_2026-12-02.apk`,
    not released, not committed). Their validation history says vision-only already separates I
    from J on clean takes (99 %), so "vision fails, fused fixes it" is NOT supported yet.
    Next: (a) JP gets the dataset from Andrei and runs `models/eval_conditions.py` (§21.4);
    (b) JP films the §21.5 checklist; (c) JP decides on releasing and on keeping both variants.

16. **12-sign models (2026-12-02b, §22).** B E F I J L R Sorry Thank-you U i-love-you Ñ, aug60 only, in
    the app (APK `AISL-A_app_2026-12-02b.apk`; not committed, not released, not on a phone).
    Vision-only ends at 23/377 wrong held-out windows vs 0 for glove-only and fused: first
    training-history support for "the glove adds something"; which signs is unknown without
    the dataset. Next: JP films §22.5, gets the 12-sign data from Andrei for `eval_conditions.py`,
    decides on release / raw variant / a word for Sorry.

## 7. Known issues / caveats

- `MediaPipe/data/S01/*` were recorded with the legacy lite model (and older ones without glove
  columns; `S01_hello_rep01.csv` stores NaN as the text `nan`, which readers must accept).
- Full model is slower than lite (PC ~1.5×). SO1 target ≤ 20 ms/frame not met on the Pad 6 yet.
- MediaPipe 0.10.14 native libs aren't 16 KB-page aligned → warning dialog on Android 15+ test
  builds; harmless on 4 KB-page devices (A56, Pad 6 both 4 KB).
- Position features depend on framing / handheld shake; shape features don't.
- Raw flex values are relative to the open-hand CAL pose; the normalized ones use open + fist
  (decision 11). Use the same open pose every session (hand flat, palm down, still) and a full,
  tight fist. Existing takes (S01, data_phone) have no two-point calibration → glove invalid in
  their normalized files.
- Desktop calibration routine tested headless with a simulated glove only; the app routine not yet
  on the tablet (tablet was disconnected).
- Keep the phone-holding hand out of frame (with `num_hands: 1` MediaPipe may lock onto it).
- **Flex RC filter cutoff is ~160–320 Hz, not ≤ 25 Hz (SO1)** with the 10 k + 0.1 µF parts
  (calculation, 2026-11-28, §15.2). Test UT-04 will fail until the cap is changed or SO1 reworded.
- SO4 says the model is deployed "using PyTorch with INT8 quantization"; the app actually runs
  float weights in plain Kotlin (§14). Reword the SO or add INT8 before UT-09/UT-10.

## 8. Glove hardware + BLE protocol

ESP32-DevKitC-32D; flex pins {39, 34, 35, 32, 33} with 10 kΩ dividers + 0.1 µF caps; MPU6050
I2C SDA 21 / SCL 22 @ 400 kHz (±8 g, ±500 °/s, 44 Hz DLPF). BOOT button (GPIO0) = recalibrate.
BLE name `AISL_Glove`, service `e1273d67-cf0f-4bb7-9477-4f5d92124a6f`:
DATA `ecbd02f0-…` notify, 29-byte little-endian packet
`u16 seq, u32 t_ms, i16 flex[5], i16 acc[3] (m/s²×100), i16 gyro[3] (rad/s×1000), u8 flags`;
STATUS `493ccb74-…` notify (text: `MPU:OK`, `CAL:DONE …`, `PONG:<id>`);
CMD `b8b472e5-…` write (`CAL`, `PING:<id>`). MTU must be raised (≥ 32) — packet > 20 bytes.
Firmware flag `PRINT_TIMING_US` (added 2026-11-28, default `false`, BLE packet unchanged): prints
`[TIMING] read_us:<n> notify_us:<n>` on USB Serial per sample for test PT-01 (a). `seq` keeps
counting while no phone is connected (packets are only sent when connected), so seq gaps across a
reconnect are not packet loss (`tests/tools/glove_stats.py` splits by connection for that reason).

## 9. Enclosure for the glove electronics (owner: Sol)

**Goal:** a 3D-printable, **openable** box that holds the circuit and **straps to the wrist**.

- Original outer target was ≈ 90 × 60 × 30 mm. Actual assembly dimensions supplied by JP:
  **9 × 6 × 3 cm**; V2 conservatively treats that as main perfboard/occupied stack and reserves
  extra MPU overhang. Current outer body **122 × 86 × 42 mm**; including short-end strap
  loops, **146 × 86 × 42 mm**.
- **Openable:** lid with snap-fit or M2/M3 screws (screws survive repeated opening better).
- **Strap:** two slots/loops on the **short ends** (+X/-X, user requested 2026-10-28),
  with 26 × 6 mm clear slots centred at (±67, 0), for a ~20–25 mm wrist strap;
  slightly curved or padded underside for comfort.
- **Contents:** ESP32-DevKitC-32D (≈ 55 × 28 mm board; STEP model in
  `Glove kicad/ESP32-DE-KIT/ESP32-DEVKITC-32D.step`), the flex-sensor divider resistors/caps
  (perfboard), wiring. MPU6050 module STEP: `Glove kicad/MPU-6050/OC09600.step`.
- **Openings needed:** micro-USB port of the ESP32 (flashing/charging), access to BOOT
  (recalibrate) and EN (reset) buttons (or button extenders), cable exit toward the fingers for
  the 5 flex sensors (strain relief), small window/light pipe for the ESP32 LED (optional),
  ventilation not critical.
- **Decisions (user confirmed 2026-10-28):** USB power for now; MPU6050 on the **back of the
  wrist**. Photos show the MPU already attached to and overhanging the main perfboard;
  V2 retains that assembly and orientation, replacing V1's separate shelf.
  No battery compartment. Box goes on the right signing wrist. Keep IMU orientation and
  wearing position fixed; changing location affects the recorded IMU data.
- Current files: `hardware/enclosure/v2/AISL-A_Enclosure_V2.blend`, three STLs in `v2/exports/`,
  closed/exploded/internal-layout previews, rebuild source, `v2/README.md` and print ZIP.
  V1 files/scenes preserved. V2 supports the whole 90 × 60 board at its corners with a large
  open pin field underneath. Corner-hole slots are provisional; check actual accessible holes.
- USB **26 × 16 mm** now on the +X short wall at Y=17; BOOT/EN **16 × 10 mm** at the same
  photographed corner. Glove wiring leaves the -Y long side through a **76 × 11 mm** opening;
  an integral lid apron opens the side for installation. Electronics are schematic envelopes.
  Nominal topology, Manifold-solver collision and independent STL checks pass; physical fit
  and strap strength remain unverified.
- Mount boards with standoffs/clips so nothing rattles (vibration shows up in the IMU).
- Lid name engraving: large AISL-A text removed at JP's request (2026-10-28).
- IMU access opening added on -X end opposite USB: **26 × 14 mm**, centre Y=17, Z=25.4,
  above the strap loop. `v2/imu_access_preview.png` shows this side. Module alignment is nominal.

## 13. Glove circuit (verified netlist) + PCB / enclosure V3 plan

*(Section added 2026-11-18. Numbered 13 but placed here next to the other hardware sections.)*

**Why:** JP (2026-11-18): "we needa make a pcb and an enclosure." The current build is a
hand-soldered 90 × 60 mm perfboard; enclosure V2 (§9) was sized around that perfboard from
photos. A PCB changes the board size, so **the enclosure must be redesigned around the PCB
(call it V3)**; V2 stays as the perfboard fallback.

### 13.1 Netlist as drawn in `Glove kicad/glove/glove.kicad_sch` (read 2026-11-18)

Extracted by parsing the schematic's wires/junctions/pins (script, not by eye). 17 parts:
U1 ESP32-DevKitC-32D, U2 MPU6050 module (symbol `OC09600`, value `mpu-6050`), R1–R10, C1–C5.
No labels, no power symbols, no connectors, no no-connect flags.

| Net | Connected pins |
|---|---|
| 3V3 | U1 `3V3` (J2-1), U2 `VCC`, one end of all 5 flex sensors (R1, R3, R5, R7, R9), **pin 2 of all 5 caps** |
| GND (a) | U1 `GND1` (J2-14), bottom of all five 10 k resistors (R2, R4, R6, R8, R10) |
| GND (b) | U1 `GND2` (J3-7), U2 `GND`, U2 `AD0` (→ I2C address 0x68) |
| I2C | U1 `IO21` (J3-6) ↔ U2 `SDA`; U1 `IO22` (J3-3) ↔ U2 `SCL` |
| Flex channel on GPIO39 (`SENSOR_VN`, J2-4) | flex R9, 10 k R10, cap C5 |
| Flex channel on GPIO34 (J2-5) | flex R7, 10 k R8, cap C4 |
| Flex channel on GPIO35 (J2-6) | flex R1, 10 k R2, cap C1 |
| Flex channel on GPIO32 (J2-7) | flex R3, 10 k R4, cap C2 |
| Flex channel on GPIO33 (J2-8) | flex R5, 10 k R6, cap C3 |

Each channel is a voltage divider: **3V3 → flex sensor → ADC node → 10 k → GND**, so the ADC
voltage *drops* as the flex resistance rises (bending). Firmware order is
`FLEX_PINS[5] = {39, 34, 35, 32, 33}` = flex1…flex5, which matches the five GPIOs above (all on
ADC1, so they work while BLE is on; 34/35/39 are input-only pins, fine for ADC).
Unconnected on purpose: MPU `INT`, `XDA`, `XCL`; every other ESP32 pin.

### 13.2 Things to fix or decide before layout (found 2026-11-18)

1. **Caps go ADC node → 3V3, not ADC node → GND.** It still low-pass filters (3V3 is an AC
   ground), but it couples 3V3 rail noise straight into the ADC and is not the usual wiring.
   **Unknown whether the real perfboard is wired this way** or the drawing is just different:
   check the board. For the PCB, default plan = caps to GND (ask JP/Paulo before changing, since
   it slightly changes the filter's reference, not the DC values).
2. **Flex sensors are drawn as plain resistors**, no connectors. The PCB needs one 2-pin
   connector per finger (or one 6-pin: 3V3 + 5 signals, since all sensors share 3V3).
   Connector type not chosen (JST-XH 2.54 mm is the hand-solderable default).
3. **R, C and flex symbols have no footprints assigned** (only U1 and U2 do).
4. **GND is two separate wire groups** in the drawing (both end on ESP32 GND pins, so it works
   electrically; on the PCB they become one GND net / ground pour). No power flags, so ERC will
   complain until they are added.
5. **Firmware comment** on `SCL_PIN 22`: "Change to 27 if you remapped SCL during hardware
   repair". Confirm which pin the real board uses before routing I2C.
6. **Power:** still USB only (decision 2026-10-28). Not yet decided for the PCB: keep USB, or
   add LiPo + charger + switch. A wrist-worn box tethered by USB while the other hand holds the
   phone is awkward; ask JP.
7. **MPU6050 module on 3.3 V:** the GY-521-style board has its own regulator on VCC; it works
   on 3V3 in the current build (IMU live, §5), so keep as is.

### 13.3 Tooling facts

- The schematic is **KiCad 10** (`version 20260306`, `generator_version "10.0"`); this PC has
  only **KiCad 9.0.7** (`C:\Program Files\KiCad\9.0`). `kicad-cli` 9 answers
  "Failed to load schematic". So either install KiCad 10 here, or the PCB work happens in a new
  KiCad 9 project re-entered from the netlist in 13.1 (17 parts, quick). Whoever drew it
  (probably Paulo, on another PC) has KiCad 10.
- Footprint sizes from the repo's `.kicad_mod` files: ESP32-DevKitC-32D ≈ **28.7 × 54.9 mm**
  outline, 2 × 19 pins; MPU6050 module ≈ **16.2 × 20.8 mm**. STEP models for both are in
  `Glove kicad/` (usable for the 3D board model).
- Blender MCP + the scripted enclosure pipeline (`hardware/enclosure/v2/build_enclosure_v2.py`,
  helpers in `hardware/enclosure/build_enclosure.py`) is how V1/V2 were made; V3 should reuse it.

### 13.4 Proposed approach (proposal, **not yet approved by JP**)

- **Board type:** a 2-layer **carrier board** with through-hole parts, hand-solderable: female
  header sockets for the ESP32 DevKitC, a 1×8 socket (or direct solder) for the MPU6050 module,
  5 × 10 k resistors, 5 × 0.1 µF caps, flex connectors, 4 × M2.5/M3 mounting holes. Not a
  custom ESP32-WROOM design (needs USB-serial, regulator, antenna keep-out, reflow: too risky
  for the schedule and nothing to gain for a thesis prototype).
- **Expected size:** roughly 60–65 × 40–45 mm (vs 90 × 60 perfboard), stack height about
  20–25 mm with the DevKit on sockets (lower if soldered directly).
- **Order of work:** PCB first, enclosure second. KiCad exports a STEP of the populated board,
  and the enclosure is modelled around that exact geometry, which removes the photo-estimated
  offsets that made V2 "provisional".
- **IMU position is part of the dataset** (§9: changing location/orientation changes IMU data).
  All takes so far are pilot/test only, so **finish PCB + enclosure before recording the real
  training set**, then never move the IMU again.
- **Method:** fix schematic (13.2) → ERC → assign footprints → place + route (KiCad `pcbnew`
  Python scripting; simple enough to route by script, Freerouting as fallback) → DRC with
  `kicad-cli` → export Gerbers/drill, STEP, 3D render → JP reviews in KiCad and prints the board
  1:1 on paper to check the DevKit/MPU pin fit → order. The AI cannot physically verify fit.

### 13.5 Inputs still needed from JP / the team

For the PCB: (a) power choice (USB only vs battery); (b) flex sensor model/length and how the
leads are terminated now; (c) connector preference; (d) DevKit socketed or soldered; (e) is SCL
on 22 or 27; (f) are the caps really to 3V3 on the perfboard; (g) where it gets fabricated
(JLCPCB/PCBWay vs local, which sets design rules and lead time); (h) max size / where on the
wrist; (i) KiCad 10 install OK?
For the enclosure: printer model + bed size + material, strap width, which side the flex wires
exit, which side USB faces when worn, screw sizes available, and (if any) battery dimensions.

### 13.6 Decisions made by JP on 2026-11-18 (approved, don't silently undo)

| Question | JP's answer | Consequence |
|---|---|---|
| Board type | "Yes, carrier board" | 2-layer through-hole carrier; DevKit plugs in. No custom ESP32 design. |
| Power | "USB + spare 5V header" | Powered by the DevKit's USB as now. Extra 1×2 pin header `5V IN` wired to the DevKit `EXT_5V` pin (J2-19) + GND for a future battery pack / power bank. No charger, no battery bay. |
| Flex connectors | "5 x 2-pin JST-XH" | One vertical JST-XH B2B-XH-A (2.5 mm pitch) per finger. Flex sensors are not polarised, so plug direction does not matter electrically. |
| DevKit mounting | "Socketed" | Two 1×19 female 2.54 mm header sockets (8.5 mm tall). DevKit underside sits ≈ 11 mm above the carrier. |
| IMU SCL pin | "GPIO 22" | I2C stays SDA = GPIO21, SCL = GPIO22, same as schematic and firmware. No jumper. |

Defaults chosen by the AI (not asked, change if JP/Paulo disagree):
- Filter caps go **ADC node → GND** on the PCB (schematic draws them to 3V3, see 13.2 item 1).
- The 5V header is a plain pin header, **not** a JST-XH, so a battery pack can never be plugged
  into a flex socket (that would put 5 V on the 3V3 rail and a GPIO).
- Design rules kept loose so any fab (JLCPCB, PCBWay, local) can make it: tracks ≥ 0.4 mm,
  clearance ≥ 0.25 mm, drills ≥ 1.0 mm, 1.6 mm FR4, 2 layers.
- KiCad 10 is **not** installed; the PCB is generated in **KiCad 9.0.7** by a Python script
  (`pcbnew` API, run with `C:\Program Files\KiCad\9.0\bin\python.exe`). Files live in
  `hardware/pcb/v1/`. The KiCad 10 schematic in `Glove kicad/glove/` is left untouched and is
  now **out of date** versus the PCB (no connectors, caps to 3V3). **Redrawn in KiCad 9 on
  2026-11-18: see 13.10.** The old file stays as the team's original.

### 13.7 Carrier PCB v1: what was built on 2026-11-18

**State: designed and rule-checked on the computer only. Not ordered, not soldered, no
physical fit check yet.** Everything is in `hardware/pcb/v1/` (see its `README.md`).

**Tools used (JP asked; he is new to all of this):**
- **KiCad 9.0.7**: free PCB design program, already installed at `C:\Program Files\KiCad\9.0`.
  The board file is `hardware/pcb/v1/aisl_glove_carrier.kicad_pcb`; double-click the
  `.kicad_pro` to open the project, then "PCB Editor"; press Alt+3 for the 3D viewer.
- **`pcbnew` Python API**: KiCad's built-in scripting. `build_carrier_pcb.py` places every
  part, draws every track and the ground pours, and saves the board. Nothing was drawn by
  hand, so the script is the source of truth: change the script and re-run, don't hand-edit
  the board (the script overwrites it).
- **`kicad-cli`** (command line that ships with KiCad): ran the design rule check (DRC), and
  exported the Gerbers, drill files, STEP 3D model, the 1:1 PDF and the 3D renders.
- Word list: *Gerbers + drill files* = the manufacturing files a PCB factory needs (one file
  per copper/mask/silkscreen layer plus hole positions), zipped for upload. *DRC* = automatic
  check for shorts, too-small gaps and unconnected pins. *STEP* = 3D CAD model, used to
  design the enclosure round the board. *Footprint* = the pad pattern of one part.
  *Through-hole (THT)* = parts with legs that go through the board, easy to hand-solder.
- Enclosures V1/V2 were made in **Blender**; V3 was drafted in Blender and then redone in
  **FreeCAD 1.1.4** (free CAD program, installed 2026-11-18), which is now its master (§13.9).

**Result:**
- Board **68 × 46.5 mm**, 2 layers, 1.6 mm, all through-hole, no vias. 78 plated holes
  (58 × 1.0 mm, 20 × 0.8 mm), 6 non-plated 3.2 mm holes (4 mounting + 2 under the MPU module).
- Layout (origin = DevKit centre, +X = USB end, +Y = flex edge, sheet offset (100, 80)):
  DevKit socket rows at Y = ±12.7; **MPU6050 module underneath the DevKit** at (−5.79, 0) with
  its header row at Y = +6.33; five flex cells (R, C, JST) below the DevKit at X = −19, −9, 1,
  11, 21 with JST pins at Y = 27.1; `5V IN` header at (30.5, 15.0)/(30.5, 17.54); M3 holes at
  (−29.5, −11.5), (31.5, −11.5), (−29.5, 27.8), (31.5, 27.8) = 61 × 39.3 mm pattern.
- Netlist read back from the saved board matches §13.1 plus the approved changes (table in
  the README). Flex order = firmware order, **no firmware change needed**.
- DRC (`checks/drc.json`): **0 violations, 0 unconnected**.
- Nominal stack height: carrier 1.6 mm + about 16 mm above (top of the ESP32 shield) + about
  2 mm of solder joints below ≈ **20 mm**. Enclosure V3 inner height should be ≥ 22–23 mm.

**IMU under the DevKit: confirmed by JP on 2026-11-18** ("Keep it under", after being told
the trade-off below). Don't move it without asking him. Reason for the choice: it keeps the board
at 68 mm instead of about 80 mm. Cost: the IMU is hidden (unplug the DevKit to reach it), it
warms up slightly with the ESP32, and there is no "IMU window" like enclosure V2 had. If JP
prefers it beside the DevKit, change `MPU_CX/MPU_CY`, the outline and the I2C/3V3 routes in
the script; the board grows to roughly 80 × 46.5 mm.

**Unverified, must be checked by a person before ordering (also in the README):**
1. Print `checks/print_1to1_pin_fit_check.pdf` at 100 % and put the real parts on it.
2. The DevKit must be the **38-pin** DevKitC (19 per side, rows 25.4 mm apart).
3. **MPU6050 pin order and body direction** come from the SnapEDA footprint, which nobody has
   compared with the real module. With the header on its row the body must point at the top
   socket row. If it points at the flex connectors, the footprint is mirrored: fix in the script.
4. Caps to GND instead of 3V3 (13.2 item 1) not yet agreed with Paulo.
5. ~~No schematic exists for this KiCad 9 project.~~ Fixed 2026-11-18 (13.10): the project now
   has a schematic and KiCad's parity check passes. That proves board = schematic, **not** that
   the schematic is the circuit the team wants: items 1–4 still need a person.

**Problems hit while scripting (so the next agent does not repeat them):**
- `kicad-cli` 9.0.7 cannot open the KiCad 10 schematic ("Failed to load schematic").
- `pcbnew.FootprintLoad` needs a folder ending in `.pretty`. `pcbnew.FootprintSave` returns
  `None` plugin for an empty folder: use
  `pcbnew.PCB_IO_MGR.PluginFind(pcbnew.PCB_IO_MGR.KICAD_SEXP).FootprintSave(dir, fp)`.
- Zone cut-outs: `hole = outline.NewHole()` then `outline.Append(x, y, -1, hole)`. Without the
  last two arguments the points go into the outer outline, the file saves, and **KiCad
  segfaults when loading it** (kicad-cli DRC/render exit code 139).
- The scripted zone filler ignores the board's hole-clearance rule, hence the explicit
  cut-outs (2.3 mm radius) round all 3.2 mm holes.
- KiCad 9 `PAD.SetSize` takes a layer first: `pad.SetSize(pcbnew.F_Cu, size)`.
- Both SnapEDA STEP models are Y-up: model rotation (−90, 0, 0). DevKit model offset
  (0, −3.1, 12.64), MPU model offset (0, 0, 2.54).
- `kicad-cli pcb render --rotate` with a negative first number must be quoted twice in Git
  Bash: `--rotate "'-55,0,-30'"`.
- The DevKit footprint's own courtyard covers the whole module; replaced by two socket-row
  courtyards because the DevKit floats 11 mm above the carrier.

**Commands** (Git Bash, from `hardware/pcb/v1/`; `KC="/c/Program Files/KiCad/9.0/bin/kicad-cli.exe"`,
`PY="/c/Program Files/KiCad/9.0/bin/python.exe"`):
```bash
"$PY" build_schematic.py        # schematic + ERC + netlist + PDF/SVG (13.10). Run this FIRST.
"$PY" build_carrier_pcb.py      # board; reads checks/schematic_netlist.xml for the unused-pad nets
"$KC" pcb drc --schematic-parity --format json --severity-all --units mm -o checks/drc.json aisl_glove_carrier.kicad_pcb
"$PY" check_schematic_vs_pcb.py # independent pad-by-pad comparison, exit code 1 on any difference
"$KC" pcb export gerbers -o fab/gerbers/ --layers "F.Cu,B.Cu,F.SilkS,B.SilkS,F.Mask,B.Mask,Edge.Cuts" aisl_glove_carrier.kicad_pcb
"$KC" pcb export drill -o fab/gerbers/ --format excellon --excellon-units mm --excellon-zeros-format decimal --excellon-separate-th --generate-map --map-format pdf aisl_glove_carrier.kicad_pcb
"$KC" pcb export step --subst-models --force -o exports/aisl_glove_carrier_assembled.step aisl_glove_carrier.kicad_pcb
"$KC" pcb export pdf --mode-single --black-and-white --layers "F.Mask,F.SilkS,Edge.Cuts" -o checks/print_1to1_pin_fit_check.pdf aisl_glove_carrier.kicad_pcb
"$KC" pcb render --side top --perspective --rotate "'-55,0,-30'" --zoom 0.9 --width 2000 --height 1400 --quality high --background opaque -o renders/04_perspective.png aisl_glove_carrier.kicad_pcb
AISL_VARIANT=no_devkit "$PY" build_carrier_pcb.py   # extra board without the DevKit model, for renders 02/05 only; delete it after
```
After re-exporting Gerbers, rebuild `fab/aisl_glove_carrier_gerbers.zip` (all files in
`fab/gerbers/` except the PDFs and the `.gbrjob`).

### 13.8 Enclosure V3, the PCB fab, and the Blender-vs-CAD question (2026-11-18)

**Enclosure V3 is modelled** in `hardware/enclosure/v3/` (see its `README.md`). State: **fit
prototype on the computer only, nothing printed.** It was started right after JP confirmed
the IMU position, without waiting for the paper fit check and without JP's answers about
printer / strap / screws, using V2's conventions instead (strap loops on the short ends for a
20–25 mm strap, M3 screws, wires out of the −Y long side, USB at the +X short end). If the
PCB changes, V3 must be regenerated.

- Body **74 × 58.9 × 29.4 mm**, 98 mm long over the two strap loops (V2: 122 × 86 × 42, 146).
- Two printed parts: `exports/01_base.stl`, `exports/02_lid.stl`. No cradle: the PCB screws
  onto four corner pads in the base (M3 × 6 into 2.6 mm pilots). Lid: 4 × M3 × 10 into pilots
  in the 5.6 mm thick long walls (there is no room for corner towers because the PCB fills the
  cavity and has its own holes in the corners).
- Openings: USB notch 16 mm wide in the +X wall; 50 mm wide flex-wire notch in the −Y wall
  closed to a 50 × 6 mm slot by a lid apron; two 9 mm lid holes over BOOT and EN. **No IMU
  opening** (IMU is under the DevKit). No name engraving (JP removed it on V2), only small
  BOOT / EN / USB labels.
- Checks: both meshes closed; 0 mm³ overlap between lid, base and 41 envelope boxes of the
  electronics including a 12 × 8.5 mm USB plug (`validation.json`); independent STL check
  passes (`verify_stl.py`).
- Why 29.4 mm tall: socketed DevKit (8.5 mm sockets) + clearance for the USB plug body above it.
- Unverified: everything physical. BOOT/EN hole positions were read off the KiCad 3D model
  (and EN-vs-BOOT sides are from memory); USB plug reach (socket is ≈ 10.5 mm inside the
  wall); screw pilot fit; strap strength; no wire strain relief yet. List in the V3 README.
- **How it was made:** the Blender MCP could not connect (Blender was not open), so the
  script runs Blender **headless**:
  `"C:\Program Files\Blender Foundation\Blender 5.2\blender.exe" --background --factory-startup --python hardware/enclosure/v3/build_enclosure_v3.py`
  (about 40 s; builds, validates, exports STLs, renders five previews, saves the .blend).
  `bpy.context.window` exists in background mode, so the V1 helper functions work unchanged.
- The pictures use the real board exported from KiCad as GLB:
  `"$KC" pcb export glb --subst-models --include-tracks --include-zones --include-silkscreen --include-soldermask --user-origin 101x88.05mm --force -o exports/aisl_glove_carrier_assembled.glb aisl_glove_carrier.kicad_pcb`
  (run in `hardware/pcb/v1/`; 101 × 88.05 = board centre on the KiCad sheet). **KiCad 9.0.7
  writes this GLB in millimetres, not metres**, and puts the board underside at z = 0. The GLB
  is for rendering only; the clearance numbers are typed into the script.

**Is Blender good enough for 3D printing? (JP asked 2026-11-18: "is that good enough for the
3d printing? ... whats the more official free software for that")** Answer given: yes for
printing, because a slicer only needs a closed mesh in real millimetres, which is checked
here. Blender is a mesh/art tool, not CAD: no dimensioned drawings, no STEP export, hard for
teammates to edit by hand. The proper free tools are **FreeCAD** (free, open source, opens the
KiCad STEP directly), **Autodesk Fusion** (free personal/student licence), **Onshape** (free
education plan, in the browser), and for scripted CAD **OpenSCAD** / **CadQuery**. None of
these was found installed on JP's PC (only looked in `C:\Program Files` and
`%LOCALAPPDATA%\Programs`; no slicer found there either). Offered: port V3 to FreeCAD if JP
installs it. **Not decided yet.**

**PCB fab (JP, 2026-11-18: "we're actually planning on getting the pcb done from china ...
aivon.com ... this one"):** Aivon's quote page takes a Gerber zip/rar under 10 MB and says not
to put the PCB source file in the same zip. So the only file needed for the bare board is
`hardware/pcb/v1/fab/aisl_glove_carrier_gerbers.zip`. No BOM / pick-and-place needed (hand
soldering; those are for their assembly service). Form settings are in
`hardware/pcb/v1/README.md` ("Ordering from Aivon"): FR-4, 2 layers, 46.5 × 68 mm, single PCB,
qty 5, 1.6 mm, 1 oz, min spacing "6/6mil↑", min hole "0.3mm↑", HASL, Project File Confirm =
Yes. Their capability page allows boards down to 5 × 5 mm; our rules (0.4 mm tracks, 0.25 mm
gaps, 0.8 mm holes) are far inside any standard process. **Nothing was uploaded or ordered by
the AI**; JP orders with his own account, after the paper fit check.

### 13.9 Enclosure V3 redone in FreeCAD = the master model (2026-11-18)

JP chose "Redo in FreeCAD" after the Blender-vs-CAD answer in §13.8. **From now on the
FreeCAD model in `hardware/enclosure/v3/freecad/` is the master for enclosure V3.** The
Blender files one folder up are the same design and are kept for rendered pictures only;
their STL export was switched off and their `exports/` and print zip were deleted so there is
exactly one set of print files.

- **FreeCAD 1.1.4 was installed on JP's PC on 2026-11-18** with JP's OK ("Yes, install it"):
  `winget install --id FreeCAD.FreeCAD` (official installer from the FreeCAD GitHub releases,
  hash verified by winget). Installed per-user at `%LOCALAPPDATA%\Programs\FreeCAD 1.1\`.
  Command-line tool: `...\FreeCAD 1.1\bin\freecadcmd.exe`; GUI: `...\bin\freecad.exe`.
- Source: `freecad/build_enclosure_v3_freecad.py` (Part workbench scripting: boxes with
  filleted vertical edges, cylinders, cut/fuse). Same parameters and coordinates as the
  Blender script. Run from `freecad/`:
  `"$LOCALAPPDATA/Programs/FreeCAD 1.1/bin/freecadcmd.exe" build_enclosure_v3_freecad.py`
  (15–30 s). Outputs: `AISL-A_Enclosure_V3.FCStd`, `step/01_base.step`, `step/02_lid.step`,
  `step/AISL-A_V3_assembly.step` (with the PCB), `exports/01_base.stl`, `exports/02_lid.stl`
  (lid pre-flipped for printing), `drawings/AISL-A_V3_views.svg` (A4, three views with main
  dimensions, 1.5:1), `validation.json`. Print zip: `freecad/AISL-A_V3_Print_Files.zip`.
- **Better check than Blender's:** the script imports the real populated-board STEP from
  KiCad (`hardware/pcb/v1/exports/aisl_glove_carrier_assembled.step`, 254 solids), moves it
  by (−101, +88.05, +5.9) into enclosure coordinates, and computes the shared volume with the
  base and the lid: **0 mm³ for every solid**, also 0 for base vs lid and for a 12 × 8.5 mm
  USB-plug box. Tallest part to lid underside 3.62 mm; lowest pin to floor 1.69 mm.
- Cross-check: FreeCAD base 36 258 mm³ / lid 11 464 mm³ vs Blender 36 288 / 11 506 (0.1–0.4 %
  apart; FreeCAD has 0.6 mm chamfers on the base bottom and lid top where Blender had a
  0.3 mm bevel on every edge). STLs closed, checked by FreeCAD and by `freecad/verify_stl.py`.
- Limits to tell JP honestly: the `.FCStd` contains generated solids, **not** a sketch/pad
  history, so dimensions are changed in the script, not by clicking; no colours or hidden
  objects are saved because the script runs without the GUI; the drawing sheet is an SVG
  written by the script (outlines from `TechDraw.projectEx` + a few overall dimensions), not a
  FreeCAD TechDraw page.
- Things learned: `freecadcmd` may not define `__file__` (script falls back to `sys.argv`);
  `TechDraw.projectEx(shape, direction)` chooses its own paper axes for side views, so the
  script first transforms the shape so the wanted view looks down Z; `Part.makeWireString`
  + `Part.makeFace(wires, 'Part::FaceMakerBullseye')` gives engraved text headless (font
  `C:/Windows/Fonts/arial.ttf`); FreeCAD writes a `.FCBak` backup on every re-save (now in
  `hardware/enclosure/.gitignore`).

### 13.10 Schematic redrawn to match the PCB (2026-11-18)

JP, 2026-11-18, answering "Redraw the schematic to match the new PCB now?": **"Yes, redraw it"**.

**What exists now** (all in `hardware/pcb/v1/`, same KiCad 9 project as the board, so opening
`aisl_glove_carrier.kicad_pro` shows schematic and PCB together):

| File | What |
|---|---|
| `build_schematic.py` | **The source of the schematic.** Writes everything below. Edit this, not the `.kicad_sch`. |
| `aisl_glove_carrier.kicad_sch` | The schematic, one A4 sheet, KiCad 9 format. |
| `schematic/aisl_glove_carrier_schematic.pdf`, `.png`, `aisl_glove_carrier.svg` | Printable copies for the report. |
| `lib/aisl.kicad_sym`, `sym-lib-table` | Project symbol library: DevKit and MPU6050 module symbols (SnapEDA, converted to KiCad 9, renamed, footprint field pointing at `lib/aisl.pretty`). |
| `lib/snapeda_original_symbols/` | Untouched copies of the two SnapEDA `.kicad_sym` files from `Glove kicad/`. |
| `aisl_ids.py` | Shared by both build scripts: gives a symbol and its footprint the same UUID. |
| `check_schematic_vs_pcb.py` | Independent comparison of schematic netlist vs board, pad by pad. |
| `checks/erc.json`, `erc_report.txt` | KiCad electrical rules check of the schematic. |
| `checks/schematic_netlist.xml` | Netlist KiCad exported from the schematic. |
| `checks/schematic_vs_pcb.json` | Result of the independent comparison (also lists every net). |

**What the schematic contains:** 22 parts, the same as the board: U1 (DevKit), U2 (MPU6050
module), R1–R5 10 k, C1–C5 100 n, J1–J5 (flex JST-XH), J6 (5 V header), H1–H4 (M3 holes).
10 connected nets: `+3V3`, `GND`, `FLEX1`–`FLEX5`, `I2C_SCL`, `I2C_SDA`, `+5V_EXT`, exactly the
table in the PCB README. The 29 unused pins (26 on the DevKit, `INT`/`XCL`/`XDA` on the MPU)
carry no-connect marks. Caps go node → GND (13.6), flex sensors are connectors.

**Checks, all run by KiCad 9.0.7 itself, results on 2026-11-18:**
- ERC (`kicad-cli sch erc --severity-all`): 0 errors, 0 warnings.
- DRC with `--schematic-parity`: 0 violations, 0 unconnected, **0 parity issues**.
- `check_schematic_vs_pcb.py`: 22 = 22 parts, 78 = 78 pads, 0 problems (reference, value,
  footprint and net of every pad).

**What changed on the PCB side, and proof that the copper did not change:**
- `build_carrier_pcb.py` now (a) gives each footprint the UUID of its symbol plus sheet name
  and file, and (b) puts each unused pad on the single-pad net KiCad expects for a no-connect
  pin, e.g. `unconnected-(U1-EN-PadJ2-2)`, `unconnected-(U2-PadINT)`. Names are read from
  `checks/schematic_netlist.xml`, not guessed. This is what KiCad's "Update PCB from
  Schematic" does. Before this, parity reported 29 "Pad missing net given by schematic"
  (parts were already matched by reference, so there were no other parity issues).
- The board was regenerated and Gerbers/drill re-exported, zip rebuilt (9 files, 79 620 bytes).
  A text diff of the Gerbers is useless: KiCad writes items in a different order on every
  build (random internal IDs) and the net names inside changed. So old and new were compared
  **as geometry** (every flash, line, arc and filled region with its aperture, order ignored;
  `hardware/pcb/v1/compare_gerbers.py OLD NEW`, self-tested by comparing F.Cu with B.Cu, which
  it reports as different):
  identical on all 7 layers (F.Cu 135, B.Cu 87, masks 84 + 84, silk 1186 + 347, outline 8
  primitives). Both drill files are identical text. **The board a fab would make is the same
  board as before.** STEP, renders and the 1:1 fit-check PDF were not re-exported for that reason.

**How the schematic file is made (for the next agent):**
- KiCad 9 has **no scripting API for schematics** (`pcbnew` has one, eeschema does not), so
  `build_schematic.py` writes the `.kicad_sch` as text (S-expressions, `version 20250114`).
- Symbols are copied as raw text out of KiCad's own libraries
  (`C:\Program Files\KiCad\9.0\share\kicad\symbols\Device.kicad_sym` etc.) into the file's
  `lib_symbols` block, with the top-level name changed to `Lib:Name`. The two SnapEDA symbols
  are first converted with `kicad-cli sym upgrade --force` (they are 2021 format).
- Pin positions are parsed from those symbols. A pin at library (x, y) on a symbol at
  (sx, sy) with rotation 0 is at sheet (sx + x, sy − y): the library's Y axis points up, the
  sheet's points down. Rotation is counter-clockwise on screen. Every wire starts at a computed
  pin position and everything must sit on the 1.27 mm grid (the script asserts this).
- Connections between blocks use **global labels** (`FLEX1`…, `I2C_SCL`, `I2C_SDA`,
  `+5V_EXT`), so the net names equal the PCB's with no leading `/`. Local labels would give
  `/FLEX1` and break parity.
- `PWR_FLAG` on `+3V3`, `GND` and `+5V_EXT`: the SnapEDA DevKit symbol declares its 3V3/GND/5V
  pins as power *inputs*, so without a flag ERC says the nets have no supply.
- UUIDs are `uuid5(fixed namespace, name)` (`aisl_ids.py`), so re-running gives the same file
  and the symbol-to-footprint links survive regenerating either file. Do not change the namespace.
- H1–H4 are `Mechanical:MountingHole` symbols with `in_bom no`, so parity sees the four
  mounting-hole footprints as wanted.
- Fields on a rotated symbol (J1–J5 are rotated 180°) are written centred, because left/right
  justification flips with the symbol.
- Rendering the PDF to PNG: `pdftoppm` is not installed here; PyMuPDF (`import fitz`) in the
  system Python 3.11 works (`page.get_pixmap(dpi=200).save(...)`).
- Build order matters: `build_schematic.py` first (writes the netlist), then
  `build_carrier_pcb.py`. Re-running the board script changes the `.kicad_pcb` text (new
  internal IDs) but not the geometry; re-export the Gerbers and rebuild the zip after it so
  the fab files always come from the board file on disk.
- First run hit one bug: an `assert` comparing `66.04 - 2.54` with `63.5` failed on float
  noise. Compare with a tolerance.

**Still not covered:**
- Parity proves board = schematic. It does not prove the circuit is what the team wants:
  caps to GND is still not agreed with Paulo, and the MPU6050 pin order is still the
  unverified SnapEDA one (13.7 list).
- The note "use USB or J6, never both at once" on the sheet comes from Espressif's DevKitC
  guidance (one power source at a time), written from memory, not re-read on 2026-11-18.
- The note "the module has its own I2C pull-ups" is what the common GY-521 has; nobody has
  looked at the team's actual module.
- The old KiCad 10 schematic in `Glove kicad/glove/` was not edited. It still shows the old
  circuit. For the report, use the new PDF.
- Nobody has opened the new schematic in the KiCad window yet (only `kicad-cli` and the PDF).

### 13.11 Order placed + full parts list for one glove (2026-11-21)

**Order:** JP reported "okay done" on 2026-11-21 after the cart step, so the Aivon order
`H2P-Y1R-AI41281S` ("NACC Thesis", 5 bare boards, Matte Black / White silkscreen, HASL with
Lead, Project File Confirm = Yes) is taken as **placed and paid**. The AI did not see the
checkout page, the final total, the courier or a tracking number. Whether the paper fit
check was done before paying is not known. Next event: Aivon sends a production file to
confirm; compare it with `hardware/pcb/v1/fab/gerbers/` before JP approves.

**Why JP wants parts:** a teammate already has a working prototype (perfboard); JP wants to
build a second glove himself on the new PCB "so we have different versions".

**Parts for one glove** (list given to JP; nothing here was bought or priced by the AI):

| Group | Item | Qty | Note |
|---|---|---|---|
| Board | Carrier PCB v1 | 1 | 5 ordered |
| Board | 1×19 female header socket, 2.54 mm, 8.5 mm tall | 2 | or 1×20 / 1×40 cut down |
| Board | 10 k resistor, 1/4 W, 1 % | 5 | |
| Board | 100 nF ceramic capacitor | 5 | code "104" |
| Board | JST-XH 2-pin vertical socket (B2B-XH-A) | 5 | |
| Board | JST-XH 2-pin plug with wires, pre-crimped | 5 | 20–30 cm leads |
| Board | 1×2 male pin header | 1 | optional (J6) |
| Modules | ESP32-DevKitC-32D, **38 pins, rows 25.4 mm apart** | 1 | narrow 38-pin clones (22.86 mm) and 30-pin boards do not fit |
| Modules | MPU6050 module GY-521 with its straight 1×8 header | 1 | |
| Sensors | Flex sensor | 5 | model/length **not recorded anywhere in this repo**: ask the teammate which one the prototype uses and buy the same, so both gloves give comparable readings |
| Glove | Thin snug glove, right hand | 1 | signing hand (§1) |
| Glove | Thin stranded wire, heat-shrink, thread or fabric tape | | to extend and fix the sensors |
| Case | Printed enclosure V3 base + lid | 1 | `hardware/enclosure/v3/freecad/exports/` |
| Case | M3 × 6 screws (PCB) / M3 × 10 screws (lid) | 4 / 4 | nylon M3 × 6 at the antenna end if possible |
| Case | Velcro strap 20–25 mm | 1 | |
| Power | Micro-USB **data** cable; small power bank for untethered use | 1 | |
| Tools | Soldering iron, solder, flush cutters, multimeter | | |

The BOM row "M3 screw + standoff" for H1–H4 predates enclosure V3: in V3 the board screws
straight into printed pads, so no standoffs are needed.

**Prices (web search 2026-11-21, Philippine shops, per glove, PHP).** Looked up: flex sensor
2.2" ₱662 (Fulabs), ₱750 (Makerlab), ₱1,250 (Circuitrocks, DFRobot type) → 5 pcs ≈
₱3,300–3,750; ESP32 38-pin ₱350 (Makerlab clone) to ₱831 (Circuitrocks DevKitC); MPU6050
GY-521 ₱92–190 (Fulabs ₱122, MakerPH ₱142, Makerlab ₱159); 40-pin female header strip ₱15
(Makerlab) / ₱38 (e-Gizmo), 2 needed; 10 JST-XH 2-pin leads, 10 cm, ₱50 (Makerlab). AI
estimates, not looked up: JST sockets ~₱50, resistors + capacitors + pin header ~₱30–50, wire
and heat-shrink ~₱100–150, M3 screws ~₱50–100, Velcro ~₱50–100, glove ~₱100–300. **Total
≈ ₱4,300–5,600** plus shop shipping, not counting the 3D print, tools, cable or power bank.
The flex sensors are about three quarters of it. Several listings showed "sold out" in the
search snapshot; stock was not checked live.

**e-Gizmo stock check (2026-11-28).** JP, waiting for the PCBs, asked what to buy and what
e-Gizmo has. Read from the shop's own site (`e-gizmo.net/gizmoshop`, search pages and product
pages, stock label as shown that day; the counter may differ). Product id in brackets
(`index.php?route=product/product&product_id=<id>`).

| Part | e-Gizmo on 2026-11-28 |
|---|---|
| ESP32 38-pin | **In stock**, "ESP-32 DevKitC ESP32 Nodemcu" ₱349 [1536] (WROOM-32D, micro-USB). Also "ESP32 WROOM-32E CH340G" ₱369 [50884], in stock, **width not checked**. |
| MPU6050 GY-521 | **Out**: "For Restocking", ₱92 [537]. In stock instead: MPU6500 GY-6500 ₱160 [1648], a different module. **Do not substitute**: board footprint and firmware are for the GY-521 (the AI did not check the GY-6500 pinout on the listing). |
| Flex (bend) sensor | **Not sold.** "Force-Flex Sensor 500g" ₱175 [49008] is pre-order and is a force sensor, as are the "Force Sensor" items. Wrong part. |
| Female header 2.54 mm | 20-pin ₱19 [1035] **in stock** (buy 2, cut each to 19). 40-pin ₱38 [1037] out ("Ship in 1-3 days"). "Hirel 40" ₱18.50 [47151] is the round machined-pin type: not for the DevKit's square pins. Socket height not stated on the page. |
| 10 k resistor 1/4 W 5 % | ₱0.50 [45197] in stock |
| 100 nF ceramic | ₱5 each [50228], or "10pcs + 10pcs 0.1uF Monolytic" ₱12 [49305], in stock |
| 2-pin board connector | "Male Header Wafer 2-Pins 2.54mm Pitch" ₱3.50 [1057] in stock |
| 2-pin cable | "Female Wafer 2-Pins 40cm 2.54mm Pitch" ₱7 [1050] in stock. Photo shows a plug at **both** ends, so one cable cut in half gives two leads. |
| 1x40 male header | ₱8 [1038] in stock |
| Screws | "SCW-20PR-3X6" ₱45 [48522] in stock; "3x8" ₱2 [47030] in stock; "SCW-20PR-3X10" [48517] and "3X6 Screw" [47029] pre-order. Pages do not say machine or self-tapping. |
| Micro-USB data cable | 1 m "Data and Charging" ₱16 [50484] in stock. Several other cheap ones are marked CHARGING ONLY: avoid. |
| Wire | AWG26 tinned stranded ₱7/m, some colours in stock |
| Heat-shrink | 2 mm and 5 mm both pre-order |
| Velcro strap, glove | not sold |

- e-Gizmo calls JST-style connectors "wafer". The listing says 2.54 mm pitch and does not name
  the series (JST-XH is 2.50 mm; the similar-looking KF2510 is 2.54 mm). Either solders into
  the board's 2-pin footprints. Buy header and cable together so they mate. The enclosure was
  checked against the JST-XH 3D model only.
- **Is the ₱349 ESP32 the wide one?** Measured on the shop's top-view photo, not on a real
  board: board width about 27.8 mm against the photo's ruler, and the two pin rows about
  10.2 pin pitches apart (10 = 25.4 mm, the wide board the PCB needs; 9 = 22.86 mm would be
  the narrow one). The underside photo carries AZ-Delivery markings. So it looks like the
  right one; JP should still measure 25.4 mm between the rows at the counter.
- Rough e-Gizmo basket for one glove without flex sensors, MPU6050, strap and glove: about ₱550.

### 13.12 JP's own glove version, flex sensor size, report pictures (2026-11-21)

**Finger-strap ("gloveless") idea.** JP sent a photo of flex sensors held on bare fingers by
black finger bands and asked what they are called (finger straps / elastic garter bands /
Velcro cable ties all work). He is considering this for his own version. AI advice given: it
keeps skin visible for MediaPipe, which a glove hides; fix the sensor at ONE end only and let
the rest slide under the bands, or it buckles; strain-relieve the solder/pin end; recalibrate
per wearer; data from it must not be mixed with the teammate's glove data. Nothing decided,
nothing built.

**Flex sensor size.** JP asked whether a 2.2" sensor from a Shopee listing is enough
(`shopee.ph/product/52451576/51803035214`). The AI could **not** read the listing: Shopee
redirected the built-in browser to its traffic-verification page. Do not try to get past
that; ask JP for a screenshot. Answer given from general knowledge of the common Spectra
Symbol parts (not re-checked against a datasheet on 2026-11-21): 2.2" has about 55 mm of
sensing length (knuckle + middle joint, not the fingertip joint), about 25 k flat; 4.5" has
about 95 mm (whole finger), about 10 k flat; both work with the board's 10 k resistors.
Suggested 4.5" on index/middle/ring and 2.2" on thumb/pinky, **or** simply match what the
teammate's prototype uses if the two versions should be comparable. Also told him to check
the listing is a bend sensor and not a pressure (FSR) sensor, that it has 2 pins, and that
the price is per piece. The prototype's sensor model is still unknown. Nothing bought.

**Pictures for the progress report** (JP asked which ones to use). All are **3D renders and
drawings of the design, not photos**: no board has arrived and nothing is printed, so
captions must say "3D render" / "design".

| # | File (under `hardware/`) | Shows |
|---|---|---|
| 1 | `pcb/v1/schematic/aisl_glove_carrier_schematic.png` | Circuit diagram |
| 2 | `pcb/v1/renders/04_perspective.png` | Assembled board, DevKit plugged in |
| 3 | `pcb/v1/renders/05_perspective_devkit_removed.png` | DevKit lifted off: MPU6050 underneath, sockets |
| 4 | `pcb/v1/renders/02_top_devkit_removed.png` | Top view with the printed labels (F1 IO39 ..., USB END) |
| 5 | `enclosure/v3/assembly_preview.png` | Enclosure V3 closed |
| 6 | `enclosure/v3/exploded_preview.png` | Lid, board, base apart |
| 7 | `enclosure/v3/internal_layout_preview.png` | Board seated in the base, lid off |
| 8 | `enclosure/v3/freecad/drawings/AISL-A_V3_views.png` | Three views with dimensions (74 x 58.9 x 33.0 mm since the 2026-11-21 revision, §13.14) |
| 9 | `pcb/v1/renders/07_layout_front_copper.png` | PCB layout view, front: copper (red), printed labels, outline |
| 10 | `pcb/v1/renders/08_layout_back_copper.png` | PCB layout view, back copper (blue), seen through the board from the top |

Rows 9-10 were added later on 2026-11-21: teammate Khyler saw the schematic + 3D renders and
asked "yung pcb view?" (the 2D layout as in KiCad's PCB editor). No such picture existed.
Made with `kicad-cli pcb export svg --mode-single --page-size-mode 2 --exclude-drawing-sheet
-l "F.Cu,F.SilkS,Edge.Cuts"` (back: `-l "B.Cu,B.SilkS,Edge.Cuts"`), then PyMuPDF at 600 dpi
(1609 x 1135 px, white background). Read-only export: the `.kicad_pcb` was not touched.
Both layers are mostly solid because each has a GND fill; the thin outlined lines are the
tracks, the white rectangle on the left is the antenna keep-out. A front+back overlay was
tried and dropped: the front fill hides almost all of the back.

Optional extras: `pcb/v1/renders/03_bottom.png`, `01_top_assembled.png`,
`enclosure/v3/usb_end_preview.png`, `wire_side_preview.png`. Not recommended:
`pcb/v1/renders/06_side_flex_edge.png` (small board in a mostly empty frame). The
`enclosure/v2/report_renders_2026-11-07/` set is the **older V2 enclosure for the perfboard**;
use it only to show the earlier design.

- `AISL-A_V3_views.png` is new on 2026-11-21: the existing `.svg` converted with PyMuPDF at
  200 dpi (2339 x 1654 px), nothing else changed. If `build` regenerates the SVG, convert again.
- **Colour mismatch, not fixed:** every PCB render (and the board inside the enclosure
  renders) is **green with white print**; the boards ordered are **matte black with white
  print**. The renders were made before JP chose the colour. Either say so in the caption or
  re-render in black (KiCad takes the mask colour from the board stackup; do it on a copy of
  the `.kicad_pcb` or re-export Gerbers and re-run `compare_gerbers.py` after touching the
  real one). JP was offered the re-render; no answer yet.
- The drawing's own note says "Not printed, not measured", which is still true.

### 13.13 Aivon's production file checked against ours (2026-11-21)

Aivon is processing order `H2P-Y1R-AI41281S` (factory no. `AIV-2Y8259813`) and sent an
"engineering question": confirm the production file `3zr88w.zip`. JP downloaded it; the AI
compared it. Everything is in `hardware/pcb/v1/fab/aivon_production_2026-11-21/`.

**What is in their zip:** `yg/` = the files JP uploaded (byte-identical to
`fab/gerbers/` and to `fab/aisl_glove_carrier_gerbers.zip`, SHA-1 checked) plus the order
sheet in Chinese; `ok/` = their production Gerbers (`gtl gbl gto gbo gts gbs gko drl`, inch
units, own origin) and a CAM job archive `.tgz` (729 entries, not opened: needs their CAM
software).

**Order sheet (translated):** 2 layers, FR-4 Kingboard TG150, 1.6 mm, 1 oz copper, matte
black mask both sides, white print both sides, 46.5 x 68 mm, 5 pcs, leaded HASL, AOI + 100 %
flying-probe test, min hole 0.3, delivery date printed as 11-22, "adding factory number
not allowed: No" (so they may print their number).

**Method:** `hardware/pcb/v1/compare_with_fab_files.py` draws both sets at 50 px/mm in one
frame (their set shifted by 66.6247, -111.4957 mm so the six unplated holes coincide), then
compares pixel by pixel and lists the holes one by one. Result in `comparison_report.json`.

**Result: same board. Four differences, all normal factory preparation:**
1. **Holes:** 84 = 84, every position identical (max error 0.000 mm). Drill sizes are larger:
   plated 0.80 -> 0.95 (20 holes), plated 1.00 -> 1.15 (58), unplated 3.20 -> 3.25 (6). The AI
   reads this as the usual drill oversize so the hole is the design size after plating and
   tin; Aivon did not state it in writing.
2. **Outline:** 68.0 x 46.5 mm, identical, no offset.
3. **Copper, both sides:** tracks and pads grown by about 0.015 mm per side (0.6 -> 0.63,
   0.8 -> 0.83, 0.4 -> 0.43 mm, pads 1.6 -> 1.63, 1.7 -> 1.73), nothing wider than 0.06 mm
   added anywhere. The ground fill is **pulled back about 0.25 mm from the board edge** all
   round (55.5 mm2 per side, one ring). **Our design ran the ground fill right to the board
   edge**, which is a flaw in `build_carrier_pcb.py` that DRC did not report; the factory
   fixed it. For a v2 board, give the zones a 0.3-0.5 mm edge clearance.
4. **Solder mask:** openings slightly larger than the pads (about 0.05 mm per side, unplated
   holes 3.2 -> 3.5), plus a 0.2 mm mask-free line along the board edge. With the copper
   pullback in 3, no copper is exposed at the edge.
5. **Print (silkscreen):** back identical. Front identical **plus the number `8259813`**
   added by Aivon, written vertically, about 1 mm tall and 7 mm long, 0.6-1.6 mm from the
   left (antenna-end) edge, 5-11.7 mm up from the flex-connector edge, above the lower-left
   mounting hole. Nothing of ours was removed or covered.

No vias on this board, so the order's "vias open" setting does nothing.

`aivon_preview_front.png` / `aivon_preview_back.png` are **the AI's own drawing** of their
production files (black mask, white print, bare pads, drilled holes), not a picture from
Aivon. Useful in the report as "board as it will be made", since the KiCad renders are green.

**AI advice to JP:** choose "Option 1: The file is correct" and submit (JP does this
himself). Only reason to choose "Other": to ask them to remove the printed number or move it
to the back, which may cost time. Not yet confirmed by JP as submitted.

**Enclosure size question (JP, same day): "isnt this too big? 9 cm?"** 98 mm is only across
the two strap loops; the box is 74 x 58.9 x 29.4 mm. It is the smallest box round this PCB
with the DevKit on sockets. What could shrink it without a new PCB: strap slots under the box
instead of loops at the ends (98 -> 74 long), thinner long walls with corner screw posts
(58.9 -> about 54 wide), DevKit soldered without sockets (29.4 -> about 21 tall, loses the
swap). A real size cut needs PCB v2. JP chose the first one: done, see §13.14 (the
second one turned out not to be possible as described).

### 13.14 Enclosure V3 revised: strap under the box, no loops (2026-11-21)

JP, 2026-11-21: "isnt this too big? 9 cm?" then **"yes shorten the enclosure"** (answering
"Shorten the enclosure by moving the strap slots under the box?").

**Change:** the two strap loops at the ends (12 mm each) are removed. A channel 26 wide x 4.0
deep now runs along X under the whole box; a bar 10 long x 1.6 thick closes it at each end,
leaving a 26 x 2.4 opening above each bar. The strap goes over both bars and round the arm,
so tension pulls the box down. Floor 2.4 -> 2.0 (it is now also the channel roof). Everything
above the floor moved up 3.6 mm; nothing inside the cavity changed (same walls, pads, screws,
notches, lid).

| | before | now |
|---|---|---|
| Length | 98 (74 body + loops) | **74** |
| Width | 58.9 | 58.9 |
| Height | 29.4 | **33.0** |

**The AI told JP "about 3 mm taller" before designing it; the real cost is 3.6 mm.**

**Done in both models** (they must stay equal): `hardware/enclosure/v3/freecad/build_enclosure_v3_freecad.py`
(master: new `strap_channel_width / strap_passage / strap_bar / strap_bar_width`, `STRAP_H`,
`Z_FLOOR_TOP`) and `hardware/enclosure/v3/build_enclosure_v3.py` (Blender, pictures). In the
Blender script the two end cuts are 0.3 mm narrower a side and 0.1 mm lower than in FreeCAD,
only because a first attempt with coincident faces left the mesh non-manifold; volume differs
from FreeCAD by 0.26 %.

**Checks after the rebuild (FreeCAD 1.1, `freecad/validation.json`):** base and lid each one
valid closed solid (base 42 006 mm3, lid 11 464 mm3); 0 mm3 overlap base/lid; 0 mm3 overlap
with all 254 solids of the PCB model and with the USB plug stand-in; clearances unchanged
(tallest part to lid 3.62, lowest pin to floor 1.69, board edge to wall 0.6). `verify_stl.py`
passes after its expected base size was changed from (98, 58.9, 27.0) to (74, 58.9, 30.6).
STL, STEP, FCStd, drawing (SVG + PNG) and `AISL-A_V3_Print_Files.zip` regenerated. All six
Blender pictures re-rendered; `underside_strap_preview.png` is new (shows the channel).
**JP must swap the enclosure pictures in the progress report** if he already put the old
ones in (they show the loops).

**Not checked / open:**
- Nothing printed. The channel roof is a 26 mm bridge when printed open side up; it may sag.
- Bar strength (1.6 mm thick, 26 mm span) and whether a real Velcro strap passes the 2.4 mm
  opening are untested.
- The width was **not** reduced. The AI had listed "thinner long walls with corner screw
  posts, 58.9 -> about 54, no cost" as an option; that was wrong. The PCB fills the cavity
  (0.6 mm gap) and its corners leave no room for screw posts inside, so the lid screws need
  the 5.6 mm walls. A real width cut needs a different lid fixing, e.g. four long M3 x 30
  screws through lid posts and the PCB's own mounting holes into the base (walls 2.4 all
  round -> about 52.5 wide). Not done, not asked.
- Rebuilding FreeCAD prints thousands of progress lines; filter the output for the lines
  starting with BUILT, CHECK, CLEARANCE, STL and DONE.

## 14. Sign-recognition models + the app's Inference screen (2026-11-20)

*(Section added 2026-11-20, numbered 14, placed here before §10.)*

**Request (JP, 2026-11-20):** "can u implement these models in the app. create a separate window
on the app for inference, the user for now should be able to choose what model to test, if they
choose unimodal, turn off the part where it requires either the mediapipe or glove. make the ui
for this separate inference window ux friendly. make no mistakes."

### 14.1 The four checkpoints

JP downloaded them on 2026-11-20 from Google Drive; owner **abadandrei22@gmail.com** (teammate
Andrei), created 2026-11-16. Copies are now in `models/checkpoints/` (115 KB each):

| File | sha256 (first 12) | Meaning |
|---|---|---|
| `multimodal_raw.pth` | `cee8485b556b` | camera + glove, un-augmented data |
| `multimodal_augmented_60reps.pth` | `2a1b19ee6722` | camera + glove, augmented data |
| `unimodal_vision_raw.pth` | `221a3da0f1db` | camera only |
| `unimodal_glove_raw.pth` | `d0f000925094` | glove only |

Each file is a dict `{model_state_dict, history, class_to_idx}`. **Nothing else is stored**: no
preprocessing config, no scaler, no sequence length, no forward() code. **The training
notebook/script and the training dataset are NOT on JP's PC and NOT in the Drive files shared
with JP** (searched D:\, Downloads, Drive). Everything below marked "inferred" was worked out
from the weights; ask Andrei for the training code to confirm.

- Classes (same in all four), index order: `B, E, F, L, R, U, i-love-you` (7).
- Layers (names from the state dict): `conv1d` Conv1d(79 → 32, kernel 3) → `bn1` BatchNorm1d(32)
  → `relu` → `dropout1` → `bilstm` LSTM(32 → 32, bidirectional, 1 layer) → `bn2` BatchNorm1d(64)
  → `dropout2` → `fc` Linear(64 → 7). 27 591 weights.
- `history`: 200 epochs each; last val_acc 1.0 (raw models), 0.991 (augmented).
- The pickles only reference `collections.OrderedDict`, `torch._utils._rebuild_tensor_v2`,
  `torch.FloatStorage`, `torch.LongStorage` (checked by disassembling, nothing executed).
  `models/pth_reader.py` reads them **without torch** and refuses any other pickle global.

### 14.2 What the 79 inputs are (inferred, with numerical evidence)

**Input = the 79 columns of the app's own `_norm.csv` (spec v3), in file order, no scaling:**
`t, g_valid, g_x0..g_z20 (63), g_px, g_py, glove_valid, flex1..5, acc_x/y/z, gyro_x/y/z`.
So one sample = one normalized take = 120 steps × 79 (30 Hz × 4 s). Evidence
(scripts in `models/forensics/`, run `python models/forensics/<n>.py models/checkpoints`):

1. Conv1d weights that never received a gradient stay inside PyTorch's init range
   ±1/√(79·3) = ±0.065. Input channels **2, 3, 4** are untouched in the two raw models that use
   vision: those are `g_x0, g_y0, g_z0`, the wrist relative to itself = always exactly 0.
   (Raw-CSV layout would put `detected, hand_conf, x0` there: not constant zero.)
2. `unimodal_vision_raw`: channels **63–78 untouched**, 0–62 trained.
   `unimodal_glove_raw`: channels **0–62 untouched**, 63–78 trained.
   So the unimodal models were made by **zeroing columns by index**: vision = `[:63]`,
   glove = `[63:]` (the trainer assumed "63 landmark values first, then 16 glove values").
3. `bn1.running_mean − conv bias = Σ(weights) · (mean of each input channel)`. Solving that for
   the glove model (32 equations, 16 unknowns) fits with 2.6 % residual (wrong channel blocks:
   52–76 %) and gives the training data's channel means: `glove_valid` 0.94, `flex1..5`
   0.67 / 0.70 / 0.33 / 0.56 / 0.67 (0 = open, 1 = fist: the two-point calibration), gyro ≈ 0,
   `g_y20` −1.04, `g_z20` −0.24, `g_px` 0.20, `g_py` 0.14. Vision + multimodal solved together:
   `t` mean 1.93 (0…3.97 s ramp → 1.98), `g_valid` 0.89, and landmark means that form an upright
   hand. The means are far from 0, so **no StandardScaler / centering was applied**.
4. Pooling: the backward half of `bn2` has ~10× smaller variance than the forward half in all
   four models, and a single backward LSTM step on the last frame reproduces the backward
   `bn2.running_mean` with correlation 0.90 (multimodal). So the classifier reads
   **`lstm_out[:, -1, :]`** (last time step), not `h_n` and not a mean over time.
5. Conv padding: the same test gives correlation 0.90 with `padding=1` vs 0.79 with `padding=0`
   (0.67 vs 0.57 glove, 0.75 vs 0.66 vision). **`padding=1` is the best-supported value but this
   is the weakest of the five inferences.**

**Consequences / problems found in the training (tell Andrei):**
- The mask boundary is off by 4: columns 63–66 are `g_y20, g_z20, g_px, g_py` (camera values).
  The **"glove-only" model was trained WITH those 4 camera values** (their weights moved), and
  the vision-only model was trained WITHOUT them. Correct split of the 79 columns:
  vision = columns 1–66 (`g_valid` + 65 hand values), glove = columns 67–78.
- Column 0 (`t`, the time stamp 0…3.967 s) is used as a feature. Harmless but not a signal.
- No "no sign" class: the models always answer one of the 7 signs.

### 14.3 What was built (2026-11-20)

**Decision: no TFLite / ONNX / PyTorch Mobile.** The network has 27 591 weights, so its forward
pass is written in plain Kotlin in `:core` (`SignModel.kt`) and compared with real PyTorch in a
unit test. Reasons: no new native library (MediaPipe's are already not 16 KB aligned), no
PyTorch → ONNX → TFLite conversion of an LSTM to trust, testable on the PC without a phone,
~3 ms per prediction. This replaces "export TFLite" in the old next-step 7.

| Path | What |
|---|---|
| `models/checkpoints/*.pth` | The four originals. |
| `models/pth_reader.py` | Checkpoint reader, no torch, no arbitrary pickle code. |
| `models/export_models.py` | `.pth` → `shared/models/<id>.aislm`. **The only place** that holds what a checkpoint does not store: `COMMON` (79 inputs, 120 steps, 30 Hz, `conv_padding=1`, `pooling=last_step`, feature spec 3) and per model `title`, `camera`/`glove` = `required/optional/off`, `zero_cols`. Run: `python models/export_models.py` (numpy only). |
| `models/make_model_golden.py` | Real PyTorch reference → `shared/golden/sign_model/` (7 input cases × 4 models: logits, probabilities, top class). Loads each checkpoint with `strict=True`. Needs torch. |
| `models/forensics/` | The evidence scripts of 14.2. |
| `models/README.md` | How to add or replace a model. |
| `shared/models/*.aislm` | What the app bundles (Gradle `sharedAssets` task copies them into the APK assets). Format: `AISLM1\n`, int32 header length, `key=value` text header, float32 tensors. |
| `android/core/.../SignModel.kt` | Parser + forward pass (mask → Conv1d → BN → ReLU → BiLSTM → last step → BN → Linear → softmax). Refuses unknown pooling/format, wrong tensor sizes, NaN input. |
| `android/core/.../SignWindow.kt` | 4 s of live data → 120 × 79 features by running the recorder's own code (`FrameRow.build` → `TakeSync.sync` → `Normalizer.normalizeTake`). `gridFrames()` = the no-camera case. |
| `android/core/src/test/.../SignModelTest.kt` | 6 tests (below). |
| `android/app/.../InferenceActivity.kt` + `res/layout/activity_inference.xml`, `item_model.xml` | The Inference screen. |
| `android/app/.../ProbBarsView.kt`, `GloveView.kt` | Probability bars; flex/IMU panel shown when the camera is off. |
| `android/app/.../AppSession.kt` | Shared by both screens: the one `GloveBle` connection and the session's flex calibration. |
| `android/app/src/test/.../InferenceScreenTest.kt` | Screen tests on the JVM (Robolectric), write PNGs to `android/app/build/inference_screens/`. |

**Changes to existing code (small, on purpose):** `MainActivity`: new full-width button
"Test a trained model →" (`btnInference`, top of `activity_main.xml`; refuses while a take or
calibration is running); glove now comes from `AppSession.glove()`, flex calibration is stored in
`AppSession.flexCal` (so a calibration done on either screen counts on both);
`onStart()` re-takes the camera after the Inference screen; `onDestroy()` stops the glove only
when the activity is really finishing. `CameraPipeline`: new `stop()` (unbinds only its own
stream), `running`, and `start()` no longer binds if `stop()` was called meanwhile.
`AndroidManifest.xml`: `InferenceActivity` (portrait, not exported). Gradle: `.aislm` assets,
`models.dir` for `:core:test`, Robolectric test dependencies for `:app`.
Nothing in the recording / normalization path changed; `make_golden.py` was not re-run and
did not need to be.

**How the screen works**
- Open it with "Test a trained model →" on the recorder screen. Top card = the model; tap it to
  choose one of the four (it lists every `.aislm` in the APK, ordered by the header's `order`;
  the last choice and mode are remembered).
- **Only what the model uses is switched on and asked for** (header fields `camera`, `glove`):
  - Multimodal (both files): camera + MediaPipe, glove, flex calibration.
  - Vision only: camera + MediaPipe. Glove chip says "not used", calibration "not needed", the
    screen never waits for the glove or Bluetooth permission. (The BLE link itself is left
    alone if it is up: dropping it would throw away the recorder's calibration.)
  - Glove only: **camera and MediaPipe are off** (camera chip "off · not used"), the picture is
    replaced by a flex-bar / IMU panel. A switch "Also use the camera (how this model was
    trained)" turns the camera on to feed the 4 leaked columns (14.2); default off.
- Three status chips (camera / glove / calibration) + one message in the picture area say what is
  missing; the main button is always the next useful action: Allow camera / Allow Bluetooth /
  Calibrate glove / Start take / Cancel / Pause / Resume.
- Calibration here = the same two-point routine as the recorder (sends `CAL`, open hand 3 s,
  fist 3 s, last 1 s averaged, `FlexCalibration.fromSamples`).
- **Live**: every 0.3 s the last 4 s (window ends on the newest frame, or newest glove sample
  when the camera is off) → prediction. It first waits until 4 s have been collected since the
  inputs became ready. **4 s take**: 3 s countdown, then exactly 4 s, like recording a take;
  this is the mode that matches the training data most closely.
- Result card: top sign + percent, a bar per class, and a line "hand in X % of the 4 s · glove
  in Y % · ms". Below 60 % it says "Not sure". Under 50 % tracked hand / glove data it warns.
  No tracked hand at all (camera models) or no glove data → no answer is shown.
- Inputs that a model does not use are also zeroed by the model's own mask (`zero_cols`), so
  the result cannot depend on them (unit-tested).

**Verified on the PC (2026-11-20), nothing on a phone yet:**
- `torch.load(..., weights_only=True)` + `load_state_dict(strict=True)` works for all four
  with the reconstructed module (torch 2.15.0 CPU, in a throwaway venv, not in the repo).
- `.aislm` tensors = checkpoint tensors, bit for bit (checked by numpy and by torch).
- `:core:test`: 17/17 (11 old + 6 new). Kotlin vs PyTorch logits on 7 inputs × 4 models:
  largest difference **2.7e-6**; same top class everywhere. The 7 inputs: random, zeros, a
  desktop take, two phone takes with a calibrated glove, a "training-like" synthetic one, wide
  random.
- `SignWindow` on the golden take = the Kotlin normalizer applied to the take CSV the Python
  recorder code wrote: bit-equal (so live features = recorded-take features).
- `:app:assembleDebug` builds; the APK contains the four `.aislm` files.
- `:app:testDebugUnitTest`: 9/9 (`InferenceScreenTest`, Robolectric 4.14.1 with native graphics,
  Android 15 runtime, on the JVM). It opens the real activity and layout and checks: the four
  models are listed in order and the choice/mode is remembered; vision model → glove "not
  used", calibration "not needed", never asks for Bluetooth; glove model → camera "off · not
  used", camera view replaced by the glove panel, camera not running, never asks for the camera
  permission; multimodal → asks for both; the result card shows PyTorch's answer for a golden
  input, flags "Not sure" under 60 % and "do not trust" under 50 % tracked hand; fits a
  411 × 891 dp phone without scrolling and scrolls on a 360 × 640 dp one (the first version
  squeezed the picture area to 28 dp there: fixed with a ScrollView + 176 dp minimum).
  Screenshots of every state: `android/app/build/inference_screens/*.png` (regenerated by the
  test; looked at by the AI on 2026-11-20).
- Robolectric note for the next agent: its first run downloads a 200 MB Android runtime jar
  (`android-all-instrumented-15-robolectric-12650502-i7.jar`) and its own downloader **hung with
  no timeout** on JP's connection (23 min). Fix used: kill the Gradle test worker, download the
  jar with `curl -C -` from `https://repo1.maven.org/maven2/org/robolectric/android-all-instrumented/15-robolectric-12650502-i7/`
  into `~/.m2/repository/org/robolectric/android-all-instrumented/15-robolectric-12650502-i7/`,
  check it against the `.jar.sha512` next to it. It is cached there now on JP's PC.
- Android lint was started and cancelled (it was also downloading); not run.
- **First run on a phone, 2026-11-20 13:46, Nothing Phone A059 (serial 00149157O002357):**
  `AISL-A_app_2026-11-20.apk` installed with `adb install -r` (USB debugging had to be switched
  on first; Windows showed the phone only as an MTP device "A059" until then). App starts, no
  crash in logcat. Inference screen in dark mode, model "Vision only": camera picture live,
  chips "Glove: not used" / "Calibration: not needed", live prediction shown ("R 98 %", hand in
  74 % of the 4 s, 15 ms per window incl. feature building). Android shows the known
  "16 KB compatible" warning dialog for MediaPipe's libraries at start (§7): tap OK.
  **Still not done on the phone:** glove models (glove was not connected: chip "scanning"),
  calibration from this screen, 4 s take mode, and any accuracy check with the 7 signs.
- **Not verified:** the screen on a real phone (no phone was connected; the emulator on JP's
  PC cannot start: "Android Emulator hypervisor driver is not installed"), real camera/glove
  timing in the new screen, and **recognition accuracy** (no training data here; the only real
  takes on this PC are hello / home / thank-you, which are not among the 7 classes).

**Glove "does not connect to the phone" (JP, 2026-11-20 ~13:56): what it really was.**
JP tried the Play Store app *Serial Bluetooth Terminal* and got "read failed, socket might
closed or timeout". Read from `adb shell dumpsys bluetooth_manager` on the A059:
- 13:56:10 → 13:56:15: an **RFCOMM / SPP (UUID 00001101) connect to the glove failed**. That is
  Bluetooth *Classic* serial. The glove runs `hand_sign_glove_ble.ino` (name `AISL_Glove`), which
  is **BLE only** and has no serial port, so a Classic terminal can never connect; that error
  text is what Android gives for it. (The old Classic firmware is named
  `ESP32_Glove_Controller`.) Not a fault of the glove or the app.
- 13:58:34: **`com.aisla.app` scanned (found the glove in 118 ms) and connected over BLE**; the
  link stayed up (ACL LE: Y, encrypted). So the glove does connect to the phone.
- Why it looked unconnected: (1) the Inference screen was on "Vision only", whose glove chip said
  "not used" (now "connected · not used" when the link is up); (2) the app only scans while it
  is on screen: Android freezes it in the background (log: "sync unfroze ... com.aisla.app"), so
  nothing happens while another app is in front; (3) at 13:46 the chip said "scanning": the
  glove was not advertising then (off, still booting, or held by another device) - not
  determined.
- The glove is also **paired** in the phone's Bluetooth settings (bond with LE keys). Not needed
  for the app. If the ESP32 is re-flashed later and the app then loops on connect/disconnect,
  remove "AISL_Glove" under Settings > Bluetooth (Forget) and let the app connect by itself.
- The laptop's Bluetooth was off at the time, so the PC was not holding the glove.
- 14:06: rebuilt APK (glove chip "connected · not used") installed with `adb install -r`; the
  app reconnected to the glove 5 s later by itself. Recorder screen then showed
  **GLOVE 49 Hz, IMU OK, SYNC gap 2 ms (max 9)**: data is streaming.
- **Two things seen on that screen that need a look (not caused by the new code, it was the
  recorder screen):** (a) **CAMERA 9.5 fps, MediaPipe 100 ms/frame** (this phone did ~39 ms /
  21 fps on 2026-10-28) with no hand in view; cause unknown (phone hot / battery saver /
  palm-detector running every frame while no hand is found?). At under ~10 fps the frames are
  more than 100 ms apart, so `Normalizer` marks grid steps invalid (`MAX_GAP_SEC = 0.10`) and
  the models get holes: check the Camera chip's fps before judging a model. (b) flex read
  **F1 0, F2 0, F4 0, F3 -1974, F5 -1142** in one snapshot (glove state unknown, not
  calibrated): if F1/F2/F4 stay at exactly 0 while bending, those channels are pinned (wiring /
  ADC rail) and the two-point calibration will refuse them.

**Installed on a second phone, 2026-11-20 14:18:** Samsung Galaxy A56 (SM-A566B, Android 17,
adb serial `RRCY608SYYV`), same APK (`AISL-A_app_2026-11-20.apk`, built 14:02), `adb install -r`,
app launched. Nothing tested on it yet beyond starting. With two phones around: the glove
connects to whichever phone has the app on screen first; the other one stays on "scanning".

**Bug found by JP on the phone and fixed, 2026-11-20 14:22 ("Calibration stopped. The glove
stopped sending data" although the glove chip showed 49 Hz):** the Inference screen's
calibration aborted when no glove sample arrived for 0.5 s (`GLOVE_FRESH_SEC`). But the first
thing a calibration does is send `CAL`, and the firmware then **stops streaming while it zeroes
itself**: `calibrateSensors()` in `hand_sign_glove_ble.ino` takes 50 samples with `delay(10)`
(about 0.7 s, more if it re-inits the MPU first). So every calibration on this screen stopped
immediately. The recorder screen never had that check, which is why Cal worked there.
Fix: `InferenceActivity.calibrationLost()` + `CAL_STALL_SEC = 2.5` (abort only if the link is
down or nothing arrived for 2.5 s); a glove that is really dead is still caught at the end by
`FlexCalibration.fromSamples` ("too few glove samples"). New test
`calibrationSurvivesTheGlovesZeroingPause`. Why the PC tests missed it: they have no glove, so
nothing exercised the calibration with a real stream. **Lesson: any "is the glove alive" rule
must allow the ~0.7 s CAL pause.**
Verified on the Galaxy A56 at 14:23 after reinstalling: JP calibrated on the Inference screen,
chips "Camera: hand tracked", "Glove: connected · 50 Hz", "Calibration: done"; **Multimodal
model, live mode, open gloved hand → "B 90 %"** (F 9 %), "hand in 70 % of the 4 s · glove in
99 % · 31 ms". First complete camera + glove + calibration + model run on a phone. One sign,
one look: not an accuracy measurement. "Hand in 70 %" with the hand held in view suggests the
frame rate is low enough to leave gaps (see the 9.5 fps note above).

**GitHub, 2026-11-20 14:30-14:36 (JP: "Yes, push", then "can you make in the github a releases
tab to put the apk after"):**
- Branch `android-app` pushed to `Khylerr/THESIS` (PR #1 now has 5 commits): `97010838` models +
  Inference screen, `d7ebf777` hardware files. The first `git push` failed with **HTTP 408** (the
  hardware commit is a 78.5 MB pack and the connection was ~160 kB/s). What worked: push the
  small commit alone (`git push origin 97010838:refs/heads/android-app`), then
  `git -c http.postBuffer=209715200 -c http.lowSpeedLimit=0 -c http.lowSpeedTime=999999 push origin android-app`
  (took 4 min).
- **Release created:** https://github.com/Khylerr/THESIS/releases/tag/app-2026-11-20 , tag
  `app-2026-11-20` on `d7ebf777`, marked **pre-release**, asset `AISL-A_app_2026-11-20.apk`
  (59 343 843 bytes, sha256 `ddc1b56f…333ab5c1`, debug build with the calibration fix; the same
  file as `D:\College\Thesis\AISL-A_app_2026-11-20.apk`). The repo is **public**, so the APK
  and the model weights are downloadable by anyone.
- Next APK: build (`:app:assembleDebug`), copy to `D:\College\Thesis\AISL-A_app_<date>.apk`, then
  `gh release create app-<date> "<apk path>" --repo Khylerr/THESIS --target <full commit sha> --title "..." --notes-file <file> --prerelease`
  (`--target` needs the **full** 40-character sha or a branch name; a short sha gives
  "target_commitish is invalid"). To replace the file of an existing release:
  `gh release upload app-2026-11-20 "<apk path>" --repo Khylerr/THESIS --clobber`.

### 14.4 Open points / what to ask Andrei

1. **Send the training notebook/script.** Needed to confirm: conv `padding` (inferred 1),
   pooling (inferred last time step), that the input is the plain `_norm.csv` matrix with no
   scaler, the unimodal masks, and what the augmentation was.
2. The glove-only model's mask leaves 4 camera columns in (14.2). With the camera off (what JP
   asked for) those are 0, which the model never saw in training → its accuracy in the app may
   be lower than its validation accuracy. Compare with the "Also use the camera" switch on.
   Proper fix = retrain with vision = columns 1–66, glove = columns 67–78.
3. Was the data recorded with the phone app, the desktop recorder, or both? Which hand, which
   camera distance? (Position columns `g_px, g_py` and the `t` column are used by the models.)
4. Record a few takes of the 7 signs with the app and check the models on them (the Inference
   screen in "4 s take" mode, or offline: `_norm.csv` → `make_model_golden.py`-style script).

## 15. Testing for the adviser (PRO2 requirements, 2026-11-28)

### 15.1 What the adviser asked
Dr. Cabatuan's *PRO2 Testing, Validation, and Demonstration Requirements*
(`D:\Downloads\PRO2_Testing_Requirements_and_Test_Matrix.docx`, copy in `tests/template/`):
every SO covered by ≥ 1 test, pass criterion fixed **before** testing, test levels UT (unit),
IT (integration), ST (system), PT (performance/reliability), EH (error handling/boundary), RT
(regression); repeated trials with N, mean, spread, worst case, instruments named; for each test:
procedure, conditions, expected vs actual, raw data, hw/fw/sw version, evidence link; failed tests
reported with corrective action and retest; raw data + scripts + dated logs in the private GitHub
repo; an unedited captioned video per Test ID (hardware and screen in the same shot, date and
version shown, start-up, normal use, ≥ 1 measurement, ≥ 1 failure-and-recovery), link shared with
adviser and panel. "Validated only when a significant objective has passed test backed by measured
data and video evidence."

### 15.2 What was done (2026-11-28, AI, nothing measured)
JP: "u wont be making up any values right. just do whatever you can that doesnt require testing,
then we'll do the testing with the glove". So the matrix has **only planned columns** filled;
Actual result, Status, video times are blank.
- `tests/TEST_PLAN.md`: 37 tests mapped to SO1–SO6 + GO. Pass criteria copied from the SO text in
  the latest manuscript. Where the SO wording is open, a proposed criterion is marked `*` (e.g.
  UT-05 static hold read as "SD of normalized flex ≤ 0.02", PT-01 as "p95 of read + one-way BLE
  ≤ 20 ms", IT-02 "every frame ≤ 10 ms from its glove sample"). Team must agree before testing.
- `tests/AISL-A_Test_Matrix_DRAFT.docx`: adviser's template, examples removed, Group/Title
  filled, 37 matrix rows, Objectives Summary with targets + test IDs (SO6 and GO rows added),
  failed-tests table and video line blank. Built by `tests/tools/build_matrix_docx.py` with
  python-docx; rendered through Word to PDF and looked at (8 landscape pages, layout OK).
- Tools in `tests/tools/` (status table at the end of `TEST_PLAN.md`): `take_stats.py` (take
  JSONs → per-take CSV + N/mean/SD/min/max + pass checks), `static_hold.py` (UT-05 on
  `_norm.csv`), `glove_log.py` (bleak logger: packets, STATUS, PING/PONG, connect/disconnect
  events, meta; never overwrites), `glove_stats.py` (sampling vs received rate, loss, intervals,
  flags, channel ranges, RTT, reconnect time, serial timing log). glove_stats was checked on a
  synthetic log with known answers; take_stats/static_hold only run on pilot data to prove they
  work (those numbers are NOT results). glove_log run without a glove (scan → not found, clean
  exit); **never run against the real glove yet**.
- Firmware: `PRINT_TIMING_US` flag (§8). Compiled with arduino-cli from the Arduino IDE install
  (`%LOCALAPPDATA%\Programs\Arduino IDE\resources\app\lib\backend\resources\arduino-cli.exe
  compile --fqbn esp32:esp32:esp32 ...`) with the flag off and on: 1,135,811 / 1,135,915 bytes
  (86 %). Not flashed.

**Design finding (calculation from nominal values, not measured):** flex filter = 0.1 µF on the
ADC node, which sees R_flex ∥ 10 k. f_c = 1/(2π (R_flex ∥ 10k) C): 318 Hz (R_flex 10 k), 223 Hz
(25 k), 159 Hz (open). SO1 asks ≤ 25 Hz (= Nyquist at 50 Hz, i.e. an anti-alias filter). Needs
C ≥ 1.3 µF for 10 k sensors (≥ 0.9 µF for 25 k). 2.2 µF ceramic, same 5 mm footprint → ~7–15 Hz,
no PCB change. Side effect: τ = RC ≈ 11–22 ms of lag on slow signals, which eats into the 20 ms
latency budget (PT-01). Decision for the team (Paulo: circuit). Flex resistances are the rough
HANDOFF §13.12 figures, not datasheet or meter values.

### 15.3 Still missing before all tests can run
(App timing log for PT-06/PT-07: built, §15.4.) Tap-test analysis (IT-03); split/augmentation
checker (UT-08, needs Andrei's training code); a
"no sign" class or confidence rule (EH-06); T5 + TTS (UT-11, IT-04, ST-05); the dataset (SO3–SO6).
Risks already visible in pilot data (2026-10-28, old versions, not test results): fps ~20–28 vs
SO2 ≥ 30; vision ~32–40 ms/frame vs SO4 ≤ 30 ms; BLE one-way estimate ~12–15 ms median.

### 15.4 App timing log for PT-06 / PT-07 (built 2026-11-28, JP: "Yes, build it")
**How to use:** Inference screen → **"Timing log" switch in the top bar** (right of "Test a
model"; label becomes "Log <n>" = results logged so far) → use live mode → switch off (toast shows
the folder). Folder on the phone: `Android/data/com.aisla.app/files/testlog/<yyyyMMdd_HHmmss>/`.
Copy with `MSYS_NO_PATHCONV=1 "$LOCALAPPDATA/Android/Sdk/platform-tools/adb.exe" pull
/sdcard/Android/data/com.aisla.app/files/testlog/<name> tests/PT-06/<date>_<label>/`, then
`python tests/tools/app_timing_stats.py <folder>` (PT-07: add `--min-minutes 5 --max-frame-drop-pct 5`).
**Files** (columns = `TestLog.COLUMNS`): `frames.csv` (every MediaPipe frame: exposure time,
arrival, MediaPipe done, convert/MediaPipe ms, hand), `predictions.csv` (every result: newest
frame + glove sample times, inference start/model start/end, on-screen time `t_ui_s`, first draw
`t_drawn_s`, and the derived ms: capture_to_analyzer, vision, glove_delay_above_min, wait, build,
model, inference, render, total), `status.csv` (~1/s: ready/blocking, fps, glove live/Hz/packets/
dropped/bad/connection id, calibration), `events.csv` (log_start/stop, model, mode, pause/resume,
camera_flip, calibration, screen_hidden/visible), `meta.json` (phone, Android, app version + APK
install time, MediaPipe version, model, camera fps range/lens, glove calibration, BLE round trip
30 pings at start and stop, `"closed": true` only after a normal stop → missing = crash/kill).
**Definitions:** all times on `elapsedRealtimeNanos` seconds. total = camera exposure of the newest
frame (glove-only model: newest glove sample's mapped time) → first draw after the result was set
(`ViewTreeObserver.OnDrawListener` on the decor view, added when the log starts). The display adds
~1–2 refreshes after that (not measured). glove_delay_above_min is relative (clock mapping), so
"sensor ≤ 20 ms" uses BLE RTT/2 from meta.json.
**Code:** new `android/app/src/main/java/com/aisla/app/TestLog.kt` (writer thread, flush per row,
meta.json written via temp file + rename); `InferenceActivity.kt`: `Outcome.timing`
(`TestLog.InferTiming`, default null so old tests compile), a `timings` deque next to `frames`
(same lock and trimming, cleared with it), MediaPipe time measured in `onFrame`, model time split
from window build in `infer()`, `logOutcome`/`writePrediction`/`logStatus`/`startTestLog`/
`stopTestLog`; `GloveBle.kt`: read-only `nPackets` counter (+1 per good packet). Layout: switch
added to the top bar, not as a new row, because `InferenceScreenTest.fitsANormalPhoneWithoutScrolling`
failed when it was a row under the buttons (picture area dropped below 250 dp). Recorder data,
models and golden files are untouched (parity rule not affected).
**Checked:** `:app:testDebugUnitTest` 14/14 incl. new `TestLogTest` (files + headers, derived
times on known inputs: total 350 ms etc., switch on/off from the screen writes meta/status and
closes); `:app:assembleDebug` OK; screenshots of the header at 411 dp and 360 dp wide look right.
`tests/tools/app_timing_stats.py` checked on a synthetic log with known answers. **Not run on a
phone yet** (no device on adb). Committed in `4be5d2a1` on `android-app` (one commit with the
sentence strip) and released as pre-release `app-2026-11-28d`. APK to use:
`D:\College\Thesis\AISL-A_app_2026-11-28d.apk` (= the release asset; timing log + T5 v2 + sign→
sentence strip). `..._combined.apk` is the same source built from the working tree; the older
`..._timing-log.apk` has the old T5 and no sentence strip.
**Expected finding (reasoning, not measured):** live mode runs every 300 ms (`LIVE_PERIOD_MS`), so
`wait` is 0–300 ms, plus ~115–130 ms camera delay (`capture_to_analyzer` median in the pilot
takes): total p95 will likely be > 350 ms. Options: shorter live period, report camera delay
separately, or reword the SO4 breakdown. Decide after the first real log.

## 16. Ethics review (URERB / RERC project 2026-291)

Files live **outside the repo** in `D:\College\Thesis\Documents\`. Project leader on the ethics
application = Miguel Andrei B. Abad (Andrei); he uploads via the URERB "Application for Ethics
Review" Google Form and signs Form 7A. Adviser on all ethics forms: Melvin K. Cabatuan.

### 16.1 History
- **Round 1:** submitted 2026-10-02. Review dated 2026-10-14 asked for: token of appreciation,
  recruitment letter template, funding statement in the ICF, clearer data description, benefits.
- **Round 2:** resubmitted 2026-10-23. Sources: `Documents/2026-291_Ethics_Resubmission_Files/`
  (docx), `..._PDFs/`, `..._Drafts/`. What was actually uploaded is in JP's
  `D:\Downloads\Ethics-20261201T015651Z-1-001.zip` (copied from the team Drive on 2026-12-01).
  Checked 2026-12-01: the uploaded consent forms, instruments and proposal PDF are byte-identical
  to the local PDFs; the uploaded 6A, 7A and recruitment letter PDFs have the same text as the
  local docx, but 6A and 7A carry pasted signatures (the local docx have none). The round 2
  proposal exists **only as a PDF** (`PRO1_Proposal_Ethics_Resubmission_23_October_2026.pdf`, made
  in a Google Doc this session could not find on JP's Drive; the team's main proposal doc,
  owned by Khyler, does **not** contain §1.7.2 or the participant budget).
- **Round 3 (this one):** URERB Form 4F review dated **2026-11-18**, letter (Form 20B) dated
  2026-11-20, decision **Minor Modifications**, due **2026-12-01**. Files:
  `D:\Downloads\2026-291-URERB-FORM-4F-Review-Results3.docx`,
  `D:\Downloads\2026-291-URERB-Form-20B-Review-Result-Modifications-Required.docx-2-1.pdf`.
  The only comments are about compensation: remove the bespoke certificate of appreciation
  (confidentiality: it could identify participants) and the negotiated professional fee (looks
  like an inducement); give a fixed amount/token (e.g. 500) to all participants, the same for everyone.
  Form 4F still shows the wrong adviser (Dr. Retchell L. Morales), college (RVRCOB), team (N/A)
  and dates (April 2025–Aug 2027), the same errors we asked them to fix in round 2.

### 16.2 What was done on 2026-12-01 (AI assistant, at JP's request "just access whatever u need. make no mistakes")
Output folder: `D:\College\Thesis\Documents\2026-291_Ethics_Resubmission_2_Files\` (docx + PDF of each):
- `FSL_Signer_Consent_{English,Filipino}_version_4_1_December_2026`,
  `Text_and_Speech_Evaluator_Consent_{English,Filipino}_version_4_1_December_2026`:
  section "Appreciation and any agreed payment" → "Token of appreciation" / "Token ng
  pasasalamat"; the "Payment and expense agreement before consent" fill-in block deleted;
  privacy sentence now says the signed token receipt is kept with consent records. Token text
  (EN): "Every participant will receive a token of appreciation of PHP 500 in cash at the end
  of the session. The amount is the same for all signers and evaluators and is not negotiated.
  You will still receive the full PHP 500 if you stop early or withdraw. No certificate,
  professional fee or other payment will be given. You will be asked to sign a receipt when you
  receive the token." Changes on page 2 of each form. Footer → Version/Bersiyon 4.
- `Institutional_Recruitment_Letter_Template_version_3_1_December_2026`: appreciation paragraph
  replaced with the same fixed PHP 500 token; date + version labels updated.
- `URERB_Form_6A_2026-291_version_3_1_December_2026`: §5.1 compensation paragraph, the
  "Will participants receive compensation?" line, §5.4 withdrawal sentence, §9 data list
  ("signed token receipts"), version labels. Budget now **PHP 3,000–5,000** total
  (6–10 participants × 500), **PHP 750–1,250 per researcher**. Changes on pages 3–4 (Word render, 7 pages).
- `PRO1_Proposal_Ethics_Resubmission_version_3_1_December_2026.pdf` (proposal v3): edited the
  round 2 PDF directly with PyMuPDF (script: `Documents/2026-291_Ethics_Round3_build_scripts/build_proposal.py`; the docx edits are
  `build_docs.py` and `build_7a.py` in the same folder, PDFs made with Word via `topdf.ps1`):
  §1.7.2 "Participant token of appreciation" (printed p. 38), "Total participant budget and
  funding" + one sentence in "Risks, breaks and withdrawal" (p. 39), one sentence in "Records,
  confidentiality and retention" (p. 40), Table 2 totals: participant allocation PHP 3,000–5,000,
  **overall project total PHP 5,706–7,706** (equipment subtotal PHP 2,706 unchanged) and the note
  under it (p. 43). Same fonts (Times-Roman/Bold base-14), same 20 pt line pitch.
- `URERB_Form_7A_2026-291_version_3_1_December_2026`: cover letter with two response rows
  (research project; ICF), page references, and a repeated request to fix the Form 4F details.
  Now has three rows (the third covers the consistency fixes). **Signed** by Andrei and
  Dr. Cabatuan on 2026-12-01: JP supplied the signed PDF, and its text was checked to be
  word-for-word identical to the generated one (only a signature image was added on p. 3). It replaced
  the unsigned PDF in `2026-291_Ethics_Resubmission_2_Files/` (unsigned kept as
  `..._unsigned.pdf`), in the `_PDF/URERB FORMS 6A 7A/` folder and in both zips
  (`2026-291_Ethics_Resubmission_1_December_2026.zip`, `..._PDF.zip`). The READ ME in the main zip
  was updated. Script: `rezip_signed.py` (scratchpad, one-off).
- Form 6A v3 **signed** (2026-12-01): JP supplied the 22 Oct 6A PDF (LibreOffice export, Downloads).
  Its signatures are PDF annotations on p. 6 (5 Stamp images, 5 FreeText dates 09/23/2026 and the
  adviser's 09/25/2026, 1 Ink layer with the check marks; the adviser's box was not ticked in
  October either and was left as is). `sign_6a.py` flattens only the annotations into a copy and
  places each on the v3 p. 6 row with that row's offset (dy 56.5-57.2 pt, dx 0). Checked: pages 1-5
  and 7 are pixel-identical to the unsigned v3; p. 6 text differs only by the five dates; the
  privacy-consent paragraph is word-for-word the same as in October. Installed like the 7A
  (`..._unsigned.pdf` kept; both zips and READ ME updated). Scripts copied to
  `Documents/2026-291_Ethics_Round3_build_scripts/` (`sign_6a.py`, `rezip_signed*.py`).
- Highlighting: all **round 2 highlights were removed** from every document (in the proposal PDF
  the 123 yellow `1 1 0 rg` fills were recoloured white; a pixel check confirmed that on the 102
  unedited pages the only change is yellow→white and the text is identical). Only round 3
  changes are yellow. Deletions are not shown in the documents; Form 7A describes them.
- Data Gathering Instruments v2 not resubmitted: they contain no compensation terms (checked).
- Verified: all eight PDFs scanned, no certificate/fee/old-budget wording left; amounts agree.

### 16.3 Decisions made by the AI assistant without asking (JP: confirm or change)
1. **PHP 500 cash** per participant (the reviewer's own example; 10 × 500 = 5,000, the bottom of
   the round 2 budget range).
2. **Full token even if the participant stops early or withdraws.** Andrei's round 2 notes
   (`Andrei_Consolidation_Notes_2026-291.docx`) flagged that taking it away would be a penalty
   for withdrawing.
3. Given **at the end of the session**, **signed receipt** kept with the consent records (not
   with the coded data, for confidentiality). No expense reimbursement either: anything negotiable
   would bring back the "negotiated payment" problem.

### 16.4 Still to do / open issues
- ~~Sign Form 7A~~ and ~~6A signature page~~ (both done 2026-12-01, see §16.2). Andrei:
  upload all files in the Google Form as **Resubmission** by 2026-12-01.
- **Fixed later on 2026-12-01 (JP: "do what u think is best"):** (a) the signer session was 90 min
  in the consent forms, 6A and letter but 120 min in proposal §1.7.2 (printed p. 37) and in round 2's
  signed 7A. The proposal now says ~90 min (60 recording + 15 fitting/calibration + 15 breaks), the
  team's planning figure from Andrei's notes. (b) The proposal's AI Disclosure (p. 93) and AI
  Compliance Table (p. 94, "Proposal writing" row) now disclose that an AI assistant helped with the round 3 edits.
  Form 7A v3 has a third row explaining both. A positional word diff checked that every new or
  changed word in the proposal is highlighted.
- The proposal PDF has no editable source. The next proposal revision should start from this v3 PDF
  or from the team's Google Doc copy, if one exists.

## 17. "FE" models (2026-11-30) + the adviser's robustness requirement (2026-12-01)

*(Section added 2026-12-01, numbered 17, placed here before §10. Nothing built yet: this is
what was found and what is proposed. Proposals are NOT approved by JP until he says so.)*

### 17.1 What the adviser asked (JP, 2026-12-01, after a meeting with Dr. Cabatuan)

JP: "he really emphasized that we needa show why multimodal is better than unimodal computer
vision and unimodal glove. we really need to show its robustness." and "our prof really wants to
see a sign that doesnt work with computer vision only, that is fixed with multimodal".
JP's own points: (a) the app's multimodal mode refuses to answer unless BOTH camera and glove
work, which defeats the purpose: it should keep running when one fails; (b) train on three
versions of the data (both, vision zeroed, glove zeroed); (c) do signs with movement need the IMU?

### 17.2 The five new checkpoints (from Andrei's Drive zip `THESIS_MODELS_FE`, dated 2026-11-30)

Copied to `models/checkpoints/fe_2026-11-30/`. Read with `models/pth_reader_np.py` (= the old
`pth_reader.py` plus plain numpy arrays, still no torch, still refuses unknown pickle globals;
the old reader refuses these files with "blocked global numpy._core.multiarray._reconstruct").

| File | arch | Weights | Last val_acc |
|---|---|---|---|
| `unimodal_vision_fe.pth` | `cnn_bilstm` | 27 561 | 1.0 |
| `unimodal_glove_fe.pth` | `cnn_bilstm` | 27 561 | 1.0 |
| `multimodal_fe_no_drop.pth` | `cnn_bilstm` | 27 561 | 1.0 |
| `multimodal_fe_moddrop.pth` | `cnn_bilstm` | 27 561 | 1.0 |
| `dualbranch_fe_moddrop.pth` | `dual_branch_cnn_bilstm` | 36 016 | 1.0 |

Unlike the 2026-11-16 files, **these store their own settings** (same in all five):
`in_channels 102`, `window_size 60` (= 2 s at 30 Hz, was 120), `stride 5`, `conv_padding 0`
(was inferred 1 for the old ones), `pooling last_step`, `spec_version 4`, `feature_cols`,
`vision_group_idx` (0–62), `glove_group_idx` (63–101), `scaler_mean` / `scaler_std` (a
StandardScaler IS used now), `history` (80 epochs), `class_to_idx`.
- **Correction (see §17.5): the leakage suspicion below is wrong, the split is per recording.**
- **Classes unchanged: `B, E, F, L, R, U, i-love-you`. All seven are static handshapes; there is
  no sign with movement.**
- 102 features = **63 vision**: `g_valid`, `g_x1…g_z20` (60; the always-zero wrist and the `t`
  column are gone), `g_px`, `g_py`; **39 glove**: `glove_valid`, `flex1..5`, `acc_x/y/z`,
  `gyro_x/y/z`, then 27 engineered ones: `flex_d21, flex_d32, flex_d43, flex_d54, flex_d13,
  flex_d14, flex_d15, flex_mean, flex_std, flex_range, dflex1..5, acc_mag, gyro_mag, acc_sma,
  gyro_sma, acc_ux, acc_uy, acc_uz, theta_x, theta_y, theta_z, jerk_mag, ang_acc_mag`.
  The two valid flags have scaler mean 0 / std 1 (passed through unscaled).
- The off-by-4 mask of §14.2 is fixed: vision model's conv weights are untouched for channels
  63–101, glove model's for 0–62 (same init-range test as §14.2).
- Dual branch: `v_conv` Conv1d(63→32,k3) + `v_bn`, `g_conv` Conv1d(39→32,k3) + `g_bn`, concatenated
  (64) → BiLSTM(64→32, bidirectional) → `bn2` → `fc`(64→7).
- **"moddrop" = modality dropout = JP's idea (b) is already in these two files.** How exactly
  (probability, zeroed before or after the scaler, whether the valid flag is also set to 0) is
  NOT stored: ask Andrei.

**Cannot run in the app yet.** `SignModel.kt`/`.aislm` assume 79 inputs, 120 steps, no scaler,
one conv. The 27 engineered features' formulas (window of `acc_sma`, units of `theta_*`, how
`dflex`/`jerk` are differenced, what happens at invalid steps) are not in the checkpoint and
cannot be recovered from weights: **the training notebook is required** (same ask as §14.4-1).

**Warning signs in the numbers (tell the adviser nothing until checked):** every model has
val_acc 1.0, three of them already in epoch 1 while train_acc was 0.94–0.96. With 60-step windows
at stride 5 cut from 4 s takes, neighbouring windows overlap by 55 steps; if train/val was split
per window (not per take or per signer) the validation set is nearly a copy of the training set.
Also glove-only = 1.0 although R and U differ only by crossed fingers, which 5 flex sensors
should hardly see. Needs the split code (test UT-08).

### 17.3 Assessment given to JP (2026-12-01, AI assistant; proposals)

1. **Agree: multimodal must not require both inputs.** Today `SignModel.Need.REQUIRED` for both
   in the multimodal `.aislm` headers, and `InferenceActivity` shows no answer when no hand was
   tracked or `gloveValidFrac == 0`. With a moddrop model the rule becomes: answer with whatever
   is alive, show which input is missing, refuse only when both are gone. The missing input must
   be fed exactly as it was in training (see the question for Andrei above).
2. **On clean data there is nothing to show**: all three kinds score 100 % on 7 easy static
   signs. The claim to prove is not "higher accuracy" but (i) each single modality has a failure
   the other one covers and (ii) the fused model degrades gracefully.
3. **Movement:** the camera features are wrist-centred and palm-scaled, so finger shape is seen
   but hand travel only through `g_px, g_py` (2 values, image-plane only, disturbed by the
   handheld phone moving, lost with motion blur/leaving the frame). The IMU measures movement
   directly at 50 Hz. So camera = partly, IMU = the reliable source. Current classes cannot test it.
4. **Signs proposed for the demonstration (need the team's/FSL check):** same handshape, differs
   only by movement → vision-only confuses, glove/IMU separates: **I vs J**, **index-point (D/1)
   vs Z**, N vs Ñ. Same finger bend, differs by spread/crossing → glove-only confuses, camera
   separates: **U vs V vs R** (U and R are already in the set). Fusion gets both groups.
5. **Evaluation proposed:** 4 models (vision, glove, fused no-drop, fused moddrop) × conditions
   (normal; camera: low light with lux values, hand partly out of frame, occluded, fast motion;
   glove: BLE off, one flex unplugged, bad calibration), split by signer or at least by take,
   per-class confusion matrices. First offline on the test set (zero / corrupt one modality),
   then a few physical runs on the phone.

### 17.4 JP's answers (2026-12-01)

- **Movement signs:** can be added later, no deadline ("we'll be the ones signing just as an
  arbitrary test"). So the team signs them themselves; not part of the participant protocol.
- **Dataset:** JP does not know the number of signers/takes; it was recorded **with the phone app**.
- **What the adviser wants as evidence: a video** (not specified further: assume a screen/phone
  recording of the app showing vision-only failing, glove-only failing, fused model still right).
- **Training notebook/dataset:** JP does not have it and will ask Andrei "later". Searched JP's
  Google Drive on 2026-12-01 (titles with THESIS_MODELS / moddrop / dualbranch, and all
  notebooks changed since 2026-11-10): only Andrei's `TestT5Small.ipynb` is shared with JP. The
  sign-model notebook and dataset are NOT shared with him.
- **What to ask Andrei for (exact list):** (1) the notebook/script that trained the
  `THESIS_MODELS_FE` files; (2) the dataset folder of `_norm.csv` takes (or the raw takes);
  (3) how train/val was split (per window, per take or per signer); (4) how modality dropout
  works: probability, zeroed before or after the scaler, is `g_valid` / `glove_valid` set to 0.
- Not urgent for today; it is the blocker for putting the FE models in the app and therefore for
  filming the video with the real fused model.

### 17.5 Training notebook received; what it settles (2026-12-01)

JP sent `PRO2_THESIS_GloveFE_ModalityDropout_v2.ipynb` (Andrei's, no cell outputs) and one take
`S01_i-love-you_rep01` (raw + `_norm.csv`). Copies: `models/notebooks/`, `models/samples/`.
The dataset itself (`THESIS_TEST.zip` on Andrei's Drive, folder `data_norm`) is still NOT here.

- **Correction to §17.2:** the split is **per recording** (`train_test_split` on the file list,
  80/20, stratified by sign, seed 42), so overlapping windows do NOT leak into validation. The
  100 % scores are honest for this dataset; they are still 7 easy static signs, and validation
  is used as the only held-out set (no separate test set, signer split unknown).
- **Features (spec v4, 102 columns):** made from the app's 79-column spec v3 take. Drops `t`,
  `g_x0/y0/z0`; vision values × `g_valid`; glove values × `glove_valid`; 27 engineered glove
  columns (formulas in `models/fe_v4.py`, copied unchanged from the notebook's Cell 3):
  flex differences, per-step flex mean / population std / range, `dflex` = step difference × 30
  only where this and the previous step are valid, `acc_mag`, `gyro_mag`, `acc_sma`, `gyro_sma`
  (sum of absolute values of the 3 axes, per step: not a time average), `acc_u` = acc /
  (|acc| + 1e-6), `theta` = running sum of gyro/30 **from the first row of the take** (valid
  steps only), `jerk_mag`, `ang_acc_mag`. Everything computed in float32.
- **Scaler:** mean/std per column from valid steps of the training recordings (stored in every
  checkpoint, identical in all five); flags stay 0/1; features of an invalid step are set back to
  0 after scaling.
- **Windows:** 60 steps, stride 5, cut from the 120-step take after features + scaling → 13
  windows per take. Augmentation ×5 (time warp, scale, jitter) on training only.
- **Modality dropout (the two `moddrop` files):** per training sample 30 % vision group zeroed,
  10 % glove group zeroed, 60 % untouched. "Zeroed" = all columns of the group **including its
  valid flag** set to 0.0 after scaling. So in the app a lost sensor = that group all zeros.
  The unimodal models are the same network with the other group zeroed the same way.
- **Sample take quality:** 57 camera frames in 4 s (~14 fps); 98 of 120 steps valid for the
  camera AND for the glove (identical flags: the glove is sampled at camera-frame times, so a
  camera gap also blanks the glove).

### 17.6 Built on 2026-12-01 (JP approved the plan; two sub-agents did the Kotlin work)

**Python side (done, run):**
- `models/fe_v4.py`: the notebook's `engineer_glove_features` / `apply_valid_scaler`, the
  reference for Kotlin `FeatureV4.kt`.
- `models/pth_reader_np.py`: checkpoint reader that also accepts plain numpy arrays.
- `models/export_models.py`: second family `FE_MODELS` (`export_fe`), reads all settings from the
  checkpoint. **9 `.aislm` files** in `shared/models/` now. New header keys:
  `feature_pipeline=v4_fe`, `arch`, `seq_len=60`, `window_stride=5`, `take_len=120`,
  `vision_cols=0-62`, `glove_cols=63-101`, `feature_cols`; tensors start with `scaler_mean`,
  `scaler_std`. Old four: `order` 11–14, titles start with "Old ". New: order 1 "Fused (robust)"
  (`multimodal_fe_moddrop`), 2 "Fused, dual branch (robust)", 3 "Fused (no dropout training)",
  4 "Vision only", 5 "Glove only". The two moddrop models have `camera=optional`,
  `glove=optional` (= "robust": at least one needed).
- `models/make_model_golden_v4.py` → `shared/golden/sign_model_v4/` (real PyTorch 2.15.0 CPU,
  notebook module classes, `strict=True`): 4 cases × 3 conditions (as is / vision zeroed / glove
  zeroed) × 13 windows × 5 models, plus the feature matrices. Run with a throwaway venv
  (`pip install torch --index-url https://download.pytorch.org/whl/cpu --extra-index-url
  https://pypi.org/simple`, then `numpy pandas`); the first attempt without the extra index failed.
- **Seen in `summary.csv` (important for the video):** an **all-zero input makes the unimodal
  models answer "i-love-you" with 99–100 %** (vision model with vision zeroed, glove model with
  glove zeroed), and the no-dropout fused model also says "i-love-you" on the random case's
  zeroed inputs less confidently. There is no "no sign" class, so empty input = confident
  i-love-you. Consequences: the app must never show an answer when no sensor delivered data
  (`SignDecision` refuses), and **i-love-you must not be the sign used to demonstrate
  robustness**: it is what the models say when they see nothing.

**Kotlin core (done, `:core:test` 34/34):**
- `android/core/.../FeatureV4.kt`: `engineer([T][79]) → [T][102]`, `scale(fe, mean, std)`.
  Computed in `Float` in numpy's order: **bit-equal** to `fe_v4.py` on all 4 golden cases
  (largest difference 0.0). Throws on NaN/inf in a valid step.
- `SignModel.kt`: new `pipeline` ("v3" | "v4_fe"), `arch`, `windowStride`, `takeLen`,
  `visionCols`, `gloveCols`, `robust` (= v4 and camera optional and glove optional),
  `scalerMean/Std`; dual-branch forward pass. `logits()/predict()` take rows that are already
  engineered + scaled for v4. Largest logit difference vs PyTorch over 780 windows: **5.8e-6**
  (same top class everywhere); old four unchanged (≤ 2.7e-6).
- `SignDecision.kt` = **the only place that decides what a model answers**:
  `decide(model, x[120][79], live, blockCamera, blockGlove) → Result(pred, used, handValidFrac,
  gloveValidFrac, windowsAnswered, windowsTotal)`. v4: features + scaler over all 120 rows, then
  windows (take: 13 windows, probabilities averaged; live: the newest 60 rows). Per window a
  sensor is *present* if the model uses it, it is not blocked, and its valid share is > 0
  (need = required) or ≥ 0.5 (`MIN_PRESENT_FRAC`, need = optional). A used sensor that is not
  present has its whole group zeroed (= training's modality dropout). A window answers only if
  every required sensor is present and at least one sensor is present. `used` = BOTH / CAMERA /
  GLOVE / NONE (majority of the answered windows). `pred == null` = no answer.
- `SignWindow.withGridGlove(frameWin, gridWin)`: vision columns from the camera-frame window,
  glove columns from a window sampled on the fixed 30 Hz grid.
- Known oddities (left as they are): a *required* sensor counts as present with one valid step
  (old behaviour; the screen warns under 50 %); the old glove model reports `used = BOTH` when a
  hand is visible (its 4 leaked camera columns).

**Inference screen (done, `:app:testDebugUnitTest` 23/23, screenshots in
`android/app/build/inference_screens/`, looked at 00, 13, 15):**
- Default model is now "Fused (robust)". For a robust model **nothing blocks** as long as one
  input can deliver (camera running, or glove streaming AND calibrated): denied permission, no
  hand, glove off or uncalibrated only show in the chips ("no permission · ignored", "not done ·
  glove ignored"). With neither: banner "No camera and no glove data yet" + the reason per input.
- Window building: for v4 models that use the glove, if the camera-frame window has glove data
  in < 50 % of the steps (camera stalled) the glove columns come from the grid window
  (`withGridGlove`); with no camera frames at all the grid window is used alone.
- Two test switches under the chips: **"Block camera"**, **"Block glove"** (not saved across
  restarts; hardware untouched; passed to `SignDecision.decide`; shown on the result card).
- Result card line: "Based on: camera + glove" / "Camera lost · answered from the glove" /
  "Glove lost · answered from the camera" / "No answer" + reason.
- Third mode **"Compare"** next to Live / 4 s take: one 4 s take, then `unimodal_vision_fe`,
  `unimodal_glove_fe`, `multimodal_fe_moddrop` on the same data, three rows (sign, percent, bar,
  note). Captions (SentenceStrip) use the fused answer. Picking a model while in Compare switches
  to "4 s take".
- Glove panel caption is "Camera not available · glove only" when the model wanted the camera.
- Test hooks: `testSensors`, `decide(...)`, `blockCameraOn/blockGloveOn` in `InferenceActivity`.
- Not updated: `android/README.md` still says the screen test lists four models.

**APK:** `D:\College\Thesis\AISL-A_app_2026-12-01.apk` (debug, 161,238,132 bytes, sha256
`a6e4b2b7a2f38b35…`). **Not installed on a phone** (no device on adb), so camera, glove, the block
switches and Compare are verified only by the JVM tests.
**Released 2026-12-01 (JP: "just upload it as a new release in github"):** commit `ddf696be`, merged
with the remote's handoff-only commit `0291436c` (its proposal section was renumbered §15 → §18
because §15 is testing) = `6efc2c91`, pushed to `android-app`. Pre-release **`app-2026-12-01`**,
https://github.com/Khylerr/THESIS/releases/tag/app-2026-12-01 , asset
`AISL-A_app_2026-12-01.apk` (161,238,132 bytes). Left uncommitted on purpose (other sessions'
work, waiting for JP): `hardware/`, `hand_sign_glove_ble.ino`, `tests/`, `MediaPipe/bench`,
`MediaPipe/data_norm`. Now public in the repo: Andrei's notebook and the S01 sample take.

### 17.7 Filming checklist for the adviser's video (proposal)

1. Install the APK, connect + calibrate the glove, pick **Compare**.
2. Use B, E, F, L, R or U. **Not i-love-you** (§17.6: it is the answer to empty input).
3. Shot A, everything working: three rows agree.
4. Shot B, "Block camera" on (or cover the lens / dark room): Vision only = no answer or wrong,
   Fused still right, line "Camera lost · answered from the glove".
5. Shot C, "Block glove" on (or switch the glove off): Glove only = no answer, Fused still right.
6. Shot D, model "Fused (no dropout training)" with one sensor blocked: refuses. That is the
   contrast that shows why the dropout training matters.
7. Still missing for "a sign vision alone cannot do": movement signs (I/J, point/Z) and V; needs
   new takes + retraining with Andrei's notebook, then `python models/export_models.py` only.
- Also still open: dataset from Andrei for an offline accuracy table per condition; the low
  frame rate of the recording phone (~14 fps in the sample take).
## 18. Proposal (Antigravity session, superseded by §17): Glove feature engineering & modality balancing (2026-11-27)

*(Status: **proposal only — not yet approved or implemented**. Logged per JP's request on
2026-11-27 after noting: "In this current iteration, the mediapipe overwhelms the glove data. What
feature engineering can we do to systematically make glove more represented in our dataset".)*

### 18.1 Why MediaPipe overwhelms the glove in spec v3

- **Channel imbalance (~5.6:1):** `MediaPipe/aisl_norm.py` (spec v3) outputs 79 columns:
  `t` (1), `g_valid` (1), 63 MediaPipe coords (3 of which — `g_x0, g_y0, g_z0` — are always 0 →
  **60 active**), `g_px, g_py` (2) = **62 active vision features** vs **11 glove features**
  (`flex1..5`, `acc_x/y/z`, `gyro_x/y/z`, plus `glove_valid`).
- **Early fusion + no scaling:** All 79 columns go into one `Conv1d(79 → 32, k=3)` with no
  per-channel standardization (§14.2). Scales differ across sensors (`flex` ~0..1, `acc` ~±10 m/s²,
  `gyro` ~±3 rad/s, landmarks ~±2).
- **Modality laziness:** On clean, unobstructed static-letter takes (`B, E, F, L, R, U, i-love-you`),
  MediaPipe alone solves classification easily, so training barely relies on the glove.
- **Firmware IMU note (`hand_sign_glove_ble/hand_sign_glove_ble.ino`, `calibrateSensors()`):**
  `accelOffsets` subtracts the full open-hand static vector (including gravity in that pose), so
  recorded `acc_x/y/z` is *delta-acceleration + delta-gravity*, not raw gravity. Standard
  `atan2(ay, az)` tilt angles are therefore not pure pitch/roll unless firmware stops zeroing
  gravity on `acc`.

### 18.2 Proposed spec v4 glove features (11 → 38 features, stdlib-only)

Avoid duplicating columns or adding redundant linear combinations. Add **27 nonlinear, relational,
and temporal features** computable deterministically from existing raw take CSVs (no re-recording
needed) in both `MediaPipe/aisl_norm.py` and `android/core/.../Normalizer.kt`:

1. **Finger-to-finger relational flex (+10):**
   - Adjacent diffs (4): `f2 - f1`, `f3 - f2`, `f4 - f3`, `f5 - f4` (encodes finger-pair contrasts
     like `L`, `U/R`, `i-love-you`).
   - Thumb opposition (3): `f1 - f3`, `f1 - f4`, `f1 - f5` (`f2 - f1` already in adjacent).
   - Hand-closure stats (3): `flex_mean`, `flex_std`, `flex_range = max(f1..f5) - min(f1..f5)`.
2. **Flex temporal dynamics (+5):**
   - First-order velocity: `dflex_k[t] = (flex_k[t] - flex_k[t-1]) * 30` (0 at `t = 0` or across
     invalid gaps). Gives explicit transition speed beyond `Conv1d(k=3)`'s 100 ms window.
3. **IMU kinematic & orientation (+12):**
   - Rotation-invariant magnitudes (2): `acc_mag = sqrt(ax² + ay² + az²)`,
     `gyro_mag = sqrt(gx² + gy² + gz²)`.
   - Signal Magnitude Area (2): `acc_sma = |ax| + |ay| + |az|`, `gyro_sma = |gx| + |gy| + |gz|`.
   - Unit acceleration direction (3): `acc_u{x,y,z} = acc_{x,y,z} / (acc_mag + 1e-6)`.
   - Cumulative integrated gyro (3): `theta_{x,y,z}[t] = Σ gyro_{x,y,z}[τ] · (1/30)` over the 4 s
     window (relative wrist roll/pitch/yaw trajectory; drift is small over 4 s).
   - Jerk & angular acceleration magnitudes (2): `jerk_mag = ||Δacc|| * 30`,
     `ang_acc_mag = ||Δgyro|| * 30`.
   - *(Optional future firmware change: stop subtracting gravity in `accelOffsets`, only zero
     `gyroOffsets` → unlocks true pitch/roll and gravity-removed linear accel via complementary
     filter.)*

### 18.3 Vision cleanup + training/architecture companions

- **Vision cleanup:** Drop `t` (col 0) and constant-zero `g_x0, g_y0, g_z0` → **62 active vision
  features** (vision:glove ratio drops from **5.6:1 → 1.6:1**). Optional experiment: compact
  MediaPipe landmarks to joint bend angles + fingertip distances + palm normal (~30–35 features).
- **Per-channel z-score standardization:** Fit mean/std on the training split and store in `.aislm`
  for app inference.
- **Modality dropout (for Andrei's training script):** Randomly zero vision columns on 25–40 % of
  multimodal training samples (and glove on ~10–15 %) to prevent vision laziness and directly test
  occlusion robustness.
- **Dual-branch / mid-level fusion (optional architecture upgrade):** Separate `Vision Conv1d(62 → 32)`
  and `Glove Conv1d(38 → 32)` concatenated (`64`) before BiLSTM → strict 50/50 capacity split.
- **Parity rule when approved:** Any spec v4 change must update `MediaPipe/aisl_norm.py`,
  `android/core/.../Normalizer.kt`, `MediaPipe/make_golden.py`, `:core:test`, and retrain/re-export
  models together.

## 19. Home screen, Sensor check screen, UI/UX pass by an agent team (2026-12-01)

*(Numbered 19, placed before §10. Built by AI sub-agents; JP approved the plan:
"Polish + home screen" and "App only" = no firmware change.)*

**Request (JP, 2026-12-01):** "add a seperate menu in the app to calibrate each sensor so we know
what's not working or what is working. also for the app, can you summon a team of agents that
would make the UI/UX nicer. Summon at least 5 with unit testers/challengers."
Then, while the last tester was still running: "lets pause all testers for now and rebuild the apk
first so we can test it and release it to github" → tester stopped, built, released as
`app-2026-12-01b` **with the open findings below NOT fixed**.

### 19.1 What exists now
- **Design system**: `android/DESIGN_SYSTEM.md` (read it before touching any layout). Palette
  `app_*` (light + dark, WCAG AA), `values/dimens.xml`, `values/styles.xml` (`App.*` styles),
  includes `layout/app_top_bar.xml`, `layout/app_status_chip.xml`, helper `Ui.kt`. Old `inf_*`
  names still work as aliases. No Material library. New launcher icon (`@mipmap/ic_launcher`).
- **`HomeActivity` (new launcher)**: glove status strip + four cards: Translate / test a model
  (`InferenceActivity`), Sensor check, Record data (`MainActivity`), Gloss to sentence
  (`T5Activity`). `MainActivity` is no longer exported and its buttons to Inference/T5 are gone.
- **Core (pure Kotlin, `:core`)**: `GloveFlags.kt` (packet flags byte: bit0 MPU ok, bit1
  calibrated, bits 2–6 finger F1–F5 pinned at the ADC rail; `parseMpuStatus`), `SensorCheck.kt`
  (verdicts OK/WARN/BAD/UNKNOWN for link, each finger, wiring, accelerometer, gyroscope, camera,
  hand tracking; `summary`), `FlexCalibrator.kt` (the one shared open/fist state machine: waits
  for the glove's zeroing pause, 3 s open, 3 s fist, last 1 s averaged; single-finger mode).
  All thresholds are named constants marked **not validated on the real glove**.
- **`SensorCheckActivity`**: one row per sensor (link, F1–F5 with live bar and Test / Calibrate,
  accelerometer, gyroscope, camera, hand tracking), "Test everything" (~35 s guided run), "Share
  result" (plain text), "Calibrate whole glove" (= `CAL` + open/fist). Per-finger Calibrate is
  app-side only and needs a valid whole-glove calibration first. **Finger mapping (from JP, 2026-12-01, "can u assign the fingers like this"): F1 pinky, F2
  ring, F3 index, F4 middle, F5 thumb** (`SensorCheckRunner.FINGER_NAMES` in
  `SensorCheckActivity.kt`; shown in the row titles, test prompts and share text). F1..F5 =
  `flex1..flex5` = firmware pins 39, 34, 35, 32, 33. Only labels changed: data columns and
  models are untouched. Was "F1 thumb … F5 pinky (assumption)" in release `app-2026-12-01b`.
- **Recorder restyle** (`MainActivity`, `activity_main.xml`): top bar, status chips instead of the
  monospace block (same thresholds), "Show details" card, calibration through `FlexCalibrator`.
  Recording path (`onFrame`, `startTake`, `finishTake`, `keepTake`, `buildMeta`, constants)
  has no diff vs the released commit (checked by the regression reviewer).
- **Inference + T5 polish**: shared top bar and chips (no more cut-off chip text), "Test tools"
  collapsible card (Block camera / Block glove / Timing log), result "based on" banner, Compare as
  a table, calibration through `FlexCalibrator`. Decision path (`SignWindow`, `SignDecision`,
  timing, `TestLog`) has no diff.
- **Tests**: `:core:test` 115 (11 `@Ignore`d "needs a decision" in `SensorCheckChallengeTest.kt`),
  `:app:testDebugUnitTest` 119 (1 `@Ignore`d in `KnownDefectsTest.kt`), all others pass.
  Screenshots of every screen (light, dark, small phone): `android/app/build/inference_screens/`.
  The unit tester agent was stopped before it reported, so its new files (`AppUiRulesTest`,
  `NavigationTest`, `SensorCheckBehaviourTest`, `SharedStateTest`, `KnownDefectsTest`,
  `UiTestKit`) pass but **nobody has reviewed them or read its findings**; it also edited
  `SensorCheckActivity.kt` and `activity_main.xml` (small fixes, not reviewed).
- **Not run on a phone.** Everything above is JVM tests only.

### 19.2 OPEN findings (not fixed in `app-2026-12-01b`; do these next)
From the regression reviewer:
1. **HIGH: recorder settings reset.** Leaving the recorder now `finish()`es it, so signer, signs,
   reps, hand and lens go back to the layout defaults (`S01`, `Right`, `hello,thank-you,home`,
   15). A take after a detour can be filed under the wrong signer. Fix: persist and restore them
   (SharedPreferences), including `picker = HandPicker(HAND_MODE, hand)`.
   **Until fixed: do not record dataset takes with this build without re-checking the fields.**
2. **HIGH: single-finger recalibration is not recorded honestly.** `SensorCheckActivity` writes a
   new `StoredCal` with time = now; the take JSON then claims a whole-hand two-point calibration
   at that time (`flex_calibration.method/time`). Fix: keep the whole-glove time, add a
   `single_finger_recalibrations` list to `StoredCal` and to `buildMeta`.
3. MEDIUM: nothing stops the shared `GloveBle` any more (old code: `MainActivity.onDestroy`
   `if (isFinishing) glove.stop()`): scans forever when the glove is off, keeps the glove's only
   connection after the app is left. Fix: `HomeActivity.onDestroy { if (isFinishing) glove.stop() }`.
4. LOW: `measureRtt` runs again on every recorder visit (was once per app run) → move `rtt` to
   `AppSession` keyed by `connectionId`. Recorder calibration now aborts at once on link loss /
   2.5 s silence and clears `flexCal` (Inference keeps the old one on abort): make them agree.
   `android:keepScreenOn` on `<activity>` does nothing (also before): add `FLAG_KEEP_SCREEN_ON`
   in the recorder and Sensor check.

From the UX challenger (it looked at all 73 screenshots):
5. **Blocker: Sensor check headline can say "Everything OK"** while uncalibrated, while a run is
   still at step 2 of 11, or with the glove disconnected. Build the headline from link +
   untested count + calibration.
6. **Calibration is not the obvious first step**: recorder shows a full-strength blue "Start take"
   while calibration is missing and Calibrate is a secondary button at the bottom; "Calibrate
   whole glove" is at the bottom of the Sensor-check glove card. Move both up / make them primary.
7. Sensor check: "Calibrate the whole glove first" repeated on all five rows, numbers shown
   twice per row, two Cancel buttons while testing (one is the big primary), running-test
   instruction too small (17sp) and no seconds during whole-glove calibration.
8. Inference: mode toggle + main button scroll off-screen on 360x640 (pin them outside the
   ScrollView); blocking message drawn over the glove bars; raw exception text can appear in the
   sentence strip ("T5 not available (NoClassDefFoundError…"); sign/percent too small for a video
   at arm's length (raise to ~48–56sp); Bluetooth-off state has no action.
9. Scrollbar drawn over the right edge of cards on recorder, Inference, T5 (nothing is actually
   clipped): `android:scrollbarStyle="outsideOverlay"` on those roots.
10. Wording differs between screens for calibration, glove connection, hand tracking, "Start
    take" (records vs recognises), "Test". Pick one vocabulary.

From the logic challenger (`SensorCheckChallengeTest.kt`; 4 defects fixed in core: a second glove
zero during a hold is now rejected if the screen passes status texts, the recorder does NOT pass
them yet; short sample; negative reply time; infinite rate):
11. **An unplugged (floating) flex input can read "Working"**: it wanders a few hundred counts
    and the range rule cannot tell that from a bend. Real fix = pull-down resistor per flex input
    or a "hold straight, then bend" test.
12. The wiring-short check (`flexAll`, exact equality) cannot fire on real hardware but reports
    "No shorts": show "not checked" until a tolerance is measured.
13. A healthy IMU is called BAD "not changing" for a gentle tilt or a one-axis rotation: make it
    WARN and ask for three explicit movements in the prompts.
14. Full calibration accepts fist-first-then-open (inverted). Test windows start the instant the
    prompt appears (no lead-in). A window is judged on as few as 25 samples.
15. The 11 ignored tests each state a question for the team (thresholds, pinned vs clipping,
    frozen IMU, MPU status vs flags).

## 20. Thesis manuscript: Chapter 5 methodology survey (2026-12-02)

JP: "do a quick survey of our thesis to help us draft the initial sections of our methodology",
with three attachments from `D:\Downloads\`: `Chapter 5_ Methodology — Wearable-Vision Fusion
System for Real-Time FSL Sign Recognition.docx` (team's full Ch5 draft, "Submission Draft"),
`Glove Documentation.docx` (17 Sep 2026, materials, calibration, bench proofs, BOM ₱1,369) and
`Group2_Chapter3&4.docx` (Ch3 theory, Ch4 design). Also read: proposal v3 PDF (§1.4 objectives,
§1.6 scope, the newest official SOs), `tests/TEST_PLAN.md`, the BLE firmware, and spot checks of
the app. Output (not in git): `D:\College\Thesis\Claude outputs\Chapter5_Methodology_survey_and_initial_draft_2026-12-02.md`.

**Findings (all checked against files on 2026-12-02):**
- **Ch3/Ch4 still describe the Raspberry Pi 5 + 2× ADS1115 + TorchScript/TFLite design** with a
  68-feature vector, 30-frame windows, random 80-20 split, 50–150 words, regression metrics
  (MSE/R²) and a Keras `model.fit` listing labelled PyTorch. All of that conflicts with the built
  system (ESP32 BLE glove + Android phone + `.aislm` Kotlin engine, spec v3/v4, 30 signs).
- **Ch5 draft vs proposal v3 (ethics-approved protocol):** draft has 20 reps/sign (3,000 raw, ×3)
  vs proposal **12 reps → 1,800 raw → 9,000 target**; draft SO4 ≥ 90 % offline / ≥ 80 % real-time /
  ≤ 20 pp vs proposal **≥ 85 % real-time, ≤ 15 % degradation**; draft "external adult signers"
  vs proposal "five certified, fluent FSL signers"; T5 "1,000 verified pairs" and "1–5 evaluators
  (target 5, minimum 1)" in the proposal. 600 takes × ~9 s ≈ 90 min would not fit the 60 min
  recording block; 360 × ~9 s ≈ 54 min does.
- **SO1 low-pass ≤ 25 Hz is NOT met by the deployed glove:** no EMA/smoothing in
  `hand_sign_glove_ble.ino`, `android/` or `aisl_norm.py` (grep, 2026-12-02); the Ch5 draft's
  EMA α = 0.25 / 2.29 Hz is from a separate test sketch. Firmware DLPF is `MPU6050_BAND_44_HZ`
  (line 139; draft says 21 Hz). Flex RC is 159–318 Hz (§15.2). Draft text written for 2.2 µF caps
  + `MPU6050_BAND_21_HZ` (both marked `[DECIDE]`). A digital filter after the ADC cannot act as an
  anti-alias filter.
- Ch5 draft names a **POCO X6 Pro** (Dimensity 8300-Ultra); no such phone appears anywhere in this
  file. GPU-vs-CPU bench was on the Xiaomi Pad 6. Asked JP to confirm the evaluation phone.
- Enclosure V3 is 74 × 58.9 × **33.0 mm** since §13.14 (draft: 29.4). Test counts 115/119 in the
  draft are right but 11 core + 1 app tests are ignored.
- Glove Documentation's bench proofs (17 Sep) probably used the old Bluetooth Classic firmware;
  re-run UT-03/UT-05/PT-01 on the BLE firmware. Unknown: which firmware was used.
- `tests/TEST_PLAN.md` uses the June manuscript (50 signs, 15,000 samples): ST-01/ST-03/GO test
  need updating to 30 signs, 1,800 trials.
- Ch5 draft never mentions the adviser's PRO2 test framework; the new §5.1.4 adds it.

**Not done (survey step):** nothing was changed in the team's docx files, Ch3/Ch4, `TEST_PLAN.md` or the
firmware. Open `[CONFIRM]` items for the team: phone model, flex sensor length, power source,
firmware used in September, whether "≤ 15 % degradation" is percentage points or relative,
whether the master manuscript changed any SO target after proposal v3.

### 20.1 Ch5 Draft v2 applied to the docx (2026-12-02)

JP: "yes apply it to the docx". Outputs in `D:\College\Thesis\Claude outputs\` (not in git):
- `Chapter5_Methodology_v2_2026-12-02_tracked.docx`: the team's docx with every change as a Word
  tracked change (author field = the AI tool, 453 revision marks); accept/reject in Word.
- `Chapter5_Methodology_v2_2026-12-02_clean.docx`: same with all changes accepted.
- `Chapter5_Methodology_v2_2026-12-02_clean_preview.pdf`: Word export of the clean copy (26 pages;
  original was 21).
- Original `D:\Downloads\Chapter 5_ Methodology — ….docx` not modified.

**How it was made:** scripted XML edits (lxml) on the unpacked docx; script and helpers are in the
session scratchpad (`scripts/apply_ch5.py <unpacked> <out> tracked|clean`, not kept). Checked:
accepting all changes in the tracked file gives exactly the clean file's text (320 paragraphs), and
rejecting all gives the original's (219 paragraphs). Rendered both in Word and looked at every page.

**What changed:**
- Front matter: status line "Draft v2, 2 December 2026"; Tier 1/Tier 2 paragraph (formal SO1
  tests + filter change now in Tier 2).
- Table 5.1: GO/SO1–SO5 rows reworded to proposal v3 targets (≥ 85 % real-time, ≤ 350 ms, 1,800
  trials / 12 reps / 9,000 target, WER ≤ 30 % on ≥ 1,000 pairs, up to 5 evaluators, SO1 50 Hz /
  ≤ 25 Hz / ≤ 2 % / ≤ 20 ms); SO1 status green → yellow "Prototype Bench-Tested; Filter Fix + Formal
  Tests Pending"; POCO X6 Pro removed everywhere ("evaluation smartphone [CONFIRM: model]").
- §5.1 restructured: 5.1.1 Research Design (new), 5.1.2 Development Stages (old text + 6-stage
  list), 5.1.3 System Overview and Changes from the Proposed Design (new, explains RPi → ESP32 +
  phone) with new **Table 5.2 Hardware and Software Used**, 5.1.4 Verification and Validation
  Approach (new, PRO2 test framework, 37 tests, Appendix [X]).
- §5.2: SO1 targets stated; divider/pull-up wording fixed; 5.2.2 renamed "Embedded BLE Acquisition
  Firmware"; new 5.2.3 Calibration heading (+ glove_valid sentence); new **5.2.4 Signal Conditioning
  and Anti-Alias Filtering** (RC maths, 0.1 µF → 2.2 µF, DLPF 44 → 21 Hz, both [DECIDE]); 5.2.5
  Hardware Verification Protocol with new **Table 5.3 SO1 Glove Tests** (UT-01–05, PT-01, IT-01,
  EH-01–04); September bench results labelled preliminary; LPF claims removed; 28 Oct BLE pilot
  paragraph added; enclosure 33.0 mm and Aivon order.
- §5.3–5.8: 14–28 fps measured, Xiaomi Pad 6 for the GPU/CPU bench, test counts with skipped tests,
  12 reps / 1,800 / ~54 min, 9,000 target, v3 latency 15–31 ms on Galaxy A56 (v4 not timed),
  ≥ 1,000 verified pairs, up to five evaluators, old Tables 5.2/5.3 renumbered 5.4/5.5, summary fixed.

**Left in the text for the team ([CONFIRM]/[DECIDE]):** evaluation phone model (and Android version),
flex sensor length, firmware used for the September bench proofs, "≤ 15 %" as percentage points or
relative, reasons for the RPi → phone change (Ch4 must match), enclosure render revision (Fig 5.4),
capacitor value and DLPF setting (circuit owner), Appendix [X] number.

**Figures 5.1 and 5.5 redrawn (JP: "Yes, redraw them", same day).** The originals were images
("5 Adult Signers x 30 Signs x 20 Reps", "3,000 Raw -> 9,000", "POCO X6 Pro", glove "Verified",
".aislm (15-31 ms)") with no source file anywhere. Redrawn in matplotlib in the same style
(DejaVu Sans, same colours and layout, 2800 × 1494 px, same 6.5 × 3.47 in size in the doc):
- 5.1: SO1 "Bench-Tested" + "Pending: Anti-Alias Filter Fix + Formal SO1 Tests"; SO2 adds
  "Pending: ≥ 30 fps, Lux & Occlusion Runs" and "115 Core / 119 App" tests; SO4/SO6 infra says
  "Logits within 5.8 × 10⁻⁶ of PyTorch" instead of 15–31 ms; SO3 "5 Certified Fluent Signers × 30
  Signs × 12 Reps", "1,800 Trials → 9,000-Sample Target"; SO4/SO6 eval adds "Targets: ≥ 85 %
  Accuracy, ≤ 15 % Drop, ≤ 350 ms"; SO5 eval "≥ 1,000 Pairs", "Up to 5 Evaluators".
- 5.5: phone labelled "Evaluation Smartphone on Tripod"; FOV note "target ≥ 30 fps"; labels moved
  so no dashed line runs through text. Geometry unchanged.
- In the tracked docx the old picture is a tracked deletion and the new one a tracked insertion
  (Word shows both; 27 pages with markup). The clean docx has only the new pictures.
- PNGs + scripts: `D:\College\Thesis\Claude outputs\Ch5_figures_v2\` (`fig51.py`, `fig55.py`,
  `fig57.py`, `figkit.py`, README with the regenerate commands).
- **Figure 5.7 redrawn too (JP: "Yes, fix 5.7").** The old image said ".aislm Kotlin Engine 15-31 ms
  / window on mobile" for the v4 pipeline, but 15–31 ms is the v3 models' Galaxy A56 timing. Stage 4
  now reads "Custom Pure-Kotlin Forward Pass / ≤ 5.8 × 10⁻⁶ Max Diff vs PyTorch / v4 Latency: Not Yet
  Timed". Everything else in the figure is unchanged (ASCII "->", ">=", "x", "theta" became →, ≥, ×, θ).
  Tracked copy is now 28 pages with markup (3 old + 3 new figures); clean copy still 26.
Pre-existing formatting kept as is: 29 runs use the font Nova Mono (monospace; from the Google Docs
export), one Cardo and one Andika run, so some paragraphs look typewriter-style.

**Word export note:** an earlier PDF export attempt hung; it was a stuck background export, not the
document (both files export fine). The Word windows JP had open were not touched.

## 21. 9-class models with I and J: does vision need the IMU? (2026-12-02)

*(Numbered 21, placed before §10. Done by an AI session started from JP's main session.
Nothing committed, pushed or released.)*

### 21.1 Why (JP, 2026-12-02)
The adviser wants "a sign that doesnt work with computer vision only, that is fixed with
multimodal" (§17.1). JP: **"we're adding i and j so we can show that we need the imu. i is SO9,
j is SO8."** I and J have the same handshape (pinky up); J adds a traced movement. Camera
features are wrist-centred and palm-scaled, so the hand's travel only reaches the model through
`g_px`, `g_py` (and through the hand *turning*, which changes the landmark coordinates because
they are not rotation-normalised); the IMU measures the movement directly.

### 21.2 What the zip contained
`D:\Downloads\THESIS_MODELS_FE-20261202T041959Z-1-001.zip` (Andrei's Drive folder
`THESIS_MODELS_FE`, 1,737,658 bytes), extracted to an empty scratch folder, every file read with
`models/pth_reader_np.py` (no torch, no pickle code). **15 files, not 5:**
- The five 7-class files of 2026-11-30 (`multimodal_fe_moddrop`, `dualbranch_fe_moddrop`,
  `multimodal_fe_no_drop`, `unimodal_vision_fe`, `unimodal_glove_fe`): **byte-identical** to
  `models/checkpoints/fe_2026-11-30/` (sha256 checked). Not copied again.
- **Ten new 9-class files dated 2026-12-01 00:28**, two training variants of the same five models:
  `*_aug60*` (`aug_factor` 4, 60 epochs) and `*_raw*` (`aug_factor` 0 = no augmentation, 100
  epochs): `multimodal_fe_{aug60,raw}_moddrop`, `dualbranch_fe_{aug60,raw}_moddrop`,
  `multimodal_fe_{aug60,raw}_no_drop`, `unimodal_vision_fe_{aug60,raw}`,
  `unimodal_glove_fe_{aug60,raw}`. Copied to **`models/checkpoints/fe_2026-12-02/`** (old folder kept).
- Same in all ten: `in_channels` 102, `feature_cols` **identical to `models/fe_v4.py`** (so
  `FeatureV4.kt` needs no change), `window_size` 60, `stride` 5, `conv_padding` 0, `pooling`
  last_step, `spec_version` 4, same vision/glove groups (0-62 / 63-101). New key `aug_factor`.
  Scaler: identical in all ten, but **refitted** (differs from the 7-class one: new data).
  Weights: 27,691 (single conv) / 36,146 (dual branch) = old + 2 more output rows.
- **`class_to_idx` = `{B 0, E 1, F 2, I 3, J 4, L 5, R 6, U 7, i-love-you 8}`.** The class
  strings are already **`I` and `J`**, not "SO9"/"SO8", so **nothing had to be renamed**; JP's
  names are recorded in each 9-class `.aislm` header as `class_note=I = JP's SO9, J = JP's SO8; ...`.
  (In the notebook the class is the 2nd `_` token of the take file name, so the takes are named
  `<signer>_I_rep..` / `<signer>_J_rep..`; what "SO9/SO8" refers to is not known to this session.)
- Validation history (val set = 286 windows = 22 held-out takes x 13 windows; every val_acc
  value is k/286):

| Model | epochs | val acc last | best | wrong val windows at the end | epochs with any error |
|---|---|---|---|---|---|
| multimodal_fe_aug60_moddrop | 60 | 1.0 | 1.0 | 0 | 1/60 |
| dualbranch_fe_aug60_moddrop | 60 | 1.0 | 1.0 | 0 | 1/60 |
| multimodal_fe_aug60_no_drop | 60 | 1.0 | 1.0 | 0 | 1/60 |
| **unimodal_vision_fe_aug60** | 60 | **0.993** | 1.0 | **2** | **56/60** |
| unimodal_glove_fe_aug60 | 60 | 1.0 | 1.0 | 0 | 2/60 |
| multimodal_fe_raw_moddrop | 100 | 1.0 | 1.0 | 0 | 12/100 |
| dualbranch_fe_raw_moddrop | 100 | 1.0 | 1.0 | 0 | 3/100 |
| multimodal_fe_raw_no_drop | 100 | 1.0 | 1.0 | 0 | 33/100 |
| **unimodal_vision_fe_raw** | 100 | **0.990** | 0.993 | **3** | **100/100** |
| unimodal_glove_fe_raw | 100 | 1.0 | 1.0 | 0 | 42/100 |

### 21.3 What was changed (all uncommitted)
- `models/export_models.py`: `FE_CKPT_DIR` -> `fe_2026-12-02`; `FE_MODELS` = `_fe_set("aug60", 1, ...)`
  (order 1-5, same titles as before: "Fused (robust)", "Fused, dual branch (robust)", "Fused (no
  dropout training)", "Vision only", "Glove only") + `_fe_set("raw", 6, " · no augmentation")`
  (order 6-10). Notes add "Training data augmented x4, 60 epochs" / "No training augmentation,
  100 epochs". New header keys `val_acc_best`, `aug_factor`, `class_note`. **The 7-class FE set
  is no longer exported**: its five `.aislm` were deleted from `shared/models/` (checkpoints kept;
  older releases still have them). The four old v3 models (order 11-14) re-export byte-identical.
  App list = 14 models.
- `shared/models/`: 10 new `.aislm`. `shared/golden/sign_model_v4/` regenerated with
  `models/make_model_golden_v4.py` (torch 2.15.0+cpu; reused the 2026-12-01 throwaway venv
  `...\e3841989-...\scratchpad\tvenv`): shape `4 120 79 102 3 13 9`, ten `*_logits.f32`, old five
  deleted. The script needed no change (class count comes from the checkpoint).
- **Changed behaviour on empty input (from `summary.csv`, important for filming):** an all-zero
  input now makes **vision-only answer J** (aug60 67 %, raw 91 %) and **glove-only answer R**
  (99.98 % / 92 %); the no-dropout fused model with the camera zeroed also says **R**. (In the
  7-class set all of them said i-love-you.) `SignDecision` still refuses when no sensor delivered
  anything, but a *required* sensor counts as present with one valid step and missing steps are
  zeros, so **a take where the hand is visible only part of the time drifts toward J in
  vision-only**. Always read the "Hand in X % of the 4 s" line.
- Kotlin: `SignGloss.NO_WORD = {I, J}` (no gloss word: test letters, not vocabulary; the sentence
  strip says "I is a letter for the camera/glove test: not added to the sentence").
  `ProbBarsView`: rows 17 dp instead of 20 dp when a model has more than 7 classes (9 rows =
  153 dp); with 20 dp the camera picture fell below the 250 dp the layout test demands on a
  411x891 phone. Model picker: "(robust)" is now removed anywhere in a title (the
  no-augmentation titles had it in the middle). `InferenceActivity.CMP_*` = the three `aug60`
  models. Tests changed: `SignModelV4Test` (all 10 models, 9 classes, orders 1-10),
  `InferenceScreenTest` (14 models, 9 signs, picker row 5 = "Fused · no augmentation"),
  `NavigationTest`, `AppUiRulesTest`, `SharedStateTest` (ids only), `SentenceStripTest` (I/J must
  have no word).
- **Tests: `:core:test` 115 (11 ignored, as before), `:app:testDebugUnitTest` 119 (1 ignored),
  all pass.** Kotlin vs PyTorch, 10 models x 156 windows: largest logit difference 8.1e-6.
- Screenshots looked at (`android/app/build/inference_screens/`): `00_model_picker.png` (14
  entries, Robust tags), `09_small_phone_multimodal_fe_aug60_moddrop_scrolled.png` (9 bars fit on
  360x640 incl. "i-love-you"), `ut_inference_compare_result_small.png` (three Compare rows, big
  letter per row). Compare needed no other change: each row shows its own top sign, so an
  I-vs-J disagreement between rows is readable.
- **APK: `D:\College\Thesis\AISL-A_app_2026-12-02.apk`** (debug, 162,099,438 bytes, sha256
  `1b286c2840e3c902...`), contains exactly the 14 models. **Not installed on a phone.**
- New `models/eval_conditions.py` (21.4). `models/README.md` updated.

### 21.4 The actual question: do these models show that vision alone cannot tell I from J?
**Dataset: NOT available.** Searched `D:\Downloads`, `D:\College\Thesis` and the user folders
(depth 6) for `data_norm`, `THESIS_TEST*`, `*_I_rep*`, `*_J_rep*`, SO8/SO9: only
`MediaPipe/data_norm/S01` (hello/home/thank-you pilot takes, no I/J). JP's Google Drive (connector):
only the `THESIS_MODELS_FE` folder and Andrei's new "Chapter 5: Methodology" doc (no I/J results
in it) are shared with JP; `THESIS_TEST.zip` is not.

**Verdict: "vision-only fails on I vs J, fused succeeds" is CONTRADICTED by the training history
as far as it goes, and UNTESTED per class.**
- Vision-only scores 99.3 % (aug60) / 99.0 % (raw) on the 286 held-out windows, which include the
  held-out I and J takes (stratified split: ~2-3 takes each, about 50-80 I/J windows). Even if all
  2-3 wrong windows were I/J windows, vision-only still gets well over 90 % of them right, and per
  take (13 windows averaged, as the app does) very likely 100 %. **On clean takes like the
  training ones, vision separates I from J.** The Compare video will most likely show three
  agreeing rows for a clean I and a clean J.
- Weak support for the idea: vision-only is the only model that never trains to 0 errors
  (errors in 56/60 and 100/100 epochs), while the 7-class vision model reached 100 % in epoch 3.
  Adding I/J made vision a little harder, nothing more. Which classes the errors are in cannot be
  read from a checkpoint.
- Why vision can do it (hypothesis, testable with the data): J's stroke moves the wrist in the
  picture (`g_px`, `g_py` over time) and turns the hand (landmarks are not rotation-normalised),
  and the BiLSTM sees 2 s of it. `eval_conditions.py` tests exactly this with the diagnostics
  `no_position` (g_px/g_py removed) and `frozen_window` (one still pose per window, no timing).
- **NOT evidence:** the golden cases (one i-love-you take + synthetic variants).

**To answer it properly, JP needs from Andrei:** (1) the `data_norm` folder / `THESIS_TEST.zip`
used for these ten checkpoints (with the I and J takes); (2) confirmation that the notebook was
`PRO2_THESIS_GloveFE_ModalityDropout_v2.ipynb` with only `AUG_FACTOR` / epochs changed for aug60
/ raw; (3) ideally the notebook's Cell 12 confusion matrices. Then (torch venv +
`pip install scikit-learn`): `<python> models/eval_conditions.py <data_norm folder>` ->
`models/eval_out/report.md` (I->I, I->J, J->J, J->I per model x condition) + full confusion CSVs.
It recreates the notebook's split and **checks it by refitting the scaler** (must equal the
checkpoint's, else it warns that "held-out" takes may be training takes). Smoke-tested on fake
data only (45 copies of one take): runs, and the split check correctly said "DIFFERS".

### 21.5 Filming checklist for I vs J (proposal; nothing tried on a phone)
1. Install `AISL-A_app_2026-12-02.apk`, connect + calibrate the glove, Test a model -> **Compare**
   (vision = `unimodal_vision_fe_aug60`, glove = `unimodal_glove_fe_aug60`, fused =
   `multimodal_fe_aug60_moddrop`).
2. Clean I, then clean J, hand fully in view, good light. **Expect all three rows to agree**
   (21.4). Film it anyway (honest baseline). If vision-only calls a clean J "I", that is the shot
   the adviser wants: repeat 5x to show it is not a fluke.
3. Make the camera's job hard the way a real user would, same J stroke: (a) dim light /
   backlight, (b) J traced partly out of frame or at the frame edge, (c) a fast J (motion blur;
   the recording phone ran ~14 fps in the sample take). Glove-only and fused should stay right;
   vision-only may go wrong. **Check "Hand in X %" every time**: below ~90 % a vision "J" may just
   mean "no hand data" (21.3), so **an I that vision calls J under bad camera conditions is a
   weaker shot than a J that vision calls I**; prefer the latter.
4. The §17.7 Block camera / Block glove shots still work. Do not use R when blocking the glove
   (R = the glove model's answer to no glove data) and do not use J when blocking the camera.
5. If 2-3 show no vision failure: say so to the adviser and show the offline table from
   `eval_conditions.py` instead (`vision_zeroed` / `no_position` / `frozen_window` rows), or
   retrain vision-only without `g_px`, `g_py`. That is a table, not a video.

### 21.6 Open questions
- Released 2026-12-02 (JP: "Yes, release it"): committed and pushed to `android-app`,
  pre-release `app-2026-12-02`, https://github.com/Khylerr/THESIS/releases/tag/app-2026-12-02 ,
  asset `AISL-A_app_2026-12-02.apk` (162,099,438 bytes).
- JP: keep both training variants in the app (14 models in the picker) or only `aug60`?
- JP: what are "SO9"/"SO8" (file names? sign IDs?). The models say `I`/`J`.
- Andrei: dataset + which notebook settings produced `aug60` / `raw` (21.4).
- Still open: §19.2 findings (not touched here), no "no sign" class.

## 22. 12-sign models: Sorry, Thank-you and Ñ added (2026-12-02b)

### 22.1 Why
JP 2026-12-02: "here are the latest models" (Andrei's Drive zip
`THESIS_MODELS_FE_12signs-20261202T081747Z-1-001.zip`, 1,169,573 bytes), relayed by the parent AI
session with the brief: import it the same way as the 9-class I/J set (§21), do not commit, push
or release.

### 22.2 What the zip contained
Inspected in a new scratch folder with `models/pth_reader_np.py` (`python -I`, no pickle code run).
- 10 checkpoints, same names as the 9-class set: `{multimodal_fe,dualbranch_fe}_{aug60,raw}_moddrop`,
  `multimodal_fe_{aug60,raw}_no_drop`, `unimodal_{vision,glove}_fe_{aug60,raw}`. All new (none
  byte-identical to the 9-class files).
- Same as before: `arch` `cnn_bilstm` (27,886 weights) / `dual_branch_cnn_bilstm` (36,341),
  `in_channels` 102, window 60, stride 5, `conv_padding` 0, `pooling` last_step, `spec_version` 4,
  vision group 0-62, glove group 63-101. **`feature_cols` identical to the 9-class set** (which
  equals `fe_v4.py`; `export_models.py` re-checks it against `fe_expected_columns()` on export),
  so `FeatureV4.kt` and the golden pipeline needed no change. Scaler refitted (differs from the
  9-class one; identical across the ten). `aug_factor` 4 (aug60, 60 epochs) / 0 (raw, 100 epochs).
- **12 classes**, `class_to_idx` order: `B, E, F, I, J, L, R, Sorry, Thank-you, U, i-love-you, Ñ`.
  New versus the 9-class set: **`Sorry`, `Thank-you`, `Ñ`** (U+00D1, the FSL letter enye: N's
  handshape plus a movement, the same idea as I/J). The `Ñ` name is stored as one UTF-8 character
  (0xC3 0x91); a Windows console shows it as `�` unless it prints UTF-8. The `.aislm` header is
  UTF-8 and `SignModel.parse` reads it as UTF-8 (checked by the class-list tests).
- Validation set: **377 windows (29 takes x 13)** in every history (accuracies are k/377).

| model (aug60 / raw) | last val | best val | wrong windows at the end | epochs with 0 wrong |
|---|---|---|---|---|
| Fused (moddrop) | 100 % / 100 % | 100 % / 100 % | 0 / 0 | 56 of 60 / 94 of 100 |
| Fused, dual branch | 100 % / 99.7 % | 100 % / 100 % | 0 / 1 | 58 of 60 / 70 of 100 |
| Fused, no dropout | 100 % / 100 % | 100 % / 100 % | 0 / 0 | 59 of 60 / 91 of 100 |
| **Vision only** | **93.9 % / 93.1 %** | 97.3 % / 96.8 % | **23 / 26** | **0 of 60 / 0 of 100** |
| Glove only | 100 % / 99.5 % | 100 % / 100 % | 0 / 2 | 47 of 60 / 7 of 100 |

### 22.3 What was changed (all uncommitted)
- `models/checkpoints/fe_2026-12-02b_12signs/`: the 10 `.pth` files (older folders kept).
- `models/export_models.py`: `FE_CKPT_DIR` -> that folder; **only the `aug60` set is exported**
  (`FE_MODELS = _fe_set("aug60", 1, ...)`). Reason: aug60 and raw do not differ meaningfully (the
  table above; raw is slightly worse for vision and glove), and a 9-entry picker is easier to
  demo than 14. The raw checkpoints stay in the folder; one line in `_fe_set` brings them back.
  `class_note` header also says "Ñ = the letter enye (U+00D1)".
- `shared/models/`: the five `*_aug60*` FE `.aislm` replaced with the 12-sign ones; the five
  `*_raw*` FE files deleted. The four Nov 16 v3 models (orders 11-14) unchanged. **The app lists
  9 models**: Fused (robust), Fused dual branch (robust), Fused (no dropout training), Vision
  only, Glove only (all 12 signs), then the 4 "Old ... (Nov 16)" models.
- `shared/golden/sign_model_v4/`: regenerated with `models/make_model_golden_v4.py` (throwaway
  torch venv of 2026-12-01); `shape.txt` = `4 120 79 102 3 13 12`; five `*_logits.f32`.
- `SignGloss.kt`: `Thank-you` -> `"THANK YOU"` (both words are T5 vocabulary; the T5 gives
  "Thank you."). `Ñ` joins `NO_WORD` (letters: shown, never added to the sentence). New set
  `NOT_IN_T5 = {"Sorry"}`: a real sign, but SORRY is not in the T5's vocabulary, so it is shown
  by name and not added ("Sorry: the sentence model does not know this word yet, not added.").
  The test fails on purpose once SORRY becomes a T5 word, as a reminder to give it its word.
- `SentenceStrip.onSign`: the `NOT_IN_T5` note. `SentenceStripTest`: multi-word glosses are
  checked word by word; Ñ/Sorry presence asserted.
- Tests: `SignModelV4Test` (aug60 only, 12 classes, orders 1-5, `shape.classes == 12`),
  `InferenceScreenTest` (9 ids, "· 12 signs", picker count 9, row 5 = "Old multimodal (Nov 16)"),
  `NavigationTest` (9 models). Compare mode unchanged (same aug60 ids).
- `models/eval_conditions.py`: docstring points at the 12-sign folder (code unchanged; it reads
  `FE_CKPT_DIR`).
- `ProbBarsView`: **more than 9 classes are drawn in two columns of 20 dp rows** (12 signs =
  6 rows = 120 dp; label column up to half a column wide), instead of shrinking rows: 12 rows at
  17 dp made the camera picture smaller than the 250 dp `fitsANormalPhoneWithoutScrolling` needs.
  Checked on the regenerated screenshots at 411x891 (`13_based_on_both.png`: all 12 labels +
  percentages readable) and 360x640 (`09_small_phone_multimodal_fe_aug60_moddrop_*.png`: labels
  fit, bars short but visible; the page scrolls to the main button as before). Compare rows
  (`15_compare_all_three.png`) are unchanged and fine. `fitsASmallPhone` now checks "every sign
  gets a 20 dp row" (7 rows for 7 signs, 6 rows for 12) instead of "at least 7 rows".
- Result: `:core:test` 115 (11 skipped), `:app:testDebugUnitTest` 119 (1 skipped), all pass;
  Kotlin matches the new PyTorch goldens. APK `D:\College\Thesis\AISL-A_app_2026-12-02b.apk`
  (161,532,647 bytes, sha256 `51cbbe4cddc53872...`, 9 `.aislm` inside). Not installed on a phone.

### 22.4 What the numbers do and do not show
- **New: vision-only is clearly the weakest model on the 12-sign set.** 23 (aug60) / 26 (raw) of
  377 held-out windows wrong at the end, never 0 in any epoch (best 10 / 12 wrong), while glove-only
  and all three fused models end at 0 (raw glove 2, raw dual branch 1). With 9 signs vision-only
  had 2-3 wrong of 286 (§21.4). So adding Sorry / Thank-you / Ñ made the camera alone noticeably
  worse, and the glove (alone or fused) fixed it. **This is the first training-history result
  that supports "the glove/IMU adds something vision lacks"**, at the level of all 12 classes.
- **Not shown: which signs vision gets wrong.** 23 wrong windows could be I/J, N/Ñ-type movement
  letters, Sorry vs Thank-you, or spread out; a checkpoint does not say. Per take (13 windows
  averaged, like the app's 4 s mode) vision is probably right on most of the 29 takes; 23 windows
  is under 2 takes' worth.
- **Dataset: still not on this PC** (only `MediaPipe/data_norm/S01`: hello/home/thank-you pilot
  takes, no I/J/Ñ/Sorry), so no per-class table. `models/eval_conditions.py <data_norm>` on
  Andrei's 12-sign data gives it (FOCUS is I/J; the full 12x12 confusion CSVs show Ñ and Sorry too).
- **All-zero / missing input answers (changed again, from the goldens):** vision-only with no hand
  data -> **Thank-you** (~49 %, all 13 windows); glove-only with no glove data -> **R** (100 %);
  the no-dropout fused model with the camera zeroed -> **Ñ** (93-100 %) or J. The robust fused
  models keep the right answer (i-love-you) with either group zeroed on the real take. So: do not
  demo **Thank-you** in a "no hand / bad camera" shot, **R** when blocking the glove, or **Ñ / J**
  when blocking the camera on the no-dropout model.

### 22.5 Filming checklist (replaces §21.5 for this build)
1. Install `AISL-A_app_2026-12-02b.apk`, connect + calibrate the glove, Test a model -> Compare
   (vision = `unimodal_vision_fe_aug60`, glove = `unimodal_glove_fe_aug60`, fused =
   `multimodal_fe_aug60_moddrop`, all 12-sign now).
2. Sign each of the 12 once, clean, good light, and note which ones vision-only gets wrong or
   is unsure about. **Those are the candidates for the adviser's shot** (the history says there are
   some, not which). Likely suspects: the movement letters J and Ñ, and Sorry vs Thank-you.
3. For the sign(s) vision gets wrong: repeat 5x to show it is not a fluke, with glove-only and
   fused on screen giving the right answer.
4. If clean signs all agree: make the camera's job hard (dim light / backlight, sign at the frame
   edge, fast movement), same as §21.5 step 3. **Check "Hand in X %"**: a vision "Thank-you" with
   little hand data means "no hand", not a mistake between signs.
5. Block camera / Block glove shots (§17.7): avoid Thank-you, R, Ñ and J as the demo sign there
   (22.4).

### 22.6 Open questions
- JP: OK that the picker dropped the `raw` variant (9 models instead of 14)?
- JP / team: give **Sorry** a sentence word? Needs SORRY in the T5's training data (T5 retrain); until
  then it is shown but not added.
- Andrei: the 12-sign `data_norm` (for `eval_conditions.py`) and the notebook's per-class confusion
  matrices (Cell 12) for vision-only.
- Still open: §19.2 findings, no "no sign" class, nothing of this run on a phone.

## 10. Progress report notes (Report No. 5, Part C — sync method)

Written earlier; still accurate in substance: (1) timestamp on arrival / single host clock,
(2) common 4 s window, (3) nearest-timestamp matching (`merge_asof` nearest, **40 ms tolerance**,
no interpolation) → one fused row per camera frame (63 landmarks + 11 glove values + gap),
(4) live sync monitoring (fps, glove Hz, % synced, frame-glove gap, vision ms/frame).
Update Part C if needed: both platforms now use the same model and the phone uses exact sensor
timestamps; the dashboard figure showed IMU all zeros (MPU missing then; IMU works now).
Pending from that report: a table of real synced sample rows (frame, t, glove t, gap, a few
landmarks, F1–F5, acc, gyro). `MediaPipe/data/S01/S01_home_rep04.csv` has glove columns
(IMU zeros: MPU was missing). Never fabricate glove values; label any mock-up as illustrative.

## 11. Rules for agents working here

- Read this file + `android/README.md` before changing code.
- **Parity rule:** anything that affects data (MediaPipe settings, sync, rounding, CSV format,
  normalization) must change in Python AND Kotlin together → re-run `make_golden.py` → run
  `:core:test` (must stay all green).
- Change MediaPipe settings only in `shared/mediapipe_config.json`.
- Don't commit generated folders: `MediaPipe/data_norm/`, `MediaPipe/bench/`, build outputs.
- Commit on a branch, not `main`; don't push without asking JP.
- **Update §5, §6 and the changelog below after any progress.**

- **No AI attribution in git (JP, 2026-12-02: asked that no AI tool is credited as a
  contributor and that existing credits are removed).** Never add `Co-Authored-By: <AI tool>` trailers,
  "Generated with ..." lines or any AI credit to commits, PR descriptions, tags or release notes.
  Commit as JP's configured git identity with a plain message.

## 12. Changelog

- 2026-10-14 — Desktop recorder with BLE glove sync + live dashboard; pilot takes S01.
- 2026-10-28 — Android app (Kotlin) + shared MediaPipe config + normalization spec v1 + golden
  parity tests (9/9). Desktop switched to Tasks API. Tested on Galaxy A56 and Xiaomi Pad 6:
  BLE glove + IMU working, landmarks aligned, phone CPU = PC within 0.01 px, GPU rejected.
  `num_hands` → 1 (one-handed scope). Enclosure task assigned to Sol (§9). This handoff created.
- 2026-10-28 — Designed enclosure V1 using live Blender MCP; USB power and back-of-wrist IMU
  confirmed by JP. Added screw lid, strap loops, removable ESP32/divider carrier and rigid
  MPU6050 shelf. Saved blend, four mm-scale STLs, renders and fit notes in `hardware/enclosure/`;
  closed mesh/collision and independent STL checks completed. Physical trial print pending.
- 2026-10-28 — Enlarged ESP32 USB and BOOT/EN access openings for the soldered board-edge
  placement. Refreshed Blender model, STLs, previews and ZIP; mesh/collision and exported STL
  checks passed. Physical port/button alignment remains unverified.
- 2026-10-28 — Rebuilt as enclosure V2 from JP's six hardware photos and 9 × 6 × 3 cm dimensions.
  Preserved intact perfboard/socketed ESP32/overhanging MPU layout; replaced separate mounts
  with an open cradle, moved USB/buttons to the corner and wires to the long side. Body now
  122 × 86 × 42 mm. Saved separate V2 blend, three verified STLs, three renders and print ZIP;
  V1 retained. Physical mounting/feature offsets need measurement before final fit.
- 2026-10-28 — First phone takes recorded on the Pad 6 (hello, thank-you): 27–28 fps, 100 %
  detected, 100 % glove-synced, ≤ 10 ms gaps; PC normalizer reproduces the tablet's normalized
  CSVs exactly. Test takes without wearing the glove (glove values not meaningful); handedness
  labels unreliable. Takes pulled to `MediaPipe/data_phone/`.
- 2026-10-28 — Other hand removed everywhere (one-handed scope): raw takes 143 → 79 columns, normalization spec v2 → 79 columns. Python + Kotlin changed together; golden regenerated; 10/10 parity tests (new: column layout test). Desktop `data_norm/` and `data_phone/` rebuilt.
- 2026-10-28 — Moved V2 strap loops from long sides to the two short ends, below USB.
  Body stays 122 × 86 × 42 mm; overall becomes 146 × 86 × 42 mm. Updated source, blend,
  STLs, previews and print ZIP; mesh, nominal clearance and exported STL checks pass.
- 2026-10-28 — Removed the large AISL-A engraving from the V2 lid. Updated source,
  assembled/exploded/print meshes, blend, previews and ZIP. Mesh, nominal clearance and
  exported STL checks pass.
- 2026-10-28 — Added a 26 × 14 mm IMU opening on the V2 short end opposite USB, aligned
  with the photo-based MPU envelope. Updated source, base meshes, blend, STLs, previews and
  print ZIP; mesh, nominal clearance and independent STL checks pass.
- 2026-10-28 — Two-point flex calibration (open hand + fist) on desktop (key C) and app (Cal);
  required before takes, saved per take; normalization spec v3 (flex 0 open .. 1 fist).
  Python + Kotlin together, golden regenerated, 11/11 parity tests (new: calibration cases).
- 2026-10-28 — First glove-worn, calibrated phone takes (Nothing A059): sync and IMU good;
  F3 calibration too small; ~21 fps on that phone. Pulled to `MediaPipe/data_phone_nothing/`.
- 2026-10-28 — Pushed `android-app` to GitHub as one clean commit on top of GitHub `main`
  (the old local commits carried a venv with > 100 MB files that GitHub rejected).
- 2026-11-06 — Cross-checked the thesis handoff and past chats and prepared JP's Computer Engineering OJT CV.
- 2026-11-07 — Rendered enclosure V2 for the progress report: assembled, exploded, internal,
  USB/IMU end and annotated orthographic views; white-background PNGs, combined report figure,
  captions, ZIP and separate camera-scene blend in `hardware/enclosure/v2/report_renders_2026-11-07/`.
  Verified framing and source geometry fingerprints; no enclosure geometry changes.
- 2026-11-18 — JP asked for a glove PCB and a matching enclosure. Read the KiCad schematic and
  extracted the real netlist (§13.1); it matches the firmware pins. Found: filter caps drawn to
  3V3 instead of GND, no flex connectors, no footprints on R/C/flex, PCB file is an empty stub,
  schematic is KiCad 10 but this PC has KiCad 9.0.7 (can't open it). Wrote the PCB/enclosure V3
  proposal and the list of inputs needed from JP (§13.4–13.5). **No design files changed yet.**
  JP also asked agents to log generously as they go (see `AGENTS.md` rule 5).
- 2026-11-18 — JP approved: carrier board, USB + spare 5V header, 5 × 2-pin JST-XH, socketed
  DevKit, SCL on GPIO22 (§13.6). Built **carrier PCB v1** by script in KiCad 9.0.7:
  68 × 46.5 mm, 2-layer, through-hole, MPU6050 module under the DevKit, caps to GND.
  DRC 0 violations / 0 unconnected; netlist read back and matches. Exported Gerber zip, drill
  files, BOM, assembled + bare STEP, 1:1 print PDF and six renders to `hardware/pcb/v1/`.
  Not ordered or built; paper fit check and MPU orientation check still to do (§13.7).
  Git: `hardware/` is still untracked, nothing committed.
- 2026-11-18 — JP: keep the IMU under the DevKit; fab will be Aivon (aivon.com, China).
  Modelled **enclosure V3** round the PCB with headless Blender 5.2 (MCP was not connected):
  74 × 58.9 × 29.4 mm body, 98 mm over the strap loops, base + lid, 0 mm³ collisions against
  41 electronics envelopes, STL check passes. Exported STLs, print zip, .blend, five previews
  and README to `hardware/enclosure/v3/`. Wrote the Aivon order settings into the PCB README.
  Answered JP's "is Blender good enough" question (§13.8). Nothing printed, uploaded or ordered.
- 2026-11-18 — JP: "Redo in FreeCAD". Installed FreeCAD 1.1.4 (winget, with JP's OK) and
  rebuilt enclosure V3 as CAD solids by script in `hardware/enclosure/v3/freecad/`: FCStd,
  STEP (parts + assembly with the PCB), STLs, A4 dimension sheet (SVG), print zip. Collision
  check against the real 254-solid PCB STEP: 0 mm³. **FreeCAD is now the master**; Blender
  V3 kept for pictures only, its STLs and zip deleted (§13.9). Still nothing printed.
- 2026-11-18 — JP: "Yes, redraw it". Schematic redrawn to match carrier PCB v1, in the same
  KiCad 9 project (`hardware/pcb/v1/aisl_glove_carrier.kicad_sch`, generated by
  `build_schematic.py`; PDF/PNG/SVG in `schematic/`). ERC 0/0. PCB script now links footprints
  to symbols and names the 29 unused pads; KiCad DRC with schematic parity: 0 violations,
  0 parity issues; own pad-by-pad check: 0 problems. Board regenerated, Gerbers and zip
  re-exported and proven geometrically identical to the earlier ones (§13.10). Old KiCad 10
  schematic left untouched. Still nothing ordered or printed.
- 2026-11-07 — (AI assistant, logged 2026-11-20) Filled Progress Report No. 7 (meeting 2026-10-28):
  `D:\Downloads\Progress Report (3) - filled.docx` (original `Progress Report (3).docx` untouched).
  Wrote "Data Extraction Mobile Deployment" (3 paragraphs: app pipeline, desktop/phone parity
  incl. 0.01 px, device results 27–28 fps Pad 6 / ~21 fps Nothing, 32–40 ms > 20 ms target,
  two-point calibration) + Figure 1 caption; "3D Modeling" (enclosure V2 122×86×42 mm, 146 mm
  with strap loops) + Figure 2 caption; JP's table row (tasks: two-point calibration, data
  collection protocol; deliverables: Android app on 3 devices, desktop/mobile parity). NOT
  touched: Petition Updates notes for SO4/SO6 (team must write what the adviser said); the
  report's two app screenshots are from an older build (glove "scanning"). Not rendered/
  checked in Word by the AI assistant (no LibreOffice here); XML well-formed.
- 2026-11-20 — JP asked to put Andrei's four trained models (`multimodal_raw`,
  `multimodal_augmented_60reps`, `unimodal_vision_raw`, `unimodal_glove_raw`, PyTorch `.pth`)
  into the app with a separate, user-friendly inference window and a model picker, unimodal
  models switching off the unused input. Done (§14): checkpoints inspected without executing
  them; input layout / masks / pooling / padding worked out from the weights because no
  training code or data is available (evidence scripts in `models/forensics/`); weights exported
  to `shared/models/*.aislm`; forward pass written in Kotlin (`SignModel.kt`) and matched to real
  PyTorch 2.15 (max logit difference 2.7e-6 over 28 cases); `SignWindow.kt` builds the 120 × 79
  features with the recorder's own code; new `InferenceActivity` (Live + 4 s take, status chips,
  guided calibration, probability bars); glove connection and flex calibration now shared
  between the two screens (`AppSession`). Tests: `:core:test` 17/17, `:app:testDebugUnitTest`
  9/9, APK builds. Found and reported: the "glove-only" checkpoint was trained with 4 camera
  columns left in (mask boundary at 63 instead of 67), and the time column `t` is a model
  input. Not tested on a phone (none connected; emulator has no hypervisor driver here).
  Nothing committed or pushed.
- 2026-11-20 — (later the same day) Installed the app on the Nothing Phone A059 and the Galaxy
  A56 with adb. JP's "glove does not connect": it was Serial Bluetooth Terminal trying Bluetooth
  Classic serial against the BLE-only firmware; the app itself connects (49 Hz). Glove chip now
  says "connected · not used" for the vision model. Fixed a real bug JP hit: calibration on the
  Inference screen always stopped because the glove pauses ~0.7 s on `CAL` (§14.3). After the
  fix: full multimodal run on the A56, open hand → "B 90 %". Tests now `:core:test` 17/17,
  `:app:testDebugUnitTest` 10/10. JP: "commit all of it" → committed on `android-app`, then pushed
  on his OK; GitHub pre-release `app-2026-11-20` with the APK created at his request (§14.3).
- 2026-11-20 — Phone take CSV locations: phone `Android/data/com.aisla.app/files/data/<signer>/`
  (normalized: `files/data_norm/`); on PC `MediaPipe/data_phone_nothing/S01/` (glove worn),
  `MediaPipe/data_phone/S01/` (tablet, no glove), desktop `MediaPipe/data/S01/`.
- 2026-11-21 — JP asked how to order on Aivon and whether something cheaper or local exists.
  Aivon's quote calculator (not logged in, 46.5 × 68 mm, 5 pcs, ship to Philippines) showed:
  boards $5, **$1 with the new-user first-order offer**; shipping DHL $26 / FedEx IP $15 /
  UPS $19, **all shown as $0 under the same new-user $30 discount**. So roughly $1 for a first
  order, about $20 without the discount (boards $5 + FedEx $15). Calculator numbers only: the
  checkout total was not seen (needs JP's account). Web search found **no Philippine bare-board
  fab with published prices**; names from SEO listicles were not verified, Imbento (Cebu)
  advertises thesis PCB prototypes but no price. Philippine de minimis is PHP 10,000 (no duty
  or VAT below it); one DHL page mentions a PHP 430 per-waybill charge, unconfirmed. Advice
  given: stay with Aivon. JLCPCB ($2–4 for 5 boards, Philippines shipping not looked up) is the
  fallback. Still nothing uploaded or ordered.
- 2026-11-21 — JP asked what assembly (PCBA) by Aivon would cost. Their PCBA calculator
  (`aivon.com/pcba-quote.html`, not logged in; 5 pcs, 46.5 × 68 mm, single side, 5 unique
  parts, 0 SMD joints, 70 through-hole joints, parts supplied by Aivon) gave **$75 assembly
  labour for 5 boards ($15 each)**, parts not included (quoted within 24 h after a BOM
  upload), boards and shipping extra. 70 joints = R1–R5, C1–C5, J1–J5, J6 and the two 1×19
  sockets; the MPU6050 module (8 joints) and the DevKit were left out because they are
  modules the team already has. Advice given: do not buy assembly, the board is all
  through-hole and hand-solderable (that was the design goal, §13.6). Aivon payment methods:
  PayPal or credit card (their FAQ). Nothing ordered.
- 2026-11-21 — JP chose bare PCBs only and put the order in his Aivon cart himself: order
  no. `H2P-Y1R-AI41281S`, custom name "NACC Thesis", 5 pcs, 46.5 × 68 mm, 1.6 mm, 2 layers,
  **Matte Black mask, White silkscreen**, HASL with Lead, Project File Confirm = Yes, 24 h
  build. Product cost $14 (Matte Black costs more than green's $5), new-user coupon −$13,
  subtotal $1.00, shipping "TBD" until checkout. Cart status "Aivon auditing" (their file
  review). **Not checked out or paid yet** as of this entry. When Aivon sends the production
  file to confirm, compare it with `hardware/pcb/v1/fab/gerbers/` (78 plated holes, 6
  unplated 3.2 mm holes, 68 × 46.5 mm outline).
- 2026-11-21 — JP: "okay done" (order placed). He wants to build his own glove on the new PCB
  next to the teammate's prototype. Gave him the full parts list for one glove and logged it
  with the order status in §13.11. Open: which flex sensor model the prototype uses.
- 2026-11-21 — JP asked about a strap-on-finger (gloveless) build and whether a 2.2" flex
  sensor from a Shopee listing is enough. Shopee blocked the AI's visit, so the listing itself
  was not checked; size advice given from general knowledge (§13.12). Nothing bought.
- 2026-11-21 — JP asked which PCB and enclosure pictures can go in the progress report. Picked
  8 existing renders/drawings (table in §13.12), converted the enclosure V3 dimension drawing
  from SVG to PNG (`hardware/enclosure/v3/freecad/drawings/AISL-A_V3_views.png`). Flagged that
  the PCB renders are green while the ordered boards are matte black. No design file changed.
- 2026-11-21 — Teammate Khyler asked for the "PCB view". Exported the 2D layout from KiCad:
  `hardware/pcb/v1/renders/07_layout_front_copper.png` and `08_layout_back_copper.png`
  (§13.12 rows 9-10, PCB README files table). Board file not changed.
- 2026-11-21 — Aivon sent the production file to confirm (`3zr88w.zip`, factory no.
  `AIV-2Y8259813`). Compared with our Gerbers using the new
  `hardware/pcb/v1/compare_with_fab_files.py`: 84/84 holes in place, outline identical,
  copper/mask/print the same apart from normal factory preparation (copper pulled 0.25 mm
  back from the edge, drill oversize, mask slightly larger) and their number `8259813` printed
  small on the front. Told JP to pick "The file is correct". Record in
  `hardware/pcb/v1/fab/aivon_production_2026-11-21/`, write-up in §13.13. Found on the way:
  our ground fill reaches the board edge (fix in a v2). JP also asked if the 98 mm enclosure
  is too big; explained 98 is with the strap loops (box 74 x 59 x 29) and listed ways to
  shrink it. No design file changed.
- 2026-11-21 — JP: "yes shorten the enclosure". Enclosure V3 revised in both the FreeCAD
  master and the Blender picture script: strap loops removed, strap channel under the box.
  98 x 58.9 x 29.4 -> **74 x 58.9 x 33.0 mm**. Checks clean (0 mm3 overlaps, same clearances),
  print files, drawing and six pictures regenerated (§13.14, V3 README). Width not reduced:
  the "thinner walls" idea the AI had offered does not work with this lid fixing. Not printed.
- 2026-11-28 — Adviser (Dr. Cabatuan) gave the "PRO2 Testing Requirements and Test Matrix"
  (`D:\Downloads\PRO2_Testing_Requirements_and_Test_Matrix.docx`): every SO needs >= 1 test
  with a pass criterion set *before* testing, levels UT/IT/ST/PT/EH/RT, N trials with mean,
  spread, worst case, raw data + dated logs in the private GitHub repo, failed tests reported
  with corrective action, and an unedited captioned video per Test ID. Validated only when a
  significant SO passes with data + video. AI mapped SO1–SO6 (thresholds from the latest
  manuscript) to draft test IDs for JP; nothing built or measured yet. Known gaps against the
  pass criteria: SO2 >= 30 fps not met (~20 fps Pad 6, CPU MediaPipe); SO1 <= 20 ms latency
  not measured end to end; SO3–SO6 need the real dataset first.
- 2026-11-28 — T5 gloss-to-text size check + int8 export. JP asked why the T5 zip is 1 GB when an
  SO caps the model at 100 MB. Contents (1.6 GB unzipped): `best_model/` 231 MB (T5-small, ~60 M
  params, fp32) + `checkpoints/checkpoint-40` and `-150`, each 231 MB weights + 462 MB
  `optimizer.pt` (Adam state, training-resume only). Only `best_model/` is needed for inference.
  Wrote `models/export_t5_onnx.py` (encoder + decoder ONNX opset 17, decoder without KV cache,
  onnxruntime dynamic int8 weights, then a PyTorch vs int8 greedy comparison). Result in
  `models/t5_onnx/`: encoder_int8.onnx 34 MB, decoder_int8.onnx 56 MB, tokenizer.json 2.3 MB =
  92 MB. On the 20 unique glosses of `gloss_dataset_sample.csv`: fp32 16/20 exact, int8 16/20
  exact, int8 == fp32 on 18/20 (differences: "THANK YOU" loops in both; "FATHER GO STORE NOW"
  int8 drops "the store", fp32 says "Father Father …"). Log in `models/t5_onnx_check.txt`.
  Gotchas found: (1) `model.config.use_cache = False` makes transformers 5.24 `generate()` emit
  garbage; (2) `torch.onnx.export` on a fresh wrapper module leaves the model in train mode
  (dropout on) — call `model.eval()` after exporting. Source weights extracted to
  `models/t5_src/` (git-ignored, 231 MB). The venv (torch 2.15 CPU, transformers 5.24.1,
  onnxruntime 1.32) was a throwaway in the session scratchpad. Nothing committed; no input
  prefix was used (outputs match the references without one). Not yet in the Android app.
- 2026-11-28 — JP: "whats the filled in test matrix? u wont be making up any values right. just
  do whatever you can that doesnt require testing, then we'll do the testing with the glove".
  Built `tests/` (§15): TEST_PLAN.md (37 tests, `*` = proposed criteria to agree), the adviser's
  template filled with the plan only (`tests/AISL-A_Test_Matrix_DRAFT.docx`, no results), and
  logging/analysis tools (take_stats, static_hold, glove_log, glove_stats, build_matrix_docx).
  Firmware got a `PRINT_TIMING_US` flag (off; compiles both ways; not flashed). Found by
  calculation: the flex RC filter cutoff is ~160–320 Hz vs SO1 ≤ 25 Hz (2.2 µF cap fixes it, same
  footprint). Nothing measured, nothing committed.
- 2026-11-28 — T5 test screen in the Android app (JP: "add another menu to test the t5 without
  the glove"). New `T5Activity` + `activity_t5.xml`, opened by a new button on the recorder
  screen: gloss input (upper-cased), Translate, the 20 training glosses grouped as in the T5
  notebook (tap = translate), ✓/✗ vs the training sentence, ms + input tokens, "Run all 20"
  score, and a "Stop at the first sentence end" switch (default on; off = raw Python output).
  Kotlin port in `:core`: `T5Tokenizer` (SentencePiece Unigram Viterbi from `t5_vocab.txt`, NFKC,
  Metaspace, fused unk, HF clean-up) and `T5Translator` (onnxruntime 1.32.0, greedy, no KV cache).
  `models/make_t5_golden.py` writes `models/t5_onnx/t5_vocab.txt` and
  `shared/golden/t5_golden.tsv` (20 glosses + 8 tokenizer edge cases). `T5Test` (4 tests):
  Kotlin token ids, decoded text and int8 ONNX greedy ids = Python on all 28; stop rule makes
  "THANK YOU" → "Thank you.". `T5ScreenTest` (Robolectric, layout only; the native onnxruntime
  can't run there). All `:core:test` + `:app:testDebugUnitTest` green, `:app:assembleDebug` OK.
  Gradle: `onnxruntime` (compileOnly + test) in core, `onnxruntime-android` in app, `.onnx`
  noCompress, the 3 T5 files added to `sharedAssets` (build now needs `models/t5_onnx/`), and
  `abiFilters = arm64-v8a` (APK was 291 MB with 4 ABIs, now 153 MB; all team phones are arm64;
  add "x86_64" for an emulator). APK copied to `D:\College\Thesis\AISL-A_app_2026-11-28.apk`.
  Not run on a phone yet (none connected).
  **Pushed + released (JP: "just push it to github and do a release"):** commit `6d38aff8` on
  `android-app` = only the 24 T5 files (app + core + Gradle + README, `models/t5_onnx/` incl.
  both .onnx, export/golden scripts, `shared/golden/t5_golden.tsv`). Left out on purpose:
  HANDOFF.md (other sessions' uncommitted §13/§15 work in it), hardware/, the glove .ino, and
  the test-matrix session's InferenceActivity/GloveBle/TestLog/tests changes. Pushed together
  with the older local commit `eb8649e1` (handoff, 2026-11-20); this also updates PR #1.
  GitHub warned decoder_int8.onnx (55.8 MB) is over its 50 MB recommendation (limit is 100 MB);
  no LFS. The release APK was built from a clean worktree of `6d38aff8` (all 33 core + app
  tests green there), not from the working tree. Pre-release `app-2026-11-28`, asset
  `AISL-A_app_2026-11-28.apk` (160,259,252 bytes, sha256 e0e8b09d…c676c). The repo is public, so
  the APK (and the T5 weights in git) are public. Leftover folder `D:\College\Thesis\rel_wt`
  (the temporary worktree, already unregistered from git) can be deleted by hand.
- 2026-11-28 — JP asked what to buy while the PCBs are in production and what e-Gizmo has.
  Checked e-Gizmo's site live (table at the end of §13.11): ESP32 38-pin, headers, resistors,
  capacitors, 2-pin connectors and cables, screws, USB cable in stock; MPU6050 out of stock;
  no bend-type flex sensor at all. Nothing bought.
- 2026-11-28 — JP: "Yes, build it" (the app timing log for PT-06/PT-07). Built (§15.4): "Timing
  log" switch in the Inference screen's top bar → `files/testlog/<time>/` (frames, predictions
  with every timing point, status, events, meta incl. BLE RTT); new `TestLog.kt`, hooks in
  `InferenceActivity.kt`, `nPackets` counter in `GloveBle.kt`; new `TestLogTest` (2 tests);
  `tests/tools/app_timing_stats.py` (PT-06 breakdown + PT-07 checks), checked on synthetic data.
  `:app:testDebugUnitTest` 14/14, APK `D:\College\Thesis\AISL-A_app_2026-11-28_timing-log.apk`.
  Coordinated with the T5 session (no shared files). Not run on a phone; nothing committed.
- 2026-11-28 — T5 fix: the missing input prefix. JP ran release `app-2026-11-28` on his phone
  (17/20 with the stop rule, 36 ms/gloss, "FATHER GO SCHOOL" → "Father Father is going to
  school.") and sent the training notebook `D:\Downloads\TestT5Small.ipynb`. It prepends
  `"translate gloss to English: "` to every gloss (cell 2) and decodes with 4 beams; my export
  had used no prefix (nothing in config.json says so; the outputs looked plausible without it).
  Python check (fp32 + int8, greedy + 4-beam, prefix on/off): with the prefix all four get
  20/20 training glosses and 4/6 held-out (the notebook's 5 + FATHER GO SCHOOL; same 2 misses
  as the notebook: "HELLO MOTHER HOW YOU" → "...my friend/sister...", "GOOD MORNING FRIEND" →
  "Good morning."); without it 16/20. Greedy = beam on all of them, so the app stays greedy.
  Changed: `T5Translator.PREFIX` added to every input, `prefixTokens` (5); stop rule now
  default OFF ("safety stop"); `T5Activity` adds the notebook's `vocab_words` validation
  (rejects empty / punctuation-only / unknown words, `rejectReason`), the 5 held-out glosses as
  a separate group, "Run all" with separate training / unseen scores, token line hides the
  prefix. `export_t5_onnx.py` + `make_t5_golden.py` use the prefix; golden now 38 inputs
  (training, held-out, the notebook's edge cases, tokenizer cases); `models/t5_onnx_check.txt`
  now 20/20. The .onnx files are byte-identical after re-export. New tests:
  `T5Test.allTwentyTrainingGlossesAreExact`, `T5ScreenTest.validationRejectsLikeTheNotebook`.
  All 36 core + app tests green, assembleDebug OK. Not committed, not released (the working tree
  also holds the test-matrix session's InferenceActivity/GloveBle/TestLog edits; a release must
  be built from a clean checkout of the commit, like `6d38aff8` was).
- 2026-11-28 — T5 word pad, release 28b, bigger dataset (JP: "make the bigger dataset and push
  the fix", "tap the words, not have to type it"). (1) Word pad on the T5 screen: the notebook's
  30 `vocab_words` as chips in `WordFlowLayout` (labels People/Greet/Feel/Do/Place/Time stay on
  the row of their first word, tag `KEEP_WITH_NEXT`), tap = append, ⌫ = remove last word
  (`T5Activity.addWord/removeLastWord`, `WORD_GROUPS` must equal `VOCAB`, tested). The safety
  switch moved to a settings card at the bottom. (2) Commit `c4a9dd76` (prefix fix + word pad +
  dataset v1), built from a `git archive` export of the commit in `D:\College\Thesis\rel_c4a`
  (35/35 tests: everything but the test-matrix session's uncommitted TestLogTest), pushed,
  pre-release `app-2026-11-28b` (APK 160,276,439 bytes, sha256 0631c12c…bbe88, also
  `D:\College\Thesis\AISL-A_app_2026-11-28b.apk`). (3) `models/t5_data/`:
  `make_gloss_dataset.py` → 1,572 unique pairs over the 30 words from fixed sentence rules
  (asserts it reproduces the notebook's 20 training sentences and 5 held-out references), split
  1179/157/236 with no gloss in two files, originals in train, held-out in test;
  `TrainT5Small_v2.ipynb` (Colab, plain t5-small, `save_only_model=True` so no 462 MB
  optimizer.pt, scores the test set separately); `train_t5_local.py` (same recipe, PyTorch loop).
  First run: retrained model 230/236 — 5 misses were MY rule bug ("but Mother is" vs "Hello
  mother"); fixed to sentence-start capitalisation only, dropped "X is sad but Y is sad".
  Commit `37940385` (pushed): retrained t5-small, 3 epochs on CPU (~5 min; val 157/157 from
  epoch 1): test 236/236, notebook held-out 5/5, originals 20/20, WER 0.000; current notebook
  model on the same test: 63/236, WER 0.325 (`models/t5_data/train_log.txt`). Caveat: the test
  sentences come from the same rules, so 100 % = it learned these patterns, not free English.
  The retrained model is in `models/t5_v2_src` (git-ignored), not exported, not in the app —
  waiting for JP/team. Leftover export folders `D:\College\Thesis\rel_wt` and
  `D:\College\Thesis\rel_c4a` can be deleted by hand (the session's safety check blocks it).
  HANDOFF.md itself still not committed (other sessions' notes in it).
- 2026-11-28 — T5 v2 swapped into the app (JP: "Yes, swap it in"). `export_t5_onnx.py
  models/t5_v2_src models/t5_onnx models/t5_data/fsl_gloss_test.csv`: int8 == fp32 == reference
  on all 236 test glosses (`models/t5_onnx_check.txt`). Same tensor shapes, so the .onnx files
  have the same byte sizes as before (35,562,155 + 58,546,859) but new contents; t5_vocab.txt
  unchanged. Size note: earlier "92 MB" was MiB; in decimal MB the app's model files are 95.0 MB
  (onnx 94.1 MB = the phone's "94 MB"), under 100 MB either way. Golden regenerated (38
  inputs; the notebook's 5 held-out now all exact). New `T5Test.notebookHeldOutGlossesAreExact`;
  T5Translator KDoc and the screen's model line say "v2"; android/README updated. All core + app
  tests green (incl. the test-matrix session's), assembleDebug OK. Not committed / released yet.
- 2026-11-28 — T5 v2 pushed + released (JP: "Yes, push + release"). Commit `fb57305b` (only the
  13 T5 files), pushed to `android-app` (GitHub again warned the 55.8 MB decoder is over its
  50 MB recommendation). Built from a `git archive` export in `D:\College\Thesis\rel_v2`: 36/36
  tests, and the APK's `assets/*_int8.onnx` sha256 = the v2 files in the repo (APK byte size is
  the same as 28b because the tensor shapes are the same). Pre-release `app-2026-11-28c`, asset
  `AISL-A_app_2026-11-28c.apk` (160,276,439 bytes, sha256 def02226…9d187e), also at
  `D:\College\Thesis\AISL-A_app_2026-11-28c.apk`. Leftover export folders to delete by hand:
  `D:\College\Thesis\rel_wt`, `rel_c4a`, `rel_v2`.
- 2026-11-28 — Sign → sentence stand-in (JP: map the trained signs to words "just so we can show
  our prof that it's able to translate the sign language to readable text"). The 4 sign models
  (only ones on this PC, from 2026-11-20) all know B, E, F, L, R, U, i-love-you. Mapping chosen
  so the signs make sentences (`core/.../SignGloss.kt`, `EXAMPLES`): HELLO / HELLO HOW YOU /
  ME HAPPY / YOU HAPPY / ME GO HOME / ME HAPPY GO HOME → T5 v2 gives "Hello.", "Hello, how are
  you?", "I am happy.", "You are happy.", "I am going home.", "I am happy and going home."
  (`T5Test.signGlossExamplesTranslate`). App: `SentenceStrip` + `inf_sentence_strip.xml`,
  drawn as captions inside the picture area (`stage` FrameLayout, top) — a separate card cost
  46 dp and broke `fitsANormalPhoneWithoutScrolling` (glove model's picture 233 dp < 250 dp;
  slack was ~30 dp); as an overlay the picture keeps 279 / 329 dp. Only sure takes (≥ 60 % and
  enough hand / glove data, the screen's own rule) add a word; Live mode never does. T5 is
  loaded on the first word (`T5Assets`, shared with `T5Activity`). Hooks in InferenceActivity:
  field `sentence`, constructor after `switchTestLog`, last line of `showOutcome`,
  `sentence.close()` after `stopTestLog()` in onDestroy; layout: one `<include>` in `stage`.
  Coordinated with the "Thesis testing requirements" session (it OK'd the hooks; its
  logOutcome/timing/stopTestLog hooks untouched). `SentenceStripTest` (all classes map to a T5
  word; sure take adds, not-sure / low-hand / live don't; ⌫, Clear, legend; screenshot
  `10_sentence_strip.png`). All 41 core + app tests green (incl. TestLogTest),
  assembleDebug OK. Not committed, not on a phone.
- 2026-11-28 — Combined build check (testing-requirements session), after the T5 session added
  the sentence strip to InferenceActivity.kt / activity_inference.xml. The timing-log hooks are
  intact (`logOutcome` in the live + take posts, `Outcome.timing`, `stopTestLog()` in onDestroy,
  switch in the top bar). `--rerun-tasks :core:test :app:testDebugUnitTest :app:assembleDebug`:
  core 23/23, app 18/18 (TestLogTest, InferenceScreenTest, SentenceStripTest, T5ScreenTest all
  pass). APK `D:\College\Thesis\AISL-A_app_2026-11-28_combined.apk` (160,290,034 bytes; dex has
  TestLog + SentenceStrip; assets have the 4 `.aislm` and both `*_int8.onnx`). Still nothing of
  this session committed; the two shared files hold both sessions' uncommitted edits, so commit
  them together (JP decides order). Not on a phone.
- 2026-11-28 — Release `app-2026-11-28d` (JP: "release both"). One commit `4be5d2a1` with both
  sessions' app changes: sign → sentence captions (SignGloss, SentenceStrip, T5Assets,
  inf_sentence_strip.xml, SentenceStripTest, T5Test) and the test-matrix session's timing log
  (TestLog, TestLogTest, GloveBle.nPackets, InferenceActivity / activity_inference.xml hooks).
  Built from a `git archive` export in `D:\College\Thesis\rel_d`: 41/41 tests (the timing-log
  session had also verified the combined build). APK 160,294,402 bytes, sha256 2dc3e2ef…70fc7c,
  also `D:\College\Thesis\AISL-A_app_2026-11-28d.apk`. NOT committed (left for the
  test-matrix session): `tests/` (incl. a `tools/__pycache__` that should be ignored) and
  HANDOFF.md. Leftover export folders to delete by hand: `D:\College\Thesis\rel_wt`, `rel_c4a`,
  `rel_v2`, `rel_d`.
- 2026-11-28 — (testing-requirements session) Checked the T5 session's commit `4be5d2a1`: this
  session's 5 app files (GloveBle.kt, InferenceActivity.kt, activity_inference.xml, TestLog.kt,
  TestLogTest.kt) are in it and match the working tree byte for byte; release `app-2026-11-28d`
  targets that commit (asset 160,294,402 bytes). Still NOT committed from this session:
  `tests/` (plan, draft matrix, template, tools — skip `tests/tools/__pycache__/`, the repo has
  no .gitignore), the firmware `PRINT_TIMING_US` flag in `hand_sign_glove_ble.ino`, and
  HANDOFF.md (which also holds the hardware sessions' notes). Waiting for JP to say commit/push.
- 2026-12-01 — Ethics round 3 (URERB 2026-291, review 2026-11-18): removed the certificate of
  appreciation and negotiated fee from all documents, added a fixed PHP 500 cash token for every
  participant (kept if they withdraw), budget PHP 3,000-5,000. New files in
  `Documents/2026-291_Ethics_Resubmission_2_Files/`; details and open issues in §16.
- 2026-12-01 — New §17: Andrei's five "FE" checkpoints (2026-11-30) copied to
  `models/checkpoints/fe_2026-11-30/` and read with the new `models/pth_reader_np.py` (102
  features, 60-step window, scaler, modality-dropout and dual-branch variants, still the same 7
  static signs). Not exported, not in the app: the feature formulas need the training notebook.
  Adviser's robustness requirement and the proposed sign pairs / evaluation logged in §17.1 and
  §17.3 (proposals, waiting for JP). No code changed.
- 2026-12-01 — FE / modality-dropout models are in the app (§17.5–17.7). Andrei's notebook
  received: features, scaler, windows and dropout encoding now known (the split is per recording,
  §17.2's leakage worry withdrawn). New: `models/fe_v4.py`, `make_model_golden_v4.py`,
  `pth_reader_np.py`, FE family in `export_models.py` (9 `.aislm`), Kotlin `FeatureV4`,
  `SignDecision`, dual-branch `SignModel`, Inference screen that keeps answering with one sensor,
  "Block camera/glove" switches, Compare mode. Tests `:core:test` 34/34, `:app:testDebugUnitTest`
  23/23. APK `D:\College\Thesis\AISL-A_app_2026-12-01.apk`, not yet on a phone, not committed.
- 2026-11-27 — Documented **glove feature engineering & modality balancing proposal** (§18, renumbered on merge: §15 is testing) after JP
  flagged MediaPipe overwhelming glove data in spec v3 (62 active vision vs 11 glove channels, no
  scaling). Proposed spec v4 adds 27 derived glove features (relational flex, flex velocity, IMU
  magnitudes/SMA/unit-dir/integrated gyro/jerk → 38 glove features; ratio 5.6:1 → 1.6:1) plus
  dropping `t`/`g_x0..z0`, per-channel z-scoring, vision modality dropout, and optional dual-branch
  fusion. Proposal only; no code or spec changed yet.
- 2026-12-01 — Released `app-2026-12-01` (commit `6efc2c91` on `android-app`, pre-release with the
  APK). Remote handoff commit `0291436c` merged; its §15 proposal is now §18.
- 2026-12-01 — Ethics: signed Form 7A v3 (Andrei + Dr. Cabatuan) received from JP; text verified
  identical to the generated PDF; swapped into the resubmission folders and both zips (§16.2).
  Only the 6A signature page and the upload remain.
- 2026-12-01 — Ethics: Form 6A v3 signed with the 22 Oct annotation signatures (sign_6a.py);
  both zips now hold signed 6A + 7A. Only the Google Form upload remains (§16.4).
- 2026-12-01 — (testing-requirements session) JP: "paulo handles all of our prototype and testing.
  can you give him the instructions on what to fill". Wrote the shared doc "AISL-A Test Matrix
  Fill-in Guide" (https://claude.ai/artifact/Lnt4UpXi3NF5jTsYUGTpWW, private until JP shares it):
  what goes in each blank docx column/table and in what format, the `*` criteria to agree first,
  the filter-cap decision (UT-04), a per-run checklist, the 26 tests runnable now grouped by setup
  (glove+PC, bench, glove+phone, PC software) with what to write in Actual result, PowerShell
  commands for every tool, and the 11 tests that wait (dataset, models, interpreter, IT-03/UT-08
  tools, TTS). Found while writing: IT-04's plan says live mode but the sentence strip only adds
  words from sure takes; no script counts EH-06 yet; no TTS in the app (ST-05). Warns not to
  rebuild the docx with build_matrix_docx.py once results are typed in (it overwrites).
  `tests/` is still not on GitHub, so Paulo can't get the tools until it's committed + pushed.
- 2026-12-01 — §19: Home screen, Sensor check screen, design system, recorder/Inference/T5
  restyle, shared `FlexCalibrator`, built by an agent team (design, 4 builders, tester, 3
  challengers). Tests core 115 (11 ignored), app 119 (1 ignored). Released on JP's request as
  `app-2026-12-01b` before the fix round: open findings in §19.2.
- 2026-12-01 — Sensor check finger labels set to JP's mapping: F1 pinky, F2 ring, F3 index, F4
  middle, F5 thumb (labels only). Tests core 115, app 119 pass. APK
  `D:\College\Thesis\AISL-A_app_2026-12-01c.apk` built. Released on JP's request ("can u put it on github") as pre-release
  `app-2026-12-01c`, https://github.com/Khylerr/THESIS/releases/tag/app-2026-12-01c . The open
  findings of §19.2 are still NOT fixed in it.
- 2026-12-01 — JP asked for an Opus session to fill the e-Gizmo online cart (no checkout). Cart read back
  from the site afterwards: the 11 in-stock items of the §13.11 e-Gizmo table at the listed quantities,
  sub-total ₱544.00, shipping not shown yet. MPU-6050 [537] still "For Restocking", not added. The cart is a
  guest cart in the AI desktop app's built-in browser; JP checks out himself. Not ordered as of this entry.
- 2026-12-02 — Chapter 5 (Methodology) survey for JP (§20): Ch5 draft checked against proposal v3,
  Ch3/Ch4, firmware and app. Found: Ch3/Ch4 still on the Raspberry Pi design; Ch5 reps/targets
  differ from the ethics protocol (12 reps, 1,800 trials, ≥ 85 %, ≤ 15 %); SO1 low-pass not met by
  the deployed glove (DLPF 44 Hz, RC 159–318 Hz, no EMA); unconfirmed POCO X6 Pro. Wrote a survey +
  draft of the Ch5 intro, Table 5.1, §5.1, §5.2 in `D:\College\Thesis\Claude outputs\`. No team
  docx, firmware or test plan changed.
- 2026-12-02 — 9-class FE models with I and J (§21; JP: "i is SO9, j is SO8"): zip had 15
  checkpoints (5 identical old + 10 new `aug60`/`raw`); classes already named `I`/`J`. Exported to the
  app (orders 1-10; old 7-class FE dropped; old v3 four kept), goldens regenerated, Kotlin tests updated
  (core 115, app 119 pass), I/J get no gloss word, bars 17 dp for > 7 classes, picker "(robust)" fix,
  new `models/eval_conditions.py` for per-condition I/J confusion matrices (needs Andrei's dataset).
  Finding: vision-only is already 99 % on held-out windows, so "vision can't tell I from J" is not
  supported by the training history; untested per class. APK `AISL-A_app_2026-12-02.apk`. Not committed.
- 2026-12-02 — Released `app-2026-12-02` (9-class models with I and J, §21). Still not run on a
  phone; §19.2 findings still open; I-vs-J evidence still needs Andrei's dataset.
- 2026-12-02 — **History of `android-app` rewritten on JP's request** to remove the
  AI co-author trailer from 17 commit messages (messages only: every commit and
  tag has the same tree as before, checked). Force-pushed; all commit ids after 2026-10-28 changed
  (old tip `3e1b6d4a` -> `cddde34f`); the 8 release tags were moved to the rewritten commits, APKs
  still attached; the "Generated with ..." line removed from PR #1's description.
  Commit ids quoted earlier in this file are the OLD ids. Old history is kept locally on JP's PC
  as branch `backup/android-app-before-attribution-rewrite` (never push it). **Anyone with an old
  clone of `android-app` must `git fetch` and `git reset --hard origin/android-app` (or re-clone)
  before pushing, or the old commits come back.** New rule in §11: no AI attribution in git.
- 2026-12-02 — Ch5 Draft v2 applied to the team's docx (§20.1; JP: "yes apply it to the docx"):
  tracked-changes copy (author field = the AI tool) + clean copy + preview PDF in `D:\College\Thesis\Claude outputs\`.
  New §5.1.1/5.1.3/5.1.4, §5.2.3/5.2.4, Tables 5.2 (hardware/software) and 5.3 (SO1 tests); Table 5.1
  and §5.3–5.8 aligned with proposal v3; POCO X6 Pro removed. Accept-all = clean and reject-all =
  original checked. Figures 5.1 and 5.5 (images) still show old numbers / POCO; `[CONFIRM]`/`[DECIDE]`
  items left for the team. Original docx in Downloads untouched.
- 2026-12-02 — Figures 5.1 and 5.5 redrawn (§20.1; JP: "Yes, redraw them"): matplotlib, same style,
  corrected to 12 reps / 1,800 trials / certified signers / ≥ 1,000 pairs / bench-tested SO1 /
  "Evaluation Smartphone". Swapped into both Ch5 v2 docx files (tracked swap in the tracked copy);
  PNGs + scripts in `Claude outputs\Ch5_figures_v2\`. Re-rendered in Word and checked. Figure 5.7
  still says 15-31 ms for v4.
- 2026-12-02 — Figure 5.7 redrawn (§20.1; JP: "Yes, fix 5.7"): Stage 4 ".aislm" box no longer
  claims 15–31 ms for v4 ("v4 Latency: Not Yet Timed"; 15–31 ms was v3 on the Galaxy A56). Swapped
  into both Ch5 v2 docx files the same way; accept-all = clean and reject-all = original re-checked;
  re-rendered in Word (clean 26 pages, tracked 28).
- 2026-12-02 — On JP's request the AI tool's name was removed from the repo's text files: reworded
  in `HANDOFF.md` and `AGENTS.md`; the per-tool instruction file in the repo root is no longer
  tracked (it stays on JP's PC, listed in `.git/info/exclude`, and only says "read `AGENTS.md`").
  Left on purpose because they must stay accurate: the real folder path of the manuscript drafts
  next to the repo and one document link. Not changed: the T5 vocabulary files (a vocabulary
  word of the model) and older commits' file contents.
- 2026-12-02 — (testing-requirements session) JP: "Yes, commit + push". Committed `tests/` (test
  plan, draft matrix docx, adviser's template, README, the six tools; `tests/tools/__pycache__/`
  left out and deleted), the firmware `PRINT_TIMING_US` flag (off by default, not flashed) and
  this file, then pushed `android-app`. Paulo can now get the tools from GitHub.
- 2026-12-02 — 12-sign FE models (§22; JP: "here are the latest models", via the parent AI session):
  10 new checkpoints (same names/arch/features, scaler refitted), classes + Sorry, Thank-you, Ñ.
  Copied to `checkpoints/fe_2026-12-02b_12signs/`; only aug60 exported (raw dropped from the
  picker: 9 models); goldens regenerated (`summary.csv` now written as UTF-8); Thank-you = "THANK
  YOU", Ñ no word (letter), Sorry no word (not a T5 word, `SignGloss.NOT_IN_T5`); tests updated
  (core 115, app 119 pass; 12 bars in two columns). APK `AISL-A_app_2026-12-02b.apk`. Not committed.
- 2026-12-02 — Released `app-2026-12-02b` (12-sign models, §22) on JP's "Yes, release it":
  https://github.com/Khylerr/THESIS/releases/tag/app-2026-12-02b , asset `AISL-A_app_2026-12-02b.apk`
  (161,532,647 bytes). Not run on a phone; §19.2 findings still open.
