//! Reading-order acceptance set: page layouts of handwriting, drawings,
//! stamps and marks, each checked on [`reading_order`] in the input order,
//! its reverse and two shuffles. Words score below 1000; marks, strokes,
//! drawings and stamps score 1000 and up and are not checked, except where
//! a layout names their place.

use super::*;

fn tilted(cx: f32, cy: f32, w: f32, h: f32, deg: f32, score: f32) -> DetectedTextBox {
    synthetic_box(
        OrientedRect {
            cx,
            cy,
            width: w,
            height: h,
            angle_radians: deg.to_radians(),
        },
        score,
    )
}

/// One layout and the word orders accepted for it.
struct Case {
    boxes: Vec<DetectedTextBox>,
    accept: Vec<Vec<u32>>,
    label: String,
}

fn case(label: String, boxes: Vec<DetectedTextBox>, exp: Vec<u32>) -> Case {
    Case {
        boxes,
        accept: vec![exp],
        label,
    }
}

fn rng(seed: u32, salt: u32) -> impl FnMut() -> f32 {
    let mut r = seed.wrapping_mul(2_654_435_761).wrapping_add(salt);
    move || {
        r ^= r << 13;
        r ^= r >> 17;
        r ^= r << 5;
        (r % 1000) as f32 / 1000.0
    }
}

/// Scores `row * 10 + word` for `words` words in each of `rows`.
fn rowmajor(rows: std::ops::Range<u32>, words: u32) -> Vec<u32> {
    rows.flat_map(|r| (0..words).map(move |w| r * 10 + w))
        .collect()
}

fn shuffled(boxes: &[DetectedTextBox], seed: u32) -> Vec<DetectedTextBox> {
    let mut v = boxes.to_vec();
    let mut r = rng(seed, 99_991);
    for i in (1..v.len()).rev() {
        let j = (r() * (i + 1) as f32) as usize;
        v.swap(i, j.min(i));
    }
    v
}

/// Word scores in the order [`reading_order`] gives for `boxes`.
fn words(boxes: Vec<DetectedTextBox>) -> Vec<u32> {
    let lines = boxes
        .into_iter()
        .map(|text_box| LineBox { text_box })
        .collect();
    reading_order(lines)
        .iter()
        .map(|l| l.text_box.score as u32)
        .filter(|&id| id < 1000)
        .collect()
}

/// Every case gives one accepted order, the same for the input order, its
/// reverse and two shuffles.
fn accept(cases: Vec<Case>) {
    for c in cases {
        let first = words(c.boxes.clone());
        assert!(c.accept.contains(&first), "{}: {first:?}", c.label);
        let reversed = c.boxes.iter().rev().cloned().collect();
        let inputs = [reversed, shuffled(&c.boxes, 1), shuffled(&c.boxes, 2)];
        for input in inputs {
            assert_eq!(
                words(input),
                first,
                "{}: order depends on the input",
                c.label
            );
        }
    }
}

/// Three boxes whose centres step 15 px down and 50 px left: one row by x at 40 px height, three rows top to bottom at 20 px.
fn close_rows_chain() -> Vec<Case> {
    // ids: x 100 -> 0, 50 -> 1, 0 -> 2 (score); expected by cx.
    let mk = |h: f32| {
        vec![
            tilted(100.0, 0.0 + h, 40.0, h, 0.0, 2.0),
            tilted(50.0, 15.0 + h, 40.0, h, 0.0, 1.0),
            tilted(0.0, 30.0 + h, 40.0, h, 0.0, 0.0),
        ]
    };
    vec![
        case("h40".into(), mk(40.0), vec![0, 1, 2]),
        case("h20".into(), mk(20.0), vec![2, 1, 0]),
    ]
}

/// Twelve rows of five word boxes, each row drifting about 48 px down to the right, rows 70 px apart.
fn drifting_rows() -> Vec<Case> {
    (0..200u32)
        .map(|seed| {
            let mut rnd = rng(seed, 1);
            let mut b = Vec::new();
            for row in 0..12 {
                for word in 0..5 {
                    let cx = 150.0 + word as f32 * 450.0 + rnd() * 20.0;
                    let cy = 150.0 + row as f32 * 70.0 + word as f32 * 12.0 + rnd() * 10.0;
                    b.push(tilted(cx, cy, 200.0, 50.0, 0.0, (row * 10 + word) as f32));
                }
            }
            case(format!("seed {seed}"), b, rowmajor(0..12, 5))
        })
        .collect()
}

/// A box as tall as two lines to the right of the first two of three lines: it ends the first row.
fn tall_box_right_of_two_lines() -> Vec<Case> {
    let b = vec![
        tilted(500.0, 200.0, 800.0, 50.0, 0.0, 1.0),
        tilted(400.0, 280.0, 600.0, 50.0, 0.0, 2.0),
        tilted(500.0, 360.0, 800.0, 50.0, 0.0, 3.0),
        tilted(1500.0, 240.0, 400.0, 120.0, 0.0, 9.0),
    ];
    vec![case("box right".into(), b, vec![1, 9, 2, 3])]
}

/// A box as tall as two lines to the left of the first two of three lines: it opens or ends the first row.
fn tall_box_left_of_two_lines() -> Vec<Case> {
    let b = vec![
        tilted(900.0, 200.0, 800.0, 50.0, 0.0, 1.0),
        tilted(900.0, 280.0, 800.0, 50.0, 0.0, 2.0),
        tilted(900.0, 360.0, 800.0, 50.0, 0.0, 3.0),
        tilted(300.0, 240.0, 200.0, 130.0, 0.0, 9.0),
    ];
    vec![Case {
        boxes: b,
        accept: vec![vec![9, 1, 2, 3], vec![1, 9, 2, 3]],
        label: "box left".into(),
    }]
}

/// Two rows rising to the right with an x-height word in the middle.
fn rising_rows_with_short_word() -> Vec<Case> {
    let row = [
        (250.0f32, 212.0f32, 200.0f32, 60.0f32),
        (650.0, 210.0, 200.0, 60.0),
        (945.0, 196.0, 90.0, 25.0),
        (1240.0, 202.0, 200.0, 60.0),
        (1640.0, 200.0, 200.0, 60.0),
    ];
    let mut b = Vec::new();
    for r in 0..2 {
        for (k, &(cx, cy, w, h)) in row.iter().enumerate() {
            b.push(tilted(
                cx,
                cy + r as f32 * 130.0,
                w,
                h,
                0.0,
                (r * 5 + k) as f32,
            ));
        }
    }
    vec![case("rising rows".into(), b, (0..10).collect())]
}

