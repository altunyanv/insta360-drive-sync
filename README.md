# Insta360 Drive Sync (Android)

An open-source Android gallery & Google Drive sync manager for **Insta360 X6** (plus X5, X4, X3, X2, Ace, and GO series) local app storage — **no root and no external Shizuku app required**.

## Why This Exists

On Android 11–16+, the official Insta360 app stores downloaded raw footage inside external app-private storage:

```text
/storage/emulated/0/Android/data/com.arashivision.insta360akiko/files/Insta360OneR/galleryOriginal/
```

Android Scoped Storage hides `Android/data/` from standard file managers and cloud sync apps, leaving users locked into paid Insta360+ Cloud.

**Insta360 Drive Sync (V2)** solves this cleanly in **one self-contained APK**:
- **Built-In Wireless Debugging Helper (No Shizuku App):** Pairs once directly inside this app via an inline notification reply, launches our own lightweight token-authenticated `127.0.0.1` helper daemon (`InstaFileDaemon`), and immediately disconnects ADB so you can **turn Wireless Debugging OFF** right away.
- **Clip-Aware Bundling:** Automatically groups Insta360 X6 single-file `.insv` + `.lrv` preview proxies, FreeFrame `PRO_VID_` + `PRO_LRV_`, 360° `.insp` + `.dng` RAW pairs, and legacy dual-lens X3/X2 (`_00_` + `_10_` + `_01_`) clips into atomic units.
- **Zero-Recompile Google Drive OAuth + Folder Picker:** Import your free Google Cloud **Desktop app** `client_secret_*.json` directly in Settings, connect via loopback PKCE, and pick or create your designated Google Drive upload directory.
- **Resumable Google Drive REST v3 Engine:** 8 MB chunked resumable uploads with O(1) byte-offset resume, `Range`-header resumable downloads, and offline WebP thumbnail cache.
- **Read-Only Safe Mode + Verified Offload:** Safe Mode is **ON by default** so you can safely scan and upload X6 clips without deleting anything locally. When disabled, Offload requires a confirmation dialog AND a fresh remote Drive check (`trashed=false`, exact size & MD5 match) on every file in the clip bundle before deleting anything.

---

## Quick Start (V2 Self-Contained APK)

### 1. One-Time Gallery Access Setup (No Shizuku Needed!)
1. Make sure your phone is connected to **Wi-Fi** and **Developer options** is enabled (*Settings → About phone → tap Build number 7 times*).
2. Open **Insta360 Drive Sync** (allow **Notifications** when prompted) → tap **Pair This Phone** (or **Settings → Pair via Notification**).
3. In Developer options, switch **Wireless debugging** **ON**, tap **Wireless debugging**, then tap **Pair device with pairing code**.
4. Pull down the notification shade → tap **Enter pairing code** on **Insta360 Drive Sync's** notification → enter the 6-digit code.
5. Wait ~2 seconds for **"Insta360 Gallery Access Ready!"** — you can now **turn Wireless Debugging OFF** (our local helper keeps running until your phone reboots).
6. *(After a phone reboot: no re-pairing needed — toggle Wireless debugging ON briefly, open the app, tap **Reconnect**, then turn Wireless debugging back OFF.)*

### 2. Connect Google Drive & Pick Your Upload Folder
1. In [Google Cloud Console](https://console.cloud.google.com/), create a project → enable **Google Drive API**.
2. Under **Google Auth Platform → Audience**, choose **External** (leave in **Testing**) and add your Gmail address under **Test users**.
3. Under **Clients → Create Client**, choose **Desktop app** → click **Download JSON** (`client_secret_....json`) and copy it to your phone.
4. In **Insta360 Drive Sync → Settings**: tap **Import `client_secret_*.json` → Connect Drive → Choose Drive Folder**.
5. In **Gallery**, tap any clip (or long-press to multi-select) and tap **Upload to Drive**.

---

## Building From Source

```bash
./gradlew test assembleRelease
```
Output APK: `app/build/outputs/apk/release/app-release.apk`.
