# Idle drain and suspend (#233)

The RP5 drains the battery while the panel is off: the user reported ~35 % in
10 h, and the audit in #233 measured a flat ~150 mA with **95 % of the mAh
unattributed** by Android's power model.  That signature is not an app - it is
the SoC never reaching a low-power state.

This page records the measurement harness, the baseline, what was fixed on the
AshFall side, and what is left (which is mostly vendor/kernel, see #255).

> **Status: VERIFIED ON `2f184581` (2026-11-29).**
> Live root diagnostics on `2f184581` found why `s2idle` saved only ~3 mA
> (150–197 mA screen-off): `/vendor/bin/init.kernel.post_boot.sh` fails to
> match RP5's `/sys/devices/soc0/soc_id` (`356`), leaving
> `/sys/devices/system/cpu/qcom_lpm/parameters/sleep_disabled=1`,
> `walt/sched_boost=1`, `sched_util_clamp_min_rt_default=1024`, and `bus_dcvs`
> unconfigured (`silver-c4`/`gold-c4` sleep blocked, DDR pinned at
> 1353/1555 MHz), plus `cluster-pd/D0` `PSCI_RET_DENIED` churn, active
> `a800000.ssusb` host polling, `/dev/ttyHS1` UART hold in `ashfall-rp5-input`,
> and `wfdhdcp` `ServiceManagement` looping (`WidevineProvisioner`).
> See §6d for all shipped fixes and unplugged measurements on build
> `20261129-145931-ashfall_gsi_arm64-userdebug-f376eeb6d9a6` (`f376eeb`):
> `idle-drain.sh` (20 min, WiFi + Wireless ADB) dropped from `-153.5 mA`
> (`29.4%` suspended) to **`-93.2 mA` (`70.6%` suspended)**, and unplugged
> WiFi-off `s2idle` holds **`-45.4 mA` (`~0.95 %/h`)** with zero spurious
> wakeups.

> **#255 §1 (WLAN PCIe D3cold) is still open and vendor-side.**  The failing
> callback is in the stock `cnss2`/`wlan.ko` modules, not in the GSI; §6e
> records the live triage, the exact vendor ask, and what still has to be
> measured on hardware.

## 1. Why the bench number was wrong

With the charger attached the USB PHY never transitions to L2
(`dwc3 ... could not transition HS PHY to L2`, #255 §3) and `a800000.ssusb`
stays an active wakeup source, so **the AP does not suspend at all** while
plugged in: `uptime` advances as fast as wall time.  Any drain measured on the
bench is therefore the plugged-in idle state, not sleep.  Every measurement
below was taken **unplugged, on battery, screen off**.

## 2. Harness

```bash
scripts/device/lock.sh run drain-233 --ttl 2400 -- \
    scripts/bench/idle-drain.sh --minutes 20 --interval 5 \
        --out /tmp/opencode/drain-baseline --label baseline
```

`idle-drain.sh` samples `charge_counter`, the battery level and the device
clock every `--interval` minutes, then pulls `dumpsys batterystats --history`
once and hands it to `drain-summary.py`, which reports:

| metric | source |
|---|---|
| realtime window | device `date` at the first and last sample |
| screen off | `+screen` / `-screen` history transitions |
| awake | `+running` / `-running` (CLOCK_MONOTONIC, so suspend is excluded) |
| suspend ratio | `(screen off - awake) / screen off` |
| awake episodes | `+running` transitions, with median and p90 length |
| drain | `charge_counter` in µAh, plus the 1 % level for %/h |
| wake reasons | every `wake_reason=0:"..."` recorded in the window |

`--compare <baseline> <experimental>` prints the two runs side by side with the
change and a better/worse verdict, and each run leaves a `summary.json`.

The harness refuses to run on the charger for the reason in §1.

## 3. Baseline (main `7d69b77`, unplugged, WiFi on, no SIM)

20 minutes, screen off the whole time, fan on the Quiet curve, *with
`com.android.rkpdapp` disabled* (see §5 - it storms once per boot and would
otherwise pollute the sample):

```
realtime        20m 04s
screen off      20m 04s (100.0%)
awake           14m 10s (70.6% of screen off), 683 episodes, median 1 s, p90 2 s
suspended        5m 54s (29.4% of screen off)
charge          3952.5 -> 3901.2 mAh  (-51.3 mAh, -153.5 mA average)
battery level   82% -> 80%  (-5.98 %/h)
wake reasons:
   688x  Abort: Pending Wakeup Sources: [timerfd]
    19x  Abort: Some devices failed to suspend, or early wake event detected
    19x  Abort: Pending Wakeup Sources: qcom_rx_wakelock
     3x  Abort: Callback failed on alarmtimer.0.auto ... returned -16
     2x  Abort: Last active Wakeup Source: mhi0
     1x  Abort: Callback failed on 0000:01:00.0 in pci_pm_suspend ... -11
     1x  432 msoc-delta:448 dma-grant
```

## 3a. Same run after the fixes (§4)

20 minutes would have been 5 samples 5 minutes apart; the on-device loop below
took 27 m 40 s because `sleep` is CLOCK_MONOTONIC and stops while the system is
suspended - which is itself a measurement of the suspend ratio.  Values are
normalised, so the comparison is fair:

| metric | baseline | after |
|---|---|---|
| awake / screen off | 70.6 % | 71.0 % |
| awake episodes | 34.0 / min | 34.1 / min |
| suspend aborts | 34.3 / min | 34.4 / min |
| average current | 153.5 mA | 151.4 mA |

**The panel-off work did not move the drain** - as predicted in §4, the daemons
were never the cause.  It removes ~360 `ashfall.status.*` writes per minute and
~10 k property polls per hour, which is right, but it is worth ~1 % of the
current.  The `%/h` column of the harness is useless on a 20-minute window (1 %
of a 4000 mAh pack is 40 mAh); the fuel-gauge current is the number to read.

## 3c. Alarm batching test: the wake loop is not the drain

Cheap framework-side mitigation, no build: batch alarms through DeviceConfig.

```bash
adb shell device_config put alarm_manager min_futurity 30000
adb shell device_config put alarm_manager min_window 30000
```

| run (same build, panel off, unplugged) | awake | `[timerfd]` aborts | current |
|---|---|---|---|
| baseline `7d69b77` | 70.6 % | 34.3 / min | 153.5 mA |
| after the panel-off work | 71.0 % | 34.3 / min | 151.4 mA |
| **+ 30 s alarm batching** | **36.9 %** | **5.8 / min** | **159.7 mA** |

Batching does exactly what it says: **six times fewer wakeups and half the
awake time**.  It also does **nothing for the battery** - the current is flat
(159.7 vs 151.4 mA, i.e. noise in the other direction).

Solving the two runs for the per-state current gives `awake - suspended ≈
-8 mA`: on this device **s2idle saves essentially nothing**.  The AP stops
scheduling, the mA do not move.  So:

* The 34/min wake loop is real but it is not where the 150 mA goes; it only
  makes the failure visible in `batterystats`.
* 150 mA is a **constant platform draw** that is present whether or not the AP
  is suspended.  That points at the suspend state the platform actually
  offers (`mem_sleep`), a rail or peripheral that stays powered, or simply
  this hardware's idle floor - not at userspace.
* Batching is therefore **not shipped**: 30 s of extra alarm latency for no
  measured battery benefit.  The keys were restored with
  `device_config delete`.
* Next experiments, in order of value: (1) airplane mode for one window, to
  see whether the radios own any of the 150 mA; (2) the same measurement on
  the stock firmware, which answers whether 150 mA is even abnormal for this
  device before more code is written.

## 3d. Where the hunt stands (2026-11-21, late)

The user's own measurement on the **stock firmware: 1-3 % in ~10 h** (~5-15 mA).
This build draws ~150 mA, so it is a **10-30x regression**, not this hardware's
idle floor.  Everything below is a measurement, not a guess:

| hypothesis | test | result |
|---|---|---|
| the AshFall daemons | panel-off gating, before/after | no change (151.4 mA) |
| the wake loop | 30 s alarm batching | wakeups 34.3 -> 5.8/min, current flat |
| WiFi + Bluetooth | both off, `usb.config=none` | **-14 mA only** (136 mA) |
| displays | both `state OFF` | excluded |
| suspend entry | `mem_sleep`, monotonic-vs-wall drift | s2idle entered ~63 % of the time |
| WLAN PCIe runtime PM | `power/control=auto` on `0000:01:00.0` | no help (173 mA), and no D3cold fix (§6e) |
| the SoC in s2idle | awake-vs-suspended current | **saves ~3 mA**, i.e. nothing |

What stands out and has **not** been measured cleanly yet:

* `a600000.dwc3` - the gadget controller named by
  `androidboot.usbcontroller` - is `runtime_status=active` with the cable out
  and no host; its PHY and `usb30_prim_gdsc` stay enabled.  A USB controller
  plus PHY left active is the most plausible ~100 mA item on the board.
* `adsp`, `cdsp` and `slpi` remoteprocs are all `running`.
* `suspend_stats` and the power-domain/clock dump have not been captured yet:
  the one attempt died when the device powered off mid-test.

**Correction on an earlier probe.** The `usb2-off` run that appeared to show
44 mA instead of 150 mA is invalid and must be redone: the unbind wrote
`a600000.ssusb` while the platform device is `a600000.dwc3` (so it did
nothing), and the window ended while the charger was attached, which offsets
the fuel-gauge delta.  It is recorded here so the number is not reused.

The clean next experiment is therefore: unbind **`a600000.dwc3`** (or verify it
reaches `runtime_status=suspended` on its own), keep the cable out for the
whole window, and take at least three samples.

## 3b. What actually wakes the AP

The `debug.ashfall.wakeups` snapshots (§6a) taken at both ends of the run, with
their `wakeup_sources` counters differenced:

```
  1072 wakes (38.7/min)  [timerfd]
    26 wakes ( 0.9/min)  a800000.ssusb
    21 wakes ( 0.8/min)  qcom_rx_wakelock
     6 wakes ( 0.2/min)  alarmtimer.0.auto
     2 wakes ( 0.1/min)  mhi0
```

So it is a **userspace `timerfd`, every ~1.55 s**, and the abort message is the
same source: it fires, the AP wakes, and the still-active source then blocks the
next suspend attempt.  Read that as a **1.75 s cycle**: 688 aborts in 20 minutes, and 683 awake
episodes whose median length is 1 s.  The wake itself has a legitimate cause,
but the AP then stays up for ~1 s while the `timerfd` wakeup source is still
pending - the multiplier the audit in #233 described.  At 154 mA and ~6 %/h the
same night would be ~50 %, and a device that stayed suspended would be well
under 1 %/h.

## 4. What was fixed on the AshFall side

None of these can prevent `s2idle` entry (they use non-wakeup timers), but each
one is work that has no reason to happen with the panel off:

| where | before | after |
|---|---|---|
| `ashfall-hwd` status | ~9 `ashfall.status.*` writes every 2 s, each bumping the global property serial and waking every property waiter | no status writes while the panel is off; one fresh publish on the transition |
| `ashfall-hwd` loop | `prop_wait_any()` clamped to 500 ms | 2 s while the panel is off (still ≤ the fan/thermal tick) |
| `ashfall-rp5-input` | property refresh every 250 ms (14 400/h) | 2 s after 2 s without input (1 800/h), 250 ms again on the next event |
| `LedSyncService` (Match screen) | 400 ms supervisor tick continued while paused for screen off | tick stops with the panel; the `DisplayManager` listener re-arms it on wake |
| PlayTime (SystemUI) | 2 s settings re-read continued while the panel was off | stops on `ACTION_SCREEN_OFF`, rescheduled on `ACTION_SCREEN_ON` |

The status publish is the one that matters most in wall-clock terms: those
writes are why the daemon was waking *other* processes, not just itself.

## 5. Measured non-causes

* **`com.android.rkpdapp` (Widevine provisioning).**  The live audit found nine
  concurrent `#WidevineProvisioner#` jobs, each holding a `SystemJobService`
  wakelock, all killed by the 10-minute JobScheduler timeout and immediately
  re-enqueued, while `JobScheduler.JobStatus` logged `Exempted app
  com.android.rkpdapp considered buggy`.  The device has no vendor RKP HAL
  (`/vendor/bin/hw` has no RKP service), so the job can never succeed.  It is a
  **boot-time storm**, bounded by WorkManager's retry count: disabling the
  package removes it, and the baseline above was taken with it disabled - the
  1.75 s cycle and the 154 mA did **not** change, so it is not the steady-state
  cause.  Not shipped as a change for that reason; a `pm disable-user --user 0
  com.android.rkpdapp` is the field workaround if the per-boot burst is
  annoying.
* **The AshFall daemons.**  `ashfall-hwd` used 70 s of CPU in 18 h, the input
  daemon 11 s.  Their `poll()` / `__system_property_wait()` timeouts are
  CLOCK_MONOTONIC timers, which do not keep the AP awake or block suspend.
* **Fan and LEDs.**  Duty 0 and mode `off` while the panel is off, verified on
  the device.
* **The WLAN radio.**  `/sys/kernel/wifi/power_stats` shows the chip in deep
  sleep 63 099 times; it is the AP that stays up.

## 6b. Wakeup-source tracing

```bash
adb shell setprop debug.ashfall.trace on     # daemon enables the events
adb shell 'echo 1 > /sys/kernel/tracing/tracing_on'   # world-writable
#  ... the window to trace ...
adb shell 'echo 0 > /sys/kernel/tracing/tracing_on'
adb shell grep timerfd /sys/kernel/tracing/trace
```

`tracing_on` and `trace` are world-writable on this kernel (gid `readtracefs`
3012), so only the tracepoint *enable* needs the daemon.  The task column names
the process that armed the source.

## 6a. On-demand suspend snapshot

`ashfall-hwd` runs as root, so it can read the two things a non-root shell
cannot.  A new value in a shell-settable property writes a one-shot snapshot to
its own log:

```bash
adb shell setprop debug.ashfall.wakeups 1
adb shell logcat -d -s ashfall-hwd | grep 'wakeups|'
```

It logs every line of `/sys/kernel/debug/wakeup_sources` (event counts, expire
counts, total block time) and every process holding a `timerfd`, with the
`clockid` and `it_value` from `/proc/<pid>/fdinfo/<fd>` - `clockid 9` is
`CLOCK_BOOTTIME_ALARM`, the only kind that can wake the AP.  Logcat instead of
a file: no sepolicy exception for writing into `/data/local/tmp`, and shell can
already read the daemon's log buffer.

## 6c. Root-only experiment hook (`debug.ashfall.powertest`)

The remaining suspects are root-only sysfs, so `ashfall-hwd` carries a
deliberately tiny hook. It does nothing unless the property is set, and any
value runs exactly one whitelisted action:

| value | effect |
|---|---|
| `wifi-pm` / `wifi-pm-on` | WLAN PCIe `power/control` = `auto` / `on` (ports + endpoint) |
| `usb-pm` / `usb-pm-on` | `a600000.dwc3` `power/control` = `auto` / `on` |
| `usb2-off` / `usb2-on` | unbind / rebind the `a600000.dwc3` gadget controller |

`usb2-off` logs the write result and whether the device is still bound - the
first attempt at this experiment wrote `a600000.ssusb` (the wrong name, it did
nothing) and produced the invalid 44 mA reading corrected in §3d.  Always
re-pair it with `usb2-on` or a reboot, so the USB port keeps charging.

**Do not add debugfs dumps back to the snapshot.** Reading
`clk_summary`/`pm_genpd_summary` on this kernel wedged the device twice
(`panic_on_rcu_stall=1`, `PANIC_ON_BUG`); that is why the snapshot only carries
`wakeup_sources` and the timerfd scan, which have never crashed anything.

## 6. Open (vendor/kernel, tracked in #255)

§2 (`wfdhdcp` SIGSYS/churn) in `a5221a4` plus
`patches/frameworks/av/0001-mediadrm-skip-disabled-wfdhdcp.patch` and §4
(`ro.debuggable=0`) in `1f967f2` are fixed on main and are no longer open. §3
has a shipped mitigation in `a5221a4` (`a800000.ssusb/mode=none`,
`1d84000.ufshc/spm_lvl=5`) that removes the host-controller polling, but the
plugged-in, screen-off suspend acceptance was not re-measured, so §3 still
needs that re-check. §1 remains, and §6e scopes it to the vendor modules.

* **Naming the timerfd owner (done).**  `debug.ashfall.trace` (§6b) records
  `power:wakeup_source_activate`, which carries the *task* that armed the
  source.  A clean 95 s window on battery, marker-delimited:

  ```
  50 x wakeup_source_activate: [timerfd]        (31.5/min)
    25  AlarmManager        (system_server)
    21  kworker/*           (kernel alarmtimer/PM path)
     4  <idle>              (actual expiries)
  ```

  So the 34/min wake cycle is the **framework alarm path**, not an app, not a
  daemon, not the WiFi radio: `AlarmManager` re-arms its
  `CLOCK_BOOTTIME_ALARM` `timerfd` about every 1.5 s while the device is
  trying to sleep, each arm/expiry wakes the AP and the pending source aborts
  the next suspend attempt.  `dumpsys alarm` shows no alarm *delivered* at
  that rate (TIME_TICK 7 in 2 min, `DeviceIdleController.deep` 6 in 2 min), so
  the re-arms come from alarm state churn - `AlarmManagerService.setLocked()`
  is called on every job/alarm change, and JobScheduler/WorkManager churn
  re-arms `*job.delay*` continuously.
  * **Bluetooth ruled out**: with `svc bluetooth disable` the source still
    woke the AP 92 times in 120 s (unchanged).
  * **The health HAL ruled out**: it appeared in an early trace, but in the
    clean window it does not appear at all; `fdinfo`'s `ticks` is the pending
    (unread) counter and reads 0 for anyone who reads promptly, so it cannot
    identify an owner either.
  * Next experiment (needs the device on battery): log the
    `AlarmManagerService.setLocked()` caller and/or set a larger
    `alarm_manager` `min_window`/`min_futurity` through DeviceConfig to see
    whether batching stops the re-arms.

* **Old hypothesis, now discarded.**  `ashfall-hwd` can now answer the
  "who holds the timerfd" half on demand (§6a), and the first snapshots rule
  out the obvious answer: the only `CLOCK_BOOTTIME_ALARM` timerfds on the
  device are the health HAL's ~50 s poll, `system_server`/AlarmManager's next
  alarm (minutes away), two Bluetooth alarms (12 min / 1 h) and three disarmed
  ones.  **There is no 1.75 s alarm**, so `[timerfd]` is the *consequence*: the
  AP is woken by something else, and the still-pending AlarmManager timerfd
  then blocks the next suspend attempt and stretches one wake into ~1 s of
  awake time.  The next step is a `wakeup_sources` diff over an unplugged idle
  window (event_count per source), which is exactly the `event_count` column
  in the same snapshot.
* **WLAN PCIe suspend/resume (#255 §1) - vendor-side only.**
  `cnss_pci 0000:01:00.0 ... pci_pm_suspend ... -11` and the D3cold resume
  failure are returned by the stock `cnss2`/`wlan.ko` callbacks, so the GSI
  cannot fix them; the exact vendor ask is in §6e.
  `qcom_rx_wakelock` (19 in 20 min) and `mhi0` (2) are the same endpoint's
  RX/modem-over-PCIe path, so they are covered by the same vendor fix.

## 6d. Root cause and system-side fixes (2026-11-28)

Live root inspection on `2f184581` (with `Rooted debugging` enabled) showed
why `s2idle` saved only ~3 mA and why the SoC burned ~150–197 mA screen-off:

1. **`qcom_lpm` deep sleep was completely disabled (`sleep_disabled=1`).**
   The kernel boots with `lpm_levels.sleep_disabled=1` on cmdline and
   `init.qti.kernel.rc` sets `walt/sched_boost=1` at `early-init`.
   `/vendor/bin/init.kernel.post_boot.sh` checks `/sys/devices/soc0/soc_id`
   against `"481"|"455"|"496"`, which misses RP5's SM8250 `soc_id=356` and
   skips `/vendor/bin/init.kernel.post_boot-kona.sh`. Meanwhile the older
   `/vendor/bin/init.qcom.post_boot.sh` writes legacy 4.19 paths
   (`/sys/module/lpm_levels/...`, `/proc/sys/kernel/sched_boost`,
   `/sys/devices/platform/soc/*bw`) that do not exist on 5.15. As a result:
   - `/sys/devices/system/cpu/qcom_lpm/parameters/sleep_disabled` stayed `1`
     (`silver-c4` and `gold-c4` cpuidle states had `usage = 0`, and
     `qcom_sleep_stats/{aosd,cxsd,ddr}` stayed `Count = 0`).
   - `/proc/sys/walt/sched_boost` stayed `1` and
     `/proc/sys/kernel/sched_util_clamp_min_rt_default` stayed `1024`.
   - `bus_dcvs` was unconfigured, leaving `ddr_stats` pinned at 1353/1555 MHz.
2. **Active background churn on the GSI:**
   - `/vendor/bin/wfdhdcphalservice` (`class main`) was killed by `libminijail`
     (`SIGSYS`, blocked `gettid`) every 5 s, triggering `flags_health_check
     UPDATABLE_CRASHING` and SELinux audit floods.
   - `system_server` (`pool-1-thread-1`) logged `CameraManagerGlobal: Camera
     service is unavailable` ~500×/s (`6,310` lines in one session) because
     `cameraserver` was debloated while `config.disable_cameraservice` was unset.

**Fixes shipped (`fix/rp5-idle-drain-lpm`):**

* `aosp/vendor/ashfall/rp5/hw/power.{c,h}` + `ashfall_hwd.c` +
  `sepolicy/{ashfall_hwd.te,file_contexts,genfs_contexts}`: `ashfall-hwd`
  applies the 5.15 Kona post-boot tuning (`qcom_lpm/parameters/sleep_disabled=N`,
  `cluster-pd/D0/disable=1` to eliminate `PSCI_RET_DENIED` retry churn,
  `a800000.ssusb/mode=none`, `1d84000.ufshc/spm_lvl=5`, `walt/*`,
  `core_ctl/*`, `bus_dcvs/*`) at boot with bounded retry, and `system_server`
  is granted read access to `ashfall_cpu_sysfs` (`CpuMonitorService` /
  `batterystats-handler`). Stock `/vendor/etc/selinux/vendor_sepolicy.cil`
  already declares `genfscon` on `a800000.ssusb/mode`, so `file_contexts` +
  `ueventd` coldboot `restorecon` handles the `ashfall_power_sysfs` relabel
  without causing a duplicate-`genfscon` `secilc` boot failure.
* `aosp/vendor/ashfall/rp5/input/{ashfall_rp5_input.c,input.{c,h}}`: gates
  the MCU gamepad UART (`/dev/ttyHS1`) on `debug.tracing.screen_state`
  (closes when `== 1`, reopens on wake).
* `aosp/vendor/ashfall/rp5/power/ashfall_power.rc` + `power.mk` + `rp5.mk`:
  applies `init`-owned `proc_sched`/`cpuset` settings (`sched_rt_period_us`,
  `sched_rt_runtime_us`, `sched_util_clamp_min_rt_default=0`, `0-3`
  background cpusets), stops `wfdhdcphalservice` on `running`/`restarting`,
  and sets `ro.config.disable_wfdhdcp=true`.
* `patches/frameworks/av/0001-mediadrm-skip-disabled-wfdhdcp.patch`: skips
  the stopped `wfdhdcp` HIDL instance in `DrmUtils` / `CryptoHalHidl` so
  `MediaDrm` callers (`com.android.rkpdapp` `WidevineProvisioner`) finish
  instead of blocking indefinitely in `ServiceManagement::getRawServiceInternal()`.
* `aosp/vendor/ashfall/debloat.mk`: sets `config.disable_cameraservice=true`.

**Verified on `2f184581` (build `20261129-145931-ashfall_gsi_arm64-userdebug-f376eeb6d9a6`, `Enforcing`):**

* `sleep_disabled=0`, `cluster-pd/D0/disable=1`, `a800000.ssusb/mode=none`
  (`ashfall_power_sysfs`), `1d84000.ufshc/spm_lvl=5` at boot (`ashfall_power_sysfs`;
  note vendor `libstandbyfeature.so` resets `spm_lvl` back to `3` across idle
  transitions, though the `s2idle` floor differs by only ~0–3 mA),
  `walt/sched_boost=0`, `DDR/max_freq=1804000`.
* `ashfall-rp5-input` closes `/dev/ttyHS1` on `KEYCODE_SLEEP`
  (`debug.tracing.screen_state=1`) and reopens it on `KEYCODE_WAKEUP`.
* `ro.config.disable_wfdhdcp=true` + `config.disable_cameraservice=true`:
  `WidevineProvisioner` jobs complete (`Worker result SUCCESS`), zero
  `wfdhdcp` hangs, zero `CameraManagerGlobal` / `UPDATABLE_CRASHING` churn,
  and zero `ashfall_*` or `system_server` `ashfall_cpu_sysfs` SELinux denials.
* **Unplugged idle drain measurements (`2f184581`, screen off):**
  - **`idle-drain.sh` (20 min, WiFi on + Wireless ADB connected):**
    `2341.7 -> 2310.4 mAh` (`-31.3 mAh`, **`-93.2 mA` avg**, `-2.98 %/h`,
    **`70.6%` suspended** / `14m 12s` of `20m 07s`) vs baseline (`-153.5 mA`,
    `29.4%` suspended, `-5.98 %/h`). Kernel tracing (`wakeup_source_activate` +
    `irq_handler_entry`) showed the remaining wakes during the Wireless ADB run
    come from `wlan_wake_irq` (`AdbMulticastLock-comm` + ADB TCP traffic),
    followed by `timerfd_resume_work` activating `[timerfd]` on every resume.
  - **Detached WiFi on, `adb_wifi_enabled=0` (5 min via `wake_after`):**
    `2248.0 -> 2240.9 mAh` (**`-83.8 mA` avg**, `30` suspends in `305 s`,
    waking every ~3.07 s on LAN `wlan_wake_irq` multicast/RA traffic).
  - **Detached WiFi off + BT off (`s2idle` floor, 3 min via `wake_after`):**
    `2238.8 -> 2236.5 mAh` (**`-45.4 mA` avg**, **`~0.95 %/h`** on 4800 mAh,
    **1 clean `s2idle` entry for the full 181 s**, zero spurious wakeups).
  - **Hardware floor note:** `qcom_sleep_stats/{aosd,cxsd,ddr}` stay
    `Count = 0` even with `slpi`/`cdsp` offline because RP5's ABL/TZ enforces
    `cmd-db` `xo.mol=0x80` / `ddr.mol=0xa0` (~42–46 mA `s2idle` floor).
* **Caution:** never read `/sys/kernel/debug/sysmon_subsystem_stats/*`,
  `clk_summary`, `pm_genpd_summary`, `a800000.ssusb/enable_l1_suspend`,
  `2-0038/fts_hw_reset`, `ipc_logging/*/log_cont`, unbounded
  `/sys/power/wakeup_count`, or `dapm/*`, and never unbind `a800000.ssusb`,
  `a600000.dwc3`, `2-0038`, or remove PCIe `0000:01:00.0`.

## 6e. WLAN PCIe suspend/resume (#255 §1): vendor-side only

### What the kernel does

`0000:01:00.0` is the QCA6390 (`17cb:1101`) behind `cnss_pci`.  The failing
callback is the vendor bridge, not a GSI component:

```
cnss_pci_suspend()                         (cnss2.ko)
  -> wlan_hdd_bus_suspend()                (wlan.ko)
  or -> cnss_pci_set_mhi_state(CNSS_MHI_SUSPEND)
  -> any non-zero result is rewritten to -EAGAIN
```

The PM core reports that as `Callback failed on 0000:01:00.0 in
pci_pm_suspend ... returned -11` and aborts the whole suspend.  On the resume
side `cnss_pci_resume()` / `cnss_pci_resume_noirq()` then touches PCI config
space while the endpoint is still in D3cold, producing `can't change power
state from D3cold to D0 (config space inaccessible)` and re-running WiFi init.
Both functions live in the stock vendor modules; AshFall builds only the GSI
(no kernel fork, `docs/phase6.md`).

### System-side work that was ruled out

Live triage on the available RP5 (`2f184581`, screen asleep, charger attached,
`CP2A.260605.016`, kernel `5.15.148-android13-8-gbfe94e95c709`):

| probe | result |
|---|---|
| endpoint + root port `power/control=on` (the `wifi-pm-on` powertest) | new D3cold prints over 60 s: **0**.  But `power_state` stayed `D3cold`, config space stayed readable and the endpoint kept working, so this only stops runtime PM from *attempting* a D3cold->D0 transition; it does not change the system-suspend callback. |
| `power/control=auto` (`wifi-pm`) | the D3cold prints resume (2 in 60 s), matching §3d; no benefit worth shipping. |
| `d3cold_allowed` | not exposed by this vendor kernel (`/sys/bus/pci/devices/0000:01:00.0/d3cold_allowed` is absent), so userspace cannot forbid D3cold. |
| unbind/remove `0000:01:00.0` | disconnects WiFi; `remove`/`unbind` is already on the §6d never-touch list. |
| defer suspend while the endpoint is busy (the kgsl-smmu pattern, §6d) | would hide the error by not suspending, not fix it, and directly defeats #233. |

The same triage could not exercise system suspend: with the charger attached
`uptime` advances with wall time (the AP never suspends), and the bench has no
safe way to leave the device unplugged for a 1 h unattended run.  The D3cold
runtime messages reproduced, but **no `pci_pm_suspend -11` / 1 h acceptance
cycle was measured on hardware**.

### Precise vendor ask

Please fix this in the RP5 vendor modules (source patch or updated prebuilt
`cnss2.ko` / `wlan.ko` for the stock 5.15.148 GKI):

1. `cnss_pci_suspend()` in `cnss2`: do not turn an already-suspended / busy
   host-driver or MHI state into `-EAGAIN` for system suspend.  An idle,
   connected STA with the panel off must complete `pci_pm_suspend()` instead of
   aborting it; retry internal transitions inside the driver if needed.
2. `cnss_pci_resume()` / `cnss_pci_resume_noirq()`: when the platform left the
   endpoint in D3cold, restore the PCI link and config space before any config
   access or `pci_set_power_state(PCI_D0)`.  Do not emit the "config space
   inaccessible" path on a normal resume.
3. `wlan_hdd_bus_suspend()` in `wlan.ko`: identify which `SUSPEND_FAIL_*`
   reason returns `-EAGAIN` on an idle screen-off STA (`getSuspendStats`
   reports the counter; the current log only says `Failed to suspend host
   driver, err = -11`), and make the MHI `CNSS_MHI_SUSPEND` transition valid
   when the PCI link is already down.
4. If the platform cannot resume this endpoint from D3cold, provide a supported
   knob (module parameter or documented sysfs attribute) to keep it
   runtime-resumed across system suspend.  The standard `d3cold_allowed`
   attribute is not present on this kernel.

### Acceptance (when the vendor modules land)

1 h, screen off, on battery, unplugged, with WiFi connected:

```bash
scripts/device/lock.sh run cnss-255 --ttl 4200 -- bash -lc '
    set -e
    out=/tmp/opencode/cnss-255-$(date +%Y%m%d-%H%M%S)
    mkdir -p "$out"
    scripts/device/run.sh adb shell dmesg >"$out/dmesg-before.txt"
    scripts/bench/idle-drain.sh --minutes 60 --interval 5 \
        --out "$out/drain" --label cnss-255
    scripts/device/run.sh adb shell dmesg >"$out/dmesg-after.txt"
    echo "$out"
'
```

Pass = no `pci_pm_suspend ... 0000:01:00.0 ... -11`, no
`cnss_pci 0000:01:00.0: can't change power state from D3cold to D0` in the
window, and the batterystats `Abort: Callback failed on 0000:01:00.0 ...`
reason absent from `drain/history.txt`.  The drain summary itself is secondary;
the callback lines are the acceptance criterion.

## 7. adb root on userdebug

`PRODUCT_NOT_DEBUGGABLE_IN_USERDEBUG` is empty in
`vendor/ashfall/products/ashfall_gsi_arm64.mk` (after the LineageOS inherit
that sets it).  It must be *empty*, not `false`: the value is exported with
`add_json_bool()`, which reads any non-empty string as true.  The built image
reports `ro.debuggable=1`.

Android 13 has a second gate that `ro.debuggable` alone does not open: adbd
runs `adbroot_service`, which only restarts as root when the user has turned on
Developer options -> **Root access** (state in `/data/adbroot/enabled`; only
uid `system` may write it, so `adb shell` cannot).  So `adb root` still needs
that one toggle; without it, §6a is the way to look at suspend on the device.

## 8. Acceptance mapping

| criterion (#233) | state |
|---|---|
| idle drain in %/h for at least two configurations | measured: WiFi on + Wireless ADB (`-2.98 %/h`, `-93.2 mA`), WiFi on idle (`-83.8 mA`), WiFi + BT off `s2idle` (`-45.4 mA`, `~0.95 %/h`) |
| compared with the previous build | `--compare` in the harness; baseline `-153.5 mA` (`-5.98 %/h`, `29.4%` suspended) vs `-93.2 mA` (`-2.98 %/h`, `70.6%` suspended) |
| no AshFall daemon wakes the device more than required with the panel off | done in §4 + `ashfall-rp5-input` UART screen-off gating in §6d |
| a regression test or a documented harness | `scripts/bench/idle-drain.sh` + this page |
| name and fix the actual drain | root causes fixed & verified on `2f184581` (§6d) |

## 9. Repro

```bash
# baseline / experimental, 20 min each, device unplugged and screen off
scripts/device/lock.sh run drain --ttl 2400 -- \
    scripts/bench/idle-drain.sh --minutes 20 --out /tmp/opencode/drain-a --label a
scripts/device/lock.sh run drain --ttl 2400 -- \
    scripts/bench/idle-drain.sh --minutes 20 --out /tmp/opencode/drain-b --label b
scripts/bench/drain-summary.py --compare /tmp/opencode/drain-a /tmp/opencode/drain-b
```