/// Ten rows of words 35-90 px tall and 60-360 px long with ±8 px jitter and a slope up to 1.7°, rows 95 px apart.
fn rows_of_mixed_word_heights() -> Vec<Case> {
    struct R(u32);
    impl R {
        fn f(&mut self) -> f32 {
            self.0 ^= self.0 << 13;
            self.0 ^= self.0 >> 17;
            self.0 ^= self.0 << 5;
            (self.0 % 10000) as f32 / 10000.0
        }
    }
    (0..500u32)
        .map(|seed| {
            let mut r = R(seed.wrapping_mul(2_654_435_761).wrapping_add(7));
            let mut b = Vec::new();
            let mut id = 0u32;
            let mut exp = Vec::new();
            let drift = (r.f() - 0.5) * 0.06;
            for row in 0..10 {
                let mut x = 120.0 + r.f() * 60.0;
                let base = 200.0 + row as f32 * 95.0;
                while x < 2200.0 {
                    let w = 60.0 + r.f() * 300.0;
                    let h = 35.0 + r.f() * 55.0;
                    let cx = x + w / 2.0;
                    let cy = base + cx * drift + (r.f() - 0.5) * 16.0;
                    b.push(tilted(cx, cy, w, h, 0.0, id as f32));
                    exp.push(id);
                    id += 1;
                    x += w + 30.0 + r.f() * 90.0;
                }
            }
            case(format!("seed {seed}"), b, exp)
        })
        .collect()
}

/// Rows overlapping by 10 px with a comma-size mark or a small inserted word in the band between them; the small box may end either row.
fn small_box_between_touching_rows() -> Vec<Case> {
    let a = tilted(1245.0, 200.0, 2000.0, 120.0, 0.0, 0.0);
    let b = tilted(1235.0, 310.0, 2000.0, 120.0, 0.0, 2.0);
    let c = tilted(1240.0, 420.0, 2000.0, 120.0, 0.0, 3.0);
    let mark = tilted(2100.0, 255.0, 14.0, 16.0, 0.0, 1.0);
    let insert = tilted(1700.0, 255.0, 120.0, 40.0, 0.0, 1.0);
    let either = vec![vec![0, 1, 2, 3], vec![0, 2, 1, 3]];
    let mut out = vec![
        Case {
            boxes: vec![a.clone(), mark, b.clone(), c.clone()],
            accept: either.clone(),
            label: "mark".into(),
        },
        Case {
            boxes: vec![a.clone(), insert, b.clone(), c.clone()],
            accept: either,
            label: "insert".into(),
        },
        case("none".into(), vec![a, b, c], vec![0, 2, 3]),
    ];
    let mut words = Vec::new();
    for (k, x) in [200.0f32, 600.0, 1000.0, 1400.0].into_iter().enumerate() {
        words.push(tilted(x, 200.0, 220.0, 110.0, 0.0, k as f32));
        words.push(tilted(x + 20.0, 300.0, 220.0, 110.0, 0.0, 5.0 + k as f32));
    }
    words.push(tilted(1560.0, 250.0, 14.0, 16.0, 0.0, 4.0));
    out.push(Case {
        boxes: words,
        accept: vec![(0..9).collect(), vec![0, 1, 2, 3, 5, 6, 7, 8, 4]],
        label: "words".into(),
    });
    out
}

/// Two touching rows of 110 px words, the first ended by a 30 px word sitting low.
fn short_word_low_at_row_end() -> Vec<Case> {
    let mut v = Vec::new();
    let xs = [200.0f32, 600.0, 1000.0, 1400.0];
    for (k, &x) in xs.iter().enumerate() {
        v.push(tilted(x, 200.0, 220.0, 110.0, 0.0, k as f32));
    }
    v.push(tilted(1700.0, 245.0, 70.0, 30.0, 0.0, 4.0));
    for (k, &x) in xs.iter().enumerate() {
        v.push(tilted(x + 30.0, 300.0, 220.0, 110.0, 0.0, 5.0 + k as f32));
    }
    v.push(tilted(1800.0, 300.0, 220.0, 110.0, 0.0, 9.0));
    vec![case("low word".into(), v, (0..10).collect())]
}

/// Ten rows of five words with 0-2 marks per band: 110 px words with one low x-height word on rows that overlap by 5-15 px, or 55-90 px words on rows 70-80 px apart.
fn touching_rows_with_marks() -> Vec<Case> {
    let mut out = Vec::new();
    for mixed in [false, true] {
        for seed in 0..300u32 {
            let mut rnd = rng(seed, 7);
            let pitch = 70.0 + rnd() * 10.0;
            let mut boxes = Vec::new();
            let mut row_cy = 120.0;
            for row in 0..10 {
                let low = (rnd() * 5.0) as usize;
                for word in 0..5 {
                    let cx = 200.0 + word as f32 * 450.0 + rnd() * 20.0;
                    let id = (row * 10 + word) as f32;
                    let (cy, w, h) = if mixed {
                        (row_cy + (rnd() - 0.5) * 10.0, 220.0, 55.0 + rnd() * 35.0)
                    } else if word == low {
                        (row_cy + 20.0, 100.0, 50.0)
                    } else {
                        (row_cy, 220.0, 110.0)
                    };
                    boxes.push(tilted(cx, cy, w, h, 0.0, id));
                }
                if row < 9 {
                    let step = if mixed {
                        pitch
                    } else {
                        110.0 - 5.0 - rnd() * 10.0
                    };
                    for m in 0..(rnd() * 3.0) as usize {
                        let x = 150.0 + rnd() * 2200.0;
                        let y = row_cy + step * 0.5 + (rnd() - 0.5) * 6.0;
                        boxes.push(tilted(x, y, 14.0, 16.0, 0.0, (1000 + row * 10 + m) as f32));
                    }
                    row_cy += step;
                }
            }
            out.push(case(
                format!("mixed {mixed} seed {seed}"),
                boxes,
                rowmajor(0..10, 5),
            ));
        }
    }
    out
}

/// Two rows of words alternating 90 and 60 px, 80 px apart, with a mark at each place along the band between them.
fn mark_between_tall_and_short_words() -> Vec<Case> {
    let heights = [90.0f32, 60.0, 90.0, 60.0, 90.0];
    (0..19)
        .map(|step| {
            let mark_x = 150.0 + step as f32 * 100.0;
            let mut b = Vec::new();
            for row in 0..2 {
                for word in 0..5 {
                    b.push(tilted(
                        200.0 + word as f32 * 400.0,
                        100.0 + row as f32 * 80.0,
                        220.0,
                        heights[(word + row) % 5],
                        0.0,
                        (row * 10 + word) as f32,
                    ));
                }
            }
            b.push(tilted(mark_x, 140.0, 14.0, 16.0, 0.0, 1000.0));
            case(format!("x {mark_x}"), b, rowmajor(0..2, 5))
        })
        .collect()
}

/// Two rows of six 104 px words overlapping by 4 px, with 8-21 specks in the band.
fn specks_outnumbering_words() -> Vec<Case> {
    (1..100u32)
        .map(|seed| {
            let mut rnd = rng(seed, 0);
            let mut b = Vec::new();
            for row in 0..2 {
                for word in 0..6 {
                    b.push(tilted(
                        100.0 + word as f32 * 330.0,
                        100.0 + row as f32 * 100.0,
                        130.0,
                        104.0,
                        0.0,
                        (row * 10 + word) as f32,
                    ));
                }
            }
            for m in 0..8 + (rnd() * 14.0) as u32 {
                let x = 60.0 + rnd() * 1800.0;
                b.push(tilted(x, 150.0, 10.0, 10.0, 0.0, (1000 + m) as f32));
            }
            case(format!("seed {seed}"), b, rowmajor(0..2, 6))
        })
        .collect()
}

