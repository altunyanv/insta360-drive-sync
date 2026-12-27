# Insta360 Drive Sync (Android)

An open-source Android gallery & Google Drive sync manager for **Insta360 X6** (as well as X5, X4, X3, X2, Ace, and GO series) local app storage — **without requiring root**.

## Why This Exists

On Android 11–16+, the official Insta360 app stores downloaded raw footage inside external app-private storage:

```text
/storage/emulated/0/Android/data/com.arashivision.insta360akiko/files/Insta360OneR/galleryOriginal/
```

Android Scoped Storage hides `Android/data/` from standard file managers and cloud sync apps, leaving users locked into paid Insta360+ Cloud.

**Insta360 Drive Sync** solves this cleanly using:
- **Shizuku AIDL `UserService` (`uid=2000`, no root):** Direct `ParcelFileDescriptor` streaming of multi-GB X6 `.insv` clips (8K/30fps ≈ 0.94 GB/min) with zero extra disk copies.
- **Clip-Aware Bundling:** Automatically groups Insta360 X6 single-file `.insv` + `.lrv` preview proxies, FreeFrame `PRO_VID_` + `PRO_LRV_`, 360° `.insp` + `.dng` RAW pairs, and legacy dual-lens X3/X2 (`_00_` + `_10_` + `_01_`) clips into atomic units.
- **Resumable Google Drive REST v3 Engine:** 8 MB chunked resumable uploads with persisted session URIs, `Range`-header resumable downloads, and narrow `drive.file` OAuth scope.
- **Verified Offload & Atomic Restore:** Local raw files are **never deleted** until every file in the clip passes a fresh remote Drive check (`trashed=false`, matching size & MD5). Restores download to `.part` staging files, verify MD5, and atomically rename into `galleryOriginal/`.
- **Offline Preview Cache:** Extracts lightweight WebP thumbnails from `.lrv` proxies before offloading so cloud-only clips stay visually browsable.

---

## Architecture

```text
insta360-drive-sync/
├── core-model/      # Domain models (MediaClip, ClipFile, SyncState, TransferProgress)
├── core-media/      # Insta360 X6 / X5 / X4 / X3 filename parser & atomic clip bundler
├── core-storage/    # InstaStorageBridge + Shizuku AIDL IInstaFileService (ParcelFileDescriptor I/O)
├── core-database/   # Room catalog & resumable transfer sessions + DataStore settings
├── core-drive/      # Google Drive REST API v3 chunked resumable uploader & Range downloader
├── core-sync/       # SyncOrchestrator (MD5 offload verification, atomic restore) + WorkManager FGS
└── app/             # Jetpack Compose Material 3 UI, Hilt DI, AppAuth OAuth 2.0 PKCE
```

---

## Setup Guide

### 1. Build the APK
```bash
./gradlew test assembleDebug
```
The debug APK is written to `app/build/outputs/apk/debug/app-debug.apk`.

### 2. Enable Shizuku (Unrooted Android 11–16+)
1. Install **Shizuku** on your phone.
2. Enable **Developer Options → Wireless Debugging** and pair/start Shizuku once.
3. Open **Insta360 Drive Sync → Settings → Grant / Reconnect**.
4. *(Note: On unrooted Android, Shizuku stops when your phone reboots. Restart Shizuku after a reboot — paused resumable uploads/downloads resume from their exact byte offset.)*

### 3. Configure Google Drive OAuth (`drive.file` scope)
Because this is a personal/open-source sideloaded APK, bring your own free Google Cloud OAuth Client ID (no Google CASA audit needed because only the narrow `drive.file` scope is requested):

1. Open [Google Cloud Console](https://console.cloud.google.com/) → create a project → enable **Google Drive API**.
2. Configure **OAuth consent screen** (External → Testing → add your own Google account as a Test User, scope: `.../auth/drive.file`).
3. Create an **OAuth 2.0 Client ID** of type **Android** with:
   - Package name: `com.insta360sync`
   - SHA-1 signing certificate fingerprint (from `./gradlew signingReport`)
4. Either:
   - Paste the Client ID directly inside the app under **Settings → Google Android OAuth Client ID**, **or**
   - Put it in a local `oauth.properties` file (gitignored) before building:
     ```properties
     GOOGLE_OAUTH_CLIENT_ID=your-client-id.apps.googleusercontent.com
     GOOGLE_OAUTH_REDIRECT_SCHEME=com.googleusercontent.apps.your-client-id-prefix
     ```

---

## Important Boundaries

- **Raw footage vs. in-app edit timelines:** Restoring raw files back into `galleryOriginal/` makes clips immediately editable in the Insta360 app (tap **Reload Insta360 App** in the banner/Settings or restart Insta360). Unfinished in-app edit keyframes live in `/data/data/com.arashivision.insta360akiko/` (inaccessible without root), so this app syncs raw footage rather than unfinished Insta360 edit projects.
