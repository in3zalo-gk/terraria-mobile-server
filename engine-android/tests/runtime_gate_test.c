#include <stdio.h>
#include <string.h>
#include "jni.h"

jstring Java_com_say_terrariamobileserver_engine_MonoServerBridge_runServer(
        JNIEnv *, jclass, jstring, jstring, jstring, jstring, jobjectArray,
        jboolean);

static jstring new_string_utf(const JNINativeInterface_ **env,
                              const char *text) {
    (void)env;
    return (jstring)text;
}

int main(void) {
    const JNINativeInterface_ table = { .NewStringUTF = new_string_utf };
    JNIEnv env_value = &table;
    const jstring unconfirmed =
            Java_com_say_terrariamobileserver_engine_MonoServerBridge_runServer(
                    &env_value, NULL, NULL, NULL, NULL, NULL, NULL, 0);
    if (!unconfirmed || strcmp(unconfirmed,
            "REFUSED: explicit user confirmation is required.") != 0) {
        fputs("FAIL: missing-confirmation branch\n", stderr);
        return 1;
    }

    const jstring confirmed =
            Java_com_say_terrariamobileserver_engine_MonoServerBridge_runServer(
                    &env_value, NULL, NULL, NULL, NULL, NULL, NULL, 1);
    if (!confirmed || strncmp(confirmed, "REFUSED:", 8) != 0 ||
        !strstr(confirmed, "no supported standalone Android Mono runtime/profile") ||
        !strstr(confirmed, "no Terraria code was invoked.")) {
        fprintf(stderr, "FAIL: confirmed call did not fail closed: %s\\n", confirmed ? confirmed : "(null)");
        return 1;
    }
    puts("OK both confirmation states refuse; no runtime/assembly execution path.");
    return 0;
}
