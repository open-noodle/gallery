//! Gallery: the Portrait tab. Blurs and lights a photo by its depth map, before the color adjustment.
//!
//! The web editor previews it with the same arithmetic in web/src/lib/gallery/edit/portrait.ts, and
//! `tests/fixtures/portrait.csv` pins both. The preview draws the whole photo and this draws what is left after the
//! crop, so everything is measured against the uncropped photo: a crop changes no blur and moves no light.
//!
//! The blur follows the lens blur of RapidRAW (https://github.com/CyberTimon/RapidRAW, AGPL-3.0): discs instead of a
//! Gaussian, added up as light, in layers of growing size.

use napi_derive::napi;

/// Depth is worked out at no more than this many pixels along the long edge. A blur has no detail to lose there, and
/// what stays sharp is taken from the photo at its own size.
const WORK_EDGE: usize = 640;
/// The radius of the widest blur as part of the photo's long edge.
const REACH: f32 = 0.026;
/// The blurs that are drawn, as part of the chosen one. What lies in between is mixed.
const LEVELS: [f32; 3] = [0.25, 0.5, 1.0];
const LUMA: [f32; 3] = [0.213, 0.715, 0.072];

#[napi(string_enum = "camelCase")]
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub enum Light {
    #[default]
    Natural,
    Studio,
    Contour,
    Stage,
    StageMono,
    HighKey,
}

/// What the Portrait tab stores. Places are parts of the whole photo, before straightening and crop.
#[napi(object)]
#[derive(Clone, Copy, Debug, Default)]
pub struct Portrait {
    /// 0 to 100.
    pub blur: f64,
    /// -100 to 100: darkens or lightens what is behind the focus.
    pub backdrop: f64,
    /// 0 (far) to 100 (near): the depth that stays sharp.
    pub focus: f64,
    pub light: Light,
    /// 0 to 100.
    pub light_strength: f64,
    pub light_x: f64,
    pub light_y: f64,
    /// How large the face is that the light is aimed at, as part of the photo's height.
    pub light_size: f64,
}

/// A grey picture, 255 is nearest.
pub struct Depth {
    pub data: Vec<u8>,
    pub width: usize,
    pub height: usize,
}

/// Takes a place in the picture that is drawn, as parts of its size, to one in the whole photo:
/// `x' = m[0] * x + m[1] * y + m[2]`, `y' = m[3] * x + m[4] * y + m[5]`.
#[derive(Clone, Copy, Debug)]
pub struct Place {
    pub matrix: [f64; 6],
    pub width: f64,
    pub height: f64,
}

impl Place {
    pub fn whole(width: f64, height: f64) -> Self {
        Self {
            matrix: [1.0, 0.0, 0.0, 0.0, 1.0, 0.0],
            width,
            height,
        }
    }

    /// Where a place in the picture that is drawn is in the whole photo, both as parts of their size.
    pub fn to_photo(&self, x: f64, y: f64) -> (f64, f64) {
        let m = &self.matrix;
        (m[0] * x + m[1] * y + m[2], m[3] * x + m[4] * y + m[5])
    }

    /// The way back. Nothing for a picture without a size.
    pub fn from_photo(&self, x: f64, y: f64) -> Option<(f64, f64)> {
        let m = &self.matrix;
        let size = m[0] * m[4] - m[1] * m[3];
        let (x, y) = (x - m[2], y - m[5]);
        (size != 0.0).then(|| ((m[4] * x - m[1] * y) / size, (m[0] * y - m[3] * x) / size))
    }

    fn at(&self, x: f32, y: f32) -> (f32, f32) {
        let m = self.matrix.map(|value| value as f32);
        (m[0] * x + m[1] * y + m[2], m[3] * x + m[4] * y + m[5])
    }

    /// The photo's long edge, in pixels of a picture that is drawn `width` pixels wide.
    pub fn long_edge(&self, width: usize) -> f64 {
        let step = (self.matrix[0] * self.width).hypot(self.matrix[3] * self.height) / width as f64;
        self.width.max(self.height) / step
    }
}

fn smoothstep(from: f32, to: f32, value: f32) -> f32 {
    let t = ((value - from) / (to - from)).clamp(0.0, 1.0);
    t * t * (3.0 - 2.0 * t)
}

fn mix(from: f32, to: f32, amount: f32) -> f32 {
    from + (to - from) * amount
}

fn luma(rgb: [f32; 3]) -> f32 {
    LUMA[0] * rgb[0] + LUMA[1] * rgb[1] + LUMA[2] * rgb[2]
}

fn round(value: f32) -> usize {
    (value + 0.5).floor() as usize
}

