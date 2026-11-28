# T5 gloss → English: bigger dataset (v2)

The first T5 (notebook `TestT5Small.ipynb`) was trained on 20 gloss–sentence pairs, each copied
5 times. It learned those 20 by heart: on new combinations of the same words it gets about 1 in
4 exactly right (see `train_log.txt`). Its notebook also copied the pairs *before* splitting off
the validation set, so its "WER 0.0, BLEU 1.0" was measured on sentences it had trained on.

## Files

| File | What |
|---|---|
| `make_gloss_dataset.py` | Writes the three CSVs from fixed sentence rules. Checks that the rules give exactly the notebook's 20 training sentences and 5 held-out references. |
| `fsl_gloss_train.csv` | 1,179 pairs (incl. the 20 original ones) |
| `fsl_gloss_val.csv` | 157 pairs, used only to pick the best epoch |
| `fsl_gloss_test.csv` | 236 pairs (incl. the notebook's 5 held-out ones), never used in training |
| `TrainT5Small_v2.ipynb` | Colab notebook: trains plain `t5-small` on these files, reports the test score |
| `train_t5_local.py` | Same recipe as a plain PyTorch loop, for a PC without Colab; compares with the current model |
| `train_log.txt` | Output of `train_t5_local.py` (current model vs retrained model on the same test set) |

All glosses use only the notebook's 30 `vocab_words` (the app's word pad and validation use the
same list). Every gloss is in exactly one file. Every word in val/test also occurs in train.

## Sentence rules (so the style is consistent)

- Subjects: ME → "I", YOU → "you", MOTHER/FATHER → "mother"/"father", FRIEND/SISTER → "my friend"/"my sister",
  capitalised only at the start of a sentence ("Mother is happy.", "Today mother is happy.").
  In greetings: "Hello mother.", "Good morning my friend.", "Thank you father."
- States (HAPPY SAD TIRED EXCITED): "Father is tired today.", "… was sad yesterday", "… will be happy tomorrow";
  with NOW: "right now". FEEL: "Mother feels good.", "I felt tired yesterday."
- GO / STAY / WANT / WORK: "is going to the store now", "will go to school tomorrow", "went home yesterday",
  "is staying at the hospital", "wants to go home", "is working today".
- A time word at the start of the gloss starts the sentence: TOMORROW ME GO SCHOOL → "Tomorrow I will go to school."
- BUT joins two short clauses: "Father is tired but Mother is happy."

To add words or patterns: edit the rules in `make_gloss_dataset.py`, re-run it, retrain, then
add the new words to `VOCAB` / `WORD_GROUPS` in `android/app/.../T5Activity.kt` and to
`vocab_words` in the notebook.

## Putting a retrained model in the app

```
python models/export_t5_onnx.py <best_model dir> models/t5_onnx models/t5_data/fsl_gloss_test.csv
python models/make_t5_golden.py models/t5_onnx shared/golden/t5_golden.tsv
```

Then `:core:test` (T5Test) and rebuild the APK.

## Limits

The sentences come from rules, so a model trained on them learns those rules: it handles new
*combinations* of the 30 words in these patterns, not free English or new words. Real signer
data (glosses from actual FSL sentences, checked by a signer) would still be better.
