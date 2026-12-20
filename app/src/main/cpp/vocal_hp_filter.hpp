#pragma once

#include <cmath>

namespace voxsplit {

class HighPass80Hz {
public:
    explicit HighPass80Hz(float sampleRate = 48000.0f) {
        const float sr = (std::isfinite(sampleRate) && sampleRate > 0.0f) ? sampleRate : 48000.0f;
        const float rc = 1.0f / (2.0f * 3.14159265f * 80.0f);
        const float dt = 1.0f / sr;
        alpha_ = rc / (rc + dt);
    }

    float process(float x) {
        const float clean = std::isfinite(x) ? x : 0.0f;
        const float y = alpha_ * (prevY_ + clean - prevX_);
        prevX_ = clean;
        prevY_ = std::isfinite(y) ? y : 0.0f;
        return prevY_;
    }

    void reset() {
        prevX_ = 0.0f;
        prevY_ = 0.0f;
    }

private:
    float alpha_{0.9896f};
    float prevX_{0.0f};
    float prevY_{0.0f};
};

} // namespace voxsplit
