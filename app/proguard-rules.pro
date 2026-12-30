# Preserve GoMobile Xray & JNI native bindings
-keep class libv2ray.** { *; }
-keep class go.** { *; }
-keep class hev.htproxy.** { *; }

# Preserve Gson-serialized models & OTA release structs
-keep class com.xgate.android.model.** { *; }
-keep class com.xgate.android.core.UpdateReleaseInfo { *; }
-keep class com.xgate.android.core.DeltaPatchInfo { *; }
-keep class com.xgate.android.widget.** { *; }

# Preserve generic signatures, annotations, and inner classes for reflection/serialization
-keepattributes Signature,InnerClasses,EnclosingMethod,*Annotation*

# Suppress benign third-party warnings
-dontwarn libv2ray.**
-dontwarn go.**
-dontwarn hev.htproxy.**
-dontwarn okhttp3.**
-dontwarn okio.**
