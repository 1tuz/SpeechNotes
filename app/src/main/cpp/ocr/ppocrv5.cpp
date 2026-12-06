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

#include "ppocrv5.h"
#include "paragraph_layout.h"

#include "cpu.h"
#include "net.h"

#include <opencv2/core/core.hpp>
#include <opencv2/imgproc/imgproc.hpp>

#include <algorithm>
#include <cmath>
#include <cstdio>
#include <fstream>
#include <cstring>

static void set_error(char* error, size_t error_size, const char* message)
{
    if (error != nullptr && error_size > 0)
        snprintf(error, error_size, "%s", message);
}

static double contour_score(const cv::Mat& binary, const std::vector<cv::Point>& contour)
{
    cv::Rect rect = cv::boundingRect(contour);
    if (rect.x < 0)
        rect.x = 0;
    if (rect.y < 0)
        rect.y = 0;
    if (rect.x + rect.width > binary.cols)
        rect.width = binary.cols - rect.x;
    if (rect.y + rect.height > binary.rows)
        rect.height = binary.rows - rect.y;

    cv::Mat binROI = binary(rect);

    cv::Mat mask = cv::Mat::zeros(rect.height, rect.width, CV_8U);
    std::vector<cv::Point> roiContour;
    for (size_t i = 0; i < contour.size(); i++)
    {
        cv::Point pt = cv::Point(contour[i].x - rect.x, contour[i].y - rect.y);
        roiContour.push_back(pt);
    }

    std::vector<std::vector<cv::Point> > roiContours = {roiContour};
    cv::fillPoly(mask, roiContours, cv::Scalar(255));

    double score = cv::mean(binROI, mask).val[0];
    return score / 255.f;
}

static cv::Mat get_rotate_crop_image(const cv::Mat& rgb, const Object& object)
{
    const int target_height = 48;
    const float rw = object.rrect.size.width;
    const float rh = object.rrect.size.height;

    const float target_width = rh * target_height / rw;

    // warpperspective shall be used to rotate the image
    // but actually they are all rectangles, so warpaffine is almost enough  :P

    cv::Mat dst;

    cv::Point2f corners[4];
    object.rrect.points(corners);

    std::vector<cv::Point2f> src_pts(4);
    src_pts[0] = corners[0];
    src_pts[1] = corners[1];
    src_pts[2] = corners[2];
    src_pts[3] = corners[3];

    std::vector<cv::Point2f> dst_pts(4);
    dst_pts[0] = cv::Point2f(0, 0);
    dst_pts[1] = cv::Point2f(target_width, 0);
    dst_pts[2] = cv::Point2f(target_width, target_height);
    dst_pts[3] = cv::Point2f(0, target_height);

    cv::Mat tm = cv::getPerspectiveTransform(src_pts, dst_pts);
    cv::warpPerspective(rgb, dst, tm, cv::Size((int)target_width, target_height), cv::INTER_LANCZOS4, cv::BORDER_REPLICATE);

    return dst;
}

PPOCRv5::PPOCRv5()
{
    target_size = 640;
}

PPOCRv5::~PPOCRv5()
{
}

const std::string& PPOCRv5::get_char(int id) const
{
    static const std::string empty_str = "";
    if (id >= 0 && id < (int)dictionary.size()) {
        return dictionary[id];
    }
    return empty_str;
}

