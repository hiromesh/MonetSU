#pragma once

#include <stdint.h>

struct SchedAlgoState {
    int uclamp_min;
    int thermal_guard;
    int cflm_step_index;
    int64_t last_cflm_step_ts_ms;
    int jank_streak;
    int boost_active;
};

struct SchedAlgoInput {
    int64_t now_ms;
    float last_frame_ms;
    int64_t last_frame_ts_ms;
    int has_frame_sample;
    float util_max;
    float temp_c;
    int thermal_status;
    int freq_step_count;
    int cflm_floor_step;
};

struct SchedAlgoOutput {
    int uclamp_min;
    int request_boost;
    int thermal_guard;
    int cflm_step_index;
    int next_poll_ms;
    float normalized_error;
};

static constexpr int SCHED_NORMAL_BOOST_MS = 400;
static constexpr int SCHED_NORMAL_BOOST_UCLAMP = 384;
static constexpr int SCHED_GAME_TARGET_FPS = 60;
static constexpr float SCHED_GAME_MARGIN_FPS = 1.5f;
static constexpr float SCHED_GAME_SOFT_LIMIT_C = 42.0f;
static constexpr float SCHED_GAME_RESUME_C = 39.0f;
static constexpr int SCHED_GAME_THERMAL_STATUS_TRIGGER = 2;
static constexpr int SCHED_GAME_CFLM_STEP_INTERVAL_MS = 2000;
static constexpr float SCHED_GAME_CFLM_MIN_RATIO = 0.55f;
static constexpr float SCHED_GAME_K_UP = 450.0f;
static constexpr float SCHED_GAME_K_DOWN = 60.0f;
static constexpr float SCHED_GAME_DEADZONE = 0.04f;
static constexpr int SCHED_GAME_MAX_UCLAMP_MIN = 1024;

enum SchedGameCorePolicy {
    SCHED_CORE_PRIME_TWO_MID = 0,
    SCHED_CORE_BIG_TWO_MID = 1,
    SCHED_CORE_PRIME_TWO_BIG = 2,
    SCHED_CORE_ALL_BIG = 3
};

void sched_algo_reset(SchedAlgoState *state);

void sched_algo_step_game(SchedAlgoState *state, const SchedAlgoInput *input, SchedAlgoOutput *out);

void sched_compute_game_affinity_masks(uint64_t top_app_mask, uint64_t little_mask,
                                       uint64_t mid_mask, uint64_t big_mask, uint64_t prime_mask,
                                       SchedGameCorePolicy policy,
                                       uint64_t *primary_mask_out, uint64_t *secondary_mask_out);

uint64_t sched_select_top_cores_mask(const uint64_t *thread_masks, int count);
