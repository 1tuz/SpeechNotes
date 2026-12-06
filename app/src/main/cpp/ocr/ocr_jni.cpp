// Copyright 2026 SpeechNotes contributors
//
// Licensed under the Apache License, Version 2.0 (the "License");
// you may not use this file except in compliance with the License.
// You may obtain a copy of the License at
//
//     http://www.apache.org/licenses/LICENSE-2.0
//
// Unless required by applicable law or agreed to in writing, software
// distributed under the License is distributed on an "AS IS" BASIS,
// WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
// See the License for the specific language governing permissions and
// limitations under the License.

// JNI bridge of the OCR engine: the model kit is loaded from the app's private storage, a bitmap
// is read, and the text comes back in reading order with paragraphs. Every call is serialized by
// the Kotlin owner, so one engine handle is simply kept per instance.

#include <jni.h>
#include <android/bitmap.h>
#include <android/log.h>

#include <new>
#include <string>

#include <opencv2/core/core.hpp>

#include "cpu.h"

#include "ppocrv5.h"

#define TAG "SpeechNotesOcr"
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)

static thread_local std::string g_last_error;

extern "C" {

JNIEXPORT jboolean JNICALL
Java_com_example_speechnotes_ocr_OcrNative_nativeIsAvailable(JNIEnv*, jobject)
{
    return JNI_TRUE;
}

/**
 * Loads the kit: the five absolute paths are the PP-OCRv5 mobile detection network (ncnn param and
 * weights), the East-Slavic recognition network, and its character dictionary. Returns 0 on failure;
 * the reason is then available through nativeLastError().
 */
JNIEXPORT jlong JNICALL
Java_com_example_speechnotes_ocr_OcrNative_nativeCreate(
    JNIEnv* env, jobject, jstring det_param, jstring det_model, jstring rec_param, jstring rec_model, jstring dictionary)
{
    const char* det_param_path = env->GetStringUTFChars(det_param, nullptr);
    const char* det_model_path = env->GetStringUTFChars(det_model, nullptr);
    const char* rec_param_path = env->GetStringUTFChars(rec_param, nullptr);
    const char* rec_model_path = env->GetStringUTFChars(rec_model, nullptr);
    const char* dictionary_path = env->GetStringUTFChars(dictionary, nullptr);
    if (det_param_path == nullptr || det_model_path == nullptr || rec_param_path == nullptr ||
        rec_model_path == nullptr || dictionary_path == nullptr)
    {
        if (det_param_path != nullptr) env->ReleaseStringUTFChars(det_param, det_param_path);
        if (det_model_path != nullptr) env->ReleaseStringUTFChars(det_model, det_model_path);
        if (rec_param_path != nullptr) env->ReleaseStringUTFChars(rec_param, rec_param_path);
        if (rec_model_path != nullptr) env->ReleaseStringUTFChars(rec_model, rec_model_path);
        if (dictionary_path != nullptr) env->ReleaseStringUTFChars(dictionary, dictionary_path);
        g_last_error = "Out of memory";
        return 0;
    }

    PPOCRv5* engine = new (std::nothrow) PPOCRv5();
    if (engine != nullptr)
    {
        char message[256] = {0};
        if (engine->load(det_param_path, det_model_path, rec_param_path, rec_model_path, dictionary_path, message, sizeof(message)) != 0)
        {
            g_last_error = message;
            LOGE("Cannot load the OCR kit: %s", message);
            delete engine;
            engine = nullptr;
        }
        else
        {
            // The same detection size DroidOCR uses: sharp enough for a photographed page, still fast.
            engine->set_target_size(1024);
        }
    }
    else
    {
        g_last_error = "Out of memory";
    }

    env->ReleaseStringUTFChars(det_param, det_param_path);
    env->ReleaseStringUTFChars(det_model, det_model_path);
    env->ReleaseStringUTFChars(rec_param, rec_param_path);
    env->ReleaseStringUTFChars(rec_model, rec_model_path);
    env->ReleaseStringUTFChars(dictionary, dictionary_path);
    return reinterpret_cast<jlong>(engine);
}

JNIEXPORT jstring JNICALL
Java_com_example_speechnotes_ocr_OcrNative_nativeLastError(JNIEnv* env, jobject)
{
    return env->NewStringUTF(g_last_error.c_str());
}

JNIEXPORT jstring JNICALL
Java_com_example_speechnotes_ocr_OcrNative_nativeRecognize(JNIEnv* env, jobject, jlong handle, jobject bitmap)
{
    PPOCRv5* engine = reinterpret_cast<PPOCRv5*>(handle);
    if (engine == nullptr || bitmap == nullptr)
    {
        g_last_error = "The OCR engine is not loaded";
        return nullptr;
    }

    AndroidBitmapInfo info;
    if (AndroidBitmap_getInfo(env, bitmap, &info) != ANDROID_BITMAP_RESULT_SUCCESS)
    {
        g_last_error = "Cannot read the bitmap";
        return nullptr;
    }
    if (info.format != ANDROID_BITMAP_FORMAT_RGBA_8888 || info.width <= 0 || info.height <= 0)
    {
        g_last_error = "Only RGBA_8888 bitmaps are supported";
        return nullptr;
    }

    void* pixels = nullptr;
    if (AndroidBitmap_lockPixels(env, bitmap, &pixels) != ANDROID_BITMAP_RESULT_SUCCESS || pixels == nullptr)
    {
        g_last_error = "Cannot access the bitmap pixels";
        return nullptr;
    }

    // The models take RGB; dropping alpha by hand keeps the color-conversion machinery out of the binary.
    cv::Mat rgba(info.height, info.width, CV_8UC4, pixels);
    cv::Mat rgb(info.height, info.width, CV_8UC3);
    for (int y = 0; y < rgba.rows; y++)
    {
        const unsigned char* source = rgba.ptr<unsigned char>(y);
        unsigned char* target = rgb.ptr<unsigned char>(y);
        for (int x = 0; x < rgba.cols; x++)
        {
            target[0] = source[0];
            target[1] = source[1];
            target[2] = source[2];
            source += 4;
            target += 3;
        }
    }
    // The copy owns its pixels; the bitmap is released before the model starts working.
    AndroidBitmap_unlockPixels(env, bitmap);

    const std::string text = engine->read(rgb);
    return env->NewStringUTF(text.c_str());
}

// Diagnostics only (debug builds call it to draw what was found): the recognized boxes as JSON.
JNIEXPORT jstring JNICALL
Java_com_example_speechnotes_ocr_OcrNative_nativeDebugBoxes(JNIEnv* env, jobject, jlong handle, jobject bitmap)
{
    PPOCRv5* engine = reinterpret_cast<PPOCRv5*>(handle);
    AndroidBitmapInfo info;
    if (engine == nullptr || bitmap == nullptr || AndroidBitmap_getInfo(env, bitmap, &info) != ANDROID_BITMAP_RESULT_SUCCESS)
        return env->NewStringUTF("[]");
    void* pixels = nullptr;
    if (AndroidBitmap_lockPixels(env, bitmap, &pixels) != ANDROID_BITMAP_RESULT_SUCCESS || pixels == nullptr)
        return env->NewStringUTF("[]");
    cv::Mat rgba(info.height, info.width, CV_8UC4, pixels);
    cv::Mat rgb(info.height, info.width, CV_8UC3);
    for (int y = 0; y < rgba.rows; y++)
    {
        const unsigned char* source = rgba.ptr<unsigned char>(y);
        unsigned char* target = rgb.ptr<unsigned char>(y);
        for (int x = 0; x < rgba.cols; x++)
        {
            target[0] = source[0];
            target[1] = source[1];
            target[2] = source[2];
            source += 4;
            target += 3;
        }
    }
    AndroidBitmap_unlockPixels(env, bitmap);

    std::vector<Object> objects;
    engine->detect(rgb, objects);
    #pragma omp parallel for num_threads(ncnn::get_big_cpu_count()) schedule(dynamic)
    for (size_t i = 0; i < objects.size(); i++)
    {
        engine->recognize_box(rgb, objects[i]);
    }
    std::string json = "[";
    for (size_t i = 0; i < objects.size(); i++)
    {
        cv::Point2f corners[4];
        objects[i].rrect.points(corners);
        std::string text;
        for (size_t j = 0; j < objects[i].text.size(); j++)
            text += engine->get_char(objects[i].text[j].id);
        if (i > 0) json += ",";
        json += "{\"cx\":" + std::to_string(objects[i].rrect.center.x) + ",\"cy\":" + std::to_string(objects[i].rrect.center.y) +
            ",\"w\":" + std::to_string(objects[i].rrect.size.width) + ",\"h\":" + std::to_string(objects[i].rrect.size.height) +
            ",\"angle\":" + std::to_string(objects[i].rrect.angle) + ",\"prob\":" + std::to_string(objects[i].prob) +
            ",\"text\":\"" + text + "\"}";
    }
    json += "]";
    return env->NewStringUTF(json.c_str());
}

JNIEXPORT void JNICALL
Java_com_example_speechnotes_ocr_OcrNative_nativeDestroy(JNIEnv*, jobject, jlong handle)
{
    delete reinterpret_cast<PPOCRv5*>(handle);
}

} // extern "C"
