# Sign models (CNN-BiLSTM) and how they get into the app

Full story and evidence: `HANDOFF.md` section 14. Short version:

| Path | What |
|---|---|
| `checkpoints/*.pth` | The four PyTorch checkpoints from Andrei (2026-11-16). Classes: B, E, F, L, R, U, i-love-you. |
| `pth_reader.py` | Reads a checkpoint **without torch** and without running pickle code (only the tensor types are allowed). |
| `export_models.py` | Checkpoints → `../shared/models/<id>.aislm`, the files the Android app bundles. **Holds every setting a checkpoint does not store** (input columns, masked columns, conv padding, pooling, which inputs a model needs, its name in the app). |
| `make_model_golden.py` | Runs the checkpoints in **real PyTorch** and writes `../shared/golden/sign_model/`. The Kotlin test `SignModelTest` must reproduce these numbers. Needs `torch` + `numpy`. |
| `checkpoints/fe_2026-11-30/` | The five 7-class "FE" (spec v4) checkpoints. **Kept, no longer exported** (HANDOFF §17, §21). |
| `checkpoints/fe_2026-12-02/` | The ten **9-class** FE checkpoints (B, E, F, **I, J**, L, R, U, i-love-you) from Andrei's Drive zip of 2026-12-02: `aug60` set (augmentation ×4, 60 epochs) = app order 1–5, `raw` set (no augmentation, 100 epochs) = order 6–10. Shipped in `app-2026-12-02`; no longer exported since 2026-12-02b. HANDOFF §21. |
| `checkpoints/fe_2026-12-02b_12signs/` | The ten **12-sign** FE checkpoints (B, E, F, I, J, L, R, **Sorry, Thank-you**, U, i-love-you, **Ñ**) from Andrei's Drive zip `THESIS_MODELS_FE_12signs` of 2026-12-02: same names, features, window and arch as the 9-class set, scaler refitted. **Only the `aug60` five are exported (app order 1-5); these are what the app ships.** `raw` stays on disk. HANDOFF §22. |
| `pth_reader_np.py` | Like `pth_reader.py`, also accepts the plain numpy arrays the FE checkpoints store. |
| `fe_v4.py` | Spec v4 feature maths (102 columns), copied from Andrei's notebook = Kotlin `FeatureV4.kt`. |
| `make_model_golden_v4.py` | PyTorch reference for every `FE_MODELS` entry → `../shared/golden/sign_model_v4/` (`SignModelV4Test`). Needs torch + numpy + pandas. |
| `eval_conditions.py` | **Offline I-vs-J / robustness evaluation** (2026-12-02): runs every FE model on the held-out takes of a `data_norm` folder (the notebook's own split, checked by refitting the scaler) under as recorded / vision zeroed / glove zeroed / no wrist position / frozen window; writes confusion matrices + `report.md`. Needs torch + numpy + pandas + scikit-learn **and Andrei's dataset** (not on JP's PC yet). |
| `forensics/` | The three scripts that worked out the input layout from the weights (no training code was available). |

## Model input (inferred from the weights, not from training code)

One sample = one normalized take = **120 steps × 79 columns**, exactly a `_norm.csv`
(`aisl_norm.py` / `Normalizer.kt`, spec v3), all columns in file order, no scaling:

`t, g_valid, g_x0 … g_z20, g_px, g_py, glove_valid, flex1 … flex5, acc_x, acc_y, acc_z, gyro_x, gyro_y, gyro_z`

Network: Conv1d(79→32, k=3, padding 1) → BatchNorm → ReLU → BiLSTM(32→32) → output at the
**last time step** → BatchNorm → Linear(64→7).
Unimodal models = same network with columns zeroed: vision zeroes columns 63–78,
glove zeroes columns 0–62.

## Adding or replacing a model

1. Put `<id>.pth` in `checkpoints/` (same layers: `conv1d, bn1, bilstm, bn2, fc`).
2. Add / edit its entry in `MODELS` in `export_models.py` (title, `camera` / `glove` =
   `required | optional | off`, `zero_cols`).
3. `python models/export_models.py` (numpy only).
4. `<python with torch> models/make_model_golden.py`
   (once: `python -m venv .venv-torch`, then
   `.venv-torch\Scripts\pip install torch numpy --index-url https://download.pytorch.org/whl/cpu --extra-index-url https://pypi.org/simple`).
5. In `android/`: Gradle `:core:test :app:testDebugUnitTest :app:assembleDebug`. The app
   lists every `.aislm` by itself; no app code changes.

If the training code shows a different padding / pooling / mask than the ones inferred here,
change it in `export_models.py` (`COMMON`, `MODELS`) and repeat steps 3–5. A different
*pooling* also needs a new branch in `SignModel.kt` and `make_model_golden.py` (both refuse
unknown values instead of guessing).

## FE (spec v4) models, current set (2026-12-02b, 12 signs)

`FE_MODELS` in `export_models.py` reads everything from the checkpoint (features, scaler, window,
arch, classes); only the app texts and camera/glove needs are written there. Today's set is
`FE_CKPT_DIR = checkpoints/fe_2026-12-02b_12signs`, **aug60 only**: `multimodal_fe_aug60_moddrop`,
`dualbranch_fe_aug60_moddrop`, `multimodal_fe_aug60_no_drop`, `unimodal_vision_fe_aug60`,
`unimodal_glove_fe_aug60` (the `raw` five are in the folder; add `_fe_set("raw", 6, ...)` back to
export them). Compare mode uses the three fused/vision/glove ones (`InferenceActivity.CMP_*`).

Classes (12): `B, E, F, I, J, L, R, Sorry, Thank-you, U, i-love-you, Ñ` (Ñ = U+00D1, stored as
UTF-8 in the `.aislm` header). The checkpoints already call I and J so (JP, 2026-12-02: "i is SO9,
j is SO8"); the header line `class_note=` records JP's names and the enye. Other header keys:
`val_acc_best`, `aug_factor`. Gloss: `Thank-you` = "THANK YOU"; I, J, Ñ have no word
(`SignGloss.NO_WORD`); `Sorry` has none because the T5 does not know SORRY (`SignGloss.NOT_IN_T5`).
Previous set: 9 classes in `checkpoints/fe_2026-12-02` (HANDOFF §21).

Steps after a new FE zip: copy the `.pth` files to a new dated `checkpoints/fe_<date>/`, point
`FE_CKPT_DIR` at it (and the ids in `FE_MODELS`, `SignModelV4Test.ids`, `InferenceActivity.CMP_*`
and the app tests if the names change), delete the old `.aislm` files from `../shared/models/`
(the app bundles whatever is there), then:
1. `python models/export_models.py`
2. `<torch venv python> models/make_model_golden_v4.py` (delete old `*_logits.f32` first)
3. Gradle `:core:test :app:testDebugUnitTest :app:assembleDebug`
4. With the dataset: `<torch venv python> models/eval_conditions.py <data_norm folder>`
   (`pip install scikit-learn` too).
