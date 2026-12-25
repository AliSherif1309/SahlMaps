#!/usr/bin/env python3
"""
Offline reproducible flagship 3D turntable renderer for the SahlMaps 2.5D vehicle fleet.

Renders physically-inspired ray-marched smooth-SDF vehicles with supersampled
anti-aliasing (default 4x SSAA: 576x576 -> Lanczos 144x144 WebP, q=88), clearcoat
metallic studio paint, dark-tinted glass with softbox sky reflections, crisp body
creases, side mirrors, tucked wheels with 5-twin-spoke alloy rims, ice-white LED
headlights, and unmistakable glowing crimson LED taillights.

Restores the clean v2.39 elevated chase-camera perspective (35 deg elevation matching
MapLibre's 55 deg tilted navigation camera) with balanced rear proportions and
symmetrically tucked wheels.

Fleet (6 distinct silhouettes matching VehiclePuckStyle):
  - white_4x4     : Pearl White Luxury 4x4 SUV (Land Cruiser 300-inspired)
  - pearl_sedan   : Pearl Silver-White Executive Sedan (sleek panoramic saloon)
  - qatar_maroon  : Qatar Maroon Sport Coupe (muscular 2-door fastback)
  - desert_gold   : Desert Gold Luxury 4x4 SUV (Range Rover floating-roof silhouette)
  - apex_gt       : Apex GT Orange Supercar (ultra-low wide sculpted GT)
  - stealth_gold  : Stealth Gold Performance SUV (satin obsidian + brushed gold accents)

Outputs into app/src/main/assets/vehicles/<key>/:
  - Chase 3D band (35 deg elevation): 36 WebP frames (144x144)
      5-degree steps across -45..+45 deg, 15-degree steps across the rest of 360 deg.
  - Bird's-Eye Approach band (65 deg elevation): 18 WebP frames (144x144)
      20-degree steps across 360 deg.
  - 2D Top-Down band (90 deg elevation): 1 WebP frame (144x144).
  - Grounded Contact Shadow: shadow.webp (144x144) aligned north-up for MAP rotation.

Also saves a dual dark/light navigation road contact sheet at tools/vehicle_preview_sheet.png
showing every vehicle at yaw = 0, 30, 90, 180 deg with grounded contact shadows.
"""

from __future__ import annotations

import argparse
import math
import os
import time
from concurrent.futures import ProcessPoolExecutor
from dataclasses import dataclass
from pathlib import Path
from typing import Dict, List, Tuple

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
DEFAULT_SSAA = 4       # 576x576 -> Lanczos 144x144
DEFAULT_QUALITY = 88   # Lean ~180-240 KB per vehicle pack

# Ground-contact center pixel in 144x144 sprite for 3D Chase & Bird's-Eye bands.
# Paired with MapLibre ICON_ANCHOR_BOTTOM + iconOffset = [0, SPRITE_SIZE - GROUND_CENTER_Y_3D]
# so tires rest dead-center on LYR_USER_SHADOW at every zoom and scale with zero vertical hop.
GROUND_CENTER_Y_3D = 92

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
MAT_GOLD_ACCENT = 11


@dataclass(frozen=True)
class VehicleSpec:
    key: str
    display_name: str
    archetype: str  # "suv_tall", "suv_sleek", "sedan", "coupe", "supercar", "suv_perf"

    # Hull dimensions (meters; +Y front, -Y rear, +X right, +Z up)
    body_half_w: float
    body_half_len: float
    body_z_bot: float
    body_z_top: float
    front_lift: float
    rear_lift: float
    plan_curve_4: float
    nose_taper: float
    rear_taper: float
    side_barrel: float
    upper_tumble: float
    door_sculpt: float
    hood_start_y: float
    hood_drop: float
    hood_crown: float
    hood_valley_depth: float
    rear_shoulder_drop: float
    hull_round: float

    # Fenders & haunches
    axle_front_y: float
    axle_rear_y: float
    fender_x: float
    fender_z: float
    fender_r: float
    fender_half_len: float
    rear_haunch_flare: float

    # Greenhouse / cabin
    cab_base_z: float
    cab_height: float
    cab_half_w: float
    cab_tumble: float
    cab_front_y: float
    cab_front_rake: float
    cab_rear_y: float
    cab_rear_rake: float
    cab_plan_taper_f: float
    cab_plan_taper_r: float
    roof_crown: float
    cab_hz: float
    cab_round: float
    cab_blend: float
    full_glass_roof: bool
    has_roof_rails: bool
    has_running_boards: bool
    has_spoiler: bool
    spoiler_y: float
    spoiler_z: float
    spoiler_half_w: float
    spoiler_half_len: float
    has_shark_fin: bool
    fin_y: float
    fin_z: float
    has_skid_plates: bool

    # Wheels (symmetrically tucked inside wheel wells)
    wheel_z: float
    tire_x: float
    tire_r: float
    tire_half_len: float
    rim_x: float
    rim_r: float
    rim_half_len: float

    # Glass projection limits
    ws_z_min: float
    ws_z_max: float
    ws_y_min: float
    ws_y_max: float
    rg_z_min: float
    rg_z_max: float
    rg_y_min: float
    rg_y_max: float
    sg_z_min: float
    sg_z_max: float
    sg_y_min: float
    sg_y_max: float
    sr_y_min: float
    sr_y_max: float
    sr_half_w: float
    floating_d_pillar: bool
    black_roof_pillars: bool

    # Lights & mirrors
    mirror_x: float
    mirror_y: float
    mirror_z: float
    hl_x: float
    hl_y: float
    hl_z: float
    hl_w: float
    tl_x: float
    tl_y: float
    tl_z: float
    tl_bar_w: float
    tl_bar_y: float
    tl_bar_z: float
    tl_bar_h: float
    brake_high_y: float
    brake_high_z: float

    # Paint PBR parameters
    paint_rgb: Tuple[float, float, float]
    paint_spec_pow: float
    paint_spec_gain: float
    paint_env_base: float
    paint_env_fresnel: float
    paint_diff_base: float
    paint_diff_key: float
    paint_diff_fill: float
    paint_is_satin: bool
    paint_edge_dark: float
    gold_accents: bool
    bright_trim_is_gold: bool
    rim_gold_ring: bool
    rim_is_dark: bool

    # Shadow footprint
    shadow_rx_outer: float
    shadow_ry_outer: float
    shadow_rx_core: float
    shadow_ry_core: float
    shadow_tire_x: float
    shadow_tire_y: float
    shadow_core_alpha: float

    # Framing tweak (keep close across fleet so sizes feel balanced on road)
    fov_chase: float = 0.275
    fov_birdseye: float = 0.265
    fov_topdown: float = 0.215
    cam_dist_chase: float = 10.2
    cam_dist_birdseye: float = 11.2
    cam_dist_topdown: float = 14.0
    bound_center_z: float = 0.90
    bound_radius: float = 2.85