int PPOCRv5::load(const char* det_parampath, const char* det_modelpath,
                  const char* rec_parampath, const char* rec_modelpath,
                  const char* dict_path, char* error, size_t error_size)
{
    ppocrv5_det.clear();
    ppocrv5_rec.clear();

    // fp16 storage halves the weights on every arm64 device; fp16 arithmetic only where the CPU has it.
    const bool fp16_storage = true;
    const bool fp16_arithmetic = ncnn::cpu_support_arm_asimdhp() != 0;

    ppocrv5_det.opt.num_threads = ncnn::get_big_cpu_count();
    ppocrv5_det.opt.use_fp16_packed = fp16_storage;
    ppocrv5_det.opt.use_fp16_storage = fp16_storage;
    ppocrv5_det.opt.use_fp16_arithmetic = fp16_arithmetic;

    if (ppocrv5_det.load_param(det_parampath) != 0)
    {
        set_error(error, error_size, "Cannot read the detection model parameters");
        return -1;
    }
    if (ppocrv5_det.load_model(det_modelpath) != 0)
    {
        set_error(error, error_size, "Cannot read the detection model weights");
        return -1;
    }

    // default to 1 thread, as we rec multiple lines in parallel
    ppocrv5_rec.opt.num_threads = 1;
    ppocrv5_rec.opt.use_fp16_packed = fp16_storage;
    ppocrv5_rec.opt.use_fp16_storage = fp16_storage;
    ppocrv5_rec.opt.use_fp16_arithmetic = fp16_arithmetic;

    if (ppocrv5_rec.load_param(rec_parampath) != 0)
    {
        set_error(error, error_size, "Cannot read the recognition model parameters");
        return -1;
    }
    if (ppocrv5_rec.load_model(rec_modelpath) != 0)
    {
        set_error(error, error_size, "Cannot read the recognition model weights");
        return -1;
    }

    dictionary.clear();
    std::ifstream file(dict_path, std::ios::binary);
    if (!file)
    {
        set_error(error, error_size, "Cannot read the recognition dictionary");
        return -1;
    }
    std::string line;
    while (std::getline(file, line))
    {
        while (!line.empty() && (line.back() == '\r' || line.back() == '\n'))
        {
            line.pop_back();
        }
        dictionary.push_back(line);
    }
    if (dictionary.empty())
    {
        set_error(error, error_size, "The recognition dictionary is empty");
        return -1;
    }

    return 0;
}

void PPOCRv5::set_target_size(int _target_size)
{
    target_size = _target_size;
}

