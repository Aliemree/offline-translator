//! Ottoman lexicon pack (`ota_lex_v1`): the on-disk format, a deterministic
//! writer and a bounded reader.
//!
//! A pack is a directory:
//!
//! ```text
//! manifest.json   formatVersion "1.0", data version, sources, counts, and
//!                 the size and SHA-256 of every other file
//! records.bin     "OTAR" · u16 major · u16 minor · u32 count · u32 offsets ·
//!                 length-prefixed records
//! forms.fst       key form → (first record << 8) | record count
//! phrases.fst     space-joined key forms of a fixed phrase → same value
//! suffixes.tsv    suffix table (arabic, latin, harmony, slot, after)
//! langid.bin      optional language model (one of a later major version is left out)
//! LICENSES/…      optional licence and attribution texts
//! ```
//!
//! Keys are [`pack_key`] forms of the headword: [`key_form`] after folding
//! presentation forms, the izafet hamza (`ۀ`, `هٔ` → `ه`), teh marbuta
//! (`ة` → `ه`), hamza on alef (`أ`, `إ`, `ٱ` → `ا`), sağır kef (`ڭ`, `ݣ`)
//! and gaf (`گ`) as `ک`. Each record keeps which of its kaf letters were gaf
//! ([`LexRecord::gaf_mask`]). Lookups fold the same way and then try
//! fallbacks (see [`Lexicon::lookup`]).
//!
//! All integers are little-endian, texts are UTF-8 with a `u16` byte length,
//! arrays carry a `u8` item count. A minor version may only append fields to
//! the end of a record; this reader skips them. An unknown major version is
//! refused. Every length and offset is checked against the bounds of its
//! file and record, so a damaged pack yields `Err`, never a panic.

use std::collections::BTreeMap;
use std::fs;
use std::io;
use std::path::{Path, PathBuf};

use fst::raw::{Fst, Node, Output};
use fst::{Map, MapBuilder, Streamer};
use sha2::{Digest, Sha256};

use super::langid::{self, LangId};
use super::normalize::{fold_presentation_forms, key_form};
use super::translit::CLOSED_CLASS_SOURCE;

/// Major format version this reader understands.
pub const FORMAT_MAJOR: u16 = 1;
/// Minor format version this writer produces.
pub const FORMAT_MINOR: u16 = 0;
/// Most memory an open lexicon may hold: decoded records, both FSTs and the
/// suffix table. A pack that needs more is refused.
pub const MAX_OPEN_BYTES: usize = 15 * 1024 * 1024;
/// Most `modern` equivalents per record.
pub const MAX_MODERN: usize = 3;
/// Most words in one fixed phrase. Lookup cost grows with this length, so
/// the writer refuses longer phrases and the reader refuses a pack that
/// holds one.
pub const MAX_PHRASE_WORDS: usize = 8;
/// Most files a manifest may list.
pub const MAX_PACK_FILES: usize = 64;
/// Most `ا`/`آ` letters in a word for which [`Lexicon::lookup`] tries the
/// other letter, one at a time.
const MAX_ALEF_VARIANTS: usize = 4;
/// Kaf letters of a key that [`LexRecord::gaf_mask`] records.
const GAF_MASK_LETTERS: usize = 4;

pub const MANIFEST: &str = "manifest.json";
pub const RECORDS: &str = "records.bin";
pub const FORMS: &str = "forms.fst";
pub const PHRASES: &str = "phrases.fst";
pub const SUFFIXES: &str = "suffixes.tsv";
pub const LANGID: &str = "langid.bin";

const RECORDS_MAGIC: &[u8; 4] = b"OTAR";
const HEADER_LEN: usize = 12;
/// Smallest encoded record: length (2), flags, origin, harmony (3), freq (2),
/// latin count (1), modern count (1), gloss length (2), source count (1).
const MIN_RECORD_LEN: usize = 12;
const MAX_MANIFEST_BYTES: u64 = 1024 * 1024;
const SUFFIX_HEADER: &str = "arabic\tlatin\tharmony\tslot\tafter";
const CLOSED_CLASS_HEADER: &str = "arabic\tlatin\tmodern\tsafe_replace\torigin\tambiguous";
/// OkumaHane's closed-class list and suffix table, the same files every
/// pack is built from; [`Lexicon::builtin`] reads them.
const BUILTIN_CLOSED_CLASS: &str = include_str!(concat!(
    env!("CARGO_MANIFEST_DIR"),
    "/../../../../tools/ota/closed_class.tsv"
));
const BUILTIN_SUFFIXES: &str = include_str!(concat!(
    env!("CARGO_MANIFEST_DIR"),
    "/../../../../tools/ota/suffixes.tsv"
));
/// A key of at most this many letters never takes `safe_replace`, as in
/// the pack builder (`merge_sources.MAX_UNSAFE_KEY_LETTERS`).
const MAX_UNSAFE_KEY_LETTERS: usize = 2;

const FLAG_SAFE_REPLACE: u8 = 1;
const FLAG_UNVERIFIED: u8 = 1 << 1;
const FLAG_SCHOLARLY: u8 = 1 << 2;
const FLAG_POS: u8 = 1 << 3;
/// Bits 4–7 of the flags byte hold [`LexRecord::gaf_mask`].
const GAF_SHIFT: u8 = 4;

/// Language a headword comes from.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum Origin {
    Unknown,
    Ar,
    Fa,
    Tr,
    Mix,
}

/// Vowel class of a headword: back (kalın) or front (ince).
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Harmony {
    Unknown,
    Back,
    Front,
}

/// One reading of an Arabic-script form.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct LexRecord {
    /// Plain Latin readings, best first.
    pub latin: Vec<String>,
    pub latin_scholarly: Option<String>,
    pub pos: Option<u8>,
    pub origin: Origin,
    pub harmony: Harmony,
    /// `min(65535, round(1000 × ln(1 + count)))`.
    pub freq: u16,
    /// Present-day Turkish equivalents, at most [`MAX_MODERN`].
    pub modern: Vec<String>,
    pub gloss: String,
    /// Indexes into the manifest's source list.
    pub source_ids: Vec<u8>,
    pub safe_replace: bool,
    pub unverified: bool,
    /// Bit `i` is set when the `i`-th kaf letter of the headword's key (the
    /// first [`GAF_MASK_LETTERS`] only) was `گ`. [`pack_key`] stores `گ` as
    /// `ک`, so one key holds both spellings; see [`LexRecord::fits_gaf`].
    /// [`write_pack`] sets it from the headword and ignores the given value.
    pub gaf_mask: u8,
}

impl LexRecord {
    /// Whether this record's headword has `گ` at every kaf position where
    /// the looked-up word has it (`word_mask` from [`gaf_mask`]). Print
    /// often writes `گ` as `ک`, so a printed `ک` fits both letters; a
    /// printed `گ` fits only a gaf headword.
    pub fn fits_gaf(&self, word_mask: u8) -> bool {
        word_mask & !self.gaf_mask == 0
    }
}

/// How [`Lexicon::lookup`] found its records.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum LexMatch {
    /// The word's [`pack_key`] is a headword key.
    Exact,
    /// Only a respelling matched (izafet ending dropped, `ا`/`آ` swapped):
    /// the records may belong to another word, so a caller must not apply
    /// their `safe_replace` without its own check.
    Fallback,
}

/// Vowel alternation of a suffix: `A2` (a/e), `I4` (ı/i/u/ü) or none.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum SuffixHarmony {
    A2,
    I4,
    None,
}

/// One row of `suffixes.tsv`. `slot`: 1 plural, 2 possessive, 3 case,
/// 4 copula, 5 question. `after` lists the slots this suffix may follow;
/// empty means it follows the stem only.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Suffix {
    pub arabic: String,
    pub latin: Vec<String>,
    pub harmony: SuffixHarmony,
    pub slot: u8,
    pub after: Vec<u8>,
}

#[derive(Debug, thiserror::Error, uniffi::Error)]
pub enum OtaError {
    #[error("lexicon pack is damaged: {reason}")]
    PackCorrupt { reason: String },
    #[error("lexicon pack format {found} is not supported")]
    PackVersion { found: String },
    #[error("lexicon pack could not be read: {reason}")]
    Io { reason: String },
}

/// One source as listed in the manifest; its position is its source id.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct SourceInfo {
    pub name: String,
    pub license: String,
    pub url: String,
    pub sha256: String,
}

/// Manifest fields the writer copies verbatim. `created` is given, never
/// read from the clock, so the same input yields the same bytes.
/// `extra_files` are copied into the pack under their relative name
/// (`langid.bin`, `LICENSES/…`) and digested like every other file.
/// `langid_scale` is the weight scale of `langid.bin`, written as
/// `langid.scale`; it is required exactly when `langid.bin` is listed.
#[derive(Debug, Clone, PartialEq)]
pub struct ManifestInput {
    pub version: String,
    pub created: String,
    pub license: String,
    pub attribution: String,
    pub sources: Vec<SourceInfo>,
    pub extra_files: Vec<(String, PathBuf)>,
    pub langid_scale: Option<f32>,
}

/// An open lexicon pack.
pub struct Lexicon {
    version: String,
    /// The data version and the SHA-256 of `manifest.json`, which lists
    /// every file's digest: two packs with other contents have other ids
    /// whatever their version says. Empty without a pack.
    id: String,
    sources: Vec<String>,
    records: Vec<LexRecord>,
    forms: Map<Vec<u8>>,
    phrases: Map<Vec<u8>>,
    max_phrase_words: usize,
    suffixes: Vec<Suffix>,
    langid: Option<LangId>,
    memory_bytes: usize,
}

impl Lexicon {
    /// Opens the pack in `dir`. The manifest's major format version must be
    /// [`FORMAT_MAJOR`]; every file it lists must match its size and SHA-256;
    /// every file is read once and parsed from those same bytes. Nothing is
    /// kept open: deleting the pack afterwards does not affect this value.
    pub fn open(dir: &Path) -> Result<Lexicon, OtaError> {
        open_with_limit(dir, MAX_OPEN_BYTES)
    }

    /// A lexicon without records, phrases, suffixes or language model and
    /// with an empty version: what the reader has while no pack is
    /// installed. Every word is then read by the spelling rules alone.
    pub fn empty() -> Lexicon {
        Lexicon {
            version: String::new(),
            id: String::new(),
            sources: Vec::new(),
            records: Vec::new(),
            forms: Map::default(),
            phrases: Map::default(),
            max_phrase_words: 0,
            suffixes: Vec::new(),
            langid: None,
            memory_bytes: 0,
        }
    }

    /// The lexicon the reader has while no pack is installed: OkumaHane's
    /// own closed-class list (`tools/ota/closed_class.tsv`, the function
    /// words and `olmak`/`etmek` forms) and suffix table
    /// (`tools/ota/suffixes.tsv`), both built into the library. Its version
    /// is empty, so callers can tell it from a pack; other words are read
    /// by the spelling rules.
    pub fn builtin() -> Lexicon {
        let rows = parse_closed_class(BUILTIN_CLOSED_CLASS)
            .expect("the built-in closed-class list is well formed");
        let suffixes =
            parse_suffixes(BUILTIN_SUFFIXES).expect("the built-in suffix table is well formed");
        Lexicon::in_memory(
            &rows,
            suffixes,
            vec![format!(
                "{CLOSED_CLASS_SOURCE} (tools/ota/closed_class.tsv)"
            )],
        )
        .expect("the built-in closed-class list fits the pack format")
    }

    /// A lexicon held in memory only, keyed like [`write_pack`] keys a pack:
    /// each entry under the [`pack_key`] of its word, kaf spellings first.
    fn in_memory(
        entries: &[(String, LexRecord)],
        suffixes: Vec<Suffix>,
        sources: Vec<String>,
    ) -> io::Result<Lexicon> {
        let mut keys: BTreeMap<String, Vec<LexRecord>> = BTreeMap::new();
        for (word, record) in entries {
            let mut record = record.clone();
            record.gaf_mask = gaf_mask(word);
            keys.entry(pack_key(word)).or_default().push(record);
        }
        let mut records = Vec::new();
        let forms = Map::new(build_map(&keys, &mut records)?).map_err(io::Error::other)?;
        let memory_bytes = records.iter().map(record_heap).sum::<usize>()
            + heap_block(forms.as_fst().as_bytes().len());
        Ok(Lexicon {
            version: String::new(),
            id: String::new(),
            sources,
            records,
            forms,
            phrases: Map::default(),
            max_phrase_words: 0,
            suffixes,
            langid: None,
            memory_bytes,
        })
    }

