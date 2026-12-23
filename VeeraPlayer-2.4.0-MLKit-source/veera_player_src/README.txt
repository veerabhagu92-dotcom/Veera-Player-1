VEERA PLAYER v2.3.4 — Tamil Sub Player (Android, VLC engine)
============================================================

V1.5 MAATRAM
- 🗣 DUB button (bottom, SUB row): Tamil subtitle-ah Tamil voice-la pesum (phone TTS). Original audio kammi aagum, voice speed cue-ku fit aagum.
  Tamil voice install venum: Settings > Text-to-speech > Google > Install voice data > Tamil. Voice robotic-a irukkum, single voice.

V1.5 MAATRAM
- CC button (bottom, SUB row): subtitle ON/OFF. Setting save aagum.
- Auto-rotate fix: ippo phone-oda rotation lock-ah follow pannum (munnadi lock pannaalum thaaney thirumbum). 🔄 button: Auto / Landscape / Portrait.

V2.2 MAATRAM
- Subtitle position: default ippo keezha (munnadi nadu pakkam irundhadhu). 💬 SUB > "↕ Sub position / size maathu":
  2 slider (position, size) - live-ah maarum, sample text theriyum. Reset button. Phone-la save aagum.
- Controls kaattum podhu subtitle bar-ku mela thaaney thookkum, bar-kulla maraiyaadhu.
- A- / A+ size ippo save aagum.

V2.1 MAATRAM - TEXT -> TAMIL SUB
- 💬 SUB > "Sub TEXT -> Tamil": video-kulla irukkura subtitle tracks list varum (audio track maathiri):
    "1. English · SRT", "2. Japanese · ASS" ... track select pannina adhai Tamil-ku maathum.
- MKV matrum MP4 (mov_text) rendume support. (munnadi MKV mattum - MP4-la work aagala)
- Track Tamil-ah irundha translate pannaama appadiye use aagum. Language theriyalana auto-detect.
- Image-based sub (PGS / VobSub) text illa, adhunaala list-la "support illa" nu varum -> AUDIO -> Tamil sub use pannunga.

V2.0 MAATRAM - GESTURES (MX Player style)
- Left side up/down swipe = brightness | Right side up/down swipe = volume
- Left/right swipe = seek (full screen swipe = 2 min; viral eduthadhum seek aagum)
- Double-tap left = -10s | right = +10s | center = play/pause | single tap = controls show/hide
- Gesture-la glowing HUD (percentage / time) varum.

V1.9.1 MAATRAM
- Video clarity: quality kuraikkura global settings (fast decode, deblock skip) remove. Ippo HW/HW+ mode-la full quality.
  Deblock-skip + fast mattum 🐢SW mode-la (speed-ku).
- 1080p lag-na ⚡HW+ try pannunga.

V1.9 MAATRAM
- Home screen puthu style: header, "Continue watching" hero card (video frame thumbnail + progress),
  chips, Recently played cards (thumbnail, duration, progress; long-press = remove), bottom nav (Home / ▶ Play / Files).
- Navy + red + gold neon theme.

V1.8 MAATRAM
- App colors: blue -> Straw Hat theme (red + gold + dark maroon), icon-oda match.

V1.7 MAATRAM
- App icon: neenga kuduttha straw hat image (personal use-ku). Blue icon remove.

V1.6 MAATRAM
- High quality video (4K / HEVC / 10-bit / high bitrate): decoder button 3 modes:
    ⚡HW (hardware, problem-na thaaney software) -> ⚡HW+ (hardware force, 4K-ku best) -> 🐢SW (compatible).
  HW decoder fail aana app thaaney SW-ku maarum. Cache 3 sec-ku athigam pannitten.
- App icon: blue "system portal" + play symbol (namma own design).

V1.5 MAATRAM (MX Player style)
- Video open pannina Tamil sub THAANAA add aagaadhu. Venumna top-la "💬 SUB" > menu:
    📝 Sub TEXT -> Tamil  |  🎙 AUDIO -> Tamil sub  |  .srt load  |  .srt save  |  clear
- "CC" button = subtitle ON/OFF (bottom bar). Sub add pannina automatic-a ON aagum.
- "🔊 AUDIO" = audio track list (select panna track maarum), cycle illa.
- Rotation: 🔄 Auto (phone-oda auto-rotate setting-ah follow pannum) -> ↔ Landscape -> ↕ Portrait -> 🔒 Locked.
  Phone-la auto-rotate OFF-na Auto mode-la rotate aagaadhu.

V1.4 MAATRAM
- Audio->sub ippo neenga paakkura position-la irundhu start aagum, appram beginning-ah cover pannum.
- NEW online engine: Gemini API (🎙 > "Online · Gemini"). Tamil audio-kum work aagum, vera language-ah Tamil-ku maathum.
  Free API key: aistudio.google.com > Get API key. 🎙 > "🔑" la key podunga. Model default gemini-3.8-flash (maathalaam).
  Audio Google-ku anuppappadum, free tier limit irukkum. Key phone-la mattum save aagum.
