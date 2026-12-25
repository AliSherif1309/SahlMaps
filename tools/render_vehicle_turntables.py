#!/usr/bin/env python3
"""
Flagship GPU PBR 3D `.glb` Vehicle Turntable Renderer for SahlMaps (Phone + Android Auto).

Loads real 3D car meshes from `tools/vehicle_models/<key>.glb` via `trimesh`, normalizes
orientation/scale/ground-contact (`Y = 0` flush on wheel bottoms), applies Sahl luxury PBR
clearcoat paint finishes + dark-tinted glass + crisp headlights/glowing crimson taillights,
and renders via hardware OpenGL 3.3 (`moderngl`) at 512x512 (4x MSAA) -> Lanczos 144x144 WebP.

Camera perspective:
  - Chase 3D band (34 deg elevation): 36 yaw frames (5 deg steps -45..+45, 15 deg elsewhere)
  - Bird's-Eye Approach band (66 deg elevation): 18 yaw frames (20 deg steps)
  - 2D Top-Down band (90 deg elevation): 1 overhead frame
  - Grounded Contact Shadow: `shadow.webp` matched to each car's exact mesh footprint
"""

from __future__ import annotations

import argparse
import math
import time
from dataclasses import dataclass, field
from pathlib import Path
from typing import Dict, List, Optional, Tuple

import moderngl
import numpy as np
import trimesh
from PIL import Image, ImageDraw

# Exact yaw tables shared with VehicleTurntableCatalog in Kotlin.
CHASE_YAW_ANGLES: List[int] = (
    list(range(-165, -45, 15))
    + list(range(-45, 46, 5))
    + list(range(60, 181, 15))
)  # 36 frames

BIRDSEYE_YAW_ANGLES: List[int] = list(range(-160, 181, 20))  # 18 frames

SPRITE_SIZE = 256
RENDER_SIZE_DEFAULT = 768
DEFAULT_QUALITY = 92
CHASE_ELEVATION_DEG = 34.0
GROUND_CENTER_Y_3D = 164


def srgb_to_linear(rgb: Tuple[float, float, float]) -> Tuple[float, float, float]:
    return tuple(float(c) ** 2.2 for c in rgb)


def hex_to_linear(hex_str: str) -> Tuple[float, float, float]:
    h = hex_str.lstrip("#")
    r, g, b = int(h[0:2], 16) / 255.0, int(h[2:4], 16) / 255.0, int(h[4:6], 16) / 255.0
    return srgb_to_linear((r, g, b))


@dataclass(frozen=True)
class GlbVehicleConfig:
    key: str
    display_name: str
    glb_name: str
    target_length: float
    paint_hex: str
    paint_metallic: float
    paint_roughness: float
    clearcoat: float
    paint_is_satin: bool = False
    gold_accent_hex: Optional[str] = None
    rim_dark: bool = False
    # Exact material name hints (lowercase substrings) for body paint override
    body_mat_hints: Tuple[str, ...] = ()
    glass_mat_hints: Tuple[str, ...] = ()
    trim_accent_hints: Tuple[str, ...] = ()
    rim_mat_hints: Tuple[str, ...] = ()
    tire_mat_hints: Tuple[str, ...] = ()
    taillight_mat_hints: Tuple[str, ...] = ()
    headlight_mat_hints: Tuple[str, ...] = ()
    # Force rotate around Y axis (degrees) so +Z = Front, -Z = Rear (0 deg camera looks at -Z rear)
    yaw_offset_deg: float = 0.0
    # Optional camera distance multiplier for uniform visual scale on the road
    cam_scale: float = 1.0
    # Drop textures on overridden body paint so metallic clearcoat is clean & uniform
    strip_body_texture: bool = True


FLEET_CONFIGS: Dict[str, GlbVehicleConfig] = {
    "white_4x4": GlbVehicleConfig(
        key="white_4x4",
        display_name="White 4x4 (3D)",
        glb_name="white_4x4.glb",
        target_length=4.78,
        paint_hex="#F4F5F2",
        paint_metallic=0.14,
        paint_roughness=0.19,
        clearcoat=0.96,
        body_mat_hints=("carpaint",),
        glass_mat_hints=("glass_n", "windowsurround"),
        rim_mat_hints=("rim_main", "rim_secondary"),
        tire_mat_hints=("tyre",),
        taillight_mat_hints=("lightglassnormal_red",),
        headlight_mat_hints=("lightglassnormal_orange",),
        yaw_offset_deg=0.0,
        cam_scale=1.00,
    ),
    "pearl_sedan": GlbVehicleConfig(
        key="pearl_sedan",
        display_name="Pearl Sedan",
        glb_name="pearl_sedan.glb",
        target_length=4.82,
        paint_hex="#EFF2F5",
        paint_metallic=0.22,
        paint_roughness=0.18,
        clearcoat=1.00,
        body_mat_hints=("metallic",),
        glass_mat_hints=("translucent",),
        rim_mat_hints=("material_4",),
        yaw_offset_deg=180.0,
        cam_scale=1.00,
    ),
    "qatar_maroon": GlbVehicleConfig(
        key="qatar_maroon",
        display_name="Qatar Maroon",
        glb_name="qatar_maroon.glb",
        target_length=4.72,
        paint_hex="#8A1538",
        paint_metallic=0.50,
        paint_roughness=0.17,
        clearcoat=1.00,
        rim_dark=True,
        body_mat_hints=("=amdb11",),
        glass_mat_hints=("amdb11_glass", "amdb11_rearglass"),
        rim_mat_hints=("amdb11_wheel_grey",),
        taillight_mat_hints=("amdb11_taillight", "amdb11_signal_r", "amdb11_chmsl"),
        headlight_mat_hints=("amdb11_headlight", "amdb11_runninglight", "amdb11_highbeam"),
        yaw_offset_deg=0.0,
        cam_scale=1.00,
    ),
    "desert_gold": GlbVehicleConfig(
        key="desert_gold",
        display_name="Desert Gold",
        glb_name="desert_gold.glb",
        target_length=4.80,
        paint_hex="#C8AE7D",
        paint_metallic=0.46,
        paint_roughness=0.19,
        clearcoat=0.95,
        body_mat_hints=("metallic",),
        glass_mat_hints=("translucent",),
        yaw_offset_deg=180.0,
        cam_scale=1.00,
    ),
    "apex_gt": GlbVehicleConfig(
        key="apex_gt",
        display_name="Apex GT",
        glb_name="apex_gt.glb",
        target_length=4.62,
        paint_hex="#E86A17",
        paint_metallic=0.46,
        paint_roughness=0.17,
        clearcoat=1.00,
        rim_dark=True,
        body_mat_hints=("oempaint",),
        glass_mat_hints=("glassmtl",),
        rim_mat_hints=("wheel1a", "wheel2a"),
        taillight_mat_hints=("glassred",),
        yaw_offset_deg=0.0,
        cam_scale=1.02,
    ),
    "stealth_gold": GlbVehicleConfig(
        key="stealth_gold",
        display_name="Stealth Gold",
        glb_name="stealth_gold.glb",
        target_length=4.80,
        paint_hex="#1A1D1F",
        paint_metallic=0.30,
        paint_roughness=0.34,
        clearcoat=0.45,
        paint_is_satin=True,
        gold_accent_hex="#E5BC54",
        rim_dark=True,
        body_mat_hints=("=body",),
        glass_mat_hints=("=glass",),
        rim_mat_hints=("wheellight",),
        yaw_offset_deg=180.0,
        cam_scale=1.00,
    ),
}


