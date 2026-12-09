//! Pure-Rust 256-color Median Cut quantization + Floyd-Steinberg dithering + GIF encoding.

use std::borrow::Cow;
use std::fs::File;
use std::io::BufWriter;
use std::path::Path;

use image::imageops::{resize, FilterType};
use image::{ImageBuffer, Rgb, RgbImage};

#[derive(Clone, Copy)]
struct ColorBox {
    start: usize,
    end: usize,
    r_min: u8,
    r_max: u8,
    g_min: u8,
    g_max: u8,
    b_min: u8,
    b_max: u8,
}

impl ColorBox {
    fn from_slice(pixels: &[[u8; 3]], start: usize, end: usize) -> Self {
        let mut r_min = 255u8;
        let mut r_max = 0u8;
        let mut g_min = 255u8;
        let mut g_max = 0u8;
        let mut b_min = 255u8;
        let mut b_max = 0u8;

        for p in &pixels[start..end] {
            r_min = r_min.min(p[0]);
            r_max = r_max.max(p[0]);
            g_min = g_min.min(p[1]);
            g_max = g_max.max(p[1]);
            b_min = b_min.min(p[2]);
            b_max = b_max.max(p[2]);
        }

        Self {
            start,
            end,
            r_min,
            r_max,
            g_min,
            g_max,
            b_min,
            b_max,
        }
    }

    fn len(&self) -> usize {
        self.end.saturating_sub(self.start)
    }

    fn longest_channel(&self) -> (usize, u8) {
        let dr = self.r_max.saturating_sub(self.r_min);
        let dg = self.g_max.saturating_sub(self.g_min);
        let db = self.b_max.saturating_sub(self.b_min);
        if dr >= dg && dr >= db {
            (0, dr)
        } else if dg >= db {
            (1, dg)
        } else {
            (2, db)
        }
    }
}

