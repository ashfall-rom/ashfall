#!/usr/bin/env python3
"""Ember Forge — AshFall OS animation #1 (thermal vortex & stroke-trace ignition).

A 3D spiral updraft of glowing embers converges inward and forges the exact
silhouette of `ashfall-mark.svg`—tracing down the full tapered width of both
legs and bridging inward across the crossbar in molten Ember—before cooling into
crisp Ash (#EDE9E4) surrounded by a calm rising thermal loop.

Usage:
    python3 assets/brand/animations/ember-forge/generate.py
    python3 assets/brand/animations/ember-forge/generate.py --preview assets/brand/animations/ember-forge/preview.mp4
"""

from __future__ import annotations

import math
import re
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
    MARK_SVG,
    SpriteAtlas,
    add_segment_streak,
    add_sprite,
    build_glyph_layers,
    gaussian_blur_2d,
    lerp,
    rasterize_svg_text,
    run_cli,
    smootherstep,
    smoothstep,
    smoothstep_array,
    to_srgb_u8,
)


def _cubic_bezier(
    p0: tuple[float, float], p1: tuple[float, float], p2: tuple[float, float], p3: tuple[float, float], t: float
) -> tuple[float, float]:
    u = 1.0 - t
    x = u**3 * p0[0] + 3 * u**2 * t * p1[0] + 3 * u * t**2 * p2[0] + t**3 * p3[0]
    y = u**3 * p0[1] + 3 * u**2 * t * p1[1] + 3 * u * t**2 * p2[1] + t**3 * p3[1]
    return x, y


class VortexSpark:
    """One ember orbiting and rising in a 3D conical updraft."""

    def __init__(self, rng: np.random.Generator, loop_cycles: int):
        self.cycles = loop_cycles
        self.phase = float(rng.uniform(0.0, 1.0))
        self.angle0 = float(rng.uniform(0.0, math.tau))
        self.orbit_turns = int(rng.integers(1, 3))
        self.radius_world = float(rng.uniform(0.16, 0.56))
        self.z_depth = float(rng.uniform(-0.35, 0.35))
        self.size = float(rng.uniform(1.5, 4.4))
        self.bright = float(rng.uniform(0.45, 1.35))
        r = rng.random()
        self.color = EMBER_HOT_LIN if r < 0.28 else (DUST_LIN if r > 0.88 else EMBER_LIN)
        self.wobble_p = float(rng.uniform(0.0, math.tau))

    def pos(self, u: float, converge: float, w: int, h: int) -> tuple[float, float, float, float]:
        life = (u * self.cycles + self.phase) % 1.0
        env = smoothstep(life / 0.14) * smoothstep((1.0 - life) / 0.14)

        r_mult = lerp(1.0, 1.85, converge) * (1.0 - 0.32 * life * converge)
        r = self.radius_world * h * r_mult * (0.85 + 0.15 * math.sin(math.tau * life + self.wobble_p))
        theta = self.angle0 + math.tau * self.orbit_turns * u + converge * 2.2 * (1.0 - life)

        cx = w * 0.5
        cy = h * 0.52
        ox = r * math.cos(theta)
        oz = self.z_depth + (r / h) * 0.65 * math.sin(theta)
        scale = 1.0 / max(0.48, 1.0 + oz)

        vy_span = h * (0.95 + 0.35 * converge)
        y_world = (0.5 - life) * vy_span + r * 0.16 * math.sin(theta)
        sx = cx + ox * scale
        sy = cy + y_world * scale
        return sx, sy, scale, env * self.bright


