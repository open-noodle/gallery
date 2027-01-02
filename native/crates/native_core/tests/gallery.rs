#![cfg(feature = "server")]

use native_core::colour::Profile;
use native_core::gallery::{
    Adjust, Drawings, FaceBox, PortraitJob, grey_face, grey_within, straighten_factors,
};
use native_core::image::{Bitmap, Crop, Decode, Fit, Transform};
use native_core::io::{Effort, Encode, Format, Source};
use native_core::portrait::{Light, Portrait};
use native_core::vips;
use rs_vips::VipsImage as Image;
use rs_vips::enums::BandFormat;

fn adjusted(pixel: &[u8], adjust: Adjust) -> Vec<u8> {
    let mut pixel = pixel.to_vec();
    let bands = pixel.len();
    adjust.apply(&mut pixel, bands, 1);
    pixel
}

/// `web/src/lib/gallery/edit/image-adjust.gallery.spec.ts` reads the same file, so the web preview and the saved
/// photo cannot drift apart. Each row is an adjustment, then a picture and the pixels it becomes.
#[test]
fn renders_the_cases_shared_with_the_web_preview() {
    let cases = include_str!("fixtures/image_adjust.csv");
    let mut count = 0;
    for line in cases.lines().filter(|line| !line.starts_with('#')) {
        let cells: Vec<&str> = line.split(',').collect();
        let number = |index: usize| cells[index].parse::<f64>().unwrap();
        let bytes = |index: usize| -> Vec<u8> {
            cells[index]
                .split(' ')
                .map(|value| value.parse().unwrap())
                .collect()
        };
        let adjust = Adjust {
            exposure: number(1),
            contrast: number(2),
            saturation: number(3),
            invert: number(4) != 0.0,
            highlights: number(5),
            shadows: number(6),
            warmth: number(7),
            tint: number(8),
            vibrance: number(9),
            fade: number(10),
            vignette: number(11),
        };
        let mut pixels = bytes(13);
        adjust.apply(&mut pixels, 3, number(12) as usize);
        assert_eq!(pixels, bytes(14), "{}", cells[0]);
        count += 1;
    }
    assert!(count > 20, "{count} cases");
}

/// Dragging one slider must never swap two tones, or a smooth sky gets rings.
#[test]
fn keeps_the_order_of_tones_at_both_ends_of_every_curve() {
    for shadows in [-100.0, 0.0, 100.0] {
        for highlights in [-100.0, 0.0, 100.0] {
            for fade in [0.0, 100.0] {
                let adjust = Adjust {
                    shadows,
                    highlights,
                    fade,
                    ..Adjust::default()
                };
                let mut ramp: Vec<u8> = (0..=255u8).flat_map(|v| [v; 3]).collect();
                adjust.apply(&mut ramp, 3, 256);
                assert!(ramp.windows(4).all(|v| v[0] <= v[3]), "{adjust:?}");
            }
        }
    }
}

#[test]
fn applies_exposure_as_css_brightness() {
    let adjust = Adjust {
        exposure: 50.0,
        ..Adjust::default()
    };
    assert_eq!(adjusted(&[50, 100, 150], adjust), [75, 150, 225]);
}

#[test]
fn pivots_contrast_around_mid_grey() {
    let adjust = Adjust {
        contrast: 50.0,
        ..Adjust::default()
    };
    assert_eq!(adjusted(&[200, 200, 200], adjust), [236, 236, 236]);
}

// Measured in Chromium: brightness(2) contrast(0.5) turns red 199 into 191. Folding both into one linear map gives 255.
#[test]
fn clamps_after_exposure_before_contrast() {
    let adjust = Adjust {
        exposure: 100.0,
        contrast: -50.0,
        ..Adjust::default()
    };
    assert_eq!(adjusted(&[199, 80, 40], adjust), [191, 144, 104]);
}

