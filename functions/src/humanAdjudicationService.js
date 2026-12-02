"use strict";

const crypto = require("node:crypto");
const {
  sha256Hex,
  computeNarrativeChecksum,
  signAttestation,
} = require("./attestationSigner");
const {
  validateCanonicalReviewBeforeSigning,
} = require("./canonicalReviewValidator");
const {
  evaluateBlindedBenchmarkReport,
  ALLOWED_SCORE_STATUSES,
} = require("./medicalPsychiatryEngine");

const HEX64_REGEX = /^[0-9a-fA-F]{64}$/;
const SAFE_ID_REGEX = /^[a-zA-Z0-9._-]{3,128}$/;
const DOUBLE_REVIEW_MANDATORY_MODES = new Set([
  "JOURNAL_REFEREE",
  "CLINICAL_EVIDENCE_APPRAISAL",
  "POST_PUBLICATION_APPRAISAL",
]);
const HUMAN_QUORUM_POLICY_VERSION = "human-quorum-policy-v2";
const RATE_LIMIT_WINDOW_MS = 60 * 60 * 1000;
const RATE_LIMIT_MAX_REQUESTS_PER_HOUR = 30;
const EDITOR_ASSIGN_RATE_LIMIT_MAX_PER_HOUR = 25;
const EDITOR_ASSIGN_ANOMALY_VOLUME_THRESHOLD = 15;
const PER_REVIEW_MAX_ASSIGNMENTS = 20;
const PER_FINDING_MAX_SWAPS = 4;
const MIN_SESSION_TTL_MS = 15 * 60 * 1000; // 15 minutes
const MAX_SESSION_TTL_MS = 72 * 60 * 60 * 1000; // 72 hours
const DEFAULT_SESSION_TTL_MS = 60 * 60 * 1000; // 1 hour

function makeAdjudicationError(code, detail, httpStatus = 400) {
  const err = new Error(detail ? `${code}: ${detail}` : code);
  err.code = code;
  err.httpStatus = httpStatus;
  return err;
}

/**
 * Matches Android `HumanAdjudicationWorkflowEngine.computeHumanAttestationHash` byte-for-byte.
 */
function computeHumanAttestationHash({
  findingId,
  primaryReviewerId,
  secondReviewerId = "",
  rationale,
  approvedAtMs,
  revisionVersion,
  priorVersionHash,
}) {
  const payload = [
    "paper_critic_human_attestation_v1",
    `findingId=${findingId}`,
    `primaryReviewerId=${primaryReviewerId}`,
    `secondReviewerId=${secondReviewerId || ""}`,
    `revisionVersion=${revisionVersion}`,
    `priorVersionHash=${priorVersionHash}`,
    `approvedAtMs=${approvedAtMs}`,
    `rationale=${String(rationale || "").trim()}`,
  ].join("\n");
  return sha256Hex(payload);
}

const REVIEWER_GOVERNANCE_RETENTION_POLICY_ID = "reviewer-governance-retention-v1";
const REVIEWER_GOVERNANCE_RETENTION_DAYS = 365;
const REVIEWER_GOVERNANCE_RETENTION_MS = REVIEWER_GOVERNANCE_RETENTION_DAYS * 24 * 60 * 60 * 1000;
const REVIEWER_ANONYMITY_POLICY = "DOUBLE_BLIND_OPAQUE_PER_ADJUDICATION_POST_PUBLICATION_PRESERVED";

/**
 * Generates an opaque, cryptographically random, non-correlatable tag for a single adjudication
 * or session event. Never derived from reviewerUid, reviewId, or role so owners cannot link a
 * reviewer across findings, revisions, appeals, or role changes.
 */
function generateOpaqueAdjudicationTag() {
  return `ADJ-TAG-${crypto.randomBytes(8).toString("hex")}`;
}

function computeReviewerPseudonym() {
  return generateOpaqueAdjudicationTag();
}

function sanitizeOwnerVisibleRationale(rawRationale, reviewerUids = []) {
  let text = String(rawRationale || "").trim();
  // Scrub any email-like strings from owner-facing rationale first
  text = text.replace(/[a-zA-Z0-9._%+-]+@[a-zA-Z0-9.-]+\.[a-zA-Z]{2,}/g, "[REDACTED-CONTACT]");
  for (const uid of reviewerUids) {
    const cleanUid = String(uid || "").trim();
    if (!cleanUid || cleanUid.length < 3) continue;
    const escaped = cleanUid.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
    text = text.replace(new RegExp(escaped, "gi"), "[REDACTED-REVIEWER]");
  }
  return text;
}

function validateVerifiedReviewerDoc(reviewerDoc, reviewerUid, roleLabel) {
  if (!reviewerDoc || typeof reviewerDoc !== "object") {
    throw makeAdjudicationError(
      "REVIEWER_NOT_REGISTERED",
      `${roleLabel} (${reviewerUid}) does not have a server-verified expert_reviewers credential record`,
      403
    );
  }
  if (reviewerDoc.qualificationsVerified !== true) {
    throw makeAdjudicationError(
      "REVIEWER_UNQUALIFIED",
      `${roleLabel} (${reviewerUid}) qualificationsVerified is not true`,
      403
    );
  }
  if (
    reviewerDoc.conflictOfInterestDeclared !== true ||
    reviewerDoc.hasDisqualifyingConflictOfInterest === true
  ) {
    throw makeAdjudicationError(
      "REVIEWER_COI_DISQUALIFIED",
      `${roleLabel} (${reviewerUid}) lacks a clean conflict-of-interest declaration`,
      403
    );
  }
  if (
    !String(reviewerDoc.specialty || "").trim() ||
    !String(reviewerDoc.coiDisclosureStatement || "").trim()
  ) {
    throw makeAdjudicationError(
      "REVIEWER_CREDENTIAL_INCOMPLETE",
      `${roleLabel} (${reviewerUid}) is missing specialty or coiDisclosureStatement`,
      403
    );
  }
}

function validateReviewerDomainCompatibility(reviewerDoc, requiredDomain, reviewerUid, roleLabel = "Reviewer") {
  const cleanRequired = String(requiredDomain || "").trim().toLowerCase();
  if (!cleanRequired || cleanRequired === "general" || cleanRequired === "unspecified") {
    return;
  }
  const specialty = String(reviewerDoc?.specialty || "").trim().toLowerCase();
  const allowedDomains = Array.isArray(reviewerDoc?.domains)
    ? reviewerDoc.domains.map((d) => String(d || "").trim().toLowerCase())
    : [];
  const medicalKeywords = ["psych", "med", "clin", "biostat", "epidem", "neuro", "pharma"];
  const isMedicalRequired = medicalKeywords.some((k) => cleanRequired.includes(k));
  const isMedicalReviewer =
    medicalKeywords.some((k) => specialty.includes(k)) ||
    allowedDomains.some((d) => medicalKeywords.some((k) => d.includes(k)));
  const exactOrSubstringMatch =
    specialty.includes(cleanRequired) ||
    cleanRequired.includes(specialty) ||
    allowedDomains.includes(cleanRequired) ||
    (isMedicalRequired && isMedicalReviewer);
  if (!exactOrSubstringMatch) {
    throw makeAdjudicationError(
      "REVIEWER_SPECIALTY_MISMATCH",
      `${roleLabel} (${reviewerUid}) specialty '${reviewerDoc?.specialty}' is incompatible with manuscript domain '${requiredDomain}'`,
      403
    );
  }
}

async function recordAdjudicationAuditEvent({
  store,
  ownerUid = "",
  actorUid = "",
  reviewId = "",
  findingId = "",
  sessionId = "",
  eventType,
  outcome,
  code = "",
  detail = "",
  policyDecision = null,
  nowMs = Date.now(),
}) {
  if (!store || typeof store.runTransaction !== "function") return null;
  const randomSuffix = crypto.randomBytes(6).toString("hex");
  const eventId = `evt_${nowMs}_${randomSuffix}`;
  const cleanOwner = String(ownerUid || "").trim() || null;
  const cleanActor = String(actorUid || "").trim() || null;
  const cleanReviewId = String(reviewId || "").trim() || null;
  const actorOpaqueTag = cleanActor ? generateOpaqueAdjudicationTag() : null;
  const eventDoc = {
    eventId,
    ownerUid: cleanOwner,
    actorUid: cleanActor,
    actorOpaqueTag,
    reviewId: cleanReviewId,
    findingId: String(findingId || "").trim() || null,
    sessionId: String(sessionId || "").trim() || null,
    eventType: String(eventType || "ADJUDICATION_EVENT"),
    outcome: String(outcome || "RECORDED"),
    code: String(code || ""),
    detail: String(detail || "").slice(0, 500),
    policyDecision: policyDecision || null,
    policyVersion: HUMAN_QUORUM_POLICY_VERSION,
    anonymityPolicy: REVIEWER_ANONYMITY_POLICY,
    createdAt: new Date(nowMs),
    atMs: nowMs,
  };
  // Owner-facing audit event strictly omits actorUid and any actorPseudonym to prevent cross-event correlation
  const redactedOwnerEventDoc = {
    eventId,
    ownerUid: cleanOwner,
    reviewId: cleanReviewId,
    findingId: String(findingId || "").trim() || null,
    eventType: String(eventType || "ADJUDICATION_EVENT"),
    outcome: String(outcome || "RECORDED"),
    code: String(code || ""),
    detail: sanitizeOwnerVisibleRationale(String(detail || "").slice(0, 500), [cleanActor]),
    policyDecision: policyDecision || null,
    policyVersion: HUMAN_QUORUM_POLICY_VERSION,
    anonymityPolicy: REVIEWER_ANONYMITY_POLICY,
    createdAt: new Date(nowMs),
    atMs: nowMs,
  };
  try {
    await store.runTransaction(async (tx) => {
      tx.set(`security_audit_events/${eventId}`, eventDoc);
      if (cleanOwner && SAFE_ID_REGEX.test(cleanOwner)) {
        tx.set(`users/${cleanOwner}/adjudication_audit_events/${eventId}`, redactedOwnerEventDoc);
      }
    });
  } catch {
    // Best-effort secondary security telemetry write
  }
  return eventDoc;
}

/**
 * Resolves double-review quorum policy strictly from server state (`priorReview.reviewMode` and
 * `internal_pilot_allowlist/{ownerUid}`). Client flags can NEVER weaken double review.
 */
