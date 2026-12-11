package com.example.data.ai.referee

import com.example.data.ai.ExternalApiGatewayClient
import com.example.data.model.FindingStatus
import com.example.data.model.ReviewFinding
import com.google.firebase.FirebaseApp
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.Locale
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLSocketFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * Canonical Phase 7 autonomous referee decision states.
 * Verdict is computed strictly from the adjudicated evidence ledger and readiness/abstention gates.
 */
enum class RefereeDecision(val displayLabel: String) {
  VERIFIED_NO_MAJOR_CONCERNS("Verified — No Major Concerns"),
  VERIFIED_WITH_MINOR_CONCERNS("Verified — With Minor Concerns"),
  MATERIAL_CONCERNS("Material Concerns"),
  MAJOR_UNRESOLVED_CONCERNS("Major Unresolved Concerns"),
  INSUFFICIENT_EVIDENCE("Insufficient Evidence"),
  PROVISIONAL_APPRAISAL("Provisional Appraisal"),
  OUT_OF_SCOPE("Out of Scope");

  val isVerified: Boolean
    get() = this == VERIFIED_NO_MAJOR_CONCERNS || this == VERIFIED_WITH_MINOR_CONCERNS

  companion object {
    fun fromNameOrNull(raw: String?): RefereeDecision? =
      entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) }
  }
}

/**
 * Canonical Phase 8 triggers for centralized safe abstention.
 */
enum class AbstentionTrigger(val title: String) {
  MISSING_METHODS_OR_RESULTS("Methods or Results section missing"),
  PRIMARY_TABLES_UNAVAILABLE("Primary outcome tables/figures unavailable"),
  POOR_OCR_OR_EXTRACTION("Poor OCR or text extraction fidelity"),
  IRREPRODUCIBLE_SOURCE_ANCHORS("Primary findings lack reproducible source anchors"),
  PDF_OR_CONTENT_CHANGED_AFTER_CONSENT("Manuscript/PDF content changed after remote consent"),
  CRITICAL_POPULATION_OR_ENDPOINT_UNKNOWN("Critical population or primary endpoint unresolved"),
  MULTI_INTERPRETATION_STATISTICAL_RESULT("Statistical result admits multiple conflicting interpretations"),
  CAPPED_MANUSCRIPT_COVERAGE("Extraction or quantitative claim coverage capped"),
  UNCERTAIN_PROVIDER_OR_MODEL_FALLBACK("Model or provider fallback state is uncertain"),
  MISSING_DOMAIN_RUBRIC_OR_DESIGN_UNCERTAIN("Study design uncertain or domain rubric unavailable")
}

data class AbstentionReason(
  val trigger: AbstentionTrigger,
  val whatIsMissing: String,
  val whyItMatters: String,
  val blockedConclusion: String,
  val nextStepsForUser: List<String>
)

data class AbstentionResult(
  val shouldAbstainFromVerifiedVerdict: Boolean,
  val hardBlockAllVerdicts: Boolean,
  val triggeredReasons: List<AbstentionReason>,
  val primaryWhatIsMissing: String,
  val primaryWhyItMatters: String,
  val primaryBlockedConclusion: String,
  val combinedNextSteps: List<String>
) {
  fun toJson(): String {
    val obj = JSONObject()
    obj.put("shouldAbstainFromVerifiedVerdict", shouldAbstainFromVerifiedVerdict)
    obj.put("hardBlockAllVerdicts", hardBlockAllVerdictSafe(hardBlockAllVerdicts))
    obj.put("primaryWhatIsMissing", primaryWhatIsMissing)
    obj.put("primaryWhyItMatters", primaryWhyItMatters)
    obj.put("primaryBlockedConclusion", primaryBlockedConclusion)
    val stepsArr = JSONArray()
    combinedNextSteps.forEach { stepsArr.put(it) }
    obj.put("combinedNextSteps", stepsArr)
    val triggersArr = JSONArray()
    triggeredReasons.forEach { r ->
      val ro = JSONObject()
      ro.put("trigger", r.trigger.name)
      ro.put("whatIsMissing", r.whatIsMissing)
      ro.put("whyItMatters", r.whyItMatters)
      ro.put("blockedConclusion", r.blockedConclusion)
      val ns = JSONArray()
      r.nextStepsForUser.forEach { ns.put(it) }
      ro.put("nextStepsForUser", ns)
      triggersArr.put(ro)
    }
    obj.put("triggeredReasons", triggersArr)
    return obj.toString()
  }

  private fun hardBlockAllVerdictSafe(flag: Boolean): Boolean = flag

  companion object {
    fun fromJson(raw: String): AbstentionResult? {
      if (raw.isBlank()) return null
      return runCatching {
        val o = JSONObject(raw)
        val stepsArr = o.optJSONArray("combinedNextSteps")
        val triggersArr = o.optJSONArray("triggeredReasons")
        val parsedReasons = buildList {
          if (triggersArr != null) {
            for (i in 0 until triggersArr.length()) {
              val ro = triggersArr.optJSONObject(i) ?: continue
              val trigger = AbstentionTrigger.entries.firstOrNull {
                it.name.equals(ro.optString("trigger"), ignoreCase = true)
              } ?: continue
              val nsArr = ro.optJSONArray("nextStepsForUser")
              add(
                AbstentionReason(
                  trigger = trigger,
                  whatIsMissing = ro.optString("whatIsMissing", ""),
                  whyItMatters = ro.optString("whyItMatters", ""),
                  blockedConclusion = ro.optString("blockedConclusion", ""),
                  nextStepsForUser = buildList {
                    if (nsArr != null) {
                      for (j in 0 until nsArr.length()) {
                        nsArr.optString(j).takeIf { it.isNotBlank() }?.let { add(it) }
                      }
                    }
                  }
                )
              )
            }
          }
        }
        AbstentionResult(
          shouldAbstainFromVerifiedVerdict = o.optBoolean("shouldAbstainFromVerifiedVerdict", false),
          hardBlockAllVerdicts = o.optBoolean("hardBlockAllVerdicts", false),
          triggeredReasons = parsedReasons,
          primaryWhatIsMissing = o.optString("primaryWhatIsMissing", ""),
          primaryWhyItMatters = o.optString("primaryWhyItMatters", ""),
          primaryBlockedConclusion = o.optString("primaryBlockedConclusion", ""),
          combinedNextSteps = buildList {
            if (stepsArr != null) {
              for (i in 0 until stepsArr.length()) {
                stepsArr.optString(i).takeIf { it.isNotBlank() }?.let { add(it) }
              }
            }
          }
        )
      }.getOrNull()
    }
  }
}

/**
 * Pinned, rotatable public key entry for cryptographic [ServerAttestation] verification.
 * Uses X.509 SubjectPublicKeyInfo (SPKI) Base64 encoding for ECDSA P-256 (`SHA256withECDSA`),
 * natively supported across Android API 24+, JVM 11+, and Node.js `node:crypto`.
 */
data class AttestationPublicKey(
  val keyId: String,
  val issuer: String,
  val algorithm: String = "SHA256withECDSA",
  val spkiPublicKeyBase64: String,
  val notBeforeMs: Long = 0L,
  val notAfterMs: Long = Long.MAX_VALUE,
  val revoked: Boolean = false
) {
  fun isActiveAt(nowMs: Long): Boolean =
    !revoked &&
      keyId.isNotBlank() &&
      issuer.isNotBlank() &&
      spkiPublicKeyBase64.isNotBlank() &&
      nowMs in notBeforeMs..notAfterMs
}

/**
 * Distinct cryptographic verification states for [ServerAttestation].
 * Separates [EXPIRED_ATTESTATION] and [REVOKED_KEY] from [UNVERIFIED_OR_PROVISIONAL] so stale
 * server-signed reports cannot masquerade as current verified outputs and expose a revalidation path.
 */
enum class AttestationVerificationState(val displayLabel: String) {
  VERIFIED_ACTIVE("Server-Attested (Active)"),
  EXPIRED_ATTESTATION("Server Attestation Expired — Revalidation Required"),
  REVOKED_KEY("Attestation Signing Key Revoked"),
  UNVERIFIED_OR_PROVISIONAL("Client-Generated Appraisal — No Server Attestation")
}

data class AttestationVerificationResult(
  val state: AttestationVerificationState,
  val attestation: ServerAttestation?,
  val detail: String
) {
  val keyId: String
    get() = attestation?.keyId.orEmpty()

  val issuer: String
    get() = attestation?.issuer.orEmpty()

  val isCurrentlyVerified: Boolean
    get() = state == AttestationVerificationState.VERIFIED_ACTIVE

  val isExpiredAttestation: Boolean
    get() = state == AttestationVerificationState.EXPIRED_ATTESTATION
}

/**
 * Registry of pinned backend signing public keys with rotation & revocation support.
 * Fails closed by default when no production public key is pinned so that unattested/forged
 * client payloads can NEVER pass cryptographic verification.
 */
