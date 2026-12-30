# Keep JNI bridge methods called from Go/C (jni_bridge_android.c).
-keep class dev.blazskufca.railyard.bridge.NativeBridge {
    public static void onStateChanged();
    public static void onConsoleData(java.lang.String, byte[]);
    public static void onDisplayEvent(java.lang.String, int, byte[]);
    public static void onRequest(java.lang.String, boolean, byte[]);
    public static void onTransferProgress(double);
    public static void onDownloadProgress(double, boolean, boolean, java.lang.String);
    public static java.lang.String safCall(java.lang.String, java.lang.String, java.lang.String, java.lang.String, int);
    public static int safOpenFd(java.lang.String, java.lang.String, java.lang.String, boolean);
}
