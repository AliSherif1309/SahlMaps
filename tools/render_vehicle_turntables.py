#!/usr/bin/env python3
"""
Offline reproducible 3D turntable renderer for SahlMaps 2.5D navigation vehicles.

Renders a physically-based ray-marched smooth-SDF modern luxury White 4x4 SUV
(Land Cruiser 300 / Range Rover-inspired proportions) with clearcoat pearl-white paint,
deep gloss-black tinted glass cabin with crisp sky specular highlights, sculpted curved
hood & fenders, recessed wheel wells with 3D tires & bright 5-twin-spoke alloy rims,
black roof rails, panoramic sunroof, dark-bezel white LED headlights, rich ruby-red LED
taillights, and studio HDRI rim lighting.

Outputs into app/src/main/assets/vehicles/white_4x4/:
  - Chase 3D band (lowered 38 deg perspective -> 26 deg elevation): 36 WebP frames (144x144)
      5-degree steps across -45..+45 deg, 15-degree steps across the rest of 360 deg.
  - Bird's-Eye Approach band (MapLibre tilt 25 deg -> 65 deg elevation): 18 WebP frames (144x144)
      20-degree steps across 360 deg.
  - 2D Top-Down band (MapLibre tilt 0 deg -> 90 deg elevation): 1 WebP frame (144x144).
  - Grounded Contact Shadow: shadow.webp (144x144) aligned north-up for MAP rotation.

Also saves an untracked visual contact sheet at artifacts/white_4x4_turntable_preview.png
for visual QA on a #091E18 dark road + #1FD199 emerald route backdrop.
"""

from __future__ import annotations

import argparse
import math
import time
from pathlib import Path
from typing import List, Tuple

import numpy as np
from PIL import Image, ImageDraw

# Exact yaw tables shared with VehicleTurntableCatalog in Kotlin.
CHASE_YAW_ANGLES: List[int] = (
    list(range(-165, -45, 15))
    + list(range(-45, 46, 5))
    + list(range(60, 181, 15))
)  # 8 + 19 + 9 = 36 frames

BIRDSEYE_YAW_ANGLES: List[int] = list(range(-160, 181, 20))  # 18 frames

SPRITE_SIZE = 144
SSAA_FACTOR = 2  # Render at 288x288, downsample with Lanczos to 144x144

# Ground-contact center pixel in 144x144 sprite for 3D Chase & Bird's-Eye bands.
# Paired with MapLibre ICON_ANCHOR_BOTTOM + iconOffset = [0, SPRITE_SIZE - GROUND_CENTER_Y_3D]
# so tires rest dead-center on LYR_USER_SHADOW at every zoom and scale with zero vertical hop.
GROUND_CENTER_Y_3D = 92


# ---------------------------------------------------------------------------
# Vectorized SDF primitives & smooth boolean operators
# ---------------------------------------------------------------------------

def smin(a: np.ndarray, b: np.ndarray, k: float) -> np.ndarray:
    h = np.clip(0.5 + 0.5 * (b - a) / k, 0.0, 1.0)
    return b * (1.0 - h) + a * h - k * h * (1.0 - h)


def smax(a: np.ndarray, b: np.ndarray, k: float) -> np.ndarray:
    return -smin(-a, -b, k)


def sd_round_box(px: np.ndarray, py: np.ndarray, pz: np.ndarray,
                 bx: float | np.ndarray, by: float | np.ndarray,
                 bz: float | np.ndarray, r: float) -> np.ndarray:
    qx = np.abs(px) - bx
    qy = np.abs(py) - by
    qz = np.abs(pz) - bz
    outside = np.sqrt(
        np.maximum(qx, 0.0) ** 2
        + np.maximum(qy, 0.0) ** 2
        + np.maximum(qz, 0.0) ** 2
    )
    inside = np.minimum(np.maximum(qx, np.maximum(qy, qz)), 0.0)
    return outside + inside - r


def sd_cylinder_x(px: np.ndarray, py: np.ndarray, pz: np.ndarray,
                  radius: float, half_len: float, r: float = 0.0) -> np.ndarray:
    dx = np.abs(px) - half_len
    dr = np.sqrt(py * py + pz * pz) - radius
    outside = np.sqrt(np.maximum(dx, 0.0) ** 2 + np.maximum(dr, 0.0) ** 2)
    inside = np.minimum(np.maximum(dx, dr), 0.0)
    return outside + inside - r


# Material IDs
MAT_PAINT = 1
MAT_GLASS = 2
MAT_TRIM_DARK = 3
MAT_CHROME = 4
MAT_TIRE = 5
MAT_ALLOY = 6
MAT_HEADLIGHT = 7
MAT_TAILLIGHT = 8
MAT_SKID = 9
MAT_TAIL_HOUSING = 10


