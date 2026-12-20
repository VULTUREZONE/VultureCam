# VultureCam (Poco M4 Pro 4G / MediaTek Helio G96)

Clean, iPhone-inspired Android Camera app built with **Kotlin + Camera2 API**, tuned specifically to fix MediaTek over-sharpening and muddy noise reduction.

## Features
- **Clean Minimal UI**: Pitch-black interface, double-ring shutter button, frosted lens selector (`0.6x`, `1x`, `2x`, `M`), `PHOTO` / `VIDEO` modes.
- **Tap-to-Focus + EV Sun Slider**: Adjust exposure directly on the viewfinder like iOS Camera.
- **Auto Multi-Lens Detection**: Uses Camera2 API directly to detect Ultrawide, Main, and Macro lenses exposed by the device.
- **Color Look Presets**: Toggle `NATURAL`, `VIVID`, and `WARM` from the top bar.
- **Helio G96 Tuning Settings**:
  - Minimal Noise Reduction (`NOISE_REDUCTION_MODE_MINIMAL`)
  - Natural Soft Sharpness (`EDGE_MODE_OFF`)
  - Optional EIS Video Stabilization
  - High Bitrate 1080p 30fps (`20 Mbps` H.264 + `48kHz 192kbps` AAC)
- **Scoped Storage**: Saves directly to `Pictures/VultureCam/` and `Movies/VultureCam/`.

## Free APK Build using GitHub Actions (No PC / Android Studio needed)
1. Create a new repository on GitHub (e.g., `vulture-cam`).
2. Extract this ZIP and upload **all files** (including the hidden `.github/workflows/build.yml` folder) to the `main` branch.
3. Go to the **Actions** tab on GitHub → select **Build VultureCam APK** (it runs automatically on push, or click **Run workflow**).
4. Once green (~2–3 minutes), click the workflow run and download **`VultureCam-debug-apk`** from the **Artifacts** section.
5. Unzip the downloaded artifact and install `app-debug.apk` on your Poco M4 Pro 4G!
