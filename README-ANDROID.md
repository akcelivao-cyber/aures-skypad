# AURES SkyPad for Android

**Developer: Azoui Akcel — AURES** · ⵣ chaoui

The Android app shows AURES SkyPad on your phone or tablet, connected to your PC over Wi-Fi.
The PC (with `Lancer-EFB.bat` running) sends the tablet to the phone, so the phone always has the same version as the PC, with no separate updates.

## For pilots

1. On the PC, run **`Lancer-EFB.bat`**.
2. In SkyPad on the PC: **Settings › Android / tablet** → tick **Allow devices on my Wi-Fi (with PIN)**.
   If Windows asks about network access for PowerShell, tick **Private networks** and click **Allow**.
3. Install **AURES-SkyPad.apk** on the phone (allow "Install unknown apps" for your browser or file manager when Android asks).
4. Open the app → **Scan the QR code** shown on the PC. Done.
   You can also tap **Find my PC on the Wi-Fi**, or type the address and PIN by hand.

No app? In Chrome on Android, scan the QR code, then menu **⋮ › Add to Home screen**.

What works on the phone: home screen, charts (pick PDFs or images from the phone), taxi, ATC, map, SimBrief, METAR, GSX buttons (they act on the PC), notes, YouTube, Spotify, radars.
What stays on the PC: window transparency, hotkeys and updates.
Back button: returns to the home screen, then leaves the app.
To switch PC: **Settings › Change PC**.

## For the developer: build the APK (free, on GitHub)

The APK is built on GitHub's servers by `.github/workflows/android.yml`. No Android Studio needed.

### One-time setup
1. Put the contents of this folder (`.github/`, `android-app/`, `README-ANDROID.md`, `.gitignore`) at the root of your **aures-skypad** GitHub repository (the same one as `version.json`).
2. Add the signing key, so every new APK installs over the old one:
   GitHub repo → **Settings › Secrets and variables › Actions › New repository secret**:

   | Name | Value |
   |---|---|
   | `SIGNING_KEY_B64` | the whole content of `SIGNING_KEY_B64.txt` |
   | `KS_PASS` | the content of `PASSWORD.txt` |
   | `KEY_PASS` | the content of `PASSWORD.txt` |
   | `KEY_ALIAS` | `aures` |

   Keep `aures-release.jks` and `PASSWORD.txt` safe and private (never commit them). If you lose them, users must uninstall the app before installing a new version.

### Each release
- Publish a GitHub **Release** (as you already do for the PC update): the workflow builds the APK and attaches **AURES-SkyPad.apk** to it automatically (about 5 minutes).
- The download link for users is always:
  `https://github.com/akcelivao-cyber/aures-skypad/releases/latest/download/AURES-SkyPad.apk`
  Put it in `update.json` (`"apk"`): SkyPad shows it in **Settings › Android / tablet**.
- Any push to `android-app/` also builds a test APK: **Actions › Android APK › (run) › Artifacts**.

Requirements: Android 8.0 or newer. Free, not affiliated with Google.
