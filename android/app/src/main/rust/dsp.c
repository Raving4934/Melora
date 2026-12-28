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

typedef struct Processor Processor;
extern Processor *tempo_create(int, int, float, float, int, uint8_t);
extern Processor *resampler_create(int, int, int, uint8_t);
extern int64_t dsp_queue(Processor *, const uint8_t *, size_t, int);
extern size_t dsp_read(Processor *, uint8_t *, size_t);
extern void dsp_flush(Processor *);
extern void dsp_release(Processor *);

JNIEXPORT jlong JNICALL JNI_DSP(create)(JNIEnv *env, jobject self, jint rate, jint channels,
                                       jfloat speed, jfloat pitch, jint outputRate, jboolean floats) {
    return (jlong)tempo_create(rate, channels, speed, pitch, outputRate, floats);
}

JNIEXPORT jlong JNICALL JNI_DSP(createResampler)(JNIEnv *env, jobject self, jint step, jint phases,
                                                jint channels, jboolean symmetric) {
    return (jlong)resampler_create(step, phases, channels, symmetric);
}

JNIEXPORT jlong JNICALL JNI_DSP(queue)(JNIEnv *env, jobject self, jlong handle, jobject input,
                                      jint offset, jint size, jint integer_width) {
    const uint8_t *src = input ? region(env, input, offset, size) : NULL;
    if (!handle || (input && !src)) return -1;
    return dsp_queue((Processor *)handle, src, size, integer_width);
}

JNIEXPORT jint JNICALL JNI_DSP(read)(JNIEnv *env, jobject self, jlong handle, jobject output, jint size) {
    uint8_t *dst = region(env, output, 0, size);
    if (!handle || !dst) return -1;
    return (jint)dsp_read((Processor *)handle, dst, size);
}

JNIEXPORT void JNICALL JNI_DSP(flush)(JNIEnv *env, jobject self, jlong handle) {
    dsp_flush((Processor *)handle);
}

JNIEXPORT void JNICALL JNI_DSP(release)(JNIEnv *env, jobject self, jlong handle) {
    dsp_release((Processor *)handle);
}

typedef struct Effects Effects;
extern Effects *effects_create(int, int, double, double);
extern void effects_configure(Effects *, uint8_t, const double *, size_t, uint8_t);
extern int effects_process(Effects *, const uint8_t *, uint8_t *, size_t, int);
extern void effects_release(Effects *);

JNIEXPORT jlong JNICALL JNI_DSP(createEffects)(JNIEnv *env, jobject self, jint rate, jint channels,
                                              jdouble release, jdouble damping) {
    return (jlong)effects_create(rate, channels, release, damping);
}

JNIEXPORT jboolean JNICALL JNI_DSP(configureEffects)(JNIEnv *env, jobject self, jlong handle,
                                                    jboolean concert, jdoubleArray values, jboolean reset) {
    jdouble params[1 + 9 * 5];
    jsize len = values ? (*env)->GetArrayLength(env, values) : 0;
    if (!handle || (!values && reset) || (values && (len > 46 || len % 5 != 1))) return JNI_FALSE;
    if (values) (*env)->GetDoubleArrayRegion(env, values, 0, len, params);
    if ((*env)->ExceptionCheck(env)) return JNI_FALSE;
    effects_configure((Effects *)handle, concert, params, len, reset);
    return JNI_TRUE;
}

JNIEXPORT jint JNICALL JNI_DSP(processEffects)(JNIEnv *env, jobject self, jlong handle, jobject input,
                                               jint offset, jint size, jobject output, jint width) {
    const uint8_t *src = region(env, input, offset, size);
    uint8_t *dst = region(env, output, 0, size);
    if (!handle || !src || !dst) return -1;
    return effects_process((Effects *)handle, src, dst, size, width);
}

JNIEXPORT void JNICALL JNI_DSP(releaseEffects)(JNIEnv *env, jobject self, jlong handle) {
    if (handle) effects_release((Effects *)handle);
}

extern int32_t index_boundary(const uint8_t *, size_t, int32_t);

JNIEXPORT jint JNICALL JNI_DSP(indexBoundary)(JNIEnv *env, jobject self, jbyteArray input, jint size, jint depth) {
    if (size <= 0 || size > (*env)->GetArrayLength(env, input)) return -1;
    jbyte *bytes = (*env)->GetByteArrayElements(env, input, NULL);
    if (!bytes) return -1;
    const jint index = index_boundary((const uint8_t *)bytes, size, depth);
    (*env)->ReleaseByteArrayElements(env, input, bytes, JNI_ABORT);
    return index;
}
