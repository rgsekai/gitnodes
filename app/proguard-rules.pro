# Keep AndroidX WebKit & Biometric classes
-keep class androidx.webkit.** { *; }
-dontwarn androidx.webkit.**
-keep class androidx.biometric.** { *; }
-dontwarn androidx.biometric.**

# Keep GitNodes configuration and update checker models
-keep class moe.rgsekai.gitnodes.config.** { *; }
-keep class moe.rgsekai.gitnodes.updates.** { *; }