FLEET_SPECS: Dict[str, VehicleSpec] = {
    # 1. Pearl White Luxury 4x4 SUV (Clean v2.39 Land Cruiser 300 proportions!)
    "white_4x4": VehicleSpec(
        key="white_4x4",
        display_name="White 4x4 (3D)",
        archetype="suv_tall",
        body_half_w=0.99,
        body_half_len=2.12,
        body_z_bot=0.29,
        body_z_top=1.13,
        front_lift=0.11,
        rear_lift=0.10,
        plan_curve_4=0.16,
        nose_taper=0.14,
        rear_taper=0.11,
        side_barrel=0.045,
        upper_tumble=0.06,
        door_sculpt=0.032,
        hood_start_y=0.80,
        hood_drop=0.17,
        hood_crown=0.035,
        hood_valley_depth=0.036,
        rear_shoulder_drop=0.055,
        hull_round=0.16,
        axle_front_y=1.34,
        axle_rear_y=1.32,
        fender_x=0.86,
        fender_z=0.43,
        fender_r=0.49,
        fender_half_len=0.13,
        rear_haunch_flare=0.0,
        cab_base_z=1.05,
        cab_height=0.78,
        cab_half_w=0.905,
        cab_tumble=0.185,
        cab_front_y=0.98,
        cab_front_rake=0.58,
        cab_rear_y=-2.06,
        cab_rear_rake=0.34,
        cab_plan_taper_f=0.075,
        cab_plan_taper_r=0.065,
        roof_crown=0.045,
        cab_hz=0.31,
        cab_round=0.115,
        cab_blend=0.085,
        full_glass_roof=False,
        has_roof_rails=True,
        has_running_boards=True,
        has_spoiler=True,
        spoiler_y=-1.84,
        spoiler_z=1.79,
        spoiler_half_w=0.64,
        spoiler_half_len=0.14,
        has_shark_fin=True,
        fin_y=-1.38,
        fin_z=1.86,
        has_skid_plates=True,
        wheel_z=0.405,
        tire_x=0.84,
        tire_r=0.355,
        tire_half_len=0.115,
        rim_x=0.91,
        rim_r=0.245,
        rim_half_len=0.085,
        ws_z_min=1.13,
        ws_z_max=1.72,
        ws_y_min=0.28,
        ws_y_max=1.05,
        rg_z_min=1.18,
        rg_z_max=1.70,
        rg_y_min=-2.20,
        rg_y_max=-1.60,
        sg_z_min=1.15,
        sg_z_max=1.69,
        sg_y_min=-1.78,
        sg_y_max=0.62,
        sr_y_min=-0.92,
        sr_y_max=0.24,
        sr_half_w=0.47,
        floating_d_pillar=True,
        black_roof_pillars=False,
        mirror_x=1.07,
        mirror_y=0.50,
        mirror_z=1.17,
        hl_x=0.66,
        hl_y=2.17,
        hl_z=0.89,
        hl_w=0.16,
        tl_x=0.64,
        tl_y=-2.12,
        tl_z=0.93,
        tl_bar_w=0.72,
        tl_bar_y=-2.18,
        tl_bar_z=0.935,
        tl_bar_h=0.028,
        brake_high_y=-1.95,
        brake_high_z=1.795,
    # 1. Pearl White Luxury 4x4 SUV (Clean v2.39 Land Cruiser 300 proportions!)
        paint_rgb=(0.82, 0.83, 0.80),
        paint_spec_pow=62.0,
        paint_spec_gain=0.45,
        paint_env_base=0.06,
        paint_env_fresnel=0.22,
        paint_diff_base=0.34,
        paint_diff_key=0.68,
        paint_diff_fill=0.20,
        paint_is_satin=False,
        paint_edge_dark=0.18,
        gold_accents=False,
        bright_trim_is_gold=False,
        rim_gold_ring=False,
        rim_is_dark=False,
        shadow_rx_outer=0.46,
        shadow_ry_outer=0.82,
        shadow_rx_core=0.34,
        shadow_ry_core=0.66,
        shadow_tire_x=0.25,
        shadow_tire_y=0.39,
        shadow_core_alpha=0.52,
    ),

    # 2. Pearl Silver-White Executive Sedan (sleek low saloon + full panoramic glass roof)
    "pearl_sedan": VehicleSpec(
        key="pearl_sedan",
        display_name="Pearl Sedan",
        archetype="sedan",
        body_half_w=0.94,
        body_half_len=2.18,
        body_z_bot=0.20,
        body_z_top=0.94,
        front_lift=0.06,
        rear_lift=0.07,
        plan_curve_4=0.18,
        nose_taper=0.21,
        rear_taper=0.18,
        side_barrel=0.055,
        upper_tumble=0.075,
        door_sculpt=0.036,
        hood_start_y=0.62,
        hood_drop=0.22,
        hood_crown=0.045,
        hood_valley_depth=0.020,
        rear_shoulder_drop=0.07,
        hull_round=0.15,
        axle_front_y=1.38,
        axle_rear_y=1.36,
        fender_x=0.81,
        fender_z=0.36,
        fender_r=0.44,
        fender_half_len=0.125,
        rear_haunch_flare=0.02,
        cab_base_z=0.88,
        cab_height=0.54,
        cab_half_w=0.84,
        cab_tumble=0.22,
        cab_front_y=0.86,
        cab_front_rake=0.72,
        cab_rear_y=-1.68,
        cab_rear_rake=0.70,
        cab_plan_taper_f=0.095,
        cab_plan_taper_r=0.095,
        roof_crown=0.050,
        cab_hz=0.22,
        cab_round=0.11,
        cab_blend=0.095,
        full_glass_roof=True,
        has_roof_rails=False,
        has_running_boards=False,
        has_spoiler=False,
        spoiler_y=-2.02,
        spoiler_z=0.96,
        spoiler_half_w=0.54,
        spoiler_half_len=0.08,
        has_shark_fin=True,
        fin_y=-1.18,
        fin_z=1.45,
        has_skid_plates=False,
        wheel_z=0.34,
        tire_x=0.80,
        tire_r=0.305,
        tire_half_len=0.11,
        rim_x=0.87,
        rim_r=0.215,
        rim_half_len=0.08,
        ws_z_min=0.93,
        ws_z_max=1.38,
        ws_y_min=0.14,
        ws_y_max=0.96,
        rg_z_min=0.95,
        rg_z_max=1.37,
        rg_y_min=-1.78,
        rg_y_max=-0.92,
        sg_z_min=0.94,
        sg_z_max=1.35,
        sg_y_min=-1.45,
        sg_y_max=0.55,
        sr_y_min=-0.95,
        sr_y_max=0.25,
        sr_half_w=0.53,
        floating_d_pillar=False,
        black_roof_pillars=False,
        mirror_x=1.02,
        mirror_y=0.45,
        mirror_z=0.96,
        hl_x=0.61,
        hl_y=2.16,
        hl_z=0.68,
        hl_w=0.18,
        tl_x=0.58,
        tl_y=-2.14,
        tl_z=0.74,
        tl_bar_w=0.68,
        tl_bar_y=-2.21,
        tl_bar_z=0.745,
        tl_bar_h=0.024,
        brake_high_y=-1.38,
        brake_high_z=1.32,
        paint_rgb=(0.64, 0.68, 0.72),
        paint_spec_pow=76.0,
        paint_spec_gain=0.54,
        paint_env_base=0.09,
        paint_env_fresnel=0.26,
        paint_diff_base=0.30,
        paint_diff_key=0.68,
        paint_diff_fill=0.22,
        paint_is_satin=False,
        paint_edge_dark=0.20,
        gold_accents=False,
        bright_trim_is_gold=False,
        rim_gold_ring=False,
        rim_is_dark=False,
        shadow_rx_outer=0.44,
        shadow_ry_outer=0.84,
        shadow_rx_core=0.32,
        shadow_ry_core=0.68,
        shadow_tire_x=0.23,
        shadow_tire_y=0.41,
        shadow_core_alpha=0.50,
        fov_chase=0.268,
        bound_center_z=0.72,
    ),

    # 3. Qatar Maroon Sport Coupe (muscular 2-door fastback, wide rear haunches)
    "qatar_maroon": VehicleSpec(
        key="qatar_maroon",
        display_name="Qatar Maroon",
        archetype="coupe",
        body_half_w=0.98,
        body_half_len=2.12,
        body_z_bot=0.19,
        body_z_top=0.91,
        front_lift=0.05,
        rear_lift=0.06,
        plan_curve_4=0.19,
        nose_taper=0.22,
        rear_taper=0.16,
        side_barrel=0.06,
        upper_tumble=0.085,
        door_sculpt=0.045,
        hood_start_y=0.42,
        hood_drop=0.23,
        hood_crown=0.055,
        hood_valley_depth=0.032,
        rear_shoulder_drop=0.065,
        hull_round=0.15,
        axle_front_y=1.34,
        axle_rear_y=1.30,
        fender_x=0.84,
        fender_z=0.36,
        fender_r=0.445,
        fender_half_len=0.13,
        rear_haunch_flare=0.065,
        cab_base_z=0.85,
        cab_height=0.49,
        cab_half_w=0.82,
        cab_tumble=0.24,
        cab_front_y=0.58,
        cab_front_rake=0.68,
        cab_rear_y=-1.78,
        cab_rear_rake=0.82,
        cab_plan_taper_f=0.11,
        cab_plan_taper_r=0.13,
        roof_crown=0.048,
        cab_hz=0.20,
        cab_round=0.115,
        cab_blend=0.10,
        full_glass_roof=True,
        has_roof_rails=False,
        has_running_boards=False,
        has_spoiler=True,
        spoiler_y=-2.02,
        spoiler_z=0.915,
        spoiler_half_w=0.60,
        spoiler_half_len=0.09,
        has_shark_fin=False,
        fin_y=-1.20,
        fin_z=1.36,
        has_skid_plates=False,
        wheel_z=0.34,
        tire_x=0.83,
        tire_r=0.31,
        tire_half_len=0.115,
        rim_x=0.90,
        rim_r=0.22,
        rim_half_len=0.082,
        ws_z_min=0.90,
        ws_z_max=1.30,
        ws_y_min=-0.05,
        ws_y_max=0.66,
        rg_z_min=0.91,
        rg_z_max=1.30,
        rg_y_min=-1.82,
        rg_y_max=-0.92,
        sg_z_min=0.91,
        sg_z_max=1.28,
        sg_y_min=-1.35,
        sg_y_max=0.36,
        sr_y_min=-0.78,
        sr_y_max=-0.02,
        sr_half_w=0.45,
        floating_d_pillar=False,
        black_roof_pillars=False,
        mirror_x=1.05,
        mirror_y=0.28,
        mirror_z=0.94,
        hl_x=0.63,
        hl_y=2.12,
        hl_z=0.64,
        hl_w=0.17,
        tl_x=0.62,
        tl_y=-2.10,
        tl_z=0.72,
        tl_bar_w=0.72,
        tl_bar_y=-2.16,
        tl_bar_z=0.725,
        tl_bar_h=0.026,
        brake_high_y=-1.55,
        brake_high_z=1.24,
        paint_rgb=(0.24, 0.014, 0.032),
        paint_spec_pow=86.0,
        paint_spec_gain=0.46,
        paint_env_base=0.04,
        paint_env_fresnel=0.22,
        paint_diff_base=0.26,
        paint_diff_key=0.82,
        paint_diff_fill=0.20,
        paint_is_satin=False,
        paint_edge_dark=0.18,
        gold_accents=False,
        bright_trim_is_gold=False,
        rim_gold_ring=False,
        rim_is_dark=True,
        shadow_rx_outer=0.46,
        shadow_ry_outer=0.82,
        shadow_rx_core=0.34,
        shadow_ry_core=0.66,
        shadow_tire_x=0.24,
        shadow_tire_y=0.40,
        shadow_core_alpha=0.52,
        fov_chase=0.268,
        bound_center_z=0.68,
    ),

    # 4. Desert Gold Luxury 4x4 SUV (Range Rover Velar / Vogue floating-roof silhouette)
    "desert_gold": VehicleSpec(
        key="desert_gold",
        display_name="Desert Gold",
        archetype="suv_sleek",
        body_half_w=0.98,
        body_half_len=2.10,
        body_z_bot=0.27,
        body_z_top=1.08,
        front_lift=0.10,
        rear_lift=0.11,
        plan_curve_4=0.17,
        nose_taper=0.17,
        rear_taper=0.15,
        side_barrel=0.05,
        upper_tumble=0.075,
        door_sculpt=0.025,
        hood_start_y=0.72,
        hood_drop=0.16,
        hood_crown=0.04,
        hood_valley_depth=0.018,
        rear_shoulder_drop=0.06,
        hull_round=0.16,
        axle_front_y=1.34,
        axle_rear_y=1.31,
        fender_x=0.85,
        fender_z=0.42,
        fender_r=0.48,
        fender_half_len=0.13,
        rear_haunch_flare=0.025,
        cab_base_z=1.01,
        cab_height=0.68,
        cab_half_w=0.89,
        cab_tumble=0.21,
        cab_front_y=0.94,
        cab_front_rake=0.62,
        cab_rear_y=-1.96,
        cab_rear_rake=0.46,
        cab_plan_taper_f=0.085,
        cab_plan_taper_r=0.095,
        roof_crown=0.040,
        cab_hz=0.28,
        cab_round=0.115,
        cab_blend=0.085,
        full_glass_roof=False,
        has_roof_rails=True,
        has_running_boards=True,
        has_spoiler=True,
        spoiler_y=-1.78,
        spoiler_z=1.67,
        spoiler_half_w=0.60,
        spoiler_half_len=0.14,
        has_shark_fin=True,
        fin_y=-1.34,
        fin_z=1.74,
        has_skid_plates=True,
        wheel_z=0.395,
        tire_x=0.835,
        tire_r=0.35,
        tire_half_len=0.115,
        rim_x=0.905,
        rim_r=0.245,
        rim_half_len=0.085,
        ws_z_min=1.08,
        ws_z_max=1.62,
        ws_y_min=0.22,
        ws_y_max=1.00,
        rg_z_min=1.12,
        rg_z_max=1.60,
        rg_y_min=-2.08,
        rg_y_max=-1.48,
        sg_z_min=1.09,
        sg_z_max=1.59,
        sg_y_min=-1.72,
        sg_y_max=0.58,
        sr_y_min=-0.95,
        sr_y_max=0.22,
        sr_half_w=0.52,
        floating_d_pillar=False,
        black_roof_pillars=True,
        mirror_x=1.06,
        mirror_y=0.46,
        mirror_z=1.11,
        hl_x=0.64,
        hl_y=2.14,
        hl_z=0.84,
        hl_w=0.17,
        tl_x=0.62,
        tl_y=-2.09,
        tl_z=0.89,
        tl_bar_w=0.72,
        tl_bar_y=-2.15,
        tl_bar_z=0.895,
        tl_bar_h=0.025,
        brake_high_y=-1.90,
        brake_high_z=1.675,
        paint_rgb=(0.40, 0.28, 0.13),
        paint_spec_pow=70.0,
        paint_spec_gain=0.48,
        paint_env_base=0.05,
        paint_env_fresnel=0.22,
        paint_diff_base=0.30,
        paint_diff_key=0.76,
        paint_diff_fill=0.22,
        paint_is_satin=False,
        paint_edge_dark=0.18,
        gold_accents=False,
        bright_trim_is_gold=False,
        rim_gold_ring=False,
        rim_is_dark=False,
        shadow_rx_outer=0.46,
        shadow_ry_outer=0.82,
        shadow_rx_core=0.34,
        shadow_ry_core=0.66,
        shadow_tire_x=0.25,
        shadow_tire_y=0.39,
        shadow_core_alpha=0.52,
        bound_center_z=0.85,
    ),

    # 5. Apex GT Orange Supercar (ultra-low wide GT with teardrop cabin & sculpted hood)
    "apex_gt": VehicleSpec(
        key="apex_gt",
        display_name="Apex GT",
        archetype="supercar",
        body_half_w=1.01,
        body_half_len=2.14,
        body_z_bot=0.15,
        body_z_top=0.84,
        front_lift=0.04,
        rear_lift=0.06,
        plan_curve_4=0.20,
        nose_taper=0.26,
        rear_taper=0.17,
        side_barrel=0.065,
        upper_tumble=0.095,
        door_sculpt=0.068,
        hood_start_y=0.32,
        hood_drop=0.26,
        hood_crown=0.06,
        hood_valley_depth=0.040,
        rear_shoulder_drop=0.055,
        hull_round=0.145,
        axle_front_y=1.36,
        axle_rear_y=1.32,
        fender_x=0.87,
        fender_z=0.35,
        fender_r=0.44,
        fender_half_len=0.135,
        rear_haunch_flare=0.095,
        cab_base_z=0.79,
        cab_height=0.44,
        cab_half_w=0.77,
        cab_tumble=0.25,
        cab_front_y=0.54,
        cab_front_rake=0.70,
        cab_rear_y=-1.72,
        cab_rear_rake=0.86,
        cab_plan_taper_f=0.14,
        cab_plan_taper_r=0.16,
        roof_crown=0.048,
        cab_hz=0.18,
        cab_round=0.115,
        cab_blend=0.105,
        full_glass_roof=False,
        has_roof_rails=False,
        has_running_boards=False,
        has_spoiler=True,
        spoiler_y=-2.05,
        spoiler_z=0.86,
        spoiler_half_w=0.66,
        spoiler_half_len=0.10,
        has_shark_fin=False,
        fin_y=-1.20,
        fin_z=1.26,
        has_skid_plates=False,
        wheel_z=0.33,
        tire_x=0.86,
        tire_r=0.31,
        tire_half_len=0.12,
        rim_x=0.935,
        rim_r=0.22,
        rim_half_len=0.084,
        ws_z_min=0.84,
        ws_z_max=1.20,
        ws_y_min=-0.08,
        ws_y_max=0.60,
        rg_z_min=0.84,
        rg_z_max=1.20,
        rg_y_min=-1.78,
        rg_y_max=-0.88,
        sg_z_min=0.84,
        sg_z_max=1.18,
        sg_y_min=-1.28,
        sg_y_max=0.30,
        sr_y_min=-0.78,
        sr_y_max=-0.10,
        sr_half_w=0.38,
        floating_d_pillar=False,
        black_roof_pillars=False,
        mirror_x=1.08,
        mirror_y=0.25,
        mirror_z=0.88,
        hl_x=0.66,
        hl_y=2.12,
        hl_z=0.59,
        hl_w=0.17,
        tl_x=0.64,
        tl_y=-2.10,
        tl_z=0.67,
        tl_bar_w=0.76,
        tl_bar_y=-2.18,
        tl_bar_z=0.675,
        tl_bar_h=0.025,
        brake_high_y=-1.55,
        brake_high_z=1.16,
        paint_rgb=(0.68, 0.11, 0.012),
        paint_spec_pow=82.0,
        paint_spec_gain=0.52,
        paint_env_base=0.04,
        paint_env_fresnel=0.22,
        paint_diff_base=0.28,
        paint_diff_key=0.80,
        paint_diff_fill=0.22,
        paint_is_satin=False,
        paint_edge_dark=0.18,
        gold_accents=False,
        bright_trim_is_gold=False,
        rim_gold_ring=False,
        rim_is_dark=True,
        shadow_rx_outer=0.47,
        shadow_ry_outer=0.82,
        shadow_rx_core=0.35,
        shadow_ry_core=0.66,
        shadow_tire_x=0.25,
        shadow_tire_y=0.40,
        shadow_core_alpha=0.52,
        fov_chase=0.268,
        bound_center_z=0.64,
    ),

    # 6. Stealth Gold Performance SUV (satin obsidian black + warm brushed gold accents!)
    "stealth_gold": VehicleSpec(
        key="stealth_gold",
        display_name="Stealth Gold",
        archetype="suv_perf",
        body_half_w=1.01,
        body_half_len=2.14,
        body_z_bot=0.24,
        body_z_top=1.06,
        front_lift=0.09,
        rear_lift=0.10,
        plan_curve_4=0.18,
        nose_taper=0.19,
        rear_taper=0.15,
        side_barrel=0.055,
        upper_tumble=0.085,
        door_sculpt=0.042,
        hood_start_y=0.66,
        hood_drop=0.20,
        hood_crown=0.048,
        hood_valley_depth=0.036,
        rear_shoulder_drop=0.06,
        hull_round=0.155,
        axle_front_y=1.35,
        axle_rear_y=1.32,
        fender_x=0.87,
        fender_z=0.40,
        fender_r=0.475,
        fender_half_len=0.135,
        rear_haunch_flare=0.055,
        cab_base_z=0.99,
        cab_height=0.62,
        cab_half_w=0.88,
        cab_tumble=0.23,
        cab_front_y=0.88,
        cab_front_rake=0.68,
        cab_rear_y=-1.92,
        cab_rear_rake=0.58,
        cab_plan_taper_f=0.095,
        cab_plan_taper_r=0.11,
        roof_crown=0.042,
        cab_hz=0.26,
        cab_round=0.115,
        cab_blend=0.09,
        full_glass_roof=False,
        has_roof_rails=True,
        has_running_boards=True,
        has_spoiler=True,
        spoiler_y=-1.74,
        spoiler_z=1.59,
        spoiler_half_w=0.62,
        spoiler_half_len=0.14,
        has_shark_fin=True,
        fin_y=-1.28,
        fin_z=1.66,
        has_skid_plates=True,
        wheel_z=0.38,
        tire_x=0.86,
        tire_r=0.34,
        tire_half_len=0.12,
        rim_x=0.93,
        rim_r=0.24,
        rim_half_len=0.085,
        ws_z_min=1.06,
        ws_z_max=1.55,
        ws_y_min=0.16,
        ws_y_max=0.94,
        rg_z_min=1.09,
        rg_z_max=1.53,
        rg_y_min=-2.04,
        rg_y_max=-1.38,
        sg_z_min=1.07,
        sg_z_max=1.52,
        sg_y_min=-1.65,
        sg_y_max=0.52,
        sr_y_min=-0.92,
        sr_y_max=0.18,
        sr_half_w=0.50,
        floating_d_pillar=False,
        black_roof_pillars=True,
        mirror_x=1.08,
        mirror_y=0.42,
        mirror_z=1.08,
        hl_x=0.66,
        hl_y=2.16,
        hl_z=0.80,
        hl_w=0.17,
        tl_x=0.64,
        tl_y=-2.12,
        tl_z=0.85,
        tl_bar_w=0.74,
        tl_bar_y=-2.18,
        tl_bar_z=0.855,
        tl_bar_h=0.026,
        brake_high_y=-1.86,
        brake_high_z=1.60,
        paint_rgb=(0.018, 0.022, 0.024),
        paint_spec_pow=36.0,
        paint_spec_gain=0.22,
        paint_env_base=0.035,
        paint_env_fresnel=0.18,
        paint_diff_base=0.24,
        paint_diff_key=0.62,
        paint_diff_fill=0.24,
        paint_is_satin=True,
        paint_edge_dark=0.10,
        gold_accents=True,
        bright_trim_is_gold=True,
        rim_gold_ring=True,
        rim_is_dark=True,
        shadow_rx_outer=0.47,
        shadow_ry_outer=0.83,
        shadow_rx_core=0.35,
        shadow_ry_core=0.67,
        shadow_tire_x=0.25,
        shadow_tire_y=0.40,
        shadow_core_alpha=0.54,
        bound_center_z=0.82,
    ),
}


