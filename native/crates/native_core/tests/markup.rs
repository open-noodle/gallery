#![cfg(feature = "server")]

use native_core::colour::Profile;
use native_core::gallery::{Adjust, Drawings, MarkupJob, place_of};
use native_core::image::{Bitmap, Crop, Decode, Fit, Step, Transform};
use native_core::io::Source;
use native_core::markup::{Blend, Layer, Loupe, lay, magnify};
use native_core::portrait::Place;
use native_core::vips;
use rs_vips::VipsImage as Image;
use rs_vips::enums::BandFormat;

const WIDTH: usize = 36;
const HEIGHT: usize = 24;
const FIXTURE: &str = concat!(env!("CARGO_MANIFEST_DIR"), "/tests/fixtures/magnify.csv");

const RED: [u8; 4] = [255, 0, 0, 255];
const CLEAR: [u8; 4] = [0, 0, 0, 0];

fn photo(width: usize, height: usize) -> Vec<u8> {
    (0..width * height)
        .flat_map(|i| {
            let (x, y) = (i % width, i / width);
            [
                (x * 255 / width) as u8,
                (y * 255 / height) as u8,
                if (x / 3 + y / 3).is_multiple_of(2) {
                    40
                } else {
                    220
                },
            ]
        })
        .collect()
}

fn transform(crop: Option<Crop>, steps: Vec<Step>, size: Option<u32>) -> Transform {
    Transform {
        crop,
        steps,
        size,
        fit: Fit::Inside,
    }
}

fn png(pixels: &[u8], width: i32, height: i32, bands: i32) -> Vec<u8> {
    vips::init().unwrap();
    Image::new_from_memory_copy(pixels, width, height, bands, BandFormat::Uchar)
        .unwrap()
        .write_to_buffer(".png")
        .unwrap()
}

fn decode(png: &[u8]) -> Bitmap {
    let options = Decode {
        profile: Profile::Srgb,
        strict: true,
        orientation: None,
        size: None,
    };
    Bitmap::decode(Source::Buffer(png), &options).unwrap()
}

fn pixel(pixels: &[u8], width: usize, x: usize, y: usize) -> [u8; 4] {
    let at = (y * width + x) * 4;
    pixels[at..at + 4].try_into().unwrap()
}

fn near(actual: [u8; 4], expected: [u8; 4]) {
    assert!(
        actual.iter().zip(expected).all(|(a, b)| a.abs_diff(b) <= 3),
        "{actual:?} is not near {expected:?}"
    );
}

/// Name, degrees straightened, magnifiers.
fn magnified() -> Vec<(&'static str, f64, Vec<Loupe>)> {
    let loupe = |x, y, radius| Loupe { x, y, radius };
    vec![
        ("nothing", 0.0, vec![]),
        ("in the middle", 0.0, vec![loupe(0.5, 0.5, 0.2)]),
        ("over a corner", 0.0, vec![loupe(0.02, 0.97, 0.25)]),
        ("outside", 0.0, vec![loupe(1.4, 0.5, 0.1)]),
        (
            "one over another",
            0.0,
            vec![loupe(0.4, 0.4, 0.2), loupe(0.55, 0.6, 0.15)],
        ),
        ("straightened", 12.0, vec![loupe(0.3, 0.6, 0.18)]),
    ]
}

fn cases() -> String {
    let join = |values: &[u8]| {
        let values: Vec<String> = values.iter().map(u8::to_string).collect();
        values.join(" ")
    };
    let mut lines = vec![
        "# Written by `cargo test -p native_core --features server --test markup -- --ignored`.".to_owned(),
        "# The photo: name, width, height, red green blue. Then one case per row: name, degrees straightened,".to_owned(),
        "# x y radius of every magnifier, all pixels.".to_owned(),
        format!("photo,{WIDTH},{HEIGHT},{}", join(&photo(WIDTH, HEIGHT))),
    ];
    for (name, degrees, loupes) in magnified() {
        let whole = transform(None, vec![], None);
        let place = place_of(&whole, WIDTH as f64, HEIGHT as f64, degrees);
        let mut pixels = photo(WIDTH, HEIGHT);
        magnify(&mut pixels, 3, WIDTH, &loupes, &place);
        let loupes: Vec<String> = loupes
            .iter()
            .map(|Loupe { x, y, radius }| format!("{x} {y} {radius}"))
            .collect();
        lines.push(format!(
            "{name},{degrees},{},{}",
            loupes.join(" "),
            join(&pixels)
        ));
    }
    lines.join("\n") + "\n"
}

/// `web/src/lib/gallery/edit/magnify.spec.ts` reads the same file.
#[test]
fn magnifies_the_cases_shared_with_the_web_preview() {
    let stored = std::fs::read_to_string(FIXTURE).unwrap();
    assert_eq!(stored, cases());
}

#[test]
#[ignore = "writes the shared cases"]
fn writes_the_shared_cases() {
    std::fs::write(FIXTURE, cases()).unwrap();
}

#[test]
fn shows_what_is_under_the_magnifier_twice_as_large() {
    let (width, height) = (200, 100);
    let mut pixels = vec![0; width * height * 3];
    // A white square of 10 pixels in the middle.
    for y in 45..55 {
        for x in 95..105 {
            pixels[(y * width + x) * 3..][..3].fill(255);
        }
    }
    let loupe = Loupe {
        x: 0.5,
        y: 0.5,
        radius: 0.1,
    };
    let place = Place::whole(width as f64, height as f64);
    magnify(&mut pixels, 3, width, &[loupe], &place);

    let white = |x: usize, y: usize| pixels[(y * width + x) * 3] > 127;
    assert_eq!((80..120).filter(|x| white(*x, 50)).count(), 20);
    assert!(!white(100, 25) && !white(75, 50));
}

