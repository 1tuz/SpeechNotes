#include "../../main/cpp/ocr/paragraph_layout.h"

#include <cassert>

int main() {
    // The Russian fixture has ordinary row pitches around 63–70 px and adjusted text thickness
    // around 20 px. They must remain line breaks, not separate paragraphs.
    assert(!speechnotes::ocr::is_paragraph_break(63.f, 20.f, 66.f));
    assert(!speechnotes::ocr::is_paragraph_break(70.f, 20.f, 66.f));

    // The wider gap before the next paragraph is about 114 px in the same fixture.
    assert(speechnotes::ocr::is_paragraph_break(114.f, 20.f, 66.f));
    assert(speechnotes::ocr::is_paragraph_break(78.f, 20.f, 0.f));
}
