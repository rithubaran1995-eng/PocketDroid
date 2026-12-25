# PocketDroid R8 rules

# Keep line numbers and source filenames for readable crash stack traces.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# Prevent cross-package IllegalAccessError bugs on AGP 9 / R8 repackaging.
-dontrepackage

# Keep kotlinx.serialization models used in JSON backup/bundle manifests.
-keepclassmembers class com.example.pocketdroid.** {
    *** Companion;
}
-keep,includedescriptorclasses class com.example.pocketdroid.data.BackupManifest$$serializer { *; }
-keep,includedescriptorclasses class com.example.pocketdroid.data.BackupOperations$$serializer { *; }
-keep,includedescriptorclasses class com.example.pocketdroid.runtime.RuntimeBundleManifest$$serializer { *; }
-if @kotlinx.serialization.Serializable class **
-keepclassmembers class <1> {
    static <1>$Companion Companion;
}
-if @kotlinx.serialization.Serializable class ** {
    public static ** serializer(...);
}
-keepclasseswithmembers class <1> {
    public static ** serializer(...);
}

# Apache Commons Compress occasionally references optional codec classes dynamically.
-dontwarn org.tukaani.xz.**
-dontwarn com.github.luben.zstd.**
-dontwarn org.brotli.dec.**
