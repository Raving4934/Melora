#include <jni.h>
#include <stdint.h>
#include <stddef.h>

#define JNI_DSP(name) Java_com_leyu_melora_playback_NativeDsp_##name

extern size_t pack_pcm(const uint8_t *, size_t, uint8_t *, size_t, int);

static uint8_t *region(JNIEnv *env, jobject buffer, jint offset, jint size) {
    if (offset < 0 || size <= 0 || (jlong)offset + size > (*env)->GetDirectBufferCapacity(env, buffer)) return NULL;
    uint8_t *base = (*env)->GetDirectBufferAddress(env, buffer);
    return base ? base + offset : NULL;
}

JNIEXPORT jint JNICALL JNI_DSP(pack)(JNIEnv *env, jobject self, jobject input, jint offset,
                                     jint size, jobject output, jint capacity, jint width) {
    const uint8_t *src = region(env, input, offset, size);
    uint8_t *dst = region(env, output, 0, capacity);
    if (!src || !dst) return -1;
    return (jint)pack_pcm(src, size, dst, capacity, width);
}