# ---------------------------------------------------------------------------
# OpenGL 3.3 Core PBR Clearcoat Shader
# ---------------------------------------------------------------------------

VERTEX_SHADER = """
#version 330 core
in vec3 in_pos;
in vec3 in_norm;
in vec2 in_uv;

uniform mat4 u_mvp;
uniform mat4 u_model;

out vec3 v_world_pos;
out vec3 v_world_norm;
out vec2 v_uv;

void main() {
    vec4 wp = u_model * vec4(in_pos, 1.0);
    v_world_pos = wp.xyz;
    v_world_norm = normalize(mat3(u_model) * in_norm);
    v_uv = in_uv;
    gl_Position = u_mvp * vec4(in_pos, 1.0);
}
"""

FRAGMENT_SHADER = """
#version 330 core
in vec3 v_world_pos;
in vec3 v_world_norm;
in vec2 v_uv;

uniform vec3 u_cam_pos;
uniform vec3 u_cam_right;
uniform vec3 u_cam_up;
uniform vec3 u_cam_fwd;

uniform vec4 u_base_color;      // linear RGBA
uniform float u_metallic;
uniform float u_roughness;
uniform float u_clearcoat;
uniform int u_mat_mode;         // 0=normal, 1=paint, 2=glass, 3=emissive_hl, 4=emissive_tl, 5=gold_accent, 6=tire, 7=rim
uniform int u_has_tex;
uniform int u_tint_tex;         // 1 = modulate texture luminance with u_base_color
uniform float u_car_half_len;
uniform float u_car_height;
uniform sampler2D u_tex;

out vec4 frag_color;

const float PI = 3.14159265359;

float ggx_d(float ndoth, float rough) {
    float a = max(0.04, rough * rough);
    float a2 = a * a;
    float d = ndoth * ndoth * (a2 - 1.0) + 1.0;
    return a2 / max(PI * d * d, 1e-5);
}

vec3 sample_studio_hdri(vec3 R) {
    // Y-up studio automotive photography cyclorama
    float up = clamp(R.y, -1.0, 1.0);
    float sky_t = clamp(up, 0.0, 1.0);

    vec3 col;
    if (up >= 0.0) {
        col = mix(vec3(0.16, 0.19, 0.23), vec3(0.54, 0.59, 0.66), pow(sky_t, 0.72));
    } else {
        col = mix(vec3(0.03, 0.04, 0.05), vec3(0.08, 0.09, 0.10), 1.0 + up);
    }

    // Crisp automotive horizon studio strip (creates sleek liquid reflection ribbon along flanks!)
    float horizon = exp(-pow((up - 0.12) / 0.062, 2.0));
    col += vec3(0.95, 1.00, 1.06) * horizon;

    // Broad overhead curved softbox strip
    float overhead = exp(-pow((up - 0.82) / 0.22, 2.0)) * exp(-pow(R.x / 0.48, 2.0));
    col += vec3(1.38, 1.38, 1.34) * overhead;

    // 3/4 warm key softbox
    float kdot = max(dot(R, normalize(vec3(-0.48, 0.76, 0.44))), 0.0);
    col += vec3(1.60, 1.56, 1.48) * pow(kdot, 20.0);

    // Cool rim reflection
    float rdot = max(dot(R, normalize(vec3(0.62, 0.58, -0.52))), 0.0);
    col += vec3(0.85, 0.96, 1.08) * pow(rdot, 12.0);

    return col;
}

vec3 aces_tonemap(vec3 x) {
    x = max(x, vec3(0.0));
    vec3 m = (x * (2.51 * x + 0.03)) / (x * (2.43 * x + 0.59) + 0.14);
    return pow(clamp(m, 0.0, 1.0), vec3(1.0 / 2.2));
}

void main() {
    vec3 N = normalize(v_world_norm);
    vec3 V = normalize(u_cam_pos - v_world_pos);
    // Double-sided safe normal
    if (dot(N, V) < 0.0) N = -N;

    vec3 base = u_base_color.rgb;
    float alpha = u_base_color.a;
    if (u_has_tex == 1) {
        vec4 t = texture(u_tex, v_uv);
        vec3 t_lin = pow(max(t.rgb, vec3(0.0)), vec3(2.2));
        if (u_tint_tex == 1) {
            float lum = dot(t_lin, vec3(0.299, 0.587, 0.114));
            // Preserve crisp headlight/taillight/window details on UV-atlas car textures while painting body!
            float red_score = t.r - max(t.g, t.b);
            if (red_score > 0.22 && v_world_pos.z < -u_car_half_len * 0.65) {
                // Vivid crimson taillight baked in atlas!
                frag_color = vec4(0.98, 0.09, 0.08, 1.0);
                return;
            }
            if (lum > 0.72 && v_world_pos.z > u_car_half_len * 0.72 && v_world_pos.y > 0.25 && v_world_pos.y < u_car_height * 0.62) {
                // Bright LED headlight baked in atlas!
                frag_color = vec4(0.96, 0.98, 1.00, 1.0);
                return;
            }
            if (lum < 0.09) {
                // Keep dark grilles, window frames, tires dark!
                base = t_lin * 1.1;
            } else {
                base = u_base_color.rgb * clamp(0.45 + 0.85 * lum, 0.35, 1.15);
            }
        } else {
            // Preserve vivid crimson taillights & crisp white headlights on textured multi-part car atlases
            float red_score = t.r - max(t.g, t.b);
            if (red_score > 0.13 && t.r > 0.18 && v_world_pos.z < -u_car_half_len * 0.68 && v_world_pos.y > 0.35) {
                frag_color = vec4(0.98, 0.09, 0.08, 1.0);
                return;
            }
            if (u_mat_mode == 5) {
                // Stealth Gold textured wheel+light atlas: tint bright silver rim spokes & trim to Sahl Gold!
                float lum = dot(t_lin, vec3(0.299, 0.587, 0.114));
                if (lum > 0.38 && v_world_pos.z > u_car_half_len * 0.72 && v_world_pos.y > 0.42) {
                    frag_color = vec4(0.96, 0.98, 1.00, 1.0);
                    return;
                }
                if (lum > 0.14 && abs(v_world_pos.x) > 0.65 && v_world_pos.y < 0.72) {
                    // Subtle Sahl Gold alloy rim highlights!
                    base = u_base_color.rgb * clamp(0.35 + 1.15 * lum, 0.20, 1.15);
                } else {
                    base = t_lin;
                }
            } else {
                base = t_lin * u_base_color.rgb;
            }
        }
        alpha *= t.a;
    }

    // Subtle procedural height-based undercarriage & wheel-well AO
    float h_ao = mix(0.42, 1.0, smoothstep(0.02, 0.42, v_world_pos.y));
    float up_ao = mix(0.62, 1.0, clamp(N.y * 0.5 + 0.5, 0.0, 1.0));
    float ao = h_ao * up_ao;

    // 3-point camera-anchored studio lighting for uniform flagship luster across all 360 deg
    vec3 L_key = normalize(-u_cam_right * 0.44 + u_cam_up * 0.72 - u_cam_fwd * 0.54);
    vec3 L_fill = normalize(u_cam_right * 0.72 + u_cam_up * 0.44 - u_cam_fwd * 0.54);
    vec3 L_top = normalize(vec3(0.05, 0.98, 0.15));

    float ndotl_key = max(dot(N, L_key), 0.0);
    float ndotl_fill = max(dot(N, L_fill), 0.0);
    float ndotl_top = max(dot(N, L_top), 0.0);
    float ndotv = max(dot(N, V), 0.001);

    vec3 H_key = normalize(L_key + V);
    vec3 H_fill = normalize(L_fill + V);
    float ndoth_key = max(dot(N, H_key), 0.0);
    float ndoth_fill = max(dot(N, H_fill), 0.0);

    vec3 R = reflect(-V, N);
    vec3 env = sample_studio_hdri(R);

    float fresnel = pow(1.0 - ndotv, 5.0);
    float F0_coat = 0.04 + 0.96 * fresnel;

    // --- Emissive Taillights ---
    if (u_mat_mode == 4) {
        frag_color = vec4(1.00, 0.08, 0.07, 1.0);
        return;
    }
    // --- Emissive Headlights ---
    if (u_mat_mode == 3) {
        frag_color = vec4(0.96, 0.98, 1.00, 1.0);
        return;
    }
    // --- Clear Light Cover Glass (Range Rover outer lamp lenses at front/rear; cabin stays dark glass!) ---
    if (u_mat_mode == 8) {
        if (abs(v_world_pos.z) > u_car_half_len * 0.68 && v_world_pos.y < u_car_height * 0.68) {
            if (v_world_pos.z < 0.0) {
                // Rear taillight outer lens -> glowing crimson LED bar!
                frag_color = vec4(1.00, 0.10, 0.09, 0.92);
                return;
            }
            float g_spec = ggx_d(ndoth_key, 0.07) * 0.06;
            vec3 lens_col = aces_tonemap(env * (0.14 + 0.48 * fresnel) + vec3(g_spec));
            frag_color = vec4(lens_col, 0.16 + 0.24 * fresnel);
            return;
        }
    }

    vec3 color_lin;

    if (u_mat_mode == 2 || u_mat_mode == 8) {
        // On Stealth Gold (Urus), the shared `glass` material also wraps the rear taillight & front headlight lenses!
        if (u_tint_tex == 2) {
            if (v_world_pos.z < -u_car_half_len * 0.78 && v_world_pos.y > 0.62 && v_world_pos.y < 1.16) {
                frag_color = vec4(1.00, 0.09, 0.08, 1.0);
                return;
            }
            if (v_world_pos.z > u_car_half_len * 0.78 && v_world_pos.y > 0.48 && v_world_pos.y < 0.98) {
                frag_color = vec4(0.96, 0.98, 1.00, 1.0);
                return;
            }
        }
        // Dark-tinted luxury automotive glass with crisp diagonal sky reflection gradient
        float sky_g = clamp(R.y * 0.70 + 0.30, 0.0, 1.0);
        float diag = exp(-pow((R.x * 0.55 + R.z * 0.35 - R.y * 0.72 + 0.18) / 0.18, 2.0)) * 0.28;
        float g_refl = 0.08 + 0.58 * fresnel;
        float g_spec = ggx_d(ndoth_key, 0.07) * 0.05;
        color_lin = vec3(0.008, 0.013, 0.020) * ao
                  + env * g_refl * vec3(0.38, 0.46, 0.58)
                  + vec3(0.24, 0.32, 0.42) * diag
                  + vec3(0.018, 0.030, 0.052) * sky_g
                  + vec3(1.0) * g_spec;
        alpha = 1.0; // Solid dark-tinted luxury glass (no empty hollow interior gaps!)
    } else if (u_mat_mode == 1) {
        // Dual-lobe GGX Metallic Automotive Clearcoat Paint
        float flop = 0.76 + 0.30 * pow(ndotv, 0.65);
        float diff = (0.30 + 0.72 * ndotl_key + 0.22 * ndotl_fill + 0.16 * ndotl_top) * ao;
        float spec_base = ggx_d(ndoth_key, u_roughness) * 0.13 + ggx_d(ndoth_fill, u_roughness + 0.08) * 0.04;
        vec3 base_tint = mix(vec3(0.28), base * 1.45, u_metallic);

        float coat_rough = mix(0.24, 0.09, u_clearcoat);
        float spec_coat = ggx_d(ndoth_key, coat_rough) * 0.044 * u_clearcoat;
        float env_w = (0.08 + 0.42 * F0_coat) * u_clearcoat * ao;
        vec3 env_tint = mix(vec3(0.62), clamp(base * 2.2, 0.0, 1.0), 0.38);

        color_lin = base * flop * diff + base_tint * spec_base + env * env_w * env_tint + vec3(spec_coat);
    } else if (u_mat_mode == 5) {
        // Brushed Sahl Gold Metallic Trim
        float diff = (0.32 + 0.68 * ndotl_key + 0.22 * ndotl_fill) * ao;
        color_lin = base * diff + env * base * (0.45 + 0.35 * fresnel) + vec3(1.0, 0.88, 0.55) * ggx_d(ndoth_key, 0.15) * 0.06;
    } else if (u_mat_mode == 6) {
        // Matte Charcoal Rubber Tires
        float diff = (0.20 + 0.44 * ndotl_key + 0.16 * ndotl_fill) * ao;
        color_lin = vec3(0.024, 0.026, 0.029) * diff + vec3(0.025) * ggx_d(ndoth_key, 0.44);
    } else if (u_mat_mode == 7) {
        // Metallic Alloy Rims (Silver or Gunmetal)
        float diff = (0.28 + 0.58 * ndotl_key + 0.20 * ndotl_fill) * ao;
        color_lin = base * diff + env * (0.42 + 0.36 * fresnel) * (0.45 + 0.55 * base) + vec3(ggx_d(ndoth_key, 0.14) * 0.055);
    } else {
        // Standard PBR Trim / Chrome / Grille / Interior
        float diff = (0.26 + 0.64 * ndotl_key + 0.20 * ndotl_fill + 0.10 * ndotl_top) * ao;
        float spec = ggx_d(ndoth_key, clamp(u_roughness, 0.10, 0.65)) * 0.07;
        vec3 env_c = env * (0.06 + 0.38 * u_metallic + 0.25 * fresnel) * ao;
        color_lin = base * (1.0 - 0.55 * u_metallic) * diff + env_c * mix(vec3(1.0), base + vec3(0.15), u_metallic) + vec3(spec);
    }

    // Subtle edge contour definition on light paints so White 4x4 / Pearl Sedan stay crisp on Light Road
    float edge_def = (u_mat_mode == 1) ? (1.0 - 0.14 * pow(1.0 - ndotv, 4.0)) : 1.0;
    vec3 out_rgb = aces_tonemap(color_lin * edge_def);

    frag_color = vec4(out_rgb, clamp(alpha, 0.0, 1.0));
}
"""


