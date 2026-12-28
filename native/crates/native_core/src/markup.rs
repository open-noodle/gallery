//! Gallery: what the Markup tab draws on a photo, after the color adjustment, so a red arrow stays red in a black and
//! white photo.
//!
//! The client draws the lines, shapes and text, because only it has the fonts they were written in, and sends them as
//! transparent pictures over the whole untouched photo. They go through the photo's crop and turns here. A magnifier
//! shows the photo itself, so it is worked out here. The web editor previews it with the same arithmetic in
//! web/src/lib/gallery/edit/magnify.ts, and `tests/fixtures/magnify.csv` pins both.

use napi_derive::napi;

use crate::portrait::Place;

/// How much larger a magnifier shows what is under it.
const ZOOM: f64 = 2.0;

/// A round magnifier: its middle as parts of the untouched photo, and its radius as part of the photo's long edge.
#[napi(object)]
#[derive(Clone, Copy, Debug)]
pub struct Loupe {
    pub x: f64,
    pub y: f64,
    pub radius: f64,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Blend {
    /// Covers the photo, like a pen.
    Over,
    /// Darkens the photo, like a highlighter: what is written under it stays readable.
    Multiply,
}

/// A picture over the whole untouched photo: red, green and blue multiplied by the alpha, and the alpha.
pub struct Layer {
    pub data: Vec<u8>,
    pub width: usize,
    pub height: usize,
}

/// `values[at]` between the middles of the four nearest pixels. `at` finds nothing outside the picture.
pub(crate) fn between(x: f64, y: f64, at: impl Fn(i64, i64) -> f64) -> f64 {
    let (left, top) = (x.floor(), y.floor());
    let (across, down) = (x - left, y - top);
    let (left, top) = (left as i64, top as i64);
    (at(left, top) * (1.0 - across) + at(left + 1, top) * across) * (1.0 - down)
        + (at(left, top + 1) * (1.0 - across) + at(left + 1, top + 1) * across) * down
}

/// Draws the magnifiers one after the other, so one over another magnifies it too.
pub fn magnify(pixels: &mut [u8], bands: usize, width: usize, loupes: &[Loupe], place: &Place) {
    let height = pixels.len() / bands / width;
    let (last_x, last_y) = (width as i64 - 1, height as i64 - 1);
    for loupe in loupes {
        let Some((x, y)) = place.from_photo(loupe.x, loupe.y) else {
            continue;
        };
        let (x, y) = (x * width as f64, y * height as f64);
        let radius = loupe.radius * place.long_edge(width);
        let edge = |value: f64, end: usize| value.clamp(0.0, end as f64) as usize;
        let (top, bottom) = (
            edge((y - radius).floor(), height),
            edge((y + radius).ceil(), height),
        );
        let (left, right) = (
            edge((x - radius).floor(), width),
            edge((x + radius).ceil(), width),
        );
        let before = pixels.to_vec();
        for row in top..bottom {
            for column in left..right {
                let (dx, dy) = (column as f64 + 0.5 - x, row as f64 + 0.5 - y);
                if dx * dx + dy * dy >= radius * radius {
                    continue;
                }
                let (from_x, from_y) = (x + dx / ZOOM - 0.5, y + dy / ZOOM - 0.5);
                for band in 0..bands {
                    let value = between(from_x, from_y, |x, y| {
                        let (x, y) = (x.clamp(0, last_x) as usize, y.clamp(0, last_y) as usize);
                        f64::from(before[(y * width + x) * bands + band])
                    });
                    pixels[(row * width + column) * bands + band] = (value + 0.5).floor() as u8;
                }
            }
        }
    }
}

/// Puts `layer` on the picture, wherever the crop and turns took the photo under it.
pub fn lay(
    pixels: &mut [u8],
    bands: usize,
    width: usize,
    layer: &Layer,
    place: &Place,
    blend: Blend,
) {
    let height = pixels.len() / bands / width;
    let (last_x, last_y) = (layer.width as i64 - 1, layer.height as i64 - 1);
    let has_alpha = bands == 2 || bands == 4;
    let colors = if has_alpha { bands - 1 } else { bands };
    for (i, pixel) in pixels.chunks_exact_mut(bands).enumerate() {
        let (u, v) = place.to_photo(
            ((i % width) as f64 + 0.5) / width as f64,
            ((i / width) as f64 + 0.5) / height as f64,
        );
        let (x, y) = (u * layer.width as f64 - 0.5, v * layer.height as f64 - 0.5);
        if x <= -1.0 || y <= -1.0 || x >= layer.width as f64 || y >= layer.height as f64 {
            continue;
        }
        let sample = |band: usize| {
            between(x, y, |x, y| {
                if x < 0 || y < 0 || x > last_x || y > last_y {
                    0.0
                } else {
                    f64::from(layer.data[(y as usize * layer.width + x as usize) * 4 + band])
                }
            }) / 255.0
        };
        let alpha = sample(3);
        if alpha <= 0.0 {
            continue;
        }
        let under = if has_alpha {
            f64::from(pixel[colors]) / 255.0
        } else {
            1.0
        };
        let both = alpha + under * (1.0 - alpha);
        for (band, value) in pixel[..colors].iter_mut().enumerate() {
            let (photo, ink) = (f64::from(*value) / 255.0, sample(band));
            let mixed = match blend {
                Blend::Over => (ink + photo * under * (1.0 - alpha)) / both,
                Blend::Multiply => photo * (1.0 - alpha + ink),
            };
            *value = (mixed * 255.0).round().clamp(0.0, 255.0) as u8;
        }
        if has_alpha && blend == Blend::Over {
            pixel[colors] = (both * 255.0).round() as u8;
        }
    }
}
