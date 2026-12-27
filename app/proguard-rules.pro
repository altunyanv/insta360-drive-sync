# Keep Shizuku AIDL UserService entry point & Parcelable
-keep class com.insta360sync.core.storage.shizuku.InstaFileUserService { *; }
-keep class com.insta360sync.core.storage.IInstaFileService { *; }
-keep class com.insta360sync.core.storage.IInstaFileService$** { *; }
-keep class com.insta360sync.core.storage.RemoteFileParcel { *; }
-keep class rikka.shizuku.** { *; }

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

# Keep WorkManager HiltWorker constructors
-keep class com.insta360sync.core.sync.ClipTransferWorker { *; }

# Suppress benign optional OkHttp / Coroutines warnings
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
