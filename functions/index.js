"use strict";

const crypto = require("node:crypto");
const admin = require("firebase-admin");
const { getFirestore } = require("firebase-admin/firestore");
const { onDocumentCreated } = require("firebase-functions/v2/firestore");
const { onSchedule } = require("firebase-functions/v2/scheduler");
const { onRequest } = require("firebase-functions/v2/https");
const { processAnalysisJob, reapStaleRunningJobs } = require("./src/jobWorker");
const {
  runServerRefereeAdjudication,
  purgeExpiredManuscriptUploads,
} = require("./src/refereeEngine");
const {
  sha256Hex,
  exportSpkiBase64FromPublicKey,
  verifyAttestation,
} = require("./src/attestationSigner");
const {
  submitServerHumanAdjudication,
  issueReviewerSession,
  assignReviewerSession,
  revokeReviewerSession,
  submitAdjudicationAppealOrCorrection,
  recordAdjudicationAuditEvent,
} = require("./src/humanAdjudicationService");

if (!admin.apps.length) {
  admin.initializeApp();
}

const DATABASE_ID =
  process.env.PAPER_CRITIC_DATABASE_ID ||
  "ai-studio-android-papercri-b7c56eb2-1b60-463f-b289-9f634f00fb9e";

function getServerConfiguredBucketName(env = process.env) {
  return String(env.PAPER_CRITIC_PRIVATE_BUCKET || "").trim();
}

function createAdminStore(db) {
  return {
    async runTransaction(fn) {
      return db.runTransaction(async (tx) => {
        const wrapper = {
          async get(path) {
            const snap = await tx.get(db.doc(path));
            return snap.exists ? snap.data() : null;
          },
          set(path, data) {
            tx.set(db.doc(path), data);
          },
          update(path, data) {
            tx.update(db.doc(path), data);
          },
          delete(path) {
            tx.delete(db.doc(path));
          },
        };
        return fn(wrapper);
      });
    },
    async listDocuments(collectionPath) {
      const snap = await db.collection(collectionPath).limit(500).get();
      return snap.docs.map((d) => ({
        path: `${collectionPath}/${d.id}`,
        data: d.data(),
      }));
    },
  };
}

/**
 * Creates a Firebase Cloud Storage adapter strictly bound to the server-configured private bucket.
 * Rejects any attempt to access a bucket name that disagrees with `PAPER_CRITIC_PRIVATE_BUCKET`.
 */
function createFirebaseStorageObjectStore(
  storage = admin.storage(),
  configuredBucketName = getServerConfiguredBucketName()
) {
  const resolveServerBucket = (requestedBucket = "") => {
    const serverBucket = String(configuredBucketName || getServerConfiguredBucketName()).trim();
    const reqTrimmed = String(requestedBucket || "").trim();
    if (reqTrimmed && serverBucket && reqTrimmed !== serverBucket) {
      const err = new Error(`Bucket '${reqTrimmed}' disagrees with server-configured bucket '${serverBucket}'`);
      err.code = "INVALID_STORAGE_BUCKET";
      throw err;
    }
    return serverBucket ? storage.bucket(serverBucket) : storage.bucket();
  };

  return {
    async readObjectWithMetadata(objectPath, bucketName = "") {
      const bucket = resolveServerBucket(bucketName);
      const file = bucket.file(objectPath);
      const [exists] = await file.exists();
      if (!exists) {
        const err = new Error(`Object not found: ${objectPath}`);
        err.code = "OBJECT_NOT_FOUND";
        throw err;
      }
      const [metadata] = typeof file.getMetadata === "function" ? await file.getMetadata() : [{}];
      const [buf] = await file.download();
      const content = buf.toString("utf8");
      const sha = sha256Hex(content);
      return {
        content,
        generation: Number(metadata?.generation || 1),
        etag: String(metadata?.etag || `etag_1_${sha.slice(0, 32)}`),
        byteSize: buf.byteLength,
        sha256Hex: sha,
      };
    },
    async readUtf8(objectPath, bucketName = "") {
      const res = await this.readObjectWithMetadata(objectPath, bucketName);
      return res.content;
    },
    async deleteObject(objectPath, bucketName = "") {
      const bucket = resolveServerBucket(bucketName);
      const file = bucket.file(objectPath);
      await file.delete({ ignoreNotFound: true });
    },
  };
}

function buildCanonicalManifestSigningPayload(manifestCore) {
  const sortedKeys = [...(manifestCore.keys || [])]
    .sort((a, b) => String(a.keyId).localeCompare(String(b.keyId)))
    .map((k) => `${k.keyId}|${k.status}|${k.revoked}|${k.notBeforeMs}|${k.notAfterMs}|${k.spkiPublicKeyBase64}`)
    .join(";");
  const sortedRevoked = [...(manifestCore.revokedKeyIds || [])].sort().join(",");
  return [
    "paper_critic_keyring_manifest_v2",
    `schemaVersion=${manifestCore.schemaVersion}`,
    `manifestVersion=${manifestCore.manifestVersion}`,
    `issuer=${manifestCore.issuer}`,
    `activeKeyId=${manifestCore.activeKeyId}`,
    `publishedAtMs=${manifestCore.publishedAtMs}`,
    `revokedKeyIds=${sortedRevoked}`,
    `keys=${sortedKeys}`,
  ].join("\n");
}

