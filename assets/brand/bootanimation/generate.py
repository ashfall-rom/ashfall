#!/usr/bin/env python3
"""Generate the AshFall boot animation.

Renders a 3D ash-and-ember scene in linear RGB using numpy:
  * Pure OLED black outer frame rising into a moody, localized Ember (#FF8A3D)
    backlight with subtle periodic thermal convection;
  * The AshFall mark from `assets/brand/ashfall-mark.svg`, emerging via
    warm silhouette halation, soft inner rim-light, and optical rack-focus
    from drifting haze into crisp Ash (#EDE9E4);
  * Three particle classes (two-tone glowing embers with creamy optical bokeh,
    tumbling ash flakes dynamically lit by the central bloom, and fine
    atmospheric dust) with single-pass 3D perspective, depth occlusion in front
    of and behind the mark, periodic curl sway, and tapered falling streaks.

Output is an Android `bootanimation.zip` (stored entries):

    desc.txt
    part0/0000.png ...      intro, played once   (p 1 0 part0)
    part1/0000.png ...      ambient, loops       (p 0 0 part1)

Seamless continuity:
  * Horizontal sway, flake tumble, ember shimmer, and bloom convection all use
    integer harmonics of the loop clock `u`, while `u_slow` in `part0` ends at
    the exact phase and derivative (`1 / loop_s`) where `part1` begins.
  * Particle vertical wrap occurs only when a mote's own lifecycle envelope is
    zero, preventing mid-screen pops or horizontal teleports.

Size: the RP5 panel is 1080x1920 native portrait, but SurfaceFlinger reports
1920x1080 logical (docs/rp5/display.md), so the scene is authored landscape.
`--size 1080x1920` is the fallback if a device build comes up sideways.

Usage:
    python3 assets/brand/bootanimation/generate.py
    python3 assets/brand/bootanimation/generate.py --preview preview.mp4
    python3 assets/brand/bootanimation/generate.py --loop-seconds 12 --size 1920x1080

Requires: numpy, Pillow, rsvg-convert. ffmpeg only for --preview.
Frames and the zip land in `assets/brand/bootanimation/build/` (gitignored).
"""

from __future__ import annotations

import argparse
import concurrent.futures
import math
import os
import shutil
import subprocess
import tempfile
import zipfile
from pathlib import Path

import numpy as np
from PIL import Image, features

HERE = Path(__file__).resolve().parent
REPO = HERE.parent.parent.parent
MARK_SVG = REPO / "assets" / "brand" / "ashfall-mark.svg"

FPS = 30
INTRO_S = 4.5
LOOP_S = 12.0

# Scene depth geometry (pixels at the mark's plane)
Z_GLYPH = 1200.0
Z_NEAR = 540.0
Z_FAR = 2700.0
Z_FOCUS = 1320.0

# Intro vertical speed profile (as a multiple of ambient drift rate).
# Ends at exactly 1.0 so the hand-off into part1 has zero speed step.
SPEED_START = 0.70
SPEED_PEAK = 32.0
T_RAMP_UP = (0.32, 0.78)
T_HOLD = (0.78, 1.75)
T_RAMP_DOWN = (1.75, 2.75)

# Reveal beats anchored to the slowdown so bloom and mark emerge together
BLOOM_IN = (1.65, 3.30)
RIM_IN = (1.75, 3.05)
FOCUS_IN = (2.05, 3.90)
GLYPH_H = 0.40
EXPOSURE = 1.25


def srgb_to_linear(rgb: tuple[int, int, int]) -> np.ndarray:
    c = np.asarray(rgb, dtype=np.float32) / 255.0
    return np.power(c, 2.2, dtype=np.float32)


# Brand palette in linear light
ASH_LIN = srgb_to_linear((237, 233, 228))        # #EDE9E4
EMBER_LIN = srgb_to_linear((255, 138, 61))       # #FF8A3D
EMBER_HOT_LIN = srgb_to_linear((255, 211, 160))  # #FFD3A0
EMBER_DEEP_LIN = srgb_to_linear((205, 72, 18))
DUST_LIN = srgb_to_linear((176, 180, 186))


# --------------------------------------------------------------------------- math


def smoothstep(x: float) -> float:
    x = 0.0 if x < 0.0 else 1.0 if x > 1.0 else x
    return x * x * (3.0 - 2.0 * x)