# ---------------------------------------------------------------------------
# Vectorized SDF primitives & smooth boolean operators
# ---------------------------------------------------------------------------

def smin(a: np.ndarray, b: np.ndarray, k: float) -> np.ndarray:
    h = np.clip(0.5 + 0.5 * (b - a) / k, 0.0, 1.0)
    return b * (1.0 - h) + a * h - k * h * (1.0 - h)


def smax(a: np.ndarray, b: np.ndarray, k: float) -> np.ndarray:
    return -smin(-a, -b, k)


def sd_round_box(
    px: np.ndarray,
    py: np.ndarray,
    pz: np.ndarray,
    bx: float | np.ndarray,
    by: float | np.ndarray,
    bz: float | np.ndarray,
    r: float,
) -> np.ndarray:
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


def sd_cylinder_x(
    px: np.ndarray,
    py: np.ndarray,
    pz: np.ndarray,
    radius: float,
    half_len: float,
    r: float = 0.0,
) -> np.ndarray:
    dx = np.abs(px) - half_len
    dr = np.sqrt(py * py + pz * pz) - radius
    outside = np.sqrt(np.maximum(dx, 0.0) ** 2 + np.maximum(dr, 0.0) ** 2)
    inside = np.minimum(np.maximum(dx, dr), 0.0)
    return outside + inside - r


