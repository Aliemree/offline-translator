//! Builds the Ottoman lexicon pack from merged TSV input.
//!
//! Usage: ota_lex_build --in DIR --out DIR
//!
//! `--in` holds:
//! - `entries.tsv`: header `key latin latin_scholarly pos origin harmony
//!   freq modern gloss source_ids safe_replace unverified` (tab-separated).
//!   `latin` and `modern` are comma lists, `source_ids` a comma list of
//!   indexes into `sources.json`, `origin` one of `AR FA TR MIX` or empty,
//!   `harmony` one of `BACK FRONT` or empty, `pos` a number or empty, the two
//!   flags `0` or `1`.
//! - `phrases.tsv`: the same columns with `words` (space-separated) in place
//!   of `key`.
//! - `suffixes.tsv`: the pack's suffix table, copied after validation.
//! - `sources.json`: `{"version", "created", "license", "attribution",
//!   "sources": [{"name", "license", "url", "sha256"}], "extraFiles": [..]}`;
//!   `extraFiles` are paths relative to `--in` (`langid.bin`,
//!   `LICENSES/...`) copied into the pack under the same name. With
//!   `langid.bin`, `"langidScale"` gives its weight scale (printed by
//!   `ota_langid_build`); the manifest lists it as `langid.scale`.
//!
//! Licences: the pack licence and every source licence must be on
//! [`licence_allowed`]'s list (public domain, CC0, CC-BY, CC-BY-SA); any
//! NonCommercial or NoDerivatives licence is refused. The pack licence must
//! keep every source's conditions: a CC-BY-SA source needs a CC-BY-SA pack,
//! a CC-BY source a CC-BY or CC-BY-SA pack. Each licence that needs
//! attribution (CC-BY, CC-BY-SA) needs its text as `LICENSES/<licence>.txt`
//! in `extraFiles`.
//!
//! Output: `OUT/ota_lex_v1/` and `OUT/ota_lex_v1.zip`. The zip holds the
//! directory's files in byte order of their names, deflated, each with the
//! DOS time 1980-01-01 00:00, so the same input gives the same zip. Names
//! that are not ASCII carry the UTF-8 flag (general purpose bit 11). A JSON
//! summary (file name, size, SHA-256, counts) goes to stdout.

use std::fs;
use std::io::{self, Write as _};
use std::path::{Path, PathBuf};
use std::process::ExitCode;

use bindings::ota::lexicon::{
    self, Harmony, LexRecord, ManifestInput, Origin, SourceInfo, parse_suffixes,
};
use flate2::Compression;
use flate2::write::DeflateEncoder;

const PACK: &str = "ota_lex_v1";
const ENTRY_COLUMNS: [&str; 12] = [
    "key",
    "latin",
    "latin_scholarly",
    "pos",
    "origin",
    "harmony",
    "freq",
    "modern",
    "gloss",
    "source_ids",
    "safe_replace",
    "unverified",
];

struct Args {
    input: PathBuf,
    out: PathBuf,
}

fn parse_args(argv: &[String]) -> Result<Args, String> {
    let (mut input, mut out) = (None, None);
    let mut it = argv.iter();
    while let Some(flag) = it.next() {
        let value = it.next().ok_or_else(|| format!("{flag} needs a value"))?;
        match flag.as_str() {
            "--in" => input = Some(PathBuf::from(value)),
            "--out" => out = Some(PathBuf::from(value)),
            _ => return Err(format!("unknown argument {flag}")),
        }
    }
    Ok(Args {
        input: input.ok_or("--in is required")?,
        out: out.ok_or("--out is required")?,
    })
}

fn split_list(text: &str) -> Vec<String> {
    if text.is_empty() {
        Vec::new()
    } else {
        text.split(',').map(str::to_string).collect()
    }
}

fn parse_flag(text: &str, line: usize) -> Result<bool, String> {
    match text {
        "0" => Ok(false),
        "1" => Ok(true),
        _ => Err(format!("line {line}: flag must be 0 or 1, got {text:?}")),
    }
}