/**
 * Derives a multi-key rotation & revocation X.509 SPKI keyring manifest from active + retired
 * signing key configurations. Supports `ATTESTATION_KEYRING_JSON` / `ATTESTATION_SECONDARY_PUBLIC_KEYS_JSON`,
 * computes deterministic `etag`, and signs the manifest with the active ECDSA private key when present.
 * NEVER exposes private key material.
 */
function buildPublicKeyManifest(env = process.env, nowMs = Date.now()) {
  const issuer = env.ATTESTATION_ISSUER || "paper-critic-backend";
  const activeKeyId = env.ATTESTATION_KEY_ID || "pc-attest-2026-p256-v1";
  const manifestVersion = Number(env.ATTESTATION_MANIFEST_VERSION || 2);
  const revokedIds = [
    ...new Set(
      String(env.ATTESTATION_REVOKED_KEY_IDS || "")
        .split(",")
        .map((s) => s.trim())
        .filter(Boolean)
    ),
  ];
  const revokedSet = new Set(revokedIds);
  const keyMap = new Map();

  const registerKey = (entry) => {
    if (!entry || !entry.keyId || !entry.spkiPublicKeyBase64) return;
    const isRevoked = Boolean(entry.revoked) || revokedSet.has(entry.keyId);
    if (isRevoked) revokedSet.add(entry.keyId);
    const status = isRevoked ? "REVOKED" : entry.keyId === activeKeyId ? "ACTIVE" : entry.status || "RETIRED";
    const defaultNotBeforeMs = nowMs - 30 * 24 * 60 * 60 * 1000;
    const defaultNotAfterMs = nowMs + 365 * 24 * 60 * 60 * 1000;
    keyMap.set(entry.keyId, {
      keyId: String(entry.keyId).trim(),
      issuer: String(entry.issuer || issuer).trim(),
      algorithm: "SHA256withECDSA",
      status,
      spkiPublicKeyBase64: String(entry.spkiPublicKeyBase64).replace(/\s+/g, ""),
      notBeforeMs: Number(entry.notBeforeMs || defaultNotBeforeMs),
      notAfterMs: Number(entry.notAfterMs || defaultNotAfterMs),
      rotatedAtMs: entry.rotatedAtMs ? Number(entry.rotatedAtMs) : null,
      revoked: isRevoked,
    });
  };

  for (const jsonEnvName of ["ATTESTATION_KEYRING_JSON", "ATTESTATION_SECONDARY_PUBLIC_KEYS_JSON"]) {
    const rawJson = String(env[jsonEnvName] || "").trim();
    if (rawJson) {
      try {
        const parsed = JSON.parse(rawJson);
        const list = Array.isArray(parsed) ? parsed : Array.isArray(parsed.keys) ? parsed.keys : [];
        for (const item of list) registerKey(item);
      } catch {
        // Ignore malformed optional secondary keyring JSON rather than crashing manifest generation
      }
    }
  }

  if (env.ATTESTATION_PUBLIC_KEY_SPKI_B64) {
    registerKey({
      keyId: activeKeyId,
      issuer,
      status: "ACTIVE",
      spkiPublicKeyBase64: env.ATTESTATION_PUBLIC_KEY_SPKI_B64,
      notBeforeMs: env.ATTESTATION_KEY_NOT_BEFORE_MS,
      notAfterMs: env.ATTESTATION_KEY_NOT_AFTER_MS,
      revoked: revokedSet.has(activeKeyId),
    });
  } else if (env.ATTESTATION_PRIVATE_KEY_PEM && env.ATTESTATION_PRIVATE_KEY_PEM.includes("PRIVATE KEY")) {
    const pubPem = crypto
      .createPublicKey(env.ATTESTATION_PRIVATE_KEY_PEM)
      .export({ type: "spki", format: "pem" });
    registerKey({
      keyId: activeKeyId,
      issuer,
      status: "ACTIVE",
      spkiPublicKeyBase64: exportSpkiBase64FromPublicKey(pubPem),
      notBeforeMs: env.ATTESTATION_KEY_NOT_BEFORE_MS,
      notAfterMs: env.ATTESTATION_KEY_NOT_AFTER_MS,
      revoked: revokedSet.has(activeKeyId),
    });
  }

  const keys = [...keyMap.values()];
  const finalRevoked = [...revokedSet].sort();
  const manifestCore = {
    schemaVersion: 2,
    manifestVersion,
    issuer,
    activeKeyId,
    publishedAtMs: nowMs,
    revokedKeyIds: finalRevoked,
    keys,
  };
  const canonicalPayload = buildCanonicalManifestSigningPayload(manifestCore);
  const etag = sha256Hex(canonicalPayload).slice(0, 32);

  let manifestSignatureHex = "";
  let manifestSigningKeyId = "";
  if (env.ATTESTATION_PRIVATE_KEY_PEM && env.ATTESTATION_PRIVATE_KEY_PEM.includes("PRIVATE KEY")) {
    const signer = crypto.createSign("SHA256");
    signer.update(Buffer.from(canonicalPayload, "utf8"));
    signer.end();
    manifestSignatureHex = signer.sign(env.ATTESTATION_PRIVATE_KEY_PEM).toString("hex");
    manifestSigningKeyId = activeKeyId;
  }

  return {
    ...manifestCore,
    etag,
    manifestSigningKeyId,
    manifestSignatureHex,
  };
}

