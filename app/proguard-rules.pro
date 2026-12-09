# Add project specific ProGuard rules here.
# By default, the flags in this file are appended to flags specified
# in the Android SDK tools/share/proguard/proguard-android.txt
# and can be edited to customize the optimization and obfuscation.

# obd-java
-keep class com.github.pires.obd.enums.** { *; }
-keep class com.github.pires.obd.commands.** { *; }
-keepclassmembers class * {
    @androidx.room.* *;
}