async function resolveServerQuorumPolicy({ tx, ownerUid, reviewMode, nowMs = Date.now() }) {
  const normalizedMode = String(reviewMode || "").trim();
  if (DOUBLE_REVIEW_MANDATORY_MODES.has(normalizedMode) || normalizedMode !== "INTERNAL_PILOT") {
    return {
      requireDoubleReview: true,
      doubleReviewRequiredReason: "RESTRICTED_CLINICAL_OR_PUBLICATION_MODE",
      pilotRestricted: false,
      pilotVisibility: "STANDARD",
      policyVersion: HUMAN_QUORUM_POLICY_VERSION,
      evaluatedMode: normalizedMode || "UNSPECIFIED",
    };
  }

  const pilotDoc = await tx.get(`internal_pilot_allowlist/${ownerUid}`);
  const expiresAtMs = Number(
    pilotDoc?.expiresAtMs ||
      (pilotDoc?.expiresAt instanceof Date ? pilotDoc.expiresAt.getTime() : 0) ||
      0
  );
  const pilotActive =
    pilotDoc &&
    pilotDoc.active === true &&
    pilotDoc.singleReviewAllowed === true &&
    (expiresAtMs === 0 || expiresAtMs > nowMs);

  if (!pilotActive) {
    throw makeAdjudicationError(
      "INTERNAL_PILOT_NOT_ALLOWLISTED",
      `INTERNAL_PILOT single-review policy requires an active server internal_pilot_allowlist/${ownerUid} record`,
      403
    );
  }

  return {
    requireDoubleReview: false,
    doubleReviewRequiredReason: "INTERNAL_PILOT_ALLOWLISTED_SINGLE_REVIEW",
    pilotRestricted: true,
    pilotVisibility: "INTERNAL_PILOT_ONLY",
    policyVersion: HUMAN_QUORUM_POLICY_VERSION,
    evaluatedMode: "INTERNAL_PILOT",
  };
}

/**
 * Issues a single-use, time-bounded server reviewer session bound to `(ownerUid, reviewId, findingId, reviewerUid, role)`.
 * Validates reviewer credentials, COI status, domain/specialty compatibility, and independence from the manuscript owner
 * and any existing primary reviewer on the same finding.
 */
async function issueReviewerSession({
  store,
  ownerUid,
  reviewId,
  findingId,
  reviewerUid,
  role,
  issuedByUid,
  requiredDomain = "",
  ttlMs = 3600 * 1000,
  nowMs = Date.now(),
}) {
  const cleanOwnerUid = String(ownerUid || "").trim();
  const cleanReviewId = String(reviewId || "").trim();
  const cleanFindingId = String(findingId || "").trim();
  const cleanReviewerUid = String(reviewerUid || "").trim();
  const cleanRole = String(role || "").trim().toUpperCase();
  const cleanIssuerUid = String(issuedByUid || "").trim();

  if (
    !SAFE_ID_REGEX.test(cleanOwnerUid) ||
    !SAFE_ID_REGEX.test(cleanReviewId) ||
    !cleanFindingId ||
    !SAFE_ID_REGEX.test(cleanReviewerUid)
  ) {
    throw makeAdjudicationError(
      "INVALID_SESSION_PARAMETERS",
      "ownerUid, reviewId, findingId, and reviewerUid are required",
      400
    );
  }
  if (!["PRIMARY", "SECONDARY"].includes(cleanRole)) {
    throw makeAdjudicationError("INVALID_REVIEWER_ROLE", "role must be PRIMARY or SECONDARY", 400);
  }
  if (cleanReviewerUid === cleanOwnerUid) {
    throw makeAdjudicationError(
      "REVIEWER_INDEPENDENCE_VIOLATION",
      "Manuscript owner cannot be issued a human adjudication reviewer session",
      403
    );
  }

  return store.runTransaction(async (tx) => {
    const reviewerDoc = await tx.get(`expert_reviewers/${cleanReviewerUid}`);
    validateVerifiedReviewerDoc(reviewerDoc, cleanReviewerUid, `${cleanRole} reviewer`);

    const reviewPath = `users/${cleanOwnerUid}/reviews/${cleanReviewId}`;
    const reviewDoc = await tx.get(reviewPath);
    if (!reviewDoc || reviewDoc.userId !== cleanOwnerUid) {
      throw makeAdjudicationError("REVIEW_NOT_FOUND", `Review ${reviewPath} not found`, 404);
    }

    let manifestDomain = String(requiredDomain || "").trim();
    if (!manifestDomain && reviewDoc.analysisManifestJson) {
      try {
        const parsedManifest = JSON.parse(String(reviewDoc.analysisManifestJson || "{}"));
        manifestDomain = String(parsedManifest.domain || "").trim();
      } catch {
        manifestDomain = "";
      }
    }
    if (manifestDomain) {
      validateReviewerDomainCompatibility(reviewerDoc, manifestDomain, cleanReviewerUid, `${cleanRole} reviewer`);
    }

    let findings = [];
    try {
      findings = JSON.parse(String(reviewDoc.structuredFindingsJson || "[]"));
    } catch {
      findings = [];
    }
    if (!Array.isArray(findings) || !findings.some((f) => f && f.id === cleanFindingId)) {
      throw makeAdjudicationError(
        "FINDING_NOT_FOUND",
        `Finding '${cleanFindingId}' not found in review '${cleanReviewId}'`,
        404
      );
    }

    const nextRevisionNumber = Number(reviewDoc.revisionNumber || 1) + 1;
    const defaultAdjId = `adj_${cleanFindingId}_v${nextRevisionNumber}`;
    const existingAdjudication = await tx.get(`${reviewPath}/human_adjudications/${defaultAdjId}`);
    if (
      cleanRole === "SECONDARY" &&
      existingAdjudication &&
      existingAdjudication.primaryReviewerUid &&
      String(existingAdjudication.primaryReviewerUid) === cleanReviewerUid
    ) {
      throw makeAdjudicationError(
        "REVIEWER_INDEPENDENCE_VIOLATION",
        "Secondary reviewer session cannot be issued to the same individual as the primary reviewer",
        403
      );
    }

    const resolvedTtlMs = ttlMs === undefined || ttlMs === null ? DEFAULT_SESSION_TTL_MS : Number(ttlMs);
    if (!Number.isFinite(resolvedTtlMs) || resolvedTtlMs < MIN_SESSION_TTL_MS || resolvedTtlMs > MAX_SESSION_TTL_MS) {
      throw makeAdjudicationError(
        "INVALID_ASSIGNMENT_TTL",
        `ttlMs must be between ${MIN_SESSION_TTL_MS}ms (15m) and ${MAX_SESSION_TTL_MS}ms (72h)`,
        400
      );
    }

    const sessionId = `rsess_${crypto.randomBytes(12).toString("hex")}`;
    const sessionNonce = crypto.randomBytes(16).toString("hex");
    const expiresAtMs = nowMs + resolvedTtlMs;
    const sessionPath = `${reviewPath}/reviewer_sessions/${sessionId}`;
    const reviewerPseudonym = generateOpaqueAdjudicationTag();

    const sessionRecord = {
      sessionId,
      ownerUid: cleanOwnerUid,
      reviewId: cleanReviewId,
      findingId: cleanFindingId,
      reviewerUid: cleanReviewerUid,
      reviewerPseudonym,
      anonymityPolicy: REVIEWER_ANONYMITY_POLICY,
      role: cleanRole,
      requiredDomain: manifestDomain || "general",
      issuedByUid: cleanIssuerUid || "server-admin",
      nonce: sessionNonce,
      issuedAtMs: nowMs,
      expiresAtMs,
      used: false,
      usedAtMs: null,
      revoked: false,
      revokedAtMs: null,
      createdAt: new Date(nowMs),
      expiresAt: new Date(expiresAtMs),
    };

    tx.set(sessionPath, sessionRecord);
    return {
      sessionId,
      sessionPath,
      nonce: sessionNonce,
      expiresAtMs,
      reviewerPseudonym,
      sessionRecord,
    };
  });
}

/**
 * Protected editor/admin reviewer-assignment workflow (`assignReviewerSession`):
 * - Requires verified Firebase Auth `authenticatedEditorUid` + Firebase App Check (`appCheckVerified === true`).
 * - Verifies `editor_admins/{authenticatedEditorUid}` in Firestore (`active === true && canAssignReviewers === true`).
 * - Enforces independence (`authenticatedEditorUid !== ownerUid` and `reviewerUid !== ownerUid`),
 *   per-editor hourly rate limiting, per-review assignment quotas, active-session uniqueness per
 *   `(reviewId, findingId, role)`, assignment idempotency, bounded TTL (15m..72h), explicit `assignmentReason`,
 *   automated anomaly alerting (`security_alerts/*`), reviewer credential/COI & domain compatibility, and audit logging.
 */