    /// Records of one word and how they were found; `None` when the word is
    /// not in the pack. The word is looked up as its [`pack_key`], so `ک`
    /// and `گ` find the same records (kaf-spelled headwords first). When
    /// that misses, the lookup tries, in this order and keeping the first
    /// hit: the key without its izafet ending (a final `ئ`, or a final `ی`
    /// after `ا` or `و`), then the key and that stem with one `ا` read as
    /// `آ` or one `آ` as `ا` (OCR drops the madda; at most
    /// [`MAX_ALEF_VARIANTS`] letters vary). An exact key always wins.
    pub fn lookup(&self, form: &str) -> Option<(LexMatch, &[LexRecord])> {
        let key = pack_key(form);
        if let Some(v) = self.forms.get(&key) {
            return Some((LexMatch::Exact, self.range(v)));
        }
        fallback_keys(&key)
            .iter()
            .find_map(|k| self.forms.get(k))
            .map(|v| (LexMatch::Fallback, self.range(v)))
    }

    /// Records of [`Lexicon::lookup`] without the match kind; empty when the
    /// word is not in the pack.
    pub fn records(&self, form: &str) -> &[LexRecord] {
        self.lookup(form).map_or(&[], |(_, records)| records)
    }

    /// Longest fixed phrase that starts at `forms[0]`: its word count and
    /// records. Phrases have two to [`MAX_PHRASE_WORDS`] words. Each word is
    /// matched as its [`pack_key`] (so `ک` and `گ` match alike) or, failing
    /// that, without its izafet ending; the `ا`/`آ` fallback of
    /// [`Lexicon::lookup`] is not tried. The FST is walked word by word, so
    /// the cost is linear in the words read and no prefix is joined twice.
    pub fn phrase(&self, forms: &[&str]) -> Option<(usize, &[LexRecord])> {
        let longest = forms.len().min(self.max_phrase_words);
        if longest < 2 {
            return None;
        }
        let words: Vec<Vec<String>> = forms[..longest]
            .iter()
            .map(|f| {
                let key = pack_key(f);
                let stem = izafet_stem(&key).map(str::to_string);
                std::iter::once(key).chain(stem).collect()
            })
            .collect();
        let fst = self.phrases.as_fst();
        let mut best: Option<(usize, u64)> = None;
        walk_phrase(fst, fst.root(), Output::zero(), &words, 0, &mut best);
        best.map(|(n, v)| (n, self.range(v)))
    }

    pub fn suffixes(&self) -> &[Suffix] {
        &self.suffixes
    }

    /// Name of source `id` as listed in the manifest; empty when unknown.
    pub fn source_name(&self, id: u8) -> &str {
        self.sources.get(usize::from(id)).map_or("", String::as_str)
    }

    /// Data version from the manifest (not the format version).
    pub fn version(&self) -> &str {
        &self.version
    }

    /// Identity of the pack's content: its data version and the digest of
    /// its manifest, which [`Lexicon::open`] checked every file against.
    /// Record ids are positions in `records.bin`, so they name the same
    /// records only within one id. Empty without a pack.
    pub fn id(&self) -> &str {
        &self.id
    }

    /// The language model of the pack, when the manifest lists
    /// `langid.bin`. It was parsed from the same bytes whose digest
    /// [`Lexicon::open`] checked.
    pub fn langid(&self) -> Option<&LangId> {
        self.langid.as_ref()
    }

    /// Estimated heap held by this value: every allocation's capacity,
    /// rounded up to [`HEAP_GRAIN`] bytes; at most [`MAX_OPEN_BYTES`].
    pub fn memory_bytes(&self) -> usize {
        self.memory_bytes
    }

    /// Position of `record` in this pack's record list; `None` when `record`
    /// is not one of this pack's records. Records handed out by
    /// [`Lexicon::lookup`] and [`Lexicon::phrase`] are always found, so the
    /// id names one reading for later look-ups (meaning, modern words).
    pub fn record_id(&self, record: &LexRecord) -> Option<u32> {
        let size = std::mem::size_of::<LexRecord>();
        let offset =
            (record as *const LexRecord as usize).checked_sub(self.records.as_ptr() as usize)?;
        let index = offset / size;
        if offset % size != 0 || index >= self.records.len() {
            return None;
        }
        u32::try_from(index).ok()
    }

    /// Record `id` as returned by [`Lexicon::record_id`].
    pub fn record(&self, id: u32) -> Option<&LexRecord> {
        self.records.get(usize::try_from(id).ok()?)
    }

    /// Records of one FST value. Every value was checked against the record
    /// count in `open_map`, so the range is always in bounds.
    fn range(&self, value: u64) -> &[LexRecord] {
        let (first, count) = split_value(value);
        self.records.get(first..first + count).unwrap_or(&[])
    }
}

/// [`Lexicon::open`] with `limit` in place of [`MAX_OPEN_BYTES`]. The limit
/// bounds both the heap the open value keeps and the peak while opening:
/// the core files' bytes plus the records decoded from them.
fn open_with_limit(dir: &Path, limit: usize) -> Result<Lexicon, OtaError> {
    let manifest_bytes = read_bounded(&dir.join(MANIFEST), MAX_MANIFEST_BYTES)?;
    let manifest: serde_json::Value = serde_json::from_slice(&manifest_bytes)
        .map_err(|_| corrupt("manifest.json is not JSON"))?;
    let format = manifest
        .get("formatVersion")
        .and_then(serde_json::Value::as_str)
        .ok_or_else(|| corrupt("manifest.json has no formatVersion"))?;
    if format.split('.').next() != Some("1") {
        return Err(OtaError::PackVersion {
            found: format.to_string(),
        });
    }
    let version = manifest
        .get("version")
        .and_then(serde_json::Value::as_str)
        .ok_or_else(|| corrupt("manifest.json has no version"))?
        .to_string();
    let id = format!("{version}+{}", sha256_hex(&manifest_bytes));
    let sources = manifest
        .get("sources")
        .and_then(serde_json::Value::as_array)
        .ok_or_else(|| corrupt("manifest.json has no sources"))?
        .iter()
        .map(|s| {
            s.get("name")
                .and_then(serde_json::Value::as_str)
                .map(str::to_string)
                .ok_or_else(|| corrupt("a source has no name"))
        })
        .collect::<Result<Vec<String>, OtaError>>()?;
    if sources.len() > 256 {
        return Err(corrupt("more than 256 sources"));
    }
    let files = manifest
        .get("files")
        .and_then(serde_json::Value::as_object)
        .ok_or_else(|| corrupt("manifest.json has no file list"))?;
    for required in [RECORDS, FORMS, PHRASES, SUFFIXES] {
        if !files.contains_key(required) {
            return Err(corrupt(&format!("manifest.json does not list {required}")));
        }
    }
    if files.len() > MAX_PACK_FILES {
        return Err(corrupt("manifest.json lists too many files"));
    }

    let mut core: BTreeMap<&str, Vec<u8>> = BTreeMap::new();
    let mut held = 0usize;
    for (name, entry) in files {
        if !is_safe_name(name) {
            return Err(corrupt("manifest.json lists a file outside the pack"));
        }
        let size = entry
            .get("size")
            .and_then(serde_json::Value::as_u64)
            .ok_or_else(|| corrupt("a file entry has no size"))?;
        let digest = entry
            .get("sha256")
            .and_then(serde_json::Value::as_str)
            .ok_or_else(|| corrupt("a file entry has no sha256"))?;
        if size > MAX_OPEN_BYTES as u64 {
            return Err(corrupt("a pack file is larger than the open limit"));
        }
        let mismatch = || corrupt(&format!("{name} does not match manifest.json"));
        let expected = digest.to_ascii_lowercase();
        let Some(core_name) = [RECORDS, FORMS, PHRASES, SUFFIXES, LANGID]
            .into_iter()
            .find(|c| *c == name)
        else {
            // Licence texts are only checked here; hashing them in chunks
            // keeps them out of memory.
            if hash_bounded(&dir.join(name), size)? != (size, expected) {
                return Err(mismatch());
            }
            continue;
        };
        held += usize::try_from(size).unwrap_or(usize::MAX);
        if held > limit {
            return Err(too_big());
        }
        let bytes = read_bounded(&dir.join(name), size)?;
        if bytes.len() as u64 != size || sha256_hex(&bytes) != expected {
            return Err(mismatch());
        }
        core.insert(core_name, bytes);
    }
    // The model is an optional aid: a digest-checked langid.bin of any
    // major version other than this reader's (a later one, or 0, which no
    // release uses) is left out before its manifest scale is read, and the
    // rules decide alone, so a pack that adds such a model still opens in
    // an older reader. A broken body or scale of this reader's major
    // version still refuses the pack, like every other pack file.
    let langid = match core.remove(LANGID) {
        Some(bytes) if langid::is_other_major(&bytes) => None,
        Some(bytes) => Some(LangId::from_bytes(
            &bytes,
            langid::manifest_scale(&manifest)?,
        )?),
        None => None,
    };
    let mut take = |name: &str| core.remove(name).unwrap_or_default();

    // records.bin is held while its records are decoded, beside the other
    // core files, so the decoded heap may use what the files leave over.
    let records_bin = take(RECORDS);
    let (records, record_bytes) = decode_records(&records_bin, limit - held)?;
    drop(records_bin);
    let forms = open_map(take(FORMS), FORMS, records.len())?;
    let phrases = open_map(take(PHRASES), PHRASES, records.len())?;
    let max_phrase_words = longest_phrase(&phrases)?;
    if max_phrase_words > MAX_PHRASE_WORDS {
        return Err(corrupt("phrases.fst holds a phrase longer than the limit"));
    }
    let suffix_text =
        String::from_utf8(take(SUFFIXES)).map_err(|_| corrupt("suffixes.tsv is not UTF-8"))?;
    let suffixes = parse_suffixes(&suffix_text)?;
    if records
        .iter()
        .flat_map(|r| &r.source_ids)
        .any(|&id| usize::from(id) >= sources.len())
    {
        return Err(corrupt("a record names a source the manifest lacks"));
    }

    let suffix_bytes: usize = heap_block(suffixes.capacity() * std::mem::size_of::<Suffix>())
        + suffixes
            .iter()
            .map(|s| {
                heap_block(s.arabic.capacity())
                    + vec_heap(&s.latin)
                    + heap_block(s.after.capacity())
            })
            .sum::<usize>();
    let memory_bytes = record_bytes
        + heap_block(forms.as_fst().as_bytes().len())
        + heap_block(phrases.as_fst().as_bytes().len())
        + suffix_bytes
        + vec_heap(&sources)
        + heap_block(version.capacity())
        + heap_block(id.capacity())
        + langid.as_ref().map_or(0, |m| heap_block(m.memory_bytes()));
    if memory_bytes > limit {
        return Err(too_big());
    }
    Ok(Lexicon {
        version,
        id,
        sources,
        records,
        forms,
        phrases,
        max_phrase_words,
        suffixes,
        langid,
        memory_bytes,
    })
}

