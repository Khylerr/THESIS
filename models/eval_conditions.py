"""Offline evaluation of the FE sign models per condition, built for the I-vs-J question (2026-12-02).

    <python with torch + numpy + pandas (+ scikit-learn)> models/eval_conditions.py <data_norm folder> [--out DIR] [--all]

Question (adviser, via JP 2026-12-01/02): is there a sign that vision alone gets wrong and the
glove / fused model gets right? I and J have the same handshape (pinky up); J adds a traced
movement. Expectation to TEST: vision-only confuses I and J, glove-only and fused separate them.

What it does, for every model in export_models.FE_MODELS (export_models.FE_CKPT_DIR; since 2026-12-02b
  the 12-sign set in checkpoints/fe_2026-12-02b_12signs/, which also has I and J):
  1. Takes = every *_norm.csv under the folder (recursive, sorted), class = 2nd "_" token of the
     file name, exactly like the training notebook (Cell 2).
  2. Held-out takes = the notebook's split (Cell 4: train_test_split(test_size=0.2,
     random_state=42, stratify=labels)) so the numbers are on takes the model never saw.
     CHECK: the scaler is refitted on the train part and must equal the checkpoint's scaler;
     if not, the split (or the folder) differs from Andrei's and the report says so loudly.
     --all evaluates every take instead (then training takes are included: optimistic).
  3. Windows: features (fe_v4) + checkpoint scaler, 60-step windows, stride 5 (13 per take).
     Per take the softmax is averaged over its windows (= the app's 4 s take mode).
  4. Conditions (applied after scaling, like the notebook's predict_condition):
       as_recorded     nothing changed
       vision_zeroed   columns 0-62 = 0 (camera lost)
       glove_zeroed    columns 63-101 = 0 (glove lost)
     and two DIAGNOSTICS for "does vision tell I from J through movement or through something else":
       no_position     g_px, g_py set to 0 (= the training mean after scaling): the wrist's
                       travel in the picture is gone, finger shape + orientation stay
       frozen_window   every window replaced by its own middle step repeated 60 times: no motion
                       or timing at all, one still pose per window
     The unimodal models always also get their training mask (other group zeroed).
  5. Writes <out>/summary.csv (accuracy per model x condition, per window and per take),
     <out>/confusion_<model>_<condition>.csv (per take, rows = true, cols = predicted) and
     <out>/report.md with the I/J 2x2 tables, which is the answer to the question.

Nothing here is evidence until it has been run on the real takes (the folder is Andrei's
THESIS_TEST.zip / data_norm, not on JP's PC as of 2026-12-02). Synthetic input is NOT evidence.
"""
import argparse
import glob
import os
import sys

import numpy as np
import pandas as pd
import torch

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
from export_models import FE_MODELS, load_fe_checkpoint  # noqa: E402
from fe_v4 import engineer_glove_features, apply_valid_scaler  # noqa: E402
from make_model_golden_v4 import CNNBiLSTM, DualBranchCNNBiLSTM  # noqa: E402

CONDITIONS = ["as_recorded", "vision_zeroed", "glove_zeroed", "no_position", "frozen_window"]
FOCUS = ("I", "J")


def takes(folder):
    files = sorted(glob.glob(os.path.join(folder, "**", "*_norm.csv"), recursive=True))
    if not files:
        raise SystemExit(f"no *_norm.csv under {folder}")
    return files, [os.path.basename(f).split("_")[1] for f in files]


def notebook_split(files, labels):
    from sklearn.model_selection import train_test_split   # same call as the notebook's Cell 4
    return train_test_split(files, test_size=0.2, random_state=42, stratify=labels)


def fit_valid_scaler(files, cols):
    """The notebook's fit_valid_scaler (Cell 4), to check that our split is Andrei's split."""
    gv, glv = cols.index("g_valid"), cols.index("glove_valid")
    vis = [i for i in range(cols.index("glove_valid")) if i != gv]
    glo = [i for i in range(glv + 1, len(cols))]
    st = np.concatenate([engineer_glove_features(pd.read_csv(p))[0].to_numpy(dtype=np.float32) for p in files])
    mean, std = np.zeros(len(cols), np.float32), np.ones(len(cols), np.float32)
    for mask, idx in ((st[:, gv] > 0.5, vis), (st[:, glv] > 0.5, glo)):
        if mask.any():
            v = st[mask][:, idx]
            mean[idx] = v.mean(axis=0)
            s = v.std(axis=0)
            std[idx] = np.where(s < 1e-6, 1.0, s)
    return mean, std


def build_net(ck):
    sd = {k: torch.from_numpy(np.array(v)) for k, v in ck["model_state_dict"].items()}
    n = int(ck["num_classes"])
    if ck["arch"] == "dual_branch_cnn_bilstm":
        net = DualBranchCNNBiLSTM([int(i) for i in ck["vision_group_idx"]], [int(i) for i in ck["glove_group_idx"]], n)
    else:
        net = CNNBiLSTM(int(ck["in_channels"]), n)
    net.load_state_dict(sd, strict=True)
    return net.eval()


