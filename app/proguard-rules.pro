# Rakib Linux — ProGuard / R8 rules
# Keep Room entities/DAOs (reflection-free in 2.6, but be safe).
-keep class com.rakib.linux.data.** { *; }
-keep class androidx.room.** { *; }
# Termux terminal libraries are used through their public API.
-keep class com.termux.terminal.** { *; }
-keep class com.termux.view.** { *; }
-keep class com.termux.shared.** { *; }
# Apache Commons Compress (loaded by name in places).
-keep class org.apache.commons.compress.** { *; }
# WorkManager workers are instantiated by class name.
-keep class com.rakib.linux.workers.** { *; }
