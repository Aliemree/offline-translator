//! Memory bound of opening a password-protected PDF.
//!
//! `pdf_unlock` writes the decrypted copy of a whole book. MuPDF allocates with the C allocator,
//! so a Rust counting allocator cannot see it; the test measures the peak resident set size of a
//! child process that runs only the unlock. The book is a scanned book in miniature: many pages,
//! each with one incompressible image. Its decrypted copy must reach the disk as it is written,
//! so the peak grows by far less than the size of the book.

#![cfg(feature = "pdf")]

use std::fmt::Write as _;
use std::path::{Path, PathBuf};
use std::process::Command;

use bindings::pdf_unlock::pdf_unlock;
use mupdf::pdf::{Encryption, PdfDocument, PdfWriteOptions};

const PAGES: usize = 96;
const SIDE: usize = 512;
const IMAGE_BYTES: usize = SIDE * SIDE * 3;
const BOOK_BYTES: usize = PAGES * IMAGE_BYTES;
const PASSWORD: &str = "okuma123";
const CHILD_ENV: &str = "OKUMAHANE_UNLOCK_MEMORY_CHILD";
const CHILD_SCRATCH_ENV: &str = "OKUMAHANE_UNLOCK_MEMORY_SCRATCH";

#[repr(C)]
struct RUsage {
    times: [i64; 4],
    max_rss: i64,
    rest: [i64; 13],
}

unsafe extern "C" {
    fn getrusage(who: i32, usage: *mut RUsage) -> i32;
}

/// Peak resident set size of this process in bytes.
fn peak_rss() -> u64 {
    let mut usage = RUsage {
        times: [0; 4],
        max_rss: 0,
        rest: [0; 13],
    };
    assert_eq!(unsafe { getrusage(0, &mut usage) }, 0);
    let unit = if cfg!(target_os = "macos") { 1 } else { 1024 };
    usage.max_rss as u64 * unit
}

/// A PDF of [`PAGES`] pages, each showing one raw RGB image of pseudo-random bytes, so neither
/// MuPDF nor the encryption can make the book smaller.
fn write_plain_book(path: &Path) {
    let mut out: Vec<u8> = b"%PDF-1.7\n".to_vec();
    let mut offsets = vec![0usize; 3 + PAGES * 3];
    let mut object = |out: &mut Vec<u8>, num: usize, body: &[u8]| {
        offsets[num] = out.len();
        out.extend_from_slice(format!("{num} 0 obj\n").as_bytes());
        out.extend_from_slice(body);
        out.extend_from_slice(b"\nendobj\n");
    };
    object(&mut out, 1, b"<< /Type /Catalog /Pages 2 0 R >>");
    let mut kids = String::new();
    for p in 0..PAGES {
        write!(kids, "{} 0 R ", 3 + p * 3).unwrap();
    }
    object(
        &mut out,
        2,
        format!("<< /Type /Pages /Kids [{kids}] /Count {PAGES} >>").as_bytes(),
    );
    let mut seed = 0x9E37_79B9_7F4A_7C15u64;
    for p in 0..PAGES {
        let (page, content, image) = (3 + p * 3, 4 + p * 3, 5 + p * 3);
        object(
            &mut out,
            page,
            format!(
                "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 595 842] \
                 /Resources << /XObject << /Im0 {image} 0 R >> >> /Contents {content} 0 R >>"
            )
            .as_bytes(),
        );
        let draw = b"q 595 0 0 842 0 0 cm /Im0 Do Q";
        let mut body = format!("<< /Length {} >>\nstream\n", draw.len()).into_bytes();
        body.extend_from_slice(draw);
        body.extend_from_slice(b"\nendstream");
        object(&mut out, content, &body);
        let mut pixels = Vec::with_capacity(IMAGE_BYTES);
        while pixels.len() < IMAGE_BYTES {
            seed ^= seed << 13;
            seed ^= seed >> 7;
            seed ^= seed << 17;
            pixels.extend_from_slice(&seed.to_le_bytes());
        }
        pixels.truncate(IMAGE_BYTES);
        let mut body = format!(
            "<< /Type /XObject /Subtype /Image /Width {SIDE} /Height {SIDE} \
             /ColorSpace /DeviceRGB /BitsPerComponent 8 /Length {IMAGE_BYTES} >>\nstream\n"
        )
        .into_bytes();
        body.extend_from_slice(&pixels);
        body.extend_from_slice(b"\nendstream");
        object(&mut out, image, &body);
    }
    let xref = out.len();
    let mut table = format!("xref\n0 {}\n0000000000 65535 f \n", offsets.len());
    for offset in &offsets[1..] {
        writeln!(table, "{offset:010} 00000 n ").unwrap();
    }
    write!(
        table,
        "trailer\n<< /Size {} /Root 1 0 R >>\nstartxref\n{xref}\n%%EOF\n",
        offsets.len()
    )
    .unwrap();
    out.extend_from_slice(table.as_bytes());
    std::fs::write(path, out).unwrap();
}