class AttestationKeyRegistry(
  private val keys: List<AttestationPublicKey>
) {
  fun allKeys(): List<AttestationPublicKey> = keys.toList()

  fun isEmpty(): Boolean = keys.isEmpty()

  fun findKeyIgnoringRevocation(issuer: String, keyId: String): AttestationPublicKey? =
    keys.firstOrNull {
      it.issuer == issuer.trim() && it.keyId == keyId.trim()
    }

  fun isKeyRevoked(issuer: String, keyId: String): Boolean =
    findKeyIgnoringRevocation(issuer, keyId)?.revoked == true

  fun findValidKey(issuer: String, keyId: String, nowMs: Long): AttestationPublicKey? =
    keys.firstOrNull {
      it.issuer == issuer.trim() &&
        it.keyId == keyId.trim() &&
        it.isActiveAt(nowMs)
    }

  /**
   * Produces a rotated/updated registry by adding/updating [rotatedKeys] and marking every key
   * listed in [revokedKeyIds] as revoked without dropping audit visibility of revoked pins.
   */
  fun applyRotationAndRevocation(
    rotatedKeys: List<AttestationPublicKey>,
    revokedKeyIds: Set<String> = emptySet()
  ): AttestationKeyRegistry {
    val merged = linkedMapOf<Pair<String, String>, AttestationPublicKey>()
    keys.forEach { k -> merged[k.issuer to k.keyId] = k }
    rotatedKeys.forEach { k -> merged[k.issuer to k.keyId] = k }
    val finalKeys = merged.values.map { k ->
      if (k.keyId in revokedKeyIds) k.copy(revoked = true) else k
    }
    return AttestationKeyRegistry(finalKeys)
  }

  companion object {
    /**
     * Production default registry. Initialized at startup by [AttestationKeyRegistryLoader] from
     * versioned app resources (`R.raw.attestation_keyring`) and optional build-time public pins.
     * Contains zero private key material and fails closed if empty.
     */
    @Volatile
    var DEFAULT: AttestationKeyRegistry = AttestationKeyRegistry(emptyList())
      private set

    fun fromPublicKeys(keys: List<AttestationPublicKey>): AttestationKeyRegistry =
      AttestationKeyRegistry(keys.toList())

    fun configureDefault(keys: List<AttestationPublicKey>) {
      DEFAULT = AttestationKeyRegistry(keys.toList())
    }

    fun applyDefaultRotationAndRevocation(
      rotatedKeys: List<AttestationPublicKey>,
      revokedKeyIds: Set<String> = emptySet()
    ) {
      DEFAULT = DEFAULT.applyRotationAndRevocation(rotatedKeys, revokedKeyIds)
    }
  }
}

/**
 * Production public-key registry loader.
 * Parses versioned JSON keyrings (`R.raw.attestation_keyring`), validates every X.509 SPKI ECDSA
 * P-256 public key structurally via JCA [java.security.KeyFactory], merges optional build-time
 * public-key pins/revocations, and configures [AttestationKeyRegistry.DEFAULT].
 */
object AttestationKeyRegistryLoader {
  @Volatile
  var productionInitialized: Boolean = false
    private set

  fun isValidEcSpkiPublicKey(spkiPublicKeyBase64: String): Boolean = runCatching {
    val cleanBase64 = spkiPublicKeyBase64
      .replace("-----BEGIN PUBLIC KEY-----", "")
      .replace("-----END PUBLIC KEY-----", "")
      .replace(Regex("""\s+"""), "")
    val keyBytes = ServerAttestation.decodeBase64(cleanBase64) ?: return false
    val keyFactory = java.security.KeyFactory.getInstance("EC")
    keyFactory.generatePublic(java.security.spec.X509EncodedKeySpec(keyBytes)) != null
  }.getOrDefault(false)

  fun parseKeyringJson(
    rawJson: String,
    extraRevokedKeyIds: Set<String> = emptySet()
  ): List<AttestationPublicKey> {
    if (rawJson.isBlank()) return emptyList()
    return runCatching {
      val root = JSONObject(rawJson)
      val defaultIssuer = root.optString("issuer", "paper-critic-backend").trim()
      val revokedSet = mutableSetOf<String>().apply { addAll(extraRevokedKeyIds) }
      val revokedArr = root.optJSONArray("revokedKeyIds")
      if (revokedArr != null) {
        for (i in 0 until revokedArr.length()) {
          revokedArr.optString(i).trim().takeIf { it.isNotBlank() }?.let { revokedSet.add(it) }
        }
      }
      val keysArr = root.optJSONArray("keys") ?: return emptyList()
      buildList {
        for (i in 0 until keysArr.length()) {
          val ko = keysArr.optJSONObject(i) ?: continue
          val keyId = ko.optString("keyId", "").trim()
          val issuer = ko.optString("issuer", defaultIssuer).trim()
          val alg = ko.optString("algorithm", "SHA256withECDSA").trim()
          val spki = ko.optString("spkiPublicKeyBase64", "").trim()
          if (keyId.isBlank() || issuer.isBlank() || alg != "SHA256withECDSA") continue
          if (!isValidEcSpkiPublicKey(spki)) continue
          val revoked = ko.optBoolean("revoked", false) || keyId in revokedSet
          add(
            AttestationPublicKey(
              keyId = keyId,
              issuer = issuer,
              algorithm = alg,
              spkiPublicKeyBase64 = spki,
              notBeforeMs = ko.optLong("notBeforeMs", 0L),
              notAfterMs = ko.optLong("notAfterMs", Long.MAX_VALUE),
              revoked = revoked
            )
          )
        }
      }
    }.getOrDefault(emptyList())
  }

  fun initializeProductionRegistry(
    context: android.content.Context,
    buildConfigPublicKeySpkiB64: String = "",
    buildConfigKeyId: String = "pc-attest-2026-p256-v1",
    buildConfigIssuer: String = "paper-critic-backend",
    buildConfigRevokedKeyIds: String = ""
  ): AttestationKeyRegistry {
    val extraRevoked = buildConfigRevokedKeyIds
      .split(",")
      .map { it.trim() }
      .filter { it.isNotBlank() && !it.equals("NONE", ignoreCase = true) }
      .toSet()

    val resourceJson = runCatching {
      context.resources.openRawResource(com.example.R.raw.attestation_keyring)
        .bufferedReader(Charsets.UTF_8)
        .use { it.readText() }
    }.getOrDefault("")

    val parsedFromResource = parseKeyringJson(resourceJson, extraRevoked)
    var registry = AttestationKeyRegistry.fromPublicKeys(parsedFromResource)

    val trimmedOverride = buildConfigPublicKeySpkiB64.trim().takeUnless { it.equals("NONE", ignoreCase = true) }.orEmpty()
    if (trimmedOverride.isNotBlank() && isValidEcSpkiPublicKey(trimmedOverride)) {
      val overrideKey = AttestationPublicKey(
        keyId = buildConfigKeyId.trim().ifBlank { "pc-attest-2026-p256-v1" },
        issuer = buildConfigIssuer.trim().ifBlank { "paper-critic-backend" },
        algorithm = "SHA256withECDSA",
        spkiPublicKeyBase64 = trimmedOverride,
        revoked = buildConfigKeyId.trim() in extraRevoked
      )
      registry = registry.applyRotationAndRevocation(listOf(overrideKey), extraRevoked)
    } else if (extraRevoked.isNotEmpty()) {
      registry = registry.applyRotationAndRevocation(emptyList(), extraRevoked)
    }

    val cachePrefs = runCatching {
      context.applicationContext.getSharedPreferences(KEYRING_CACHE_PREFS, android.content.Context.MODE_PRIVATE)
    }.getOrNull()
    val cachedManifest = cachePrefs?.getString(KEYRING_CACHE_JSON_KEY, "").orEmpty()
    if (cachedManifest.isNotBlank()) {
      val rootTrustedSpkis = collectTrustedSpkiKeys(
        registry = registry,
        buildConfigPublicKeySpkiB64 = trimmedOverride
      )
      val cachedApplied = applyDynamicVerifiedManifest(
        rawManifestJson = cachedManifest,
        trustedSpkiKeys = rootTrustedSpkis,
        nowMs = System.currentTimeMillis(),
        baseRegistry = registry
      )
      if (cachedApplied != null) {
        registry = cachedApplied
      }
    }

    AttestationKeyRegistry.configureDefault(registry.allKeys())
    productionInitialized = true
    return registry
  }

  fun ensureProductionInitialized(
    context: android.content.Context,
    buildConfigPublicKeySpkiB64: String = "",
    buildConfigKeyId: String = "pc-attest-2026-p256-v1",
    buildConfigIssuer: String = "paper-critic-backend",
    buildConfigRevokedKeyIds: String = ""
  ): AttestationKeyRegistry {
    if (productionInitialized && !AttestationKeyRegistry.DEFAULT.isEmpty()) {
      return AttestationKeyRegistry.DEFAULT
    }
    return initializeProductionRegistry(
      context = context,
      buildConfigPublicKeySpkiB64 = buildConfigPublicKeySpkiB64,
      buildConfigKeyId = buildConfigKeyId,
      buildConfigIssuer = buildConfigIssuer,
      buildConfigRevokedKeyIds = buildConfigRevokedKeyIds
    )
  }

  private const val KEYRING_CACHE_PREFS = "paper_critic_keyring_cache"
  private const val KEYRING_CACHE_JSON_KEY = "verified_manifest_json"
  private const val KEYRING_CACHE_ETAG_KEY = "verified_manifest_etag"
  private const val MAX_KEYRING_RESPONSE_BYTES = 256 * 1024

  data class KeyringRefreshOutcome(
    val success: Boolean,
    val manifestVersion: Int = 0,
    val activeKeyId: String = "",
    val etag: String = "",
    val revokedKeyIds: Set<String> = emptySet(),
    val keyCount: Int = 0,
    val fromCache: Boolean = false,
    val detail: String = ""
  )

  fun defaultKeyringEndpointUrl(): String? = runCatching {
    val projectId = FirebaseApp.getInstance().options.projectId?.trim().orEmpty()
    if (projectId.isBlank()) null
    else "https://us-central1-$projectId.cloudfunctions.net/getAttestationPublicKeys"
  }.getOrNull()

  fun buildCanonicalManifestSigningPayload(root: JSONObject): String {
    val keysArr = root.optJSONArray("keys") ?: JSONArray()
    val normalizedKeys = buildList {
      for (i in 0 until keysArr.length()) {
        val ko = keysArr.optJSONObject(i) ?: continue
        val keyId = ko.optString("keyId", "")
        val status = ko.optString("status", "")
        val revoked = ko.optBoolean("revoked", false)
        val notBeforeMs = ko.optLong("notBeforeMs", 0L)
        val notAfterMs = ko.optLong("notAfterMs", 0L)
        val spki = ko.optString("spkiPublicKeyBase64", "")
        add(keyId to "$keyId|$status|$revoked|$notBeforeMs|$notAfterMs|$spki")
      }
    }.sortedBy { it.first }.joinToString(";") { it.second }

    val revokedArr = root.optJSONArray("revokedKeyIds") ?: JSONArray()
    val sortedRevoked = buildList {
      for (i in 0 until revokedArr.length()) {
        revokedArr.optString(i).takeIf { it.isNotBlank() }?.let { add(it) }
      }
    }.sorted().joinToString(",")

    return listOf(
      "paper_critic_keyring_manifest_v2",
      "schemaVersion=${root.optInt("schemaVersion", 0)}",
      "manifestVersion=${root.optInt("manifestVersion", 0)}",
      "issuer=${root.optString("issuer", "")}",
      "activeKeyId=${root.optString("activeKeyId", "")}",
      "publishedAtMs=${root.optLong("publishedAtMs", 0L)}",
      "revokedKeyIds=$sortedRevoked",
      "keys=$normalizedKeys"
    ).joinToString("\n")
  }

