//! Opening PDFs protected by a user password.
//!
//! A book stays on disk exactly as the user added it, encrypted. To read it, the app asks for the
//! password and [`pdf_unlock`] writes a decrypted copy of the document into a file whose name is
//! removed at once; the app owns its file descriptor. Every reader of the book (the platform
//! renderer, text extraction, OCR) opens that copy through `/proc/self/fd/<fd>`, so the password
//! itself is needed only once and is never kept. The copy is gone when the last descriptor to it
//! is closed, at the latest when the process ends.

use std::fs::File;
use std::io::{Seek, SeekFrom, Write};
use std::os::fd::IntoRawFd;
use std::path::Path;

use mupdf::Document;
use mupdf::pdf::{Encryption, PdfDocument, PdfWriteOptions};

use crate::book_extract::{BookExtractError, guarded};

#[derive(Debug, thiserror::Error, uniffi::Error)]
pub enum PdfUnlockError {
    /// The password does not open the document.
    #[error("wrong password")]
    WrongPassword,
    /// The document could not be read or its copy could not be written.
    #[error("{reason}")]
    Failed { reason: String },
}

/// True when `path` is a PDF that opens only with a user password. A document encrypted with an
/// owner password alone (an empty user password) opens without one and is false.
#[uniffi::export]
pub fn pdf_needs_password(path: String) -> Result<bool, BookExtractError> {
    guarded("password check", || {
        let doc = Document::open(path.as_str()).map_err(|e| BookExtractError::Open {
            reason: e.to_string(),
        })?;
        doc.needs_password().map_err(|e| BookExtractError::Open {
            reason: e.to_string(),
        })
    })
}

/// Opens the PDF at `path` with `password` and returns a file descriptor holding the document
/// without encryption. The caller owns the descriptor and closes it.
///
/// The copy is written to a file in `scratch_dir` that is unlinked before this function returns,
/// so no name leads to it.
#[uniffi::export]
pub fn pdf_unlock(
    path: String,
    password: String,
    scratch_dir: String,
) -> Result<i32, PdfUnlockError> {
    std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        unlock(&path, &password, &scratch_dir)
    }))
    .unwrap_or_else(|_| {
        Err(PdfUnlockError::Failed {
            reason: "unlock: the document could not be read".to_string(),
        })
    })
}

fn failed(e: impl std::fmt::Display) -> PdfUnlockError {
    PdfUnlockError::Failed {
        reason: e.to_string(),
    }
}

fn unlock(path: &str, password: &str, scratch_dir: &str) -> Result<i32, PdfUnlockError> {
    let mut doc = Document::open(path).map_err(failed)?;
    if doc.needs_password().map_err(failed)? && !doc.authenticate(password).map_err(failed)? {
        return Err(PdfUnlockError::WrongPassword);
    }
    let pdf = PdfDocument::try_from(doc).map_err(failed)?;
    let mut options = PdfWriteOptions::default();
    options.set_encryption(Encryption::None);
    let mut out = anonymous_file(Path::new(scratch_dir)).map_err(failed)?;
    pdf.write_to_with_options(&mut out, options)
        .map_err(failed)?;
    out.flush().map_err(failed)?;
    out.seek(SeekFrom::Start(0)).map_err(failed)?;
    Ok(out.into_raw_fd())
}

