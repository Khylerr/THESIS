"""PyTorch checkpoints (models/checkpoints/*.pth) -> shared/models/*.aislm for the Android app.

No torch needed (pth_reader.py reads the checkpoint safely); numpy only:
    python models/export_models.py

.aislm layout (little-endian), read by android/core SignModel.parse and by read_aislm() below:
    7 bytes   magic  b"AISLM1\\n"
    int32     N = header length in bytes
    N bytes   UTF-8 header, one "key=value" per line
    float32   every tensor listed in the header's "tensors=" line, in that order, C order

What is NOT in the checkpoints (input layout, masks, padding, pooling) is written into the
header from MODELS / COMMON below. Those values were inferred from the weights, see HANDOFF.md
section 14.2. If the training code turns out to differ, change them HERE, re-run this script and
make_model_golden.py, then run the Kotlin tests. The app has no copy of these settings.
"""
import hashlib
import os
import struct
import sys

import numpy as np

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
from pth_reader import load  # noqa: E402

CKPT_DIR = os.path.join(HERE, "checkpoints")
OUT_DIR = os.path.join(HERE, "..", "shared", "models")
MAGIC = b"AISLM1\n"

# The 79 columns of a normalized take (aisl_norm.py FEATURE_COLUMNS / Normalizer.kt, spec v3).
FEATURE_COLUMNS = (
    ["t", "g_valid"]
    + [f"g_{a}{i}" for i in range(21) for a in "xyz"]
    + ["g_px", "g_py", "glove_valid"]
    + [f"flex{i}" for i in range(1, 6)]
    + ["acc_x", "acc_y", "acc_z", "gyro_x", "gyro_y", "gyro_z"]
)
assert len(FEATURE_COLUMNS) == 79

# Same for every model (inferred, HANDOFF 14.2).
COMMON = {
    "format": "1",
    "feature_spec_version": "3",   # must equal Normalizer.SPEC_VERSION in the app
    "in_features": "79",
    "seq_len": "120",              # 30 Hz x 4 s
    "hz": "30",
    "conv_kernel": "3",
    "conv_padding": "1",           # inferred (weakest evidence)
    "pooling": "last_step",        # lstm_out[:, -1, :], inferred
    "bn_eps": "1e-05",             # PyTorch default
}

# zero_cols = columns set to 0 before the network, exactly as in training (first-last, inclusive).
# camera / glove: required | optional | off.
MODELS = [
    {
        "id": "multimodal_raw", "order": "11",
        "title": "Old multimodal (Nov 16)",
        "subtitle": "Camera + glove",
        "note": "Trained on the recorded takes as they are.",
        "modality": "multimodal", "camera": "required", "glove": "required", "zero_cols": "",
    },
    {
        "id": "multimodal_augmented_60reps", "order": "12",
        "title": "Old multimodal, augmented (Nov 16)",
        "subtitle": "Camera + glove",
        "note": "Same inputs, trained on augmented data (60 reps).",
        "modality": "multimodal", "camera": "required", "glove": "required", "zero_cols": "",
    },
    {
        "id": "unimodal_vision_raw", "order": "13",
        "title": "Old vision only (Nov 16)",
        "subtitle": "Camera only, no glove",
        "note": "Glove columns are switched off.",
        "modality": "vision", "camera": "required", "glove": "off", "zero_cols": "63-78",
    },
    {
        "id": "unimodal_glove_raw", "order": "14",
        "title": "Old glove only (Nov 16)",
        "subtitle": "Glove only, no camera",
        "note": "Camera columns are switched off.",
        # camera=optional: columns 63-66 (g_y20, g_z20, g_px, g_py) come from the camera and were
        # NOT zeroed in training (mask boundary off by 4, HANDOFF 14.2). With the camera off they are 0.
        "modality": "glove", "camera": "optional", "glove": "required", "zero_cols": "0-62",
    },
]

