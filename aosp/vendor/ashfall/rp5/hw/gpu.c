/*
 * AshFall RP5 GPU frequency cap (Adreno 650).
 *
 * Contract: docs/phase6.md section 3.  Device notes: docs/rp5/gpu.md.
 *
 * The GPU devfreq min_freq/max_freq nodes are owned by the vendor perf HAL
 * (PERFD-SERVER): it reads and writes them for vendor GPU boosts.  Relabelling
 * them to a system_ext type makes those accesses fail in an enforcing build
 * (issue #120), so the daemon never opens them.  Instead it resolves the cap
 * from the DT table and hands the MHz value to a system_server bridge, which
 * calls the vendor perf HAL's GPU max-frequency opcode (`GPU_MAX_FREQ`,
 * 0x42810000).  The bridge acknowledgement is the only
 * confirmation the daemon publishes, so status is -1 while it is pending.
 *
 * The telemetry and idle_timer nodes are opened through their resolved device
 * paths, not through /sys/class/kgsl: those class symlinks are labelled
 * vendor_sysfs_kgsl and following them needs a vendor-private `lnk_file read`
 * allow that system_ext policy cannot add (issue #115).
 *
 * SPDX-License-Identifier: Apache-2.0
 */
#include "gpu.h"
#include "plat.h"

#include <errno.h>
#include <limits.h>
#include <stdlib.h>
#include <string.h>

#define HZ_PER_MHZ 1000000

static int mhz_from_hz(int hz)
{
    if (hz <= 0)
        return -1;
    return (hz + HZ_PER_MHZ / 2) / HZ_PER_MHZ;
}

/* The resolved device path, with the older /devices/soc layout as fallback.
 * A class symlink (vendor_sysfs_kgsl:lnk_file) must never be traversed. */
static const char *pick_path(const char *primary, const char *legacy)
{
    static bool logged_legacy;

    if (primary && sysfs_present(primary))
        return primary;
    if (legacy && sysfs_present(legacy)) {
        if (!logged_legacy) {
            logged_legacy = true;
            ah_logf(AH_LOG_INFO, "gpu: using fallback DT path %s", legacy);
        }
        return legacy;
    }
    return NULL;
}

static void sort_descending(int *values, int count)
{
    for (int i = 1; i < count; i++) {
        int value = values[i];
        int j = i - 1;

        while (j >= 0 && values[j] < value) {
            values[j + 1] = values[j];
            j--;
        }
        values[j + 1] = value;
    }
}

/* Read the resolved gpu_available_frequencies ("670000000 ..."). */
static void gpu_load_freqs(gpu_state *state)
{
    static bool logged_missing;
    static bool logged_empty;
    char buf[512];
    char *cursor;
    int count = 0;
    int len;

    state->count = 0;
    state->available = false;
    state->freqs_path = pick_path(GPU_AVAILABLE_FREQS, GPU_AVAILABLE_FREQS_LEGACY);
    if (!state->freqs_path) {
        if (!logged_missing) {
            logged_missing = true;
            ah_logf(AH_LOG_WARN, "gpu: %s unavailable; cap not published",
                    GPU_AVAILABLE_FREQS);
        }
        return;
    }
    len = sysfs_read_str(state->freqs_path, buf, sizeof(buf));
    if (len <= 0) {
        if (!logged_missing) {
            logged_missing = true;
            ah_logf(AH_LOG_WARN, "gpu: %s unavailable; cap not published",
                    GPU_AVAILABLE_FREQS);
        }
        return;
    }

    cursor = buf;
    while (*cursor && count < GPU_MAX_STEPS) {
        char *end = NULL;
        long hz;

        while (*cursor == ' ' || *cursor == '\t' || *cursor == '\n' ||
               *cursor == '\r')
            cursor++;
        if (!*cursor)
            break;
        errno = 0;
        hz = strtol(cursor, &end, 10);
        if (errno != 0 || end == cursor || hz <= 0 || hz > INT_MAX)
            break;
        state->freqs_hz[count++] = (int)hz;
        cursor = end;
    }
    if (!count) {
        if (!logged_empty) {
            logged_empty = true;
            ah_logf(AH_LOG_WARN, "gpu: %s has no usable frequency",
                    GPU_AVAILABLE_FREQS);
        }
        return;
    }
    sort_descending(state->freqs_hz, count);
    state->count = count;
    state->available = true;
    ah_logf(AH_LOG_INFO, "gpu: %d DT step(s), %d..%d MHz", count,
            mhz_from_hz(state->freqs_hz[count - 1]),
            mhz_from_hz(state->freqs_hz[0]));
}

