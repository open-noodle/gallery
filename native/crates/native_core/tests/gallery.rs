#![cfg(feature = "server")]

use native_core::colour::Profile;
use native_core::gallery::{Adjust, FaceBox, grey_face, grey_within};
use native_core::image::{Bitmap, Crop, Decode, Fit, Transform};
use native_core::io::{Effort, Encode, Format, Source};
use native_core::vips;
use rs_vips::VipsImage as Image;
use rs_vips::enums::BandFormat;

fn adjusted(pixel: &[u8], adjust: Adjust) -> Vec<u8> {
    let mut pixel = pixel.to_vec();
    let bands = pixel.len();
    adjust.apply(&mut pixel, bands);
    pixel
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
    let (pixels, width, height) = bitmap.rgba_adjusted(&transform, &adjust).unwrap();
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
    let (pixels, ..) = bitmap.rgba_adjusted(&transform(), &invert).unwrap();
    near(&pixels[..4], &[155, 205, 55, 128]);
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
        .save_adjusted(&transform(), &adjust, encode, path.to_str().unwrap())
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