  /**
   * Matches Node `functions/index.js#verifyPublicKeyManifestSignature` byte-for-byte.
   */
  fun verifyPublicKeyManifestSignature(
    rawManifestJson: String,
    trustedSpkiBase64: String,
    nowMs: Long = System.currentTimeMillis(),
    expectedIssuer: String? = null,
    expectedKeyId: String? = null
  ): Boolean {
    if (rawManifestJson.isBlank() || trustedSpkiBase64.isBlank()) return false
    return runCatching {
      val root = JSONObject(rawManifestJson)
      val signatureHex = root.optString("manifestSignatureHex", "").trim()
      val signingKeyId = root.optString("manifestSigningKeyId", "").trim()
      val activeKeyId = root.optString("activeKeyId", "").trim()
      val issuer = root.optString("issuer", "").trim()
      val keysArr = root.optJSONArray("keys") ?: return false
      if (signatureHex.isBlank() || signingKeyId.isBlank() || signingKeyId != activeKeyId) {
        return false
      }
      if (!expectedKeyId.isNullOrBlank() && signingKeyId != expectedKeyId.trim()) return false
      if (!expectedIssuer.isNullOrBlank() && issuer != expectedIssuer.trim()) return false

      val revokedArr = root.optJSONArray("revokedKeyIds")
      if (revokedArr != null) {
        for (i in 0 until revokedArr.length()) {
          if (revokedArr.optString(i).trim() == signingKeyId) return false
        }
      }

      var signingKeyObj: JSONObject? = null
      for (i in 0 until keysArr.length()) {
        val k = keysArr.optJSONObject(i) ?: continue
        if (k.optString("keyId", "").trim() == signingKeyId) {
          signingKeyObj = k
          break
        }
      }
      if (signingKeyObj == null) return false
      if (signingKeyObj.optBoolean("revoked", false)) return false
      if (signingKeyObj.optString("status", "") != "ACTIVE") return false
      if (signingKeyObj.optString("issuer", "").trim() != issuer) return false

      val notBeforeMs = signingKeyObj.optLong("notBeforeMs", 0L)
      val notAfterMs = signingKeyObj.optLong("notAfterMs", Long.MAX_VALUE)
      if (nowMs < notBeforeMs || nowMs > notAfterMs) return false

      val normalizedTrusted = trustedSpkiBase64.replace(Regex("""\s+"""), "")
      val normalizedManifestSpki = signingKeyObj.optString("spkiPublicKeyBase64", "").replace(Regex("""\s+"""), "")
      if (normalizedTrusted.isBlank() || normalizedTrusted != normalizedManifestSpki) return false

      val canonicalPayload = buildCanonicalManifestSigningPayload(root)
      val expectedEtag = TamperEvidentAuditLog.sha256Hex(canonicalPayload).take(32)
      if (root.optString("etag", "").trim() != expectedEtag) return false

      ServerAttestation.verifyEcdsaSignature(
        canonicalPayload = canonicalPayload,
        signatureHex = signatureHex,
        spkiPublicKeyBase64 = normalizedTrusted
      )
    }.getOrDefault(false)
  }

  private fun collectTrustedSpkiKeys(
    registry: AttestationKeyRegistry,
    buildConfigPublicKeySpkiB64: String = ""
  ): Set<String> = buildSet {
    registry.allKeys()
      .filter { !it.revoked && it.spkiPublicKeyBase64.isNotBlank() }
      .forEach { add(it.spkiPublicKeyBase64.replace(Regex("""\s+"""), "")) }
    buildConfigPublicKeySpkiB64
      .trim()
      .takeUnless { it.equals("NONE", ignoreCase = true) || it.isBlank() }
      ?.replace(Regex("""\s+"""), "")
      ?.takeIf { isValidEcSpkiPublicKey(it) }
      ?.let { add(it) }
  }

  internal fun applyDynamicVerifiedManifest(
    rawManifestJson: String,
    trustedSpkiKeys: Set<String>,
    nowMs: Long = System.currentTimeMillis(),
    baseRegistry: AttestationKeyRegistry = AttestationKeyRegistry.DEFAULT
  ): AttestationKeyRegistry? {
    if (rawManifestJson.isBlank() || trustedSpkiKeys.isEmpty()) return null
    val verifiedAgainstRoot = trustedSpkiKeys.any { rootSpki ->
      verifyPublicKeyManifestSignature(
        rawManifestJson = rawManifestJson,
        trustedSpkiBase64 = rootSpki,
        nowMs = nowMs
      )
    }
    if (!verifiedAgainstRoot) return null

    val root = runCatching { JSONObject(rawManifestJson) }.getOrNull() ?: return null
    val revokedSet = buildSet {
      val arr = root.optJSONArray("revokedKeyIds")
      if (arr != null) {
        for (i in 0 until arr.length()) {
          arr.optString(i).trim().takeIf { it.isNotBlank() }?.let { add(it) }
        }
      }
    }
    val parsedKeys = parseKeyringJson(rawManifestJson, revokedSet)
    if (parsedKeys.isEmpty()) return null
    return baseRegistry.applyRotationAndRevocation(parsedKeys, revokedSet)
  }

  suspend fun fetchAndRefreshDynamicKeyring(
    context: android.content.Context,
    endpointUrl: String? = defaultKeyringEndpointUrl(),
    buildConfigPublicKeySpkiB64: String = "",
    buildConfigKeyId: String = "pc-attest-2026-p256-v1",
    buildConfigIssuer: String = "paper-critic-backend",
    buildConfigRevokedKeyIds: String = "",
    nowMs: Long = System.currentTimeMillis()
  ): KeyringRefreshOutcome = withContext(Dispatchers.IO) {
    val currentRegistry = ensureProductionInitialized(
      context = context,
      buildConfigPublicKeySpkiB64 = buildConfigPublicKeySpkiB64,
      buildConfigKeyId = buildConfigKeyId,
      buildConfigIssuer = buildConfigIssuer,
      buildConfigRevokedKeyIds = buildConfigRevokedKeyIds
    )
    val trustedSpkis = collectTrustedSpkiKeys(currentRegistry, buildConfigPublicKeySpkiB64)
    val targetUrl = endpointUrl?.trim().orEmpty()
    if (targetUrl.isBlank()) {
      return@withContext KeyringRefreshOutcome(
        success = false,
        keyCount = currentRegistry.allKeys().size,
        detail = "No attestation keyring endpoint configured; using pinned production keyring."
      )
    }
    if (trustedSpkis.isEmpty()) {
      return@withContext KeyringRefreshOutcome(
        success = false,
        detail = "No pinned root SPKI key available to verify dynamic keyring manifest."
      )
    }

    runCatching {
      val validated = ExternalApiGatewayClient.validateAndPinEndpoint(targetUrl, resolveDns = true)
      val conn = (validated.url.openConnection() as HttpsURLConnection).apply {
        requestMethod = "GET"
        instanceFollowRedirects = false
        connectTimeout = 10_000
        readTimeout = 10_000
        setRequestProperty("Accept", "application/json")
        validated.pinnedAddress?.let { pinnedAddr ->
          sslSocketFactory = ExternalApiGatewayClient.PinnedPublicSSLSocketFactory(
            delegate = SSLSocketFactory.getDefault() as SSLSocketFactory,
            expectedHost = validated.host,
            pinnedAddress = pinnedAddr
          )
        }
      }
      try {
        val code = conn.responseCode
        val rawBody = (if (code in 200..299) conn.inputStream else conn.errorStream)?.use { stream ->
          val baos = ByteArrayOutputStream()
          val buf = ByteArray(4096)
          var total = 0
          while (true) {
            val n = stream.read(buf)
            if (n <= 0) break
            total += n
            require(total <= MAX_KEYRING_RESPONSE_BYTES) {
              "Attestation keyring manifest exceeds $MAX_KEYRING_RESPONSE_BYTES bytes."
            }
            baos.write(buf, 0, n)
          }
          baos.toString(Charsets.UTF_8.name())
        }.orEmpty()
        if (code !in 200..299 || rawBody.isBlank()) {
          return@withContext KeyringRefreshOutcome(
            success = false,
            keyCount = currentRegistry.allKeys().size,
            detail = "Keyring endpoint HTTP $code; retaining pinned keyring."
          )
        }
        val root = JSONObject(rawBody)
        val updated = applyDynamicVerifiedManifest(
          rawManifestJson = rawBody,
          trustedSpkiKeys = trustedSpkis,
          nowMs = nowMs,
          baseRegistry = currentRegistry
        ) ?: return@withContext KeyringRefreshOutcome(
          success = false,
          keyCount = currentRegistry.allKeys().size,
          detail = "Dynamic keyring manifest failed ECDSA/ETag/root-key signature check; rejected."
        )

        AttestationKeyRegistry.configureDefault(updated.allKeys())
        productionInitialized = true
        val etag = root.optString("etag", "")
        context.applicationContext
          .getSharedPreferences(KEYRING_CACHE_PREFS, android.content.Context.MODE_PRIVATE)
          .edit()
          .putString(KEYRING_CACHE_JSON_KEY, rawBody)
          .putString(KEYRING_CACHE_ETAG_KEY, etag)
          .apply()

        val revoked = buildSet {
          val arr = root.optJSONArray("revokedKeyIds")
          if (arr != null) {
            for (i in 0 until arr.length()) {
              arr.optString(i).trim().takeIf { it.isNotBlank() }?.let { add(it) }
            }
          }
        }
        KeyringRefreshOutcome(
          success = true,
          manifestVersion = root.optInt("manifestVersion", 0),
          activeKeyId = root.optString("activeKeyId", ""),
          etag = etag,
          revokedKeyIds = revoked,
          keyCount = updated.allKeys().size,
          fromCache = false,
          detail = "Verified keyring v${root.optInt("manifestVersion", 2)} (${updated.allKeys().size} keys, etag=${etag.take(10)})."
        )
      } finally {
        conn.disconnect()
      }
    }.getOrElse { err ->
      KeyringRefreshOutcome(
        success = false,
        keyCount = currentRegistry.allKeys().size,
        detail = err.localizedMessage ?: "Dynamic keyring refresh failed."
      )
    }
  }