def evaluate_vehicle_sdf(
    px: np.ndarray,
    py: np.ndarray,
    pz: np.ndarray,
    spec: VehicleSpec,
    need_material: bool = False,
) -> Tuple[np.ndarray, np.ndarray | None]:
    ax = np.abs(px)

    # --- 1. Curved Sculpted Lower Body Hull ---
    y_norm = np.clip(py / (spec.body_half_len + 0.16), -1.2, 1.2)
    plan_curve = (
        (y_norm ** 4) * spec.plan_curve_4
        + np.clip((py - (spec.body_half_len - 0.77)) / 0.95, 0.0, 1.0) ** 2.2 * spec.nose_taper
    )
    rear_curve = np.clip((-py - (spec.body_half_len - 0.57)) / 0.78, 0.0, 1.0) ** 2.2 * spec.rear_taper

    side_mid_z = 0.5 * (spec.body_z_bot + spec.body_z_top)
    side_span_z = max(0.35, spec.body_z_top - spec.body_z_bot)
    side_barrel = ((pz - side_mid_z) / (side_span_z * 0.7)) ** 2 * spec.side_barrel
    upper_tumble = np.clip((pz - (spec.body_z_top - 0.28)) / 0.40, 0.0, 1.0) * spec.upper_tumble
    door_sculpt = (
        np.exp(-((pz - (spec.body_z_bot + side_span_z * 0.34)) / 0.15) ** 2)
        * np.exp(-((py + 0.02) / 0.90) ** 2)
        * spec.door_sculpt
    )

    # Muscular rear haunch flare for coupes/supercars/perf SUVs
    rear_haunch = 0.0
    if spec.rear_haunch_flare > 0.0:
        rear_haunch = (
            spec.rear_haunch_flare
            * np.exp(-((py + spec.axle_rear_y - 0.08) / 0.62) ** 2)
            * np.exp(-((pz - (spec.body_z_bot + side_span_z * 0.58)) / 0.30) ** 2)
        )

    hood_drop = (
        np.clip((py - spec.hood_start_y) / max(0.8, spec.body_half_len + 0.18 - spec.hood_start_y), 0.0, 1.0) ** 1.45
        * spec.hood_drop
    )
    hood_crown = (
        (1.0 - np.clip(ax / (spec.body_half_w - 0.11), 0.0, 1.0) ** 2.2)
        * spec.hood_crown
        * np.clip((py - (spec.hood_start_y - 0.05)) / 0.4, 0.0, 1.0)
    )
    hood_valley = (
        np.exp(-(ax / 0.21) ** 2)
        * np.clip((py - (spec.hood_start_y + 0.12)) / 0.40, 0.0, 1.0)
        * np.clip((spec.body_half_len - 0.02 - py) / 0.32, 0.0, 1.0)
        * spec.hood_valley_depth
    )
    rear_shoulder = np.clip((-py - (spec.body_half_len - 0.24)) / 0.44, 0.0, 1.0) ** 2 * spec.rear_shoulder_drop

    bumper_bow_f = (ax ** 2) * 0.14 * np.clip((py - 1.35) / 0.8, 0.0, 1.0)
    bumper_bow_r = (ax ** 2) * 0.12 * np.clip((-py - 1.35) / 0.8, 0.0, 1.0)
    y_eff = py + bumper_bow_f - bumper_bow_r

    body_half_w = spec.body_half_w - plan_curve - rear_curve - side_barrel - upper_tumble - door_sculpt + rear_haunch
    body_z_top = spec.body_z_top - hood_drop + hood_crown - hood_valley - rear_shoulder
    # Clean rear overhang lift + subtle under-bumper corner clearance behind the rear tires
    # so both dark rubber rear tires visibly plant onto the road at yaw=0 (forward chase view)
    # without poking the wheels outward or chopping the sleek side profile at yaw=90.
    rear_ovh = np.clip((-py - (spec.body_half_len - 0.38)) / 0.54, 0.0, 1.0)
    rear_tire_col = np.clip((ax - 0.42) / 0.36, 0.0, 1.0)
    body_z_bot = (
        spec.body_z_bot
        + np.clip((py - (spec.body_half_len - 0.40)) / 0.56, 0.0, 1.0) ** 1.4 * spec.front_lift
        + (rear_ovh ** 1.35) * (spec.rear_lift + 0.09 * rear_tire_col)
    )

    body_cz = 0.5 * (body_z_top + body_z_bot)
    body_hz = np.maximum(0.5 * (body_z_top - body_z_bot) - spec.hull_round + 0.02, 0.055)
    d_lower = sd_round_box(
        px,
        y_eff,
        pz - body_cz,
        np.maximum(body_half_w - spec.hull_round, 0.14),
        spec.body_half_len,
        body_hz,
        spec.hull_round,
    )

    # Lower-rear corner bevel behind each rear tire so both dark rubber rear tires visibly
    # plant onto the road from straight behind (yaw=0) across BOTH SUVs and low-slung cars,
    # while keeping outer fenders and side profile clean and properly proportioned.
    rear_cut = sd_round_box(
        ax - (spec.tire_x - 0.04),
        py + (spec.body_half_len - 0.06),
        pz - (spec.wheel_z * 0.48),
        0.26,
        0.48,
        spec.wheel_z * 0.62 + 0.06,
        0.055,
    )
    d_lower = smax(d_lower, -rear_cut, 0.040)

    # Flush, organically sculpted wheel-arch haunches (never protruding awkwardly)
    d_fender_f = sd_cylinder_x(ax - spec.fender_x, py - spec.axle_front_y, pz - spec.fender_z, spec.fender_r, spec.fender_half_len, 0.05)
    d_fender_r = sd_cylinder_x(
        ax - (spec.fender_x + spec.rear_haunch_flare * 0.35),
        py + spec.axle_rear_y,
        pz - spec.fender_z,
        spec.fender_r + spec.rear_haunch_flare * 0.08,
        spec.fender_half_len,
        0.05,
    )
    d_fenders = np.maximum(np.minimum(d_fender_f, d_fender_r), (spec.body_z_bot + 0.05) - pz)
    d_lower = smin(d_lower, d_fenders, 0.085)

    # --- 2. Sleek Curved Greenhouse / Cabin ---
    cab_h = np.clip((pz - spec.cab_base_z) / spec.cab_height, 0.0, 1.0)
    cab_plan_taper = (
        np.clip((py - 0.35) / 0.85, 0.0, 1.0) ** 2 * spec.cab_plan_taper_f
        + np.clip((-py - 1.35) / 0.78, 0.0, 1.0) ** 2 * spec.cab_plan_taper_r
    )
    cab_half_w = spec.cab_half_w - spec.cab_tumble * (cab_h ** 1.12) - cab_plan_taper
    cab_front_y = spec.cab_front_y - spec.cab_front_rake * (cab_h ** 1.02)
    cab_rear_y = spec.cab_rear_y + spec.cab_rear_rake * (cab_h ** 1.18)
    cab_cy = 0.5 * (cab_front_y + cab_rear_y)
    cab_hy = np.maximum(0.5 * (cab_front_y - cab_rear_y) - spec.cab_round + 0.005, 0.10)
    roof_crown = (1.0 - np.clip(ax / max(0.35, spec.cab_half_w - 0.18), 0.0, 1.0) ** 2) * spec.roof_crown
    cab_cz = spec.cab_base_z + spec.cab_height * 0.46 + roof_crown * 0.55

    d_cabin = sd_round_box(
        px,
        py - cab_cy,
        pz - cab_cz,
        np.maximum(cab_half_w - spec.cab_round, 0.10),
        cab_hy,
        spec.cab_hz,
        spec.cab_round,
    )

    if spec.has_spoiler:
        d_spoiler = sd_round_box(
            px,
            py - spec.spoiler_y,
            pz - spec.spoiler_z,
            spec.spoiler_half_w,
            spec.spoiler_half_len,
            0.020,
            0.024,
        )
        d_cabin = smin(d_cabin, d_spoiler, 0.042)

    d_body = smin(d_lower, d_cabin, spec.cab_blend)

    # --- 3. Carve Recessed Wheel Wells ---
    d_well_f = sd_cylinder_x(ax - spec.fender_x, py - spec.axle_front_y, pz - spec.wheel_z, spec.tire_r + 0.095, 0.24, 0.028)
    d_well_r = sd_cylinder_x(ax - spec.fender_x, py + spec.axle_rear_y, pz - spec.wheel_z, spec.tire_r + 0.095, 0.24, 0.028)
    d_wells = np.minimum(d_well_f, d_well_r)
    d_body = smax(d_body, -d_wells, 0.025)

    # --- 4. Trim, Running Boards, Roof Rails, Skid Plates ---
    cladding_r_out = spec.tire_r + 0.128
    cladding_r_in = spec.tire_r + 0.088
    d_cladding_f = np.maximum(
        sd_cylinder_x(ax - (spec.fender_x + 0.025), py - spec.axle_front_y, pz - spec.wheel_z, cladding_r_out, 0.09, 0.016),
        -sd_cylinder_x(ax - (spec.fender_x + 0.025), py - spec.axle_front_y, pz - spec.wheel_z, cladding_r_in, 0.18, 0.01),
    )
    d_cladding_r = np.maximum(
        sd_cylinder_x(ax - (spec.fender_x + 0.025), py + spec.axle_rear_y, pz - spec.wheel_z, cladding_r_out, 0.09, 0.016),
        -sd_cylinder_x(ax - (spec.fender_x + 0.025), py + spec.axle_rear_y, pz - spec.wheel_z, cladding_r_in, 0.18, 0.01),
    )
    d_dark_trim = np.maximum(np.minimum(d_cladding_f, d_cladding_r), (spec.body_z_bot + 0.05) - pz)

    if spec.has_running_boards:
        d_steps = sd_round_box(ax - (spec.body_half_w - 0.05), py, pz - spec.body_z_bot, 0.082, 0.80, 0.026, 0.018)
        d_dark_trim = np.minimum(d_dark_trim, d_steps)

    # Side mirrors
    d_mirror_cap = sd_round_box(ax - spec.mirror_x, py - spec.mirror_y, pz - spec.mirror_z, 0.082, 0.052, 0.042, 0.036)
    d_mirror_stalk = sd_round_box(ax - (spec.mirror_x - 0.11), py - (spec.mirror_y + 0.01), pz - (spec.mirror_z - 0.04), 0.068, 0.024, 0.018, 0.012)
    d_body = smin(d_body, d_mirror_cap, 0.015)
    d_dark_trim = np.minimum(d_dark_trim, d_mirror_stalk)

    # Roof rails (gold accent on stealth_gold!)
    d_rails = np.full_like(px, 1e3)
    if spec.has_roof_rails:
        rail_z = spec.cab_base_z + spec.cab_height + 0.015
        d_rails = sd_round_box(ax - (spec.cab_half_w - 0.31), py + 0.50, pz - rail_z, 0.020, 0.90, 0.020, 0.014)
        if not spec.gold_accents:
            d_dark_trim = np.minimum(d_dark_trim, d_rails)

    if spec.has_shark_fin:
        d_fin = sd_round_box(px, py - spec.fin_y, pz - spec.fin_z, 0.018, 0.072, 0.034, 0.014)
        d_body = smin(d_body, d_fin, 0.014)

    # Skid plates (rear lifted slightly to harmonize with the sculpted departure-angle tuck)
    d_skid = np.full_like(px, 1e3)
    if spec.has_skid_plates:
        d_skid_f = sd_round_box(px, py - (spec.body_half_len + 0.06), pz - (spec.body_z_bot + 0.07), 0.48, 0.08, 0.072, 0.030)
        d_skid_r = sd_round_box(px, py + (spec.body_half_len + 0.02), pz - (spec.body_z_bot + 0.16), 0.46, 0.07, 0.062, 0.026)
        d_skid = np.minimum(d_skid_f, d_skid_r)

    # --- 5. Symmetrically Tucked 3D Wheels & Flush Alloy Rims ---
    # Rear tires get a realistic wide rubber tread strictly inward (outer sidewall unchanged)
    # so both dark tires read unmistakably from the straight-rear chase camera without poking out.
    d_tire_f = sd_cylinder_x(ax - spec.tire_x, py - spec.axle_front_y, pz - spec.wheel_z, spec.tire_r, spec.tire_half_len, 0.044)
    rear_tread_extra = 0.065
    d_tire_r = sd_cylinder_x(
        ax - (spec.tire_x - rear_tread_extra),
        py + spec.axle_rear_y,
        pz - spec.wheel_z,
        spec.tire_r,
        spec.tire_half_len + rear_tread_extra,
        0.044,
    )
    d_tires = np.minimum(d_tire_f, d_tire_r)

    d_rim_f = sd_cylinder_x(ax - spec.rim_x, py - spec.axle_front_y, pz - spec.wheel_z, spec.rim_r, spec.rim_half_len, 0.012)
    d_rim_r = sd_cylinder_x(ax - spec.rim_x, py + spec.axle_rear_y, pz - spec.wheel_z, spec.rim_r, spec.rim_half_len, 0.012)
    d_rims = np.minimum(d_rim_f, d_rim_r)

    # --- 6. Front Grille, Headlights & Glowing Rear Taillights ---
    grille_z = spec.hl_z - 0.13
    d_grille = sd_round_box(px, py - (spec.hl_y + 0.04), pz - grille_z, 0.48, 0.05, 0.15 if spec.archetype.startswith("suv") else 0.10, 0.028)
    d_hl_bezel = sd_round_box(ax - spec.hl_x, py - (spec.hl_y - 0.04), pz - spec.hl_z, spec.hl_w + 0.04, 0.085, 0.062, 0.022)
    d_headlights = sd_round_box(ax - spec.hl_x, py - spec.hl_y, pz - spec.hl_z, spec.hl_w, 0.058, 0.032, 0.015)

    d_tl_housing = sd_round_box(ax - spec.tl_x, py - spec.tl_y, pz - spec.tl_z, 0.24, 0.095, 0.062, 0.022)
    d_tl_bar = sd_round_box(px, py - spec.tl_bar_y, pz - spec.tl_bar_z, spec.tl_bar_w, 0.044, spec.tl_bar_h, 0.011)
    d_brake_high = sd_round_box(px, py - spec.brake_high_y, pz - spec.brake_high_z, 0.19, 0.024, 0.013, 0.007)
    d_taillights = np.minimum(d_tl_bar, d_brake_high)

    d_dark_trim = np.minimum(d_dark_trim, np.minimum(d_grille, d_hl_bezel))

    d_all = np.minimum(d_body, d_tires)
    d_all = np.minimum(d_all, d_rims)
    d_all = np.minimum(d_all, d_dark_trim)
    if spec.gold_accents and spec.has_roof_rails:
        d_all = np.minimum(d_all, d_rails)
    if spec.has_skid_plates:
        d_all = np.minimum(d_all, d_skid)
    d_all = np.minimum(d_all, d_tl_housing)
    d_all = np.minimum(d_all, d_headlights)
    d_all = np.minimum(d_all, d_taillights)

    if not need_material:
        return d_all, None

    # --- Material Assignment ---
    mat = np.full(px.shape, MAT_PAINT, dtype=np.int32)

    mat = np.where(d_tires <= d_all + 1e-4, MAT_TIRE, mat)
    mat = np.where((d_rims <= d_all + 0.003) & (ax > (spec.rim_x - 0.01)), MAT_ALLOY, mat)
    mat = np.where(d_dark_trim <= d_all + 1e-4, MAT_TRIM_DARK, mat)

    if spec.has_skid_plates:
        mat = np.where(d_skid <= d_all + 1e-4, MAT_GOLD_ACCENT if spec.gold_accents else MAT_SKID, mat)

    if spec.gold_accents and spec.has_roof_rails:
        mat = np.where(d_rails <= d_all + 0.002, MAT_GOLD_ACCENT, mat)

    # Horizontal grille slats
    in_grille = (
        (d_grille <= d_all + 0.018)
        & (py > spec.hl_y - 0.05)
        & (ax < 0.44)
        & (pz > grille_z - 0.12)
        & (pz < grille_z + 0.12)
    )
    slat_wave = np.sin((pz - (grille_z - 0.12)) * 56.0)
    mat = np.where(in_grille & (slat_wave > 0.30), MAT_GOLD_ACCENT if spec.bright_trim_is_gold else MAT_CHROME, mat)

    # Taillight housing & LED signature
    is_tl_h = d_tl_housing <= d_all + 0.006
    mat = np.where(is_tl_h, MAT_TAIL_HOUSING, mat)
    is_tl = (d_taillights <= d_all + 0.008) | (is_tl_h & (np.abs(pz - spec.tl_bar_z) < spec.tl_bar_h * 0.96))
    mat = np.where(is_tl, MAT_TAILLIGHT, mat)

    # Headlights
    mat = np.where(d_headlights <= d_all + 0.010, MAT_HEADLIGHT, mat)

    # --- Deep Tinted Automotive Glass ---
    on_body = mat == MAT_PAINT

    in_windshield = (
        on_body
        & (pz > spec.ws_z_min)
        & (pz < spec.ws_z_max)
        & (py > spec.ws_y_min)
        & (py < spec.ws_y_max)
        & (ax < cab_half_w - 0.070)
    )
    in_rear_glass = (
        on_body
        & (pz > spec.rg_z_min)
        & (pz < spec.rg_z_max)
        & (py > spec.rg_y_min)
        & (py < spec.rg_y_max)
        & (ax < cab_half_w - 0.085)
    )
    in_side_glass = (
        on_body
        & (pz > spec.sg_z_min)
        & (pz < spec.sg_z_max)
        & (py > spec.sg_y_min)
        & (py < spec.sg_y_max)
        & (ax > cab_half_w - 0.165)
    )
    if spec.floating_d_pillar:
        d_pillar = (py < spec.sg_y_min + 0.12) & (pz < spec.sg_z_min + 0.33)
        in_side_glass = in_side_glass & (~d_pillar)

    roof_z_thresh = spec.cab_base_z + spec.cab_height - 0.085
    in_sunroof = (
        on_body
        & (pz > roof_z_thresh)
        & (ax < spec.sr_half_w)
        & (py > spec.sr_y_min)
        & (py < spec.sr_y_max)
    )
    if spec.full_glass_roof:
        in_full_roof = (
            on_body
            & (pz > roof_z_thresh - 0.02)
            & (ax < spec.sr_half_w + 0.04)
            & (py > spec.rg_y_max - 0.15)
            & (py < spec.ws_y_min + 0.18)
        )
        in_sunroof = in_sunroof | in_full_roof

    is_glass = in_windshield | in_rear_glass | in_side_glass | in_sunroof
    mat = np.where(is_glass, MAT_GLASS, mat)

    # B & C pillars
    in_pillar = in_side_glass & (
        ((py > -0.22) & (py < -0.12)) | ((py > -1.04) & (py < -0.94))
    )
    mat = np.where(in_pillar, MAT_TRIM_DARK, mat)

    # Black floating-roof pillars on sleek luxury SUVs (Range Rover style)
    if spec.black_roof_pillars:
        in_black_pillar = (
            on_body
            & (pz > spec.sg_z_min + 0.02)
            & (pz < spec.sg_z_max + 0.03)
            & (py > spec.rg_y_min + 0.04)
            & (py < spec.ws_y_max - 0.04)
            & (~is_glass)
            & (ax > cab_half_w - 0.16)
        )
        mat = np.where(in_black_pillar, MAT_TRIM_DARK, mat)

    # Stealth Gold beltline & subtle hood accent pinstripe
    if spec.gold_accents:
        in_belt_gold = (
            (pz > spec.sg_z_min - 0.018)
            & (pz < spec.sg_z_min + 0.016)
            & (py > spec.sg_y_min - 0.08)
            & (py < spec.sg_y_max + 0.08)
            & (ax > cab_half_w - 0.13)
        )
        in_hood_gold = (
            on_body
            & (py > spec.hood_start_y + 0.10)
            & (py < spec.body_half_len - 0.18)
            & (np.abs(ax - 0.30) < 0.016)
            & (pz > spec.body_z_top - 0.24)
        )
        mat = np.where(in_belt_gold | in_hood_gold, MAT_GOLD_ACCENT, mat)

    # Rear diffuser valance & badge strip
    in_rear_diffuser = on_body & (py < -(spec.body_half_len - 0.02)) & (pz < spec.body_z_bot + 0.20) & (ax < 0.72)
    mat = np.where(in_rear_diffuser, MAT_TRIM_DARK, mat)

    badge_z = spec.tl_bar_z - 0.085
    in_rear_chrome = on_body & (py < -(spec.body_half_len + 0.02)) & (pz > badge_z - 0.02) & (pz < badge_z + 0.02) & (ax < 0.40)
    mat = np.where(in_rear_chrome, MAT_GOLD_ACCENT if spec.bright_trim_is_gold else MAT_CHROME, mat)

    plate_z = spec.tl_bar_z - 0.22
    in_plate = on_body & (py < -(spec.body_half_len + 0.02)) & (pz > plate_z - 0.08) & (pz < plate_z + 0.08) & (ax < 0.24)
    mat = np.where(in_plate, MAT_SKID, mat)

    return d_all, mat