/// A mark near the top left of the photo has to stay on the same spot of it through every edit.
#[test]
fn keeps_a_mark_on_its_place_in_the_photo_through_crop_turns_and_size() {
    let (width, height) = (400, 200);
    let mut photo = vec![0; width * height * 3];
    let mut ink = CLEAR.repeat(200 * 100);
    for y in 20..40 {
        for x in 60..100 {
            photo[(y * width + x) * 3 + 2] = 255;
        }
    }
    // The client's picture is half as large.
    for y in 10..20 {
        for x in 30..50 {
            ink[(y * 200 + x) * 4..][..4].copy_from_slice(&RED);
        }
    }
    let bitmap = decode(&png(&photo, width as i32, height as i32, 3));
    let crop = Crop {
        left: 40,
        top: 10,
        width: 300,
        height: 150,
    };
    for (crop, steps, size, degrees) in [
        (None, vec![], None, 0.0),
        (None, vec![], Some(100), 0.0),
        (Some(crop), vec![], None, 0.0),
        (Some(crop), vec![Step::Rotate90], Some(120), 0.0),
        (
            None,
            vec![Step::MirrorHorizontal, Step::Rotate270],
            None,
            0.0,
        ),
        (None, vec![Step::MirrorVertical], None, -9.0),
    ] {
        let transform = transform(crop, steps, size);
        let turned = if degrees == 0.0 {
            bitmap.clone()
        } else {
            bitmap.straightened(degrees).unwrap()
        };
        let adjust = Adjust::default();
        let (before, across, _) = turned
            .rgba_adjusted(&transform, &adjust, Drawings::default())
            .unwrap();
        let job = MarkupJob {
            bends: vec![],
            loupes: vec![],
            highlight: None,
            ink: Some(png(&ink, 200, 100, 4)),
            straighten: degrees,
        };
        let drawings = Drawings {
            markup: Some(&job),
            ..Drawings::default()
        };
        let (after, ..) = turned.rgba_adjusted(&transform, &adjust, drawings).unwrap();

        let (before, after) = (before.as_chunks::<4>().0, after.as_chunks::<4>().0);
        let count = before.iter().filter(|p| p[2] > 128).count() as i32;
        let red = after.iter().filter(|p| p[0] > 128).count() as i32;
        let wrong = before
            .iter()
            .zip(after)
            .filter(|(before, after)| (before[2] > 128) != (after[0] > 128))
            .count() as i32;
        assert!(count > 40, "{transform:?} at {across}");
        // Half a pixel along the edges may fall to either side.
        assert!(
            (count - red).abs() * 8 < count && wrong * 5 < count,
            "{transform:?}"
        );
    }
}

#[test]
fn draws_over_the_colors_and_leaves_the_rest_of_the_photo_alone() {
    let bitmap = decode(&png(&[90, 160, 40].repeat(40 * 20), 40, 20, 3));
    let mono = Adjust {
        saturation: -100.0,
        ..Adjust::default()
    };
    let ink: Vec<u8> = (0..40 * 20)
        .flat_map(|i| if i % 40 < 20 { RED } else { CLEAR })
        .collect();
    let job = MarkupJob {
        bends: vec![],
        loupes: vec![],
        highlight: None,
        ink: Some(png(&ink, 40, 20, 4)),
        straighten: 0.0,
    };
    let drawings = Drawings {
        markup: Some(&job),
        ..Drawings::default()
    };
    let whole = transform(None, vec![], None);
    let (pixels, ..) = bitmap.rgba_adjusted(&whole, &mono, drawings).unwrap();
    let (untouched, ..) = bitmap
        .rgba_adjusted(&whole, &mono, Drawings::default())
        .unwrap();

    near(pixel(&pixels, 40, 5, 10), RED);
    assert_eq!(pixel(&pixels, 40, 30, 10), pixel(&untouched, 40, 30, 10));
}

fn layer(pixel: [u8; 4]) -> Layer {
    Layer {
        data: pixel.repeat(4),
        width: 2,
        height: 2,
    }
}

#[test]
fn a_highlighter_darkens_and_keeps_black_black() {
    let place = Place::whole(4.0, 4.0);
    // Yellow at half its strength, multiplied by its alpha.
    let yellow = layer([128, 128, 0, 128]);
    let marked = |value: u8| {
        let mut pixels = vec![value; 4 * 4 * 3];
        lay(&mut pixels, 3, 4, &yellow, &place, Blend::Multiply);
        let at = (4 + 1) * 3;
        [pixels[at], pixels[at + 1], pixels[at + 2]]
    };
    assert_eq!(marked(0), [0, 0, 0]);
    let [red, green, blue] = marked(255);
    assert!(red >= 254 && green >= 254 && blue.abs_diff(127) <= 1);
}

#[test]
fn draws_on_the_transparent_parts_of_a_photo() {
    let place = Place::whole(4.0, 4.0);
    let mut pixels = [10, 20, 30, 0].repeat(16);
    lay(
        &mut pixels,
        4,
        4,
        &layer([64, 0, 0, 128]),
        &place,
        Blend::Over,
    );
    // The color is no longer multiplied by its alpha, and nothing of what was under it shows.
    near(pixel(&pixels, 4, 1, 1), [128, 0, 0, 128]);

    let mut pixels = [10, 20, 30, 0].repeat(16);
    lay(
        &mut pixels,
        4,
        4,
        &layer([64, 0, 0, 128]),
        &place,
        Blend::Multiply,
    );
    assert_eq!(pixels[(4 + 1) * 4 + 3], 0);
}
