# JNI: native methods and the classes the native code calls back into
-keepclasseswithmembernames class * { native <methods>; }
-keep class com.ilan.reminders.WhisperNative { *; }
-keep interface com.ilan.reminders.WhisperNative$Progress { *; }
-keepclassmembers class * implements com.ilan.reminders.WhisperNative$Progress { *; }
-keep class cz.adaptech.tesseract4android.** { *; }
# JavaScript bridges of the editor WebViews (called by name from the pages)
-keepclassmembers class * { @android.webkit.JavascriptInterface <methods>; }
-keepattributes JavascriptInterface,Signature,*Annotation*
# Room
-keep class * extends androidx.room.RoomDatabase
-dontwarn androidx.room.paging.**
# Wear data layer, manifest components
-keep class com.google.android.gms.wearable.** { *; }
-keep class com.ilan.reminders.WearActionService { *; }
# no Log output in release (it can contain note / event text)
-assumenosideeffects class android.util.Log {
    public static int v(...); public static int d(...); public static int i(...); public static int w(...); public static int e(...);
}

# SQLCipher (native + JNI callbacks)
-keep class net.zetetic.database.** { *; }