// Chromium rendered saturate(0.5) invert(1) brightness(1.2) contrast(1.3) of these pixels like this.
#[test]
fn matches_the_browser_preview_for_a_combined_edit() {
    let adjust = Adjust {
        saturation: -50.0,
        invert: true,
        exposure: 20.0,
        contrast: 30.0,
        ..Adjust::default()
    };
    assert_eq!(adjusted(&[199, 80, 40], adjust), [124, 217, 248]);
    assert_eq!(adjusted(&[128, 128, 128], adjust), [160, 160, 160]);
}

#[test]
fn inverts_before_exposure() {
    let adjust = Adjust {
        invert: true,
        ..Adjust::default()
    };
    assert_eq!(adjusted(&[50, 50, 50], adjust), [205, 205, 205]);
    let adjust = Adjust {
        exposure: -40.0,
        ..adjust
    };
    assert_eq!(adjusted(&[50, 50, 50], adjust), [123, 123, 123]);
}

#[test]
fn desaturates_with_the_css_luminance_weights() {
    let adjust = Adjust {
        saturation: -100.0,
        ..Adjust::default()
    };
    assert_eq!(adjusted(&[200, 80, 40], adjust), [103, 103, 103]);
    let adjust = Adjust {
        invert: true,
        ..adjust
    };
    assert_eq!(adjusted(&[200, 80, 40], adjust), [152, 152, 152]);
}

#[test]
fn leaves_straight_alpha_untouched() {
    let invert = Adjust {
        invert: true,
        ..Adjust::default()
    };
    assert_eq!(adjusted(&[100, 50, 200, 128], invert), [155, 205, 55, 128]);
    let desaturate = Adjust {
        saturation: -100.0,
        ..Adjust::default()
    };
    assert_eq!(
        adjusted(&[100, 50, 200, 128], desaturate),
        [71, 71, 71, 128]
    );
}

fn png(pixels: &[u8], width: i32, height: i32, bands: i32) -> Vec<u8> {
    vips::init().unwrap();
    Image::new_from_memory_copy(pixels, width, height, bands, BandFormat::Uchar)
        .unwrap()
        .write_to_buffer(".png")
        .unwrap()
}

fn solid(pixel: &[u8], width: i32, height: i32) -> Vec<u8> {
    let pixels = pixel.repeat((width * height) as usize);
    png(&pixels, width, height, pixel.len() as i32)
}

fn decode(png: &[u8], profile: Profile) -> Bitmap {
    let options = Decode {
        profile,
        strict: true,
        orientation: None,
        size: None,
    };
    Bitmap::decode(Source::Buffer(png), &options).unwrap()
}

fn transform() -> Transform {
    Transform {
        crop: None,
        steps: vec![],
        size: None,
        fit: Fit::Outside,
    }
}

fn near(actual: &[u8], expected: &[u8]) {
    for (actual, expected) in actual.iter().zip(expected) {
        assert!(
            actual.abs_diff(*expected) <= 1,
            "{actual} is not {expected}"
        );
    }
}

#[test]
fn adjusts_after_cropping_and_resizing() {
    let bitmap = decode(&solid(&[100, 100, 100], 20, 10), Profile::Srgb);
    let transform = Transform {
        crop: Some(Crop {
            left: 0,
            top: 0,
            width: 8,
            height: 6,
        }),
        size: Some(3),
        ..transform()
    };
    let adjust = Adjust {
        exposure: 50.0,
        ..Adjust::default()
    };
    let (pixels, width, height) = bitmap
        .rgba_adjusted(&transform, &adjust, Drawings::default())
        .unwrap();
    assert_eq!((width, height), (4, 3));
    near(&pixels[..4], &[150, 150, 150, 255]);
}

#[test]
fn keeps_semi_transparent_pixels_straight() {
    let bitmap = decode(&solid(&[100, 50, 200, 128], 10, 10), Profile::Srgb);
    let invert = Adjust {
        invert: true,
        ..Adjust::default()
    };
    let (pixels, ..) = bitmap
        .rgba_adjusted(&transform(), &invert, Drawings::default())
        .unwrap();
    near(&pixels[..4], &[155, 205, 55, 128]);
}

