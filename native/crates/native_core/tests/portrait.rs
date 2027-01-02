#![cfg(feature = "server")]

use native_core::gallery::place_of;
use native_core::image::{Crop, Fit, Step, Transform};
use native_core::portrait::{Depth, Light, Place, Portrait};

const WIDTH: usize = 24;
const HEIGHT: usize = 16;
const FIXTURE: &str = concat!(env!("CARGO_MANIFEST_DIR"), "/tests/fixtures/portrait.csv");

fn transform(crop: Option<Crop>, steps: Vec<Step>) -> Transform {
    Transform {
        crop,
        steps,
        size: None,
        fit: Fit::Inside,
    }
}

/// Stripes with a bright spot behind, and a warm block in front.
fn photo(width: usize, height: usize) -> Vec<u8> {
    (0..width * height)
        .flat_map(|i| {
            let (x, y) = (
                (i % width) as f64 / width as f64,
                (i / width) as f64 / height as f64,
            );
            if is_person(x, y) {
                [210, 150, 110]
            } else if (x - 0.12).abs() < 0.05 && (y - 0.2).abs() < 0.08 {
                [255, 250, 240]
            } else if ((x * 12.0) as usize).is_multiple_of(2) {
                [40, 70, 110]
            } else {
                [90, 140, 70]
            }
        })
        .collect()
}

fn is_person(x: f64, y: f64) -> bool {
    (0.35..0.65).contains(&x) && y >= 0.25
}

/// Near where the block is, far around it.
fn depth(width: usize, height: usize) -> Depth {
    let data = (0..width * height)
        .map(|i| {
            let (x, y) = (
                ((i % width) as f64 + 0.5) / width as f64,
                ((i / width) as f64 + 0.5) / height as f64,
            );
            if is_person(x, y) { 230 } else { 40 }
        })
        .collect();
    Depth {
        data,
        width,
        height,
    }
}

fn portrait() -> Portrait {
    Portrait {
        focus: 88.0,
        light_strength: 100.0,
        light_x: 0.5,
        light_y: 0.4,
        light_size: 0.15,
        ..Portrait::default()
    }
}

fn whole() -> Place {
    Place::whole(WIDTH as f64, HEIGHT as f64)
}

fn drawn(portrait: &Portrait, width: usize, height: usize) -> Vec<u8> {
    let mut pixels = photo(width, height);
    let place = Place::whole(width as f64, height as f64);
    portrait.apply(&mut pixels, 3, width, &depth(width, height), &place);
    pixels
}

fn at(pixels: &[u8], width: usize, x: usize, y: usize) -> [i32; 3] {
    std::array::from_fn(|band| i32::from(pixels[(y * width + x) * 3 + band]))
}

const LIGHTS: [(&str, Light); 6] = [
    ("natural", Light::Natural),
    ("studio", Light::Studio),
    ("contour", Light::Contour),
    ("stage", Light::Stage),
    ("stageMono", Light::StageMono),
    ("highKey", Light::HighKey),
];

/// Name, blur, backdrop, light, strength, degrees.
const CASES: [(&str, f64, f64, usize, f64, f64); 11] = [
    ("nothing", 0.0, 0.0, 0, 100.0, 0.0),
    ("a little blur", 20.0, 0.0, 0, 100.0, 0.0),
    ("the most blur", 100.0, 0.0, 0, 100.0, 0.0),
    ("a dark backdrop", 0.0, -60.0, 0, 100.0, 0.0),
    ("a light backdrop", 0.0, 45.0, 0, 100.0, 0.0),
    ("studio", 0.0, 0.0, 1, 80.0, 0.0),
    ("contour", 0.0, 0.0, 2, 80.0, 0.0),
    ("stage", 0.0, 0.0, 3, 100.0, 0.0),
    ("stage mono", 0.0, 0.0, 4, 70.0, 0.0),
    ("high key", 0.0, 0.0, 5, 100.0, 0.0),
    ("all of it, straightened", 60.0, -30.0, 1, 90.0, 7.0),
];

/// Large enough that the three layers of the blur differ. Every case keeps only some of its pixels.
const CASE_WIDTH: usize = 120;
const CASE_HEIGHT: usize = 60;
const CASE_STEP: usize = 23;

