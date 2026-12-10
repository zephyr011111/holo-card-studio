//! Full Pokemon SAR/UR 3D holographic card shader & Rayon parallel renderer.

use std::f32::consts::PI;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicUsize, Ordering};
use std::time::Instant;

use image::imageops::{resize, FilterType};
use image::{ImageReader, RgbaImage};
use rayon::prelude::*;

use crate::geometry::{
    compute_geometry, compute_perspective_homography, invert_mat3, project_point, Geometry, Mat3,
};
use crate::quantize::{
    encode_gif, quantize_median_cut_floyd_steinberg, save_contact_sheet_preview,
};

pub const N_FRAMES: usize = 48;
pub const GIF_DELAY_CS: u16 = 4; // 40ms (~25fps)
const FOCAL_LENGTH: f64 = 1050.0;
const THICKNESS_LAYERS: usize = 8;
const THICKNESS_STEP: f64 = 1.85;

/// Compositing mode for transparent cutouts vs. full-bleed opaque artwork.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum RenderMode {
    Auto = 0,
    Transparent = 1,
    Opaque = 2,
}

impl RenderMode {
    pub fn from_i32(code: i32) -> Self {
        match code {
            1 => Self::Transparent,
            2 => Self::Opaque,
            _ => Self::Auto,
        }
    }

    pub fn as_str(&self) -> &'static str {
        match self {
            Self::Auto => "auto",
            Self::Transparent => "transparent",
            Self::Opaque => "opaque",
        }
    }
}

/// Holographic micro-grating background pattern style.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum HoloPattern {
    Auto = 0,
    RadialSunburst = 1,
    SilkWave = 2,
    Cosmos = 3,
}

impl HoloPattern {
    pub fn from_i32(code: i32) -> Self {
        match code {
            1 => Self::RadialSunburst,
            2 => Self::SilkWave,
            3 => Self::Cosmos,
            _ => Self::Auto,
        }
    }

    pub fn as_str(self) -> &'static str {
        match self {
            Self::Auto => "auto",
            Self::RadialSunburst => "radial_sunburst",
            Self::SilkWave => "silk_wave",
            Self::Cosmos => "cosmos",
        }
    }
}

/// Metallic card edge and foil hot-stamping tone.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum MetalTone {
    Auto = 0,
    GildedGold = 1,
    IceSilver = 2,
    PrismaticVioletGold = 3,
}

impl MetalTone {
    pub fn from_i32(code: i32) -> Self {
        match code {
            1 => Self::GildedGold,
            2 => Self::IceSilver,
            3 => Self::PrismaticVioletGold,
            _ => Self::Auto,
        }
    }

    pub fn as_str(self) -> &'static str {
        match self {
            Self::Auto => "auto",
            Self::GildedGold => "gilded_gold",
            Self::IceSilver => "ice_silver",
            Self::PrismaticVioletGold => "prismatic_violet_gold",
        }
    }
}

/// Signature highlight / flare effect anchored to bright artwork regions.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum HighlightEffect {
    Auto = 0,
    PulseStarburst = 1,
    LightStream = 2,
    PrismFlare = 3,
}

impl HighlightEffect {
    pub fn from_i32(code: i32) -> Self {
        match code {
            1 => Self::PulseStarburst,
            2 => Self::LightStream,
            3 => Self::PrismFlare,
            _ => Self::Auto,
        }
    }

    pub fn as_str(self) -> &'static str {
        match self {
            Self::Auto => "auto",
            Self::PulseStarburst => "pulse_starburst",
            Self::LightStream => "light_stream",
            Self::PrismFlare => "prism_flare",
        }
    }
}

/// Configuration for rendering a single holographic GIF.
#[derive(Debug, Clone)]
pub struct RenderOptions {
    pub input_path: PathBuf,
    pub output_path: PathBuf,
    pub target_width: u32,
    pub mode: RenderMode,
    pub holo_pattern: HoloPattern,
    pub metal_tone: MetalTone,
    pub highlight_effect: HighlightEffect,
    pub preview_path: Option<PathBuf>,
}

/// Summary metrics returned after a successful render.
#[derive(Debug, Clone)]
pub struct RenderSummary {
    pub output_path: PathBuf,
    pub preview_path: Option<PathBuf>,
    pub width: u32,
    pub height: u32,
    pub frames: usize,
    pub file_size_bytes: u64,
    pub detected_mode: RenderMode,
    pub grating_style: &'static str,
    pub metal_tone: &'static str,
    pub highlight_effect: &'static str,
    pub elapsed_secs: f64,
}

/// Lightweight deterministic SplitMix64 / Xorshift64 PRNG.
struct Rng {
    state: u64,
}

impl Rng {
    fn new(seed: u64) -> Self {
        Self {
            state: seed ^ 0x9E37_79B9_7F4A_7C15,
        }
    }

    fn next_u64(&mut self) -> u64 {
        self.state = self.state.wrapping_add(0x9E37_79B9_7F4A_7C15);
        let mut z = self.state;
        z = (z ^ (z >> 30)).wrapping_mul(0xBF58_476D_1CE4_E5B9);
        z = (z ^ (z >> 27)).wrapping_mul(0x94D0_49BB_1331_11EB);
        z ^ (z >> 31)
    }

    fn next_f32(&mut self) -> f32 {
        ((self.next_u64() >> 40) as f32) / ((1u64 << 24) as f32)
    }

    fn range_f32(&mut self, lo: f32, hi: f32) -> f32 {
        lo + (hi - lo) * self.next_f32()
    }

    fn next_gaussian(&mut self, mean: f32, std_dev: f32) -> f32 {
        let u1 = self.next_f32().max(1e-6);
        let u2 = self.next_f32();
        let z0 = (-2.0 * u1.ln()).sqrt() * (2.0 * PI * u2).cos();
        mean + z0 * std_dev
    }
}

#[inline]
fn smoothstep(edge0: f32, edge1: f32, x: f32) -> f32 {
    let t = ((x - edge0) / (edge1 - edge0)).clamp(0.0, 1.0);
    t * t * (3.0 - 2.0 * t)
}

#[inline]
fn hsv_to_rgb(h: f32, s: f32, v: f32) -> [f32; 3] {
    let h6 = h.rem_euclid(1.0) * 6.0;
    let i = (h6.floor() as i32).rem_euclid(6);
    let f = h6 - h6.floor();
    let p = v * (1.0 - s);
    let q = v * (1.0 - s * f);
    let t = v * (1.0 - s * (1.0 - f));
    match i {
        0 => [v, t, p],
        1 => [q, v, p],
        2 => [p, v, t],
        3 => [p, q, v],
        4 => [t, p, v],
        _ => [v, p, q],
    }
}

#[inline]
fn rgb_to_hsv(r: f32, g: f32, b: f32) -> (f32, f32, f32) {
    let max_c = r.max(g).max(b);
    let min_c = r.min(g).min(b);
    let delta = max_c - min_c;
    let h_deg = if delta < 1e-6 {
        0.0
    } else if (max_c - r).abs() < 1e-6 {
        60.0 * (((g - b) / delta).rem_euclid(6.0))
    } else if (max_c - g).abs() < 1e-6 {
        60.0 * ((b - r) / delta + 2.0)
    } else {
        60.0 * ((r - g) / delta + 4.0)
    };
    let s = if max_c > 1e-6 { delta / max_c } else { 0.0 };
    (h_deg, s, max_c)
}

fn gaussian_blur_f32(src: &[f32], w: usize, h: usize, sigma: f32) -> Vec<f32> {
    if sigma <= 0.1 || w == 0 || h == 0 {
        return src.to_vec();
    }
    let radius = (sigma * 3.0).ceil() as isize;
    let mut kernel = Vec::with_capacity((radius * 2 + 1) as usize);
    let inv_2s2 = 1.0 / (2.0 * sigma * sigma);
    let mut sum = 0.0_f32;
    for k in -radius..=radius {
        let val = (-((k * k) as f32) * inv_2s2).exp();
        kernel.push(val);
        sum += val;
    }
    for v in &mut kernel {
        *v /= sum;
    }

    let mut tmp = vec![0.0_f32; w * h];
    let mut dst = vec![0.0_f32; w * h];

    // Horizontal pass
    for y in 0..h {
        let row = y * w;
        for x in 0..w {
            let mut acc = 0.0_f32;
            for (ki, &kw) in kernel.iter().enumerate() {
                let sx = (x as isize + ki as isize - radius).clamp(0, w as isize - 1) as usize;
                acc += src[row + sx] * kw;
            }
            tmp[row + x] = acc;
        }
    }

    // Vertical pass
    for y in 0..h {
        for x in 0..w {
            let mut acc = 0.0_f32;
            for (ki, &kw) in kernel.iter().enumerate() {
                let sy = (y as isize + ki as isize - radius).clamp(0, h as isize - 1) as usize;
                acc += tmp[sy * w + x] * kw;
            }
            dst[y * w + x] = acc;
        }
    }

    dst
}

fn dt_1d(f: &[f32], d: &mut [f32], v: &mut [usize], z: &mut [f32]) {
    let n = f.len();
    let mut k = 0usize;
    v[0] = 0;
    z[0] = f32::NEG_INFINITY;
    z[1] = f32::INFINITY;

    for q in 1..n {
        let q2 = (q * q) as f32;
        let mut s;
        loop {
            let vk = v[k];
            let vk2 = (vk * vk) as f32;
            s = ((f[q] + q2) - (f[vk] + vk2)) / (2.0 * (q as f32 - vk as f32));
            if s > z[k] || k == 0 {
                break;
            }
            k -= 1;
        }
        k += 1;
        v[k] = q;
        z[k] = s;
        z[k + 1] = f32::INFINITY;
    }

    k = 0;
    for (q, dq) in d.iter_mut().enumerate() {
        while z[k + 1] < q as f32 {
            k += 1;
        }
        let diff = q as f32 - v[k] as f32;
        *dq = diff * diff + f[v[k]];
    }
}

/// Exact 2D Euclidean distance transform to the nearest pixel where `outside[i] == true`.
pub fn distance_transform_l2(outside: &[bool], w: usize, h: usize) -> Vec<f32> {
    const INF: f32 = 1e12;
    let mut grid = vec![0.0_f32; w * h];
    for i in 0..outside.len() {
        grid[i] = if outside[i] { 0.0 } else { INF };
    }

    let max_dim = w.max(h);
    let mut col_f = vec![0.0_f32; h];
    let mut col_d = vec![0.0_f32; h];
    let mut row_d = vec![0.0_f32; w];
    let mut v = vec![0usize; max_dim + 1];
    let mut z = vec![0.0_f32; max_dim + 2];

    for x in 0..w {
        for y in 0..h {
            col_f[y] = grid[y * w + x];
        }
        dt_1d(&col_f, &mut col_d, &mut v[..=h], &mut z[..=h + 1]);
        for y in 0..h {
            grid[y * w + x] = col_d[y];
        }
    }

    for y in 0..h {
        let row_slice = &grid[y * w..(y + 1) * w];
        dt_1d(row_slice, &mut row_d, &mut v[..=w], &mut z[..=w + 1]);
        for x in 0..w {
            grid[y * w + x] = row_d[x].sqrt();
        }
    }

    grid
}

