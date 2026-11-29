# AshFall RP5 SELinux enforce permissions fix.
# Included from rp5/rp5.mk.
PRODUCT_COPY_FILES += \
    vendor/ashfall/rp5/selinux/ashfall_selinux.rc:$(TARGET_COPY_OUT_SYSTEM)/etc/init/ashfall_selinux.rc