  fun resetForTesting() {
    productionInitialized = false
    AttestationKeyRegistry.configureDefault(emptyList())
  }
}

/**
 * Expected immutable review fields that MUST match the signed [ServerAttestation] payload.
 */
data class ExpectedAttestationBinding(
  val ownerUid: String = "",
  val jobId: String = "",
  val analysisId: String = "",
  val manuscriptSha256: String = "",
  val replicationCodeSha256: String = "",
  val pdfVisionDigestSha256: String = "",
  val auditCommitment: String = "",
  val findingsChecksum: String = "",
  val narrativeChecksum: String = "",
  val refereeDecision: String = "",
  val verdict: String = "",
  val validationStatus: String = "",
  val schemaVersion: Int? = null
)

data class ServerAttestation(
  val issuer: String,
  val keyId: String,
  val ownerUid: String = "",
  val jobId: String = "",
  val analysisId: String,
  val manuscriptSha256: String,
  val replicationCodeSha256: String = "",
  val pdfVisionDigestSha256: String = "",
  val auditCommitment: String,
  val findingsChecksum: String = "",
  val narrativeChecksum: String = "",
  val refereeDecision: String = "",
  val verdict: String = "",
  val validationStatus: String,
  val schemaVersion: Int = 5,
  val attestedAtMs: Long,
  val expiresAtMs: Long = 0L,
  val signatureHex: String,
  val algorithm: String = "SHA256withECDSA"
) {
  /**
   * Canonical deterministic signing message shared identically between Kotlin Android verifier
   * and Node.js Cloud Function signer (`functions/src/attestationSigner.js`).
   */
  fun canonicalSigningPayload(): String = listOf(
    "paper_critic_attestation_v2",
    "alg=${algorithm.trim()}",
    "issuer=${issuer.trim()}",
    "keyId=${keyId.trim()}",
    "ownerUid=${ownerUid.trim()}",
    "jobId=${jobId.trim()}",
    "analysisId=${analysisId.trim()}",
    "manuscriptSha256=${manuscriptSha256.trim().lowercase()}",
    "replicationCodeSha256=${replicationCodeSha256.trim().lowercase()}",
    "pdfVisionDigestSha256=${pdfVisionDigestSha256.trim().lowercase()}",
    "auditCommitment=${auditCommitment.trim().lowercase()}",
    "findingsChecksum=${findingsChecksum.trim().lowercase()}",
    "narrativeChecksum=${narrativeChecksum.trim().lowercase()}",
    "refereeDecision=${refereeDecision.trim()}",
    "verdict=${verdict.trim()}",
    "validationStatus=${validationStatus.trim()}",
    "schemaVersion=$schemaVersion",
    "attestedAtMs=$attestedAtMs",
    "expiresAtMs=$expiresAtMs"
  ).joinToString("\n")

  /**
   * Detailed cryptographic verification separating [AttestationVerificationState.VERIFIED_ACTIVE],
   * [AttestationVerificationState.EXPIRED_ATTESTATION], [AttestationVerificationState.REVOKED_KEY],
   * and [AttestationVerificationState.UNVERIFIED_OR_PROVISIONAL].
   * Tampered or unsigned payloads NEVER receive [AttestationVerificationState.EXPIRED_ATTESTATION].
   */
  fun evaluateVerificationState(
    expected: ExpectedAttestationBinding,
    keyRegistry: AttestationKeyRegistry = AttestationKeyRegistry.DEFAULT,
    nowMs: Long = System.currentTimeMillis()
  ): AttestationVerificationResult {
    fun fail(detail: String) = AttestationVerificationResult(
      state = AttestationVerificationState.UNVERIFIED_OR_PROVISIONAL,
      attestation = this,
      detail = detail
    )

    if (issuer.isBlank() || keyId.isBlank() || ownerUid.isBlank() || jobId.isBlank() || analysisId.isBlank()) {
      return fail("Missing required attestation identity fields.")
    }
    if (algorithm != "SHA256withECDSA") return fail("Unsupported attestation algorithm '$algorithm'.")
    if (attestedAtMs <= 0L || expiresAtMs <= attestedAtMs) return fail("Invalid attestation timestamp bounds.")
    if (schemaVersion < 5) return fail("Unsupported schemaVersion $schemaVersion.")
    if (!HEX64_REGEX.matches(manuscriptSha256.trim())) return fail("Invalid manuscriptSha256.")
    if (!HEX64_REGEX.matches(auditCommitment.trim())) return fail("Invalid auditCommitment.")
    if (replicationCodeSha256.isNotBlank() && !HEX64_REGEX.matches(replicationCodeSha256.trim())) return fail("Invalid replicationCodeSha256.")
    if (pdfVisionDigestSha256.isNotBlank() && !HEX64_REGEX.matches(pdfVisionDigestSha256.trim())) return fail("Invalid pdfVisionDigestSha256.")
    if (findingsChecksum.isNotBlank() && !HEX64_REGEX.matches(findingsChecksum.trim())) return fail("Invalid findingsChecksum.")
    if (narrativeChecksum.isNotBlank() && !HEX64_REGEX.matches(narrativeChecksum.trim())) return fail("Invalid narrativeChecksum.")
    if (validationStatus !in setOf(
        "VERIFIED",
        "ADJUDICATED_WITH_CAVEATS",
        "AUTOMATED_SCREENING_ONLY",
        "PROVISIONAL_UNADJUDICATED",
        "UNVERIFIED"
      )
    ) return fail("Invalid attested validationStatus.")
    if (refereeDecision.isBlank() || verdict.isBlank()) return fail("Missing refereeDecision or verdict.")
    if (!DER_SIGNATURE_HEX_REGEX.matches(signatureHex.trim())) return fail("Malformed DER ECDSA signature hex.")

    if (expected.ownerUid.isNotBlank() && ownerUid != expected.ownerUid.trim()) return fail("ownerUid binding mismatch.")
    if (expected.jobId.isNotBlank() && jobId != expected.jobId.trim()) return fail("jobId binding mismatch.")
    if (expected.analysisId.isNotBlank() && analysisId != expected.analysisId.trim()) return fail("analysisId binding mismatch.")
    if (expected.manuscriptSha256.isNotBlank() && !manuscriptSha256.equals(expected.manuscriptSha256.trim(), ignoreCase = true)) {
      return fail("manuscriptSha256 binding mismatch.")
    }
    if (expected.replicationCodeSha256.isNotBlank() && !replicationCodeSha256.equals(expected.replicationCodeSha256.trim(), ignoreCase = true)) {
      return fail("replicationCodeSha256 binding mismatch.")
    }
    if (expected.pdfVisionDigestSha256.isNotBlank() && !pdfVisionDigestSha256.equals(expected.pdfVisionDigestSha256.trim(), ignoreCase = true)) {
      return fail("pdfVisionDigestSha256 binding mismatch.")
    }
    if (expected.auditCommitment.isNotBlank() && !auditCommitment.equals(expected.auditCommitment.trim(), ignoreCase = true)) {
      return fail("auditCommitment binding mismatch.")
    }
    if (expected.findingsChecksum.isNotBlank() && !findingsChecksum.equals(expected.findingsChecksum.trim(), ignoreCase = true)) {
      return fail("findingsChecksum binding mismatch.")
    }
    if (expected.narrativeChecksum.isNotBlank() && !narrativeChecksum.equals(expected.narrativeChecksum.trim(), ignoreCase = true)) {
      return fail("narrativeChecksum binding mismatch.")
    }
    if (expected.refereeDecision.isNotBlank() && refereeDecision != expected.refereeDecision.trim()) return fail("refereeDecision binding mismatch.")
    if (expected.verdict.isNotBlank() && verdict != expected.verdict.trim()) return fail("verdict binding mismatch.")
    if (expected.validationStatus.isNotBlank() && validationStatus != expected.validationStatus.trim()) return fail("validationStatus binding mismatch.")
    if (expected.schemaVersion != null && schemaVersion != expected.schemaVersion) return fail("schemaVersion binding mismatch.")

    val candidateKey = keyRegistry.findKeyIgnoringRevocation(issuer = issuer, keyId = keyId)
      ?: return fail("No pinned public key found for issuer='$issuer', keyId='$keyId'.")
    if (candidateKey.algorithm != algorithm) return fail("Pinned key algorithm mismatch.")
    if (candidateKey.revoked) {
      return AttestationVerificationResult(
        state = AttestationVerificationState.REVOKED_KEY,
        attestation = this,
        detail = "Signing key '$keyId' has been revoked; revalidation with an active server key is required."
      )
    }

    val sigOk = verifyEcdsaSignature(
      canonicalPayload = canonicalSigningPayload(),
      signatureHex = signatureHex.trim(),
      spkiPublicKeyBase64 = candidateKey.spkiPublicKeyBase64
    )
    if (!sigOk) {
      return fail("ECDSA P-256 signature verification failed.")
    }

    if (nowMs > expiresAtMs) {
      return AttestationVerificationResult(
        state = AttestationVerificationState.EXPIRED_ATTESTATION,
        attestation = this,
        detail = "Authentic server attestation signed by '$keyId' expired at epoch $expiresAtMs; revalidate on server before citing as current."
      )
    }
    if (!candidateKey.isActiveAt(nowMs)) {
      return AttestationVerificationResult(
        state = AttestationVerificationState.EXPIRED_ATTESTATION,
        attestation = this,
        detail = "Pinned signing key '$keyId' is outside its validity window; server revalidation required."
      )
    }

    return AttestationVerificationResult(
      state = AttestationVerificationState.VERIFIED_ACTIVE,
      attestation = this,
      detail = "Cryptographically verified ECDSA P-256 server attestation (keyId=$keyId)."
    )
  }

  /**
   * Full cryptographic verification: returns true ONLY when state is [AttestationVerificationState.VERIFIED_ACTIVE].
   */
  fun verify(
    expected: ExpectedAttestationBinding,
    keyRegistry: AttestationKeyRegistry = AttestationKeyRegistry.DEFAULT,
    nowMs: Long = System.currentTimeMillis()
  ): Boolean = evaluateVerificationState(expected, keyRegistry, nowMs).isCurrentlyVerified

  /**
   * Convenience overload that delegates to full cryptographic verification.
   */
  fun verify(
    expectedAnalysisId: String = "",
    expectedManuscriptSha256: String = "",
    expectedAuditCommitment: String = "",
    keyRegistry: AttestationKeyRegistry = AttestationKeyRegistry.DEFAULT,
    nowMs: Long = System.currentTimeMillis()
  ): Boolean = verify(
    expected = ExpectedAttestationBinding(
      analysisId = expectedAnalysisId,
      manuscriptSha256 = expectedManuscriptSha256,
      auditCommitment = expectedAuditCommitment
    ),
    keyRegistry = keyRegistry,
    nowMs = nowMs
  )

  fun toJson(): String = JSONObject().apply {
    put("algorithm", algorithm)
    put("issuer", issuer)
    put("keyId", keyId)
    put("ownerUid", ownerUid)
    put("jobId", jobId)
    put("analysisId", analysisId)
    put("manuscriptSha256", manuscriptSha256)
    put("replicationCodeSha256", replicationCodeSha256)
    put("pdfVisionDigestSha256", pdfVisionDigestSha256)
    put("auditCommitment", auditCommitment)
    put("findingsChecksum", findingsChecksum)
    put("narrativeChecksum", narrativeChecksum)
    put("refereeDecision", refereeDecision)
    put("verdict", verdict)
    put("validationStatus", validationStatus)
    put("schemaVersion", schemaVersion)
    put("attestedAtMs", attestedAtMs)
    put("expiresAtMs", expiresAtMs)
    put("signatureHex", signatureHex)
  }.toString()

  companion object {
    private val HEX64_REGEX = Regex("^[0-9a-fA-F]{64}$")
    private val DER_SIGNATURE_HEX_REGEX = Regex("^[0-9a-fA-F]{120,256}$")

    fun computeNarrativeChecksum(
      abstractSummary: String,
      blueTeamVerification: String,
      redTeamCritique: String,
      mathAuditReport: String,
      editorNote: String
    ): String {
      val joined = listOf(
        abstractSummary.trim(),
        blueTeamVerification.trim(),
        redTeamCritique.trim(),
        mathAuditReport.trim(),
        editorNote.trim()
      ).joinToString("\n---\n")
      return TamperEvidentAuditLog.sha256Hex(joined)
    }

    fun decodeHex(hex: String): ByteArray? {
      if (hex.length % 2 != 0) return null
      return runCatching {
        ByteArray(hex.length / 2) { idx ->
          hex.substring(idx * 2, idx * 2 + 2).toInt(16).toByte()
        }
      }.getOrNull()
    }

    fun encodeHex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }

    fun decodeBase64(raw: String): ByteArray? {
      val clean = raw.filterNot { it.isWhitespace() }
      if (clean.isEmpty() || clean.length % 4 != 0) return null
      val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
      val out = ByteArray((clean.length / 4) * 3)
      var outIdx = 0
      var i = 0
      while (i < clean.length) {
        val c0 = alphabet.indexOf(clean[i])
        val c1 = alphabet.indexOf(clean[i + 1])
        val p2 = clean[i + 2] == '='
        val p3 = clean[i + 3] == '='
        val c2 = if (p2) 0 else alphabet.indexOf(clean[i + 2])
        val c3 = if (p3) 0 else alphabet.indexOf(clean[i + 3])
        if (c0 < 0 || c1 < 0 || (!p2 && c2 < 0) || (!p3 && c3 < 0)) return null
        val triple = (c0 shl 18) or (c1 shl 12) or (c2 shl 6) or c3
        out[outIdx++] = ((triple shr 16) and 0xFF).toByte()
        if (!p2) out[outIdx++] = ((triple shr 8) and 0xFF).toByte()
        if (!p3) out[outIdx++] = (triple and 0xFF).toByte()
        i += 4
      }
      return out.copyOf(outIdx)
    }

    internal fun verifyEcdsaSignature(
      canonicalPayload: String,
      signatureHex: String,
      spkiPublicKeyBase64: String
    ): Boolean = runCatching {
      val cleanBase64 = spkiPublicKeyBase64
        .replace("-----BEGIN PUBLIC KEY-----", "")
        .replace("-----END PUBLIC KEY-----", "")
        .replace(Regex("""\s+"""), "")
      val keyBytes = decodeBase64(cleanBase64) ?: return false
      val sigBytes = decodeHex(signatureHex) ?: return false
      val keyFactory = java.security.KeyFactory.getInstance("EC")
      val publicKey = keyFactory.generatePublic(java.security.spec.X509EncodedKeySpec(keyBytes))
      val verifier = java.security.Signature.getInstance("SHA256withECDSA")
      verifier.initVerify(publicKey)
      verifier.update(canonicalPayload.toByteArray(Charsets.UTF_8))
      verifier.verify(sigBytes)
    }.getOrDefault(false)

    fun fromJson(raw: String): ServerAttestation? {
      if (raw.isBlank()) return null
      return runCatching {
        val o = JSONObject(raw)
        val attestation = ServerAttestation(
          algorithm = o.optString("algorithm", "SHA256withECDSA").trim(),
          issuer = o.optString("issuer", "").trim(),
          keyId = o.optString("keyId", "").trim(),
          ownerUid = o.optString("ownerUid", "").trim(),
          jobId = o.optString("jobId", "").trim(),
          analysisId = o.optString("analysisId", "").trim(),
          manuscriptSha256 = o.optString("manuscriptSha256", "").trim(),
          replicationCodeSha256 = o.optString("replicationCodeSha256", "").trim(),
          pdfVisionDigestSha256 = o.optString("pdfVisionDigestSha256", "").trim(),
          auditCommitment = o.optString("auditCommitment", "").trim(),
          findingsChecksum = o.optString("findingsChecksum", "").trim(),
          narrativeChecksum = o.optString("narrativeChecksum", "").trim(),
          refereeDecision = o.optString("refereeDecision", "").trim(),
          verdict = o.optString("verdict", "").trim(),
          validationStatus = o.optString("validationStatus", "").trim(),
          schemaVersion = o.optInt("schemaVersion", 0),
          attestedAtMs = o.optLong("attestedAtMs", 0L),
          expiresAtMs = o.optLong("expiresAtMs", 0L),
          signatureHex = o.optString("signatureHex", "").trim()
        )
        if (attestation.issuer.isBlank() || attestation.signatureHex.isBlank()) null else attestation
      }.getOrNull()
    }

    fun isVerifiedAttestationJson(
      raw: String,
      expectedAnalysisId: String = "",
      expectedManuscriptSha256: String = "",
      expectedAuditCommitment: String = "",
      expected: ExpectedAttestationBinding? = null,
      keyRegistry: AttestationKeyRegistry = AttestationKeyRegistry.DEFAULT,
      nowMs: Long = System.currentTimeMillis()
    ): Boolean {
      val parsed = fromJson(raw) ?: return false
      val binding = expected ?: ExpectedAttestationBinding(
        analysisId = expectedAnalysisId,
        manuscriptSha256 = expectedManuscriptSha256,
        auditCommitment = expectedAuditCommitment
      )
      return parsed.verify(expected = binding, keyRegistry = keyRegistry, nowMs = nowMs)
    }

    /**
     * Evaluates the full [AttestationVerificationResult] for [review], distinguishing
     * [AttestationVerificationState.VERIFIED_ACTIVE], [AttestationVerificationState.EXPIRED_ATTESTATION],
     * [AttestationVerificationState.REVOKED_KEY], and [AttestationVerificationState.UNVERIFIED_OR_PROVISIONAL].
     */
    fun evaluateVerificationStateForReview(
      review: com.example.data.model.PaperReview,
      keyRegistry: AttestationKeyRegistry = AttestationKeyRegistry.DEFAULT,
      nowMs: Long = System.currentTimeMillis()
    ): AttestationVerificationResult {
      val parsed = fromJson(review.serverAttestationJson)
        ?: return AttestationVerificationResult(
          state = AttestationVerificationState.UNVERIFIED_OR_PROVISIONAL,
          attestation = null,
          detail = "No server attestation payload attached to this review."
        )
      val manifest = AnalysisManifest.fromJson(review.analysisManifestJson)
        ?: return AttestationVerificationResult(
          state = AttestationVerificationState.UNVERIFIED_OR_PROVISIONAL,
          attestation = parsed,
          detail = "Missing or malformed AnalysisManifest prevents attestation binding verification."
        )
      val findingsDigest = if (review.findingsChecksum.isNotBlank()) {
        review.findingsChecksum
      } else if (review.structuredFindingsJson.isNotBlank()) {
        TamperEvidentAuditLog.sha256Hex(review.structuredFindingsJson.trim())
      } else {
        ""
      }
      val narrativeDigest = computeNarrativeChecksum(
        abstractSummary = review.abstractSummary,
        blueTeamVerification = review.blueTeamVerification,
        redTeamCritique = review.redTeamCritique,
        mathAuditReport = review.mathAuditReport,
        editorNote = review.editorNote
      )
      return parsed.evaluateVerificationState(
        expected = ExpectedAttestationBinding(
          ownerUid = review.userId,
          analysisId = manifest.analysisId,
          manuscriptSha256 = manifest.manuscriptSha256,
          replicationCodeSha256 = manifest.replicationCodeSha256,
          pdfVisionDigestSha256 = manifest.pdfVisionDigest,
          auditCommitment = review.auditCommitment,
          findingsChecksum = findingsDigest,
          narrativeChecksum = narrativeDigest,
          refereeDecision = review.refereeDecision,
          verdict = review.verdict,
          validationStatus = review.validationStatus,
          schemaVersion = review.schemaVersion
        ),
        keyRegistry = keyRegistry,
        nowMs = nowMs
      )
    }

    /**
     * Verifies that [review]'s stored [ServerAttestation] is cryptographically signed by a trusted
     * active backend key AND matches EVERY immutable review field.
     */
    fun verifyForReview(
      review: com.example.data.model.PaperReview,
      keyRegistry: AttestationKeyRegistry = AttestationKeyRegistry.DEFAULT,
      nowMs: Long = System.currentTimeMillis()
    ): Boolean = evaluateVerificationStateForReview(review, keyRegistry, nowMs).isCurrentlyVerified
  }
}