fn sobel_gradients(src: &[f32], w: usize, h: usize) -> (Vec<f32>, Vec<f32>) {
    let mut gx = vec![0.0_f32; w * h];
    let mut gy = vec![0.0_f32; w * h];

    let sample = |x: isize, y: isize| -> f32 {
        let cx = x.clamp(0, w as isize - 1) as usize;
        let cy = y.clamp(0, h as isize - 1) as usize;
        src[cy * w + cx]
    };

    for y in 0..h {
        let yi = y as isize;
        for x in 0..w {
            let xi = x as isize;
            let tl = sample(xi - 1, yi - 1);
            let tc = sample(xi, yi - 1);
            let tr = sample(xi + 1, yi - 1);
            let ml = sample(xi - 1, yi);
            let mr = sample(xi + 1, yi);
            let bl = sample(xi - 1, yi + 1);
            let bc = sample(xi, yi + 1);
            let br = sample(xi + 1, yi + 1);

            let dx = (tr + 2.0 * mr + br) - (tl + 2.0 * ml + bl);
            let dy = (bl + 2.0 * bc + br) - (tl + 2.0 * tc + tr);
            let mag = (dx * dx + dy * dy).sqrt();
            let strength = (mag * 2.1).tanh();
            let inv = strength / (mag + 1e-4);
            gx[y * w + x] = dx * inv;
            gy[y * w + x] = dy * inv;
        }
    }
    (gx, gy)
}

fn warp_bounds(h_fwd: &Mat3, tex_w: usize, tex_h: usize, out_w: usize, out_h: usize) -> (usize, usize, usize, usize) {
    let corners = [
        project_point(h_fwd, 0.0, 0.0),
        project_point(h_fwd, tex_w as f64, 0.0),
        project_point(h_fwd, tex_w as f64, tex_h as f64),
        project_point(h_fwd, 0.0, tex_h as f64),
    ];
    let mut min_x = out_w as f32;
    let mut max_x = 0.0_f32;
    let mut min_y = out_h as f32;
    let mut max_y = 0.0_f32;
    for (cx, cy) in corners {
        min_x = min_x.min(cx);
        max_x = max_x.max(cx);
        min_y = min_y.min(cy);
        max_y = max_y.max(cy);
    }
    let x0 = ((min_x.floor() as isize) - 2).clamp(0, out_w as isize) as usize;
    let x1 = ((max_x.ceil() as isize) + 2).clamp(0, out_w as isize) as usize;
    let y0 = ((min_y.floor() as isize) - 2).clamp(0, out_h as isize) as usize;
    let y1 = ((max_y.ceil() as isize) + 2).clamp(0, out_h as isize) as usize;
    (x0, x1, y0, y1)
}

fn warp_perspective_scalar(
    src: &[f32],
    tex_w: usize,
    tex_h: usize,
    h_fwd: &Mat3,
    out_w: usize,
    out_h: usize,
) -> Vec<f32> {
    let mut dst = vec![0.0_f32; out_w * out_h];
    let h_inv = invert_mat3(h_fwd);
    let (x0, x1, y0, y1) = warp_bounds(h_fwd, tex_w, tex_h, out_w, out_h);

    for y in y0..y1 {
        let yf = y as f64;
        for x in x0..x1 {
            let xf = x as f64;
            let w = h_inv[2][0] * xf + h_inv[2][1] * yf + h_inv[2][2];
            if w.abs() < 1e-9 {
                continue;
            }
            let sx = ((h_inv[0][0] * xf + h_inv[0][1] * yf + h_inv[0][2]) / w) as f32;
            let sy = ((h_inv[1][0] * xf + h_inv[1][1] * yf + h_inv[1][2]) / w) as f32;
            if sx < -0.5 || sy < -0.5 || sx > tex_w as f32 - 0.5 || sy > tex_h as f32 - 0.5 {
                continue;
            }
            let ix0 = sx.floor() as isize;
            let iy0 = sy.floor() as isize;
            let fx = sx - ix0 as f32;
            let fy = sy - iy0 as f32;

            let sample_zero = |ix: isize, iy: isize| -> f32 {
                if ix < 0 || iy < 0 || ix >= tex_w as isize || iy >= tex_h as isize {
                    0.0
                } else {
                    src[iy as usize * tex_w + ix as usize]
                }
            };

            let v00 = sample_zero(ix0, iy0);
            let v10 = sample_zero(ix0 + 1, iy0);
            let v01 = sample_zero(ix0, iy0 + 1);
            let v11 = sample_zero(ix0 + 1, iy0 + 1);
            let top = v00 + (v10 - v00) * fx;
            let bot = v01 + (v11 - v01) * fx;
            dst[y * out_w + x] = top + (bot - top) * fy;
        }
    }
    dst
}

#[allow(clippy::too_many_arguments)]
fn warp_and_composite_premul(
    canvas: &mut [[f32; 3]],
    src_rgb: &[[f32; 3]],
    src_alpha: &[f32],
    tex_w: usize,
    tex_h: usize,
    h_fwd: &Mat3,
    out_w: usize,
    out_h: usize,
    premultiplied: bool,
) {
    let h_inv = invert_mat3(h_fwd);
    let (x0, x1, y0, y1) = warp_bounds(h_fwd, tex_w, tex_h, out_w, out_h);

    for y in y0..y1 {
        let yf = y as f64;
        for x in x0..x1 {
            let xf = x as f64;
            let w = h_inv[2][0] * xf + h_inv[2][1] * yf + h_inv[2][2];
            if w.abs() < 1e-9 {
                continue;
            }
            let sx = ((h_inv[0][0] * xf + h_inv[0][1] * yf + h_inv[0][2]) / w) as f32;
            let sy = ((h_inv[1][0] * xf + h_inv[1][1] * yf + h_inv[1][2]) / w) as f32;
            if sx < -0.5 || sy < -0.5 || sx > tex_w as f32 - 0.5 || sy > tex_h as f32 - 0.5 {
                continue;
            }
            let ix0 = sx.floor() as isize;
            let iy0 = sy.floor() as isize;
            let fx = sx - ix0 as f32;
            let fy = sy - iy0 as f32;

            let mut acc_r = 0.0_f32;
            let mut acc_g = 0.0_f32;
            let mut acc_b = 0.0_f32;
            let mut acc_a = 0.0_f32;

            let weights = [
                (ix0, iy0, (1.0 - fx) * (1.0 - fy)),
                (ix0 + 1, iy0, fx * (1.0 - fy)),
                (ix0, iy0 + 1, (1.0 - fx) * fy),
                (ix0 + 1, iy0 + 1, fx * fy),
            ];
            for (ix, iy, wt) in weights {
                if ix >= 0 && iy >= 0 && ix < tex_w as isize && iy < tex_h as isize {
                    let idx = iy as usize * tex_w + ix as usize;
                    let a = src_alpha[idx];
                    let c = src_rgb[idx];
                    let mult = if premultiplied { wt * a } else { wt };
                    acc_r += c[0] * mult;
                    acc_g += c[1] * mult;
                    acc_b += c[2] * mult;
                    acc_a += a * wt;
                }
            }

            if acc_a > 1e-5 {
                let dst_idx = y * out_w + x;
                let inv_a = 1.0 - acc_a;
                let dst = &mut canvas[dst_idx];
                if premultiplied {
                    dst[0] = acc_r + dst[0] * inv_a;
                    dst[1] = acc_g + dst[1] * inv_a;
                    dst[2] = acc_b + dst[2] * inv_a;
                } else {
                    dst[0] = acc_r * acc_a + dst[0] * inv_a;
                    dst[1] = acc_g * acc_a + dst[1] * inv_a;
                    dst[2] = acc_b * acc_a + dst[2] * inv_a;
                }
            }
        }
    }
}

#[derive(Clone, Copy)]
struct MetalProfile {
    inner_border_tint: [f32; 3],
    bezel_base: [f32; 3],
    edge_metal: [f32; 3],
    edge_metal_alt: [f32; 3],
    foil_primary: [f32; 3],
    foil_secondary: [f32; 3],
    bevel_spec_tint: [f32; 3],
    bevel_holo_mix: f32,
    star_halo_tint: [f32; 3],
    iridescent_foil: bool,
}

fn build_metal_profile(tone: MetalTone, secondary_gold: [f32; 3]) -> MetalProfile {
    match tone {
        MetalTone::GildedGold => MetalProfile {
            inner_border_tint: [0.98, 0.84, 0.42],
            bezel_base: [0.46, 0.36, 0.21],
            edge_metal: [0.88, 0.71, 0.34],
            edge_metal_alt: [0.96, 0.80, 0.44],
            foil_primary: [0.98, 0.84, 0.44],
            foil_secondary: [0.98, 0.84, 0.44],
            bevel_spec_tint: [0.76, 0.64, 0.38],
            bevel_holo_mix: 0.26,
            star_halo_tint: [1.0, 0.88, 0.52],
            iridescent_foil: false,
        },
        MetalTone::IceSilver => MetalProfile {
            inner_border_tint: [0.82, 0.91, 1.0],
            bezel_base: [0.34, 0.40, 0.48],
            edge_metal: [0.74, 0.84, 0.95],
            edge_metal_alt: [0.88, 0.94, 1.0],
            foil_primary: [0.86, 0.93, 1.0],
            foil_secondary: [0.86, 0.93, 1.0],
            bevel_spec_tint: [0.78, 0.87, 0.98],
            bevel_holo_mix: 0.22,
            star_halo_tint: [0.78, 0.92, 1.0],
            iridescent_foil: false,
        },
        MetalTone::PrismaticVioletGold => MetalProfile {
            inner_border_tint: [0.86, 0.66, 0.98],
            bezel_base: [0.36, 0.26, 0.42],
            edge_metal: [0.72, 0.48, 0.94],
            edge_metal_alt: [0.96, 0.80, 0.44],
            foil_primary: [0.80, 0.52, 0.98],
            foil_secondary: [0.98, 0.82, 0.46],
            bevel_spec_tint: [0.82, 0.66, 0.92],
            bevel_holo_mix: 0.45,
            star_halo_tint: [0.88, 0.68, 1.0],
            iridescent_foil: true,
        },
        MetalTone::Auto => {
            let adaptive_edge = [
                0.74 * 0.6 + secondary_gold[0] * 0.4,
                0.58 * 0.6 + secondary_gold[1] * 0.4,
                0.36 * 0.6 + secondary_gold[2] * 0.4,
            ];
            let adaptive_foil = [
                secondary_gold[0] * 0.65 + 0.35,
                secondary_gold[1] * 0.65 + 0.329,
                secondary_gold[2] * 0.65 + 0.273,
            ];
            MetalProfile {
                inner_border_tint: [
                    secondary_gold[0] * 0.75 + 0.25,
                    secondary_gold[1] * 0.75 + 0.22,
                    secondary_gold[2] * 0.75 + 0.16,
                ],
                bezel_base: [
                    0.38 * 0.6 + secondary_gold[0] * 0.4,
                    0.31 * 0.6 + secondary_gold[1] * 0.4,
                    0.23 * 0.6 + secondary_gold[2] * 0.4,
                ],
                edge_metal: adaptive_edge,
                edge_metal_alt: adaptive_edge,
                foil_primary: adaptive_foil,
                foil_secondary: adaptive_foil,
                bevel_spec_tint: [0.62, 0.5766, 0.4712],
                bevel_holo_mix: 0.38,
                star_halo_tint: [
                    secondary_gold[0] * 0.7 + 0.3,
                    secondary_gold[1] * 0.7 + 0.25,
                    secondary_gold[2] * 0.7 + 0.2,
                ],
                iridescent_foil: false,
            }
        }
    }
}

