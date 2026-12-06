/*
 * AshFall RP5 GPU frequency cap (Adreno 650).
 *
 * Contract: docs/phase6.md section 3.  The overclock itself lives in the
 * vendor_boot DTB (scripts/gpu/build-vendor-boot.sh); this module only selects
 * the cap requested by the AshFall Parts app:
 *
 *   persist.ashfall.perf.gpu_max_mhz   305..1000, default 670 (stock)
 *
 * The cap is clamped to the highest step the GPU actually exposes (the stock
 * DTB keeps 670 as the top, so a 1000 MHz request is a logged no-op there).
 *
 * The daemon does **not** write the devfreq min_freq/max_freq sysfs nodes: the
 * stock vendor perf HAL (PERFD-SERVER) owns them and reading/writing them from
 * a relabelled system_ext type breaks vendor GPU boosts in an enforcing build
 * (issue #120).  Instead the resolved cap is published to a system_server
 * bridge, which calls the vendor perf HAL's GPU max-frequency opcode
 * (`GPU_MAX_FREQ`, opcode group 0xA/minor 0x4, 0x42810000).  The bridge hooks
 * below carry the MHz value and the applied acknowledgement.
 *
 * The telemetry/idle_timer paths the daemon still opens are the **resolved
 * device paths below, never the `/sys/class/kgsl/...` symlinks**: following a
 * class symlink needs `lnk_file read` on the vendor-private `vendor_sysfs_kgsl`
 * label, which a system_ext domain cannot be granted (issue #115).  These
 * resolved paths are the ones relabelled `ashfall_gpu_sysfs` in
 * file_contexts/genfs_contexts; the `/sys/devices/soc/...` variants are a
 * fallback for older kona DT layouts.
 *
 * SPDX-License-Identifier: Apache-2.0
 */
#ifndef ASHFALL_GPU_H
#define ASHFALL_GPU_H

#include <stdbool.h>

#define GPU_AVAILABLE_FREQS \
    "/sys/devices/platform/soc/3d00000.qcom,kgsl-3d0/kgsl/kgsl-3d0/gpu_available_frequencies"
/* Read-only live clock (Hz), in the same kgsl device directory.  Phase 6 adds
 * just this attribute to the ashfall_gpu_sysfs relabel for
 * ashfall.status.perf.gpu_mhz (#124). */
#define GPU_CLOCK \
    "/sys/devices/platform/soc/3d00000.qcom,kgsl-3d0/kgsl/kgsl-3d0/gpuclk"
/* KGSL idle timer (ms): how long the GPU may stay at its current clock after
 * the last submission.  Measured in issue #130: keeping it at 10 s while the
 * Performance preset is active removes the clock-ramp cost of short, bursty
 * workloads (+12 % average throughput over 0.5 s bursts 3-4 s apart) without a
 * measurable energy change. */
#define GPU_IDLE_TIMER \
    "/sys/devices/platform/soc/3d00000.qcom,kgsl-3d0/kgsl/kgsl-3d0/idle_timer"
#define GPU_BUS_SPLIT \
    "/sys/devices/platform/soc/3d00000.qcom,kgsl-3d0/kgsl/kgsl-3d0/bus_split"

/* Older kona DT layouts expose the same nodes without the /platform level. */
#define GPU_AVAILABLE_FREQS_LEGACY \
    "/sys/devices/soc/3d00000.qcom,kgsl-3d0/kgsl/kgsl-3d0/gpu_available_frequencies"
#define GPU_CLOCK_LEGACY \
    "/sys/devices/soc/3d00000.qcom,kgsl-3d0/kgsl/kgsl-3d0/gpuclk"
#define GPU_IDLE_TIMER_LEGACY \
    "/sys/devices/soc/3d00000.qcom,kgsl-3d0/kgsl/kgsl-3d0/idle_timer"
#define GPU_BUS_SPLIT_LEGACY \
    "/sys/devices/soc/3d00000.qcom,kgsl-3d0/kgsl/kgsl-3d0/bus_split"
#define GPU_BUSY \
    "/sys/devices/platform/soc/3d00000.qcom,kgsl-3d0/kgsl/kgsl-3d0/gpu_busy_percentage"
#define GPU_BUSY_LEGACY \
    "/sys/devices/soc/3d00000.qcom,kgsl-3d0/kgsl/kgsl-3d0/gpu_busy_percentage"

#define GPU_MIN_MHZ 305
#define GPU_STOCK_MHZ 670
#define GPU_MAX_MHZ 1000
#define GPU_MAX_STEPS 32