/// Parses `entries.tsv` or `phrases.tsv` (`first` names the first column)
/// into the first column's text and its record.
fn parse_entries(text: &str, first: &str) -> Result<Vec<(String, LexRecord)>, String> {
    let mut lines = text.lines().map(|l| l.strip_suffix('\r').unwrap_or(l));
    let mut header = ENTRY_COLUMNS;
    header[0] = first;
    if lines.next() != Some(header.join("\t").as_str()) {
        return Err(format!("header must be: {}", header.join(" ")));
    }
    let mut out = Vec::new();
    for (i, line) in lines.enumerate() {
        let n = i + 2;
        if line.is_empty() {
            continue;
        }
        let c: Vec<&str> = line.split('\t').collect();
        if c.len() != ENTRY_COLUMNS.len() {
            return Err(format!("line {n}: {} columns, need 12", c.len()));
        }
        let origin = match c[4] {
            "" => Origin::Unknown,
            "AR" => Origin::Ar,
            "FA" => Origin::Fa,
            "TR" => Origin::Tr,
            "MIX" => Origin::Mix,
            o => return Err(format!("line {n}: unknown origin {o:?}")),
        };
        let harmony = match c[5] {
            "" => Harmony::Unknown,
            "BACK" => Harmony::Back,
            "FRONT" => Harmony::Front,
            h => return Err(format!("line {n}: unknown harmony {h:?}")),
        };
        let pos = match c[3] {
            "" => None,
            p => Some(
                p.parse::<u8>()
                    .map_err(|_| format!("line {n}: bad pos {p:?}"))?,
            ),
        };
        let freq = c[6]
            .parse::<u16>()
            .map_err(|_| format!("line {n}: bad freq {:?}", c[6]))?;
        let source_ids = split_list(c[9])
            .iter()
            .map(|s| s.parse::<u8>())
            .collect::<Result<Vec<u8>, _>>()
            .map_err(|_| format!("line {n}: bad source_ids {:?}", c[9]))?;
        out.push((
            c[0].to_string(),
            LexRecord {
                latin: split_list(c[1]),
                latin_scholarly: (!c[2].is_empty()).then(|| c[2].to_string()),
                pos,
                origin,
                harmony,
                freq,
                modern: split_list(c[7]),
                gloss: c[8].to_string(),
                source_ids,
                safe_replace: parse_flag(c[10], n)?,
                unverified: parse_flag(c[11], n)?,
                gaf_mask: 0,
            },
        ));
    }
    Ok(out)
}

/// Whether a pack may carry data under `licence` (an SPDX-style id, any
/// case): public domain, CC0, CC-BY or CC-BY-SA. NonCommercial and
/// NoDerivatives variants are not on the list.
fn licence_allowed(licence: &str) -> bool {
    let l = licence.trim().to_ascii_lowercase();
    if l.contains("nc") || l.contains("noncommercial") || l.contains("-nd") {
        return false;
    }
    let versioned = |base: &str| {
        l == base
            || l.strip_prefix(base)
                .and_then(|v| v.strip_prefix('-'))
                .is_some_and(|v| !v.is_empty() && v.chars().all(|c| c.is_ascii_digit() || c == '.'))
    };
    l == "public-domain" || versioned("cc0") || versioned("cc-by") || versioned("cc-by-sa")
}

/// Whether `licence` requires attribution in the pack.
fn needs_attribution(licence: &str) -> bool {
    licence.trim().to_ascii_lowercase().starts_with("cc-by")
}

/// Whether `licence` is share-alike (CC-BY-SA, any version).
fn is_share_alike(licence: &str) -> bool {
    licence.trim().to_ascii_lowercase().starts_with("cc-by-sa")
}

/// Version of a licence id ("CC-BY-SA-4.0" → [4, 0]); `None` without one.
fn licence_version(licence: &str) -> Option<Vec<u32>> {
    let l = licence.trim().to_ascii_lowercase();
    let v = l.rsplit('-').next()?;
    if !v.starts_with(|c: char| c.is_ascii_digit()) {
        return None;
    }
    v.split('.').map(|p| p.parse().ok()).collect()
}

/// Whether a CC-BY-SA `pack` may carry a CC-BY-SA `source`: share-alike
/// lets an adaptation take the same or a later version, never an earlier
/// one, so both need a version and the pack's must be at least the
/// source's.
fn share_alike_version_fits(pack: &str, source: &str) -> bool {
    match (licence_version(pack), licence_version(source)) {
        (Some(p), Some(s)) => p >= s,
        _ => false,
    }
}

