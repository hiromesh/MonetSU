#include "sched_algo.h"

#include <ctype.h>
#include <dirent.h>
#include <errno.h>
#include <fcntl.h>
#include <math.h>
#include <poll.h>
#include <sched.h>
#include <signal.h>
#include <stddef.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/socket.h>
#include <sys/syscall.h>
#include <sys/un.h>
#include <time.h>
#include <unistd.h>

#ifndef SCHED_FLAG_KEEP_ALL
#define SCHED_FLAG_KEEP_ALL 0x06
#endif
#ifndef SCHED_FLAG_UTIL_CLAMP_MIN
#define SCHED_FLAG_UTIL_CLAMP_MIN 0x20
#endif
#ifndef SCHED_FLAG_UTIL_CLAMP_MAX
#define SCHED_FLAG_UTIL_CLAMP_MAX 0x40
#endif

struct KernelSchedAttr {
    uint32_t size;
    uint32_t sched_policy;
    uint64_t sched_flags;
    int32_t sched_nice;
    uint32_t sched_priority;
    uint64_t sched_runtime;
    uint64_t sched_deadline;
    uint64_t sched_period;
    uint32_t sched_util_min;
    uint32_t sched_util_max;
};

static int sys_sched_getattr(pid_t pid, KernelSchedAttr *attr) {
    memset(attr, 0, sizeof(*attr));
    return static_cast<int>(syscall(SYS_sched_getattr, pid, attr, sizeof(*attr), 0));
}

static int sys_sched_setattr(pid_t pid, KernelSchedAttr *attr) {
    return static_cast<int>(syscall(SYS_sched_setattr, pid, attr, 0));
}

static volatile sig_atomic_t g_should_exit = 0;

static void handle_signal(int) {
    g_should_exit = 1;
}

static int64_t monotonic_ms() {
    struct timespec ts{};
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return static_cast<int64_t>(ts.tv_sec) * 1000LL + ts.tv_nsec / 1000000LL;
}

static bool read_file_text(const char *path, char *buf, size_t size) {
    int fd = open(path, O_RDONLY | O_CLOEXEC);
    if (fd < 0) return false;
    ssize_t n = read(fd, buf, size - 1);
    close(fd);
    if (n <= 0) return false;
    buf[n] = '\0';
    return true;
}

static bool read_fd_text(int fd, char *buf, size_t size) {
    if (fd < 0) return false;
    if (lseek(fd, 0, SEEK_SET) < 0) return false;
    ssize_t n = read(fd, buf, size - 1);
    if (n <= 0) return false;
    buf[n] = '\0';
    return true;
}

static bool write_fd_text(int fd, const char *text) {
    if (fd < 0) return false;
    if (lseek(fd, 0, SEEK_SET) < 0) return false;
    const size_t len = strlen(text);
    ssize_t written = write(fd, text, len);
    return written == static_cast<ssize_t>(len);
}

static uint64_t parse_cpulist(const char *text) {
    uint64_t mask = 0;
    const char *p = text;
    while (*p) {
        while (*p && !isdigit(static_cast<unsigned char>(*p))) p++;
        if (!*p) break;
        int start = atoi(p);
        while (*p && isdigit(static_cast<unsigned char>(*p))) p++;
        int end = start;
        if (*p == '-') {
            p++;
            end = atoi(p);
            while (*p && isdigit(static_cast<unsigned char>(*p))) p++;
        }
        if (start >= 0 && start < 64 && end >= start && end < 64) {
            for (int c = start; c <= end; ++c) mask |= (1ULL << c);
        }
    }
    return mask;
}

static uint64_t cpu_set_to_mask(const cpu_set_t *set) {
    uint64_t mask = 0;
    for (int i = 0; i < 64; ++i) {
        if (CPU_ISSET(i, set)) mask |= (1ULL << i);
    }
    return mask;
}

static void mask_to_cpu_set(uint64_t mask, cpu_set_t *set) {
    CPU_ZERO(set);
    for (int i = 0; i < 64; ++i) {
        if (mask & (1ULL << i)) CPU_SET(i, set);
    }
}

struct ClusterInfo {
    int policy_id;
    uint64_t cpu_mask;
    int max_freq_khz;
    int scaling_max_fd;
};

struct ThermalNode {
    int fd;
};

struct ThreadTrack {
    int tid;
    uint64_t last_ticks;
    int64_t last_ts_ms;
    float util;
    uint64_t mask;
    char name[32];
};

struct SavedThread {
    int tid;
    bool has_uclamp;
    uint32_t orig_uclamp_min;
    uint32_t orig_uclamp_max;
    bool has_affinity;
    cpu_set_t orig_affinity;
};

static constexpr int MAX_CLUSTERS = 8;
static constexpr int MAX_FREQS = 64;
static constexpr int MAX_THERMAL_NODES = 16;
static constexpr int MAX_TRACKED_THREADS = 256;
static constexpr int MAX_SAVED_THREADS = 16;

