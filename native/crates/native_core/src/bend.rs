//! Gallery: the lenses that bend a face, like big eyes or a wide grin. The client says where and how much; this moves the
//! pixels, after the color adjustment and before anything drawn on the photo. The web editor previews it with the same
//! arithmetic in web/src/lib/gallery/edit/bend.ts, and `tests/fixtures/bend.csv` pins both.

use napi_derive::napi;

use crate::markup::between;
use crate::portrait::Place;

/// A round part of the photo that is stretched or squeezed: its middle and a place on its edge as parts of the
/// untouched photo. `across` counts towards that edge and `down` beside it: 0.5 shows the middle twice as large, 2 half
/// as large. It fades out towards the edge.
#[napi(object)]
#[derive(Clone, Copy, Debug)]
pub struct Bend {
    pub x: f64,
    pub y: f64,
    pub edge_x: f64,
    pub edge_y: f64,
    pub across: f64,
    pub down: f64,
}

/// Bends the picture one part after the other.
pub fn bend(pixels: &mut [u8], bands: usize, width: usize, bends: &[Bend], place: &Place) {
    let height = pixels.len() / bands / width;
    let (last_x, last_y) = (width as i64 - 1, height as i64 - 1);
    for bend in bends {
        let (Some((x, y)), Some((edge_x, edge_y))) = (
            place.from_photo(bend.x, bend.y),
            place.from_photo(bend.edge_x, bend.edge_y),
        ) else {
            continue;
        };
        let (x, y) = (x * width as f64, y * height as f64);
        let (edge_x, edge_y) = (edge_x * width as f64 - x, edge_y * height as f64 - y);
        let radius = edge_x.hypot(edge_y);
        if radius < 1.0 {
            continue;
        }
        let (cos, sin) = (edge_x / radius, edge_y / radius);
        let edge = |value: f64, end: usize| value.clamp(0.0, end as f64) as usize;
        let (top, bottom) = (
            edge((y - radius).floor(), height),
            edge((y + radius).ceil(), height),
        );
        let (left, right) = (
            edge((x - radius).floor(), width),
            edge((x + radius).ceil(), width),
        );
        if top >= bottom || left >= right {
            continue;
        }
        // Everything it shows comes from inside the circle, or from the pixel beside it.
        let first = top.saturating_sub(1);
        let before =
            pixels[first * width * bands..(bottom + 1).min(height) * width * bands].to_vec();
        let last_kept = (before.len() / bands / width) as i64 - 1;
        for row in top..bottom {
            for column in left..right {
                let (dx, dy) = (column as f64 + 0.5 - x, row as f64 + 0.5 - y);
                let from_middle = dx.hypot(dy) / radius;
                if from_middle >= 1.0 {
                    continue;
                }
                let fade = from_middle * from_middle * (3.0 - 2.0 * from_middle);
                let along = (dx * cos + dy * sin) * (bend.across + (1.0 - bend.across) * fade);
                let beside = (dy * cos - dx * sin) * (bend.down + (1.0 - bend.down) * fade);
                let from_x = x + along * cos - beside * sin - 0.5;
                let from_y = y + along * sin + beside * cos - 0.5;
                for band in 0..bands {
                    let value = between(from_x, from_y, |x, y| {
                        let x = x.clamp(0, last_x) as usize;
                        let y = (y.clamp(0, last_y) - first as i64).clamp(0, last_kept) as usize;
                        f64::from(before[(y * width + x) * bands + band])
                    });
                    pixels[(row * width + column) * bands + band] = (value + 0.5).floor() as u8;
                }
            }
        }
    }
}