/// Refuses a pack licence that drops a condition one of its sources sets:
/// a CC-BY-SA source needs a CC-BY-SA pack of the same or a later version,
/// and a CC-BY source a CC-BY or CC-BY-SA pack (not CC0 or public domain).
/// Public-domain and CC0 sources fit any allowed pack licence.
fn check_pack_covers_sources<'a>(
    pack: &str,
    sources: impl Iterator<Item = &'a str>,
) -> Result<(), String> {
    for source in sources {
        if is_share_alike(source)
            && (!is_share_alike(pack) || !share_alike_version_fits(pack, source))
        {
            return Err(format!(
                "sources.json: share-alike source {source:?} needs a CC-BY-SA pack licence of the same or a later version, not {pack:?}"
            ));
        }
        if needs_attribution(source) && !needs_attribution(pack) {
            return Err(format!(
                "sources.json: attribution source {source:?} needs a CC-BY or CC-BY-SA pack licence, not {pack:?}"
            ));
        }
    }
    Ok(())
}

fn parse_sources(text: &str, input: &Path) -> Result<ManifestInput, String> {
    let v: serde_json::Value =
        serde_json::from_str(text).map_err(|e| format!("sources.json: {e}"))?;
    let field = |obj: &serde_json::Value, key: &str| -> Result<String, String> {
        obj.get(key)
            .and_then(serde_json::Value::as_str)
            .map(str::to_string)
            .ok_or_else(|| format!("sources.json: missing string {key:?}"))
    };
    let sources = v
        .get("sources")
        .and_then(serde_json::Value::as_array)
        .ok_or("sources.json: missing \"sources\" array")?
        .iter()
        .map(|s| {
            Ok(SourceInfo {
                name: field(s, "name")?,
                license: field(s, "license")?,
                url: field(s, "url")?,
                sha256: field(s, "sha256")?,
            })
        })
        .collect::<Result<Vec<_>, String>>()?;
    let extra_files = match v.get("extraFiles") {
        None => Vec::new(),
        Some(list) => list
            .as_array()
            .ok_or("sources.json: \"extraFiles\" is not an array")?
            .iter()
            .map(|n| {
                let name = n
                    .as_str()
                    .ok_or("sources.json: extraFiles item is not a string")?;
                Ok((name.to_string(), input.join(name)))
            })
            .collect::<Result<Vec<_>, String>>()?,
    };
    let license = field(&v, "license")?;
    let licences = std::iter::once(&license).chain(sources.iter().map(|s| &s.license));
    if let Some(bad) = licences.clone().find(|l| !licence_allowed(l)) {
        return Err(format!(
            "sources.json: licence {bad:?} is not allowed in a pack (public-domain, CC0, CC-BY, CC-BY-SA only)"
        ));
    }
    check_pack_covers_sources(&license, sources.iter().map(|s| s.license.as_str()))?;
    for l in licences.filter(|l| needs_attribution(l)) {
        let want = format!("LICENSES/{}.txt", l.trim());
        if !extra_files
            .iter()
            .any(|(name, _)| name.eq_ignore_ascii_case(&want))
        {
            return Err(format!(
                "sources.json: licence {l:?} needs its text as {want} in extraFiles"
            ));
        }
    }
    Ok(ManifestInput {
        version: field(&v, "version")?,
        created: field(&v, "created")?,
        license,
        attribution: field(&v, "attribution")?,
        sources,
        extra_files,
        langid_scale: match v.get("langidScale") {
            None => None,
            Some(x) => Some(
                x.as_f64()
                    .ok_or("sources.json: \"langidScale\" is not a number")? as f32,
            ),
        },
    })
}

/// Relative paths ('/'-separated) of every file under `dir`, unsorted.
fn list_files(dir: &Path, prefix: &str, out: &mut Vec<String>) -> io::Result<()> {
    for entry in fs::read_dir(dir)? {
        let entry = entry?;
        let name = entry
            .file_name()
            .into_string()
            .map_err(|_| io::Error::other("non-UTF-8 file name"))?;
        let rel = if prefix.is_empty() {
            name
        } else {
            format!("{prefix}/{name}")
        };
        if entry.file_type()?.is_dir() {
            list_files(&entry.path(), &rel, out)?;
        } else {
            out.push(rel);
        }
    }
    Ok(())
}

