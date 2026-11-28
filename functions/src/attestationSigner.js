"use strict";

const crypto = require("node:crypto");

const ATTESTATION_ALGORITHM = "SHA256withECDSA";
const HEX64_REGEX = /^[0-9a-fA-F]{64}$/;

/**
 * Computes lowercase 64-char SHA-256 hex digest matching Kotlin TamperEvidentAuditLog.sha256Hex.
 * @param {string} input
 * @returns {string}
 */
function sha256Hex(input) {
  return crypto.createHash("sha256").update(String(input || ""), "utf8").digest("hex");
}

/**
 * Computes narrative checksum matching Kotlin ServerAttestation.computeNarrativeChecksum.
 */
function computeNarrativeChecksum({
  abstractSummary = "",
  blueTeamVerification = "",
  redTeamCritique = "",
  mathAuditReport = "",
  editorNote = "",
}) {
  const joined = [
    String(abstractSummary).trim(),
    String(blueTeamVerification).trim(),
    String(redTeamCritique).trim(),
    String(mathAuditReport).trim(),
    String(editorNote).trim(),
  ].join("\n---\n");
  return sha256Hex(joined);
}

/**
 * Canonical deterministic signing payload shared byte-for-byte with Kotlin
 * `ServerAttestation.canonicalSigningPayload()`.
 */
function buildCanonicalSigningPayload(fields) {
  const alg = String(fields.algorithm || ATTESTATION_ALGORITHM).trim();
  const lines = [
    "paper_critic_attestation_v2",
    `alg=${alg}`,
    `issuer=${String(fields.issuer || "").trim()}`,
    `keyId=${String(fields.keyId || "").trim()}`,
    `ownerUid=${String(fields.ownerUid || "").trim()}`,
    `jobId=${String(fields.jobId || "").trim()}`,
    `analysisId=${String(fields.analysisId || "").trim()}`,
    `manuscriptSha256=${String(fields.manuscriptSha256 || "").trim().toLowerCase()}`,
    `replicationCodeSha256=${String(fields.replicationCodeSha256 || "").trim().toLowerCase()}`,
    `pdfVisionDigestSha256=${String(fields.pdfVisionDigestSha256 || "").trim().toLowerCase()}`,
    `auditCommitment=${String(fields.auditCommitment || "").trim().toLowerCase()}`,
    `findingsChecksum=${String(fields.findingsChecksum || "").trim().toLowerCase()}`,
    `narrativeChecksum=${String(fields.narrativeChecksum || "").trim().toLowerCase()}`,
    `refereeDecision=${String(fields.refereeDecision || "").trim()}`,
    `verdict=${String(fields.verdict || "").trim()}`,
    `validationStatus=${String(fields.validationStatus || "").trim()}`,
    `schemaVersion=${Number(fields.schemaVersion || 5)}`,
    `attestedAtMs=${Number(fields.attestedAtMs || 0)}`,
    `expiresAtMs=${Number(fields.expiresAtMs || 0)}`,
  ];
  return lines.join("\n");
}

/**
 * Signs a canonical ServerAttestation payload using an ECDSA P-256 private key PEM.
 * Produces an ASN.1 DER hex signature directly verifiable by Android JCA `SHA256withECDSA`.
 */
function signAttestation(fields, privateKeyPem) {
  if (!privateKeyPem || typeof privateKeyPem !== "string" || !privateKeyPem.includes("PRIVATE KEY")) {
    throw new Error("ATTESTATION_KEY_UNCONFIGURED");
  }
  const normalized = {
    algorithm: ATTESTATION_ALGORITHM,
    issuer: String(fields.issuer || "").trim(),
    keyId: String(fields.keyId || "").trim(),
    ownerUid: String(fields.ownerUid || "").trim(),
    jobId: String(fields.jobId || "").trim(),
    analysisId: String(fields.analysisId || "").trim(),
    manuscriptSha256: String(fields.manuscriptSha256 || "").trim().toLowerCase(),
    replicationCodeSha256: String(fields.replicationCodeSha256 || "").trim().toLowerCase(),
    pdfVisionDigestSha256: String(fields.pdfVisionDigestSha256 || "").trim().toLowerCase(),
    auditCommitment: String(fields.auditCommitment || "").trim().toLowerCase(),
    findingsChecksum: String(fields.findingsChecksum || "").trim().toLowerCase(),
    narrativeChecksum: String(fields.narrativeChecksum || "").trim().toLowerCase(),
    refereeDecision: String(fields.refereeDecision || "").trim(),
    verdict: String(fields.verdict || "").trim(),
    validationStatus: String(fields.validationStatus || "").trim(),
    schemaVersion: Number(fields.schemaVersion || 5),
    attestedAtMs: Number(fields.attestedAtMs),
    expiresAtMs: Number(fields.expiresAtMs),
  };

  if (!normalized.issuer || !normalized.keyId || !normalized.ownerUid || !normalized.jobId || !normalized.analysisId) {
    throw new Error("ATTESTATION_MISSING_REQUIRED_BINDING");
  }
  if (!HEX64_REGEX.test(normalized.manuscriptSha256) || !HEX64_REGEX.test(normalized.auditCommitment)) {
    throw new Error("ATTESTATION_INVALID_DIGEST");
  }
  if (!["VERIFIED", "ADJUDICATED_WITH_CAVEATS"].includes(normalized.validationStatus)) {
    throw new Error("ATTESTATION_INVALID_VALIDATION_STATUS");
  }
  if (!(normalized.attestedAtMs > 0) || !(normalized.expiresAtMs > normalized.attestedAtMs)) {
    throw new Error("ATTESTATION_INVALID_TIMESTAMPS");
  }

  const canonical = buildCanonicalSigningPayload(normalized);
  const sigBuffer = crypto.sign("sha256", Buffer.from(canonical, "utf8"), privateKeyPem);
  return {
    ...normalized,
    signatureHex: sigBuffer.toString("hex"),
  };
}

