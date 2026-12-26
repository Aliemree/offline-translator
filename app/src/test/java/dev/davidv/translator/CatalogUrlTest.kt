package dev.davidv.translator

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Only a web address of a JSON index is saved as the catalog address; a mistyped one is not. */
class CatalogUrlTest {
  @Test
  fun acceptsHttpsJsonAddresses() {
    assertTrue(isValidCatalogUrl(Constants.DEFAULT_CATALOG_INDEX_URL))
    assertTrue(isValidCatalogUrl("https://example.org/packs/index_v7.json"))
    assertTrue(isValidCatalogUrl("http://192.168.1.10:8000/index_v7.json"))
  }

  @Test
  fun rejectsMistypedAddresses() {
    assertFalse(isValidCatalogUrl("https://offline-translator.davidv.dev/index_v7.jsonxyz"))
    assertFalse(isValidCatalogUrl("offline-translator.davidv.dev/index_v7.json"))
    assertFalse(isValidCatalogUrl("https:///index_v7.json"))
    assertFalse(isValidCatalogUrl("ftp://example.org/index.json"))
    assertFalse(isValidCatalogUrl(""))
    assertFalse(isValidCatalogUrl("https://exa mple.org/index.json"))
  }
}
