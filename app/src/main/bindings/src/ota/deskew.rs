//! Page deskew for the Kraken line recognizer.
//!
//! The Kraken path cuts every line as an axis-aligned rectangle of the page
//! and scales it to a fixed height, so a page photographed or scanned a few
//! degrees off cuts a leaning line whose ends hold parts of the lines above
//! and below. Before lines are cut, the page is turned level by the
//! width-weighted median lean of the detector's line boxes
//! ([`page_lean`]); line boxes are turned with it ([`Level::box_to_level`]),
//! and recognized quads are turned back to page pixels
//! ([`Level::quad_to_page`]).

use image::GrayImage;
use translator::OrientedRect;
use translator::Rect;
use translator::doc_align::{DocumentPoint, DocumentQuad};
use translator::ocr::DetectedTextBox;

/// Pages that lean less than this (0.2°) are read as they are: a line's
/// ends move less than a pixel per 300 px of line.
pub const MIN_LEAN: f32 = 0.2 * std::f32::consts::PI / 180.0;
/// Pages that lean more than this (15°) are read as they are: past it the
/// median lean of the boxes no longer measures a page's skew (a rotated
/// stamp, a page on its side belongs to orientation handling).
pub const MAX_LEAN: f32 = 15.0 * std::f32::consts::PI / 180.0;
/// Only boxes at least this many times wider than high measure the lean;
/// short words and marks measure it badly.
const LINE_ASPECT: f32 = 3.0;

/// The lean of a page in radians (positive: lines fall to the right, image
/// y down): the width-weighted median angle of its line-like detector
/// boxes. `None` without such a box.
pub fn page_lean(boxes: &[DetectedTextBox]) -> Option<f32> {
    let mut samples: Vec<(f32, f32)> = boxes
        .iter()
        .map(|b| b.oriented_box)
        .filter(|o| o.width >= LINE_ASPECT * o.height.max(1.0))
        .map(|o| (normalized(o.angle_radians), o.width))
        .collect();
    if samples.is_empty() {
        return None;
    }
    samples.sort_by(|a, b| a.0.total_cmp(&b.0));
    let total: f32 = samples.iter().map(|s| s.1).sum();
    let mut acc = 0.0;
    for (angle, weight) in &samples {
        acc += weight;
        if acc >= total * 0.5 {
            return Some(*angle);
        }
    }
    samples.last().map(|s| s.0)
}

/// `angle` folded into (-π/2, π/2]: a box read right to left has the same
/// lean as one read left to right.
fn normalized(angle: f32) -> f32 {
    let pi = std::f32::consts::PI;
    let mut a = angle % pi;
    if a > pi / 2.0 {
        a -= pi;
    } else if a <= -pi / 2.0 {
        a += pi;
    }
    a
}

/// The map between a page turned level and the original page.
pub struct Level {
    cos: f32,
    sin: f32,
    page_centre: (f32, f32),
    level_centre: (f32, f32),
    page_size: (f32, f32),
    level_size: (u32, u32),
}

impl Level {
    /// `gray` turned by `-lean` about its centre (bilinear), on a canvas
    /// large enough for every corner, and the map back. The corners the
    /// page does not cover take the page's median value (its paper on a
    /// text page): white corners on a yellowed page would move the page's
    /// ink threshold between paper and white, and every pixel of paper
    /// would count as ink.
    pub fn new(gray: &GrayImage, lean: f32) -> (Self, GrayImage) {
        let (w, h) = gray.dimensions();
        let (sin, cos) = lean.sin_cos();
        let nw = (w as f32 * cos.abs() + h as f32 * sin.abs()).ceil() as u32;
        let nh = (w as f32 * sin.abs() + h as f32 * cos.abs()).ceil() as u32;
        let page_centre = (w as f32 * 0.5, h as f32 * 0.5);
        let level_centre = (nw as f32 * 0.5, nh as f32 * 0.5);
        let level = Level {
            cos,
            sin,
            page_centre,
            level_centre,
            page_size: (w as f32, h as f32),
            level_size: (nw, nh),
        };
        let mut out = GrayImage::from_pixel(nw, nh, image::Luma([median(gray)]));
        for y in 0..nh {
            for x in 0..nw {
                let (sx, sy) = level.to_page(x as f32 + 0.5, y as f32 + 0.5);
                if let Some(v) = bilinear(gray, sx - 0.5, sy - 0.5) {
                    out.put_pixel(x, y, image::Luma([v]));
                }
            }
        }
        (level, out)
    }

