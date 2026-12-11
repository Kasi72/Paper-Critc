"use strict";

const { sha256Hex } = require("./attestationSigner");

const HEX64_REGEX = /^[0-9a-fA-F]{64}$/;
const CONSENT_PATH_REGEX = /^users\/([a-zA-Z0-9_-]{1,128})\/consent_records\/([a-zA-Z0-9_-]{1,128})$/;
const ALLOWED_CONSENT_PURPOSES = new Set([
  "SERVER_REFEREE_ANALYSIS",
  "SERVER_ATTESTATION_REVALIDATION",
  "CLINICAL_EVIDENCE_SCREENING",
]);
const ALLOWED_REVIEW_MODES = new Set([
  "POST_PUBLICATION_APPRAISAL",
  "JOURNAL_REFEREE",
  "CLINICAL_EVIDENCE_APPRAISAL",
]);

function makeCodedError(code, detail) {
  const err = new Error(detail ? `${code}: ${detail}` : code);
  err.code = code;
  return err;
}

function toMillis(ts) {
  if (ts == null) return 0;
  if (typeof ts === "number") return ts;
  if (typeof ts.toMillis === "function") return ts.toMillis();
  if (ts instanceof Date) return ts.getTime();
  if (typeof ts === "string") {
    const parsed = Date.parse(ts);
    return Number.isNaN(parsed) ? 0 : parsed;
  }
  return 0;
}

/**
 * Canonical consent serialization format:
 * - `paper_critic_consent_v1` when no supplement artifact is bound (byte-for-byte legacy parity)
 * - `paper_critic_consent_v2` when `supplementSha256` is non-empty
 * Mode-bound and operation-bound: includes `reviewMode` and `purpose` so a consent granted for
 * POST_PUBLICATION_APPRAISAL can never be replayed for CLINICAL_EVIDENCE_APPRAISAL or JOURNAL_REFEREE.
 * Must match Android Kotlin `ReviewRepository.buildCanonicalConsentPayload` byte-for-byte.
 */
function buildCanonicalConsentPayload({
  userId,
  uploadId,
  manuscriptUploadPath,
  manuscriptSha256,
  replicationCodeSha256 = "",
  pdfVisionDigestSha256 = "",
  supplementSha256 = "",
  reviewMode = "POST_PUBLICATION_APPRAISAL",
  purpose,
  providerRoute,
  modelId,
  policyVersion,
  termsVersion,
  approvedAtMs,
}) {
  const normalizedSupp = String(supplementSha256 || "").trim().toLowerCase();
  const lines = [
    normalizedSupp ? "paper_critic_consent_v2" : "paper_critic_consent_v1",
    `userId=${String(userId || "").trim()}`,
    `uploadId=${String(uploadId || "").trim()}`,
    `manuscriptUploadPath=${String(manuscriptUploadPath || "").trim()}`,
    `manuscriptSha256=${String(manuscriptSha256 || "").trim().toLowerCase()}`,
    `replicationCodeSha256=${String(replicationCodeSha256 || "").trim().toLowerCase()}`,
    `pdfVisionDigestSha256=${String(pdfVisionDigestSha256 || "").trim().toLowerCase()}`,
  ];
  if (normalizedSupp) {
    lines.push(`supplementSha256=${normalizedSupp}`);
  }
  lines.push(
    `reviewMode=${String(reviewMode || "POST_PUBLICATION_APPRAISAL").trim()}`,
    `purpose=${String(purpose || "").trim()}`,
    `providerRoute=${String(providerRoute || "").trim()}`,
    `modelId=${String(modelId || "").trim()}`,
    `policyVersion=${String(policyVersion || "").trim()}`,
    `termsVersion=${String(termsVersion || "").trim()}`,
    `approvedAtMs=${Number(approvedAtMs || 0)}`
  );
  return lines.join("\n");
}

function computeCanonicalConsentDigest(record) {
  return sha256Hex(buildCanonicalConsentPayload(record));
}

/**
 * Transactionally retrieves `job.consentRecordPath`, validates strict owner/upload/digest/mode/policy
 * bindings, recomputes the canonical consent SHA-256 digest server-side, and verifies exact
 * equality with both `record.canonicalConsentDigestSha256` and `job.consentDigestAtApproval`.
 * Fails closed (`CONSENT_VERIFICATION_FAILED`) on missing, cross-user, mode-mismatched, stale, or forged records.
 */