async function assignReviewerSession({
  store,
  authenticatedEditorUid,
  appCheckVerified = false,
  ownerUid,
  reviewId,
  findingId,
  reviewerUid,
  role,
  requiredDomain = "",
  assignmentReason = "",
  idempotencyKey = "",
  ttlMs = DEFAULT_SESSION_TTL_MS,
  nowMs = Date.now(),
}) {
  const cleanEditorUid = String(authenticatedEditorUid || "").trim();
  const cleanOwnerUid = String(ownerUid || "").trim();
  const cleanReviewId = String(reviewId || "").trim();
  const cleanFindingId = String(findingId || "").trim();
  const cleanReviewerUid = String(reviewerUid || "").trim();
  const cleanRole = String(role || "").trim().toUpperCase();
  const cleanReason = String(assignmentReason || "").trim();
  const cleanIdemKey = String(idempotencyKey || "").trim();

  if (!cleanEditorUid) {
    throw makeAdjudicationError("UNAUTHENTICATED", "Verified editor Firebase Auth UID is required", 401);
  }
  if (appCheckVerified !== true) {
    throw makeAdjudicationError("APP_CHECK_REQUIRED", "Verified Firebase App Check token is required", 403);
  }
  if (!SAFE_ID_REGEX.test(cleanEditorUid)) {
    throw makeAdjudicationError("INVALID_EDITOR_UID", "Malformed editor UID", 400);
  }
  if (
    !SAFE_ID_REGEX.test(cleanOwnerUid) ||
    !SAFE_ID_REGEX.test(cleanReviewId) ||
    !cleanFindingId ||
    cleanFindingId.length > 128 ||
    !SAFE_ID_REGEX.test(cleanReviewerUid)
  ) {
    throw makeAdjudicationError(
      "INVALID_SESSION_PARAMETERS",
      "Valid ownerUid, reviewId, findingId, and reviewerUid are required",
      400
    );
  }
  if (!["PRIMARY", "SECONDARY"].includes(cleanRole)) {
    throw makeAdjudicationError("INVALID_REVIEWER_ROLE", "role must be PRIMARY or SECONDARY", 400);
  }
  if (cleanReason.length < 10 || cleanReason.length > 300) {
    throw makeAdjudicationError(
      "INVALID_ASSIGNMENT_REASON",
      "assignmentReason must be between 10 and 300 characters",
      400
    );
  }
  if (cleanIdemKey && !SAFE_ID_REGEX.test(cleanIdemKey)) {
    throw makeAdjudicationError("INVALID_IDEMPOTENCY_KEY", "Malformed assignment idempotencyKey", 400);
  }
  const resolvedTtlMs = ttlMs === undefined || ttlMs === null ? DEFAULT_SESSION_TTL_MS : Number(ttlMs);
  if (!Number.isFinite(resolvedTtlMs) || resolvedTtlMs < MIN_SESSION_TTL_MS || resolvedTtlMs > MAX_SESSION_TTL_MS) {
    throw makeAdjudicationError(
      "INVALID_ASSIGNMENT_TTL",
      `ttlMs must be between ${MIN_SESSION_TTL_MS}ms (15m) and ${MAX_SESSION_TTL_MS}ms (72h)`,
      400
    );
  }
  if (cleanEditorUid === cleanOwnerUid) {
    await recordAdjudicationAuditEvent({
      store,
      ownerUid: cleanOwnerUid,
      actorUid: cleanEditorUid,
      reviewId: cleanReviewId,
      findingId: cleanFindingId,
      eventType: "EDITOR_SELF_ASSIGNMENT_REJECTED",
      outcome: "REJECTED",
      code: "EDITOR_INDEPENDENCE_VIOLATION",
      detail: "Manuscript owner cannot act as assigning editor for their own manuscript",
      nowMs,
    });
    throw makeAdjudicationError(
      "EDITOR_INDEPENDENCE_VIOLATION",
      "Manuscript owner cannot assign reviewers to their own manuscript",
      403
    );
  }
  if (cleanReviewerUid === cleanOwnerUid) {
    throw makeAdjudicationError(
      "REVIEWER_INDEPENDENCE_VIOLATION",
      "Manuscript owner cannot be issued a human adjudication reviewer session",
      403
    );
  }

  const activeSlotId = `${cleanFindingId}_${cleanRole}`;
  const reviewPath = `users/${cleanOwnerUid}/reviews/${cleanReviewId}`;

  const issued = await store.runTransaction(async (tx) => {
    // ALL Firestore transaction reads MUST execute before any writes
    const editorDoc = await tx.get(`editor_admins/${cleanEditorUid}`);
    if (!editorDoc || editorDoc.active !== true || editorDoc.canAssignReviewers !== true) {
      throw makeAdjudicationError(
        "EDITOR_ROLE_REQUIRED",
        `Actor '${cleanEditorUid}' does not hold an active editor_admins assignment credential`,
        403
      );
    }

    const editorRatePath = `rate_limits/editor_assign_${cleanEditorUid}`;
    const editorRateDoc = await tx.get(editorRatePath);
    const windowStartMs =
      editorRateDoc && Number(editorRateDoc.windowStartMs || 0) > nowMs - RATE_LIMIT_WINDOW_MS
        ? Number(editorRateDoc.windowStartMs)
        : nowMs;
    const currentEditorCount =
      editorRateDoc && Number(editorRateDoc.windowStartMs || 0) === windowStartMs
        ? Number(editorRateDoc.count || 0)
        : 0;
    if (currentEditorCount >= EDITOR_ASSIGN_RATE_LIMIT_MAX_PER_HOUR) {
      throw makeAdjudicationError(
        "EDITOR_ASSIGNMENT_RATE_LIMIT_EXCEEDED",
        `Editor '${cleanEditorUid}' exceeded hourly assignment limit (${EDITOR_ASSIGN_RATE_LIMIT_MAX_PER_HOUR}/hr)`,
        429
      );
    }

    const idemPath = cleanIdemKey ? `${reviewPath}/assignment_idempotency/${cleanIdemKey}` : null;
    const existingIdem = idemPath ? await tx.get(idemPath) : null;
    if (existingIdem && existingIdem.responsePayload) {
      return {
        ...existingIdem.responsePayload,
        idempotentReplay: true,
      };
    }

    const quotaPath = `${reviewPath}/assignment_quotas/summary`;
    const quotaDoc = await tx.get(quotaPath);
    const totalAssignments = Number(quotaDoc?.totalAssignments || 0);
    const perFindingSwaps = { ...(quotaDoc?.perFindingSwaps || {}) };
    const currentFindingSwaps = Number(perFindingSwaps[cleanFindingId] || 0);
    if (totalAssignments >= PER_REVIEW_MAX_ASSIGNMENTS) {
      throw makeAdjudicationError(
        "REVIEW_ASSIGNMENT_QUOTA_EXCEEDED",
        `Review '${cleanReviewId}' reached maximum reviewer assignment quota (${PER_REVIEW_MAX_ASSIGNMENTS})`,
        429
      );
    }
    if (currentFindingSwaps >= PER_FINDING_MAX_SWAPS) {
      throw makeAdjudicationError(
        "FINDING_SWAP_QUOTA_EXCEEDED",
        `Finding '${cleanFindingId}' exceeded maximum reviewer reassignment quota (${PER_FINDING_MAX_SWAPS})`,
        429
      );
    }

    const activeSlotPath = `${reviewPath}/active_reviewer_slots/${activeSlotId}`;
    const activeSlotDoc = await tx.get(activeSlotPath);
    if (
      activeSlotDoc &&
      activeSlotDoc.active === true &&
      Number(activeSlotDoc.expiresAtMs || 0) > nowMs
    ) {
      throw makeAdjudicationError(
        "ACTIVE_SESSION_ALREADY_EXISTS",
        `An active ${cleanRole} reviewer session already exists for finding '${cleanFindingId}'; revoke or wait for expiration before reassigning`,
        409
      );
    }

    const reviewerDoc = await tx.get(`expert_reviewers/${cleanReviewerUid}`);
    validateVerifiedReviewerDoc(reviewerDoc, cleanReviewerUid, `${cleanRole} reviewer`);

    const reviewDoc = await tx.get(reviewPath);
    if (!reviewDoc || reviewDoc.userId !== cleanOwnerUid) {
      throw makeAdjudicationError("REVIEW_NOT_FOUND", `Review ${reviewPath} not found`, 404);
    }

    let manifestDomain = String(requiredDomain || "").trim();
    if (!manifestDomain && reviewDoc.analysisManifestJson) {
      try {
        const parsedManifest = JSON.parse(String(reviewDoc.analysisManifestJson || "{}"));
        manifestDomain = String(parsedManifest.domain || "").trim();
      } catch {
        manifestDomain = "";
      }
    }
    if (manifestDomain) {
      validateReviewerDomainCompatibility(reviewerDoc, manifestDomain, cleanReviewerUid, `${cleanRole} reviewer`);
    }

    let findings = [];
    try {
      findings = JSON.parse(String(reviewDoc.structuredFindingsJson || "[]"));
    } catch {
      findings = [];
    }
    if (!Array.isArray(findings) || !findings.some((f) => f && f.id === cleanFindingId)) {
      throw makeAdjudicationError(
        "FINDING_NOT_FOUND",
        `Finding '${cleanFindingId}' not found in review '${cleanReviewId}'`,
        404
      );
    }

    const nextRevisionNumber = Number(reviewDoc.revisionNumber || 1) + 1;
    const defaultAdjId = `adj_${cleanFindingId}_v${nextRevisionNumber}`;
    const existingAdjudication = await tx.get(`${reviewPath}/human_adjudications/${defaultAdjId}`);
    if (
      cleanRole === "SECONDARY" &&
      existingAdjudication &&
      existingAdjudication.primaryReviewerUid &&
      String(existingAdjudication.primaryReviewerUid) === cleanReviewerUid
    ) {
      throw makeAdjudicationError(
        "REVIEWER_INDEPENDENCE_VIOLATION",
        "Secondary reviewer session cannot be issued to the same individual as the primary reviewer",
        403
      );
    }

    // All reads complete — construct & commit writes atomically
    const sessionId = `rsess_${crypto.randomBytes(12).toString("hex")}`;
    const sessionNonce = crypto.randomBytes(16).toString("hex");
    const expiresAtMs = nowMs + resolvedTtlMs;
    const sessionPath = `${reviewPath}/reviewer_sessions/${sessionId}`;
    const reviewerPseudonym = generateOpaqueAdjudicationTag();

    const sessionRecord = {
      sessionId,
      ownerUid: cleanOwnerUid,
      reviewId: cleanReviewId,
      findingId: cleanFindingId,
      activeSlotId,
      reviewerUid: cleanReviewerUid,
      reviewerPseudonym,
      anonymityPolicy: REVIEWER_ANONYMITY_POLICY,
      role: cleanRole,
      requiredDomain: manifestDomain || "general",
      assignmentReason: cleanReason,
      issuedByUid: cleanEditorUid,
      nonce: sessionNonce,
      issuedAtMs: nowMs,
      expiresAtMs,
      used: false,
      usedAtMs: null,
      revoked: false,
      revokedAtMs: null,
      createdAt: new Date(nowMs),
      expiresAt: new Date(expiresAtMs),
    };

    const newEditorHourlyCount = currentEditorCount + 1;
    const alertsTriggered = [];

    tx.set(editorRatePath, {
      editorUid: cleanEditorUid,
      windowStartMs,
      count: newEditorHourlyCount,
      updatedAt: new Date(nowMs),
    });
    tx.set(quotaPath, {
      ownerUid: cleanOwnerUid,
      reviewId: cleanReviewId,
      totalAssignments: totalAssignments + 1,
      perFindingSwaps,
      updatedAt: new Date(nowMs),
    });
    tx.set(activeSlotPath, {
      slotId: activeSlotId,
      ownerUid: cleanOwnerUid,
      reviewId: cleanReviewId,
      findingId: cleanFindingId,
      role: cleanRole,
      sessionId,
      assignedByEditorUid: cleanEditorUid,
      active: true,
      expiresAtMs,
      updatedAt: new Date(nowMs),
    });
    tx.set(sessionPath, sessionRecord);

    if (newEditorHourlyCount >= EDITOR_ASSIGN_ANOMALY_VOLUME_THRESHOLD) {
      const volAlertId = `alert_vol_${cleanEditorUid}_${nowMs}_${crypto.randomBytes(4).toString("hex")}`;
      alertsTriggered.push("HIGH_EDITOR_ASSIGNMENT_VOLUME");
      tx.set(`security_alerts/${volAlertId}`, {
        alertId: volAlertId,
        alertType: "HIGH_EDITOR_ASSIGNMENT_VOLUME",
        severity: "HIGH",
        editorUid: cleanEditorUid,
        ownerUid: cleanOwnerUid,
        reviewId: cleanReviewId,
        findingId: cleanFindingId,
        hourlyCount: newEditorHourlyCount,
        threshold: EDITOR_ASSIGN_ANOMALY_VOLUME_THRESHOLD,
        createdAt: new Date(nowMs),
        atMs: nowMs,
      });
    }
    if (currentFindingSwaps >= 2) {
      const swapAlertId = `alert_swap_${cleanReviewId}_${cleanFindingId}_${nowMs}_${crypto.randomBytes(4).toString("hex")}`;
      alertsTriggered.push("REPEATED_REVIEWER_SWAPPING");
      tx.set(`security_alerts/${swapAlertId}`, {
        alertId: swapAlertId,
        alertType: "REPEATED_REVIEWER_SWAPPING",
        severity: "HIGH",
        editorUid: cleanEditorUid,
        ownerUid: cleanOwnerUid,
        reviewId: cleanReviewId,
        findingId: cleanFindingId,
        swapCount: currentFindingSwaps,
        createdAt: new Date(nowMs),
        atMs: nowMs,
      });
    }

    const issuedResponse = {
      sessionId,
      sessionPath,
      nonce: sessionNonce,
      expiresAtMs,
      reviewerPseudonym,
      assignmentReason: cleanReason,
      alertsTriggered,
      sessionRecord,
    };

    if (idemPath) {
      tx.set(idemPath, {
        idempotencyKey: cleanIdemKey,
        editorUid: cleanEditorUid,
        sessionId,
        recordedAtMs: nowMs,
        responsePayload: issuedResponse,
      });
    }

    return issuedResponse;
  });

  if (!issued.idempotentReplay) {
    await recordAdjudicationAuditEvent({
      store,
      ownerUid: cleanOwnerUid,
      actorUid: cleanEditorUid,
      reviewId: cleanReviewId,
      findingId: cleanFindingId,
      sessionId: issued.sessionId,
      eventType: "REVIEWER_SESSION_ASSIGNED",
      outcome: "ASSIGNED",
      code: "OK",
      detail: `Assigned ${cleanRole} reviewer slot for finding ${cleanFindingId}`,
      nowMs,
    });
  }

  return issued;
}

