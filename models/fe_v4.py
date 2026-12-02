"""Spec v4 features = the REFERENCE for android/core FeatureV4.kt.

`engineer_glove_features` and `apply_valid_scaler` below are copied unchanged from Andrei's
training notebook models/notebooks/PRO2_THESIS_GloveFE_ModalityDropout_v2.ipynb (cells "Cell 3"
and "Cell 4"). Do not "improve" them here: the trained weights expect exactly this maths. If the
notebook changes, copy the new cells here, re-run make_model_golden.py and the Kotlin tests.

Input: one spec v3 normalized take (`_norm.csv`, 79 columns, 120 rows at 30 Hz).
Output: 102 columns = 63 vision (g_valid + 62) + 39 glove (glove_valid + 11 raw + 27 engineered).
Needs numpy + pandas.
"""
import numpy as np
import pandas as pd

FPS = 30.0
DROP_COLS = ["t", "g_x0", "g_y0", "g_z0"]
RAW_FLEX_COLS = ["flex1", "flex2", "flex3", "flex4", "flex5"]
RAW_ACC_COLS = ["acc_x", "acc_y", "acc_z"]
RAW_GYRO_COLS = ["gyro_x", "gyro_y", "gyro_z"]
RAW_GLOVE_COLS = RAW_FLEX_COLS + RAW_ACC_COLS + RAW_GYRO_COLS

ENGINEERED_GLOVE_COLS = [
    # Relational flex (+10)
    "flex_d21", "flex_d32", "flex_d43", "flex_d54",
    "flex_d13", "flex_d14", "flex_d15",
    "flex_mean", "flex_std", "flex_range",
    # Flex temporal velocity (+5)
    "dflex1", "dflex2", "dflex3", "dflex4", "dflex5",
    # IMU kinematics & orientation (+12)
    "acc_mag", "gyro_mag",
    "acc_sma", "gyro_sma",
    "acc_ux", "acc_uy", "acc_uz",
    "theta_x", "theta_y", "theta_z",
    "jerk_mag", "ang_acc_mag",
]