def evaluate_suv_sdf(
    px: np.ndarray,
    py: np.ndarray,
    pz: np.ndarray,
    need_material: bool = False,
) -> Tuple[np.ndarray, np.ndarray | None]:
    """
    Modern luxury White 4x4 SUV SDF (meters, centered at x=0, y=0, tires touching z=0).
    +Y = nose/front, -Y = rear tailgate, +X = right, +Z = up.
    Sleek wide stance (~4.75m long x 2.04m wide x 1.84m tall) with curved automotive hull.
    """
    ax = np.abs(px)

    # --- 1. Curved Sculpted Lower Body Hull ---
    # Smooth automotive plan-view curvature: rounded nose & tail corners (no square box corners!)
    y_norm = np.clip(py / 2.28, -1.2, 1.2)
    plan_curve = (y_norm ** 4) * 0.16 + np.clip((py - 1.35) / 0.95, 0.0, 1.0) ** 2.2 * 0.14
    rear_curve = np.clip((-py - 1.55) / 0.78, 0.0, 1.0) ** 2.2 * 0.11
    # Gentle automotive barrel-side curvature (widest at shoulder, gently tucked at sill & beltline)
    side_barrel = ((pz - 0.68) / 0.55) ** 2 * 0.045
    upper_tumble = np.clip((pz - 0.85) / 0.40, 0.0, 1.0) * 0.06
    # Subtle sculpted door undercut between axles
    door_sculpt = np.exp(-((pz - 0.56) / 0.16) ** 2) * np.exp(-((py + 0.02) / 0.92) ** 2) * 0.032

    # Hood contour: gently rounded downward toward nose + Land Cruiser twin sculpted hood channels
    hood_drop = np.clip((py - 0.80) / 1.50, 0.0, 1.0) ** 1.45 * 0.17
    hood_crown = (1.0 - np.clip(ax / 0.88, 0.0, 1.0) ** 2.2) * 0.035 * np.clip((py - 0.75) / 0.4, 0.0, 1.0)
    hood_valley = (
        np.exp(-(ax / 0.22) ** 2)
        * np.clip((py - 0.95) / 0.42, 0.0, 1.0)
        * np.clip((2.10 - py) / 0.32, 0.0, 1.0)
        * 0.036
    )
    rear_shoulder = np.clip((-py - 1.88) / 0.44, 0.0, 1.0) ** 2 * 0.055

    # Front & rear bumper overhang curvature in Y (gently curved horizontally across X)
    bumper_bow_f = (ax ** 2) * 0.14 * np.clip((py - 1.4) / 0.8, 0.0, 1.0)
    bumper_bow_r = (ax ** 2) * 0.12 * np.clip((-py - 1.4) / 0.8, 0.0, 1.0)
    y_eff = py + bumper_bow_f - bumper_bow_r

    body_half_w = 0.99 - plan_curve - rear_curve - side_barrel - upper_tumble - door_sculpt
    body_z_top = 1.13 - hood_drop + hood_crown - hood_valley - rear_shoulder
    body_z_bot = (
        0.31
        + np.clip((py - 1.72) / 0.56, 0.0, 1.0) ** 1.4 * 0.11
        + np.clip((-py - 1.62) / 0.62, 0.0, 1.0) ** 1.25 * 0.22
    )

    body_cz = 0.5 * (body_z_top + body_z_bot)
    body_hz = np.maximum(0.5 * (body_z_top - body_z_bot) - 0.14, 0.06)
    d_lower = sd_round_box(
        px,
        y_eff,
        pz - body_cz,
        np.maximum(body_half_w - 0.16, 0.14),
        2.12,
        body_hz,
        0.16,
    )

    # Flush, organically sculpted wheel-arch haunches (never protruding awkwardly)
    d_fender_f = sd_cylinder_x(ax - 0.86, py - 1.34, pz - 0.43, 0.49, 0.13, 0.055)
    d_fender_r = sd_cylinder_x(ax - 0.86, py + 1.32, pz - 0.43, 0.49, 0.13, 0.055)
    d_fenders = np.maximum(np.minimum(d_fender_f, d_fender_r), 0.34 - pz)
    d_lower = smin(d_lower, d_fenders, 0.09)

    # --- 2. Sleek Curved Greenhouse / Cabin ---
    cab_h = np.clip((pz - 1.05) / 0.78, 0.0, 1.0)
    # Graceful inward tumblehome & slight front/rear plan-view taper
    cab_plan_taper = np.clip((py - 0.40) / 0.80, 0.0, 1.0) ** 2 * 0.075 + np.clip((-py - 1.45) / 0.75, 0.0, 1.0) ** 2 * 0.065
    cab_half_w = 0.905 - 0.185 * (cab_h ** 1.10) - cab_plan_taper
    cab_front_y = 0.98 - 0.58 * (cab_h ** 1.02)
    cab_rear_y = -2.06 + 0.34 * (cab_h ** 1.18)
    cab_cy = 0.5 * (cab_front_y + cab_rear_y)
    cab_hy = np.maximum(0.5 * (cab_front_y - cab_rear_y) - 0.11, 0.10)
    roof_crown = (1.0 - np.clip(ax / 0.72, 0.0, 1.0) ** 2) * 0.045

    d_cabin = sd_round_box(
        px,
        py - cab_cy,
        pz - (1.41 + roof_crown * 0.55),
        np.maximum(cab_half_w - 0.11, 0.10),
        cab_hy,
        0.31,
        0.115,
    )

    # Integrated sleek rear roof spoiler
    d_spoiler = sd_round_box(px, py + 1.84, pz - 1.79, 0.64, 0.14, 0.022, 0.028)
    d_cabin = smin(d_cabin, d_spoiler, 0.045)

    # Smoothly fuse cabin & lower body
    d_body = smin(d_lower, d_cabin, 0.085)

    # --- 3. Carve Recessed Wheel Wells ---
    d_well_f = sd_cylinder_x(ax - 0.86, py - 1.34, pz - 0.41, 0.455, 0.25, 0.03)
    d_well_r = sd_cylinder_x(ax - 0.86, py + 1.32, pz - 0.41, 0.455, 0.25, 0.03)
    d_wells = np.minimum(d_well_f, d_well_r)
    d_body = smax(d_body, -d_wells, 0.025)

    # --- 4. Wheel-Arch Cladding, Running Boards & Skid Plates ---
    d_cladding_f = np.maximum(
        sd_cylinder_x(ax - 0.89, py - 1.34, pz - 0.41, 0.488, 0.095, 0.018),
        -sd_cylinder_x(ax - 0.89, py - 1.34, pz - 0.41, 0.448, 0.18, 0.01),
    )
    d_cladding_r = np.maximum(
        sd_cylinder_x(ax - 0.89, py + 1.32, pz - 0.41, 0.488, 0.095, 0.018),
        -sd_cylinder_x(ax - 0.89, py + 1.32, pz - 0.41, 0.448, 0.18, 0.01),
    )
    d_cladding = np.maximum(np.minimum(d_cladding_f, d_cladding_r), 0.34 - pz)

    # Side running boards / dark lower sill
    d_steps = sd_round_box(ax - 0.94, py, pz - 0.29, 0.085, 0.82, 0.028, 0.020)

    # Front & rear satin-titanium skid plates (rear lifted slightly to expose both rear tires)
    d_skid_f = sd_round_box(px, py - 2.18, pz - 0.36, 0.48, 0.08, 0.075, 0.032)
    d_skid_r = sd_round_box(px, py + 2.15, pz - 0.46, 0.48, 0.08, 0.068, 0.030)
    d_skid = np.minimum(d_skid_f, d_skid_r)

    # --- 5. Aerodynamic Side Mirrors ---
    d_mirror_cap = sd_round_box(ax - 1.07, py - 0.50, pz - 1.17, 0.085, 0.055, 0.045, 0.038)
    d_mirror_stalk = sd_round_box(ax - 0.95, py - 0.51, pz - 1.13, 0.07, 0.025, 0.020, 0.012)
    d_body = smin(d_body, d_mirror_cap, 0.016)

    # --- 6. Low-Profile Gloss-Black Roof Rails & Shark-Fin Antenna ---
    d_rails = sd_round_box(ax - 0.58, py + 0.54, pz - 1.855, 0.020, 0.94, 0.020, 0.014)
    d_fin = sd_round_box(px, py + 1.38, pz - 1.86, 0.018, 0.075, 0.036, 0.014)
    d_body = smin(d_body, d_fin, 0.014)

    # --- 7. 4 Detailed 3D Wheels (Rounded Rubber Tires + Visible Flush Alloy Rims!) ---
    # Widen rear tire track slightly so both dark rubber rear tires are clearly visible at yaw=0
    d_tire_f = sd_cylinder_x(ax - 0.85, py - 1.34, pz - 0.405, 0.355, 0.120, 0.045)
    d_tire_r = sd_cylinder_x(ax - 0.885, py + 1.32, pz - 0.405, 0.360, 0.140, 0.045)
    d_tires = np.minimum(d_tire_f, d_tire_r)

    # Alloy wheel rim face sits cleanly flush with tire sidewall
    d_rim_f = sd_cylinder_x(ax - 0.92, py - 1.34, pz - 0.405, 0.245, 0.085, 0.012)
    d_rim_r = sd_cylinder_x(ax - 0.96, py + 1.32, pz - 0.405, 0.248, 0.090, 0.012)
    d_rims = np.minimum(d_rim_f, d_rim_r)

    # Recessed front grille housing + dark headlight bezels
    d_grille = sd_round_box(px, py - 2.21, pz - 0.76, 0.50, 0.05, 0.18, 0.03)
    d_hl_bezel = sd_round_box(ax - 0.65, py - 2.13, pz - 0.89, 0.20, 0.09, 0.068, 0.025)
    d_headlights = sd_round_box(ax - 0.66, py - 2.17, pz - 0.89, 0.16, 0.06, 0.036, 0.016)

    # Sleek wrap-around rear taillight cluster + glowing LED light bar + spoiler brake strip
    d_tl_housing = sd_round_box(ax - 0.64, py + 2.12, pz - 0.93, 0.24, 0.10, 0.072, 0.024)
    d_tl_bar = sd_round_box(px, py + 2.18, pz - 0.935, 0.72, 0.045, 0.028, 0.012)
    d_brake_high = sd_round_box(px, py + 1.95, pz - 1.795, 0.20, 0.025, 0.014, 0.008)
    d_taillights = np.minimum(d_tl_bar, d_brake_high)

    # Combine all geometry
    d_dark_trim = np.minimum(np.minimum(d_cladding, d_steps), np.minimum(d_rails, d_mirror_stalk))
    d_dark_trim = np.minimum(d_dark_trim, np.minimum(d_grille, d_hl_bezel))

    d_all = np.minimum(d_body, d_tires)
    d_all = np.minimum(d_all, d_rims)
    d_all = np.minimum(d_all, d_dark_trim)
    d_all = np.minimum(d_all, d_skid)
    d_all = np.minimum(d_all, d_tl_housing)
    d_all = np.minimum(d_all, d_headlights)
    d_all = np.minimum(d_all, d_taillights)

    if not need_material:
        return d_all, None

    # --- Material Assignment ---
    mat = np.full(px.shape, MAT_PAINT, dtype=np.int32)

    is_tire = d_tires <= d_all + 1e-4
    mat = np.where(is_tire, MAT_TIRE, mat)

    is_rim = (d_rims <= d_all + 0.003) & (ax > 0.90)
    mat = np.where(is_rim, MAT_ALLOY, mat)

    is_trim = d_dark_trim <= d_all + 1e-4
    mat = np.where(is_trim, MAT_TRIM_DARK, mat)

    is_skid = d_skid <= d_all + 1e-4
    mat = np.where(is_skid, MAT_SKID, mat)

    # Horizontal satin-chrome front grille bars
    in_grille = (d_grille <= d_all + 0.018) & (py > 2.12) & (ax < 0.46) & (pz > 0.62) & (pz < 0.92)
    slat_wave = np.sin((pz - 0.62) * 55.0)
    mat = np.where(in_grille & (slat_wave > 0.30), MAT_CHROME, mat)

    # Gloss ruby taillight housing & bright LED signature
    is_tl_h = d_tl_housing <= d_all + 0.006
    mat = np.where(is_tl_h, MAT_TAIL_HOUSING, mat)

    is_tl = (d_taillights <= d_all + 0.008) | (is_tl_h & (np.abs(pz - 0.935) < 0.026))
    mat = np.where(is_tl, MAT_TAILLIGHT, mat)

    is_hl = d_headlights <= d_all + 0.010
    mat = np.where(is_hl, MAT_HEADLIGHT, mat)

    # --- Deep Tinted Automotive Glass Projected Cleanly Onto Cabin ---
    on_body = mat == MAT_PAINT

    # 1. Raked front windshield
    in_windshield = (
        on_body
        & (pz > 1.13)
        & (pz < 1.72)
        & (py > 0.28)
        & (py < 1.05)
        & (ax < cab_half_w - 0.070)
    )
    # 2. Rear tailgate glass
    in_rear_glass = (
        on_body
        & (pz > 1.18)
        & (pz < 1.70)
        & (py < -1.60)
        & (py > -2.20)
        & (ax < cab_half_w - 0.085)
    )
    # 3. Wrap-around side greenhouse windows
    in_side_glass = (
        on_body
        & (pz > 1.15)
        & (pz < 1.69)
        & (py > -1.78)
        & (py < 0.62)
        & (ax > cab_half_w - 0.16)
    )
    # Thin floating D-pillar accent at rear corner
    d_pillar = (py < -1.66) & (pz < 1.48)
    in_side_glass = in_side_glass & (~d_pillar)

    # 4. Large dark panoramic sunroof on roof
    in_sunroof = (
        on_body
        & (pz > 1.75)
        & (ax < 0.47)
        & (py > -0.92)
        & (py < 0.24)
    )

    is_glass = in_windshield | in_rear_glass | in_side_glass | in_sunroof
    mat = np.where(is_glass, MAT_GLASS, mat)

    # Gloss-black B & C pillars inside side greenhouse
    in_pillar = in_side_glass & (
        ((py > -0.22) & (py < -0.12)) | ((py > -1.04) & (py < -0.94))
    )
    mat = np.where(in_pillar, MAT_TRIM_DARK, mat)

    # Rear dark bumper diffuser valance & subtle chrome tailgate badge strip
    in_rear_diffuser = on_body & (py < -2.08) & (pz < 0.56) & (ax < 0.72)
    mat = np.where(in_rear_diffuser, MAT_TRIM_DARK, mat)

    in_rear_chrome = on_body & (py < -2.14) & (pz > 0.84) & (pz < 0.88) & (ax < 0.42)
    mat = np.where(in_rear_chrome, MAT_CHROME, mat)

    in_plate = on_body & (py < -2.14) & (pz > 0.63) & (pz < 0.80) & (ax < 0.24)
    mat = np.where(in_plate, MAT_SKID, mat)

    return d_all, mat