enum ExecState {
    EXEC_IDLE = 0,
    EXEC_NORMAL_BOOST = 1,
    EXEC_GAME = 2
};

struct Daemon {
    ClusterInfo clusters[MAX_CLUSTERS]{};
    int cluster_count = 0;
    uint64_t all_cpu_mask = 0;
    uint64_t little_mask = 0;
    uint64_t mid_mask = 0;
    uint64_t big_mask = 0;
    uint64_t prime_mask = 0;

    int cflm_max_fd = -1;
    int cflm_freqs[MAX_FREQS]{};
    int cflm_freq_count = 0;
    int cflm_floor_step = 0;
    bool cflm_modified = false;
    int last_written_cflm = -1;

    int sched_boost_fd = -1;
    bool sched_boost_modified = false;
    int orig_sched_boost = 0;
    int gpu_busy_fd = -1;
    int gpu_max_fd = -1;
    int top_app_cpuset_fd = -1;

    ThermalNode thermal_nodes[MAX_THERMAL_NODES]{};
    int thermal_node_count = 0;

    bool has_uclamp = false;
    bool freq_override_detected = false;
    int64_t last_verify_ms = 0;
    int64_t last_thread_scan_ms = 0;

    ExecState exec_state = EXEC_IDLE;
    SchedGameCorePolicy core_policy = SCHED_CORE_BIG_TWO_MID;
    int target_pid = -1;
    int target_uid = -1;
    int64_t boost_until_ms = 0;
    SchedAlgoState algo_state{};
    SchedAlgoOutput last_out{};
    float last_frame_ms = 0.0f;
    int64_t last_frame_ts_ms = 0;
    int has_frame_sample = 0;
    float reported_temp_c = 0.0f;
    bool has_reported_temp = false;
    int reported_thermal_status = 0;
    float last_util_max = 0.0f;
    float last_temp_c = 0.0f;
    int last_gpu_busy = -1;
    int critical_tids[3]{};
    int critical_tid_count = 0;

    ThreadTrack tracks[MAX_TRACKED_THREADS]{};
    int track_count = 0;
    SavedThread saved[MAX_SAVED_THREADS]{};
    int saved_count = 0;
};

static int compare_desc(const void *a, const void *b) {
    return *static_cast<const int *>(b) - *static_cast<const int *>(a);
}

