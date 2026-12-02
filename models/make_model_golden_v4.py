"""Reference outputs for the spec v4 ("FE") models, from REAL PyTorch and the notebook's own maths.

    <python with torch + numpy + pandas> models/make_model_golden_v4.py

For every case (a 120 x 79 spec v3 take) it runs models/fe_v4.py (copied from the training
notebook) and each checkpoint in models/checkpoints/fe_2026-11-30/ and writes
shared/golden/sign_model_v4/:
    shape.txt             "cases 120 79 102 conditions windows classes"
    cases.txt             "<index> <name>"
    inputs_v3.f64         float64 LE [cases][120][79]      spec v3 rows (Normalizer.FEATURE_COLUMNS)
    fe_unscaled.f32       float32 LE [cases][120][102]     engineer_glove_features
    fe_scaled.f32         float32 LE [cases][120][102]     + apply_valid_scaler
    <id>_logits.f32       float32 LE [cases][3][13][7]     eval-mode logits per condition and window
    summary.csv           top class / probability per model, case, condition (mean over windows)
Conditions: 0 = as they are, 1 = vision group (cols 0-62) zeroed, 2 = glove group (63-101)
zeroed: the notebook's predict_condition(). Window w = rows 5*w .. 5*w+59 (notebook WINDOW_SIZE 60,
STRIDE 5). The unimodal models also get their training mask (UnimodalDataset).
Kotlin: android/core SignModelV4Test must reproduce these (FeatureV4, SignModel, SignDecision).

The state dicts are read with models/pth_reader_np.py (no pickle code is run) and loaded with
strict=True into the notebook's two module classes.
"""
import os
import sys

import numpy as np
import pandas as pd
import torch
import torch.nn as nn

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
from export_models import FE_MODELS, FEATURE_COLUMNS, load_fe_checkpoint, read_aislm, zero_cols  # noqa: E402
from fe_v4 import engineer_glove_features, apply_valid_scaler  # noqa: E402

ROOT = os.path.join(HERE, "..")
OUT = os.path.join(ROOT, "shared", "golden", "sign_model_v4")
T, C3 = 120, 79
CONDITIONS = ["as_is", "vision_zeroed", "glove_zeroed"]


class CNNBiLSTM(nn.Module):                      # notebook Cell 6, unchanged
    def __init__(self, in_channels, num_classes, dropout=0.2):
        super().__init__()
        self.conv1d = nn.Conv1d(in_channels=in_channels, out_channels=32, kernel_size=3, padding=0)
        self.bn1 = nn.BatchNorm1d(32)
        self.relu = nn.ReLU()
        self.dropout1 = nn.Dropout(dropout)
        self.bilstm = nn.LSTM(input_size=32, hidden_size=32, num_layers=1, batch_first=True, bidirectional=True)
        self.bn2 = nn.BatchNorm1d(64)
        self.dropout2 = nn.Dropout(dropout)
        self.fc = nn.Linear(64, num_classes)

    def forward(self, x):
        x = x.transpose(1, 2)
        x = self.dropout1(self.relu(self.bn1(self.conv1d(x))))
        x = x.transpose(1, 2)
        out, _ = self.bilstm(x)
        out = out[:, -1, :]
        out = self.dropout2(self.bn2(out))
        return self.fc(out)


class DualBranchCNNBiLSTM(nn.Module):            # notebook Cell 6, unchanged
    def __init__(self, vision_idx, glove_idx, num_classes, dropout=0.2):
        super().__init__()
        self.register_buffer("vision_idx", torch.tensor(vision_idx, dtype=torch.long))
        self.register_buffer("glove_idx", torch.tensor(glove_idx, dtype=torch.long))
        self.v_conv = nn.Conv1d(len(vision_idx), 32, kernel_size=3, padding=0)
        self.v_bn = nn.BatchNorm1d(32)
        self.g_conv = nn.Conv1d(len(glove_idx), 32, kernel_size=3, padding=0)
        self.g_bn = nn.BatchNorm1d(32)
        self.relu = nn.ReLU()
        self.dropout1 = nn.Dropout(dropout)
        self.bilstm = nn.LSTM(input_size=64, hidden_size=32, num_layers=1, batch_first=True, bidirectional=True)
        self.bn2 = nn.BatchNorm1d(64)
        self.dropout2 = nn.Dropout(dropout)
        self.fc = nn.Linear(64, num_classes)

    def forward(self, x):
        xv = x[:, :, self.vision_idx].transpose(1, 2)
        xg = x[:, :, self.glove_idx].transpose(1, 2)
        fv = self.relu(self.v_bn(self.v_conv(xv)))
        fg = self.relu(self.g_bn(self.g_conv(xg)))
        fused = self.dropout1(torch.cat([fv, fg], dim=1)).transpose(1, 2)
        out, _ = self.bilstm(fused)
        out = out[:, -1, :]
        out = self.dropout2(self.bn2(out))
        return self.fc(out)