    /// A page point in the turned page.
    fn to_level(&self, x: f32, y: f32) -> (f32, f32) {
        let (dx, dy) = (x - self.page_centre.0, y - self.page_centre.1);
        (
            self.cos * dx + self.sin * dy + self.level_centre.0,
            -self.sin * dx + self.cos * dy + self.level_centre.1,
        )
    }

    /// A point of the turned page in the original page.
    fn to_page(&self, x: f32, y: f32) -> (f32, f32) {
        let (dx, dy) = (x - self.level_centre.0, y - self.level_centre.1);
        (
            self.cos * dx - self.sin * dy + self.page_centre.0,
            self.sin * dx + self.cos * dy + self.page_centre.1,
        )
    }

    /// A detector box of the original page in the turned page: centres,
    /// contour and angles turned, the rectangle the bounds of the turned
    /// box.
    pub fn box_to_level(&self, b: &DetectedTextBox) -> DetectedTextBox {
        let lean = self.sin.atan2(self.cos);
        let turn = |o: OrientedRect| {
            let (cx, cy) = self.to_level(o.cx, o.cy);
            OrientedRect {
                cx,
                cy,
                angle_radians: o.angle_radians - lean,
                ..o
            }
        };
        let oriented_box = turn(b.oriented_box);
        let (mut x0, mut y0, mut x1, mut y1) = (f32::MAX, f32::MAX, f32::MIN, f32::MIN);
        for (x, y) in oriented_box.corners() {
            x0 = x0.min(x);
            y0 = y0.min(y);
            x1 = x1.max(x);
            y1 = y1.max(y);
        }
        let (w, h) = self.level_size;
        let clamp = |v: f32, max: u32| v.clamp(0.0, max as f32);
        let rect = Rect {
            left: clamp(x0, w).floor() as u32,
            top: clamp(y0, h).floor() as u32,
            right: clamp(x1, w).ceil() as u32,
            bottom: clamp(y1, h).ceil() as u32,
        };
        let contour = b
            .contour
            .chunks_exact(2)
            .flat_map(|p| {
                let (x, y) = self.to_level(p[0], p[1]);
                [x, y]
            })
            .collect();
        DetectedTextBox {
            rect,
            oriented_box,
            tight_box: turn(b.tight_box),
            contour,
            score: b.score,
        }
    }

    /// A quad of the turned page in original page pixels, kept on the page.
    pub fn quad_to_page(&self, q: &DocumentQuad) -> DocumentQuad {
        let point = |p: DocumentPoint| {
            let (x, y) = self.to_page(p.x, p.y);
            DocumentPoint {
                x: x.clamp(0.0, self.page_size.0),
                y: y.clamp(0.0, self.page_size.1),
            }
        };
        DocumentQuad {
            top_left: point(q.top_left),
            top_right: point(q.top_right),
            bottom_right: point(q.bottom_right),
            bottom_left: point(q.bottom_left),
        }
    }
}

/// The median value of `gray`'s pixels; 255 for an empty image.
fn median(gray: &GrayImage) -> u8 {
    let mut hist = [0u64; 256];
    for p in gray.pixels() {
        hist[p.0[0] as usize] += 1;
    }
    let half = (gray.width() as u64 * gray.height() as u64).div_ceil(2);
    let mut seen = 0;
    for (v, n) in hist.iter().enumerate() {
        seen += n;
        if seen >= half && half > 0 {
            return v as u8;
        }
    }
    255
}