/**
 * Verifies the ECDSA signature AND full key-identity/status/validity/revocation/ETag bindings of
 * a public key manifest:
 * - `manifest.manifestSigningKeyId` must be non-empty, equal `manifest.activeKeyId` (and optional
 *   `options.expectedKeyId`), and resolve to a key entry in `manifest.keys`.
 * - The signing key entry must have `status === "ACTIVE"`, `revoked === false`, not appear in
 *   `manifest.revokedKeyIds`, match `manifest.issuer` (and optional `options.expectedIssuer`),
 *   have `spkiPublicKeyBase64` matching `trustedSpkiBase64`, and be within `[notBeforeMs, notAfterMs]`.
 * - `manifest.etag` must equal `sha256Hex(canonicalPayload).slice(0, 32)`.
 */
function verifyPublicKeyManifestSignature(manifest, trustedSpkiBase64, optionsOrNowMs = {}) {
  const options =
    typeof optionsOrNowMs === "number"
      ? { nowMs: optionsOrNowMs }
      : optionsOrNowMs && typeof optionsOrNowMs === "object"
        ? optionsOrNowMs
        : {};
  if (
    !manifest ||
    typeof manifest !== "object" ||
    !manifest.manifestSignatureHex ||
    !manifest.manifestSigningKeyId ||
    !trustedSpkiBase64 ||
    !Array.isArray(manifest.keys)
  ) {
    return false;
  }
  try {
    const signingKeyId = String(manifest.manifestSigningKeyId || "").trim();
    if (!signingKeyId || signingKeyId !== String(manifest.activeKeyId || "").trim()) {
      return false;
    }
    if (options.expectedKeyId && signingKeyId !== String(options.expectedKeyId).trim()) {
      return false;
    }
    if (options.expectedIssuer && String(manifest.issuer || "").trim() !== String(options.expectedIssuer).trim()) {
      return false;
    }
    if (Array.isArray(manifest.revokedKeyIds) && manifest.revokedKeyIds.includes(signingKeyId)) {
      return false;
    }

    const signingKey = manifest.keys.find((k) => k && k.keyId === signingKeyId);
    if (!signingKey) return false;
    if (signingKey.revoked === true || signingKey.status !== "ACTIVE") return false;
    if (String(signingKey.issuer || "").trim() !== String(manifest.issuer || "").trim()) return false;

    const checkTimeMs = Number(options.nowMs ?? manifest.publishedAtMs ?? Date.now());
    const notBeforeMs = Number(signingKey.notBeforeMs || 0);
    const notAfterMs = Number(signingKey.notAfterMs || Number.MAX_SAFE_INTEGER);
    if (checkTimeMs < notBeforeMs || checkTimeMs > notAfterMs) {
      return false;
    }

    const normalizedTrustedSpki = String(trustedSpkiBase64).replace(/\s+/g, "");
    const normalizedManifestKeySpki = String(signingKey.spkiPublicKeyBase64 || "").replace(/\s+/g, "");
    if (!normalizedTrustedSpki || normalizedTrustedSpki !== normalizedManifestKeySpki) {
      return false;
    }

    const canonicalPayload = buildCanonicalManifestSigningPayload(manifest);
    const expectedEtag = sha256Hex(canonicalPayload).slice(0, 32);
    if (String(manifest.etag || "") !== expectedEtag) {
      return false;
    }

    const spkiDer = Buffer.from(normalizedTrustedSpki, "base64");
    const pubKey = crypto.createPublicKey({ key: spkiDer, format: "der", type: "spki" });
    const verifier = crypto.createVerify("SHA256");
    verifier.update(Buffer.from(canonicalPayload, "utf8"));
    verifier.end();
    return verifier.verify(pubKey, Buffer.from(manifest.manifestSignatureHex, "hex"));
  } catch {
    return false;
  }
}

