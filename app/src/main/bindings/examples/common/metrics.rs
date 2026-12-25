//! Text-recognition metrics shared by the evaluation examples. Each example
//! includes this file with `#[path]` and uses a subset of it.
#![allow(dead_code)]

/// Character error rate: character edit distance divided by the number of
/// ground-truth characters. An empty ground truth scores 0 against an empty
/// hypothesis and 1 against anything else.
pub fn cer(gt: &str, hyp: &str) -> f64 {
    let gt: Vec<char> = gt.chars().collect();
    let hyp: Vec<char> = hyp.chars().collect();
    rate(levenshtein(&gt, &hyp), gt.len(), hyp.is_empty())
}

/// Word error rate over whitespace-separated words, with the same
/// empty-ground-truth rule as `cer`.
pub fn wer(gt: &str, hyp: &str) -> f64 {
    let gt: Vec<&str> = gt.split_whitespace().collect();
    let hyp: Vec<&str> = hyp.split_whitespace().collect();
    rate(levenshtein(&gt, &hyp), gt.len(), hyp.is_empty())
}

/// Word error rate that does not count a word-break difference as an
/// error: a run of up to `MAX_JOIN` adjacent words on one side that,
/// written without spaces, equals one word on the other side is a match.
/// Ottoman print leaves the gap between words such as `بر` and `ایشدن`
/// to the typesetter, so ground truth typed with dictionary spacing would
/// otherwise turn a correct reading into word errors. The denominator is
/// the ground-truth word count, as in `wer`.
pub fn wer_joined(gt: &str, hyp: &str) -> f64 {
    let gt: Vec<&str> = gt.split_whitespace().collect();
    let hyp: Vec<&str> = hyp.split_whitespace().collect();
    rate(joined_distance(&gt, &hyp), gt.len(), hyp.is_empty())
}

const MAX_JOIN: usize = 3;

fn joined_distance(a: &[&str], b: &[&str]) -> usize {
    let mut d = vec![vec![usize::MAX; b.len() + 1]; a.len() + 1];
    for i in 0..=a.len() {
        for j in 0..=b.len() {
            if i == 0 || j == 0 {
                d[i][j] = i + j;
                continue;
            }
            let mut best = (d[i - 1][j - 1] + usize::from(a[i - 1] != b[j - 1]))
                .min(d[i - 1][j] + 1)
                .min(d[i][j - 1] + 1);
            for k in 2..=MAX_JOIN {
                if i >= k && a[i - k..i].concat() == b[j - 1] {
                    best = best.min(d[i - k][j - 1]);
                }
                if j >= k && b[j - k..j].concat() == a[i - 1] {
                    best = best.min(d[i - 1][j - k]);
                }
            }
            d[i][j] = best;
        }
    }
    d[a.len()][b.len()]
}

/// Share of correct words among the words the recognizer left unflagged;
/// each entry is `(unflagged, correct)`. NaN when no word is unflagged, so a
/// missing measurement is never reported as a perfect one.
pub fn calibration(words: &[(bool, bool)]) -> f64 {
    let unflagged = words.iter().filter(|(unflagged, _)| *unflagged).count();
    if unflagged == 0 {
        return f64::NAN;
    }
    let correct = words
        .iter()
        .filter(|(unflagged, correct)| *unflagged && *correct)
        .count();
    correct as f64 / unflagged as f64
}

/// Minimal character alignment between ground truth and hypothesis, in
/// reading order: `(Some, Some)` is a match or substitution, `(Some, None)`
/// a deletion, `(None, Some)` an insertion. Ties prefer substitution, then
/// deletion, so equal-length strings align position by position.
pub fn align_chars(gt: &str, hyp: &str) -> Vec<(Option<char>, Option<char>)> {
    let a: Vec<char> = gt.chars().collect();
    let b: Vec<char> = hyp.chars().collect();
    let table = distance_table(&a, &b);
    let (mut i, mut j) = (a.len(), b.len());
    let mut pairs = Vec::with_capacity(i.max(j));
    while i > 0 || j > 0 {
        let here = table[i][j];
        if i > 0 && j > 0 && here == table[i - 1][j - 1] + usize::from(a[i - 1] != b[j - 1]) {
            pairs.push((Some(a[i - 1]), Some(b[j - 1])));
            i -= 1;
            j -= 1;
        } else if i > 0 && here == table[i - 1][j] + 1 {
            pairs.push((Some(a[i - 1]), None));
            i -= 1;
        } else {
            pairs.push((None, Some(b[j - 1])));
            j -= 1;
        }
    }
    pairs.reverse();
    pairs
}

fn rate(distance: usize, gt_len: usize, hyp_empty: bool) -> f64 {
    if gt_len == 0 {
        return if hyp_empty { 0.0 } else { 1.0 };
    }
    distance as f64 / gt_len as f64
}