def windows(seq, size, stride):
    if len(seq) < size:
        seq = np.pad(seq, ((0, size - len(seq)), (0, 0)), mode="edge")   # notebook: edge padding
    return np.stack([seq[s:s + size] for s in range(0, len(seq) - size + 1, stride)])


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("data", help="folder with the *_norm.csv takes (Andrei's data_norm)")
    ap.add_argument("--out", default=os.path.join(HERE, "eval_out"))
    ap.add_argument("--all", action="store_true", help="evaluate every take, not only the notebook's held-out 20 %%")
    a = ap.parse_args()
    os.makedirs(a.out, exist_ok=True)

    files, labels = takes(a.data)
    first = load_fe_checkpoint(FE_MODELS[0]["id"])
    cols = list(first["feature_cols"])
    classes = [c for c, _ in sorted(first["class_to_idx"].items(), key=lambda kv: kv[1])]
    unknown = sorted(set(labels) - set(classes))
    if unknown:
        raise SystemExit(f"take classes not in the models: {unknown} (models know {classes})")
    lines = [f"# Per-condition evaluation, {len(files)} takes in {a.data}\n\n",
             f"Classes in the folder: " + ", ".join(f"{c} {labels.count(c)}" for c in classes) + "\n\n"]

    if a.all:
        test_files = files
        lines.append("**--all: every take evaluated, including training takes (optimistic).**\n\n")
    else:
        train_files, test_files = notebook_split(files, labels)
        mean, std = fit_valid_scaler(train_files, cols)
        same = np.allclose(mean, first["scaler_mean"], atol=1e-5) and np.allclose(std, first["scaler_std"], atol=1e-5)
        worst = float(max(np.abs(mean - first["scaler_mean"]).max(), np.abs(std - first["scaler_std"]).max()))
        lines.append(f"Held-out takes: {len(test_files)} of {len(files)} (notebook split, seed 42). "
                     f"Scaler refitted on the train part {'EQUALS' if same else '**DIFFERS FROM**'} the checkpoint's "
                     f"(largest difference {worst:.2e}).\n\n")
        if not same:
            lines.append("**The split is not Andrei's: some 'held-out' takes may have been training takes. "
                         "Treat the numbers as optimistic.**\n\n")
    y = np.array([classes.index(os.path.basename(f).split("_")[1]) for f in test_files])

    vis_idx = [int(i) for i in first["vision_group_idx"]]
    glv_idx = [int(i) for i in first["glove_group_idx"]]
    pos_idx = [cols.index("g_px"), cols.index("g_py")]
    gvi, glvi = cols.index("g_valid"), cols.index("glove_valid")
    seqs = []
    for f in test_files:
        fe = engineer_glove_features(pd.read_csv(f))[0].to_numpy(dtype=np.float32)
        seqs.append(fe)

    summary = ["model,condition,take_acc,window_acc,takes,windows,I_as_I,I_as_J,J_as_J,J_as_I\n"]
    ij = [classes.index(c) for c in FOCUS]
    for m in FE_MODELS:
        ck = load_fe_checkpoint(m["id"])
        net = build_net(ck)
        size, stride = int(ck["window_size"]), int(ck["stride"])
        own = {"glove": glv_idx, "vision": vis_idx, "": []}[m["zero_cols"]]
        mean, std = np.asarray(ck["scaler_mean"]), np.asarray(ck["scaler_std"])
        lines.append(f"## {m['id']} ({m['title']})\n\n| condition | take acc | window acc | I->I | I->J | J->J | J->I |\n|---|---|---|---|---|---|---|\n")
        for cond in CONDITIONS:
            take_pred, win_ok, win_n = [], 0, 0
            for k, fe in enumerate(seqs):
                x = windows(apply_valid_scaler(fe, mean, std, gvi, glvi,
                                               [i for i in vis_idx if i != gvi], [i for i in glv_idx if i != glvi]), size, stride)
                if cond == "vision_zeroed":
                    x[:, :, vis_idx] = 0.0
                elif cond == "glove_zeroed":
                    x[:, :, glv_idx] = 0.0
                elif cond == "no_position":
                    x[:, :, pos_idx] = 0.0
                elif cond == "frozen_window":
                    x = np.repeat(x[:, size // 2:size // 2 + 1, :], size, axis=1)
                if own:
                    x[:, :, own] = 0.0
                with torch.inference_mode():
                    lg = net(torch.from_numpy(np.ascontiguousarray(x, dtype=np.float32)))
                p = torch.softmax(lg.double(), dim=1)
                win_ok += int((p.argmax(dim=1) == int(y[k])).sum())
                win_n += len(p)
                take_pred.append(int(p.mean(dim=0).argmax()))
            tp = np.array(take_pred)
            cm = np.zeros((len(classes), len(classes)), dtype=int)
            for t, q in zip(y, tp):
                cm[t, q] += 1
            pd.DataFrame(cm, index=classes, columns=classes).to_csv(os.path.join(a.out, f"confusion_{m['id']}_{cond}.csv"))
            i, j = ij
            take_acc = float((tp == y).mean())
            row = (cm[i, i], cm[i, j], cm[j, j], cm[j, i])
            summary.append(f"{m['id']},{cond},{take_acc:.4f},{win_ok / win_n:.4f},{len(y)},{win_n},{row[0]},{row[1]},{row[2]},{row[3]}\n")
            lines.append(f"| {cond} | {take_acc:.1%} | {win_ok / win_n:.1%} | {row[0]} | {row[1]} | {row[2]} | {row[3]} |\n")
        lines.append("\n")
        print(m["id"], "done")

    with open(os.path.join(a.out, "summary.csv"), "w", newline="\n") as f:
        f.writelines(summary)
    lines.append("I->J = I takes the model called J (per take, softmax averaged over the 13 windows).\n"
                 "Reading guide: the claim 'vision alone cannot tell I from J' holds only if Vision only "
                 "as_recorded has many I->J / J->I while Glove only and Fused do not. If Vision only "
                 "separates them as_recorded but fails under no_position or frozen_window, vision is using "
                 "the wrist's travel (g_px/g_py) or the motion over time: it CAN see J, just less directly "
                 "than the IMU.\n")
    with open(os.path.join(a.out, "report.md"), "w", newline="\n", encoding="utf-8") as f:
        f.writelines(lines)
    print("".join(lines))


if __name__ == "__main__":
    main()