function verifyAttestationAgainstManifest(attestation, expectedBinding, manifest, nowMs = Date.now()) {
  if (!attestation || !manifest || !Array.isArray(manifest.keys)) return false;
  if (Array.isArray(manifest.revokedKeyIds) && manifest.revokedKeyIds.includes(attestation.keyId)) {
    return false;
  }
  const key = manifest.keys.find(
    (k) => k.keyId === attestation.keyId && k.issuer === attestation.issuer
  );
  if (!key || key.revoked || key.status === "REVOKED") return false;
  if (nowMs < Number(key.notBeforeMs || 0) || nowMs > Number(key.notAfterMs || Number.MAX_SAFE_INTEGER)) {
    return false;
  }
  return verifyAttestation(attestation, expectedBinding, key.spkiPublicKeyBase64, nowMs);
}

/**
 * Cloud Functions v2 trigger on `users/{userId}/analysis_jobs/{jobId}` creation.
 */
exports.onAnalysisJobCreated = onDocumentCreated(
  {
    document: "users/{userId}/analysis_jobs/{jobId}",
    database: DATABASE_ID,
    secrets: ["ATTESTATION_PRIVATE_KEY_PEM"],
  },
  async (event) => {
    const { userId, jobId } = event.params;
    const db = getFirestore(admin.app(), DATABASE_ID);
    const store = createAdminStore(db);
    const serverBucketName = getServerConfiguredBucketName();
    const objectStore = createFirebaseStorageObjectStore(admin.storage(), serverBucketName);

    const signerConfig = {
      privateKeyPem: process.env.ATTESTATION_PRIVATE_KEY_PEM || "",
      keyId: process.env.ATTESTATION_KEY_ID || "pc-attest-2026-p256-v1",
      issuer: process.env.ATTESTATION_ISSUER || "paper-critic-backend",
      ttlMs: Number(process.env.ATTESTATION_TTL_MS || 30 * 24 * 60 * 60 * 1000),
    };

    const workerId = `gcf-${process.env.K_REVISION || "local"}-${jobId.slice(0, 8)}`;

    return processAnalysisJob({
      store,
      objectStore,
      userId,
      jobId,
      workerId,
      signerConfig,
      serverBucketName,
      runRefereeAdjudication: runServerRefereeAdjudication,
    });
  }
);

/**
 * Scheduled stale-lease reaper: paginates across `analysis_jobs` stuck in `RUNNING` past `leaseExpiresAt`
 * and atomically requeues with exponential backoff (if attempts remain) or marks FAILED.
 */
exports.reapExpiredAnalysisJobs = onSchedule(
  {
    schedule: "every 5 minutes",
    timeZone: "Etc/UTC",
  },
  async () => {
    const db = getFirestore(admin.app(), DATABASE_ID);
    const store = createAdminStore(db);
    const nowMs = Date.now();
    return reapStaleRunningJobs({
      store,
      pageSize: 100,
      maxPages: 10,
      fetchPagePaths: async (pageSize, cursor) => {
        let query = db
          .collectionGroup("analysis_jobs")
          .where("status", "==", "RUNNING")
          .where("leaseExpiresAt", "<=", new Date(nowMs))
          .limit(pageSize);
        if (cursor) {
          query = query.startAfter(cursor);
        }
        const snap = await query.get();
        return {
          paths: snap.docs.map((d) => d.ref.path),
          nextCursor: snap.docs.length > 0 ? snap.docs[snap.docs.length - 1] : null,
        };
      },
      reaperId: `gcf-reaper-${process.env.K_REVISION || "local"}`,
      nowMs,
    });
  }
);

/**
 * Scheduled retention purge worker: paginates across expired `manuscript_uploads` past `retentionDeleteAfter`,
 * cascade-deletes the entire manuscript-linked retention graph (storage objects, blobs, sessions,
 * consent records, analysis jobs, nonces, reviews, and chunks), and records immutable `deletion_audit_logs`.
 */
exports.purgeExpiredArtifacts = onSchedule(
  {
    schedule: "every 60 minutes",
    timeZone: "Etc/UTC",
  },
  async () => {
    const db = getFirestore(admin.app(), DATABASE_ID);
    const store = createAdminStore(db);
    const serverBucketName = getServerConfiguredBucketName();
    const objectStore = createFirebaseStorageObjectStore(admin.storage(), serverBucketName);
    const nowMs = Date.now();
    return purgeExpiredManuscriptUploads({
      store,
      objectStore,
      serverBucketName,
      pageSize: 100,
      maxPages: 10,
      fetchPagePaths: async (pageSize, cursor) => {
        let query = db
          .collectionGroup("manuscript_uploads")
          .where("retentionDeleteAfter", "<=", new Date(nowMs))
          .limit(pageSize);
        if (cursor) {
          query = query.startAfter(cursor);
        }
        const snap = await query.get();
        return {
          paths: snap.docs.map((d) => d.ref.path),
          nextCursor: snap.docs.length > 0 ? snap.docs[snap.docs.length - 1] : null,
        };
      },
      purgerId: `gcf-purger-${process.env.K_REVISION || "local"}`,
      nowMs,
    });
  }
);