int PPOCRv5::detect(const cv::Mat& rgb, std::vector<Object>& objects)
{
    cv::setNumThreads(ncnn::get_big_cpu_count());

    int img_w = rgb.cols;
    int img_h = rgb.rows;

    const int target_stride = 32;

    // letterbox pad to multiple of target_stride
    int w = img_w;
    int h = img_h;
    float scale = 1.f;
    if (std::max(w, h) > target_size)
    {
        if (w > h)
        {
            scale = (float)target_size / w;
            w = target_size;
            h = h * scale;
        }
        else
        {
            scale = (float)target_size / h;
            h = target_size;
            w = w * scale;
        }
    }

    ncnn::Mat in = ncnn::Mat::from_pixels_resize(rgb.data, ncnn::Mat::PIXEL_RGB2BGR, img_w, img_h, w, h);

    int wpad = (w + target_stride - 1) / target_stride * target_stride - w;
    int hpad = (h + target_stride - 1) / target_stride * target_stride - h;
    ncnn::Mat in_pad;
    ncnn::copy_make_border(in, in_pad, hpad / 2, hpad - hpad / 2, wpad / 2, wpad - wpad / 2, ncnn::BORDER_CONSTANT, 114.f);

    const float mean_vals[3] = {0.485f * 255.f, 0.456f * 255.f, 0.406f * 255.f};
    const float norm_vals[3] = {1 / 0.229f / 255.f, 1 / 0.224f / 255.f, 1 / 0.225f / 255.f};
    in_pad.substract_mean_normalize(mean_vals, norm_vals);

    ncnn::Extractor ex = ppocrv5_det.create_extractor();

    if (ex.input("in0", in_pad) != 0)
        return -1;

    ncnn::Mat out;
    if (ex.extract("out0", out) != 0)
        return -1;

    const float denorm_vals[1] = {255.f};
    out.substract_mean_normalize(0, denorm_vals);

    cv::Mat pred(out.h, out.w, CV_8UC1);
    out.to_pixels(pred.data, ncnn::Mat::PIXEL_GRAY);

    // threshold binary
    cv::Mat bitmap;
    const float threshold = 0.3f;
    cv::threshold(pred, bitmap, threshold * 255, 255, cv::THRESH_BINARY);

    // boxes from bitmap
    {
        // should use dbnet post process, but I think unclip process is difficult to write
        // so simply implement expansion. This may lose detection accuracy
        // original implementation can be referenced
        // https://github.com/MhLiao/DB/blob/master/structure/representers/seg_detector_representer.py

        const float box_thresh = 0.6f;
        const float enlarge_ratio = 1.95f;

        const float min_size = 3 * scale;
        const int max_candidates = 1000;

        std::vector<std::vector<cv::Point> > contours;
        std::vector<cv::Vec4i> hierarchy;

        cv::findContours(bitmap, contours, hierarchy, cv::RETR_LIST, cv::CHAIN_APPROX_SIMPLE);

        contours.resize(std::min(contours.size(), (size_t)max_candidates));

        for (size_t i = 0; i < contours.size(); i++)
        {
            const std::vector<cv::Point>& contour = contours[i];
            if (contour.size() <= 2)
                continue;

            double score = contour_score(pred, contour);
            if (score < box_thresh)
                continue;

            cv::RotatedRect rrect = cv::minAreaRect(contour);

            float rrect_maxwh = std::max(rrect.size.width, rrect.size.height);
            if (rrect_maxwh < min_size)
                continue;

            int orientation = 0;
            if (rrect.angle >= -30 && rrect.angle <= 30 && rrect.size.height > rrect.size.width * 2.7)
            {
                // vertical text
                orientation = 1;
            }
            if ((rrect.angle <= -60 || rrect.angle >= 60) && rrect.size.width > rrect.size.height * 2.7)
            {
                // vertical text
                orientation = 1;
            }

            if (rrect.angle < -30)
            {
                // make orientation from -90 ~ -30 to 90 ~ 150
                rrect.angle += 180;
            }
            if (orientation == 0 && rrect.angle < 30)
            {
                // make it horizontal
                rrect.angle += 90;
                std::swap(rrect.size.width, rrect.size.height);
            }
            if (orientation == 1 && rrect.angle >= 60)
            {
                // make it vertical
                rrect.angle -= 90;
                std::swap(rrect.size.width, rrect.size.height);
            }

            // enlarge
            rrect.size.height += rrect.size.width * (enlarge_ratio - 1);
            rrect.size.width *= enlarge_ratio;

            // adjust offset to original unpadded
            rrect.center.x = (rrect.center.x - (wpad / 2)) / scale;
            rrect.center.y = (rrect.center.y - (hpad / 2)) / scale;
            rrect.size.width = (rrect.size.width) / scale;
            rrect.size.height = (rrect.size.height) / scale;

            Object obj;
            obj.rrect = rrect;
            obj.orientation = orientation;
            obj.prob = score;
            objects.push_back(obj);
        }
    }

    return 0;
}

