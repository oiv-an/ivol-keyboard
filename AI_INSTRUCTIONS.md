# IVOL Keyboard — instructions for AI agents

## UI rule: no words, icons and color only

Ivan (2026-11-29): «Вот когда какие-то такие вещи, там кнопки, ещё что-то, что-то включается-выключается, нужно менять там, не знаю, цвет и иконку. Не нужны никакие русские слова. Вообще отказываться от слов. Всё должно быть интуитивно понятно.»

- Keyboard states (recording, recognizing, downloading, mode on/off, fresh clipboard, selection, etc.) are shown by **icon change + color**, never by text on keys or the space bar.
- Examples in code: tap-to-talk mic key = accent circle with a stop square; space bar while recording = live waveform, recognizing = three running dots, model download = progress line (`MainKeyboardView.drawIvolVoiceOnSpace` / `drawIvolStopKey`); select-all icon turns into copy icon while text is selected; clipboard icon lights up when a fresh copy exists.
- Use theme colors `@color/ivol_t_*` (light + dark), accent `ivol_t_accent` / `ivol_t_on_accent` for the "active" state.
- Text is allowed only where it is real content (suggested words, clipboard items, settings screen labels) — not as status hints on the keyboard.

## Release flow

- Bug fixes ship in one go, without asking for confirmation: when Ivan reports a clear bug in the keyboard, fix it → bump the version → build → check the APK → update README → commit → push `main` → publish the GitHub release → publish the devlog post, then report with the post link. This is his standing permission for the push, the release and the devlog post in this project. Ivan (2026-12-30): «Если я тебе говорю вот такую вот правку сделать, то ты сразу же берёшь, загружаешь, всё полностью делаешь. То есть это же ошибка, которая не требует дальше никаких подтверждений.» Devlog, Ivan (2026-12-30): «И в DevLog, я думаю, тоже можно сразу публиковать, когда такие правки.» For these bug fixes this overrides the draft approval step of the global devlog guide; its post format still applies. Still ask first: new features, ambiguous requests, and devlog posts about anything other than such bug fixes.
- Ivan gets new builds only via GitHub releases + in-app updater (`oiv-an/ivol-keyboard`, asset `ivol-keyboard-X.Y.Z.apk`, higher versionCode, shared signing key). No adb debug installs on his phone.
- Big files (`LatinIME.java`, `MainKeyboardView.java`, `InputAttributes.java`) — edit via scripts, the editor formatter reflows them.
- Devlog posts (@ivol_devlog) for this project always include a direct link to the published release, above the repository link: `📦 Скачать: https://github.com/oiv-an/ivol-keyboard/releases/tag/vX.Y.Z`. Ivan (2026-12-24): «добавь ещё ссылку на релиз, чтобы люди могли сразу скачать».
- Never ask Ivan to connect the phone over USB and do not block a release on a USB test. Flow: build, check the APK, publish the release, Ivan taps "Update" in the app and tests there. State plainly what was not tested on a phone. Ivan (2026-12-24): «не нужно через USB подключать ... Я все обновления делаю только обновлением. То есть ты поставил, залил, я на телефоне нажал "Обновить" — всё.»
