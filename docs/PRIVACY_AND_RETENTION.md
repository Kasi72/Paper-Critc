# Privacy, Storage, Consent, and Retention Architecture

## 1. Sensitive Artifact Storage Separation

Unpublished manuscripts and replication code are sensitive research artifacts. Paper Critic enforces a strict split between metadata/digests in Firestore and large artifact bytes in private object storage:

- **`PRIVATE_OBJECT_STORE` mode (required for manuscripts > 64 KB or code > 32 KB):**
  - Manuscript and code bytes are stored under owner-isolated private Cloud Storage paths: `private_artifacts/{userId}/{uploadId}/...`.
  - Encryption at rest uses Cloud Storage AES-256 (`CMEK_OR_GOOGLE_MANAGED_AES256`) or client-envelope encryption (`CLIENT_ENVELOPE_AES256_GCM`).
  - The Firestore `users/{userId}/manuscript_uploads/{uploadId}` document stores **only** metadata, byte sizes, SHA-256 digests, and the owner-confined object path — `firestore.rules` explicitly forbids inline plaintext fields in `PRIVATE_OBJECT_STORE` mode.
- **`INLINE_BOUNDED` mode (small excerpts <= 64 KB):**
  - Strictly capped at 65,536 bytes for `manuscriptText` and 32,768 bytes for `replicationCodeText` in both `firestore.rules` and `functions/src/refereeEngine.js`. Oversized inline uploads are rejected (`PAYLOAD_TOO_LARGE` / Firestore rule denial).
- **Immutability:** `manuscript_uploads` and `consent_records` documents are immutable after creation (`allow update: if false`), preventing post-consent tampering.

## 2. Cryptographic Consent Record Binding

Before any server-side analysis job is created, the client persists an immutable `users/{userId}/consent_records/{consentId}` record containing:
- `userId`, `uploadId`, `manuscriptUploadPath`
- `manuscriptSha256`, optional `replicationCodeSha256`, optional `pdfVisionDigestSha256`
- `purpose` (`SERVER_REFEREE_ANALYSIS` or `SERVER_ATTESTATION_REVALIDATION`)
- `providerRoute`, `modelId`, `policyVersion`, `termsVersion`, `approvedAtMs`, and `approvedAt`
- `canonicalConsentDigestSha256` (SHA-256 over the `paper_critic_consent_v1` canonical string)

The backend worker (`functions/src/consentVerifier.js`) transactionally reads `job.consentRecordPath`, verifies ownership, upload/digest binding, and 24-hour freshness, and recomputes the canonical SHA-256 digest server-side before allowing `consentVerified = true`. Fabricated or mismatched digests fail closed with `CONSENT_VERIFICATION_FAILED`.

## 3. Retention Purge & Immutable Deletion Audit Logs

- Every `manuscript_uploads` document carries a `retentionDeleteAfter` timestamp (default 7 days; bounded 1–30 days).
- Scheduled Cloud Function `purgeExpiredArtifacts` runs every 60 minutes, deletes expired upload documents and their backing private object-store files, and writes an immutable server-only `users/{userId}/deletion_audit_logs/{auditId}` record (`allow write: if false` for clients; owner read-only).
- Users may also delete their own `manuscript_uploads`, `consent_records`, `analysis_jobs`, and `reviews` directly at any time.

## 4. Scientific Scope & Human Adjudication Boundary

The server engine (`automated-screening-engine-v3`) is a **manuscript-bound automated screening and audit assistant with cryptographic provenance**. It produces only `SOURCE_LOCATED`, `ARITHMETIC_RECONSTRUCTED`, `RULE_SCREENED`, and `UNVERIFIED` evidence states and never labels automated output `EXPERT_VERIFIED` or `validationStatus = "VERIFIED"` without a completed blinded external expert benchmark and human scientific adjudication.