def estimate_normals(px: np.ndarray, py: np.ndarray, pz: np.ndarray) -> Tuple[np.ndarray, np.ndarray, np.ndarray]:
    eps = 0.0032
    d1, _ = evaluate_suv_sdf(px + eps, py - eps, pz - eps)
    d2, _ = evaluate_suv_sdf(px - eps, py - eps, pz + eps)
    d3, _ = evaluate_suv_sdf(px - eps, py + eps, pz - eps)
    d4, _ = evaluate_suv_sdf(px + eps, py + eps, pz + eps)
    nx = d1 - d2 - d3 + d4
    ny = -d1 - d2 + d3 + d4
    nz = -d1 + d2 - d3 + d4
    inv = 1.0 / np.maximum(np.sqrt(nx * nx + ny * ny + nz * nz), 1e-8)
    return nx * inv, ny * inv, nz * inv


def compute_ao(px: np.ndarray, py: np.ndarray, pz: np.ndarray,
               nx: np.ndarray, ny: np.ndarray, nz: np.ndarray) -> np.ndarray:
    ao = np.zeros_like(px)
    weight = 0.52
    for step_dist in (0.04, 0.11, 0.22, 0.38):
        d, _ = evaluate_suv_sdf(
            px + nx * step_dist,
            py + ny * step_dist,
            pz + nz * step_dist,
        )
        d_scene = np.minimum(d, pz + nz * step_dist)
        ao += weight * np.maximum(0.0, step_dist - d_scene) / step_dist
        weight *= 0.60
    return np.clip(1.0 - 0.88 * ao, 0.20, 1.0)


