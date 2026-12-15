#!/usr/bin/env python3
"""Horizon Pulse — AshFall OS animation #2 (anamorphic horizon flare & light curtain).

A sleek handheld-console startup sequence: a razor-thin Ember horizon filament
expands from center, parts vertically like an optical aperture to unveil the
AshFall monolith with a diagonal specular sweep, and settles into a calm,
anamorphic Ember heartbeat on pure OLED black.

Usage:
    python3 assets/brand/animations/horizon-pulse/generate.py
    python3 assets/brand/animations/horizon-pulse/generate.py --preview assets/brand/animations/horizon-pulse/preview.mp4
"""

from __future__ import annotations

import math
import sys
from pathlib import Path

import numpy as np

ANIM_DIR = Path(__file__).resolve().parent
sys.path.insert(0, str(ANIM_DIR.parent))

from common import (  # noqa: E402
    ASH_LIN,
    DUST_LIN,
    EMBER_DEEP_LIN,
    EMBER_HOT_LIN,
    EMBER_LIN,
    FPS,
    SpriteAtlas,
    add_sprite,
    build_glyph_layers,
    lerp,
    run_cli,
    smootherstep,
    smoothstep,
    smoothstep_array,
    to_srgb_u8,
)


class MicroEmber:
    """Sparse, slow horizontal-drifting micro-ember in 3D depth."""

    def __init__(self, rng: np.random.Generator, cycles: int):
        self.cycles = cycles
        self.phase = float(rng.uniform(0.0, 1.0))
        self.y0 = float(rng.uniform(-0.42, 0.42))
        self.z = float(np.exp(rng.uniform(np.log(0.55), np.log(2.1))))
        self.radius = float(rng.uniform(1.2, 3.6))
        self.bright = float(rng.uniform(0.32, 0.92))
        self.sway = float(rng.uniform(6.0, 20.0))
        self.sway_p = float(rng.uniform(0.0, math.tau))
        self.color = EMBER_HOT_LIN if rng.random() < 0.25 else (DUST_LIN if rng.random() > 0.78 else EMBER_LIN)

    def state(self, u: float, w: int, h: int):
        life = (u * self.cycles + self.phase) % 1.0
        env = smoothstep(life / 0.16) * smoothstep((1.0 - life) / 0.16)
        x = (life - 0.5) * w * 1.15
        y = self.y0 * h + self.sway * math.sin(math.tau * life + self.sway_p)
        sc = 1.0 / self.z
        sx = w * 0.5 + x * sc
        sy = h * 0.5 + y * sc
        lvl = min(5, max(0, int(round(abs(sc - 0.92) * 5.0))))
        return sx, sy, self.radius * sc, env * self.bright, lvl, (self.z < 0.98), self.color