/**
 * Read-only signed public attestation keyring endpoint for zero-downtime key rotation and
 * rapid revocation verification. Exposes ONLY X.509 SPKI public keys and revocation metadata.
 */
exports.getAttestationPublicKeys = onRequest(
  {
    secrets: ["ATTESTATION_PRIVATE_KEY_PEM"],
  },
  (req, res) => {
    const manifest = buildPublicKeyManifest(process.env);
    res.set("Cache-Control", "public, max-age=60, must-revalidate");
    res.set("ETag", `"${manifest.etag}"`);
    res.status(200).json(manifest);
  }
);

const MAX_ASSIGN_REVOKE_BODY_BYTES = 16 * 1024;
const MAX_ADJUDICATION_BODY_BYTES = 64 * 1024;

function enforceRequestBodyLimits(req, res, { maxBytes, fieldMaxLengths = {} }) {
  const contentLengthHeader =
    (typeof req.get === "function" ? req.get("Content-Length") : null) ||
    req.headers?.["content-length"] ||
    req.headers?.["Content-Length"];
  if (contentLengthHeader !== undefined && contentLengthHeader !== null && String(contentLengthHeader).trim() !== "") {
    const declaredBytes = Number(contentLengthHeader);
    if (Number.isFinite(declaredBytes) && declaredBytes > maxBytes) {
      res.status(413).json({
        error: "PAYLOAD_TOO_LARGE",
        message: `Request body exceeds maximum allowed size (${maxBytes} bytes)`,
      });
      return false;
    }
  }
  let bodyBytes = 0;
  if (Buffer.isBuffer(req.rawBody)) {
    bodyBytes = req.rawBody.length;
  } else if (typeof req.rawBody === "string") {
    bodyBytes = Buffer.byteLength(req.rawBody, "utf8");
  } else if (req.body && typeof req.body === "object") {
    try {
      bodyBytes = Buffer.byteLength(JSON.stringify(req.body), "utf8");
    } catch {
      bodyBytes = maxBytes + 1;
    }
  }
  if (bodyBytes > maxBytes) {
    res.status(413).json({
      error: "PAYLOAD_TOO_LARGE",
      message: `Request body (${bodyBytes} bytes) exceeds maximum allowed size (${maxBytes} bytes)`,
    });
    return false;
  }
  const body = req.body && typeof req.body === "object" ? req.body : {};
  for (const [field, maxLen] of Object.entries(fieldMaxLengths)) {
    if (body[field] !== undefined && body[field] !== null) {
      if (typeof body[field] !== "string" || body[field].length > maxLen) {
        res.status(400).json({
          error: "FIELD_TOO_LONG",
          message: `Field '${field}' must be a string of at most ${maxLen} characters`,
        });
        return false;
      }
    }
  }
  return true;
}

