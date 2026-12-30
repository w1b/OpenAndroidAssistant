// Copyright 2026 OpenAndroidAssistant contributors
// SPDX-License-Identifier: AGPL-3.0-or-later

#pragma once

#include <cstdint>
#include <type_traits>

#ifdef __ANDROID__

#include <android/performance_hint.h>
#include <dlfcn.h>
#include <time.h>
#include <unistd.h>

// Asks Android to keep the clocks up while the model works. Between two steps the GPU has nothing to do for a few
// milliseconds. It takes that for a light load and slows down, its memory by half, in the middle of the next step.
// Without steps Android forgets the request by itself.
class Pace {
public:
    ~Pace() {
        if (session != nullptr) {
            APerformanceHint_closeSession(session);
        }
    }

    // Work is about to start on this thread, after a pause: don't wait for the load to show.
    void hurry() {
        if (open() && increase != nullptr) {
            increase(session, true, true, "start");
        }
    }

    // A step took place on this thread: it began at start, the processor was done with it at submitted, the GPU now.
    void step(int64_t start, int64_t submitted) {
        if (!open()) {
            return;
        }
        const int64_t end = now();
        if (steps++ % 4 == 0 && increase != nullptr) {
            increase(session, true, true, "step");
        }
        if (report == nullptr) {
            APerformanceHint_reportActualWorkDuration(session, end - start);
            return;
        }
        set_start(work, start);
        set_total(work, end - start);
        set_cpu(work, submitted - start + 1);
        set_gpu(work, end - submitted);
        report(session, work);
    }

    static int64_t now() {
        timespec t;
        clock_gettime(CLOCK_MONOTONIC, &t);
        return t.tv_sec * 1000000000ll + t.tv_nsec;
    }

private:
    // Shorter than any step, so there's always reason to go faster.
    static constexpr int64_t target = 20000000;

    APerformanceHintSession * session = nullptr;
    int32_t                   thread  = 0;
    uint32_t                  steps   = 0;

    // Newer than the oldest Android the app runs on.
    int (*increase)(APerformanceHintSession *, bool, bool, const char *) = nullptr; // 36
    int (*report)(APerformanceHintSession *, AWorkDuration *) = nullptr;            // 35, as the rest
    void (*set_start)(AWorkDuration *, int64_t) = nullptr;
    void (*set_total)(AWorkDuration *, int64_t) = nullptr;
    void (*set_cpu)(AWorkDuration *, int64_t) = nullptr;
    void (*set_gpu)(AWorkDuration *, int64_t) = nullptr;
    AWorkDuration * work = nullptr;

    // Not every phone has sessions. thread stays set, so it's asked only once.
    bool open() {
        if (thread == gettid()) {
            return session != nullptr;
        }
        if (session != nullptr) {
            APerformanceHint_closeSession(session);
            session = nullptr;
        }
        thread = gettid();
        APerformanceHintManager * manager = APerformanceHint_getManager();
        session = manager != nullptr ? APerformanceHint_createSession(manager, &thread, 1, target) : nullptr;
        if (session == nullptr) {
            return false;
        }
        void * lib = dlopen("libandroid.so", RTLD_NOW);
        const auto find = [&](auto & f, const char * name) { f = reinterpret_cast<std::decay_t<decltype(f)>>(dlsym(lib, name)); };
        AWorkDuration * (*create)() = nullptr;
        find(increase, "APerformanceHint_notifyWorkloadIncrease");
        find(create, "AWorkDuration_create");
        find(set_start, "AWorkDuration_setWorkPeriodStartTimestampNanos");
        find(set_total, "AWorkDuration_setActualTotalDurationNanos");
        find(set_cpu, "AWorkDuration_setActualCpuDurationNanos");
        find(set_gpu, "AWorkDuration_setActualGpuDurationNanos");
        if (work == nullptr && create != nullptr) {
            work = create(); // kept as long as the process
        }
        if (work != nullptr && set_start != nullptr && set_total != nullptr && set_cpu != nullptr && set_gpu != nullptr) {
            find(report, "APerformanceHint_reportActualWorkDuration2");
        }
        return true;
    }
};

#else

struct Pace {
    void step(int64_t, int64_t) {}
    static int64_t now() { return 0; }
};

#endif
