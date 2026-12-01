//! Gallery: what the fork's features need from libvips beyond upstream's image pipeline.

use napi_derive::napi;
use rs_vips::VipsImage as Image;
use rs_vips::enums::{BandFormat, Intent, Interpretation, Kernel};
use rs_vips::voption::{Setter, VOption};

use crate::colour::{self, Colour, Profile};
use crate::image::{Bitmap, Decode, Fit, Transform};
use crate::io::{Encode, Source};
use crate::vips::{self, Result};

/// The Adjust panel's colour adjustment, applied to the encoded pixels of an already edited and resized image exactly
/// as the web editor previews it: the CSS filter list `saturate() invert() brightness() contrast()` built by
/// `imageAdjustFilter` in web/src/lib/gallery/edit/image-adjust.ts (keep the two in step), with the CSS Filter Effects
/// definitions (https://www.w3.org/TR/filter-effects-1/#ShorthandEquivalents). Invert runs before exposure and
/// contrast so that, on a scanned film negative, they act on the positive the user sees.
///
/// Each function clamps its output before the next one runs, as browsers do, so the steps cannot be folded into one
/// linear map. They are defined on encoded values and straight alpha, so this runs on the SDR output, never in linear
/// light; an adjusted image is always SDR.
#[napi(object)]
#[derive(Clone, Copy, Debug, Default)]
pub struct Adjust {
    pub exposure: f64,
    pub contrast: f64,
    pub saturation: f64,
    pub invert: bool,
}

impl Adjust {
    fn tone(&self, value: f64) -> u8 {
        let brightness = 1.0 + self.exposure / 100.0;
        let contrast = 1.0 + self.contrast / 100.0;
        let mut value = if self.invert { 1.0 - value } else { value };
        value = (value * brightness).clamp(0.0, 1.0);
        value = ((value - 0.5) * contrast + 0.5).clamp(0.0, 1.0);
        (value * 255.0).round() as u8
    }

    /// Pixels of three or four bands; alpha is left as it is.
    pub fn apply(&self, pixels: &mut [u8], bands: usize) {
        let table: [u8; 256] = std::array::from_fn(|code| self.tone(code as f64 / 255.0));
        let s = 1.0 + self.saturation / 100.0;
        // https://www.w3.org/TR/filter-effects-1/#saturateEquivalent
        let matrix = [
            [0.213 + 0.787 * s, 0.715 - 0.715 * s, 0.072 - 0.072 * s],
            [0.213 - 0.213 * s, 0.715 + 0.285 * s, 0.072 - 0.072 * s],
            [0.213 - 0.213 * s, 0.715 - 0.715 * s, 0.072 + 0.928 * s],
        ];
        for pixel in pixels.chunks_exact_mut(bands) {
            if self.saturation == 0.0 {
                for value in &mut pixel[..3] {
                    *value = table[usize::from(*value)];
                }
                continue;
            }
            let rgb = [pixel[0], pixel[1], pixel[2]].map(|value| f64::from(value) / 255.0);
            for (value, row) in pixel.iter_mut().zip(&matrix) {
                let saturated: f64 = row
                    .iter()
                    .zip(&rgb)
                    .map(|(weight, code)| weight * code)
                    .sum();
                *value = self.tone(saturated.clamp(0.0, 1.0));
            }
        }
    }
}

impl Bitmap {
    fn adjusted(&self, transform: &Transform, adjust: &Adjust) -> Result<Image> {
        let image = self.output(transform, None)?;
        let bands = image.get_bands();
        let mut pixels = vips::read::<u8>(&image)?;
        adjust.apply(&mut pixels, bands as usize);
        let mut adjusted = vips::owned(
            pixels,
            image.get_width(),
            image.get_height(),
            bands,
            BandFormat::Uchar,
        )?
        .copy_with_opts(VOption::new().set("interpretation", Interpretation::Srgb as i32))?;
        if image.get_typeof("icc-profile-data")? != 0 {
            adjusted.set_blob_copy("icc-profile-data", &image.get_blob("icc-profile-data")?)?;
        }
        Ok(adjusted)
    }

    pub fn save_adjusted(
        &self,
        transform: &Transform,
        adjust: &Adjust,
        encode: Encode,
        path: &str,
    ) -> Result<()> {
        encode.save(&self.adjusted(transform, adjust)?, path)
    }

    pub fn rgba_adjusted(
        &self,
        transform: &Transform,
        adjust: &Adjust,
    ) -> Result<(Vec<u8>, u32, u32)> {
        let mut image = self.adjusted(transform, adjust)?;
        if !image.hasalpha() {
            image = image.bandjoin_const(&[255.0])?;
        }
        let (width, height) = (image.get_width() as u32, image.get_height() as u32);
        Ok((vips::read(&image)?, width, height))
    }
}

/// One grey byte per pixel, for sharpness and exposure scoring.
pub struct Grey {
    pub data: Vec<u8>,
    pub width: u32,
    pub height: u32,
}