/// An 800 x 500 or 1200 x 600 drawing to the left of six rows of two words.
fn drawing_beside_word_rows() -> Vec<Case> {
    [(800.0f32, 500.0f32), (1200.0, 600.0)]
        .into_iter()
        .map(|(w, h)| {
            let mut b = vec![tilted(100.0 + w / 2.0, 400.0, w, h, 0.0, 1000.0)];
            for row in 0..6 {
                for word in 0..2 {
                    b.push(tilted(
                        100.0 + w + 225.0 + word as f32 * 400.0,
                        175.0 + row as f32 * 90.0,
                        250.0,
                        60.0,
                        0.0,
                        (row * 10 + word) as f32,
                    ));
                }
            }
            case(format!("{w}x{h}"), b, rowmajor(0..6, 2))
        })
        .collect()
}

/// A 700 x 450 stamp to the left of five line boxes of 400-1300 px, then two full rows.
fn stamp_beside_line_boxes() -> Vec<Case> {
    (0..200u32)
        .map(|seed| {
            let mut rnd = rng(seed, 7);
            let mut b = vec![tilted(400.0, 400.0, 700.0, 450.0, 0.0, 1000.0)];
            for row in 0..7 {
                let cy = 220.0 + row as f32 * 90.0 + (rnd() - 0.5) * 16.0;
                let h = 55.0 + rnd() * 25.0;
                let (left, w) = if row < 5 {
                    (900.0 + rnd() * 60.0, 400.0 + rnd() * 900.0)
                } else {
                    (60.0 + rnd() * 40.0, 2200.0)
                };
                b.push(tilted(left + w / 2.0, cy, w, h, 0.0, row as f32));
            }
            case(format!("seed {seed}"), b, (0..7).collect())
        })
        .collect()
}

/// A mark after the fourth of five lines beside a stamp ends the fourth row.
fn mark_beside_a_stamp() -> Vec<Case> {
    let mut b = vec![tilted(400.0, 400.0, 700.0, 450.0, 0.0, 1000.0)];
    for row in 0..5 {
        b.push(tilted(
            1400.0,
            220.0 + row as f32 * 90.0,
            900.0,
            70.0,
            0.0,
            (row * 10) as f32,
        ));
    }
    b.push(tilted(2100.0, 520.0, 14.0, 16.0, 0.0, 31.0));
    vec![case("mark".into(), b, vec![0, 10, 20, 30, 31, 40])]
}

/// Six rows of three 400 x 60 px words, 80 px apart, above four rows of
/// three words of large writing from centre height 750; `large` gives the
/// height and drift of each large word.
fn notes_above_large(
    spacing: f32,
    mut large: impl FnMut(u32, u32) -> (f32, f32),
) -> (Vec<DetectedTextBox>, Vec<u32>) {
    let mut b = Vec::new();
    let mut exp = Vec::new();
    for row in 0..6u32 {
        for word in 0..3u32 {
            let id = row * 10 + word;
            b.push(tilted(
                300.0 + word as f32 * 500.0,
                150.0 + row as f32 * 80.0,
                400.0,
                60.0,
                0.0,
                id as f32,
            ));
            exp.push(id);
        }
    }
    for row in 0..4u32 {
        for word in 0..3u32 {
            let (h, drift) = large(row, word);
            let id = 100 + row * 10 + word;
            b.push(tilted(
                300.0 + word as f32 * 500.0,
                750.0 + row as f32 * spacing + drift,
                400.0,
                h,
                0.0,
                id as f32,
            ));
            exp.push(id);
        }
    }
    (b, exp)
}

/// Rows of 150 px words 145 px apart with a mark in each band where two rows touch.
fn marks_where_large_rows_touch() -> Vec<Case> {
    let (mut b, exp) = notes_above_large(145.0, |_, _| (150.0, 0.0));
    for band in 0..3 {
        b.push(tilted(
            560.0,
            750.0 + band as f32 * 145.0 + 72.0,
            14.0,
            16.0,
            0.0,
            1000.0 + band as f32,
        ));
    }
    vec![case("marks in bands".into(), b, exp)]
}

/// Rows of 150 px words 140 px apart, each ended by a comma low on the row.
fn commas_ending_large_rows() -> Vec<Case> {
    let (mut b, _) = notes_above_large(140.0, |_, _| (150.0, 0.0));
    for row in 0..4u32 {
        b.push(tilted(
            1520.0,
            750.0 + row as f32 * 140.0 + 70.0,
            14.0,
            20.0,
            0.0,
            (100 + row * 10 + 5) as f32,
        ));
    }
    let mut exp = rowmajor(0..6, 3);
    for row in 0..4u32 {
        exp.extend([0, 1, 2, 5].map(|w| 100 + row * 10 + w));
    }
    vec![case("commas".into(), b, exp)]
}

/// Slanted words of 147-178 px on rows about 190 px apart, two strokes of 41-72 px in each band.
fn strokes_between_slanted_large_rows() -> Vec<Case> {
    let (mut b, _) = notes_above_large(190.0, |_, _| (150.0, 0.0));
    b.truncate(18);
    let large = [
        (305.0, 742.0, 413.0, 152.0, -1.23, 100.0),
        (776.0, 745.0, 419.0, 157.0, -0.75, 101.0),
        (1278.0, 753.0, 436.0, 147.0, -1.78, 102.0),
        (752.0, 831.0, 27.0, 51.0, 0.0, 1000.0),
        (1007.0, 859.0, 21.0, 62.0, 0.0, 1001.0),
        (326.0, 937.0, 416.0, 148.0, 1.63, 110.0),
        (774.0, 944.0, 439.0, 166.0, -0.31, 111.0),
        (1323.0, 938.0, 421.0, 178.0, -0.64, 112.0),
        (844.0, 1025.0, 18.0, 44.0, 0.0, 1002.0),
        (459.0, 1033.0, 22.0, 41.0, 0.0, 1003.0),
        (307.0, 1119.0, 381.0, 151.0, -1.76, 120.0),
        (810.0, 1128.0, 397.0, 178.0, 1.68, 121.0),
        (1310.0, 1133.0, 422.0, 176.0, 1.64, 122.0),
        (996.0, 1228.0, 11.0, 58.0, 0.0, 1004.0),
        (1298.0, 1211.0, 28.0, 72.0, 0.0, 1005.0),
        (280.0, 1318.0, 410.0, 157.0, -1.75, 130.0),
        (796.0, 1311.0, 381.0, 178.0, 1.02, 131.0),
        (1299.0, 1320.0, 405.0, 168.0, -0.33, 132.0),
    ];
    for (cx, cy, w, h, deg, id) in large {
        b.push(tilted(cx, cy, w, h, deg, id));
    }
    let exp: Vec<u32> = (0..6)
        .chain(10..14)
        .flat_map(|r| (0..3).map(move |w| r * 10 + w))
        .collect();
    vec![case("strokes".into(), b, exp)]
}