/// Writes a pack to `out` (created if missing). `entries` are keyed by word
/// and `phrases` by their words; both go through [`pack_key`]. Records of
/// one key lie next to each other in `records.bin`, ordered by
/// [`LexRecord::gaf_mask`] (kaf spellings first) and then by input order;
/// keys are written in byte order. The same input always
/// yields the same bytes: nothing reads the clock or iterates a hash map.
/// Input the format cannot hold (over-long texts, more than 255 items or
/// records per key, a one-word phrase or one over [`MAX_PHRASE_WORDS`], a
/// record without a Latin reading or with an empty `latin`/`modern` item, an
/// unknown source id, an invalid suffix row, a file name outside the pack)
/// is refused with `InvalidInput` before anything is written.
pub fn write_pack(
    entries: &[(String, LexRecord)],
    phrases: &[(Vec<String>, LexRecord)],
    suffixes: &[Suffix],
    manifest: &ManifestInput,
    out: &Path,
) -> io::Result<()> {
    let mut forms: BTreeMap<String, Vec<LexRecord>> = BTreeMap::new();
    for (word, record) in entries {
        let key = pack_key(word);
        if key.is_empty() || key.contains(char::is_whitespace) {
            return Err(invalid(&format!(
                "entry key {word:?} is empty or has a space"
            )));
        }
        let mut record = record.clone();
        record.gaf_mask = gaf_mask(word);
        forms.entry(key).or_default().push(record);
    }
    let mut phrase_keys: BTreeMap<String, Vec<LexRecord>> = BTreeMap::new();
    for (words, record) in phrases {
        let keys: Vec<String> = words.iter().map(|w| pack_key(w)).collect();
        if !(2..=MAX_PHRASE_WORDS).contains(&keys.len())
            || keys
                .iter()
                .any(|k| k.is_empty() || k.contains(char::is_whitespace))
        {
            return Err(invalid(&format!(
                "a phrase needs 2 to {MAX_PHRASE_WORDS} words without spaces"
            )));
        }
        let mut record = record.clone();
        record.gaf_mask = gaf_mask(&words.join(" "));
        phrase_keys.entry(keys.join(" ")).or_default().push(record);
    }
    for record in entries
        .iter()
        .map(|e| &e.1)
        .chain(phrases.iter().map(|p| &p.1))
    {
        if record
            .source_ids
            .iter()
            .any(|&id| usize::from(id) >= manifest.sources.len())
        {
            return Err(invalid("a record names a source the manifest lacks"));
        }
        if let Some(reason) = reading_problem(&record.latin, &record.modern) {
            return Err(invalid(reason));
        }
    }
    if manifest.sources.len() > 256 {
        return Err(invalid("more than 256 sources"));
    }
    if manifest.extra_files.len() + 4 > MAX_PACK_FILES {
        return Err(invalid("too many extra files"));
    }
    let suffix_text = render_suffixes(suffixes)?;
    let mut extra: Vec<(&str, Vec<u8>)> = Vec::new();
    for (name, source) in &manifest.extra_files {
        let reserved = [MANIFEST, RECORDS, FORMS, PHRASES, SUFFIXES].contains(&name.as_str());
        if reserved || !is_safe_name(name) {
            return Err(invalid(&format!("extra file name {name:?} is not allowed")));
        }
        extra.push((name, fs::read(source)?));
    }
    extra.sort_by(|a, b| a.0.cmp(b.0));
    if extra.windows(2).any(|w| w[0].0 == w[1].0) {
        return Err(invalid("an extra file is listed twice"));
    }
    match (extra.iter().find(|e| e.0 == LANGID), manifest.langid_scale) {
        (Some((_, bytes)), Some(scale)) => {
            LangId::from_bytes(bytes, scale)
                .map_err(|e| invalid(&format!("langid.bin with its scale: {e}")))?;
        }
        (None, None) => {}
        _ => return Err(invalid("langid.bin and its scale go together")),
    }

    let mut ordered: Vec<LexRecord> = Vec::new();
    let forms_fst = build_map(&forms, &mut ordered)?;
    let phrases_fst = build_map(&phrase_keys, &mut ordered)?;
    let records_bin = encode_records(&ordered, FORMAT_MINOR, &[])?;

    fs::create_dir_all(out)?;
    let mut files: Vec<(&str, Vec<u8>)> = vec![
        (FORMS, forms_fst),
        (PHRASES, phrases_fst),
        (RECORDS, records_bin),
        (SUFFIXES, suffix_text.into_bytes()),
    ];
    files.extend(extra);
    files.sort_by(|a, b| a.0.cmp(b.0));
    let mut listed = serde_json::Map::new();
    for (name, bytes) in &files {
        let path = out.join(name);
        if let Some(parent) = path.parent() {
            fs::create_dir_all(parent)?;
        }
        fs::write(&path, bytes)?;
        listed.insert(
            name.to_string(),
            serde_json::json!({ "sha256": sha256_hex(bytes), "size": bytes.len() }),
        );
    }
    let sources: Vec<serde_json::Value> = manifest
        .sources
        .iter()
        .enumerate()
        .map(|(id, s)| {
            serde_json::json!({
                "id": id, "license": s.license, "name": s.name,
                "sha256": s.sha256, "url": s.url,
            })
        })
        .collect();
    let mut json = serde_json::json!({
        "attribution": manifest.attribution,
        "counts": {
            "forms": forms.len(),
            "phrases": phrase_keys.len(),
            "records": ordered.len(),
            "suffixes": suffixes.len(),
        },
        "created": manifest.created,
        "files": listed,
        "formatVersion": format!("{FORMAT_MAJOR}.{FORMAT_MINOR}"),
        "license": manifest.license,
        "sources": sources,
        "version": manifest.version,
    });
    if let (Some(scale), Some(map)) = (manifest.langid_scale, json.as_object_mut()) {
        map.insert("langid".to_string(), serde_json::json!({ "scale": scale }));
    }
    let mut text = serde_json::to_string_pretty(&json).map_err(io::Error::other)?;
    text.push('\n');
    fs::write(out.join(MANIFEST), text)
}

/// Decodes a whole `records.bin`. Exposed for tools and tests; the reader
/// uses it through [`Lexicon::open`].
pub fn parse_records(bytes: &[u8]) -> Result<Vec<LexRecord>, OtaError> {
    decode_records(bytes, MAX_OPEN_BYTES).map(|(records, _)| records)
}

/// Parses `closed_class.tsv` (arabic, latin, modern, safe_replace, origin,
/// ambiguous) into one record per row, as the pack builder makes them: the
/// comma list of readings, at most one modern equivalent, the harmony of
/// the readings' last vowel (unknown when they disagree or it is long),
/// source id 0 and frequency 0. `safe_replace` needs the column, a
/// one-word equivalent, a key longer than [`MAX_UNSAFE_KEY_LETTERS`] and
/// no second reading of the spelling (`ambiguous`).
fn parse_closed_class(text: &str) -> Result<Vec<(String, LexRecord)>, OtaError> {
    let mut lines = text.lines().map(|l| l.strip_suffix('\r').unwrap_or(l));
    if lines.next() != Some(CLOSED_CLASS_HEADER) {
        return Err(corrupt("closed_class.tsv has no header"));
    }
    let mut out = Vec::new();
    for line in lines.filter(|l| !l.is_empty()) {
        let cols: Vec<&str> = line.split('\t').collect();
        let [arabic, latin, modern, safe, origin, ambiguous] = cols[..] else {
            return Err(corrupt("a closed_class.tsv row does not have six columns"));
        };
        let latin: Vec<String> = latin.split(',').map(str::to_string).collect();
        if arabic.is_empty() || latin.iter().any(String::is_empty) {
            return Err(corrupt(
                "a closed_class.tsv row has an empty spelling or reading",
            ));
        }
        let origin = match origin {
            "AR" => Origin::Ar,
            "FA" => Origin::Fa,
            "TR" => Origin::Tr,
            _ => Origin::Unknown,
        };
        let modern: Vec<String> = if modern.is_empty() {
            Vec::new()
        } else {
            vec![modern.to_string()]
        };
        let safe_replace = safe == "1"
            && ambiguous != "1"
            && modern.first().is_some_and(|m| !m.contains(' '))
            && pack_key(arabic).chars().count() > MAX_UNSAFE_KEY_LETTERS;
        let record = LexRecord {
            harmony: harmony_of(&latin),
            latin,
            latin_scholarly: None,
            pos: None,
            origin,
            freq: 0,
            modern,
            gloss: String::new(),
            source_ids: vec![0],
            safe_replace,
            unverified: false,
            gaf_mask: 0,
        };
        out.push((arabic.to_string(), record));
    }
    Ok(out)
}

/// Vowel class of the last vowel shared by every reading; unknown when the
/// readings disagree or the last vowel is long (`â`, `î`, `û`), whose
/// suffix vowel depends on the consonant before it.
fn harmony_of(latin: &[String]) -> Harmony {
    let one = |reading: &str| {
        for c in reading.chars().rev().flat_map(char::to_lowercase) {
            match c {
                'â' | 'î' | 'û' => return Harmony::Unknown,
                'a' | 'ı' | 'o' | 'u' => return Harmony::Back,
                'e' | 'i' | 'ö' | 'ü' => return Harmony::Front,
                _ => {}
            }
        }
        Harmony::Unknown
    };
    let first = latin.first().map_or(Harmony::Unknown, |r| one(r));
    if latin.iter().all(|r| one(r) == first) {
        first
    } else {
        Harmony::Unknown
    }
}

/// Parses `suffixes.tsv`: a header line, then one suffix per non-empty
/// line with exactly five tab-separated columns. Slots and `after` entries
/// are 1–5; `latin` is a comma list without empty items.
pub fn parse_suffixes(text: &str) -> Result<Vec<Suffix>, OtaError> {
    let mut lines = text.lines().map(|l| l.strip_suffix('\r').unwrap_or(l));
    if lines.next() != Some(SUFFIX_HEADER) {
        return Err(corrupt("suffixes.tsv has no header"));
    }
    let mut out = Vec::new();
    for line in lines.filter(|l| !l.is_empty()) {
        let cols: Vec<&str> = line.split('\t').collect();
        let [arabic, latin, harmony, slot, after] = cols[..] else {
            return Err(corrupt("a suffixes.tsv row does not have five columns"));
        };
        if arabic.is_empty() {
            return Err(corrupt("a suffix has no Arabic spelling"));
        }
        let latin: Vec<String> = latin.split(',').map(str::to_string).collect();
        if latin.iter().any(String::is_empty) {
            return Err(corrupt("a suffix has an empty Latin form"));
        }
        let harmony = match harmony {
            "A2" => SuffixHarmony::A2,
            "I4" => SuffixHarmony::I4,
            "NONE" => SuffixHarmony::None,
            _ => return Err(corrupt("a suffix has an unknown harmony class")),
        };
        let slot = parse_slot(slot)?;
        let after = if after.is_empty() {
            Vec::new()
        } else {
            after.split(',').map(parse_slot).collect::<Result<_, _>>()?
        };
        out.push(Suffix {
            arabic: arabic.to_string(),
            latin,
            harmony,
            slot,
            after,
        });
    }
    Ok(out)
}

/// Granule the open-memory estimate rounds every heap block up to. Common
/// allocators (jemalloc, Scudo, macOS malloc) hand out small blocks in
/// 16-byte steps; larger size classes waste more, which this does not count.
pub const HEAP_GRAIN: usize = 16;

/// Key a headword is stored under and a looked-up word is searched as:
/// [`key_form`] of the word with presentation forms folded, then the izafet
/// hamza (`ۀ`, which `key_form` makes from `هٔ`) as `ه`, hamza on alef
/// (`أ`, `إ`, wasla `ٱ`) as `ا`, and sağır kef (`ڭ`, `ݣ`) as `ک`. Ottoman
/// print and OCR use these forms of the same word, while the dictionaries
/// list the plain one; sağır kef is a dotted kef that print mostly omits.
/// A word-final hamza (`ء`) after a long vowel is dropped: after `ا` with
/// at least two letters before it (`اشیاء` → `اشیا`, but `ماء` stays), and
/// after `ی` with a letter before it (`شیء` → `شی`). Print leaves out the
/// final hamza of Arabic plurals and verbal nouns that dictionaries keep,
/// and the other way round; each word of a phrase key is folded alike.
pub fn pack_key(word: &str) -> String {
    key_letters(word).map(|(c, _)| c).collect()
}

/// Which kaf letters of `word`'s [`pack_key`] are `گ`: bit `i` for the
/// `i`-th kaf letter, the first [`GAF_MASK_LETTERS`] only.
pub fn gaf_mask(word: &str) -> u8 {
    key_letters(word)
        .filter(|&(c, _)| c == '\u{06A9}')
        .take(GAF_MASK_LETTERS)
        .enumerate()
        .fold(0, |mask, (i, (_, gaf))| mask | (u8::from(gaf) << i))
}

/// For each letter of `word`'s [`pack_key`], whether it was `گ` before
/// folding (every position, not only the first [`GAF_MASK_LETTERS`]).
pub fn gaf_letters(word: &str) -> Vec<bool> {
    key_letters(word).map(|(_, gaf)| gaf).collect()
}

/// Letters of [`pack_key`], each with whether it was `گ` before folding.
/// Ottoman print writes `گ` as `ک` or Arabic `ك` more often than not, so
/// both letters share one key and the record keeps the difference.
fn key_letters(word: &str) -> impl Iterator<Item = (char, bool)> {
    let mut letters = key_form(&fold_presentation_forms(word))
        .chars()
        .map(|c| match c {
            '\u{06C0}' | '\u{0629}' => ('\u{0647}', false),
            '\u{0623}' | '\u{0625}' | '\u{0671}' => ('\u{0627}', false),
            '\u{06AD}' | '\u{0763}' => ('\u{06A9}', false),
            '\u{06AF}' => ('\u{06A9}', true),
            c => (c, false),
        })
        .collect::<Vec<_>>();
    drop_final_hamza(&mut letters);
    letters.into_iter()
}

