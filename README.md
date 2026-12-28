# TvSentinel Phone

Lightweight companion Android app (zero `tsnet` bloat — connects via the standard Tailscale app on your phone) for monitoring and controlling **TvSentinel TV**.

## Tabs
- **Monitor**: screen on/standby, currently open app (with DRM indicator), now playing media + quick Play/Pause, RAM/storage bars, uptime, volume, active TV permissions.
- **Popup**: send **Sticky Popup (OK button)** or **Auto-Hide Banner (10s)** with optional chime & read-aloud TTS, preset chips, remote dismiss, and live **read-receipt** confirmation (`✓ OK pressed at HH:MM:SS`).
- **Remote**: tactile circular D-pad with haptic feedback, Back/Home/Apps/Sleep, Volume slider + Mute/Vol±, Media controls.
- **Apps**: live search + launch installed TV apps.
- **Screen**: on-demand 1 fps non-DRM live screen preview.

## First-Time QR Pairing (Permanent via Tailscale)
1. Open **TvSentinel** on your TV — a full-screen QR code appears automatically.
2. Open **TvSentinel Phone** and tap **Scan TV QR Code** (built-in Google Play Services QR scanner, zero camera permission prompt).
   - If the TV isn't signed in to Tailscale yet, **Step 1 QR** opens Tailscale approval in your browser, then the TV automatically swaps to **Step 2 Pair QR**.
   - *(Tip: If you set a reusable Tailscale Auth Key on the TV, Step 1 is skipped — only one scan needed!)*
3. Scan the **Pair QR** → Phone saves a long-lived random token + Tailscale IP + MagicDNS fallback, confirms via `POST /api/pair/confirm`, and stays permanently paired across restarts.
4. *(Recommended)* In Tailscale Admin Console, disable **Key Expiry** for your TV node so the Tailscale connection never expires.

## Cloud Build
Push this folder to GitHub → **Actions** → **Build TvSentinel Phone APK** → download `TvSentinel-Phone.apk`.