def compute_soft_shadow(px: np.ndarray, py: np.ndarray, pz: np.ndarray,
                        lx: float, ly: float, lz: float) -> np.ndarray:
    res = np.ones_like(px)
    t = 0.06
    for _ in range(14):
        d, _ = evaluate_suv_sdf(px + lx * t, py + ly * t, pz + lz * t)
        res = np.minimum(res, np.clip(6.0 * d / t, 0.0, 1.0))
        t += np.clip(d, 0.04, 0.30)
    return np.clip(res, 0.26, 1.0)


def sample_studio_env(rx: np.ndarray, ry: np.ndarray, rz: np.ndarray) -> Tuple[np.ndarray, np.ndarray, np.ndarray]:
    """
    Studio automotive photography HDRI: high-contrast dark studio cyclorama with crisp
    overhead softbox light strips and sleek horizon rim reflections (makes white pearl paint
    and dark tinted glass look genuinely photographic rather than flat matte!).
    """
    up = np.clip(rz, -1.0, 1.0)

    # Rich studio cyclorama gradient (cool dark below, luminous studio dome above)
    sky_t = np.clip(up, 0.0, 1.0)
    er = np.where(up >= 0.0, 0.32 + 0.42 * (sky_t ** 0.7), 0.05 + 0.08 * (1.0 + up))
    eg = np.where(up >= 0.0, 0.36 + 0.42 * (sky_t ** 0.7), 0.09 + 0.10 * (1.0 + up))
    eb = np.where(up >= 0.0, 0.40 + 0.42 * (sky_t ** 0.7), 0.09 + 0.10 * (1.0 + up))

    # Crisp automotive horizon reflection line (classic studio light-strip along flanks)
    horizon_strip = np.exp(-((up - 0.14) / 0.075) ** 2)
    er += horizon_strip * 0.75
    eg += horizon_strip * 0.80
    eb += horizon_strip * 0.84

    # Overhead studio softbox strip
    overhead = np.exp(-((up - 0.84) / 0.20) ** 2) * np.exp(-(rx / 0.42) ** 2)
    er += overhead * 1.15
    eg += overhead * 1.16
    eb += overhead * 1.12

    # Key softbox
    kdot = np.maximum(rx * -0.52 + ry * 0.42 + rz * 0.74, 0.0)
    key_box = kdot ** 18
    er += key_box * 1.35
    eg += key_box * 1.32
    eb += key_box * 1.24

    # Cool rim reflection
    rdot = np.maximum(rx * 0.62 - ry * 0.48 + rz * 0.62, 0.0)
    rim_box = rdot ** 12
    er += rim_box * 0.70
    eg += rim_box * 0.82
    eb += rim_box * 0.88

    return er, eg, eb


