# Keep InstaFileDaemon entry point launched via app_process
-keep class com.insta360sync.core.storage.daemon.InstaFileDaemon { *; }
-keep class com.insta360sync.core.storage.daemon.InstaFileDaemon$** { *; }
-keep class io.github.muntashirakon.adb.** { *; }
-keep class org.conscrypt.** { *; }
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn sun.security.**
