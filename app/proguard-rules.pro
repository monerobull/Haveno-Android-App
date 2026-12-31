# Payment account details are read through protobuf descriptors, which find the generated accessors by name.
-keep class * extends com.google.protobuf.GeneratedMessage { *; }
-keep class * extends com.google.protobuf.GeneratedMessage$Builder { *; }
-keep class * implements com.google.protobuf.ProtocolMessageEnum { *; }
-dontwarn org.apache.commons.compress.**
-dontwarn org.tukaani.xz.**
-dontwarn com.github.luben.zstd.**
-dontwarn org.brotli.dec.**
-dontwarn org.objectweb.asm.**
-dontwarn javax.annotation.**
# The native part of Tor looks for these by name.
-keep class org.torproject.jni.** { *; }
