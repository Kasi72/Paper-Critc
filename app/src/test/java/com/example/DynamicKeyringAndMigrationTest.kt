package com.example

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.ai.referee.AttestationKeyRegistry
import com.example.data.ai.referee.AttestationKeyRegistryLoader
import com.example.data.ai.referee.AttestationPublicKey
import com.example.data.ai.referee.TamperEvidentAuditLog
import com.example.data.local.PaperCriticSqlDatabase
import com.example.data.model.FindingRebuttalItem
import com.example.data.model.FindingResolutionStatus
import com.example.data.model.PaperReview
import com.example.data.repository.LocalReviewRepository
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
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
class DynamicKeyringAndMigrationTest {

  private var roomDb: PaperCriticSqlDatabase? = null

  @After
  fun tearDown() {
    roomDb?.close()
    roomDb = null
    AttestationKeyRegistryLoader.resetForTesting()
  }

  private fun generateEcKeyPair() =
    KeyPairGenerator.getInstance("EC").apply {
      initialize(ECGenParameterSpec("secp256r1"))
    }.generateKeyPair()

  private fun signEcdsaHex(payload: String, privateKey: PrivateKey): String {
    val sig = Signature.getInstance("SHA256withECDSA").apply {
      initSign(privateKey)
      update(payload.toByteArray(Charsets.UTF_8))
    }.sign()
    return sig.joinToString("") { "%02x".format(it) }
  }

  @Test
  fun `AttestationKeyRegistryLoader verifies authentic signed manifest v2 and rejects tampered manifest`() {
    val rootKp = generateEcKeyPair()
    val rotatedKp = generateEcKeyPair()
    val rootSpkiB64 = Base64.getEncoder().encodeToString(rootKp.public.encoded)
    val rotatedSpkiB64 = Base64.getEncoder().encodeToString(rotatedKp.public.encoded)

    val nowMs = 1_750_000_000_000L
    val root = JSONObject().apply {
      put("schemaVersion", 2)
      put("manifestVersion", 4)
      put("issuer", "paper-critic-backend")
      put("activeKeyId", "pc-root-k1")
      put("manifestSigningKeyId", "pc-root-k1")
      put("publishedAtMs", nowMs - 10_000L)
      put("revokedKeyIds", JSONArray().put("pc-old-revoked"))
      put(
        "keys",
        JSONArray()
          .put(
            JSONObject().apply {
              put("keyId", "pc-root-k1")
              put("issuer", "paper-critic-backend")
              put("algorithm", "SHA256withECDSA")
              put("status", "ACTIVE")
              put("revoked", false)
              put("notBeforeMs", 0L)
              put("notAfterMs", nowMs + 86_400_000L)
              put("spkiPublicKeyBase64", rootSpkiB64)
            }
          )
          .put(
            JSONObject().apply {
              put("keyId", "pc-rotated-k2")
              put("issuer", "paper-critic-backend")
              put("algorithm", "SHA256withECDSA")
              put("status", "ACTIVE")
              put("revoked", false)
              put("notBeforeMs", 0L)
              put("notAfterMs", nowMs + 86_400_000L)
              put("spkiPublicKeyBase64", rotatedSpkiB64)
            }
          )
      )
    }

    val canonical = AttestationKeyRegistryLoader.buildCanonicalManifestSigningPayload(root)
    val etag = TamperEvidentAuditLog.sha256Hex(canonical).take(32)
    root.put("etag", etag)
    root.put("manifestSignatureHex", signEcdsaHex(canonical, rootKp.private))
    val validManifestJson = root.toString()

    assertTrue(
      AttestationKeyRegistryLoader.verifyPublicKeyManifestSignature(
        rawManifestJson = validManifestJson,
        trustedSpkiBase64 = rootSpkiB64,
        nowMs = nowMs
      )
    )

    val baseRegistry = AttestationKeyRegistry.fromPublicKeys(
      listOf(
        AttestationPublicKey(
          keyId = "pc-old-revoked",
          issuer = "paper-critic-backend",
          spkiPublicKeyBase64 = rootSpkiB64
        )
      )
    )

    val updatedRegistry = AttestationKeyRegistryLoader.applyDynamicVerifiedManifest(
      rawManifestJson = validManifestJson,
      trustedSpkiKeys = setOf(rootSpkiB64),
      nowMs = nowMs,
      baseRegistry = baseRegistry
    )
    assertNotNull("Valid signed manifest v2 must update registry", updatedRegistry)
    assertTrue(updatedRegistry!!.isKeyRevoked("paper-critic-backend", "pc-old-revoked"))
    assertNotNull(updatedRegistry.findValidKey("paper-critic-backend", "pc-rotated-k2", nowMs))

    // Tamper check: alter manifestVersion without re-signing -> MUST reject
    val tamperedManifest = JSONObject(validManifestJson).apply { put("manifestVersion", 99) }.toString()
    assertFalse(
      AttestationKeyRegistryLoader.verifyPublicKeyManifestSignature(
        rawManifestJson = tamperedManifest,
        trustedSpkiBase64 = rootSpkiB64,
        nowMs = nowMs
      )
    )
    assertNull(
      AttestationKeyRegistryLoader.applyDynamicVerifiedManifest(
        rawManifestJson = tamperedManifest,
        trustedSpkiKeys = setOf(rootSpkiB64),
        nowMs = nowMs,
        baseRegistry = baseRegistry
      )
    )
  }

