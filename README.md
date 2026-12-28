# TvSentinel Phone — Companion Monitor, Popup Sender & Remote for Android TV

Know what's playing on your living-room TV, send impossible-to-miss on-screen messages with remote **OK** read-receipts, and control playback from anywhere — privately over Tailscale.

Pairs directly with **[TvSentinel TV](https://github.com/gauravrajpurohit110-star/tvsentinel-tv)**.

![TvSentinel TV Pairing Screen](docs/screenshots/tv-pairing.png)

---

## What You Can Do

- **Live TV Monitor** — See whether the TV screen is ON or in standby, which app is currently open (with a DRM indicator), the active media title/artist/state, RAM/storage usage, uptime, and volume. Perfect for checking what your child is watching on TV even when you're away.
- **Push Interactive Notification Popups** — Send a message straight to the TV screen over whatever is playing:
  - **Sticky Popup (OK Button)** — stays on screen until someone presses **OK** on the TV remote, then sends a live **`✓ OK` confirmation receipt** with timestamp back to your phone.
  - **Auto-Hide Banner (10s)** — floats cleanly in the corner without taking remote focus.
  - Includes quick preset chips (*"Dinner ready"*, *"Come out"*, *"Turn off TV"*, *"Check phone"*), optional **Chime**, **Read Aloud (TTS)**, and a **Dismiss from Phone** button.
- **Tactile Remote Control** — Circular D-pad with haptic feedback, Back/Home/Apps/Sleep buttons, live volume slider, mute toggle, and media controls.
- **TV App Launcher** — Browse, search, and launch any installed TV app in one tap.
- **Live Non-DRM Screen Preview** — View throttled ~1 fps snapshots of non-DRM TV screens right on your phone.
- **Effortless QR Pairing** — Built-in Google Play Services QR scanner (no CameraX bloat, no camera permission prompt). Automatically stores both the Tailscale IP and MagicDNS hostname so pairing survives restarts and IP changes.

---

## Quick Setup

1. Install the official **Tailscale** app on your phone and sign in.
2. Download and install **`TvSentinel-Phone.apk`** from the [latest release](https://github.com/gauravrajpurohit110-star/tvsentinel-phone/releases/latest).
3. Open **TvSentinel** on your TV, then open **TvSentinel Phone** and tap **Scan TV QR Code**.
   - Both **Step 1** (Tailscale login) and **Step 2** (permanent pair QR) work straight from the in-app scanner.
4. Once paired, your phone reconnects automatically with WebSocket live updates and stays linked permanently.

---

## Tech Stack
- **Mobile App:** Kotlin, Material 3 (OLED dark UI), OkHttp (REST + WebSocket with exponential-backoff reconnect & IP/MagicDNS fallback)
- **QR Scanning:** Google Play Services Code Scanner (`play-services-code-scanner`)
- **Cloud Build:** GitHub Actions (lightweight pure-Kotlin APK published directly to GitHub Releases)

---

**Developed by [Gaurav Rajpurohit](https://github.com/gauravrajpurohit110-star)** • [LinkedIn](https://www.linkedin.com/in/gaurav-rajpurohit-2795a53b7)
