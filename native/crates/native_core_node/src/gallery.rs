//! Gallery: the addon's fork-only exports.

use napi::bindgen_prelude::{AsyncTask, Buffer, Result};
use napi_derive::napi;
use native_core::bend::Bend;
use native_core::gallery::{self, Adjust, Drawings, FaceBox, Grey, MarkupJob, PortraitJob};
use native_core::image::Transform;
use native_core::io::Encode;
use native_core::markup::Loupe;
use native_core::portrait::Portrait;

use crate::{Bitmap, Pixels, Work};

fn pixels((data, width, height): (Vec<u8>, u32, u32)) -> Pixels {
    Pixels {
        data: Buffer::from(data),
        width,
        height,
    }
}

/// The Portrait tab's settings, the photo's depth map as an image file, and the degrees it was straightened by.
#[napi(object)]
pub struct PortraitDrawing {
    pub portrait: Portrait,
    pub depth: Buffer,
    pub straighten: f64,
}

impl From<PortraitDrawing> for PortraitJob {
    fn from(drawing: PortraitDrawing) -> Self {
        Self {
            portrait: drawing.portrait,
            depth: drawing.depth.to_vec(),
            straighten: drawing.straighten,
        }
    }
}

/// The Markup tab's drawing: the magnifiers, the client's PNG files over the whole untouched photo, and the degrees it
/// was straightened by.
#[napi(object)]
pub struct MarkupDrawing {
    pub bends: Vec<Bend>,
    pub loupes: Vec<Loupe>,
    pub highlight: Option<Buffer>,
    pub ink: Option<Buffer>,
    pub straighten: f64,
}

impl From<MarkupDrawing> for MarkupJob {
    fn from(drawing: MarkupDrawing) -> Self {
        Self {
            bends: drawing.bends,
            loupes: drawing.loupes,
            highlight: drawing.highlight.map(|png| png.to_vec()),
            ink: drawing.ink.map(|png| png.to_vec()),
            straighten: drawing.straighten,
        }
    }
}

impl From<Grey> for Pixels {
    fn from(grey: Grey) -> Self {
        pixels((grey.data, grey.width, grey.height))
    }
}

#[napi]
impl Bitmap {
    #[napi(ts_return_type = "Promise<Bitmap>")]
    pub fn straightened(&self, degrees: f64) -> Result<AsyncTask<Work<Bitmap>>> {
        let bitmap = self.open()?.clone();
        Ok(Work::new(move || {
            Ok(Bitmap(Some(bitmap.straightened(degrees)?)))
        }))
    }

    #[napi(ts_return_type = "Promise<void>")]
    pub fn save_adjusted(
        &self,
        output: String,
        encode: Encode,
        transform: Transform,
        adjust: Adjust,
        portrait: Option<PortraitDrawing>,
        markup: Option<MarkupDrawing>,
    ) -> Result<AsyncTask<Work<()>>> {
        let bitmap = self.open()?.clone();
        let (portrait, markup) = (portrait.map(PortraitJob::from), markup.map(MarkupJob::from));
        Ok(Work::new(move || {
            let drawings = Drawings {
                portrait: portrait.as_ref(),
                markup: markup.as_ref(),
            };
            bitmap.save_adjusted(&transform, &adjust, drawings, encode, &output)
        }))
    }

    #[napi(ts_return_type = "Promise<Pixels>")]
    pub fn pixels_adjusted(
        &self,
        transform: Transform,
        adjust: Adjust,
        portrait: Option<PortraitDrawing>,
        markup: Option<MarkupDrawing>,
    ) -> Result<AsyncTask<Work<Pixels>>> {
        let bitmap = self.open()?.clone();
        let (portrait, markup) = (portrait.map(PortraitJob::from), markup.map(MarkupJob::from));
        Ok(Work::new(move || {
            let drawings = Drawings {
                portrait: portrait.as_ref(),
                markup: markup.as_ref(),
            };
            Ok(pixels(bitmap.rgba_adjusted(&transform, &adjust, drawings)?))
        }))
    }
}

/// One grey byte per pixel, the long edge shrunk to at most `size`.
#[napi(ts_return_type = "Promise<Pixels>")]
pub fn grey_within(input: String, size: u32) -> AsyncTask<Work<Pixels>> {
    Work::new(move || Ok(gallery::grey_within(&input, size)?.into()))
}

/// The face in `size` x `size` grey pixels.
#[napi(ts_return_type = "Promise<Pixels>")]
pub fn grey_face(input: String, face: FaceBox, size: u32) -> AsyncTask<Work<Pixels>> {
    Work::new(move || Ok(gallery::grey_face(&input, &face, size)?.into()))
}
