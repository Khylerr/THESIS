"""Golden files so the Kotlin T5 port (android/core T5Tokenizer + T5Translator) can be checked
against Python. Run after export_t5_onnx.py:

    python make_t5_golden.py <t5_onnx_dir> <golden_out.tsv>

Writes into <t5_onnx_dir>:
    t5_vocab.txt   one line per token id: "<piece>\t<score>"  (read by the app; no JSON parser needed)
Writes <golden_out.tsv>, one line per test input:
    input \t input_ids (space-separated, incl. </s>) \t output_ids (greedy, no </s>) \t output_text
Greedy decoding with the int8 ONNX files, max 32 new tokens, no stop rule.
"""
import json
import sys

import numpy as np
import onnxruntime as ort
from transformers import AutoTokenizer

d, golden = sys.argv[1], sys.argv[2]
MAX_NEW = 32

GLOSSES = [
    "HELLO", "HELLO HOW YOU", "GOOD MORNING", "THANK YOU", "SEE YOU TOMORROW",
    "MOTHER HAPPY", "FATHER TIRED TODAY", "FRIEND SAD", "ME FEEL GOOD", "SISTER EXCITED NOW",
    "ME WANT GO HOME", "FATHER GO WORK NOW", "MOTHER STAY HOME TODAY",
    "FRIEND GO SCHOOL TOMORROW", "ME GO HOSPITAL YESTERDAY",
    "HELLO FRIEND HOW YOU", "MOTHER TIRED GO HOME", "TODAY ME HAPPY SEE YOU",
    "FATHER GO STORE NOW", "TOMORROW ME GO SCHOOL",
]
# Extra inputs that exercise the tokenizer: unseen words, lower case, extra spaces, punctuation.
EXTRA = [
    "MOTHER GO MARKET", "ME LOVE YOU", "SISTER HAPPY TODAY", "hello how you",
    "  ME   WANT  GO HOME ", "HELLO, FRIEND!", "BROTHER EAT RICE NOW", "ÉCOLE",
]

with open(f"{d}/tokenizer.json", encoding="utf-8") as fh:
    vocab = json.load(fh)["model"]["vocab"]
with open(f"{d}/t5_vocab.txt", "w", encoding="utf-8", newline="\n") as fh:
    for piece, score in vocab:
        assert "\t" not in piece and "\n" not in piece
        fh.write(f"{piece}\t{score!r}\n")

tok = AutoTokenizer.from_pretrained(d)
enc = ort.InferenceSession(f"{d}/encoder_int8.onnx", providers=["CPUExecutionProvider"])
dec = ort.InferenceSession(f"{d}/decoder_int8.onnx", providers=["CPUExecutionProvider"])

with open(golden, "w", encoding="utf-8", newline="\n") as out:
    for text in GLOSSES + EXTRA:
        ids = tok(text).input_ids
        ii = np.array([ids], np.int64)
        am = np.ones_like(ii)
        h = enc.run(None, {"input_ids": ii, "attention_mask": am})[0]
        seq = [0]
        for _ in range(MAX_NEW):
            lg = dec.run(None, {"decoder_input_ids": np.array([seq], np.int64),
                                "encoder_hidden_states": h, "attention_mask": am})[0]
            n = int(lg[0, -1].argmax())
            if n == 1:
                break
            seq.append(n)
        txt = tok.decode(seq[1:], skip_special_tokens=True)
        out.write(f"{text}\t{' '.join(map(str, ids))}\t{' '.join(map(str, seq[1:]))}\t{txt}\n")
        print(f"{text!r:28} {ids} -> {txt}")
