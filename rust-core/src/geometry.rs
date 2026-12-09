//! Per-image geometry and 3D perspective homography helpers.

/// Proportional card, texture, and studio canvas dimensions derived from source aspect ratio.
#[derive(Debug, Clone, Copy)]
pub struct Geometry {
    pub card_w: f32,
    pub card_h: f32,
    pub tex_w: usize,
    pub tex_h: usize,
    pub out_w: usize,
    pub out_h: usize,
    pub center_y0: f32,
    pub floor_y: f32,
    pub corner_radius: f32,
    pub starburst_min_dist: f32,
    pub halo1_rx: f32,
    pub halo1_ry: f32,
    pub halo2_rx: f32,
    pub halo2_ry: f32,
    pub sh_rx: f32,
    pub sh_ry: f32,
}

/// Computes proportional geometry matching the Python reference pipeline.
pub fn compute_geometry(img_w: u32, img_h: u32) -> Geometry {
    let aspect = (img_w as f32 / img_h.max(1) as f32).clamp(0.2, 5.0);
    let card_w = 330.0_f32.min(440.0 * aspect);
    let card_h = card_w / aspect;
    let tex_w = (card_w * 1.65).round().max(64.0) as usize;
    let tex_h = (card_h * 1.65).round().max(64.0) as usize;

    let out_w = 460usize;
    let top = 72.0_f32;
    let center_y0 = top + card_h * 0.5;
    let floor_y = top + card_h + 48.0;
    let out_h = (((top + card_h + 108.0) / 2.0).ceil() as usize) * 2;

    let min_tex = tex_w.min(tex_h) as f32;
    Geometry {
        card_w,
        card_h,
        tex_w,
        tex_h,
        out_w,
        out_h,
        center_y0,
        floor_y,
        corner_radius: (0.06 * min_tex).max(8.0),
        starburst_min_dist: (0.14 * min_tex).max(24.0),
        halo1_rx: 0.52 * card_w,
        halo1_ry: 0.51 * card_h,
        halo2_rx: 0.44 * card_w,
        halo2_ry: 0.44 * card_h,
        sh_rx: 0.41 * card_w,
        sh_ry: 18.0,
    }
}

/// 3x3 row-major projective matrix.
pub type Mat3 = [[f64; 3]; 3];

/// Computes the 3x3 perspective homography mapping card texture pixels `(0..tex_w, 0..tex_h)`
/// onto output canvas coordinates after 3D rotation `(ry, rx, rz)` and local Z slice offset.
#[allow(clippy::too_many_arguments)]
pub fn compute_perspective_homography(
    tex_w: usize,
    tex_h: usize,
    card_w: f32,
    card_h: f32,
    center_x: f32,
    center_y: f32,
    ry: f64,
    rx: f64,
    rz: f64,
    z_local: f64,
    focal_length: f64,
) -> Mat3 {
    let hw = (card_w as f64) * 0.5;
    let hh = (card_h as f64) * 0.5;
    let tw = tex_w as f64;
    let th = tex_h as f64;

    let src_pts = [[0.0, 0.0], [tw, 0.0], [tw, th], [0.0, th]];
    let corners_3d = [
        [-hw, -hh, z_local],
        [hw, -hh, z_local],
        [hw, hh, z_local],
        [-hw, hh, z_local],
    ];

    let (sy, cy) = ry.sin_cos();
    let (sx, cx) = rx.sin_cos();
    let (sz, cz) = rz.sin_cos();

    // R = Rz * Rx * Ry
    let r_y = [[cy, 0.0, sy], [0.0, 1.0, 0.0], [-sy, 0.0, cy]];
    let r_x = [[1.0, 0.0, 0.0], [0.0, cx, -sx], [0.0, sx, cx]];
    let r_z = [[cz, -sz, 0.0], [sz, cz, 0.0], [0.0, 0.0, 1.0]];
    let rx_ry = mat3_mul(&r_x, &r_y);
    let rot = mat3_mul(&r_z, &rx_ry);

    let mut dst_pts = [[0.0_f64; 2]; 4];
    for (i, c) in corners_3d.iter().enumerate() {
        let tx = rot[0][0] * c[0] + rot[0][1] * c[1] + rot[0][2] * c[2];
        let ty = rot[1][0] * c[0] + rot[1][1] * c[1] + rot[1][2] * c[2];
        let tz = rot[2][0] * c[0] + rot[2][1] * c[1] + rot[2][2] * c[2];
        let scale = focal_length / (focal_length + tz);
        dst_pts[i] = [center_x as f64 + tx * scale, center_y as f64 + ty * scale];
    }

    solve_homography_4pt(&src_pts, &dst_pts)
}