data class AnalysisManifest(
  val analysisId: String,
  val manuscriptSha256: String,
  val replicationCodeSha256: String,
  val pdfVisionDigest: String,
  val providerRoute: String,
  val modelId: String,
  val fallbackHistory: List<String>,
  val promptVersion: String,
  val rulesetVersion: String,
  val appVersion: String,
  val startedAtMs: Long,
  val completedAtMs: Long,
  val consentDigestAtApproval: String = "",
  val consentVerified: Boolean = false
) {
  fun isStructurallyValid(): Boolean =
    analysisId.isNotBlank() &&
      HEX64_REGEX.matches(manuscriptSha256.trim()) &&
      providerRoute.isNotBlank() &&
      completedAtMs >= startedAtMs

  fun hasValidConsentBinding(): Boolean =
    consentVerified && HEX64_REGEX.matches(consentDigestAtApproval.trim())

  fun toJson(): String {
    val obj = JSONObject()
    obj.put("analysisId", analysisId)
    obj.put("manuscriptSha256", manuscriptSha256)
    obj.put("replicationCodeSha256", replicationCodeSha256)
    obj.put("pdfVisionDigest", pdfVisionDigest)
    obj.put("providerRoute", providerRoute)
    obj.put("modelId", modelId)
    val fb = JSONArray()
    fallbackHistory.take(16).forEach { fb.put(it.take(160)) }
    obj.put("fallbackHistory", fb)
    obj.put("promptVersion", promptVersion)
    obj.put("rulesetVersion", rulesetVersion)
    obj.put("appVersion", appVersion)
    obj.put("startedAtMs", startedAtMs)
    obj.put("completedAtMs", completedAtMs)
    obj.put("consentDigestAtApproval", consentDigestAtApproval)
    obj.put("consentVerified", consentVerified)
    return obj.toString()
  }

  companion object {
    private val HEX64_REGEX = Regex("^[0-9a-fA-F]{64}$")

    fun fromJson(raw: String): AnalysisManifest? {
      if (raw.isBlank()) return null
      return runCatching {
        val o = JSONObject(raw)
        if (!o.has("analysisId") && !o.has("manuscriptSha256")) return null
        val fbArr = o.optJSONArray("fallbackHistory")
        // Fail-closed: missing or unparseable consentVerified MUST default to false.
        val consent = if (o.has("consentVerified")) o.optBoolean("consentVerified", false) else false
        AnalysisManifest(
          analysisId = o.optString("analysisId", ""),
          manuscriptSha256 = o.optString("manuscriptSha256", ""),
          replicationCodeSha256 = o.optString("replicationCodeSha256", ""),
          pdfVisionDigest = o.optString("pdfVisionDigest", ""),
          providerRoute = o.optString("providerRoute", ""),
          modelId = o.optString("modelId", ""),
          fallbackHistory = buildList {
            if (fbArr != null) {
              for (i in 0 until minOf(fbArr.length(), 16)) {
                fbArr.optString(i).takeIf { it.isNotBlank() }?.let { add(it) }
              }
            }
          },
          promptVersion = o.optString("promptVersion", ""),
          rulesetVersion = o.optString("rulesetVersion", ""),
          appVersion = o.optString("appVersion", ""),
          startedAtMs = o.optLong("startedAtMs", 0L),
          completedAtMs = o.optLong("completedAtMs", 0L),
          consentDigestAtApproval = o.optString("consentDigestAtApproval", ""),
          consentVerified = consent
        )
      }.getOrNull()
    }
  }
}