/// The depth map is small and of the photo as it was taken; the crop keeps only its right half, which is far away.
#[test]
fn lights_a_crop_by_the_depth_of_the_whole_photo() {
    let bitmap = decode(&solid(&[120, 110, 100], 400, 200), Profile::Srgb);
    let map: Vec<u8> = (0..20 * 10)
        .map(|i| if i % 20 < 10 { 230 } else { 20 })
        .collect();
    let job = PortraitJob {
        portrait: Portrait {
            focus: 90.0,
            light: Light::Stage,
            light_strength: 100.0,
            light_x: 0.25,
            light_y: 0.5,
            light_size: 0.3,
            ..Portrait::default()
        },
        depth: png(&map, 20, 10, 1),
        straighten: 0.0,
    };
    let crop = |left| Transform {
        crop: Some(Crop {
            left,
            top: 0,
            width: 200,
            height: 200,
        }),
        size: Some(100),
        ..transform()
    };
    // An exposure on top: colors come after the light.
    let adjust = Adjust {
        exposure: 50.0,
        ..Adjust::default()
    };
    let middle = |left| {
        let drawings = Drawings {
            portrait: Some(&job),
            markup: None,
        };
        let (pixels, width, height) = bitmap
            .rgba_adjusted(&crop(left), &adjust, drawings)
            .unwrap();
        assert_eq!((width, height), (100, 100));
        pixels[(50 * 100 + 50) * 4]
    };
    assert_eq!(middle(0), 255);
    assert!(middle(200) < 12);
}

#[test]
fn saves_with_the_profile_it_was_decoded_to() {
    let bitmap = decode(&solid(&[200, 200, 200], 16, 16), Profile::P3);
    let encode = Encode {
        format: Format::Jpeg,
        quality: 95,
        progressive: false,
        effort: Effort::Medium,
        decoding_tier: 0,
    };
    let adjust = Adjust {
        contrast: 50.0,
        ..Adjust::default()
    };
    let path = std::env::temp_dir().join("gallery-adjusted-p3.jpeg");
    bitmap
        .save_adjusted(
            &transform(),
            &adjust,
            Drawings::default(),
            encode,
            path.to_str().unwrap(),
        )
        .unwrap();
    let saved = Image::new_from_file(&path).unwrap();
    assert_ne!(saved.get_typeof("icc-profile-data").unwrap(), 0);
    near(&vips::read::<u8>(&saved).unwrap()[..3], &[236, 236, 236]);
}

#[test]
fn shrinks_grey_to_the_long_edge_and_never_enlarges() {
    let path = std::env::temp_dir().join("gallery-grey-within.png");
    std::fs::write(&path, solid(&[255, 255, 255], 400, 200)).unwrap();
    let grey = grey_within(path.to_str().unwrap(), 100).unwrap();
    assert_eq!((grey.width, grey.height), (100, 50));
    assert_eq!(grey.data.len(), 100 * 50);
    assert_eq!(grey.data[0], 255);
    let grey = grey_within(path.to_str().unwrap(), 512).unwrap();
    assert_eq!((grey.width, grey.height), (400, 200));
}

#[test]
fn flattens_grey_onto_black() {
    let path = std::env::temp_dir().join("gallery-grey-flat.png");
    std::fs::write(&path, solid(&[255, 255, 255, 0], 8, 8)).unwrap();
    let grey = grey_within(path.to_str().unwrap(), 8).unwrap();
    assert_eq!(grey.data, vec![0; 64]);
}

#[test]
fn scales_and_clamps_the_face_box() {
    // The right half is white.
    let pixels: Vec<u8> = (0..100 * 60)
        .flat_map(|i| if i % 100 < 50 { [0; 3] } else { [255; 3] })
        .collect();
    let path = std::env::temp_dir().join("gallery-grey-face.png");
    std::fs::write(&path, png(&pixels, 100, 60, 3)).unwrap();
    let face = FaceBox {
        x1: 120.0,
        y1: 20.0,
        x2: 400.0,
        y2: 80.0,
        source_width: 200.0,
        source_height: 120.0,
    };
    let grey = grey_face(path.to_str().unwrap(), &face, 16).unwrap();
    assert_eq!((grey.width, grey.height), (16, 16));
    assert_eq!(grey.data, vec![255; 256]);
}

