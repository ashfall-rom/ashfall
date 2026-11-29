# AshFall RP5 power/idle fixes (issue #233).
# Included from rp5/rp5.mk. Keep RP5 power init overrides in this file and
# vendor/ashfall/rp5/power/.
PRODUCT_COPY_FILES += \
    vendor/ashfall/rp5/power/ashfall_power.rc:$(TARGET_COPY_OUT_SYSTEM)/etc/init/ashfall_power.rc

# Skip the stock HIDL wfdhdcp DRM/Crypto HAL when stopped because
# wfdhdcphalservice crashes with SIGSYS under the GSI's bionic (issue #233).
PRODUCT_SYSTEM_PROPERTIES += \
    ro.config.disable_wfdhdcp=true
