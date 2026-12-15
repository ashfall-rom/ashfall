#!/usr/bin/env python3
"""Shared linear-light rendering, glyph rasterization, and bootanimation.zip packaging
utilities for AshFall OS animations."""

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
from typing import Protocol

import numpy as np
from PIL import Image, features

HERE = Path(__file__).resolve().parent
REPO = HERE.parent.parent.parent
MARK_SVG = REPO / "assets" / "brand" / "ashfall-mark.svg"

FPS = 30
GLYPH_H = 0.40

_HAS_LIBIMAGEQUANT = features.check("libimagequant")


def srgb_to_linear(rgb: tuple[int, int, int]) -> np.ndarray:
    c = np.asarray(rgb, dtype=np.float32) / 255.0
    return np.power(c, 2.2, dtype=np.float32)


SOOT_LIN = srgb_to_linear((11, 12, 15))        # #0B0C0F
ASH_LIN = srgb_to_linear((237, 233, 228))      # #EDE9E4
EMBER_LIN = srgb_to_linear((255, 138, 61))     # #FF8A3D
EMBER_HOT_LIN = srgb_to_linear((255, 211, 160))  # #FFD3A0
EMBER_DEEP_LIN = srgb_to_linear((205, 72, 18))
DUST_LIN = srgb_to_linear((176, 180, 186))
CINDER_LIN = srgb_to_linear((104, 94, 88))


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
    """Shadow-preserving filmic roll-off in linear RGB."""
    return np.clip(x / (1.0 + 0.55 * x), 0.0, 1.0)


def to_srgb_u8(linear_buf: np.ndarray, exposure: float = 1.25) -> np.ndarray:
    mapped = soft_filmic(linear_buf * exposure)
    srgb = np.power(mapped, 1.0 / 2.2, dtype=np.float32)
    return (np.clip(srgb, 0.0, 1.0) * 255.0 + 0.5).astype(np.uint8)


def rasterize_svg_text(
    svg_text: str, w: int, h: int, glyph_h_frac: float = GLYPH_H
) -> tuple[np.ndarray, int, tuple[int, int, int, int]]:
    """Rasterize an SVG string centered on a (h, w) canvas."""
    glyph_px = int(h * glyph_h_frac / 0.578)
    tmp = Path(tempfile.mkdtemp(prefix="ashfall-glyph-"))
    try:
        src = tmp / "mark.svg"
        dst = tmp / "mark.png"
        src.write_text(svg_text)
        subprocess.run(
            ["rsvg-convert", "-w", str(glyph_px), "-h", str(glyph_px), str(src), "-o", str(dst)],
            check=True,
        )
        img = Image.open(dst).convert("RGBA")
    finally:
        shutil.rmtree(tmp, ignore_errors=True)

    mask = np.zeros((h, w), dtype=np.float32)
    y0 = int(h / 2 - img.height / 2)
    x0 = int(w / 2 - img.width / 2)
    y1 = y0 + img.height
    x1 = x0 + img.width
    mask[y0:y1, x0:x1] = np.asarray(img.getchannel("A"), dtype=np.float32) / 255.0
    return mask, glyph_px, (y0, y1, x0, x1)


def rasterize_glyph(w: int, h: int, glyph_h_frac: float = GLYPH_H) -> tuple[np.ndarray, int, tuple[int, int, int, int]]:
    """Rasterize ashfall-mark.svg centered on a (h, w) canvas.

    Returns (mask_float32, glyph_px, (y0, y1, x0, x1)).
    """
    svg = MARK_SVG.read_text().replace("currentColor", "#FFFFFF")
    return rasterize_svg_text(svg, w, h, glyph_h_frac)


def build_glyph_layers(
    w: int, h: int, glyph_h_frac: float = GLYPH_H
) -> dict[str, object]:
    """Precompute sharp, defocused, inner-rim, and halation masks for the mark."""
    mask, glyph_px, (y0, y1, x0, x1) = rasterize_glyph(w, h, glyph_h_frac)
    pad = max(36, int(0.08 * h))
    by0, by1 = max(0, y0 - pad), min(h, y1 + pad)
    bx0, bx1 = max(0, x0 - pad), min(w, x1 + pad)
    crop = mask[by0:by1, bx0:bx1]

    med_c = gaussian_blur_2d(crop, sigma=0.0085 * h)
    wide_c = gaussian_blur_2d(crop, sigma=0.022 * h)
    tight_c = gaussian_blur_2d(crop, sigma=max(2.5, 0.0045 * h))
    halo_c = gaussian_blur_2d(crop, sigma=0.017 * h)

    med = np.zeros_like(mask)
    wide = np.zeros_like(mask)
    rim = np.zeros_like(mask)
    halation = np.zeros_like(mask)

    med[by0:by1, bx0:bx1] = med_c
    wide[by0:by1, bx0:bx1] = wide_c
    rim[by0:by1, bx0:bx1] = crop * np.clip(1.0 - tight_c, 0.0, 1.0) * 1.9
    halation[by0:by1, bx0:bx1] = np.clip(halo_c - crop * 0.90, 0.0, 1.0)

    return {
        "sharp": mask,
        "med": med,
        "wide": wide,
        "rim": rim,
        "halation": halation,
        "glyph_px": glyph_px,
        "bbox": (y0, y1, x0, x1),
    }