/**
 * Verifies a ServerAttestation object against a pinned ECDSA P-256 public key (SPKI PEM or Base64)
 * and expected immutable review bindings.
 */
function verifyAttestation(attestation, expected, publicKeyPemOrBase64, nowMs = Date.now()) {
  if (!attestation || typeof attestation !== "object") return false;
  if (attestation.algorithm !== ATTESTATION_ALGORITHM) return false;
  if (!(attestation.attestedAtMs > 0) || !(attestation.expiresAtMs > attestation.attestedAtMs)) return false;
  if (nowMs > attestation.expiresAtMs) return false;
  if (!["VERIFIED", "ADJUDICATED_WITH_CAVEATS"].includes(attestation.validationStatus)) return false;

  const checkFields = [
    "ownerUid",
    "jobId",
    "analysisId",
    "manuscriptSha256",
    "replicationCodeSha256",
    "pdfVisionDigestSha256",
    "auditCommitment",
    "findingsChecksum",
    "narrativeChecksum",
    "refereeDecision",
    "verdict",
    "validationStatus",
  ];
  for (const field of checkFields) {
    if (expected && expected[field]) {
      const a = String(attestation[field] || "").trim().toLowerCase();
      const b = String(expected[field]).trim().toLowerCase();
      if (a !== b) return false;
    }
  }
  if (expected && expected.schemaVersion != null && Number(attestation.schemaVersion) !== Number(expected.schemaVersion)) {
    return false;
  }

  try {
    const pem = publicKeyPemOrBase64.includes("BEGIN PUBLIC KEY")
      ? publicKeyPemOrBase64
      : `-----BEGIN PUBLIC KEY-----\n${publicKeyPemOrBase64.replace(/\s+/g, "")}\n-----END PUBLIC KEY-----\n`;
    const canonical = buildCanonicalSigningPayload(attestation);
    const sigBuf = Buffer.from(String(attestation.signatureHex || ""), "hex");
    if (sigBuf.length < 60) return false;
    return crypto.verify("sha256", Buffer.from(canonical, "utf8"), pem, sigBuf);
  } catch {
    return false;
  }
}

/**
 * Exports X.509 SPKI Base64 public key string for pinning in Android AttestationKeyRegistry.
 */
function exportSpkiBase64FromPublicKey(publicKeyPem) {
  return String(publicKeyPem)
    .replace("-----BEGIN PUBLIC KEY-----", "")
    .replace("-----END PUBLIC KEY-----", "")
    .replace(/\s+/g, "");
}

/**
 * Builds a tamper-evident audit chain + commitment compatible with Kotlin TamperEvidentAuditLog.
 */
function buildServerAuditLog({ analysisId, manuscriptSha256, stageSummaries, timestampMs }) {
  const entries = [];
  let prevHash = "GENESIS";
  for (let i = 0; i < stageSummaries.length; i++) {
    const { stageCode, eventType, payloadSummary } = stageSummaries[i];
    const seq = i;
    const summaryStr = String(payloadSummary || "");
    const payloadSha256 = sha256Hex(summaryStr);
    const body = `${seq}|${stageCode}|${eventType}|${summaryStr}|${payloadSha256}|${prevHash}|${timestampMs}`;
    const entryHash = sha256Hex(body);
    entries.push({
      sequence: seq,
      stageCode,
      eventType,
      payloadSummary: summaryStr,
      payloadSha256,
      previousEntryHash: prevHash,
      entryHash,
      timestampMs,
    });
    prevHash = entryHash;
  }
  const commitment = sha256Hex(`COMMIT_V1|${prevHash}|${analysisId}|${manuscriptSha256}|${entries.length}`);
  return { entries, auditCommitment: commitment };
}

module.exports = {
  ATTESTATION_ALGORITHM,
  sha256Hex,
  computeNarrativeChecksum,
  buildCanonicalSigningPayload,
  signAttestation,
  verifyAttestation,
  exportSpkiBase64FromPublicKey,
  buildServerAuditLog,
};
