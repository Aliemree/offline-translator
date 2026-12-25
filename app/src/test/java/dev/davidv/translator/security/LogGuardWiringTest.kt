package dev.davidv.translator.security

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The two release-log guards run in CI: `LogScanTest` through the unit test task, and the Rust
 * `log_policy` tests (filter string, panic record, log call scan) through the host cargo step.
 * A guard that no job executes lets a log policy regression ship with a green build.
 */
class LogGuardWiringTest {
  private val repoRoot: File = SourceTree.srcDir.absoluteFile.parentFile.parentFile

  private val workflow: String by lazy { File(repoRoot, ".github/workflows/build.yml").readText() }

  @Test
  fun ciRunsTheRustLogPolicyTests() {
    assertTrue(
      "build.yml must run the bindings log_policy tests in the host cargo step",
      workflow.contains("cargo test --manifest-path \"\$M\" --lib log_policy::"),
    )
  }

  @Test
  fun logPolicyModuleIsBuiltForHostTests() {
    val lib = File(repoRoot, "app/src/main/bindings/src/lib.rs").readText()
    val declaration = Regex("""(?m)^(.*\n)?mod log_policy;""").find(lib)
    assertTrue("bindings lib.rs must declare mod log_policy", declaration != null)
    val previousLine = declaration!!.groupValues[1].trim()
    assertTrue(
      "mod log_policy must not be cfg-gated, or host cargo test compiles none of its tests: $previousLine",
      !previousLine.startsWith("#[cfg("),
    )
  }

  @Test
  fun ciUnitTestTaskCoversLogScanTest() {
    assertTrue(
      "LogScanTest lives in the shared test source set",
      File(SourceTree.srcDir, "test/java/dev/davidv/translator/security/LogScanTest.kt").isFile,
    )
    assertTrue("build.yml must run testFullDebugUnitTest", workflow.contains("testFullDebugUnitTest"))
  }
}