def render_frame(
    yaw_deg: float,
    elevation_deg: float,
    is_topdown: bool = False,
    size: int = SPRITE_SIZE,
    ssaa: int = SSAA_FACTOR,
) -> Image.Image:
    """
    Renders one transparent RGBA frame of the White 4x4 SUV.

    Verified screen-space sign convention (matches `relativeYawDeg = shortestAngleDelta(cameraBearing, puckBearing)`):
      - yaw_deg = 0:    car nose points UP on screen (+Y away from camera); camera sees rear.
      - yaw_deg = +30:  car nose turns RIGHT (clockwise 30 deg); camera sees rear-left 3/4 flank.
      - yaw_deg = -30:  car nose turns LEFT (CCW 30 deg); camera sees rear-right 3/4 flank.
      - yaw_deg = +90:  car nose points RIGHT; camera sees full left profile.
      - yaw_deg = 180:  car nose points DOWN toward camera; camera sees front grille & headlights.
    """
    w = size * ssaa
    h = size * ssaa

    yaw_rad = math.radians(yaw_deg)
    elev_rad = math.radians(elevation_deg)
    horiz = math.cos(elev_rad)

    # Positive yaw_deg -> car turns clockwise (+X / right on screen) ->
    # camera orbits counter-clockwise to (+sin(yaw), -cos(yaw)) so nose (+Y) projects RIGHT!
    cam_dir_x = math.sin(yaw_rad) * horiz
    cam_dir_y = -math.cos(yaw_rad) * horiz
    cam_dir_z = math.sin(elev_rad)

    if is_topdown:
        dist = 14.0
        fov_scale = 0.215  # Crisp ~78% fill overhead
        center_px_y = 0.5 * h
    elif elevation_deg > 50.0:
        # Bird's-Eye Approach (MapLibre tilt 25 deg -> 65 deg elevation)
        dist = 11.2
        fov_scale = 0.265
        center_px_y = (GROUND_CENTER_Y_3D / float(SPRITE_SIZE)) * h
    else:
        # Chase 3D (lowered 38 deg rear stance -> 26 deg camera elevation so rear tires touch ground cleanly)
        dist = 10.0
        fov_scale = 0.272
        center_px_y = (GROUND_CENTER_Y_3D / float(SPRITE_SIZE)) * h

    cam_pos = np.array([cam_dir_x * dist, cam_dir_y * dist, cam_dir_z * dist], dtype=np.float32)
    look_at = np.array([0.0, 0.0, 0.0], dtype=np.float32)

    fwd = look_at - cam_pos
    fwd /= np.linalg.norm(fwd)

    if elevation_deg > 85.0:
        world_up = np.array([-math.sin(yaw_rad), math.cos(yaw_rad), 0.0], dtype=np.float32)
    else:
        world_up = np.array([0.0, 0.0, 1.0], dtype=np.float32)

    right = np.cross(fwd, world_up)
    right /= np.linalg.norm(right)
    up = np.cross(right, fwd)
    up /= np.linalg.norm(up)

    xs = (np.arange(w, dtype=np.float32) + 0.5 - 0.5 * w) / (0.5 * w)
    ys = (center_px_y - (np.arange(h, dtype=np.float32) + 0.5)) / (0.5 * h)
    uu, vv = np.meshgrid(xs, ys)

    rdx = fwd[0] + right[0] * (uu * fov_scale) + up[0] * (vv * fov_scale)
    rdy = fwd[1] + right[1] * (uu * fov_scale) + up[1] * (vv * fov_scale)
    rdz = fwd[2] + right[2] * (uu * fov_scale) + up[2] * (vv * fov_scale)
    inv_len = 1.0 / np.sqrt(rdx * rdx + rdy * rdy + rdz * rdz)
    rdx *= inv_len
    rdy *= inv_len
    rdz *= inv_len

    # Fast bounding-sphere culling (center (0, 0, 0.90), radius 2.75m)
    ocx = cam_pos[0]
    ocy = cam_pos[1]
    ocz = cam_pos[2] - 0.90
    b_proj = ocx * rdx + ocy * rdy + ocz * rdz
    c_val = ocx * ocx + ocy * ocy + ocz * ocz - (2.75 * 2.75)
    disc = b_proj * b_proj - c_val
    active_mask = disc >= 0.0

    rgba = np.zeros((h, w, 4), dtype=np.float32)
    if not np.any(active_mask):
        return Image.fromarray((rgba * 255).astype(np.uint8), mode="RGBA").resize((size, size), Image.Resampling.LANCZOS)

    idx = np.flatnonzero(active_mask)
    dx = rdx.ravel()[idx]
    dy = rdy.ravel()[idx]
    dz = rdz.ravel()[idx]
    b_act = b_proj.ravel()[idx]
    sqrt_d = np.sqrt(np.maximum(disc.ravel()[idx], 0.0))

    t_near = np.maximum(-b_act - sqrt_d, 0.1)
    t_far = -b_act + sqrt_d

    t = t_near.copy()
    hit = np.zeros(idx.shape[0], dtype=bool)
    alive = np.ones(idx.shape[0], dtype=bool)

    for _ in range(68):
        if not np.any(alive):
            break
        ai = np.flatnonzero(alive)
        px = cam_pos[0] + dx[ai] * t[ai]
        py = cam_pos[1] + dy[ai] * t[ai]
        pz = cam_pos[2] + dz[ai] * t[ai]
        d, _ = evaluate_suv_sdf(px, py, pz, need_material=False)
        newly_hit = d < 0.0020
        if np.any(newly_hit):
            hit_sub = ai[newly_hit]
            hit[hit_sub] = True
            alive[hit_sub] = False
        still = ~newly_hit
        if np.any(still):
            st_sub = ai[still]
            t[st_sub] += d[still] * 0.90
            alive[st_sub] = t[st_sub] <= t_far[st_sub]

    hit_local = np.flatnonzero(hit)
    if hit_local.size == 0:
        return Image.fromarray((rgba * 255).astype(np.uint8), mode="RGBA").resize((size, size), Image.Resampling.LANCZOS)

    hx = cam_pos[0] + dx[hit_local] * t[hit_local]
    hy = cam_pos[1] + dy[hit_local] * t[hit_local]
    hz = cam_pos[2] + dz[hit_local] * t[hit_local]
    vdx = -dx[hit_local]
    vdy = -dy[hit_local]
    vdz = -dz[hit_local]

    _, mat = evaluate_suv_sdf(hx, hy, hz, need_material=True)
    nx, ny, nz = estimate_normals(hx, hy, hz)
    ao = compute_ao(hx, hy, hz, nx, ny, nz)

    # Studio 3-point lighting anchored to camera rig for uniform luxury shine across all 36 angles
    key_l = (-right * 0.48 + up * 0.66 - fwd * 0.58)
    key_l /= np.linalg.norm(key_l)
    fill_l = (right * 0.70 + up * 0.42 - fwd * 0.57)
    fill_l /= np.linalg.norm(fill_l)

    sh_key = compute_soft_shadow(hx, hy, hz, float(key_l[0]), float(key_l[1]), float(key_l[2]))

    ndotl_key = np.maximum(nx * key_l[0] + ny * key_l[1] + nz * key_l[2], 0.0)
    ndotl_fill = np.maximum(nx * fill_l[0] + ny * fill_l[1] + nz * fill_l[2], 0.0)
    ndotv = np.maximum(nx * vdx + ny * vdy + nz * vdz, 0.0)

    hkx, hky, hkz = key_l[0] + vdx, key_l[1] + vdy, key_l[2] + vdz
    hk_inv = 1.0 / np.maximum(np.sqrt(hkx * hkx + hky * hky + hkz * hkz), 1e-6)
    ndoth_key = np.maximum((nx * hkx + ny * hky + nz * hkz) * hk_inv, 0.0)

    hfx, hfy, hfz = fill_l[0] + vdx, fill_l[1] + vdy, fill_l[2] + vdz
    hf_inv = 1.0 / np.maximum(np.sqrt(hfx * hfx + hfy * hfy + hfz * hfz), 1e-6)
    ndoth_fill = np.maximum((nx * hfx + ny * hfy + nz * hfz) * hf_inv, 0.0)

    rdotn = 2.0 * (nx * vdx + ny * vdy + nz * vdz)
    refx = rdotn * nx - vdx
    refy = rdotn * ny - vdy
    refz = rdotn * nz - vdz
    env_r, env_g, env_b = sample_studio_env(refx, refy, refz)

    fresnel = (1.0 - ndotv) ** 4.0

    cr = np.zeros_like(hx)
    cg = np.zeros_like(hx)
    cb = np.zeros_like(hx)

    # 1. Pearl White Metallic Clearcoat Paint
    door_seam = (
        np.exp(-((hy - 0.58) / 0.014) ** 2)
        + np.exp(-((hy + 0.16) / 0.014) ** 2)
        + np.exp(-((hy + 1.04) / 0.014) ** 2)
    ) * ((hz > 0.36) & (hz < 1.12) & (np.abs(hx) > 0.80))
    hood_seam = np.exp(-((hy - 0.90) / 0.016) ** 2) * (hz > 0.92) * (np.abs(hx) < 0.84)
    roof_ribs = (
        np.exp(-((np.abs(hx) - 0.19) / 0.028) ** 2)
        + np.exp(-((np.abs(hx) - 0.38) / 0.028) ** 2)
    ) * (hz > 1.74) * (hy < -0.94) * (hy > -1.72)
    seam_shade = np.clip(1.0 - 0.26 * np.minimum(door_seam + hood_seam, 1.0) - 0.07 * roof_ribs, 0.70, 1.0)

    # Rich pearl shading with slight warm-ivory key & cool-slate shadow depth
    diff_term = (0.34 + 0.62 * ndotl_key * sh_key + 0.20 * ndotl_fill) * ao
    paint_r = 0.93 * diff_term * seam_shade + env_r * (0.14 + 0.28 * fresnel) + (ndoth_key ** 56) * 0.55 * sh_key + (ndoth_fill ** 24) * 0.14
    paint_g = 0.94 * diff_term * seam_shade + env_g * (0.14 + 0.28 * fresnel) + (ndoth_key ** 56) * 0.55 * sh_key + (ndoth_fill ** 24) * 0.14
    paint_b = 0.92 * diff_term * seam_shade + env_b * (0.15 + 0.30 * fresnel) + (ndoth_key ** 56) * 0.52 * sh_key + (ndoth_fill ** 24) * 0.15

    # 2. Deep Obsidian-Tinted Automotive Glass (high contrast against white body!)
    glass_diag = np.exp(-((refx * 0.55 + refy * 0.35 - refz * 0.75 + 0.25) / 0.18) ** 2) * 0.42
    glass_refl = 0.09 + 0.42 * fresnel
    glass_r = 0.016 * ao + env_r * glass_refl * 0.48 + glass_diag * 0.52 + (ndoth_key ** 110) * 0.85 * sh_key
    glass_g = 0.028 * ao + env_g * glass_refl * 0.54 + glass_diag * 0.58 + (ndoth_key ** 110) * 0.88 * sh_key
    glass_b = 0.032 * ao + env_b * glass_refl * 0.58 + glass_diag * 0.62 + (ndoth_key ** 110) * 0.88 * sh_key

    # 3. Satin Charcoal Trim, Wheel-Arch Cladding & Roof Rails
    trim_d = (0.20 + 0.48 * ndotl_key * sh_key + 0.16 * ndotl_fill) * ao
    trim_r = 0.065 * trim_d + (ndoth_key ** 22) * 0.14 + env_r * 0.06 * fresnel
    trim_g = 0.075 * trim_d + (ndoth_key ** 22) * 0.14 + env_g * 0.06 * fresnel
    trim_b = 0.078 * trim_d + (ndoth_key ** 22) * 0.14 + env_b * 0.06 * fresnel

    # 4. Brushed Chrome / Bright Silver Trim
    chr_r = 0.34 * ao + env_r * 0.78 + (ndoth_key ** 72) * 0.75
    chr_g = 0.35 * ao + env_g * 0.80 + (ndoth_key ** 72) * 0.75
    chr_b = 0.37 * ao + env_b * 0.82 + (ndoth_key ** 72) * 0.75

    # 5. Deep Rubber Tires
    tire_d = (0.22 + 0.42 * ndotl_key * sh_key + 0.16 * ndotl_fill) * ao
    tire_r = 0.055 * tire_d + (ndoth_key ** 12) * 0.05
    tire_g = 0.060 * tire_d + (ndoth_key ** 12) * 0.05
    tire_b = 0.062 * tire_d + (ndoth_key ** 12) * 0.05

    # 6. Crisp 5-Twin-Spoke Brushed Silver Alloy Wheels
    wy_local = np.where(hy >= 0.0, hy - 1.34, hy + 1.32)
    wz_local = hz - 0.405
    wr = np.sqrt(wy_local * wy_local + wz_local * wz_local)
    wang = np.arctan2(wz_local, wy_local)
    spokes = 0.5 + 0.5 * np.cos(5.0 * wang)
    rim_ring = (wr > 0.195) | (wr < 0.062)
    spoke_bright = np.where(rim_ring, 0.95, 0.14 + 0.82 * (spokes ** 1.4))
    alloy_r = spoke_bright * (0.45 * ao + env_r * 0.65 + (ndoth_key ** 44) * 0.65)
    alloy_g = spoke_bright * (0.46 * ao + env_g * 0.68 + (ndoth_key ** 44) * 0.65)
    alloy_b = spoke_bright * (0.48 * ao + env_b * 0.70 + (ndoth_key ** 44) * 0.68)

    # 7. Crisp Ice-White Emissive LED Headlights
    hl_r = np.full_like(hx, 1.35)
    hl_g = np.full_like(hx, 1.42)
    hl_b = np.full_like(hx, 1.55)

    # 8. Glossy Deep Ruby Taillight Housing
    th_d = (0.25 + 0.50 * ndotl_key * sh_key) * ao
    th_r = 0.48 * th_d + 0.18 + (ndoth_key ** 64) * 0.45
    th_g = 0.025 * th_d + (ndoth_key ** 64) * 0.25
    th_b = 0.025 * th_d + (ndoth_key ** 64) * 0.25

    # 9. Vivid Saturated Crimson LED Taillights (bypasses white-out desaturation!)
    tl_r = np.full_like(hx, 1.65)
    tl_g = np.full_like(hx, 0.04)
    tl_b = np.full_like(hx, 0.03)

    # 10. Satin Metallic Skid Plates
    sk_d = (0.28 + 0.55 * ndotl_key * sh_key + 0.20 * ndotl_fill) * ao
    sk_r = 0.50 * sk_d + env_r * 0.28
    sk_g = 0.52 * sk_d + env_g * 0.29
    sk_b = 0.54 * sk_d + env_b * 0.30

    for mid, rr, gg, bb in (
        (MAT_PAINT, paint_r, paint_g, paint_b),
        (MAT_GLASS, glass_r, glass_g, glass_b),
        (MAT_TRIM_DARK, trim_r, trim_g, trim_b),
        (MAT_CHROME, chr_r, chr_g, chr_b),
        (MAT_TIRE, tire_r, tire_g, tire_b),
        (MAT_ALLOY, alloy_r, alloy_g, alloy_b),
        (MAT_HEADLIGHT, hl_r, hl_g, hl_b),
        (MAT_TAIL_HOUSING, th_r, th_g, th_b),
        (MAT_TAILLIGHT, tl_r, tl_g, tl_b),
        (MAT_SKID, sk_r, sk_g, sk_b),
    ):
        m = mat == mid
        cr = np.where(m, rr, cr)
        cg = np.where(m, gg, cg)
        cb = np.where(m, bb, cb)

    # Filmic tone-mapping preserving vivid red LED saturation
    def tonemap(x: np.ndarray) -> np.ndarray:
        x = np.maximum(x, 0.0)
        mapped = (x * (2.51 * x + 0.03)) / (x * (2.43 * x + 0.59) + 0.14)
        return np.clip(mapped, 0.0, 1.0) ** (1.0 / 2.2)

    edge_def = 1.0 - 0.16 * ((1.0 - ndotv) ** 4.5) * (mat == MAT_PAINT)
    out_r = tonemap(cr * edge_def)
    out_g = tonemap(cg * edge_def)
    out_b = tonemap(cb * edge_def)

    # Keep emissive crimson LEDs rich and punchy
    is_emissive_tl = mat == MAT_TAILLIGHT
    out_r = np.where(is_emissive_tl, 0.98, out_r)
    out_g = np.where(is_emissive_tl, 0.14, out_g)
    out_b = np.where(is_emissive_tl, 0.12, out_b)

    flat_rgba = rgba.reshape(-1, 4)
    hit_global = idx[hit_local]
    flat_rgba[hit_global, 0] = out_r
    flat_rgba[hit_global, 1] = out_g
    flat_rgba[hit_global, 2] = out_b
    flat_rgba[hit_global, 3] = 1.0

    img_hi = Image.fromarray(np.clip(rgba * 255.0 + 0.5, 0, 255).astype(np.uint8), mode="RGBA")
    return img_hi.resize((size, size), Image.Resampling.LANCZOS)


