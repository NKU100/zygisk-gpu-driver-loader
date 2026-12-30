package io.github.nku100.webui.ui.screen.drivers

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ReleaseNotesTest {
    @Test
    fun summaryRemovesMarkdownAndKeepsReadableLabels() {
        assertEquals("A bold word and docs; image", releaseSummary("A **bold** word and [docs](https://example.com); ![image](https://example.com/i.png)"))
    }

    @Test
    fun summaryDropsExecutableAndUntrustedMarkupContent() {
        assertEquals("hidden visible", releaseSummary("<script>alert(1)</script><img src='https://x' alt='hidden'><b>visible</b>"))
    }

    @Test
    fun summaryHasBoundedLengthAndReportsTruncation() {
        val source = "word ".repeat(200)
        val result = releaseSummaryResult(source)
        assertTrue(result.text.length <= RELEASE_SUMMARY_MAX_CHARS)
        assertTrue(result.isTruncated)
        assertFalse(releaseSummaryResult("short").isTruncated)
    }

    @Test
    fun summaryAtTheLimitIsExactAndDoesNotSplitSurrogatePairs() {
        val exact = releaseSummaryResult("a".repeat(RELEASE_SUMMARY_MAX_CHARS))
        assertEquals(RELEASE_SUMMARY_MAX_CHARS, exact.text.length)
        assertFalse(exact.isTruncated)

        val splitPair = releaseSummaryResult("a".repeat(RELEASE_SUMMARY_MAX_CHARS - 1) + "😀tail")
        assertEquals(RELEASE_SUMMARY_MAX_CHARS - 1, splitPair.text.length)
        assertFalse(splitPair.text.last().isHighSurrogate())
        assertTrue(splitPair.isTruncated)
    }

    @Test
    fun summaryStopsAfterEnoughReadableTextInLargeInput() {
        val result = releaseSummaryResult("**entry**\n" + "word ".repeat(30_000))
        assertTrue(result.isTruncated)
        assertTrue(result.text.length <= RELEASE_SUMMARY_MAX_CHARS)
        assertFalse(releaseSummaryResult(" ".repeat(100_000)).isTruncated)
    }

    @Test
    fun summaryRemovesListMarkersWithoutDroppingText() {
        assertEquals("First second", releaseSummary("- First\n2. second"))
        assertEquals("😀", releaseSummary("&#x1F600;"))
        assertEquals("Intro guide", releaseSummary("  <strong>Intro</strong>\n  [guide][ref]\n\n[ref]: docs/readme.md"))
    }

    @Test
    fun emptyOrMarkupOnlySummaryIsEmpty() {
        assertEquals("", releaseSummary("  \n <script>hidden</script>  "))
        assertEquals("", releaseSummaryResult(" ").text)
    }

    @Test
    fun releaseLinksRequireAnHttpSchemeAndValidAuthority() {
        assertEquals("https://example.org/release", safeReleaseUrl("https://example.org/release"))
        assertEquals("https://example.org/a%27b", safeReleaseUrl("https://example.org/a'b"))
        assertEquals(null, safeReleaseUrl("javascript:alert(1)"))
        assertEquals(null, safeReleaseUrl("https://user@example.org/"))
        assertEquals(null, safeReleaseUrl("https://example.org:88999/"))
        assertEquals(null, safeReleaseUrl("https://example.org/a\nb"))
    }

    @Test
    fun releaseLinksKeepRelativePathsAndRejectEveryOtherScheme() {
        assertEquals(
            "https://github.com/owner/repo/blob/v1/docs/guide.md",
            resolveReleaseNotesLink("docs/guide.md", "owner/repo", "v1"),
        )
        assertEquals("https://example.org/a", resolveReleaseNotesLink("https://example.org/a", "owner/repo", "v1"))
        assertEquals(null, resolveReleaseNotesLink("javascript:alert(1)", "owner/repo", "v1"))
        assertEquals(null, resolveReleaseNotesLink("mailto:test@example.org", "owner/repo", "v1"))
        assertEquals(null, resolveReleaseNotesLink("#section", "owner/repo", "v1"))
        assertEquals("https://example.org/a", resolveReleaseNotesLink("//example.org/a", "owner/repo", "v1"))
        assertEquals(null, resolveReleaseNotesLink("//user@example.org/a", "owner/repo", "v1"))
    }

    @Test
    fun fileLinksStayUnderTheEncodedReleaseTag() {
        val expected = "https://github.com/owner/repo/blob/build%2F1.2/docs/guide.md"
        for (path in listOf("/docs/guide.md", "./docs/guide.md", "docs/api/../guide.md", "docs/api/%2e%2E/guide.md")) {
            assertEquals(expected, resolveReleaseNotesLink(path, "owner/repo", "build/1.2"), path)
        }
        assertEquals(
            "https://github.com/owner/repo/blob/v1/a%20b.md?from=../docs#part/../2",
            resolveReleaseNotesLink("docs/../a%20b.md?from=../docs#part/../2", "owner/repo", "v1"),
        )
        assertEquals(
            "https://github.com/owner/repo/blob/v1/releases/changes.md",
            resolveReleaseNotesLink("releases/changes.md", "owner/repo", "v1"),
        )
    }

    @Test
    fun parentSegmentsCannotRemoveTheTagOrEscapeTheRepository() {
        for (path in listOf(
            "../guide.md", "docs/../../guide.md", "/../guide.md", "../../guide.md", "../../../blob/main/guide.md",
            "%2E%2e/guide.md", ".%2e/guide.md", "%2E./guide.md", "../guide.md?raw=1#section",
        )) {
            assertEquals(null, resolveReleaseNotesLink(path, "owner/repo", "v1"), path)
        }
        assertEquals(null, resolveReleaseNotesLink("guide.md", "owner/repo", ".."))
        assertEquals(null, resolveReleaseNotesLink("guide.md", "owner/..", "v1"))
    }

    @Test
    fun explicitRepositoryLinksKeepTheirOwnDestination() {
        assertEquals(
            "https://github.com/faux123/turnip-faux123-driver/blob/main/README.md",
            resolveReleaseNotesLink("../../blob/main/README.md", "faux123/turnip-faux123-driver", "v1.0.0"),
        )
        for (path in listOf("tree/main/docs", "blob/v2/README.md#install", "issues/12", "releases/tag/v2")) {
            val expected = "https://github.com/owner/repo/$path"
            assertEquals(expected, resolveReleaseNotesLink("/$path", "owner/repo", "v1"))
            assertEquals(expected, resolveReleaseNotesLink("../../$path", "owner/repo", "v1"))
        }
        assertEquals(null, resolveReleaseNotesLink("../../blob/main/../guide.md", "owner/repo", "v1"))
        assertEquals(null, resolveReleaseNotesLink("/blob/main/%2E%2E/guide.md", "owner/repo", "v1"))
        assertEquals(null, resolveReleaseNotesLink("/issues/../../other", "owner/repo", "v1"))
    }

    @Test
    fun explicitFileLinksRequireBothARefAndAFile() {
        for (path in listOf("../../blob/main", "/raw/main/docs/..", "/blob//guide.md", "/blob/./guide.md")) {
            assertEquals(null, resolveReleaseNotesLink(path, "owner/repo", "v1"), path)
        }
        assertEquals(
            "https://github.com/owner/repo/blob/main/guide.md",
            resolveReleaseNotesLink("../../blob/main/docs/../guide.md", "owner/repo", "v1"),
        )
    }

    @Test
    fun referenceDefinitionsAreKeptForEachMarkdownFragment() {
        assertEquals("[Guide]: docs/guide.md \"Guide\"", markdownReferenceDefinitions("See [guide][Guide].\n\n[Guide]: docs/guide.md \"Guide\""))
    }

    @Test
    fun collapsibleSectionsPreserveOrderAndLabelsWithoutInterpretingRawHtml() {
        val document = parseNotes(
            """
            Intro
            <details><summary><strong>Fast</strong> build</summary>
            [Guide][ref] <script>hidden</script><img src='x' alt="chart">
            </details>
            <details><summary>Second</summary>## Other</details>
            End
            [ref]: docs/guide.md
            """.trimIndent(),
        )
        assertEquals(listOf(null, 0, 1, null), document.blocks.map { it.detailIndex })
        assertEquals(listOf("**Fast** build", "Second"), document.sections.map { it.summary })
        val first = document.sections.first().body
        assertTrue("chart" in first && "hidden" !in first && "docs/guide.md" in first)
    }

    @Test
    fun fencedHtmlIsLiteralEvenInsideARealCollapsibleSection() {
        val example = "<details><summary>Example</summary>\n<img src='demo'>\n</details>"
        val text = "```html\n$example\n```\n<details><summary>Real</summary>\n~~~xml\n$example\n~~~~\n</details>"
        val document = parseNotes(text)
        assertEquals(listOf("Real"), document.sections.map { it.summary })
        assertEquals("```html\n$example\n```", document.blocks.first().markdown)
        assertEquals("~~~xml\n$example\n~~~~", document.sections.single().body)
    }

    @Test
    fun previewShowsTheAlertNameWithoutItsMarkdownDelimiters() {
        assertEquals("WARNING Test on Adreno", releaseSummary("> [!WARNING]\n> Test on Adreno"))
        assertEquals("foo_bar.so #123", releaseSummary("foo_bar.so #123"))
    }

    @Test
    fun malformedAndNestedDetailsRemainReadable() {
        val malformed = parseNotes("start<details><summary>Heading</summary>body")
        assertTrue(malformed.blocks.any { "body" in it.markdown.orEmpty() })
        val nested = parseNotes("<details><summary>outer</summary><details><summary>inner</summary>text</details></details>")
        assertTrue("inner" in nested.sections.single().body && "text" in nested.sections.single().body)
    }

    @Test
    fun parserFailureFallbackKeepsLinkAndImageLabelsAndDropsExecutableMarkup() {
        assertEquals(
            "keep this photo",
            releaseNotesTextFallback("<script>gone</script>[keep](javascript:bad) <img src='remote' alt='this photo'>"),
        )
    }
}
