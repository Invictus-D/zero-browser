# Zero Browser R8 / ProGuard rules
# WPEView and GStreamer JNI keep rules are imported automatically via wpeview/consumer-rules.pro.

-keep class org.zero.browser.ZeroBrowserApplication { *; }
-keep class org.zero.browser.MainActivity { *; }
-keep class org.zero.browser.NotificationActionReceiver { *; }
-keep class org.zero.browser.FilterUpdateWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}

# Strip debug/verbose logging in release builds
-assumenosideeffects class android.util.Log {
    public static boolean isLoggable(java.lang.String, int);
    public static int v(...);
    public static int d(...);
    public static int i(...);
}
