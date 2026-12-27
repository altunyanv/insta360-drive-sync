# Insta360 Drive Sync (Android)

An open-source Android gallery & Google Drive sync manager for **Insta360 X6** (plus X5, X4, X3, X2, Ace, and GO series) local app storage — **without requiring root**.

## Why This Exists

On Android 11–16+, the official Insta360 app stores downloaded raw footage inside external app-private storage:

```text
/storage/emulated/0/Android/data/com.arashivision.insta360akiko/files/Insta360OneR/galleryOriginal/
```

Android Scoped Storage hides `Android/data/` from standard file managers and cloud sync apps, leaving users locked into paid Insta360+ Cloud.

**Insta360 Drive Sync** solves this cleanly using:
- **Shizuku AIDL `UserService` (`uid=2000`, no root):** Direct `ParcelFileDescriptor` streaming of multi-GB X6 `.insv` clips (8K/30fps ≈ 0.94 GB/min) with zero extra disk copies.
- **Clip-Aware Bundling:** Automatically groups Insta360 X6 single-file `.insv` + `.lrv` preview proxies, FreeFrame `PRO_VID_` + `PRO_LRV_`, 360° `.insp` + `.dng` RAW pairs, and legacy dual-lens X3/X2 (`_00_` + `_10_` + `_01_`) clips into atomic units.
- **Zero-Recompile Google Drive OAuth + Folder Picker:** Uses RFC 8252 loopback OAuth 2.0 PKCE with your own free Google Cloud **Desktop app** `client_secret_*.json` (works directly in any pre-built APK with no SHA-1 matching) and lets you browse, create, or paste any designated Google Drive upload directory.
- **Resumable Google Drive REST v3 Engine:** 8 MB chunked resumable uploads with persisted session URIs & offset probing, plus `Range`-header resumable downloads.
- **Read-Only Safe Mode + Verified Offload:** Safe Mode is **ON by default** so you can browse and upload X6 clips with zero risk of local deletion. When disabled, Offload requires an explicit confirmation dialog AND a fresh remote Drive check (`trashed=false`, exact size & MD5 match) on every file in the clip bundle before deleting anything.

---

## Quick Start (Pre-Built V1 APK)

### 1. Enable Shizuku (Unrooted Android 11–16+)
1. Install **Shizuku** on your phone.
2. Enable **Developer Options → Wireless Debugging** and pair/start Shizuku.
3. Open **Insta360 Drive Sync → Settings → Grant / Reconnect**.
4. Tap **Gallery → Scan** to see your local Insta360 X6 clips right away (read-only).

### 2. Connect Google Drive & Pick Your Upload Folder (2 Minutes, No Recompile)
1. Open [Google Cloud Console](https://console.cloud.google.com/) → create a project → enable **Google Drive API**.
2. Open **Google Auth Platform → Audience / OAuth consent screen** → choose **External** → leave in **Testing** → add your own Gmail address under **Test users**.
3. Open **Clients → Create Client** → select **Desktop app** → create → click **Download JSON** (`client_secret_....json`) and copy/download that JSON to your phone.
4. In **Insta360 Drive Sync → Settings**:
   - Tap **Import `client_secret_*.json`** (or paste Client ID & Secret).
   - Tap **Connect Drive** → approve in your browser (click *Advanced → Continue* for your own unverified personal test app) → return to the app.
   - Tap **Choose Drive Folder** to browse your Google Drive, create a folder (e.g. `Insta360 X6`), or paste any Drive folder link.
5. In **Gallery**, tap any clip (or long-press to select multiple clips) and tap **Upload to Drive**.

---

## Building From Source

```bash
./gradlew test assembleDebug
```
Output APK: `app/build/outputs/apk/debug/app-debug.apk`.
