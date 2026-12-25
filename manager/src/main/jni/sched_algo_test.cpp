#include "sched_algo.h"

#include <assert.h>
#include <stdio.h>

static void test_asymmetric_and_util_gating() {
    SchedAlgoState state{};
    sched_algo_reset(&state);
    SchedAlgoOutput out{};

    // 等待型掉帧（util 低且超时未超过 25%）：不抬高 uclamp.min，不触发 boost。
    SchedAlgoInput wait_jank{1000, 20.0f, 1000, 1, 0.30f, 36.0f, 0, 8, 4};
    sched_algo_step_game(&state, &wait_jank, &out);
    assert(out.uclamp_min == 0);
    assert(out.request_boost == 0);
    assert(out.next_poll_ms == 100);

    // 算力不足连续掉帧：快升并在第二次超时后申请 boost。
    SchedAlgoInput cpu_jank{1100, 22.0f, 1100, 1, 0.85f, 36.0f, 0, 8, 4};
    sched_algo_step_game(&state, &cpu_jank, &out);
    assert(out.uclamp_min > 0);
    assert(out.request_boost == 0);
    const int first_up = out.uclamp_min;

    sched_algo_step_game(&state, &cpu_jank, &out);
    assert(out.uclamp_min > first_up);
    assert(out.request_boost == 1);
    const int after_two = out.uclamp_min;

    // 帧预算富余：以低于升频的步幅保守回落并撤除 boost。
    SchedAlgoInput headroom{1200, 12.0f, 1200, 1, 0.40f, 36.0f, 0, 8, 4};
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
    SchedAlgoInput steady{1000, 17.0f, 1000, 1, 0.80f, 36.0f, 0, 8, 4};
    sched_algo_step_game(&state, &steady, &out);
    assert(out.uclamp_min == 0);
    assert(out.next_poll_ms == 500);

    // 即使 last_frame_ms 很小，长时间未提交新帧仍触发算力救帧。
    SchedAlgoInput stall{1080, 10.0f, 1000, 1, 0.20f, 36.0f, 0, 8, 4};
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

    // thermal_status == 1（LIGHT）且表皮未达 42°C 时不触发热保护。
    SchedAlgoInput light{900, 20.0f, 900, 1, 0.90f, 39.9f, 1, 5, 2};
    sched_algo_step_game(&state, &light, &out);
    assert(out.thermal_guard == 0);
    assert(out.cflm_step_index == 0);

    // 达到 42.0°C 立即进入保护并下调 1 档，2000 ms 内不重复下调。
    SchedAlgoInput hot{1000, 20.0f, 1000, 1, 0.90f, 42.0f, 1, 5, 2};
    sched_algo_step_game(&state, &hot, &out);
    assert(out.thermal_guard == 1);
    assert(out.request_boost == 0);
    assert(out.cflm_step_index == 1);
    assert(out.uclamp_min <= static_cast<int>(SCHED_GAME_MAX_UCLAMP_MIN * 0.6f));

    SchedAlgoInput warm_too_soon{1500, 20.0f, 1500, 1, 0.90f, 40.0f, 1, 5, 2};
    sched_algo_step_game(&state, &warm_too_soon, &out);
    assert(out.thermal_guard == 1);
    assert(out.cflm_step_index == 1);

    // 超过 2000 ms 且处于 MODERATE（status=2）时继续下调至 floor_step=2 并锁定。
    SchedAlgoInput sys_throttle{3000, 20.0f, 3000, 1, 0.90f, 35.0f, 2, 5, 2};
    sched_algo_step_game(&state, &sys_throttle, &out);
    assert(out.thermal_guard == 1);
    assert(out.cflm_step_index == 2);

    SchedAlgoInput floor_hold{5500, 20.0f, 5500, 1, 0.90f, 35.0f, 2, 5, 2};
    sched_algo_step_game(&state, &floor_hold, &out);
    assert(out.thermal_guard == 1);
    assert(out.cflm_step_index == 2);

    // 降温至 39.0°C 以下且热状态低于 MODERATE 时恢复，并在 2000 ms 节拍下逐档回升。
    SchedAlgoInput cool{6000, 14.0f, 6000, 1, 0.50f, 38.5f, 1, 5, 2};
    sched_algo_step_game(&state, &cool, &out);
    assert(out.thermal_guard == 0);
    assert(out.cflm_step_index == 1);

    SchedAlgoInput cool_hold{7000, 14.0f, 7000, 1, 0.50f, 38.5f, 0, 5, 2};
    sched_algo_step_game(&state, &cool_hold, &out);
    assert(out.thermal_guard == 0);
    assert(out.cflm_step_index == 1);

    SchedAlgoInput cool_step{8000, 14.0f, 8000, 1, 0.50f, 38.5f, 0, 5, 2};
    sched_algo_step_game(&state, &cool_step, &out);
    assert(out.thermal_guard == 0);
    assert(out.cflm_step_index == 0);
}

static void test_affinity_and_top_cores() {
    const uint64_t little = 0b00000011ULL;
    const uint64_t mid = 0b01100000ULL;
    const uint64_t big = 0b00011100ULL;
    const uint64_t prime = 0b10000000ULL;
    const uint64_t top_app = 0b11111111ULL;
    uint64_t primary = 0;
    uint64_t secondary = 0;

    sched_compute_game_affinity_masks(top_app, little, mid, big, prime,
                                      SCHED_CORE_PRIME_TWO_MID, &primary, &secondary);
    assert(primary == prime);
    assert(secondary == mid);

    sched_compute_game_affinity_masks(top_app, little, mid, big, prime,
                                      SCHED_CORE_BIG_TWO_MID, &primary, &secondary);
    assert(primary == big);
    assert(secondary == mid);

    sched_compute_game_affinity_masks(top_app, little, mid, big, prime,
                                      SCHED_CORE_PRIME_TWO_BIG, &primary, &secondary);
    assert(primary == prime);
    assert(secondary == big);

    sched_compute_game_affinity_masks(top_app, little, mid, big, prime,
                                      SCHED_CORE_ALL_BIG, &primary, &secondary);
    assert(primary == big);
    assert(secondary == big);

    sched_compute_game_affinity_masks(0b01100011ULL, little, mid, big, prime,
                                      SCHED_CORE_BIG_TWO_MID, &primary, &secondary);
    assert(primary == mid);
    assert(secondary == mid);

    sched_compute_game_affinity_masks(top_app, 0b00001111ULL, 0ULL, 0ULL, 0ULL,
                                      SCHED_CORE_PRIME_TWO_BIG, &primary, &secondary);
    assert(primary == 0b11110000ULL);
    assert(secondary == 0b11110000ULL);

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