/**
 * Protected editor/admin revocation of an unused reviewer session (`revokeReviewerSession`).
 * Releases the active slot for `(findingId, role)` and records swap count for anomaly alerting.
 */
async function revokeReviewerSession({
  store,
  authenticatedEditorUid,
  appCheckVerified = false,
  ownerUid,
  reviewId,
  sessionId,
  reason = "Editorial reassignment or COI update",
  nowMs = Date.now(),
}) {
  const cleanEditorUid = String(authenticatedEditorUid || "").trim();
  const cleanOwnerUid = String(ownerUid || "").trim();
  const cleanReviewId = String(reviewId || "").trim();
  const cleanSessionId = String(sessionId || "").trim();
  const cleanReason = String(reason || "").trim();

  if (!cleanEditorUid) {
    throw makeAdjudicationError("UNAUTHENTICATED", "Verified editor Firebase Auth UID is required", 401);
  }
  if (appCheckVerified !== true) {
    throw makeAdjudicationError("APP_CHECK_REQUIRED", "Verified Firebase App Check token is required", 403);
  }
  if (
    !SAFE_ID_REGEX.test(cleanOwnerUid) ||
    !SAFE_ID_REGEX.test(cleanReviewId) ||
    !SAFE_ID_REGEX.test(cleanSessionId)
  ) {
    throw makeAdjudicationError("INVALID_REVOCATION_PARAMETERS", "Valid ownerUid, reviewId, and sessionId are required", 400);
  }
  if (cleanReason.length < 5 || cleanReason.length > 300) {
    throw makeAdjudicationError("INVALID_REVOCATION_REASON", "Revocation reason must be between 5 and 300 characters", 400);
  }

  const reviewPath = `users/${cleanOwnerUid}/reviews/${cleanReviewId}`;

  const result = await store.runTransaction(async (tx) => {
    const editorDoc = await tx.get(`editor_admins/${cleanEditorUid}`);
    if (!editorDoc || editorDoc.active !== true || editorDoc.canAssignReviewers !== true) {
      throw makeAdjudicationError(
        "EDITOR_ROLE_REQUIRED",
        `Actor '${cleanEditorUid}' does not hold an active editor_admins credential`,
        403
      );
    }
    const sessionPath = `${reviewPath}/reviewer_sessions/${cleanSessionId}`;
    const sessionDoc = await tx.get(sessionPath);
    if (!sessionDoc) {
      throw makeAdjudicationError("SESSION_NOT_FOUND", `Session '${cleanSessionId}' not found`, 404);
    }
    if (sessionDoc.used === true) {
      throw makeAdjudicationError("SESSION_ALREADY_CONSUMED", `Session '${cleanSessionId}' was already consumed`, 409);
    }
    if (sessionDoc.revoked === true) {
      return {
        sessionId: cleanSessionId,
        sessionPath,
        revoked: true,
        revokedAtMs: Number(sessionDoc.revokedAtMs || nowMs),
        alreadyRevoked: true,
      };
    }

    const slotId = sessionDoc.activeSlotId || `${sessionDoc.findingId}_${sessionDoc.role}`;
    const activeSlotPath = `${reviewPath}/active_reviewer_slots/${slotId}`;
    const activeSlotDoc = await tx.get(activeSlotPath);
    const quotaPath = `${reviewPath}/assignment_quotas/summary`;
    const quotaDoc = await tx.get(quotaPath);

    // All reads complete — commit revocation, release active slot, and increment swap counter
    tx.update(sessionPath, {
      revoked: true,
      revokedAtMs: nowMs,
      revokedByUid: cleanEditorUid,
      revocationReason: cleanReason,
    });
    if (activeSlotDoc && activeSlotDoc.sessionId === cleanSessionId) {
      tx.set(activeSlotPath, {
        ...activeSlotDoc,
        active: false,
        releasedAtMs: nowMs,
        releasedReason: "REVOKED",
        updatedAt: new Date(nowMs),
      });
    }
    const perFindingSwaps = { ...(quotaDoc?.perFindingSwaps || {}) };
    const nextSwapCount = Number(perFindingSwaps[sessionDoc.findingId] || 0) + 1;
    perFindingSwaps[sessionDoc.findingId] = nextSwapCount;
    tx.set(quotaPath, {
      ownerUid: cleanOwnerUid,
      reviewId: cleanReviewId,
      totalAssignments: Number(quotaDoc?.totalAssignments || 0),
      perFindingSwaps,
      updatedAt: new Date(nowMs),
    });

    if (nextSwapCount >= 2) {
      const swapAlertId = `alert_swap_${cleanReviewId}_${sessionDoc.findingId}_${nowMs}_${crypto.randomBytes(4).toString("hex")}`;
      tx.set(`security_alerts/${swapAlertId}`, {
        alertId: swapAlertId,
        alertType: "REPEATED_REVIEWER_SWAPPING",
        severity: "HIGH",
        editorUid: cleanEditorUid,
        ownerUid: cleanOwnerUid,
        reviewId: cleanReviewId,
        findingId: sessionDoc.findingId,
        swapCount: nextSwapCount,
        createdAt: new Date(nowMs),
        atMs: nowMs,
      });
    }

    return {
      sessionId: cleanSessionId,
      sessionPath,
      revoked: true,
      revokedAtMs: nowMs,
      findingSwapCount: nextSwapCount,
    };
  });

  await recordAdjudicationAuditEvent({
    store,
    ownerUid: cleanOwnerUid,
    actorUid: cleanEditorUid,
    reviewId: cleanReviewId,
    sessionId: cleanSessionId,
    eventType: "REVIEWER_SESSION_REVOKED",
    outcome: "REVOKED",
    code: "OK",
    detail: `Reviewer session revoked: ${cleanReason.slice(0, 160)}`,
    nowMs,
  });

  return result;
}

/**
 * Records an immutable superseding correction or appeal event for a finalized adjudication
 * without mutating or deleting the original `human_adjudications/{priorAdjudicationId}` record.
 */
async function submitAdjudicationAppealOrCorrection({
  store,
  authenticatedEditorUid,
  appCheckVerified = false,
  ownerUid,
  reviewId,
  priorAdjudicationId,
  findingId,
  appealReason,
  nowMs = Date.now(),
}) {
  const cleanEditorUid = String(authenticatedEditorUid || "").trim();
  const cleanOwnerUid = String(ownerUid || "").trim();
  const cleanReviewId = String(reviewId || "").trim();
  const cleanPriorAdjId = String(priorAdjudicationId || "").trim();
  const cleanFindingId = String(findingId || "").trim();
  const cleanReason = String(appealReason || "").trim();

  if (!cleanEditorUid) {
    throw makeAdjudicationError("UNAUTHENTICATED", "Verified editor Firebase Auth UID is required", 401);
  }
  if (appCheckVerified !== true) {
    throw makeAdjudicationError("APP_CHECK_REQUIRED", "Verified Firebase App Check token is required", 403);
  }
  if (cleanReason.length < 20) {
    throw makeAdjudicationError("INSUFFICIENT_APPEAL_REASON", "Appeal or correction rationale must be at least 20 characters", 400);
  }

  return store.runTransaction(async (tx) => {
    const editorDoc = await tx.get(`editor_admins/${cleanEditorUid}`);
    if (!editorDoc || editorDoc.active !== true || editorDoc.canAssignReviewers !== true) {
      throw makeAdjudicationError(
        "EDITOR_ROLE_REQUIRED",
        `Actor '${cleanEditorUid}' does not hold an active editor_admins credential`,
        403
      );
    }
    const reviewPath = `users/${cleanOwnerUid}/reviews/${cleanReviewId}`;
    const priorAdjPath = `${reviewPath}/human_adjudications/${cleanPriorAdjId}`;
    const priorAdj = await tx.get(priorAdjPath);
    if (!priorAdj || priorAdj.status !== "HUMAN_CONFIRMED") {
      throw makeAdjudicationError(
        "PRIOR_ADJUDICATION_NOT_FOUND",
        `Finalized adjudication '${cleanPriorAdjId}' not found`,
        404
      );
    }
    const appealId = `appeal_${cleanPriorAdjId}_${nowMs}`;
    const supersedingAdjudicationId = `${cleanPriorAdjId}_corr_${nowMs}`;
    const appealRecord = {
      appealId,
      ownerUid: cleanOwnerUid,
      reviewId: cleanReviewId,
      findingId: cleanFindingId || priorAdj.findingId,
      priorAdjudicationId: cleanPriorAdjId,
      priorHumanAttestationSha256: priorAdj.humanAttestationSha256,
      supersedingAdjudicationId,
      authorizedByEditorUid: cleanEditorUid,
      appealReason: cleanReason,
      status: "OPEN_FOR_SUPERSEDING_QUORUM",
      createdAt: new Date(nowMs),
      createdAtMs: nowMs,
    };
    tx.set(`${reviewPath}/adjudication_appeals/${appealId}`, appealRecord);
    return {
      appealId,
      priorAdjudicationId: cleanPriorAdjId,
      supersedingAdjudicationId,
      status: "OPEN_FOR_SUPERSEDING_QUORUM",
      appealRecord,
    };
  });
}