async function retrieveAndVerifyConsentRecord({
  store,
  userId,
  job,
  expectedUploadId,
  expectedManuscriptSha256,
  expectedReplicationCodeSha256 = "",
  expectedPdfVisionDigestSha256 = "",
  expectedSupplementSha256 = "",
  expectedManuscriptObjectGeneration = 0,
  nowMs = Date.now(),
  maxConsentAgeMs = 24 * 60 * 60 * 1000,
}) {
  const consentPath = String(job.consentRecordPath || "").trim();
  const match = CONSENT_PATH_REGEX.exec(consentPath);
  if (!match || match[1] !== userId || consentPath.includes("..")) {
    throw makeCodedError("CONSENT_VERIFICATION_FAILED", "Missing or unauthorized consentRecordPath");
  }
  const consentId = match[2];

  const record = await store.runTransaction(async (tx) => tx.get(consentPath));
  if (!record || typeof record !== "object") {
    throw makeCodedError("CONSENT_VERIFICATION_FAILED", "Referenced canonical consent record does not exist");
  }
  if (record.userId !== userId || record.consentId !== consentId) {
    throw makeCodedError("CONSENT_VERIFICATION_FAILED", "Consent record userId or consentId mismatch");
  }
  if (record.uploadId !== expectedUploadId || record.manuscriptUploadPath !== job.manuscriptUploadPath) {
    throw makeCodedError("CONSENT_VERIFICATION_FAILED", "Consent record is not bound to the job manuscriptUploadPath");
  }
  if (String(record.manuscriptSha256 || "").toLowerCase() !== String(expectedManuscriptSha256 || "").toLowerCase()) {
    throw makeCodedError("CONSENT_VERIFICATION_FAILED", "Consent record manuscriptSha256 disagrees with verified manuscript");
  }
  if (
    expectedManuscriptObjectGeneration > 0 &&
    record.manuscriptObjectGeneration !== undefined &&
    Number(record.manuscriptObjectGeneration || 0) > 0 &&
    Number(record.manuscriptObjectGeneration) !== Number(expectedManuscriptObjectGeneration)
  ) {
    throw makeCodedError(
      "CONSENT_VERIFICATION_FAILED",
      "Consent record manuscriptObjectGeneration disagrees with verified private object generation"
    );
  }
  const normalizedJobCodeSha = String(job.replicationCodeSha256 || "").trim().toLowerCase();
  const normalizedRecCodeSha = String(record.replicationCodeSha256 || "").trim().toLowerCase();
  if (normalizedJobCodeSha && normalizedRecCodeSha !== normalizedJobCodeSha) {
    throw makeCodedError("CONSENT_VERIFICATION_FAILED", "Consent record replicationCodeSha256 mismatch");
  }
  if (
    normalizedRecCodeSha &&
    expectedReplicationCodeSha256 &&
    normalizedRecCodeSha !== String(expectedReplicationCodeSha256).toLowerCase()
  ) {
    throw makeCodedError("CONSENT_VERIFICATION_FAILED", "Consent record replicationCodeSha256 disagrees with verified code");
  }
  const normalizedJobVisionSha = String(job.pdfVisionDigestSha256 || "").trim().toLowerCase();
  const normalizedRecVisionSha = String(record.pdfVisionDigestSha256 || "").trim().toLowerCase();
  if (normalizedJobVisionSha && normalizedRecVisionSha !== normalizedJobVisionSha) {
    throw makeCodedError("CONSENT_VERIFICATION_FAILED", "Consent record pdfVisionDigestSha256 mismatch");
  }
  if (
    normalizedRecVisionSha &&
    expectedPdfVisionDigestSha256 &&
    normalizedRecVisionSha !== String(expectedPdfVisionDigestSha256).toLowerCase()
  ) {
    throw makeCodedError("CONSENT_VERIFICATION_FAILED", "Consent record pdfVisionDigestSha256 disagrees with verified PDF vision digest");
  }
  const normalizedJobSuppSha = String(job.supplementSha256 || "").trim().toLowerCase();
  const normalizedRecSuppSha = String(record.supplementSha256 || "").trim().toLowerCase();
  if (normalizedJobSuppSha && normalizedRecSuppSha !== normalizedJobSuppSha) {
    throw makeCodedError("CONSENT_VERIFICATION_FAILED", "Consent record supplementSha256 mismatch");
  }
  if (
    normalizedRecSuppSha &&
    expectedSupplementSha256 &&
    normalizedRecSuppSha !== String(expectedSupplementSha256).toLowerCase()
  ) {
    throw makeCodedError("CONSENT_VERIFICATION_FAILED", "Consent record supplementSha256 disagrees with verified supplement");
  }

  const recordMode = String(record.reviewMode || "").trim();
  const jobMode = String(job.reviewMode || "").trim();
  if (!ALLOWED_REVIEW_MODES.has(recordMode) || recordMode !== jobMode) {
    throw makeCodedError(
      "CONSENT_VERIFICATION_FAILED",
      `Consent record reviewMode ('${recordMode}') does not match job.reviewMode ('${jobMode}')`
    );
  }

  const purpose = String(record.purpose || "").trim();
  if (!ALLOWED_CONSENT_PURPOSES.has(purpose)) {
    throw makeCodedError("CONSENT_VERIFICATION_FAILED", "Unsupported consent purpose");
  }
  for (const field of ["providerRoute", "modelId", "policyVersion", "termsVersion"]) {
    if (!String(record[field] || "").trim()) {
      throw makeCodedError("CONSENT_VERIFICATION_FAILED", `Consent record missing required field '${field}'`);
    }
  }

  if (jobMode === "CLINICAL_EVIDENCE_APPRAISAL") {
    if (purpose !== "CLINICAL_EVIDENCE_SCREENING" || String(record.policyVersion || "").trim() !== "clinical-privacy-v1") {
      throw makeCodedError(
        "CONSENT_VERIFICATION_FAILED",
        "CLINICAL_EVIDENCE_APPRAISAL requires explicit CLINICAL_EVIDENCE_SCREENING purpose and clinical-privacy-v1 policyVersion"
      );
    }
  }

  const approvedAtMs = Number(record.approvedAtMs);
  if (!Number.isInteger(approvedAtMs) || approvedAtMs <= 1700000000000) {
    throw makeCodedError("CONSENT_VERIFICATION_FAILED", "Consent record approvedAtMs is invalid");
  }
  if (approvedAtMs > nowMs + 60_000 || nowMs - approvedAtMs > maxConsentAgeMs) {
    throw makeCodedError("CONSENT_STALE", "Consent record approval timestamp is stale or future-dated");
  }
  const recordApprovedTs = toMillis(record.approvedAt);
  if (recordApprovedTs > 0 && Math.abs(recordApprovedTs - approvedAtMs) > 5_000) {
    throw makeCodedError("CONSENT_VERIFICATION_FAILED", "Consent approvedAt timestamp disagrees with approvedAtMs");
  }

  const declaredRecordDigest = String(record.canonicalConsentDigestSha256 || "").trim().toLowerCase();
  const jobConsentDigest = String(job.consentDigestAtApproval || "").trim().toLowerCase();
  if (!HEX64_REGEX.test(declaredRecordDigest) || !HEX64_REGEX.test(jobConsentDigest)) {
    throw makeCodedError("CONSENT_VERIFICATION_FAILED", "Consent digest is malformed");
  }

  const recomputedConsentDigest = computeCanonicalConsentDigest(record);
  if (recomputedConsentDigest !== declaredRecordDigest) {
    throw makeCodedError("CONSENT_VERIFICATION_FAILED", "Recomputed canonical consent digest disagrees with stored consent record");
  }
  if (recomputedConsentDigest !== jobConsentDigest) {
    throw makeCodedError("CONSENT_VERIFICATION_FAILED", "Recomputed canonical consent digest disagrees with job.consentDigestAtApproval");
  }

  return {
    consentRecord: record,
    consentRecordPath: consentPath,
    recomputedConsentDigest,
    consentVerified: true,
  };
}

module.exports = {
  buildCanonicalConsentPayload,
  computeCanonicalConsentDigest,
  retrieveAndVerifyConsentRecord,
  CONSENT_PATH_REGEX,
  ALLOWED_CONSENT_PURPOSES,
  ALLOWED_REVIEW_MODES,
};
