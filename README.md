<p align="center">
  <img src="assets/brand/ashfall-icon.svg" width="104" height="104" alt="AshFall">
</p>

<h1 align="center">AshFall</h1>

<p align="center">
  A LineageOS 24.0 (Android 17) ROM for the <strong>Retroid Pocket 5</strong>
  (Snapdragon 865 / SM8250).<br>
  Starts as a self-built GSI, grows into a full device ROM.
</p>

## Screenshots

| | |
|---|---|
| ![AshFall launcher](docs/screenshots/home.png) | ![AshFall settings](docs/screenshots/ashfall-settings.png) |
| **Home:** the controller-first AshFall launcher | **AshFall settings:** handheld controls in one place |
| ![Fan control](docs/screenshots/fan.png) | ![Stick lighting](docs/screenshots/lighting.png) |
| **Fan:** curves, presets and live temperature | **Lighting:** stick RGB colour and brightness |
| ![Controller and Fusion](docs/screenshots/controller.png) | ![Power presets](docs/screenshots/power.png) |
| **Controller:** test, calibrate and Fusion player slots | **Power:** CPU/GPU presets and stress tools |

AshFall's built-in settings include a few advanced and diagnostic options that
are deliberately not advertised; they stay out of the way unless you look for
them.

- **Installing on a device:** the end-user installer lives in
  [`ashfall-rom/ashfall-install`](https://github.com/ashfall-rom/ashfall-install)
  (one command, checksum-pinned, no build tools). This repository is the source:
  build tooling, contracts and the hardware notes.
- Plan, decisions and repository contracts: [`docs/PLAN.md`](docs/PLAN.md)
- Shared config: [`config/ashfall.conf`](config/ashfall.conf)
- RP5 unbrick / restore-to-stock reference: [`docs/reference/rp5-recovery-guide.md`](docs/reference/rp5-recovery-guide.md)