# ---------------------------------------------------------------------------
# Camera Matrix Helpers (Right-Handed OpenGL Y-Up: +Z = Front, -Z = Rear, +X = Left)
# ---------------------------------------------------------------------------

def look_at_matrix(eye: np.ndarray, target: np.ndarray, up: np.ndarray) -> np.ndarray:
    f = target - eye
    f = f / np.linalg.norm(f)
    r = np.cross(f, up)
    r = r / np.linalg.norm(r)
    u = np.cross(r, f)
    m = np.eye(4, dtype=np.float32)
    m[0, :3] = r
    m[1, :3] = u
    m[2, :3] = -f
    m[0, 3] = -np.dot(r, eye)
    m[1, 3] = -np.dot(u, eye)
    m[2, 3] = np.dot(f, eye)
    return m


def perspective_matrix(fov_y_deg: float, aspect: float, near: float, far: float, shift_y: float = 0.0) -> np.ndarray:
    f = 1.0 / math.tan(math.radians(fov_y_deg) * 0.5)
    m = np.zeros((4, 4), dtype=np.float32)
    m[0, 0] = f / aspect
    m[1, 1] = f
    m[1, 2] = shift_y  # Vertical principal-point shift so ground center sits at GROUND_CENTER_Y_3D!
    m[2, 2] = (far + near) / (near - far)
    m[2, 3] = (2.0 * far * near) / (near - far)
    m[3, 2] = -1.0
    return m


