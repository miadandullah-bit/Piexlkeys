# Pixelkeys ProGuard / R8 rules

# Room database generated _Impl classes
-keep class * extends androidx.room.RoomDatabase
-dontwarn androidx.room.paging.**

# kotlinx.serialization runtime & generated serializers
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.pixelkeys.ime.**$$serializer { *; }
-keepclassmembers class com.pixelkeys.ime.** {
    *** Companion;
}
-keepclasseswithmembers class com.pixelkeys.ime.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# Preserve enum values() / valueOf() for DataStore / Room string-to-enum deserialization
-keepclassmembers enum com.pixelkeys.ime.** {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}
