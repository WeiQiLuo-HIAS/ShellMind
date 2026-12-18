# ShellMind ProGuard / R8 keep rules
# 保留 ML Kit 离线中文文本识别组件与原生 JNI 入口，避免开启压缩混淆时被误裁
-keep class com.google.mlkit.** { *; }
-keep class com.google.android.gms.tasks.** { *; }
-keep class com.google.android.libraries.vision.** { *; }
-dontwarn com.google.mlkit.**
-dontwarn com.google.android.libraries.vision.**

# 保留 Shizuku 与 AIDL 接口
-keep class rikka.shizuku.** { *; }
-keep class io.github.shellmind.IShellService** { *; }
-keep class io.github.shellmind.ShellUserService { *; }