# ---------------------------------------------------------------------------
# GLB Scene Loader + Smart Material Classifier
# ---------------------------------------------------------------------------

@dataclass
class GpuPart:
    vao: moderngl.VertexArray
    vbo: moderngl.Buffer
    tex: Optional[moderngl.Texture]
    base_color: Tuple[float, float, float, float]
    metallic: float
    roughness: float
    clearcoat: float
    mat_mode: int
    tint_tex: int
    is_transparent: bool = False


@dataclass
class LoadedVehicle:
    config: GlbVehicleConfig
    parts: List[GpuPart]
    half_w: float
    half_len: float
    height: float


def _hint_match(ml: str, hints: Tuple[str, ...]) -> bool:
    for h in hints:
        if h.startswith("="):
            if ml == h[1:]:
                return True
        elif h in ml:
            return True
    return False


def classify_material(
    mname: str,
    bcf: Optional[np.ndarray],
    has_tex: bool,
    cfg: GlbVehicleConfig,
    mesh_center_z: float,
    mesh_center_y: float,
    car_half_len: float,
    car_height: float,
) -> Tuple[int, Tuple[float, float, float, float], float, float, float, int]:
    """
    Returns (mat_mode, linear_rgba, metallic, roughness, clearcoat, tint_tex).
    mat_mode: 0=std, 1=paint, 2=glass, 3=hl, 4=tl, 5=gold, 6=tire, 7=rim
    """
    ml = mname.lower()
    paint_lin = hex_to_linear(cfg.paint_hex)

    # Extract original linear RGBA if present
    orig_rgba = (0.55, 0.55, 0.55, 1.0)
    if bcf is not None and len(bcf) >= 3:
        arr = np.asarray(bcf, dtype=np.float32)
        if arr.max() > 1.5:
            arr = arr / 255.0
        a = float(arr[3]) if len(arr) >= 4 else 1.0
        orig_rgba = (float(arr[0]) ** 2.2, float(arr[1]) ** 2.2, float(arr[2]) ** 2.2, a)

    # 1. Explicit Taillight match (check BEFORE glass because e.g. LightGlassNormal_Red / GlassRed has 'glass' in name!)
    if _hint_match(ml, cfg.taillight_mat_hints) or "taillight" in ml or "brake" in ml:
        return 4, (0.98, 0.08, 0.07, 1.0), 0.0, 0.10, 1.0, 0

    # 2. Explicit Headlight match
    if _hint_match(ml, cfg.headlight_mat_hints) or "headlight" in ml or "runninglight" in ml:
        return 3, (1.0, 1.0, 1.0, 1.0), 0.0, 0.08, 1.0, 0

    # 2b. Range Rover Sport shared glass/lamp cover (`rM_Glass_WindowFront_Low1`): clear/crimson at lamps, dark glass in cabin
    if "windowfront" in ml:
        return 8, (0.01, 0.015, 0.022, 1.0), 0.0, 0.08, 1.0, 0

    # 3. Explicit Glass match
    if _hint_match(ml, cfg.glass_mat_hints) or "glass" in ml or "window" in ml or "windshield" in ml or (not has_tex and orig_rgba[3] < 0.85):
        # Flag Urus shared glass so its rear taillight lens band glows crisp crimson LED red
        glass_flag = 2 if (cfg.key == "stealth_gold") else 0
        return 2, (0.01, 0.015, 0.022, 1.0), 0.0, 0.08, 1.0, glass_flag

    # 4. Explicit Body Paint match
    if _hint_match(ml, cfg.body_mat_hints):
        tint_flag = 1 if (has_tex and not cfg.strip_body_texture) else 0
        return 1, (*paint_lin, 1.0), cfg.paint_metallic, cfg.paint_roughness, cfg.clearcoat, tint_flag

    # 5. Tires
    if _hint_match(ml, cfg.tire_mat_hints) or "tire" in ml or "tyre" in ml or "rubber" in ml:
        return 6, (0.025, 0.027, 0.030, 1.0), 0.0, 0.55, 0.0, 0

    # 6. Rims / Wheels
    if _hint_match(ml, cfg.rim_mat_hints) or "rim" in ml or "alloy" in ml:
        if cfg.gold_accent_hex and "wheel" in ml and has_tex:
            # Textured wheel+light atlas (stealth_gold Urus) -> subtle Sahl Gold rim accents + crisp lights!
            g_lin = hex_to_linear(cfg.gold_accent_hex)
            return 5, (*g_lin, 1.0), 0.85, 0.22, 0.5, 0
        if cfg.rim_dark:
            return 7, (0.14, 0.15, 0.17, 1.0), 0.85, 0.20, 0.5, 0
        return 7, (0.64, 0.67, 0.70, 1.0), 0.88, 0.16, 0.6, 0

    # 7. Gold accent trim on Stealth Gold
    if cfg.gold_accent_hex and (_hint_match(ml, cfg.trim_accent_hints) or "chrome" in ml or "badge" in ml):
        g_lin = hex_to_linear(cfg.gold_accent_hex)
        return 5, (*g_lin, 1.0), 0.90, 0.20, 0.5, 0

    # 8. Red non-textured taillight or caliper material
    if not has_tex and orig_rgba[0] > 0.25 and orig_rgba[1] < 0.08 and orig_rgba[2] < 0.08 and "caliper" not in ml and "engine" not in ml:
        return 4, (0.98, 0.08, 0.07, 1.0), 0.0, 0.10, 1.0, 0

    # 9. Default standard material
    if has_tex:
        return 0, (1.0, 1.0, 1.0, 1.0), 0.15, 0.35, 0.2, 0
    lum = 0.299 * orig_rgba[0] + 0.587 * orig_rgba[1] + 0.114 * orig_rgba[2]
    metal = 0.72 if lum > 0.32 else 0.15
    rough = 0.22 if lum > 0.32 else 0.42
    return 0, orig_rgba, metal, rough, 0.2, 0