TENSORS = [
    ("conv1d.weight", (32, 79, 3)), ("conv1d.bias", (32,)),
    ("bn1.weight", (32,)), ("bn1.bias", (32,)), ("bn1.running_mean", (32,)), ("bn1.running_var", (32,)),
    ("bilstm.weight_ih_l0", (128, 32)), ("bilstm.weight_hh_l0", (128, 32)),
    ("bilstm.bias_ih_l0", (128,)), ("bilstm.bias_hh_l0", (128,)),
    ("bilstm.weight_ih_l0_reverse", (128, 32)), ("bilstm.weight_hh_l0_reverse", (128, 32)),
    ("bilstm.bias_ih_l0_reverse", (128,)), ("bilstm.bias_hh_l0_reverse", (128,)),
    ("bn2.weight", (64,)), ("bn2.bias", (64,)), ("bn2.running_mean", (64,)), ("bn2.running_var", (64,)),
    ("fc.weight", (7, 64)), ("fc.bias", (7,)),
]
EXPECTED_KEYS = [n for n, _ in TENSORS] + ["bn1.num_batches_tracked", "bn2.num_batches_tracked"]


def sha256(path):
    with open(path, "rb") as f:
        return hashlib.sha256(f.read()).hexdigest()


def export(m):
    src = os.path.join(CKPT_DIR, m["id"] + ".pth")
    ck = load(src)
    sd = ck["model_state_dict"]
    if sorted(sd.keys()) != sorted(EXPECTED_KEYS):
        raise SystemExit(f"{m['id']}: unexpected layers {sorted(set(sd) ^ set(EXPECTED_KEYS))}")
    classes = [c for c, _ in sorted(ck["class_to_idx"].items(), key=lambda kv: kv[1])]
    if sorted(ck["class_to_idx"].values()) != list(range(len(classes))):
        raise SystemExit(f"{m['id']}: class indices are not 0..n-1")
    if any("|" in c or "\n" in c or "=" in c for c in classes):
        raise SystemExit(f"{m['id']}: class name with a reserved character")

    header = dict(COMMON)
    header.update(m)
    header["classes"] = "|".join(classes)
    header["conv_channels"] = "32"
    header["lstm_hidden"] = "32"
    header["source_file"] = os.path.basename(src)
    header["source_sha256"] = sha256(src)
    hist = ck["history"]
    header["epochs"] = str(len(hist["val_acc"]))
    header["val_acc_last"] = repr(float(hist["val_acc"][-1]))
    header["tensors"] = ",".join(f"{n}:{'x'.join(str(d) for d in shape)}" for n, shape in TENSORS)

    blobs = []
    for name, shape in TENSORS:
        a = np.asarray(sd[name])
        if a.shape != shape or a.dtype != np.float32:
            raise SystemExit(f"{m['id']}: {name} is {a.shape} {a.dtype}, expected {shape} float32")
        if not np.isfinite(a).all():
            raise SystemExit(f"{m['id']}: {name} has NaN/inf")
        blobs.append(np.ascontiguousarray(a, dtype="<f4").tobytes())

    text = "".join(f"{k}={v}\n" for k, v in header.items()).encode("utf-8")
    out = os.path.join(OUT_DIR, m["id"] + ".aislm")
    with open(out, "wb") as f:
        f.write(MAGIC)
        f.write(struct.pack("<i", len(text)))
        f.write(text)
        for b in blobs:
            f.write(b)
    print(f"{os.path.basename(out)}: {os.path.getsize(out)} bytes, classes {classes}, "
          f"zero_cols '{m['zero_cols']}', sha256 {sha256(out)[:12]}")
    return out