static void probe_topology(Daemon *d) {
    DIR *dir = opendir("/sys/devices/system/cpu/cpufreq");
    if (dir) {
        struct dirent *entry;
        char path[256];
        char buf[256];
        while ((entry = readdir(dir)) != nullptr && d->cluster_count < MAX_CLUSTERS) {
            if (strncmp(entry->d_name, "policy", 6) != 0) continue;
            int policy_id = atoi(entry->d_name + 6);
            ClusterInfo &c = d->clusters[d->cluster_count];
            c.policy_id = policy_id;
            c.scaling_max_fd = -1;

            snprintf(path, sizeof(path), "/sys/devices/system/cpu/cpufreq/%s/affected_cpus", entry->d_name);
            if (!read_file_text(path, buf, sizeof(buf))) continue;
            c.cpu_mask = parse_cpulist(buf);
            if (c.cpu_mask == 0) continue;

            snprintf(path, sizeof(path), "/sys/devices/system/cpu/cpufreq/%s/cpuinfo_max_freq", entry->d_name);
            if (!read_file_text(path, buf, sizeof(buf))) continue;
            c.max_freq_khz = atoi(buf);

            snprintf(path, sizeof(path), "/sys/devices/system/cpu/cpufreq/%s/scaling_max_freq", entry->d_name);
            c.scaling_max_fd = open(path, O_RDONLY | O_CLOEXEC);

            d->all_cpu_mask |= c.cpu_mask;
            d->cluster_count++;
        }
        closedir(dir);
    }

    if (d->cluster_count > 0) {
        int unique_freqs[MAX_CLUSTERS]{};
        int unique_count = 0;
        for (int i = 0; i < d->cluster_count; ++i) {
            const int freq = d->clusters[i].max_freq_khz;
            bool exists = false;
            for (int j = 0; j < unique_count; ++j) {
                if (unique_freqs[j] == freq) {
                    exists = true;
                    break;
                }
            }
            if (!exists) {
                unique_freqs[unique_count++] = freq;
            }
        }
        qsort(unique_freqs, unique_count, sizeof(int), compare_desc);

        if (unique_count == 1) {
            d->big_mask = d->all_cpu_mask;
            d->mid_mask = d->all_cpu_mask;
        } else {
            for (int i = 0; i < d->cluster_count; ++i) {
                const ClusterInfo &c = d->clusters[i];
                if (c.max_freq_khz == unique_freqs[unique_count - 1]) {
                    d->little_mask |= c.cpu_mask;
                } else if (c.max_freq_khz == unique_freqs[0]) {
                    d->prime_mask |= c.cpu_mask;
                } else if (c.max_freq_khz == unique_freqs[1]) {
                    d->big_mask |= c.cpu_mask;
                } else {
                    d->mid_mask |= c.cpu_mask;
                }
            }
            if (d->big_mask == 0) {
                d->big_mask = d->mid_mask != 0 ? d->mid_mask : d->prime_mask;
            }
            if (d->mid_mask == 0) {
                d->mid_mask = d->big_mask;
            }
        }
    }

    d->cflm_max_fd = open("/sys/devices/system/cpu/cpufreq_limit/cpufreq_max_limit", O_RDWR | O_CLOEXEC);
    if (d->cflm_max_fd < 0) {
        d->cflm_max_fd = open("/sys/power/cpufreq_max_limit", O_RDWR | O_CLOEXEC);
    }
    char table[1024];
    if (read_file_text("/sys/devices/system/cpu/cpufreq_limit/cpufreq_table", table, sizeof(table))) {
        char *p = table;
        while (*p && d->cflm_freq_count < MAX_FREQS) {
            while (*p && !isdigit(static_cast<unsigned char>(*p))) p++;
            if (!*p) break;
            int khz = atoi(p);
            if (khz > 0) d->cflm_freqs[d->cflm_freq_count++] = khz;
            while (*p && isdigit(static_cast<unsigned char>(*p))) p++;
        }
        qsort(d->cflm_freqs, d->cflm_freq_count, sizeof(int), compare_desc);
        if (d->cflm_freq_count > 0) {
            const int min_allowed_khz = static_cast<int>(d->cflm_freqs[0] * SCHED_GAME_CFLM_MIN_RATIO);
            int floor_idx = 0;
            for (int i = 0; i < d->cflm_freq_count; ++i) {
                if (d->cflm_freqs[i] >= min_allowed_khz) {
                    floor_idx = i;
                } else {
                    break;
                }
            }
            d->cflm_floor_step = floor_idx;
        }
    }

    d->sched_boost_fd = open("/proc/sys/walt/sched_boost", O_RDWR | O_CLOEXEC);
    if (d->sched_boost_fd < 0) {
        d->sched_boost_fd = open("/proc/sys/kernel/sched_boost", O_RDWR | O_CLOEXEC);
    }
    d->gpu_busy_fd = open("/sys/class/kgsl/kgsl-3d0/gpu_busy_percentage", O_RDONLY | O_CLOEXEC);
    d->gpu_max_fd = open("/sys/kernel/gpu/gpu_max_clock", O_RDWR | O_CLOEXEC);
    d->top_app_cpuset_fd = open("/dev/cpuset/top-app/cpus", O_RDONLY | O_CLOEXEC);

    DIR *tdir = opendir("/sys/devices/virtual/thermal");
    if (tdir) {
        struct dirent *entry;
        char path[256];
        char type[128];
        while ((entry = readdir(tdir)) != nullptr && d->thermal_node_count < MAX_THERMAL_NODES) {
            if (strncmp(entry->d_name, "thermal_zone", 12) != 0) continue;
            snprintf(path, sizeof(path), "/sys/devices/virtual/thermal/%s/type", entry->d_name);
            if (!read_file_text(path, type, sizeof(type))) continue;
            if (strstr(type, "skin") == nullptr && strstr(type, "SKIN") == nullptr) {
                continue;
            }
            snprintf(path, sizeof(path), "/sys/devices/virtual/thermal/%s/temp", entry->d_name);
            int fd = open(path, O_RDONLY | O_CLOEXEC);
            if (fd >= 0) d->thermal_nodes[d->thermal_node_count++].fd = fd;
        }
        closedir(tdir);
    }

    KernelSchedAttr probe{};
    d->has_uclamp = sys_sched_getattr(getpid(), &probe) == 0;
}

static SavedThread *find_or_save_thread(Daemon *d, int tid) {
    for (int i = 0; i < d->saved_count; ++i) {
        if (d->saved[i].tid == tid) return &d->saved[i];
    }
    if (d->saved_count >= MAX_SAVED_THREADS) return nullptr;
    SavedThread &slot = d->saved[d->saved_count++];
    memset(&slot, 0, sizeof(slot));
    slot.tid = tid;
    return &slot;
}

static bool apply_thread_uclamp(Daemon *d, int tid, int uclamp_min) {
    if (!d->has_uclamp) return false;
    SavedThread *slot = find_or_save_thread(d, tid);
    if (!slot) return false;
    if (!slot->has_uclamp) {
        KernelSchedAttr orig{};
        if (sys_sched_getattr(tid, &orig) != 0) return false;
        slot->orig_uclamp_min = orig.sched_util_min;
        slot->orig_uclamp_max = orig.sched_util_max;
        slot->has_uclamp = true;
    }
    KernelSchedAttr next{};
    next.size = sizeof(next);
    next.sched_flags = SCHED_FLAG_KEEP_ALL | SCHED_FLAG_UTIL_CLAMP_MIN;
    next.sched_util_min = static_cast<uint32_t>(uclamp_min);
    return sys_sched_setattr(tid, &next) == 0;
}