int PPOCRv5::recognize(const cv::Mat& rgb, Object& object)
{
    cv::setNumThreads(1);

    float original_region_height = object.rrect.size.height;

    cv::RotatedRect padded_rrect = object.rrect;
    float padding_factor = 0.1f;
    padded_rrect.size.width += object.rrect.size.width * padding_factor;
    padded_rrect.size.height += object.rrect.size.height * padding_factor;

    Object padded_object = object;
    padded_object.rrect = padded_rrect;

    cv::Mat roi = get_rotate_crop_image(rgb, padded_object);

    if (original_region_height < 20.0f && roi.rows > 0) {
        float scale_factor = 20.0f / original_region_height;
        int new_height = (int)(roi.rows * scale_factor);
        int new_width = (int)(roi.cols * scale_factor);
        if (new_height <= 96 && new_width > 0) {
            cv::Mat upscaled;
            cv::resize(roi, upscaled, cv::Size(new_width, new_height), 0, 0, cv::INTER_LANCZOS4);
            roi = upscaled;
        }
    }

    ncnn::Mat in = ncnn::Mat::from_pixels(roi.data, ncnn::Mat::PIXEL_RGB2BGR, roi.cols, roi.rows);

    // ~/.paddlex/official_models/PP-OCRv5_mobile_rec/inference.yml
    const float mean_vals[3] = {127.5, 127.5, 127.5};
    const float norm_vals[3] = {1.0 / 127.5, 1.0 / 127.5, 1.0 / 127.5};
    in.substract_mean_normalize(mean_vals, norm_vals);

    ncnn::Extractor ex = ppocrv5_rec.create_extractor();

    if (ex.input("in0", in) != 0)
        return -1;

    ncnn::Mat out;
    if (ex.extract("out0", out) != 0)
        return -1;

    std::vector<int> tokens;
    std::vector<float> scores;

    for (int i = 0; i < out.h; i++)
    {
        const float* p = out.row(i);

        int index = 0;
        float max_score = -9999.f;
        for (int j = 0; j < out.w; j++)
        {
            float score = *p++;
            if (score > max_score)
            {
                max_score = score;
                index = j;
            }
        }

        tokens.push_back(index);
        scores.push_back(max_score);
    }

    int last_token = -1;
    int last_token_position = -1;

    for (size_t i = 0; i < tokens.size(); i++)
    {
        int index = tokens[i];
        float max_score = scores[i];

        if (index <= 0)
            continue;

        if (last_token == index && last_token_position >= 0) {
            bool found_blank_between = false;
            for (int j = i - 1; j > last_token_position; j--) {
                if (tokens[j] == 0) {
                    found_blank_between = true;
                    break;
                }
            }

            if (found_blank_between) {
                Character ch;
                ch.id = index - 1;
                ch.prob = max_score;
                object.text.push_back(ch);
                last_token = index;
                last_token_position = i;
            }
        } else {
            Character ch;
            ch.id = index - 1;
            ch.prob = max_score;
            object.text.push_back(ch);
            last_token = index;
            last_token_position = i;
        }
    }

    return 0;
}