class HorizonPulseScene:
    def __init__(self, w: int, h: int, intro_s: float, loop_s: float):
        self.w, self.h = w, h
        self.intro_s = intro_s
        self.loop_s = loop_s
        self.atlas = SpriteAtlas()
        rng = np.random.default_rng(20261217)

        layers = build_glyph_layers(w, h)
        self.glyph_sharp = layers["sharp"]
        self.glyph_rim = layers["rim"]
        self.glyph_halation = layers["halation"]
        self.glyph_px = int(layers["glyph_px"])

        self.cx = w * 0.5
        self.cy = h * 0.5 + 44.0 / 512.0 * self.glyph_px
        self._build_fields()

        self.motes = [MicroEmber(rng, cycles=1) for _ in range(52)]
        self.intro_u_end = (intro_s * 0.65) / loop_s

    def _build_fields(self) -> None:
        yy, xx = np.mgrid[0 : self.h, 0 : self.w].astype(np.float32)
        self.xx = xx
        self.yy = yy
        dx = xx - self.cx
        dy = yy - self.cy
        d = np.sqrt(dx * dx + dy * dy)

        win = 1.0 - smoothstep_array((d - 0.18 * self.h) / (0.38 * self.h))
        self.bloom_wide = (np.exp(-np.power(d / (0.16 * self.h), 2.2)) * win).astype(np.float32)
        self.bloom_core = (np.exp(-np.power(d / (0.095 * self.h), 2.1)) * win).astype(np.float32)
        self.spill = np.exp(-((d / (0.20 * self.h)) ** 2)).astype(np.float32)

        # Diagonal sweep coordinate across the mark for specular glint
        self.diag = ((xx - self.w * 0.5) * 0.72 + (yy - self.h * 0.5) * 0.68) / (0.28 * self.h)

    def _flare_band(self, y_center: float, half_width: float, sig_y: float) -> np.ndarray:
        dy = np.abs(self.yy - y_center)
        dx = np.abs(self.xx - self.cx)
        env_x = np.exp(-np.power(dx / max(1.0, half_width), 2.2))
        env_y = np.exp(-0.5 * (dy / max(0.8, sig_y)) ** 2)
        return (env_x * env_y).astype(np.float32)

    def _heartbeat(self, u: float) -> float:
        """Double-peak calm pulse periodic on [0, 1)."""
        p1 = math.exp(-((u - 0.18) / 0.065) ** 2)
        p2 = 0.60 * math.exp(-((u - 0.34) / 0.085) ** 2)
        return 0.85 + 0.35 * (p1 + p2)

    def frame(self, part: str, index: int, total: int) -> np.ndarray:
        w, h = self.w, self.h
        buf = np.zeros((h, w, 3), dtype=np.float32)

        if part == "part0":
            t = index / FPS
            u = (t * 0.65) / self.loop_s
            fade_motes = smoothstep((t - 1.4) / 1.4)

            # 1) Filament expands horizontally
            line_exp = smootherstep(t / 0.78)
            line_fade = 1.0 - smoothstep((t - 0.78) / 0.45)

            # 2) Twin optical curtains part vertically from cy
            split_p = smootherstep((t - 0.72) / 1.35)
            curtain_vis = math.sin(math.pi * min(1.0, max(0.0, (t - 0.70) / 1.45)))

            # 3) Mark unveils cleanly between the parting curtains + specular sweep
            reveal_p = smootherstep((t - 0.90) / 1.20)
            sheen_p = (t - 1.65) / 1.35
            bloom_p = smootherstep((t - 1.10) / 1.60)
            pulse = lerp(1.0, self._heartbeat(self.intro_u_end), bloom_p)
            anamorphic = lerp(1.35, 0.42, smootherstep((t - 1.15) / 2.20))
        else:
            u = (self.intro_u_end + index / total) % 1.0
            fade_motes = 1.0
            line_exp = 0.0
            line_fade = 0.0
            split_p = 1.0
            curtain_vis = 0.0
            reveal_p = 1.0
            sheen_p = -1.0
            bloom_p = 1.0
            pulse = self._heartbeat(u)
            anamorphic = 0.42 * (0.85 + 0.35 * (pulse - 0.85) / 0.35)

        # Central Ember bloom + subtle horizontal anamorphic flare streak
        if bloom_p > 0.002:
            buf += (
                self.bloom_wide[..., None] * (EMBER_DEEP_LIN * 0.10 + EMBER_LIN * 0.09)
                + self.bloom_core[..., None] * (EMBER_LIN * 0.20 + EMBER_HOT_LIN * 0.03)
            ) * bloom_p * pulse

        if anamorphic > 0.002 and bloom_p > 0.002:
            streak_wide = self._flare_band(self.cy, 0.38 * w, 0.006 * h)
            streak_core = self._flare_band(self.cy, 0.22 * w, 0.002 * h)
            buf += (
                streak_wide[..., None] * (EMBER_LIN * 0.22)
                + streak_core[..., None] * (EMBER_HOT_LIN * 0.14)
            ) * anamorphic * bloom_p

        # Initial horizontal Ember filament ignition
        if line_fade > 0.003 and line_exp > 0.002:
            hw = max(4.0, 0.44 * w * line_exp)
            fil_core = self._flare_band(self.cy, hw, 1.8)
            fil_glow = self._flare_band(self.cy, hw * 1.12, 11.0)
            buf += (
                fil_glow[..., None] * (EMBER_LIN * 0.55)
                + fil_core[..., None] * (EMBER_HOT_LIN * 1.35)
            ) * line_fade

        # Twin parting light curtains
        if curtain_vis > 0.003:
            offset_y = split_p * 0.30 * h
            hw = 0.42 * w * (1.0 - 0.25 * split_p)
            top_c = self._flare_band(self.cy - offset_y, hw, 3.2)
            bot_c = self._flare_band(self.cy + offset_y, hw, 3.2)
            buf += (top_c + bot_c)[..., None] * (EMBER_LIN * 0.55 + EMBER_HOT_LIN * 0.45) * curtain_vis

        behind, front = [], []
        if fade_motes > 0.003:
            for m in self.motes:
                sx, sy, r, a, lvl, is_front, col = m.state(u, w, h)
                if a <= 0.003:
                    continue
                (front if is_front else behind).append((sx, sy, r, a * fade_motes, lvl, is_front, col))

        for sx, sy, r, a, lvl, is_front, col in behind:
            add_sprite(buf, self.atlas, sx, sy, r, col, a, lvl, bokeh=False)

        # The Mark unveiled between the parting curtains + diagonal specular sheen
        if reveal_p > 0.002:
            ap_half = split_p * 0.30 * h + 0.02 * h
            ap_mask = smoothstep_array((ap_half - np.abs(self.yy - self.cy)) / (0.04 * h))
            vis_mask = self.glyph_sharp * ap_mask * reveal_p

            buf += (self.glyph_halation * ap_mask)[..., None] * (EMBER_LIN * 0.16) * reveal_p * pulse

            sheen = np.zeros((h, w), dtype=np.float32)
            if 0.0 <= sheen_p <= 1.0:
                pos = lerp(-1.35, 1.35, smootherstep(sheen_p))
                sheen = np.exp(-((self.diag - pos) / 0.26) ** 2) * 0.48

            light = 1.36 + 0.12 * bloom_p * pulse
            body_col = (
                ASH_LIN[None, None, :] * (light + sheen)[..., None]
                + EMBER_LIN[None, None, :] * (0.11 * self.spill)[..., None]
            )
            alpha = vis_mask[..., None] * 0.96
            buf = buf * (1.0 - alpha) + alpha * body_col

            rim_col = EMBER_LIN * 0.30 + EMBER_HOT_LIN * 0.18
            buf += (self.glyph_rim * ap_mask * (0.35 + 0.65 * self.spill))[..., None] * rim_col * reveal_p * pulse

        for sx, sy, r, a, lvl, is_front, col in front:
            add_sprite(buf, self.atlas, sx, sy, r, col, a * 1.25, lvl, bokeh=(lvl >= 2))

        return to_srgb_u8(buf)


def main() -> int:
    return run_cli(
        __doc__,
        lambda w, h, intro_s, loop_s: HorizonPulseScene(w, h, intro_s, loop_s),
        ANIM_DIR / "build",
        default_intro_s=4.2,
        default_loop_s=10.0,
    )


if __name__ == "__main__":
    raise SystemExit(main())