/// A face box in the coordinates of the image face detection saw, which may be another size than the file.
#[napi(object)]
#[derive(Clone, Copy, Debug)]
pub struct FaceBox {
    pub x1: f64,
    pub y1: f64,
    pub x2: f64,
    pub y2: f64,
    pub source_width: f64,
    pub source_height: f64,
}

fn load(path: &str, options: &str) -> Result<Image> {
    vips::init()?;
    Ok(Image::new_from_file(format!(
        "{path}[fail_on=error{options}]"
    ))?)
}

/// PQ codes are not an SDR grey, so an HDR image is scored tone-mapped, as it is shown on an SDR screen.
fn tone_mapped(image: Image, path: &str) -> Result<Image> {
    if !matches!(Colour::of(&image, Profile::Srgb)?, Colour::Pq) {
        return Ok(image);
    }
    let decode = Decode {
        profile: Profile::Srgb,
        strict: true,
        orientation: None,
        size: None,
    };
    let transform = Transform {
        crop: None,
        steps: vec![],
        size: None,
        fit: Fit::Inside,
    };
    let (data, width, height) = Bitmap::decode(Source::File(path), &decode)?.rgba(&transform)?;
    Ok(
        vips::owned(data, width as i32, height as i32, 4, BandFormat::Uchar)?
            .copy_with_opts(VOption::new().set("interpretation", Interpretation::Srgb as i32))?,
    )
}

/// Encoded grey flattened onto black. The scores are stored and compared across releases, so this keeps the order of
/// steps of the sharp pipeline they were first computed with.
fn grey(image: &Image) -> Result<Image> {
    let mut image = image.clone();
    if colour::cicp(&image)?.is_none() && image.get_typeof("icc-profile-data")? != 0 {
        let wide = matches!(
            image.get_interpretation()?,
            Interpretation::Rgb16 | Interpretation::Grey16
        );
        // As with sharp, an invalid profile is not an error.
        image = image
            .icc_transform_with_opts(
                if wide { "p3" } else { "srgb" },
                VOption::new()
                    .set("embedded", true)
                    .set("depth", if wide { 16 } else { 8 })
                    .set("intent", Intent::Perceptual as i32),
            )
            .unwrap_or(image);
    }
    if image.hasalpha() {
        image = image.flatten()?;
    }
    Ok(image.colourspace(Interpretation::BW)?)
}

fn resize(image: &Image, scale: f64, vscale: f64) -> Result<Image> {
    if scale == 1.0 && vscale == 1.0 {
        return Ok(image.clone());
    }
    Ok(image.resize_with_opts(
        scale,
        VOption::new()
            .set("vscale", vscale)
            .set("kernel", Kernel::Lanczos3 as i32),
    )?)
}

fn samples(image: &Image) -> Result<Grey> {
    let image = image.extract_band(0)?.cast(BandFormat::Uchar)?;
    Ok(Grey {
        data: vips::read(&image)?,
        width: image.get_width() as u32,
        height: image.get_height() as u32,
    })
}

/// The whole image, its long edge shrunk to at most `size`.
pub fn grey_within(path: &str, size: u32) -> Result<Grey> {
    let shrink = |image: &Image| {
        let long = image.get_width().max(image.get_height());
        (f64::from(long) / f64::from(size)).max(1.0)
    };
    let mut image = load(path, "")?;
    let first = shrink(&image);
    let loader = image.get_string("vips-loader").unwrap_or_default();
    if loader.starts_with("jpegload") {
        let mut factor = match first {
            first if first >= 8.0 => 8,
            first if first >= 4.0 => 4,
            first if first >= 2.0 => 2,
            _ => 1,
        };
        if factor > 1 && first as i32 == factor {
            factor /= 2;
        }
        if factor > 1 {
            image = load(path, &format!(",shrink={factor}"))?;
        }
    } else if loader.starts_with("webpload") && first > 1.0 {
        image = load(path, &format!(",scale={}", 1.0 / first))?;
    }
    let image = tone_mapped(image, path)?;
    let scale = 1.0 / shrink(&image);
    samples(&resize(&grey(&image)?, scale, scale)?)
}

/// The face in `size` x `size` pixels, whatever its proportions.
pub fn grey_face(path: &str, face: &FaceBox, size: u32) -> Result<Grey> {
    let image = tone_mapped(load(path, "")?.autorot()?, path)?;
    let (width, height) = (image.get_width(), image.get_height());
    let scale_x = f64::from(width) / face.source_width;
    let scale_y = f64::from(height) / face.source_height;
    let left = ((face.x1 * scale_x).floor() as i32).clamp(0, width - 1);
    let top = ((face.y1 * scale_y).floor() as i32).clamp(0, height - 1);
    let right = ((face.x2 * scale_x).ceil() as i32).max(left + 1).min(width);
    let bottom = ((face.y2 * scale_y).ceil() as i32).max(top + 1).min(height);
    let crop = grey(&image.extract_area(left, top, right - left, bottom - top)?)?;
    let size = f64::from(size);
    let scale = size / f64::from(right - left);
    samples(&resize(&crop, scale, size / f64::from(bottom - top))?)
}
