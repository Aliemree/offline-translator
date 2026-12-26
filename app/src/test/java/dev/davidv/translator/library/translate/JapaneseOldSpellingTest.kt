package dev.davidv.translator.library.translate

import org.junit.Assert.assertEquals
import org.junit.Test

class JapaneseOldSpellingTest {
  private fun modern(text: String) = JapaneseOldSpelling.modernized(text)

  @Test
  fun oldKanjiFormsBecomeTheirModernForms() {
    assertEquals("気が早いな。", modern("氣が早いな。"))
    assertEquals("学生時代の昔", modern("學生時代の昔"))
    assertEquals("帝国劇場で出会った晩", modern("帝國劇場で出會つた晩"))
    // A CJK compatibility ideograph is read as its unified form first (U+F9DC is 隆).
    assertEquals("隆盛の国", modern("隆盛の國"))
  }

  @Test
  fun hiraganaIterationMarksRepeatTheKanaBeforeThem() {
    assertEquals("捨てて行く", modern("捨てゝ行く"))
    assertEquals("ただ一人", modern("たゞ一人"))
    assertEquals("ああ", modern("あゝ"))
    assertEquals("あああ", modern("あゝゝ"))
    // A voiced mark after a kana that has no voiced form repeats it unchanged.
    assertEquals("ああ", modern("あゞ"))
  }

  @Test
  fun katakanaIterationMarksRepeatTheKanaBeforeThem() {
    assertEquals("ココロ", modern("コヽロ"))
    assertEquals("イスズ", modern("イスヾ"))
  }

  @Test
  fun twoKanaRepeatMarkRepeatsTheTwoCharactersBeforeIt() {
    assertEquals("いよいよ", modern("いよ〳〵"))
    assertEquals("しみじみ", modern("しみ〴〵"))
    assertEquals("それぞれ", modern("それ〴〵"))
    assertEquals("恐る恐る", modern("恐る〳〵"))
  }

  @Test
  fun kanjiRepeatMarkRepeatsTheKanjiBeforeIt() {
    assertEquals("人人", modern("人〻"))
  }

  @Test
  fun aMarkAtTheStartStays() {
    assertEquals("ゝあ", modern("ゝあ"))
    assertEquals("〳〵", modern("〳〵"))
  }

  @Test
  fun obsoleteKanaWiAndWeBecomeIAndE() {
    assertEquals("出勤していた", modern("出勤してゐた"))
    assertEquals("こえ", modern("こゑ"))
    assertEquals("イエ", modern("ヰヱ"))
  }

  @Test
  fun fullSizeTsuBeforeTeOrTaAfterAVerbStemIsTheSmallTsu() {
    assertEquals("行って", modern("行つて"))
    assertEquals("なった", modern("なつた"))
    assertEquals("よかった", modern("よかつた"))
    assertEquals("掛かって", modern("掛かつて"))
    assertEquals("かかった", modern("かゝつた"))
    assertEquals("御苦労だったな。", modern("御苦勞だつたな。"))
    assertEquals("好い芸になったわねえ", modern("好い藝になつたわねえ"))
    assertEquals("ちらかっている", modern("ちらかつてゐる"))
    assertEquals("そういって", modern("さういつて"))
    assertEquals("といった", modern("といつた"))
    assertEquals("やった", modern("やつた"))
    assertEquals("しまったけれど", modern("しまつたけれど"))
    assertEquals("行ったり来たり", modern("行つたり来たり"))
  }

  @Test
  fun fullSizeTsuStaysWhereModernWordsSpellIt() {
    assertEquals("かつての都", modern("かつての都"))
    assertEquals("彼はかつて", modern("彼はかつて"))
    assertEquals("勝つために", modern("勝つために"))
    assertEquals("気持ちをつたえる", modern("気持ちをつたえる"))
    assertEquals("つたない字", modern("つたない字"))
    assertEquals("つてを頼る", modern("つてを頼る"))
    assertEquals("未だかつてない", modern("未だかつてない"))
    assertEquals("噂がつたわる", modern("噂がつたわる"))
  }