def load_glb_vehicle(ctx: moderngl.Context, prog: moderngl.Program, models_dir: Path, cfg: GlbVehicleConfig) -> LoadedVehicle:
    glb_path = models_dir / cfg.glb_name
    if not glb_path.exists():
        raise FileNotFoundError(f"Missing GLB model: {glb_path}")

    sc = trimesh.load(str(glb_path))
    raw_items: List[Tuple[trimesh.Trimesh, str, Optional[np.ndarray], Optional[Image.Image]]] = []

    if isinstance(sc, trimesh.Trimesh):
        sc_nodes = [(np.eye(4), sc, "body")]
    else:
        sc_nodes = []
        for node_name in sc.graph.nodes_geometry:
            tf, geom_name = sc.graph[node_name]
            g = sc.geometry[geom_name]
            if isinstance(g, trimesh.Trimesh) and len(g.faces) > 0:
                sc_nodes.append((tf, g, geom_name))

    # First pass: collect transformed meshes, filtering out stray flat floor quads (e.g. Land Cruiser floor!)
    prelim: List[Tuple[trimesh.Trimesh, np.ndarray, str, Optional[np.ndarray], Optional[Image.Image]]] = []
    for tf, g, geom_name in sc_nodes:
        verts = trimesh.transform_points(g.vertices, tf).astype(np.float32)
        ext = verts.max(axis=0) - verts.min(axis=0)
        # Drop huge flat ground-plane quads (tiny height, <= 16 faces)
        if len(g.faces) <= 16 and ext[1] < 0.005 * max(float(ext.max()), 1e-6):
            continue
        mat = getattr(g.visual, "material", None)
        mname = getattr(mat, "name", None) or geom_name
        bcf = getattr(mat, "baseColorFactor", None)
        tex_img = getattr(mat, "baseColorTexture", None)
        if tex_img is not None and not isinstance(tex_img, Image.Image):
            tex_img = None
        prelim.append((g, verts, mname, bcf, tex_img))

    # Compute overall bounds in glTF Y-up space
    all_min = np.min([v.min(axis=0) for _, v, _, _, _ in prelim], axis=0)
    all_max = np.max([v.max(axis=0) for _, v, _, _, _ in prelim], axis=0)
    ext = all_max - all_min

    # Ensure longest horizontal axis is Z (+Z = front, -Z = rear)
    swap_xz = bool(ext[0] > ext[2] * 1.15)

    center_x = 0.5 * (all_min[0] + all_max[0])
    min_y = all_min[1]
    center_z = 0.5 * (all_min[2] + all_max[2])
    raw_len = float(ext[0] if swap_xz else ext[2])
    scale = cfg.target_length / max(raw_len, 1e-6)

    yaw_rad = math.radians(cfg.yaw_offset_deg)
    cy, sy = math.cos(yaw_rad), math.sin(yaw_rad)

    def xform_pts(pts: np.ndarray) -> np.ndarray:
        p = pts.copy()
        p[:, 0] -= center_x
        p[:, 1] -= min_y
        p[:, 2] -= center_z
        p *= scale
        if swap_xz:
            # Rotate +90 deg around Y: (x, y, z) -> (-z, y, x)
            p = np.stack([-p[:, 2], p[:, 1], p[:, 0]], axis=1)
        if abs(cfg.yaw_offset_deg) > 1e-3:
            nx = p[:, 0] * cy + p[:, 2] * sy
            nz = -p[:, 0] * sy + p[:, 2] * cy
            p[:, 0] = nx
            p[:, 2] = nz
        return p.astype(np.float32)

    def xform_norms(nrms: np.ndarray) -> np.ndarray:
        n = nrms.copy()
        if swap_xz:
            n = np.stack([-n[:, 2], n[:, 1], n[:, 0]], axis=1)
        if abs(cfg.yaw_offset_deg) > 1e-3:
            nx = n[:, 0] * cy + n[:, 2] * sy
            nz = -n[:, 0] * sy + n[:, 2] * cy
            n[:, 0] = nx
            n[:, 2] = nz
        ln = np.linalg.norm(n, axis=1, keepdims=True)
        return (n / np.maximum(ln, 1e-6)).astype(np.float32)

    # Final normalized extents
    norm_mins, norm_maxs = [], []
    norm_meshes = []
    for g, verts, mname, bcf, tex_img in prelim:
        v_norm = xform_pts(verts)
        norm_mins.append(v_norm.min(axis=0))
        norm_maxs.append(v_norm.max(axis=0))

        # Build smooth vertex normals in normalized car space
        tm = trimesh.Trimesh(vertices=v_norm, faces=g.faces, process=False)
        try:
            vn = tm.vertex_normals.astype(np.float32)
        except Exception:
            vn = np.zeros_like(v_norm)
            vn[:, 1] = 1.0

        uv = None
        if hasattr(g.visual, "uv") and g.visual.uv is not None and len(g.visual.uv) == len(verts):
            uv = np.asarray(g.visual.uv, dtype=np.float32)
            # Flip V for OpenGL texture coordinates
            uv = np.stack([uv[:, 0], 1.0 - uv[:, 1]], axis=1)
        else:
            uv = np.zeros((len(verts), 2), dtype=np.float32)

        norm_meshes.append((v_norm, vn, uv, g.faces.astype(np.int32), mname, bcf, tex_img))

    bmin = np.min(norm_mins, axis=0)
    bmax = np.max(norm_maxs, axis=0)
    half_w = float(0.5 * (bmax[0] - bmin[0]))
    half_len = float(0.5 * (bmax[2] - bmin[2]))
    height = float(bmax[1] - bmin[1])

    parts: List[GpuPart] = []
    tex_cache: Dict[int, moderngl.Texture] = {}

    for v_norm, vn, uv, faces, mname, bcf, tex_img in norm_meshes:
        m_center = 0.5 * (v_norm.min(axis=0) + v_norm.max(axis=0))
        has_tex = tex_img is not None
        mat_mode, rgba, metallic, roughness, clearcoat, tint_tex = classify_material(
            mname, bcf, has_tex, cfg, float(m_center[2]), float(m_center[1]), half_len, height
        )

        # Strip texture when paint is overridden to solid clean metallic clearcoat
        use_tex_img = tex_img if (has_tex and not (mat_mode == 1 and cfg.strip_body_texture) and mat_mode not in (2, 3, 4, 6, 8)) else None

        gl_tex = None
        if use_tex_img is not None:
            tid = id(use_tex_img)
            gl_tex = tex_cache.get(tid)
            if gl_tex is None:
                im = use_tex_img.convert("RGBA")
                gl_tex = ctx.texture(im.size, 4, im.tobytes())
                gl_tex.build_mipmaps()
                gl_tex.filter = (moderngl.LINEAR_MIPMAP_LINEAR, moderngl.LINEAR)
                tex_cache[tid] = gl_tex

        # Flatten per-face vertices for clean VBO upload
        f_flat = faces.ravel()
        pos_f = v_norm[f_flat]
        norm_f = vn[f_flat]
        uv_f = uv[f_flat]
        interleaved = np.hstack([pos_f, norm_f, uv_f]).astype(np.float32)

        vbo = ctx.buffer(interleaved.tobytes())
        vao = ctx.vertex_array(prog, [(vbo, "3f 3f 2f", "in_pos", "in_norm", "in_uv")])
        parts.append(GpuPart(
            vao=vao,
            vbo=vbo,
            tex=gl_tex,
            base_color=rgba,
            metallic=metallic,
            roughness=roughness,
            clearcoat=clearcoat,
            mat_mode=mat_mode,
            tint_tex=tint_tex,
            is_transparent=(rgba[3] < 0.99),
        ))

    # Draw opaque parts before transparent ones
    parts.sort(key=lambda p: 1 if p.is_transparent else 0)
    return LoadedVehicle(config=cfg, parts=parts, half_w=half_w, half_len=half_len, height=height)


