"""Export the fine-tuned FSL gloss->text T5 (best_model) to ONNX and quantize it to int8.

Usage (any venv with torch, transformers, onnx, onnxruntime, sentencepiece):
    python export_t5_onnx.py <best_model_dir> <out_dir> <gloss_csv>

Outputs in <out_dir>:
    encoder.onnx / decoder.onnx            fp32 export (intermediate)
    encoder_int8.onnx / decoder_int8.onnx  dynamic int8 weights (ship these)
    tokenizer.json, config.json, generation_config.json
Then prints PyTorch vs int8-ONNX greedy outputs for each unique gloss in the CSV.

The decoder has no KV cache: each step re-runs the full decoder on the tokens so far.
That is fine for short FSL sentences (< 20 tokens) and keeps the graph simple for Android.
"""
import csv
import os
import shutil
import sys

import numpy as np
import onnxruntime as ort
import torch
from onnxruntime.quantization import QuantType, quantize_dynamic
from transformers import AutoTokenizer, T5ForConditionalGeneration

src, out, csv_path = sys.argv[1], sys.argv[2], sys.argv[3]
os.makedirs(out, exist_ok=True)
MAX_NEW = 32
# The training notebook (TestT5Small.ipynb) prepends this to every gloss, in training and when
# translating. Leaving it out costs 4 of the 20 training glosses ("Father Father ...").
PREFIX = "translate gloss to English: "

tok = AutoTokenizer.from_pretrained(src)
model = T5ForConditionalGeneration.from_pretrained(src, dtype=torch.float32).eval()
# Do NOT set model.config.use_cache = False: in transformers 5.24 that makes generate()
# produce repeated garbage ("Hello Hello!! Hello!") even though the model is fine.


class Enc(torch.nn.Module):
    def __init__(self, m):
        super().__init__()
        self.e = m.get_encoder()

    def forward(self, input_ids, attention_mask):
        return self.e(input_ids=input_ids, attention_mask=attention_mask).last_hidden_state


class Dec(torch.nn.Module):
    def __init__(self, m):
        super().__init__()
        self.m = m

    def forward(self, decoder_input_ids, encoder_hidden_states, attention_mask):
        d = self.m.get_decoder()(
            input_ids=decoder_input_ids,
            encoder_hidden_states=encoder_hidden_states,
            encoder_attention_mask=attention_mask,
            use_cache=False,
        ).last_hidden_state
        if self.m.config.tie_word_embeddings:
            d = d * (self.m.config.d_model ** -0.5)
        return self.m.lm_head(d)


ids = tok("HELLO HOW YOU", return_tensors="pt")
with torch.no_grad():
    hid = Enc(model)(ids.input_ids, ids.attention_mask)
    torch.onnx.export(
        Enc(model), (ids.input_ids, ids.attention_mask), f"{out}/encoder.onnx",
        input_names=["input_ids", "attention_mask"], output_names=["encoder_hidden_states"],
        dynamic_axes={"input_ids": {0: "b", 1: "s"}, "attention_mask": {0: "b", 1: "s"},
                      "encoder_hidden_states": {0: "b", 1: "s"}},
        opset_version=17, dynamo=False)
    dec_ids = torch.tensor([[model.config.decoder_start_token_id, 100]])
    torch.onnx.export(
        Dec(model), (dec_ids, hid, ids.attention_mask), f"{out}/decoder.onnx",
        input_names=["decoder_input_ids", "encoder_hidden_states", "attention_mask"],
        output_names=["logits"],
        dynamic_axes={"decoder_input_ids": {0: "b", 1: "t"}, "encoder_hidden_states": {0: "b", 1: "s"},
                      "attention_mask": {0: "b", 1: "s"}, "logits": {0: "b", 1: "t"}},
        opset_version=17, dynamo=False)

# torch.onnx.export restores the wrappers' training mode afterwards (new nn.Modules start in
# train mode), which would switch dropout ON in the PyTorch baseline below. Put it back.
model.eval()

for n in ("encoder", "decoder"):
    quantize_dynamic(f"{out}/{n}.onnx", f"{out}/{n}_int8.onnx", weight_type=QuantType.QInt8)
for f in ("tokenizer.json", "tokenizer_config.json", "config.json", "generation_config.json"):
    shutil.copy(os.path.join(src, f), out)

enc_s = ort.InferenceSession(f"{out}/encoder_int8.onnx", providers=["CPUExecutionProvider"])
dec_s = ort.InferenceSession(f"{out}/decoder_int8.onnx", providers=["CPUExecutionProvider"])


def onnx_greedy(text):
    e = tok(PREFIX + text, return_tensors="np")
    ii, am = e.input_ids.astype(np.int64), e.attention_mask.astype(np.int64)
    h = enc_s.run(None, {"input_ids": ii, "attention_mask": am})[0]
    seq = [model.config.decoder_start_token_id]
    for _ in range(MAX_NEW):
        lg = dec_s.run(None, {"decoder_input_ids": np.array([seq], np.int64),
                              "encoder_hidden_states": h, "attention_mask": am})[0]
        nxt = int(lg[0, -1].argmax())
        if nxt == model.config.eos_token_id:
            break
        seq.append(nxt)
    return tok.decode(seq[1:], skip_special_tokens=True)


def torch_greedy(text):
    e = tok(PREFIX + text, return_tensors="pt")
    with torch.no_grad():
        o = model.generate(**e, max_new_tokens=MAX_NEW, num_beams=1, do_sample=False)
    return tok.decode(o[0], skip_special_tokens=True)


rows, seen = [], set()
with open(csv_path, newline="", encoding="utf-8") as fh:
    for r in csv.DictReader(fh):
        if r["gloss"] not in seen:
            seen.add(r["gloss"])
            rows.append(r)

same = right_t = right_o = 0
for r in rows:
    pt, ox = torch_greedy(r["gloss"]), onnx_greedy(r["gloss"])
    same += pt == ox
    right_t += pt == r["sentence"]
    right_o += ox == r["sentence"]
    print(f"{r['gloss']:28} | ref: {r['sentence']:40} | torch: {pt:40} | int8: {ox}")
n = len(rows)
print(f"\nint8 == torch: {same}/{n}   torch == ref: {right_t}/{n}   int8 == ref: {right_o}/{n}")
for f in sorted(os.listdir(out)):
    print(f"{f:28} {os.path.getsize(os.path.join(out, f)) / 1e6:8.1f} MB")

# The fp32 ONNX files are only an intermediate step; remove them so only the int8 model ships.
for n in ("encoder", "decoder"):
    os.remove(f"{out}/{n}.onnx")
