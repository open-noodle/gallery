//! Gallery: what the fork's features need from libvips beyond upstream's image pipeline.

use napi_derive::napi;
use rs_vips::enums::{BandFormat, Extend, Intent, Interpretation, Kernel};
use rs_vips::voption::{Setter, VOption};
use rs_vips::{VipsImage as Image, VipsInterpolate};

use crate::bend::{self, Bend};
use crate::colour::{self, Encoding, Profile};
use crate::image::{Bitmap, Decode, Fit, Step, Transform};
use crate::io::{Encode, Source};
use crate::markup::{self, Blend, Layer, Loupe};
use crate::portrait::{Depth, Place, Portrait};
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
///
/// The other values have no CSS function. They run around those four, on the same encoded values, and the web editor
/// previews them with the same arithmetic in `adjustPixels` (image-adjust.ts): vibrance after saturation, then warmth
/// and tint, shadows and highlights, fade and the vignette after contrast. Zero leaves the pixels alone, so an
/// adjustment stored before they existed renders as it always did. `tests/fixtures/image_adjust.csv` pins both sides.
#[napi(object)]
#[derive(Clone, Copy, Debug, Default)]
pub struct Adjust {
    pub exposure: f64,
    pub contrast: f64,
    pub saturation: f64,
    pub invert: bool,
    pub highlights: f64,
    pub shadows: f64,
    pub warmth: f64,
    pub tint: f64,
    pub vibrance: f64,
    /// 0 to 100; the others are -100 to 100.
    pub fade: f64,
    /// Above zero darkens the corners, below lightens them.
    pub vignette: f64,
}

/// The luminance weights of the CSS filters.
const LUMA: [f64; 3] = [0.213, 0.715, 0.072];
/// The peak of `v * (1 - v)^3`, so the shadow and highlight curves reach their full height.
const CURVE_PEAK: f64 = 27.0 / 256.0;

impl Adjust {
    /// What warmth and tint multiply each channel by.
    fn gains(&self) -> [f64; 3] {
        let (warmth, tint) = (self.warmth / 100.0, self.tint / 100.0);
        [
            (1.0 + 0.2 * warmth) * (1.0 + 0.075 * tint),
            1.0 - 0.15 * tint,
            (1.0 - 0.2 * warmth) * (1.0 + 0.075 * tint),
        ]
    }

    /// Everything that looks at one channel only.
    fn tone(&self, value: f64, gain: f64) -> f64 {
        let brightness = 1.0 + self.exposure / 100.0;
        let contrast = 1.0 + self.contrast / 100.0;
        let mut value = if self.invert { 1.0 - value } else { value };
        value = (value * brightness).clamp(0.0, 1.0);
        value = ((value - 0.5) * contrast + 0.5).clamp(0.0, 1.0);
        value = (value * gain).clamp(0.0, 1.0);
        // Lifting shadows and pulling highlights down has twice the reach of the opposite, which would otherwise
        // flatten the darkest or brightest tones into one.
        let (shadows, highlights) = (self.shadows / 100.0, self.highlights / 100.0);
        let shadows = shadows * if shadows > 0.0 { 0.2 } else { 0.1 };
        let highlights = highlights * if highlights < 0.0 { 0.2 } else { 0.1 };
        let rest = 1.0 - value;
        value += (shadows * value * rest * rest * rest + highlights * value * value * value * rest)
            / CURVE_PEAK;
        let fade = self.fade / 100.0;
        (value * (1.0 - 0.25 * fade) + 0.12 * fade).clamp(0.0, 1.0)
    }

    /// Nearly grey colours change most, strong ones least.
    fn vibrant(&self, rgb: [f64; 3]) -> [f64; 3] {
        let chroma = rgb[0].max(rgb[1]).max(rgb[2]) - rgb[0].min(rgb[1]).min(rgb[2]);
        let luma = LUMA[0] * rgb[0] + LUMA[1] * rgb[1] + LUMA[2] * rgb[2];
        let amount = 1.0 + self.vibrance / 100.0 * (1.0 - chroma);
        rgb.map(|value| (luma + (value - luma) * amount).clamp(0.0, 1.0))
    }

    /// How far the vignette reaches at `position` of `length`, squared: 0 in the middle, 0.5 at the edge.
    fn reach(position: usize, length: usize) -> f64 {
        let offset = (position as f64 + 0.5) / length as f64 * 2.0 - 1.0;
        offset * offset / 2.0
    }

