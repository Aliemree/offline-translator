package dev.davidv.translator.library.data

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File

/**
 * Keeps every OkumaHane database version immutable once it exists.
 *
 * Room re-exports `schemas/<version>.json` on each build, so an entity change without a version
 * bump silently rewrites the latest file and the installed databases of that version stop
 * opening ("Room cannot verify the data integrity"). This test pins the identity hash of each
 * version in code: changing an entity fails here until the change gets a new version, a
 * migration, a migration test and a new entry in [FROZEN].
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class SchemaFreezeTest {
  private companion object {
    /** Identity hash of every released or installed schema version; never edit an existing entry. */
    val FROZEN =
      mapOf(
        1 to "25e55cafeab88e7bac410aba6e96720f",
        2 to "7fa33318849050413d902a99025a6789",
        3 to "8986d10ac5047b4e8eae52d0c21bb121",
        4 to "0091a3827eb10c38374f0d10f74b900a",
      )

    const val SCHEMA_DIR = "schemas/dev.davidv.translator.library.data.OkumaHaneDatabase"

    const val HOW_TO_FIX =
      "An OkumaHane entity changed without a version bump. Raise @Database(version), add a " +
        "Migration and a MigrationTestHelper test for it, build once to export the new schema " +
        "json, and add the new identity hash to SchemaFreezeTest.FROZEN. Never edit an " +
        "existing FROZEN entry or exported json."
  }

  private fun schemaDir(): File =
    listOf(File(SCHEMA_DIR), File("app/$SCHEMA_DIR")).firstOrNull { it.isDirectory }
      ?: error("Schema directory $SCHEMA_DIR not found from ${File(".").absolutePath}")

  /** The version and identity hash Room writes into a database it creates from the entities. */
  private fun currentSchema(): Pair<Int, String> {
    val db = OkumaHaneDatabase.inMemory(ApplicationProvider.getApplicationContext())
    try {
      val sqlite = db.openHelper.writableDatabase
      val hash =
        sqlite.query("SELECT identity_hash FROM room_master_table WHERE id = 42").use {
          assertTrue("room_master_table has no identity row", it.moveToFirst())
          it.getString(0)
        }
      return sqlite.version to hash
    } finally {
      db.close()
    }
  }

  @Test
  fun entitiesMatchTheFrozenHashOfTheirVersion() {
    val (version, hash) = currentSchema()

    val frozen = FROZEN[version] ?: error("Version $version has no FROZEN entry. $HOW_TO_FIX")
    assertEquals("Version $version: $HOW_TO_FIX", frozen, hash)
  }

  @Test
  fun everyExportedSchemaKeepsItsFrozenHash() {
    val exported =
      schemaDir()
        .listFiles { f -> f.name.endsWith(".json") }
        .orEmpty()
        .associate { f ->
          val database = JSONObject(f.readText()).getJSONObject("database")
          assertEquals("${f.name} names another version", f.nameWithoutExtension.toInt(), database.getInt("version"))
          database.getInt("version") to database.getString("identityHash")
        }

    assertEquals("Exported schema versions", FROZEN.keys, exported.keys)
    FROZEN.forEach { (version, hash) -> assertEquals("$version.json: $HOW_TO_FIX", hash, exported[version]) }
  }

  @Test
  fun databaseVersionIsTheLatestFrozenVersion() {
    assertEquals(HOW_TO_FIX, FROZEN.keys.max(), currentSchema().first)
  }
}