/// A readable and writable file in `dir` whose name is removed at once, so only the descriptor
/// leads to it and the kernel frees it when the last descriptor closes, the end of the process
/// included. An anonymous memory file (`memfd`) is not used: Android's SELinux policy refuses to
/// open one again through `/proc/self/fd`, which is how every reader opens the copy.
fn anonymous_file(dir: &Path) -> std::io::Result<File> {
    let name = dir.join(format!(
        "unlock-{}-{}.pdf",
        std::process::id(),
        std::time::SystemTime::now()
            .duration_since(std::time::UNIX_EPOCH)
            .map(|d| d.as_nanos())
            .unwrap_or(0)
    ));
    let file = std::fs::OpenOptions::new()
        .read(true)
        .write(true)
        .create_new(true)
        .open(&name)?;
    std::fs::remove_file(&name)?;
    Ok(file)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::book_extract::page_layouts;
    use crate::test_pdf::{TestPage, write_test_pdf};
    use std::io::Read;
    use std::os::fd::FromRawFd;
    use std::path::PathBuf;

    const USER: &str = "gizli şifre";
    const OWNER: &str = "sahip";

    fn plain() -> PathBuf {
        let mut page = TestPage::a4();
        page.texts.push((72.0, 760.0, 14.0, "Parolalı kitap"));
        write_test_pdf(&[page])
    }

    /// `plain()` saved with AES-256 under [`USER`] and [`OWNER`]; an empty `user` makes an
    /// owner-password-only file.
    fn encrypted(user: &str) -> PathBuf {
        let source = plain();
        let pdf = PdfDocument::open(source.to_str().unwrap()).unwrap();
        let mut options = PdfWriteOptions::default();
        options
            .set_encryption(Encryption::Aes256)
            .set_owner_password(OWNER)
            .set_user_password(user);
        let out = source.with_extension("enc.pdf");
        pdf.save_with_options(out.to_str().unwrap(), options)
            .unwrap();
        std::fs::remove_file(source).ok();
        out
    }

    fn text_of(path: &Path) -> String {
        let layout = page_layouts(path.to_string_lossy().into_owned(), vec![0]).unwrap();
        layout[0]
            .blocks
            .iter()
            .flat_map(|b| b.lines.iter().map(|l| l.text.clone()))
            .collect::<Vec<_>>()
            .join("\n")
    }

    fn scratch() -> String {
        std::env::temp_dir().to_string_lossy().into_owned()
    }

    /// The bytes behind `fd`, written to a temporary file so path-based readers can open them.
    fn copy_of(fd: i32) -> PathBuf {
        let mut file = unsafe { File::from_raw_fd(fd) };
        let mut bytes = Vec::new();
        file.read_to_end(&mut bytes).unwrap();
        let out = plain().with_extension("unlocked.pdf");
        std::fs::write(&out, bytes).unwrap();
        out
    }

    #[test]
    fn user_password_pdf_needs_password_and_hides_its_text() {
        let path = encrypted(USER);
        assert!(pdf_needs_password(path.to_string_lossy().into_owned()).unwrap());
        let read = page_layouts(path.to_string_lossy().into_owned(), vec![0]);
        assert!(
            matches!(read, Err(BookExtractError::NeedsPassword)),
            "{read:?}"
        );
    }

    #[test]
    fn owner_password_only_pdf_opens_without_password() {
        let path = encrypted("");
        assert!(!pdf_needs_password(path.to_string_lossy().into_owned()).unwrap());
        assert!(text_of(&path).contains("Parolalı kitap"));
    }

    #[test]
    fn plain_pdf_needs_no_password() {
        assert!(!pdf_needs_password(plain().to_string_lossy().into_owned()).unwrap());
    }

    #[test]
    fn wrong_password_is_refused() {
        let path = encrypted(USER);
        let result = pdf_unlock(
            path.to_string_lossy().into_owned(),
            "yanlış".into(),
            scratch(),
        );
        assert!(
            matches!(result, Err(PdfUnlockError::WrongPassword)),
            "{result:?}"
        );
    }

    #[test]
    fn right_password_gives_an_unencrypted_copy_with_the_text() {
        let path = encrypted(USER);
        let fd = pdf_unlock(path.to_string_lossy().into_owned(), USER.into(), scratch()).unwrap();
        let copy = copy_of(fd);
        assert!(!pdf_needs_password(copy.to_string_lossy().into_owned()).unwrap());
        assert!(text_of(&copy).contains("Parolalı kitap"));
    }

    #[test]
    fn owner_password_only_pdf_unlocks_with_any_password() {
        let path = encrypted("");
        let fd = pdf_unlock(
            path.to_string_lossy().into_owned(),
            String::new(),
            scratch(),
        )
        .unwrap();
        assert!(text_of(&copy_of(fd)).contains("Parolalı kitap"));
    }

    #[test]
    fn the_copy_leaves_no_file_in_the_scratch_directory() {
        let dir = std::env::temp_dir().join(format!("unlock-scratch-{}", std::process::id()));
        std::fs::create_dir_all(&dir).unwrap();
        let path = encrypted(USER);
        let fd = pdf_unlock(
            path.to_string_lossy().into_owned(),
            USER.into(),
            dir.to_string_lossy().into_owned(),
        )
        .unwrap();
        assert_eq!(std::fs::read_dir(&dir).unwrap().count(), 0);
        drop(unsafe { File::from_raw_fd(fd) });
        std::fs::remove_dir(dir).ok();
    }

    #[test]
    fn a_missing_file_fails_without_panicking() {
        let result = pdf_unlock("/no/such/book.pdf".into(), USER.into(), scratch());
        assert!(
            matches!(result, Err(PdfUnlockError::Failed { .. })),
            "{result:?}"
        );
    }

    /// Writes the instrumented-test asset `library/password.pdf`: the PDF at
    /// `OKUMAHANE_FIXTURE_SRC` saved with AES-256 under the user password `okuma123`.
    /// Run with `OKUMAHANE_FIXTURE_SRC=<in> OKUMAHANE_FIXTURE_OUT=<out> cargo test --lib
    /// pdf_unlock::tests::write_password_fixture -- --ignored`.
    #[test]
    #[ignore]
    fn write_password_fixture() {
        let source = std::env::var("OKUMAHANE_FIXTURE_SRC").unwrap();
        let out = std::env::var("OKUMAHANE_FIXTURE_OUT").unwrap();
        let pdf = PdfDocument::open(source.as_str()).unwrap();
        let mut options = PdfWriteOptions::default();
        options
            .set_encryption(Encryption::Aes256)
            .set_owner_password(OWNER)
            .set_user_password("okuma123");
        pdf.save_with_options(out.as_str(), options).unwrap();
        assert!(pdf_needs_password(out).unwrap());
    }
}
