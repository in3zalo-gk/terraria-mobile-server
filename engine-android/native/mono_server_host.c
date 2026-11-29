/*
 * Fail-closed JNI diagnostic stub. The packaged .NET Android Mono runtime pack
 * is not a supported standalone embedding runtime/profile for classic Terraria.
 * Do not load it or call mono_jit_exec until a compatible official runtime and
 * real-device validation exist.
 */
#include <jni.h>

JNIEXPORT jstring JNICALL
Java_com_say_terrariamobileserver_engine_MonoServerBridge_runServer(
        JNIEnv *env, jclass clazz, jstring j_assembly, jstring j_workdir,
        jstring j_assemblies, jstring j_config, jobjectArray j_args,
        jboolean confirmed) {
    (void)clazz;
    (void)j_assembly;
    (void)j_workdir;
    (void)j_assemblies;
    (void)j_config;
    (void)j_args;

    if (!confirmed) {
        return (*env)->NewStringUTF(
                env, "REFUSED: explicit user confirmation is required.");
    }
    return (*env)->NewStringUTF(
            env,
            "REFUSED: no supported standalone Android Mono runtime/profile is "
            "available for TerrariaServer.exe. The bundled .NET 10 Android "
            "Mono runtime pack is not a classic desktop profile, and its "
            "standalone embedding path is unsupported. No runtime was loaded; "
            "no Terraria code was invoked.");
}