class EmberForgeScene:
    def __init__(self, w: int, h: int, intro_s: float, loop_s: float):
        self.w, self.h = w, h
        self.intro_s = intro_s
        self.loop_s = loop_s
        self.atlas = SpriteAtlas()
        rng = np.random.default_rng(20261216)

        layers = build_glyph_layers(w, h)
        self.glyph_sharp = layers["sharp"]
        self.glyph_rim = layers["rim"]
        self.glyph_halation = layers["halation"]
        self.glyph_px = int(layers["glyph_px"])
        self.bbox = layers["bbox"]

        self.bloom_xy = (w / 2.0, h / 2.0 + 44.0 / 512.0 * self.glyph_px)
        self._build_fields()
        self._build_forge_masks()
        self._build_stroke_paths()

        self.sparks = [
            VortexSpark(rng, loop_cycles=(1 if rng.random() < 0.72 else 2))
            for _ in range(150)
        ]
        self.flicker_keys = rng.uniform(0.78, 1.0, size=14)
        self.intro_u_end = self._intro_u(intro_s)

    def _build_fields(self) -> None:
        yy, xx = np.mgrid[0 : self.h, 0 : self.w].astype(np.float32)
        self.xx = xx
        self.yy = yy
        cx, cy = self.bloom_xy
        d = np.sqrt((xx - cx) ** 2 + (yy - cy) ** 2)
        win = 1.0 - smoothstep_array((d - 0.18 * self.h) / (0.38 * self.h))
        self.bloom_wide = (np.exp(-np.power(d / (0.165 * self.h), 2.2)) * win).astype(np.float32)
        self.bloom_core = (np.exp(-np.power(d / (0.095 * self.h), 2.1)) * win).astype(np.float32)
        self.spill = np.exp(-((d / (0.20 * self.h)) ** 2)).astype(np.float32)

    def _build_forge_masks(self) -> None:
        """Separate exact SVG legs and crossbar masks so the burn matches full stroke width."""
        svg = MARK_SVG.read_text().replace("currentColor", "#FFFFFF")
        legs_svg = re.sub(r"<rect\b[^>]*/?>", "", svg)
        bar_svg = re.sub(r"<path\b[^>]*/?>", "", svg)

        legs_mask, _, _ = rasterize_svg_text(legs_svg, self.w, self.h)
        bar_mask, _, _ = rasterize_svg_text(bar_svg, self.w, self.h)
        self.legs_mask = legs_mask
        self.bar_mask = bar_mask

        # Tight soft ember glow confined closely to the stroke silhouettes
        y0, y1, x0, x1 = self.bbox
        pad = max(24, int(0.05 * self.h))
        by0, by1 = max(0, y0 - pad), min(self.h, y1 + pad)
        bx0, bx1 = max(0, x0 - pad), min(self.w, x1 + pad)
        self.legs_halo = np.zeros_like(legs_mask)
        self.bar_halo = np.zeros_like(bar_mask)
        self.legs_halo[by0:by1, bx0:bx1] = gaussian_blur_2d(legs_mask[by0:by1, bx0:bx1], sigma=0.008 * self.h)
        self.bar_halo[by0:by1, bx0:bx1] = gaussian_blur_2d(bar_mask[by0:by1, bx0:bx1], sigma=0.008 * self.h)

        # Normalized vertical progress [0..1] along the exact legs top->bottom
        ink_y, _ = np.where(legs_mask > 0.1)
        y_top = float(ink_y.min())
        y_bot = float(ink_y.max())
        self.leg_u = np.clip((self.yy - y_top) / max(1.0, y_bot - y_top), 0.0, 1.0).astype(np.float32)

        # Normalized inward progress [0..1] across the exact crossbar from legs -> center
        _, bar_x = np.where(bar_mask > 0.1)
        half_bar = max(1.0, (float(bar_x.max()) - float(bar_x.min())) * 0.5)
        self.bar_u = np.clip(1.0 - np.abs(self.xx - self.w * 0.5) / half_bar, 0.0, 1.0).astype(np.float32)

    def _build_stroke_paths(self) -> None:
        """Stroke centerlines strictly inset from apex/feet so spark tips never overshoot."""
        x_off = self.w / 2.0 - self.glyph_px / 2.0
        y_off = self.h / 2.0 - self.glyph_px / 2.0
        s = self.glyph_px / 512.0

        def map_pt(pt: tuple[float, float]) -> tuple[float, float]:
            return (x_off + pt[0] * s, y_off + pt[1] * s)

        # Inset t in [0.03, 0.96] keeps spark heads strictly inside the stroke caps
        self.left_leg = [
            map_pt(_cubic_bezier((256, 112), (232, 208), (208, 316), (153, 408), lerp(0.03, 0.96, i / 48.0)))
            for i in range(49)
        ]
        self.right_leg = [
            map_pt(_cubic_bezier((256, 112), (280, 208), (304, 316), (359, 408), lerp(0.03, 0.96, i / 48.0)))
            for i in range(49)
        ]

    def _intro_u(self, t: float) -> float:
        spin = 3.2
        t_ease = min(3.5, self.intro_s * 0.8)
        if t <= t_ease:
            u_norm = t / t_ease
            integral_ease = t_ease * (u_norm - (u_norm**3 - 0.5 * u_norm**4))
            return (t + (spin - 1.0) * integral_ease) / self.loop_s
        integral_full = t_ease * 0.5
        return (t + (spin - 1.0) * integral_full) / self.loop_s

    def _flicker(self, u: float) -> float:
        n = len(self.flicker_keys)
        t = (u % 1.0) * n
        i = int(math.floor(t))
        f = smoothstep(t - i)
        return lerp(self.flicker_keys[i % n], self.flicker_keys[(i + 1) % n], f)

    @staticmethod
    def _sample_path(pts: list[tuple[float, float]], prog: float) -> tuple[float, float]:
        n = len(pts) - 1
        f_idx = max(0.0, min(float(n), prog * n))
        k = min(n - 1, int(math.floor(f_idx)))
        frac = f_idx - k
        return lerp(pts[k][0], pts[k + 1][0], frac), lerp(pts[k][1], pts[k + 1][1], frac)

    def frame(self, part: str, index: int, total: int) -> np.ndarray:
        w, h = self.w, self.h
        buf = np.zeros((h, w, 3), dtype=np.float32)

        if part == "part0":
            t = index / FPS
            u = self._intro_u(t)
            u_prev = self._intro_u(max(0.0, t - 1.0 / FPS))
            converge = 1.0 - smootherstep(t / (self.intro_s * 0.82))
            fade_in = smoothstep(t / 0.40)

            leg_p = smootherstep((t - 1.05) / 1.40)
            bar_p = smootherstep((t - 1.85) / 0.70)
            body_p = smootherstep((t - 2.15) / 1.55)
            bloom_p = smootherstep((t - 1.25) / 1.75)
            flick = lerp(0.92, self._flicker(self.intro_u_end), bloom_p)
            molten_fade = 1.0 - smoothstep((t - 2.45) / 1.35)
        else:
            u = (self.intro_u_end + index / total) % 1.0
            u_prev = (u - 1.0 / total) % 1.0
            converge = 0.0
            fade_in = 1.0
            leg_p = 1.0
            bar_p = 1.0
            body_p = 1.0
            bloom_p = 1.0
            flick = self._flicker(u)
            molten_fade = 0.0

        bloom_lvl = bloom_p * (0.95 + 0.18 * (flick - 0.85) / 0.15)
        if bloom_lvl > 0.002:
            buf += (
                self.bloom_wide[..., None] * (EMBER_DEEP_LIN * 0.10 + EMBER_LIN * 0.10)
                + self.bloom_core[..., None] * (EMBER_LIN * 0.22 + EMBER_HOT_LIN * 0.04)
            ) * bloom_lvl

        behind, front = [], []
        for sp in self.sparks:
            sx, sy, sc, a = sp.pos(u, converge, w, h)
            if a <= 0.003:
                continue
            px, py, _, _ = sp.pos(u_prev, converge, w, h)
            item = (px, py, sx, sy, sp.size * sc, a * fade_in, sp.color, sc)
            (front if sc > 1.03 else behind).append(item)

        def draw_spark(item):
            px, py, sx, sy, r, a, col, _sc = item
            dist = math.hypot(sx - px, sy - py)
            energy = 1.0 / (1.0 + 0.045 * dist)
            add_segment_streak(buf, px, py, sx, sy, max(1.1, r * 0.72), col, a * energy * 1.35)

        for item in behind:
            draw_spark(item)

        # Molten forge ignition along the exact silhouette width and bounds
        if molten_fade > 0.003 and leg_p > 0.002:
            l_prog = leg_p * 1.12
            l_rev = smoothstep_array((l_prog - self.leg_u) / 0.12)
            l_front = np.exp(-((self.leg_u - (l_prog - 0.05)) / 0.14) ** 2) * (self.leg_u <= l_prog)
            legs_glow = self.legs_halo * l_rev * 0.22
            legs_fill = self.legs_mask * l_rev * (0.42 + 0.58 * l_front)

            if bar_p > 0.002:
                b_prog = bar_p * 1.12
                b_rev = smoothstep_array((b_prog - self.bar_u) / 0.14)
                b_front = np.exp(-((self.bar_u - (b_prog - 0.05)) / 0.16) ** 2) * (self.bar_u <= b_prog)
                bar_glow = self.bar_halo * b_rev * 0.22
                bar_fill = self.bar_mask * b_rev * (0.42 + 0.58 * b_front)
                # Union with np.maximum so the crossbar/leg junction never double-brightens
                molten_glow = np.maximum(legs_glow, bar_glow)
                molten_fill = np.maximum(legs_fill, bar_fill)
            else:
                molten_glow = legs_glow
                molten_fill = legs_fill

            buf += (
                molten_glow[..., None] * EMBER_LIN
                + molten_fill[..., None] * (EMBER_LIN * 0.75 + EMBER_HOT_LIN * 0.55)
            ) * molten_fade

            # Twin spark heads riding strictly inside the stroke caps
            if 0.01 < leg_p < 0.99:
                head_env = math.sin(math.pi * leg_p) ** 0.45 * molten_fade
                for path in (self.left_leg, self.right_leg):
                    hx, hy = self._sample_path(path, leg_p)
                    add_sprite(buf, self.atlas, hx, hy, 5.5, EMBER_HOT_LIN, 1.45 * head_env, level=1)
                    add_sprite(buf, self.atlas, hx, hy, 14.0, EMBER_LIN, 0.40 * head_env, level=4)

        # Solid Ash monolith cools smoothly out of the exact-width molten forge
        if body_p > 0.002:
            buf += self.glyph_halation[..., None] * (EMBER_LIN * 0.16) * body_p * (0.78 + 0.22 * flick)
            light = 1.38 + 0.14 * min(1.0, bloom_lvl) * flick
            body_col = ASH_LIN[None, None, :] * light + EMBER_LIN[None, None, :] * (0.12 * self.spill)[..., None]
            alpha = self.glyph_sharp[..., None] * (body_p * 0.96)
            buf = buf * (1.0 - alpha) + alpha * body_col
            rim_col = EMBER_LIN * 0.28 + EMBER_HOT_LIN * 0.16
            buf += (self.glyph_rim * (0.35 + 0.65 * self.spill))[..., None] * rim_col * body_p

        for item in front:
            draw_spark(item)

        return to_srgb_u8(buf)


def main() -> int:
    return run_cli(
        __doc__,
        lambda w, h, intro_s, loop_s: EmberForgeScene(w, h, intro_s, loop_s),
        ANIM_DIR / "build",
        default_intro_s=4.5,
        default_loop_s=10.0,
    )


if __name__ == "__main__":
    raise SystemExit(main())
