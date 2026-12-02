# `tests/`: evidence for the adviser's test matrix

- `TEST_PLAN.md`: every test (ID, objective, procedure, pass criterion, N, tool). Read first.
- `AISL-A_Test_Matrix_DRAFT.docx`: the adviser's template with the plan filled in. Regenerate
  with `python tests/tools/build_matrix_docx.py` after changing the test list in that script
  (keep it in step with `TEST_PLAN.md`). Actual results, Status and video times are typed in by
  hand from measured data only.
- `template/`: the adviser's original file (unchanged).
- `tools/`: scripts that log and analyse test data (see the table at the end of `TEST_PLAN.md`).

## Where the data of each run goes

```
tests/<Test ID>/<YYYY-MM-DD>_<label>/
    notes.md        who, where, conditions (lux, distance, phone), versions (see below), what happened
    <raw files>     glove_log.py output, copied take CSV/JSON, serial capture, photos of the setup
    summary.json    written by the analysis script
```

`<label>` says what differs between runs (`run01`, `A059_500lux`, `fw2026-12-05`). Never edit or
overwrite raw files; a re-run gets a new folder. Failed runs stay.

**Versions to write in every `notes.md`:** `git rev-parse --short HEAD` of THESIS (and whether the
tree had uncommitted changes), APK file name, firmware file + date flashed + flags
(`PRINT_TIMING_US`), board (perfboard / carrier PCB v1), enclosure, filter cap value, phone model
and Android version, Python script version (printed in `meta.json`).

**Copying app takes off the phone** (files are in `Android/data/com.aisla.app/files/data/<signer>/`
and `files/data_norm/<signer>/`): in Git Bash,
`MSYS_NO_PATHCONV=1 "$LOCALAPPDATA/Android/Sdk/platform-tools/adb.exe" pull /sdcard/Android/data/com.aisla.app/files/data/<signer> tests/<ID>/<date>_<label>/`.

## Video (adviser section D)

One unedited take per test, glove and screen in the same shot, a card with Test ID + date +
version at the start. Write the timestamp of each Test ID into the matrix and the report.
Must include: start-up, normal operation, at least one measurement, at least one
failure-and-recovery (EH-01 or EH-02 are the easiest to film).
