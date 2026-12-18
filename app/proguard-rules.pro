# Release builds remove code that is never used (most of the size is the extended Material
# icon set and library classes the app doesn't touch). Nothing is renamed, so crash logs stay
# readable and anything found by name at run time is still there under its own name.
-dontobfuscate
-keepattributes Signature, InnerClasses, EnclosingMethod, *Annotation*, Exceptions

# JSON models: Gson fills and reads their fields by reflection, so to the shrinker a field that
# is only sent to the server looks unused.
-keep class com.thesis.lumine.data.model.** { *; }
-keepclassmembers class * { @com.google.gson.annotations.SerializedName <fields>; }
-keep class * extends com.google.gson.reflect.TypeToken
-keep class * implements com.google.gson.TypeAdapterFactory
-keep class * implements com.google.gson.JsonSerializer
-keep class * implements com.google.gson.JsonDeserializer

# Retrofit builds the API from these interfaces and needs their generic return types.
-keep interface com.thesis.lumine.data.api.** { *; }
-keep,allowshrinking interface retrofit2.Call
-keep,allowshrinking class retrofit2.Response
-keep,allowshrinking class kotlin.coroutines.Continuation

# Unity and its plugins: the native engine calls into these classes by name, and the app
# reaches UnityPlayer by reflection (see UnityBridge and ARScreen).
-keep class com.unity3d.** { *; }
-keep class com.unity.** { *; }
-keep class bitter.jnibridge.** { *; }
-keep class org.fmod.** { *; }
-keep class com.google.androidgamesdk.** { *; }
-keep class com.google.ar.** { *; }

# MediaPipe: its native library creates and calls Java classes by name, and its settings
# travel as protobuf messages whose fields are found by reflection.
-keep class com.google.mediapipe.** { *; }
-keep class com.google.protobuf.** { *; }
-keepclassmembers class * extends com.google.protobuf.GeneratedMessageLite { <fields>; }
-keep class com.google.common.flogger.** { *; }

# Encrypted storage for the login session (Tink, used by EncryptedSharedPreferences).
-keep class com.google.crypto.tink.** { *; }

# Classes named in library code paths the app never takes; they aren't on Android.
-dontwarn javax.annotation.**
-dontwarn javax.lang.model.**
-dontwarn com.google.auto.value.**
-dontwarn com.google.errorprone.annotations.**
-dontwarn org.checkerframework.**
-dontwarn org.bouncycastle.**
-dontwarn org.conscrypt.**
-dontwarn org.openjsse.**
# Tink's key downloader (Google API client, Joda-Time) and MediaPipe's profiler and graph
# templates: optional parts whose own dependencies aren't in the app.
-dontwarn com.google.api.client.http.**
-dontwarn org.joda.time.**
-dontwarn com.google.mediapipe.proto.CalculatorProfileProto$CalculatorProfile
-dontwarn com.google.mediapipe.proto.GraphTemplateProto$CalculatorGraphTemplate
