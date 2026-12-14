#include <jni.h>
#include <stdint.h>
#include "webp/demux.h"
#include "webp/encode.h"
#include "webp/mux.h"

JNIEXPORT jbyteArray JNICALL
Java_io_github_midihl_wastickersimporter_convert_AnimatedWebpEncoder_nativeEncode(
        JNIEnv *env, jclass clazz, jint width, jint height, jint quality,
        jobjectArray frames, jintArray durations) {
    (void) clazz;
    if (!frames || !durations || width <= 0 || height <= 0 || width > 512 || height > 512) return NULL;
    const jsize count = (*env)->GetArrayLength(env, frames);
    if (count == 0 || count != (*env)->GetArrayLength(env, durations)) return NULL;
    jclass bitmap = (*env)->FindClass(env, "android/graphics/Bitmap");
    if (!bitmap) return NULL;
    jmethodID read_pixels = (*env)->GetMethodID(env, bitmap, "getPixels", "([IIIIIII)V");
    if (!read_pixels) return NULL;
    jintArray pixels = (*env)->NewIntArray(env, width * height);
    if (!pixels) return NULL;

    WebPAnimEncoderOptions options;
    WebPConfig config;
    WebPPicture picture;
    if (!WebPAnimEncoderOptionsInit(&options) || !WebPPictureInit(&picture) ||
        !WebPConfigPreset(&config, WEBP_PRESET_DEFAULT, (float) quality)) return NULL;
    options.minimize_size = 1;
    options.allow_mixed = 1;
    options.anim_params.bgcolor = 0;
    WebPAnimEncoder *encoder = WebPAnimEncoderNew(width, height, &options);
    if (!encoder) return NULL;
    picture.width = width;
    picture.height = height;
    picture.use_argb = 1;
    int ok = WebPPictureAlloc(&picture);
    int timestamp = 0;
    for (jsize index = 0; index < count && ok; ++index) {
        jobject frame = (*env)->GetObjectArrayElement(env, frames, index);
        if (!frame) { ok = 0; break; }
        (*env)->CallVoidMethod(env, frame, read_pixels, pixels, 0, width, 0, 0, width, height);
        (*env)->DeleteLocalRef(env, frame);
        if ((*env)->ExceptionCheck(env)) { ok = 0; break; }
        (*env)->GetIntArrayRegion(env, pixels, 0, width * height, (jint *) picture.argb);
        jint duration;
        (*env)->GetIntArrayRegion(env, durations, index, 1, &duration);
        if (duration < 1 || duration > INT32_MAX - timestamp) { ok = 0; break; }
        ok = WebPAnimEncoderAdd(encoder, &picture, timestamp, &config);
        timestamp += duration;
    }
    WebPPictureFree(&picture);
    WebPData output;
    WebPDataInit(&output);
    if (ok) ok = WebPAnimEncoderAdd(encoder, NULL, timestamp, NULL) && WebPAnimEncoderAssemble(encoder, &output);
    WebPAnimEncoderDelete(encoder);
    jbyteArray result = NULL;
    if (ok && output.size <= INT32_MAX) {
        result = (*env)->NewByteArray(env, (jsize) output.size);
        if (result) (*env)->SetByteArrayRegion(env, result, 0, (jsize) output.size, (const jbyte *) output.bytes);
    }
    WebPDataClear(&output);
    return result;
}

JNIEXPORT jboolean JNICALL
Java_io_github_midihl_wastickersimporter_convert_AnimatedWebpEncoder_nativeReadSticker(
        JNIEnv *env, jclass clazz, jbyteArray input, jintArray pixels) {
    (void) clazz;
    if (!input || (pixels && (*env)->GetArrayLength(env, pixels) != 512 * 512)) return JNI_FALSE;
    const jsize length = (*env)->GetArrayLength(env, input);
    if (length <= 0 || length > 500 * 1024) return JNI_FALSE;
    jbyte *bytes = (*env)->GetByteArrayElements(env, input, NULL);
    if (!bytes) return JNI_FALSE;
    WebPData data = {(const uint8_t *) bytes, (size_t) length};
    WebPDemuxer *demux = WebPDemux(&data);
    int ok = demux && WebPDemuxGetI(demux, WEBP_FF_CANVAS_WIDTH) == 512 &&
             WebPDemuxGetI(demux, WEBP_FF_CANVAS_HEIGHT) == 512 &&
             (WebPDemuxGetI(demux, WEBP_FF_FORMAT_FLAGS) & ANIMATION_FLAG) &&
             WebPDemuxGetI(demux, WEBP_FF_FRAME_COUNT) > 0;
    WebPDemuxDelete(demux);
    if (ok && pixels) {
        WebPAnimDecoderOptions options;
        ok = WebPAnimDecoderOptionsInit(&options);
        options.color_mode = MODE_BGRA;
        WebPAnimDecoder *decoder = ok ? WebPAnimDecoderNew(&data, &options) : NULL;
        uint8_t *frame = NULL;
        int timestamp;
        ok = decoder && WebPAnimDecoderGetNext(decoder, &frame, &timestamp);
        if (ok) (*env)->SetIntArrayRegion(env, pixels, 0, 512 * 512, (const jint *) frame);
        WebPAnimDecoderDelete(decoder);
    }
    (*env)->ReleaseByteArrayElements(env, input, bytes, JNI_ABORT);
    return ok ? JNI_TRUE : JNI_FALSE;
}