static bool apply_thread_affinity(Daemon *d, int tid, uint64_t mask) {
    if (mask == 0) return false;
    SavedThread *slot = find_or_save_thread(d, tid);
    if (!slot) return false;
    if (!slot->has_affinity) {
        CPU_ZERO(&slot->orig_affinity);
        if (sched_getaffinity(tid, sizeof(slot->orig_affinity), &slot->orig_affinity) != 0) {
            return false;
        }
        slot->has_affinity = true;
    }
    cpu_set_t set;
    mask_to_cpu_set(mask, &set);
    return sched_setaffinity(tid, sizeof(set), &set) == 0;
}

static void restore_all(Daemon *d) {
    for (int i = 0; i < d->saved_count; ++i) {
        SavedThread &slot = d->saved[i];
        if (slot.has_uclamp && d->has_uclamp) {
            KernelSchedAttr restore{};
            restore.size = sizeof(restore);
            restore.sched_flags = SCHED_FLAG_KEEP_ALL | SCHED_FLAG_UTIL_CLAMP_MIN | SCHED_FLAG_UTIL_CLAMP_MAX;
            restore.sched_util_min = slot.orig_uclamp_min;
            restore.sched_util_max = slot.orig_uclamp_max;
            sys_sched_setattr(slot.tid, &restore);
        }
        if (slot.has_affinity) {
            sched_setaffinity(slot.tid, sizeof(slot.orig_affinity), &slot.orig_affinity);
        }
    }
    d->saved_count = 0;

    if (d->sched_boost_modified && d->sched_boost_fd >= 0) {
        char boost_buf[16];
        snprintf(boost_buf, sizeof(boost_buf), "%d\n", d->orig_sched_boost);
        write_fd_text(d->sched_boost_fd, boost_buf);
        d->sched_boost_modified = false;
    }
    if (d->cflm_modified && d->cflm_max_fd >= 0) {
        write_fd_text(d->cflm_max_fd, "-1\n");
        d->cflm_modified = false;
        d->last_written_cflm = -1;
    }

    d->exec_state = EXEC_IDLE;
    d->target_pid = -1;
    d->target_uid = -1;
    d->boost_until_ms = 0;
    d->has_frame_sample = 0;
    d->last_frame_ms = 0.0f;
    d->last_frame_ts_ms = 0;
    d->last_util_max = 0.0f;
    d->critical_tid_count = 0;
    d->track_count = 0;
    sched_algo_reset(&d->algo_state);
    memset(&d->last_out, 0, sizeof(d->last_out));
}

static float read_max_temp_c(Daemon *d) {
    float max_c = d->has_reported_temp ? d->reported_temp_c : 0.0f;
    char buf[64];
    for (int i = 0; i < d->thermal_node_count; ++i) {
        if (!read_fd_text(d->thermal_nodes[i].fd, buf, sizeof(buf))) continue;
        float raw = static_cast<float>(atof(buf));
        float celsius = raw > 1000.0f ? raw / 1000.0f : raw;
        if (celsius > max_c && celsius < 130.0f) {
            max_c = celsius;
        }
    }
    d->last_temp_c = max_c;
    return max_c;
}

static int read_gpu_busy(Daemon *d) {
    char buf[64];
    if (!read_fd_text(d->gpu_busy_fd, buf, sizeof(buf))) {
        d->last_gpu_busy = -1;
        return -1;
    }
    d->last_gpu_busy = atoi(buf);
    return d->last_gpu_busy;
}

static uint64_t read_top_app_mask(Daemon *d) {
    char buf[128];
    if (read_fd_text(d->top_app_cpuset_fd, buf, sizeof(buf))) {
        uint64_t mask = parse_cpulist(buf);
        if (mask != 0) return mask;
    }
    return d->all_cpu_mask;
}

static bool read_thread_stat(int pid, int tid, uint64_t *ticks, char *name, size_t name_size) {
    char path[128];
    char buf[512];
    snprintf(path, sizeof(path), "/proc/%d/task/%d/stat", pid, tid);
    if (!read_file_text(path, buf, sizeof(buf))) return false;
    char *open_paren = strchr(buf, '(');
    char *close_paren = strrchr(buf, ')');
    if (!open_paren || !close_paren || close_paren <= open_paren) return false;
    size_t nlen = static_cast<size_t>(close_paren - open_paren - 1);
    if (nlen >= name_size) nlen = name_size - 1;
    memcpy(name, open_paren + 1, nlen);
    name[nlen] = '\0';

    // 从最后一个右括号之后按字段解析 utime(14) 与 stime(15)。
    char *p = close_paren + 2;
    int field = 3;
    uint64_t utime = 0;
    uint64_t stime = 0;
    while (*p && field <= 15) {
        while (*p == ' ') p++;
        if (!*p) break;
        if (field == 14) utime = strtoull(p, nullptr, 10);
        else if (field == 15) stime = strtoull(p, nullptr, 10);
        while (*p && *p != ' ') p++;
        field++;
    }
    *ticks = utime + stime;
    return true;
}