def render_contact_shadow(size: int = SPRITE_SIZE) -> Image.Image:
    """
    Renders a soft elliptical wheel-base contact shadow aligned north-up (length along Y,
    width along X) for MapLibre ICON_PITCH_ALIGNMENT_MAP + ICON_ROTATION_ALIGNMENT_MAP.
    """
    xs = (np.arange(size, dtype=np.float32) + 0.5 - 0.5 * size) / (0.5 * size)
    ys = (np.arange(size, dtype=np.float32) + 0.5 - 0.5 * size) / (0.5 * size)
    xx, yy = np.meshgrid(xs, ys)

    r_outer = np.sqrt((xx / 0.48) ** 2 + (yy / 0.84) ** 2)
    r_core = np.sqrt((xx / 0.36) ** 2 + (yy / 0.68) ** 2)

    # Deepened contact core (alpha ~0.60) feathering smoothly to 0 so the SUV looks firmly planted over #1FD199 route
    penumbra = np.exp(-2.6 * (r_outer ** 2)) * 0.38
    core = np.exp(-2.9 * (r_core ** 2)) * 0.60
    tire_ao = np.zeros_like(xx)
    for wx in (-0.27, 0.27):
        for wy in (-0.39, 0.39):
            d2 = ((xx - wx) / 0.12) ** 2 + ((yy - wy) / 0.16) ** 2
            tire_ao += np.exp(-2.1 * d2) * 0.24

    alpha = np.clip(penumbra + core + tire_ao, 0.0, 0.86)
    edge_fade = np.clip(1.0 - np.maximum(np.abs(xx), np.abs(yy)) ** 6, 0.0, 1.0)
    alpha *= edge_fade

    rgba = np.zeros((size, size, 4), dtype=np.uint8)
    rgba[..., 0] = 4
    rgba[..., 1] = 16
    rgba[..., 2] = 13
    rgba[..., 3] = np.clip(alpha * 255.0 + 0.5, 0, 255).astype(np.uint8)
    return Image.fromarray(rgba, mode="RGBA")


