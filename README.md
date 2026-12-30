# XGate Android

[![Security CI](https://github.com/AliSalehiH2/XGate-Android/actions/workflows/ci.yml/badge.svg)](https://github.com/AliSalehiH2/XGate-Android/actions/workflows/ci.yml)
[![Release](https://img.shields.io/github/v/release/AliSalehiH2/XGate-Android?color=10A86E)](https://github.com/AliSalehiH2/XGate-Android/releases/latest)
[![License: MIT](https://img.shields.io/badge/License-MIT-blue.svg)](LICENSE)
[![Play Protect](https://img.shields.io/badge/Play%20Protect-Clean%20(v1.6.1%2B)-10A86E)](https://github.com/AliSalehiH2/XGate-Android/releases/latest)

Play-Safe Kotlin + Jetpack Compose Android VPN client built on **Xray-core (`libv2ray.aar`)** and **hev-socks5-tunnel** — inspired by the clean separation of `v2rayN` and `v2rayNG`.

> Windows companion app: **[XGate](https://github.com/AliSalehiH2/XGate)**  
> **Global Open-Source Edition:** Contains no built-in servers or personal endpoints. Bring your own subscription link or node URI, and update checks use GitHub Releases directly over verified HTTPS.

## Screenshots

<p align="center">
  <img src="docs/screenshots/android-vpn.png" alt="XGate Android VPN Screen" width="250" />&nbsp;&nbsp;&nbsp;
  <img src="docs/screenshots/android-connecting.png" alt="XGate Android Connecting Animation" width="250" />&nbsp;&nbsp;&nbsp;
  <img src="docs/screenshots/android-nodes.png" alt="XGate Android Nodes List" width="250" />
</p>

*Real Android 15 emulator captures from `XGate-Android-1.6.2-PlaySafe.apk` using placeholder addresses (`0.0.0.0` / `example.com`).*

## Features
- **Play-Safe Minimal Permissions:** Only `INTERNET`, `ACCESS_NETWORK_STATE`, `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_SPECIAL_USE`, and `POST_NOTIFICATIONS` (+ standard AndroidX `DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION`).
- **IPv6 Leak Protection:** Captures `::/0` into the VPN TUN alongside `0.0.0.0/0` so dual-stack 4G/5G/Wi-Fi IPv6 traffic never bypasses the tunnel.
- **Android Keystore AES-256-GCM Storage:** Subscription URLs, UUIDs, and Shadowsocks keys are encrypted at rest via `AndroidKeyStore` (zero extra dependencies, seamless migration from legacy prefs).
- **Hardened Widget Broadcasts:** Exported AppWidget receivers remove custom actions from `<intent-filter>` and verify a private per-install `SecureRandom` token in constant time so third-party apps cannot toggle or tamper with the VPN.
- **Browser-Only Update Checker:** Queries GitHub Releases over standard HTTPS (`OkHttp` with system CA roots) and opens the release page in the user's browser via `Intent.ACTION_VIEW` — never downloads or installs APKs inside the app.
- **Smart Iran Bypass:** Bundled `Chocolate4U/Iran-v2ray-rules` geo databases, IP-based `geoip:ir` bypass, anti-sinkhole `expectIPs` with DoH fallback (`1.1.1.1` / `8.8.8.8`), and QUIC (`UDP:443`) blocking.
- **Battery-Smart Self-Healing:** Pauses stats/widgets when screen is off, skips redundant probes while traffic flows, and guards node reloads with a coroutine `Mutex`.
- **Protocols:** `VLESS` (Reality/TLS/`ws`/`httpupgrade`/`grpc`/`xhttp`, Xray 26+ `pcs`/`vcn`), `Shadowsocks` (incl. `2022-blake3-*`), `Trojan`, and `VMess` — strict port validation (`1..65535`) and `https://`-only subscription links by default.
- **UI:** Matte obsidian Compose UI with `0.5.dp` OLED hairlines, horizontal Iran tricolour bezel, horizontal Lion & Sun flag badge, and GPU `graphicsLayer` Persian Shamsa astrolabe + Lion & Sun connecting reveal.
- **Extras:** Home screen widgets (`2×1` & `4×2`), Quick Settings tile, curated Iranian app split-tunneling (`<queries>`).

## Security & Checker Results
- **Google Play Protect:** Confirmed clean / unflagged on user device test (`v1.6.1+`).
- **Stripped high-risk flags:** No `REQUEST_INSTALL_PACKAGES`, no `QUERY_ALL_PACKAGES`, no `RECEIVE_BOOT_COMPLETED`, no `FileProvider`, `usesCleartextTraffic=false`, `allowBackup=false`, no `trustAll` SSL bypass, R8 minified & resource-shrunk.
- **Zero bundled servers or telemetry:** No hardcoded server IPs, credentials, analytics SDKs, or personal domains.
- **Verify builds yourself:** Check APK permissions via `aapt2 dump permissions`, compare published SHA-256 checksums on each release, or scan directly on [VirusTotal](https://www.virustotal.com/).

## Build
Requirements: **JDK 21**, **Android SDK (API 35)**, and **Gradle 8.11+**.

1. Place `libv2ray.aar` and `hev-socks5-tunnel.aar` inside `app/libs/`.
2. For signed release builds, set environment variables `XGATE_KS_PATH`, `XGATE_KS_PASS` (and optional `XGATE_KEY_ALIAS`, `XGATE_KEY_PASS`), or create an untracked `keystore.properties` in the project root.

```bash
gradle testDebugUnitTest assembleRelease
```

## Contributors
- **[@AliSalehiH2](https://github.com/AliSalehiH2)** — Creator & Maintainer

## License
MIT License — see [LICENSE](LICENSE).