struct PaletteInfo {
    dom_hue: f32,
    primary_accent: [f32; 3],
    secondary_gold: [f32; 3],
    holo_pattern: HoloPattern,
    metal_tone: MetalTone,
    metal_profile: MetalProfile,
    studio_center: [f32; 3],
    studio_edge: [f32; 3],
    sub_center: [f32; 3],
    sub_edge: [f32; 3],
    sat_map: Vec<f32>,
}

struct CardMasks {
    base_card: Vec<[f32; 3]>,
    luma: Vec<f32>,
    bg_dark_mask: Vec<f32>,
    foil_gold_mask: Vec<f32>,
    subject_mask: Vec<f32>,
    bevel_mask: Vec<f32>,
    bevel_rim: Vec<f32>,
}

struct GratingGeo {
    u: Vec<f32>,
    v: Vec<f32>,
    grating_pos: Vec<f32>,
    grating_neg: Vec<f32>,
    theme_pattern: Vec<f32>,
    cosmos_intensity: Vec<f32>,
    cosmos_phase: Vec<f32>,
    emboss_gx: Vec<f32>,
    emboss_gy: Vec<f32>,
    emboss_mag: Vec<f32>,
}

#[derive(Clone, Copy)]
struct StarAnchor {
    x: f32,
    y: f32,
    d_diag: f32,
    scale: f32,
    phase: f32,
    strength: f32,
    is_primary: bool,
}

#[derive(Clone, Copy)]
struct ParticleSpec {
    x0: f32,
    y0: f32,
    dx: f32,
    dy: f32,
    phase: f32,
    cycles: f32,
    radius: f32,
    alpha: f32,
    hue_shift: f32,
    parallax: f32,
}

fn prepare_artwork(
    img: &RgbaImage,
    target_w: usize,
    target_h: usize,
) -> (Vec<[f32; 3]>, Vec<f32>) {
    let sw = img.width();
    let sh = img.height();
    let mut premul_img = RgbaImage::new(sw, sh);

    for (x, y, px) in img.enumerate_pixels() {
        let [r, g, b, a] = px.0;
        let max_rgb = r.max(g).max(b);
        let alpha_clean = if a < 14 && max_rgb < 92 { 0u8 } else { a };
        let af = alpha_clean as f32 / 255.0;
        let pr = (r as f32 * af).round().clamp(0.0, 255.0) as u8;
        let pg = (g as f32 * af).round().clamp(0.0, 255.0) as u8;
        let pb = (b as f32 * af).round().clamp(0.0, 255.0) as u8;
        premul_img.put_pixel(x, y, image::Rgba([pr, pg, pb, alpha_clean]));
    }

    let resized = resize(&premul_img, target_w as u32, target_h as u32, FilterType::Triangle);
    let n = target_w * target_h;
    let mut rgb_out = vec![[0.0_f32; 3]; n];
    let mut alpha_out = vec![0.0_f32; n];

    for (i, px) in resized.pixels().enumerate() {
        let a = (px.0[3] as f32 / 255.0).clamp(0.0, 1.0);
        alpha_out[i] = a;
        if a > 1e-4 {
            rgb_out[i] = [
                (px.0[0] as f32 / 255.0 / a).clamp(0.0, 1.0),
                (px.0[1] as f32 / 255.0 / a).clamp(0.0, 1.0),
                (px.0[2] as f32 / 255.0 / a).clamp(0.0, 1.0),
            ];
        }
    }

    (rgb_out, alpha_out)
}

fn extract_palette(
    rgb: &[[f32; 3]],
    alpha: &[f32],
    req_pattern: HoloPattern,
    req_metal: MetalTone,
) -> PaletteInfo {
    let mut sat_map = vec![0.0_f32; rgb.len()];
    let mut sin_sum = 0.0_f64;
    let mut cos_sum = 0.0_f64;
    let mut sat_sum = 0.0_f64;
    let mut valid_count = 0usize;
    let mut luma_sum = 0.0_f64;
    let mut luma_count = 0usize;

    for (i, (&c, &a)) in rgb.iter().zip(alpha.iter()).enumerate() {
        let (h_deg, s, v) = rgb_to_hsv(c[0], c[1], c[2]);
        sat_map[i] = s;
        if a > 0.35 {
            let l = 0.2126 * c[0] + 0.7152 * c[1] + 0.0722 * c[2];
            luma_sum += l as f64;
            luma_count += 1;
        }
        if a > 0.55 && s > 0.25 && v > 0.25 {
            let wt = (s * v) as f64;
            let rad = (h_deg as f64).to_radians();
            sin_sum += rad.sin() * wt;
            cos_sum += rad.cos() * wt;
            sat_sum += s as f64;
            valid_count += 1;
        }
    }

    let (dom_hue, mean_sat) = if valid_count > 0 {
        let deg = sin_sum.atan2(cos_sum).to_degrees().rem_euclid(360.0) as f32;
        (deg / 360.0, (sat_sum / valid_count as f64) as f32)
    } else {
        (0.08, 0.7)
    };
    let mean_luma = if luma_count > 0 {
        (luma_sum / luma_count as f64) as f32
    } else {
        0.5
    };

    let primary_accent = hsv_to_rgb(dom_hue, 0.90, 0.98);
    let secondary_gold = hsv_to_rgb((dom_hue + 0.045).rem_euclid(1.0), 0.72, 1.0);
    let is_warm = (dom_hue < 0.16 || dom_hue > 0.86) && mean_sat > 0.35;
    let holo_pattern = match req_pattern {
        HoloPattern::Auto => {
            if is_warm {
                HoloPattern::RadialSunburst
            } else if mean_luma < 0.34 || (0.68..=0.86).contains(&dom_hue) {
                HoloPattern::Cosmos
            } else {
                HoloPattern::SilkWave
            }
        }
        explicit => explicit,
    };
    let metal_tone = match req_metal {
        MetalTone::Auto => {
            if is_warm {
                MetalTone::GildedGold
            } else if (0.48..=0.66).contains(&dom_hue) || mean_sat < 0.22 {
                MetalTone::IceSilver
            } else if dom_hue > 0.66 && dom_hue <= 0.86 {
                MetalTone::PrismaticVioletGold
            } else {
                MetalTone::Auto
            }
        }
        explicit => explicit,
    };
    let metal_profile = build_metal_profile(metal_tone, secondary_gold);

    let studio_center = [
        0.04 + primary_accent[0] * 0.095,
        0.03 + primary_accent[1] * 0.095,
        0.05 + primary_accent[2] * 0.095,
    ];
    let studio_edge = [
        0.015 + primary_accent[0] * 0.018,
        0.014 + primary_accent[1] * 0.018,
        0.025 + primary_accent[2] * 0.018,
    ];
    let sub_center = [
        0.055 + primary_accent[0] * 0.125,
        0.038 + primary_accent[1] * 0.125,
        0.068 + primary_accent[2] * 0.125,
    ];
    let sub_edge = [
        0.020 + primary_accent[0] * 0.025,
        0.018 + primary_accent[1] * 0.025,
        0.036 + primary_accent[2] * 0.025,
    ];

    PaletteInfo {
        dom_hue,
        primary_accent,
        secondary_gold,
        holo_pattern,
        metal_tone,
        metal_profile,
        studio_center,
        studio_edge,
        sub_center,
        sub_edge,
        sat_map,
    }
}

fn compute_rounded_rect_sdf(w: usize, h: usize, radius: f32) -> (Vec<f32>, Vec<f32>, Vec<f32>, Vec<f32>) {
    let n = w * h;
    let mut sdf = vec![0.0_f32; n];
    let mut card_alpha = vec![0.0_f32; n];
    let half_x = w as f32 * 0.5 - 1.5;
    let half_y = h as f32 * 0.5 - 1.5;

    for y in 0..h {
        let py = y as f32 + 0.5 - h as f32 * 0.5;
        let qy = py.abs() - (half_y - radius);
        for x in 0..w {
            let px = x as f32 + 0.5 - w as f32 * 0.5;
            let qx = px.abs() - (half_x - radius);
            let out_d = (qx.max(0.0).powi(2) + qy.max(0.0).powi(2)).sqrt();
            let in_d = qx.max(qy).min(0.0);
            let d = out_d + in_d - radius;
            let idx = y * w + x;
            sdf[idx] = d;
            card_alpha[idx] = (0.5 - d / 1.5).clamp(0.0, 1.0);
        }
    }

    let mut bx = vec![0.0_f32; n];
    let mut by = vec![0.0_f32; n];
    for y in 0..h {
        let ym = y.saturating_sub(1);
        let yp = (y + 1).min(h - 1);
        for x in 0..w {
            let xm = x.saturating_sub(1);
            let xp = (x + 1).min(w - 1);
            let gx = (sdf[y * w + xp] - sdf[y * w + xm]) / ((xp - xm).max(1) as f32);
            let gy = (sdf[yp * w + x] - sdf[ym * w + x]) / ((yp - ym).max(1) as f32);
            let gnorm = (gx * gx + gy * gy).sqrt() + 1e-6;
            let idx = y * w + x;
            bx[idx] = gx / gnorm;
            by[idx] = gy / gnorm;
        }
    }

    (sdf, card_alpha, bx, by)
}

