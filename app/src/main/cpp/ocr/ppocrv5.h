// Tencent is pleased to support the open source community by making ncnn available.
//
// Copyright (C) 2025 THL A29 Limited, a Tencent company. All rights reserved.
//
// Licensed under the BSD 3-Clause License (the "License"); you may not use this file except in
// compliance with the License. You may obtain a copy of the License at
//
// https://opensource.org/licenses/BSD-3-Clause
//
// Unless required by applicable law or agreed to in writing, software distributed under the
// License is distributed on an "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND,
// either express or implied. See the License for the specific language governing permissions and
// limitations under the License.

// PP-OCRv5 mobile detection + recognition on ncnn. Pipeline adapted from the sample of
// nihui/ncnn-android-ppocrv5 as used by DroidOCR (Apache-2.0): models load from files and the
// recognition thread pool is OpenMP. Boxes that lie on one text line are recognized as one crop,
// so the text comes back without the duplicated letters of neighbouring crops.

#ifndef SPEECHNOTES_PPOCRV5_H
#define SPEECHNOTES_PPOCRV5_H

#include <opencv2/core/core.hpp>

#include <net.h>

#include <string>
#include <vector>

struct Character
{
    int id;
    float prob;
};

struct Object
{
    cv::RotatedRect rrect;
    int orientation;
    float prob;
    std::vector<Character> text;
    // Detected boxes merged into this line; 0 for a single detection.
    int parts;
};

class PPOCRv5
{
public:
    PPOCRv5();
    ~PPOCRv5();

    // 0 on success. On failure an English diagnostic for the log is written to error.
    int load(const char* det_parampath, const char* det_modelpath,
             const char* rec_parampath, const char* rec_modelpath,
             const char* dict_path, char* error, size_t error_size);

    void set_target_size(int target_size);
    const std::string& get_char(int id) const;

    int detect(const cv::Mat& rgb, std::vector<Object>& objects);
    int recognize(const cv::Mat& rgb, Object& object);

    // Joins the detections that lie on one text line into one box each.
    void merge_lines(const std::vector<Object>& objects, std::vector<Object>& lines) const;

    // Detection, recognition and layout in one call: lines in reading order, paragraphs
    // separated by a blank line.
    std::string read(const cv::Mat& rgb);

    // Used by the diagnostics bridge: recognition of one detected box.
    void recognize_box(const cv::Mat& rgb, Object& object) { recognize(rgb, object); }

    // Reading order of already recognized lines, as text.
    std::string layout(const std::vector<Object>& lines) const;

protected:
    ncnn::Net ppocrv5_det;
    ncnn::Net ppocrv5_rec;
    int target_size;
    std::vector<std::string> dictionary;
};

#endif // SPEECHNOTES_PPOCRV5_H