def estimate_normals(
    px: np.ndarray, py: np.ndarray, pz: np.ndarray, spec: VehicleSpec
) -> Tuple[np.ndarray, np.ndarray, np.ndarray]:
    eps = 0.0030
    d1, _ = evaluate_vehicle_sdf(px + eps, py - eps, pz - eps, spec)
    d2, _ = evaluate_vehicle_sdf(px - eps, py - eps, pz + eps, spec)
    d3, _ = evaluate_vehicle_sdf(px - eps, py + eps, pz - eps, spec)
    d4, _ = evaluate_vehicle_sdf(px + eps, py + eps, pz + eps, spec)
    nx = d1 - d2 - d3 + d4
    ny = -d1 - d2 + d3 + d4
    nz = -d1 + d2 - d3 + d4
    inv = 1.0 / np.maximum(np.sqrt(nx * nx + ny * ny + nz * nz), 1e-8)
    return nx * inv, ny * inv, nz * inv


def compute_ao(
    px: np.ndarray, py: np.ndarray, pz: np.ndarray,
    nx: np.ndarray, ny: np.ndarray, nz: np.ndarray,
    spec: VehicleSpec,
) -> np.ndarray:
    ao = np.zeros_like(px)
    weight = 0.52
    for step_dist in (0.04, 0.11, 0.22, 0.38):
        d, _ = evaluate_vehicle_sdf(
            px + nx * step_dist,
            py + ny * step_dist,
            pz + nz * step_dist,
            spec,
        )
        d_scene = np.minimum(d, pz + nz * step_dist)
        ao += weight * np.maximum(0.0, step_dist - d_scene) / step_dist
        weight *= 0.60
    return np.clip(1.0 - 0.88 * ao, 0.20, 1.0)


