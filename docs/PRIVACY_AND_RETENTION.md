# Privacy, Storage, Consent, and Retention Architecture

## 1. Server-Configured Private Artifact Upload & Generation Immutability

Unpublished manuscripts and replication code are sensitive research artifacts. Paper Critic enforces a strict split between metadata/digests in Firestore and large artifact bytes in private object storage, with zero client-controlled bucket names:

- **Server-Only Bucket Isolation (`storageProfileId = "DEFAULT_PRIVATE_ARTIFACTS"`):**
  - Clients can **never** supply or override an `artifactStorageBucket` name (`firestore.rules` and `functions/src/refereeEngine.js` reject any upload document specifying `artifactStorageBucket` with `INVALID_STORAGE_BUCKET`).
  - The backend worker resolves the bucket exclusively from server configuration (`process.env.PAPER_CRITIC_PRIVATE_BUCKET`).
- **End-to-End Streaming Upload & Completion Receipt (`PRIVATE_OBJECT_STORE`):**
  - `ReviewRepository.streamPrivateArtifactUpload(...)` streams the manuscript and optional replication code `InputStream` in bounded 32 KB chunks while computing the exact SHA-256 digest and byte count in a single pass.
  - Each upload session writes immutable owner-scoped object chunks (`users/{userId}/private_object_blobs/{sessionId}_chunk_{i}`) and an immutable completion receipt (`users/{userId}/upload_sessions/{sessionId}`) recording `storageProfileId = "DEFAULT_PRIVATE_ARTIFACTS"`, `artifactStoragePath`, `objectGeneration`, `etag`, `byteSize`, `sha256Hex`, and `status = "COMPLETED"`.
  - `ReviewRepository.createManuscriptUpload(storageMode = PRIVATE_OBJECT_STORE, ...)` rejects metadata-only creation and binds `uploadSessionId`, `manuscriptObjectGeneration`, and `manuscriptObjectEtag` into `users/{userId}/manuscript_uploads/{uploadId}`.
  - Before analysis, the backend verifies both the SHA-256 content digest and the exact `manuscriptObjectGeneration` + `manuscriptObjectEtag` against the stored object and completion receipt, rejecting post-consent object replacement (`OBJECT_GENERATION_MISMATCH`).
- **`INLINE_BOUNDED` mode (small excerpts <= 64 KB):**
  - Strictly capped at 65,536 bytes for `manuscriptText` and 32,768 bytes for `replicationCodeText` in both `firestore.rules` and `functions/src/refereeEngine.js`.
- **Immutability:** `upload_sessions`, `private_object_blobs`, `manuscript_uploads`, and `consent_records` documents are immutable after creation (`allow update: if false`).

## 2. Mode-Bound & Operation-Bound Cryptographic Consent Record

Before any server-side analysis job is created, the client persists an immutable `users/{userId}/consent_records/{consentId}` record containing:
- `userId`, `uploadId`, `manuscriptUploadPath`, optional `manuscriptObjectGeneration`, optional `manuscriptObjectEtag`
- `manuscriptSha256`, optional `replicationCodeSha256`, optional `pdfVisionDigestSha256`
- `reviewMode` (`POST_PUBLICATION_APPRAISAL`, `JOURNAL_REFEREE`, or `CLINICAL_EVIDENCE_APPRAISAL`)
- `purpose` (`SERVER_REFEREE_ANALYSIS`, `SERVER_ATTESTATION_REVALIDATION`, or `CLINICAL_EVIDENCE_SCREENING`)
- `providerRoute`, `modelId`, `policyVersion`, `termsVersion`, `approvedAtMs`, and `approvedAt`
- `canonicalConsentDigestSha256` (SHA-256 over the `paper_critic_consent_v1` canonical string including `reviewMode` and `purpose`)

Clinical evidence mode (`CLINICAL_EVIDENCE_APPRAISAL`) requires explicit clinical purpose and policy approval (`purpose == "CLINICAL_EVIDENCE_SCREENING"` and `policyVersion == "clinical-privacy-v1"`), enforced in `ReviewRepository.kt`, `firestore.rules`, and `functions/src/consentVerifier.js`. Consent granted for `POST_PUBLICATION_APPRAISAL` or `JOURNAL_REFEREE` is rejected if replayed for a `CLINICAL_EVIDENCE_APPRAISAL` job.

## 3. Full Retention Graph Cascade Purge & Immutable Deletion Audit Logs

