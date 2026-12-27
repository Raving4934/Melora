#include <jni.h>
#include <stdint.h>
#include <stddef.h>

extern int32_t melora_probe(int32_t, size_t, const uint8_t *, size_t, uint8_t *, size_t);

JNIEXPORT jint JNICALL Java_com_leyu_melora_playback_RustProbe_process(
        JNIEnv *env, jobject self, jint op, jint rate, jobject input, jobject output) {
    (void) self;
    jlong size = (*env)->GetDirectBufferCapacity(env, input);
    jlong capacity = (*env)->GetDirectBufferCapacity(env, output);
    if (size <= 0 || capacity < size) return -1;
    return melora_probe(op, rate, (*env)->GetDirectBufferAddress(env, input), size,
                        (*env)->GetDirectBufferAddress(env, output), capacity);
}