function validateCalibratedScoresInput(calibratedScores) {
  if (!calibratedScores || typeof calibratedScores !== "object") {
    throw makeAdjudicationError("INVALID_CALIBRATED_SCORES", "calibratedScores object is required when promoting scores", 400);
  }
  const fields = [
    "methodologyScore",
    "significanceScore",
    "clarityScore",
    "originalityScore",
    "mathRigorScore",
    "reproducibilityScore",
  ];
  for (const f of fields) {
    const val = calibratedScores[f];
    if (!Number.isInteger(val) || val < 1 || val > 10) {
      throw makeAdjudicationError(
        "INVALID_CALIBRATED_SCORES",
        `${f} must be an integer in 1..10 (got '${val}')`,
        400
      );
    }
  }
}

async function resolveAndVerifyBenchmarkValidation({
  tx,
  benchmarkValidationId,
  calibratedScores,
  reviewDomain = "",
  nowMs,
}) {
  const cleanBenchmarkId = String(benchmarkValidationId || "").trim();
  if (!cleanBenchmarkId) {
    if (calibratedScores) {
      throw makeAdjudicationError(
        "BENCHMARK_VALIDATION_REQUIRED",
        "calibratedScores cannot be promoted without a server-verified benchmarkValidationId",
        400
      );
    }
    return { validated: false, benchmarkValidationId: "", benchmarkDoc: null, report: null };
  }
  if (!SAFE_ID_REGEX.test(cleanBenchmarkId)) {
    throw makeAdjudicationError("INVALID_BENCHMARK_ID", "Malformed benchmarkValidationId", 400);
  }
  const benchmarkDoc = await tx.get(`benchmark_validations/${cleanBenchmarkId}`);
  if (!benchmarkDoc || benchmarkDoc.active !== true) {
    throw makeAdjudicationError(
      "BENCHMARK_VALIDATION_NOT_FOUND",
      `benchmark_validations/${cleanBenchmarkId} is missing or inactive`,
      403
    );
  }
  const expiresAtMs = Number(
    benchmarkDoc.expiresAtMs ||
      (benchmarkDoc.expiresAt instanceof Date ? benchmarkDoc.expiresAt.getTime() : 0) ||
      0
  );
  if (expiresAtMs > 0 && expiresAtMs <= nowMs) {
    throw makeAdjudicationError(
      "BENCHMARK_VALIDATION_EXPIRED",
      `benchmark_validations/${cleanBenchmarkId} expired at ${expiresAtMs}`,
      403
    );
  }
  if (
    reviewDomain &&
    benchmarkDoc.domain &&
    String(benchmarkDoc.domain).trim().toLowerCase() !== String(reviewDomain).trim().toLowerCase()
  ) {
    throw makeAdjudicationError(
      "BENCHMARK_DOMAIN_MISMATCH",
      `Benchmark domain '${benchmarkDoc.domain}' disagrees with manuscript domain '${reviewDomain}'`,
      403
    );
  }

  const evalReport = evaluateBlindedBenchmarkReport(benchmarkDoc);
  if (!evalReport.externallyValidated) {
    throw makeAdjudicationError(
      "BENCHMARK_THRESHOLDS_NOT_MET",
      `Benchmark '${cleanBenchmarkId}' failed blinded held-out thresholds or integrity checks`,
      403
    );
  }

  if (calibratedScores) {
    validateCalibratedScoresInput(calibratedScores);
  }

  const reportSha = sha256Hex(
    JSON.stringify({
      benchmarkValidationId: cleanBenchmarkId,
      heldOutStatus: evalReport.heldOutStatus,
      corpusVersion: evalReport.corpusVersion,
      calibrationModelVersion: evalReport.calibrationModelVersion,
      reviewerQuorum: evalReport.reviewerQuorum,
      sampleSize: evalReport.sampleSize,
      metrics: evalReport.metrics,
    })
  );

  return {
    validated: true,
    benchmarkValidationId: cleanBenchmarkId,
    benchmarkDoc,
    report: evalReport,
    benchmarkReportSha256: reportSha,
  };
}

/**
 * Server-enforced, authenticated human adjudication service:
 * - Binds every submission strictly to verified Firebase Auth `authenticatedActorUid` and Firebase App Check `appCheckVerified`.
 * - Consumes a server-issued single-use `reviewer_sessions/{sessionId}` bound to `(ownerUid, reviewId, findingId, reviewerUid, role)`.
 * - Enforces replay protection via `adjudication_nonces/{nonce}` + `adjudication_idempotency/{idempotencyKey}` and per-actor rate limiting.
 * - Derives double-review quorum strictly on the server from `priorReview.reviewMode` and `internal_pilot_allowlist/{ownerUid}`;
 *   rejects any client-supplied policy override flags.
 * - Enforces a two-step independent workflow for double-review (`AWAITING_SECOND_REVIEWER` -> `HUMAN_CONFIRMED` upon distinct partner sign-off).
 * - Resolves external benchmark validation strictly from immutable server `benchmark_validations/{benchmarkValidationId}`.
 * - Writes an immutable `human_adjudications` record and mints `${reviewId}_v${nextRevision}` signed with ECDSA only when quorum completes.
 */
