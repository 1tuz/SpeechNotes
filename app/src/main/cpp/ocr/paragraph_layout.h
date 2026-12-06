#ifndef SPEECHNOTES_OCR_PARAGRAPH_LAYOUT_H
#define SPEECHNOTES_OCR_PARAGRAPH_LAYOUT_H

namespace speechnotes::ocr {

// Detection boxes are expanded before OCR; even after correcting their short side back to the
// text thickness, ordinary baselines can sit about three times that thickness apart. A larger
// first threshold avoids treating every row as a paragraph while the page median catches larger
// gaps between paragraphs.
inline bool is_paragraph_break(float pitch, float thickness, float median_pitch) {
    const bool far_from_baseline = pitch > 3.5f * thickness;
    const bool far_from_page_rhythm = median_pitch > 0.f &&
        pitch > 1.35f * median_pitch && pitch > 1.6f * thickness;
    return far_from_baseline || far_from_page_rhythm;
}

} // namespace speechnotes::ocr

#endif
