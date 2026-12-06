#!/usr/bin/env python3
"""Static checks for the GPU SELinux relabel and cap bridge (phase 6).

The stock vendor policy labels /sys/class/kgsl/** vendor_sysfs_kgsl with
regexes, and system_ext_file_contexts is loaded before vendor_file_contexts.
The GPU telemetry/idle_timer attributes are therefore relabelled with *exact
pathname* specs (no unescaped meta characters), which libselinux's sort_specs()
moves behind all regex specifications.

The devfreq min_freq/max_freq nodes deliberately keep the vendor label: the
vendor perf HAL PERFD-SERVER reads/writes them for its own GPU boosts.  The
AshFall cap goes through a small system_ext priv-app helper and the
vendor.qti.hardware.perf@2.3 GPU_MAX_FREQ opcode instead (issue #120).
priv_app is in vendor_hal_perf_client in the checked-out vendor policy;
system_app is not.

SPDX-License-Identifier: Apache-2.0
"""

from __future__ import annotations

import re
import sys
import unittest
from pathlib import Path

HERE = Path(__file__).resolve().parent
REPO = HERE.parents[2]
SEPOLICY = REPO / "aosp/vendor/ashfall/sepolicy"
APPS = REPO / "aosp/vendor/ashfall/apps/AshFallParts"
GPU_CAP = REPO / "aosp/vendor/ashfall/apps/AshFallGpuCap"
HW = REPO / "aosp/vendor/ashfall/rp5/hw"
VENDOR_CLIENTS = HERE / "vendor_hal_perf_client.te"

META_CHARS = ".^$?*+|[({"

# kgsl attributes that ashfall-hwd publishes or configures for the Parts app,
# so they carry ashfall_gpu_sysfs and not the vendor label.  Every other kgsl
# attribute (gpu_model, max_gpuclk, gpubusy, ...), the devfreq min_freq/max_freq
# nodes and the /sys/class/kgsl symlinks must keep vendor_sysfs_kgsl: stock
# vendor domains such as PERFD-SERVER still use them through vendor policy.
KGSL_ATTRIBUTES = (
    "gpu_available_frequencies",  # DT step table (read)
    "gpuclk",                     # live clock, #124 (read)
    "gpu_busy_percentage",        # live load, #156 (read)
    "idle_timer",                 # keep GPU clocks, #130 (write)
    "bus_split",                  # bus boost, #277 (write)
)

# Paths (minus the /sys mount prefix) that must be relabelled.
PLATFORM_PATHS = (
    "/devices/platform/soc/3d00000\\.qcom,kgsl-3d0/kgsl/kgsl-3d0/gpu_available_frequencies",
    "/devices/platform/soc/3d00000\\.qcom,kgsl-3d0/kgsl/kgsl-3d0/gpuclk",
    "/devices/platform/soc/3d00000\\.qcom,kgsl-3d0/kgsl/kgsl-3d0/gpu_busy_percentage",
    "/devices/platform/soc/3d00000\\.qcom,kgsl-3d0/kgsl/kgsl-3d0/idle_timer",
    "/devices/platform/soc/3d00000\\.qcom,kgsl-3d0/kgsl/kgsl-3d0/bus_split",
)
LEGACY_PATHS = (
    "/devices/soc/3d00000\\.qcom,kgsl-3d0/kgsl/kgsl-3d0/gpu_available_frequencies",
    "/devices/soc/3d00000\\.qcom,kgsl-3d0/kgsl/kgsl-3d0/gpuclk",
    "/devices/soc/3d00000\\.qcom,kgsl-3d0/kgsl/kgsl-3d0/gpu_busy_percentage",
    "/devices/soc/3d00000\\.qcom,kgsl-3d0/kgsl/kgsl-3d0/idle_timer",
    "/devices/soc/3d00000\\.qcom,kgsl-3d0/kgsl/kgsl-3d0/bus_split",
)

# The nodes the vendor perf HAL owns; they must never be relabelled here.
DEVFREQ_ATTRIBUTES = ("min_freq", "max_freq")

# GPU_MAX_FREQ in vendor/qcom/opensource/power/performance.h.
GPU_MAX_FREQ_OPCODE = "0x42810000"