/// Notes over rows of 150-170 px words 150 px apart, one speck per band at any place.
fn specks_between_large_rows() -> Vec<Case> {
    // round-1 A (with drift on normal rows, salt 11) and the suite variant.
    let mut out = Vec::new();
    for seed in 0..200u32 {
        let mut rnd = rng(seed, 11);
        let mut b = Vec::new();
        let mut exp = Vec::new();
        for row in 0..6 {
            for w in 0..3 {
                let id = row * 10 + w;
                b.push(tilted(
                    300.0 + w as f32 * 500.0,
                    150.0 + row as f32 * 80.0 + (rnd() - 0.5) * 8.0,
                    400.0,
                    60.0,
                    0.0,
                    id as f32,
                ));
                exp.push(id);
            }
        }
        for row in 0..4 {
            let cy = 750.0 + row as f32 * 150.0;
            for w in 0..3 {
                let id = 100 + row * 10 + w;
                b.push(tilted(
                    300.0 + w as f32 * 500.0,
                    cy + (rnd() - 0.5) * 10.0,
                    400.0,
                    150.0 + rnd() * 20.0,
                    0.0,
                    id as f32,
                ));
                exp.push(id);
            }
            if row < 3 {
                b.push(tilted(
                    200.0 + rnd() * 1200.0,
                    cy + 75.0 + (rnd() - 0.5) * 20.0,
                    14.0,
                    16.0,
                    0.0,
                    1000.0 + row as f32,
                ));
            }
        }
        out.push(case(format!("seed {seed}"), b, exp));
    }
    out
}

/// Rows of 150-170 px words with up to 5 px of drift, 150 px apart, one speck per band.
fn specks_between_drifting_large_rows() -> Vec<Case> {
    (0..200u32)
        .map(|seed| {
            let mut rnd = rng(seed, 11);
            let large: Vec<(f32, f32)> = (0..12)
                .map(|_| (150.0 + rnd() * 20.0, (rnd() - 0.5) * 10.0))
                .collect();
            let (mut b, exp) =
                notes_above_large(150.0, |row, word| large[(row * 3 + word) as usize]);
            for band in 0..3 {
                let cy = 750.0 + band as f32 * 150.0 + 75.0 + (rnd() - 0.5) * 20.0;
                b.push(tilted(
                    200.0 + rnd() * 1200.0,
                    cy,
                    14.0,
                    16.0,
                    0.0,
                    1000.0 + band as f32,
                ));
            }
            case(format!("seed {seed}"), b, exp)
        })
        .collect()
}

/// Rows of slanted 117-209 px words 20-70 px apart, with two strokes of up to 134 px in each band.
fn strokes_between_large_rows() -> Vec<Case> {
    (0..300u32)
        .map(|seed| {
            let mut rnd = rng(seed, 17);
            let big = 130.0 + rnd() * 60.0;
            let pitch = big + 20.0 + rnd() * 50.0;
            let mut b = Vec::new();
            let mut exp = Vec::new();
            for row in 0..6 {
                for w in 0..3 {
                    let id = row * 10 + w;
                    b.push(tilted(
                        300.0 + w as f32 * 500.0,
                        150.0 + row as f32 * 80.0 + (rnd() - 0.5) * 8.0,
                        400.0,
                        60.0,
                        0.0,
                        id as f32,
                    ));
                    exp.push(id);
                }
            }
            for row in 0..4 {
                let cy = 750.0 + row as f32 * pitch;
                for w in 0..3 {
                    let id = 100 + row * 10 + w;
                    b.push(tilted(
                        300.0 + w as f32 * 500.0 + (rnd() - 0.5) * 60.0,
                        cy + (rnd() - 0.5) * 16.0,
                        380.0 + rnd() * 60.0,
                        big * (0.9 + rnd() * 0.2),
                        (rnd() - 0.5) * 4.0,
                        id as f32,
                    ));
                    exp.push(id);
                }
                if row < 3 {
                    for k in 0..2 {
                        let h = 14.0 + rnd() * (pitch - big + 50.0);
                        b.push(tilted(
                            150.0 + rnd() * 1300.0,
                            cy + pitch / 2.0 + (rnd() - 0.5) * 30.0,
                            10.0 + rnd() * 20.0,
                            h,
                            0.0,
                            1000.0 + (row * 2 + k) as f32,
                        ));
                    }
                }
            }
            case(format!("seed {seed}"), b, exp)
        })
        .collect()
}

/// Rows of large writing at several heights and spacings, with or without marks above or below each band.
fn large_row_spacings() -> Vec<Case> {
    let mut out = Vec::new();
    for (big, pitch, mark_dy, mw, mh, normal_rows) in [
        (150.0f32, 150.0f32, 75.0f32, 14.0f32, 16.0f32, 6u32),
        (150.0, 160.0, 80.0, 14.0, 16.0, 6),
        (150.0, 145.0, 72.0, 14.0, 16.0, 6),
        (120.0, 120.0, 60.0, 14.0, 16.0, 6),
        (150.0, 150.0, 75.0, 14.0, 16.0, 3),
        (150.0, 150.0, -70.0, 14.0, 16.0, 6),
        (150.0, 150.0, 75.0, 0.0, 0.0, 6),
        (150.0, 140.0, 70.0, 0.0, 0.0, 6),
    ] {
        let mut b = Vec::new();
        let mut exp = Vec::new();
        for row in 0..normal_rows {
            for w in 0..3 {
                let id = row * 10 + w;
                b.push(tilted(
                    300.0 + w as f32 * 500.0,
                    150.0 + row as f32 * 80.0,
                    400.0,
                    60.0,
                    0.0,
                    id as f32,
                ));
                exp.push(id);
            }
        }
        for row in 0..4 {
            let cy = 750.0 + row as f32 * pitch;
            for w in 0..3 {
                let id = 100 + row * 10 + w;
                b.push(tilted(
                    300.0 + w as f32 * 500.0,
                    cy,
                    400.0,
                    big,
                    0.0,
                    id as f32,
                ));
                exp.push(id);
            }
            if mw > 0.0 && row < 3 {
                b.push(tilted(
                    560.0,
                    cy + mark_dy,
                    mw,
                    mh,
                    0.0,
                    1000.0 + row as f32,
                ));
            }
        }
        out.push(case(
            format!("big {big} pitch {pitch} dy {mark_dy} m {mw} rows {normal_rows}"),
            b,
            exp,
        ));
    }
    out
}