fn mat3_mul(a: &Mat3, b: &Mat3) -> Mat3 {
    let mut out = [[0.0_f64; 3]; 3];
    for r in 0..3 {
        for c in 0..3 {
            out[r][c] = a[r][0] * b[0][c] + a[r][1] * b[1][c] + a[r][2] * b[2][c];
        }
    }
    out
}

/// Solves 8x8 linear system for projective homography `H` with `H[2][2] = 1`.
fn solve_homography_4pt(src: &[[f64; 2]; 4], dst: &[[f64; 2]; 4]) -> Mat3 {
    let mut a = [[0.0_f64; 9]; 8];
    for i in 0..4 {
        let x = src[i][0];
        let y = src[i][1];
        let u = dst[i][0];
        let v = dst[i][1];

        let r0 = i * 2;
        a[r0][0] = x;
        a[r0][1] = y;
        a[r0][2] = 1.0;
        a[r0][6] = -u * x;
        a[r0][7] = -u * y;
        a[r0][8] = u;

        let r1 = r0 + 1;
        a[r1][3] = x;
        a[r1][4] = y;
        a[r1][5] = 1.0;
        a[r1][6] = -v * x;
        a[r1][7] = -v * y;
        a[r1][8] = v;
    }

    // Gaussian elimination with partial pivoting
    for col in 0..8 {
        let mut pivot_row = col;
        let mut max_val = a[col][col].abs();
        for (r, row) in a.iter().enumerate().skip(col + 1) {
            let v = row[col].abs();
            if v > max_val {
                max_val = v;
                pivot_row = r;
            }
        }
        if pivot_row != col {
            a.swap(col, pivot_row);
        }
        let diag = a[col][col];
        if diag.abs() < 1e-12 {
            continue;
        }
        for k in col..9 {
            a[col][k] /= diag;
        }
        for r in 0..8 {
            if r == col {
                continue;
            }
            let factor = a[r][col];
            if factor.abs() > 1e-15 {
                for k in col..9 {
                    a[r][k] -= factor * a[col][k];
                }
            }
        }
    }

    [
        [a[0][8], a[1][8], a[2][8]],
        [a[3][8], a[4][8], a[5][8]],
        [a[6][8], a[7][8], 1.0],
    ]
}

/// Inverts a 3x3 matrix using adjugate / determinant.
pub fn invert_mat3(m: &Mat3) -> Mat3 {
    let c00 = m[1][1] * m[2][2] - m[1][2] * m[2][1];
    let c01 = -(m[1][0] * m[2][2] - m[1][2] * m[2][0]);
    let c02 = m[1][0] * m[2][1] - m[1][1] * m[2][0];

    let c10 = -(m[0][1] * m[2][2] - m[0][2] * m[2][1]);
    let c11 = m[0][0] * m[2][2] - m[0][2] * m[2][0];
    let c12 = -(m[0][0] * m[2][1] - m[0][1] * m[2][0]);

    let c20 = m[0][1] * m[1][2] - m[0][2] * m[1][1];
    let c21 = -(m[0][0] * m[1][2] - m[0][2] * m[1][0]);
    let c22 = m[0][0] * m[1][1] - m[0][1] * m[1][0];

    let det = m[0][0] * c00 + m[0][1] * c01 + m[0][2] * c02;
    let inv_det = if det.abs() > 1e-12 { 1.0 / det } else { 1.0 };

    [
        [c00 * inv_det, c10 * inv_det, c20 * inv_det],
        [c01 * inv_det, c11 * inv_det, c21 * inv_det],
        [c02 * inv_det, c12 * inv_det, c22 * inv_det],
    ]
}

/// Projects a 2D texture point `(x, y)` through homography `h`.
#[inline]
pub fn project_point(h: &Mat3, x: f64, y: f64) -> (f32, f32) {
    let w = h[2][0] * x + h[2][1] * y + h[2][2];
    let px = (h[0][0] * x + h[0][1] * y + h[0][2]) / w;
    let py = (h[1][0] * x + h[1][1] * y + h[1][2]) / w;
    (px as f32, py as f32)
}