enum class AuditLogVerificationStatus(val displayLabel: String) {
  VERIFIED("Cryptographically Committed (9 Stages)"),
  LOCAL_CHAIN_ONLY("Local Hash Chain Only (No Immutable Commitment)"),
  MISSING_COMMITMENT("Commitment Mismatch / Incomplete"),
  NOT_AVAILABLE("Audit Log Not Available"),
  TAMPERED("Audit Chain Tampered / Invalid")
}

data class AuditLogVerificationResult(
  val status: AuditLogVerificationStatus,
  val entryCount: Int,
  val terminalHash: String,
  val detail: String
) {
  val isChainIntact: Boolean
    get() = status == AuditLogVerificationStatus.VERIFIED || status == AuditLogVerificationStatus.LOCAL_CHAIN_ONLY

  val isCommittedAndVerified: Boolean
    get() = status == AuditLogVerificationStatus.VERIFIED
}

data class AuditLogEntry(
  val sequence: Int,
  val stageCode: String,
  val eventType: String,
  val payloadSummary: String,
  val payloadSha256: String,
  val previousEntryHash: String,
  val entryHash: String,
  val timestampMs: Long
)

/**
 * Phase 9 tamper-evident SHA-256 hash-chained audit trail.
 * Empty audit logs NEVER report valid/verified; they report [AuditLogVerificationStatus.NOT_AVAILABLE].
 */
class TamperEvidentAuditLog {
  private val records = mutableListOf<AuditLogEntry>()

  fun append(
    stageCode: String,
    eventType: String,
    payloadSummary: String,
    timestampMs: Long = System.currentTimeMillis()
  ): AuditLogEntry {
    val prevHash = records.lastOrNull()?.entryHash ?: "GENESIS"
    val seq = records.size
    val payloadHash = sha256Hex(payloadSummary)
    val entryHash = computeEntryHash(
      sequence = seq,
      stageCode = stageCode,
      eventType = eventType,
      payloadSummary = payloadSummary,
      payloadSha256 = payloadHash,
      previousEntryHash = prevHash,
      timestampMs = timestampMs
    )
    val entry = AuditLogEntry(
      sequence = seq,
      stageCode = stageCode,
      eventType = eventType,
      payloadSummary = payloadSummary,
      payloadSha256 = payloadHash,
      previousEntryHash = prevHash,
      entryHash = entryHash,
      timestampMs = timestampMs
    )
    records.add(entry)
    return entry
  }

  fun entries(): List<AuditLogEntry> = records.toList()

  fun verifyChain(): Boolean = verifyChain(records)

  fun toJson(): String {
    val arr = JSONArray()
    records.take(64).forEach { e ->
      val o = JSONObject()
      o.put("sequence", e.sequence)
      o.put("stageCode", e.stageCode)
      o.put("eventType", e.eventType)
      o.put("payloadSummary", e.payloadSummary)
      o.put("payloadSha256", e.payloadSha256)
      o.put("previousEntryHash", e.previousEntryHash)
      o.put("entryHash", e.entryHash)
      o.put("timestampMs", e.timestampMs)
      arr.put(o)
    }
    return arr.toString()
  }

  companion object {
    fun sha256Hex(text: String): String {
      val digest = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
      return digest.joinToString("") { "%02x".format(it) }
    }

    internal fun computeEntryHash(
      sequence: Int,
      stageCode: String,
      eventType: String,
      payloadSummary: String,
      payloadSha256: String,
      previousEntryHash: String,
      timestampMs: Long
    ): String = sha256Hex("$sequence|$stageCode|$eventType|$payloadSummary|$payloadSha256|$previousEntryHash|$timestampMs")

    fun computeCommitmentHash(
      terminalHash: String,
      analysisId: String,
      manuscriptSha256: String,
      stageCount: Int
    ): String = sha256Hex("COMMIT_V1|$terminalHash|$analysisId|$manuscriptSha256|$stageCount")

    fun verifyChain(entries: List<AuditLogEntry>): Boolean {
      if (entries.isEmpty()) return false
      var expectedPrev = "GENESIS"
      entries.forEachIndexed { idx, entry ->
        if (entry.sequence != idx) return false
        if (entry.previousEntryHash != expectedPrev) return false
        val expectedPayloadHash = sha256Hex(entry.payloadSummary)
        if (entry.payloadSha256 != expectedPayloadHash) return false
        val expectedHash = computeEntryHash(
          sequence = entry.sequence,
          stageCode = entry.stageCode,
          eventType = entry.eventType,
          payloadSummary = entry.payloadSummary,
          payloadSha256 = entry.payloadSha256,
          previousEntryHash = entry.previousEntryHash,
          timestampMs = entry.timestampMs
        )
        if (entry.entryHash != expectedHash) return false
        expectedPrev = entry.entryHash
      }
      return true
    }

    fun verifyAuditLog(
      auditLogJson: String,
      commitment: String = "",
      expectedAnalysisId: String = "",
      expectedManuscriptSha256: String = "",
      expectedStageCount: Int = 9
    ): AuditLogVerificationResult {
      val trimmed = auditLogJson.trim()
      if (trimmed.isBlank()) {
        return AuditLogVerificationResult(
          status = AuditLogVerificationStatus.NOT_AVAILABLE,
          entryCount = 0,
          terminalHash = "",
          detail = "Audit log payload absent."
        )
      }
      val entries = runCatching {
        val arr = JSONArray(trimmed)
        buildList {
          for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: return AuditLogVerificationResult(
              status = AuditLogVerificationStatus.TAMPERED,
              entryCount = i,
              terminalHash = "",
              detail = "Malformed audit entry at index $i."
            )
            add(
              AuditLogEntry(
                sequence = o.optInt("sequence", i),
                stageCode = o.optString("stageCode", ""),
                eventType = o.optString("eventType", ""),
                payloadSummary = o.optString("payloadSummary", ""),
                payloadSha256 = o.optString("payloadSha256", ""),
                previousEntryHash = o.optString("previousEntryHash", ""),
                entryHash = o.optString("entryHash", ""),
                timestampMs = o.optLong("timestampMs", 0L)
              )
            )
          }
        }
      }.getOrElse {
        return AuditLogVerificationResult(
          status = AuditLogVerificationStatus.TAMPERED,
          entryCount = 0,
          terminalHash = "",
          detail = "Unparseable audit log JSON."
        )
      }
      if (entries.isEmpty()) {
        return AuditLogVerificationResult(
          status = AuditLogVerificationStatus.NOT_AVAILABLE,
          entryCount = 0,
          terminalHash = "",
          detail = "Audit log contains zero entries."
        )
      }
      if (!verifyChain(entries)) {
        return AuditLogVerificationResult(
          status = AuditLogVerificationStatus.TAMPERED,
          entryCount = entries.size,
          terminalHash = entries.last().entryHash,
          detail = "SHA-256 hash chain verification failed."
        )
      }
      val terminalHash = entries.last().entryHash
      if (commitment.isBlank()) {
        return AuditLogVerificationResult(
          status = AuditLogVerificationStatus.LOCAL_CHAIN_ONLY,
          entryCount = entries.size,
          terminalHash = terminalHash,
          detail = "Local SHA-256 chain intact (${entries.size} entries), but no immutable server commitment is recorded."
        )
      }
      if (expectedAnalysisId.isBlank() || expectedManuscriptSha256.isBlank() || entries.size != expectedStageCount) {
        return AuditLogVerificationResult(
          status = AuditLogVerificationStatus.MISSING_COMMITMENT,
          entryCount = entries.size,
          terminalHash = terminalHash,
          detail = "Cannot verify commitment without manifest IDs and full $expectedStageCount stages (found ${entries.size})."
        )
      }
      val expectedCommitment = computeCommitmentHash(
        terminalHash = terminalHash,
        analysisId = expectedAnalysisId,
        manuscriptSha256 = expectedManuscriptSha256,
        stageCount = entries.size
      )
      return if (expectedCommitment == commitment.trim()) {
        AuditLogVerificationResult(
          status = AuditLogVerificationStatus.VERIFIED,
          entryCount = entries.size,
          terminalHash = terminalHash,
          detail = "SHA-256 chain and immutable commitment verified across ${entries.size} stages."
        )
      } else {
        AuditLogVerificationResult(
          status = AuditLogVerificationStatus.TAMPERED,
          entryCount = entries.size,
          terminalHash = terminalHash,
          detail = "Audit log terminal hash / stage count disagrees with persisted immutable commitment."
        )
      }
    }

