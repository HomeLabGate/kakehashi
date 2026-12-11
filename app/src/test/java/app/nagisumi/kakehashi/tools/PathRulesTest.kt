package app.nagisumi.kakehashi.tools

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PathRulesTest {
    @Test fun `normalizes safe relative path`() { assertEquals("src/main/Test.kt", PathRules.validate("src//main/Test.kt")) }
    @Test fun `allows workspace root`() { assertEquals("", PathRules.validate("")) }
    @Test fun `strips trailing slash`() { assertEquals("src/main", PathRules.validate("src/main/")) }
    @Test(expected = IllegalArgumentException::class) fun `blocks parent traversal`() { PathRules.validate("../secret") }
    @Test(expected = IllegalArgumentException::class) fun `blocks nested parent traversal`() { PathRules.validate("src/../../secret") }
    @Test(expected = IllegalArgumentException::class) fun `blocks backslash traversal`() { PathRules.validate("src\\..\\secret") }
    @Test(expected = IllegalArgumentException::class) fun `blocks absolute path`() { PathRules.validate("/etc/passwd") }
    @Test(expected = IllegalArgumentException::class) fun `blocks backslash absolute path`() { PathRules.validate("\\etc\\passwd") }
    @Test(expected = IllegalArgumentException::class) fun `blocks drive segment`() { PathRules.validate("C:/secret") }
    @Test(expected = IllegalArgumentException::class) fun `blocks colon segment`() { PathRules.validate("src/a:b") }
    @Test(expected = IllegalArgumentException::class) fun `blocks control characters`() { PathRules.validate("src/a\u0000b") }
    @Test(expected = IllegalArgumentException::class) fun `blocks newline`() { PathRules.validate("src/a\nb") }
    @Test(expected = IllegalArgumentException::class) fun `requires file path when root disallowed`() { PathRules.validate("", false) }
    @Test(expected = IllegalArgumentException::class) fun `blocks overlong path`() { PathRules.validate("a".repeat(501)) }

    @Test fun `isWithin covers self and descendants`() {
        assertTrue(PathRules.isWithin("src", "src"))
        assertTrue(PathRules.isWithin("src/main/Test.kt", "src"))
        assertTrue(PathRules.isWithin("src", ""))
        assertFalse(PathRules.isWithin("src2/Test.kt", "src"))
        assertFalse(PathRules.isWithin("other", "src"))
    }
}