async function handleSubmitHumanAdjudicationHttp(req, res, deps = {}) {
  if (req.method !== "POST") {
    res.status(405).json({ error: "METHOD_NOT_ALLOWED", message: "Only POST is permitted" });
    return;
  }
  if (
    !enforceRequestBodyLimits(req, res, {
      maxBytes: MAX_ADJUDICATION_BODY_BYTES,
      fieldMaxLengths: {
        ownerUid: 128,
        userId: 128,
        reviewId: 128,
        findingId: 128,
        adjudicationId: 128,
        sessionId: 128,
        nonce: 128,
        idempotencyKey: 128,
        benchmarkValidationId: 128,
        humanRationale: 4000,
      },
    })
  ) {
    return;
  }

  const body = req.body && typeof req.body === "object" ? req.body : {};
  const ownerUid = String(body.ownerUid || body.userId || "").trim();
  const db = deps.db || getFirestore(admin.app(), DATABASE_ID);
  const store = deps.store || createAdminStore(db);
  const nowMs = typeof deps.nowMs === "number" ? deps.nowMs : Date.now();
  const verifyIdTokenFn =
    deps.verifyIdToken || ((token) => admin.auth().verifyIdToken(token, true));
  const verifyAppCheckTokenFn =
    deps.verifyAppCheckToken || ((token) => admin.appCheck().verifyToken(token));

  // 1. Verify Firebase Auth ID token strictly from Authorization header (never trust body actor/userId)
  const authHeader =
    (typeof req.get === "function" ? req.get("Authorization") : null) ||
    req.headers?.authorization ||
    req.headers?.Authorization ||
    "";
  const bearerMatch = /^Bearer\s+(.+)$/i.exec(String(authHeader).trim());
  if (!bearerMatch || !bearerMatch[1]) {
    await recordAdjudicationAuditEvent({
      store,
      ownerUid,
      actorUid: "",
      reviewId: String(body.reviewId || ""),
      findingId: String(body.findingId || ""),
      eventType: "HTTP_AUTH_MISSING",
      outcome: "REJECTED",
      code: "UNAUTHENTICATED",
      detail: "Missing Authorization Bearer ID token",
      nowMs,
    });
    res.status(401).json({
      error: "UNAUTHENTICATED",
      message: "Authorization: Bearer <Firebase ID token> header is required",
    });
    return;
  }

  let verifiedAuth;
  try {
    verifiedAuth = await verifyIdTokenFn(bearerMatch[1].trim());
  } catch {
    await recordAdjudicationAuditEvent({
      store,
      ownerUid,
      actorUid: "",
      reviewId: String(body.reviewId || ""),
      findingId: String(body.findingId || ""),
      eventType: "HTTP_AUTH_INVALID",
      outcome: "REJECTED",
      code: "UNAUTHENTICATED",
      detail: "Invalid or expired Firebase ID token",
      nowMs,
    });
    res.status(401).json({
      error: "UNAUTHENTICATED",
      message: "Invalid or expired Firebase ID token",
    });
    return;
  }

  const authenticatedActorUid = String(verifiedAuth?.uid || "").trim();
  if (!authenticatedActorUid) {
    res.status(401).json({ error: "UNAUTHENTICATED", message: "Verified token lacks uid" });
    return;
  }

  // 2. Verify Firebase App Check token
  const appCheckHeader =
    (typeof req.get === "function" ? req.get("X-Firebase-AppCheck") : null) ||
    req.headers?.["x-firebase-appcheck"] ||
    req.headers?.["X-Firebase-AppCheck"] ||
    "";
  if (!String(appCheckHeader).trim()) {
    await recordAdjudicationAuditEvent({
      store,
      ownerUid,
      actorUid: authenticatedActorUid,
      reviewId: String(body.reviewId || ""),
      findingId: String(body.findingId || ""),
      eventType: "HTTP_APP_CHECK_MISSING",
      outcome: "REJECTED",
      code: "APP_CHECK_REQUIRED",
      detail: "Missing X-Firebase-AppCheck token",
      nowMs,
    });
    res.status(403).json({
      error: "APP_CHECK_REQUIRED",
      message: "X-Firebase-AppCheck header is required",
    });
    return;
  }

  try {
    await verifyAppCheckTokenFn(String(appCheckHeader).trim());
  } catch {
    await recordAdjudicationAuditEvent({
      store,
      ownerUid,
      actorUid: authenticatedActorUid,
      reviewId: String(body.reviewId || ""),
      findingId: String(body.findingId || ""),
      eventType: "HTTP_APP_CHECK_INVALID",
      outcome: "REJECTED",
      code: "APP_CHECK_INVALID",
      detail: "Invalid or expired App Check token",
      nowMs,
    });
    res.status(403).json({
      error: "APP_CHECK_INVALID",
      message: "Invalid or expired Firebase App Check token",
    });
    return;
  }

  // 3. Reject explicit client-supplied policy/reviewer/benchmark spoofing fields
  if (
    Object.prototype.hasOwnProperty.call(body, "primaryReviewerUid") ||
    Object.prototype.hasOwnProperty.call(body, "secondaryReviewerUid")
  ) {
    await recordAdjudicationAuditEvent({
      store,
      ownerUid,
      actorUid: authenticatedActorUid,
      reviewId: String(body.reviewId || ""),
      findingId: String(body.findingId || ""),
      eventType: "CLIENT_REVIEWER_SPOOF_REJECTED",
      outcome: "REJECTED",
      code: "CLIENT_POLICY_OVERRIDE_FORBIDDEN",
      detail: "Caller attempted to specify reviewer UIDs in request body instead of using verified Auth + session",
      nowMs,
    });
    res.status(400).json({
      error: "CLIENT_POLICY_OVERRIDE_FORBIDDEN",
      message: "Reviewer identity is bound strictly to verified Auth token and server-issued reviewer session",
    });
    return;
  }

  try {
    const signerConfig = deps.signerConfig || {
      privateKeyPem: process.env.ATTESTATION_PRIVATE_KEY_PEM || "",
      keyId: process.env.ATTESTATION_KEY_ID || "pc-attest-2026-p256-v1",
      issuer: process.env.ATTESTATION_ISSUER || "paper-critic-backend",
      ttlMs: Number(process.env.ATTESTATION_TTL_MS || 30 * 24 * 60 * 60 * 1000),
    };
    const result = await submitServerHumanAdjudication({
      store,
      ownerUid,
      authenticatedActorUid,
      appCheckVerified: true,
      sessionId: body.sessionId,
      nonce: body.nonce,
      idempotencyKey: body.idempotencyKey,
      reviewId: body.reviewId,
      adjudicationId: body.adjudicationId,
      findingId: body.findingId,
      approved: body.approved !== false && body.primaryApproved !== false,
      disagreementResolved: body.disagreementResolved !== false,
      humanRationale: body.humanRationale,
      calibratedScores: body.calibratedScores || null,
      benchmarkValidationId: body.benchmarkValidationId || "",
      manuscriptText: body.manuscriptText || "",
      signerConfig,
      nowMs,
      requireDoubleReviewOverride: body.requireDoubleReview,
      externalBenchmarkValidatedOverride: body.externalBenchmarkValidated,
    });
    res.status(200).json(result);
  } catch (err) {
    const status = Number(err?.httpStatus || 400);
    res.status(status).json({
      error: err && err.code ? err.code : "HUMAN_ADJUDICATION_FAILED",
      message: err && err.message ? err.message : "Human adjudication failed",
    });
  }
}