fn cases() -> String {
    let join = |values: &[u8]| {
        let values: Vec<String> = values.iter().map(u8::to_string).collect();
        values.join(" ")
    };
    let map = depth(12, 8);
    let mut lines = vec![
        "# Written by `cargo test -p native_core --features server --test portrait -- --ignored`.".to_owned(),
        "# The photo and its depth map: name, width, height, values. Then one case per row: name, blur, backdrop,".to_owned(),
        "# focus, light, strength, light x, light y, light size, degrees straightened, every 23rd pixel.".to_owned(),
        format!(
            "photo,{CASE_WIDTH},{CASE_HEIGHT},{}",
            join(&photo(CASE_WIDTH, CASE_HEIGHT))
        ),
        format!("depth,{},{},{}", map.width, map.height, join(&map.data)),
    ];
    for (name, blur, backdrop, light, strength, degrees) in CASES {
        let portrait = Portrait {
            blur,
            backdrop,
            light: LIGHTS[light].1,
            light_strength: strength,
            ..portrait()
        };
        let place = place_of(
            &transform(None, vec![]),
            CASE_WIDTH as f64,
            CASE_HEIGHT as f64,
            degrees,
        );
        let mut pixels = photo(CASE_WIDTH, CASE_HEIGHT);
        portrait.apply(&mut pixels, 3, CASE_WIDTH, &map, &place);
        let kept: Vec<u8> = pixels
            .chunks(3)
            .step_by(CASE_STEP)
            .flatten()
            .copied()
            .collect();
        lines.push(format!(
            "{},{blur},{backdrop},{},{},{strength},{},{},{},{degrees},{}",
            name.replace(',', ""),
            portrait.focus,
            LIGHTS[light].0,
            portrait.light_x,
            portrait.light_y,
            portrait.light_size,
            join(&kept)
        ));
    }
    lines.join("\n") + "\n"
}

/// `web/src/lib/gallery/edit/portrait.gallery.spec.ts` reads the same file, so the web preview and the saved photo
/// cannot drift apart.
#[test]
fn renders_the_cases_shared_with_the_web_preview() {
    let stored = std::fs::read_to_string(FIXTURE).unwrap();
    for (stored, drawn) in stored.lines().zip(cases().lines()) {
        let (stored, stored_pixels) = stored.rsplit_once(',').unwrap_or((stored, ""));
        let (drawn, drawn_pixels) = drawn.rsplit_once(',').unwrap_or((drawn, ""));
        assert_eq!(stored, drawn);
        let values = |cells: &str| -> Vec<i32> {
            cells
                .split(' ')
                .filter_map(|value| value.parse().ok())
                .collect()
        };
        let (a, b) = (values(stored_pixels), values(drawn_pixels));
        assert_eq!(a.len(), b.len());
        // `exp` and `powf` may differ in the last bit between platforms.
        assert!(
            a.iter().zip(&b).all(|(a, b)| (a - b).abs() <= 1),
            "{stored}"
        );
    }
}

#[test]
#[ignore = "writes the shared cases"]
fn writes_the_shared_cases() {
    std::fs::write(FIXTURE, cases()).unwrap();
}

#[test]
fn leaves_the_photo_alone_without_a_setting() {
    for portrait in [
        portrait(),
        Portrait {
            light: Light::Stage,
            light_strength: 0.0,
            ..portrait()
        },
    ] {
        assert_eq!(drawn(&portrait, WIDTH, HEIGHT), photo(WIDTH, HEIGHT));
    }
}

#[test]
fn blurs_what_is_behind_and_keeps_the_person_sharp() {
    let (width, height) = (240, 160);
    let blurred = drawn(
        &Portrait {
            blur: 100.0,
            ..portrait()
        },
        width,
        height,
    );
    let before = photo(width, height);
    // The stripes behind run into each other.
    let stripes = |pixels: &[u8]| {
        let (a, b) = (at(pixels, width, 218, 60), at(pixels, width, 222, 60));
        (a[1] - b[1]).abs()
    };
    assert_eq!(stripes(&before), 70);
    assert!(stripes(&blurred) < 35, "{}", stripes(&blurred));
    assert_eq!(at(&blurred, width, 120, 100), at(&before, width, 120, 100));
    // No warm glow around the person: the background next to them stays as red as it was elsewhere.
    let beside = at(&blurred, width, 74, 100);
    assert!(beside[0] < 105, "{beside:?}");
}

#[test]
fn dims_only_what_is_behind() {
    let dimmed = drawn(
        &Portrait {
            backdrop: -100.0,
            ..portrait()
        },
        240,
        160,
    );
    let before = photo(240, 160);
    assert!(at(&dimmed, 240, 220, 100)[1] < at(&before, 240, 220, 100)[1] / 2);
    assert_eq!(at(&dimmed, 240, 120, 100), at(&before, 240, 120, 100));
}