fn build_card_substrate_and_masks(
    src_rgb: &[[f32; 3]],
    alpha_clean: &[f32],
    sdf: &[f32],
    card_alpha: &[f32],
    palette: &PaletteInfo,
    w: usize,
    h: usize,
    mode: RenderMode,
) -> CardMasks {
    let n = w * h;
    let mut base_card = vec![[0.0_f32; 3]; n];
    let mut inner_border_mask = vec![0.0_f32; n];
    let mut bevel_mask = vec![0.0_f32; n];
    let mut bevel_rim = vec![0.0_f32; n];

    let gold_tint = palette.metal_profile.inner_border_tint;
    let bezel_base = palette.metal_profile.bezel_base;

    for y in 0..h {
        let v = (y as f32 + 0.5) / h as f32;
        for x in 0..w {
            let idx = y * w + x;
            let u = (x as f32 + 0.5) / w as f32;
            let d_sdf = sdf[idx];
            let ca = card_alpha[idx];
            let a = alpha_clean[idx];

            let rad = (((u - 0.5) * 1.15).powi(2) + ((v - 0.48) * 1.15).powi(2)).sqrt();
            let radial_t = smoothstep(0.05, 0.85, rad);
            let mut bg = [
                palette.sub_center[0] * (1.0 - radial_t) + palette.sub_edge[0] * radial_t,
                palette.sub_center[1] * (1.0 - radial_t) + palette.sub_edge[1] * radial_t,
                palette.sub_center[2] * (1.0 - radial_t) + palette.sub_edge[2] * radial_t,
            ];

            let outer_line = (-((d_sdf + 14.5) / 1.15).powi(2)).exp();
            let inner_line = (-((d_sdf + 20.0) / 0.85).powi(2)).exp() * 0.72;
            let edge_prox = (u - 0.5).abs().max((v - 0.5).abs());
            let corner_accent = (-((d_sdf + 26.0) / 1.2).powi(2)).exp() * smoothstep(0.45, 0.72, edge_prox);
            let raw_border = (outer_line + inner_line + corner_accent * 0.65).clamp(0.0, 1.0);

            let bev = smoothstep(-7.8, -4.8, d_sdf) * ca;
            bevel_mask[idx] = bev;
            bevel_rim[idx] = (-((d_sdf + 1.4) / 1.35).powi(2)).exp() * ca;

            let src = src_rgb[idx];
            let mut c = if mode == RenderMode::Transparent {
                let diag_foil = 0.5 + 0.5 * ((x as f32 + y as f32) * 0.14).sin() * ((x as f32 - y as f32) * 0.09).cos();
                let foil_add = 0.015 * diag_foil * (1.0 - radial_t);
                bg[0] += palette.primary_accent[0] * foil_add;
                bg[1] += palette.primary_accent[1] * foil_add;
                bg[2] += palette.primary_accent[2] * foil_add;

                let ib = raw_border * (1.0 - a) * ca;
                inner_border_mask[idx] = ib;
                bg[0] += gold_tint[0] * (0.28 * ib);
                bg[1] += gold_tint[1] * (0.28 * ib);
                bg[2] += gold_tint[2] * (0.28 * ib);

                let mut comp = [
                    src[0] * a + bg[0] * (1.0 - a),
                    src[1] * a + bg[1] * (1.0 - a),
                    src[2] * a + bg[2] * (1.0 - a),
                ];
                let bb = bev * (0.62 - 0.35 * a);
                comp[0] = comp[0] * (1.0 - bb) + bezel_base[0] * bb;
                comp[1] = comp[1] * (1.0 - bb) + bezel_base[1] * bb;
                comp[2] = comp[2] * (1.0 - bb) + bezel_base[2] * bb;
                comp
            } else {
                let ib = raw_border * ca;
                inner_border_mask[idx] = ib;
                let mut comp = [
                    (src[0] * a + bg[0] * (1.0 - a) + gold_tint[0] * (0.22 * ib)).clamp(0.0, 1.0),
                    (src[1] * a + bg[1] * (1.0 - a) + gold_tint[1] * (0.22 * ib)).clamp(0.0, 1.0),
                    (src[2] * a + bg[2] * (1.0 - a) + gold_tint[2] * (0.22 * ib)).clamp(0.0, 1.0),
                ];
                let bb = bev * 0.55;
                comp[0] = comp[0] * (1.0 - bb) + bezel_base[0] * bb;
                comp[1] = comp[1] * (1.0 - bb) + bezel_base[1] * bb;
                comp[2] = comp[2] * (1.0 - bb) + bezel_base[2] * bb;
                comp
            };
            c[0] = c[0].clamp(0.0, 1.0);
            c[1] = c[1].clamp(0.0, 1.0);
            c[2] = c[2].clamp(0.0, 1.0);
            base_card[idx] = c;
        }
    }

    let mut luma = vec![0.0_f32; n];
    for i in 0..n {
        let c = base_card[i];
        luma[i] = 0.2126 * c[0] + 0.7152 * c[1] + 0.0722 * c[2];
    }

    let (subject_mask, bg_dark_mask, foil_gold_mask) = if mode == RenderMode::Transparent {
        let mut bg = vec![0.0_f32; n];
        let mut foil = vec![0.0_f32; n];
        for i in 0..n {
            let a = alpha_clean[i];
            let l = luma[i];
            let s = palette.sat_map[i];
            bg[i] = ((1.0 - a) * card_alpha[i] + a * smoothstep(0.28, 0.06, l) * 0.22).clamp(0.0, 1.0);
            let bright_char = a * smoothstep(0.56, 0.88, l) * (0.35 + 0.65 * s);
            foil[i] = (bevel_mask[i] + inner_border_mask[i] * 0.92 + bright_char * 0.85).clamp(0.0, 1.0);
        }
        (alpha_clean.to_vec(), bg, foil)
    } else {
        let mut subj_raw = vec![0.0_f32; n];
        for i in 0..n {
            let l = luma[i];
            let s = palette.sat_map[i];
            subj_raw[i] = (smoothstep(0.20, 0.45, l) * (0.35 + 0.65 * smoothstep(0.15, 0.50, s))
                + smoothstep(0.55, 0.80, l))
            .clamp(0.0, 1.0);
        }
        let mut subj = gaussian_blur_f32(&subj_raw, w, h, 2.0);
        let mut bg = vec![0.0_f32; n];
        let mut foil = vec![0.0_f32; n];
        for i in 0..n {
            subj[i] = subj[i].clamp(0.0, 1.0) * card_alpha[i];
            let l = luma[i];
            let s = palette.sat_map[i];
            bg[i] = ((1.0 - subj[i]) * smoothstep(0.42, 0.10, l)).clamp(0.0, 1.0) * card_alpha[i];
            foil[i] = (bevel_mask[i]
                + inner_border_mask[i] * 0.92
                + smoothstep(0.60, 0.90, l) * (0.35 + 0.65 * s) * 0.85)
                .clamp(0.0, 1.0);
        }
        (subj, bg, foil)
    };

    CardMasks {
        base_card,
        luma,
        bg_dark_mask,
        foil_gold_mask,
        subject_mask,
        bevel_mask,
        bevel_rim,
    }
}

fn build_micro_grating_and_emboss(
    luma: &[f32],
    alpha_clean: &[f32],
    subject_mask: &[f32],
    card_alpha: &[f32],
    w: usize,
    h: usize,
    holo_pattern: HoloPattern,
    mode: RenderMode,
) -> GratingGeo {
    let n = w * h;
    let mut u = vec![0.0_f32; n];
    let mut v = vec![0.0_f32; n];
    let mut grating_pos = vec![0.0_f32; n];
    let mut grating_neg = vec![0.0_f32; n];

    for y in 0..h {
        let vf = (y as f32 + 0.5) / h as f32;
        for x in 0..w {
            let idx = y * w + x;
            u[idx] = (x as f32 + 0.5) / w as f32;
            v[idx] = vf;
            grating_pos[idx] = 0.5 + 0.5 * ((x as f32 + y as f32) * 1.25).sin();
            grating_neg[idx] = 0.5 + 0.5 * ((x as f32 - y as f32) * 1.05).sin();
        }
    }

    let (cx, cy) = if mode == RenderMode::Transparent {
        (0.51_f32, 0.47_f32)
    } else {
        let mut w_sum = 0.0_f64;
        let mut cx_sum = 0.0_f64;
        let mut cy_sum = 0.0_f64;
        for i in 0..n {
            if luma[i] > 0.6 {
                let l = luma[i] as f64;
                w_sum += l;
                cx_sum += u[i] as f64 * l;
                cy_sum += v[i] as f64 * l;
            }
        }
        if w_sum > 0.0 {
            (
                (cx_sum / w_sum).clamp(0.30, 0.70) as f32,
                (cy_sum / w_sum).clamp(0.35, 0.75) as f32,
            )
        } else {
            (0.50, 0.55)
        }
    };

    let mut outside = vec![false; n];
    for i in 0..n {
        outside[i] = if mode == RenderMode::Transparent {
            alpha_clean[i] < 0.45
        } else {
            subject_mask[i] < 0.40
        };
    }
    let dist_px = distance_transform_l2(&outside, w, h);

    let mut theme_pattern = vec![0.0_f32; n];
    for i in 0..n {
        let dx = u[i] - cx;
        let dy = v[i] - cy;
        let theta = dy.atan2(dx);
        let r_dist = (dx * dx + dy * dy).sqrt();
        let contour_wave = (0.5 + 0.5 * (dist_px[i] * 0.55).sin()) * (-dist_px[i] / 135.0).exp();

        theme_pattern[i] = match holo_pattern {
            HoloPattern::RadialSunburst | HoloPattern::Auto => {
                let sunrays = 0.5 + 0.5 * (theta * 64.0).cos();
                let sunrays_fine = 0.5 + 0.5 * (theta * 128.0 + r_dist * 18.0).cos();
                let radial_mask = smoothstep(0.05, 0.28, r_dist) * (1.0 - 0.35 * smoothstep(0.45, 0.85, r_dist));
                (0.55 * sunrays * radial_mask + 0.25 * sunrays_fine * radial_mask + 0.35 * contour_wave).clamp(0.0, 1.0)
            }
            HoloPattern::SilkWave => {
                let silk_primary = 0.5 + 0.5 * (u[i] * 42.0 + (v[i] * 14.0).sin() * 2.5).sin();
                let silk_ripple = 0.5 + 0.5 * (v[i] * 28.0 + (u[i] * 18.0).cos() * 2.0).cos();
                (0.50 * silk_primary + 0.25 * silk_ripple + 0.32 * contour_wave).clamp(0.0, 1.0)
            }
            HoloPattern::Cosmos => {
                let nebula_swirl = 0.5 + 0.5 * (r_dist * 14.0 + (theta * 3.0).sin() * 1.4).sin();
                (0.32 * nebula_swirl + 0.42 * contour_wave).clamp(0.0, 1.0)
            }
        };
    }

    let (orb_count, cross_count, ring_boost) = match holo_pattern {
        HoloPattern::Cosmos => (112usize, 72usize, 0.72_f32),
        HoloPattern::SilkWave => (56usize, 36usize, 0.42_f32),
        HoloPattern::RadialSunburst | HoloPattern::Auto => (62usize, 42usize, 0.45_f32),
    };

    let mut rng = Rng::new(1337);
    let mut cosmos_intensity = vec![0.0_f32; n];
    let mut cosmos_phase = vec![0.0_f32; n];

    for _ in 0..orb_count {
        let ox = rng.range_f32(0.05, 0.95) * w as f32;
        let oy = rng.range_f32(0.05, 0.95) * h as f32;
        let rad = rng.range_f32(5.5, 22.0);
        let ph = rng.range_f32(0.0, 2.0 * PI);
        let strength = rng.range_f32(0.48, 1.0);

        let x0 = ((ox - rad * 1.4).floor() as isize).max(0) as usize;
        let x1 = ((ox + rad * 1.4).floor() as isize + 1).min(w as isize) as usize;
        let y0 = ((oy - rad * 1.4).floor() as isize).max(0) as usize;
        let y1 = ((oy + rad * 1.4).floor() as isize + 1).min(h as isize) as usize;

        for y in y0..y1 {
            let ly = y as f32 - oy;
            for x in x0..x1 {
                let lx = x as f32 - ox;
                let d = (lx * lx + ly * ly).sqrt() / rad;
                let orb = (1.0 - d).clamp(0.0, 1.0);
                let ring = (-((d - 0.72) / 0.16).powi(2)).exp() * ring_boost;
                let val = (orb.powf(1.6) * 0.75 + ring) * strength;
                let idx = y * w + x;
                if val > cosmos_intensity[idx] {
                    cosmos_intensity[idx] = val;
                    cosmos_phase[idx] = ph;
                }
            }
        }
    }

    let margin_x = (w / 6).max(6).min(18) as f32;
    let margin_y = (h / 6).max(6).min(18) as f32;
    for _ in 0..cross_count {
        let sx = rng.range_f32(margin_x, w as f32 - margin_x) as isize;
        let sy = rng.range_f32(margin_y, h as f32 - margin_y) as isize;
        let arm = 3 + ((rng.next_u64() % 3) as isize); // 3..=5
        let ph = rng.range_f32(0.0, 2.0 * PI);
        for k in -arm..=arm {
            let w_arm = (1.0 - (k.abs() as f32) / (arm as f32 + 1.0)) * 0.9;
            let hx = sx + k;
            if hx >= 0 && hx < w as isize && sy >= 0 && sy < h as isize {
                let idx = sy as usize * w + hx as usize;
                if w_arm > cosmos_intensity[idx] {
                    cosmos_intensity[idx] = w_arm;
                }
                cosmos_phase[idx] = ph;
            }
            let vy = sy + k;
            if vy >= 0 && vy < h as isize && sx >= 0 && sx < w as isize {
                let idx = vy as usize * w + sx as usize;
                if w_arm > cosmos_intensity[idx] {
                    cosmos_intensity[idx] = w_arm;
                }
                cosmos_phase[idx] = ph;
            }
        }
    }

    for i in 0..n {
        cosmos_intensity[i] *= card_alpha[i];
    }

    let luma_smooth = gaussian_blur_f32(luma, w, h, 0.75);
    let (emboss_gx, emboss_gy) = sobel_gradients(&luma_smooth, w, h);
    let emboss_mag: Vec<f32> = emboss_gx
        .iter()
        .zip(emboss_gy.iter())
        .map(|(&gx, &gy)| (gx * gx + gy * gy).sqrt().clamp(0.0, 1.0))
        .collect();

    GratingGeo {
        u,
        v,
        grating_pos,
        grating_neg,
        theme_pattern,
        cosmos_intensity,
        cosmos_phase,
        emboss_gx,
        emboss_gy,
        emboss_mag,
    }
}