def compute_soft_shadow(
    px: np.ndarray, py: np.ndarray, pz: np.ndarray,
    lx: float, ly: float, lz: float,
    spec: VehicleSpec,
) -> np.ndarray:
    res = np.ones_like(px)
    t = 0.06
    for _ in range(14):
        d, _ = evaluate_vehicle_sdf(px + lx * t, py + ly * t, pz + lz * t, spec)
        res = np.minimum(res, np.clip(6.0 * d / t, 0.0, 1.0))
        t += np.clip(d, 0.04, 0.30)
    return np.clip(res, 0.26, 1.0)


def sample_studio_env(rx: np.ndarray, ry: np.ndarray, rz: np.ndarray) -> Tuple[np.ndarray, np.ndarray, np.ndarray]:
    """Flagship automotive studio cyclorama HDRI with crisp softbox & sky gradient."""
    up = np.clip(rz, -1.0, 1.0)
    sky_t = np.clip(up, 0.0, 1.0)
    er = np.where(up >= 0.0, 0.34 + 0.44 * (sky_t ** 0.72), 0.06 + 0.08 * (1.0 + up))
    eg = np.where(up >= 0.0, 0.39 + 0.45 * (sky_t ** 0.72), 0.09 + 0.10 * (1.0 + up))
    eb = np.where(up >= 0.0, 0.46 + 0.46 * (sky_t ** 0.72), 0.11 + 0.11 * (1.0 + up))

    # Crisp automotive horizon reflection line along flanks
    horizon_strip = np.exp(-((up - 0.14) / 0.072) ** 2)
    er += horizon_strip * 0.80
    eg += horizon_strip * 0.85
    eb += horizon_strip * 0.90

    # Overhead studio softbox strip
    overhead = np.exp(-((up - 0.84) / 0.19) ** 2) * np.exp(-(rx / 0.42) ** 2)
    er += overhead * 1.20
    eg += overhead * 1.21
    eb += overhead * 1.18

    # Warm 3/4 key softbox
    kdot = np.maximum(rx * -0.52 + ry * 0.42 + rz * 0.74, 0.0)
    key_box = kdot ** 18
    er += key_box * 1.38
    eg += key_box * 1.34
    eb += key_box * 1.26

    # Cool rim reflection
    rdot = np.maximum(rx * 0.62 - ry * 0.48 + rz * 0.62, 0.0)
    rim_box = rdot ** 12
    er += rim_box * 0.72
    eg += rim_box * 0.84
    eb += rim_box * 0.92

    return er, eg, eb


