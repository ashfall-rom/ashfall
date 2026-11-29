/*
 * AshFall RP5 Kona (SM8250, soc_id 356) kernel power/LPM tuning (issue #233).
 *
 * SPDX-License-Identifier: Apache-2.0
 */
#include "power.h"
#include "plat.h"

#include <limits.h>
#include <stdio.h>
#include <string.h>

struct kv_node {
    const char *path;
    const char *value;
};

static bool write_all(const struct kv_node *nodes, size_t count)
{
    bool ok = true;

    for (size_t i = 0; i < count; i++) {
        if (sysfs_write_str(nodes[i].path, nodes[i].value) != 0)
            ok = false;
    }
    return ok;
}

static bool apply_lpm(void)
{
    if (!sysfs_exists(POWER_LPM_SLEEP_DISABLED))
        return false;
    if (sysfs_write_str(POWER_LPM_SLEEP_DISABLED, "N") != 0)
        return false;
    /* cluster-pd/D0 (cluster-e3, 0x4100c344) returns PSCI_RET_DENIED (-1)
     * in runtime and s2idle on RP5's ABL/TZ; disabling it avoids ~20-45 mA
     * of wasted retry/wake churn in idle and s2idle (issue #233). */
    if (sysfs_exists(POWER_LPM_CLUSTER_D0_DISABLE) &&
        sysfs_write_str(POWER_LPM_CLUSTER_D0_DISABLE, "1") != 0)
        return false;
    ah_logf(AH_LOG_INFO, "power: qcom_lpm sleep_disabled=N, cluster-pd/D0=disabled");
    return true;
}

static bool apply_usb_ssusb_sec(void)
{
    if (!sysfs_exists(POWER_SSUSB_SEC_MODE))
        return false;
    if (sysfs_write_str(POWER_SSUSB_SEC_MODE, "none") != 0)
        return false;
    ah_logf(AH_LOG_INFO, "power: a800000.ssusb mode=none");
    return true;
}

static bool apply_ufs_spm(void)
{
    if (!sysfs_exists(POWER_UFSHC_SPM_LVL))
        return false;
    if (sysfs_write_str(POWER_UFSHC_SPM_LVL, "5") != 0)
        return false;
    ah_logf(AH_LOG_INFO, "power: 1d84000.ufshc spm_lvl=5 (POWERDOWN+LINK_OFF)");
    return true;
}

static bool apply_walt(void)
{
    static const struct kv_node nodes[] = {
        {POWER_WALT_DIR "/sched_long_running_rt_task_ms", "1200"},
        {POWER_WALT_DIR "/sched_upmigrate", "95 95"},
        {POWER_WALT_DIR "/sched_downmigrate", "85 85"},
        {POWER_WALT_DIR "/sched_group_upmigrate", "100"},
        {POWER_WALT_DIR "/sched_group_downmigrate", "85"},
        {POWER_WALT_DIR "/sched_walt_rotate_big_tasks", "1"},
        {POWER_WALT_DIR "/sched_coloc_downmigrate_ns", "400000000"},
        {POWER_WALT_DIR "/sched_boost", "0"},
        {POWER_WALT_DIR "/input_boost/input_boost_freq", "1324800 0 0 0 0 0 0 0"},
        {POWER_WALT_DIR "/input_boost/input_boost_ms", "120"},
    };

    if (!sysfs_exists(POWER_WALT_DIR "/sched_boost"))
        return false;
    if (!write_all(nodes, sizeof(nodes) / sizeof(nodes[0])))
        return false;
    ah_logf(AH_LOG_INFO, "power: walt sched_boost=0 and scheduler tuning applied");
    return true;
}

