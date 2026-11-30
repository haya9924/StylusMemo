# Add project specific ProGuard rules here.
-keepattributes *Annotation*, InnerClasses, Signature, *AnnotationDefault

# ---- Plugin system (ServiceLoader) ----
# Discovery iterates META-INF/services with ServiceLoader and instantiates each plugin through its
# no-arg constructor, so implementations must survive shrinking and keep their names/constructors.
-keep interface com.stylusmemo.app.plugin.Plugin
-keep class * implements com.stylusmemo.app.plugin.Plugin {
    public <init>();
}
# ServiceLoader registration files are resources of the plugin modules; R8 must not strip them.
-keepdirectories META-INF/services
-keep class com.stylusmemo.app.plugin.** { *; }

# Serialized models referenced by plugins / note.json must not be renamed or removed: kotlinx
# .serialization resolves them reflectively through generated serializers.
-keep class com.stylusmemo.app.model.** { *; }
-keepclassmembers class com.stylusmemo.app.model.** {
    *** Companion;
    kotlinx.serialization.KSerializer serializer(...);
}
-keepclasseswithmembers class com.stylusmemo.app.model.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# kotlinx.serialization: keep generated serializers and their synthetic constructors.
-keepclassmembers @kotlinx.serialization.Serializable class ** {
    *** Companion;
    *** INSTANCE;
    kotlinx.serialization.KSerializer serializer(...);
}
-if @kotlinx.serialization.Serializable class **
-keep class <1>$$serializer { *; }