fn detect_starburst_anchors(
    luma: &[f32],
    subject_mask: &[f32],
    bevel_mask: &[f32],
    sdf: &[f32],
    w: usize,
    h: usize,
    min_dist_px: f32,
) -> Vec<StarAnchor> {
    let n = w * h;
    let mut score = vec![0.0_f32; n];
    for i in 0..n {
        score[i] = if sdf[i] < -3.0 {
            luma[i] * subject_mask[i] * 1.15 + bevel_mask[i] * 0.35
        } else {
            0.0
        };
    }
    let score_blur = gaussian_blur_f32(&score, w, h, 2.2);
    let mut order: Vec<usize> = (0..n).collect();
    order.sort_unstable_by(|&a, &b| score_blur[b].total_cmp(&score_blur[a]));

    let mut anchors = Vec::new();
    let mut rng = Rng::new(77);
    let min_dist_sq = min_dist_px * min_dist_px;

    for idx in order {
        if anchors.len() >= 8 {
            break;
        }
        if score_blur[idx] < 0.25 {
            break;
        }
        let py = (idx / w) as f32;
        let px = (idx % w) as f32;
        if anchors
            .iter()
            .all(|a: &StarAnchor| (px - a.x).powi(2) + (py - a.y).powi(2) >= min_dist_sq)
        {
            let u = (px + 0.5) / w as f32;
            let v = (py + 0.5) / h as f32;
            anchors.push(StarAnchor {
                x: px,
                y: py,
                d_diag: 0.78 * (u - 0.5) + 0.62 * (v - 0.5),
                scale: rng.range_f32(0.85, 1.22),
                phase: rng.range_f32(0.0, 2.0 * PI),
                strength: score_blur[idx],
                is_primary: anchors.len() < 3,
            });
        }
    }
    anchors
}

fn resolve_highlight_effect(
    req: HighlightEffect,
    anchors: &[StarAnchor],
    luma: &[f32],
    subject_mask: &[f32],
) -> HighlightEffect {
    if req != HighlightEffect::Auto {
        return req;
    }
    let peak_anchor = anchors.first().map(|a| a.strength).unwrap_or(0.0);
    if peak_anchor >= 0.72 {
        return HighlightEffect::PulseStarburst;
    }
    let total = luma.len().max(1);
    let bright_subj = luma
        .iter()
        .zip(subject_mask.iter())
        .filter(|(&l, &s)| l > 0.62 && s > 0.45)
        .count();
    let bright_frac = bright_subj as f32 / total as f32;
    if bright_frac >= 0.14 {
        HighlightEffect::LightStream
    } else {
        HighlightEffect::PrismFlare
    }
}

fn build_brushed_metal_edge_texture(
    sdf: &[f32],
    card_alpha: &[f32],
    palette: &PaletteInfo,
    w: usize,
    h: usize,
) -> (Vec<[f32; 3]>, Vec<[f32; 3]>) {
    let mut rng = Rng::new(2026);
    let noise_x: Vec<f32> = (0..h).map(|_| rng.next_gaussian(0.0, 1.0)).collect();
    let noise_y: Vec<f32> = (0..w).map(|_| rng.next_gaussian(0.0, 1.0)).collect();

    let metal_a = palette.metal_profile.edge_metal;
    let metal_b = palette.metal_profile.edge_metal_alt;
    let dark_core = [0.16_f32, 0.14, 0.18];

    let mut tex_a = vec![[0.0_f32; 3]; w * h];
    let mut tex_b = vec![[0.0_f32; 3]; w * h];
    for y in 0..h {
        for x in 0..w {
            let idx = y * w + x;
            let fine = rng.next_gaussian(0.0, 0.04);
            let brushed = (0.55
                + 0.14 * (y as f32 * 0.85 + noise_x[y] * 2.0).sin()
                + 0.12 * (x as f32 * 0.75 + noise_y[x] * 2.0).cos()
                + fine)
                .clamp(0.25, 0.95);
            let rim = smoothstep(-22.0, -3.0, sdf[idx]) * card_alpha[idx];
            tex_a[idx] = [
                (dark_core[0] * (1.0 - rim) + metal_a[0] * brushed * rim).clamp(0.0, 1.0),
                (dark_core[1] * (1.0 - rim) + metal_a[1] * brushed * rim).clamp(0.0, 1.0),
                (dark_core[2] * (1.0 - rim) + metal_a[2] * brushed * rim).clamp(0.0, 1.0),
            ];
            tex_b[idx] = [
                (dark_core[0] * (1.0 - rim) + metal_b[0] * brushed * rim).clamp(0.0, 1.0),
                (dark_core[1] * (1.0 - rim) + metal_b[1] * brushed * rim).clamp(0.0, 1.0),
                (dark_core[2] * (1.0 - rim) + metal_b[2] * brushed * rim).clamp(0.0, 1.0),
            ];
        }
    }
    (tex_a, tex_b)
}

fn build_studio_background(out_w: usize, out_h: usize, palette: &PaletteInfo) -> Vec<[f32; 3]> {
    let mut bg = vec![[0.0_f32; 3]; out_w * out_h];
    for y in 0..out_h {
        let ny = (y as f32 - out_h as f32 * 0.45) / (out_h as f32 * 0.58);
        let floor_y = smoothstep(out_h as f32 * 0.74, out_h as f32 * 0.96, y as f32)
            * (1.0 - smoothstep(out_h as f32 * 0.96, out_h as f32 * 1.05, y as f32));
        for x in 0..out_w {
            let nx = (x as f32 - out_w as f32 * 0.5) / (out_w as f32 * 0.58);
            let r = (nx * nx + ny * ny).sqrt();
            let t = smoothstep(0.05, 1.05, r);
            let floor_glow = 0.025 * floor_y * (1.0 - smoothstep(0.1, 0.9, nx.abs()));
            bg[y * out_w + x] = [
                (palette.studio_center[0] * (1.0 - t) + palette.studio_edge[0] * t + palette.primary_accent[0] * floor_glow).clamp(0.0, 1.0),
                (palette.studio_center[1] * (1.0 - t) + palette.studio_edge[1] * t + palette.primary_accent[1] * floor_glow).clamp(0.0, 1.0),
                (palette.studio_center[2] * (1.0 - t) + palette.studio_edge[2] * t + palette.primary_accent[2] * floor_glow).clamp(0.0, 1.0),
            ];
        }
    }
    bg
}

fn generate_particle_specs(out_w: usize, out_h: usize) -> (Vec<ParticleSpec>, Vec<ParticleSpec>) {
    let mut rng = Rng::new(9001);
    let mut back = Vec::with_capacity(28);
    let mut front = Vec::with_capacity(18);

    for i in 0..46 {
        let is_front = i >= 28;
        let cycles = if rng.next_u64() % 3 == 2 { 2.0 } else { 1.0 };
        let spec = ParticleSpec {
            x0: rng.range_f32(0.06, 0.94) * out_w as f32,
            y0: rng.range_f32(0.10, 0.90) * out_h as f32,
            dx: rng.range_f32(-22.0, 22.0),
            dy: rng.range_f32(-46.0, -18.0),
            phase: rng.next_f32(),
            cycles,
            radius: if is_front {
                rng.range_f32(1.3, 3.0)
            } else {
                rng.range_f32(2.2, 5.4)
            },
            alpha: if is_front {
                rng.range_f32(0.45, 0.85)
            } else {
                rng.range_f32(0.22, 0.50)
            },
            hue_shift: rng.range_f32(-0.04, 0.08),
            parallax: if is_front { 24.0 } else { -18.0 },
        };
        if is_front {
            front.push(spec);
        } else {
            back.push(spec);
        }
    }
    (back, front)
}

