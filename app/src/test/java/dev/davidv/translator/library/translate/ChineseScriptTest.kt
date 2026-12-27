package dev.davidv.translator.library.translate

import android.app.Application
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ChineseScriptTest {
  @Test
  fun simplifiedCharactersReachTheTraditionalModelInTraditionalScript() {
    // The traditional Chinese model leaves simplified characters untranslated ("参阅维基百:中国哲学").
    assertEquals("參閱維基百科中的：中國哲學、老莊思想", TranslationInput.forEngine("参阅维基百科中的：中国哲学、老庄思想", "zh_hant"))
    assertEquals("維基文庫，自由的圖書館", TranslationInput.forEngine("维基文库，自由的图书馆", "zh-Hant"))
  }

  @Test
  fun traditionalTextIsUnchangedForTheTraditionalModel() {
    val text = "道德經的版本包括：老子 (帛書校勘版)，甲乙本合併補缺"
    assertEquals(text, TranslationInput.forEngine(text, "zh_hant"))
  }

  @Test
  fun traditionalCharactersReachTheSimplifiedModelInSimplifiedScript() {
    assertEquals("参阅维基百科中的：中国哲学", TranslationInput.forEngine("參閱維基百科中的：中國哲學", "zh"))
  }

  @Test
  fun japaneseKanjiAreNotConverted() {
    val text = "吾輩は猫である。名前はまだ無い。"
    assertEquals(text, TranslationInput.forEngine(text, "ja"))
  }

  @Test
  @Config(sdk = [28])
  fun olderSystemsWithoutTheConverterKeepTheText() {
    val text = "参阅维基百科"
    assertEquals(text, TranslationInput.forEngine(text, "zh_hant"))
  }
}
