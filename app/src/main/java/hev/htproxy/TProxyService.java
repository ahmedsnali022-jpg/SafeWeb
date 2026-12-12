package hev.htproxy;

/**
 * The binding hev-socks5-tunnel's native library registers itself against.
 *
 * The prebuilt library from the project's release is compiled with its default JNI contract,
 * which is this exact package, class and method set. It must stay Java and it must stay static:
 * the native side registers these as static methods, so a Kotlin object (whose methods carry a
 * receiver) would not bind.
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