#[allow(clippy::too_many_arguments)]
fn draw_particles(
    canvas: &mut [[f32; 3]],
    out_w: usize,
    out_h: usize,
    particles: &[ParticleSpec],
    frame_idx: usize,
    ry: f32,
    rx: f32,
    palette: &PaletteInfo,
    soft_bokeh: bool,
) {
    let prog = frame_idx as f32 / N_FRAMES as f32;
    let ry_s = ry.sin();
    let rx_s = rx.sin();

    for p in particles {
        let u = (p.phase + p.cycles * prog).rem_euclid(1.0);
        let fade = (PI * u).sin().powf(1.35);
        if fade < 0.02 {
            continue;
        }
        let px = p.x0 + p.dx * u + p.parallax * ry_s;
        let py = p.y0 + p.dy * u + p.parallax * 0.65 * rx_s;
        let rad = p.radius * (0.8 + 0.25 * (PI * u).sin());
        let margin = (rad * 3.0) as isize + 3;

        let x0 = ((px as isize) - margin).max(0) as usize;
        let x1 = ((px as isize) + margin + 1).min(out_w as isize) as usize;
        let y0 = ((py as isize) - margin).max(0) as usize;
        let y1 = ((py as isize) + margin + 1).min(out_h as isize) as usize;
        if x1 <= x0 || y1 <= y0 {
            continue;
        }

        let mut col = hsv_to_rgb(
            (palette.dom_hue + p.hue_shift).rem_euclid(1.0),
            if soft_bokeh { 0.75 } else { 0.55 },
            1.0,
        );
        if !soft_bokeh {
            col = [col[0] * 0.65 + 0.35, col[1] * 0.65 + 0.35, col[2] * 0.65 + 0.35];
        }

        for y in y0..y1 {
            let dy = y as f32 - py;
            for x in x0..x1 {
                let dx = x as f32 - px;
                let d2 = dx * dx + dy * dy;
                let glow = if soft_bokeh {
                    (-d2 / (rad * 0.95).powi(2)).exp() * 0.72
                        + (-d2 / (rad * 2.1).powi(2)).exp() * 0.28
                } else {
                    (-d2 / (rad * 0.62).powi(2)).exp() * 0.90
                        + (-d2 / (rad * 1.5).powi(2)).exp() * 0.35
                };
                let wt = glow * fade * p.alpha;
                let c = &mut canvas[y * out_w + x];
                c[0] = (c[0] + col[0] * wt).min(1.0);
                c[1] = (c[1] + col[1] * wt).min(1.0);
                c[2] = (c[2] + col[2] * wt).min(1.0);
            }
        }
    }
}

#[allow(clippy::too_many_arguments)]
fn draw_starbursts(
    canvas: &mut [[f32; 3]],
    out_w: usize,
    out_h: usize,
    anchors: &[StarAnchor],
    h_front: &Mat3,
    frame_idx: usize,
    palette: &PaletteInfo,
    highlight_effect: HighlightEffect,
) {
    let t = 2.0 * PI * frame_idx as f32 / N_FRAMES as f32;
    let sweep_pos = 1.35 * (t - 0.35).sin();
    let halo_col = palette.metal_profile.star_halo_tint;

    let (base_gain, pulse_ring_strength, streak_gain) = match highlight_effect {
        HighlightEffect::PulseStarburst => (1.18_f32, 0.65_f32, 0.0_f32),
        HighlightEffect::LightStream => (0.55_f32, 0.0_f32, 0.85_f32),
        HighlightEffect::PrismFlare | HighlightEffect::Auto => (0.95_f32, 0.42_f32, 0.35_f32),
    };

    for a in anchors {
        let (sx, sy) = project_point(h_front, a.x as f64, a.y as f64);
        let sweep_trig = (-((a.d_diag - sweep_pos) / 0.15).powi(2)).exp();
        let twinkle = 0.5 + 0.5 * (t * 2.0 + a.phase).sin();
        let primary_boost = if highlight_effect == HighlightEffect::PulseStarburst && a.is_primary {
            1.35
        } else {
            1.0
        };
        let intensity = (0.18 * twinkle + 1.10 * sweep_trig) * base_gain * primary_boost;
        if intensity < 0.12 {
            continue;
        }

        let arm = 30.0 * a.scale * (0.45 + 0.72 * intensity.min(1.2));
        let pulse_phase = ((t / (2.0 * PI)) + a.phase / (2.0 * PI)).rem_euclid(1.0);
        let pulse_r = (0.24 + 0.58 * pulse_phase) * arm;
        let pulse_env = pulse_ring_strength * (PI * pulse_phase).sin().powf(1.2)
            * if a.is_primary { 1.2 } else { 0.75 };

        let m = (arm as isize + 8).max((arm * streak_gain) as isize + 6);
        let x0 = ((sx as isize) - m).max(0) as usize;
        let x1 = ((sx as isize) + m + 1).min(out_w as isize) as usize;
        let y0 = ((sy as isize) - m).max(0) as usize;
        let y1 = ((sy as isize) + m + 1).min(out_h as isize) as usize;
        if x1 <= x0 || y1 <= y0 {
            continue;
        }

        let core_r2 = (1.8 + 1.5 * intensity).powi(2);
        let halo_r2 = (arm * 0.28).powi(2);
        let arm_long = (arm * 0.52).powi(2);
        let arm_short = (arm * 0.18).powi(2);
        let streak_len2 = (arm * 0.95).powi(2);

        for y in y0..y1 {
            let dy = y as f32 - sy;
            for x in x0..x1 {
                let dx = x as f32 - sx;
                let r2 = dx * dx + dy * dy;

                let beam_h = (-(dy * dy) / (0.95 * 0.95)).exp() * (-(dx * dx) / arm_long).exp();
                let beam_v = (-(dx * dx) / (0.95 * 0.95)).exp() * (-(dy * dy) / arm_long).exp();
                let u45 = (dx + dy) * 0.7071;
                let v45 = (dx - dy) * 0.7071;
                let mini_a = (-(u45 * u45) / (0.75 * 0.75)).exp() * (-(v45 * v45) / arm_short).exp() * 0.35;
                let mini_b = (-(v45 * v45) / (0.75 * 0.75)).exp() * (-(u45 * u45) / arm_short).exp() * 0.35;

                let pulse_ring = if pulse_env > 1e-3 {
                    let dist_r = r2.sqrt() - pulse_r;
                    (-(dist_r * dist_r) / (2.4 * 2.4)).exp() * pulse_env
                } else {
                    0.0
                };

                let streak = if streak_gain > 1e-3 && a.is_primary {
                    let s_along = 0.78 * dx + 0.62 * dy;
                    let s_perp = -0.62 * dx + 0.78 * dy;
                    (-(s_perp * s_perp) / (1.8 * 1.8)).exp()
                        * (-(s_along * s_along) / streak_len2).exp()
                        * streak_gain
                } else {
                    0.0
                };

                let core = (-r2 / core_r2).exp() * 1.1;
                let halo = (-r2 / halo_r2).exp() * 0.32;
                let star_mask = (beam_h + beam_v + mini_a + mini_b + core + streak).clamp(0.0, 1.6);

                let sm = star_mask * intensity;
                let hm = (halo + pulse_ring) * intensity;
                let c = &mut canvas[y * out_w + x];
                c[0] = (c[0] + sm + halo_col[0] * hm).min(1.0);
                c[1] = (c[1] + 0.99 * sm + halo_col[1] * hm).min(1.0);
                c[2] = (c[2] + 0.95 * sm + halo_col[2] * hm).min(1.0);
            }
        }
    }
}