def read_aislm(path):
    """-> (header dict, {tensor name: float32 array}). Mirror of SignModel.parse (Kotlin)."""
    with open(path, "rb") as f:
        data = f.read()
    assert data[:len(MAGIC)] == MAGIC, "not an AISLM1 file"
    (n,) = struct.unpack_from("<i", data, len(MAGIC))
    pos = len(MAGIC) + 4
    header = dict(line.split("=", 1) for line in data[pos:pos + n].decode("utf-8").splitlines() if line)
    pos += n
    tensors = {}
    for item in header["tensors"].split(","):
        name, dims = item.split(":")
        shape = tuple(int(d) for d in dims.split("x"))
        count = int(np.prod(shape))
        tensors[name] = np.frombuffer(data, dtype="<f4", count=count, offset=pos).reshape(shape)
        pos += 4 * count
    assert pos == len(data), "trailing bytes"
    return header, tensors


def zero_cols(spec):
    """'63-78' / '0-62,70-71' / '' -> sorted list of column indices."""
    cols = []
    for part in filter(None, spec.split(",")):
        a, b = part.split("-")
        cols += range(int(a), int(b) + 1)
    return sorted(cols)


# ---------------------------------------------------------------------------------------------
# "FE" models (Andrei, 2026-11-30, notebook models/notebooks/PRO2_THESIS_GloveFE_ModalityDropout_v2.ipynb)
# Spec v4: 102 engineered + scaled features, 60-step windows. Unlike the old four, these
# checkpoints store their own settings (feature_cols, group indices, scaler, window, padding,
# arch), so everything below except the app texts and camera/glove needs is READ from the file.
# Feature maths: models/fe_v4.py (reference) = android/core FeatureV4.kt.
# ---------------------------------------------------------------------------------------------
# 2026-12-02: the 9-class set (B, E, F, I, J, L, R, U, i-love-you) from Andrei's Drive zip
# THESIS_MODELS_FE-20261202T041959Z. I and J are the same handshape (pinky up); J adds a traced
# movement (JP 2026-12-02: "we're adding i and j so we can show that we need the imu"). The class
# strings in the checkpoints are already "I" and "J" (JP called them SO9 / SO8), so no renaming.
# Two training variants, both exported: "aug60" (augmentation x4, 60 epochs) = the app's default
# five, and "raw" (no augmentation, 100 epochs). The 7-class set of 2026-11-30 stays in
# checkpoints/fe_2026-11-30/ but is no longer exported (the 9-class set covers its 7 signs).
# 2026-12-02b: the 12-sign set (the 9 above + "Sorry", "Thank-you" and the letter "Ñ", U+00D1)
# from Andrei's Drive zip THESIS_MODELS_FE_12signs-20261202T081747Z (JP: "here are the latest
# models"). Same features / window / arch; scaler refitted. The zip again has aug60 and raw; their
# validation histories do not differ meaningfully, so only "aug60" is exported (short picker);
# the raw checkpoints stay in the folder. The 9-class set stays in checkpoints/fe_2026-12-02/.
FE_CKPT_DIR = os.path.join(CKPT_DIR, "fe_2026-12-02b_12signs")
FE_TAKE_LEN = 120          # steps of the 4 s take the features are computed over (30 Hz x 4 s)


