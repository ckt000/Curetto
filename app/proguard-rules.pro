# Preserve annotation/generic metadata required by kotlinx.serialization, Hilt, and Room 3.
# Hilt, Room 3, Media3, and kotlinx.serialization ship consumer ProGuard rules inside their AARs;
# avoid blanket package keep rules so R8 full mode can shrink and optimize unused code.
-keepattributes *Annotation*, InnerClasses, EnclosingMethod, Signature, Exceptions

# WorkManager persists the worker class name in its own database and resolves it by name on
# every process start, so the name must survive obfuscation. CurettoApplication supplies a
# HiltWorkerFactory, so the constructor is never reached reflectively and the rule could be
# narrowed to `-keepnames class ...ScanWorker`. It is deliberately left broad until a minified
# release build has been verified on a device.
-keep class app.curetto.player.core.scanner.ScanWorker { *; }

# Keep Media3 optional annotation warnings quiet.
-dontwarn org.checkerframework.**
-dontwarn com.google.errorprone.annotations.**

# Add-on contract models are exchanged with companion packages via kotlinx.serialization.
# `-keep class ... { *; }` already keeps every member, so a -keepclassmembers rule for the same
# package adds nothing.
-keep class app.curetto.addon.api.** { *; }
-keep,allowobfuscation,allowshrinking class kotlinx.serialization.** { *; }
