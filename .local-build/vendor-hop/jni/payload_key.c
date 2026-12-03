#include <jni.h>
#include "payload_key.h"

/*
 * The one function the official libpayload_crypto.so exports: returns the key as a fresh byte array.
 * The disassembly of the original shows exactly this shape — NewByteArray(32) followed by
 * SetByteArrayRegion from a .rodata pointer — and this reconstruction matches it.
 */
JNIEXPORT jbyteArray JNICALL
Java_com_shilapi_xcertplay_system_PayloadKey_nativeKey(JNIEnv *env, jobject thiz) {
    (void) thiz;
    jbyteArray key = (*env)->NewByteArray(env, (jsize) sizeof(PAYLOAD_KEY));
    if (key != NULL) {
        (*env)->SetByteArrayRegion(
            env, key, 0, (jsize) sizeof(PAYLOAD_KEY), (const jbyte *) PAYLOAD_KEY);
    }
    return key;
}