fn write_encrypted_book(dir: &Path) -> PathBuf {
    let plain = dir.join("plain.pdf");
    write_plain_book(&plain);
    let pdf = PdfDocument::open(plain.to_str().unwrap()).unwrap();
    let mut options = PdfWriteOptions::default();
    options
        .set_encryption(Encryption::Aes256)
        .set_owner_password("sahip")
        .set_user_password(PASSWORD);
    let book = dir.join("book.pdf");
    pdf.save_with_options(book.to_str().unwrap(), options)
        .unwrap();
    drop(pdf);
    std::fs::remove_file(plain).unwrap();
    book
}

/// Child process: unlocks the book once and reports its peak RSS before and after.
fn run_child(book: &str, scratch: &str) {
    let before = peak_rss();
    let fd = pdf_unlock(book.into(), PASSWORD.into(), scratch.into()).unwrap();
    let after = peak_rss();
    let copy = unsafe { <std::fs::File as std::os::fd::FromRawFd>::from_raw_fd(fd) };
    let len = copy.metadata().unwrap().len();
    println!("UNLOCK_RSS {before} {after} {len}");
}

#[test]
fn unlocking_a_large_book_does_not_hold_the_book_in_memory() {
    if let Ok(book) = std::env::var(CHILD_ENV) {
        run_child(&book, &std::env::var(CHILD_SCRATCH_ENV).unwrap());
        return;
    }
    let dir = std::env::temp_dir().join(format!("unlock-memory-{}", std::process::id()));
    let scratch = dir.join("scratch");
    std::fs::create_dir_all(&scratch).unwrap();
    let book = write_encrypted_book(&dir);
    let output = Command::new(std::env::current_exe().unwrap())
        .args([
            "--exact",
            "unlocking_a_large_book_does_not_hold_the_book_in_memory",
            "--nocapture",
            "--test-threads=1",
        ])
        .env(CHILD_ENV, &book)
        .env(CHILD_SCRATCH_ENV, &scratch)
        .output()
        .unwrap();
    let stdout = String::from_utf8_lossy(&output.stdout);
    assert!(
        output.status.success(),
        "child failed: {stdout}\n{}",
        String::from_utf8_lossy(&output.stderr)
    );
    let line = stdout
        .lines()
        .find_map(|l| l.split_once("UNLOCK_RSS ").map(|(_, report)| report))
        .unwrap_or_else(|| panic!("no report: {stdout}"));
    let numbers: Vec<u64> = line
        .split_whitespace()
        .map(|n| n.parse().unwrap())
        .collect();
    let (before, after, copy_len) = (numbers[0], numbers[1], numbers[2]);
    let leftovers = std::fs::read_dir(&scratch).unwrap().count();
    std::fs::remove_dir_all(&dir).ok();
    assert!(
        copy_len as usize >= BOOK_BYTES,
        "the copy holds {copy_len} bytes, the images alone {BOOK_BYTES}"
    );
    assert_eq!(leftovers, 0, "the scratch directory keeps a named copy");
    let growth = after.saturating_sub(before);
    assert!(
        growth < (BOOK_BYTES / 4) as u64,
        "peak RSS grew by {} MiB while unlocking a {} MiB book",
        growth >> 20,
        BOOK_BYTES >> 20
    );
}
