#include "sched_algo.h"

#include <math.h>

static int clamp_int(int value, int low, int high) {
    if (value < low) return low;
    if (value > high) return high;
    return value;
}

static float clamp_float(float value, float low, float high) {
    if (value < low) return low;
    if (value > high) return high;
    return value;
}

void sched_algo_reset(SchedAlgoState *state) {
    state->uclamp_min = 0;
    state->thermal_guard = 0;
    state->cflm_step_index = 0;
    state->last_cflm_step_ts_ms = 0;
    state->jank_streak = 0;
    state->boost_active = 0;
}

void sched_algo_step_game(SchedAlgoState *state, const SchedAlgoInput *input, SchedAlgoOutput *out) {
    const int hw_max_step = input->freq_step_count > 0 ? input->freq_step_count - 1 : 0;
    const int max_step = (input->cflm_floor_step > 0 && input->cflm_floor_step < hw_max_step)
            ? input->cflm_floor_step
            : hw_max_step;

    // 外环：系统热状态（MODERATE 及以上）与表皮双阈值回滞优先于游戏性能需求。
    if (!state->thermal_guard) {
        if (input->thermal_status >= SCHED_GAME_THERMAL_STATUS_TRIGGER
            || input->temp_c >= SCHED_GAME_SOFT_LIMIT_C) {
            state->thermal_guard = 1;
        }
    } else if (input->thermal_status < SCHED_GAME_THERMAL_STATUS_TRIGGER
               && input->temp_c <= SCHED_GAME_RESUME_C) {
        state->thermal_guard = 0;
    }

    float normalized_error = 0.0f;
    if (input->has_frame_sample) {
        const float target_ms = 1000.0f / (static_cast<float>(SCHED_GAME_TARGET_FPS) - SCHED_GAME_MARGIN_FPS);
        float stall_ms = 0.0f;
        if (input->last_frame_ts_ms > 0 && input->now_ms > input->last_frame_ts_ms) {
            stall_ms = static_cast<float>(input->now_ms - input->last_frame_ts_ms);
        }
        const float effective_ms = input->last_frame_ms > stall_ms ? input->last_frame_ms : stall_ms;
        normalized_error = (effective_ms / target_ms) - 1.0f;
    }

    const bool can_step_cflm = (state->last_cflm_step_ts_ms == 0)
            || (input->now_ms - state->last_cflm_step_ts_ms >= SCHED_GAME_CFLM_STEP_INTERVAL_MS);

    if (state->thermal_guard) {
        state->boost_active = 0;
        state->jank_streak = 0;
        if (can_step_cflm && state->cflm_step_index < max_step) {
            state->cflm_step_index = clamp_int(state->cflm_step_index + 1, 0, max_step);
            state->last_cflm_step_ts_ms = input->now_ms;
        }
        const int thermal_cap = static_cast<int>(SCHED_GAME_MAX_UCLAMP_MIN * 0.6f);
        if (state->uclamp_min > thermal_cap) {
            state->uclamp_min = thermal_cap;
        } else if (state->uclamp_min > 0) {
            state->uclamp_min = clamp_int(state->uclamp_min - 24, 0, thermal_cap);
        }
        out->uclamp_min = state->uclamp_min;
        out->request_boost = 0;
        out->thermal_guard = 1;
        out->cflm_step_index = state->cflm_step_index;
        out->next_poll_ms = 250;
        out->normalized_error = normalized_error;
        return;
    }

    if (state->cflm_step_index > 0 && can_step_cflm) {
        state->cflm_step_index--;
        state->last_cflm_step_ts_ms = input->now_ms;
    } else if (state->cflm_step_index == 0) {
        state->last_cflm_step_ts_ms = 0;
    }

    if (!input->has_frame_sample) {
        state->boost_active = 0;
        state->jank_streak = 0;
        out->uclamp_min = state->uclamp_min;
        out->request_boost = 0;
        out->thermal_guard = 0;
        out->cflm_step_index = state->cflm_step_index;
        out->next_poll_ms = 500;
        out->normalized_error = 0.0f;
        return;
    }

    const float util = clamp_float(input->util_max, 0.0f, 1.0f);
    int next_poll_ms = 500;

    if (fabsf(normalized_error) <= SCHED_GAME_DEADZONE) {
        state->jank_streak = 0;
        state->boost_active = 0;
    } else if (normalized_error > SCHED_GAME_DEADZONE) {
        next_poll_ms = 100;
        if (util >= 0.55f || normalized_error > 0.25f) {
            const int delta = static_cast<int>(ceilf(SCHED_GAME_K_UP * normalized_error));
            state->uclamp_min = clamp_int(state->uclamp_min + delta, 0, SCHED_GAME_MAX_UCLAMP_MIN);
            state->jank_streak++;
            state->boost_active = (state->jank_streak >= 2 && normalized_error > 0.15f) ? 1 : 0;
        } else {
            // 等待锁、IO 或网络造成的掉帧不抬高频率。
            state->jank_streak = 0;
            state->boost_active = 0;
        }
    } else {
        state->jank_streak = 0;
        state->boost_active = 0;
        const int delta = static_cast<int>(floorf(SCHED_GAME_K_DOWN * normalized_error));
        state->uclamp_min = clamp_int(state->uclamp_min + (delta < 0 ? delta : -1), 0, SCHED_GAME_MAX_UCLAMP_MIN);
    }

    out->uclamp_min = state->uclamp_min;
    out->request_boost = state->boost_active;
    out->thermal_guard = 0;
    out->cflm_step_index = state->cflm_step_index;
    out->next_poll_ms = next_poll_ms;
    out->normalized_error = normalized_error;
}