/* Highest available step <= request_mhz; the lowest step when none matches. */
static int pick_hz(const gpu_state *state, int request_mhz)
{
    int limit = request_mhz * HZ_PER_MHZ;
    int lowest = state->freqs_hz[state->count - 1];

    for (int i = 0; i < state->count; i++) {
        if (state->freqs_hz[i] <= limit)
            return state->freqs_hz[i];
    }
    return lowest;
}

void gpu_state_init(gpu_state *state)
{
    if (!state)
        return;
    memset(state, 0, sizeof(*state));
    state->applied_mhz = -1;
    state->bridge_mhz = -1;
    state->bus_split = -1;
}

void gpu_set_bridge(gpu_state *state, gpu_bridge_set_fn set,
                    gpu_bridge_get_fn get, void *ctx)
{
    if (!state)
        return;
    state->bridge_set = set;
    state->bridge_get = get;
    state->bridge_ctx = ctx;
}

/* Release a lock the bridge may still hold (node gone, daemon stopping). */
static void gpu_bridge_release(gpu_state *state)
{
    if (!state || !state->bridge_set || !state->bridge_sent)
        return;
    state->bridge_set(state->bridge_ctx, -1);
    state->bridge_sent = false;
    state->bridge_mhz = -1;
}

int gpu_apply(gpu_state *state, int request_mhz)
{
    int request;
    int target_hz;
    int target_mhz;
    static bool logged_missing_bridge;
    bool was_applied;
    int was_mhz;
    int was_request;

    if (!state)
        return -1;
    if (!state->available)
        gpu_load_freqs(state);
    if (!state->available) {
        gpu_bridge_release(state);
        state->applied = false;
        state->applied_mhz = -1;
        return -1;
    }

    was_applied = state->applied;
    was_mhz = state->applied_mhz;
    was_request = state->request_mhz;
    state->request_mhz = request_mhz;

    if (!state->bridge_set) {
        if (!logged_missing_bridge) {
            logged_missing_bridge = true;
            ah_logf(AH_LOG_WARN,
                    "gpu: no vendor perf HAL bridge installed; cap not applied");
        }
        state->applied = false;
        state->applied_mhz = -1;
        return -1;
    }

    request = request_mhz;
    if (request < GPU_MIN_MHZ)
        request = GPU_MIN_MHZ;
    if (request > GPU_MAX_MHZ)
        request = GPU_MAX_MHZ;

    target_hz = pick_hz(state, request);
    if (target_hz <= 0)
        return -1;
    target_mhz = mhz_from_hz(target_hz);

    /* Publish the resolved DT step, not the raw request: the app is a dumb
     * bridge and must not have to know whether the OC table is active.  Only
     * send it on change; the app reads the property once at boot and then
     * polls, so a lost app start still races us only until its first read. */
    if (!state->bridge_sent || state->bridge_mhz != target_mhz) {
        if (state->bridge_set(state->bridge_ctx, target_mhz) != 0) {
            state->applied = false;
            state->applied_mhz = -1;
            return -1;
        }
        state->bridge_sent = true;
        state->bridge_mhz = target_mhz;
        state->applied = false; /* wait for the bridge acknowledgement */
        state->applied_mhz = -1;
    }

    if (state->bridge_get &&
        state->bridge_get(state->bridge_ctx) == target_mhz) {
        state->applied = true;
        state->applied_mhz = target_mhz;
    } else {
        state->applied = false;
        state->applied_mhz = -1;
    }

    /* The DT table clamps the request; report the step, not the request. */
    if (state->applied &&
        (!was_applied || was_mhz != target_mhz || was_request != request_mhz)) {
        if (target_mhz > GPU_STOCK_MHZ) {
            ah_logf(AH_LOG_INFO, "gpu: cap %d MHz (OC, requested %d MHz)",
                    target_mhz, request_mhz);
        } else if (request_mhz > GPU_STOCK_MHZ) {
            ah_logf(AH_LOG_INFO,
                    "gpu: requested %d MHz is not in the DT table; cap %d MHz",
                    request_mhz, target_mhz);
        } else {
            ah_logf(AH_LOG_INFO, "gpu: cap %d MHz", target_mhz);
        }
    }
    return state->applied ? target_mhz : -1;
}