/// A drawing wider than the one word per row standing to its right, then two full rows.
fn wide_drawing_beside_short_list() -> Vec<Case> {
    [
        (1200.0f32, 500.0f32, 5u32, 200.0f32),
        (1000.0, 450.0, 4, 220.0),
        (900.0, 400.0, 4, 200.0),
        (700.0, 450.0, 3, 220.0),
    ]
    .into_iter()
    .map(|(dw, dh, rows, ww)| {
        let mut b = vec![tilted(100.0 + dw / 2.0, 400.0, dw, dh, 0.0, 1000.0)];
        let mut exp = Vec::new();
        let top = 400.0 - dh / 2.0 + 50.0;
        for row in 0..rows {
            let id = row * 10;
            b.push(tilted(
                100.0 + dw + 200.0 + ww / 2.0,
                top + row as f32 * 90.0,
                ww,
                60.0,
                0.0,
                id as f32,
            ));
            exp.push(id);
        }
        for row in 0..2 {
            let id = 100 + row * 10;
            b.push(tilted(
                1200.0,
                400.0 + dh / 2.0 + 80.0 + row as f32 * 90.0,
                2000.0,
                60.0,
                0.0,
                id as f32,
            ));
            exp.push(id);
        }
        case(format!("{dw}x{dh} rows {rows}"), b, exp)
    })
    .collect()
}

/// Rows of two words between a stamp on the left and one on the right.
fn words_between_two_stamps() -> Vec<Case> {
    let mut b = vec![
        tilted(300.0, 400.0, 500.0, 450.0, 0.0, 1000.0),
        tilted(2100.0, 400.0, 500.0, 450.0, 0.0, 1001.0),
    ];
    for row in 0..5 {
        for w in 0..2 {
            b.push(tilted(
                950.0 + w as f32 * 500.0,
                220.0 + row as f32 * 90.0,
                300.0,
                60.0,
                0.0,
                (row * 10 + w) as f32,
            ));
        }
    }
    vec![case("two stamps".into(), b, rowmajor(0..5, 2))]
}

/// A stamp tilted up to 10° beside seven rows of four words, a quarter of them x-height words sitting low.
fn tilted_stamp_beside_x_height_words() -> Vec<Case> {
    (0..200u32)
        .map(|seed| {
            let mut rnd = rng(seed, 3);
            let sy = 300.0 + rnd() * 200.0;
            let sh = 300.0 + rnd() * 300.0;
            let mut b = vec![tilted(400.0, sy, 600.0, sh, (rnd() - 0.5) * 20.0, 1000.0)];
            let mut exp = Vec::new();
            for row in 0..7 {
                let cy = 150.0 + row as f32 * 85.0 + (rnd() - 0.5) * 10.0;
                for w in 0..4 {
                    let id = row * 10 + w;
                    let h = if rnd() < 0.25 {
                        30.0
                    } else {
                        55.0 + rnd() * 20.0
                    };
                    let cyw = if h < 40.0 { cy + 12.0 } else { cy };
                    b.push(tilted(
                        1080.0 + w as f32 * 380.0 + (rnd() - 0.5) * 40.0,
                        cyw,
                        200.0 + rnd() * 120.0,
                        h,
                        0.0,
                        id as f32,
                    ));
                    exp.push(id);
                }
            }
            case(format!("seed {seed}"), b, exp)
        })
        .collect()
}

/// A drop cap 1.9-3 line heights tall that opens the first row.
fn drop_caps() -> Vec<Case> {
    [1.9f32, 2.2, 2.6, 3.0]
        .into_iter()
        .map(|capk| {
            let ch = 60.0 * capk;
            let mut b = vec![tilted(140.0, 170.0 + ch / 2.0, 100.0, ch, 0.0, 0.0)];
            let mut exp = vec![0];
            for row in 0..5 {
                for w in 0..3 {
                    let id = (row + 1) * 10 + w;
                    let x0 = if (row as f32) * 75.0 < ch - 30.0 {
                        260.0
                    } else {
                        100.0
                    };
                    b.push(tilted(
                        x0 + 200.0 + w as f32 * 450.0,
                        200.0 + row as f32 * 75.0,
                        400.0,
                        60.0,
                        0.0,
                        id as f32,
                    ));
                    exp.push(id);
                }
            }
            case(format!("cap {capk}"), b, exp)
        })
        .collect()
}

/// A 170 px signature to the right of the last two rows.
fn signature_beside_last_rows() -> Vec<Case> {
    let mut b = Vec::new();
    for row in 0..5 {
        for w in 0..3 {
            b.push(tilted(
                300.0 + w as f32 * 450.0,
                150.0 + row as f32 * 80.0,
                400.0,
                60.0,
                0.0,
                (row * 10 + w) as f32,
            ));
        }
    }
    b.push(tilted(
        1900.0,
        150.0 + 3.5 * 80.0,
        500.0,
        170.0,
        0.0,
        1099.0,
    ));
    vec![case("signature".into(), b, rowmajor(0..5, 3))]
}

/// A thin stroke in the band between two rows of 160 px words.
fn stroke_bridging_large_rows() -> Vec<Case> {
    [
        (700.0f32, 80.0f32, 0.0f32),
        (550.0, 60.0, -10.0),
        (1250.0, 70.0, 10.0),
        (1700.0, 70.0, 0.0),
        (100.0, 70.0, 0.0),
        (550.0, 120.0, 0.0),
    ]
    .into_iter()
    .map(|(sx, sh, off)| {
        let mut b = Vec::new();
        for row in 0..6 {
            for w in 0..3 {
                b.push(tilted(
                    300.0 + w as f32 * 500.0,
                    150.0 + row as f32 * 80.0,
                    400.0,
                    60.0,
                    0.0,
                    (row * 10 + w) as f32,
                ));
            }
        }
        for row in 0..2 {
            for w in 0..3 {
                b.push(tilted(
                    300.0 + w as f32 * 500.0,
                    800.0 + row as f32 * 190.0,
                    400.0,
                    160.0,
                    0.0,
                    (100 + row * 10 + w) as f32,
                ));
            }
        }
        b.push(tilted(sx, 895.0 + off, 14.0, sh, 0.0, 1500.0));
        let mut exp = rowmajor(0..6, 3);
        exp.extend([100, 101, 102, 110, 111, 112]);
        case(format!("{sx} {sh} {off}"), b, exp)
    })
    .collect()
}

/// Two drawings of like height side by side (gap 50-600 px) to the left of rows of two words, then two full rows.
fn two_drawings_side_by_side() -> Vec<Case> {
    [
        (500.0f32, 450.0f32, 100.0f32, 5u32, 200.0f32),
        (400.0, 400.0, 60.0, 4, 250.0),
        (600.0, 500.0, 200.0, 5, 200.0),
        (300.0, 350.0, 50.0, 4, 300.0),
        (500.0, 450.0, 600.0, 5, 200.0),
    ]
    .into_iter()
    .map(|(dw, dh, gap, rows, ww)| {
        let x0 = 100.0 + dw / 2.0;
        let x1 = x0 + dw + gap;
        let mut b = vec![
            tilted(x0, 400.0, dw, dh, 0.0, 1000.0),
            tilted(x1, 400.0, dw, dh * 0.95, 0.0, 1001.0),
        ];
        let mut exp = Vec::new();
        let top = 400.0 - dh / 2.0 + 50.0;
        let tx = x1 + dw / 2.0 + 100.0 + ww / 2.0;
        for row in 0..rows {
            for w in 0..2 {
                let id = row * 10 + w;
                b.push(tilted(
                    tx + w as f32 * (ww + 60.0),
                    top + row as f32 * 90.0,
                    ww,
                    60.0,
                    0.0,
                    id as f32,
                ));
                exp.push(id);
            }
        }
        for row in 0..2 {
            let id = 100 + row * 10;
            b.push(tilted(
                1200.0,
                400.0 + dh / 2.0 + 80.0 + row as f32 * 90.0,
                2000.0,
                60.0,
                0.0,
                id as f32,
            ));
            exp.push(id);
        }
        case(format!("{dw}x{dh} gap {gap}"), b, exp)
    })
    .collect()
}