static bool is_render_name(const char *name) {
    return strstr(name, "GLThread") != nullptr
        || strstr(name, "UnityMain") != nullptr
        || strstr(name, "RenderThread") != nullptr
        || strstr(name, "GameThread") != nullptr
        || strstr(name, "RHIThread") != nullptr;
}

static void scan_critical_threads(Daemon *d, int64_t now_ms) {
    if (d->target_pid <= 0) return;
    char task_dir_path[64];
    snprintf(task_dir_path, sizeof(task_dir_path), "/proc/%d/task", d->target_pid);
    DIR *dir = opendir(task_dir_path);
    if (!dir) return;

    const long clk_tck = sysconf(_SC_CLK_TCK);
    const float ticks_per_ms = clk_tck > 0 ? static_cast<float>(clk_tck) / 1000.0f : 0.1f;

    ThreadTrack next_tracks[MAX_TRACKED_THREADS]{};
    int next_count = 0;
    struct dirent *entry;
    while ((entry = readdir(dir)) != nullptr && next_count < MAX_TRACKED_THREADS) {
        if (!isdigit(static_cast<unsigned char>(entry->d_name[0]))) continue;
        int tid = atoi(entry->d_name);
        if (tid <= 0) continue;

        uint64_t ticks = 0;
        char name[32]{};
        if (!read_thread_stat(d->target_pid, tid, &ticks, name, sizeof(name))) continue;

        ThreadTrack &nt = next_tracks[next_count++];
        nt.tid = tid;
        nt.last_ticks = ticks;
        nt.last_ts_ms = now_ms;
        memcpy(nt.name, name, sizeof(nt.name));

        for (int i = 0; i < d->track_count; ++i) {
            if (d->tracks[i].tid != tid) continue;
            const int64_t dt = now_ms - d->tracks[i].last_ts_ms;
            if (dt > 0 && ticks >= d->tracks[i].last_ticks) {
                nt.util = static_cast<float>(ticks - d->tracks[i].last_ticks) / (dt * ticks_per_ms);
            }
            break;
        }

        cpu_set_t mask_set;
        CPU_ZERO(&mask_set);
        if (sched_getaffinity(tid, sizeof(mask_set), &mask_set) == 0) {
            nt.mask = cpu_set_to_mask(&mask_set);
        }
    }
    closedir(dir);

    memcpy(d->tracks, next_tracks, sizeof(ThreadTrack) * next_count);
    d->track_count = next_count;

    // 选出前 8 耗时线程，同时优先识别渲染线程名称。
    int top_indices[8]{};
    int top_count = 0;
    for (int i = 0; i < next_count; ++i) {
        int pos = top_count;
        if (top_count < 8) {
            top_count++;
        } else if (next_tracks[i].util <= next_tracks[top_indices[7]].util) {
            continue;
        } else {
            pos = 7;
        }
        while (pos > 0 && next_tracks[i].util > next_tracks[top_indices[pos - 1]].util) {
            top_indices[pos] = top_indices[pos - 1];
            pos--;
        }
        top_indices[pos] = i;
    }

    float util_max = 0.0f;
    uint64_t top_masks[8]{};
    for (int i = 0; i < top_count; ++i) {
        const ThreadTrack &t = next_tracks[top_indices[i]];
        if (t.util > util_max) util_max = t.util;
        top_masks[i] = t.mask;
    }
    d->last_util_max = util_max > 1.0f ? 1.0f : util_max;
    const uint64_t top_app_mask = read_top_app_mask(d);
    const uint64_t focused_mask = sched_select_top_cores_mask(top_masks, top_count);

    d->critical_tid_count = 0;
    for (int i = 0; i < top_count && d->critical_tid_count < 3; ++i) {
        const ThreadTrack &t = next_tracks[top_indices[i]];
        if (is_render_name(t.name)) {
            d->critical_tids[d->critical_tid_count++] = t.tid;
        }
    }
    for (int i = 0; i < top_count && d->critical_tid_count < 3; ++i) {
        const ThreadTrack &t = next_tracks[top_indices[i]];
        bool exists = false;
        for (int j = 0; j < d->critical_tid_count; ++j) {
            if (d->critical_tids[j] == t.tid) exists = true;
        }
        const bool in_focused = focused_mask != 0 && focused_mask != top_app_mask && (t.mask & focused_mask) != 0;
        if (!exists && (in_focused || t.util > 0.1f)) {
            d->critical_tids[d->critical_tid_count++] = t.tid;
        }
    }
    d->last_thread_scan_ms = now_ms;
}

