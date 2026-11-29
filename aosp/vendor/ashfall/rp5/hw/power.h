/*
 * AshFall RP5 Kona (SM8250, soc_id 356) kernel power/LPM tuning (issue #233).
 *
 * The stock Android 13 vendor /vendor/bin/init.kernel.post_boot.sh matches
 * soc_id 481/455/496 and skips init.kernel.post_boot-kona.sh on RP5's 356,
 * while init.qcom.post_boot.sh writes the legacy 4.19 lpm_levels/kernel paths
 * instead of 5.15's qcom_lpm/walt/bus_dcvs paths.  As a result,
 * qcom_lpm/parameters/sleep_disabled stays 1, sched_boost stays 1 and DDR
 * stays pinned at 1353/1555 MHz.
 *
 * This module applies the 5.15 Kona post-boot settings once at boot (with a
 * bounded retry if modules finish probing after class core starts).
 *
 * SPDX-License-Identifier: Apache-2.0
 */
#ifndef ASHFALL_POWER_H
#define ASHFALL_POWER_H

#include <stdbool.h>

#define POWER_LPM_SLEEP_DISABLED \
    "/sys/devices/system/cpu/qcom_lpm/parameters/sleep_disabled"
#define POWER_LPM_CLUSTER_D0_DISABLE \
    "/sys/devices/system/cpu/qcom_lpm/cluster-pd/D0/disable"
#define POWER_SSUSB_SEC_MODE "/sys/devices/platform/soc/a800000.ssusb/mode"
#define POWER_UFSHC_SPM_LVL "/sys/devices/platform/soc/1d84000.ufshc/spm_lvl"
#define POWER_WALT_DIR "/proc/sys/walt"
#define POWER_DCVS_DIR "/sys/devices/system/cpu/bus_dcvs"
#define POWER_CPU_DIR "/sys/devices/system/cpu"

typedef struct {
    bool pin_big_cores;
    bool bus_boost;
} kona_power_settings;

typedef struct {
    bool lpm_applied;
    bool walt_applied;
    bool dcvs_applied;
    bool core_ctl_applied;
    bool usb_ssusb_applied;
    bool ufs_spm_applied;
    bool applied_pin_big_cores;
    bool applied_bus_boost;
} kona_power_state;

void kona_power_settings_default(kona_power_settings *settings);
void kona_power_init(kona_power_state *state);

/* Apply any pending Kona LPM/WALT/bus_dcvs/core_ctl tunings, and re-apply
 * core_ctl or bus_dcvs whenever settings->pin_big_cores / bus_boost change. */
void kona_power_apply(kona_power_state *state,
                      const kona_power_settings *settings);

/* True while at least one subsystem has not yet succeeded. */
bool kona_power_needs_retry(const kona_power_state *state);

#endif /* ASHFALL_POWER_H */
