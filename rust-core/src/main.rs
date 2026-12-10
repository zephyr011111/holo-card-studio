//! Cross-platform CLI for the 3D Pokemon SAR/UR holographic card GIF generator.

use std::collections::HashSet;
use std::path::{Path, PathBuf};
use std::process::ExitCode;

use clap::{Parser, ValueEnum};

use holo_core::{
    is_supported_image, render_holo_gif, HighlightEffect, HoloPattern, MetalTone, RenderMode,
    RenderOptions,
};

#[derive(Debug, Clone, Copy, ValueEnum)]
enum CliMode {
    Auto,
    Transparent,
    Opaque,
}

impl From<CliMode> for RenderMode {
    fn from(value: CliMode) -> Self {
        match value {
            CliMode::Auto => RenderMode::Auto,
            CliMode::Transparent => RenderMode::Transparent,
            CliMode::Opaque => RenderMode::Opaque,
        }
    }
}

#[derive(Debug, Clone, Copy, ValueEnum)]
enum CliPattern {
    Auto,
    Radial,
    Silk,
    Cosmos,
}

impl From<CliPattern> for HoloPattern {
    fn from(value: CliPattern) -> Self {
        match value {
            CliPattern::Auto => HoloPattern::Auto,
            CliPattern::Radial => HoloPattern::RadialSunburst,
            CliPattern::Silk => HoloPattern::SilkWave,
            CliPattern::Cosmos => HoloPattern::Cosmos,
        }
    }
}

#[derive(Debug, Clone, Copy, ValueEnum)]
enum CliMetal {
    Auto,
    Gold,
    Silver,
    #[value(name = "violet-gold")]
    VioletGold,
}

impl From<CliMetal> for MetalTone {
    fn from(value: CliMetal) -> Self {
        match value {
            CliMetal::Auto => MetalTone::Auto,
            CliMetal::Gold => MetalTone::GildedGold,
            CliMetal::Silver => MetalTone::IceSilver,
            CliMetal::VioletGold => MetalTone::PrismaticVioletGold,
        }
    }
}

#[derive(Debug, Clone, Copy, ValueEnum)]
enum CliHighlight {
    Auto,
    Pulse,
    Stream,
    Prism,
}

impl From<CliHighlight> for HighlightEffect {
    fn from(value: CliHighlight) -> Self {
        match value {
            CliHighlight::Auto => HighlightEffect::Auto,
            CliHighlight::Pulse => HighlightEffect::PulseStarburst,
            CliHighlight::Stream => HighlightEffect::LightStream,
            CliHighlight::Prism => HighlightEffect::PrismFlare,
        }
    }
}

#[derive(Debug, Parser)]
#[command(
    name = "holo-card",
    version,
    about = "将任意图片合成为宝可梦 SAR/UR 级 3D 悬浮全息闪卡 GIF（Rust 多线程原生核心）"
)]
struct Args {
    /// 输入图片或文件夹路径；留空时自动处理当前目录下 input/ 文件夹中的图片并输出到 output/
    #[arg(value_name = "INPUTS")]
    inputs: Vec<PathBuf>,

    /// 输出目录或单个 .gif 文件路径
    #[arg(short, long, value_name = "PATH")]
    output: Option<PathBuf>,

    /// 输出 GIF 宽度像素（高度按卡片比例自适应）
    #[arg(long, default_value_t = 460)]
    width: u32,

    /// 分区着色模式
    #[arg(long, value_enum, default_value_t = CliMode::Auto)]
    mode: CliMode,

    /// 全息底纹风格（默认按原图自动匹配）
    #[arg(long, value_enum, default_value_t = CliPattern::Auto)]
    pattern: CliPattern,

    /// 金属卡边与烫金色调（默认按原图自动匹配）
    #[arg(long, value_enum, default_value_t = CliMetal::Auto)]
    metal: CliMetal,

    /// 专属亮点特效（默认按原图光源与高光自动匹配）
    #[arg(long, value_enum, default_value_t = CliHighlight::Auto)]
    highlight: CliHighlight,

    /// 同时输出 4x2 拼图预览 PNG
    #[arg(long)]
    preview: bool,
}

