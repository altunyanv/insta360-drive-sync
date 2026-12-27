package com.insta360sync.core.storage.shizuku

import android.os.ParcelFileDescriptor
import android.os.StatFs
import androidx.annotation.Keep
import com.insta360sync.core.storage.IInstaFileService
import com.insta360sync.core.storage.RemoteFileParcel
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest
import kotlin.system.exitProcess

/**
 * Executed in a privileged Shizuku process (ADB shell UID 2000) so it has direct POSIX
 * read/write/delete access to /storage/emulated/0/Android/data/com.arashivision.insta360akiko/.
 */
@Keep
class InstaFileUserService : IInstaFileService.Stub() {

    override fun destroy() {
        exitProcess(0)
    }

    override fun discoverGalleryDirs(packageFilesRoot: String): List<String> {
        val root = File(packageFilesRoot)
        if (!root.exists() || !root.isDirectory) return emptyList()

        val found = linkedSetOf<String>()

        // Standard location used across X6, X5, X4, X3, X2, ONE R, GO, Ace:
        // /storage/emulated/0/Android/data/com.arashivision.insta360akiko/files/Insta360OneR/galleryOriginal
        val defaultDir = File(root, "Insta360OneR/galleryOriginal")
        if (defaultDir.exists() && defaultDir.isDirectory) {
            found += defaultDir.absolutePath
        }

        // Also scan any sibling camera/app subdirectories under files/ (max depth 3)
        root.walkTopDown()
            .maxDepth(3)
            .filter { it.isDirectory && it.name.equals("galleryOriginal", ignoreCase = true) }
            .forEach { found += it.absolutePath }

        return found.toList()
    }

    override fun listFilesRecursive(
        galleryDir: String,
        packageFilesRoot: String
    ): List<RemoteFileParcel> {
        val dir = File(galleryDir)
        if (!dir.exists() || !dir.isDirectory) return emptyList()

        val basePrefix = File(packageFilesRoot).absolutePath.trimEnd('/') + "/"
        val results = ArrayList<RemoteFileParcel>()

        dir.walkTopDown()
            .onEnter { sub -> !sub.name.startsWith(".") }
            .filter { file ->
                file.isFile &&
                    !file.name.startsWith(".") &&
                    !file.name.endsWith(".part", ignoreCase = true) &&
                    !file.name.endsWith(".tmp", ignoreCase = true)
            }
            .forEach { file ->
                val abs = file.absolutePath
                val rel = if (abs.startsWith(basePrefix)) {
                    abs.removePrefix(basePrefix)
                } else {
                    file.name
                }
                results.add(
                    RemoteFileParcel(
                        absolutePath = abs,
                        relativePath = rel,
                        fileName = file.name,
                        sizeBytes = file.length(),
                        lastModifiedMs = file.lastModified()
                    )
                )
            }

        return results
    }

    override fun openForRead(absolutePath: String): ParcelFileDescriptor {
        val file = File(absolutePath)
        require(file.exists() && file.isFile) { "File does not exist: $absolutePath" }
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun openForWrite(absolutePath: String, append: Boolean): ParcelFileDescriptor {
        val file = File(absolutePath)
        file.parentFile?.let { parent ->
            if (!parent.exists()) {
                parent.mkdirs()
            }
        }
        val flags = ParcelFileDescriptor.MODE_WRITE_ONLY or
            ParcelFileDescriptor.MODE_CREATE or
            if (append) ParcelFileDescriptor.MODE_APPEND else ParcelFileDescriptor.MODE_TRUNCATE
        return ParcelFileDescriptor.open(file, flags)
    }

    override fun renameFile(fromPath: String, toPath: String): Boolean {
        val src = File(fromPath)
        val dst = File(toPath)
        if (!src.exists()) return false
        dst.parentFile?.let { parent ->
            if (!parent.exists()) parent.mkdirs()
        }
        if (dst.exists()) {
            dst.delete()
        }
        return src.renameTo(dst)
    }

    override fun deleteFile(absolutePath: String): Boolean {
        val file = File(absolutePath)
        return !file.exists() || file.delete()
    }

    override fun exists(absolutePath: String): Boolean = File(absolutePath).exists()

    override fun getFileSize(absolutePath: String): Long {
        val file = File(absolutePath)
        return if (file.exists() && file.isFile) file.length() else -1L
    }

    override fun getLastModified(absolutePath: String): Long {
        val file = File(absolutePath)
        return if (file.exists()) file.lastModified() else 0L
    }

    override fun getAvailableBytes(path: String): Long {
        var target = File(path)
        while (!target.exists() && target.parentFile != null) {
            target = target.parentFile!!
        }
        return try {
            val stat = StatFs(target.absolutePath)
            stat.availableBytes
        } catch (_: Throwable) {
            -1L
        }
    }

    override fun computeMd5(absolutePath: String): String {
        val file = File(absolutePath)
        require(file.exists() && file.isFile) { "File not found for MD5: $absolutePath" }
        val digest = MessageDigest.getInstance("MD5")
        val buffer = ByteArray(1024 * 1024) // 1 MB buffer for fast multi-GB hashing
        FileInputStream(file).use { input ->
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    override fun forceStopInsta360(): Boolean {
        return try {
            val process = ProcessBuilder(
                "am",
                "force-stop",
                INSTA360_PACKAGE_NAME
            ).redirectErrorStream(true).start()
            process.waitFor() == 0
        } catch (_: Throwable) {
            false
        }
    }

    companion object {
        const val INSTA360_PACKAGE_NAME = "com.arashivision.insta360akiko"
    }
}