/// Rows holding one word of 117-209 px with two strokes in each band.
fn one_large_word_per_row() -> Vec<Case> {
    (0..300u32)
        .map(|seed| {
            let mut rnd = rng(seed, 29);
            let big = 130.0 + rnd() * 60.0;
            let pitch = big + 10.0 + rnd() * 50.0;
            let mut b = Vec::new();
            let mut exp = Vec::new();
            for row in 0..6 {
                for w in 0..3 {
                    let id = row * 10 + w;
                    b.push(tilted(
                        300.0 + w as f32 * 500.0,
                        150.0 + row as f32 * 80.0,
                        400.0,
                        60.0,
                        0.0,
                        id as f32,
                    ));
                    exp.push(id);
                }
            }
            for row in 0..4 {
                let cy = 750.0 + row as f32 * pitch;
                let id = 100 + row * 10;
                b.push(tilted(
                    500.0 + (rnd() - 0.5) * 80.0,
                    cy + (rnd() - 0.5) * 12.0,
                    500.0 + rnd() * 200.0,
                    big * (0.9 + rnd() * 0.2),
                    (rnd() - 0.5) * 3.0,
                    id as f32,
                ));
                exp.push(id);
                if row < 3 {
                    for k in 0..2 {
                        let h = 14.0 + rnd() * (pitch - big + 50.0);
                        b.push(tilted(
                            250.0 + rnd() * 600.0,
                            cy + pitch / 2.0 + (rnd() - 0.5) * 30.0,
                            10.0 + rnd() * 20.0,
                            h,
                            0.0,
                            1000.0 + (row * 2 + k) as f32,
                        ));
                    }
                }
            }
            case(format!("seed {seed}"), b, exp)
        })
        .collect()
}

/// One word of large writing per row with strokes in the bands, as listed.
fn one_large_word_per_row_listed() -> Vec<Case> {
    let mut b = Vec::new();
    for row in 0..6 {
        for w in 0..3 {
            b.push(tilted(
                300.0 + w as f32 * 500.0,
                150.0 + row as f32 * 80.0,
                400.0,
                60.0,
                0.0,
                (row * 10 + w) as f32,
            ));
        }
    }
    for (cx, cy, w, h, deg, id) in [
        (529.0, 753.0, 588.0, 163.0, 0.29, 100.0),
        (408.0, 845.0, 11.0, 86.0, 0.0, 1000.0),
        (520.0, 841.0, 17.0, 78.0, 0.0, 1001.0),
        (488.0, 926.0, 604.0, 156.0, -1.13, 110.0),
        (283.0, 1028.0, 16.0, 29.0, 0.0, 1002.0),
        (281.0, 1029.0, 23.0, 52.0, 0.0, 1003.0),
        (508.0, 1099.0, 577.0, 155.0, 0.81, 120.0),
        (501.0, 1204.0, 20.0, 20.0, 0.0, 1004.0),
        (641.0, 1179.0, 18.0, 78.0, 0.0, 1005.0),
        (538.0, 1277.0, 633.0, 168.0, -0.11, 130.0),
    ] {
        b.push(tilted(cx, cy, w, h, deg, id));
    }
    let mut exp = rowmajor(0..6, 3);
    exp.extend([100, 110, 120, 130]);
    vec![case("listed boxes".into(), b, exp)]
}

/// A drawing 1.4-2.7 times the height of the large writing to the left of its rows.
fn drawing_beside_large_rows() -> Vec<Case> {
    [
        (250.0f32, 150.0f32, 165.0f32),
        (300.0, 180.0, 190.0),
        (260.0, 150.0, 150.0),
        (400.0, 150.0, 160.0),
    ]
    .into_iter()
    .map(|(dh, big, pitch)| {
        let mut b = vec![tilted(300.0, 750.0 + pitch * 0.5, 400.0, dh, 0.0, 1000.0)];
        let mut exp = Vec::new();
        for row in 0..6 {
            for w in 0..3 {
                let id = row * 10 + w;
                b.push(tilted(
                    300.0 + w as f32 * 500.0,
                    150.0 + row as f32 * 80.0,
                    400.0,
                    60.0,
                    0.0,
                    id as f32,
                ));
                exp.push(id);
            }
        }
        for row in 0..3 {
            for w in 0..2 {
                let id = 100 + row * 10 + w;
                b.push(tilted(
                    800.0 + w as f32 * 500.0,
                    750.0 + row as f32 * pitch,
                    400.0,
                    big,
                    0.0,
                    id as f32,
                ));
                exp.push(id);
            }
        }
        case(format!("{dh} {big} {pitch}"), b, exp)
    })
    .collect()
}

/// A tilted stamp and a signature side by side to the right of six rows.
fn stamp_and_signature_side_by_side() -> Vec<Case> {
    [
        (300.0f32, 200.0f32, 50.0f32),
        (250.0, 170.0, 80.0),
        (350.0, 220.0, 100.0),
    ]
    .into_iter()
    .map(|(sh, gh, gap)| {
        let mut b = Vec::new();
        for row in 0..6 {
            for w in 0..2 {
                b.push(tilted(
                    300.0 + w as f32 * 450.0,
                    150.0 + row as f32 * 80.0,
                    400.0,
                    60.0,
                    0.0,
                    (row * 10 + w) as f32,
                ));
            }
        }
        b.push(tilted(1250.0, 350.0, 300.0, sh, 10.0, 1000.0));
        b.push(tilted(1600.0 + gap, 350.0, 400.0, gh, 0.0, 1001.0));
        case(format!("{sh} {gh} {gap}"), b, rowmajor(0..6, 2))
    })
    .collect()
}

/// Rows of two 150-170 px words 250-500 px apart along the row, one speck per band.
fn large_words_far_apart() -> Vec<Case> {
    (0..200u32)
        .map(|seed| {
            let mut rnd = rng(seed, 41);
            let big = 150.0 + rnd() * 20.0;
            let gapx = 250.0 + rnd() * 250.0;
            let mut b = Vec::new();
            let mut exp = Vec::new();
            for row in 0..6 {
                for w in 0..3 {
                    let id = row * 10 + w;
                    b.push(tilted(
                        300.0 + w as f32 * 500.0,
                        150.0 + row as f32 * 80.0,
                        400.0,
                        60.0,
                        0.0,
                        id as f32,
                    ));
                    exp.push(id);
                }
            }
            for row in 0..4 {
                let cy = 750.0 + row as f32 * 150.0;
                for w in 0..2 {
                    let id = 100 + row * 10 + w;
                    b.push(tilted(
                        300.0 + w as f32 * (400.0 + gapx),
                        cy + (rnd() - 0.5) * 10.0,
                        400.0,
                        big,
                        0.0,
                        id as f32,
                    ));
                    exp.push(id);
                }
                if row < 3 {
                    b.push(tilted(
                        200.0 + rnd() * 1200.0,
                        cy + 75.0 + (rnd() - 0.5) * 20.0,
                        14.0,
                        16.0,
                        0.0,
                        1000.0 + row as f32,
                    ));
                }
            }
            case(format!("seed {seed}"), b, exp)
        })
        .collect()
}