#[allow(clippy::too_many_arguments)]
fn shade_card_frame(
    frame_idx: usize,
    masks: &CardMasks,
    geo: &GratingGeo,
    bx: &[f32],
    by: &[f32],
    palette: &PaletteInfo,
    ry: f32,
    rx: f32,
    bg_holo_factor: f32,
    cosmos_factor: f32,
    highlight_effect: HighlightEffect,
) -> Vec<[f32; 3]> {
    let t = 2.0 * PI * frame_idx as f32 / N_FRAMES as f32;
    let n = masks.base_card.len();

    let lx0 = ry.sin() * 1.45 + 0.38 * t.cos();
    let ly0 = -rx.sin() * 1.45 - 0.48;
    let lz0 = 0.88_f32;
    let lnorm = (lx0 * lx0 + ly0 * ly0 + lz0 * lz0).sqrt();
    let (lx, ly, lz) = (lx0 / lnorm, ly0 / lnorm, lz0 / lnorm);

    let hx0 = lx;
    let hy0 = ly;
    let hz0 = lz + 1.0;
    let hnorm = (hx0 * hx0 + hy0 * hy0 + hz0 * hz0).sqrt();
    let (hx, hy, hz) = (hx0 / hnorm, hy0 / hnorm, hz0 / hnorm);

    let tilt_x = ry.sin();
    let tilt_y = rx.sin();
    let rx_cos = rx.cos();
    let angle_gain = 0.62 + 0.38 * (t + 0.35).sin().abs();

    let spot_cx = 0.50 + 0.38 * (t + 0.25).sin();
    let spot_cy = 0.48 - 0.30 * (t + 0.25).cos();
    let inv_spot = 1.0 / (2.0 * 0.24 * 0.24);
    let sweep_pos = 1.35 * (t - 0.35).sin();

    let mp = palette.metal_profile;
    let stream_gain = match highlight_effect {
        HighlightEffect::LightStream => 1.0_f32,
        HighlightEffect::PrismFlare => 0.70_f32,
        _ => 0.0_f32,
    };

    let mut out = vec![[0.0_f32; 3]; n];
    for i in 0..n {
        let u = geo.u[i];
        let v = geo.v[i];
        let tp = geo.theme_pattern[i];
        let gp = geo.grating_pos[i];
        let gn = geo.grating_neg[i];

        let hue1 = (0.62 * u + 0.38 * v + 1.15 * tilt_x + 0.65 * tilt_y + 0.14 * tp).rem_euclid(1.0);
        let hue2 = (-0.42 * u + 0.76 * v - 0.95 * tilt_x + 0.85 * rx_cos + 0.11 * gp).rem_euclid(1.0);
        let grating_mod = 0.68 + 0.32 * (0.6 * gp + 0.4 * gn);

        let h1_raw = hsv_to_rgb(hue1, 0.86, 1.0);
        let holo1 = [h1_raw[0] * grating_mod, h1_raw[1] * grating_mod, h1_raw[2] * grating_mod];
        let h2_raw = hsv_to_rgb(hue2, 0.80, 1.0);
        let tp_mod = 0.65 + 0.35 * tp;
        let holo2 = [h2_raw[0] * tp_mod, h2_raw[1] * tp_mod, h2_raw[2] * tp_mod];
        let holo_mix = [
            (0.58 * holo1[0] + 0.42 * holo2[0]) * angle_gain,
            (0.58 * holo1[1] + 0.42 * holo2[1]) * angle_gain,
            (0.58 * holo1[2] + 0.42 * holo2[2]) * angle_gain,
        ];

        let ci = geo.cosmos_intensity[i];
        let cosmos_glow = if ci > 1e-4 {
            let cp = geo.cosmos_phase[i];
            let orb_flare = 0.35 + 0.65 * (0.5 + 0.5 * (t * 2.0 + cp + 3.0 * tilt_x).sin());
            let orb_hue = (hue1 + 0.28 + 0.18 * (cp + t).cos()).rem_euclid(1.0);
            let orb_rgb = hsv_to_rgb(orb_hue, 0.72, 1.0);
            let gain = ci * orb_flare * 0.92;
            [orb_rgb[0] * gain, orb_rgb[1] * gain, orb_rgb[2] * gain]
        } else {
            [0.0, 0.0, 0.0]
        };

        let spot_r2 = (u - spot_cx).powi(2) + (v - spot_cy).powi(2);
        let spotlight = (-spot_r2 * inv_spot).exp();

        let diag_d = 0.78 * (u - 0.5) + 0.62 * (v - 0.5);
        let sweep_broad = (-((diag_d - sweep_pos) / 0.165).powi(2)).exp();
        let sweep_sharp = (-((diag_d - (sweep_pos - 0.042)) / 0.030).powi(2)).exp();
        let sweep_sub = (-((diag_d - (sweep_pos + 0.065)) / 0.022).powi(2)).exp() * 0.55;

        let bg_dark = masks.bg_dark_mask[i];
        let subject = masks.subject_mask[i];
        let foil_gold = masks.foil_gold_mask[i];

        let bg_holo_strength = bg_dark * (0.28 + 0.44 * spotlight + 0.38 * tp) * bg_holo_factor;
        let subj_glaze = subject * (0.06 + 0.11 * spotlight + 0.08 * sweep_broad);
        let holo_tot = bg_holo_strength + subj_glaze;
        let cos_w = cosmos_factor * bg_dark + 0.20 * subject;

        let base = masks.base_card[i];
        let mut r = base[0] + holo_mix[0] * holo_tot + cosmos_glow[0] * cos_w;
        let mut g = base[1] + holo_mix[1] * holo_tot + cosmos_glow[1] * cos_w;
        let mut b = base[2] + holo_mix[2] * holo_tot + cosmos_glow[2] * cos_w;

        // Signature Highlight Stream (dual-ribbon wavy light + Sobel contour shimmer)
        if stream_gain > 1e-4 {
            let wave_offset = 0.08 * (v * 9.0 - t * 2.0).sin() + 0.05 * (u * 7.0 + t).cos();
            let ribbon_d = diag_d + wave_offset;
            let stream_1 = (-((ribbon_d - sweep_pos) / 0.048).powi(2)).exp();
            let stream_2 = (-((ribbon_d + 0.14 - sweep_pos * 0.85) / 0.035).powi(2)).exp() * 0.72;
            let contour_stream = geo.emboss_mag[i] * (0.35 + 0.65 * sweep_broad) * (0.25 + 0.75 * subject);
            let stream_w = ((stream_1 + stream_2) * (0.38 + 0.52 * subject) + contour_stream * 0.42) * stream_gain;
            let stream_hue = (hue1 + 0.12 + 0.22 * sweep_broad).rem_euclid(1.0);
            let stream_col = hsv_to_rgb(stream_hue, 0.55, 1.0);
            r += (stream_col[0] * 0.72 + 0.28) * stream_w * 0.55;
            g += (stream_col[1] * 0.72 + 0.28) * stream_w * 0.55;
            b += (stream_col[2] * 0.72 + 0.28) * stream_w * 0.55;
        }

        // SAR Line-Art Micro-Emboss
        let emboss_dot = geo.emboss_gx[i] * lx + geo.emboss_gy[i] * ly;
        let emboss_hi = emboss_dot.clamp(0.0, 1.0);
        let emboss_lo = (-emboss_dot).clamp(0.0, 1.0);
        let emb_w = emboss_hi * (0.14 + 0.18 * spotlight) * (0.35 + 0.65 * subject);
        let lo_mul = 1.0 - 0.10 * emboss_lo * subject;
        r = (r + (0.70 + 0.30 * holo1[0]) * emb_w) * lo_mul;
        g = (g + (0.637 + 0.30 * holo1[1]) * emb_w) * lo_mul;
        b = (b + (0.504 + 0.30 * holo1[2]) * emb_w) * lo_mul;

        // Metallic Foil Zone
        if foil_gold > 1e-4 {
            let aniso = 0.55 + 0.45 * ((u * 3.5 + v * 2.2) * PI + tilt_x * 4.5 + tilt_y * 3.0).sin();
            let fg = foil_gold * (0.16 * aniso + 0.48 * sweep_broad + 0.32 * spotlight);
            let foil_col = if mp.iridescent_foil {
                let shift = 0.5 + 0.5 * ((u * 2.4 - v * 1.8 + tilt_x * 1.6) * PI).sin();
                [
                    mp.foil_primary[0] * (1.0 - shift) + mp.foil_secondary[0] * shift,
                    mp.foil_primary[1] * (1.0 - shift) + mp.foil_secondary[1] * shift,
                    mp.foil_primary[2] * (1.0 - shift) + mp.foil_secondary[2] * shift,
                ]
            } else {
                mp.foil_primary
            };
            r += foil_col[0] * fg;
            g += foil_col[1] * fg;
            b += foil_col[2] * fg;
        }

        // Chamfered Outer Metallic Bevel Dynamic 3D Reflection
        let bm = masks.bevel_mask[i];
        let br = masks.bevel_rim[i];
        if bm > 1e-4 || br > 1e-4 {
            let nbx = 0.78 * bx[i];
            let nby = 0.78 * by[i];
            let nbz = 0.62_f32;
            let ndotl = (nbx * lx + nby * ly + nbz * lz).clamp(0.0, 1.0);
            let ndoth = (nbx * hx + nby * hy + nbz * hz).clamp(0.0, 1.0);
            let bevel_spec = ndoth.powi(14) * 1.15 + ndotl * ndotl * 0.38;
            let bw = bm * bevel_spec * 0.85 + br * (0.28 + 0.45 * ndoth);
            let hm = mp.bevel_holo_mix;
            let bm_base = 1.0 - hm;
            r += (mp.bevel_spec_tint[0] * bm_base + holo1[0] * hm) * bw;
            g += (mp.bevel_spec_tint[1] * bm_base + holo1[1] * hm) * bw;
            b += (mp.bevel_spec_tint[2] * bm_base + holo1[2] * hm) * bw;
        }

        // Full-card Screen-Blended Specular Glass Sweep + Spotlight
        let glass_int = (sweep_broad * 0.18 + sweep_sharp * 0.48 + sweep_sub * 0.30).clamp(0.0, 0.75);
        let gc0 = 0.75 + 0.25 * holo2[0];
        let gc1 = 0.735 + 0.25 * holo2[1];
        let gc2 = 0.705 + 0.25 * holo2[2];
        let sp = spotlight * 0.045;

        r = (1.0 - (1.0 - r.clamp(0.0, 1.0)) * (1.0 - gc0 * glass_int) + sp).clamp(0.0, 1.0);
        g = (1.0 - (1.0 - g.clamp(0.0, 1.0)) * (1.0 - gc1 * glass_int) + sp).clamp(0.0, 1.0);
        b = (1.0 - (1.0 - b.clamp(0.0, 1.0)) * (1.0 - gc2 * glass_int) + sp).clamp(0.0, 1.0);
        out[i] = [r, g, b];
    }

    out
}