class SpriteAtlas:
    """Cached soft discs, optical bokeh, and streaks."""

    SHARP = (5.2, 3.5, 2.35, 1.5, 0.98, 0.62)
    HALO = (2.5, 1.95, 1.5, 1.18, 0.90, 0.68)

    def __init__(self) -> None:
        self.cache: dict[tuple[int, int, int, int], np.ndarray] = {}

    def get(self, radius: float, level: int, bokeh: bool = False, aspect_x10: int = 10) -> np.ndarray:
        r = max(1, int(round(radius)))
        level = max(0, min(len(self.SHARP) - 1, level))
        bokeh_i = 1 if (bokeh and level >= 2 and r >= 4) else 0
        key = (r, level, bokeh_i, aspect_x10)
        hit = self.cache.get(key)
        if hit is not None:
            return hit

        aspect = aspect_x10 / 10.0
        half_x = int(math.ceil(r * max(1.0, aspect) * (2.6 if bokeh_i else 3.1)))
        half_y = int(math.ceil(r * (2.6 if bokeh_i else 3.1)))
        yy, xx = np.mgrid[-half_y : half_y + 1, -half_x : half_x + 1].astype(np.float32)
        rr = np.sqrt((xx / (r * aspect)) ** 2 + (yy / float(r)) ** 2)

        if bokeh_i:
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


def add_sprite(
    buf: np.ndarray,
    atlas: SpriteAtlas,
    sx: float,
    sy: float,
    radius: float,
    color: np.ndarray,
    intensity: float,
    level: int,
    bokeh: bool = False,
    aspect_x10: int = 10,
) -> None:
    if intensity <= 0.002:
        return
    sp = atlas.get(radius, level, bokeh=bokeh, aspect_x10=aspect_x10)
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


def add_segment_streak(
    buf: np.ndarray,
    x0: float,
    y0: float,
    x1: float,
    y1: float,
    radius: float,
    color: np.ndarray,
    intensity: float,
    softness: float = 1.6,
) -> None:
    """Draw a smooth anti-aliased glowing segment between (x0, y0) and (x1, y1)."""
    if intensity <= 0.002:
        return
    sig = max(0.8, radius * softness)
    max_r = max(2.0, sig * 4.2)
    pad = int(math.ceil(max_r))
    min_x = max(0, int(math.floor(min(x0, x1))) - pad)
    max_x = min(buf.shape[1] - 1, int(math.ceil(max(x0, x1))) + pad)
    min_y = max(0, int(math.floor(min(y0, y1))) - pad)
    max_y = min(buf.shape[0] - 1, int(math.ceil(max(y0, y1))) + pad)
    if min_x > max_x or min_y > max_y:
        return

    yy, xx = np.mgrid[min_y : max_y + 1, min_x : max_x + 1].astype(np.float32)
    vx = x1 - x0
    vy = y1 - y0
    len2 = vx * vx + vy * vy
    if len2 < 1e-4:
        t = np.ones_like(xx)
        dist2 = (xx - x1) ** 2 + (yy - y1) ** 2
        taper_amt = 0.0
    else:
        t = np.clip(((xx - x0) * vx + (yy - y0) * vy) / len2, 0.0, 1.0)
        px = x0 + t * vx
        py = y0 + t * vy
        dist2 = (xx - px) ** 2 + (yy - py) ** 2
        taper_amt = min(1.0, math.sqrt(len2) / max(1.0, sig * 2.2))

    dist = np.sqrt(dist2)
    core = np.exp(-dist2 / (2.0 * sig * sig))
    halo = 0.24 * np.exp(-dist / (1.4 * sig))
    edge = np.clip(dist / max_r, 0.0, 1.0)
    win = 0.5 * (1.0 + np.cos(np.pi * edge))
    # Bright leading head at t=1, smooth fade along tail toward t=0 (symmetric when stationary)
    taper = (1.0 - 0.75 * taper_amt) + 0.75 * taper_amt * t
    w_map = (core + halo) * win * taper
    buf[min_y : max_y + 1, min_x : max_x + 1] += w_map[..., None] * (color * intensity)


class AnimScene(Protocol):
    def frame(self, part: str, index: int, total: int) -> np.ndarray: ...


_W_SCENE: AnimScene | None = None
_W_COLORS: int = 256
_W_OUT: Path | None = None
_W_PART: str = "part0"
_W_COUNT: int = 1


def _init_worker(scene: AnimScene, colors: int, out_dir: Path, part: str, count: int) -> None:
    global _W_SCENE, _W_COLORS, _W_OUT, _W_PART, _W_COUNT
    _W_SCENE = scene
    _W_COLORS = colors
    _W_OUT = out_dir
    _W_PART = part
    _W_COUNT = count