def has_meta(spec: str) -> bool:
    """True when the file_contexts spec has an unescaped regex meta char."""
    escaped = False
    for ch in spec:
        if escaped:
            escaped = False
            continue
        if ch == "\\":
            escaped = True
            continue
        if ch in META_CHARS:
            return True
    return False


def context_entries():
    entries = {}
    for line in (SEPOLICY / "file_contexts").read_text().splitlines():
        line = line.split("#", 1)[0].strip()
        if not line:
            continue
        parts = line.split()
        # <path> [<file type>] <context>: a type-qualified entry is still a
        # relabel, so keep it visible to the negative test below.
        if len(parts) == 2:
            entries[parts[0]] = parts[1]
        elif len(parts) == 3:
            entries[parts[0]] = parts[2]
    return entries


class GpuSepolicyTest(unittest.TestCase):
    def test_exact_relabel_paths(self):
        entries = context_entries()
        for spec in PLATFORM_PATHS + LEGACY_PATHS:
            self.assertIn("/sys" + spec, entries)
            self.assertEqual(entries["/sys" + spec], "u:object_r:ashfall_gpu_sysfs:s0")
            self.assertFalse(has_meta(spec), f"{spec} is not an exact pathname")

    def test_no_broad_kgsl_relabel(self):
        # Only the attributes in KGSL_ATTRIBUTES are relabelled, under both DT
        # prefixes, and every spec stays an exact pathname.  A new or broadened
        # kgsl entry (gpu_model, max_gpuclk, a /sys/class symlink, a prefix
        # regex, ...) keeps stock vendor domains working, so it must fail here
        # unless it is added to the allow-list deliberately.
        entries = context_entries()
        expected = {"/sys" + spec for spec in PLATFORM_PATHS + LEGACY_PATHS}
        kgsl = {spec for spec in entries if "kgsl" in spec}
        self.assertEqual(kgsl, expected)
        for spec in sorted(kgsl):
            base = spec.rsplit("/", 1)[-1]
            self.assertIn(base, KGSL_ATTRIBUTES, f"unexpected kgsl relabel: {spec}")
            self.assertEqual(entries[spec], "u:object_r:ashfall_gpu_sysfs:s0")
            self.assertFalse(has_meta(spec), f"{spec} is not an exact pathname")

    def test_devfreq_cap_stays_vendor(self):
        # Issue #120: PERFD-SERVER reads/writes devfreq min_freq/max_freq via
        # vendor_sysfs_kgsl; a relabel breaks vendor GPU boosts when enforcing.
        entries = context_entries()
        for spec in entries:
            for attr in DEVFREQ_ATTRIBUTES:
                self.assertFalse(
                    spec.endswith("/devfreq/3d00000\\.qcom,kgsl-3d0/" + attr),
                    f"devfreq {attr} must stay vendor_sysfs_kgsl: {spec}",
                )
        genfs = (SEPOLICY / "genfs_contexts").read_text()
        for attr in DEVFREQ_ATTRIBUTES:
            self.assertNotIn("/devfreq/3d00000.qcom,kgsl-3d0/" + attr, genfs)

    def test_genfscon_fallback(self):
        genfs = (SEPOLICY / "genfs_contexts").read_text()
        for spec in PLATFORM_PATHS:
            # genfscon paths are literal (no regex escaping).
            literal = spec.replace("\\", "")
            self.assertIn(f"genfscon sysfs {literal} u:object_r:ashfall_gpu_sysfs:s0", genfs)

    def test_daemon_paths_match_policy(self):
        # Regression guard for issue #115: the daemon must open the resolved
        # device paths (never /sys/class/...), and every path it opens must be
        # covered by both the file_contexts relabel and the genfscon fallback.
        header = (HW / "gpu.h").read_text()
        paths = re.findall(r'"(/sys/devices/[^"]+)"', header)
        self.assertGreaterEqual(len(paths), 3)
        for path in paths:
            self.assertNotIn("/sys/class/", path)
            self.assertNotIn("/devfreq/", path,
                             f"the daemon must not open the vendor devfreq cap: {path}")
        entries = {spec.replace("\\", ""): context
                   for spec, context in context_entries().items()}
        genfs = (SEPOLICY / "genfs_contexts").read_text()
        for path in paths:
            self.assertEqual(entries.get(path), "u:object_r:ashfall_gpu_sysfs:s0")
            literal = path[len("/sys"):]
            self.assertIn(f"genfscon sysfs {literal} u:object_r:ashfall_gpu_sysfs:s0",
                          genfs)

    def test_domain_allow(self):
        te = (SEPOLICY / "ashfall_hwd.te").read_text()
        self.assertIn("type ashfall_gpu_sysfs, fs_type, sysfs_type;", te)
        self.assertIn("allow ashfall_hwd ashfall_gpu_sysfs:file rw_file_perms;", te)

    def test_perf_hal_bridge_in_vendor_client_domain(self):
        # Issue #120: the cap is applied by a small system_ext priv-app helper,
        # not by ashfall-hwd writing the relabelled devfreq node and not by the
        # Parts system_app (which the checked-out vendor policy does not put in
        # vendor_hal_perf_client).  services.impl is part of the generic system
        # image and cannot statically link the vendor HIDL Java module.
        mk = (GPU_CAP / "Android.mk").read_text()
        self.assertIn("LOCAL_PACKAGE_NAME := AshFallGpuCap", mk)
        self.assertIn("vendor.qti.hardware.perf-V2.3-java", mk)
        self.assertIn("LOCAL_PRIVILEGED_MODULE := true", mk)
        self.assertIn("LOCAL_SYSTEM_EXT_MODULE := true", mk)

        manifest = (GPU_CAP / "AndroidManifest.xml").read_text()
        self.assertIn('package="org.ashfall.gpucap"', manifest)
        self.assertIn('android:persistent="true"', manifest)
        self.assertIn("LOCKED_BOOT_COMPLETED", manifest)

        bridge = (GPU_CAP / "src/org/ashfall/gpucap/GpuCapBridge.java").read_text()
        self.assertIn("vendor.qti.hardware.perf.V2_3.IPerf", bridge)
        self.assertIn(GPU_MAX_FREQ_OPCODE, bridge)
        self.assertIn("perfLockAcquire", bridge)
        self.assertIn('"ashfall.perf.gpu_apply_mhz"', bridge)
        # Event-driven, with a long fallback: no 1 s idle timer.
        self.assertIn("addChangeCallback", bridge)
        self.assertIn("FALLBACK_MS", bridge)

        apps_mk = (REPO / "aosp/vendor/ashfall/apps.mk").read_text()
        self.assertIn("AshFallGpuCap", apps_mk)

        # The helper runs in priv_app, so the vendor policy must actually list
        # that domain as a vendor_hal_perf client.  Keep system_app out: it is
        # not a member and the Parts app must not be the caller.
        clients = set(re.findall(
            r"hal_client_domain\(\s*([A-Za-z0-9_]+)\s*,\s*vendor_hal_perf\s*\)",
            VENDOR_CLIENTS.read_text()))
        self.assertIn("priv_app", clients)
        self.assertNotIn("system_app", clients)

        # Regression guard: the Parts app is not the bridge.
        app_bp = (APPS / "Android.bp").read_text()
        self.assertNotIn("vendor.qti.hardware.perf", app_bp)
        self.assertFalse((APPS / "src-hal").exists())

        hwd = (HW / "ashfall_hwd.c").read_text()
        self.assertIn('"ashfall.perf.gpu_apply_mhz"', hwd)
        self.assertIn('"ashfall.perf.gpu_applied_mhz"', hwd)
        self.assertNotIn("GPU_DEVFREQ_MAX", hwd)
        self.assertNotIn("GPU_DEVFREQ_MIN", hwd)

        props = (SEPOLICY / "ashfall_props.te").read_text()
        self.assertIn("set_prop(ashfall_hwd, ashfall_perf_prop)", props)
        self.assertIn("get_prop(priv_app, ashfall_perf_prop)", props)
        # priv_app is neverallowed to set properties; the helper broadcasts the
        # ack to the Parts system_app, which writes the property.
        self.assertNotIn("set_prop(priv_app, ashfall_perf_prop)", props)

        ack = (APPS / "src/org/ashfall/parts/GpuCapAckReceiver.java").read_text()
        self.assertIn("ashfall.perf.gpu_applied_mhz", ack)
        self.assertIn("GPU_CAP_APPLIED", ack)
        self.assertIn("GPU_CAP_APPLIED", bridge)
        self.assertIn("sendBroadcast", bridge)


if __name__ == "__main__":
    unittest.main(verbosity=2)