fn collect_inputs(raw: &[PathBuf]) -> (Vec<PathBuf>, bool) {
    if raw.is_empty() {
        let in_dir = PathBuf::from("input");
        let out_dir = PathBuf::from("output");
        let _ = std::fs::create_dir_all(&in_dir);
        let _ = std::fs::create_dir_all(&out_dir);

        let mut files = Vec::new();
        if let Ok(entries) = std::fs::read_dir(&in_dir) {
            for entry in entries.flatten() {
                let p = entry.path();
                if p.is_file() && is_supported_image(&p) {
                    files.push(p);
                }
            }
        }
        files.sort();
        return (files, true);
    }

    let mut files = Vec::new();
    let mut seen = HashSet::new();
    for p in raw {
        if p.is_dir() {
            if let Ok(entries) = std::fs::read_dir(p) {
                let mut children: Vec<PathBuf> = entries
                    .flatten()
                    .map(|e| e.path())
                    .filter(|c| c.is_file() && is_supported_image(c))
                    .collect();
                children.sort();
                for c in children {
                    let key = std::fs::canonicalize(&c).unwrap_or_else(|_| c.clone());
                    if seen.insert(key) {
                        files.push(c);
                    }
                }
            }
        } else if p.is_file() {
            if is_supported_image(p) {
                let key = std::fs::canonicalize(p).unwrap_or_else(|_| p.clone());
                if seen.insert(key) {
                    files.push(p.clone());
                }
            } else {
                eprintln!("跳过不支持或已生成的文件: {}", p.display());
            }
        } else {
            eprintln!("找不到路径: {}", p.display());
        }
    }
    (files, false)
}

fn resolve_outputs(
    files: &[PathBuf],
    batch_default_mode: bool,
    output_arg: Option<&Path>,
    with_preview: bool,
) -> Vec<(PathBuf, Option<PathBuf>)> {
    if let Some(out) = output_arg {
        let is_single_gif = files.len() == 1
            && out
                .extension()
                .and_then(|e| e.to_str())
                .map(|s| s.eq_ignore_ascii_case("gif"))
                .unwrap_or(false);
        if is_single_gif {
            let stem = out.file_stem().and_then(|s| s.to_str()).unwrap_or("output");
            let prev = if with_preview {
                Some(out.with_file_name(format!("{stem}_preview.png")))
            } else {
                None
            };
            return vec![(out.to_path_buf(), prev)];
        }
    }

    files
        .iter()
        .map(|src| {
            let out_dir = if let Some(out) = output_arg {
                out
            } else if batch_default_mode {
                Path::new("output")
            } else {
                src.parent().unwrap_or_else(|| Path::new("."))
            };
            let stem = src.file_stem().and_then(|s| s.to_str()).unwrap_or("card");
            let gif_p = out_dir.join(format!("{stem}_holo.gif"));
            let prev_p = if with_preview {
                Some(out_dir.join(format!("{stem}_holo_preview.png")))
            } else {
                None
            };
            (gif_p, prev_p)
        })
        .collect()
}

fn main() -> ExitCode {
    let args = Args::parse();
    let (files, batch_default_mode) = collect_inputs(&args.inputs);
    if files.is_empty() {
        if batch_default_mode {
            println!("请把图片放进 input 文件夹，或直接传入图片路径：holo-card <图片路径>");
            return ExitCode::SUCCESS;
        }
        eprintln!("未找到可处理的图片文件。");
        return ExitCode::FAILURE;
    }

    let targets = resolve_outputs(
        &files,
        batch_default_mode,
        args.output.as_deref(),
        args.preview,
    );
    let total = files.len();
    let mut failures = 0usize;

    for (idx, (src, (gif_path, preview_path))) in files.iter().zip(targets.iter()).enumerate() {
        let name = src.file_name().and_then(|s| s.to_str()).unwrap_or("image");
        println!("[{}/{}] 正在处理 {name} …", idx + 1, total);

        let opts = RenderOptions {
            input_path: src.clone(),
            output_path: gif_path.clone(),
            target_width: args.width,
            mode: args.mode.into(),
            holo_pattern: args.pattern.into(),
            metal_tone: args.metal.into(),
            highlight_effect: args.highlight.into(),
            preview_path: preview_path.clone(),
        };

        match render_holo_gif(&opts, |done, all| {
            if done == all || done % 12 == 0 {
                println!("  渲染进度: {done}/{all} 帧");
            }
        }) {
            Ok(summary) => {
                println!(
                    "  完成: {} ({}x{}, {} 帧, 模式={}, 底纹={}, 金属={}, 亮点={}, {:.1} KB, 耗时 {:.2}s)",
                    summary.output_path.display(),
                    summary.width,
                    summary.height,
                    summary.frames,
                    summary.detected_mode.as_str(),
                    summary.grating_style,
                    summary.metal_tone,
                    summary.highlight_effect,
                    summary.file_size_bytes as f64 / 1024.0,
                    summary.elapsed_secs
                );
                if let Some(ref p) = summary.preview_path {
                    println!("  预览图: {}", p.display());
                }
            }
            Err(err) => {
                failures += 1;
                eprintln!("  处理 {name} 失败: {err}");
            }
        }
    }

    println!("全部完成：成功 {}/{} 张。", total - failures, total);
    if failures == 0 {
        ExitCode::SUCCESS
    } else {
        ExitCode::FAILURE
    }
}
