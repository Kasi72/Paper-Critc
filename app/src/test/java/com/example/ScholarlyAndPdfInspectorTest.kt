package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.data.remote.ScholarlyDocumentFetcher
import com.example.data.remote.ScholarlyIdentifier
import com.example.util.PdfPageRenderer
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ScholarlyAndPdfInspectorTest {

  @Test
  fun `parseIdentifier normalizes DOIs, DOI URLs, modern and legacy arXiv IDs, and rejects garbage`() {
    assertEquals(
      ScholarlyIdentifier.Doi("10.1038/s41586-021-03819-2"),
      ScholarlyDocumentFetcher.parseIdentifier("https://doi.org/10.1038/s41586-021-03819-2.")
    )
    assertEquals(
      ScholarlyIdentifier.Doi("10.1001/jama.2025.0012"),
      ScholarlyDocumentFetcher.parseIdentifier("doi:10.1001/jama.2025.0012;")
    )
    assertEquals(
      ScholarlyIdentifier.Arxiv("1706.03762"),
      ScholarlyDocumentFetcher.parseIdentifier("arXiv:1706.03762")
    )
    assertEquals(
      ScholarlyIdentifier.Arxiv("2301.12345v2"),
      ScholarlyDocumentFetcher.parseIdentifier("https://arxiv.org/pdf/2301.12345v2.pdf?download=1")
    )
    assertEquals(
      ScholarlyIdentifier.Arxiv("cs/0601001v1"),
      ScholarlyDocumentFetcher.parseIdentifier("https://arxiv.org/abs/cs/0601001v1")
    )
    assertNull(ScholarlyDocumentFetcher.parseIdentifier("   "))
    assertNull(ScholarlyDocumentFetcher.parseIdentifier("not a scholarly identifier"))
  }

  @Test
  fun `parseCrossrefWorkJson extracts bibliographic fields, strips JATS markup, and keeps HTTPS PDF links`() {
    val json = """
      {
        "message": {
          "title": ["Multicenter Trial of Automated Peer Screening"],
          "author": [
            {"given": "Elena", "family": "Vance"},
            {"given": "Marcus", "family": "Chen"},
            {"given": "Priya", "family": "Nair"},
            {"given": "David", "family": "Kim"},
            {"given": "Sara", "family": "Lopez"}
          ],
          "container-title": ["Nature Medicine"],
          "published-print": {"date-parts": [[2025, 4, 12]]},
          "abstract": "<jats:p>Randomized study across <jats:italic>12 centers</jats:italic> showing reproducibility.</jats:p>",
          "link": [
            {"URL": "http://insecure.example.org/paper.pdf", "content-type": "application/pdf"},
            {"URL": "https://cdn.publisher.org/articles/trial.pdf", "content-type": "application/pdf"}
          ]
        }
      }
    """.trimIndent()

    val meta = ScholarlyDocumentFetcher.parseCrossrefWorkJson(json, "10.48550/arXiv.2401.00001")
    assertEquals("Multicenter Trial of Automated Peer Screening", meta.title)
    assertEquals("Elena Vance, Marcus Chen, Priya Nair et al.", meta.authors)
    assertEquals("2025", meta.year)
    assertTrue(meta.venueOrCitation.contains("Nature Medicine"))
    assertEquals("Randomized study across 12 centers showing reproducibility.", meta.abstractText)
    assertFalse(meta.pdfCandidateUrls.any { it.startsWith("http://") })
    assertTrue(meta.pdfCandidateUrls.contains("https://cdn.publisher.org/articles/trial.pdf"))
    assertTrue(meta.pdfCandidateUrls.contains("https://arxiv.org/pdf/2401.00001.pdf"))
  }

  @Test
  fun `parseArxivAtomXml extracts entry metadata and upgrades arXiv PDF link to HTTPS`() {
    val atomXml = """
      <?xml version="1.0" encoding="UTF-8"?>
      <feed xmlns="http://www.w3.org/2005/Atom" xmlns:arxiv="http://arxiv.org/schemas/atom">
        <entry>
          <title>Attention Is All You Need</title>
          <summary>The dominant sequence transduction models rely on complex recurrent networks.</summary>
          <published>2017-06-12T17:57:34Z</published>
          <author><name>Ashish Vaswani</name></author>
          <author><name>Noam Shazeer</name></author>
          <link title="pdf" href="http://arxiv.org/pdf/1706.03762v7" type="application/pdf"/>
          <arxiv:primary_category term="cs.CL"/>
        </entry>
      </feed>
    """.trimIndent()

    val meta = ScholarlyDocumentFetcher.parseArxivAtomXml(atomXml, "arXiv:1706.03762")
    assertEquals("Attention Is All You Need", meta.title)
    assertEquals("Ashish Vaswani, Noam Shazeer", meta.authors)
    assertEquals("2017", meta.year)
    assertTrue(meta.venueOrCitation.contains("cs.CL"))
    assertTrue(meta.pdfCandidateUrls.all { it.startsWith("https://") })
    assertTrue(meta.pdfCandidateUrls.contains("https://arxiv.org/pdf/1706.03762v7"))
    assertTrue(meta.pdfCandidateUrls.contains("https://arxiv.org/pdf/1706.03762.pdf"))
  }

  @Test
  fun `isPdfHeader and resolveAndValidateRedirectUrl enforce PDF magic bytes and block SSRF redirects`() {
    assertTrue(ScholarlyDocumentFetcher.isPdfHeader("%PDF-1.7\n...".toByteArray()))
    assertFalse(ScholarlyDocumentFetcher.isPdfHeader("<!DOCTYPE html>".toByteArray()))

    val validHttpsRedirect = ScholarlyDocumentFetcher.resolveAndValidateRedirectUrl(
      currentUrl = "https://arxiv.org/pdf/1706.03762.pdf",
      locationHeader = "/pdf/1706.03762v7.pdf"
    )
    assertEquals("https://arxiv.org/pdf/1706.03762v7.pdf", validHttpsRedirect)

    val loopbackRedirect = runCatching {
      ScholarlyDocumentFetcher.resolveAndValidateRedirectUrl(
        currentUrl = "https://api.crossref.org/works/10.1000/1",
        locationHeader = "https://127.0.0.1/internal-secret"
      )
    }
    assertTrue("Loopback SSRF redirect must fail", loopbackRedirect.isFailure)

    val metadataRedirect = runCatching {
      ScholarlyDocumentFetcher.resolveAndValidateRedirectUrl(
        currentUrl = "https://api.crossref.org/works/10.1000/1",
        locationHeader = "http://169.254.169.254/latest/meta-data/"
      )
    }
    assertTrue("Cloud metadata / HTTP redirect must fail", metadataRedirect.isFailure)
  }

  @Test
  fun `PdfPageRenderer locates normalized quote bounding boxes in real PDFBox document`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    PDFBoxResourceLoader.init(context)

    PDDocument().use { doc ->
      val page = PDPage()
      doc.addPage(page)
      PDPageContentStream(doc, page).use { cs ->
        cs.beginText()
        cs.setFont(PDType1Font.HELVETICA, 11f)
        cs.newLineAtOffset(60f, 700f)
        cs.showText("Results Summary: Subgroup pooled estimate 9 (95% CI 3 to 15) across 12 hospitals.")
        cs.newLineAtOffset(0f, -20f)
        cs.showText("Conclusion: Further replication is warranted before adoption.")
        cs.endText()
      }

      val boxes = PdfPageRenderer.findQuoteHighlightsInDocument(
        doc = doc,
        pageNumber = 1,
        quote = "Subgroup pooled estimate 9 (95% CI 3 to 15)"
      )
      assertTrue("Expected normalized highlight boxes for matching PDF quote", boxes.isNotEmpty())
      val first = boxes.first()
      assertTrue(first.left in 0f..1f && first.right in 0f..1f && first.right > first.left)
      assertTrue(first.top in 0f..1f && first.bottom in 0f..1f && first.bottom > first.top)

      val noMatch = PdfPageRenderer.findQuoteHighlightsInDocument(
        doc = doc,
        pageNumber = 1,
        quote = "completely unrelated hallucinated sentence"
      )
      assertTrue(noMatch.isEmpty())

      assertEquals(1, PdfPageRenderer.parseExplicitBoundingBox(listOf(0.1f, 0.2f, 0.8f, 0.35f)).size)
      assertTrue(PdfPageRenderer.parseExplicitBoundingBox(listOf(0.8f, 0.2f, 0.4f, 0.35f)).isEmpty())
    }
  }
}