/// Renders a single image into a 48-frame 3D holographic card GIF.
pub fn render_holo_gif<F>(config: &RenderOptions, on_progress: F) -> Result<RenderSummary, String>
where
    F: Fn(usize, usize) + Send + Sync,
{
    let start_time = Instant::now();
    let decoded = ImageReader::open(&config.input_path)
        .map_err(|e| format!("无法打开图片 {}: {e}", config.input_path.display()))?
        .with_guessed_format()
        .map_err(|e| format!("无法识别图片格式 {}: {e}", config.input_path.display()))?
        .decode()
        .map_err(|e| format!("解码图片失败 {}: {e}", config.input_path.display()))?
        .to_rgba8();

    let (img_w, img_h) = decoded.dimensions();
    let total_src = (img_w as usize) * (img_h as usize);
    let trans_count = decoded.pixels().filter(|p| p.0[3] < 128).count();
    let has_trans = (trans_count as f64 / total_src.max(1) as f64) > 0.05;

    let detected_mode = match config.mode {
        RenderMode::Auto => {
            if has_trans {
                RenderMode::Transparent
            } else {
                RenderMode::Opaque
            }
        }
        explicit => explicit,
    };
    let (bg_holo_factor, cosmos_factor) = match detected_mode {
        RenderMode::Transparent => (0.68_f32, 0.85_f32),
        _ => (0.40_f32, 0.50_f32),
    };

    let geom: Geometry = compute_geometry(img_w, img_h);
    let (src_rgb, alpha_clean) = prepare_artwork(&decoded, geom.tex_w, geom.tex_h);
    let palette = extract_palette(&src_rgb, &alpha_clean, config.holo_pattern, config.metal_tone);
    let (bg_holo_factor, cosmos_factor) = match palette.holo_pattern {
        HoloPattern::Cosmos => (bg_holo_factor * 0.90, cosmos_factor * 1.45),
        HoloPattern::RadialSunburst | HoloPattern::SilkWave => {
            (bg_holo_factor * 1.08, cosmos_factor * 0.95)
        }
        HoloPattern::Auto => (bg_holo_factor, cosmos_factor),
    };
    let (sdf, card_alpha, bx, by) =
        compute_rounded_rect_sdf(geom.tex_w, geom.tex_h, geom.corner_radius);
    let masks = build_card_substrate_and_masks(
        &src_rgb,
        &alpha_clean,
        &sdf,
        &card_alpha,
        &palette,
        geom.tex_w,
        geom.tex_h,
        detected_mode,
    );
    let geo = build_micro_grating_and_emboss(
        &masks.luma,
        &alpha_clean,
        &masks.subject_mask,
        &card_alpha,
        geom.tex_w,
        geom.tex_h,
        palette.holo_pattern,
        detected_mode,
    );
    let anchors = detect_starburst_anchors(
        &masks.luma,
        &masks.subject_mask,
        &masks.bevel_mask,
        &sdf,
        geom.tex_w,
        geom.tex_h,
        geom.starburst_min_dist,
    );
    let resolved_highlight = resolve_highlight_effect(
        config.highlight_effect,
        &anchors,
        &masks.luma,
        &masks.subject_mask,
    );
    let (edge_metal_tex_a, edge_metal_tex_b) = build_brushed_metal_edge_texture(
        &sdf,
        &card_alpha,
        &palette,
        geom.tex_w,
        geom.tex_h,
    );
    let studio_bg = build_studio_background(geom.out_w, geom.out_h, &palette);
    let (back_particles, front_particles) = generate_particle_specs(geom.out_w, geom.out_h);

    let mut dither_rng = Rng::new(42);
    let micro_dither: Vec<f32> = (0..geom.out_w * geom.out_h)
        .map(|_| dither_rng.range_f32(-0.7 / 255.0, 0.7 / 255.0))
        .collect();

    let final_w = config.target_width.max(64);
    let final_h = (((geom.out_h as f64) * (final_w as f64) / (geom.out_w as f64)).round() as u32).max(64);
    let done_counter = AtomicUsize::new(0);
    on_progress(0, N_FRAMES);

    let quantized_frames: Vec<(Vec<u8>, Vec<u8>)> = (0..N_FRAMES)
        .into_par_iter()
        .map(|frame_idx| {
            let t = 2.0 * PI * frame_idx as f32 / N_FRAMES as f32;
            let ry = (17.5_f32).to_radians() * t.sin();
            let rx = (10.5_f32).to_radians() * t.cos();
            let rz = (2.2_f32).to_radians() * (2.0 * t + 0.4).sin();
            let float_y = -6.5 * (t + 0.5).sin();

            let center_x = geom.out_w as f32 * 0.5;
            let center_y = geom.center_y0 + float_y;

            let mut canvas = studio_bg.clone();

            // 1) Linked breathing ambient halo
            let breath = 0.86 + 0.14 * (t * 2.0).cos();
            let halo_cx = center_x - 16.0 * t.sin();
            let halo_cy = center_y + 8.0 * t.cos();
            let halo2_cx = center_x + 18.0 * t.sin();
            for y in 0..geom.out_h {
                let dy1 = (y as f32 - halo_cy) / geom.halo1_ry;
                let dy2 = (y as f32 - center_y) / geom.halo2_ry;
                for x in 0..geom.out_w {
                    let dx1 = (x as f32 - halo_cx) / geom.halo1_rx;
                    let dx2 = (x as f32 - halo2_cx) / geom.halo2_rx;
                    let h1 = (-(dx1 * dx1 + dy1 * dy1)).exp() * (0.30 * breath);
                    let h2 = (-(dx2 * dx2 + dy2 * dy2)).exp() * (0.11 * breath);
                    let c = &mut canvas[y * geom.out_w + x];
                    c[0] = (c[0] + palette.primary_accent[0] * h1 + palette.secondary_gold[0] * h2).min(1.0);
                    c[1] = (c[1] + palette.primary_accent[1] * h1 + palette.secondary_gold[1] * h2).min(1.0);
                    c[2] = (c[2] + palette.primary_accent[2] * h1 + palette.secondary_gold[2] * h2).min(1.0);
                }
            }

            // 2) Background spatial particles
            draw_particles(
                &mut canvas,
                geom.out_w,
                geom.out_h,
                &back_particles,
                frame_idx,
                ry,
                rx,
                &palette,
                true,
            );

            // 3) Inverse-displaced floating drop shadow
            let h_front = compute_perspective_homography(
                geom.tex_w,
                geom.tex_h,
                geom.card_w,
                geom.card_h,
                center_x,
                center_y,
                ry as f64,
                rx as f64,
                rz as f64,
                0.0,
                FOCAL_LENGTH,
            );
            let mut h_shadow = h_front;
            h_shadow[0][2] += (-24.0 * ry.sin()) as f64;
            h_shadow[1][2] += (15.0 * rx.sin() + 20.0) as f64;
            let warped_sil = warp_perspective_scalar(
                &card_alpha,
                geom.tex_w,
                geom.tex_h,
                &h_shadow,
                geom.out_w,
                geom.out_h,
            );
            let sil_blur = gaussian_blur_f32(&warped_sil, geom.out_w, geom.out_h, 18.0);
            for (c, &sb) in canvas.iter_mut().zip(sil_blur.iter()) {
                let mul = 1.0 - sb * 0.42;
                c[0] *= mul;
                c[1] *= mul;
                c[2] *= mul;
            }

            let lift_norm = -float_y / 6.5;
            let sh_cx = center_x - 32.0 * ry.sin();
            let sh_cy = geom.floor_y + 3.0 * rx.sin();
            let sh_rx = geom.sh_rx * (1.0 - 0.09 * lift_norm);
            let sh_ry = geom.sh_ry * (1.0 - 0.09 * lift_norm);
            let floor_strength = 0.52 - 0.08 * lift_norm;
            for y in 0..geom.out_h {
                let dy = (y as f32 - sh_cy) / sh_ry;
                for x in 0..geom.out_w {
                    let dx = (x as f32 - sh_cx) / sh_rx;
                    let d2 = dx * dx + dy * dy;
                    if d2 < 8.0 {
                        let ell = (-d2 * 1.45).exp() * floor_strength;
                        let mul = 1.0 - ell;
                        let c = &mut canvas[y * geom.out_w + x];
                        c[0] *= mul;
                        c[1] *= mul;
                        c[2] *= mul;
                    }
                }
            }

            // 4) 8-layer brushed metallic card thickness slices (back-to-front)
            let lx_m = ry.sin() * 1.35 + 0.35 * t.cos();
            let ly_m = -rx.sin() * 1.35 - 0.45;
            let edge_lit: Vec<f32> = bx
                .iter()
                .zip(by.iter())
                .map(|(&xb, &yb)| 0.52 + 0.48 * (xb * lx_m + yb * ly_m + 0.35).clamp(0.0, 1.3))
                .collect();

            let mut slice_rgb = vec![[0.0_f32; 3]; geom.tex_w * geom.tex_h];
            for layer_i in (1..=THICKNESS_LAYERS).rev() {
                let z_slice = THICKNESS_STEP * layer_i as f64;
                let h_slice = compute_perspective_homography(
                    geom.tex_w,
                    geom.tex_h,
                    geom.card_w,
                    geom.card_h,
                    center_x,
                    center_y,
                    ry as f64,
                    rx as f64,
                    rz as f64,
                    z_slice,
                    FOCAL_LENGTH,
                );
                let core_boost = 1.0 + 0.32 * (-((layer_i as f32 - 4.2) / 1.7).powi(2)).exp();
                let depth_fade = 1.0 - 0.055 * (layer_i as f32 - 1.0);
                let factor = core_boost * depth_fade;

                let mix_t = if palette.metal_profile.iridescent_foil {
                    (layer_i as f32 - 1.0) / (THICKNESS_LAYERS as f32 - 1.0)
                } else {
                    0.0
                };
                for i in 0..slice_rgb.len() {
                    let s = edge_lit[i] * factor;
                    let ma = edge_metal_tex_a[i];
                    let mb = edge_metal_tex_b[i];
                    let m0 = ma[0] * (1.0 - mix_t) + mb[0] * mix_t;
                    let m1 = ma[1] * (1.0 - mix_t) + mb[1] * mix_t;
                    let m2 = ma[2] * (1.0 - mix_t) + mb[2] * mix_t;
                    slice_rgb[i] = [
                        (m0 * s).min(1.0),
                        (m1 * s).min(1.0),
                        (m2 * s).min(1.0),
                    ];
                }

                warp_and_composite_premul(
                    &mut canvas,
                    &slice_rgb,
                    &card_alpha,
                    geom.tex_w,
                    geom.tex_h,
                    &h_slice,
                    geom.out_w,
                    geom.out_h,
                    false,
                );
            }

            // 5) Front shaded holographic card (z = 0)
            let card_shaded = shade_card_frame(
                frame_idx,
                &masks,
                &geo,
                &bx,
                &by,
                &palette,
                ry,
                rx,
                bg_holo_factor,
                cosmos_factor,
                resolved_highlight,
            );
            warp_and_composite_premul(
                &mut canvas,
                &card_shaded,
                &card_alpha,
                geom.tex_w,
                geom.tex_h,
                &h_front,
                geom.out_w,
                geom.out_h,
                true,
            );

            // 6) Anchored 4-point cross starbursts & pulse/streak highlights
            draw_starbursts(
                &mut canvas,
                geom.out_w,
                geom.out_h,
                &anchors,
                &h_front,
                frame_idx,
                &palette,
                resolved_highlight,
            );

            // 7) Foreground spatial particles
            draw_particles(
                &mut canvas,
                geom.out_w,
                geom.out_h,
                &front_particles,
                frame_idx,
                ry,
                rx,
                &palette,
                false,
            );

            // Convert float RGB + micro-dither -> u8, optional resize -> quantize
            let mut rgb_u8 = vec![0u8; geom.out_w * geom.out_h * 3];
            for (i, (&c, &d)) in canvas.iter().zip(micro_dither.iter()).enumerate() {
                let o = i * 3;
                rgb_u8[o] = ((c[0] + d) * 255.0 + 0.5).clamp(0.0, 255.0) as u8;
                rgb_u8[o + 1] = ((c[1] + d) * 255.0 + 0.5).clamp(0.0, 255.0) as u8;
                rgb_u8[o + 2] = ((c[2] + d) * 255.0 + 0.5).clamp(0.0, 255.0) as u8;
            }

            let final_rgb = if final_w as usize != geom.out_w {
                let raw_img = image::RgbImage::from_raw(geom.out_w as u32, geom.out_h as u32, rgb_u8)
                    .expect("canvas buffer size matches");
                resize(&raw_img, final_w, final_h, FilterType::Lanczos3).into_raw()
            } else {
                rgb_u8
            };

            let q = quantize_median_cut_floyd_steinberg(&final_rgb, final_w as usize, final_h as usize);
            let done = done_counter.fetch_add(1, Ordering::SeqCst) + 1;
            on_progress(done, N_FRAMES);
            q
        })
        .collect();

    encode_gif(
        &config.output_path,
        final_w as u16,
        final_h as u16,
        &quantized_frames,
        GIF_DELAY_CS,
    )?;

    if let Some(ref prev_path) = config.preview_path {
        save_contact_sheet_preview(prev_path, final_w, final_h, &quantized_frames)?;
    }

    let file_size_bytes = std::fs::metadata(&config.output_path)
        .map(|m| m.len())
        .unwrap_or(0);

    Ok(RenderSummary {
        output_path: config.output_path.clone(),
        preview_path: config.preview_path.clone(),
        width: final_w,
        height: final_h,
        frames: N_FRAMES,
        file_size_bytes,
        detected_mode,
        grating_style: palette.holo_pattern.as_str(),
        metal_tone: palette.metal_tone.as_str(),
        highlight_effect: resolved_highlight.as_str(),
        elapsed_secs: start_time.elapsed().as_secs_f64(),
    })
}

/// Checks if a file extension is a supported input image format.
pub fn is_supported_image(path: &Path) -> bool {
    let name_lower = path
        .file_name()
        .and_then(|n| n.to_str())
        .map(|s| s.to_ascii_lowercase())
        .unwrap_or_default();
    if name_lower.ends_with("_holo.gif") {
        return false;
    }
    matches!(
        path.extension()
            .and_then(|e| e.to_str())
            .map(|s| s.to_ascii_lowercase())
            .as_deref(),
        Some("png" | "jpg" | "jpeg" | "webp" | "bmp" | "gif" | "tif" | "tiff")
    )
}
