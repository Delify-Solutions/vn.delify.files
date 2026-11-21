#include <jni.h>
#include <stdint.h>

#include "td/telegram/td_json_client.h"

JNIEXPORT jlong JNICALL
Java_vn_delify_files_tg_TdNative_create(JNIEnv *env, jclass clazz) {
    return (jlong) (intptr_t) td_json_client_create();
}

JNIEXPORT void JNICALL
Java_vn_delify_files_tg_TdNative_send(JNIEnv *env, jclass clazz, jlong client, jstring request) {
    if (client == 0 || request == NULL) return;
    const char *text = (*env)->GetStringUTFChars(env, request, NULL);
    if (text == NULL) return;
    td_json_client_send((void *) (intptr_t) client, text);
    (*env)->ReleaseStringUTFChars(env, request, text);
}

JNIEXPORT jstring JNICALL
Java_vn_delify_files_tg_TdNative_receive(JNIEnv *env, jclass clazz, jlong client, jdouble timeout) {
    if (client == 0) return NULL;
    const char *result = td_json_client_receive((void *) (intptr_t) client, timeout);
    if (result == NULL) return NULL;
    return (*env)->NewStringUTF(env, result);
}

JNIEXPORT jstring JNICALL
Java_vn_delify_files_tg_TdNative_execute(JNIEnv *env, jclass clazz, jstring request) {
    if (request == NULL) return NULL;
    const char *text = (*env)->GetStringUTFChars(env, request, NULL);
    if (text == NULL) return NULL;
    const char *result = td_json_client_execute(NULL, text);
    (*env)->ReleaseStringUTFChars(env, request, text);
    if (result == NULL) return NULL;
    return (*env)->NewStringUTF(env, result);
}