/// Unit-cost edit distance between two sequences.
pub fn levenshtein<T: PartialEq>(a: &[T], b: &[T]) -> usize {
    let mut prev: Vec<usize> = (0..=b.len()).collect();
    let mut cur = vec![0; b.len() + 1];
    for (i, x) in a.iter().enumerate() {
        cur[0] = i + 1;
        for (j, y) in b.iter().enumerate() {
            cur[j + 1] = (prev[j] + usize::from(x != y))
                .min(prev[j + 1] + 1)
                .min(cur[j] + 1);
        }
        std::mem::swap(&mut prev, &mut cur);
    }
    prev[b.len()]
}

fn distance_table<T: PartialEq>(a: &[T], b: &[T]) -> Vec<Vec<usize>> {
    let mut table = vec![vec![0; b.len() + 1]; a.len() + 1];
    for (i, row) in table.iter_mut().enumerate() {
        row[0] = i;
    }
    for j in 0..=b.len() {
        table[0][j] = j;
    }
    for i in 1..=a.len() {
        for j in 1..=b.len() {
            table[i][j] = (table[i - 1][j - 1] + usize::from(a[i - 1] != b[j - 1]))
                .min(table[i - 1][j] + 1)
                .min(table[i][j - 1] + 1);
        }
    }
    table
}

#[cfg(test)]
mod tests {
    use super::*;

    fn close(a: f64, b: f64) -> bool {
        (a - b).abs() < 1e-12
    }

    #[test]
    fn cer_wer_known_values() {
        // "ılık" and "ilik" differ in both dotless i's: two substitutions
        // over seven characters, one wrong word out of two.
        assert!(close(cer("ılık su", "ilik su"), 2.0 / 7.0));
        assert!(close(wer("ılık su", "ilik su"), 1.0 / 2.0));
        assert!(close(cer("abc", "abc"), 0.0));
        assert!(close(cer("abc", "ab"), 1.0 / 3.0));
        assert!(close(cer("ab", "abcd"), 1.0));
        assert!(close(wer("bir iki üç", "bir üç"), 1.0 / 3.0));
        // Arabic script: one dot-group substitution (ت read as ن) in 4 letters.
        assert!(close(cer("کتاب", "کناب"), 1.0 / 4.0));
        assert!(close(wer("کتاب خانه", "کناب خانه"), 1.0 / 2.0));
    }

    #[test]
    fn joined_wer_ignores_word_break_differences_only() {
        // Ground truth splits what the print joins, and the reverse.
        assert!(close(wer("بر ایشدن نه", "برایشدن نه"), 2.0 / 3.0));
        assert!(close(wer_joined("بر ایشدن نه", "برایشدن نه"), 0.0));
        assert!(close(wer_joined("نهایسه اولور", "نه ایسه اولور"), 0.0));
        assert!(close(wer_joined("بو بر ایش", "بوبرایش"), 0.0));
        // A join whose letters differ is still an error, and a real
        // substitution next to a join is counted once.
        assert!(close(wer_joined("بر ایشدن", "برایشذن"), 1.0));
        assert!(close(
            wer_joined("بر ایشدن کتاب", "برایشدن کناب"),
            1.0 / 3.0
        ));
        // A join longer than `MAX_JOIN` words is still counted as an error.
        assert!(wer_joined("a b c d", "abcd") > 0.0);
        assert!(close(wer_joined("a b c", "abc"), 0.0));
        // Without break differences it equals `wer`.
        assert!(close(
            wer_joined("کتاب خانه", "کناب خانه"),
            wer("کتاب خانه", "کناب خانه")
        ));
        assert!(close(wer_joined("", ""), 0.0));
        assert!(close(wer_joined(" ", "x"), 1.0));
    }

    #[test]
    fn empty_ground_truth_scores_by_hypothesis() {
        assert!(close(cer("", ""), 0.0));
        assert!(close(cer("", "x"), 1.0));
        assert!(close(wer("", ""), 0.0));
        assert!(close(wer(" ", "x"), 1.0));
    }

    #[test]
    fn calibration_counts_only_unflagged() {
        let words = [
            (true, true),
            (true, true),
            (true, false),
            (false, false),
            (false, false),
            (false, true),
        ];
        assert!(close(calibration(&words), 2.0 / 3.0));
        assert!(calibration(&[(false, true), (false, false)]).is_nan());
        assert!(close(calibration(&[(true, true)]), 1.0));
    }

    #[test]
    fn alignment_pairs_substitutions_in_order() {
        let pairs = align_chars("کتاب", "کناب");
        assert_eq!(
            pairs,
            vec![
                (Some('ک'), Some('ک')),
                (Some('ت'), Some('ن')),
                (Some('ا'), Some('ا')),
                (Some('ب'), Some('ب')),
            ]
        );
        let pairs = align_chars("ab", "b");
        assert_eq!(pairs, vec![(Some('a'), None), (Some('b'), Some('b'))]);
    }
}
