package com.example.referee

import com.example.data.ai.referee.BoundedMedicalAuditorOrchestrator
import com.example.data.ai.stats.TypedStatisticalExtractionAndReconstructionEngine
import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Differential Android-vs-Server parity test suite against the shared golden fixtures
 * (`functions/test/golden_medical_audit_fixtures.json`) and canonical result contract
 * (`docs/CANONICAL_RESULT_CONTRACT.json`).
 *
 * Ensures the Android client preview engine and the trusted Cloud Functions engine agree
 * on study design routing, RoB framework selection, psychiatric proposition polarity/negation,
 * MCID assessability, clinical applicability, code reproducibility ceilings, and honest
 * statistical method-use semantics (`METHOD_RESULT_RECONSTRUCTED`, zero regex-based
 * `METHOD_EXECUTION_VERIFIED`, Abstract summary-only, `UNCLASSIFIED_BODY` unknown).
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE)
class DifferentialServerParityTest {

  private fun locateRepoFile(relativePath: String): File {
    val candidates = listOf(
      File(relativePath),
      File("..", relativePath),
      File("../..", relativePath)
    )
    return candidates.firstOrNull { it.exists() }
      ?: error("Unable to locate $relativePath from cwd=${File(".").absolutePath}")
  }

  @Test
  fun androidEngineMatchesCloudFunctionsGoldenFixtures() {
    val fixturesFile = locateRepoFile("functions/test/golden_medical_audit_fixtures.json")
    val root = JSONObject(fixturesFile.readText())
    val fixtures = root.getJSONArray("fixtures")
    assertTrue("Golden fixtures file must contain at least 7 fixtures", fixtures.length() >= 7)

    for (i in 0 until fixtures.length()) {
      val fixture = fixtures.getJSONObject(i)
      val id = fixture.getString("id")
      val manuscriptText = fixture.getString("manuscriptText")
      val replicationCodeText = fixture.optString("replicationCodeText", "")
      val expected = fixture.getJSONObject("expected")

      val dossier = BoundedMedicalAuditorOrchestrator.runFullBoundedAudit(
        manuscriptText = manuscriptText,
        replicationCodeText = replicationCodeText
      )

      if (expected.has("primaryStudyDesign")) {
        assertEquals(
          "$id: primaryStudyDesign parity mismatch",
          expected.getString("primaryStudyDesign"),
          dossier.routingResult.effectiveClassification.name
        )
      }
      if (expected.has("primaryFramework")) {
        assertEquals(
          "$id: primaryFramework parity mismatch",
          expected.getString("primaryFramework"),
          dossier.riskOfBiasProfile.primaryFramework
        )
      }
      if (expected.has("structuredInterviewUsed")) {
        assertEquals(
          "$id: structuredInterviewUsed parity mismatch",
          expected.getBoolean("structuredInterviewUsed"),
          dossier.psychiatryAudit.diagnosticAudit.structuredInterviewUsed
        )
      }
      if (expected.has("diagnosticBlindingReported")) {
        assertEquals(
          "$id: diagnosticBlindingReported parity mismatch",
          expected.getBoolean("diagnosticBlindingReported"),
          dossier.psychiatryAudit.diagnosticAudit.diagnosticBlindingReported
        )
      }
      if (expected.has("conflictingPropositionsCount")) {
        assertEquals(
          "$id: conflictingPropositionsCount parity mismatch",
          expected.getInt("conflictingPropositionsCount"),
          dossier.psychiatryAudit.conflictingPropositionsCount
        )
      }
      if (expected.has("minConflictingPropositionsCount")) {
        assertTrue(
          "$id: expected conflictingPropositionsCount >= ${expected.getInt("minConflictingPropositionsCount")}, got ${dossier.psychiatryAudit.conflictingPropositionsCount}",
          dossier.psychiatryAudit.conflictingPropositionsCount >= expected.getInt("minConflictingPropositionsCount")
        )
      }
      if (expected.has("expectedApplicability")) {
        assertEquals(
          "$id: clinical applicability parity mismatch",
          expected.getString("expectedApplicability"),
          dossier.clinicalApplicability.category.name
        )
      }
      if (expected.has("codeReproducibilityState")) {
        assertEquals(
          "$id: codeReproducibilityState parity mismatch",
          expected.getString("codeReproducibilityState"),
          dossier.codeReproducibilityState.name
        )
      }
      if (expected.has("mcidAssessable")) {
        val summary = dossier.seniorClinicianSummary
        if (expected.getBoolean("mcidAssessable")) {
          assertFalse(
            "$id: expected anchored MCID comparison, got unassessable marker",
            summary.contains("MCID_NOT_ASSESSABLE_FROM_SUPPLIED_MATERIAL")
          )
        } else {
          assertTrue(
            "$id: expected MCID_NOT_ASSESSABLE_FROM_SUPPLIED_MATERIAL",
            summary.contains("MCID_NOT_ASSESSABLE_FROM_SUPPLIED_MATERIAL")
          )
        }
      }
      if (expected.has("minNotAssessedMethodsCount")) {
        val cov = dossier.statisticalAudit.statisticalMethodCoverage
        assertTrue(
          "$id: expected unsupportedNotAssessedCount >= ${expected.getInt("minNotAssessedMethodsCount")}, got ${cov.unsupportedNotAssessedCount}",
          cov.unsupportedNotAssessedCount >= expected.getInt("minNotAssessedMethodsCount")
        )
      }

      // Universal scientific honesty invariant across every golden fixture:
      val cov = dossier.statisticalAudit.statisticalMethodCoverage
      assertEquals("$id: ontologyVersion must be stat-method-ontology-v3", "stat-method-ontology-v3", cov.ontologyVersion)
      assertEquals("$id: executionVerifiedMethodsCount must be 0 for regex/arithmetic screening", 0, cov.executionVerifiedMethodsCount)
      assertTrue(
        "$id: METHOD_EXECUTION_VERIFIED must never be emitted by regex reconstruction",
        cov.perMethodStatus.none { it.methodUseState == "METHOD_EXECUTION_VERIFIED" }
      )
      cov.perMethodStatus.forEach { item ->
        assertFalse("$id/${item.methodId}: executionReproduced must be false without sandbox/human audit", item.executionReproduced)
        assertFalse("$id/${item.methodId}: modelSpecificationVerified must be false without code/model audit", item.modelSpecificationVerified)
      }
    }
  }

