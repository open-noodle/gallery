"""Pictures for the real-app benchmark's library: the same files for the same seed, about as large as a camera's previews.

Needs Pillow and piexif: `uv run --with pillow --with piexif`.
"""
import concurrent.futures
import io
import pathlib
import random

import piexif
from PIL import Image, ImageDraw

from library import SEED, taken

SIZES = [(2048, 1536), (1536, 2048), (2048, 1152)]
CAMERAS = [
    ('Google', 'Pixel 9', 'Pixel 9 back camera 6.9mm f/1.68'),
    ('Apple', 'iPhone 15 Pro', 'iPhone 15 Pro back triple camera 6.765mm f/1.78'),
    ('samsung', 'SM-S921B', 'Galaxy S24 rear camera 5.4mm f/1.8'),
    ('SONY', 'ILCE-7M4', 'FE 24-105mm F4 G OSS'),
    ('Canon', 'Canon EOS R6', 'RF35mm F1.8 MACRO IS STM'),
    ('FUJIFILM', 'X-T5', 'XF23mmF2 R WR'),
]
PLACES = [
    (52.520, 13.405), (48.857, 2.352), (51.507, -0.128), (41.903, 12.496), (40.417, -3.704), (52.368, 4.904), (59.329, 18.069),
    (38.722, -9.139), (48.208, 16.373), (50.088, 14.421), (40.713, -74.006), (37.775, -122.419), (43.653, -79.383), (-33.869, 151.209),
    (35.676, 139.650), (1.352, 103.820), (-33.925, 18.424), (-22.907, -43.173), (64.147, -21.942), (55.676, 12.568),
]


def degrees(value):
    whole = abs(value)
    minutes = (whole % 1) * 60
    return (int(whole), 1), (int(minutes), 1), (round((minutes % 1) * 6000), 100)


def exif(number, rng, size):
    make, model, lens = CAMERAS[number % len(CAMERAS)]
    lat, lon = PLACES[number % len(PLACES)]
    when = taken(number).strftime('%Y:%m:%d %H:%M:%S').encode()
    return piexif.dump({
        '0th': {piexif.ImageIFD.Make: make, piexif.ImageIFD.Model: model, piexif.ImageIFD.DateTime: when},
        'Exif': {
            piexif.ExifIFD.LensModel: lens,
            piexif.ExifIFD.DateTimeOriginal: when,
            piexif.ExifIFD.ExposureTime: (1, rng.choice([30, 60, 125, 250, 500, 1000])),
            piexif.ExifIFD.FNumber: (rng.choice([18, 20, 28, 40, 56]), 10),
            piexif.ExifIFD.FocalLength: (rng.choice([5, 7, 23, 35, 50, 85]), 1),
            piexif.ExifIFD.ISOSpeedRatings: rng.choice([50, 100, 200, 400, 800, 1600]),
            piexif.ExifIFD.PixelXDimension: size[0],
            piexif.ExifIFD.PixelYDimension: size[1],
        },
        'GPS': {
            piexif.GPSIFD.GPSLatitudeRef: 'N' if lat >= 0 else 'S', piexif.GPSIFD.GPSLatitude: degrees(lat),
            piexif.GPSIFD.GPSLongitudeRef: 'E' if lon >= 0 else 'W', piexif.GPSIFD.GPSLongitude: degrees(lon),
        },
    })


def draw(number, seed):
    """Soft colour with detail at every size, as a photo has, so that decoding and compressing cost what a photo's do."""
    rng = random.Random(f'{seed}-{number}')
    size = SIZES[number % len(SIZES)]
    picture = None
    for cells, weight in ((3, 1), (12, 0.35), (60, 0.2), (400, 0.12)):
        small = (cells, max(2, cells * size[1] // size[0]))
        layer = Image.frombytes('RGB', small, rng.randbytes(small[0] * small[1] * 3)).resize(size, Image.Resampling.BICUBIC)
        picture = layer if picture is None else Image.blend(picture, layer, weight)
    pen = ImageDraw.Draw(picture)
    for _ in range(6):
        x, y, r = rng.randrange(size[0]), rng.randrange(size[1]), rng.randrange(60, 300)
        pen.ellipse((x - r, y - r, x + r, y + r), fill=tuple(rng.randbytes(3)))
    out = io.BytesIO()
    picture.save(out, 'JPEG', quality=88, exif=exif(number, rng, size))
    return out.getvalue()


def make(folder: pathlib.Path, count: int = 300, seed: int = SEED) -> list[pathlib.Path]:
    folder.mkdir(parents=True, exist_ok=True)
    paths = [folder / f'IMG_{number:04}.jpg' for number in range(count)]
    with concurrent.futures.ThreadPoolExecutor(4) as pool:
        for path, data in zip(paths, pool.map(lambda number: draw(number, seed), range(count))):
            path.write_bytes(data)
    return paths