#[test]
fn stage_light_has_a_black_backdrop_and_high_key_a_white_one() {
    let with = |light| {
        drawn(
            &Portrait {
                light,
                ..portrait()
            },
            240,
            160,
        )
    };
    assert!(
        at(&with(Light::Stage), 240, 220, 100)
            .iter()
            .all(|v| *v < 12)
    );
    assert!(
        at(&with(Light::HighKey), 240, 220, 100)
            .iter()
            .all(|v| *v > 235)
    );
    let mono = at(&with(Light::StageMono), 240, 120, 80);
    assert!(
        mono[0] == mono[1] && mono[1] == mono[2] && mono[0] > 60,
        "{mono:?}"
    );
}

/// The saved photo is drawn after the crop and the preview before it.
#[test]
fn a_crop_and_a_turn_move_no_light_and_change_no_blur() {
    let (width, height) = (240, 160);
    let settings = Portrait {
        blur: 70.0,
        backdrop: -30.0,
        light: Light::Contour,
        ..portrait()
    };
    let before = drawn(&settings, width, height);

    let crop = Crop {
        left: 60,
        top: 20,
        width: 120,
        height: 100,
    };
    let edits = transform(Some(crop), vec![Step::Rotate90, Step::MirrorHorizontal]);
    let source = photo(width, height);
    // Turned right and then mirrored: rows and columns change places.
    let mut after: Vec<u8> = (0..120)
        .flat_map(|y| (0..100).map(move |x| (60 + y, 20 + x)))
        .flat_map(|(x, y)| at(&source, width, x, y).map(|v| v as u8))
        .collect();
    let place = place_of(&edits, width as f64, height as f64, 0.0);
    settings.apply(&mut after, 3, 100, &depth(width, height), &place);

    for (x, y) in [(120, 80), (110, 100), (70, 50), (170, 60), (165, 100)] {
        let (a, b) = (at(&before, width, x, y), at(&after, 100, y - 20, x - 60));
        assert!(
            a.iter().zip(b).all(|(a, b)| (a - b).abs() <= 6),
            "{x},{y}: {a:?} {b:?}"
        );
    }
}

#[test]
fn a_small_copy_looks_like_the_large_one() {
    let settings = Portrait {
        blur: 80.0,
        light: Light::Studio,
        ..portrait()
    };
    let (large, small) = (drawn(&settings, 960, 640), drawn(&settings, 240, 160));
    for (x, y) in [(120, 60), (120, 120), (30, 30), (200, 100), (225, 40)] {
        let (a, b) = (at(&large, 960, x * 4 + 2, y * 4 + 2), at(&small, 240, x, y));
        assert!(
            a.iter().zip(b).all(|(a, b)| (a - b).abs() <= 8),
            "{x},{y}: {a:?} {b:?}"
        );
    }
}

#[test]
fn leaves_alpha_alone() {
    let mut pixels: Vec<u8> = photo(WIDTH, HEIGHT)
        .chunks(3)
        .enumerate()
        .flat_map(|(i, rgb)| [rgb[0], rgb[1], rgb[2], (i % 256) as u8])
        .collect();
    let settings = Portrait {
        blur: 100.0,
        light: Light::Stage,
        ..portrait()
    };
    settings.apply(&mut pixels, 4, WIDTH, &depth(WIDTH, HEIGHT), &whole());
    assert!(
        pixels
            .chunks(4)
            .enumerate()
            .all(|(i, p)| p[3] == (i % 256) as u8)
    );
}

#[test]
fn finds_its_place_through_every_step() {
    // Forward by hand: a mark in the photo, then where each step puts it.
    let mark = (0.2, 0.3);
    for (steps, seen) in [
        (vec![], (0.2, 0.3)),
        (vec![Step::Rotate90], (0.7, 0.2)),
        (vec![Step::Rotate180], (0.8, 0.7)),
        (vec![Step::Rotate270], (0.3, 0.8)),
        (vec![Step::MirrorHorizontal], (0.8, 0.3)),
        (vec![Step::MirrorVertical], (0.2, 0.7)),
        (vec![Step::Rotate90, Step::MirrorHorizontal], (0.3, 0.2)),
    ] {
        let m = place_of(&transform(None, steps.clone()), 300.0, 200.0, 0.0).matrix;
        let (x, y) = (
            m[0] * seen.0 + m[1] * seen.1 + m[2],
            m[3] * seen.0 + m[4] * seen.1 + m[5],
        );
        assert!(
            (x - mark.0).abs() < 1e-9 && (y - mark.1).abs() < 1e-9,
            "{steps:?}: {x} {y}"
        );
    }
}