int gpu_status_mhz(const gpu_state *state)
{
    if (!state || !state->available || !state->applied)
        return -1;
    return state->applied_mhz;
}

int gpu_status_oc(const gpu_state *state)
{
    int mhz = gpu_status_mhz(state);

    if (mhz < 0)
        return -1;
    return mhz > GPU_STOCK_MHZ ? 1 : 0;
}

int gpu_clock_mhz(void)
{
    const char *path = pick_path(GPU_CLOCK, GPU_CLOCK_LEGACY);
    int hz = 0;

    if (!path)
        return -1;
    if (sysfs_read_int(path, &hz) < 0 || hz < 0)
        return -1;
    if (hz == 0)
        return 0;
    return mhz_from_hz(hz);
}

int gpu_load_pct(void)
{
    const char *path = pick_path(GPU_BUSY, GPU_BUSY_LEGACY);
    int pct = 0;

    if (!path)
        return -1;
    /* gpu_busy_percentage_show() prints "<n> %", which sysfs_read_int()
     * parses (trailing text is ignored). */
    if (sysfs_read_int(path, &pct) < 0 || pct < 0)
        return -1;
    if (pct > 100)
        pct = 100;
    return pct;
}

int gpu_apply_idle_ms(gpu_state *state, int request_ms)
{
    int want = request_ms;
    static bool logged_missing;
    const char *path;

    if (!state)
        return -1;
    if (want <= 0)
        want = GPU_IDLE_STOCK_MS;
    if (want < GPU_IDLE_STOCK_MS)
        want = GPU_IDLE_STOCK_MS;
    if (want > GPU_IDLE_MAX_MS)
        want = GPU_IDLE_MAX_MS;
    if (state->idle_ms == want)
        return want;

    path = pick_path(GPU_IDLE_TIMER, GPU_IDLE_TIMER_LEGACY);
    if (!path) {
        if (!logged_missing) {
            logged_missing = true;
            ah_logf(AH_LOG_WARN, "gpu: %s unavailable; idle timer unchanged",
                    GPU_IDLE_TIMER);
        }
        return -1;
    }
    if (sysfs_write_int(path, want) != 0) {
        ah_logf(AH_LOG_WARN, "gpu: idle_timer <- %d failed", want);
        return -1;
    }
    state->idle_ms = want;
    ah_logf(AH_LOG_INFO, "gpu: idle_timer %d ms (requested %d ms)", want,
            request_ms);
    return want;
}

int gpu_apply_bus_split(gpu_state *state, bool bus_boost)
{
    int want = bus_boost ? 0 : 1;
    static bool logged_missing;
    const char *path;

    if (!state)
        return -1;
    if (state->bus_split == want)
        return want;

    path = pick_path(GPU_BUS_SPLIT, GPU_BUS_SPLIT_LEGACY);
    if (!path) {
        if (!logged_missing) {
            logged_missing = true;
            ah_logf(AH_LOG_WARN, "gpu: %s unavailable; bus_split unchanged",
                    GPU_BUS_SPLIT);
        }
        return -1;
    }
    if (sysfs_write_int(path, want) != 0) {
        ah_logf(AH_LOG_WARN, "gpu: bus_split <- %d failed", want);
        return -1;
    }
    state->bus_split = want;
    ah_logf(AH_LOG_INFO, "gpu: bus_split=%d (bus_boost=%d)", want,
            bus_boost ? 1 : 0);
    return want;
}