static bool apply_core_ctl(bool pin_big_cores)
{
    static const struct kv_node base_nodes[] = {
        {POWER_CPU_DIR "/cpu4/core_ctl/busy_up_thres", "60"},
        {POWER_CPU_DIR "/cpu4/core_ctl/busy_down_thres", "30"},
        {POWER_CPU_DIR "/cpu4/core_ctl/offline_delay_ms", "100"},
        {POWER_CPU_DIR "/cpu4/core_ctl/task_thres", "3"},
        {POWER_CPU_DIR "/cpu7/core_ctl/busy_up_thres", "60"},
        {POWER_CPU_DIR "/cpu7/core_ctl/busy_down_thres", "30"},
        {POWER_CPU_DIR "/cpu7/core_ctl/offline_delay_ms", "100"},
        {POWER_CPU_DIR "/cpu7/core_ctl/task_thres", "1"},
        {POWER_CPU_DIR "/cpu7/core_ctl/nr_prev_assist_thresh", "1"},
        {POWER_CPU_DIR "/cpu0/core_ctl/enable", "0"},
    };
    const struct kv_node min_nodes[] = {
        {POWER_CPU_DIR "/cpu4/core_ctl/min_cpus", pin_big_cores ? "3" : "2"},
        {POWER_CPU_DIR "/cpu7/core_ctl/min_cpus", pin_big_cores ? "1" : "0"},
    };

    if (!sysfs_exists(POWER_CPU_DIR "/cpu4/core_ctl/min_cpus"))
        return false;
    if (!write_all(base_nodes, sizeof(base_nodes) / sizeof(base_nodes[0])))
        return false;
    if (!write_all(min_nodes, sizeof(min_nodes) / sizeof(min_nodes[0])))
        return false;
    ah_logf(AH_LOG_INFO, "power: core_ctl tuning applied (pin_big_cores=%d)",
            pin_big_cores ? 1 : 0);
    return true;
}

static bool set_boost_to_hw_min(const char *domain)
{
    char min_path[PATH_MAX];
    char boost_path[PATH_MAX];
    char val[64];

    snprintf(min_path, sizeof(min_path), "%s/%s/hw_min_freq", POWER_DCVS_DIR, domain);
    snprintf(boost_path, sizeof(boost_path), "%s/%s/boost_freq", POWER_DCVS_DIR, domain);
    if (sysfs_read_str(min_path, val, sizeof(val)) <= 0)
        return false;
    return sysfs_write_str(boost_path, val) == 0;
}

static bool apply_bus_dcvs(bool bus_boost)
{
    static const char *const boost_domains[] = {"DDR", "LLCC", "L3", "DDRQOS"};
    static const struct kv_node base_nodes[] = {
        {POWER_DCVS_DIR "/LLCC/90b6400.qcom,bwmon-llcc/mbps_zones",
         "4577 7110 9155 12298 14236 15258"},
        {POWER_DCVS_DIR "/LLCC/90b6400.qcom,bwmon-llcc/sample_ms", "4"},
        {POWER_DCVS_DIR "/LLCC/90b6400.qcom,bwmon-llcc/hist_memory", "20"},
        {POWER_DCVS_DIR "/LLCC/90b6400.qcom,bwmon-llcc/hyst_length", "10"},
        {POWER_DCVS_DIR "/LLCC/90b6400.qcom,bwmon-llcc/down_thres", "30"},
        {POWER_DCVS_DIR "/LLCC/90b6400.qcom,bwmon-llcc/guard_band_mbps", "0"},
        {POWER_DCVS_DIR "/LLCC/90b6400.qcom,bwmon-llcc/up_scale", "250"},
        {POWER_DCVS_DIR "/LLCC/90b6400.qcom,bwmon-llcc/idle_mbps", "1600"},
        {POWER_DCVS_DIR "/LLCC/90b6400.qcom,bwmon-llcc/window_ms", "40"},
        {POWER_DCVS_DIR "/DDR/9091000.qcom,bwmon-ddr/mbps_zones",
         "1720 2086 2929 3879 5161 5931 6881 7980"},
        {POWER_DCVS_DIR "/DDR/9091000.qcom,bwmon-ddr/sample_ms", "4"},
        {POWER_DCVS_DIR "/DDR/9091000.qcom,bwmon-ddr/hist_memory", "20"},
        {POWER_DCVS_DIR "/DDR/9091000.qcom,bwmon-ddr/hyst_length", "10"},
        {POWER_DCVS_DIR "/DDR/9091000.qcom,bwmon-ddr/down_thres", "30"},
        {POWER_DCVS_DIR "/DDR/9091000.qcom,bwmon-ddr/guard_band_mbps", "0"},
        {POWER_DCVS_DIR "/DDR/9091000.qcom,bwmon-ddr/up_scale", "250"},
        {POWER_DCVS_DIR "/DDR/9091000.qcom,bwmon-ddr/idle_mbps", "1600"},
        {POWER_DCVS_DIR "/DDR/9091000.qcom,bwmon-ddr/window_ms", "40"},
        {POWER_DCVS_DIR "/L3/soc:qcom,memlat:l3:gold/ipm_ceil", "4000"},
        {POWER_DCVS_DIR "/L3/soc:qcom,memlat:l3:prime/ipm_ceil", "20000"},
        {POWER_DCVS_DIR "/DDRQOS/soc:qcom,memlat:ddrqos:gold/ipm_ceil", "50"},
    };
    const struct kv_node boost_nodes[] = {
        {POWER_DCVS_DIR "/LLCC/90b6400.qcom,bwmon-llcc/io_percent",
         bus_boost ? "35" : "50"},
        {POWER_DCVS_DIR "/LLCC/90b6400.qcom,bwmon-llcc/max_freq",
         bus_boost ? "1000000" : "933000"},
        {POWER_DCVS_DIR "/LLCC/90b6400.qcom,bwmon-llcc/min_freq",
         bus_boost ? "600000" : "150000"},
        {POWER_DCVS_DIR "/DDR/9091000.qcom,bwmon-ddr/io_percent",
         bus_boost ? "50" : "80"},
        {POWER_DCVS_DIR "/DDR/9091000.qcom,bwmon-ddr/max_freq",
         bus_boost ? "2092000" : "1804000"},
        {POWER_DCVS_DIR "/DDR/9091000.qcom,bwmon-ddr/min_freq",
         bus_boost ? "768000" : "200000"},
    };
    const struct kv_node stock_nodes[] = {
        {POWER_DCVS_DIR "/LLCC/90b6400.qcom,bwmon-llcc/io_percent", "50"},
        {POWER_DCVS_DIR "/LLCC/90b6400.qcom,bwmon-llcc/min_freq", "150000"},
        {POWER_DCVS_DIR "/LLCC/90b6400.qcom,bwmon-llcc/max_freq", "933000"},
        {POWER_DCVS_DIR "/DDR/9091000.qcom,bwmon-ddr/io_percent", "80"},
        {POWER_DCVS_DIR "/DDR/9091000.qcom,bwmon-ddr/min_freq", "200000"},
        {POWER_DCVS_DIR "/DDR/9091000.qcom,bwmon-ddr/max_freq", "1804000"},
    };
    bool ok = true;

    if (!sysfs_exists(POWER_DCVS_DIR "/DDR/hw_min_freq"))
        return false;
    for (size_t i = 0; i < sizeof(boost_domains) / sizeof(boost_domains[0]); i++) {
        if (!set_boost_to_hw_min(boost_domains[i]))
            ok = false;
    }
    if (!write_all(base_nodes, sizeof(base_nodes) / sizeof(base_nodes[0])))
        ok = false;
    if (bus_boost) {
        if (!write_all(boost_nodes, sizeof(boost_nodes) / sizeof(boost_nodes[0])))
            ok = false;
    } else {
        if (!write_all(stock_nodes, sizeof(stock_nodes) / sizeof(stock_nodes[0])))
            ok = false;
    }
    if (ok)
        ah_logf(AH_LOG_INFO, "power: bus_dcvs tuning applied (bus_boost=%d)",
                bus_boost ? 1 : 0);
    return ok;
}