static void run_verify(Daemon *d, int64_t now_ms) {
    if (!d->cflm_modified || d->last_written_cflm <= 0 || now_ms - d->last_verify_ms < 3000) {
        return;
    }
    d->last_verify_ms = now_ms;
    char buf[64];
    if (read_fd_text(d->cflm_max_fd, buf, sizeof(buf))) {
        int actual = atoi(buf);
        if (actual > 0 && actual != d->last_written_cflm) {
            d->freq_override_detected = true;
        }
    }
}

static void write_cflm_step(Daemon *d, int step_index) {
    if (d->cflm_max_fd < 0) return;
    int target_khz = -1;
    if (step_index > 0 && d->cflm_freq_count > 0) {
        int idx = step_index < d->cflm_freq_count ? step_index : d->cflm_freq_count - 1;
        target_khz = d->cflm_freqs[idx];
    }
    if (target_khz == d->last_written_cflm) return;
    char buf[32];
    snprintf(buf, sizeof(buf), "%d\n", target_khz);
    if (write_fd_text(d->cflm_max_fd, buf)) {
        d->last_written_cflm = target_khz;
        d->cflm_modified = (target_khz != -1);
    }
}

static int tick_loop(Daemon *d, int64_t now_ms) {
    if (d->exec_state == EXEC_NORMAL_BOOST) {
        if (now_ms >= d->boost_until_ms) {
            restore_all(d);
            return -1;
        }
        return static_cast<int>(d->boost_until_ms - now_ms);
    }
    if (d->exec_state != EXEC_GAME || d->target_pid <= 0) {
        return -1;
    }

    if (now_ms - d->last_thread_scan_ms >= 300) {
        scan_critical_threads(d, now_ms);
    }
    float temp_c = read_max_temp_c(d);
    read_gpu_busy(d);

    SchedAlgoInput in{};
    in.now_ms = now_ms;
    in.last_frame_ms = d->last_frame_ms;
    in.last_frame_ts_ms = d->last_frame_ts_ms;
    in.has_frame_sample = d->has_frame_sample;
    in.util_max = d->last_util_max;
    in.temp_c = temp_c;
    in.thermal_status = d->reported_thermal_status;
    in.freq_step_count = d->cflm_freq_count;
    in.cflm_floor_step = d->cflm_floor_step;

    sched_algo_step_game(&d->algo_state, &in, &d->last_out);
    write_cflm_step(d, d->last_out.cflm_step_index);

    if (d->sched_boost_fd >= 0) {
        if (d->last_out.request_boost) {
            if (!d->sched_boost_modified) {
                char boost_buf[32];
                d->orig_sched_boost = read_fd_text(d->sched_boost_fd, boost_buf, sizeof(boost_buf))
                        ? atoi(boost_buf)
                        : 0;
            }
            if (write_fd_text(d->sched_boost_fd, "1\n")) d->sched_boost_modified = true;
        } else if (d->sched_boost_modified) {
            char boost_buf[16];
            snprintf(boost_buf, sizeof(boost_buf), "%d\n", d->orig_sched_boost);
            write_fd_text(d->sched_boost_fd, boost_buf);
            d->sched_boost_modified = false;
        }
    }

    const uint64_t top_app_mask = read_top_app_mask(d);
    uint64_t primary_mask = 0;
    uint64_t secondary_mask = 0;
    sched_compute_game_affinity_masks(
            top_app_mask, d->little_mask, d->mid_mask, d->big_mask, d->prime_mask,
            d->core_policy, &primary_mask, &secondary_mask);

    for (int i = 0; i < d->critical_tid_count; ++i) {
        apply_thread_uclamp(d, d->critical_tids[i], d->last_out.uclamp_min);
        const uint64_t mask = (i == 0) ? primary_mask : secondary_mask;
        if (mask != 0) {
            apply_thread_affinity(d, d->critical_tids[i], mask);
        }
    }
    run_verify(d, now_ms);
    return d->last_out.next_poll_ms;
}

static bool send_line(int sock_fd, const char *line) {
    const size_t len = strlen(line);
    size_t sent = 0;
    while (sent < len) {
        ssize_t n = send(sock_fd, line + sent, len - sent, MSG_NOSIGNAL);
        if (n <= 0) return false;
        sent += static_cast<size_t>(n);
    }
    return true;
}

static const char *find_key_value(const char *line, const char *key) {
    const size_t klen = strlen(key);
    const char *p = line;
    while ((p = strstr(p, key)) != nullptr) {
        if (p > line && *(p - 1) == ' ') {
            return p + klen;
        }
        p += klen;
    }
    return nullptr;
}

static bool parse_int_arg(const char *line, const char *key, int *out) {
    const char *val = find_key_value(line, key);
    if (!val) return false;
    *out = atoi(val);
    return true;
}

static bool parse_float_arg(const char *line, const char *key, float *out) {
    const char *val = find_key_value(line, key);
    if (!val) return false;
    *out = static_cast<float>(atof(val));
    return true;
}

