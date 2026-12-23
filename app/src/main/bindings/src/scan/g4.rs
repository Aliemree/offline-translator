//! CCITT Group 4 (T.6) coding of bilevel pages for `/CCITTFaxDecode`
//! image streams with `/K -1` and `/BlackIs1 false`.

use fax::encoder::Encoder;
use fax::{Color, VecWriter};
use image::GrayImage;

use super::ScanError;
use super::enhance::MAX_LONG_SIDE;

// The coder counts columns in 16 bits; processed pages never exceed it.
const _: () = assert!(MAX_LONG_SIDE <= u16::MAX as u32);

/// Pixels darker than this are black; bilevel pages hold only 0 and 255.
const BLACK_BELOW: u8 = 128;

/// Encodes a bilevel page as a G4 bit stream ending with EOFB. Values below
/// 128 are black, all others white. A page wider than the coder's 16-bit
/// column count is rejected with `InvalidInput`.
pub(crate) fn encode_g4(bilevel: &GrayImage) -> Result<Vec<u8>, ScanError> {
    let (w, h) = bilevel.dimensions();
    let width =
        u16::try_from(w).map_err(|_| ScanError::invalid("page wider than the G4 column limit"))?;
    let mut encoder = Encoder::new(VecWriter::new());
    for y in 0..h {
        let row = &bilevel.as_raw()[(y * w) as usize..((y + 1) * w) as usize];
        let pels = row.iter().map(|&p| {
            if p < BLACK_BELOW {
                Color::Black
            } else {
                Color::White
            }
        });
        // VecWriter cannot fail: its error type is `Infallible`.
        let Ok(()) = encoder.encode_line(pels, width);
    }
    let Ok(writer) = encoder.finish();
    Ok(writer.finish())
}

/// Decodes a G4 bit stream into a page of 0 (black) and 255 (white).
#[cfg(test)]
pub(crate) fn decode_g4(data: &[u8], w: u32, h: u32) -> GrayImage {
    let mut out = GrayImage::new(w, h);
    let mut y = 0u32;
    fax::decoder::decode_g4(data.iter().copied(), w as u16, Some(h as u16), |line| {
        for (x, pel) in fax::decoder::pels(line, w as u16).enumerate() {
            let v = match pel {
                Color::Black => 0,
                Color::White => 255,
            };
            out.put_pixel(x as u32, y, image::Luma([v]));
        }
        y += 1;
    })
    .expect("valid G4 stream");
    out
}

#[cfg(test)]
pub(crate) mod tests {
    use super::*;
    use image::Luma;

    /// A deterministic A4 bilevel page at 300 dpi: text-like line blocks,
    /// a framed box, thin rules and isolated specks, so every G4 coding
    /// mode (pass, horizontal, vertical) is exercised.
    pub(crate) fn synthetic_bilevel(w: u32, h: u32) -> GrayImage {
        let mut img = GrayImage::from_pixel(w, h, Luma([255]));
        let mut seed = 0x2545_f491_u32;
        let mut next = move || {
            seed ^= seed << 13;
            seed ^= seed >> 17;
            seed ^= seed << 5;
            seed
        };
        let margin = w / 10;
        let mut y = h / 12;
        while y + 40 < h - h / 12 {
            let mut x = margin;
            while x < w - margin {
                let word = 20 + next() % 140;
                let tall = 22 + next() % 14;
                for yy in y..(y + tall).min(h) {
                    for xx in x..(x + word).min(w - margin) {
                        if (xx * 7 + yy * 3 + next() % 5) % 9 < 5 {
                            img.put_pixel(xx, yy, Luma([0]));
                        }
                    }
                }
                x += word + 18 + next() % 20;
            }
            y += 58;
        }
        for x in margin..w - margin {
            img.put_pixel(x, h / 20, Luma([0]));
            img.put_pixel(x, h - h / 20, Luma([0]));
        }
        for _ in 0..400 {
            let (x, y) = (next() % w, next() % h);
            img.put_pixel(x, y, Luma([0]));
        }
        img
    }

    #[test]
    fn g4_round_trip_with_fax() {
        let page = synthetic_bilevel(2480, 3508);
        let coded = encode_g4(&page).unwrap();
        assert!(
            coded.len() < page.as_raw().len() / 8,
            "G4 must compress the page"
        );
        assert!(decode_g4(&coded, 2480, 3508) == page);
    }

    #[test]
    fn page_wider_than_the_column_limit_is_rejected() {
        let page = GrayImage::from_pixel(u16::MAX as u32 + 1, 1, Luma([255]));
        assert!(matches!(
            encode_g4(&page),
            Err(ScanError::InvalidInput { .. })
        ));
    }

    #[test]
    fn all_white_and_all_black_rows_round_trip() {
        let mut page = GrayImage::from_pixel(97, 5, Luma([255]));
        for x in 0..97 {
            page.put_pixel(x, 2, Luma([0]));
        }
        page.put_pixel(96, 4, Luma([0]));
        assert!(decode_g4(&encode_g4(&page).unwrap(), 97, 5) == page);
    }
}