std::string PPOCRv5::layout(const std::vector<Object>& objects) const
{
    // After detect() the long side of a horizontal box is rrect.size.height (OpenCV's angle
    // convention), enlarged by 1.95 together with the thickness.
    const float enlarge_ratio = 1.95f;

    struct Region
    {
        std::string text;
        float center_x;
        float center_y;
        float extent_x;
        float extent_y;
        float thickness;
        bool vertical;
    };

    std::vector<Region> regions;
    for (size_t i = 0; i < objects.size(); i++)
    {
        const Object& obj = objects[i];
        std::string text;
        for (size_t j = 0; j < obj.text.size(); j++)
        {
            const std::string& char_str = get_char(obj.text[j].id);
            if (char_str.empty())
            {
                if (!text.empty() && text.back() != ' ')
                    text += " ";
                continue;
            }
            text += char_str;
        }
        // Trim: the recognizer emits leading/trailing spaces around punctuation now and then.
        const size_t first = text.find_first_not_of(" \t");
        if (first == std::string::npos)
            continue;
        const size_t last = text.find_last_not_of(" \t");
        text = text.substr(first, last - first + 1);

        const float long_side = std::max(obj.rrect.size.width, obj.rrect.size.height);
        const float short_side = std::min(obj.rrect.size.width, obj.rrect.size.height);
        const bool vertical = obj.orientation == 1;
        regions.push_back(Region{
            text,
            obj.rrect.center.x,
            obj.rrect.center.y,
            vertical ? short_side : long_side,
            vertical ? long_side : short_side,
            short_side / enlarge_ratio,
            vertical,
        });
    }
    if (regions.empty())
        return std::string();

    std::sort(regions.begin(), regions.end(), [](const Region& a, const Region& b) {
        return a.center_y < b.center_y;
    });

    // Group boxes into text lines: two boxes share a line when their vertical ranges overlap by
    // more than half of the thinner one. Vertical text never joins a line.
    std::vector<std::vector<size_t> > lines;
    for (size_t i = 0; i < regions.size(); i++)
    {
        if (regions[i].vertical)
        {
            lines.push_back({i});
            continue;
        }
        bool found_line = false;
        for (size_t l = 0; l < lines.size(); l++)
        {
            const Region& first = regions[lines[l][0]];
            if (first.vertical)
                continue;
            const float overlap = std::min(regions[i].center_y + regions[i].extent_y / 2, first.center_y + first.extent_y / 2)
                                - std::max(regions[i].center_y - regions[i].extent_y / 2, first.center_y - first.extent_y / 2);
            const float limit = 0.5f * std::min(regions[i].extent_y, first.extent_y);
            if (overlap > limit)
            {
                lines[l].push_back(i);
                found_line = true;
                break;
            }
        }
        if (!found_line)
            lines.push_back({i});
    }

    std::vector<std::vector<Region> > ordered_lines;
    for (size_t l = 0; l < lines.size(); l++)
    {
        std::vector<size_t> line = lines[l];
        std::sort(line.begin(), line.end(), [&regions](size_t a, size_t b) {
            return regions[a].center_x < regions[b].center_x;
        });

        std::vector<Region> merged;
        for (size_t k = 0; k < line.size(); k++)
        {
            const Region& region = regions[line[k]];
            // A dot detected as its own box right after a box is the end of that sentence.
            const bool is_single_dot = region.text == ".";
            if (is_single_dot && k > 0 && !merged.empty() && !regions[line[k - 1]].vertical)
            {
                const Region& previous = regions[line[k - 1]];
                const float previous_right = previous.center_x + previous.extent_x / 2;
                if (region.center_x > previous_right)
                {
                    merged.back().text += ".";
                    continue;
                }
            }
            merged.push_back(region);
        }
        ordered_lines.push_back(merged);
    }

    // Paragraph breaks: a line that sits clearly lower than the usual line pitch of this page.
    std::vector<float> pitches;
    std::vector<float> line_y;
    std::vector<float> line_thickness;
    for (size_t l = 0; l < ordered_lines.size(); l++)
    {
        float sum_y = 0.f;
        float sum_t = 0.f;
        for (size_t k = 0; k < ordered_lines[l].size(); k++)
        {
            sum_y += ordered_lines[l][k].center_y;
            sum_t += ordered_lines[l][k].thickness;
        }
        line_y.push_back(sum_y / ordered_lines[l].size());
        line_thickness.push_back(sum_t / ordered_lines[l].size());
        if (l > 0)
            pitches.push_back(line_y[l] - line_y[l - 1]);
    }
    float median_pitch = 0.f;
    if (!pitches.empty())
    {
        std::vector<float> sorted = pitches;
        std::sort(sorted.begin(), sorted.end());
        median_pitch = sorted[sorted.size() / 2];
    }

    std::string result;
    for (size_t l = 0; l < ordered_lines.size(); l++)
    {
        std::string line_text;
        for (size_t k = 0; k < ordered_lines[l].size(); k++)
        {
            if (!line_text.empty())
                line_text += " ";
            line_text += ordered_lines[l][k].text;
        }
        if (line_text.empty())
            continue;
        if (!result.empty())
        {
            const float pitch = line_y[l] - line_y[l - 1];
            const float thickness = std::max(1.f, (line_thickness[l] + line_thickness[l - 1]) / 2);
            result += speechnotes::ocr::is_paragraph_break(pitch, thickness, median_pitch) ? "\n\n" : "\n";
        }
        result += line_text;
    }
    return result;
}

std::string PPOCRv5::read(const cv::Mat& rgb)
{
    std::vector<Object> objects;
    if (detect(rgb, objects) != 0)
        return std::string();

    #pragma omp parallel for num_threads(ncnn::get_big_cpu_count()) schedule(dynamic)
    for (size_t i = 0; i < objects.size(); i++)
    {
        recognize(rgb, objects[i]);
    }

    return layout(objects);
}
