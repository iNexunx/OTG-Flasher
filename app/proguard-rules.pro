-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod,MethodParameters,SourceFile,LineNumberTable

-keep class nx.flash.** { *; }
-keep class android.hardware.usb.** { *; }
-keep class java.security.** { *; }
-keep class java.security.spec.** { *; }
-keep class javax.crypto.** { *; }
-keep class javax.crypto.spec.** { *; }
-keep class kotlin.Metadata { *; }

-keepclassmembers class * {
    @androidx.compose.runtime.Composable <methods>;
}

-keepclassmembers enum * { *; }
-keepclassmembers class * implements java.io.Serializable { *; }
-keepclassmembers class * implements android.os.Parcelable { *; }

-dontwarn org.jetbrains.annotations.**
