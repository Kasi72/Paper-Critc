"use strict";

const crypto = require("node:crypto");
const admin = require("firebase-admin");
const { getFirestore } = require("firebase-admin/firestore");
const { onDocumentCreated } = require("firebase-functions/v2/firestore");
const { onSchedule } = require("firebase-functions/v2/scheduler");
const { onRequest } = require("firebase-functions/v2/https");
const { processAnalysisJob, reapStaleRunningJobs } = require("./src/jobWorker");
const { runServerRefereeAdjudication } = require("./src/refereeEngine");
const { exportSpkiBase64FromPublicKey } = require("./src/attestationSigner");

if (!admin.apps.length) {
  admin.initializeApp();
}

const DATABASE_ID =
  process.env.PAPER_CRITIC_DATABASE_ID ||
  "ai-studio-android-papercri-b7c56eb2-1b60-463f-b289-9f634f00fb9e";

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
        };
        return fn(wrapper);
      });
    },
  };
}

/**
 * Derives the public X.509 SPKI keyring manifest from the active backend signing key(s)
 * and optional rotation/revocation env vars. NEVER exposes private key material.
 */
function buildPublicKeyManifest(env = process.env) {
  const issuer = env.ATTESTATION_ISSUER || "paper-critic-backend";
  const keyId = env.ATTESTATION_KEY_ID || "pc-attest-2026-p256-v1";
  const revokedIds = String(env.ATTESTATION_REVOKED_KEY_IDS || "")
    .split(",")
    .map((s) => s.trim())
    .filter(Boolean);
  const keys = [];

  if (env.ATTESTATION_PUBLIC_KEY_SPKI_B64) {
    keys.push({
      keyId,
      issuer,
      algorithm: "SHA256withECDSA",
      spkiPublicKeyBase64: String(env.ATTESTATION_PUBLIC_KEY_SPKI_B64).replace(/\s+/g, ""),
      notBeforeMs: Number(env.ATTESTATION_KEY_NOT_BEFORE_MS || 1700000000000),
      notAfterMs: Number(env.ATTESTATION_KEY_NOT_AFTER_MS || 2208988800000),
      revoked: revokedIds.includes(keyId),
    });
  } else if (env.ATTESTATION_PRIVATE_KEY_PEM && env.ATTESTATION_PRIVATE_KEY_PEM.includes("PRIVATE KEY")) {
    const pubPem = crypto
      .createPublicKey(env.ATTESTATION_PRIVATE_KEY_PEM)
      .export({ type: "spki", format: "pem" });
    keys.push({
      keyId,
      issuer,
      algorithm: "SHA256withECDSA",
      spkiPublicKeyBase64: exportSpkiBase64FromPublicKey(pubPem),
      notBeforeMs: Number(env.ATTESTATION_KEY_NOT_BEFORE_MS || 1700000000000),
      notAfterMs: Number(env.ATTESTATION_KEY_NOT_AFTER_MS || 2208988800000),
      revoked: revokedIds.includes(keyId),
    });
  }

  return {
    schemaVersion: 1,
    issuer,
    publishedAtMs: Date.now(),
    revokedKeyIds: revokedIds,
    keys,
  };
}

/**
 * Cloud Functions v2 trigger on `users/{userId}/analysis_jobs/{jobId}` creation.
 * Atomically leases the job, retrieves the authenticated manuscript upload, recomputes all
 * digests server-side, runs the real deterministic scientific referee engine, validates the
 * canonical review output strictly before signing, signs `ServerAttestation` using Secret Manager
 * `ATTESTATION_PRIVATE_KEY_PEM`, and persists the attested review via Admin SDK.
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

    const signerConfig = {
      privateKeyPem: process.env.ATTESTATION_PRIVATE_KEY_PEM || "",
      keyId: process.env.ATTESTATION_KEY_ID || "pc-attest-2026-p256-v1",
      issuer: process.env.ATTESTATION_ISSUER || "paper-critic-backend",
      ttlMs: Number(process.env.ATTESTATION_TTL_MS || 30 * 24 * 60 * 60 * 1000),
    };

    const workerId = `gcf-${process.env.K_REVISION || "local"}-${jobId.slice(0, 8)}`;

    return processAnalysisJob({
      store,
      userId,
      jobId,
      workerId,
      signerConfig,
      runRefereeAdjudication: runServerRefereeAdjudication,
    });
  }
);

/**
 * Scheduled stale-lease reaper: scans `analysis_jobs` stuck in `RUNNING` past `leaseExpiresAt`
 * and atomically requeues (if attempts remain) or marks FAILED with a recovery audit event.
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
    const staleSnap = await db
      .collectionGroup("analysis_jobs")
      .where("status", "==", "RUNNING")
      .where("leaseExpiresAt", "<=", new Date(nowMs))
      .limit(100)
      .get();

    const candidateJobPaths = staleSnap.docs.map((d) => d.ref.path);
    return reapStaleRunningJobs({
      store,
      candidateJobPaths,
      reaperId: `gcf-reaper-${process.env.K_REVISION || "local"}`,
      nowMs,
    });
  }
);

/**
 * Read-only public attestation keyring endpoint for key rotation / revocation verification.
 * Exposes ONLY X.509 SPKI public keys and revocation metadata (never private keys).
 */
exports.getAttestationPublicKeys = onRequest(
  {
    secrets: ["ATTESTATION_PRIVATE_KEY_PEM"],
  },
  (req, res) => {
    res.set("Cache-Control", "public, max-age=300");
    res.status(200).json(buildPublicKeyManifest(process.env));
  }
);

exports._internals = {
  DATABASE_ID,
  createAdminStore,
  buildPublicKeyManifest,
};