def _zero_invalid(a):
    """What Normalizer writes on an invalid step: the group's values are 0 (flag 0)."""
    cols = FEATURE_COLUMNS
    gv, glv = cols.index("g_valid"), cols.index("glove_valid")
    vis = [i for i, c in enumerate(cols) if c.startswith("g_") and c != "g_valid"]
    glo = [i for i, c in enumerate(cols) if c.startswith(("flex", "acc_", "gyro_"))]
    a[np.ix_(a[:, gv] < 0.5, vis)] = 0.0
    a[np.ix_(a[:, glv] < 0.5, glo)] = 0.0
    return a


def cases():
    cols = FEATURE_COLUMNS
    gv, glv = cols.index("g_valid"), cols.index("glove_valid")
    df = pd.read_csv(os.path.join(HERE, "samples", "S01_i-love-you_rep01_norm.csv"))
    assert list(df.columns) == cols and df.shape == (T, C3)
    real = df.to_numpy(dtype=np.float64)
    out = [("phone_take_i-love-you_as_recorded", real.copy())]

    # same take with every invalid step filled from its nearest valid neighbour: fully valid
    full = real.copy()
    for flag, sel in ((gv, [i for i, c in enumerate(cols) if c.startswith("g_")]),
                      (glv, [i for i, c in enumerate(cols) if c.startswith(("glove_valid", "flex", "acc_", "gyro_"))])):
        ok = np.where(real[:, flag] > 0.5)[0]
        for t in range(T):
            if real[t, flag] < 0.5:
                full[t, sel] = real[ok[np.argmin(np.abs(ok - t))], sel]
    out.append(("same_take_holes_filled_fully_valid", full))

    # fully valid take with a camera hole (steps 40-69) and a glove hole (55-84)
    holes = full.copy()
    holes[40:70, gv] = 0.0
    holes[55:85, glv] = 0.0
    out.append(("fully_valid_take_with_camera_hole_40_69_and_glove_hole_55_84", _zero_invalid(holes)))

    # random values, random flags (maths check far from the training data)
    rng = np.random.default_rng(20261201)
    rnd = rng.normal(0.0, 1.0, (T, C3))
    rnd[:, 0] = np.arange(T) / 30.0
    rnd[:, gv] = (rng.random(T) > 0.3).astype(np.float64)
    rnd[:, glv] = (rng.random(T) > 0.3).astype(np.float64)
    for c in ("g_x0", "g_y0", "g_z0"):
        rnd[:, cols.index(c)] = 0.0
    out.append(("random_values_random_valid_flags", _zero_invalid(rnd)))
    return out


