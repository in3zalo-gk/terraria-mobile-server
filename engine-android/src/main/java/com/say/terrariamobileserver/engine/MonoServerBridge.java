package com.say.terrariamobileserver.engine;

/**
 * Fail-closed JNI diagnostic bridge. This does not execute Terraria: the
 * available .NET Android Mono runtime pack is not a supported standalone host
 * or a classic desktop profile for TerrariaServer.exe.
 */
public final class MonoServerBridge {
    static {
        System.loadLibrary("terraria_mono_host");
    }

    private MonoServerBridge() { }

    /**
     * Currently always refuses execution and returns a diagnostic. Retained
     * only to preserve the experimental API contract; no server files or
     * runtime are opened. Do not present a refusal as a successful start.
     */
    public static native String runServer(String assemblyAbsolutePath,
                                          String serverWorkingDirectory,
                                          String monoAssembliesDirectory,
                                          String monoConfigDirectory,
                                          String[] serverArguments,
                                          boolean explicitUserConfirmation);
}
