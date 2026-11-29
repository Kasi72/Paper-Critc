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
          delete(path) {
            tx.delete(db.doc(path));
          },
        };
        return fn(wrapper);
      });
    },
  };
}

function createFirebaseStorageObjectStore(storage = admin.storage()) {
  return {
    async readUtf8(objectPath, bucketName = "") {
      const bucket = bucketName ? storage.bucket(bucketName) : storage.bucket();
      const file = bucket.file(objectPath);
      const [exists] = await file.exists();
      if (!exists) {
        const err = new Error(`Object not found: ${objectPath}`);
        err.code = "OBJECT_NOT_FOUND";
        throw err;
      }
      const [buf] = await file.download();
      return buf.toString("utf8");
    },
    async deleteObject(objectPath, bucketName = "") {
      const bucket = bucketName ? storage.bucket(bucketName) : storage.bucket();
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
    keyMap.set(entry.keyId, {
      keyId: String(entry.keyId).trim(),
      issuer: String(entry.issuer || issuer).trim(),
      algorithm: "SHA256withECDSA",
      status,
      spkiPublicKeyBase64: String(entry.spkiPublicKeyBase64).replace(/\s+/g, ""),
      notBeforeMs: Number(entry.notBeforeMs || 1700000000000),
      notAfterMs: Number(entry.notAfterMs || 2208988800000),
      rotatedAtMs: entry.rotatedAtMs ? Number(entry.rotatedAtMs) : null,
      revoked: isRevoked,
    });
  };

  // Optional JSON array of active/retired/revoked public keys for zero-downtime key rotation
  for (const jsonEnvName of ["ATTESTATION_KEYRING_JSON", "ATTESTATION_SECONDARY_PUBLIC_KEYS_JSON"]) {
    const rawJson = String(env[jsonEnvName] || "").trim();
    if (rawJson) {
      try {
        const parsed = JSON.parse(rawJson);
        const list = Array.isArray(parsed) ? parsed : Array.isArray(parsed.keys) ? parsed.keys : [];
        for (const item of list) registerKey(item);
      } catch {
        // Fail-safe: ignore malformed optional secondary keyring JSON rather than crashing manifest generation
      }
    }
  }

  // Primary active key from explicit SPKI or derived from Secret Manager PEM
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

function verifyPublicKeyManifestSignature(manifest, trustedSpkiBase64) {
  if (!manifest || !manifest.manifestSignatureHex || !trustedSpkiBase64) return false;
  try {
    const canonicalPayload = buildCanonicalManifestSigningPayload(manifest);
    const spkiDer = Buffer.from(String(trustedSpkiBase64).replace(/\s+/g, ""), "base64");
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
    const objectStore = createFirebaseStorageObjectStore();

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
      runRefereeAdjudication: runServerRefereeAdjudication,
    });
  }
);

/**
 * Scheduled stale-lease reaper: scans `analysis_jobs` stuck in `RUNNING` past `leaseExpiresAt`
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
 * Scheduled retention purge worker: deletes expired `manuscript_uploads` and backing private
 * storage objects past `retentionDeleteAfter` and records immutable `deletion_audit_logs`.
 */
exports.purgeExpiredArtifacts = onSchedule(
  {
    schedule: "every 60 minutes",
    timeZone: "Etc/UTC",
  },
  async () => {
    const db = getFirestore(admin.app(), DATABASE_ID);
    const store = createAdminStore(db);
    const objectStore = createFirebaseStorageObjectStore();
    const nowMs = Date.now();
    const expiredSnap = await db
      .collectionGroup("manuscript_uploads")
      .where("retentionDeleteAfter", "<=", new Date(nowMs))
      .limit(100)
      .get();

    const candidateUploadPaths = expiredSnap.docs.map((d) => d.ref.path);
    return purgeExpiredManuscriptUploads({
      store,
      objectStore,
      candidateUploadPaths,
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

// Backwards-compatible non-enumerable alias so older CI workflows checking `fn.processAnalysisJob`
// continue to pass without causing Firebase Functions discovery (`Object.keys(exports)`) to deploy
// a duplicate Firestore trigger alongside `onAnalysisJobCreated`.
Object.defineProperty(exports, "processAnalysisJob", {
  value: exports.onAnalysisJobCreated,
  enumerable: false,
  configurable: true,
});

exports._internals = {
  DATABASE_ID,
  createAdminStore,
  createFirebaseStorageObjectStore,
  buildPublicKeyManifest,
  verifyPublicKeyManifestSignature,
  verifyAttestationAgainstManifest,
};