# ---------------------------------------------------------------------------
# GPU Frame Renderer & Contact Shadow
# ---------------------------------------------------------------------------

class GpuTurntableRenderer:
    def __init__(self, render_size: int = RENDER_SIZE_DEFAULT):
        self.render_size = render_size
        self.ctx = moderngl.create_standalone_context()
        self.ctx.enable(moderngl.DEPTH_TEST | moderngl.BLEND)
        self.ctx.blend_func = (moderngl.SRC_ALPHA, moderngl.ONE_MINUS_SRC_ALPHA)
        self.prog = self.ctx.program(vertex_shader=VERTEX_SHADER, fragment_shader=FRAGMENT_SHADER)

        # 4x MSAA offscreen renderbuffer + resolve framebuffer for razor-sharp edges
        self.msaa_color = self.ctx.renderbuffer((render_size, render_size), 4, samples=4)
        self.msaa_depth = self.ctx.depth_renderbuffer((render_size, render_size), samples=4)
        self.msaa_fbo = self.ctx.framebuffer([self.msaa_color], self.msaa_depth)

        self.res_tex = self.ctx.texture((render_size, render_size), 4)
        self.res_fbo = self.ctx.framebuffer([self.res_tex])

    def render_frame(
        self,
        veh: LoadedVehicle,
        yaw_deg: float,
        elevation_deg: float,
        is_topdown: bool = False,
        out_size: int = SPRITE_SIZE,
    ) -> Image.Image:
        """
        Screen-space sign convention matching MapLibre + VehicleTurntableCatalog:
          - yaw = 0:   car nose (+Z) points UP away from camera; camera sits at -Z looking at rear.
          - yaw = +30: car nose turns RIGHT (CW 30 deg); camera orbits to (-sin, -cos) in GL right-handed space.
          - yaw = +90: car nose points RIGHT; camera sees left flank.
          - yaw = 180: car nose points DOWN toward camera; camera sits at +Z looking at front.
        """
        yaw_rad = math.radians(yaw_deg)
        elev_rad = math.radians(elevation_deg)
        horiz = math.cos(elev_rad)

        # In GL Y-up (+Z = front, +X = left of car when viewed from rear):
        # At yaw=0, cam at (0, sin(e), -cos(e)) looking at (0,0,0), right vector is (-1, 0, 0).
        # Rotating car CW by +yaw on screen == orbiting camera CCW around +Y:
        # cam_x = -sin(yaw)*horiz, cam_z = -cos(yaw)*horiz -> nose (+Z) projects to screen RIGHT!
        cam_dir = np.array([
            -math.sin(yaw_rad) * horiz,
            math.sin(elev_rad),
            -math.cos(yaw_rad) * horiz,
        ], dtype=np.float32)

        if is_topdown:
            dist = 13.6 * veh.config.cam_scale
            fov_deg = 24.5
            shift_y = 0.0
        elif elevation_deg > 54.0:
            dist = 11.2 * veh.config.cam_scale
            fov_deg = 29.5
            # Shift NDC center so ground origin (0,0,0) maps to pixel y = GROUND_CENTER_Y_3D (92/144)
            shift_y = (2.0 * (GROUND_CENTER_Y_3D / float(SPRITE_SIZE)) - 1.0)
        else:
            dist = 10.6 * veh.config.cam_scale
            fov_deg = 30.0
            shift_y = (2.0 * (GROUND_CENTER_Y_3D / float(SPRITE_SIZE)) - 1.0)

        cam_pos = cam_dir * dist
        target = np.array([0.0, 0.0, 0.0], dtype=np.float32)
        if elevation_deg > 85.0:
            world_up = np.array([math.sin(yaw_rad), 0.0, math.cos(yaw_rad)], dtype=np.float32)
        else:
            world_up = np.array([0.0, 1.0, 0.0], dtype=np.float32)

        view = look_at_matrix(cam_pos, target, world_up)
        proj = perspective_matrix(fov_deg, 1.0, 0.5, 60.0, shift_y=shift_y)
        model = np.eye(4, dtype=np.float32)
        mvp = proj @ view @ model

        fwd = target - cam_pos
        fwd /= np.linalg.norm(fwd)
        right = np.cross(fwd, world_up)
        right /= np.linalg.norm(right)
        up = np.cross(right, fwd)
        up /= np.linalg.norm(up)

        self.msaa_fbo.use()
        self.ctx.viewport = (0, 0, self.render_size, self.render_size)
        self.ctx.clear(0.0, 0.0, 0.0, 0.0, depth=1.0)

        self.prog["u_mvp"].write(mvp.T.tobytes())
        self.prog["u_model"].write(model.T.tobytes())
        self.prog["u_cam_pos"].value = tuple(float(x) for x in cam_pos)
        self.prog["u_cam_right"].value = tuple(float(x) for x in right)
        self.prog["u_cam_up"].value = tuple(float(x) for x in up)
        self.prog["u_cam_fwd"].value = tuple(float(x) for x in fwd)
        self.prog["u_car_half_len"].value = veh.half_len
        self.prog["u_car_height"].value = veh.height

        for part in veh.parts:
            self.prog["u_base_color"].value = part.base_color
            self.prog["u_metallic"].value = part.metallic
            self.prog["u_roughness"].value = part.roughness
            self.prog["u_clearcoat"].value = part.clearcoat
            self.prog["u_mat_mode"].value = part.mat_mode
            self.prog["u_tint_tex"].value = part.tint_tex
            if part.tex is not None:
                part.tex.use(location=0)
                self.prog["u_has_tex"].value = 1
                self.prog["u_tex"].value = 0
            else:
                self.prog["u_has_tex"].value = 0
            part.vao.render(moderngl.TRIANGLES)

        self.ctx.copy_framebuffer(self.res_fbo, self.msaa_fbo)
        raw = self.res_tex.read()
        img = Image.frombytes("RGBA", (self.render_size, self.render_size), raw)
        img = img.transpose(Image.Transpose.FLIP_TOP_BOTTOM)
        return img.resize((out_size, out_size), Image.Resampling.LANCZOS)


