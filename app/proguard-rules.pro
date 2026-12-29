# Keep standalone InstaFileDaemon spawned via app_process
-keep class com.insta360sync.core.storage.daemon.InstaFileDaemon { *; }
-keep class com.insta360sync.core.storage.daemon.InstaFileDaemon$** { *; }

# Keep embedded Wireless ADB, Conscrypt TLS 1.3, and X.509 cert generator
-keep class io.github.muntashirakon.adb.** { *; }
-keep class org.conscrypt.** { *; }
-keep class android.sun.security.** { *; }
-keep class com.insta360sync.pairing.PairingReplyReceiver { *; }

# Keep Kotlinx Serialization generated serializers & DTOs
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.insta360sync.**$$serializer { *; }
-keepclassmembers class com.insta360sync.** {
    *** Companion;
}
-keepclasseswithmembers class com.insta360sync.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# Keep WorkManager HiltWorker & generated AssistedFactory classes under R8
-keep class com.insta360sync.core.sync.ClipTransferWorker { *; }
-keep class com.insta360sync.core.sync.ClipTransferWorker_** { *; }
-keep class * extends androidx.work.CoroutineWorker {
    public <init>(...);
}

# Suppress benign optional warnings from OkHttp / BouncyCastle / Conscrypt / Sun Security
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
-dontwarn android.sun.security.**
-dontwarn javax.naming.**
