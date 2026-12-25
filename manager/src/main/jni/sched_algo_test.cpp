#include "sched_algo.h"

#include <assert.h>
#include <stdio.h>

static void test_asymmetric_and_util_gating() {
    SchedAlgoState state{};
    sched_algo_reset(&state);
    SchedAlgoOutput out{};

    // 等待型掉帧（util 低且超时未超过 25%）：不抬高 uclamp.min，不触发 boost。
    SchedAlgoInput wait_jank{1000, 20.0f, 1000, 1, 0.30f, 36.0f, 0, 8};
    sched_algo_step_game(&state, &wait_jank, &out);
    assert(out.uclamp_min == 0);
    assert(out.request_boost == 0);
    assert(out.next_poll_ms == 100);

    // 算力不足连续掉帧：快升并在第二次超时后申请 boost。
    SchedAlgoInput cpu_jank{1100, 22.0f, 1100, 1, 0.85f, 36.0f, 0, 8};
    sched_algo_step_game(&state, &cpu_jank, &out);
    assert(out.uclamp_min > 0);
    assert(out.request_boost == 0);
    const int first_up = out.uclamp_min;

    sched_algo_step_game(&state, &cpu_jank, &out);
    assert(out.uclamp_min > first_up);
    assert(out.request_boost == 1);
    const int after_two = out.uclamp_min;

    // 帧预算富余：以低于升频的步幅保守回落并撤除 boost。
    SchedAlgoInput headroom{1200, 12.0f, 1200, 1, 0.40f, 36.0f, 0, 8};
    sched_algo_step_game(&state, &headroom, &out);
    assert(out.request_boost == 0);
    assert(out.uclamp_min < after_two);
    assert(after_two - out.uclamp_min < first_up);
    assert(out.next_poll_ms == 500);
}

static void test_stall_compensation_and_deadzone() {
    SchedAlgoState state{};
    sched_algo_reset(&state);
    SchedAlgoOutput out{};

    // 死区保持：target_ms = 1000 / 58.5 = 17.09ms。
    SchedAlgoInput steady{1000, 17.0f, 1000, 1, 0.80f, 36.0f, 0, 8};
    sched_algo_step_game(&state, &steady, &out);
    assert(out.uclamp_min == 0);
    assert(out.next_poll_ms == 500);

    // 即使 last_frame_ms 很小，长时间未提交新帧仍触发算力救帧。
    SchedAlgoInput stall{1080, 10.0f, 1000, 1, 0.20f, 36.0f, 0, 8};
    sched_algo_step_game(&state, &stall, &out);
    assert(out.normalized_error > 3.0f);
    assert(out.uclamp_min > 0);
    assert(out.next_poll_ms == 100);
}

static void test_thermal_hysteresis_and_cflm_steps() {
    SchedAlgoState state{};
    sched_algo_reset(&state);
    state.uclamp_min = 900;
    state.boost_active = 1;
    SchedAlgoOutput out{};

    SchedAlgoInput hot{1000, 20.0f, 1000, 1, 0.90f, 42.0f, 0, 5};
    sched_algo_step_game(&state, &hot, &out);
    assert(out.thermal_guard == 1);
    assert(out.request_boost == 0);
    assert(out.cflm_step_index == 1);
    assert(out.uclamp_min <= static_cast<int>(SCHED_GAME_MAX_UCLAMP_MIN * 0.6f));

    SchedAlgoInput warm{1100, 20.0f, 1100, 1, 0.90f, 40.0f, 0, 5};
    sched_algo_step_game(&state, &warm, &out);
    assert(out.thermal_guard == 1);
    assert(out.cflm_step_index == 2);

    SchedAlgoInput sys_throttle{1200, 20.0f, 1200, 1, 0.90f, 35.0f, 1, 5};
    sched_algo_step_game(&state, &sys_throttle, &out);
    assert(out.thermal_guard == 1);
    assert(out.cflm_step_index == 3);

    SchedAlgoInput cool{1300, 14.0f, 1300, 1, 0.50f, 38.5f, 0, 5};
    sched_algo_step_game(&state, &cool, &out);
    assert(out.thermal_guard == 0);
    assert(out.cflm_step_index == 2);
}

static void test_affinity_and_top_cores() {
    const uint64_t little = 0b00000011ULL;
    const uint64_t prime = 0b10000000ULL;
    const uint64_t top_app = 0b11111111ULL;

    assert(sched_compute_game_affinity_mask(top_app, little, prime, 0) == 0b11111100ULL);
    assert(sched_compute_game_affinity_mask(top_app, little, prime, 1) == prime);
    assert(sched_compute_game_affinity_mask(0b00011111ULL, little, prime, 1) == 0ULL);

    const uint64_t masks[5] = {0xFF, 0xFF, 0xFF, 0x80, 0x1C};
    assert(sched_select_top_cores_mask(masks, 5) == 0x9CULL);
}

int main() {
    test_asymmetric_and_util_gating();
    test_stall_compensation_and_deadzone();
    test_thermal_hysteresis_and_cflm_steps();
    test_affinity_and_top_cores();
    printf("sched_algo_test: PASS\n");
    return 0;
}