/// Removes each word-final `ء` that [`pack_key`] folds away: after `ا`
/// preceded by at least two letters of the word, or after `ی` preceded by
/// at least one.
fn drop_final_hamza(letters: &mut Vec<(char, bool)>) {
    const HAMZA: char = '\u{0621}';
    let mut i = 0;
    while i < letters.len() {
        let word_end = letters.get(i + 1).is_none_or(|&(c, _)| c.is_whitespace());
        if letters[i].0 == HAMZA && word_end {
            let start = letters[..i]
                .iter()
                .rposition(|&(c, _)| c.is_whitespace())
                .map_or(0, |p| p + 1);
            let before = i - start;
            let fold = match i.checked_sub(1).map(|p| letters[p].0) {
                Some('\u{0627}') => before >= 3,
                Some('\u{06CC}') => before >= 2,
                _ => false,
            };
            if fold {
                letters.remove(i);
                continue;
            }
        }
        i += 1;
    }
}

/// `key` without its izafet ending after a long vowel: a final `ئ`
/// (`دریائ` → `دریا`), or a final `ی` after `ا` or `و` (`دریای` → `دریا`);
/// `None` when nothing would be left but one letter.
pub(crate) fn izafet_stem(key: &str) -> Option<&str> {
    let stem = key.strip_suffix('\u{0626}').or_else(|| {
        key.strip_suffix('\u{06CC}')
            .filter(|s| s.ends_with('\u{0627}') || s.ends_with('\u{0648}'))
    })?;
    stem.chars().nth(1).is_some().then_some(stem)
}

/// Keys [`Lexicon::lookup`] tries after the exact key, in order: the
/// izafet stem, then each spelling of the key and of the stem with one `ا`
/// read as `آ` or one `آ` as `ا` (none when a key has more than
/// [`MAX_ALEF_VARIANTS`] of them).
fn fallback_keys(key: &str) -> Vec<String> {
    let stem = izafet_stem(key);
    let mut out: Vec<String> = stem.iter().map(|s| s.to_string()).collect();
    for base in std::iter::once(key).chain(stem) {
        out.extend(alef_variants(base));
    }
    out
}

/// Every spelling of `key` with exactly one `ا` swapped for `آ` or one `آ`
/// for `ا`; empty when `key` has none of them or more than
/// [`MAX_ALEF_VARIANTS`].
fn alef_variants(key: &str) -> Vec<String> {
    const ALEF: char = '\u{0627}';
    const MADDA: char = '\u{0622}';
    let chars: Vec<char> = key.chars().collect();
    let at: Vec<usize> = (0..chars.len())
        .filter(|&i| chars[i] == ALEF || chars[i] == MADDA)
        .collect();
    if at.len() > MAX_ALEF_VARIANTS {
        return Vec::new();
    }
    at.into_iter()
        .map(|i| {
            let mut out = chars.clone();
            out[i] = if out[i] == ALEF { MADDA } else { ALEF };
            out.into_iter().collect()
        })
        .collect()
}

/// Follows `bytes` from `node`; `None` when the FST has no such path.
fn follow<'f>(
    fst: &'f Fst<Vec<u8>>,
    mut node: Node<'f>,
    mut out: Output,
    bytes: &[u8],
) -> Option<(Node<'f>, Output)> {
    for &b in bytes {
        let t = node.transition(node.find_input(b)?);
        out = out.cat(t.out);
        node = fst.node(t.addr);
    }
    Some((node, out))
}

/// Depth-first walk of `phrases.fst` from word `i`: each word is one of its
/// candidate keys, words are joined by one space. Keeps in `best` the most
/// words (two or more) that end on a final state, and the first such match
/// found for that count.
fn walk_phrase<'f>(
    fst: &'f Fst<Vec<u8>>,
    node: Node<'f>,
    out: Output,
    words: &[Vec<String>],
    i: usize,
    best: &mut Option<(usize, u64)>,
) {
    for candidate in &words[i] {
        let start = if i == 0 {
            Some((node, out))
        } else {
            follow(fst, node, out, b" ")
        };
        let Some((next, next_out)) =
            start.and_then(|(n, o)| follow(fst, n, o, candidate.as_bytes()))
        else {
            continue;
        };
        let n = i + 1;
        if n >= 2 && next.is_final() && best.is_none_or(|(b, _)| n > b) {
            *best = Some((n, next_out.cat(next.final_output()).value()));
        }
        if n < words.len() {
            walk_phrase(fst, next, next_out, words, n, best);
        }
    }
}

/// Heap the allocator hands out for a block of `bytes`.
fn heap_block(bytes: usize) -> usize {
    if bytes == 0 {
        0
    } else {
        bytes.next_multiple_of(HEAP_GRAIN)
    }
}

/// Heap of a `Vec<String>`: its buffer and every string's buffer.
fn vec_heap(v: &Vec<String>) -> usize {
    heap_block(v.capacity() * std::mem::size_of::<String>())
        + v.iter().map(|s| heap_block(s.capacity())).sum::<usize>()
}

/// Why a record's readings cannot be used: no Latin reading, or an empty
/// item that a consumer would show as an empty word.
fn reading_problem(latin: &[String], modern: &[String]) -> Option<&'static str> {
    if latin.is_empty() {
        Some("a record has no Latin reading")
    } else if latin.iter().chain(modern).any(String::is_empty) {
        Some("a record has an empty Latin or modern item")
    } else {
        None
    }
}

fn too_big() -> OtaError {
    corrupt("pack needs more than 15 MB when open")
}

fn corrupt(reason: &str) -> OtaError {
    OtaError::PackCorrupt {
        reason: reason.to_string(),
    }
}

fn invalid(reason: &str) -> io::Error {
    io::Error::new(io::ErrorKind::InvalidInput, reason.to_string())
}

pub(crate) fn sha256_hex(bytes: &[u8]) -> String {
    use std::fmt::Write as _;
    Sha256::digest(bytes)
        .iter()
        .fold(String::with_capacity(64), |mut s, b| {
            let _ = write!(s, "{b:02x}");
            s
        })
}

/// A relative path made of plain components, so joining it to the pack
/// directory never leaves that directory.
fn is_safe_name(name: &str) -> bool {
    !name.is_empty()
        && name.len() <= 200
        && !name.contains('\\')
        && name
            .split('/')
            .all(|c| !c.is_empty() && c != "." && c != "..")
}

/// Byte count and lower-case hex SHA-256 of at most `limit + 1` bytes of
/// `path`, read in 64 KiB chunks.
fn hash_bounded(path: &Path, limit: u64) -> Result<(u64, String), OtaError> {
    use std::fmt::Write as _;
    use std::io::Read as _;
    let io_err = |e: io::Error| OtaError::Io {
        reason: e.kind().to_string(),
    };
    let mut file = fs::File::open(path)
        .map_err(io_err)?
        .take(limit.saturating_add(1));
    let mut hasher = Sha256::new();
    let mut buf = vec![0u8; 64 * 1024];
    let mut total = 0u64;
    loop {
        let n = file.read(&mut buf).map_err(io_err)?;
        if n == 0 {
            break;
        }
        hasher.update(&buf[..n]);
        total += n as u64;
    }
    let hex = hasher.finalize().iter().fold(String::new(), |mut s, b| {
        let _ = write!(s, "{b:02x}");
        s
    });
    Ok((total, hex))
}

/// Reads at most `limit` bytes; a longer file is damaged, not truncated.
fn read_bounded(path: &Path, limit: u64) -> Result<Vec<u8>, OtaError> {
    use std::io::Read as _;
    let file = fs::File::open(path).map_err(|e| OtaError::Io {
        reason: e.kind().to_string(),
    })?;
    let mut bytes = Vec::new();
    file.take(limit.saturating_add(1))
        .read_to_end(&mut bytes)
        .map_err(|e| OtaError::Io {
            reason: e.kind().to_string(),
        })?;
    if bytes.len() as u64 > limit {
        return Err(corrupt("a pack file is longer than allowed"));
    }
    Ok(bytes)
}

fn parse_slot(text: &str) -> Result<u8, OtaError> {
    match text.parse::<u8>() {
        Ok(n @ 1..=5) => Ok(n),
        _ => Err(corrupt("a suffix slot is not 1-5")),
    }
}

fn render_suffixes(suffixes: &[Suffix]) -> io::Result<String> {
    let mut text = format!("{SUFFIX_HEADER}\n");
    for s in suffixes {
        let harmony = match s.harmony {
            SuffixHarmony::A2 => "A2",
            SuffixHarmony::I4 => "I4",
            SuffixHarmony::None => "NONE",
        };
        let after: Vec<String> = s.after.iter().map(u8::to_string).collect();
        text.push_str(&format!(
            "{}\t{}\t{harmony}\t{}\t{}\n",
            s.arabic,
            s.latin.join(","),
            s.slot,
            after.join(",")
        ));
    }
    // The reader's parser is the contract: a row it would not give back
    // unchanged (tabs, commas or newlines inside a field, bad slots) is refused.
    match parse_suffixes(&text) {
        Ok(back) if back == suffixes => Ok(text),
        _ => Err(invalid("a suffix row cannot be written to suffixes.tsv")),
    }
}

fn split_value(value: u64) -> (usize, usize) {
    ((value >> 8) as usize, (value & 0xFF) as usize)
}

/// Appends each key's records to `ordered` and maps the key to its range.
/// A key's records go in [`LexRecord::gaf_mask`] order, input order within
/// one mask (the sort is stable).
fn build_map(
    keys: &BTreeMap<String, Vec<LexRecord>>,
    ordered: &mut Vec<LexRecord>,
) -> io::Result<Vec<u8>> {
    let mut builder = MapBuilder::memory();
    for (key, records) in keys {
        if records.len() > 255 {
            return Err(invalid(&format!("more than 255 records for {key:?}")));
        }
        let value = ((ordered.len() as u64) << 8) | records.len() as u64;
        let mut records = records.clone();
        records.sort_by_key(|r| r.gaf_mask);
        ordered.extend(records);
        builder.insert(key, value).map_err(io::Error::other)?;
    }
    builder.into_inner().map_err(io::Error::other)
}

/// Opens one FST and checks every value against the record count. Walking
/// the whole map here decodes every node once; a panic from a damaged node
/// that still matches its digest becomes `PackCorrupt`.
fn open_map(bytes: Vec<u8>, name: &str, records: usize) -> Result<Map<Vec<u8>>, OtaError> {
    let damaged = || corrupt(&format!("{name} is damaged"));
    let map = Map::new(bytes).map_err(|_| damaged())?;
    map.as_fst().verify().map_err(|_| damaged())?;
    let valid = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        let mut stream = map.stream();
        while let Some((_, value)) = stream.next() {
            let (first, count) = split_value(value);
            if count == 0 || first.checked_add(count).is_none_or(|end| end > records) {
                return false;
            }
        }
        true
    }));
    match valid {
        Ok(true) => Ok(map),
        _ => Err(damaged()),
    }
}

/// Most words in any phrase key, so lookups try no longer prefix.
fn longest_phrase(map: &Map<Vec<u8>>) -> Result<usize, OtaError> {
    let mut longest = 0;
    let mut stream = map.stream();
    while let Some((key, _)) = stream.next() {
        let key = std::str::from_utf8(key).map_err(|_| corrupt("phrases.fst key is not UTF-8"))?;
        longest = longest.max(key.split(' ').count());
    }
    Ok(longest)
}

fn put_count(buf: &mut Vec<u8>, n: usize) -> io::Result<()> {
    buf.push(u8::try_from(n).map_err(|_| invalid("more than 255 items in one field"))?);
    Ok(())
}

fn put_text(buf: &mut Vec<u8>, text: &str) -> io::Result<()> {
    let len =
        u16::try_from(text.len()).map_err(|_| invalid("a text is longer than 65535 bytes"))?;
    buf.extend_from_slice(&len.to_le_bytes());
    buf.extend_from_slice(text.as_bytes());
    Ok(())
}

