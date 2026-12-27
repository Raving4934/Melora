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

typedef struct Tempo Tempo;
extern Tempo *tempo_create(int, int, float, float, int, uint8_t);
extern int64_t tempo_queue(Tempo *, const uint8_t *, size_t);
extern size_t tempo_read(Tempo *, uint8_t *, size_t);
extern void tempo_flush(Tempo *);
extern void tempo_release(Tempo *);

JNIEXPORT jlong JNICALL JNI_DSP(create)(JNIEnv *env, jobject self, jint rate, jint channels,
                                       jfloat speed, jfloat pitch, jint outputRate, jboolean floats) {
    return (jlong)tempo_create(rate, channels, speed, pitch, outputRate, floats);
}

JNIEXPORT jlong JNICALL JNI_DSP(queue)(JNIEnv *env, jobject self, jlong handle, jobject input,
                                      jint offset, jint size) {
    const uint8_t *src = input ? region(env, input, offset, size) : NULL;
    if (!handle || (input && !src)) return -1;
    return tempo_queue((Tempo *)handle, src, size);
}

JNIEXPORT jint JNICALL JNI_DSP(read)(JNIEnv *env, jobject self, jlong handle, jobject output, jint size) {
    uint8_t *dst = region(env, output, 0, size);
    if (!handle || !dst) return -1;
    return (jint)tempo_read((Tempo *)handle, dst, size);
}

JNIEXPORT void JNICALL JNI_DSP(flush)(JNIEnv *env, jobject self, jlong handle) {
    tempo_flush((Tempo *)handle);
}

JNIEXPORT void JNICALL JNI_DSP(release)(JNIEnv *env, jobject self, jlong handle) {
    tempo_release((Tempo *)handle);
}