#[test]
fn straightens_by_the_numbers_shared_with_the_server_and_the_web() {
    let cases = include_str!("fixtures/straighten.csv");
    let mut count = 0;
    for line in cases.lines().filter(|line| !line.starts_with('#')) {
        let cells: Vec<f64> = line.split(',').map(|cell| cell.parse().unwrap()).collect();
        let (width, height) = (cells[0], cells[1]);
        let (cos, sin) = straighten_factors(width, height, cells[2]);
        let (x, y) = (cells[3] - width / 2.0, cells[4] - height / 2.0);
        let moved = (
            x * cos - y * sin + width / 2.0,
            x * sin + y * cos + height / 2.0,
        );
        assert!((moved.0 - cells[5]).abs() < 1e-4, "{line}");
        assert!((moved.1 - cells[6]).abs() < 1e-4, "{line}");
        count += 1;
    }
    assert!(count > 20, "{count} cases");
}

/// A white picture with a black square around one point.
fn marked(width: usize, height: usize, x: usize, y: usize) -> Vec<u8> {
    let pixels: Vec<u8> = (0..width * height)
        .flat_map(|i| {
            let (dx, dy) = ((i % width).abs_diff(x), (i / width).abs_diff(y));
            [if dx <= 8 && dy <= 8 { 0 } else { 255 }; 3]
        })
        .collect();
    png(&pixels, width as i32, height as i32, 3)
}

#[test]
fn straightens_clockwise_about_the_middle_and_fills_the_frame() {
    for degrees in [10.0, -10.0, 45.0] {
        let bitmap = decode(&marked(400, 300, 250, 120), Profile::Srgb)
            .straightened(degrees)
            .unwrap();
        assert_eq!((bitmap.width(), bitmap.height()), (400, 300));
        let (pixels, width, height) = bitmap.rgba(&transform()).unwrap();
        assert_eq!((width, height), (400, 300));
        let at = |x: usize, y: usize| pixels[(y * 400 + x) * 4];
        let (cos, sin) = straighten_factors(400.0, 300.0, degrees);
        let x = (50.0 * cos + 30.0 * sin + 200.0).round() as usize;
        let y = (50.0 * sin - 30.0 * cos + 150.0).round() as usize;
        assert!(at(x, y) < 10, "{degrees}: {}", at(x, y));
        // Not the mirrored turn, and no empty corners.
        for (x, y) in [(0, 0), (399, 0), (0, 299), (399, 299)] {
            assert!(at(x, y) > 250, "{degrees}: corner {x} {y}");
        }
    }
}

#[test]
fn a_crop_after_straightening_is_cut_from_the_straightened_picture() {
    let bitmap = decode(&marked(400, 300, 250, 120), Profile::Srgb)
        .straightened(10.0)
        .unwrap();
    let (cos, sin) = straighten_factors(400.0, 300.0, 10.0);
    let cut = Transform {
        crop: Some(Crop {
            left: (50.0 * cos + 30.0 * sin + 200.0) as u32 - 2,
            top: (50.0 * sin - 30.0 * cos + 150.0) as u32 - 2,
            width: 5,
            height: 5,
        }),
        ..transform()
    };
    let (pixels, ..) = bitmap.rgba(&cut).unwrap();
    assert!(pixels.chunks(4).all(|pixel| pixel[0] < 10));
}

#[test]
fn straightening_keeps_transparent_colours_out_of_opaque_ones() {
    // Opaque white beside fully transparent black.
    let pixels: Vec<u8> = (0..100 * 100)
        .flat_map(|i| if i % 100 < 50 { [255; 4] } else { [0; 4] })
        .collect();
    let bitmap = decode(&png(&pixels, 100, 100, 4), Profile::Srgb)
        .straightened(5.0)
        .unwrap();
    let (pixels, ..) = bitmap.rgba(&transform()).unwrap();
    for pixel in pixels.chunks(4).filter(|pixel| pixel[3] > 20) {
        assert!(pixel[0] > 245, "{pixel:?}");
    }
}