def smootherstep(x: float) -> float:
    x = 0.0 if x < 0.0 else 1.0 if x > 1.0 else x
    return x * x * x * (x * (x * 6.0 - 15.0) + 10.0)


def smoothstep_array(x: np.ndarray) -> np.ndarray:
    x = np.clip(x, 0.0, 1.0)
    return x * x * (3.0 - 2.0 * x)


def lerp(a: float, b: float, t: float) -> float:
    return a + (b - a) * t


def gaussian_blur_2d(img: np.ndarray, sigma: float) -> np.ndarray:
    """Fast pure-numpy separable Gaussian blur."""
    if sigma <= 0.1:
        return img.copy()
    radius = max(1, int(math.ceil(sigma * 3.0)))
    x = np.arange(-radius, radius + 1, dtype=np.float32)
    k = np.exp(-0.5 * (x / sigma) ** 2)
    k /= k.sum()

    pad_y = np.pad(img, ((radius, radius), (0, 0)), mode="constant")
    tmp = np.apply_along_axis(lambda m: np.convolve(m, k, mode="valid"), 0, pad_y)
    pad_x = np.pad(tmp, ((0, 0), (radius, radius)), mode="constant")
    out = np.apply_along_axis(lambda m: np.convolve(m, k, mode="valid"), 1, pad_x)
    return out.astype(np.float32)


def soft_filmic(x: np.ndarray) -> np.ndarray:
    """Shadow-preserving filmic roll-off in linear RGB (zero dark crush)."""
    return np.clip(x / (1.0 + 0.55 * x), 0.0, 1.0)


# --------------------------------------------------------------------------- sprites


class SpriteAtlas:
    """Cached soft discs, velvety bokeh, tumbling ash flakes, and tapered streaks."""

    SHARP = (5.2, 3.5, 2.35, 1.5, 0.98, 0.62)
    HALO = (2.5, 1.95, 1.5, 1.18, 0.90, 0.68)
    STRETCH = (1.0, 1.4, 2.0, 2.8, 4.0, 5.8, 8.2, 11.5, 16.0, 22.0)
    ANGLES = 12

    def __init__(self) -> None:
        self.cache: dict[tuple[int, int, int, int, int, int], np.ndarray] = {}

    def get(
        self,
        radius: float,
        level: int,
        stretch: int = 0,
        bokeh: bool = False,
        aspect_idx: int = 0,
        angle_idx: int = 0,
    ) -> np.ndarray:
        r = max(1, int(round(radius)))
        level = max(0, min(len(self.SHARP) - 1, level))
        stretch = max(0, min(len(self.STRETCH) - 1, stretch))
        bokeh_i = 1 if (bokeh and stretch == 0 and level >= 2 and r >= 4) else 0
        if stretch > 0:
            aspect_idx = 0
            angle_idx = 0
        else:
            angle_idx = angle_idx % self.ANGLES if aspect_idx > 0 else 0

        key = (r, level, stretch, bokeh_i, aspect_idx, angle_idx)
        hit = self.cache.get(key)
        if hit is not None:
            return hit

        if stretch > 0:
            # Asymmetric falling streak: bright leading bottom head, smooth trailing tail upward
            ry = r * self.STRETCH[stretch]
            half_x = int(math.ceil(r * 3.1))
            half_y = int(math.ceil(ry * 3.3))
            yy, xx = np.mgrid[-half_y : half_y + 1, -half_x : half_x + 1].astype(np.float32)
            yy_s = yy + 0.30 * ry
            scale_y = np.where(yy_s >= 0.0, max(1.2, r * 1.15), ry)
            rr = np.sqrt((xx / float(r)) ** 2 + (yy_s / scale_y) ** 2)
            a = np.exp(-(rr * rr) * self.SHARP[level]) + 0.30 * np.exp(-rr * self.HALO[level])
            tail_t = np.clip(-yy_s / (ry * 2.8), 0.0, 1.0)
            a *= 1.0 - 0.50 * tail_t
            edge = np.clip(np.sqrt((xx / (half_x + 0.5)) ** 2 + (yy / (half_y + 0.5)) ** 2), 0.0, 1.0)
            a *= 0.5 * (1.0 + np.cos(np.pi * edge))
        else:
            aspect = 1.0 + 0.42 * aspect_idx
            half = int(math.ceil(r * max(1.0, aspect * 0.85) * (2.6 if bokeh_i else 3.2)))
            yy, xx = np.mgrid[-half : half + 1, -half : half + 1].astype(np.float32)
            if aspect_idx > 0:
                th = math.pi * (angle_idx / self.ANGLES)
                ct, st = math.cos(th), math.sin(th)
                ux = ct * xx + st * yy
                uy = -st * xx + ct * yy
                rr = np.sqrt((ux / (r * aspect)) ** 2 + (uy / (r / math.sqrt(aspect))) ** 2)
            else:
                rr = np.sqrt(xx * xx + yy * yy) / float(r)

            if bokeh_i:
                # Velvety optical lens bokeh: smooth flat-topped disc + soft atmospheric bloom
                disc = np.exp(-np.power(rr / 1.12, 2.6))
                halo = np.exp(-(rr * rr) * 0.58)
                a = 0.72 * disc + 0.28 * halo
                edge = np.clip(rr / 2.55, 0.0, 1.0)
                a *= 0.5 * (1.0 + np.cos(np.pi * edge))
            else:
                a = np.exp(-(rr * rr) * self.SHARP[level]) + 0.28 * np.exp(-rr * self.HALO[level])
                edge = np.clip(rr / 3.15, 0.0, 1.0)
                a *= 0.5 * (1.0 + np.cos(np.pi * edge))

        a = np.clip(a, 0.0, 1.0).astype(np.float32)
        self.cache[key] = a
        return a


