# Local crash reports

The model checks that a retained report is shown only when saved, that an app open marks it surfaced once, and that dismissing the dialog does not erase the underlying diagnostics.

| Model action | Implementation |
|---|---|
| `CrashSaved` | `CrashStore.write` in `modules/maglev-engine/android/src/main/java/com/maglev/engine/CrashStore.kt` |
| `OpenApp` | `CrashStore.takeUnseen` and the resolved-startup effect in `app/_layout.tsx` |
| `Dismiss` | Dialog close/copy actions in `app/_layout.tsx` |

The model abstracts the filename-ID set and Android process-exit history. It does not model filesystem failure, Android-specific exit reason availability, or text redaction.
