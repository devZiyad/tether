# SPDX-License-Identifier: GPL-3.0-or-later
#
# R8 rules for the release build. Libraries that ship their own consumer rules (Room, Hilt, WorkManager, OkHttp,
# kotlinx.serialization, Compose) need nothing here. What does is reached by reflection:

# JavaSteam: handlers are looked up by class (`getHandler(SteamUser::class.java)`), callbacks are matched by class,
# and the protocol messages are generated protobuf classes whose fields are read by name. Keep the library whole.
-keep class in.dragonbra.javasteam.** { *; }
-keep interface in.dragonbra.javasteam.** { *; }
-keepclassmembers enum in.dragonbra.javasteam.** { *; }

# protobuf-java reads generated message fields by reflection (GeneratedMessageV3 field accessor tables).
-keep class com.google.protobuf.** { *; }
-keepclassmembers class * extends com.google.protobuf.GeneratedMessageV3 { *; }

# Optional decoders of JavaSteam (Zstandard and LZMA, used for depot downloads). Tether never downloads depots, and
# JavaSteam only loads them on that path, so their absence is expected.
-dontwarn com.github.luben.zstd.Zstd
-dontwarn org.tukaani.xz.LZMAInputStream

# Stack traces of a user report stay readable.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
