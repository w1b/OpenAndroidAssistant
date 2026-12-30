// SPDX-License-Identifier: AGPL-3.0-or-later
// Optional stage timers: build with -DPRD_PROFILE to print where the time goes when the process ends.
#pragma once
#ifdef PRD_PROFILE
#include <cstdio>
#include <map>
#include <string>
#include <time.h>
struct ProfileTable {
  std::map<std::string, std::pair<double, long>> t;
  ~ProfileTable() { double s = 0; for (auto& [k, v] : t) if (k.find('.') == k.npos) s += v.first; for (auto& [k, v] : t) fprintf(stderr, "%-22s %9.2f ms %5.1f%% %8ld calls\n", k.c_str(), v.first * 1e3, 100 * v.first / s, v.second); }
};
inline ProfileTable g_profile;
struct ProfileScope {
  const char* k; double t0; static double now() { timespec t; clock_gettime(CLOCK_MONOTONIC, &t); return t.tv_sec + 1e-9 * t.tv_nsec; }
  explicit ProfileScope(const char* n) : k(n), t0(now()) {} ~ProfileScope() { auto& e = g_profile.t[k]; e.first += now() - t0; e.second++; }
};
#define PROFILE_CAT2(a, b) a##b
#define PROFILE_CAT(a, b) PROFILE_CAT2(a, b)
#define PROFILE(name) ProfileScope PROFILE_CAT(profile_, __LINE__)(name)
#else
#define PROFILE(name) (void)0
#endif