  @Test
  fun fullSizeTsuOfCountersPronounsAndNounsStays() {
    assertEquals("まつたけを食べた", modern("まつたけを食べた"))
    assertEquals("いつたべるの？", modern("いつたべるの？"))
    assertEquals("一つたりとも許さない", modern("一つたりとも許さない"))
    assertEquals("あいつたちが来た", modern("あいつたちが来た"))
    assertEquals("みっつたべた", modern("みっつたべた"))
    assertEquals("ひとつたりない", modern("ひとつたりない"))
    assertEquals("やつたちは逃げた", modern("やつたちは逃げた"))
  }

  @Test
  fun oldVerbEndingsInFuBecomeU() {
    assertEquals("という事", modern("といふ事"))
    assertEquals("どういう訳", modern("どういふ譯"))
    assertEquals("言うのは", modern("云ふのは"))
    assertEquals("思うと", modern("思ふと"))
    assertEquals("言わば", modern("云はゞ"))
    assertEquals("してしまう", modern("してしまふ"))
  }

  @Test
  fun modernWordsWithFuStay() {
    assertEquals("さいふを落とした", modern("さいふを落とした"))
    assertEquals("いふくを着る", modern("いふくを着る"))
    assertEquals("ふつうの人", modern("ふつうの人"))
    // ふと ("suddenly") after a noun is not a verb ending.
    assertEquals("朝ふと目が覚めた", modern("朝ふと目が覚めた"))
  }

  @Test
  fun modernWordsWithYauStay() {
    assertEquals("あやうく落ちるところだった", modern("あやうく落ちるところだった"))
    assertEquals("パンやうどんを食べた", modern("パンやうどんを食べた"))
  }

  @Test
  fun oldLongVowelSpellingsBecomeModern() {
    assertEquals("来ようとは", modern("來やうとは"))
    assertEquals("そうです", modern("さうです"))
    assertEquals("夢のように", modern("夢のやうに"))
    assertEquals("ようやく", modern("やうやく"))
    assertEquals("でしょう", modern("でせう"))
    assertEquals("行きましょう", modern("行きませう"))
    assertEquals("だろう", modern("だらう"))
  }

  @Test
  fun nameFormsInModernTextStay() {
    // Modern text keeps some old forms in names; they change only beside other old spelling.
    assertEquals("と胡錦濤国家主席は述べました。", modern("と胡錦濤国家主席は述べました。"))
    assertEquals("九龍のウォーターフロントに向かいましょう。", modern("九龍のウォーターフロントに向かいましょう。"))
    assertEquals("渡辺竜之介は来た", modern("渡邊龍之介は來た"))
  }

  @Test
  fun modernSentencesAreUnchanged() {
    val sentences =
      listOf(
        "月曜日にスタンフォード大学医学部の科学者たちは、細胞を種類別に分類できる新しい診断ツールを発明したと発表しました。",
        "かつてこの地域には多くの人々が住んでいましたが、今ではほとんど誰も住んでいません。",
        "選手たちは試合に勝つために毎日練習を重ねている。",
        "彼女は気持ちをつたえるのが苦手だと言っていた。",
        "々や「」などの記号はそのまま残ります。人々は時々そう思う。",
        "香港の最高の景色を見るには、島から出て九龍のウォーターフロントに向かいましょう。",
        "その後、彼は財布を落としたことに気づき、急いで駅に戻った。",
        "向かう先は東京で、使う予定の電車は午後三時に出発する。",
        "ふつうの人は、そういうことをあまり気にしない。",
        "研究チームは、ウイルスがどのように広がるかを調べるために、二千人以上の患者のデータを分析した。",
        "Tokyo 2020 のオリンピックは、新型コロナウイルスの影響で一年延期された。",
        "あつい日が続いているので、水をたくさん飲んでください。",
        "秋になると、まつたけを食べに山の宿へ行く人が多い。",
        "いつたべるの？と弟が何度も聞いてきた。",
        "一つたりとも見逃さないように、全部の書類を確認した。",
        "あいつたちが来たら、すぐに知らせてください。",
        "みっつたべたら、もうお腹がいっぱいになった。",
      )
    for (sentence in sentences) assertEquals(sentence, modern(sentence))
  }

  @Test
  fun aWholeOldSentenceReadsInModernSpelling() {
    assertEquals(
      "以前洋行する時分には平気で捨てて行って此の女が今更となってこれ程気に入って来ようとは全く意外である。",
      modern("以前洋行する時分には平氣で捨てゝ行つて此の女が今更となつてこれ程氣に入つて來やうとは全く意外である。"),
    )
  }
}