/// The mean of `radius` pixels to every side, fewer at the edges.
fn box_mean(plane: &[f32], width: usize, height: usize, radius: usize) -> Vec<f32> {
    if radius == 0 {
        return plane.to_vec();
    }
    let pass = |from: &[f32], to: &mut [f32], start: usize, step: usize, length: usize| {
        let at = |i: usize| start + i * step;
        let mut sum: f64 = (0..radius.min(length))
            .map(|i| f64::from(from[at(i)]))
            .sum();
        let mut count = radius.min(length);
        for i in 0..length {
            if i + radius < length {
                sum += f64::from(from[at(i + radius)]);
                count += 1;
            }
            if i > radius {
                sum -= f64::from(from[at(i - radius - 1)]);
                count -= 1;
            }
            to[at(i)] = (sum / count as f64) as f32;
        }
    };
    let mut across = vec![0.0; plane.len()];
    for y in 0..height {
        pass(plane, &mut across, y * width, 1, width);
    }
    let mut both = vec![0.0; plane.len()];
    for x in 0..width {
        pass(&across, &mut both, x, width, height);
    }
    both
}

/// The sum of all values in a disc around each one. A row of the disc is one subtraction of running sums, so a wide
/// disc costs little more than a small one. Not divided by the count: both sides of a weighted mean go through here.
fn disc_sum(plane: &[f32], width: usize, height: usize, radius: usize) -> Vec<f32> {
    let mut running = vec![0.0f64; (width + 1) * height];
    for (row, values) in plane.chunks_exact(width).enumerate() {
        let mut sum = 0.0;
        for (x, value) in values.iter().enumerate() {
            sum += f64::from(*value);
            running[row * (width + 1) + x + 1] = sum;
        }
    }
    let edge = (radius as f64 + 0.5).powi(2);
    let reach: Vec<usize> = (0..=radius)
        .map(|dy| (edge - (dy * dy) as f64).sqrt() as usize)
        .collect();
    let mut sums = vec![0.0f32; plane.len()];
    for (y, line) in sums.chunks_exact_mut(width).enumerate() {
        for row in y.saturating_sub(radius)..(y + radius + 1).min(height) {
            let running = &running[row * (width + 1)..][..width + 1];
            let reach = reach[row.abs_diff(y)];
            for (x, sum) in line.iter_mut().enumerate() {
                let (left, right) = (x.saturating_sub(reach), (x + reach + 1).min(width));
                *sum += (running[right] - running[left]) as f32;
            }
        }
    }
    sums
}

/// Between the four nearest values, for a place given in values.
fn sample(plane: &[f32], width: usize, height: usize, x: f32, y: f32) -> f32 {
    let x = x.clamp(0.0, (width - 1) as f32);
    let y = y.clamp(0.0, (height - 1) as f32);
    let (left, top) = (x as usize, y as usize);
    let (right, bottom) = ((left + 1).min(width - 1), (top + 1).min(height - 1));
    let (dx, dy) = (x - left as f32, y - top as f32);
    mix(
        mix(plane[top * width + left], plane[top * width + right], dx),
        mix(
            plane[bottom * width + left],
            plane[bottom * width + right],
            dx,
        ),
        dy,
    )
}

/// Makes the edges of a small, soft depth map follow those of the photo, so that hair and ears are not cut off: a
/// guided filter (He, Sun, Tang), with the photo's brightness as the guide.
fn refine(depth: &[f32], guide: &[f32], width: usize, height: usize, radius: usize) -> Vec<f32> {
    let mean = |plane: &[f32]| box_mean(plane, width, height, radius);
    let times =
        |a: &[f32], b: &[f32]| -> Vec<f32> { a.iter().zip(b).map(|(a, b)| a * b).collect() };
    let (guide_mean, depth_mean) = (mean(guide), mean(depth));
    let (guide_square, both) = (mean(&times(guide, guide)), mean(&times(guide, depth)));
    let slope: Vec<f32> = (0..depth.len())
        .map(|i| {
            (both[i] - guide_mean[i] * depth_mean[i])
                / (guide_square[i] - guide_mean[i] * guide_mean[i] + 0.0012)
        })
        .collect();
    let offset: Vec<f32> = (0..depth.len())
        .map(|i| depth_mean[i] - slope[i] * guide_mean[i])
        .collect();
    let (slope, offset) = (mean(&slope), mean(&offset));
    (0..depth.len())
        .map(|i| (slope[i] * guide[i] + offset[i]).clamp(0.0, 1.0))
        .collect()
}

/// The picture at the size depth is worked out at.
struct Work {
    width: usize,
    height: usize,
    /// Red, green and blue, 0 to 1.
    planes: [Vec<f32>; 3],
}

