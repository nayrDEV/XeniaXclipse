# Preserve JNI-bound classes and inner structures in :emulator-core
-keep class xendroid.** { *; }
-keepclassmembers class xendroid.** { *; }

# Preserve kotlinx.serialization models
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.SerializationKt
-keepclassmembers class com.xeniaxclipse.emu.driver.** {
    *** Companion;
    kotlinx.serialization.KSerializer serializer();
}
-keepclassmembers class com.xeniaxclipse.emu.library.** {
    *** Companion;
    kotlinx.serialization.KSerializer serializer();
}
-keep,includedescriptorclasses class com.xeniaxclipse.emu.driver.**$$serializer { *; }
-keep,includedescriptorclasses class com.xeniaxclipse.emu.library.**$$serializer { *; }