/// A zip of `files` (name, bytes) in the given order: deflated, no data
/// descriptors, every entry dated 1980-01-01 00:00, no extra fields, and the
/// UTF-8 flag on every name that is not ASCII.
fn write_zip(files: &[(String, Vec<u8>)]) -> io::Result<Vec<u8>> {
    const DOS_TIME: u16 = 0;
    const DOS_DATE: u16 = (1 << 5) | 1;
    let mut out = Vec::new();
    let mut central = Vec::new();
    for (name, bytes) in files {
        let mut crc = flate2::Crc::new();
        crc.update(bytes);
        let mut enc = DeflateEncoder::new(Vec::new(), Compression::best());
        enc.write_all(bytes)?;
        let data = enc.finish()?;
        let small =
            |n: usize| u32::try_from(n).map_err(|_| io::Error::other("zip entry over 4 GB"));
        let (csize, usize_, offset) = (small(data.len())?, small(bytes.len())?, small(out.len())?);
        let name_len =
            u16::try_from(name.len()).map_err(|_| io::Error::other("zip entry name too long"))?;
        let flags: u16 = if name.is_ascii() { 0 } else { 1 << 11 }; // UTF-8 name
        let fixed = |buf: &mut Vec<u8>| {
            buf.extend_from_slice(&20u16.to_le_bytes()); // version needed
            buf.extend_from_slice(&flags.to_le_bytes());
            buf.extend_from_slice(&8u16.to_le_bytes()); // deflate
            buf.extend_from_slice(&DOS_TIME.to_le_bytes());
            buf.extend_from_slice(&DOS_DATE.to_le_bytes());
            buf.extend_from_slice(&crc.sum().to_le_bytes());
            buf.extend_from_slice(&csize.to_le_bytes());
            buf.extend_from_slice(&usize_.to_le_bytes());
            buf.extend_from_slice(&name_len.to_le_bytes());
            buf.extend_from_slice(&0u16.to_le_bytes()); // extra length
        };
        out.extend_from_slice(&0x0403_4b50u32.to_le_bytes());
        fixed(&mut out);
        out.extend_from_slice(name.as_bytes());
        out.extend_from_slice(&data);

        central.extend_from_slice(&0x0201_4b50u32.to_le_bytes());
        central.extend_from_slice(&20u16.to_le_bytes()); // version made by
        fixed(&mut central);
        central.extend_from_slice(&[0; 6]); // comment length, disk, internal attributes
        central.extend_from_slice(&0u32.to_le_bytes()); // external attributes
        central.extend_from_slice(&offset.to_le_bytes());
        central.extend_from_slice(name.as_bytes());
    }
    let count = u16::try_from(files.len()).map_err(|_| io::Error::other("too many zip entries"))?;
    let cd_offset = u32::try_from(out.len()).map_err(|_| io::Error::other("zip over 4 GB"))?;
    let cd_size = u32::try_from(central.len()).map_err(|_| io::Error::other("zip over 4 GB"))?;
    out.append(&mut central);
    out.extend_from_slice(&0x0605_4b50u32.to_le_bytes());
    out.extend_from_slice(&[0; 4]); // disk numbers
    out.extend_from_slice(&count.to_le_bytes());
    out.extend_from_slice(&count.to_le_bytes());
    out.extend_from_slice(&cd_size.to_le_bytes());
    out.extend_from_slice(&cd_offset.to_le_bytes());
    out.extend_from_slice(&0u16.to_le_bytes()); // comment length
    Ok(out)
}

fn sha256_hex(bytes: &[u8]) -> String {
    use sha2::Digest as _;
    sha2::Sha256::digest(bytes)
        .iter()
        .map(|b| format!("{b:02x}"))
        .collect()
}

