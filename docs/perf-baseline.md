# Piexlkeys Performance & Behavior Baseline (Step 0)

Baseline recorded against **`main` @ `940542d`** (`v1.5.1`, `versionCode = 7`).

---

## 1. Golden Behavior Safety Nets

Added in [`GoldenBaselineTest.kt`](../app/src/test/java/com/pixelkeys/ime/GoldenBaselineTest.kt):

| Suite | Resource File | Cases | Scope |
|---|---|---|---|
| `EnglishEngine.suggestWithAutocorrect` | `golden/english_suggestions_golden.txt` | 50 | Single-letter, multi-letter prefixes, exact known words, close typos, Banglish/unknown words (`autocorrectEnabled = true`) |
| `AvroPhoneticEngine.transliterate` | `golden/avro_transliterate_golden.txt` | 100 | Common Banglish words, conjuncts (`kkh`, `ksh`, `x`, `kta`), operators (`^`, `:`, `.`, `$`, `t\``), digits, reph (`rrk`), independent vowels |
| `KeyboardLayouts.getRows` | `golden/keyboard_layouts_golden.txt` | 29 | All 27 `InputLanguage × KeyboardLayer × ShiftState` combos (`showNumberRow=false, showEmojiKey=true`) + 2 `showNumberRow=true, showEmojiKey=false` checks |

---

## 2. Observed CI & Build Baseline (`940542d`)

From GitHub Actions run [`45554466464`](https://github.com/miadandullah-bit/Piexlkeys/actions/runs/45554466464):

- **CI workflow**: `.github/workflows/android.yml` builds `assembleDebug` only; `testDebugUnitTest` has `continue-on-error: true`.
- **Debug APK artifact (`Pixelkeys-apk` zipped)**: `16,759,722` bytes (`15.98 MB`).
- **Release config (`app/build.gradle.kts`)**: `isMinifyEnabled = false`, `isShrinkResources` unset, `proguard-rules.pro` empty; `androidx.material:material-icons-extended`, `androidx.compose.ui:ui-tooling-preview` (`implementation`), and `androidx.navigation:navigation-compose` included.
- **Pre-existing unit test status on `main` (`940542d`)**: `18 tests completed, 2 failed` (masked by `continue-on-error: true`):
  1. `AvroAndEnglishEngineTest > avroHandlesSpecialOperators` (`AvroAndEnglishEngineTest.kt:69`) — asserts `transliterate("duH")` contains `"ঃ"`, while `AvroPhoneticEngine` maps `:` (colon) to `"ঃ"`.
  2. `AvroAndEnglishEngineTest > englishAutocorrectsCloseTypoButPreservesBanglish` (`AvroAndEnglishEngineTest.kt:159`) — asserts `autoCorrection != null` for `"thnik"`, while Levenshtein distance to `"think"` is `2` and `lower.length` is `5` (`< 6`).

*(Per Step 0 rules, no production code or pre-existing tests were altered in this baseline PR.)*

---

## 3. On-Device Typing Benchmark Harness

A debug-only benchmark activity is included in [`DebugBenchmarkActivity.kt`](../app/src/debug/java/com/pixelkeys/ime/benchmark/DebugBenchmarkActivity.kt) (excluded from release builds).

### How to run on a connected Android device

```bash
# 1. Install debug APK
./gradlew installDebug

# 2. Launch debug benchmark screen (measures first-show ms, 200-key EN/Avro bursts, 5s Backspace hold, Choreographer jank)
adb shell am start -n com.pixelkeys.ime/com.pixelkeys.ime.benchmark.DebugBenchmarkActivity

# 3. Cold start timing of MainActivity
adb shell am force-stop com.pixelkeys.ime
adb shell am start -W -n com.pixelkeys.ime/.MainActivity

# 4. System gfxinfo frame stats during a 30s fast-typing session
adb shell dumpsys gfxinfo com.pixelkeys.ime reset
# (type rapidly for 30s)
adb shell dumpsys gfxinfo com.pixelkeys.ime framestats
```

### Real-Device Baseline Table (fill on target mid-range device before Phase 1+)

| Metric | Baseline (`940542d`) | Notes |
|---|---|---|
| Keyboard first-show time (`onCreateInputView` → first frame) | `TBD (no device attached in CI environment)` | Measure via `DebugBenchmarkActivity` / Perfetto |
| EN 200-key burst (`p50 / p95 / max` ms) | `TBD` | Button: `EN 200` |
| Avro 200-key burst (`p50 / p95 / max` ms) | `TBD` | Button: `Avro 200` |
| 30s fast-typing jank % (`gfxinfo framestats`) | `TBD` | `dumpsys gfxinfo` |
| 5s Backspace-hold (`p50 / p95` ms + GC count delta) | `TBD` | Button: `BS 5s` |
| `MainActivity` cold start (`TotalTime` ms) | `TBD` | `am start -W` |
| APK size (Debug vs Release) | Debug zipped artifact: `15.98 MB`; Release: `TBD` | Release minification off in `940542d` |
