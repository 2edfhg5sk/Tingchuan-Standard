// SPDX-License-Identifier: AGPL-3.0-or-later
#include <android/imagedecoder.h>
#include <android/bitmap.h>
#include <jni.h>
#include <algorithm>
#include <cmath>
#include <cstdint>
#include <memory>
#include <new>

// The system decoder composes partial and disposal frames. Reverse playback retains a bounded
// sample of those complete frames. The file descriptor is borrowed from ParcelFileDescriptor.
extern "C" JNIEXPORT jboolean JNICALL
Java_btm_m_auraplayer_ui_BannerRasterReader_read(JNIEnv* env, jobject self, jint fd) {
    AImageDecoder* raw = nullptr;
    if (AImageDecoder_createFromFd(fd, &raw) != ANDROID_IMAGE_DECODER_SUCCESS) return false;
    std::unique_ptr<AImageDecoder, decltype(&AImageDecoder_delete)> decoder(raw, AImageDecoder_delete);
    if (!AImageDecoder_isAnimated(raw)) return false;
    const auto* header = AImageDecoder_getHeaderInfo(raw);
    const int width = AImageDecoderHeaderInfo_getWidth(header);
    const int height = AImageDecoderHeaderInfo_getHeight(header);
    if (width < 1 || height < 1 || int64_t(width)*height > 32000000) return false;
    if (AImageDecoder_setAndroidBitmapFormat(raw, ANDROID_BITMAP_FORMAT_RGBA_8888) != 0) return false;
    int count = 1;
    while (true) {
        const int next = AImageDecoder_advanceFrame(raw);
        if (next == ANDROID_IMAGE_DECODER_FINISHED) break;
        if (next != 0 || ++count > 720) return false;
    }
    if (count < 2 || AImageDecoder_rewind(raw) != 0) return false;
    // Limit retained RGBA frames to 16 MiB even with a tall image or many short frames.
    const int step = (count + 79) / 80;
    const int kept = (count + step - 1) / step;
    const double scale = std::min({1., 720. / std::max(width, height),
        std::sqrt((16. * 1024 * 1024) / (4. * width * height * kept))});
    const int w = std::max(1, int(width * scale));
    const int h = std::max(1, int(height * scale));
    if (AImageDecoder_setTargetSize(raw, w, h) != 0) return false;
    const auto stride = AImageDecoder_getMinimumStride(raw);
    if (stride != size_t(w) * 4) return false;
    const auto size = stride * h;
    std::unique_ptr<uint8_t[]> pixels(new (std::nothrow) uint8_t[size]());
    std::unique_ptr<AImageDecoderFrameInfo, decltype(&AImageDecoderFrameInfo_delete)>
        frame(AImageDecoderFrameInfo_create(), AImageDecoderFrameInfo_delete);
    if (!pixels || !frame) return false;
    auto klass = env->GetObjectClass(self);
    auto append = env->GetMethodID(klass, "append", "(IIILjava/nio/ByteBuffer;)Z");
    if (!append) return false;
    auto buffer = env->NewDirectByteBuffer(pixels.get(), (jlong)size);
    if (!buffer) return false;
    int delay = 0;
    for (int i=0; i<count; ++i) {
        if (i && AImageDecoder_advanceFrame(raw) != 0) return false;
        if (AImageDecoder_getFrameInfo(raw, frame.get()) != 0 ||
            AImageDecoder_decodeImage(raw, pixels.get(), stride, size) != 0) return false;
        auto ms = AImageDecoderFrameInfo_getDuration(frame.get()) / 1000000;
        delay += int(std::clamp<int64_t>(ms <= 10 ? 100 : ms, 16, 10000));
        if ((i + 1) % step == 0 || i + 1 == count) {
            const bool ok = env->CallBooleanMethod(self, append, w, h, delay, buffer);
            if (env->ExceptionCheck() || !ok) return false;
            delay = 0;
        }
    }
    return true;
}