/// Builds the pack directory and zip; returns the stdout summary.
fn build(input: &Path, out: &Path) -> Result<serde_json::Value, String> {
    let read =
        |name: &str| fs::read_to_string(input.join(name)).map_err(|e| format!("{name}: {e}"));
    let entries =
        parse_entries(&read("entries.tsv")?, "key").map_err(|e| format!("entries.tsv: {e}"))?;
    let phrases = parse_entries(&read("phrases.tsv")?, "words")
        .map_err(|e| format!("phrases.tsv: {e}"))?
        .into_iter()
        .map(|(words, r)| (words.split(' ').map(str::to_string).collect(), r))
        .collect::<Vec<(Vec<String>, LexRecord)>>();
    let suffixes =
        parse_suffixes(&read("suffixes.tsv")?).map_err(|e| format!("suffixes.tsv: {e}"))?;
    let manifest = parse_sources(&read("sources.json")?, input)?;

    let dir = out.join(PACK);
    if dir.exists() {
        fs::remove_dir_all(&dir).map_err(|e| format!("{}: {e}", dir.display()))?;
    }
    lexicon::write_pack(&entries, &phrases, &suffixes, &manifest, &dir)
        .map_err(|e| format!("write_pack: {e}"))?;
    let lex = lexicon::Lexicon::open(&dir).map_err(|e| format!("built pack does not open: {e}"))?;

    let mut names = Vec::new();
    list_files(&dir, "", &mut names).map_err(|e| e.to_string())?;
    names.sort();
    let files = names
        .iter()
        .map(|n| Ok((format!("{PACK}/{n}"), fs::read(dir.join(n))?)))
        .collect::<io::Result<Vec<_>>>()
        .map_err(|e| e.to_string())?;
    let zip = write_zip(&files).map_err(|e| e.to_string())?;
    let zip_name = format!("{PACK}.zip");
    fs::write(out.join(&zip_name), &zip).map_err(|e| e.to_string())?;
    let packed: serde_json::Value =
        serde_json::from_slice(&fs::read(dir.join(lexicon::MANIFEST)).map_err(|e| e.to_string())?)
            .map_err(|e| e.to_string())?;
    Ok(serde_json::json!({
        "file": zip_name,
        "size": zip.len(),
        "sha256": sha256_hex(&zip),
        "version": lex.version(),
        "openMemoryBytes": lex.memory_bytes(),
        "counts": packed["counts"],
        "license": packed["license"],
    }))
}