static bool handle_command(Daemon *d, int sock_fd, const char *line) {
    char reply[512];
    if (strcmp(line, "PING") == 0) {
        return send_line(sock_fd, "OK PONG\n");
    }
    if (strcmp(line, "INFO") == 0) {
        snprintf(reply, sizeof(reply),
                 "OK clusters=%d little_mask=0x%llx mid_mask=0x%llx prime_mask=0x%llx "
                 "cflm=%d cflm_steps=%d boost=%d uclamp=%d gpu_busy=%d thermal=%d\n",
                 d->cluster_count,
                 static_cast<unsigned long long>(d->little_mask),
                 static_cast<unsigned long long>(d->mid_mask),
                 static_cast<unsigned long long>(d->prime_mask),
                 d->cflm_max_fd >= 0 ? 1 : 0,
                 d->cflm_freq_count,
                 d->sched_boost_fd >= 0 ? 1 : 0,
                 d->has_uclamp ? 1 : 0,
                 d->gpu_busy_fd >= 0 ? 1 : 0,
                 d->thermal_node_count);
        return send_line(sock_fd, reply);
    }
    if (strcmp(line, "STATUS") == 0) {
        snprintf(reply, sizeof(reply),
                 "OK state=%d pid=%d core_policy=%d uclamp=%d boost=%d thermal_guard=%d cflm_khz=%d "
                 "temp_c=%.1f thermal_status=%d util_max=%.3f gpu_busy=%d override=%d tids=%d,%d,%d\n",
                 static_cast<int>(d->exec_state),
                 d->target_pid,
                 static_cast<int>(d->core_policy),
                 d->last_out.uclamp_min,
                 d->last_out.request_boost,
                 d->last_out.thermal_guard,
                 d->last_written_cflm,
                 d->last_temp_c,
                 d->reported_thermal_status,
                 d->last_util_max,
                 d->last_gpu_busy,
                 d->freq_override_detected ? 1 : 0,
                 d->critical_tid_count > 0 ? d->critical_tids[0] : -1,
                 d->critical_tid_count > 1 ? d->critical_tids[1] : -1,
                 d->critical_tid_count > 2 ? d->critical_tids[2] : -1);
        return send_line(sock_fd, reply);
    }
    if (strncmp(line, "BOOST ", 6) == 0) {
        int pid = -1, uid = -1;
        if (!parse_int_arg(line, "pid=", &pid) || !parse_int_arg(line, "uid=", &uid) || pid <= 0) {
            return send_line(sock_fd, "ERR INVALID_ARGS\n");
        }
        restore_all(d);
        d->exec_state = EXEC_NORMAL_BOOST;
        d->target_pid = pid;
        d->target_uid = uid;
        d->boost_until_ms = monotonic_ms() + SCHED_NORMAL_BOOST_MS;
        apply_thread_uclamp(d, pid, SCHED_NORMAL_BOOST_UCLAMP);
        return send_line(sock_fd, "OK\n");
    }
    if (strncmp(line, "GAME ", 5) == 0) {
        int pid = -1, uid = -1, policy = -1;
        if (!parse_int_arg(line, "pid=", &pid) || !parse_int_arg(line, "uid=", &uid)
            || !parse_int_arg(line, "policy=", &policy)
            || pid <= 0 || policy < 0 || policy > 2) {
            return send_line(sock_fd, "ERR INVALID_ARGS\n");
        }
        if (d->target_pid != pid) {
            restore_all(d);
            d->target_pid = pid;
            d->target_uid = uid;
        }
        d->core_policy = static_cast<SchedGameCorePolicy>(policy);
        d->exec_state = EXEC_GAME;
        tick_loop(d, monotonic_ms());
        return send_line(sock_fd, "OK\n");
    }
    if (strncmp(line, "FRAME ", 6) == 0) {
        int pid = -1;
        float frame_ms = 0.0f;
        if (!parse_int_arg(line, "pid=", &pid) || !parse_float_arg(line, "frame_ms=", &frame_ms)
            || frame_ms < 0.0f) {
            return send_line(sock_fd, "ERR INVALID_ARGS\n");
        }
        if (pid == d->target_pid) {
            d->last_frame_ms = frame_ms;
            d->last_frame_ts_ms = monotonic_ms();
            d->has_frame_sample = 1;
        }
        return send_line(sock_fd, "OK\n");
    }
    if (strncmp(line, "THERMAL ", 8) == 0) {
        int status = 0;
        if (!parse_int_arg(line, "status=", &status) || status < 0) {
            return send_line(sock_fd, "ERR INVALID_ARGS\n");
        }
        float temp_c = 0.0f;
        if (find_key_value(line, "temp_c=") != nullptr) {
            if (!parse_float_arg(line, "temp_c=", &temp_c) || !isfinite(temp_c)) {
                return send_line(sock_fd, "ERR INVALID_ARGS\n");
            }
            d->reported_temp_c = temp_c;
            d->has_reported_temp = true;
        }
        d->reported_thermal_status = status;
        return send_line(sock_fd, "OK\n");
    }
    if (strcmp(line, "RESTORE") == 0) {
        restore_all(d);
        return send_line(sock_fd, "OK\n");
    }
    if (strcmp(line, "EXIT") == 0) {
        restore_all(d);
        send_line(sock_fd, "OK\n");
        g_should_exit = 1;
        return false;
    }
    return send_line(sock_fd, "ERR UNKNOWN_CMD\n");
}

