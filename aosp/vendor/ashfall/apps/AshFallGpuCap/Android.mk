# AshFallGpuCap: small system_ext privileged helper for the GPU cap (#120).
#
# It is deliberately a Kati module, not an Android.bp module: adding a new
# Android.bp changes Soong's blueprint globs and forces a full ~48 GB analysis
# on this tree.  The app only needs a handful of Java files and the generated
# HIDL Java library, so Kati is enough.
LOCAL_PATH := $(call my-dir)

include $(CLEAR_VARS)
LOCAL_PACKAGE_NAME := AshFallGpuCap
LOCAL_MODULE_TAGS := optional
LOCAL_SRC_FILES := $(call all-java-files-under, src)
LOCAL_MANIFEST_FILE := AndroidManifest.xml
LOCAL_CERTIFICATE := platform
LOCAL_PRIVILEGED_MODULE := true
LOCAL_SYSTEM_EXT_MODULE := true
LOCAL_PRIVATE_PLATFORM_APIS := true
LOCAL_STATIC_JAVA_LIBRARIES := vendor.qti.hardware.perf-V2.3-java
LOCAL_PROGUARD_ENABLED := disabled
include $(BUILD_PACKAGE)