def _fe_set(tag, first_order, suffix, note_extra):
    """The five models of one training variant (tag 'aug60' or 'raw')."""
    o = first_order
    return [
        {
            "id": f"multimodal_fe_{tag}_moddrop", "order": str(o),
            "title": "Fused (robust)" + suffix,
            "subtitle": "Camera + glove, keeps working with one",
            "note": "Trained with modality dropout: 60 % both, 30 % camera removed, 10 % glove removed. " + note_extra,
            "modality": "multimodal", "camera": "optional", "glove": "optional", "zero_cols": "",
        },
        {
            "id": f"dualbranch_fe_{tag}_moddrop", "order": str(o + 1),
            "title": "Fused, dual branch (robust)" + suffix,
            "subtitle": "Camera + glove, keeps working with one",
            "note": "Separate camera and glove encoders, same modality-dropout training. " + note_extra,
            "modality": "multimodal", "camera": "optional", "glove": "optional", "zero_cols": "",
        },
        {
            "id": f"multimodal_fe_{tag}_no_drop", "order": str(o + 2),
            "title": "Fused (no dropout training)" + suffix,
            "subtitle": "Camera + glove, needs both",
            "note": "Same inputs, never trained with a sensor missing. " + note_extra,
            "modality": "multimodal", "camera": "required", "glove": "required", "zero_cols": "",
        },
        {
            "id": f"unimodal_vision_fe_{tag}", "order": str(o + 3),
            "title": "Vision only" + suffix,
            "subtitle": "Camera only, no glove",
            "note": "Glove columns are switched off. " + note_extra,
            "modality": "vision", "camera": "required", "glove": "off", "zero_cols": "glove",
        },
        {
            "id": f"unimodal_glove_fe_{tag}", "order": str(o + 4),
            "title": "Glove only" + suffix,
            "subtitle": "Glove only, no camera",
            "note": "Camera columns are switched off. " + note_extra,
            "modality": "glove", "camera": "off", "glove": "required", "zero_cols": "vision",
        },
    ]


# camera/glove "optional" on a fused model = trained with modality dropout: the app may zero a
# lost sensor's whole group (features + valid flag), exactly as training did. At least one is needed.
FE_MODELS = _fe_set("aug60", 1, "", "Training data augmented x4, 60 epochs.")
# The 9-class release (app-2026-12-02) also exported _fe_set("raw", 6, " · no augmentation",
# "No training augmentation, 100 epochs."); dropped from the 12-sign app list (see above).


def _bn(name):
    return [(f"{name}.weight", (32,)), (f"{name}.bias", (32,)),
            (f"{name}.running_mean", (32,)), (f"{name}.running_var", (32,))]


def _lstm(n_in):
    return [
        ("bilstm.weight_ih_l0", (128, n_in)), ("bilstm.weight_hh_l0", (128, 32)),
        ("bilstm.bias_ih_l0", (128,)), ("bilstm.bias_hh_l0", (128,)),
        ("bilstm.weight_ih_l0_reverse", (128, n_in)), ("bilstm.weight_hh_l0_reverse", (128, 32)),
        ("bilstm.bias_ih_l0_reverse", (128,)), ("bilstm.bias_hh_l0_reverse", (128,)),
        ("bn2.weight", (64,)), ("bn2.bias", (64,)), ("bn2.running_mean", (64,)), ("bn2.running_var", (64,)),
    ]


def fe_tensors(arch, n_in, n_vision, n_glove, n_classes):
    """Model tensors in file order (after scaler_mean, scaler_std)."""
    if arch == "cnn_bilstm":
        head = [("conv1d.weight", (32, n_in, 3)), ("conv1d.bias", (32,))] + _bn("bn1") + _lstm(32)
    elif arch == "dual_branch_cnn_bilstm":
        head = ([("v_conv.weight", (32, n_vision, 3)), ("v_conv.bias", (32,))] + _bn("v_bn")
                + [("g_conv.weight", (32, n_glove, 3)), ("g_conv.bias", (32,))] + _bn("g_bn") + _lstm(64))
    else:
        raise SystemExit(f"unknown arch '{arch}'")
    return head + [("fc.weight", (n_classes, 64)), ("fc.bias", (n_classes,))]


def _range(idx):
    """[63, 64, ... 101] -> '63-101' (must be one contiguous run)."""
    idx = [int(i) for i in idx]
    if idx != list(range(idx[0], idx[-1] + 1)):
        raise SystemExit(f"column group is not contiguous: {idx}")
    return f"{idx[0]}-{idx[-1]}"