async function submitServerHumanAdjudication({
  store,
  ownerUid,
  userId,
  authenticatedActorUid,
  appCheckVerified = false,
  sessionId,
  nonce,
  idempotencyKey,
  reviewId,
  adjudicationId,
  findingId,
  approved = true,
  disagreementResolved = true,
  humanRationale,
  rationale,
  calibratedScores = null,
  benchmarkValidationId = "",
  manuscriptText = "",
  signerConfig,
  signAttestationFn = signAttestation,
  nowMs = Date.now(),
  // Forbidden client policy overrides (explicitly rejected if passed)
  requireDoubleReviewOverride,
  externalBenchmarkValidatedOverride,
}) {
  const cleanOwnerUid = String(ownerUid || userId || "").trim();
  const cleanActorUid = String(authenticatedActorUid || "").trim();
  const cleanReviewId = String(reviewId || "").trim();
  const cleanFindingId = String(findingId || "").trim();
  const cleanSessionId = String(sessionId || "").trim();
  const cleanNonce = String(nonce || "").trim();
  const cleanIdemKey = String(idempotencyKey || "").trim();
  const cleanRationale = String(humanRationale || rationale || "").trim();

  if (
    requireDoubleReviewOverride !== undefined ||
    externalBenchmarkValidatedOverride !== undefined
  ) {
    await recordAdjudicationAuditEvent({
      store,
      ownerUid: cleanOwnerUid,
      actorUid: cleanActorUid,
      reviewId: cleanReviewId,
      findingId: cleanFindingId,
      sessionId: cleanSessionId,
      eventType: "CLIENT_POLICY_OVERRIDE_REJECTED",
      outcome: "REJECTED",
      code: "CLIENT_POLICY_OVERRIDE_FORBIDDEN",
      detail: "Caller attempted to pass requireDoubleReview or externalBenchmarkValidated override",
      nowMs,
    });
    throw makeAdjudicationError(
      "CLIENT_POLICY_OVERRIDE_FORBIDDEN",
      "Client-supplied policy or benchmark booleans are forbidden; quorum and benchmark status are strictly server-derived",
      400
    );
  }

  if (!cleanActorUid) {
    throw makeAdjudicationError(
      "UNAUTHENTICATED",
      "Verified Firebase Auth actor UID is required",
      401
    );
  }
  if (appCheckVerified !== true) {
    throw makeAdjudicationError(
      "APP_CHECK_REQUIRED",
      "Verified Firebase App Check token is required",
      403
    );
  }
  if (
    !SAFE_ID_REGEX.test(cleanOwnerUid) ||
    !SAFE_ID_REGEX.test(cleanReviewId) ||
    !cleanFindingId ||
    !SAFE_ID_REGEX.test(cleanSessionId)
  ) {
    throw makeAdjudicationError(
      "INVALID_ADJUDICATION_REQUEST",
      "Missing or malformed ownerUid, reviewId, findingId, or sessionId",
      400
    );
  }
  if (!SAFE_ID_REGEX.test(cleanNonce) || !SAFE_ID_REGEX.test(cleanIdemKey)) {
    throw makeAdjudicationError(
      "MISSING_REPLAY_PROTECTION",
      "Valid nonce and idempotencyKey are required for human adjudication",
      400
    );
  }
  if (cleanActorUid === cleanOwnerUid) {
    await recordAdjudicationAuditEvent({
      store,
      ownerUid: cleanOwnerUid,
      actorUid: cleanActorUid,
      reviewId: cleanReviewId,
      findingId: cleanFindingId,
      sessionId: cleanSessionId,
      eventType: "SELF_ADJUDICATION_REJECTED",
      outcome: "REJECTED",
      code: "REVIEWER_INDEPENDENCE_VIOLATION",
      detail: "Manuscript owner attempted self-adjudication",
      nowMs,
    });
    throw makeAdjudicationError(
      "REVIEWER_INDEPENDENCE_VIOLATION",
      "Manuscript owner cannot self-adjudicate findings",
      403
    );
  }
  if (cleanRationale.length < 20) {
    throw makeAdjudicationError(
      "INSUFFICIENT_RATIONALE",
      "Human adjudication rationale must be at least 20 characters",
      400
    );
  }
  if (
    !signerConfig ||
    typeof signerConfig.privateKeyPem !== "string" ||
    !signerConfig.privateKeyPem.includes("PRIVATE KEY")
  ) {
    throw makeAdjudicationError(
      "ATTESTATION_KEY_UNCONFIGURED",
      "Server attestation private key is required",
      500
    );
  }

  let txResult;
  try {
    txResult = await store.runTransaction(async (tx) => {
      // 1. Per-actor sliding-hour rate limit check
      const rateLimitPath = `rate_limits/human_adjudication_${cleanActorUid}`;
      const rateDoc = await tx.get(rateLimitPath);
      const windowStartMs =
        rateDoc && Number(rateDoc.windowStartMs || 0) > nowMs - RATE_LIMIT_WINDOW_MS
          ? Number(rateDoc.windowStartMs)
          : nowMs;
      const currentCount =
        rateDoc && Number(rateDoc.windowStartMs || 0) === windowStartMs
          ? Number(rateDoc.count || 0)
          : 0;
      if (currentCount >= RATE_LIMIT_MAX_REQUESTS_PER_HOUR) {
        throw makeAdjudicationError(
          "RATE_LIMIT_EXCEEDED",
          "Per-actor hourly human adjudication limit exceeded",
          429
        );
      }

      // 2. Idempotency check (return previously committed result cleanly if identical key repeats?
      // Or conflict if nonce replayed with different key)
      const idemPath = `users/${cleanOwnerUid}/reviews/${cleanReviewId}/adjudication_idempotency/${cleanIdemKey}`;
      const existingIdem = await tx.get(idemPath);
      if (existingIdem) {
        return {
          ...existingIdem.responsePayload,
          idempotentReplay: true,
        };
      }

      const noncePath = `users/${cleanOwnerUid}/adjudication_nonces/${cleanNonce}`;
      const existingNonce = await tx.get(noncePath);
      if (existingNonce) {
        throw makeAdjudicationError(
          "NONCE_REPLAYED",
          `Adjudication nonce '${cleanNonce}' was already consumed`,
          409
        );
      }

      // 3. Load and verify review + finding + single-use session
      const reviewPath = `users/${cleanOwnerUid}/reviews/${cleanReviewId}`;
      const priorReview = await tx.get(reviewPath);
      if (!priorReview || priorReview.userId !== cleanOwnerUid) {
        throw makeAdjudicationError("REVIEW_NOT_FOUND", `Review ${reviewPath} not found`, 404);
      }

      const sessionPath = `${reviewPath}/reviewer_sessions/${cleanSessionId}`;
      const session = await tx.get(sessionPath);
      if (!session) {
        throw makeAdjudicationError(
          "SESSION_NOT_FOUND",
          `Reviewer session '${cleanSessionId}' not found`,
          403
        );
      }
      if (
        session.ownerUid !== cleanOwnerUid ||
        session.reviewId !== cleanReviewId ||
        session.findingId !== cleanFindingId
      ) {
        throw makeAdjudicationError(
          "SESSION_SCOPE_MISMATCH",
          "Reviewer session is not bound to this (ownerUid, reviewId, findingId)",
          403
        );
      }
      if (session.reviewerUid !== cleanActorUid) {
        throw makeAdjudicationError(
          "ACTOR_SESSION_MISMATCH",
          `Authenticated actor '${cleanActorUid}' does not match bound reviewer '${session.reviewerUid}'`,
          403
        );
      }
      if (session.revoked === true) {
        throw makeAdjudicationError(
          "SESSION_REVOKED",
          `Reviewer session '${cleanSessionId}' has been revoked by an editor`,
          403
        );
      }
      if (session.used === true) {
        throw makeAdjudicationError(
          "SESSION_ALREADY_CONSUMED",
          `Reviewer session '${cleanSessionId}' has already been used`,
          409
        );
      }
      if (!(Number(session.expiresAtMs || 0) > nowMs)) {
        throw makeAdjudicationError(
          "SESSION_EXPIRED",
          `Reviewer session '${cleanSessionId}' expired`,
          403
        );
      }

      const activeSlotId = session.activeSlotId || `${cleanFindingId}_${session.role}`;
      const activeSlotPath = `${reviewPath}/active_reviewer_slots/${activeSlotId}`;
      const activeSlotDoc = await tx.get(activeSlotPath);

      // 4. Verify authenticated reviewer's immutable expert_reviewers credential + specialty compatibility
      const actorReviewerDoc = await tx.get(`expert_reviewers/${cleanActorUid}`);
      validateVerifiedReviewerDoc(actorReviewerDoc, cleanActorUid, `${session.role} reviewer`);
      if (session.requiredDomain && session.requiredDomain !== "general") {
        validateReviewerDomainCompatibility(
          actorReviewerDoc,
          session.requiredDomain,
          cleanActorUid,
          `${session.role} reviewer`
        );
      }

      // 5. Server-derived quorum policy (cannot be overridden by client)
      const policyDecision = await resolveServerQuorumPolicy({
        tx,
        ownerUid: cleanOwnerUid,
        reviewMode: priorReview.reviewMode,
        nowMs,
      });

      // 6. Validate finding existence in prior review
      let findings;
      try {
        findings = JSON.parse(String(priorReview.structuredFindingsJson || "[]"));
      } catch {
        throw makeAdjudicationError(
          "CORRUPT_FINDINGS_LEDGER",
          "Existing review structuredFindingsJson is invalid JSON",
          400
        );
      }
      const targetIdx = Array.isArray(findings)
        ? findings.findIndex((f) => f && f.id === cleanFindingId)
        : -1;
      if (targetIdx < 0) {
        throw makeAdjudicationError(
          "FINDING_NOT_FOUND",
          `Finding '${cleanFindingId}' not found in review '${cleanReviewId}'`,
          404
        );
      }

      const nextRevisionNumber = Number(priorReview.revisionNumber || 1) + 1;
      const resolvedAdjudicationId =
        String(adjudicationId || "").trim() || `adj_${cleanFindingId}_v${nextRevisionNumber}`;
      const adjudicationPath = `${reviewPath}/human_adjudications/${resolvedAdjudicationId}`;
      const redactedAdjudicationPath = `${reviewPath}/redacted_adjudications/${resolvedAdjudicationId}`;
      const existingAdjudication = await tx.get(adjudicationPath);
      if (existingAdjudication && existingAdjudication.status === "HUMAN_CONFIRMED") {
        throw makeAdjudicationError(
          "ADJUDICATION_ALREADY_FINALIZED",
          `Adjudication '${resolvedAdjudicationId}' is already finalized and immutable`,
          409
        );
      }

      if (approved !== true || (policyDecision.requireDoubleReview && session.role === "SECONDARY" && disagreementResolved !== true)) {
        // Explicit non-approval rejection by reviewer: deny promotion
        throw makeAdjudicationError(
          "QUORUM_NOT_MET",
          "Reviewer approval and disagreement resolution are required before promotion",
          409
        );
      }

      const retentionDeleteAfter = new Date(nowMs + REVIEWER_GOVERNANCE_RETENTION_MS);

      // 7. Two-step quorum progression: perform ALL remaining Firestore transaction reads BEFORE any writes
      if (policyDecision.requireDoubleReview && session.role === "PRIMARY") {
        if (existingAdjudication && existingAdjudication.primaryReviewerUid) {
          throw makeAdjudicationError(
            "PRIMARY_SIGN_OFF_ALREADY_RECORDED",
            "Primary sign-off is already recorded; awaiting secondary reviewer session",
            409
          );
        }
        const primaryPseudonym = generateOpaqueAdjudicationTag();
        const redactedPrimaryRationale = sanitizeOwnerVisibleRationale(cleanRationale, [cleanActorUid]);
        const pendingRecord = {
          adjudicationId: resolvedAdjudicationId,
          status: "AWAITING_SECOND_REVIEWER",
          ownerUid: cleanOwnerUid,
          userId: cleanOwnerUid,
          reviewId: cleanReviewId,
          findingId: cleanFindingId,
          primaryReviewerUid: cleanActorUid,
          primaryReviewerPseudonym: primaryPseudonym,
          primaryReviewerSessionId: cleanSessionId,
          primaryReviewerSpecialty: String(actorReviewerDoc.specialty),
          primaryReviewerCoiStatement: String(actorReviewerDoc.coiDisclosureStatement),
          primaryApproved: true,
          primaryRationale: cleanRationale,
          primaryApprovedAtMs: nowMs,
          secondaryReviewerUid: null,
          secondaryReviewerPseudonym: null,
          secondApproved: false,
          disagreementResolved: false,
          policyDecision,
          anonymityPolicy: REVIEWER_ANONYMITY_POLICY,
          anonymityPreservedPostPublication: true,
          retentionPolicyId: REVIEWER_GOVERNANCE_RETENTION_POLICY_ID,
          retentionDays: REVIEWER_GOVERNANCE_RETENTION_DAYS,
          retentionDeleteAfter,
          serverVerifiedRecord: true,
          createdAt: new Date(nowMs),
          updatedAt: new Date(nowMs),
        };
        const redactedPendingRecord = {
          adjudicationId: resolvedAdjudicationId,
          status: "AWAITING_SECOND_REVIEWER",
          promotedEvidenceState: null,
          ownerUid: cleanOwnerUid,
          userId: cleanOwnerUid,
          reviewId: cleanReviewId,
          findingId: cleanFindingId,
          primaryReviewerPseudonym: primaryPseudonym,
          secondaryReviewerPseudonym: null,
          primaryApproved: true,
          secondApproved: false,
          disagreementResolved: false,
          redactedRationale: redactedPrimaryRationale,
          policyDecision,
          anonymityPolicy: REVIEWER_ANONYMITY_POLICY,
          anonymityPreservedPostPublication: true,
          serverVerifiedRecord: true,
          createdAt: new Date(nowMs),
          updatedAt: new Date(nowMs),
        };
        const pendingResponse = {
          status: "AWAITING_SECOND_REVIEWER",
          promotedEvidenceState: null,
          adjudicationId: resolvedAdjudicationId,
          adjudicationPath,
          redactedAdjudicationPath,
          primaryReviewerUid: cleanActorUid,
          primaryReviewerPseudonym: primaryPseudonym,
          requireDoubleReview: true,
          policyDecision,
          adjudicationRecord: pendingRecord,
          redactedAdjudicationRecord: redactedPendingRecord,
        };
        // All reads completed; commit rate limit, nonce, single-use session, active slot release, pending record, redacted owner summary, and idempotency atomically
        tx.set(rateLimitPath, {
          actorUid: cleanActorUid,
          windowStartMs,
          count: currentCount + 1,
          updatedAt: new Date(nowMs),
        });
        tx.set(noncePath, {
          ownerUid: cleanOwnerUid,
          actorUid: cleanActorUid,
          reviewId: cleanReviewId,
          sessionId: cleanSessionId,
          nonce: cleanNonce,
          consumedAt: new Date(nowMs),
        });
        tx.update(sessionPath, {
          used: true,
          usedAtMs: nowMs,
          usedByActorUid: cleanActorUid,
          adjudicationId: resolvedAdjudicationId,
        });
        if (activeSlotDoc && activeSlotDoc.sessionId === cleanSessionId) {
          tx.set(activeSlotPath, {
            ...activeSlotDoc,
            active: false,
            releasedAtMs: nowMs,
            releasedReason: "CONSUMED",
            updatedAt: new Date(nowMs),
          });
        }
        tx.set(adjudicationPath, pendingRecord);
        tx.set(redactedAdjudicationPath, redactedPendingRecord);
        tx.set(idemPath, {
          idempotencyKey: cleanIdemKey,
          actorUid: cleanActorUid,
          recordedAtMs: nowMs,
          responsePayload: pendingResponse,
        });
        return pendingResponse;
      }

      let primaryUid = cleanActorUid;
      let primaryDoc = actorReviewerDoc;
      let primarySessionId = cleanSessionId;
      let primaryRationale = cleanRationale;
      let secondUid = "";
      let secondDoc = null;
      let secondSessionId = "";
      let combinedRationale = cleanRationale;

      if (policyDecision.requireDoubleReview) {
        // Must be SECONDARY completing quorum after PRIMARY
        if (
          !existingAdjudication ||
          existingAdjudication.status !== "AWAITING_SECOND_REVIEWER" ||
          !existingAdjudication.primaryReviewerUid
        ) {
          throw makeAdjudicationError(
            "PRIMARY_REVIEW_REQUIRED_FIRST",
            "Secondary reviewer sign-off requires an existing AWAITING_SECOND_REVIEWER primary record",
            409
          );
        }
        primaryUid = String(existingAdjudication.primaryReviewerUid);
        if (primaryUid === cleanActorUid) {
          throw makeAdjudicationError(
            "REVIEWER_INDEPENDENCE_VIOLATION",
            "Secondary reviewer must be a distinct individual from the primary reviewer",
            403
          );
        }
        primaryDoc = await tx.get(`expert_reviewers/${primaryUid}`);
        validateVerifiedReviewerDoc(primaryDoc, primaryUid, "Primary reviewer");
        primarySessionId = String(existingAdjudication.primaryReviewerSessionId || "");
        primaryRationale = String(existingAdjudication.primaryRationale || "");
        secondUid = cleanActorUid;
        secondDoc = actorReviewerDoc;
        secondSessionId = cleanSessionId;
        combinedRationale = `${primaryRationale} | Secondary (${secondUid}): ${cleanRationale}`;
      }

      // Fresh opaque random per-adjudication tags prevent correlation across findings, revisions, appeals, or roles
      const primaryPseudonym = generateOpaqueAdjudicationTag();
      const secondaryPseudonym = secondUid ? generateOpaqueAdjudicationTag() : null;
      const redactedCombinedRationale = sanitizeOwnerVisibleRationale(
        secondUid
          ? `${primaryRationale} | Secondary (${secondaryPseudonym}): ${cleanRationale}`
          : primaryRationale,
        [primaryUid, secondUid]
      );

      // 8. Verify external benchmark server-side BEFORE any writes (Firestore transaction read-before-write rule)
      const priorManifestObj = JSON.parse(String(priorReview.analysisManifestJson || "{}"));
      const benchmarkCheck = await resolveAndVerifyBenchmarkValidation({
        tx,
        benchmarkValidationId,
        calibratedScores,
        reviewDomain: String(priorManifestObj.domain || ""),
        nowMs,
      });

      // All Firestore transaction reads are now complete; consume rate limit, nonce, single-use session, and release active slot atomically
      tx.set(rateLimitPath, {
        actorUid: cleanActorUid,
        windowStartMs,
        count: currentCount + 1,
        updatedAt: new Date(nowMs),
      });
      tx.set(noncePath, {
        ownerUid: cleanOwnerUid,
        actorUid: cleanActorUid,
        reviewId: cleanReviewId,
        sessionId: cleanSessionId,
        nonce: cleanNonce,
        consumedAt: new Date(nowMs),
      });
      tx.update(sessionPath, {
        used: true,
        usedAtMs: nowMs,
        usedByActorUid: cleanActorUid,
        adjudicationId: resolvedAdjudicationId,
      });
      if (activeSlotDoc && activeSlotDoc.sessionId === cleanSessionId) {
        tx.set(activeSlotPath, {
          ...activeSlotDoc,
          active: false,
          releasedAtMs: nowMs,
          releasedReason: "CONSUMED",
          updatedAt: new Date(nowMs),
        });
      }

      const priorAttestationSha256 = priorReview.serverAttestationJson
        ? sha256Hex(String(priorReview.serverAttestationJson))
        : sha256Hex(String(priorReview.auditCommitment || cleanReviewId));

      const humanAttestationSha256 = computeHumanAttestationHash({
        findingId: cleanFindingId,
        primaryReviewerId: primaryUid,
        secondReviewerId: secondUid,
        rationale: combinedRationale,
        approvedAtMs: nowMs,
        revisionVersion: nextRevisionNumber,
        priorVersionHash: priorAttestationSha256,
      });

      const finalizedAdjudicationRecord = {
        ...(existingAdjudication || {}),
        adjudicationId: resolvedAdjudicationId,
        status: "HUMAN_CONFIRMED",
        ownerUid: cleanOwnerUid,
        userId: cleanOwnerUid,
        reviewId: cleanReviewId,
        findingId: cleanFindingId,
        primaryReviewerUid: primaryUid,
        primaryReviewerPseudonym: primaryPseudonym,
        primaryReviewerSessionId: primarySessionId,
        primaryReviewerSpecialty: String(primaryDoc.specialty),
        primaryReviewerCoiStatement: String(primaryDoc.coiDisclosureStatement),
        secondaryReviewerUid: secondUid || null,
        secondaryReviewerPseudonym: secondaryPseudonym,
        secondaryReviewerSessionId: secondSessionId || null,
        secondaryReviewerSpecialty: secondDoc ? String(secondDoc.specialty) : null,
        secondaryReviewerCoiStatement: secondDoc ? String(secondDoc.coiDisclosureStatement) : null,
        primaryApproved: true,
        secondApproved: Boolean(secondUid),
        disagreementResolved: Boolean(disagreementResolved),
        humanRationale: combinedRationale,
        redactedRationale: redactedCombinedRationale,
        approvedAtMs: nowMs,
        revisionVersion: nextRevisionNumber,
        priorVersionHash: priorAttestationSha256,
        humanAttestationSha256,
        policyDecision,
        benchmarkValidationId: benchmarkCheck.benchmarkValidationId || null,
        benchmarkReportSha256: benchmarkCheck.benchmarkReportSha256 || null,
        anonymityPreservedPostPublication: true,
        retentionPolicyId: REVIEWER_GOVERNANCE_RETENTION_POLICY_ID,
        retentionDays: REVIEWER_GOVERNANCE_RETENTION_DAYS,
        retentionDeleteAfter,
        serverVerifiedRecord: true,
        updatedAt: new Date(nowMs),
      };
      if (!finalizedAdjudicationRecord.createdAt) {
        finalizedAdjudicationRecord.createdAt = new Date(nowMs);
      }

      const confidentialLedgerPath = `confidential_reviewer_ledger/${cleanReviewId}_${resolvedAdjudicationId}`;
      const confidentialGovernanceEntry = {
        entryId: `${cleanReviewId}_${resolvedAdjudicationId}`,
        adjudicationId: resolvedAdjudicationId,
        ownerUid: cleanOwnerUid,
        reviewId: cleanReviewId,
        findingId: cleanFindingId,
        primaryReviewerUid: primaryUid,
        primaryReviewerPseudonym: primaryPseudonym,
        primaryReviewerSpecialty: String(primaryDoc.specialty),
        primaryReviewerCoiStatement: String(primaryDoc.coiDisclosureStatement),
        secondaryReviewerUid: secondUid || null,
        secondaryReviewerPseudonym: secondaryPseudonym,
        secondaryReviewerSpecialty: secondDoc ? String(secondDoc.specialty) : null,
        secondaryReviewerCoiStatement: secondDoc ? String(secondDoc.coiDisclosureStatement) : null,
        humanAttestationSha256,
        anonymityPreservedPostPublication: true,
        retentionPolicyId: REVIEWER_GOVERNANCE_RETENTION_POLICY_ID,
        retentionDays: REVIEWER_GOVERNANCE_RETENTION_DAYS,
        retentionDeleteAfter,
        createdAt: new Date(nowMs),
      };

      const updatedFindings = findings.map((f, idx) =>
        idx === targetIdx
          ? {
              ...f,
              evidenceState: "HUMAN_CONFIRMED",
              humanReviewRequired: false,
              humanAdjudicationId: resolvedAdjudicationId,
              humanAttestationSha256,
              verificationNotes: `HUMAN_CONFIRMED (v${nextRevisionNumber}, attestation=${humanAttestationSha256.slice(0, 16)}): ${redactedCombinedRationale}`,
            }
          : f
      );

      const updatedFindingsJson = JSON.stringify(updatedFindings);
      const updatedFindingsChecksum = sha256Hex(updatedFindingsJson.trim());
      const newReviewId = `${cleanReviewId.replace(/_v\d+$/, "")}_v${nextRevisionNumber}`;
      const newReviewPath = `users/${cleanOwnerUid}/reviews/${newReviewId}`;
      const newRedactedAdjudicationPath = `${newReviewPath}/redacted_adjudications/${resolvedAdjudicationId}`;

      const manuscriptSha256 = String(priorManifestObj.manuscriptSha256 || "").toLowerCase();
      const lineageCommitment = HEX64_REGEX.test(manuscriptSha256)
        ? sha256Hex(
            `LINEAGE_V1|${cleanOwnerUid}|${cleanReviewId}|${newReviewId}|${nextRevisionNumber}|${priorAttestationSha256}|${manuscriptSha256}`
          )
        : "";

      const expertGatePassed = Boolean(benchmarkCheck.validated && calibratedScores);
      let scoreStatus =
        priorReview.verdict === "INSUFFICIENT_EVIDENCE_FOR_ASSESSMENT"
          ? ALLOWED_SCORE_STATUSES.NOT_ASSESSED
          : ALLOWED_SCORE_STATUSES.SCREENING_SIGNAL;
      let scoreValue = null;
      let compositeScore = null;
      let methodologyScore = 0;
      let significanceScore = 0;
      let clarityScore = 0;
      let originalityScore = 0;
      let mathRigorScore = 0;
      let reproducibilityScore = 0;
      let credibilityScore = 0;

      if (expertGatePassed) {
        methodologyScore = Number(calibratedScores.methodologyScore);
        significanceScore = Number(calibratedScores.significanceScore);
        clarityScore = Number(calibratedScores.clarityScore);
        originalityScore = Number(calibratedScores.originalityScore);
        mathRigorScore = Number(calibratedScores.mathRigorScore);
        reproducibilityScore = Number(calibratedScores.reproducibilityScore);
        compositeScore = Math.floor(
          (methodologyScore * 25 +
            significanceScore * 20 +
            clarityScore * 15 +
            originalityScore * 15 +
            mathRigorScore * 15 +
            reproducibilityScore * 10 +
            5) / 10
        );
        credibilityScore = compositeScore;
        scoreValue = compositeScore;
        scoreStatus = ALLOWED_SCORE_STATUSES.EXPERT_CALIBRATED;
      }

      const verifiedDecisions = new Set(["VERIFIED_NO_MAJOR_CONCERNS", "VERIFIED_WITH_MINOR_CONCERNS"]);
      const newValidationStatus =
        verifiedDecisions.has(priorReview.refereeDecision) && expertGatePassed
          ? "VERIFIED"
          : "ADJUDICATED_WITH_CAVEATS";

      const redactedFinalRecord = {
        adjudicationId: resolvedAdjudicationId,
        status: "HUMAN_CONFIRMED",
        promotedEvidenceState: "HUMAN_CONFIRMED",
        decision: String(priorReview.refereeDecision || ""),
        ownerUid: cleanOwnerUid,
        userId: cleanOwnerUid,
        reviewId: cleanReviewId,
        newReviewId,
        findingId: cleanFindingId,
        primaryReviewerPseudonym: primaryPseudonym,
        secondaryReviewerPseudonym: secondaryPseudonym,
        primaryApproved: true,
        secondApproved: Boolean(secondUid),
        disagreementResolved: Boolean(disagreementResolved),
        redactedRationale: redactedCombinedRationale,
        approvedAtMs: nowMs,
        revisionVersion: nextRevisionNumber,
        priorVersionHash: priorAttestationSha256,
        humanAttestationSha256,
        policyDecision,
        benchmarkReceiptSha256: benchmarkCheck.benchmarkReportSha256 || null,
        anonymityPolicy: REVIEWER_ANONYMITY_POLICY,
        anonymityPreservedPostPublication: true,
        serverVerifiedRecord: true,
        createdAt: finalizedAdjudicationRecord.createdAt,
        updatedAt: new Date(nowMs),
      };

      const updatedManifestJson = JSON.stringify({
        ...priorManifestObj,
        humanAdjudicationVerified: true,
        quorumCompleted: true,
        pilotRestricted: policyDecision.pilotRestricted,
        pilotVisibility: policyDecision.pilotVisibility,
        humanQuorumPolicyVersion: policyDecision.policyVersion,
        humanAdjudicationRecordPath: adjudicationPath,
        redactedAdjudicationRecordPath: redactedAdjudicationPath,
        humanAttestationSha256,
        primaryReviewerPseudonym: primaryPseudonym,
        secondaryReviewerPseudonym: secondaryPseudonym,
        externallyValidated: Boolean(benchmarkCheck.validated),
        benchmarkValidationId: benchmarkCheck.benchmarkValidationId || null,
        benchmarkReceiptSha256: benchmarkCheck.benchmarkReportSha256 || null,
        benchmarkReportSha256: benchmarkCheck.benchmarkReportSha256 || null,
        scoringStatus: expertGatePassed ? "EXPERT_CALIBRATED" : "SCREENING_SIGNALS_ONLY",
        scoreStatus,
        revisionNumber: nextRevisionNumber,
        supersedesReviewId: cleanReviewId,
        priorAttestationSha256,
        lineageCommitment,
      });

      const narrativeChecksum = computeNarrativeChecksum({
        abstractSummary: priorReview.abstractSummary,
        blueTeamVerification: priorReview.blueTeamVerification,
        redTeamCritique: priorReview.redTeamCritique,
        mathAuditReport: priorReview.mathAuditReport,
        editorNote: priorReview.editorNote,
      });

      const candidateNewReview = {
        ...priorReview,
        credibilityScore,
        methodologyScore,
        significanceScore,
        clarityScore,
        originalityScore,
        mathRigorScore,
        reproducibilityScore,
        scoreStatus,
        scoreValue,
        compositeScore,
        validationStatus: newValidationStatus,
        pilotVisibility: policyDecision.pilotVisibility,
        structuredFindingsJson: updatedFindingsJson,
        findingsChecksum: updatedFindingsChecksum,
        narrativeChecksum,
        analysisManifestJson: updatedManifestJson,
        revisionNumber: nextRevisionNumber,
        supersedesReviewId: cleanReviewId,
        priorAttestationSha256,
        lineageCommitment,
        updatedAt: new Date(nowMs),
      };

      if (manuscriptText && HEX64_REGEX.test(manuscriptSha256)) {
        const validation = validateCanonicalReviewBeforeSigning({
          reviewDoc: candidateNewReview,
          job: {
            userId: cleanOwnerUid,
            reviewMode: priorReview.reviewMode,
            consentRecordPath: priorManifestObj.consentRecordPath || "",
            consentDigestAtApproval: priorManifestObj.consentDigestAtApproval || "",
          },
          manuscriptText,
          recomputedManuscriptSha256: manuscriptSha256,
          recomputedReplicationCodeSha256: String(priorManifestObj.replicationCodeSha256 || ""),
          recomputedPdfVisionDigestSha256: String(priorManifestObj.pdfVisionDigest || ""),
          verifiedConsentDigest: String(priorManifestObj.consentDigestAtApproval || ""),
          humanAdjudicationVerified: true,
          externalBenchmarkValidated: Boolean(benchmarkCheck.validated),
        });
        if (!validation.valid) {
          throw makeAdjudicationError(
            "CANONICAL_VALIDATION_FAILED",
            validation.errors.join(" | "),
            400
          );
        }
      }

      const attestation = signAttestationFn(
        {
          issuer: signerConfig.issuer || "paper-critic-backend",
          keyId: signerConfig.keyId || "pc-attest-2026-p256-v1",
          ownerUid: cleanOwnerUid,
          jobId: String(priorManifestObj.jobId || cleanReviewId.replace(/^rev_/, "")),
          analysisId: String(priorManifestObj.analysisId || `srv-${cleanReviewId}`),
          manuscriptSha256,
          replicationCodeSha256: String(priorManifestObj.replicationCodeSha256 || ""),
          pdfVisionDigestSha256: String(priorManifestObj.pdfVisionDigest || ""),
          auditCommitment: String(priorReview.auditCommitment || ""),
          findingsChecksum: updatedFindingsChecksum,
          narrativeChecksum,
          refereeDecision: String(priorReview.refereeDecision || ""),
          verdict: String(priorReview.verdict || ""),
          validationStatus: newValidationStatus,
          schemaVersion: Number(priorReview.schemaVersion || 5),
          attestedAtMs: nowMs,
          expiresAtMs: nowMs + Number(signerConfig.ttlMs || 30 * 24 * 60 * 60 * 1000),
        },
        signerConfig.privateKeyPem
      );

      const finalNewReview = {
        ...candidateNewReview,
        serverAttestationJson: JSON.stringify(attestation),
      };

      const finalResponse = {
        status: "HUMAN_ADJUDICATION_RECORDED",
        promotedEvidenceState: "HUMAN_CONFIRMED",
        adjudicationId: resolvedAdjudicationId,
        adjudicationPath,
        redactedAdjudicationPath,
        newRedactedAdjudicationPath,
        confidentialLedgerPath,
        newReviewId,
        newReviewVersionId: newReviewId,
        newReviewPath,
        supersedesReviewId: cleanReviewId,
        revisionNumber: nextRevisionNumber,
        revisionVersion: nextRevisionNumber,
        humanAttestationSha256,
        validationStatus: newValidationStatus,
        scoreStatus,
        policyDecision,
        externalBenchmarkValidated: Boolean(benchmarkCheck.validated),
        benchmarkValidationId: benchmarkCheck.benchmarkValidationId || null,
        benchmarkReceiptSha256: benchmarkCheck.benchmarkReportSha256 || null,
        adjudicationRecord: finalizedAdjudicationRecord,
        redactedAdjudicationRecord: redactedFinalRecord,
        newReviewDoc: finalNewReview,
      };

      tx.set(adjudicationPath, finalizedAdjudicationRecord);
      tx.set(redactedAdjudicationPath, redactedFinalRecord);
      tx.set(newRedactedAdjudicationPath, {
        ...redactedFinalRecord,
        reviewId: newReviewId,
      });
      tx.set(confidentialLedgerPath, confidentialGovernanceEntry);
      tx.set(newReviewPath, finalNewReview);
      tx.set(idemPath, {
        idempotencyKey: cleanIdemKey,
        actorUid: cleanActorUid,
        recordedAtMs: nowMs,
        responsePayload: finalResponse,
      });

      return finalResponse;
    });
  } catch (err) {
    await recordAdjudicationAuditEvent({
      store,
      ownerUid: cleanOwnerUid,
      actorUid: cleanActorUid,
      reviewId: cleanReviewId,
      findingId: cleanFindingId,
      sessionId: cleanSessionId,
      eventType: "ADJUDICATION_SUBMISSION_FAILED",
      outcome: "REJECTED",
      code: err?.code || "HUMAN_ADJUDICATION_FAILED",
      detail: err?.message || "Human adjudication failed",
      nowMs,
    });
    throw err;
  }

  await recordAdjudicationAuditEvent({
    store,
    ownerUid: cleanOwnerUid,
    actorUid: cleanActorUid,
    reviewId: cleanReviewId,
    findingId: cleanFindingId,
    sessionId: cleanSessionId,
    eventType: txResult.status === "AWAITING_SECOND_REVIEWER" ? "PRIMARY_SIGN_OFF_RECORDED" : "QUORUM_FINALIZED",
    outcome: txResult.status,
    code: "OK",
    detail: `Adjudication ${txResult.adjudicationId} (${txResult.status})`,
    policyDecision: txResult.policyDecision,
    nowMs,
  });

  return txResult;
}

module.exports = {
  submitServerHumanAdjudication,
  issueReviewerSession,
  assignReviewerSession,
  revokeReviewerSession,
  submitAdjudicationAppealOrCorrection,
  generateOpaqueAdjudicationTag,
  computeReviewerPseudonym,
  sanitizeOwnerVisibleRationale,
  validateReviewerDomainCompatibility,
  resolveServerQuorumPolicy,
  recordAdjudicationAuditEvent,
  computeHumanAttestationHash,
  validateVerifiedReviewerDoc,
  HUMAN_QUORUM_POLICY_VERSION,
  REVIEWER_GOVERNANCE_RETENTION_POLICY_ID,
  REVIEWER_GOVERNANCE_RETENTION_DAYS,
  REVIEWER_ANONYMITY_POLICY,
  EDITOR_ASSIGN_RATE_LIMIT_MAX_PER_HOUR,
  EDITOR_ASSIGN_ANOMALY_VOLUME_THRESHOLD,
  PER_REVIEW_MAX_ASSIGNMENTS,
  PER_FINDING_MAX_SWAPS,
  MIN_SESSION_TTL_MS,
  MAX_SESSION_TTL_MS,
};
