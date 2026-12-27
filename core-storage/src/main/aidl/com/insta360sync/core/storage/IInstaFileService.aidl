package com.insta360sync.core.storage;

import android.os.ParcelFileDescriptor;
import com.insta360sync.core.storage.RemoteFileParcel;

/**
 * Privileged AIDL service executed inside Shizuku's shell UID (2000) process.
 * Uses ParcelFileDescriptor for zero-copy streaming of multi-GB Insta360 X6 .insv files.
 */
interface IInstaFileService {
    void destroy() = 16777114;

    List<String> discoverGalleryDirs(String packageFilesRoot) = 1;
    List<RemoteFileParcel> listFilesRecursive(String galleryDir, String packageFilesRoot) = 2;
    ParcelFileDescriptor openForRead(String absolutePath) = 3;
    ParcelFileDescriptor openForWrite(String absolutePath, boolean append) = 4;
    boolean renameFile(String fromPath, String toPath) = 5;
    boolean deleteFile(String absolutePath) = 6;
    boolean exists(String absolutePath) = 7;
    long getFileSize(String absolutePath) = 8;
    long getLastModified(String absolutePath) = 9;
    long getAvailableBytes(String path) = 10;
    String computeMd5(String absolutePath) = 11;
    boolean forceStopInsta360() = 12;
}
