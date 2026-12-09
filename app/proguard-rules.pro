# Shrink only: no renaming, so reflection-based loading cannot break.
-dontobfuscate

# our own code
-keep class com.ctgplay.app.** { *; }

# FFmpeg decoder extension (JNI) and media3 decoder base classes
-keep class io.github.anilbeesetti.nextlib.** { *; }
-keep class androidx.media3.decoder.** { *; }
-keepclasseswithmembernames class * { native <methods>; }

# optional / platform classes that libraries mention but that are not always present
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
-dontwarn javax.annotation.**
-dontwarn com.google.re2j.**
-dontwarn org.jspecify.**
