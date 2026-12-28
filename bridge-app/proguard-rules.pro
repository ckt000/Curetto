# Keep shared add-on contract models and generated serializers.
# Avoid blanket package keep rules so R8 full mode can shrink and optimize unused code.
-keepattributes *Annotation*, Signature, InnerClasses, EnclosingMethod
-keep class app.curetto.addon.api.** { *; }
-keep,allowobfuscation,allowshrinking class kotlinx.serialization.** { *; }
