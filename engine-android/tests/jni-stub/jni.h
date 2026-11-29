#ifndef TEST_JNI_H
#define TEST_JNI_H

typedef unsigned char jboolean;
typedef void *jclass;
typedef void *jobjectArray;
typedef char *jstring;
#define JNIEXPORT
#define JNICALL

typedef struct JNINativeInterface_ {
    jstring (*NewStringUTF)(const struct JNINativeInterface_ **env,
                            const char *text);
} JNINativeInterface_;
typedef const JNINativeInterface_ *JNIEnv;

#endif
