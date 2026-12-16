package hev.htproxy;

/**
 * The binding hev-socks5-tunnel's native library registers itself against.
 *
 * The library must be the one from the project's Android archive (hev-socks5-tunnel.aar), not the
 * android-arm64-v8a file from its release page: that file is the command-line executable, it
 * exports no JNI entry point at all, and loading it produces UnsatisfiedLinkError on the first
 * native call, which is exactly what build 283 did on his phone. The .aar's jni/ libraries export
 * JNI_OnLoad and register this exact package, class and method set through RegisterNatives.
 *
 * It must stay Java and it must stay static: the native side registers static methods, so a Kotlin
 * object (whose methods carry a receiver) would not bind.
 *
 * Licence: MIT, see third_party/hev-socks5-tunnel-LICENSE.
 */
public final class TProxyService {

    public static native boolean TProxyStartService(String configPath, int fd);

    public static native boolean TProxyStopService();

    public static native boolean TProxyIsRunning();

    public static native long[] TProxyGetStats();

    private TProxyService() {
    }

    static {
        System.loadLibrary("hev-socks5-tunnel");
    }
}