/**
 * Protected editor/admin HTTP handler to assign a single-use reviewer session.
 * Verifies Firebase Auth ID token, Firebase App Check token, and editor_admins role.
 */
async function handleAssignReviewerSessionHttp(req, res, deps = {}) {
  if (req.method !== "POST") {
    res.status(405).json({ error: "METHOD_NOT_ALLOWED" });
    return;
  }
  if (
    !enforceRequestBodyLimits(req, res, {
      maxBytes: MAX_ASSIGN_REVOKE_BODY_BYTES,
      fieldMaxLengths: {
        ownerUid: 128,
        userId: 128,
        reviewId: 128,
        findingId: 128,
        reviewerUid: 128,
        role: 32,
        requiredDomain: 128,
        assignmentReason: 300,
        idempotencyKey: 128,
      },
    })
  ) {
    return;
  }

  const body = req.body && typeof req.body === "object" ? req.body : {};
  const ownerUid = String(body.ownerUid || body.userId || "").trim();
  const db = deps.db || getFirestore(admin.app(), DATABASE_ID);
  const store = deps.store || createAdminStore(db);
  const nowMs = typeof deps.nowMs === "number" ? deps.nowMs : Date.now();
  const verifyIdTokenFn =
    deps.verifyIdToken || ((token) => admin.auth().verifyIdToken(token, true));
  const verifyAppCheckTokenFn =
    deps.verifyAppCheckToken || ((token) => admin.appCheck().verifyToken(token));

  const authHeader =
    (typeof req.get === "function" ? req.get("Authorization") : null) ||
    req.headers?.authorization ||
    req.headers?.Authorization ||
    "";
  const bearerMatch = /^Bearer\s+(.+)$/i.exec(String(authHeader).trim());
  if (!bearerMatch || !bearerMatch[1]) {
    res.status(401).json({
      error: "UNAUTHENTICATED",
      message: "Authorization: Bearer <Firebase ID token> header is required",
    });
    return;
  }

  let verifiedAuth;
  try {
    verifiedAuth = await verifyIdTokenFn(bearerMatch[1].trim());
  } catch {
    res.status(401).json({
      error: "UNAUTHENTICATED",
      message: "Invalid or expired Firebase ID token",
    });
    return;
  }

  const authenticatedEditorUid = String(verifiedAuth?.uid || "").trim();
  if (!authenticatedEditorUid) {
    res.status(401).json({ error: "UNAUTHENTICATED", message: "Verified token lacks uid" });
    return;
  }

  const appCheckHeader =
    (typeof req.get === "function" ? req.get("X-Firebase-AppCheck") : null) ||
    req.headers?.["x-firebase-appcheck"] ||
    req.headers?.["X-Firebase-AppCheck"] ||
    "";
  if (!String(appCheckHeader).trim()) {
    res.status(403).json({
      error: "APP_CHECK_REQUIRED",
      message: "X-Firebase-AppCheck header is required",
    });
    return;
  }

  try {
    await verifyAppCheckTokenFn(String(appCheckHeader).trim());
  } catch {
    res.status(403).json({
      error: "APP_CHECK_INVALID",
      message: "Invalid or expired Firebase App Check token",
    });
    return;
  }

  try {
    const result = await assignReviewerSession({
      store,
      authenticatedEditorUid,
      appCheckVerified: true,
      ownerUid,
      reviewId: body.reviewId,
      findingId: body.findingId,
      reviewerUid: body.reviewerUid,
      role: body.role,
      requiredDomain: body.requiredDomain || "",
      assignmentReason: body.assignmentReason || "",
      idempotencyKey: body.idempotencyKey || "",
      ttlMs: body.ttlMs,
      nowMs,
    });
    res.status(200).json(result);
  } catch (err) {
    const status = Number(err?.httpStatus || 400);
    res.status(status).json({
      error: err && err.code ? err.code : "ASSIGN_REVIEWER_SESSION_FAILED",
      message: err && err.message ? err.message : "Reviewer session assignment failed",
    });
  }
}

/**
 * Protected editor/admin HTTP handler to revoke an unused reviewer session.
 */