def main():
    os.makedirs(OUT, exist_ok=True)
    cs = cases()
    x3 = np.stack([c[1] for c in cs])
    x3.astype("<f8").tofile(os.path.join(OUT, "inputs_v3.f64"))
    with open(os.path.join(OUT, "cases.txt"), "w", newline="\n") as f:
        f.write("".join(f"{i} {name}\n" for i, (name, _) in enumerate(cs)))

    first = load_fe_checkpoint(FE_MODELS[0]["id"])
    cols = list(first["feature_cols"])
    vis_idx = [int(i) for i in first["vision_group_idx"]]
    glv_idx = [int(i) for i in first["glove_group_idx"]]
    g_valid_idx, glove_valid_idx = cols.index("g_valid"), cols.index("glove_valid")
    vis_feat = [i for i in vis_idx if i != g_valid_idx]
    glv_feat = [i for i in glv_idx if i != glove_valid_idx]
    mean, std = np.asarray(first["scaler_mean"]), np.asarray(first["scaler_std"])
    window, stride = int(first["window_size"]), int(first["stride"])
    starts = list(range(0, T - window + 1, stride))

    fe_raw, fe_scaled = [], []
    for name, a in cs:
        fe_df, vcols, gcols = engineer_glove_features(pd.DataFrame(a, columns=FEATURE_COLUMNS))
        assert list(fe_df.columns) == cols, name
        raw = fe_df.to_numpy(dtype=np.float32)
        assert np.isfinite(raw).all(), name
        fe_raw.append(raw)
        fe_scaled.append(apply_valid_scaler(raw, mean, std, g_valid_idx, glove_valid_idx, vis_feat, glv_feat))
    fe_raw, fe_scaled = np.stack(fe_raw), np.stack(fe_scaled)
    fe_raw.astype("<f4").tofile(os.path.join(OUT, "fe_unscaled.f32"))
    fe_scaled.astype("<f4").tofile(os.path.join(OUT, "fe_scaled.f32"))

    n_classes = None
    summary = ["model,case,condition,top,mean_prob_top,windows_agreeing_with_top\n"]
    for m in FE_MODELS:
        ck = load_fe_checkpoint(m["id"])
        assert np.array_equal(np.asarray(ck["scaler_mean"]), mean) and np.array_equal(np.asarray(ck["scaler_std"]), std), m["id"]
        assert list(ck["feature_cols"]) == cols and int(ck["window_size"]) == window and int(ck["stride"]) == stride
        header, tensors = read_aislm(os.path.join(ROOT, "shared", "models", m["id"] + ".aislm"))
        classes = [c for c, _ in sorted(ck["class_to_idx"].items(), key=lambda kv: kv[1])]
        assert classes == header["classes"].split("|") and int(header["conv_padding"]) == int(ck["conv_padding"]) == 0
        n_classes = len(classes)
        sd = {k: torch.from_numpy(np.array(v)) for k, v in ck["model_state_dict"].items()}
        for name, t in tensors.items():   # exported file == checkpoint
            if not name.startswith("scaler_"):
                assert np.array_equal(t, sd[name].numpy()), (m["id"], name)
        if ck["arch"] == "dual_branch_cnn_bilstm":
            net = DualBranchCNNBiLSTM(vis_idx, glv_idx, n_classes)
        else:
            net = CNNBiLSTM(len(cols), n_classes)
        net.load_state_dict(sd, strict=True)
        net.eval()
        own_mask = zero_cols(header["zero_cols"])   # UnimodalDataset: everything outside the active group is 0

        logits = np.zeros((len(cs), len(CONDITIONS), len(starts), n_classes), dtype=np.float32)
        for ci in range(len(cs)):
            for qi, zero in enumerate((None, vis_idx, glv_idx)):
                x = fe_scaled[ci].copy()
                if zero is not None:
                    x[:, zero] = 0.0            # notebook predict_condition()
                if own_mask:
                    x[:, own_mask] = 0.0
                batch = torch.from_numpy(np.stack([x[s:s + window] for s in starts]))
                with torch.inference_mode():
                    lg = net(batch)
                logits[ci, qi] = lg.numpy()
                p = torch.softmax(lg.double(), dim=1).mean(dim=0)
                top = int(torch.argmax(p))
                agree = int((lg.argmax(dim=1) == top).sum())
                summary.append(f"{m['id']},{cs[ci][0]},{CONDITIONS[qi]},{classes[top]},{float(p[top]):.4f},{agree}/{len(starts)}\n")
        logits.astype("<f4").tofile(os.path.join(OUT, m["id"] + "_logits.f32"))
        print(m["id"], "torch", torch.__version__, "ok")

    with open(os.path.join(OUT, "shape.txt"), "w", newline="\n") as f:
        f.write(f"{len(cs)} {T} {C3} {len(cols)} {len(CONDITIONS)} {len(starts)} {n_classes}\n")
    with open(os.path.join(OUT, "summary.csv"), "w", newline="\n", encoding="utf-8") as f:   # "Ñ" class
        f.writelines(summary)
    print("".join(summary))


if __name__ == "__main__":
    main()