fn encode_record(r: &LexRecord, tail: &[u8]) -> io::Result<Vec<u8>> {
    if r.modern.len() > MAX_MODERN {
        return Err(invalid("more than 3 modern equivalents"));
    }
    let mut flags = 0;
    if r.safe_replace {
        flags |= FLAG_SAFE_REPLACE;
    }
    if r.unverified {
        flags |= FLAG_UNVERIFIED;
    }
    if r.latin_scholarly.is_some() {
        flags |= FLAG_SCHOLARLY;
    }
    if r.pos.is_some() {
        flags |= FLAG_POS;
    }
    flags |= (r.gaf_mask & 0x0F) << GAF_SHIFT;
    let origin = match r.origin {
        Origin::Unknown => 0,
        Origin::Ar => 1,
        Origin::Fa => 2,
        Origin::Tr => 3,
        Origin::Mix => 4,
    };
    let harmony = match r.harmony {
        Harmony::Unknown => 0,
        Harmony::Back => 1,
        Harmony::Front => 2,
    };
    let mut body = vec![flags, origin, harmony];
    body.extend_from_slice(&r.freq.to_le_bytes());
    put_count(&mut body, r.latin.len())?;
    for latin in &r.latin {
        put_text(&mut body, latin)?;
    }
    if let Some(scholarly) = &r.latin_scholarly {
        put_text(&mut body, scholarly)?;
    }
    if let Some(pos) = r.pos {
        body.push(pos);
    }
    put_count(&mut body, r.modern.len())?;
    for modern in &r.modern {
        put_text(&mut body, modern)?;
    }
    put_text(&mut body, &r.gloss)?;
    put_count(&mut body, r.source_ids.len())?;
    body.extend_from_slice(&r.source_ids);
    body.extend_from_slice(tail);
    let len =
        u16::try_from(body.len()).map_err(|_| invalid("a record is longer than 65535 bytes"))?;
    let mut out = len.to_le_bytes().to_vec();
    out.append(&mut body);
    Ok(out)
}

/// `records.bin` bytes; `tail` is appended to every record, which is how a
/// later minor version adds fields.
fn encode_records(records: &[LexRecord], minor: u16, tail: &[u8]) -> io::Result<Vec<u8>> {
    let count = u32::try_from(records.len()).map_err(|_| invalid("too many records"))?;
    let mut out = Vec::from(&RECORDS_MAGIC[..]);
    out.extend_from_slice(&FORMAT_MAJOR.to_le_bytes());
    out.extend_from_slice(&minor.to_le_bytes());
    out.extend_from_slice(&count.to_le_bytes());
    let mut body = Vec::new();
    let mut offsets = Vec::with_capacity(records.len());
    let start = HEADER_LEN + 4 * records.len();
    for record in records {
        let offset =
            u32::try_from(start + body.len()).map_err(|_| invalid("records.bin over 4 GB"))?;
        offsets.push(offset);
        body.extend(encode_record(record, tail)?);
    }
    for offset in offsets {
        out.extend_from_slice(&offset.to_le_bytes());
    }
    out.append(&mut body);
    Ok(out)
}

/// Bounds-checked reader over one byte slice.
struct Cursor<'a> {
    bytes: &'a [u8],
    pos: usize,
}

impl<'a> Cursor<'a> {
    fn take(&mut self, n: usize) -> Result<&'a [u8], OtaError> {
        let end = self
            .pos
            .checked_add(n)
            .filter(|&end| end <= self.bytes.len())
            .ok_or_else(|| corrupt("a field runs past the end of its record"))?;
        let slice = &self.bytes[self.pos..end];
        self.pos = end;
        Ok(slice)
    }

    fn u8(&mut self) -> Result<u8, OtaError> {
        Ok(self.take(1)?[0])
    }

    fn u16(&mut self) -> Result<u16, OtaError> {
        let b = self.take(2)?;
        Ok(u16::from_le_bytes([b[0], b[1]]))
    }

    fn u32(&mut self) -> Result<u32, OtaError> {
        let b = self.take(4)?;
        Ok(u32::from_le_bytes([b[0], b[1], b[2], b[3]]))
    }

    fn text(&mut self) -> Result<String, OtaError> {
        let len = usize::from(self.u16()?);
        String::from_utf8(self.take(len)?.to_vec()).map_err(|_| corrupt("a text is not UTF-8"))
    }

    /// A counted list of texts. The vector is allocated at its exact length
    /// so the open-memory estimate matches the heap it takes.
    fn texts(&mut self) -> Result<Vec<String>, OtaError> {
        let n = usize::from(self.u8()?);
        let mut out = Vec::with_capacity(n);
        for _ in 0..n {
            out.push(self.text()?);
        }
        Ok(out)
    }
}

/// Decodes `records.bin` and estimates the heap the records hold. The
/// record count is checked against the file length, and the record array
/// against `budget`, before any allocation; decoding stops once the
/// estimate passes `budget`.
fn decode_records(bytes: &[u8], budget: usize) -> Result<(Vec<LexRecord>, usize), OtaError> {
    let mut head = Cursor { bytes, pos: 0 };
    if head.take(4).ok() != Some(&RECORDS_MAGIC[..]) {
        return Err(corrupt("records.bin has no OTAR header"));
    }
    let major = head.u16()?;
    let minor = head.u16()?;
    if major != FORMAT_MAJOR {
        return Err(OtaError::PackVersion {
            found: format!("{major}.{minor}"),
        });
    }
    let count = head.u32()? as usize;
    if count > (bytes.len() - HEADER_LEN) / (4 + MIN_RECORD_LEN) {
        return Err(corrupt("records.bin is shorter than its record count"));
    }
    let mut heap = heap_block(count * std::mem::size_of::<LexRecord>());
    if heap > budget {
        return Err(too_big());
    }
    let mut records = Vec::with_capacity(count);
    for _ in 0..count {
        let offset = head.u32()? as usize;
        let mut at = Cursor { bytes, pos: offset };
        if offset > bytes.len() {
            return Err(corrupt("a record offset is past the end of records.bin"));
        }
        let len = usize::from(at.u16()?);
        let mut r = Cursor {
            bytes: at.take(len)?,
            pos: 0,
        };
        let flags = r.u8()?;
        let origin = match r.u8()? {
            0 => Origin::Unknown,
            1 => Origin::Ar,
            2 => Origin::Fa,
            3 => Origin::Tr,
            4 => Origin::Mix,
            _ => return Err(corrupt("a record has an unknown origin")),
        };
        let harmony = match r.u8()? {
            0 => Harmony::Unknown,
            1 => Harmony::Back,
            2 => Harmony::Front,
            _ => return Err(corrupt("a record has an unknown harmony")),
        };
        let freq = r.u16()?;
        let latin = r.texts()?;
        let latin_scholarly = if flags & FLAG_SCHOLARLY != 0 {
            Some(r.text()?)
        } else {
            None
        };
        let pos = if flags & FLAG_POS != 0 {
            Some(r.u8()?)
        } else {
            None
        };
        let modern = r.texts()?;
        if modern.len() > MAX_MODERN {
            return Err(corrupt("a record has more than 3 modern equivalents"));
        }
        if let Some(reason) = reading_problem(&latin, &modern) {
            return Err(corrupt(reason));
        }
        let gloss = r.text()?;
        let n = usize::from(r.u8()?);
        let source_ids = r.take(n)?.to_vec();
        // Bytes left in the record are fields of a later minor version.
        let record = LexRecord {
            latin,
            latin_scholarly,
            pos,
            origin,
            harmony,
            freq,
            modern,
            gloss,
            source_ids,
            safe_replace: flags & FLAG_SAFE_REPLACE != 0,
            unverified: flags & FLAG_UNVERIFIED != 0,
            gaf_mask: flags >> GAF_SHIFT,
        };
        heap += record_heap(&record);
        if heap > budget {
            return Err(too_big());
        }
        records.push(record);
    }
    Ok((records, heap))
}

/// Heap one record owns outside the record array.
fn record_heap(r: &LexRecord) -> usize {
    vec_heap(&r.latin)
        + r.latin_scholarly
            .as_ref()
            .map_or(0, |s| heap_block(s.capacity()))
        + vec_heap(&r.modern)
        + heap_block(r.gloss.capacity())
        + heap_block(r.source_ids.capacity())
}

#[cfg(test)]
mod tests {
    use super::*;

    /// `pack_key` equals the vector the lexicon merge tool
    /// (`tools/ota/merge_sources.py`) is tested against, so the S5a held-out
    /// words the tool removes are the ones the pack could answer.
    #[test]
    fn pack_key_matches_shared_tsv() {
        let path = concat!(
            env!("CARGO_MANIFEST_DIR"),
            "/../../test/resources/ota/pack_keys.tsv"
        );
        let tsv = std::fs::read_to_string(path).expect("shared pack-key vector");
        let text = |h: &str| -> String {
            h.split_whitespace()
                .map(|c| char::from_u32(u32::from_str_radix(c, 16).unwrap()).unwrap())
                .collect()
        };
        let mut rows = 0;
        for row in tsv
            .lines()
            .filter(|r| !r.trim().is_empty() && !r.starts_with('#'))
        {
            let cols: Vec<&str> = row.split('\t').collect();
            assert_eq!(pack_key(&text(cols[0])), text(cols[1]), "{}", cols[2]);
            rows += 1;
        }
        assert!(rows >= 20);
    }

    fn rec(latin: &str, gloss: &str) -> LexRecord {
        LexRecord {
            latin: vec![latin.to_string()],
            latin_scholarly: None,
            pos: None,
            origin: Origin::Unknown,
            harmony: Harmony::Unknown,
            freq: 0,
            modern: vec![],
            gloss: gloss.to_string(),
            source_ids: vec![0],
            safe_replace: false,
            unverified: false,
            gaf_mask: 0,
        }
    }

    fn full(latin: &[&str], gloss: &str) -> LexRecord {
        LexRecord {
            latin: latin.iter().map(|s| s.to_string()).collect(),
            latin_scholarly: Some("ḳalem".to_string()),
            pos: Some(1),
            origin: Origin::Ar,
            harmony: Harmony::Back,
            freq: 6931,
            modern: vec!["kalem".to_string(), "yazı aracı".to_string()],
            gloss: gloss.to_string(),
            source_ids: vec![0, 1],
            safe_replace: true,
            unverified: false,
            gaf_mask: 0,
        }
    }

    fn manifest() -> ManifestInput {
        ManifestInput {
            version: "test-1".to_string(),
            created: "2026-12-25T00:00:00Z".to_string(),
            license: "CC-BY-SA-4.0".to_string(),
            attribution: "Test sources".to_string(),
            sources: vec![
                SourceInfo {
                    name: "Redhouse 1890".to_string(),
                    license: "public-domain".to_string(),
                    url: "https://example.org/redhouse".to_string(),
                    sha256: "00".repeat(32),
                },
                SourceInfo {
                    name: "Vikisözlük".to_string(),
                    license: "CC-BY-SA-4.0".to_string(),
                    url: "https://example.org/wiki".to_string(),
                    sha256: "11".repeat(32),
                },
            ],
            extra_files: vec![],
            langid_scale: None,
        }
    }

    fn suffixes() -> Vec<Suffix> {
        vec![
            Suffix {
                arabic: "لر".to_string(),
                latin: vec!["lar".to_string(), "ler".to_string()],
                harmony: SuffixHarmony::A2,
                slot: 1,
                after: vec![],
            },
            Suffix {
                arabic: "ی".to_string(),
                latin: vec!["ı".to_string(), "i".to_string()],
                harmony: SuffixHarmony::I4,
                slot: 3,
                after: vec![1, 2],
            },
        ]
    }

    type Entries = Vec<(String, LexRecord)>;
    type Phrases = Vec<(Vec<String>, LexRecord)>;

    fn sample() -> (Entries, Phrases) {
        let entries = vec![
            ("قلم".to_string(), full(&["kalem"], "pen")),
            ("كتاب".to_string(), rec("kitap", "book")),
            ("قلم".to_string(), rec("kalam", "reed")),
            ("اول".to_string(), rec("evvel", "first")),
        ];
        let phrases = vec![(
            vec!["بر".to_string(), "تقريبا".to_string()],
            rec("bir takrîben", "approximately"),
        )];
        (entries, phrases)
    }

    struct TempDir(PathBuf);