/// Quantizes an RGB24 frame (`width * height * 3`) into a 256-color Median Cut palette
/// (`768` bytes) and dithered palette indices (`width * height` bytes) via Floyd-Steinberg.
pub fn quantize_median_cut_floyd_steinberg(
    rgb: &[u8],
    width: usize,
    height: usize,
) -> (Vec<u8>, Vec<u8>) {
    let total_px = width * height;
    let stride = if total_px > 260_000 { 2 } else { 1 };
    let mut samples: Vec<[u8; 3]> = Vec::with_capacity(total_px / stride + 1);
    for i in (0..total_px).step_by(stride) {
        let o = i * 3;
        samples.push([rgb[o], rgb[o + 1], rgb[o + 2]]);
    }

    if samples.is_empty() {
        return (vec![0; 768], vec![0; total_px]);
    }

    let mut boxes = Vec::with_capacity(256);
    boxes.push(ColorBox::from_slice(&samples, 0, samples.len()));

    while boxes.len() < 256 {
        let mut best_idx = None;
        let mut best_score = 0usize;
        for (i, b) in boxes.iter().enumerate() {
            if b.len() < 2 {
                continue;
            }
            let (_, span) = b.longest_channel();
            if span == 0 {
                continue;
            }
            let score = (span as usize) * b.len().min(4096);
            if score > best_score {
                best_score = score;
                best_idx = Some(i);
            }
        }

        let Some(idx) = best_idx else {
            break;
        };

        let b = boxes.swap_remove(idx);
        let (ch, _) = b.longest_channel();
        let mid = (b.start + b.end) / 2;
        samples[b.start..b.end].select_nth_unstable_by_key(mid - b.start, |p| p[ch]);

        boxes.push(ColorBox::from_slice(&samples, b.start, mid));
        boxes.push(ColorBox::from_slice(&samples, mid, b.end));
    }

    let n_colors = boxes.len().min(256);
    let mut palette_rgb = vec![0u8; n_colors * 3];
    let mut palette_triples = Vec::with_capacity(n_colors);
    for (ci, b) in boxes.iter().take(n_colors).enumerate() {
        let mut sr = 0u64;
        let mut sg = 0u64;
        let mut sb = 0u64;
        for p in &samples[b.start..b.end] {
            sr += p[0] as u64;
            sg += p[1] as u64;
            sb += p[2] as u64;
        }
        let n = b.len().max(1) as u64;
        let r = (sr / n) as u8;
        let g = (sg / n) as u8;
        let bl = (sb / n) as u8;
        palette_rgb[ci * 3] = r;
        palette_rgb[ci * 3 + 1] = g;
        palette_rgb[ci * 3 + 2] = bl;
        palette_triples.push([r as i32, g as i32, bl as i32]);
    }

    // 5-bit per channel lookup table (32x32x32 = 32768 entries) for fast O(1) nearest palette query.
    let mut lut = vec![0u8; 32 * 32 * 32];
    for r5 in 0..32usize {
        let rc = (r5 * 8 + 4) as i32;
        for g5 in 0..32usize {
            let gc = (g5 * 8 + 4) as i32;
            for b5 in 0..32usize {
                let bc = (b5 * 8 + 4) as i32;
                let mut best_ci = 0u8;
                let mut best_dist = i32::MAX;
                for (ci, p) in palette_triples.iter().enumerate() {
                    let dr = rc - p[0];
                    let dg = gc - p[1];
                    let db = bc - p[2];
                    let d = dr * dr + dg * dg + db * db;
                    if d < best_dist {
                        best_dist = d;
                        best_ci = ci as u8;
                    }
                }
                lut[(r5 << 10) | (g5 << 5) | b5] = best_ci;
            }
        }
    }

    // Floyd-Steinberg dithering across image rows
    let mut indices = vec![0u8; total_px];
    let row_len = (width + 2) * 3;
    let mut err_curr = vec![0.0_f32; row_len];
    let mut err_next = vec![0.0_f32; row_len];

    for y in 0..height {
        err_next.fill(0.0);
        let row_base = y * width;
        for x in 0..width {
            let px_idx = row_base + x;
            let o = px_idx * 3;
            let e_off = (x + 1) * 3;

            let r_f = (rgb[o] as f32 + err_curr[e_off]).clamp(0.0, 255.0);
            let g_f = (rgb[o + 1] as f32 + err_curr[e_off + 1]).clamp(0.0, 255.0);
            let b_f = (rgb[o + 2] as f32 + err_curr[e_off + 2]).clamp(0.0, 255.0);

            let r5 = (r_f as usize) >> 3;
            let g5 = (g_f as usize) >> 3;
            let b5 = (b_f as usize) >> 3;
            let ci = lut[(r5 << 10) | (g5 << 5) | b5];
            indices[px_idx] = ci;

            let p = palette_triples[ci as usize];
            let dr = r_f - p[0] as f32;
            let dg = g_f - p[1] as f32;
            let db = b_f - p[2] as f32;

            // (x+1, y) += 7/16
            let r_off = e_off + 3;
            err_curr[r_off] += dr * (7.0 / 16.0);
            err_curr[r_off + 1] += dg * (7.0 / 16.0);
            err_curr[r_off + 2] += db * (7.0 / 16.0);

            // (x-1, y+1) += 3/16
            let bl_off = e_off - 3;
            err_next[bl_off] += dr * (3.0 / 16.0);
            err_next[bl_off + 1] += dg * (3.0 / 16.0);
            err_next[bl_off + 2] += db * (3.0 / 16.0);

            // (x, y+1) += 5/16
            err_next[e_off] += dr * (5.0 / 16.0);
            err_next[e_off + 1] += dg * (5.0 / 16.0);
            err_next[e_off + 2] += db * (5.0 / 16.0);

            // (x+1, y+1) += 1/16
            let br_off = e_off + 3;
            err_next[br_off] += dr * (1.0 / 16.0);
            err_next[br_off + 1] += dg * (1.0 / 16.0);
            err_next[br_off + 2] += db * (1.0 / 16.0);
        }
        std::mem::swap(&mut err_curr, &mut err_next);
    }

    (palette_rgb, indices)
}