- Offline Vosk engine (English/Hindi/Japanese) apdiye irukku.

V1.3 MAATRAM
- Subtitle translate romba fast: ore request-la 12 lines, 4 request parallel, connection reuse. MKV sub extract-um full file read pannaama fast.
- Audio->sub: Tamil dhaan main. Speech text aagum podhe Tamil-ku maathi kaattum (English flash aagathu). 2 parallel decoder = fast. Hindi audio-um support.
- Video scale button (FIT / STRETCH / CROP / 16:9 / 4:3 / 100%): tap = next mode, long-press = list.
- Solo Leveling style "System" UI (dark blue/purple glow, ARISE button).
- Tamil audio-ku offline model illa (Vosk-la Tamil illa) - Tamil audio-na Gemini online engine use pannunga.

EDHU SEYYUM
- MKV-kulla irukura English sub-ah thaaney edukkum, Tamil-ku maathum (free Google Translate).
- Sub illana: 🎙 audio-la irundhu sub create pannum (English / Hindi / Japanese speech, offline), aprom Tamil-ku maathum.
- Telegram-la "Open with" / Share -> Veera Player.
- History + resume (🕘), rotate (🔄: auto / landscape / portrait).
- 1080p smooth: hardware decoder auto, ⚡ button-la hardware <-> software maathalam.
- 💬 separate .srt select, ⬇ Tamil .srt save, 🔊 audio track maathu, A-/A+ font size, +-0.5s sub delay.

BUTTONS
 Top    : 🕘 History | 📂 Movie select | 💬 .srt select | 🎙 Audio-la irundhu sub | ⬇ .srt save | 🔊 Audio track | 🔄 Rotate
 Bottom : ⏪ -10s | ▶/⏸ | ⏩ +10s | FIT/STRETCH/CROP | ⚡ HW/SW decoder  ||  SUB: A- A+ | -0.5s +0.5s

APK BUILD (GitHub Actions, phone-laye mudiyum)
 1. Repo-la idha veera-player-android.zip nu (unzip pannaama) upload pannunga: Add file > Upload files > Commit.
 2. .github/workflows/build.yml irukkanum (zip-ah unzip panni upload pannura vazhi illa, build.yml mattum thaniya create pannunga).
 3. Actions > Build APK > Run workflow. 8-12 nimisham.
 4. Green tick -> run open -> Artifacts > veera-player-apk -> download -> unzip -> .apk install.
 5. Pazhaya version irundha UNINSTALL pannitu install pannunga (signature maarum).

PAYANPADUTHA
 - Movie open: 📂, History, Telegram Share, illa "Open with".
 - Sub illa video-na app thaaney "Audio-la irundhu Tamil sub create pannalaamaa?" nu kekkum.
 - Mudhal thadava speech model (~45 MB) download aagum (Wi-Fi nalladhu). Aprom offline.
 - Translate aana lines cache aagum, same movie thirumba open pannina thirumba translate aagathu.

THERIYANUM
 - Speech-to-text: English, Hindi, Japanese mattum (Tamil audio-ku Gemini online engine). Accuracy "small model" level (BGM irundha mistakes varum).
 - Image-based sub (PGS/VobSub) translate panna mudiyathu.
 - Lag irundha ⚡ press pannunga. 10-bit HEVC 1080p romba heavy, phone-ku mudiyalana 720p use pannunga.
 - Translate stuck-na top-la varra ⚠️ message paarunga (Google free endpoint block aagalaam), konja neram kazhichu try pannunga.

PROBLEM VANDHA
 - Build red ✗: failed step-oda log screenshot anuppunga.
 - App-la error message: screenshot anuppunga.

Made with love by Veera

V2.3: 4K playback (HW+ / auto fallback), true edge-to-edge incl. notch/cutout, AVI/MKV/MP4/HDRip open-with + picker, 4K-safe thumbnails.
V2.3.1: faster subtitles - bigger translate batches (20 lines), 6 parallel workers, live audio-sub pipeline 3 workers/shorter wait, fail-fast when internet is off, subtitle refresh 100ms.
V2.3.2: translate stuck at 0 fixed - network errors no longer split batches endlessly; 3 translate hosts fallback; error shown live; ASS drawing lines skipped.
V2.3.3: back to safe translate speed (12 lines/batch, 4 workers) - bigger batches got throttled by Google. Host fallback + fail-fast kept.
V2.3.4: HTTP 429 fix - paced requests (one queue), cool-down + countdown on 429, auto-switch to Gemini key for translation while Google is limited.


V2.4.0 — API-KEY-FREE ON-DEVICE TRANSLATION
- Subtitle translation uses Google ML Kit on-device translation models.
- No Gemini key or unofficial Google Translate HTTP endpoint is needed for subtitle translation.
- First use downloads the selected source-language model; after download, translation runs on-device/offline.
- Translation is sequential to avoid HTTP 429 and reduce device/network pressure.
- Translation quality is intended for casual subtitles; review important translations.
- Speech-to-text options that use online Gemini remain separate and may still require a key/internet.