def render_contact_shadow(veh: LoadedVehicle, size: int = SPRITE_SIZE) -> Image.Image:
    """Soft, grounded elliptical AO contact shadow sized to each GLB's exact footprint."""
    xs = (np.arange(size, dtype=np.float32) + 0.5 - 0.5 * size) / (0.5 * size)
    ys = (np.arange(size, dtype=np.float32) + 0.5 - 0.5 * size) / (0.5 * size)
    xx, yy = np.meshgrid(xs, ys)

    rx_o = float(np.clip(veh.half_w * 0.48, 0.42, 0.52))
    ry_o = float(np.clip(veh.half_len * 0.36, 0.78, 0.88))
    rx_c = rx_o * 0.74
    ry_c = ry_o * 0.80

    r_outer = np.sqrt((xx / rx_o) ** 2 + (yy / ry_o) ** 2)
    r_core = np.sqrt((xx / rx_c) ** 2 + (yy / ry_c) ** 2)

    penumbra = np.exp(-2.5 * (r_outer ** 2)) * 0.44
    core = np.exp(-2.9 * (r_core ** 2)) * 0.66
    tire_ao = np.zeros_like(xx)
    for wx in (-rx_c * 0.72, rx_c * 0.72):
        for wy in (-ry_c * 0.60, ry_c * 0.60):
            d2 = ((xx - wx) / 0.12) ** 2 + ((yy - wy) / 0.16) ** 2
            tire_ao += np.exp(-2.1 * d2) * 0.28

    alpha = np.clip(penumbra + core + tire_ao, 0.0, 0.90)
    edge_fade = np.clip(1.0 - np.maximum(np.abs(xx), np.abs(yy)) ** 6, 0.0, 1.0)
    alpha *= edge_fade

    rgba = np.zeros((size, size, 4), dtype=np.uint8)
    rgba[..., 0] = 4
    rgba[..., 1] = 10
    rgba[..., 2] = 9
    rgba[..., 3] = np.clip(alpha * 255.0 + 0.5, 0, 255).astype(np.uint8)
    return Image.fromarray(rgba, mode="RGBA")


def yaw_file_tag(deg: int) -> str:
    if deg == 0:
        return "0"
    if deg > 0:
        return f"p{deg}"
    return f"m{abs(deg)}"


