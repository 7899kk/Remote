# Shrink and rename every class, then re-add only what Android and the libraries read by name.
-keepattributes Signature,InnerClasses,EnclosingMethod,*Annotation*,AnnotationDefault

# Kotlin metadata is needed for reflection-free coroutines and Compose.
-keep class kotlin.Metadata { *; }
-keepclassmembers class **$WhenMappings { <fields>; }

# App entry points that the system starts by name.
-keep class dev.signal.remote.RemoteApplication { *; }
-keep class dev.signal.remote.MainActivity { *; }
-keep class dev.signal.remote.service.RemoteConnectionService { *; }

# AndroidX Security reads the master key alias from the keystore.
-keep class androidx.security.crypto.** { *; }

# OkHttp and Okio ship their own rules; silence the optional platforms we do not use.
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
-dontwarn org.slf4j.**