/* Stock KGSL idle timer, and the value the Performance preset requests
 * (docs/rp5/gpu.md section 4.3, issue #130). */
#define GPU_IDLE_STOCK_MS 80
#define GPU_IDLE_PERFORMANCE_MS 10000
#define GPU_IDLE_MAX_MS 60000

/* Hand the resolved cap to the system_server -> vendor perf HAL bridge.  `set`
 * receives the cap in MHz, or -1 to release a previously held lock.  `get`
 * returns the value the bridge reports as applied, or -1 while unknown. */
typedef int (*gpu_bridge_set_fn)(void *ctx, int mhz);
typedef int (*gpu_bridge_get_fn)(void *ctx);

typedef struct {
    /* Frequencies exposed by the running DT, in Hz, descending. */
    int freqs_hz[GPU_MAX_STEPS];
    int count;
    bool available;   /* gpu_available_frequencies readable, >= 1 step */
    bool applied;     /* the bridge acknowledged the last cap */
    int applied_mhz;  /* acknowledged cap, -1 = unknown */
    int request_mhz;  /* last evaluated request (for change logging) */
    int idle_ms; /* last idle_timer written, 0 = none yet */
    int bus_split; /* last bus_split written, -1 = none yet */
    /* Resolved sysfs paths (NULL until the nodes exist; picked once). */
    const char *freqs_path;
    /* Vendor perf HAL bridge (set once by the daemon, optional in tests). */
    gpu_bridge_set_fn bridge_set;
    gpu_bridge_get_fn bridge_get;
    void *bridge_ctx;
    int bridge_mhz;  /* last value handed to the bridge, -1 = released */
    bool bridge_sent;
} gpu_state;

/* Reset all state.  Safe before the sysfs nodes exist (early boot). */
void gpu_state_init(gpu_state *state);

/* Install the vendor perf HAL bridge used by gpu_apply().  Safe before boot. */
void gpu_set_bridge(gpu_state *state, gpu_bridge_set_fn set,
                    gpu_bridge_get_fn get, void *ctx);

/*
 * Resolve request_mhz (clamped to GPU_MIN_MHZ..GPU_MAX_MHZ and to the highest
 * available step <= the request), publish it through the bridge and report the
 * cap the bridge acknowledged.  Reads the frequency table on first use and
 * keeps retrying while the node is missing or the acknowledgement is pending.
 * Returns the applied cap in MHz, or -1 while unavailable/pending (logged,
 * never fatal).
 */
int gpu_apply(gpu_state *state, int request_mhz);

/*
 * Apply the requested KGSL idle timer (issue #130).  0 selects the stock
 * 80 ms; anything else is clamped to 80..60000 ms.  The request comes from
 * `persist.ashfall.perf.gpu_idle_ms`, which the Power editor writes for the
 * applied preset (the built-in Performance preset ships with 10 s).  Idempotent
 * (writes only on change) and safe when the node is missing.  Returns the
 * applied value in ms, or -1 when it could not be written.
 */
int gpu_apply_idle_ms(gpu_state *state, int request_ms);

/*
 * Apply KGSL bus_split (#277): 0 when bus_boost is active (keeps GPU/DDR bus
 * votes coupled), 1 (stock) otherwise.  Idempotent and safe when missing.
 * Returns the applied value (0 or 1), or -1 on error.
 */
int gpu_apply_bus_split(gpu_state *state, bool bus_boost);

/* ashfall.status.perf.gpu_max_mhz: actual cap in MHz, -1 when unavailable. */
int gpu_status_mhz(const gpu_state *state);

/* ashfall.status.perf.gpu_oc: 1 = above stock, 0 = stock or lower, -1 = n/a. */
int gpu_status_oc(const gpu_state *state);

/*
 * ashfall.status.perf.gpu_mhz: the live kgsl clock (gpuclk) in MHz, read on
 * the existing status tick (no timer).  Returns -1 when the node is missing or
 * unreadable (the app draws a gap), 0 when the clock reads 0 (GPU off).
 */
int gpu_clock_mhz(void);

/*
 * ashfall.status.perf.gpu_load_pct: the kgsl GPU busy percentage
 * (gpu_busy_percentage), read once per status tick like the clock.  Returns
 * 0..100, or -1 when the node is missing/unreadable - the graph draws a gap
 * instead of a fabricated 0 %.
 */
int gpu_load_pct(void);

#endif /* ASHFALL_GPU_H */
