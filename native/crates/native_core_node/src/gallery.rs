//! Gallery: the addon's fork-only exports.

use napi::bindgen_prelude::{AsyncTask, Buffer, Result};
use napi_derive::napi;
use native_core::gallery::{self, Adjust, FaceBox, Grey};
use native_core::image::Transform;
use native_core::io::Encode;

use crate::{Bitmap, Pixels, Work};

fn pixels((data, width, height): (Vec<u8>, u32, u32)) -> Pixels {
    Pixels {
        data: Buffer::from(data),
        width,
        height,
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
    ) -> Result<AsyncTask<Work<()>>> {
        let bitmap = self.open()?.clone();
        Ok(Work::new(move || {
            bitmap.save_adjusted(&transform, &adjust, encode, &output)
        }))
    }

    #[napi(ts_return_type = "Promise<Pixels>")]
    pub fn pixels_adjusted(
        &self,
        transform: Transform,
        adjust: Adjust,
    ) -> Result<AsyncTask<Work<Pixels>>> {
        let bitmap = self.open()?.clone();
        Ok(Work::new(move || {
            Ok(pixels(bitmap.rgba_adjusted(&transform, &adjust)?))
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
