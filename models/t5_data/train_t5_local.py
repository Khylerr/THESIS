"""Train T5-small on the bigger gloss dataset on a plain CPU/GPU (no Colab needed) and compare it
with the current model on the same held-out test set. Same recipe as the Colab notebook
TrainT5Small_v2.ipynb (prefix, lr 5e-4, weight decay 0.01, batch 16, keep the best epoch by
validation WER), written as a plain PyTorch loop.

    python train_t5_local.py <data_dir> <out_model_dir> <current_model_dir> [epochs]

Prints validation per epoch, then test / original-20 / notebook-held-out scores for both models.
"""
import csv
import os
import random
import sys
import time

import torch
from transformers import AutoTokenizer, T5ForConditionalGeneration

PREFIX = "translate gloss to English: "
data_dir, out_dir, current_dir = sys.argv[1], sys.argv[2], sys.argv[3]
EPOCHS = int(sys.argv[4]) if len(sys.argv) > 4 else 20
BATCH, LR, WD = 16, 5e-4, 0.01
torch.manual_seed(0)
random.seed(0)


def load(name):
    with open(os.path.join(data_dir, f"fsl_gloss_{name}.csv"), encoding="utf-8") as fh:
        return [(r["gloss"], r["sentence"]) for r in csv.DictReader(fh)]


train, val, test = load("train"), load("val"), load("test")
ORIGINAL = {"HELLO", "HELLO HOW YOU", "GOOD MORNING", "THANK YOU", "SEE YOU TOMORROW", "MOTHER HAPPY",
            "FATHER TIRED TODAY", "FRIEND SAD", "ME FEEL GOOD", "SISTER EXCITED NOW", "ME WANT GO HOME",
            "FATHER GO WORK NOW", "MOTHER STAY HOME TODAY", "FRIEND GO SCHOOL TOMORROW",
            "ME GO HOSPITAL YESTERDAY", "HELLO FRIEND HOW YOU", "MOTHER TIRED GO HOME",
            "TODAY ME HAPPY SEE YOU", "FATHER GO STORE NOW", "TOMORROW ME GO SCHOOL"}
HELD = {"HELLO MOTHER HOW YOU", "FATHER HAPPY TODAY", "SISTER WANT GO HOME", "GOOD MORNING FRIEND",
        "TOMORROW ME GO HOSPITAL"}
orig_pairs = [p for p in train if p[0] in ORIGINAL]
held_pairs = [p for p in test if p[0] in HELD]
assert len(orig_pairs) == 20 and len(held_pairs) == 5

tok = AutoTokenizer.from_pretrained(current_dir)   # = the t5-small tokenizer


def edits(a, b):
    d = list(range(len(b) + 1))
    for i in range(1, len(a) + 1):
        prev, d[0] = d[0], i
        for j in range(1, len(b) + 1):
            cur = min(d[j] + 1, d[j - 1] + 1, prev + (a[i - 1] != b[j - 1]))
            prev, d[j] = d[j], cur
    return d[len(b)]


def score(model, pairs):
    """Greedy decoding. Returns (exact, n, WER) with WER = word edits / reference words (like jiwer)."""
    model.eval()
    exact, err, words, wrong = 0, 0, 0, []
    for i in range(0, len(pairs), 32):
        chunk = pairs[i:i + 32]
        enc = tok([PREFIX + g for g, _ in chunk], return_tensors="pt", padding=True)
        with torch.no_grad():
            out = model.generate(**enc, max_new_tokens=48, num_beams=1, do_sample=False)
        for (g, ref), o in zip(chunk, out):
            pred = tok.decode(o, skip_special_tokens=True).strip()
            exact += pred == ref
            err += edits(pred.split(), ref.split())
            words += len(ref.split())
            if pred != ref:
                wrong.append((g, ref, pred))
    return exact, len(pairs), err / max(words, 1), wrong


def report(name, model):
    print(f"\n== {name}")
    for label, pairs in (("test (236 new combinations)", test), ("notebook held-out 5", held_pairs),
                         ("original 20", orig_pairs)):
        e, n, w, wrong = score(model, pairs)
        print(f"   {label:30} exact {e:3}/{n:<3} ({100 * e / n:5.1f} %)   WER {w:.3f}")
        for g, ref, pred in wrong[:8]:
            print(f"      {g:38} ref: {ref:45} got: {pred}")
    sys.stdout.flush()


current = T5ForConditionalGeneration.from_pretrained(current_dir).eval()
report("CURRENT model (notebook best_model, with prefix)", current)
del current

model = T5ForConditionalGeneration.from_pretrained("google-t5/t5-small")
opt = torch.optim.AdamW(model.parameters(), lr=LR, weight_decay=WD)
best = (9e9, -1)
best_state = None
t0 = time.time()
for ep in range(1, EPOCHS + 1):
    model.train()
    random.shuffle(train)
    total = 0.0
    for i in range(0, len(train), BATCH):
        chunk = train[i:i + BATCH]
        enc = tok([PREFIX + g for g, _ in chunk], return_tensors="pt", padding=True, truncation=True, max_length=64)
        lab = tok(text_target=[s for _, s in chunk], return_tensors="pt", padding=True, truncation=True, max_length=64).input_ids
        lab[lab == tok.pad_token_id] = -100
        loss = model(**enc, labels=lab).loss
        opt.zero_grad()
        loss.backward()
        opt.step()
        total += loss.item() * len(chunk)
    e, n, w, _ = score(model, val)
    flag = ""
    if (w, -e) < (best[0], -best[1]):
        best = (w, e)
        best_state = {k: v.detach().clone() for k, v in model.state_dict().items()}
        flag = "  <- best"
    print(f"epoch {ep:2}  loss {total / len(train):.4f}  val exact {e}/{n}  val WER {w:.4f}  ({time.time() - t0:.0f} s){flag}")
    sys.stdout.flush()

model.load_state_dict(best_state)
model.eval()
model.save_pretrained(out_dir)
tok.save_pretrained(out_dir)
report(f"NEW model (t5-small trained on {len(train)} pairs, best epoch by val WER)", model)
print(f"\nsaved to {out_dir}")