def yaw_file_tag(deg: int) -> str:
    if deg == 0:
        return "0"
    if deg > 0:
        return f"p{deg}"
    return f"m{abs(deg)}"


def build_contact_sheet(
    out_dir: Path,
    preview_path: Path,
    shadow_img: Image.Image,
) -> None:
    """
    Creates an untracked QA contact sheet PNG showing key angles over SahlMaps'
    #091E18 dark road + #1FD199 emerald route backdrop with grounded shadow.
    """
    tiles = [
        ("Chase -30 deg (Left Turn)", f"chase_{yaw_file_tag(-30)}.webp", -30, 55.0),
        ("Chase -15 deg", f"chase_{yaw_file_tag(-15)}.webp", -15, 55.0),
        ("Chase 0 deg (Straight)", f"chase_{yaw_file_tag(0)}.webp", 0, 55.0),
        ("Chase +15 deg", f"chase_{yaw_file_tag(15)}.webp", 15, 55.0),
        ("Chase +30 deg (Right Turn)", f"chase_{yaw_file_tag(30)}.webp", 30, 55.0),
        ("Chase +90 deg (Right Profile)", f"chase_{yaw_file_tag(90)}.webp", 90, 55.0),
        ("Bird's-Eye 25 deg (+20)", f"birdseye_{yaw_file_tag(20)}.webp", 20, 25.0),
        ("Top-Down 0 deg", "topdown.webp", 0, 0.0),
    ]

    cols, rows = 4, 2
    tile_w, tile_h = 220, 240
    pad = 16
    sheet_w = cols * tile_w + (cols + 1) * pad
    sheet_h = rows * tile_h + (rows + 1) * pad + 44

    sheet = Image.new("RGBA", (sheet_w, sheet_h), (9, 30, 24, 255))
    draw = ImageDraw.Draw(sheet)
    draw.text(
        (pad, 14),
        "SahlMaps White 4x4 2.5D Turntable QA - Chase (55 deg tilt), Bird's-Eye (25 deg), Top-Down (0 deg)",
        fill=(229, 188, 84, 255),
    )

    for idx, (label, fname, yaw, tilt) in enumerate(tiles):
        col = idx % cols
        row = idx // cols
        x0 = pad + col * (tile_w + pad)
        y0 = 44 + pad + row * (tile_h + pad)

        tile = Image.new("RGBA", (tile_w, tile_h), (9, 30, 24, 255))
        td = ImageDraw.Draw(tile)
        td.rectangle([tile_w // 2 - 58, 0, tile_w // 2 + 58, tile_h - 32], fill=(18, 42, 34, 255))
        td.rectangle([tile_w // 2 - 14, 0, tile_w // 2 + 14, tile_h - 32], fill=(7, 26, 21, 255))
        td.rectangle([tile_w // 2 - 10, 0, tile_w // 2 + 10, tile_h - 32], fill=(31, 209, 153, 255))

        # PIL rotate() is CCW-positive, while MapLibre bearing/yaw is CW-positive -> rotate(-yaw)
        sh_rot = shadow_img.rotate(-yaw, resample=Image.Resampling.BICUBIC, expand=False)
        cos_tilt = max(0.35, math.cos(math.radians(tilt)))
        sh_h = max(16, int(round(sh_rot.height * cos_tilt)))
        sh_persp = sh_rot.resize((sh_rot.width, sh_h), Image.Resampling.LANCZOS)

        cx = tile_w // 2
        anchor_y = (tile_h - 32) // 2 + (14 if tilt >= 15.0 else 0)
        tile.alpha_composite(sh_persp, (cx - sh_persp.width // 2, anchor_y - sh_persp.height // 2))

        car_img = Image.open(out_dir / fname).convert("RGBA")
        if tilt >= 15.0:
            car_y = anchor_y - GROUND_CENTER_Y_3D
        else:
            car_y = anchor_y - car_img.height // 2
        tile.alpha_composite(car_img, (cx - car_img.width // 2, car_y))

        td.rectangle([0, tile_h - 32, tile_w, tile_h], fill=(7, 22, 18, 255))
        td.rectangle([0, 0, tile_w - 1, tile_h - 1], outline=(35, 76, 62, 255), width=1)
        td.text((10, tile_h - 23), label, fill=(240, 238, 230, 255))

        sheet.alpha_composite(tile, (x0, y0))

    preview_path.parent.mkdir(parents=True, exist_ok=True)
    sheet.save(preview_path, "PNG")


def main() -> None:
    parser = argparse.ArgumentParser(description="Render SahlMaps 2.5D vehicle turntable assets.")
    parser.add_argument(
        "--out-dir",
        type=Path,
        default=Path("app/src/main/assets/vehicles/white_4x4"),
        help="Output directory for 144x144 WebP turntable frames.",
    )
    parser.add_argument(
        "--preview",
        type=Path,
        default=Path("artifacts/white_4x4_turntable_preview.png"),
        help="Output path for untracked QA contact sheet PNG.",
    )
    parser.add_argument("--ssaa", type=int, default=SSAA_FACTOR, help="Supersampling factor (default: 2).")
    args = parser.parse_args()

    out_dir: Path = args.out_dir
    out_dir.mkdir(parents=True, exist_ok=True)

    t0 = time.time()
    done = 0

    for yaw in CHASE_YAW_ANGLES:
        img = render_frame(yaw_deg=float(yaw), elevation_deg=26.0, is_topdown=False, ssaa=args.ssaa)
        img.save(out_dir / f"chase_{yaw_file_tag(yaw)}.webp", "WEBP", quality=92, method=6)
        done += 1

    for yaw in BIRDSEYE_YAW_ANGLES:
        img = render_frame(yaw_deg=float(yaw), elevation_deg=65.0, is_topdown=False, ssaa=args.ssaa)
        img.save(out_dir / f"birdseye_{yaw_file_tag(yaw)}.webp", "WEBP", quality=92, method=6)
        done += 1

    topdown = render_frame(yaw_deg=0.0, elevation_deg=90.0, is_topdown=True, ssaa=args.ssaa)
    topdown.save(out_dir / "topdown.webp", "WEBP", quality=94, method=6)
    done += 1

    shadow = render_contact_shadow(SPRITE_SIZE)
    shadow.save(out_dir / "shadow.webp", "WEBP", quality=92, method=6)

    build_contact_sheet(out_dir, args.preview, shadow)

    elapsed = time.time() - t0
    total_bytes = sum(p.stat().st_size for p in out_dir.glob("*.webp"))
    print(
        f"Rendered {done} turntable frames + shadow.webp into {out_dir} "
        f"({total_bytes / 1024.0:.1f} KB total) in {elapsed:.1f}s; preview -> {args.preview}"
    )


if __name__ == "__main__":
    main()