static int connect_abstract_socket(const char *name) {
    if (name == nullptr || name[0] == '\0') return -1;
    const size_t name_len = strlen(name);
    struct sockaddr_un addr{};
    if (name_len + 1 >= sizeof(addr.sun_path)) return -1;
    int fd = socket(AF_UNIX, SOCK_STREAM | SOCK_CLOEXEC, 0);
    if (fd < 0) return -1;
    addr.sun_family = AF_UNIX;
    addr.sun_path[0] = '\0';
    memcpy(addr.sun_path + 1, name, name_len);
    const socklen_t len = static_cast<socklen_t>(offsetof(struct sockaddr_un, sun_path) + 1 + name_len);
    if (connect(fd, reinterpret_cast<struct sockaddr *>(&addr), len) != 0) {
        close(fd);
        return -1;
    }
    struct ucred cred{};
    socklen_t cred_len = sizeof(cred);
    if (getsockopt(fd, SOL_SOCKET, SO_PEERCRED, &cred, &cred_len) != 0 || cred.uid != 0) {
        close(fd);
        return -1;
    }
    return fd;
}

int main(int argc, char *argv[]) {
    if (getuid() != 0) {
        fprintf(stderr, "fatal: libmonetsu_sched requires uid 0\n");
        return 2;
    }
    const char *socket_name = nullptr;
    for (int i = 1; i < argc; ++i) {
        if (strncmp(argv[i], "--socket=", 9) == 0) {
            socket_name = argv[i] + 9;
        }
    }
    if (!socket_name) {
        fprintf(stderr, "fatal: missing --socket=<name>\n");
        return 3;
    }

    signal(SIGTERM, handle_signal);
    signal(SIGINT, handle_signal);
    signal(SIGPIPE, SIG_IGN);

    int sock_fd = connect_abstract_socket(socket_name);
    if (sock_fd < 0) {
        fprintf(stderr, "fatal: unable to connect control socket (%d)\n", errno);
        return 4;
    }

    Daemon daemon{};
    probe_topology(&daemon);

    char recv_buf[1024];
    size_t recv_len = 0;
    int timeout_ms = -1;

    while (!g_should_exit) {
        struct pollfd pfd{};
        pfd.fd = sock_fd;
        pfd.events = POLLIN;
        int ready = poll(&pfd, 1, timeout_ms);
        if (ready < 0) {
            if (errno == EINTR) continue;
            break;
        }
        if (ready > 0 && (pfd.revents & (POLLIN | POLLERR | POLLHUP))) {
            ssize_t n = recv(sock_fd, recv_buf + recv_len, sizeof(recv_buf) - 1 - recv_len, 0);
            if (n <= 0) break;
            recv_len += static_cast<size_t>(n);
            recv_buf[recv_len] = '\0';

            char *line_start = recv_buf;
            char *newline;
            bool keep_running = true;
            while ((newline = strchr(line_start, '\n')) != nullptr) {
                *newline = '\0';
                if (newline > line_start && *(newline - 1) == '\r') *(newline - 1) = '\0';
                if (!handle_command(&daemon, sock_fd, line_start)) {
                    keep_running = false;
                    break;
                }
                line_start = newline + 1;
            }
            if (!keep_running) break;
            size_t remaining = strlen(line_start);
            if (remaining > 0) memmove(recv_buf, line_start, remaining);
            recv_len = remaining;
            if (recv_len >= sizeof(recv_buf) - 1) break;
        }
        timeout_ms = tick_loop(&daemon, monotonic_ms());
    }

    restore_all(&daemon);
    close(sock_fd);
    for (int i = 0; i < daemon.cluster_count; ++i) {
        if (daemon.clusters[i].scaling_max_fd >= 0) close(daemon.clusters[i].scaling_max_fd);
    }
    if (daemon.cflm_max_fd >= 0) close(daemon.cflm_max_fd);
    if (daemon.sched_boost_fd >= 0) close(daemon.sched_boost_fd);
    if (daemon.gpu_busy_fd >= 0) close(daemon.gpu_busy_fd);
    if (daemon.gpu_max_fd >= 0) close(daemon.gpu_max_fd);
    if (daemon.top_app_cpuset_fd >= 0) close(daemon.top_app_cpuset_fd);
    for (int i = 0; i < daemon.thermal_node_count; ++i) {
        if (daemon.thermal_nodes[i].fd >= 0) close(daemon.thermal_nodes[i].fd);
    }
    return 0;
}
