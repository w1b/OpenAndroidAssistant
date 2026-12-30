// SPDX-License-Identifier: AGPL-3.0-or-later
#pragma once
#include <vector>

namespace prd {

// Plays speech `rate` times as fast (above 1) without changing its pitch: overlapping 40 ms pieces of x are laid closer together, each
// moved by up to 12.5 ms to where it best continues the wave before it (WSOLA). 24 kHz.
std::vector<float> stretch(const std::vector<float>& x, double rate);

}  // namespace prd