/// A page of 150-170 px words only, one speck per band.
fn page_of_large_writing() -> Vec<Case> {
    (0..200u32)
        .map(|seed| {
            let mut rnd = rng(seed, 53);
            let mut b = Vec::new();
            for row in 0..5 {
                let cy = 150.0 + row as f32 * 150.0;
                for w in 0..3 {
                    b.push(tilted(
                        300.0 + w as f32 * 500.0,
                        cy + (rnd() - 0.5) * 10.0,
                        400.0,
                        150.0 + rnd() * 20.0,
                        0.0,
                        (row * 10 + w) as f32,
                    ));
                }
                if row < 4 {
                    b.push(tilted(
                        200.0 + rnd() * 1200.0,
                        cy + 75.0 + (rnd() - 0.5) * 20.0,
                        14.0,
                        16.0,
                        0.0,
                        1000.0 + row as f32,
                    ));
                }
            }
            case(format!("seed {seed}"), b, rowmajor(0..5, 3))
        })
        .collect()
}

/// Six line boxes slanted 2-5°, 90 px apart.
fn slanted_line_boxes() -> Vec<Case> {
    [
        (2000.0f32, 2.0f32),
        (2000.0, 3.0),
        (2000.0, 5.0),
        (1000.0, 4.0),
    ]
    .into_iter()
    .map(|(w, deg)| {
        let b = (0..6)
            .map(|i| tilted(1240.0, 200.0 + i as f32 * 90.0, w, 60.0, deg, i as f32))
            .collect();
        case(format!("{w} {deg}"), b, (0..6).collect())
    })
    .collect()
}

/// Eight rows of five word boxes on a 1-4° slope, each box tilted with its row.
fn slanted_word_rows() -> Vec<Case> {
    // Word boxes on rows slanted 1-4 degrees, each word tilted by the row slope.
    (0..200u32)
        .map(|seed| {
            let mut rnd = rng(seed, 61);
            let deg = 1.0 + rnd() * 3.0;
            let slope = deg.to_radians().tan();
            let mut b = Vec::new();
            for row in 0..8 {
                for word in 0..5 {
                    let cx = 200.0 + word as f32 * 420.0 + rnd() * 30.0;
                    let cy = 150.0 + row as f32 * 85.0 + cx * slope + (rnd() - 0.5) * 8.0;
                    b.push(tilted(
                        cx,
                        cy,
                        260.0,
                        50.0 + rnd() * 20.0,
                        deg,
                        (row * 10 + word) as f32,
                    ));
                }
            }
            case(format!("seed {seed} deg {deg:.1}"), b, rowmajor(0..8, 5))
        })
        .collect()
}

/// Eight rows of six words, about a third of them narrow (a lone l, I or 1).
fn rows_with_narrow_words() -> Vec<Case> {
    (0..300u32)
        .map(|seed| {
            let mut rnd = rng(seed, 71);
            let pitch = 75.0 + rnd() * 25.0;
            let mut b = Vec::new();
            for row in 0..8 {
                let mut x = 120.0 + rnd() * 40.0;
                for word in 0..6 {
                    let narrow = rnd() < 0.3;
                    let (w, h) = if narrow {
                        (14.0 + rnd() * 14.0, 50.0 + rnd() * 25.0)
                    } else {
                        (120.0 + rnd() * 250.0, 45.0 + rnd() * 30.0)
                    };
                    let cy = 150.0 + row as f32 * pitch + (rnd() - 0.5) * 12.0;
                    b.push(tilted(x + w / 2.0, cy, w, h, 0.0, (row * 10 + word) as f32));
                    x += w + 40.0 + rnd() * 60.0;
                }
            }
            case(format!("seed {seed}"), b, rowmajor(0..8, 6))
        })
        .collect()
}

/// Two drawings of 300-700 x 300-600 px, 40-740 px apart, beside rows of one to three words.
fn two_drawings_random() -> Vec<Case> {
    (0..300u32)
        .map(|seed| {
            let mut rnd = rng(seed, 73);
            let dw = 300.0 + rnd() * 400.0;
            let dh = 300.0 + rnd() * 300.0;
            let gap = 40.0 + rnd() * 700.0;
            let words = 1 + (rnd() * 3.0) as u32;
            let ww = 150.0 + rnd() * 100.0;
            let x0 = 80.0 + dw / 2.0;
            let x1 = x0 + dw + gap;
            let mut b = vec![
                tilted(x0, 400.0, dw, dh, (rnd() - 0.5) * 6.0, 1000.0),
                tilted(
                    x1,
                    400.0 + (rnd() - 0.5) * 40.0,
                    dw * (0.8 + rnd() * 0.4),
                    dh * (0.85 + rnd() * 0.3),
                    0.0,
                    1001.0,
                ),
            ];
            let top = 400.0 - dh / 2.0 + 40.0;
            let rows = ((dh - 60.0) / 90.0) as u32;
            let tx = x1 + dw / 2.0 + 80.0 + ww / 2.0;
            let mut exp = Vec::new();
            for row in 0..rows {
                for w in 0..words {
                    let id = row * 10 + w;
                    b.push(tilted(
                        tx + w as f32 * (ww + 50.0),
                        top + row as f32 * 90.0 + (rnd() - 0.5) * 10.0,
                        ww,
                        55.0 + rnd() * 15.0,
                        0.0,
                        id as f32,
                    ));
                    exp.push(id);
                }
            }
            for row in 0..2 {
                let id = 100 + row * 10;
                b.push(tilted(
                    1400.0,
                    400.0 + dh / 2.0 + 90.0 + row as f32 * 90.0,
                    2400.0,
                    60.0,
                    0.0,
                    id as f32,
                ));
                exp.push(id);
            }
            case(format!("seed {seed}"), b, exp)
        })
        .collect()
}

/// A small word written in each band between rows of large writing.
fn inserted_words_between_large_rows() -> Vec<Case> {
    (0..100u32)
        .map(|seed| {
            let mut rnd = rng(seed, 79);
            let (mut b, exp) =
                notes_above_large(190.0, |_, _| (150.0 + rnd() * 20.0, (rnd() - 0.5) * 10.0));
            let mut rnd = rng(seed, 83);
            for band in 0..3 {
                b.push(tilted(
                    300.0 + rnd() * 1000.0,
                    750.0 + band as f32 * 190.0 + 95.0,
                    200.0,
                    50.0,
                    0.0,
                    1000.0 + band as f32,
                ));
            }
            case(format!("seed {seed}"), b, exp)
        })
        .collect()
}