    /// Pixels of three or four bands in rows of `width`; alpha is left as it is.
    pub fn apply(&self, pixels: &mut [u8], bands: usize, width: usize) {
        let gains = self.gains();
        let code = |value: f64| (value * 255.0).round() as u8;
        let table: [[f64; 256]; 3] = std::array::from_fn(|band| {
            std::array::from_fn(|code| self.tone(code as f64 / 255.0, gains[band]))
        });
        let mixes = self.saturation != 0.0 || self.vibrance != 0.0;
        let height = pixels.len() / bands / width;
        let vignette = self.vignette / 100.0 * 0.8;
        let s = 1.0 + self.saturation / 100.0;
        // https://www.w3.org/TR/filter-effects-1/#saturateEquivalent
        let matrix = [
            [0.213 + 0.787 * s, 0.715 - 0.715 * s, 0.072 - 0.072 * s],
            [0.213 - 0.213 * s, 0.715 + 0.285 * s, 0.072 - 0.072 * s],
            [0.213 - 0.213 * s, 0.715 - 0.715 * s, 0.072 + 0.928 * s],
        ];
        for (y, row) in pixels.chunks_exact_mut(bands * width).enumerate() {
            let down = Self::reach(y, height);
            for (x, pixel) in row.chunks_exact_mut(bands).enumerate() {
                let codes = [pixel[0], pixel[1], pixel[2]];
                let mut rgb: [f64; 3] = if mixes {
                    let rgb = codes.map(|value| f64::from(value) / 255.0);
                    let mut mixed = matrix.map(|row| {
                        let sum: f64 = row.iter().zip(&rgb).map(|(w, value)| w * value).sum();
                        sum.clamp(0.0, 1.0)
                    });
                    if self.vibrance != 0.0 {
                        mixed = self.vibrant(mixed);
                    }
                    std::array::from_fn(|band| self.tone(mixed[band], gains[band]))
                } else {
                    std::array::from_fn(|band| table[band][usize::from(codes[band])])
                };
                if vignette != 0.0 {
                    let reach = down + Self::reach(x, width);
                    let amount = vignette * reach * reach;
                    rgb = rgb.map(|value| {
                        if amount > 0.0 {
                            value * (1.0 - amount)
                        } else {
                            value - (1.0 - value) * amount
                        }
                    });
                }
                for (value, rgb) in pixel.iter_mut().zip(rgb) {
                    *value = code(rgb);
                }
            }
        }
    }
}

/// Turns points about the middle of a picture by `degrees`, clockwise, and enlarges them just enough that the turned
/// picture still fills its own frame. `x' = x * cos - y * sin`, `y' = x * sin + y * cos`, from the middle.
///
/// The server moves face boxes and text with the same numbers (`straightenPoints` in
/// server/src/gallery/utils/straighten.ts) and the web editor previews them (web/src/lib/gallery/edit/straighten.ts).
/// `tests/fixtures/straighten.csv` pins all three.
pub fn straighten_factors(width: f64, height: f64, degrees: f64) -> (f64, f64) {
    let (sin, cos) = degrees.to_radians().sin_cos();
    let zoom = cos + (width / height).max(height / width) * sin.abs();
    (zoom * cos, zoom * sin)
}

/// The Portrait tab's part of an adjustment, with what it is drawn from.
pub struct PortraitJob {
    pub portrait: Portrait,
    /// The depth map of the photo as it was taken, in any format libvips reads.
    pub depth: Vec<u8>,
    /// How far the picture was straightened before it came here.
    pub straighten: f64,
}

/// What the Markup tab draws, over the whole photo as it was taken.
pub struct MarkupJob {
    pub bends: Vec<Bend>,
    pub loupes: Vec<Loupe>,
    /// PNG files the client drew: the highlighter, and everything else.
    pub highlight: Option<Vec<u8>>,
    pub ink: Option<Vec<u8>>,
    /// How far the picture was straightened before it came here.
    pub straighten: f64,
}

/// What an adjustment draws besides its colors.
#[derive(Clone, Copy, Default)]
pub struct Drawings<'a> {
    pub portrait: Option<&'a PortraitJob>,
    pub markup: Option<&'a MarkupJob>,
}

/// A client's drawing, shrunk to about the size it is shown at: a thin line would break up otherwise.
fn layer(png: &[u8], long_edge: f64) -> Result<Layer> {
    let image = Image::pngload_buffer(png)?.colourspace(Interpretation::Srgb)?;
    let image = if image.hasalpha() {
        image
    } else {
        image.addalpha()?
    };
    let mut image = image.cast(BandFormat::Uchar)?.premultiply()?;
    let scale = long_edge / f64::from(image.get_width().max(image.get_height()));
    if scale < 1.0 {
        image =
            image.resize_with_opts(scale, VOption::new().set("kernel", Kernel::Linear as i32))?;
    }
    // Casting cuts the fraction off.
    let image = image.linear(&[1.0], &[0.5])?.cast(BandFormat::Uchar)?;
    Ok(Layer {
        data: vips::read(&image)?,
        width: image.get_width() as usize,
        height: image.get_height() as usize,
    })
}

