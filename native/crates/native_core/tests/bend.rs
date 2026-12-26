#![cfg(feature = "server")]

use native_core::bend::{Bend, bend};
use native_core::gallery::place_of;
use native_core::image::{Fit, Step, Transform};
use native_core::portrait::Place;

const WIDTH: usize = 36;
const HEIGHT: usize = 24;
const FIXTURE: &str = concat!(env!("CARGO_MANIFEST_DIR"), "/tests/fixtures/bend.csv");

fn photo(width: usize, height: usize) -> Vec<u8> {
    (0..width * height)
        .flat_map(|i| {
            let (x, y) = (i % width, i / width);
            let checked = (x / 3 + y / 3).is_multiple_of(2);
            [
                (x * 255 / width) as u8,
                (y * 255 / height) as u8,
                if checked { 40 } else { 220 },
            ]
        })
        .collect()
}

fn part(x: f64, y: f64, edge_x: f64, edge_y: f64, across: f64, down: f64) -> Bend {
    Bend {
        x,
        y,
        edge_x,
        edge_y,
        across,
        down,
    }
}

fn transform(steps: Vec<Step>) -> Transform {
    Transform {
        crop: None,
        steps,
        size: None,
        fit: Fit::Inside,
    }
}

/// Name, degrees straightened, bends.
fn bent() -> Vec<(&'static str, f64, Vec<Bend>)> {
    vec![
        ("nothing", 0.0, vec![]),
        ("larger", 0.0, vec![part(0.5, 0.5, 0.75, 0.5, 0.4, 0.4)]),
        ("smaller", 0.0, vec![part(0.5, 0.5, 0.8, 0.5, 2.0, 2.0)]),
        (
            "wide and tilted",
            0.0,
            vec![part(0.45, 0.5, 0.7, 0.7, 0.6, 1.4)],
        ),
        (
            "over a corner",
            0.0,
            vec![part(0.02, 0.97, 0.3, 0.97, 0.5, 0.5)],
        ),
        ("outside", 0.0, vec![part(1.6, 0.5, 1.8, 0.5, 0.5, 0.5)]),
        (
            "without a size",
            0.0,
            vec![part(0.5, 0.5, 0.5, 0.5, 0.5, 0.5)],
        ),
        (
            "one after another",
            0.0,
            vec![
                part(0.4, 0.4, 0.65, 0.4, 0.5, 0.5),
                part(0.55, 0.6, 0.55, 0.95, 0.7, 1.6),
            ],
        ),
        (
            "straightened",
            12.0,
            vec![part(0.3, 0.6, 0.5, 0.6, 0.45, 0.8)],
        ),
    ]
}

fn cases() -> String {
    let join = |values: &[u8]| {
        let values: Vec<String> = values.iter().map(u8::to_string).collect();
        values.join(" ")
    };
    let mut lines = vec![
        "# Written by `cargo test -p native_core --features server --test bend -- --ignored`.".to_owned(),
        "# The photo: name, width, height, red green blue. Then one case per row: name, degrees straightened,".to_owned(),
        "# x y edgeX edgeY across down of every bend, all pixels.".to_owned(),
        format!("photo,{WIDTH},{HEIGHT},{}", join(&photo(WIDTH, HEIGHT))),
    ];
    for (name, degrees, bends) in bent() {
        let place = place_of(&transform(vec![]), WIDTH as f64, HEIGHT as f64, degrees);
        let mut pixels = photo(WIDTH, HEIGHT);
        bend(&mut pixels, 3, WIDTH, &bends, &place);
        let bends: Vec<String> = bends
            .iter()
            .map(|b| {
                format!(
                    "{} {} {} {} {} {}",
                    b.x, b.y, b.edge_x, b.edge_y, b.across, b.down
                )
            })
            .collect();
        lines.push(format!(
            "{name},{degrees},{},{}",
            bends.join(" "),
            join(&pixels)
        ));
    }
    lines.join("\n") + "\n"
}

/// `web/src/lib/gallery/edit/lens.gallery.spec.ts` reads the same file.
#[test]
fn bends_the_cases_shared_with_the_web_preview() {
    let stored = std::fs::read_to_string(FIXTURE).unwrap();
    assert_eq!(stored, cases());
}

#[test]
#[ignore = "writes the shared cases"]
fn writes_the_shared_cases() {
    std::fs::write(FIXTURE, cases()).unwrap();
}

/// A black photo of 200 x 100 with a white square of 10 pixels in the middle.
fn square() -> Vec<u8> {
    let mut pixels = vec![0; 200 * 100 * 3];
    for y in 45..55 {
        for x in 95..105 {
            pixels[(y * 200 + x) * 3..][..3].fill(255);
        }
    }
    pixels
}

fn size_of_square(pixels: &[u8]) -> (usize, usize) {
    let white = |x: usize, y: usize| pixels[(y * 200 + x) * 3] > 127;
    (
        (0..200).filter(|x| white(*x, 50)).count(),
        (0..100).filter(|y| white(100, *y)).count(),
    )
}

#[test]
fn stretches_across_and_squeezes_down() {
    let place = Place::whole(200.0, 100.0);
    let mut pixels = square();
    bend(
        &mut pixels,
        3,
        200,
        &[part(0.5, 0.5, 0.7, 0.5, 0.5, 2.0)],
        &place,
    );
    let (across, down) = size_of_square(&pixels);
    assert!(across > 15 && down < 8, "{across} x {down}");
}

/// The edge says which way is across, so a tilted face is stretched along its own eyes.
#[test]
fn follows_the_tilt_of_the_face() {
    let place = Place::whole(200.0, 100.0);
    let mut pixels = square();
    bend(
        &mut pixels,
        3,
        200,
        &[part(0.5, 0.5, 0.5, 0.9, 0.5, 2.0)],
        &place,
    );
    let (across, down) = size_of_square(&pixels);
    assert!(down > 15 && across < 8, "{across} x {down}");
}

/// Bending a photo and turning it gives the same picture as turning it and bending the same part.
#[test]
fn stays_on_its_place_through_a_turn() {
    let (width, height) = (60, 40);
    let bends = [part(0.4, 0.5, 0.65, 0.6, 0.5, 0.8)];
    let photo = photo(width, height);
    let turn = |pixels: &[u8]| -> Vec<u8> {
        (0..width)
            .flat_map(|row| (0..height).map(move |column| (row, column)))
            .flat_map(|(row, column)| {
                pixels[((height - 1 - column) * width + row) * 3..][..3].to_vec()
            })
            .collect()
    };
    let mut before = photo.clone();
    bend(
        &mut before,
        3,
        width,
        &bends,
        &Place::whole(width as f64, height as f64),
    );
    let mut after = turn(&photo);
    let place = place_of(
        &transform(vec![Step::Rotate90]),
        width as f64,
        height as f64,
        0.0,
    );
    bend(&mut after, 3, height, &bends, &place);
    let most = turn(&before)
        .iter()
        .zip(&after)
        .map(|(a, b)| a.abs_diff(*b))
        .max()
        .unwrap();
    assert!(most <= 2, "{most}");
}