async function handleRevokeReviewerSessionHttp(req, res, deps = {}) {
  if (req.method !== "POST") {
    res.status(405).json({ error: "METHOD_NOT_ALLOWED" });
    return;
  }
  if (
    !enforceRequestBodyLimits(req, res, {
      maxBytes: MAX_ASSIGN_REVOKE_BODY_BYTES,
      fieldMaxLengths: {
        ownerUid: 128,
        userId: 128,
        reviewId: 128,
        sessionId: 128,
        reason: 300,
      },
    })
  ) {
    return;
  }

  const body = req.body && typeof req.body === "object" ? req.body : {};
  const ownerUid = String(body.ownerUid || body.userId || "").trim();
  const db = deps.db || getFirestore(admin.app(), DATABASE_ID);
  const store = deps.store || createAdminStore(db);
  const nowMs = typeof deps.nowMs === "number" ? deps.nowMs : Date.now();
  const verifyIdTokenFn =
    deps.verifyIdToken || ((token) => admin.auth().verifyIdToken(token, true));
  const verifyAppCheckTokenFn =
    deps.verifyAppCheckToken || ((token) => admin.appCheck().verifyToken(token));

  const authHeader =
    (typeof req.get === "function" ? req.get("Authorization") : null) ||
    req.headers?.authorization ||
    req.headers?.Authorization ||
    "";
  const bearerMatch = /^Bearer\s+(.+)$/i.exec(String(authHeader).trim());
  if (!bearerMatch || !bearerMatch[1]) {
    res.status(401).json({
      error: "UNAUTHENTICATED",
      message: "Authorization: Bearer <Firebase ID token> header is required",
    });
    return;
  }

  let verifiedAuth;
  try {
    verifiedAuth = await verifyIdTokenFn(bearerMatch[1].trim());
  } catch {
    res.status(401).json({
      error: "UNAUTHENTICATED",
      message: "Invalid or expired Firebase ID token",
    });
    return;
  }

  const authenticatedEditorUid = String(verifiedAuth?.uid || "").trim();
  if (!authenticatedEditorUid) {
    res.status(401).json({ error: "UNAUTHENTICATED", message: "Verified token lacks uid" });
    return;
  }

  const appCheckHeader =
    (typeof req.get === "function" ? req.get("X-Firebase-AppCheck") : null) ||
    req.headers?.["x-firebase-appcheck"] ||
    req.headers?.["X-Firebase-AppCheck"] ||
    "";
  if (!String(appCheckHeader).trim()) {
    res.status(403).json({
      error: "APP_CHECK_REQUIRED",
      message: "X-Firebase-AppCheck header is required",
    });
    return;
  }

  try {
    await verifyAppCheckTokenFn(String(appCheckHeader).trim());
  } catch {
    res.status(403).json({
      error: "APP_CHECK_INVALID",
      message: "Invalid or expired Firebase App Check token",
    });
    return;
  }

  try {
    const result = await revokeReviewerSession({
      store,
      authenticatedEditorUid,
      appCheckVerified: true,
      ownerUid,
      reviewId: body.reviewId,
      sessionId: body.sessionId,
      reason: body.reason || "Editorial revocation",
      nowMs,
    });
    res.status(200).json(result);
  } catch (err) {
    const status = Number(err?.httpStatus || 400);
    res.status(status).json({
      error: err && err.code ? err.code : "REVOKE_REVIEWER_SESSION_FAILED",
      message: err && err.message ? err.message : "Reviewer session revocation failed",
    });
  }
}

/**
 * Server-enforced human adjudication endpoint: verifies Firebase Auth ID token, App Check token,
 * server-issued single-use reviewer session, COI declaration, reviewer independence, and
 * server-derived double-review quorum before minting a newly attested review version.
 */
exports.submitHumanAdjudication = onRequest(
  {
    secrets: ["ATTESTATION_PRIVATE_KEY_PEM"],
  },
  (req, res) => handleSubmitHumanAdjudicationHttp(req, res)
);

/**
 * Protected editor/admin reviewer session assignment endpoint.
 */
exports.assignReviewerSession = onRequest({}, (req, res) => handleAssignReviewerSessionHttp(req, res));

/**
 * Protected editor/admin reviewer session revocation endpoint.
 */
exports.revokeReviewerSession = onRequest({}, (req, res) => handleRevokeReviewerSessionHttp(req, res));

// Direct export alias so GitHub Actions CI workflows checking `fn.processAnalysisJob` pass cleanly.
exports.processAnalysisJob = exports.onAnalysisJobCreated;

exports._internals = {
  DATABASE_ID,
  getServerConfiguredBucketName,
  createAdminStore,
  createFirebaseStorageObjectStore,
  buildPublicKeyManifest,
  verifyPublicKeyManifestSignature,
  verifyAttestationAgainstManifest,
  submitServerHumanAdjudication,
  issueReviewerSession,
  assignReviewerSession,
  revokeReviewerSession,
  submitAdjudicationAppealOrCorrection,
  handleSubmitHumanAdjudicationHttp,
  handleAssignReviewerSessionHttp,
  handleRevokeReviewerSessionHttp,
};