def fe_expected_columns():
    """The 102 names fe_v4.engineer_glove_features produces, without needing pandas."""
    vision = [c for c in FEATURE_COLUMNS if c.startswith("g_") and c not in ("g_valid", "g_x0", "g_y0", "g_z0")]
    glove_raw = [f"flex{i}" for i in range(1, 6)] + ["acc_x", "acc_y", "acc_z", "gyro_x", "gyro_y", "gyro_z"]
    eng = ["flex_d21", "flex_d32", "flex_d43", "flex_d54", "flex_d13", "flex_d14", "flex_d15",
           "flex_mean", "flex_std", "flex_range", "dflex1", "dflex2", "dflex3", "dflex4", "dflex5",
           "acc_mag", "gyro_mag", "acc_sma", "gyro_sma", "acc_ux", "acc_uy", "acc_uz",
           "theta_x", "theta_y", "theta_z", "jerk_mag", "ang_acc_mag"]
    return ["g_valid"] + vision + ["glove_valid"] + glove_raw + eng


def load_fe_checkpoint(model_id):
    from pth_reader_np import load as load_np
    return load_np(os.path.join(FE_CKPT_DIR, model_id + ".pth"))


def export_fe(m):
    src = os.path.join(FE_CKPT_DIR, m["id"] + ".pth")
    ck = load_fe_checkpoint(m["id"])
    sd = ck["model_state_dict"]
    cols = list(ck["feature_cols"])
    if cols != fe_expected_columns():
        raise SystemExit(f"{m['id']}: feature_cols differ from models/fe_v4.py")
    n_in = int(ck["in_channels"])
    vis, glv = _range(ck["vision_group_idx"]), _range(ck["glove_group_idx"])
    n_vis, n_glv = len(ck["vision_group_idx"]), len(ck["glove_group_idx"])
    if n_in != len(cols) or n_vis + n_glv != n_in or cols[0] != "g_valid" or cols[n_vis] != "glove_valid":
        raise SystemExit(f"{m['id']}: unexpected column layout")
    if int(ck["spec_version"]) != 4 or ck["pooling"] != "last_step" or int(ck["stride"]) < 1:
        raise SystemExit(f"{m['id']}: unexpected spec/pooling/stride")
    classes = [c for c, _ in sorted(ck["class_to_idx"].items(), key=lambda kv: kv[1])]
    if sorted(ck["class_to_idx"].values()) != list(range(len(classes))) or len(classes) != int(ck["num_classes"]):
        raise SystemExit(f"{m['id']}: class indices are not 0..n-1")
    if any("|" in c or "\n" in c or "=" in c for c in classes):
        raise SystemExit(f"{m['id']}: class name with a reserved character")
    arch = ck["arch"]
    model_tensors = fe_tensors(arch, n_in, n_vis, n_glv, len(classes))
    names = {n for n, _ in model_tensors}
    extra = {"bn1.num_batches_tracked", "bn2.num_batches_tracked", "v_bn.num_batches_tracked",
             "g_bn.num_batches_tracked", "vision_idx", "glove_idx"}
    if set(sd.keys()) - extra != names:
        raise SystemExit(f"{m['id']}: unexpected layers {sorted((set(sd) - extra) ^ names)}")
    if arch == "dual_branch_cnn_bilstm":   # the branch column lists inside the model = the group lists
        assert [int(i) for i in np.asarray(sd["vision_idx"])] == [int(i) for i in ck["vision_group_idx"]]
        assert [int(i) for i in np.asarray(sd["glove_idx"])] == [int(i) for i in ck["glove_group_idx"]]

    header = {
        "format": "1",
        "feature_pipeline": "v4_fe",
        "feature_spec_version": str(int(ck["spec_version"])),
        "arch": "dual_branch" if arch == "dual_branch_cnn_bilstm" else "cnn_bilstm",
        "in_features": str(n_in),
        "seq_len": str(int(ck["window_size"])),
        "window_stride": str(int(ck["stride"])),
        "take_len": str(FE_TAKE_LEN),
        "hz": "30",
        "conv_kernel": "3",
        "conv_padding": str(int(ck["conv_padding"])),
        "pooling": ck["pooling"],
        "bn_eps": "1e-05",
        "vision_cols": vis,
        "glove_cols": glv,
        "feature_cols": "|".join(cols),
    }
    header.update(m)
    header["zero_cols"] = {"": "", "glove": glv, "vision": vis}[m["zero_cols"]]
    header["classes"] = "|".join(classes)
    header["conv_channels"] = "32"
    header["lstm_hidden"] = "32"
    header["source_file"] = os.path.basename(src)
    header["source_sha256"] = sha256(src)
    hist = ck["history"]
    header["epochs"] = str(len(hist["val_acc"]))
    header["val_acc_last"] = repr(float(hist["val_acc"][-1]))
    header["val_acc_best"] = repr(float(max(hist["val_acc"])))
    if "aug_factor" in ck:
        header["aug_factor"] = str(int(ck["aug_factor"]))
    if "I" in classes and "J" in classes:   # traceability of JP's names (2026-12-02)
        header["class_note"] = ("I = JP's SO9, J = JP's SO8; class strings unchanged from the checkpoint"
                                + ("; Ñ = the letter enye (U+00D1)" if "Ñ" in classes else ""))
    all_tensors = [("scaler_mean", (n_in,)), ("scaler_std", (n_in,))] + model_tensors
    header["tensors"] = ",".join(f"{n}:{'x'.join(str(d) for d in shape)}" for n, shape in all_tensors)

    values = {"scaler_mean": np.asarray(ck["scaler_mean"]), "scaler_std": np.asarray(ck["scaler_std"])}
    values.update({n: np.asarray(sd[n]) for n, _ in model_tensors})
    if not (values["scaler_std"] > 0).all():
        raise SystemExit(f"{m['id']}: scaler_std has a value <= 0")
    blobs = []
    for name, shape in all_tensors:
        a = values[name]
        if a.shape != shape or a.dtype != np.float32:
            raise SystemExit(f"{m['id']}: {name} is {a.shape} {a.dtype}, expected {shape} float32")
        if not np.isfinite(a).all():
            raise SystemExit(f"{m['id']}: {name} has NaN/inf")
        blobs.append(np.ascontiguousarray(a, dtype="<f4").tobytes())

    text = "".join(f"{k}={v}\n" for k, v in header.items()).encode("utf-8")
    out = os.path.join(OUT_DIR, m["id"] + ".aislm")
    with open(out, "wb") as f:
        f.write(MAGIC)
        f.write(struct.pack("<i", len(text)))
        f.write(text)
        for b in blobs:
            f.write(b)
    hdr, ts = read_aislm(out)   # read back
    for name, _ in all_tensors:
        assert np.array_equal(ts[name], values[name]), name
    print(f"{os.path.basename(out)}: {os.path.getsize(out)} bytes, {header['arch']}, window {header['seq_len']}, "
          f"camera {m['camera']}, glove {m['glove']}, zero_cols '{header['zero_cols']}', sha256 {sha256(out)[:12]}")
    return out


if __name__ == "__main__":
    os.makedirs(OUT_DIR, exist_ok=True)
    for model in MODELS:
        path = export(model)
        hdr, ts = read_aislm(path)   # read back
        sd_ = load(os.path.join(CKPT_DIR, model["id"] + ".pth"))["model_state_dict"]
        for name_, _ in TENSORS:
            assert np.array_equal(ts[name_], np.asarray(sd_[name_])), name_
    with open(os.path.join(OUT_DIR, "feature_columns.txt"), "w", newline="\n") as f:
        f.write("\n".join(FEATURE_COLUMNS) + "\n")
    for model in FE_MODELS:
        export_fe(model)
    with open(os.path.join(OUT_DIR, "feature_columns_v4.txt"), "w", newline="\n") as f:
        f.write("\n".join(fe_expected_columns()) + "\n")
    print("ok: every tensor read back bit-equal")