/// A heading two to three line heights tall above five rows.
fn heading_over_rows() -> Vec<Case> {
    let mut out = Vec::new();
    for k in [2.0f32, 2.5, 3.0] {
        let mut b = vec![tilted(900.0, 120.0, 900.0, 60.0 * k, 0.0, 0.0)];
        let mut exp = vec![0];
        for row in 0..5 {
            for w in 0..3 {
                let id = (row + 1) * 10 + w;
                b.push(tilted(
                    300.0 + w as f32 * 450.0,
                    120.0 + 30.0 * k + 60.0 + row as f32 * 75.0,
                    400.0,
                    60.0,
                    0.0,
                    id as f32,
                ));
                exp.push(id);
            }
        }
        out.push(case(format!("heading {k}"), b, exp));
    }
    out
}

#[test]
fn close_rows_chain_keep_reading_order() {
    accept(close_rows_chain());
}

#[test]
fn drifting_rows_keep_reading_order() {
    accept(drifting_rows());
}

#[test]
fn tall_box_right_of_two_lines_keep_reading_order() {
    accept(tall_box_right_of_two_lines());
}

#[test]
fn tall_box_left_of_two_lines_keep_reading_order() {
    accept(tall_box_left_of_two_lines());
}

#[test]
fn rising_rows_with_short_word_keep_reading_order() {
    accept(rising_rows_with_short_word());
}

#[test]
fn rows_of_mixed_word_heights_keep_reading_order() {
    accept(rows_of_mixed_word_heights());
}

#[test]
fn small_box_between_touching_rows_keep_reading_order() {
    accept(small_box_between_touching_rows());
}

#[test]
fn short_word_low_at_row_end_keep_reading_order() {
    accept(short_word_low_at_row_end());
}

#[test]
fn touching_rows_with_marks_keep_reading_order() {
    accept(touching_rows_with_marks());
}

#[test]
fn mark_between_tall_and_short_words_keep_reading_order() {
    accept(mark_between_tall_and_short_words());
}

#[test]
fn specks_outnumbering_words_keep_reading_order() {
    accept(specks_outnumbering_words());
}

#[test]
fn drawing_beside_word_rows_keep_reading_order() {
    accept(drawing_beside_word_rows());
}

#[test]
fn stamp_beside_line_boxes_keep_reading_order() {
    accept(stamp_beside_line_boxes());
}

#[test]
fn mark_beside_a_stamp_keep_reading_order() {
    accept(mark_beside_a_stamp());
}

#[test]
fn marks_where_large_rows_touch_keep_reading_order() {
    accept(marks_where_large_rows_touch());
}

#[test]
fn commas_ending_large_rows_keep_reading_order() {
    accept(commas_ending_large_rows());
}

#[test]
fn strokes_between_slanted_large_rows_keep_reading_order() {
    accept(strokes_between_slanted_large_rows());
}

#[test]
fn specks_between_large_rows_keep_reading_order() {
    accept(specks_between_large_rows());
}

#[test]
fn specks_between_drifting_large_rows_keep_reading_order() {
    accept(specks_between_drifting_large_rows());
}

#[test]
fn strokes_between_large_rows_keep_reading_order() {
    accept(strokes_between_large_rows());
}

#[test]
fn large_row_spacings_keep_reading_order() {
    accept(large_row_spacings());
}

#[test]
fn wide_drawing_beside_short_list_keep_reading_order() {
    accept(wide_drawing_beside_short_list());
}

#[test]
fn words_between_two_stamps_keep_reading_order() {
    accept(words_between_two_stamps());
}

#[test]
fn tilted_stamp_beside_x_height_words_keep_reading_order() {
    accept(tilted_stamp_beside_x_height_words());
}

#[test]
fn drop_caps_keep_reading_order() {
    accept(drop_caps());
}

#[test]
fn signature_beside_last_rows_keep_reading_order() {
    accept(signature_beside_last_rows());
}

#[test]
fn stroke_bridging_large_rows_keep_reading_order() {
    accept(stroke_bridging_large_rows());
}

#[test]
fn two_drawings_side_by_side_keep_reading_order() {
    accept(two_drawings_side_by_side());
}

#[test]
fn one_large_word_per_row_keep_reading_order() {
    accept(one_large_word_per_row());
}

#[test]
fn one_large_word_per_row_listed_keep_reading_order() {
    accept(one_large_word_per_row_listed());
}

#[test]
fn drawing_beside_large_rows_keep_reading_order() {
    accept(drawing_beside_large_rows());
}

#[test]
fn stamp_and_signature_side_by_side_keep_reading_order() {
    accept(stamp_and_signature_side_by_side());
}

#[test]
fn large_words_far_apart_keep_reading_order() {
    accept(large_words_far_apart());
}

#[test]
fn page_of_large_writing_keep_reading_order() {
    accept(page_of_large_writing());
}

/// Two short rows ending near x = 890 and a word on the right half-way
/// between them, overlapping each by about 40 % of its height, above two
/// full rows. The word stands as its own row between the two short rows.
fn word_between_two_short_rows() -> Vec<Case> {
    let mut out = Vec::new();
    for (h, pitch, jh) in [
        (50.0f32, 70.0f32, 60.0f32),
        (60.0, 110.0, 100.0),
        (60.0, 90.0, 70.0),
        (55.0, 80.0, 65.0),
    ] {
        for jx in [0.0f32, 60.0, 150.0] {
            let mut b = Vec::new();
            let mut exp = Vec::new();
            for row in 0..4u32 {
                let n = if row < 2 { 3 } else { 5 };
                for k in 0..n {
                    let id = row * 10 + k;
                    b.push(tilted(
                        200.0 + k as f32 * 260.0,
                        200.0 + row as f32 * pitch,
                        220.0,
                        h,
                        0.0,
                        id as f32,
                    ));
                    exp.push(id);
                }
                if row == 0 {
                    exp.push(99);
                }
            }
            b.push(tilted(
                970.0 + jx,
                200.0 + pitch / 2.0,
                200.0,
                jh,
                0.0,
                99.0,
            ));
            out.push(case(format!("h {h} pitch {pitch} J {jh} at +{jx}"), b, exp));
        }
    }
    out
}

#[test]
fn slanted_line_boxes_keep_reading_order() {
    accept(slanted_line_boxes());
}

#[test]
fn slanted_word_rows_keep_reading_order() {
    accept(slanted_word_rows());
}

#[test]
fn rows_with_narrow_words_keep_reading_order() {
    accept(rows_with_narrow_words());
}

#[test]
fn two_drawings_random_keep_reading_order() {
    accept(two_drawings_random());
}

#[test]
fn inserted_words_between_large_rows_keep_reading_order() {
    accept(inserted_words_between_large_rows());
}

#[test]
fn heading_over_rows_keep_reading_order() {
    accept(heading_over_rows());
}

#[test]
fn word_between_two_short_rows_keep_reading_order() {
    accept(word_between_two_short_rows());
}
