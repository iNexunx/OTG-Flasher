# Keep USB/ADB reflection-free code intact in release (debug does not minify).
-keep class com.inexunx.otgflasher.** { *; }