    fun fromJson(raw: String): List<AuditLogEntry> {
      if (raw.isBlank()) return emptyList()
      return runCatching {
        val arr = JSONArray(raw)
        buildList {
          for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            add(
              AuditLogEntry(
                sequence = o.optInt("sequence", i),
                stageCode = o.optString("stageCode", ""),
                eventType = o.optString("eventType", ""),
                payloadSummary = o.optString("payloadSummary", ""),
                payloadSha256 = o.optString("payloadSha256", ""),
                previousEntryHash = o.optString("previousEntryHash", ""),
                entryHash = o.optString("entryHash", ""),
                timestampMs = o.optLong("timestampMs", 0L)
              )
            )
          }
        }
      }.getOrDefault(emptyList())
    }
  }
}

data class ProviderRetentionCapability(
  val supportsRemoteDeletion: Boolean = false,
  val retentionDisclosure: String =
    "Local reference tracking only (supportsRemoteDeletion=false). Remote inference providers manage payload retention according to their own API policy."
)

/**
 * Phase 9 temporary payload reference cleanup contract.
 * Implementations MUST accurately disclose via [capability] whether remote provider deletion exists.
 */
interface RemotePayloadCleanupHook {
  val capability: ProviderRetentionCapability
    get() = ProviderRetentionCapability(supportsRemoteDeletion = false)

  fun registerPayloadHandle(handleId: String, expiresAtMs: Long)
  fun cleanupAll(reason: String): Int
  fun activeHandles(): List<String>
}

/**
 * Client-side local payload reference tracker. Clears in-memory references/handles created during
 * pipeline execution; does NOT delete payloads stored remotely by external LLM APIs.
 */
class LocalReferenceCleanupHook(
  override val capability: ProviderRetentionCapability = ProviderRetentionCapability(supportsRemoteDeletion = false)
) : RemotePayloadCleanupHook {
  private val handles = linkedMapOf<String, Long>()
  private val cleanupHistory = mutableListOf<String>()

  @Synchronized
  override fun registerPayloadHandle(handleId: String, expiresAtMs: Long) {
    if (handleId.isNotBlank()) {
      handles[handleId] = expiresAtMs
    }
  }

  @Synchronized
  override fun cleanupAll(reason: String): Int {
    val count = handles.size
    handles.clear()
    cleanupHistory.add("$reason:$count (localReferencesClearedOnly)")
    return count
  }

  @Synchronized
  override fun activeHandles(): List<String> = handles.keys.toList()

  @Synchronized
  fun cleanupHistory(): List<String> = cleanupHistory.toList()
}

data class RefereeCoverageMetrics(
  val pagesExtracted: Int,
  val totalPages: Int,
  val pagesAnalyzed: Int,
  val pagesOmitted: Int,
  val claimsDiscovered: Int,
  val claimsRetained: Int,
  val claimsReconstructed: Int,
  val claimsSkipped: Int,
  val unsupportedClaims: Int,
  val unresolvedClaims: Int,
  val sourceAnchorsVerified: Int,
  val interPassDisagreements: Int,
  val extractionCapApplied: Boolean,
  val claimCapApplied: Boolean,
  val standardizedLabel: String
) {
  fun toJson(): String {
    val obj = JSONObject()
    obj.put("pagesExtracted", pagesExtracted)
    obj.put("totalPages", totalPages)
    obj.put("pagesAnalyzed", pagesAnalyzed)
    obj.put("pagesOmitted", pagesOmitted)
    obj.put("claimsDiscovered", claimsDiscovered)
    obj.put("claimsRetained", claimsRetained)
    obj.put("claimsReconstructed", claimsReconstructed)
    obj.put("claimsSkipped", claimsSkipped)
    obj.put("unsupportedClaims", unsupportedClaims)
    obj.put("unresolvedClaims", unresolvedClaims)
    obj.put("sourceAnchorsVerified", sourceAnchorsVerified)
    obj.put("interPassDisagreements", interPassDisagreements)
    obj.put("extractionCapApplied", extractionCapApplied)
    obj.put("claimCapApplied", claimCapApplied)
    obj.put("standardizedLabel", standardizedLabel)
    return obj.toString()
  }

  companion object {
    const val LABEL_COMPLETE = "Complete quantitative coverage"
    const val LABEL_PARTIAL = "Partial quantitative coverage"
    const val LABEL_PRELIMINARY = "Preliminary appraisal"
    const val LABEL_INSUFFICIENT = "Evidence insufficient"
    const val LABEL_MANUAL_REQUIRED = "Manual verification required"

    fun fromJson(raw: String): RefereeCoverageMetrics? {
      if (raw.isBlank()) return null
      return runCatching {
        val o = JSONObject(raw)
        RefereeCoverageMetrics(
          pagesExtracted = o.optInt("pagesExtracted", 0),
          totalPages = o.optInt("totalPages", 0),
          pagesAnalyzed = o.optInt("pagesAnalyzed", 0),
          pagesOmitted = o.optInt("pagesOmitted", 0),
          claimsDiscovered = o.optInt("claimsDiscovered", 0),
          claimsRetained = o.optInt("claimsRetained", 0),
          claimsReconstructed = o.optInt("claimsReconstructed", 0),
          claimsSkipped = o.optInt("claimsSkipped", 0),
          unsupportedClaims = o.optInt("unsupportedClaims", 0),
          unresolvedClaims = o.optInt("unresolvedClaims", 0),
          sourceAnchorsVerified = o.optInt("sourceAnchorsVerified", 0),
          interPassDisagreements = o.optInt("interPassDisagreements", 0),
          extractionCapApplied = o.optBoolean("extractionCapApplied", false),
          claimCapApplied = o.optBoolean("claimCapApplied", false),
          standardizedLabel = o.optString("standardizedLabel", LABEL_PRELIMINARY)
        )
      }.getOrNull()
    }
  }
}

data class PassComparisonInput(
  val passName: String,
  val designClassification: String?,
  val primaryEndpoint: String?,
  val criticalVerdict: String?,
  val quantitativeFindingIds: Set<String> = emptySet()
)

data class RefereeAdjudicationInput(
  val analysisId: String,
  val manuscriptText: String,
  val replicationCodeText: String = "",
  val pdfVisionDigestSha256: String = "",
  val providerRoute: String,
  val modelId: String,
  val fallbackHistory: List<String> = emptyList(),
  val promptVersion: String = "v30.1",
  val rulesetVersion: String = "referee-2026.11",
  val appVersion: String = "1.0.0",
  val startedAtMs: Long,
  val completedAtMs: Long,
  val readiness: DocumentReadinessAssessment,
  val extractionConfidence: Int,
  val totalPages: Int,
  val pagesExtracted: Int,
  val pagesAnalyzed: Int,
  val omittedPages: List<Int> = emptyList(),
  val claimsDiscovered: Int = 0,
  val claimsRetained: Int = 0,
  val claimsReconstructed: Int = 0,
  val claimsSkipped: Int = 0,
  val unsupportedClaims: Int = 0,
  val unresolvedClaims: Int = 0,
  val extractionCapApplied: Boolean = false,
  val claimCapApplied: Boolean = false,
  val deterministicFindings: List<ReviewFinding> = emptyList(),
  val llmFindings: List<ReviewFinding> = emptyList(),
  val passComparisons: List<PassComparisonInput> = emptyList(),
  val quantitativeStatuses: List<QuantitativeFindingStatus> = emptyList(),
  val crossCheckChecklist: DiscrepancyCrossCheckChecklist = DiscrepancyCrossCheckChecklist(),
  val domainAppraisal: DomainAppraisalReport? = null,
  val unexpectedProviderFallback: Boolean = false,
  val consentVerified: Boolean = true,
  val consentDigestAtApproval: String = "",
  val isOutOfScopeDocument: Boolean = false
)

data class RefereeAdjudicationOutput(
  val decision: RefereeDecision,
  val stageRecords: List<PipelineStageRecord>,
  val deterministicFindingsPreserved: List<ReviewFinding>,
  val mergedFindings: List<ReviewFinding>,
  val interPassDisagreements: List<InterPassDisagreement>,
  val abstentionResult: AbstentionResult,
  val manifest: AnalysisManifest,
  val auditLogEntries: List<AuditLogEntry>,
  val auditLogJson: String,
  val auditLogChainValid: Boolean,
  val auditCommitment: String = "",
  val coverageMetrics: RefereeCoverageMetrics,
  val neverVerifiedReasons: List<String>
)