ATLAS = SpriteAtlas()


def add_sprite(
    buf: np.ndarray,
    sx: float,
    sy: float,
    radius: float,
    color: np.ndarray,
    intensity: float,
    level: int,
    stretch: int = 0,
    bokeh: bool = False,
    aspect_idx: int = 0,
    angle_idx: int = 0,
) -> None:
    if intensity <= 0.002:
        return
    sp = ATLAS.get(radius, level, stretch, bokeh=bokeh, aspect_idx=aspect_idx, angle_idx=angle_idx)
    h, w = sp.shape
    x0 = int(round(sx)) - w // 2
    y0 = int(round(sy)) - h // 2
    if x0 >= buf.shape[1] or y0 >= buf.shape[0] or x0 + w <= 0 or y0 + h <= 0:
        return

    cy0 = max(0, -y0)
    cx0 = max(0, -x0)
    cy1 = min(h, buf.shape[0] - y0)
    cx1 = min(w, buf.shape[1] - x0)
    buf[y0 + cy0 : y0 + cy1, x0 + cx0 : x0 + cx1] += (
        sp[cy0:cy1, cx0:cx1, None] * (color * intensity)
    )


# --------------------------------------------------------------------------- scene


class Mote:
    """One ash flake or ember with 3D depth, periodic sway, tumble, and shimmer."""

    def __init__(self, rng: np.random.Generator, cycles: int, span: float, near_bias: bool = False):
        self.cycles = cycles
        self.phase = float(rng.uniform(0.0, 1.0))

        if near_bias:
            self.z = float(np.exp(rng.uniform(np.log(Z_NEAR * 0.88), np.log(Z_GLYPH * 0.92))))
            # Keep foreground bokeh motes well inside the stage so they cross the mark
            self.x0 = float(rng.uniform(-0.42, 0.42))
        else:
            self.z = float(np.exp(rng.uniform(np.log(Z_GLYPH * 1.03), np.log(Z_FAR))))
            self.x0 = float(rng.uniform(-0.78, 0.78))

        roll = rng.random()
        if roll < 0.44 or near_bias and rng.random() < 0.72:
            self.kind = "ember"
            self.radius = float(rng.uniform(3.2, 6.8) if near_bias else rng.uniform(1.6, 4.8))
            self.aspect_idx = 0
            c_roll = rng.random()
            self.color = EMBER_HOT_LIN if c_roll < 0.25 else (EMBER_DEEP_LIN if c_roll < 0.44 else EMBER_LIN)
            self.bright = float(rng.uniform(0.45, 0.95) if near_bias else rng.uniform(0.55, 1.45))
        elif roll < 0.85:
            self.kind = "flake"
            self.radius = float(rng.uniform(2.0, 4.6))
            self.aspect_idx = int(rng.integers(2, 4))
            self.color = ASH_LIN if rng.random() < 0.58 else DUST_LIN
            self.bright = float(rng.uniform(0.42, 0.95))
        else:
            self.kind = "dust"
            self.radius = float(rng.uniform(1.0, 2.2))
            self.aspect_idx = 0
            self.color = DUST_LIN if rng.random() < 0.65 else EMBER_LIN
            self.bright = float(rng.uniform(0.26, 0.62))

        self.span = span
        self.sway1 = float(rng.uniform(8.0, 32.0))
        self.sway_k1 = int(rng.integers(1, 3))
        self.sway_p1 = float(rng.uniform(0.0, 1.0))
        self.sway2 = float(rng.uniform(3.0, 12.0))
        self.sway_k2 = int(rng.integers(2, 5))
        self.sway_p2 = float(rng.uniform(0.0, 1.0))

        self.tumble_k = int(rng.choice([-2, -1, 1, 2]))
        self.tumble_p = float(rng.uniform(0.0, 1.0))
        self.shimmer_k = int(rng.integers(2, 6))
        self.shimmer_p = float(rng.uniform(0.0, 1.0))
        self.shimmer_amp = float(rng.uniform(0.14, 0.34)) if self.kind == "ember" else 0.08

    def defocus(self) -> int:
        d = abs(1.0 / self.z - 1.0 / Z_FOCUS) * 4400.0
        return int(min(5, max(0, round(d))))

    def state(
        self,
        u: float,
        u_slow: float,
        w: int,
        h: int,
        du_frame: float,
        bloom_xy: tuple[float, float],
        bloom_level: float,
    ):
        life = (u * self.cycles + self.phase) % 1.0
        env = smoothstep(life / 0.13) * smoothstep((1.0 - life) / 0.13)

        y = (life - 0.5) * self.span
        y_norm = y / max(1.0, h)

        x = (
            self.x0 * w
            + self.sway1 * math.sin(math.tau * (self.sway_k1 * u_slow + self.sway_p1 + 0.18 * y_norm))
            + self.sway2 * math.cos(math.tau * (self.sway_k2 * u_slow + self.sway_p2 - 0.25 * y_norm))
        )

        scale = Z_GLYPH / self.z
        sx = w / 2.0 + x * scale
        sy = h / 2.0 + y * scale
        radius = self.radius * scale

        depth = (self.z - Z_NEAR) / (Z_FAR - Z_NEAR)
        haze = lerp(1.0, 0.36, depth)

        streak = min(abs(self.span * self.cycles * du_frame) * scale, 0.16 * h)
        stretch = int(round(streak / (2.1 * max(0.6, radius))))
        stretch = max(0, min(len(SpriteAtlas.STRETCH) - 1, stretch))
        # Preserve streak visibility in linear light during high-speed burst
        energy = 1.0 / (1.0 + 0.45 * (SpriteAtlas.STRETCH[stretch] - 1.0))

        base_lvl = self.defocus()
        level = max(base_lvl, min(4, stretch // 2 + 1)) if stretch else base_lvl

        shimmer = (1.0 - self.shimmer_amp) + self.shimmer_amp * (
            0.5 + 0.5 * math.sin(math.tau * (self.shimmer_k * u_slow + self.shimmer_p))
        )

        col = self.color
        if self.kind == "flake" and bloom_level > 0.05:
            bx, by = bloom_xy
            dist2 = ((sx - bx) ** 2 + (sy - by) ** 2) / ((0.26 * h) ** 2)
            warmth = 0.58 * min(1.0, bloom_level) * math.exp(-dist2)
            if warmth > 0.01:
                col = col * (1.0 - warmth) + EMBER_HOT_LIN * warmth

        angle_idx = int(round(((self.tumble_k * u_slow + self.tumble_p) % 1.0) * SpriteAtlas.ANGLES))
        bokeh = self.kind == "ember"
        alpha = env * self.bright * haze * energy * shimmer
        return sx, sy, radius, alpha, level, stretch, bokeh, self.aspect_idx, angle_idx, col


def build_motes(rng: np.random.Generator, count: int, span: float) -> list[Mote]:
    motes = []
    near_target = int(round(count * 0.22))
    for i in range(count):
        cycles = 1 if rng.random() < 0.72 else 2
        motes.append(Mote(rng, cycles, span, near_bias=(i < near_target)))
    return motes


class Scene:
    def __init__(self, w: int, h: int, loop_s: float, mote_count: int):
        self.w, self.h = w, h
        self.loop_s = loop_s
        rng = np.random.default_rng(20261215)

        self.glyph_px = int(h * GLYPH_H / 0.578)
        self.bloom_xy = (w / 2.0, h / 2.0 + 44.0 / 512.0 * self.glyph_px)

        self._build_glyph_layers()
        self._build_atmosphere_fields()

        self.motes = build_motes(rng, mote_count, span=h * 1.55)
        self.flicker_keys = rng.uniform(0.76, 1.0, size=14)

        self.intro_n = int(round(INTRO_S * FPS))
        self.u_samples = self._intro_curve()
        self.offset_u = float(self.u_samples[-1]) % 1.0

    def _build_glyph_layers(self) -> None:
        tmp = Path(tempfile.mkdtemp(prefix="ashfall-glyph-"))
        try:
            svg = MARK_SVG.read_text().replace("currentColor", "#FFFFFF")
            src = tmp / "mark.svg"
            dst = tmp / "mark.png"
            src.write_text(svg)
            subprocess.run(
                ["rsvg-convert", "-w", str(self.glyph_px), "-h", str(self.glyph_px), str(src), "-o", str(dst)],
                check=True,
            )
            img = Image.open(dst).convert("RGBA")
        finally:
            shutil.rmtree(tmp, ignore_errors=True)

        mask = np.zeros((self.h, self.w), dtype=np.float32)
        y0 = int(self.h / 2 - img.height / 2)
        x0 = int(self.w / 2 - img.width / 2)
        mask[y0 : y0 + img.height, x0 : x0 + img.width] = (
            np.asarray(img.getchannel("A"), dtype=np.float32) / 255.0
        )

        pad = max(36, int(0.08 * self.h))
        by0, by1 = max(0, y0 - pad), min(self.h, y0 + img.height + pad)
        bx0, bx1 = max(0, x0 - pad), min(self.w, x0 + img.width + pad)
        crop = mask[by0:by1, bx0:bx1]

        med_c = gaussian_blur_2d(crop, sigma=0.0085 * self.h)
        wide_c = gaussian_blur_2d(crop, sigma=0.022 * self.h)
        tight_c = gaussian_blur_2d(crop, sigma=max(2.5, 0.0045 * self.h))
        halo_c = gaussian_blur_2d(crop, sigma=0.017 * self.h)

        self.glyph_sharp = mask
        self.glyph_med = np.zeros_like(mask)
        self.glyph_wide = np.zeros_like(mask)
        self.glyph_med[by0:by1, bx0:bx1] = med_c
        self.glyph_wide[by0:by1, bx0:bx1] = wide_c

        # Soft inner bevel rim + gentle outer ember halation
        rim_c = crop * np.clip(1.0 - tight_c, 0.0, 1.0) * 1.9
        halation_c = np.clip(halo_c - crop * 0.90, 0.0, 1.0)

        self.glyph_rim = np.zeros_like(mask)
        self.glyph_halation = np.zeros_like(mask)
        self.glyph_rim[by0:by1, bx0:bx1] = rim_c
        self.glyph_halation[by0:by1, bx0:bx1] = halation_c

    def _build_atmosphere_fields(self) -> None:
        yy, xx = np.mgrid[0 : self.h, 0 : self.w].astype(np.float32)
        cx, cy = self.bloom_xy
        d = np.sqrt((xx - cx) ** 2 + (yy - cy) ** 2)

        # Localized moody Ember bloom behind the A; decays smoothly to 0 in sRGB
        # well before the outer window ends so there is never a visible halo edge.
        win = 1.0 - smoothstep_array((d - 0.18 * self.h) / (0.40 * self.h))
        self.bloom_wide = (np.exp(-np.power(d / (0.165 * self.h), 2.3)) * win).astype(np.float32)
        self.bloom_core = (np.exp(-np.power(d / (0.10 * self.h), 2.2)) * win).astype(np.float32)
        self.spill = np.exp(-((d / (0.20 * self.h)) ** 2)).astype(np.float32)

        self.conv_y = (yy / self.h) * 1.6
        self.conv_x = (xx / self.w) * 1.8

    def _intro_curve(self) -> np.ndarray:
        n = self.intro_n * 8
        t = np.linspace(0.0, INTRO_S, n + 1)

        def ramp(a: float, b: float, t0: float, t1: float) -> np.ndarray:
            return a + (b - a) * smoothstep_array((t - t0) / (t1 - t0))

        speed = np.where(
            t < T_RAMP_UP[0],
            SPEED_START,
            np.where(
                t < T_RAMP_UP[1],
                ramp(SPEED_START, SPEED_PEAK, *T_RAMP_UP),
                np.where(
                    t < T_HOLD[1],
                    SPEED_PEAK,
                    np.where(t < T_RAMP_DOWN[1], ramp(SPEED_PEAK, 1.0, *T_RAMP_DOWN), 1.0),
                ),
            ),
        )
        du = 0.5 * (speed[1:] + speed[:-1]) * np.diff(t) / self.loop_s
        return np.concatenate([[0.0], np.cumsum(du)])

    def intro_u(self, t: float) -> tuple[float, float]:
        pos = np.clip(t / INTRO_S, 0.0, 1.0) * (len(self.u_samples) - 1)
        u = float(np.interp(pos, np.arange(len(self.u_samples)), self.u_samples))
        nxt = float(
            np.interp(min(pos + 8.0, len(self.u_samples) - 1), np.arange(len(self.u_samples)), self.u_samples)
        )
        return u, nxt - u

    def flicker(self, u: float) -> float:
        n = len(self.flicker_keys)
        t = (u % 1.0) * n
        i = int(math.floor(t))
        f = smoothstep(t - i)
        slow = lerp(self.flicker_keys[i % n], self.flicker_keys[(i + 1) % n], f)
        i2 = int(math.floor(t * 2.0)) % n
        f2 = smoothstep(t * 2.0 - math.floor(t * 2.0))
        fast = lerp(self.flicker_keys[i2], self.flicker_keys[(i2 + 1) % n], f2)
        return 0.72 * slow + 0.28 * fast

    def render(self, part: str, t: float, u: float, u_slow: float, du_frame: float) -> np.ndarray:
        w, h = self.w, self.h
        buf = np.zeros((h, w, 3), dtype=np.float32)

        if part == "intro":
            fade_in = smoothstep(t / 0.42)
            bloom_p = smootherstep((t - BLOOM_IN[0]) / (BLOOM_IN[1] - BLOOM_IN[0]))
            rim_p = smootherstep((t - RIM_IN[0]) / (RIM_IN[1] - RIM_IN[0]))
            focus_p = smootherstep((t - FOCUS_IN[0]) / (FOCUS_IN[1] - FOCUS_IN[0]))
            flick_target = self.flicker(self.offset_u)
            flick = lerp(0.92, flick_target, bloom_p)
            bloom_lvl = bloom_p * (0.95 + 0.20 * (flick - 0.85) / 0.15)
        else:
            fade_in = 1.0
            rim_p = 1.0
            focus_p = 1.0
            flick = self.flicker(u)
            bloom_lvl = 0.95 + 0.20 * (flick - 0.85) / 0.15

        # Moody Ember backlight + gentle periodic thermal convection
        if bloom_lvl > 0.002:
            conv = 0.90 + 0.10 * np.sin(
                math.tau * (self.conv_y + u_slow * 2.0) + 0.45 * np.sin(math.tau * (self.conv_x - u_slow))
            )
            glow = (
                self.bloom_wide[..., None] * (EMBER_DEEP_LIN * 0.11 + EMBER_LIN * 0.10) * conv[..., None]
                + self.bloom_core[..., None] * (EMBER_LIN * 0.22 + EMBER_HOT_LIN * 0.03)
            ) * bloom_lvl
            buf += glow

        behind, front = [], []
        for m in self.motes:
            item = m.state(u, u_slow, w, h, du_frame, self.bloom_xy, bloom_lvl)
            if item[3] <= 0.0025:
                continue
            (front if m.z < Z_GLYPH else behind).append(item)

        for sx, sy, r, a, lvl, stretch, bokeh, asp, ang, col in behind:
            add_sprite(buf, sx, sy, r, col, a * fade_in, lvl, stretch, bokeh=bokeh, aspect_idx=asp, angle_idx=ang)

        # The Mark: soft atmospheric silhouette ignites in the glow, then racks smoothly into crisp Ash
        if rim_p > 0.002 or focus_p > 0.002:
            w_wide = max(0.0, 1.0 - focus_p * 1.65) * rim_p
            w_med = math.sin(math.pi * min(1.0, focus_p * 1.1)) * 0.45
            w_sharp = smoothstep((focus_p - 0.15) / 0.85)

            soft_veil = self.glyph_wide * w_wide + self.glyph_med * w_med
            buf += soft_veil[..., None] * (EMBER_LIN * 0.18 + ASH_LIN * 0.14) * (0.7 + 0.3 * flick)

            wrap_strength = max(rim_p * 0.45, focus_p) * (0.78 + 0.22 * flick)
            buf += self.glyph_halation[..., None] * (EMBER_LIN * 0.16) * wrap_strength

            if w_sharp > 0.002:
                # Calibrated brightness so peak ASH lands cleanly at #EDE9E4 through soft_filmic
                light = 1.38 + 0.14 * min(1.0, bloom_lvl) * flick
                body_col = ASH_LIN[None, None, :] * light + EMBER_LIN[None, None, :] * (0.12 * self.spill)[..., None]
                alpha_sharp = self.glyph_sharp[..., None] * (w_sharp * 0.96)
                buf = buf * (1.0 - alpha_sharp) + alpha_sharp * body_col

            # Inner beveled rim catchlight ramps smoothly with focus so it never looks like a wireframe
            rim_vis = (focus_p ** 0.85) * (0.78 + 0.22 * flick)
            if rim_vis > 0.005:
                rim_col = EMBER_LIN * 0.28 + EMBER_HOT_LIN * 0.14
                rim_mask = self.glyph_rim * (0.35 + 0.65 * self.spill)
                buf += rim_mask[..., None] * rim_col * rim_vis

        for sx, sy, r, a, lvl, stretch, bokeh, asp, ang, col in front:
            boost = 1.0 + 0.55 * (lvl / 5.0)
            add_sprite(buf, sx, sy, r, col, a * fade_in * boost, lvl, stretch, bokeh=bokeh, aspect_idx=asp, angle_idx=ang)

        return buf

    def frame(self, part: str, index: int, total: int, motion_blur: int = 1) -> np.ndarray:
        acc = np.zeros((self.h, self.w, 3), dtype=np.float32)
        for s in range(motion_blur):
            sub = s / motion_blur
            if part == "intro":
                t = (index + sub) / FPS
                u, du_frame = self.intro_u(t)
                u_slow = (self.offset_u - (INTRO_S - t) / self.loop_s) % 1.0
                acc += self.render("intro", t, u, u_slow, du_frame)
            else:
                u = (self.offset_u + (index + sub) / total) % 1.0
                du_frame = 1.0 / (self.loop_s * FPS)
                acc += self.render("loop", 0.0, u, u, du_frame)
        acc /= motion_blur

        mapped = soft_filmic(acc * EXPOSURE)
        srgb = np.power(mapped, 1.0 / 2.2, dtype=np.float32)
        return (np.clip(srgb, 0.0, 1.0) * 255.0 + 0.5).astype(np.uint8)


# --------------------------------------------------------------------------- output


_WORKER_SCENE: Scene | None = None
_WORKER_BLUR: int = 1
_WORKER_COLORS: int = 256
_WORKER_OUT_DIR: Path | None = None
_WORKER_PART: str = "intro"
_WORKER_COUNT: int = 1


def _init_worker(
    scene: Scene, blur: int, colors: int, out_dir: Path, part: str, count: int
) -> None:
    global _WORKER_SCENE, _WORKER_BLUR, _WORKER_COLORS, _WORKER_OUT_DIR, _WORKER_PART, _WORKER_COUNT
    _WORKER_SCENE = scene
    _WORKER_BLUR = blur
    _WORKER_COLORS = colors
    _WORKER_OUT_DIR = out_dir
    _WORKER_PART = part
    _WORKER_COUNT = count


_HAS_LIBIMAGEQUANT = features.check("libimagequant")


def _render_one(i: int) -> int:
    assert _WORKER_SCENE is not None and _WORKER_OUT_DIR is not None
    arr = _WORKER_SCENE.frame(_WORKER_PART, i, _WORKER_COUNT, _WORKER_BLUR)
    img = Image.fromarray(arr)
    if _WORKER_COLORS:
        if _HAS_LIBIMAGEQUANT:
            img = img.quantize(
                colors=_WORKER_COLORS,
                method=Image.Quantize.LIBIMAGEQUANT,
                dither=Image.Dither.FLOYDSTEINBERG,
            )
        else:
            pal = img.quantize(
                colors=_WORKER_COLORS,
                method=Image.Quantize.FASTOCTREE,
                dither=Image.Dither.NONE,
            )
            img = img.quantize(
                colors=_WORKER_COLORS,
                palette=pal,
                dither=Image.Dither.FLOYDSTEINBERG,
            )
    img.save(_WORKER_OUT_DIR / f"{i:04d}.png", optimize=True)
    return i


def write_frames(
    out: Path,
    scene: Scene,
    folder: str,
    part: str,
    count: int,
    blur: int,
    colors: int = 256,
    jobs: int = 1,
) -> None:
    d = out / folder
    d.mkdir(parents=True, exist_ok=True)
    if jobs <= 1:
        _init_worker(scene, blur, colors, d, part, count)
        for i in range(count):
            _render_one(i)
            if i % 30 == 0 or i == count - 1:
                print(f"  {folder} {i + 1}/{count}", flush=True)
        return

    with concurrent.futures.ProcessPoolExecutor(
        max_workers=jobs,
        initializer=_init_worker,
        initargs=(scene, blur, colors, d, part, count),
    ) as pool:
        done = 0
        for _ in pool.map(_render_one, range(count), chunksize=4):
            done += 1
            if done % 30 == 0 or done == count:
                print(f"  {folder} {done}/{count}", flush=True)


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--size", default="1920x1080", help="frame size, WxH (default 1920x1080)")
    ap.add_argument("--out", default=str(HERE / "build"))
    ap.add_argument("--loop-seconds", type=float, default=LOOP_S, help="ambient loop length (default 12)")
    ap.add_argument("--motes", type=int, default=180, help="mote count (default 180)")
    ap.add_argument("--colors", type=int, default=256, help="palette size, 0 to keep RGB (default 256)")
    ap.add_argument("--motion-blur", type=int, default=1, help="extra subframes per frame (default 1)")
    ap.add_argument("--jobs", type=int, default=min(4, os.cpu_count() or 1), help="parallel worker processes")
    ap.add_argument("--preview", default=None, help="also write an mp4 preview here")
    ap.add_argument("--preview-loops", type=float, default=1.5, help="loops to include in the preview (default 1.5)")
    ap.add_argument("--preview-width", type=int, default=1280)
    args = ap.parse_args()

    w, h = (int(v) for v in args.size.lower().split("x"))
    out = Path(args.out)
    if out.exists():
        shutil.rmtree(out)
    out.mkdir(parents=True)

    scene = Scene(w, h, args.loop_seconds, args.motes)
    intro_n = int(round(INTRO_S * FPS))
    loop_n = int(round(args.loop_seconds * FPS))

    write_frames(out, scene, "part0", "intro", intro_n, args.motion_blur, args.colors, args.jobs)
    write_frames(out, scene, "part1", "loop", loop_n, args.motion_blur, args.colors, args.jobs)

    (out / "desc.txt").write_text(f"{w} {h} {FPS}\np 1 0 part0\np 0 0 part1\n")

    zip_path = out / "bootanimation.zip"
    with zipfile.ZipFile(zip_path, "w", zipfile.ZIP_STORED) as z:
        z.write(out / "desc.txt", "desc.txt")
        for part in ("part0", "part1"):
            for png in sorted((out / part).glob("*.png")):
                z.write(png, f"{part}/{png.name}")
    print(f"{zip_path}  ({zip_path.stat().st_size / 1e6:.1f} MB, {intro_n}+{loop_n} frames)")

    if args.preview:
        seq = out / "seq"
        seq.mkdir()
        total = intro_n + int(round(loop_n * args.preview_loops))
        for i in range(total):
            if i < intro_n:
                src = out / "part0" / f"{i:04d}.png"
            else:
                src = out / "part1" / f"{(i - intro_n) % loop_n:04d}.png"
            (seq / f"{i:04d}.png").write_bytes(src.read_bytes())
        subprocess.run(
            ["ffmpeg", "-y", "-loglevel", "error", "-framerate", str(FPS),
             "-i", str(seq / "%04d.png"), "-pix_fmt", "yuv420p",
             "-vf", f"scale={args.preview_width}:-2", "-movflags", "+faststart",
             args.preview],
            check=True,
        )
        shutil.rmtree(seq)
        print(args.preview)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