/// The bilinear value of `gray` at pixel position (`x`, `y`) (pixel centres
/// at whole numbers); `None` outside the page.
fn bilinear(gray: &GrayImage, x: f32, y: f32) -> Option<u8> {
    let (w, h) = gray.dimensions();
    if x < -0.5 || y < -0.5 || x > w as f32 - 0.5 || y > h as f32 - 0.5 {
        return None;
    }
    let x = x.clamp(0.0, (w - 1) as f32);
    let y = y.clamp(0.0, (h - 1) as f32);
    let (x0, y0) = (x.floor() as u32, y.floor() as u32);
    let (x1, y1) = ((x0 + 1).min(w - 1), (y0 + 1).min(h - 1));
    let (fx, fy) = (x - x0 as f32, y - y0 as f32);
    let p = |x, y| gray.get_pixel(x, y).0[0] as f32;
    let top = p(x0, y0) * (1.0 - fx) + p(x1, y0) * fx;
    let bottom = p(x0, y1) * (1.0 - fx) + p(x1, y1) * fx;
    Some((top * (1.0 - fy) + bottom * fy).round() as u8)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn oriented(cx: f32, cy: f32, width: f32, height: f32, angle: f32) -> DetectedTextBox {
        let o = OrientedRect {
            cx,
            cy,
            width,
            height,
            angle_radians: angle,
        };
        DetectedTextBox {
            rect: Rect {
                left: 0,
                top: 0,
                right: 1,
                bottom: 1,
            },
            oriented_box: o,
            tight_box: o,
            contour: Vec::new(),
            score: 0.9,
        }
    }

    #[test]
    fn lean_is_the_width_weighted_median_of_line_boxes() {
        let deg = std::f32::consts::PI / 180.0;
        let boxes = vec![
            oriented(100.0, 100.0, 800.0, 40.0, 4.0 * deg),
            oriented(100.0, 200.0, 700.0, 40.0, 3.8 * deg),
            // A short word box leaning the other way does not count.
            oriented(100.0, 300.0, 60.0, 40.0, -20.0 * deg),
            // A right-to-left box turned half a turn leans the same way.
            oriented(100.0, 400.0, 900.0, 40.0, 4.2 * deg - std::f32::consts::PI),
        ];
        let lean = page_lean(&boxes).expect("line boxes");
        assert!((lean - 4.0 * deg).abs() < 1e-4, "{lean}");
        assert!(page_lean(&boxes[2..3]).is_none());
    }

    #[test]
    fn a_leaning_line_comes_out_level_and_maps_back() {
        // A dark line 400 × 20 px leaning 4° on a white page.
        let lean = 4.0f32.to_radians();
        let (w, h) = (600u32, 300u32);
        let (cx, cy) = (300.0f32, 150.0f32);
        let (s, c) = lean.sin_cos();
        let page = GrayImage::from_fn(w, h, |x, y| {
            let (dx, dy) = (x as f32 + 0.5 - cx, y as f32 + 0.5 - cy);
            let along = c * dx + s * dy;
            let across = -s * dx + c * dy;
            image::Luma([if along.abs() <= 200.0 && across.abs() <= 10.0 {
                0
            } else {
                255
            }])
        });
        let (level, turned) = Level::new(&page, lean);
        // The corners outside the page take its paper value.
        assert_eq!(turned.get_pixel(0, 0).0[0], 255);
        let yellowed = GrayImage::from_pixel(40, 20, image::Luma([160]));
        assert_eq!(Level::new(&yellowed, lean).1.get_pixel(0, 0).0[0], 160);
        let b = level.box_to_level(&oriented(cx, cy, 400.0, 20.0, lean));
        assert!(b.oriented_box.angle_radians.abs() < 1e-5);
        // The turned line fits an axis-aligned box of its own height.
        assert!(b.rect.height() <= 22, "{:?}", b.rect);
        let ink_rows: Vec<u32> = (0..turned.height())
            .filter(|&y| {
                (0..turned.width())
                    .filter(|&x| turned.get_pixel(x, y).0[0] < 128)
                    .count()
                    > 300
            })
            .collect();
        assert!(
            ink_rows.len() >= 18 && ink_rows.len() <= 22,
            "{}",
            ink_rows.len()
        );
        // The turned box's corners map back onto the original line's corners.
        let q = DocumentQuad {
            top_left: DocumentPoint {
                x: b.rect.left as f32,
                y: b.rect.top as f32,
            },
            top_right: DocumentPoint {
                x: b.rect.right as f32,
                y: b.rect.top as f32,
            },
            bottom_right: DocumentPoint {
                x: b.rect.right as f32,
                y: b.rect.bottom as f32,
            },
            bottom_left: DocumentPoint {
                x: b.rect.left as f32,
                y: b.rect.bottom as f32,
            },
        };
        let back = level.quad_to_page(&q);
        let expected = (cx - c * 200.0 + s * 10.0, cy - s * 200.0 - c * 10.0);
        assert!(
            (back.top_left.x - expected.0).abs() < 2.0
                && (back.top_left.y - expected.1).abs() < 2.0,
            "{:?} vs {expected:?}",
            back.top_left
        );
    }
}
