// SPDX-License-Identifier: AGPL-3.0-or-later
// Hooks for the tests; not part of the public interface.
#pragma once
#include "../include/paradee_tts.h"
#include "engine.h"
// Limits the instruction set of engines loaded from now on: 0 plain, 1 dotprod, 2 i8mm; +4 forbids half precision; -1 no limit.
void paradee_force_isa(int isa);
// Runs a job as given (pads included, optional injected noise and taps).
int paradee_run(paradee* p, prd::Job job, int32_t* durations);