def engineer_glove_features(df: pd.DataFrame, fps: float = FPS):
    """
    Transform a spec v3 _norm.csv DataFrame (T, 79) into a spec v4 feature-engineered
    DataFrame (T, 102):
        [g_valid (1), vision_active (62), glove_valid (1), glove_raw (11), glove_fe (27)]

    All temporal derivatives are gated by valid[t] & valid[t-1] so invalid-frame holes
    (glove_valid == 0) never produce artificial spikes.
    """
    # 1. Vision block: g_valid + 62 active MediaPipe features (drops t, g_x0, g_y0, g_z0)
    vision_active_cols = [
        c for c in df.columns
        if c.startswith("g_") and c not in ("g_valid", "g_x0", "g_y0", "g_z0")
    ]
    g_valid = (df["g_valid"].to_numpy(dtype=np.float32) > 0.5).astype(np.float32)
    vision_vals = df[vision_active_cols].to_numpy(dtype=np.float32) * g_valid[:, None]

    # 2. Raw glove block: glove_valid + 5 flex + 3 acc + 3 gyro
    gl_valid_bool = df["glove_valid"].to_numpy(dtype=np.float32) > 0.5
    gl_valid = gl_valid_bool.astype(np.float32)
    flex = df[RAW_FLEX_COLS].to_numpy(dtype=np.float32) * gl_valid[:, None]
    acc = df[RAW_ACC_COLS].to_numpy(dtype=np.float32) * gl_valid[:, None]
    gyro = df[RAW_GYRO_COLS].to_numpy(dtype=np.float32) * gl_valid[:, None]

    # Mask for valid consecutive pairs (prevents spikes across glove_valid == 0 holes)
    pair_valid = np.zeros(len(df), dtype=np.float32)
    if len(df) > 1:
        pair_valid[1:] = (gl_valid_bool[1:] & gl_valid_bool[:-1]).astype(np.float32)

    # --- A. Relational flex (+10) ---
    f1, f2, f3, f4, f5 = flex[:, 0], flex[:, 1], flex[:, 2], flex[:, 3], flex[:, 4]
    flex_d21 = f2 - f1
    flex_d32 = f3 - f2
    flex_d43 = f4 - f3
    flex_d54 = f5 - f4
    flex_d13 = f1 - f3
    flex_d14 = f1 - f4
    flex_d15 = f1 - f5
    flex_mean = flex.mean(axis=1)
    flex_std = flex.std(axis=1)
    flex_range = flex.max(axis=1) - flex.min(axis=1)

    # --- B. Gap-safe flex velocity (+5) ---
    dflex = np.zeros_like(flex)
    if len(df) > 1:
        dflex[1:] = (flex[1:] - flex[:-1]) * fps * pair_valid[1:, None]

    # --- C. IMU kinematics & orientation (+12) ---
    eps = 1e-6
    acc_mag = np.sqrt(np.sum(acc * acc, axis=1))
    gyro_mag = np.sqrt(np.sum(gyro * gyro, axis=1))
    acc_sma = np.sum(np.abs(acc), axis=1)
    gyro_sma = np.sum(np.abs(gyro), axis=1)

    acc_u = acc / (acc_mag[:, None] + eps)

    # Window-local cumulative gyro angle (resets per take; accumulates only on valid steps)
    dt = 1.0 / fps
    theta = np.cumsum(gyro * gl_valid[:, None] * dt, axis=0) * gl_valid[:, None]

    # Gap-safe jerk & angular acceleration magnitudes
    dacc = np.zeros_like(acc)
    dgyro = np.zeros_like(gyro)
    if len(df) > 1:
        dacc[1:] = (acc[1:] - acc[:-1]) * fps * pair_valid[1:, None]
        dgyro[1:] = (gyro[1:] - gyro[:-1]) * fps * pair_valid[1:, None]
    jerk_mag = np.sqrt(np.sum(dacc * dacc, axis=1))
    ang_acc_mag = np.sqrt(np.sum(dgyro * dgyro, axis=1))

    glove_fe = np.column_stack([
        flex_d21, flex_d32, flex_d43, flex_d54,
        flex_d13, flex_d14, flex_d15,
        flex_mean, flex_std, flex_range,
        dflex,
        acc_mag, gyro_mag,
        acc_sma, gyro_sma,
        acc_u,
        theta,
        jerk_mag, ang_acc_mag,
    ]).astype(np.float32)

    # Zero out all derived glove features wherever glove_valid == 0
    glove_fe *= gl_valid[:, None]

    # Assemble final ordered DataFrame (102 columns)
    out_cols = ["g_valid"] + vision_active_cols + ["glove_valid"] + RAW_GLOVE_COLS + ENGINEERED_GLOVE_COLS
    out_data = np.column_stack([g_valid, vision_vals, gl_valid, flex, acc, gyro, glove_fe]).astype(np.float32)
    fe_df = pd.DataFrame(out_data, columns=out_cols)

    vision_group_cols = ["g_valid"] + vision_active_cols
    glove_group_cols = ["glove_valid"] + RAW_GLOVE_COLS + ENGINEERED_GLOVE_COLS
    return fe_df, vision_group_cols, glove_group_cols


def apply_valid_scaler(arr: np.ndarray, mean: np.ndarray, std: np.ndarray,
                       g_valid_idx: int, glove_valid_idx: int, vision_feat_idx, glove_feat_idx) -> np.ndarray:
    """Standardize continuous features and keep invalid timesteps strictly at 0.0.

    Same body as the notebook's apply_valid_scaler; the four index arguments are the notebook's
    globals G_VALID_IDX, GLOVE_VALID_IDX, VISION_FEAT_IDX, GLOVE_FEAT_IDX passed in explicitly.
    """
    out = (arr - mean[None, :]) / std[None, :]
    g_valid = (arr[:, g_valid_idx] > 0.5).astype(np.float32)
    gl_valid = (arr[:, glove_valid_idx] > 0.5).astype(np.float32)
    out[:, g_valid_idx] = g_valid
    out[:, glove_valid_idx] = gl_valid
    out[:, vision_feat_idx] *= g_valid[:, None]
    out[:, glove_feat_idx] *= gl_valid[:, None]
    return out.astype(np.float32)
