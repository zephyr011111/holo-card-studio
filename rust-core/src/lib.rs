//! HoloCore: Cross-platform Rust engine for 3D Pokemon SAR/UR holographic card GIFs.

pub mod geometry;
pub mod jni_bridge;
pub mod quantize;
pub mod shader;

pub use shader::{
    is_supported_image, render_holo_gif, HighlightEffect, HoloPattern, MetalTone, RenderMode,
    RenderOptions, RenderSummary, GIF_DELAY_CS, N_FRAMES,
};

#[cfg(test)]
mod tests {
    use super::*;
    use crate::geometry::{compute_geometry, compute_perspective_homography, invert_mat3, project_point};
    use crate::quantize::quantize_median_cut_floyd_steinberg;
    use crate::shader::distance_transform_l2;

    #[test]
    fn geometry_preserves_aspect_ratios() {
        let sq = compute_geometry(600, 600);
        assert!((sq.card_w - 330.0).abs() < 0.01);
        assert!((sq.card_h - 330.0).abs() < 0.01);

        let portrait = compute_geometry(698, 1024);
        assert!((portrait.card_h - 440.0).abs() < 0.1);
        assert!(portrait.card_w < 305.0);

        let wide = compute_geometry(800, 400);
        assert!((wide.card_w - 330.0).abs() < 0.01);
        assert!((wide.card_h - 165.0).abs() < 0.1);
    }

    #[test]
    fn homography_and_inverse_roundtrip() {
        let h = compute_perspective_homography(
            512,
            512,
            330.0,
            330.0,
            230.0,
            240.0,
            0.25,
            -0.15,
            0.03,
            0.0,
            1050.0,
        );
        let h_inv = invert_mat3(&h);
        let (dx, dy) = project_point(&h, 123.4, 345.6);
        let (sx, sy) = project_point(&h_inv, dx as f64, dy as f64);
        assert!((sx - 123.4).abs() < 0.05);
        assert!((sy - 345.6).abs() < 0.05);
    }

    #[test]
    fn distance_transform_exact_l2() {
        let mut outside = vec![false; 9];
        outside[0] = true; // (0,0)
        let dt = distance_transform_l2(&outside, 3, 3);
        assert!((dt[0] - 0.0).abs() < 1e-4);
        assert!((dt[8] - (8.0_f32).sqrt()).abs() < 1e-4);
    }

    #[test]
    fn median_cut_quantizer_produces_valid_palette() {
        let mut rgb = vec![0u8; 64 * 64 * 3];
        for y in 0..64 {
            for x in 0..64 {
                let o = (y * 64 + x) * 3;
                rgb[o] = (x * 4) as u8;
                rgb[o + 1] = (y * 4) as u8;
                rgb[o + 2] = 128;
            }
        }
        let (pal, idx) = quantize_median_cut_floyd_steinberg(&rgb, 64, 64);
        assert!(!pal.is_empty() && pal.len() <= 768 && pal.len() % 3 == 0);
        assert_eq!(idx.len(), 64 * 64);
    }

    #[test]
    fn end_to_end_synthetic_gif_render() {
        let dir = std::env::temp_dir().join("holo_core_unit_test");
        std::fs::create_dir_all(&dir).unwrap();
        let src_path = dir.join("test_src.png");
        let out_path = dir.join("test_out.gif");

        let mut img = image::RgbaImage::new(64, 64);
        for y in 0..64 {
            for x in 0..64 {
                let a = if x > 12 && x < 52 && y > 12 && y < 52 { 255 } else { 0 };
                img.put_pixel(x, y, image::Rgba([255, 140, 30, a]));
            }
        }
        img.save(&src_path).unwrap();

        let opts = RenderOptions {
            input_path: src_path.clone(),
            output_path: out_path.clone(),
            target_width: 160,
            mode: RenderMode::Auto,
            holo_pattern: HoloPattern::Auto,
            metal_tone: MetalTone::Auto,
            highlight_effect: HighlightEffect::Auto,
            preview_path: None,
        };
        let summary = render_holo_gif(&opts, |_, _| {}).unwrap();
        assert_eq!(summary.width, 160);
        assert_eq!(summary.frames, N_FRAMES);
        assert_eq!(summary.detected_mode, RenderMode::Transparent);
        let bytes = std::fs::read(&out_path).unwrap();
        assert!(bytes.starts_with(b"GIF89a"));

        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn custom_style_presets_render_cleanly() {
        let dir = std::env::temp_dir().join("holo_core_preset_test");
        std::fs::create_dir_all(&dir).unwrap();
        let src_path = dir.join("preset_src.png");

        let mut img = image::RgbaImage::new(64, 64);
        for y in 0..64 {
            for x in 0..64 {
                let a = if x > 10 && x < 54 && y > 10 && y < 54 { 255 } else { 0 };
                img.put_pixel(x, y, image::Rgba([90, 180, 250, a]));
            }
        }
        img.save(&src_path).unwrap();

        let out_1 = dir.join("preset_1.gif");
        let summary_1 = render_holo_gif(
            &RenderOptions {
                input_path: src_path.clone(),
                output_path: out_1.clone(),
                target_width: 140,
                mode: RenderMode::Auto,
                holo_pattern: HoloPattern::Cosmos,
                metal_tone: MetalTone::PrismaticVioletGold,
                highlight_effect: HighlightEffect::LightStream,
                preview_path: None,
            },
            |_, _| {},
        )
        .unwrap();
        assert_eq!(summary_1.grating_style, "cosmos");
        assert_eq!(summary_1.metal_tone, "prismatic_violet_gold");
        assert_eq!(summary_1.highlight_effect, "light_stream");
        assert!(std::fs::read(&out_1).unwrap().starts_with(b"GIF89a"));

        let out_2 = dir.join("preset_2.gif");
        let summary_2 = render_holo_gif(
            &RenderOptions {
                input_path: src_path,
                output_path: out_2.clone(),
                target_width: 140,
                mode: RenderMode::Opaque,
                holo_pattern: HoloPattern::SilkWave,
                metal_tone: MetalTone::IceSilver,
                highlight_effect: HighlightEffect::PulseStarburst,
                preview_path: None,
            },
            |_, _| {},
        )
        .unwrap();
        assert_eq!(summary_2.grating_style, "silk_wave");
        assert_eq!(summary_2.metal_tone, "ice_silver");
        assert_eq!(summary_2.highlight_effect, "pulse_starburst");
        assert!(std::fs::read(&out_2).unwrap().starts_with(b"GIF89a"));

        let _ = std::fs::remove_dir_all(&dir);
    }
}