/**
 * Phase 8 centralized abstention gate.
 */
object AbstentionGate {

  fun evaluate(
    input: RefereeAdjudicationInput,
    disagreements: List<InterPassDisagreement> = emptyList()
  ): AbstentionResult {
    val reasons = mutableListOf<AbstentionReason>()

    if (!input.readiness.methodsPresent || !input.readiness.resultsPresent ||
      input.readiness.readiness == DocumentReadiness.EXTRACTION_FAILURE ||
      input.readiness.readiness == DocumentReadiness.UNSUPPORTED_FORMAT
    ) {
      reasons.add(
        AbstentionReason(
          trigger = AbstentionTrigger.MISSING_METHODS_OR_RESULTS,
          whatIsMissing = "Complete Methods and/or Results sections (readiness=${input.readiness.readiness.name}).",
          whyItMatters = "Cannot evaluate design validity, confounding, or primary outcomes without Methods and Results.",
          blockedConclusion = "Verified scientific referee verdict blocked.",
          nextStepsForUser = input.readiness.requestedActions.ifEmpty {
            listOf("Upload the complete manuscript including Methods and Results.")
          }
        )
      )
    }

    if (!input.readiness.tablesAndFiguresDetectable) {
      reasons.add(
        AbstentionReason(
          trigger = AbstentionTrigger.PRIMARY_TABLES_UNAVAILABLE,
          whatIsMissing = "Primary outcome tables or figure identifiers were not detected.",
          whyItMatters = "Numerical point estimates and intervals cannot be verified against source tables.",
          blockedConclusion = "Complete quantitative verification blocked.",
          nextStepsForUser = listOf("Ensure primary tables/figures are present as searchable text or bound PDF vision pages.")
        )
      )
    }

    if (!input.readiness.extractionQualityAcceptable || input.extractionConfidence < 4 || !input.readiness.searchableTextExists) {
      reasons.add(
        AbstentionReason(
          trigger = AbstentionTrigger.POOR_OCR_OR_EXTRACTION,
          whatIsMissing = if (!input.readiness.searchableTextExists) {
            "Searchable text layer (scanned/image-only input; confidence=${input.extractionConfidence}/5)."
          } else {
            "High-fidelity searchable text extraction (confidence=${input.extractionConfidence}/5)."
          },
          whyItMatters = "Low OCR quality or missing text layer introduces character corruption and prevents exact quote verification.",
          blockedConclusion = "Verified quantitative and methodological verdict blocked.",
          nextStepsForUser = listOf("Provide a native text-searchable PDF, Word (.docx), or clean OCR transcript.")
        )
      )
    }

    val allFindings = input.deterministicFindings + input.llmFindings
    val verifiedWithoutAnchors = allFindings.filter {
      it.status == FindingStatus.VERIFIED &&
        (it.supportingEvidence.isEmpty() || it.supportingEvidence.all { a -> a.exactQuote.trim().length < 12 })
    }
    if (verifiedWithoutAnchors.isNotEmpty()) {
      reasons.add(
        AbstentionReason(
          trigger = AbstentionTrigger.IRREPRODUCIBLE_SOURCE_ANCHORS,
          whatIsMissing = "${verifiedWithoutAnchors.size} verified finding(s) lack exact verifiable source anchors.",
          whyItMatters = "Findings without exact quotes, offsets, and document provenance cannot enter a verified verdict.",
          blockedConclusion = "Verified verdict blocked until unanchored findings are grounded or downgraded.",
          nextStepsForUser = listOf("Inspect unverified findings manually against the PDF source.")
        )
      )
    }

    if (!input.consentVerified || !input.readiness.visionPagesBound) {
      reasons.add(
        AbstentionReason(
          trigger = AbstentionTrigger.PDF_OR_CONTENT_CHANGED_AFTER_CONSENT,
          whatIsMissing = "Valid cryptographic consent binding for exact manuscript text, code, and PDF page bitmaps.",
          whyItMatters = "Remote inference and vision inspection must never run or verify content that changed after approval.",
          blockedConclusion = "Analysis execution and verified verdict blocked pending re-consent.",
          nextStepsForUser = listOf("Review updated document checksums and re-confirm remote inference consent.")
        )
      )
    }

    val unknownEndpointOrPop = input.passComparisons.isNotEmpty() &&
      input.passComparisons.all { it.primaryEndpoint.isNullOrBlank() }
    if (unknownEndpointOrPop) {
      reasons.add(
        AbstentionReason(
          trigger = AbstentionTrigger.CRITICAL_POPULATION_OR_ENDPOINT_UNKNOWN,
          whatIsMissing = "Unambiguous primary endpoint / target population classification across analysis passes.",
          whyItMatters = "Without a defined primary endpoint and population, effect-size and bias appraisal are underdetermined.",
          blockedConclusion = "Verified efficacy/credibility decision blocked.",
          nextStepsForUser = listOf("Verify the primary endpoint and study population manually.")
        )
      )
    }

    val multiInterpQuant = input.quantitativeStatuses.any {
      it == QuantitativeFindingStatus.REQUIRES_SOURCE_RECONCILIATION ||
        it == QuantitativeFindingStatus.NOT_ASSESSABLE
    }
    if (multiInterpQuant) {
      reasons.add(
        AbstentionReason(
          trigger = AbstentionTrigger.MULTI_INTERPRETATION_STATISTICAL_RESULT,
          whatIsMissing = "Unambiguous estimator scale/specification for one or more statistical results.",
          whyItMatters = "Discrepancies may reflect unreported covariates, bootstrap CIs, or rounding rather than mathematical error.",
          blockedConclusion = "Promotion of statistical discrepancy to confirmed error / verified verdict blocked.",
          nextStepsForUser = listOf("Cross-check regression model scale, CI method, and supplement tables.")
        )
      )
    }

    val materialSupplementOrCoverageGap = input.omittedPages.isNotEmpty() ||
      input.extractionCapApplied ||
      input.claimCapApplied ||
      input.claimsSkipped > 0 ||
      input.readiness.supplementStatus == SupplementStatus.ABSENT ||
      !input.readiness.referencesSeparated ||
      input.readiness.lowTextPageCount > 0
    if (materialSupplementOrCoverageGap) {
      reasons.add(
        AbstentionReason(
          trigger = AbstentionTrigger.CAPPED_MANUSCRIPT_COVERAGE,
          whatIsMissing = buildList {
            if (input.omittedPages.isNotEmpty()) add("${input.omittedPages.size} omitted pages")
            if (input.claimsSkipped > 0 || input.claimCapApplied) add("${input.claimsSkipped} skipped claims")
            if (input.readiness.supplementStatus == SupplementStatus.ABSENT) add("referenced supplementary material absent")
            if (!input.readiness.referencesSeparated) add("references boundary unclear")
            if (input.readiness.lowTextPageCount > 0) add("${input.readiness.lowTextPageCount} sparse/low-text pages")
          }.joinToString(", ").ifBlank { "Full manuscript coverage" },
          whyItMatters = "Truncated pages, absent supplements, or unseparated references can hide primary limitations, errata, or sensitivity models.",
          blockedConclusion = "Claim of a complete verified audit is blocked.",
          nextStepsForUser = listOf("Supply complete manuscript, attachments/supplements, or inspect omitted sections separately.")
        )
      )
    }

    if (input.unexpectedProviderFallback) {
      reasons.add(
        AbstentionReason(
          trigger = AbstentionTrigger.UNCERTAIN_PROVIDER_OR_MODEL_FALLBACK,
          whatIsMissing = "Deterministic confirmation of authorized AI provider/model execution (${input.providerRoute}).",
          whyItMatters = "Silent cross-provider or vision-dropping fallback invalidates expected inference guarantees.",
          blockedConclusion = "Verified verdict blocked due to uncertain model/provider fallback.",
          nextStepsForUser = listOf("Re-run with an explicitly authorized provider route and inspect fallback history.")
        )
      )
    }

    val domain = input.domainAppraisal
    if (domain == null ||
      domain.domain == AppraisalDomain.DESIGN_UNCERTAIN ||
      domain.restrictsVerdictDueToUncertainDesign ||
      domain.rubricCriteria.isEmpty() ||
      disagreements.any { it.unresolved }
    ) {
      reasons.add(
        AbstentionReason(
          trigger = AbstentionTrigger.MISSING_DOMAIN_RUBRIC_OR_DESIGN_UNCERTAIN,
          whatIsMissing = if (disagreements.any { it.unresolved }) {
            "Consensus across independent passes (${disagreements.size} unresolved disagreement(s))."
          } else {
            "Confirmed study design classification and applied domain methodological rubric."
          },
          whyItMatters = "A weighted score cannot substitute for design-specific bias appraisal (RoB 2, ROBINS-I, QUADAS-2, etc.).",
          blockedConclusion = "Verified verdict blocked; output restricted to provisional appraisal.",
          nextStepsForUser = listOf("Confirm study design or resolve inter-pass disagreements manually.")
        )
      )
    }

    val hardBlock = reasons.any {
      it.trigger == AbstentionTrigger.PDF_OR_CONTENT_CHANGED_AFTER_CONSENT ||
        input.readiness.readiness == DocumentReadiness.EXTRACTION_FAILURE ||
        input.readiness.readiness == DocumentReadiness.UNSUPPORTED_FORMAT
    }
    val primary = reasons.firstOrNull()
    return AbstentionResult(
      shouldAbstainFromVerifiedVerdict = reasons.isNotEmpty(),
      hardBlockAllVerdicts = hardBlock,
      triggeredReasons = reasons,
      primaryWhatIsMissing = primary?.whatIsMissing.orEmpty(),
      primaryWhyItMatters = primary?.whyItMatters.orEmpty(),
      primaryBlockedConclusion = primary?.blockedConclusion.orEmpty(),
      combinedNextSteps = reasons.flatMap { it.nextStepsForUser }.distinct()
    )
  }
}