impl Work {
    fn of(pixels: &[u8], bands: usize, width: usize, height: usize) -> Self {
        let scale = (WORK_EDGE as f32 / width.max(height) as f32).min(1.0);
        let (small_width, small_height) = (
            round(width as f32 * scale).max(1),
            round(height as f32 * scale).max(1),
        );
        let mut planes = std::array::from_fn(|_| vec![0.0; small_width * small_height]);
        let span = |i: usize, from: usize, to: usize| {
            let start = i * from / to;
            start..((i + 1) * from / to).max(start + 1)
        };
        for y in 0..small_height {
            for x in 0..small_width {
                let mut sum = [0u32; 3];
                let (rows, columns) = (span(y, height, small_height), span(x, width, small_width));
                let count = (rows.len() * columns.len()) as f32;
                for row in rows {
                    for column in columns.clone() {
                        let at = (row * width + column) * bands;
                        for (sum, value) in sum.iter_mut().zip(&pixels[at..at + 3]) {
                            *sum += u32::from(*value);
                        }
                    }
                }
                for (plane, sum) in planes.iter_mut().zip(sum) {
                    let plane: &mut Vec<f32> = plane;
                    plane[y * small_width + x] = sum as f32 / count / 255.0;
                }
            }
        }
        Self {
            width: small_width,
            height: small_height,
            planes,
        }
    }

    fn rgb(&self, i: usize) -> [f32; 3] {
        std::array::from_fn(|band| self.planes[band][i])
    }

    /// Blurred by `radius`. Only what is itself out of focus spreads, so no color of a sharp person leaks into the
    /// background. Added up as light (the square of a value is close to it), which is what makes a lamp a bright disc.
    fn blurred(&self, away: &[f32], level: f32, radius: usize) -> [Vec<f32>; 3] {
        let weights: Vec<f32> = (0..away.len())
            .map(|i| {
                let glow = 1.0 + 3.0 * luma(self.rgb(i)).powi(5);
                (smoothstep(0.0, level, away[i]) + 0.001) * glow
            })
            .collect();
        let spread = |plane: Vec<f32>| disc_sum(&plane, self.width, self.height, radius);
        let planes: [Vec<f32>; 3] = std::array::from_fn(|band| {
            spread(
                self.planes[band]
                    .iter()
                    .zip(&weights)
                    .map(|(v, w)| v * v * w)
                    .collect(),
            )
        });
        let weights = spread(weights);
        planes.map(|plane| {
            plane
                .iter()
                .zip(&weights)
                .map(|(v, w)| (v / w).sqrt())
                .collect()
        })
    }
}

impl Portrait {
    pub fn is_neutral(&self) -> bool {
        self.blur == 0.0
            && self.backdrop == 0.0
            && (self.light == Light::Natural || self.light_strength == 0.0)
    }

    /// `subject` is 1 on the person and 0 behind; `dx`, `dy` lead away from the face, in faces.
    fn lit(&self, rgb: [f32; 3], subject: f32, dx: f32, dy: f32) -> [f32; 3] {
        let strength = self.light_strength as f32 / 100.0;
        let far = dx * dx + dy * dy;
        // What is bright already is lit less: a white shirt keeps its folds.
        let room = 1.0 - luma(rgb).clamp(0.0, 1.0);
        let spare = |gain: f32| {
            if gain > 1.0 {
                1.0 + (gain - 1.0) * (1.5 * room).min(1.0)
            } else {
                gain
            }
        };
        let toward = |to: [f32; 3], amount: f32| -> [f32; 3] {
            std::array::from_fn(|band| mix(rgb[band], to[band], amount))
        };
        match self.light {
            Light::Natural => rgb,
            Light::Studio => {
                let on = (-far * 0.16).exp();
                let gain = spare((0.75 * on).exp2());
                let bright = rgb.map(|value| {
                    let value = value * gain;
                    let lifted = 1.0 - (1.0 - value.clamp(0.0, 1.0)).powf(1.35);
                    mix(value, lifted, 0.8 * on)
                });
                toward(bright, strength * subject)
                    .map(|value| value * (1.0 - 0.14 * strength * (1.0 - subject)))
            }
            Light::Contour => {
                // From one side of the face to the other, and less of it further away.
                let side = (dx - 0.2) * 1.1;
                let shade = 0.5 + 0.5 * side / (1.0 + side * side).sqrt();
                let gain = spare(mix(0.75, mix(1.4, 0.34, shade), (-far * 0.03).exp()));
                let shaped = rgb.map(|value| (value * gain - 0.5) * 1.14 + 0.5);
                toward(shaped, strength * subject)
                    .map(|value| value * (1.0 - 0.35 * strength * (1.0 - subject)))
            }
            Light::Stage | Light::StageMono | Light::HighKey => {
                let is_high = self.light == Light::HighKey;
                let gain = if is_high {
                    (0.5 * (-far * 0.16).exp() + 0.12).exp2()
                } else {
                    spare(mix(0.5, 1.5, (-far * 0.05).exp()))
                };
                let mut person = rgb.map(|value| value * gain);
                if self.light != Light::Stage {
                    let grey = luma(person.map(|value| value.clamp(0.0, 1.0)));
                    person = [if is_high {
                        1.0 - (1.0 - grey).powf(1.3)
                    } else {
                        (grey - 0.5) * 1.25 + 0.5
                    }; 3];
                }
                let backdrop = if is_high { 0.97 } else { 0.012 };
                toward(person.map(|value| mix(backdrop, value, subject)), strength)
            }
        }
    }