def build_fleet_preview_sheet(
    preview_path: Path,
    vehicle_keys: List[str],
    frame_lookup: Dict[Tuple[str, int], Image.Image],
    shadow_lookup: Dict[str, Image.Image],
    assets_root: Optional[Path] = None,
) -> None:
    angles = [
        ("0 deg (Rear)", 0),
        ("30 deg (Turn)", 30),
        ("90 deg (Side)", 90),
        ("180 deg (Front)", 180),
    ]
    dark_bg = (26, 38, 34, 255)      # #1A2622
    dark_lane = (38, 54, 48, 255)
    light_bg = (216, 221, 217, 255)  # #D8DDD9
    light_lane = (200, 206, 201, 255)

    cell_w, cell_h = 168, 168
    label_w = 185
    pad = 8
    header_h = 68
    group_gap = 18

    cols = len(angles) * 2
    sheet_w = label_w + cols * cell_w + (cols + 1) * pad + group_gap
    sheet_h = header_h + len(vehicle_keys) * (cell_h + pad) + pad + 12

    sheet = Image.new("RGBA", (sheet_w, sheet_h), (18, 24, 22, 255))
    draw = ImageDraw.Draw(sheet)
    draw.text(
        (pad + 6, 12),
        f"SahlMaps Real 3D .GLB Fleet Preview ({CHASE_ELEVATION_DEG:.0f} deg chase, GPU PBR Clearcoat, {RENDER_SIZE_DEFAULT}px 4x MSAA -> {SPRITE_SIZE}px Lanczos WebP q={DEFAULT_QUALITY})",
        fill=(229, 188, 84, 255),
    )

    dark_x0 = label_w + pad
    light_x0 = label_w + pad + len(angles) * (cell_w + pad) + group_gap
    draw.text((dark_x0, 34), "DARK ROAD (#1A2622)", fill=(160, 232, 205, 255))
    draw.text((light_x0, 34), "LIGHT ROAD (#D8DDD9)", fill=(230, 234, 230, 255))
    for i, (alabel, _) in enumerate(angles):
        draw.text((dark_x0 + i * (cell_w + pad) + 34, 50), alabel, fill=(210, 216, 213, 255))
        draw.text((light_x0 + i * (cell_w + pad) + 34, 50), alabel, fill=(210, 216, 213, 255))

    for r_idx, key in enumerate(vehicle_keys):
        cfg = FLEET_CONFIGS[key]
        y0 = header_h + r_idx * (cell_h + pad)

        draw.rectangle([pad, y0, label_w - 4, y0 + cell_h], fill=(24, 34, 31, 255), outline=(48, 72, 64, 255))
        draw.text((pad + 10, y0 + 50), cfg.display_name, fill=(245, 243, 236, 255))
        draw.text((pad + 10, y0 + 70), f"id: {key}", fill=(168, 190, 182, 255))
        if assets_root is not None and (assets_root / key).exists():
            size_kb = sum(p.stat().st_size for p in (assets_root / key).glob("*.webp")) / 1024.0
            draw.text((pad + 10, y0 + 90), f"56 WebP: {size_kb:.0f} KB", fill=(229, 188, 84, 255))
        else:
            draw.text((pad + 10, y0 + 90), "GLB Preview QA", fill=(229, 188, 84, 255))

        shadow_img = shadow_lookup.get(key)
        for mode_idx, (bg, lane, base_x) in enumerate(
            ((dark_bg, dark_lane, dark_x0), (light_bg, light_lane, light_x0))
        ):
            for c_idx, (_, yaw) in enumerate(angles):
                x0 = base_x + c_idx * (cell_w + pad)
                tile = Image.new("RGBA", (cell_w, cell_h), bg)
                td = ImageDraw.Draw(tile)
                td.rectangle([cell_w // 2 - 46, 0, cell_w // 2 + 46, cell_h], fill=lane)
                td.rectangle([cell_w // 2 - 7, 0, cell_w // 2 + 7, cell_h], fill=(31, 209, 153, 255))

                cx = cell_w // 2
                anchor_y = cell_h // 2 + 14
                if shadow_img is not None:
                    sh_src = shadow_img.resize((144, 144), Image.Resampling.LANCZOS) if shadow_img.width != 144 else shadow_img
                    sh_rot = sh_src.rotate(-yaw, resample=Image.Resampling.BICUBIC, expand=False)
                    cos_tilt = max(0.35, math.cos(math.radians(90.0 - CHASE_ELEVATION_DEG)))
                    sh_h = max(16, int(round(sh_rot.height * cos_tilt)))
                    sh_persp = sh_rot.resize((sh_rot.width, sh_h), Image.Resampling.LANCZOS)
                    tile.alpha_composite(sh_persp, (cx - sh_persp.width // 2, anchor_y - sh_persp.height // 2))

                car_img = frame_lookup.get((key, yaw))
                if car_img is not None:
                    car_y = anchor_y - int(round(GROUND_CENTER_Y_3D * (144.0 / float(SPRITE_SIZE))))
                    thumb = car_img.resize((144, 144), Image.Resampling.LANCZOS) if car_img.width != 144 else car_img
                    tile.alpha_composite(thumb, (cx - thumb.width // 2, car_y))

                td.rectangle([0, 0, cell_w - 1, cell_h - 1], outline=(70, 96, 86, 255) if mode_idx == 0 else (150, 160, 154, 255))
                sheet.alpha_composite(tile, (x0, y0))

    preview_path.parent.mkdir(parents=True, exist_ok=True)
    sheet.save(preview_path, "PNG")


def main() -> None:
    parser = argparse.ArgumentParser(description="Render SahlMaps real 3D .glb vehicle turntables on GPU.")
    parser.add_argument("--models-dir", type=Path, default=Path("tools/vehicle_models"))
    parser.add_argument("--assets-root", type=Path, default=Path("app/src/main/assets/vehicles"))
    parser.add_argument("--preview", type=Path, default=Path("tools/vehicle_preview_sheet.png"))
    parser.add_argument("--vehicles", type=str, default="all")
    parser.add_argument("--render-size", type=int, default=RENDER_SIZE_DEFAULT)
    parser.add_argument("--quality", type=int, default=DEFAULT_QUALITY)
    parser.add_argument("--preview-only", action="store_true")
    args = parser.parse_args()

    if args.vehicles.strip().lower() == "all":
        vehicle_keys = list(FLEET_CONFIGS.keys())
    else:
        vehicle_keys = [k.strip() for k in args.vehicles.split(",") if k.strip()]

    t0 = time.time()
    renderer = GpuTurntableRenderer(render_size=args.render_size)

    frame_lookup: Dict[Tuple[str, int], Image.Image] = {}
    shadow_lookup: Dict[str, Image.Image] = {}

    for key in vehicle_keys:
        cfg = FLEET_CONFIGS[key]
        veh = load_glb_vehicle(renderer.ctx, renderer.prog, args.models_dir, cfg)
        sh = render_contact_shadow(veh, SPRITE_SIZE)
        shadow_lookup[key] = sh

        if args.preview_only:
            for yaw in (0, 30, 90, 180):
                frame_lookup[(key, yaw)] = renderer.render_frame(veh, float(yaw), CHASE_ELEVATION_DEG, is_topdown=False)
            print(f"  Rendered preview {key:14s} ({len(veh.parts)} GPU mesh parts)")
        else:
            out_dir = args.assets_root / key
            out_dir.mkdir(parents=True, exist_ok=True)
            sh.save(out_dir / "shadow.webp", "WEBP", quality=args.quality, method=4)
            for yaw in CHASE_YAW_ANGLES:
                im = renderer.render_frame(veh, float(yaw), CHASE_ELEVATION_DEG, is_topdown=False)
                im.save(out_dir / f"chase_{yaw_file_tag(yaw)}.webp", "WEBP", quality=args.quality, method=4)
                if yaw in (0, 30, 90, 180):
                    frame_lookup[(key, yaw)] = im
            for yaw in BIRDSEYE_YAW_ANGLES:
                im = renderer.render_frame(veh, float(yaw), 66.0, is_topdown=False)
                im.save(out_dir / f"birdseye_{yaw_file_tag(yaw)}.webp", "WEBP", quality=args.quality, method=4)
            td = renderer.render_frame(veh, 0.0, 90.0, is_topdown=True)
            td.save(out_dir / "topdown.webp", "WEBP", quality=min(94, args.quality + 4), method=4)
            total_kb = sum(p.stat().st_size for p in out_dir.glob("*.webp")) / 1024.0
            print(f"  {key:14s}: 56 WebP files, {total_kb:6.1f} KB")

    build_fleet_preview_sheet(
        args.preview,
        vehicle_keys,
        frame_lookup,
        shadow_lookup,
        assets_root=None if args.preview_only else args.assets_root,
    )
    print(f"Done in {time.time() - t0:.2f}s -> {args.preview}")


if __name__ == "__main__":
    main()
