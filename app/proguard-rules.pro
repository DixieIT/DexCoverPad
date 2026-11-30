-keep class com.example.dex_touchpad.IMouseControl { *; }
-keep class com.example.dex_touchpad.IMouseControl$* { *; }
-keep class com.example.dex_touchpad.IMouseControl$Stub { *; }

# JNI bindings: native symbols are resolved by class/method name
-keep class com.example.dex_touchpad.services.MouseNative { *; }
# Instantiated reflectively by Shizuku
-keep class com.example.dex_touchpad.services.ShizukuUserService { <init>(...); *; }