def render_frame(
    spec: VehicleSpec,
    yaw_deg: float,
    elevation_deg: float,
    is_topdown: bool = False,
    size: int = SPRITE_SIZE,
    ssaa: int = DEFAULT_SSAA,
) -> Image.Image:
    w = size * ssaa
    h = size * ssaa

    yaw_rad = math.radians(yaw_deg)
    elev_rad = math.radians(elevation_deg)
    horiz = math.cos(elev_rad)

    cam_dir_x = math.sin(yaw_rad) * horiz
    cam_dir_y = -math.cos(yaw_rad) * horiz
    cam_dir_z = math.sin(elev_rad)

    if is_topdown:
        dist = spec.cam_dist_topdown
        fov_scale = spec.fov_topdown
        center_px_y = 0.5 * h
    elif elevation_deg > 50.0:
        dist = spec.cam_dist_birdseye
        fov_scale = spec.fov_birdseye
        center_px_y = (GROUND_CENTER_Y_3D / float(SPRITE_SIZE)) * h
    else:
        # Clean v2.39 Chase 3D camera (35 deg elevation matching MapLibre 55 deg tilt)
        dist = spec.cam_dist_chase
        fov_scale = spec.fov_chase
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

    ocx = cam_pos[0]
    ocy = cam_pos[1]
    ocz = cam_pos[2] - spec.bound_center_z
    b_proj = ocx * rdx + ocy * rdy + ocz * rdz
    c_val = ocx * ocx + ocy * ocy + ocz * ocz - (spec.bound_radius * spec.bound_radius)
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

    for _ in range(72):
        if not np.any(alive):
            break
        ai = np.flatnonzero(alive)
        px = cam_pos[0] + dx[ai] * t[ai]
        py = cam_pos[1] + dy[ai] * t[ai]
        pz = cam_pos[2] + dz[ai] * t[ai]
        d, _ = evaluate_vehicle_sdf(px, py, pz, spec, need_material=False)
        newly_hit = d < 0.0018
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

    _, mat = evaluate_vehicle_sdf(hx, hy, hz, spec, need_material=True)
    nx, ny, nz = estimate_normals(hx, hy, hz, spec)
    ao = compute_ao(hx, hy, hz, nx, ny, nz, spec)

    key_l = (-right * 0.48 + up * 0.66 - fwd * 0.58)
    key_l /= np.linalg.norm(key_l)
    fill_l = (right * 0.70 + up * 0.42 - fwd * 0.57)
    fill_l /= np.linalg.norm(fill_l)

    sh_key = compute_soft_shadow(hx, hy, hz, float(key_l[0]), float(key_l[1]), float(key_l[2]), spec)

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

    # --- 1. Clearcoat / Satin Metallic Paint (rich saturated automotive shading) ---
    door_seam = (
        np.exp(-((hy - 0.56) / 0.014) ** 2)
        + np.exp(-((hy + 0.16) / 0.014) ** 2)
        + np.exp(-((hy + 1.02) / 0.014) ** 2)
    ) * ((hz > spec.body_z_bot + 0.07) & (hz < spec.body_z_top) & (np.abs(hx) > spec.body_half_w - 0.22))
    hood_seam = np.exp(-((hy - (spec.hood_start_y + 0.10)) / 0.016) ** 2) * (hz > spec.body_z_top - 0.24) * (np.abs(hx) < spec.body_half_w - 0.16)
    roof_ribs = (
        np.exp(-((np.abs(hx) - 0.19) / 0.026) ** 2)
        + np.exp(-((np.abs(hx) - 0.37) / 0.026) ** 2)
    ) * (hz > spec.cab_base_z + spec.cab_height - 0.09) * (hy < spec.sr_y_min - 0.04) * (hy > spec.cab_rear_y + 0.25)
    seam_shade = np.clip(1.0 - 0.28 * np.minimum(door_seam + hood_seam, 1.0) - (0.06 if spec.archetype.startswith("suv") else 0.0) * roof_ribs, 0.68, 1.0)

    pr, pg, pb = spec.paint_rgb
    diff_term = (spec.paint_diff_base + spec.paint_diff_key * ndotl_key * sh_key + spec.paint_diff_fill * ndotl_fill) * ao
    spec_key = (ndoth_key ** spec.paint_spec_pow) * spec.paint_spec_gain * sh_key
    spec_fill = (ndoth_fill ** (22.0 if spec.paint_is_satin else 28.0)) * (0.05 if spec.paint_is_satin else 0.09)
    env_weight = spec.paint_env_base + spec.paint_env_fresnel * fresnel
    # Subtle tinted metallic clearcoat reflection preserves deep paint saturation (maroon, orange, gold, black)
    env_tint_r = 0.52 + 0.48 * min(1.0, pr * 2.2)
    env_tint_g = 0.52 + 0.48 * min(1.0, pg * 2.2)
    env_tint_b = 0.52 + 0.48 * min(1.0, pb * 2.2)
    env_scale = 0.42 if spec.paint_is_satin else 0.72
    paint_r = pr * diff_term * seam_shade + env_r * env_weight * env_scale * env_tint_r + spec_key + spec_fill
    paint_g = pg * diff_term * seam_shade + env_g * env_weight * env_scale * env_tint_g + spec_key + spec_fill
    paint_b = pb * diff_term * seam_shade + env_b * env_weight * env_scale * env_tint_b + spec_key * 0.96 + spec_fill

    # --- 2. Deep Obsidian-Tinted Automotive Glass with Crisp Sky Ribbon ---
    sky_grad = np.clip(refz * 0.65 + 0.35, 0.0, 1.0)
    glass_diag = np.exp(-((refx * 0.55 + refy * 0.35 - refz * 0.75 + 0.24) / 0.14) ** 2) * 0.20
    glass_refl = 0.04 + 0.22 * fresnel
    glass_r = 0.004 * ao + env_r * glass_refl * 0.36 + glass_diag * 0.30 + sky_grad * 0.015 + (ndoth_key ** 130) * 0.68 * sh_key
    glass_g = 0.007 * ao + env_g * glass_refl * 0.44 + glass_diag * 0.38 + sky_grad * 0.025 + (ndoth_key ** 130) * 0.72 * sh_key
    glass_b = 0.012 * ao + env_b * glass_refl * 0.54 + glass_diag * 0.46 + sky_grad * 0.042 + (ndoth_key ** 130) * 0.78 * sh_key

    # --- 3. Satin Charcoal Trim ---
    trim_d = (0.20 + 0.48 * ndotl_key * sh_key + 0.16 * ndotl_fill) * ao
    trim_r = 0.062 * trim_d + (ndoth_key ** 22) * 0.14 + env_r * 0.06 * fresnel
    trim_g = 0.072 * trim_d + (ndoth_key ** 22) * 0.14 + env_g * 0.06 * fresnel
    trim_b = 0.076 * trim_d + (ndoth_key ** 22) * 0.14 + env_b * 0.06 * fresnel

    # --- 4. Brushed Chrome ---
    chr_r = 0.34 * ao + env_r * 0.80 + (ndoth_key ** 76) * 0.78
    chr_g = 0.35 * ao + env_g * 0.82 + (ndoth_key ** 76) * 0.78
    chr_b = 0.38 * ao + env_b * 0.84 + (ndoth_key ** 76) * 0.80

    # --- 5. Deep Rubber Tires ---
    tire_d = (0.22 + 0.42 * ndotl_key * sh_key + 0.16 * ndotl_fill) * ao
    tire_r = 0.052 * tire_d + (ndoth_key ** 12) * 0.05
    tire_g = 0.056 * tire_d + (ndoth_key ** 12) * 0.05
    tire_b = 0.060 * tire_d + (ndoth_key ** 12) * 0.05

    # --- 6. Crisp 5-Twin-Spoke Alloy Wheels ---
    wy_local = np.where(hy >= 0.0, hy - spec.axle_front_y, hy + spec.axle_rear_y)
    wz_local = hz - spec.wheel_z
    wr = np.sqrt(wy_local * wy_local + wz_local * wz_local)
    wang = np.arctan2(wz_local, wy_local)
    spokes = 0.5 + 0.5 * np.cos(5.0 * wang)
    rim_ring = (wr > spec.rim_r * 0.80) | (wr < spec.rim_r * 0.25)
    spoke_bright = np.where(rim_ring, 0.96, 0.14 + 0.84 * (spokes ** 1.4))
    rim_base = 0.24 if spec.rim_is_dark else 0.46
    alloy_r = spoke_bright * (rim_base * ao + env_r * 0.62 + (ndoth_key ** 44) * 0.62)
    alloy_g = spoke_bright * (rim_base * ao + env_g * 0.65 + (ndoth_key ** 44) * 0.62)
    alloy_b = spoke_bright * ((rim_base + 0.02) * ao + env_b * 0.68 + (ndoth_key ** 44) * 0.65)
    if spec.rim_gold_ring:
        is_lip = (wr > spec.rim_r * 0.85) & (wr < spec.rim_r * 0.98)
        alloy_r = np.where(is_lip, 0.88 * ao + env_r * 0.35, alloy_r)
        alloy_g = np.where(is_lip, 0.69 * ao + env_g * 0.28, alloy_g)
        alloy_b = np.where(is_lip, 0.28 * ao + env_b * 0.12, alloy_b)

    # --- 7. Ice-White LED Headlights ---
    hl_r = np.full_like(hx, 1.38)
    hl_g = np.full_like(hx, 1.45)
    hl_b = np.full_like(hx, 1.58)

    # --- 8. Gloss Ruby Taillight Housing ---
    th_d = (0.25 + 0.52 * ndotl_key * sh_key) * ao
    th_r = 0.50 * th_d + 0.18 + (ndoth_key ** 64) * 0.46
    th_g = 0.022 * th_d + (ndoth_key ** 64) * 0.24
    th_b = 0.022 * th_d + (ndoth_key ** 64) * 0.24

    # --- 9. Vivid Glowing Crimson LED Taillights ---
    tl_r = np.full_like(hx, 1.75)
    tl_g = np.full_like(hx, 0.04)
    tl_b = np.full_like(hx, 0.03)

    # --- 10. Satin Metallic Skid Plates ---
    sk_d = (0.28 + 0.55 * ndotl_key * sh_key + 0.20 * ndotl_fill) * ao
    sk_r = 0.50 * sk_d + env_r * 0.28
    sk_g = 0.52 * sk_d + env_g * 0.29
    sk_b = 0.54 * sk_d + env_b * 0.30

    # --- 11. Brushed Champagne Gold Accent Trim (Stealth Gold) ---
    gd_d = (0.30 + 0.65 * ndotl_key * sh_key + 0.20 * ndotl_fill) * ao
    gd_r = 0.72 * gd_d + env_r * 0.24 + (ndoth_key ** 60) * 0.42
    gd_g = 0.50 * gd_d + env_g * 0.16 + (ndoth_key ** 60) * 0.32
    gd_b = 0.10 * gd_d + env_b * 0.05 + (ndoth_key ** 60) * 0.12

    cr = np.zeros_like(hx)
    cg = np.zeros_like(hx)
    cb = np.zeros_like(hx)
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
        (MAT_GOLD_ACCENT, gd_r, gd_g, gd_b),
    ):
        m = mat == mid
        cr = np.where(m, rr, cr)
        cg = np.where(m, gg, cg)
        cb = np.where(m, bb, cb)

    def tonemap(x: np.ndarray) -> np.ndarray:
        x = np.maximum(x, 0.0)
        mapped = (x * (2.51 * x + 0.03)) / (x * (2.43 * x + 0.59) + 0.14)
        return np.clip(mapped, 0.0, 1.0) ** (1.0 / 2.2)

    edge_def = 1.0 - spec.paint_edge_dark * ((1.0 - ndotv) ** 4.5) * (mat == MAT_PAINT)
    out_r = tonemap(cr * edge_def)
    out_g = tonemap(cg * edge_def)
    out_b = tonemap(cb * edge_def)

    # Preserve rich glowing crimson LED taillights (never washed out by ACES tonemap)
    is_emissive_tl = mat == MAT_TAILLIGHT
    out_r = np.where(is_emissive_tl, 0.98, out_r)
    out_g = np.where(is_emissive_tl, 0.08, out_g)
    out_b = np.where(is_emissive_tl, 0.07, out_b)

    flat_rgba = rgba.reshape(-1, 4)
    hit_global = idx[hit_local]
    flat_rgba[hit_global, 0] = out_r
    flat_rgba[hit_global, 1] = out_g
    flat_rgba[hit_global, 2] = out_b
    flat_rgba[hit_global, 3] = 1.0

    img_hi = Image.fromarray(np.clip(rgba * 255.0 + 0.5, 0, 255).astype(np.uint8), mode="RGBA")
    return img_hi.resize((size, size), Image.Resampling.LANCZOS)


def render_contact_shadow(spec: VehicleSpec, size: int = SPRITE_SIZE) -> Image.Image:
    """Renders a soft north-up elliptical AO contact shadow matched to vehicle footprint."""
    xs = (np.arange(size, dtype=np.float32) + 0.5 - 0.5 * size) / (0.5 * size)
    ys = (np.arange(size, dtype=np.float32) + 0.5 - 0.5 * size) / (0.5 * size)
    xx, yy = np.meshgrid(xs, ys)

    r_outer = np.sqrt((xx / spec.shadow_rx_outer) ** 2 + (yy / spec.shadow_ry_outer) ** 2)
    r_core = np.sqrt((xx / spec.shadow_rx_core) ** 2 + (yy / spec.shadow_ry_core) ** 2)

    penumbra = np.exp(-2.8 * (r_outer ** 2)) * 0.40
    core = np.exp(-3.2 * (r_core ** 2)) * spec.shadow_core_alpha
    tire_ao = np.zeros_like(xx)
    for wx in (-spec.shadow_tire_x, spec.shadow_tire_x):
        for wy in (-spec.shadow_tire_y, spec.shadow_tire_y):
            d2 = ((xx - wx) / 0.11) ** 2 + ((yy - wy) / 0.15) ** 2
            tire_ao += np.exp(-2.2 * d2) * 0.22

    alpha = np.clip(penumbra + core + tire_ao, 0.0, 0.80)
    edge_fade = np.clip(1.0 - np.maximum(np.abs(xx), np.abs(yy)) ** 6, 0.0, 1.0)
    alpha *= edge_fade

    rgba = np.zeros((size, size, 4), dtype=np.uint8)
    rgba[..., 0] = 6
    rgba[..., 1] = 14
    rgba[..., 2] = 12
    rgba[..., 3] = np.clip(alpha * 255.0 + 0.5, 0, 255).astype(np.uint8)
    return Image.fromarray(rgba, mode="RGBA")


