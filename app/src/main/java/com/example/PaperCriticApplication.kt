package com.example

import android.app.Application
import com.example.data.ai.referee.AttestationKeyRegistryLoader

/**
 * Production Application entrypoint for Paper Critic.
 * Initializes the pinned ECDSA P-256 [com.example.data.ai.referee.AttestationKeyRegistry] from
 * versioned app resources (`R.raw.attestation_keyring`) and optional build-time public key pins
 * so server-attested reviews verify cryptographically in production builds without test hooks.
 */
class PaperCriticApplication : Application() {
  override fun onCreate() {
    super.onCreate()
    AttestationKeyRegistryLoader.initializeProductionRegistry(
      context = this,
      buildConfigPublicKeySpkiB64 = BuildConfig.ATTESTATION_PUBLIC_KEY_SPKI_B64,
      buildConfigKeyId = BuildConfig.ATTESTATION_KEY_ID,
      buildConfigIssuer = BuildConfig.ATTESTATION_ISSUER,
      buildConfigRevokedKeyIds = BuildConfig.ATTESTATION_REVOKED_KEY_IDS
    )
  }
}