  @Test
  fun androidStatisticalEngineMatchesServerSectionSemanticsAndCanonicalContract() {
    val contractFile = locateRepoFile("docs/CANONICAL_RESULT_CONTRACT.json")
    val contract = JSONObject(contractFile.readText())
    assertEquals("paper-critic-result-contract-v1", contract.getString("contractVersion"))

    val manuscriptText = """
      [PAGE 1]
      Title: Section-Aware Statistical Semantics Parity Check
      Abstract
      We used Cox proportional hazards regression and Kaplan-Meier survival curves in this trial.
      Methods
      Binary remission was modeled with multivariable logistic regression.
      Results
      Logistic regression yielded significant remission differences (OR = 2.10, 95% CI 1.20 to 3.68, p = 0.009). Marginal structural models (IPTW) showed balanced covariates.
    """.trimIndent()

    val report = TypedStatisticalExtractionAndReconstructionEngine.runMultiPassAudit(manuscriptText)
    val cov = report.statisticalMethodCoverage
    val byId = cov.perMethodStatus.associateBy { it.methodId }

    assertEquals("METHOD_MENTION_ONLY", byId["METH_COX_PH"]?.methodUseState)
    assertEquals("METHOD_RESULT_LINKED", byId["METH_GLM"]?.methodUseState)
    assertEquals("METHOD_UNKNOWN", byId["METH_MSM_IPTW"]?.methodUseState)

    val reconstructed = byId.values.firstOrNull { it.methodUseState == "METHOD_RESULT_RECONSTRUCTED" }
    assertNotNull("Reconstructable OR/CI expression must emit METHOD_RESULT_RECONSTRUCTED", reconstructed)
    assertTrue(reconstructed!!.numericReconstructionPassed)
    assertFalse(reconstructed.executionReproduced)
    assertFalse(reconstructed.modelSpecificationVerified)

    // Protocol / Methods-only manuscript without Results -> METHOD_PLANNED
    val protocolReport = TypedStatisticalExtractionAndReconstructionEngine.runMultiPassAudit(
      "[PAGE 1]\nTitle: Protocol\nMethods\nLongitudinal outcomes will be analyzed using MMRM (mixed-effects model for repeated measures)."
    )
    assertTrue(
      protocolReport.statisticalMethodCoverage.perMethodStatus.any {
        it.methodId == "METH_MMRM_LME" && it.methodUseState == "METHOD_PLANNED"
      }
    )

    // Unclassified body text (no section headers) must emit METHOD_UNKNOWN, never execution
    val unclassifiedReport = TypedStatisticalExtractionAndReconstructionEngine.runMultiPassAudit(
      "[PAGE 1]\nThis unstructured note mentions Cox proportional hazards regression and MMRM without section headers."
    )
    assertTrue(
      unclassifiedReport.statisticalMethodCoverage.perMethodStatus.any {
        it.methodId == "METH_COX_PH" && it.methodUseState == "METHOD_UNKNOWN"
      }
    )
    assertEquals(0, unclassifiedReport.statisticalMethodCoverage.executionVerifiedMethodsCount)
  }
}