def yaw_file_tag(deg: int) -> str:
    if deg == 0:
        return "0"
    if deg > 0:
        return f"p{deg}"
    return f"m{abs(deg)}"


def _render_job(args: Tuple[str, str, float, float, bool, str, int, int]) -> int:
    veh_key, out_file, yaw, elev, is_topdown, _, ssaa, quality = args
    spec = FLEET_SPECS[veh_key]
    img = render_frame(spec=spec, yaw_deg=yaw, elevation_deg=elev, is_topdown=is_topdown, ssaa=ssaa)
    img.save(out_file, "WEBP", quality=quality, method=6)
    return Path(out_file).stat().st_size


def build_fleet_preview_sheet(
    assets_root: Path,
    preview_path: Path,
    vehicle_keys: List[str],
) -> None:
    """
    Generates a high-resolution visual QA contact sheet showing every vehicle at
    yaw = 0, 30, 90, 180 deg composited with its ground shadow over BOTH a dark
    navigation road (#1A2622) and a light navigation road (#D8DDD9).
    """
    angles = [
        ("0 deg (Rear)", "chase_0.webp", 0),
        ("30 deg (Turn)", "chase_p30.webp", 30),
        ("90 deg (Side)", "chase_p90.webp", 90),
        ("180 deg (Front)", "chase_p180.webp", 180),
    ]
    dark_bg = (26, 38, 34, 255)      # #1A2622
    dark_lane = (38, 54, 48, 255)
    light_bg = (216, 221, 217, 255)  # #D8DDD9
    light_lane = (200, 206, 201, 255)

    cell_w, cell_h = 160, 160
    label_w = 175
    pad = 8
    header_h = 68
    group_gap = 18

    cols = len(angles) * 2  # Dark 4 + Light 4
    sheet_w = label_w + cols * cell_w + (cols + 1) * pad + group_gap
    sheet_h = header_h + len(vehicle_keys) * (cell_h + pad) + pad + 12

    sheet = Image.new("RGBA", (sheet_w, sheet_h), (18, 24, 22, 255))
    draw = ImageDraw.Draw(sheet)
    draw.text(
        (pad + 6, 12),
        "SahlMaps 3D Vehicle Fleet Preview (v2.39 clean 35 deg chase elevation, 4x SSAA -> 144x144 WebP q=88)",
        fill=(229, 188, 84, 255),
    )

    dark_x0 = label_w + pad
    light_x0 = label_w + pad + len(angles) * (cell_w + pad) + group_gap
    draw.text((dark_x0, 34), "DARK ROAD (#1A2622)", fill=(160, 232, 205, 255))
    draw.text((light_x0, 34), "LIGHT ROAD (#D8DDD9)", fill=(230, 234, 230, 255))
    for i, (alabel, _, _) in enumerate(angles):
        draw.text((dark_x0 + i * (cell_w + pad) + 34, 50), alabel, fill=(210, 216, 213, 255))
        draw.text((light_x0 + i * (cell_w + pad) + 34, 50), alabel, fill=(210, 216, 213, 255))

    for r_idx, key in enumerate(vehicle_keys):
        spec = FLEET_SPECS[key]
        vdir = assets_root / key
        y0 = header_h + r_idx * (cell_h + pad)

        # Row label box
        draw.rectangle([pad, y0, label_w - 4, y0 + cell_h], fill=(24, 34, 31, 255), outline=(48, 72, 64, 255))
        draw.text((pad + 10, y0 + 52), spec.display_name, fill=(245, 243, 236, 255))
        draw.text((pad + 10, y0 + 72), f"id: {key}", fill=(168, 190, 182, 255))
        size_kb = sum(p.stat().st_size for p in vdir.glob("*.webp")) / 1024.0
        draw.text((pad + 10, y0 + 92), f"56 WebP: {size_kb:.0f} KB", fill=(229, 188, 84, 255))

        sh_path = vdir / "shadow.webp"
        shadow_img = Image.open(sh_path).convert("RGBA") if sh_path.exists() else None

        for mode_idx, (bg, lane, base_x) in enumerate(
            ((dark_bg, dark_lane, dark_x0), (light_bg, light_lane, light_x0))
        ):
            for c_idx, (_, fname, yaw) in enumerate(angles):
                x0 = base_x + c_idx * (cell_w + pad)
                tile = Image.new("RGBA", (cell_w, cell_h), bg)
                td = ImageDraw.Draw(tile)
                # Subtle road lane + emerald nav stripe center
                td.rectangle([cell_w // 2 - 44, 0, cell_w // 2 + 44, cell_h], fill=lane)
                td.rectangle([cell_w // 2 - 7, 0, cell_w // 2 + 7, cell_h], fill=(31, 209, 153, 255))

                cx = cell_w // 2
                anchor_y = cell_h // 2 + 12
                if shadow_img is not None:
                    sh_rot = shadow_img.rotate(-yaw, resample=Image.Resampling.BICUBIC, expand=False)
                    cos_tilt = max(0.35, math.cos(math.radians(55.0)))
                    sh_h = max(16, int(round(sh_rot.height * cos_tilt)))
                    sh_persp = sh_rot.resize((sh_rot.width, sh_h), Image.Resampling.LANCZOS)
                    tile.alpha_composite(sh_persp, (cx - sh_persp.width // 2, anchor_y - sh_persp.height // 2))

                car_path = vdir / fname
                if car_path.exists():
                    car_img = Image.open(car_path).convert("RGBA")
                    car_y = anchor_y - GROUND_CENTER_Y_3D
                    tile.alpha_composite(car_img, (cx - car_img.width // 2, car_y))

                td.rectangle([0, 0, cell_w - 1, cell_h - 1], outline=(70, 96, 86, 255) if mode_idx == 0 else (150, 160, 154, 255))
                sheet.alpha_composite(tile, (x0, y0))

    preview_path.parent.mkdir(parents=True, exist_ok=True)
    sheet.save(preview_path, "PNG")


def main() -> None:
    parser = argparse.ArgumentParser(description="Render SahlMaps 2.5D 3D vehicle fleet turntables.")
    parser.add_argument(
        "--assets-root",
        type=Path,
        default=Path("app/src/main/assets/vehicles"),
        help="Root output directory for vehicle WebP folders.",
    )
    parser.add_argument(
        "--preview",
        type=Path,
        default=Path("tools/vehicle_preview_sheet.png"),
        help="Output path for the dual dark/light QA contact sheet PNG.",
    )
    parser.add_argument(
        "--vehicles",
        type=str,
        default="all",
        help="Comma-separated vehicle keys or 'all' (default: all).",
    )
    parser.add_argument("--ssaa", type=int, default=DEFAULT_SSAA, help=f"Supersampling factor (default: {DEFAULT_SSAA}).")
    parser.add_argument("--quality", type=int, default=DEFAULT_QUALITY, help=f"WebP quality (default: {DEFAULT_QUALITY}).")
    parser.add_argument("--workers", type=int, default=max(1, min(12, os.cpu_count() or 4)), help="Parallel worker processes.")
    args = parser.parse_args()

    if args.vehicles.strip().lower() == "all":
        vehicle_keys = list(FLEET_SPECS.keys())
    else:
        vehicle_keys = [k.strip() for k in args.vehicles.split(",") if k.strip()]
        for k in vehicle_keys:
            if k not in FLEET_SPECS:
                raise SystemExit(f"Unknown vehicle key '{k}'. Valid: {list(FLEET_SPECS.keys())}")

    t0 = time.time()
    jobs: List[Tuple[str, str, float, float, bool, str, int, int]] = []

    for key in vehicle_keys:
        out_dir = args.assets_root / key
        out_dir.mkdir(parents=True, exist_ok=True)

        # Render shadow.webp immediately (super fast)
        shadow = render_contact_shadow(FLEET_SPECS[key], SPRITE_SIZE)
        shadow.save(out_dir / "shadow.webp", "WEBP", quality=args.quality, method=6)

        for yaw in CHASE_YAW_ANGLES:
            jobs.append((key, str(out_dir / f"chase_{yaw_file_tag(yaw)}.webp"), float(yaw), 24.0, False, "chase", args.ssaa, args.quality))
        for yaw in BIRDSEYE_YAW_ANGLES:
            jobs.append((key, str(out_dir / f"birdseye_{yaw_file_tag(yaw)}.webp"), float(yaw), 65.0, False, "be", args.ssaa, args.quality))
        jobs.append((key, str(out_dir / "topdown.webp"), 0.0, 90.0, True, "td", args.ssaa, min(94, args.quality + 4)))

    print(f"Rendering {len(jobs)} frames across {len(vehicle_keys)} vehicles at {args.ssaa}x SSAA ({SPRITE_SIZE * args.ssaa}px -> {SPRITE_SIZE}px WebP q={args.quality}) using {args.workers} workers...")
    with ProcessPoolExecutor(max_workers=args.workers) as pool:
        list(pool.map(_render_job, jobs))

    build_fleet_preview_sheet(args.assets_root, args.preview, list(FLEET_SPECS.keys()))

    elapsed = time.time() - t0
    for key in vehicle_keys:
        vdir = args.assets_root / key
        total_kb = sum(p.stat().st_size for p in vdir.glob("*.webp")) / 1024.0
        count = len(list(vdir.glob("*.webp")))
        print(f"  {key:14s}: {count:2d} WebP files, {total_kb:6.1f} KB")
    print(f"Done in {elapsed:.1f}s! Preview sheet -> {args.preview}")


if __name__ == "__main__":
    main()