/// Encodes quantized frames into an infinite-looping GIF89a file.
pub fn encode_gif(
    output_path: &Path,
    width: u16,
    height: u16,
    frames: &[(Vec<u8>, Vec<u8>)],
    delay_cs: u16,
) -> Result<(), String> {
    if let Some(parent) = output_path.parent() {
        if !parent.as_os_str().is_empty() {
            std::fs::create_dir_all(parent)
                .map_err(|e| format!("无法创建输出目录 {}: {e}", parent.display()))?;
        }
    }

    let file = File::create(output_path)
        .map_err(|e| format!("无法创建 GIF 文件 {}: {e}", output_path.display()))?;
    let writer = BufWriter::new(file);
    let mut encoder = gif::Encoder::new(writer, width, height, &[])
        .map_err(|e| format!("初始化 GIF 编码器失败: {e}"))?;
    encoder
        .set_repeat(gif::Repeat::Infinite)
        .map_err(|e| format!("设置 GIF 循环模式失败: {e}"))?;

    for (palette_rgb, indices) in frames {
        let mut frame = gif::Frame::default();
        frame.width = width;
        frame.height = height;
        frame.delay = delay_cs;
        frame.dispose = gif::DisposalMethod::Background;
        frame.palette = Some(palette_rgb.clone());
        frame.buffer = Cow::Borrowed(indices.as_slice());
        encoder
            .write_frame(&frame)
            .map_err(|e| format!("写入 GIF 帧失败: {e}"))?;
    }

    Ok(())
}

/// Saves a 4x2 contact sheet PNG from 8 sampled quantized frames.
pub fn save_contact_sheet_preview(
    preview_path: &Path,
    width: u32,
    height: u32,
    frames: &[(Vec<u8>, Vec<u8>)],
) -> Result<(), String> {
    if frames.is_empty() {
        return Ok(());
    }
    if let Some(parent) = preview_path.parent() {
        if !parent.as_os_str().is_empty() {
            std::fs::create_dir_all(parent)
                .map_err(|e| format!("无法创建预览目录 {}: {e}", parent.display()))?;
        }
    }

    let sample_indices = [0usize, 6, 12, 18, 24, 30, 36, 42];
    let thumb_w = (width / 2).max(120);
    let thumb_h = (height / 2).max(120);
    let cols = 4u32;
    let rows = 2u32;
    let mut sheet: RgbImage = ImageBuffer::new(cols * thumb_w, rows * thumb_h);

    for (slot, &fidx) in sample_indices.iter().enumerate() {
        let idx = fidx.min(frames.len() - 1);
        let (palette, indices) = &frames[idx];
        let mut rgb_buf = vec![0u8; (width * height * 3) as usize];
        for (pi, &ci) in indices.iter().enumerate() {
            let po = (ci as usize) * 3;
            let o = pi * 3;
            if po + 2 < palette.len() {
                rgb_buf[o] = palette[po];
                rgb_buf[o + 1] = palette[po + 1];
                rgb_buf[o + 2] = palette[po + 2];
            }
        }
        let img = RgbImage::from_raw(width, height, rgb_buf)
            .ok_or_else(|| "构造预览帧图像失败".to_string())?;
        let thumb = resize(&img, thumb_w, thumb_h, FilterType::Lanczos3);
        let ox = (slot as u32 % cols) * thumb_w;
        let oy = (slot as u32 / cols) * thumb_h;
        for y in 0..thumb_h {
            for x in 0..thumb_w {
                let p: &Rgb<u8> = thumb.get_pixel(x, y);
                sheet.put_pixel(ox + x, oy + y, *p);
            }
        }
    }

    sheet
        .save(preview_path)
        .map_err(|e| format!("保存预览拼图失败 {}: {e}", preview_path.display()))
}