def _render_one(i: int) -> int:
    assert _W_SCENE is not None and _W_OUT is not None
    arr = _W_SCENE.frame(_W_PART, i, _W_COUNT)
    img = Image.fromarray(arr)
    if _W_COLORS:
        if _HAS_LIBIMAGEQUANT:
            img = img.quantize(
                colors=_W_COLORS,
                method=Image.Quantize.LIBIMAGEQUANT,
                dither=Image.Dither.FLOYDSTEINBERG,
            )
        else:
            pal = img.quantize(
                colors=_W_COLORS,
                method=Image.Quantize.FASTOCTREE,
                dither=Image.Dither.NONE,
            )
            img = img.quantize(
                colors=_W_COLORS,
                palette=pal,
                dither=Image.Dither.FLOYDSTEINBERG,
            )
    img.save(_W_OUT / f"{i:04d}.png", optimize=True)
    return i


def write_frames(
    out: Path, scene: AnimScene, folder: str, part: str, count: int, colors: int = 256, jobs: int = 1
) -> None:
    d = out / folder
    d.mkdir(parents=True, exist_ok=True)
    if jobs <= 1:
        _init_worker(scene, colors, d, part, count)
        for i in range(count):
            _render_one(i)
            if i % 30 == 0 or i == count - 1:
                print(f"  {folder} {i + 1}/{count}", flush=True)
        return

    with concurrent.futures.ProcessPoolExecutor(
        max_workers=jobs,
        initializer=_init_worker,
        initargs=(scene, colors, d, part, count),
    ) as pool:
        done = 0
        for _ in pool.map(_render_one, range(count), chunksize=4):
            done += 1
            if done % 30 == 0 or done == count:
                print(f"  {folder} {done}/{count}", flush=True)


def run_cli(
    doc: str,
    build_scene,
    default_out: Path,
    default_intro_s: float,
    default_loop_s: float,
    loop_count: int = 0,
) -> int:
    ap = argparse.ArgumentParser(description=doc, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--size", default="1920x1080", help="frame size, WxH (default 1920x1080)")
    ap.add_argument("--out", default=str(default_out))
    ap.add_argument("--intro-seconds", type=float, default=default_intro_s)
    ap.add_argument("--loop-seconds", type=float, default=default_loop_s)
    ap.add_argument("--colors", type=int, default=256, help="palette size, 0 to keep RGB (default 256)")
    ap.add_argument("--jobs", type=int, default=min(4, os.cpu_count() or 1))
    ap.add_argument("--preview", default=None, help="also write an mp4 preview here")
    ap.add_argument("--preview-loops", type=float, default=1.5)
    ap.add_argument("--preview-width", type=int, default=1920)
    args = ap.parse_args()

    w, h = (int(v) for v in args.size.lower().split("x"))
    out = Path(args.out)
    if out.exists():
        shutil.rmtree(out)
    out.mkdir(parents=True)

    intro_n = int(round(args.intro_seconds * FPS))
    loop_n = int(round(args.loop_seconds * FPS))
    scene = build_scene(w, h, args.intro_seconds, args.loop_seconds)

    if intro_n > 0:
        write_frames(out, scene, "part0", "part0", intro_n, args.colors, args.jobs)
    if loop_n > 0:
        write_frames(out, scene, "part1", "part1", loop_n, args.colors, args.jobs)

    lines = [f"{w} {h} {FPS}"]
    if intro_n > 0:
        lines.append("p 1 0 part0")
    if loop_n > 0:
        lines.append(f"p {loop_count} 0 part1")
    (out / "desc.txt").write_text("\n".join(lines) + "\n")

    zip_path = out / "bootanimation.zip"
    with zipfile.ZipFile(zip_path, "w", zipfile.ZIP_STORED) as z:
        z.write(out / "desc.txt", "desc.txt")
        for part in [p for p in ("part0", "part1") if (out / p).exists()]:
            for png in sorted((out / part).glob("*.png")):
                z.write(png, f"{part}/{png.name}")
    print(f"{zip_path}  ({zip_path.stat().st_size / 1e6:.1f} MB, {intro_n}+{loop_n} frames)")

    if args.preview:
        seq = out / "seq"
        seq.mkdir()
        p1_frames = int(round(loop_n * args.preview_loops)) if loop_n > 0 else 0
        total = intro_n + p1_frames
        for i in range(total):
            if i < intro_n:
                src = out / "part0" / f"{i:04d}.png"
            else:
                src = out / "part1" / f"{(i - intro_n) % loop_n:04d}.png"
            (seq / f"{i:04d}.png").write_bytes(src.read_bytes())
        vf = [] if args.preview_width == w else ["-vf", f"scale={args.preview_width}:-2"]
        subprocess.run(
            ["ffmpeg", "-y", "-loglevel", "error", "-framerate", str(FPS),
             "-i", str(seq / "%04d.png"), "-b:v", "8M", "-pix_fmt", "yuv420p",
             *vf, "-movflags", "+faststart", args.preview],
            check=True,
        )
        shutil.rmtree(seq)
        print(args.preview)
    return 0
