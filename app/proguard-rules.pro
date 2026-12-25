# NovaVR release rules. Cardboard JNI rules ship with the :cardboard module
# (cardboard/consumer-rules.pro).

# NewPipe Extractor (JavaScript engine for YouTube signatures).
-keep class org.mozilla.javascript.** { *; }
-keep class org.mozilla.classfile.ClassFileWriter
-keep class org.schabi.newpipe.extractor.timeago.patterns.** { *; }
-dontwarn org.mozilla.javascript.**
-dontwarn javax.script.**
-dontwarn java.beans.**
-dontwarn jdk.dynalink.**
-dontwarn com.google.re2j.**

# LibretroDroid reads these classes from native code.
-keep class com.swordfish.libretrodroid.** { *; }

# Called from native code.
-keep class com.termux.terminal.JNI { *; }

# Shizuku starts this class by name in a process of its own.
-keep class org.novavr.app.input.shizuku.InjectorUserService { public <init>(...); }

# JSch finds its ciphers and key types by class name; the rest are optional parts not used here.
-keep class com.jcraft.jsch.** { *; }
-dontwarn com.jcraft.jsch.**
-dontwarn com.sun.jna.**
-dontwarn org.bouncycastle.**
-dontwarn org.newsclub.net.unix.**
-dontwarn org.slf4j.**
-dontwarn org.apache.logging.log4j.**
-dontwarn org.ietf.jgss.**