    impl TempDir {
        fn new(tag: &str) -> TempDir {
            use std::sync::atomic::{AtomicUsize, Ordering};
            static N: AtomicUsize = AtomicUsize::new(0);
            let n = N.fetch_add(1, Ordering::SeqCst);
            let dir =
                std::env::temp_dir().join(format!("ota-lex-{tag}-{}-{n}", std::process::id()));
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

    fn build(tag: &str) -> TempDir {
        let t = TempDir::new(tag);
        let (entries, phrases) = sample();
        write_pack(&entries, &phrases, &suffixes(), &manifest(), &t.0).unwrap();
        t
    }

    fn sha_hex(bytes: &[u8]) -> String {
        Sha256::digest(bytes)
            .iter()
            .map(|b| format!("{b:02x}"))
            .collect()
    }

    /// Replaces one pack file and rewrites its manifest size and digest, so
    /// the reader's parser, not the digest check, meets the new bytes.
    fn replace_digested(dir: &Path, name: &str, bytes: &[u8]) {
        fs::write(dir.join(name), bytes).unwrap();
        let path = dir.join(MANIFEST);
        let mut m: serde_json::Value = serde_json::from_slice(&fs::read(&path).unwrap()).unwrap();
        m["files"][name]["size"] = serde_json::json!(bytes.len());
        m["files"][name]["sha256"] = serde_json::json!(sha_hex(bytes));
        fs::write(&path, serde_json::to_vec_pretty(&m).unwrap()).unwrap();
    }

    /// Seeded xorshift64*; the fuzz cases are the same on every run.
    struct Rng(u64);

    impl Rng {
        fn next(&mut self) -> u64 {
            self.0 ^= self.0 >> 12;
            self.0 ^= self.0 << 25;
            self.0 ^= self.0 >> 27;
            self.0.wrapping_mul(0x2545_F491_4F6C_DD1D)
        }
        fn below(&mut self, n: usize) -> usize {
            (self.next() % n as u64) as usize
        }
        fn bytes(&mut self, len: usize) -> Vec<u8> {
            (0..len).map(|_| self.next() as u8).collect()
        }
    }

    /// Counts the heap this thread allocates while [`counting::measure`]
    /// runs; other threads and other times are not counted. Its
    /// `#[global_allocator]` serves the whole lib test binary (every
    /// module's tests); it only forwards calls, and no other test module may
    /// declare a second one.
    mod counting {
        use std::alloc::{GlobalAlloc, Layout, System};
        use std::cell::Cell;

        thread_local! {
            static ON: Cell<bool> = const { Cell::new(false) };
            static LIVE: Cell<isize> = const { Cell::new(0) };
            static PEAK: Cell<isize> = const { Cell::new(0) };
        }

        fn add(n: isize) {
            let _ = ON.try_with(|on| {
                if on.get() {
                    let live = LIVE.with(|l| {
                        l.set(l.get() + n);
                        l.get()
                    });
                    PEAK.with(|p| p.set(p.get().max(live)));
                }
            });
        }

        struct Counting;

        // SAFETY: forwards every call to the system allocator unchanged.
        unsafe impl GlobalAlloc for Counting {
            unsafe fn alloc(&self, layout: Layout) -> *mut u8 {
                let p = unsafe { System.alloc(layout) };
                if !p.is_null() {
                    add(layout.size() as isize);
                }
                p
            }

            unsafe fn dealloc(&self, ptr: *mut u8, layout: Layout) {
                unsafe { System.dealloc(ptr, layout) };
                add(-(layout.size() as isize));
            }
        }

        #[global_allocator]
        static COUNTING: Counting = Counting;

        /// Runs `f`; returns its value, the bytes still allocated when it
        /// returns, and the most bytes allocated at any time during it.
        pub fn measure<T>(f: impl FnOnce() -> T) -> (T, usize, usize) {
            LIVE.with(|l| l.set(0));
            PEAK.with(|p| p.set(0));
            ON.with(|on| on.set(true));
            let value = f();
            ON.with(|on| on.set(false));
            let live = LIVE.with(Cell::get).max(0) as usize;
            let peak = PEAK.with(Cell::get).max(0) as usize;
            (value, live, peak)
        }
    }

    /// `n` synthetic records spread over `n / 2` keys, with one- and
    /// two-item reading lists like the real lexicon's.
    fn synthetic(n: usize) -> Entries {
        let letters: Vec<char> = "ابتثجحخدذرزسشصضطظعغفقکگلمنوهی".chars().collect();
        (0..n)
            .map(|i| {
                let mut key = String::new();
                let mut k = i / 2 + 1;
                while k > 0 {
                    key.push(letters[k % letters.len()]);
                    k /= letters.len();
                }
                let mut r = rec(&format!("okunuş{i}"), &"anlam ".repeat(1 + i % 5));
                if i % 3 == 0 {
                    r.latin.push(format!("ikinci{i}"));
                    r.modern = vec![format!("bugün{i}")];
                    r.latin_scholarly = Some(format!("ḳ{i}"));
                }
                (key, r)
            })
            .collect()
    }

    #[test]
    fn open_memory_estimate_covers_the_measured_heap() {
        let t = TempDir::new("memory");
        let (_, phrases) = sample();
        write_pack(&synthetic(6000), &phrases, &suffixes(), &manifest(), &t.0).unwrap();
        let core: usize = [RECORDS, FORMS, PHRASES, SUFFIXES]
            .iter()
            .map(|n| fs::metadata(t.0.join(n)).unwrap().len() as usize)
            .sum();

        let (lex, live, peak) = counting::measure(|| Lexicon::open(&t.0).unwrap());
        let estimate = lex.memory_bytes();
        eprintln!("estimate {estimate} live {live} peak {peak} core files {core}");
        // The estimate never undercounts what the open value holds, and its
        // rounding adds at most a third. The second bound depends on how
        // serde_json and fst size their buffers; after an upgrade of either,
        // loosen it rather than the first.
        assert!(live <= estimate, "live {live} > estimate {estimate}");
        assert!(
            estimate * 3 <= live * 4,
            "estimate {estimate} vs live {live}"
        );
        // The peak is the files being decoded plus what is kept, plus the
        // manifest and small parser buffers.
        assert!(
            peak <= core + estimate + 64 * 1024,
            "peak {peak} > core {core} + estimate {estimate}"
        );
        drop(lex);

        // The limit bounds the peak, not only what is kept.
        assert!(matches!(
            open_with_limit(&t.0, estimate),
            Err(OtaError::PackCorrupt { .. })
        ));
        assert!(open_with_limit(&t.0, core + estimate).is_ok());
    }

    /// A pack and the built-in list give every closed-class spelling the
    /// same readings in the same order: an installed pack built from an
    /// older list would read such a word differently from the reader
    /// without a pack.
    #[test]
    #[ignore = "needs the release lexicon pack: OKUMAHANE_OTA_LEX=<pack dir>"]
    fn real_pack_matches_builtin_closed_class() {
        let dir = std::env::var("OKUMAHANE_OTA_LEX").expect("OKUMAHANE_OTA_LEX=<pack dir>");
        let pack = Lexicon::open(Path::new(&dir)).unwrap();
        let builtin = Lexicon::builtin();
        let closed = |lex: &Lexicon, key: &str| -> Vec<Vec<String>> {
            lex.records(key)
                .iter()
                .filter(|r| {
                    r.source_ids
                        .iter()
                        .any(|&id| lex.source_name(id).starts_with(CLOSED_CLASS_SOURCE))
                })
                .map(|r| r.latin.clone())
                .collect()
        };
        let rows = parse_closed_class(BUILTIN_CLOSED_CLASS).unwrap();
        let mut keys: Vec<String> = rows.iter().map(|(w, _)| pack_key(w)).collect();
        keys.dedup();
        let differ: Vec<_> = keys
            .iter()
            .filter(|k| closed(&pack, k) != closed(&builtin, k))
            .map(|k| (k.clone(), closed(&pack, k), closed(&builtin, k)))
            .collect();
        assert!(differ.is_empty(), "{differ:?}");
    }

    /// Measures a pack built elsewhere: `OTA_LEX_PROBE=<pack dir>`.
    #[test]
    #[ignore = "needs OTA_LEX_PROBE pointing at a built pack"]
    fn probe_open_memory() {
        let dir = PathBuf::from(std::env::var("OTA_LEX_PROBE").unwrap());
        let (lex, live, peak) = counting::measure(|| Lexicon::open(&dir).unwrap());
        eprintln!("estimate {} live {live} peak {peak}", lex.memory_bytes());
        assert!(live <= lex.memory_bytes());
    }

    #[test]
    fn real_print_spellings_find_the_headword() {
        let entries: Entries = vec![
            ("خانه".into(), rec("hâne", "house")),
            ("امر".into(), rec("emr", "order")),
            ("ایله".into(), rec("ile", "with")),
            ("گوزل".into(), rec("güzel", "beautiful")),
            ("دکل".into(), rec("değil", "not")),
            ("سکز".into(), rec("sekiz", "eight")),
            ("و".into(), rec("ve", "and")),
            ("دریا".into(), rec("deryâ", "sea")),
            // Gaf headword listed first: the writer still puts kaf first.
            ("گل".into(), rec("gül", "rose")),
            ("کل".into(), rec("kül", "ash")),
            ("دڭز".into(), rec("deniz", "sea")),
            ("آدم".into(), rec("âdem", "man")),
            ("ماده".into(), rec("madde", "matter")),
            ("صنعت".into(), rec("san'at", "art")),
            ("اشیاء".into(), rec("eşyâ", "things")),
            ("علماء".into(), rec("ulemâ", "scholars")),
            ("اجراء".into(), rec("icrâ", "execution")),
            ("انشا".into(), rec("inşâ", "composition")),
            ("شی".into(), rec("şey", "thing")),
        ];
        let phrases: Phrases = vec![
            (
                vec!["مجله".into(), "احکام".into()],
                rec("mecelle-i ahkâm", "code"),
            ),
            (
                vec!["گوزل".into(), "صنعت".into()],
                rec("güzel san'at", "fine art"),
            ),
        ];
        let t = TempDir::new("spellings");
        write_pack(&entries, &phrases, &suffixes(), &manifest(), &t.0).unwrap();
        let lex = Lexicon::open(&t.0).unwrap();
        let latin = |w: &str| lex.records(w).first().map(|r| r.latin[0].clone());
        let cases = [
            // izafet hamza, combining and precomposed
            ("خانه\u{0654}", "hâne"),
            ("خانۀ", "hâne"),
            // presentation forms
            ("\u{FEA7}\u{FE8E}\u{FEE7}\u{FEEA}", "hâne"),
            ("\u{FEB3}\u{FEDC}\u{FEB0}", "sekiz"),
            ("\u{FEED}", "ve"),
            // hamza on alef
            ("أمر", "emr"),
            ("إيله", "ile"),
            // gaf printed as Arabic or Persian kaf
            ("كوزل", "güzel"),
            ("کوزل", "güzel"),
            // sağır kef either way
            ("دڭل", "değil"),
            ("دكل", "değil"),
            ("دکز", "deniz"),
            // izafet after a long vowel: hamza ye, or plain ye after ا/و
            ("دریائ", "deryâ"),
            ("دریا\u{06CC}\u{0654}", "deryâ"),
            ("دریای", "deryâ"),
            ("دریاى", "deryâ"),
            // madda dropped by OCR or print
            ("ادم", "âdem"),
            // teh marbuta for final he
            ("مادة", "madde"),
            // final hamza after a long vowel: print drops it where the
            // dictionary keeps it, and the other way round
            ("اشیا", "eşyâ"),
            ("اشیاء", "eşyâ"),
            ("علما", "ulemâ"),
            ("علمای", "ulemâ"),
            ("اجرا", "icrâ"),
            ("اجرای", "icrâ"),
            ("انشاء", "inşâ"),
            ("شیء", "şey"),
            ("شیئ", "şey"),
        ];
        for (word, want) in cases {
            assert_eq!(latin(word).as_deref(), Some(want), "{word:?}");
        }
        assert!(lex.records("ئ").is_empty());
        // ye after a consonant is a suffix, not an izafet ending
        assert!(lex.records("امری").is_empty());

        // Kaf and gaf share one key: a printed kaf finds both words, the
        // kaf headword first; the record says which letter it was written
        // with, so a printed gaf can rule out the kaf reading.
        let readings = |w: &str| -> Vec<(String, u8)> {
            lex.records(w)
                .iter()
                .map(|r| (r.latin[0].clone(), r.gaf_mask))
                .collect()
        };
        let both = vec![("kül".to_string(), 0), ("gül".to_string(), 1)];
        for word in ["كل", "کل", "گل"] {
            assert_eq!(readings(word), both, "{word:?}");
        }
        let fitting = |w: &str| -> Vec<String> {
            lex.records(w)
                .iter()
                .filter(|r| r.fits_gaf(gaf_mask(w)))
                .map(|r| r.latin[0].clone())
                .collect()
        };
        assert_eq!(fitting("گل"), ["gül"]);
        assert_eq!(fitting("كل"), ["kül", "gül"]);
        assert_eq!(gaf_mask("گوکده"), 0b01);
        assert_eq!(gaf_mask("کوگده"), 0b10);
        assert_eq!(gaf_mask("دڭز"), 0);

        for words in [
            ["مجله", "احکام"],
            ["مجله\u{0654}", "احکام"],
            ["مجلۀ", "احكام"],
            ["\u{FEE3}\u{FEA0}\u{FEE0}\u{FEEA}", "احکام"],
        ] {
            let (n, recs) = lex.phrase(&[words[0], words[1], "قلم"]).unwrap();
            assert_eq!(
                (n, recs[0].latin[0].as_str()),
                (2, "mecelle-i ahkâm"),
                "{words:?}"
            );
        }
        for first in ["گوزل", "كوزل", "کوزل"] {
            let (n, recs) = lex.phrase(&[first, "صنعت"]).unwrap();
            assert_eq!((n, recs[0].latin[0].as_str()), (2, "güzel san'at"));
            assert_eq!(recs[0].gaf_mask, 1);
        }
    }

    #[test]
    fn lookup_tells_exact_from_fallback() {
        let entries: Entries = vec![
            ("دریا".into(), rec("deryâ", "sea")),
            ("آدم".into(), rec("âdem", "man")),
            ("ادم".into(), rec("edem", "leather")),
        ];
        let t = TempDir::new("match");
        write_pack(&entries, &[], &suffixes(), &manifest(), &t.0).unwrap();
        let lex = Lexicon::open(&t.0).unwrap();
        let kind = |w: &str| lex.lookup(w).map(|(m, r)| (m, r[0].latin[0].clone()));
        assert_eq!(kind("دریا"), Some((LexMatch::Exact, "deryâ".into())));
        assert_eq!(kind("دریای"), Some((LexMatch::Fallback, "deryâ".into())));
        // An exact key is never replaced by its madda respelling.
        assert_eq!(kind("ادم"), Some((LexMatch::Exact, "edem".into())));
        assert_eq!(kind("آدم"), Some((LexMatch::Exact, "âdem".into())));
        assert_eq!(kind("قلم"), None);
        assert!(lex.records("قلم").is_empty());
    }

    #[test]
    fn phrase_length_is_bounded() {
        let (entries, _) = sample();
        let m = manifest();
        let t = TempDir::new("phrase-len");
        let words = |n: usize| -> Vec<String> {
            (0..n).map(|i| format!("ب{}", "ت".repeat(i + 1))).collect()
        };
        let max = vec![(words(MAX_PHRASE_WORDS), rec("uzun", "long"))];
        write_pack(&entries, &max, &suffixes(), &m, &t.0).unwrap();
        let lex = Lexicon::open(&t.0).unwrap();
        let w = words(MAX_PHRASE_WORDS);
        let mut page: Vec<&str> = w.iter().map(String::as_str).collect();
        page.extend(std::iter::repeat_n("کتاب", 3000));
        assert_eq!(lex.phrase(&page).unwrap().0, MAX_PHRASE_WORDS);

        let over = vec![(words(MAX_PHRASE_WORDS + 1), rec("uzun", "long"))];
        assert!(write_pack(&entries, &over, &suffixes(), &m, &t.0).is_err());

        // A phrases.fst with a longer key behind a matching digest.
        let key = words(MAX_PHRASE_WORDS + 1).join(" ");
        let mut b = MapBuilder::memory();
        b.insert(key, 1).unwrap();
        replace_digested(&t.0, PHRASES, &b.into_inner().unwrap());
        assert!(matches!(
            Lexicon::open(&t.0),
            Err(OtaError::PackCorrupt { .. })
        ));
    }

    #[test]
    fn langid_of_a_later_major_version_is_left_out() {
        let src = TempDir::new("langid-major-src");
        let model = crate::ota::langid::tests::tiny_model();
        fs::write(src.0.join("langid.bin"), model.to_bytes()).unwrap();
        let (entries, phrases) = sample();
        let mut m = manifest();
        m.extra_files = vec![(LANGID.to_string(), src.0.join("langid.bin"))];
        m.langid_scale = Some(model.scale());
        let t = TempDir::new("langid-major");
        write_pack(&entries, &phrases, &suffixes(), &m, &t.0).unwrap();
        let mut bytes = model.to_bytes();
        bytes[4] = 2;
        fs::write(t.0.join(LANGID), &bytes).unwrap();
        let path = t.0.join(MANIFEST);
        let mut json: serde_json::Value =
            serde_json::from_slice(&fs::read(&path).unwrap()).unwrap();
        json["files"][LANGID]["sha256"] = serde_json::json!(sha_hex(&bytes));
        fs::write(&path, json.to_string()).unwrap();
        let lex = Lexicon::open(&t.0).unwrap();
        assert!(lex.langid().is_none());
        // A later major version may drop or redefine the manifest scale.
        for scale in [serde_json::Value::Null, serde_json::json!(100.0)] {
            if scale.is_null() {
                json.as_object_mut().unwrap().remove("langid");
            } else {
                json["langid"]["scale"] = scale.clone();
            }
            fs::write(&path, json.to_string()).unwrap();
            let lex = Lexicon::open(&t.0).unwrap();
            assert!(lex.langid().is_none(), "{scale}");
        }
        // Major 0 is not this reader's format either: left out alike.
        bytes[4] = 0;
        fs::write(t.0.join(LANGID), &bytes).unwrap();
        json["files"][LANGID]["sha256"] = serde_json::json!(sha_hex(&bytes));
        fs::write(&path, json.to_string()).unwrap();
        assert!(Lexicon::open(&t.0).unwrap().langid().is_none());
        // The digest is still checked: a changed byte refuses the pack.
        bytes[20] ^= 1;
        fs::write(t.0.join(LANGID), &bytes).unwrap();
        assert!(Lexicon::open(&t.0).is_err());
    }

    #[test]
    fn records_without_a_latin_reading_are_refused() {
        let (_, phrases) = sample();
        let m = manifest();
        let t = TempDir::new("no-latin");
        for (latin, modern) in [
            (vec![], vec![]),
            (vec!["".to_string(), "".to_string()], vec![]),
            (vec!["kalem".to_string(), "".to_string()], vec![]),
            (vec!["kalem".to_string()], vec!["".to_string()]),
        ] {
            let mut r = rec("x", "y");
            r.latin = latin;
            r.modern = modern;
            let bad = vec![("ا".to_string(), r.clone())];
            assert!(write_pack(&bad, &phrases, &suffixes(), &m, &t.0).is_err());

            let built = build("no-latin-read");
            let mut all = parse_records(&fs::read(built.0.join(RECORDS)).unwrap()).unwrap();
            all[0] = r;
            replace_digested(&built.0, RECORDS, &encode_records(&all, 0, &[]).unwrap());
            assert!(matches!(
                Lexicon::open(&built.0),
                Err(OtaError::PackCorrupt { .. })
            ));
        }
    }

    #[test]
    fn manifest_with_too_many_files_is_refused() {
        let t = build("many-files");
        let path = t.0.join(MANIFEST);
        let mut m: serde_json::Value = serde_json::from_slice(&fs::read(&path).unwrap()).unwrap();
        for i in 0..MAX_PACK_FILES {
            let name = format!("LICENSES/{i}.txt");
            fs::create_dir_all(t.0.join("LICENSES")).unwrap();
            fs::write(t.0.join(&name), b"x").unwrap();
            m["files"][name] = serde_json::json!({"size": 1, "sha256": sha_hex(b"x")});
        }
        fs::write(&path, serde_json::to_vec(&m).unwrap()).unwrap();
        assert!(matches!(
            Lexicon::open(&t.0),
            Err(OtaError::PackCorrupt { .. })
        ));
    }

    /// Two packs with the same data version but records in another order
    /// have different ids, so a record id read with one never names a
    /// record of the other; the same pack opened twice keeps its id, and
    /// a lexicon without a pack has none.
    #[test]
    fn id_names_the_pack_content_not_its_version() {
        let (entries, phrases) = sample();
        let a = TempDir::new("id-a");
        write_pack(&entries, &phrases, &suffixes(), &manifest(), &a.0).unwrap();
        let mut swapped = entries.clone();
        swapped.swap(0, 2);
        let b = TempDir::new("id-b");
        write_pack(&swapped, &phrases, &suffixes(), &manifest(), &b.0).unwrap();
        let (la, lb) = (Lexicon::open(&a.0).unwrap(), Lexicon::open(&b.0).unwrap());
        assert_eq!(la.version(), lb.version());
        assert_ne!(la.records("قلم"), lb.records("قلم"));
        assert_ne!(la.id(), lb.id());
        assert!(la.id().starts_with("test-1+"), "{}", la.id());
        assert_eq!(Lexicon::open(&a.0).unwrap().id(), la.id());
        assert_eq!(Lexicon::builtin().id(), "");
        assert_eq!(Lexicon::empty().id(), "");
    }

    #[test]
    fn round_trip_records_and_phrases() {
        let t = build("roundtrip");
        let lex = Lexicon::open(&t.0).unwrap();
        let (entries, phrases) = sample();

        let kalem = lex.records("قلم");
        assert_eq!(kalem, &[entries[0].1.clone(), entries[2].1.clone()]);
        // Lookup goes through key_form: Arabic kaf/yeh spellings match.
        assert_eq!(lex.records("کتاب"), &[entries[1].1.clone()]);
        assert_eq!(lex.records("كتاب"), &[entries[1].1.clone()]);
        assert!(lex.records("یوق").is_empty());

        let (words, recs) = lex.phrase(&["بر", "تقریبا", "کتاب"]).unwrap();
        assert_eq!(words, 2);
        assert_eq!(recs, &[phrases[0].1.clone()]);
        assert!(lex.phrase(&["بر"]).is_none());
        assert!(lex.phrase(&["کتاب", "بر"]).is_none());

        assert_eq!(lex.suffixes(), suffixes().as_slice());
        assert_eq!(lex.source_name(0), "Redhouse 1890");
        assert_eq!(lex.source_name(1), "Vikisözlük");
        assert_eq!(lex.source_name(9), "");
        assert_eq!(lex.version(), "test-1");
        assert!(lex.langid().is_none());
        assert!(lex.memory_bytes() > 0 && lex.memory_bytes() <= MAX_OPEN_BYTES);
    }

    #[test]
    fn langid_and_licence_files_are_digested_and_exposed() {
        let src = TempDir::new("extra-src");
        let model = crate::ota::langid::tests::tiny_model();
        fs::write(src.0.join("langid.bin"), model.to_bytes()).unwrap();
        fs::write(src.0.join("wiki.txt"), b"CC-BY-SA attribution").unwrap();
        let mut m = manifest();
        m.extra_files = vec![
            (LANGID.to_string(), src.0.join("langid.bin")),
            ("LICENSES/wiki.txt".to_string(), src.0.join("wiki.txt")),
        ];
        m.langid_scale = Some(model.scale());
        let t = TempDir::new("extra");
        let (entries, phrases) = sample();
        write_pack(&entries, &phrases, &suffixes(), &m, &t.0).unwrap();
        let lex = Lexicon::open(&t.0).unwrap();
        assert_eq!(lex.langid(), Some(&model));
        assert_eq!(LangId::open(&t.0.join(LANGID)).unwrap(), model);

        fs::write(t.0.join("LICENSES/wiki.txt"), b"changed").unwrap();
        assert!(matches!(
            Lexicon::open(&t.0),
            Err(OtaError::PackCorrupt { .. })
        ));
    }

    #[test]
    fn langid_needs_its_scale_and_a_valid_body() {
        let src = TempDir::new("langid-src");
        let model = crate::ota::langid::tests::tiny_model();
        fs::write(src.0.join("langid.bin"), model.to_bytes()).unwrap();
        fs::write(src.0.join("bad.bin"), b"OTAI-model").unwrap();
        let (entries, phrases) = sample();
        let mut m = manifest();
        m.extra_files = vec![(LANGID.to_string(), src.0.join("langid.bin"))];
        let t = TempDir::new("langid-noscale");
        assert!(write_pack(&entries, &phrases, &suffixes(), &m, &t.0).is_err());
        m.extra_files = vec![(LANGID.to_string(), src.0.join("bad.bin"))];
        m.langid_scale = Some(model.scale());
        assert!(write_pack(&entries, &phrases, &suffixes(), &m, &t.0).is_err());
        m.extra_files.clear();
        assert!(write_pack(&entries, &phrases, &suffixes(), &m, &t.0).is_err());

        // A digest-matching langid.bin with a broken body fails the pack.
        m.extra_files = vec![(LANGID.to_string(), src.0.join("langid.bin"))];
        write_pack(&entries, &phrases, &suffixes(), &m, &t.0).unwrap();
        let mut bytes = model.to_bytes();
        bytes[0] = b'X';
        fs::write(t.0.join(LANGID), &bytes).unwrap();
        let path = t.0.join(MANIFEST);
        let mut json: serde_json::Value =
            serde_json::from_slice(&fs::read(&path).unwrap()).unwrap();
        json["files"][LANGID]["sha256"] = serde_json::json!(sha_hex(&bytes));
        fs::write(&path, json.to_string()).unwrap();
        assert!(matches!(
            Lexicon::open(&t.0),
            Err(OtaError::PackCorrupt { .. })
        ));
    }

    #[test]
    fn extra_file_names_must_stay_inside_the_pack() {
        let src = TempDir::new("escape-src");
        fs::write(src.0.join("x"), b"x").unwrap();
        for name in [
            "../x",
            "/x",
            "a/../../x",
            "LICENSES\\x",
            "",
            MANIFEST,
            RECORDS,
        ] {
            let mut m = manifest();
            m.extra_files = vec![(name.to_string(), src.0.join("x"))];
            let t = TempDir::new("escape");
            let (entries, phrases) = sample();
            assert!(
                write_pack(&entries, &phrases, &suffixes(), &m, &t.0).is_err(),
                "{name:?} accepted"
            );
        }
    }

    #[test]
    fn same_input_same_bytes() {
        let a = build("same-a");
        let b = build("same-b");
        for name in [MANIFEST, RECORDS, FORMS, PHRASES, SUFFIXES] {
            let x = fs::read(a.0.join(name)).unwrap();
            let y = fs::read(b.0.join(name)).unwrap();
            assert_eq!(sha_hex(&x), sha_hex(&y), "{name} differs");
        }
    }

    #[test]
    fn same_key_records_are_contiguous() {
        let t = build("contiguous");
        let records = parse_records(&fs::read(t.0.join(RECORDS)).unwrap()).unwrap();
        let forms = Map::new(fs::read(t.0.join(FORMS)).unwrap()).unwrap();
        let value = forms.get(pack_key("قلم")).unwrap();
        let (first, count) = ((value >> 8) as usize, (value & 0xFF) as usize);
        assert_eq!(count, 2);
        // Input order kept within the key: "kalem" was given before "kalam".
        assert_eq!(records[first].latin, vec!["kalem".to_string()]);
        assert_eq!(records[first + 1].latin, vec!["kalam".to_string()]);
        // Every key's range lies inside the file and ranges never overlap.
        let mut stream = forms.stream();
        let mut ranges = vec![];
        while let Some((_, v)) = stream.next() {
            ranges.push(((v >> 8) as usize, (v & 0xFF) as usize));
        }
        ranges.sort_unstable();
        let mut end = 0;
        for (first, count) in ranges {
            assert!(first >= end && first + count <= records.len());
            end = first + count;
        }
    }

    #[test]
    fn unknown_major_version_refused() {
        let t = build("major");
        let path = t.0.join(MANIFEST);
        let mut m: serde_json::Value = serde_json::from_slice(&fs::read(&path).unwrap()).unwrap();
        m["formatVersion"] = serde_json::json!("2.0");
        fs::write(&path, serde_json::to_vec(&m).unwrap()).unwrap();
        match Lexicon::open(&t.0) {
            Err(OtaError::PackVersion { found }) => assert_eq!(found, "2.0"),
            other => panic!("expected PackVersion, got {:?}", other.err()),
        }

        // A records.bin of an unknown major is refused even under a 1.x manifest.
        let t = build("major-records");
        let mut bytes = fs::read(t.0.join(RECORDS)).unwrap();
        bytes[4..6].copy_from_slice(&2u16.to_le_bytes());
        replace_digested(&t.0, RECORDS, &bytes);
        assert!(matches!(
            Lexicon::open(&t.0),
            Err(OtaError::PackVersion { .. })
        ));
    }

    #[test]
    fn minor_version_extra_fields_skipped() {
        let t = build("minor");
        let (entries, phrases) = sample();
        let all: Vec<LexRecord> = parse_records(&fs::read(t.0.join(RECORDS)).unwrap()).unwrap();
        assert_eq!(all.len(), entries.len() + phrases.len());
        // Rewrite records.bin as minor 7 with unknown trailing fields.
        let bytes = encode_records(&all, 7, &[0xAB, 0xCD, 0x01, 0x00, 0x7F]).unwrap();
        replace_digested(&t.0, RECORDS, &bytes);
        let path = t.0.join(MANIFEST);
        let mut m: serde_json::Value = serde_json::from_slice(&fs::read(&path).unwrap()).unwrap();
        m["formatVersion"] = serde_json::json!("1.7");
        m["futureField"] = serde_json::json!({"x": 1});
        fs::write(&path, serde_json::to_vec(&m).unwrap()).unwrap();

        let lex = Lexicon::open(&t.0).unwrap();
        assert_eq!(
            lex.records("قلم"),
            &[entries[0].1.clone(), entries[2].1.clone()]
        );
    }

    #[test]
    fn manifest_digest_mismatch_refused() {
        for name in [RECORDS, FORMS, PHRASES, SUFFIXES] {
            let t = build("digest");
            let mut bytes = fs::read(t.0.join(name)).unwrap();
            let last = bytes.len() - 1;
            bytes[last] ^= 0x01;
            fs::write(t.0.join(name), &bytes).unwrap();
            assert!(
                matches!(Lexicon::open(&t.0), Err(OtaError::PackCorrupt { .. })),
                "{name} change not caught"
            );
        }
        // A file the manifest lists but the pack lacks.
        let t = build("missing");
        fs::remove_file(t.0.join(PHRASES)).unwrap();
        assert!(Lexicon::open(&t.0).is_err());
        // No manifest at all.
        let t = build("no-manifest");
        fs::remove_file(t.0.join(MANIFEST)).unwrap();
        assert!(Lexicon::open(&t.0).is_err());
    }

    #[test]
    fn fuzz_records_never_panics() {
        let t = build("fuzz");
        let valid = fs::read(t.0.join(RECORDS)).unwrap();
        let mut rng = Rng(0x5EED_0A1B_2C3D_4E5F);

        // Random byte strings, with and without a valid header in front.
        for i in 0..10_000 {
            let len = rng.below(256);
            let mut bytes = rng.bytes(len);
            if i % 2 == 0 {
                let mut head = valid[..HEADER_LEN].to_vec();
                let n = rng.below(64) as u32;
                head[8..12].copy_from_slice(&n.to_le_bytes());
                head.append(&mut bytes);
                bytes = head;
            }
            let _ = parse_records(&bytes);
            let _ = parse_suffixes(&String::from_utf8_lossy(&bytes));
        }
        // Every truncation of a valid file fails cleanly.
        for len in 0..valid.len() {
            assert!(
                parse_records(&valid[..len]).is_err(),
                "truncated to {len} accepted"
            );
        }
        // Single-byte damage to a valid file: Ok or Err, never a panic.
        for _ in 0..2_000 {
            let mut bytes = valid.clone();
            let at = rng.below(bytes.len());
            bytes[at] = rng.next() as u8;
            let _ = parse_records(&bytes);
        }
        // Damaged files behind a matching digest reach the reader's parsers.
        for name in [RECORDS, FORMS, PHRASES, SUFFIXES] {
            let original = fs::read(t.0.join(name)).unwrap();
            let rounds = if name.ends_with(".fst") { 600 } else { 100 };
            for round in 0..rounds {
                let mut bytes = original.clone();
                if round % 3 == 0 {
                    bytes.truncate(rng.below(bytes.len()));
                } else {
                    for _ in 0..1 + rng.below(4) {
                        let at = rng.below(bytes.len());
                        bytes[at] = rng.next() as u8;
                    }
                }
                replace_digested(&t.0, name, &bytes);
                if let Ok(lex) = Lexicon::open(&t.0) {
                    let _ = lex.records("قلم");
                    let _ = lex.phrase(&["بر", "تقریبا"]);
                }
            }
            replace_digested(&t.0, name, &original);
        }
        // A manifest of random bytes.
        for _ in 0..200 {
            let len = rng.below(512);
            fs::write(t.0.join(MANIFEST), rng.bytes(len)).unwrap();
            assert!(Lexicon::open(&t.0).is_err());
        }
    }

    #[test]
    fn huge_record_count_is_refused_without_allocating() {
        let mut bytes = Vec::from(&RECORDS_MAGIC[..]);
        bytes.extend_from_slice(&FORMAT_MAJOR.to_le_bytes());
        bytes.extend_from_slice(&FORMAT_MINOR.to_le_bytes());
        bytes.extend_from_slice(&u32::MAX.to_le_bytes());
        assert!(matches!(
            parse_records(&bytes),
            Err(OtaError::PackCorrupt { .. })
        ));
    }

    #[test]
    fn suffixes_tsv_parses_slots_and_after() {
        let text = "arabic\tlatin\tharmony\tslot\tafter\r\n\
                    لر\tlar,ler\tA2\t1\t\n\
                    \n\
                    مز\tımız,imiz,umuz,ümüz\tI4\t2\t1\n\
                    دن\tdan,den,tan,ten\tA2\t3\t1,2\n\
                    ایله\tile\tNONE\t4\t1,2,3\n";
        let parsed = parse_suffixes(text).unwrap();
        assert_eq!(parsed.len(), 4);
        assert_eq!(parsed[0].latin, vec!["lar", "ler"]);
        assert_eq!(parsed[0].after, Vec::<u8>::new());
        assert_eq!(parsed[1].harmony, SuffixHarmony::I4);
        assert_eq!(parsed[1].slot, 2);
        assert_eq!(parsed[2].after, vec![1, 2]);
        assert_eq!(parsed[3].harmony, SuffixHarmony::None);
        assert_eq!(parsed[3].arabic, "ایله");

        for bad in [
            "",
            "arabic\tlatin\n",
            "arabic\tlatin\tharmony\tslot\tafter\nلر\tlar\tA2\t0\t\n",
            "arabic\tlatin\tharmony\tslot\tafter\nلر\tlar\tA2\t6\t\n",
            "arabic\tlatin\tharmony\tslot\tafter\nلر\tlar\tA3\t1\t\n",
            "arabic\tlatin\tharmony\tslot\tafter\nلر\tlar\tA2\t1\t9\n",
            "arabic\tlatin\tharmony\tslot\tafter\nلر\t\tA2\t1\t\n",
            "arabic\tlatin\tharmony\tslot\tafter\n\tlar\tA2\t1\t\n",
            "arabic\tlatin\tharmony\tslot\tafter\nلر\tlar\tA2\t1\n",
            "arabic\tlatin\tharmony\tslot\tafter\nلر\tlar,\tA2\t1\t\n",
        ] {
            assert!(
                matches!(parse_suffixes(bad), Err(OtaError::PackCorrupt { .. })),
                "{bad:?} accepted"
            );
        }
    }

    #[test]
    fn writer_refuses_what_the_format_cannot_hold() {
        let (entries, phrases) = sample();
        let m = manifest();
        let t = TempDir::new("limits");
        let mut too_modern = rec("a", "b");
        too_modern.modern = vec!["a".into(), "b".into(), "c".into(), "d".into()];
        assert!(write_pack(&[("ا".into(), too_modern)], &phrases, &suffixes(), &m, &t.0).is_err());

        let long = rec(&"a".repeat(70_000), "b");
        assert!(write_pack(&[("ا".into(), long)], &phrases, &suffixes(), &m, &t.0).is_err());

        let many: Vec<(String, LexRecord)> =
            (0..256).map(|_| ("ا".to_string(), rec("a", "b"))).collect();
        assert!(write_pack(&many, &phrases, &suffixes(), &m, &t.0).is_err());

        let one_word = vec![(vec!["بر".to_string()], rec("bir", "one"))];
        assert!(write_pack(&entries, &one_word, &suffixes(), &m, &t.0).is_err());

        let mut bad_source = rec("a", "b");
        bad_source.source_ids = vec![2];
        assert!(write_pack(&[("ا".into(), bad_source)], &phrases, &suffixes(), &m, &t.0).is_err());

        let bad_suffix = vec![Suffix {
            slot: 9,
            ..suffixes()[0].clone()
        }];
        assert!(write_pack(&entries, &phrases, &bad_suffix, &m, &t.0).is_err());
    }
}
