# AshFall RP5 power/idle fixes (issue #233).
# Included from rp5/rp5.mk. Keep RP5 power init overrides in this file and
# vendor/ashfall/rp5/power/.
PRODUCT_COPY_FILES += \
    vendor/ashfall/rp5/power/ashfall_power.rc:$(TARGET_COPY_OUT_SYSTEM)/etc/init/ashfall_power.rc

# Skip the stock HIDL wfdhdcp DRM/Crypto HAL when stopped because
# wfdhdcphalservice crashes with SIGSYS under the GSI's bionic (issue #233).
PRODUCT_SYSTEM_PROPERTIES += \
    ro.config.disable_wfdhdcp=true \
    ro.charger.enable_suspend=1

# Memory management (lmkd) overrides for Android 17 on the 8 GB RP5.
# Placed in PRODUCT_PRODUCT_PROPERTIES (/product/etc/build.prop) because init's
# PropertyLoadBootDefaults() loads /product after /vendor/build.prop, allowing
# clean overrides of stock vendor ro.lmk.* properties.
#
# Stock vendor sets ro.lmk.swap_util_max=95 and ro.lmk.swap_free_low_percentage=5,
# while AOSP 17 lmkd defaults to pressure_after_kill_min_score=0,
# swap_compression_ratio=1, and relaxed_available_memory=false. Under heavy
# Switch/PC emulation (~7 GB shared/mapped RSS, fast allocations), lmkd caps
# free swap at MemFree + Inactive(file), falsely flags low swap, and drops the
# PRESSURE_AFTER_KILL floor to oom_score_adj 0 — killing the foreground game even
# while >1 GB of file cache / ZRAM remains available.
PRODUCT_PRODUCT_PROPERTIES += \
    ro.lmk.pressure_after_kill_min_score=201 \
    ro.lmk.swap_compression_ratio=3 \
    ro.lmk.relaxed_available_memory=true \
    ro.lmk.swap_util_max=100 \
    ro.lmk.swap_free_low_percentage=2 \
    ro.lmk.psi_partial_stall_ms=150 \
    ro.lmk.psi_complete_stall_ms=950