- Every `manuscript_uploads` document carries a `retentionDeleteAfter` timestamp (default 7 days; bounded 1–30 days).
- Scheduled Cloud Function `purgeExpiredArtifacts` paginates across expired upload documents until exhaustion (or `maxPages`) and executes an idempotent cascade purge across the entire manuscript-linked retention graph:
  1. Backing private storage objects (`artifactStoragePath`, `codeStoragePath`) in the server-configured bucket
  2. Streamed private object blobs (`users/{userId}/private_object_blobs/*`)
  3. Upload session completion receipts (`users/{userId}/upload_sessions/{sessionId}`)
  4. Linked `consent_records/{consentId}`
  5. Linked `analysis_jobs/{jobId}` and their replay-protection `analysis_nonces/{nonce}`
  6. Linked `reviews/{reviewId}` (including versioned revalidation lineage reviews) and child `findings_chunks` + `narrative_chunks`
  7. The `manuscript_uploads/{uploadId}` document itself
- Preserves only a minimal, content-free immutable `users/{userId}/deletion_audit_logs/del_{uploadId}` record containing the deletion scope counts (`deletedCounts`), `outcome = "PURGED_COMPLETE"`, and timestamps.

## 4. Scientific Scope, Screening Signals, & Human Adjudication Boundary

The server engine (`automated-screening-engine-v3`) is a **manuscript-bound automated screening and audit assistant with cryptographic provenance; human scientific adjudication required**:
- Produces only `SOURCE_LOCATED`, `ARITHMETIC_RECONSTRUCTED`, `RULE_SCREENED`, and `UNVERIFIED` evidence states and never emits `EXPERT_VERIFIED` or `validationStatus = "VERIFIED"` without a completed blinded external expert benchmark and human scientific adjudication.
- Withholds uncalibrated 1–10 academic rubric scores and composite `credibilityScore` on automated outputs (`credibilityScore = 0`, all 6 numeric axis scores `0`, `scoringStatus = "SCREENING_SIGNALS_ONLY"`, with qualitative `screeningSignals` per axis).
- Classifies quantitative ratio/CI/p-value and 2x2 checks as narrow `ARITHMETIC_CONSISTENCY_SCREEN` checks with explicit `assumptions`, `roundingTolerance`, `modelContext`, `multiplicityContext`, `INDETERMINATE` boundary states, and `humanReviewRequired` routing.

## 5. Blinded Reviewer Anonymity Policy (`DOUBLE_BLIND_OPAQUE_PER_ADJUDICATION_POST_PUBLICATION_PRESERVED`)

- **Post-Publication Anonymity Preserved:** Reviewer identities (`primaryReviewerUid`, `secondaryReviewerUid`), COI disclosures, and session IDs are stored exclusively in server-only collections (`human_adjudications/*`, `confidential_reviewer_ledger/*`, `security_audit_events/*`) with `allow read, write: if false` in `firestore.rules`. Anonymity is preserved indefinitely, including after publication.
- **Opaque Non-Correlatable Per-Adjudication Tags:** Owner-facing `redacted_adjudications/*` records NEVER emit deterministic UID-derived hashes. Each adjudication generates fresh cryptographically random opaque tags (`ADJ-TAG-<16hex>`) via `crypto.randomBytes(8)`, preventing manuscript owners from linking a reviewer across multiple findings, revisions, appeals, or role changes (`PRIMARY` vs `SECONDARY`).
- **Owner Audit Event Minimization:** Owner-readable `users/{ownerUid}/adjudication_audit_events/*` documents strictly omit `actorUid`, `actorPseudonym`, `sessionId`, and `reviewerUid` (enforced both in server writers and `firestore.rules`).

## 6. Historical Repository Artifact Governance (Previously Committed Manuscript PDFs)

- **Current Tree Enforcement:** No `.pdf` files are permitted in the repository tree; CI enforces a repo-wide zero-PDF check on every commit.
- **Historical Git Object Audit & Owner-Approved History Purge:** Although manuscript PDFs were removed from the current working tree, prior commits in public Git history retain historical blobs unless rewritten. Purging Git history is a destructive operation that invalidates commit SHAs, forks, and open PRs and therefore requires **explicit repository-owner approval** before execution:
  1. Audit all historical PDFs in Git history:
     `git log --all --stat -- '*.pdf'`
  2. Obtain written approval from the repository owner and notify all collaborators.
  3. Run a deterministic mirror scrub using `git filter-repo` (never ad-hoc manual edits):
     `git filter-repo --path-glob '*.pdf' --invert-paths`
  4. Force-push rewritten refs (`git push --force --all && git push --force --tags`), request GitHub Support cache/GC purge for dangling SHAs, and verify `git rev-list --objects --all | grep -i '\.pdf$'` returns zero lines.

