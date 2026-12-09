package app.nagisumi.kakehashi.tools

import org.junit.Assert.assertEquals
import org.junit.Test

class PathRulesTest {
    @Test fun `normalizes safe relative path`() { assertEquals("src/main/Test.kt", PathRules.validate("src//main/Test.kt")) }
    @Test fun `allows workspace root`() { assertEquals("", PathRules.validate("")) }
    @Test(expected = IllegalArgumentException::class) fun `blocks parent traversal`() { PathRules.validate("../secret") }
    @Test(expected = IllegalArgumentException::class) fun `blocks absolute path`() { PathRules.validate("/etc/passwd") }
    @Test(expected = IllegalArgumentException::class) fun `requires file path when root disallowed`() { PathRules.validate("", false) }
}
