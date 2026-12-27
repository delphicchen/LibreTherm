// The fusion code's worker threads (fusion_wide.cpp, fusion_hd.cpp): one job at a time, as the
// render and the present thread both compose frames.
#pragma once

#include <mutex>

#include "row_pool.h"

constexpr int FUSION_BANDS = 4;

inline std::mutex& fusionMutex() {
    static std::mutex* m = new std::mutex;
    return *m;
}

inline RowPool& fusionPool() {
    static RowPool* p = new RowPool(FUSION_BANDS - 1);   // lives for the process, as frame_interp's
    return *p;
}