static uint64_t pick_mask_with_fallback(uint64_t top_app_mask, uint64_t preferred,
                                        uint64_t alternate, uint64_t little_mask) {
    if ((preferred & top_app_mask) != 0) {
        return preferred & top_app_mask;
    }
    if ((alternate & top_app_mask) != 0) {
        return alternate & top_app_mask;
    }
    return top_app_mask & ~little_mask;
}

void sched_compute_game_affinity_masks(uint64_t top_app_mask, uint64_t little_mask,
                                       uint64_t mid_mask, uint64_t big_mask, uint64_t prime_mask,
                                       SchedGameCorePolicy policy,
                                       uint64_t *primary_mask_out, uint64_t *secondary_mask_out) {
    if (top_app_mask == 0) {
        *primary_mask_out = 0;
        *secondary_mask_out = 0;
        return;
    }
    uint64_t primary_pref = big_mask;
    uint64_t primary_alt = mid_mask;
    uint64_t secondary_pref = mid_mask;
    uint64_t secondary_alt = big_mask;
    if (policy == SCHED_CORE_PRIME_TWO_MID) {
        primary_pref = prime_mask;
        primary_alt = big_mask;
        secondary_pref = mid_mask;
        secondary_alt = big_mask;
    } else if (policy == SCHED_CORE_PRIME_TWO_BIG) {
        primary_pref = prime_mask;
        primary_alt = big_mask;
        secondary_pref = big_mask;
        secondary_alt = mid_mask;
    } else if (policy == SCHED_CORE_ALL_BIG) {
        primary_pref = big_mask;
        primary_alt = mid_mask;
        secondary_pref = big_mask;
        secondary_alt = mid_mask;
    }
    // 严格与 top-app cpuset 取交集，首选集群不可用时退回备选高性能集群。
    *primary_mask_out = pick_mask_with_fallback(top_app_mask, primary_pref, primary_alt, little_mask);
    *secondary_mask_out = pick_mask_with_fallback(top_app_mask, secondary_pref, secondary_alt, little_mask);
}

uint64_t sched_select_top_cores_mask(const uint64_t *thread_masks, int count) {
    if (thread_masks == nullptr || count <= 0) {
        return 0;
    }
    int unique_count = 0;
    uint64_t unique_masks[16] = {};
    int unique_hits[16] = {};

    for (int i = 0; i < count; ++i) {
        const uint64_t mask = thread_masks[i];
        if (mask == 0) continue;
        int found = -1;
        for (int j = 0; j < unique_count; ++j) {
            if (unique_masks[j] == mask) {
                found = j;
                break;
            }
        }
        if (found >= 0) {
            unique_hits[found]++;
        } else if (unique_count < 16) {
            unique_masks[unique_count] = mask;
            unique_hits[unique_count] = 1;
            unique_count++;
        }
    }

    if (unique_count == 0) return 0;
    if (unique_count == 1) return unique_masks[0];

    int mode_index = 0;
    for (int i = 1; i < unique_count; ++i) {
        if (unique_hits[i] > unique_hits[mode_index]) {
            mode_index = i;
        }
    }
    uint64_t focused = 0;
    for (int i = 0; i < unique_count; ++i) {
        if (i != mode_index) focused |= unique_masks[i];
    }
    return focused != 0 ? focused : unique_masks[mode_index];
}