    /// Pixels of three or four bands in rows of `width`; alpha is left as it is.
    pub fn apply(
        &self,
        pixels: &mut [u8],
        bands: usize,
        width: usize,
        depth: &Depth,
        place: &Place,
    ) {
        if self.is_neutral() || pixels.is_empty() || depth.data.is_empty() {
            return;
        }
        let height = pixels.len() / bands / width;
        let work = Work::of(pixels, bands, width, height);
        let long_edge = place.long_edge(work.width) as f32;
        let focus = self.focus as f32 / 100.0;

        let map: Vec<f32> = depth.data.iter().map(|v| f32::from(*v) / 255.0).collect();
        let mut near = Vec::with_capacity(work.width * work.height);
        for y in 0..work.height {
            for x in 0..work.width {
                let (x, y) = place.at(
                    (x as f32 + 0.5) / work.width as f32,
                    (y as f32 + 0.5) / work.height as f32,
                );
                near.push(sample(
                    &map,
                    depth.width,
                    depth.height,
                    x * depth.width as f32 - 0.5,
                    y * depth.height as f32 - 0.5,
                ));
            }
        }
        let guide: Vec<f32> = (0..near.len()).map(|i| luma(work.rgb(i))).collect();
        let radius = round(long_edge / 60.0).max(2);
        let near = refine(&near, &guide, work.width, work.height, radius);

        let away: Vec<f32> = near
            .iter()
            .map(|near| smoothstep(0.08, 0.4, (near - focus).abs()))
            .collect();
        let blur = self.blur as f32 / 100.0;
        let levels: Vec<[Vec<f32>; 3]> = if blur > 0.0 {
            LEVELS
                .iter()
                .map(|level| {
                    let radius = round(REACH * long_edge * blur * level).max(1);
                    work.blurred(&away, *level, radius)
                })
                .collect()
        } else {
            vec![]
        };

        let behind = self.backdrop as f32 / 100.0 * 2.4;
        let has_light = self.light != Light::Natural && self.light_strength > 0.0;
        let face = (place.height * self.light_size).max(place.height * 0.02) as f32;
        let (scale_x, scale_y) = (
            work.width as f32 / width as f32,
            work.height as f32 / height as f32,
        );
        for (row, line) in pixels.chunks_exact_mut(bands * width).enumerate() {
            let work_y = (row as f32 + 0.5) * scale_y - 0.5;
            for (column, pixel) in line.chunks_exact_mut(bands).enumerate() {
                let work_x = (column as f32 + 0.5) * scale_x - 0.5;
                let from = |plane: &[f32]| sample(plane, work.width, work.height, work_x, work_y);
                let mut rgb: [f32; 3] = std::array::from_fn(|band| f32::from(pixel[band]) / 255.0);
                if !levels.is_empty() {
                    let away = from(&away);
                    // Sharp, then through the three blurs.
                    let mut start = 0.0;
                    for (level, planes) in LEVELS.iter().zip(&levels) {
                        if away <= start {
                            break;
                        }
                        let amount = ((away - start) / (level - start)).min(1.0);
                        for (value, plane) in rgb.iter_mut().zip(planes) {
                            *value = mix(*value, from(plane), amount);
                        }
                        start = *level;
                    }
                }
                if behind != 0.0 || has_light {
                    let near = from(&near);
                    if behind != 0.0 {
                        let gain = (behind * smoothstep(0.04, 0.24, focus - near)).exp2();
                        rgb = rgb.map(|value| value * gain);
                    }
                    if has_light {
                        let subject = smoothstep(0.48, 0.7, near / focus.max(0.05));
                        let (x, y) = place.at(
                            (column as f32 + 0.5) / width as f32,
                            (row as f32 + 0.5) / height as f32,
                        );
                        rgb = self.lit(
                            rgb,
                            subject,
                            (x - self.light_x as f32) * place.width as f32 / face,
                            (y - self.light_y as f32) * place.height as f32 / face,
                        );
                    }
                }
                for (value, drawn) in pixel.iter_mut().zip(rgb) {
                    *value = (drawn.clamp(0.0, 1.0) * 255.0 + 0.5).floor() as u8;
                }
            }
        }
    }
}