fn main() -> ExitCode {
    let argv: Vec<String> = std::env::args().skip(1).collect();
    let args = match parse_args(&argv) {
        Ok(a) => a,
        Err(e) => {
            eprintln!("{e}\nusage: ota_lex_build --in DIR --out DIR");
            return ExitCode::from(2);
        }
    };
    if let Err(e) = fs::create_dir_all(&args.out) {
        eprintln!("{}: {e}", args.out.display());
        return ExitCode::FAILURE;
    }
    match build(&args.input, &args.out) {
        Ok(summary) => {
            println!(
                "{}",
                serde_json::to_string_pretty(&summary).unwrap_or_default()
            );
            ExitCode::SUCCESS
        }
        Err(e) => {
            eprintln!("{e}");
            ExitCode::FAILURE
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::io::Read as _;

    const HEADER: &str = "key\tlatin\tlatin_scholarly\tpos\torigin\tharmony\tfreq\tmodern\tgloss\tsource_ids\tsafe_replace\tunverified";

    struct TempDir(PathBuf);

    impl TempDir {
        fn new(tag: &str) -> TempDir {
            let dir =
                std::env::temp_dir().join(format!("ota-lex-build-{tag}-{}", std::process::id()));
            let _ = fs::remove_dir_all(&dir);
            fs::create_dir_all(&dir).unwrap();
            TempDir(dir)
        }
    }

    impl Drop for TempDir {
        fn drop(&mut self) {
            let _ = fs::remove_dir_all(&self.0);
        }
    }

    fn input(tag: &str) -> TempDir {
        let t = TempDir::new(tag);
        fs::write(
            t.0.join("entries.tsv"),
            format!(
                "{HEADER}\nقلم\tkalem\tḳalem\t1\tAR\tBACK\t6931\tkalem\tpen\t0\t1\t0\n\
                 قلم\tkalam\t\t\t\t\t0\t\treed\t0\t0\t1\n\
                 كتاب\tkitap,kitab\t\t\tAR\tFRONT\t100\tkitap,eser\tbook\t0,1\t0\t0\n"
            ),
        )
        .unwrap();
        fs::write(
            t.0.join("phrases.tsv"),
            format!(
                "{}\nبر تقريبا\tbir takrîben\t\t\tMIX\t\t0\tyaklaşık\tapproximately\t1\t0\t0\n",
                HEADER.replacen("key", "words", 1)
            ),
        )
        .unwrap();
        fs::write(
            t.0.join("suffixes.tsv"),
            "arabic\tlatin\tharmony\tslot\tafter\nلر\tlar,ler\tA2\t1\t\n",
        )
        .unwrap();
        fs::create_dir_all(t.0.join("LICENSES")).unwrap();
        fs::write(
            t.0.join("LICENSES/CC-BY-SA-4.0.txt"),
            "CC-BY-SA-4.0 licence text",
        )
        .unwrap();
        fs::write(
            t.0.join("sources.json"),
            r#"{"version": "test", "created": "2026-12-25", "license": "CC-BY-SA-4.0",
                "attribution": "Vikisözlük contributors",
                "sources": [
                  {"name": "Redhouse 1890", "license": "public-domain", "url": "https://archive.org/x", "sha256": "ab"},
                  {"name": "Vikisözlük", "license": "CC-BY-SA-4.0", "url": "https://tr.wiktionary.org", "sha256": "cd"}
                ],
                "extraFiles": ["LICENSES/CC-BY-SA-4.0.txt"]}"#,
        )
        .unwrap();
        t
    }

    fn u16_at(b: &[u8], at: usize) -> usize {
        usize::from(u16::from_le_bytes([b[at], b[at + 1]]))
    }

    fn u32_at(b: &[u8], at: usize) -> usize {
        u32::from_le_bytes([b[at], b[at + 1], b[at + 2], b[at + 3]]) as usize
    }

    #[test]
    fn entries_tsv_parses_every_column() {
        let t = input("parse");
        let text = fs::read_to_string(t.0.join("entries.tsv")).unwrap();
        let rows = parse_entries(&text, "key").unwrap();
        assert_eq!(rows.len(), 3);
        let (key, r) = &rows[0];
        assert_eq!(key, "قلم");
        assert_eq!(r.latin_scholarly.as_deref(), Some("ḳalem"));
        assert_eq!(
            (r.pos, r.origin, r.harmony, r.freq),
            (Some(1), Origin::Ar, Harmony::Back, 6931)
        );
        assert!(r.safe_replace && !r.unverified);
        let r = &rows[1].1;
        assert_eq!(
            (r.pos, r.origin, r.harmony),
            (None, Origin::Unknown, Harmony::Unknown)
        );
        assert!(r.modern.is_empty() && r.unverified);
        assert_eq!(rows[2].1.latin, vec!["kitap", "kitab"]);
        assert_eq!(rows[2].1.source_ids, vec![0, 1]);

        assert!(parse_entries("key\tlatin\n", "key").is_err());
        assert!(parse_entries(&format!("{HEADER}\nا\ta\n"), "key").is_err());
        assert!(
            parse_entries(
                &format!("{HEADER}\nا\ta\t\t\tXX\t\t0\t\tg\t0\t0\t0\n"),
                "key"
            )
            .is_err()
        );
        assert!(
            parse_entries(&format!("{HEADER}\nا\ta\t\t\t\t\t0\t\tg\t0\t2\t0\n"), "key").is_err()
        );
    }

    #[test]
    fn licences_outside_the_allow_list_are_refused() {
        for ok in [
            "public-domain",
            "CC0-1.0",
            "CC-BY-4.0",
            "cc-by-sa-4.0",
            "CC-BY-SA-3.0",
        ] {
            assert!(licence_allowed(ok), "{ok}");
        }
        for bad in [
            "CC-BY-NC-4.0",
            "CC-BY-NC-SA-4.0",
            "CC-BY-ND-4.0",
            "NonCommercial",
            "Apache-2.0",
            "proprietary",
            "",
        ] {
            assert!(!licence_allowed(bad), "{bad}");
        }

        let t = input("nc");
        let path = t.0.join("sources.json");
        let text = fs::read_to_string(&path).unwrap();
        fs::write(
            &path,
            text.replacen("\"public-domain\"", "\"CC-BY-NC-4.0\"", 1),
        )
        .unwrap();
        let out = TempDir::new("nc-out");
        let err = build(&t.0, &out.0).unwrap_err();
        assert!(err.contains("CC-BY-NC-4.0"), "{err}");

        // CC-BY-SA without a LICENSES/ attribution file.
        let t = input("no-attribution");
        let path = t.0.join("sources.json");
        let text = fs::read_to_string(&path).unwrap();
        fs::write(&path, text.replace("\"LICENSES/CC-BY-SA-4.0.txt\"", "")).unwrap();
        let err = build(&t.0, &out.0).unwrap_err();
        assert!(err.contains("LICENSES/"), "{err}");
    }

    /// Rewrites the fixture's `sources.json` with `pack` as the pack
    /// licence, `source` as the Vikisözlük source's licence and `files` as
    /// `extraFiles` (each written under the input), then builds it.
    fn build_with(tag: &str, pack: &str, source: &str, files: &[&str]) -> Result<(), String> {
        let t = input(tag);
        for f in files {
            fs::write(t.0.join(f), "licence text").unwrap();
        }
        let list = files
            .iter()
            .map(|f| format!("\"{f}\""))
            .collect::<Vec<_>>()
            .join(", ");
        fs::write(
            t.0.join("sources.json"),
            format!(
                r#"{{"version": "test", "created": "2026-12-25", "license": "{pack}",
                    "attribution": "Vikisözlük contributors",
                    "sources": [
                      {{"name": "Redhouse 1890", "license": "public-domain", "url": "https://archive.org/x", "sha256": "ab"}},
                      {{"name": "Vikisözlük", "license": "{source}", "url": "https://tr.wiktionary.org", "sha256": "cd"}}
                    ],
                    "extraFiles": [{list}]}}"#
            ),
        )
        .unwrap();
        let out = TempDir::new(&format!("{tag}-out"));
        build(&t.0, &out.0).map(|_| ())
    }

    #[test]
    fn pack_licence_must_cover_its_sources() {
        let sa = "LICENSES/CC-BY-SA-4.0.txt";
        let by = "LICENSES/CC-BY-4.0.txt";
        // Share-alike data cannot be relabelled CC0, public domain or CC-BY.
        for pack in ["CC0-1.0", "public-domain", "CC-BY-4.0"] {
            let err = build_with("sa-src", pack, "CC-BY-SA-4.0", &[sa, by]).unwrap_err();
            assert!(err.contains("share-alike"), "{pack}: {err}");
        }
        // Attribution data cannot be relabelled CC0 or public domain.
        for pack in ["CC0-1.0", "public-domain"] {
            let err = build_with("by-src", pack, "CC-BY-4.0", &[by]).unwrap_err();
            assert!(err.contains("attribution"), "{pack}: {err}");
        }
        // Each attribution licence needs its own text: a CC-BY-SA file does
        // not stand in for CC-BY, and any LICENSES/ file is not enough.
        let err = build_with("by-in-sa", "CC-BY-SA-4.0", "CC-BY-4.0", &[sa]).unwrap_err();
        assert!(err.contains("LICENSES/CC-BY-4.0.txt"), "{err}");
        let err = build_with(
            "any-file",
            "CC-BY-SA-4.0",
            "CC-BY-SA-4.0",
            &["LICENSES/x.txt"],
        )
        .unwrap_err();
        assert!(err.contains("LICENSES/CC-BY-SA-4.0.txt"), "{err}");
        // A share-alike source cannot go into an older share-alike version.
        let sa3 = "LICENSES/CC-BY-SA-3.0.txt";
        let err = build_with("sa-down", "CC-BY-SA-3.0", "CC-BY-SA-4.0", &[sa3, sa]).unwrap_err();
        assert!(err.contains("share-alike"), "{err}");
        let err = build_with("sa-nover", "CC-BY-SA", "CC-BY-SA-4.0", &[sa]).unwrap_err();
        assert!(err.contains("share-alike"), "{err}");
        // Compatible combinations build.
        build_with("sa-up", "CC-BY-SA-4.0", "CC-BY-SA-3.0", &[sa, sa3]).unwrap();
        build_with("sa-ok", "CC-BY-SA-4.0", "CC-BY-SA-4.0", &[sa]).unwrap();
        build_with("by-in-sa-ok", "CC-BY-SA-4.0", "CC-BY-4.0", &[sa, by]).unwrap();
        build_with("by-ok", "CC-BY-4.0", "CC0-1.0", &[by]).unwrap();
        build_with("pd-ok", "CC0-1.0", "public-domain", &[]).unwrap();
    }

    #[test]
    fn empty_latin_items_are_refused() {
        for latin in ["", "kalem,"] {
            let t = input("latin");
            let path = t.0.join("entries.tsv");
            let text = fs::read_to_string(&path).unwrap();
            fs::write(
                &path,
                text.replacen("\tkalam\t", &format!("\t{latin}\t"), 1),
            )
            .unwrap();
            let out = TempDir::new("latin-out");
            assert!(build(&t.0, &out.0).is_err(), "{latin:?} accepted");
        }
    }

    #[test]
    fn non_ascii_names_carry_the_utf8_flag() {
        let zip = write_zip(&[
            ("a.txt".to_string(), b"x".to_vec()),
            ("LICENSES/vikisözlük.txt".to_string(), b"y".to_vec()),
        ])
        .unwrap();
        let mut flags = Vec::new();
        let mut at = 0;
        while u32_at(&zip, at) == 0x0403_4b50 {
            flags.push(u16_at(&zip, at + 6));
            at += 30 + u16_at(&zip, at + 26) + u32_at(&zip, at + 18);
        }
        assert_eq!(flags, vec![0, 1 << 11]);
        let eocd = zip.len() - 22;
        let cd = u32_at(&zip, eocd + 16);
        let second = cd + 46 + u16_at(&zip, cd + 28);
        assert_eq!(
            (u16_at(&zip, cd + 8), u16_at(&zip, second + 8)),
            (0, 1 << 11)
        );
    }

    #[test]
    fn zip_is_reproducible_and_holds_the_pack() {
        let src = input("zip");
        let a = TempDir::new("zip-a");
        let b = TempDir::new("zip-b");
        let sa = build(&src.0, &a.0).unwrap();
        let sb = build(&src.0, &b.0).unwrap();
        assert_eq!(sa["sha256"], sb["sha256"]);
        assert_eq!(sa["counts"]["forms"], 2);
        assert_eq!(sa["counts"]["records"], 4);
        assert_eq!(sa["license"], "CC-BY-SA-4.0");

        // Walk the central directory and inflate every entry.
        let zip = fs::read(a.0.join("ota_lex_v1.zip")).unwrap();
        let eocd = zip.len() - 22;
        assert_eq!(u32_at(&zip, eocd), 0x0605_4b50);
        let count = u16_at(&zip, eocd + 10);
        let mut at = u32_at(&zip, eocd + 16);
        let mut names = Vec::new();
        for _ in 0..count {
            assert_eq!(u32_at(&zip, at), 0x0201_4b50);
            let csize = u32_at(&zip, at + 20);
            let name_len = u16_at(&zip, at + 28);
            let local = u32_at(&zip, at + 42);
            let name = String::from_utf8(zip[at + 46..at + 46 + name_len].to_vec()).unwrap();
            let data_at = local + 30 + u16_at(&zip, local + 26);
            let mut inflated = Vec::new();
            flate2::read::DeflateDecoder::new(&zip[data_at..data_at + csize])
                .read_to_end(&mut inflated)
                .unwrap();
            let on_disk = fs::read(a.0.join(&name)).unwrap();
            assert_eq!(inflated, on_disk, "{name}");
            names.push(name);
            at += 46 + name_len;
        }
        assert_eq!(
            names,
            [
                "ota_lex_v1/LICENSES/CC-BY-SA-4.0.txt",
                "ota_lex_v1/forms.fst",
                "ota_lex_v1/manifest.json",
                "ota_lex_v1/phrases.fst",
                "ota_lex_v1/records.bin",
                "ota_lex_v1/suffixes.tsv",
            ]
        );
        let lex = lexicon::Lexicon::open(&a.0.join(PACK)).unwrap();
        assert_eq!(lex.records("کتاب")[0].modern, vec!["kitap", "eser"]);
        assert_eq!(lex.phrase(&["بر", "تقریبا"]).unwrap().0, 2);
    }
}