void kona_power_settings_default(kona_power_settings *settings)
{
    if (!settings)
        return;
    memset(settings, 0, sizeof(*settings));
}

void kona_power_init(kona_power_state *state)
{
    if (!state)
        return;
    memset(state, 0, sizeof(*state));
}

void kona_power_apply(kona_power_state *state,
                      const kona_power_settings *settings)
{
    kona_power_settings def;
    const kona_power_settings *set = settings;

    if (!state)
        return;
    if (!set) {
        kona_power_settings_default(&def);
        set = &def;
    }
    if (!state->lpm_applied)
        state->lpm_applied = apply_lpm();
    if (!state->walt_applied)
        state->walt_applied = apply_walt();
    if (!state->core_ctl_applied ||
        state->applied_pin_big_cores != set->pin_big_cores) {
        state->core_ctl_applied = apply_core_ctl(set->pin_big_cores);
        if (state->core_ctl_applied)
            state->applied_pin_big_cores = set->pin_big_cores;
    }
    if (!state->dcvs_applied || state->applied_bus_boost != set->bus_boost) {
        state->dcvs_applied = apply_bus_dcvs(set->bus_boost);
        if (state->dcvs_applied)
            state->applied_bus_boost = set->bus_boost;
    }
    if (!state->usb_ssusb_applied)
        state->usb_ssusb_applied = apply_usb_ssusb_sec();
    if (!state->ufs_spm_applied)
        state->ufs_spm_applied = apply_ufs_spm();
}

bool kona_power_needs_retry(const kona_power_state *state)
{
    if (!state)
        return false;
    return !state->lpm_applied || !state->walt_applied ||
           !state->core_ctl_applied || !state->dcvs_applied ||
           !state->usb_ssusb_applied || !state->ufs_spm_applied;
}
