# AISL-A app design system (2026-12-01)

Plain AppCompat + XML views. **No Material Components library.** Everything is in
`app/src/main/res/`. Old `inf_*` colour and drawable names still work (aliases); new code uses
`app_*`. All user-visible sizes/colours come from here: do not hard-code hex colours or sp/dp in
new layouts, except on the black camera "stage" where the `app_stage_*` colours apply.

## Colours (light / dark), `values/colors.xml`, `values-night/colors.xml`

| Name | Light | Dark | Use |
|---|---|---|---|
| `app_bg` | #F3F4F7 | #0F1115 | screen background |
| `app_surface` | #FFFFFF | #1A1D23 | cards, chips, inputs |
| `app_stroke` | #DFE3EA | #2B303A | hairlines (never text) |
| `app_stroke_strong` | #8A93A1 | #6B7483 | outline of secondary buttons / inputs |
| `app_text` | #14171C | #F2F4F7 | primary text |
| `app_text_secondary` | #5B6472 | #9AA3B2 | captions, labels |
| `app_text_disabled` | #667080 | #8D96A5 | disabled text |
| `app_accent` / `app_accent_pressed` | #2459E0 / #1B47B8 | #6E9BFF / #8FB2FF | primary action, links, progress |
| `app_accent_container` | #E4ECFD | #1B2740 | tinted highlight background |
| `app_on_accent` | #FFFFFF | #0B1020 | text on accent |
| `app_ok` / `app_warn` / `app_bad` | #177A43 / #9A5700 / #C02F2F | #3DDC84 / #FFB74D / #FF6B6B | status dot and status text |
| `app_ok_container` / `app_warn_container` / `app_bad_container` | #E3F4EA / #FCEFD9 / #FBE7E7 | #16301F / #33260F / #3A1717 | banner backgrounds |
| `app_bad_pressed`, `app_on_bad` | | | destructive button |
| `app_idle` | #667080 | #8D96A5 | "off / not used / unknown" dot, hints |
| `app_track` | #E6E9EF | #2A2E37 | progress track, segment background |
| `app_bar` | #9AA6BA | #5F6B80 | neutral bar on a track (graphics only) |
| `app_disabled` / `app_on_disabled` | | | disabled button fill / its text |

Stage (same in both modes, for things drawn over the black camera/glove area): `app_stage_bg`,
`app_stage_text`, `app_stage_text_secondary`, `app_stage_error`, `app_stage_scrim`,
`app_stage_track`, `app_stage_accent`, `app_stage_landmark_glove`, `app_stage_landmark_other`.

Text colour state lists (`res/color/`): `app_sel_text`, `app_sel_text_secondary`,
`app_sel_on_accent`, `app_sel_on_bad`, `app_sel_accent_text`, `app_sel_segment_text`.
All text/background pairs above are WCAG AA (>= 4.5:1) except disabled secondary-button text in
light (4.04). `app_bar` and `app_stroke` are never text colours.

## Dimens (`values/dimens.xml`)

Spacing `app_space_xs/s/m/l/xl` = 4/8/12/16/24dp. `app_screen_padding` 16dp, `app_card_padding`
14dp, `app_chip_padding` 10dp, `app_touch_min` 48dp, `app_top_bar_height` 56dp,
`app_card_min_height` 64dp, `app_dot_size` 8dp, `app_icon_size` 24dp, `app_progress_height` 6dp,
`app_button_height` 48dp, `app_button_height_large` 52dp, `app_segment_height` 48dp.
Radii `app_radius_xs/s/m/l/pill` = 3/8/12/14/20dp.
Type `app_text_label/caption/body/button/title/headline/display` = 11/12/14/15/17/20/28sp.

## Styles (`values/styles.xml`)

Text appearances (`android:textAppearance`): `TextAppearance.App.Caption`, `.Body`,
`.Body.Secondary`, `.BodyStrong`, `.Title` (card titles), `.Headline` (screen title / main
result), `.Display` (one per screen), `.Label` (11sp bold caps), `.Button`, `.Mono` (live numbers).

Widget styles (`style=`; they do not set `layout_width`):

| Style | Use |
|---|---|
| `App.Screen` | root view: background + 16dp padding (keep the activity's insets handling) |
| `App.TopBar`, `App.TopBar.Title`, `App.BackButton` | top bar (or include `layout/app_top_bar.xml`) |
| `App.Card` | rounded surface box, hairline, 14dp padding |
| `App.Card.Clickable` | a card that is one big button: ripple, min height 64dp |
| `App.Chip`, `App.Chip.Dot`, `App.Chip.Title`, `App.Chip.Status` | status chip (or include `layout/app_status_chip.xml`) |
| `App.SectionLabel` | small caps heading above a group |
| `App.Divider` | 1dp line |
| `App.Banner.Ok` / `.Warn` / `.Bad` | tinted inline message box |
| `App.Button.Primary` | THE main action of a screen (one per screen state) |
| `App.Button.Secondary` | outlined, other actions |
| `App.Button.Destructive` | delete / discard |
| `App.Button.Text` | no box ("Change", "Details") |
| `App.Button.Stage` | translucent pill over the black stage |
| `App.Segment`, `App.Segment.Item` | segmented control; chosen item `isSelected = true` |
| `App.Switch`, `App.Switch.Row` | SwitchCompat with label / full-width row |
| `App.Input` | EditText |
| `App.Progress` | horizontal ProgressBar on a card |

Buttons work on `<Button>` and clickable `<TextView>`, min height 48dp, pressed + disabled states.

## Includes

- `layout/app_top_bar.xml`: `appBack` (ImageView, look up as `View`; hide on Home), `appTitle`
  (TextView), `appTrailing` (empty FrameLayout for a trailing control).
- `layout/app_status_chip.xml`: `chipDot` (tint with `backgroundTintList`), `chipTitle`,
  `chipStatus` (wraps to 2 lines). Give each `<include>` its own id + width + height and look the
  inner ids up through that root.

## Drawables

`app_card`, `app_card_click`, `app_word_chip`, `app_btn_primary/secondary/destructive/text`,
`app_segment_bg/on/item`, `app_input`, `app_dot`, `app_banner_ok/warn/bad`, `app_divider`,
`app_progress`, `app_stage`, `app_stage_pill`, `app_stage_progress`, icons `app_ic_back`,
`app_ic_chevron`, logo `ic_launcher_legacy` (use as the in-app logo), launcher icon
`@mipmap/ic_launcher`.

## Kotlin helper

`com.aisla.app.Ui` (`Ui.kt`): `Ui.levelColor(context, SensorCheck.Level)`, `Ui.bindChip(chipRoot,
title, status, level)`, `Ui.applySystemBarInsets(root)`, `Ui.setUpTopBar(activity, title)`.

## Rules for every screen

One primary button per state; destructive actions never primary. Touch targets >= 48dp. Status is
always a coloured dot PLUS words (never colour alone). Status text may wrap to two lines; never cut
it with "…" after a few characters. Sentence case, short plain words, no jargon the signer does not
need (say "glove" not "BLE peripheral"). Every ImageView/ImageButton has a `contentDescription`.
Must fit 360 x 640 dp (scroll if needed) and look right in dark mode.
