package dev.clawd.companion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ProjectPathReferenceTest {
    @Test fun acceptsRelativeProjectPathsAndNormalizesOnlyTheSeparatorsAndOuterWhitespace() {
        assertEquals("src/项目 示例/🐾.kt", projectRelativePath(" src\\项目 示例/🐾.kt "))
        assertEquals(".github/config.yml", projectRelativePath(".github/config.yml"))
        assertEquals("x".repeat(240), projectRelativePath("x".repeat(240)))
    }

    @Test fun rejectsAbsoluteAmbiguousAndNonPortableReferences() {
        for (input in listOf("", ".", "..", "../other", "doc/../other", "/opt/a", "\\\\pc\\share",
            "C:\\src\\file", "~user/src", "docs//a", "a/", "docs/ file", "docs. /file", "docs/CON.txt",
            "docs/LPT¹.log", "docs/CONOUT$", "a:stream", "src/*.md", "docs/\u202enotes", "path\nsecret",
            "x".repeat(241))) {
            assertNull(input, projectRelativePath(input))
        }
    }
}