/// Where the pixels of `transform`'s output are in the photo of `width` by `height`, before it was straightened.
pub fn place_of(transform: &Transform, width: f64, height: f64, degrees: f64) -> Place {
    let crop = transform.crop.as_ref();
    let (cos, sin) = straighten_factors(width, height, degrees);
    let size = cos * cos + sin * sin;
    let find = |x: f64, y: f64| {
        let (mut x, mut y) = (x, y);
        for step in transform.steps.iter().rev() {
            (x, y) = match step {
                Step::Rotate90 => (y, 1.0 - x),
                Step::Rotate180 => (1.0 - x, 1.0 - y),
                Step::Rotate270 => (1.0 - y, x),
                Step::MirrorHorizontal => (1.0 - x, y),
                Step::MirrorVertical => (x, 1.0 - y),
            };
        }
        if let Some(crop) = crop {
            x = (f64::from(crop.left) + x * f64::from(crop.width)) / width;
            y = (f64::from(crop.top) + y * f64::from(crop.height)) / height;
        }
        let (dx, dy) = ((x - 0.5) * width, (y - 0.5) * height);
        (
            (cos * dx + sin * dy) / size / width + 0.5,
            (cos * dy - sin * dx) / size / height + 0.5,
        )
    };
    let (origin, right, down) = (find(0.0, 0.0), find(1.0, 0.0), find(0.0, 1.0));
    Place {
        matrix: [
            right.0 - origin.0,
            down.0 - origin.0,
            origin.0,
            right.1 - origin.1,
            down.1 - origin.1,
            origin.1,
        ],
        width,
        height,
    }
}

impl Bitmap {
    /// The picture straightened by `degrees`, at its own size. It comes before the crop, so a crop means the same place
    /// in the frame whether the picture was straightened or not.
    pub fn straightened(&self, degrees: f64) -> Result<Self> {
        self.map(|linear| {
            linear.map(|image| {
                let (width, height) = (image.get_width(), image.get_height());
                let (cos, sin) = straighten_factors(f64::from(width), f64::from(height), degrees);
                // A whole coordinate is the middle of a pixel.
                let (x, y) = (f64::from(width - 1) / 2.0, f64::from(height - 1) / 2.0);
                let interpolate = VipsInterpolate::new_from_name("bicubic")?;
                let has_alpha = image.hasalpha();
                let image = if has_alpha {
                    image.premultiply()?
                } else {
                    image
                };
                let turned = image.affine_with_opts(
                    &[cos, -sin, sin, cos],
                    VOption::new()
                        .set("interpolate", &interpolate)
                        .set("oarea", &[0, 0, width, height][..])
                        .set("idx", -x)
                        .set("idy", -y)
                        .set("odx", x)
                        .set("ody", y)
                        .set("premultiplied", true)
                        .set("extend", Extend::Copy as i32),
                )?;
                let turned = if has_alpha {
                    turned.unpremultiply()?
                } else {
                    turned
                };
                // Every output is drawn from it, so it is turned once.
                Ok(turned.copy_memory()?)
            })
        })
    }

    fn adjusted(
        &self,
        transform: &Transform,
        adjust: &Adjust,
        drawings: Drawings,
    ) -> Result<Image> {
        let image = self.output(transform, None)?;
        let bands = image.get_bands();
        let mut pixels = vips::read::<u8>(&image)?;
        if let Some(job) = drawings.portrait {
            let map = Image::new_from_buffer(&job.depth, "")?
                .extract_band(0)?
                .cast(BandFormat::Uchar)?;
            let depth = Depth {
                data: vips::read(&map)?,
                width: map.get_width() as usize,
                height: map.get_height() as usize,
            };
            let (width, height) = (f64::from(self.width()), f64::from(self.height()));
            let place = place_of(transform, width, height, job.straighten);
            let width = image.get_width() as usize;
            job.portrait
                .apply(&mut pixels, bands as usize, width, &depth, &place);
        }
        adjust.apply(&mut pixels, bands as usize, image.get_width() as usize);
        if let Some(job) = drawings.markup {
            let (width, height) = (f64::from(self.width()), f64::from(self.height()));
            let place = place_of(transform, width, height, job.straighten);
            let (bands, width) = (bands as usize, image.get_width() as usize);
            bend::bend(&mut pixels, bands, width, &job.bends, &place);
            markup::magnify(&mut pixels, bands, width, &job.loupes, &place);
            for (png, blend) in [(&job.highlight, Blend::Multiply), (&job.ink, Blend::Over)] {
                if let Some(png) = png {
                    let layer = layer(png, place.long_edge(width))?;
                    markup::lay(&mut pixels, bands, width, &layer, &place, blend);
                }
            }
        }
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
        drawings: Drawings,
        encode: Encode,
        path: &str,
    ) -> Result<()> {
        encode.save(&self.adjusted(transform, adjust, drawings)?, path)
    }

    pub fn rgba_adjusted(
        &self,
        transform: &Transform,
        adjust: &Adjust,
        drawings: Drawings,
    ) -> Result<(Vec<u8>, u32, u32)> {
        let mut image = self.adjusted(transform, adjust, drawings)?;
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
    if !Encoding::of(&image)?.is_pq() {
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
