# AshFall sepolicy

Device policy for the RP5 daemons (phase 5, issue #60): `ashfall-hwd` (fan +
stick lighting) and `ashfall-rp5-input` (gamepad bridge, calibration, deadzones,
control socket).

Wired into the build from `vendor/ashfall/ashfall_common.mk`:

```makefile
SYSTEM_EXT_PRIVATE_SEPOLICY_DIRS += vendor/ashfall/sepolicy
```

## Why system_ext and not vendor

AshFall is a GSI: `/system` and `/system_ext` are replaced by our image, but the
`/vendor` partition stays stock (and its policy with it).  `BOARD_SEPOLICY_DIRS`
goes into the vendor policy, so nothing there would ever be loaded on the
device.  `SYSTEM_EXT_PRIVATE_SEPOLICY_DIRS` is compiled into the system_ext
policy (`system_ext_sepolicy.cil`), which init loads next to the platform
policy, and `system_ext_file_contexts` / `system_ext_property_contexts` are
merged into the contexts the image build and libselinux use.  The old
`patches/system/sepolicy/0001` patch was replaced by this directory.

## Files

| file | contents |
|---|---|
| `ashfall_hwd.te` | `ashfall_hwd` domain, sysfs types for fan/LED attributes, thermal read + trip write for the performance override, GPU kgsl telemetry/idle-timer type, CPU cpufreq type, zram/swap |
| `ashfall_rp5_input.te` | `ashfall_rp5_input` domain, `/data/misc/ashfall`, control socket |
| `ashfall_props.te` | `ashfall_prop` (`persist.ashfall.`), `ashfall_status_prop` (`ashfall.status.`), `ashfall_ui_prop` (`ashfall.ui.`) and `ashfall_perf_prop` (`ashfall.perf.`, `persist.ashfall.perf.`); `system_app` writes the settings and reads them (`persist.ashfall.batt.*`, #137) |
| `file_contexts` | binaries, `/dev/socket/ashfall_input`, `/data/misc/ashfall`, `/dev/block/zram0`, `/data/ashfall`, the cpufreq attributes |
| `genfs_contexts` | sysfs types for `gpio5_pwm2`, the `sn3112` LED classes, the relabelled kgsl telemetry/idle-timer/bus-split attributes and the cpufreq trees |
| `property_contexts` | the four property prefixes (the `persist.ashfall.perf.` entry is more specific than `persist.ashfall.`) |

## Notes

* Both daemons are `coredomain`s.  A coredomain may not open generic sysfs
  (`private/coredomain.te` neverallow), which is why the fan/LED attributes get
  dedicated `genfscon` types.  `/sys/class/leds` is already labelled
  `sysfs_leds` and may not be used from a coredomain at all; it is the PMIC
  notification LED, not the stick rings (see `docs/rp5/hw.md` §4).
* Thermal zones need no new label: the stock vendor policy labels
  `/devices/virtual/thermal` and `/class/thermal` as `sysfs_thermal`.
* Property writing is restricted to `system_app` (the AshFall Parts app) for
  `persist.ashfall.*`, to `ashfall_hwd` for `ashfall.status.*` and the
  `ashfall.perf.gpu_apply_mhz` bridge request, and to `system_app` for the
  `ashfall.perf.gpu_applied_mhz` acknowledgement (#120).  The `AshFallGpuCap`
  helper runs in `priv_app` (a vendor_hal_perf client) but is neverallowed to
  set properties, so it broadcasts the ack to the Parts system_app.
  `system_app` also *reads* `persist.ashfall.*` (`get_prop`), because the
  PlayTime settings from #137 are read by SystemUI and Settings through a
  property listener.
* `genfs_contexts` lists the plausible resolved paths for the fan/LED class
  devices; verify them on the device (`readlink -f /sys/class/...`) after the
  first flash and trim the list (docs/rp5/hw.md §5).
* **GPU telemetry and idle timer (phase 6).**  `/sys/class/kgsl/**` is labelled
  `vendor_sysfs_kgsl` by the stock vendor policy.  A system_ext policy cannot
  reference vendor types, and the node's label is stored by userspace
  `restorecon` from `vendor_file_contexts` (which is loaded *after*
  `system_ext_file_contexts`), so a plain allow/genfscon is not enough.
  `file_contexts` relabels exactly
  `gpu_available_frequencies`, `gpuclk`, `gpu_busy_percentage`, `idle_timer`
  and `bus_split` with `ashfall_gpu_sysfs`, using **exact pathnames** (every
  dot escaped).  `gpuclk` (#124) and `gpu_busy_percentage` (#156) are read-only
  telemetry for the Parts app; `idle_timer` is written by the Performance
  preset (#130) and `bus_split` by the bus-boost switch (#277).
  libselinux `sort_specs()` moves exact pathnames behind all regex
  specifications, so they win over the vendor regexes regardless of load order;
  `genfs_contexts` carries the same five paths as a fallback.  Directory
  traversal needs no new rule: the stock vendor policy grants `search` on
  `vendor_sysfs_kgsl:dir` to all domains.  The daemon must open these
  **resolved** paths directly: following the `/sys/class/kgsl` symlinks needs
  `lnk_file read` on `vendor_sysfs_kgsl`, which system_ext cannot grant
  (issue #115).  Verify on the device after the system build with `ls -Z` on
  the five files (docs/rp5/gpu.md §4.2/§7).
* **GPU cap and the vendor perf HAL (#120).**  `devfreq/.../min_freq` and
  `max_freq` are **not** relabelled: they keep the stock `vendor_sysfs_kgsl`
  label, so `vendor_hal_perf_default` (PERFD-SERVER) keeps the
  `rw_file_perms` it uses for vendor GPU boosts.  `ashfall_hwd` does not write
  the devfreq cap at all.  It resolves the request against
  `gpu_available_frequencies`, publishes `ashfall.perf.gpu_apply_mhz`, and the
  **`AshFallGpuCap`** system_ext privileged app calls
  `vendor.qti.hardware.perf@2.3` `perfLockAcquire` with the GPU
  `GPU_MAX_FREQ` opcode (`0xA`/minor `0x4`, `0x42810000`), then broadcasts the
  ack to the Parts system_app, which writes `ashfall.perf.gpu_applied_mhz`.
  It runs in `priv_app`, which the checked-out vendor policy lists as a
  `vendor_hal_perf` client (`system_app` is not, so the Parts app cannot be the
  caller); no vendor image update is needed.  The helper is an app module, not
  a `services.impl` dependency, so the generic `aosp_shared_system_image` is
  unaffected.  The daemon has `set_prop` on `ashfall_perf_prop` for the
  publish; `priv_app` has `get_prop` on the prefix (it is neverallowed to set
  properties); the Parts system_app writes the ack.  No vendor type is named
  from system_ext.  See docs/rp5/gpu.md §4.1/§4.4.

* **Phase 6 wave 2 (#124, #137, #141).**
  * **CPU cpufreq.**  `/sys/devices/system/cpu` is `sysfs_devices_system_cpu`
    and a coredomain may not write it.  `ashfall_cpu_sysfs` labels the
    `/devices/system/cpu/cpufreq` tree and every `cpuN/cpufreq` directory
    through `genfs_contexts` (the `policyN` dirs are symlinks into
    `cpuN/cpufreq`).  The `file_contexts` entries for
    `policy{0,4,7}/scaling_*` document the same paths; there are no dots in
    these names, so no escaping is needed.  Verify on the device with
    `ls -Z /sys/devices/system/cpu/cpu7/cpufreq/scaling_max_freq` ->
    `ashfall_cpu_sysfs` and a clean `dmesg | grep avc` while the daemon writes
    caps (docs/rp5/hw.md §12).
  * **Live GPU clock and load.**  `gpuclk` (#124) and `gpu_busy_percentage`
    (#156) are the read-only additions to `ashfall_gpu_sysfs`, next to
    `gpu_available_frequencies`, `idle_timer` and `bus_split` (exact-path
    `file_contexts` + `genfs_contexts`, escaped dots); `gpuclk` feeds
    `ashfall.status.perf.gpu_mhz` and the busy percentage is the live GPU load
    on the Parts page.  The devfreq cap itself moved to the perf HAL bridge
    (#120), so `min_freq`/`max_freq` stay vendor-labelled.
  * **Battery telemetry.**  Not in this policy: `domain.te` neverallows
    coredomain access to `sysfs_batteryinfo` and the RP5 nodes are vendor
    (`vendor_sysfs_battery_supply`), so battery data is read through
    BatteryManager in the app/SystemUI processes (docs/rp5/hw.md §11).
  * **zram / swap.**  `/dev/block/zram0` -> `ashfall_zram_device`,
    `/sys/block/zram0/*` keeps the platform's `sysfs_zram` (no AshFall type or
    genfscon), `/data/ashfall(/.*)?` -> `ashfall_swap_file` (created
    by init at post-fs-data in `ashfall-hwd.rc` so the label is inherited by the
    runtime-created swapfile), plus `sys_admin` for swapon/swapoff.
  * `persist.ashfall.mem.*` stays `ashfall_prop`; `persist.ashfall.perf.cpu_*`
    and `.cpu_gov` are `ashfall_perf_prop` (the more specific prefix).