  @Test
  fun `room v12 to v13 migration adds lineage, supplement, and sql_finding_rebuttals while preserving dirty edits`(): Unit = runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val dbName = "migration_v12_v13_${System.nanoTime()}.db"
    context.deleteDatabase(dbName)

    val v12Helper = object : SQLiteOpenHelper(context, dbName, null, 12) {
      override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
          """
          CREATE TABLE sql_review_cache (
            id TEXT NOT NULL,
            userId TEXT NOT NULL,
            ownerScope TEXT NOT NULL,
            title TEXT NOT NULL,
            authors TEXT NOT NULL,
            publicationYear TEXT NOT NULL,
            venueOrCitation TEXT NOT NULL,
            isEmpirical INTEGER NOT NULL,
            credibilityScore INTEGER NOT NULL,
            verdict TEXT NOT NULL,
            methodologyScore INTEGER NOT NULL,
            clarityScore INTEGER NOT NULL,
            significanceScore INTEGER NOT NULL,
            originalityScore INTEGER NOT NULL,
            mathRigorScore INTEGER NOT NULL,
            reproducibilityScore INTEGER NOT NULL,
            methodologyJustification TEXT NOT NULL,
            clarityJustification TEXT NOT NULL,
            significanceJustification TEXT NOT NULL,
            originalityJustification TEXT NOT NULL,
            mathRigorJustification TEXT NOT NULL,
            reproducibilityJustification TEXT NOT NULL,
            refereeConfidence INTEGER NOT NULL,
            extractionConfidence INTEGER NOT NULL,
            reviewMode TEXT NOT NULL,
            coverageDisclosure TEXT NOT NULL,
            validationStatus TEXT NOT NULL,
            structuredFindingsJson TEXT NOT NULL,
            schemaVersion INTEGER NOT NULL,
            findingsChunkCount INTEGER NOT NULL,
            findingsChecksum TEXT NOT NULL,
            narrativeChunkCount INTEGER NOT NULL,
            narrativeChecksum TEXT NOT NULL,
            ledgerLoadState TEXT NOT NULL,
            abstractSummary TEXT NOT NULL,
            researchQuestion TEXT NOT NULL,
            keyMethodology TEXT NOT NULL,
            coreContributions TEXT NOT NULL,
            redTeamCritique TEXT NOT NULL,
            blueTeamVerification TEXT NOT NULL,
            mathAuditReport TEXT NOT NULL,
            codeAuditReport TEXT NOT NULL,
            editorNote TEXT NOT NULL,
            copyeditSuggestions TEXT NOT NULL,
            reviewerQuestions TEXT NOT NULL,
            formattedDossier TEXT NOT NULL,
            bookmarked INTEGER NOT NULL,
            personalNotes TEXT NOT NULL,
            bookmarkDirty INTEGER NOT NULL,
            personalNotesDirty INTEGER NOT NULL,
            bookmarkRevision INTEGER NOT NULL,
            personalNotesRevision INTEGER NOT NULL,
            localAnnotationUpdatedAtMs INTEGER NOT NULL,
            searchGroundingReport TEXT NOT NULL,
            refereeDecision TEXT NOT NULL,
            analysisManifestJson TEXT NOT NULL,
            abstentionSummaryJson TEXT NOT NULL,
            readinessSummaryJson TEXT NOT NULL,
            auditLogJson TEXT NOT NULL,
            auditCommitment TEXT NOT NULL,
            refereeCoverageJson TEXT NOT NULL,
            serverAttestationJson TEXT NOT NULL,
            createdAtSeconds INTEGER NOT NULL,
            createdAtNanos INTEGER NOT NULL,
            updatedAtEpochMs INTEGER NOT NULL,
            PRIMARY KEY(ownerScope, id)
          )
          """.trimIndent()
        )
        db.execSQL(
          """
          CREATE TABLE sql_chat_messages (
            messageId INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
            reviewId TEXT NOT NULL,
            ownerScope TEXT NOT NULL,
            role TEXT NOT NULL,
            personaId TEXT NOT NULL,
            modelTierId TEXT NOT NULL,
            content TEXT NOT NULL,
            searchGroundedQueries TEXT NOT NULL,
            searchGroundedSources TEXT NOT NULL,
            timestampEpochMs INTEGER NOT NULL
          )
          """.trimIndent()
        )
        db.execSQL(
          """
          CREATE TABLE sql_api_providers (
            ownerScope TEXT NOT NULL,
            id TEXT NOT NULL,
            serviceName TEXT NOT NULL,
            protocolTypeName TEXT NOT NULL,
            baseUrl TEXT NOT NULL,
            modelId TEXT NOT NULL,
            apiKey TEXT NOT NULL,
            isFreeTierPreset INTEGER NOT NULL,
            enabled INTEGER NOT NULL,
            notes TEXT NOT NULL,
            updatedAtEpochMs INTEGER NOT NULL,
            PRIMARY KEY(ownerScope, id)
          )
          """.trimIndent()
        )
        db.execSQL(
          """
          INSERT INTO sql_review_cache VALUES (
            'rev-v12-1', 'uid-alice', 'uid-alice', 'Legacy v12 Paper', 'Author A', '2025', 'JAMA',
            1, 80, 'PROVISIONAL_APPRAISAL', 8, 8, 8, 8, 8, 8,
            'm', 'c', 's', 'o', 'r', 'p',
            4, 5, 'POST_PUBLICATION_APPRAISAL', '4/4 pages', 'AUTOMATED_SCREENING_ONLY', '[]',
            5, 0, '', 0, '', 'COMPLETE',
            'abs', 'rq', 'km', 'cc', 'rt', 'bt', 'ma', 'ca', 'ed', 'cp', 'rq2', 'dossier',
            0, 'Keep me intact', 0, 0, 0, 0, 0, '',
            'PROVISIONAL_APPRAISAL', '', '', '', '', '', '', '',
            1700000, 0, 1700000000000
          )
          """.trimIndent()
        )
      }

      override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
    }
    v12Helper.writableDatabase.close()
    v12Helper.close()

    roomDb = Room.databaseBuilder(context, PaperCriticSqlDatabase::class.java, dbName)
      .addMigrations(PaperCriticSqlDatabase.MIGRATION_12_13)
      .allowMainThreadQueries()
      .build()

    val dao = roomDb!!.sqlDao()
    val migrated = dao.getReviewByIdForOwner("rev-v12-1", "uid-alice")
    assertNotNull(migrated)
    assertEquals("Legacy v12 Paper", migrated!!.title)
    assertEquals(1, migrated.revisionNumber)
    assertEquals("", migrated.rebuttalsJson)
    assertFalse(migrated.rebuttalsDirty)
    assertEquals(0L, migrated.rebuttalsRevision)
    assertEquals("", migrated.supplementSha256)

    val repo = LocalReviewRepository(dao)
    val review = migrated.toPaperReview()
    val rev1 = repo.upsertFindingRebuttal(
      review = review,
      item = FindingRebuttalItem(
        findingId = "F-1",
        resolutionStatus = FindingResolutionStatus.ADDRESSED_IN_REVISION,
        authorResponseText = "Fixed denominator table.",
        manuscriptChangeLocation = "Page 4 Table 1",
        updatedAtMs = 1_750_000_000_100L
      ),
      ownerScope = "uid-alice"
    )
    assertEquals(1L, rev1)

    // Edit again -> rev2; stale ack for rev1 must NOT clear rebuttalsDirty
    val rev2 = repo.upsertFindingRebuttal(
      review = review,
      item = FindingRebuttalItem(
        findingId = "F-1",
        resolutionStatus = FindingResolutionStatus.REBUTTAL_DRAFTED,
        authorResponseText = "Revised response text.",
        manuscriptChangeLocation = "Page 4 Table 1",
        updatedAtMs = 1_750_000_000_200L
      ),
      ownerScope = "uid-alice"
    )
    assertEquals(2L, rev2)
    assertFalse(repo.clearRebuttalsDirtyIfRevisionMatches("rev-v12-1", "uid-alice", acknowledgedRevision = 1L))
    assertTrue(dao.getReviewByIdForOwner("rev-v12-1", "uid-alice")!!.rebuttalsDirty)

    // Stale cloud refresh with blank rebuttalsJson must NOT overwrite dirty local rebuttals
    repo.cacheReviewOffline(
      review = PaperReview(
        id = "rev-v12-1",
        userId = "uid-alice",
        title = "Legacy v12 Paper Updated",
        rebuttalsJson = ""
      ),
      ownerScope = "uid-alice"
    )
    val preserved = dao.getReviewByIdForOwner("rev-v12-1", "uid-alice")!!
    assertTrue(preserved.rebuttalsJson.contains("Revised response text."))
    assertTrue(preserved.rebuttalsDirty)

    val persistedRebuttals = repo.getFindingRebuttalsOnce("rev-v12-1", "uid-alice")
    assertEquals(1, persistedRebuttals.size)
    assertEquals(FindingResolutionStatus.REBUTTAL_DRAFTED, persistedRebuttals.first().resolutionStatus)

    context.deleteDatabase(dbName)
  }
}
