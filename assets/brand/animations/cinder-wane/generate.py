#!/usr/bin/env python3
"""Cinder Wane — AshFall OS animation #3 (ember dissolution / shutdown animation).

Designed for `/system/media/shutdownanimation.zip` (`p 1 0 part0`, ending on
clean OLED black): the AshFall mark starts illuminated, fractures along an
organic ember burn-front, and breaks apart into wind-blown cinders that cool
from white-hot #FFD3A0 -> Ember #FF8A3D -> cool ash -> pure #000000.

Usage:
    python3 assets/brand/animations/cinder-wane/generate.py
    python3 assets/brand/animations/cinder-wane/generate.py --preview assets/brand/animations/cinder-wane/preview.mp4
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
    CINDER_LIN,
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


def _value_noise_2d(h: int, w: int, grid_h: int, grid_w: int, rng: np.random.Generator) -> np.ndarray:
    """Smooth bilinear upsampled 2D value noise in [0, 1] using pure numpy."""
    coarse = rng.random((grid_h + 1, grid_w + 1), dtype=np.float32)
    y = np.linspace(0.0, grid_h, h, endpoint=False, dtype=np.float32)
    x = np.linspace(0.0, grid_w, w, endpoint=False, dtype=np.float32)
    yi = np.floor(y).astype(np.int32)
    xi = np.floor(x).astype(np.int32)
    yf = smoothstep_array(y - yi)[:, None]
    xf = smoothstep_array(x - xi)[None, :]

    c00 = coarse[yi[:, None], xi[None, :]]
    c10 = coarse[yi[:, None] + 1, xi[None, :]]
    c01 = coarse[yi[:, None], xi[None, :] + 1]
    c11 = coarse[yi[:, None] + 1, xi[None, :] + 1]

    top = c00 * (1.0 - xf) + c01 * xf
    bot = c10 * (1.0 - xf) + c11 * xf
    return (top * (1.0 - yf) + bot * yf).astype(np.float32)


class CinderParticle:
    """Cinder lifted from the dissolving mark and carried off by warm wind."""

    def __init__(self, x0: float, y0: float, spawn_t: float, rng: np.random.Generator):
        self.x0 = x0
        self.y0 = y0
        self.spawn_t = spawn_t
        self.life_s = float(rng.uniform(0.75, 1.45))
        self.vx = float(rng.uniform(95.0, 250.0))
        self.vy = float(rng.uniform(-195.0, -65.0))
        self.swirl_amp = float(rng.uniform(12.0, 42.0))
        self.swirl_freq = float(rng.uniform(2.5, 5.2))
        self.swirl_p = float(rng.uniform(0.0, math.tau))
        self.radius = float(rng.uniform(1.6, 4.5))
        self.level = int(rng.integers(0, 4))
        self.bright = float(rng.uniform(0.75, 1.55))

    def state(self, t: float):
        age = (t - self.spawn_t) / self.life_s
        if age <= 0.0 or age >= 1.0:
            return None
        dt = t - self.spawn_t
        # Gentle acceleration as wind catches the detached ember
        accel = 1.0 + 0.55 * age
        x = self.x0 + self.vx * dt * accel + self.swirl_amp * math.sin(self.swirl_freq * dt + self.swirl_p) * age
        y = self.y0 + self.vy * dt * accel + 0.6 * self.swirl_amp * math.cos(self.swirl_freq * 0.8 * dt + self.swirl_p) * age

        # Cool from white-hot -> Ember -> deep Ember -> grey Cinder -> extinguished
        if age < 0.25:
            k = age / 0.25
            col = EMBER_HOT_LIN * (1.0 - k) + EMBER_LIN * k
        elif age < 0.65:
            k = (age - 0.25) / 0.40
            col = EMBER_LIN * (1.0 - k) + EMBER_DEEP_LIN * k
        else:
            k = (age - 0.65) / 0.35
            col = EMBER_DEEP_LIN * (1.0 - k) + CINDER_LIN * k

        env = smoothstep(age / 0.10) * (1.0 - smootherstep((age - 0.35) / 0.65))
        return x, y, self.radius * (1.0 - 0.35 * age), env * self.bright, self.level, col


class CinderWaneScene:
    def __init__(self, w: int, h: int, intro_s: float, loop_s: float):
        self.w, self.h = w, h
        self.intro_s = intro_s
        self.loop_s = loop_s
        self.atlas = SpriteAtlas()
        rng = np.random.default_rng(20261218)

        layers = build_glyph_layers(w, h)
        self.glyph_sharp = layers["sharp"]
        self.glyph_rim = layers["rim"]
        self.glyph_halation = layers["halation"]
        self.glyph_px = int(layers["glyph_px"])
        self.bbox = layers["bbox"]

        self.bloom_xy = (w / 2.0, h / 2.0 + 44.0 / 512.0 * self.glyph_px)
        self._build_fields(rng)

    def _build_fields(self, rng: np.random.Generator) -> None:
        yy, xx = np.mgrid[0 : self.h, 0 : self.w].astype(np.float32)
        cx, cy = self.bloom_xy
        d = np.sqrt((xx - cx) ** 2 + (yy - cy) ** 2)
        win = 1.0 - smoothstep_array((d - 0.18 * self.h) / (0.38 * self.h))
        self.bloom_wide = (np.exp(-np.power(d / (0.165 * self.h), 2.2)) * win).astype(np.float32)
        self.bloom_core = (np.exp(-np.power(d / (0.095 * self.h), 2.1)) * win).astype(np.float32)
        self.spill = np.exp(-((d / (0.20 * self.h)) ** 2)).astype(np.float32)

        # Multi-octave burn noise + bottom-left -> top-right wind gradient across the mark
        y0, y1, x0, x1 = self.bbox
        bh, bw = y1 - y0, x1 - x0
        n1 = _value_noise_2d(bh, bw, 7, 7, rng)
        n2 = _value_noise_2d(bh, bw, 18, 18, rng)
        n3 = _value_noise_2d(bh, bw, 42, 42, rng)
        noise = 0.55 * n1 + 0.30 * n2 + 0.15 * n3

        gy = np.linspace(1.0, 0.0, bh, dtype=np.float32)[:, None]
        gx = np.linspace(0.0, 1.0, bw, dtype=np.float32)[None, :]
        wind_grad = 0.55 * gx + 0.45 * (1.0 - gy)
        local_burn = np.clip(0.58 * wind_grad + 0.42 * noise, 0.02, 0.98)

        self.burn_field = np.ones((self.h, self.w), dtype=np.float32)
        self.burn_field[y0:y1, x0:x1] = local_burn

        # Sample cinder spawn positions directly from actual glyph ink pixels
        ink_y, ink_x = np.where(self.glyph_sharp[y0:y1, x0:x1] > 0.5)
        pick = rng.choice(len(ink_y), size=min(260, len(ink_y)), replace=False)
        self.cinders: list[CinderParticle] = []
        burn_start = 0.35
        burn_dur = 2.35
        for idx in pick:
            py = int(y0 + ink_y[idx])
            px = int(x0 + ink_x[idx])
            b_val = float(self.burn_field[py, px])
            spawn_t = burn_start + b_val * burn_dur
            self.cinders.append(CinderParticle(float(px), float(py), spawn_t, rng))

    def frame(self, part: str, index: int, total: int) -> np.ndarray:
        w, h = self.w, self.h
        buf = np.zeros((h, w, 3), dtype=np.float32)
        if part != "part0":
            return to_srgb_u8(buf)

        t = index / FPS
        # Burn progress sweeps from -0.05 -> 1.12 over t in [0.35, 2.70]
        burn_p = lerp(-0.08, 1.14, smootherstep((t - 0.35) / 2.35))
        bloom_fade = 1.0 - smootherstep((t - 0.40) / 2.60)

        if bloom_fade > 0.002:
            buf += (
                self.bloom_wide[..., None] * (EMBER_DEEP_LIN * 0.10 + EMBER_LIN * 0.09)
                + self.bloom_core[..., None] * (EMBER_LIN * 0.21 + EMBER_HOT_LIN * 0.03)
            ) * bloom_fade

        # Dissolving mark: unburned Ash + incandescent Ember burn-front
        diff = self.burn_field - burn_p
        remain = smoothstep_array(diff / 0.055)
        edge_heat = np.exp(-((diff - 0.025) / 0.042) ** 2) * (self.glyph_sharp > 0.05)

        if np.any(remain > 0.005):
            # Gradually warm and dim the remaining Ash as it burns away
            cool_dim = lerp(1.38, 0.85, smoothstep((t - 0.40) / 2.20))
            body_col = ASH_LIN[None, None, :] * cool_dim + EMBER_LIN[None, None, :] * (0.12 * self.spill)[..., None]
            alpha = (self.glyph_sharp * remain)[..., None] * 0.96
            buf = buf * (1.0 - alpha) + alpha * body_col
            buf += (self.glyph_halation * remain)[..., None] * (EMBER_LIN * 0.15) * bloom_fade

        # Glowing incandescent burn front right along the eroding boundary
        if np.any(edge_heat > 0.005):
            glow_mask = self.glyph_sharp * edge_heat
            buf += glow_mask[..., None] * (EMBER_LIN * 1.15 + EMBER_HOT_LIN * 0.75)

        # Wind-blown cooling cinders
        for c in self.cinders:
            st = c.state(t)
            if st is None:
                continue
            cx, cy, r, a, lvl, col = st
            add_sprite(buf, self.atlas, cx, cy, r, col, a, lvl, bokeh=(lvl >= 3))

        return to_srgb_u8(buf)


def main() -> int:
    return run_cli(
        __doc__,
        lambda w, h, intro_s, loop_s: CinderWaneScene(w, h, intro_s, loop_s),
        ANIM_DIR / "build",
        default_intro_s=4.0,
        default_loop_s=0.0,
        loop_count=1,
    )


if __name__ == "__main__":
    raise SystemExit(main())
