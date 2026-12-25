# OkHttp ships its own consumer rules. Keep line numbers for crash reports.
-keepattributes SourceFile,LineNumberTable
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**

# 2.4 terminal: libtermux.so binds JNI by class/method name (Java_com_termux_terminal_JNI_*)
-keep class com.termux.terminal.JNI { native <methods>; }
-keepclasseswithmembernames class com.termux.** { native <methods>; }
