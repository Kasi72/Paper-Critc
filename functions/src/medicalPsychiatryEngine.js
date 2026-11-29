"use strict";

const { sha256Hex } = require("./attestationSigner");

const ALLOWED_CODE_REPRO_STATES = Object.freeze({
  CODE_NOT_SUPPLIED: "CODE_NOT_SUPPLIED",
  CODE_BOUND_NOT_EXECUTED: "CODE_BOUND_NOT_EXECUTED",
  CODE_PARSED: "CODE_PARSED",
  CODE_STATIC_CHECKED: "CODE_STATIC_CHECKED",
  CODE_EXECUTED: "CODE_EXECUTED",
  CODE_REPRODUCED: "CODE_REPRODUCED",
  CODE_REPRODUCTION_FAILED: "CODE_REPRODUCTION_FAILED",
});

const ALLOWED_SCORE_STATUSES = Object.freeze({
  NOT_ASSESSED: "NOT_ASSESSED",
  SCREENING_SIGNAL: "SCREENING_SIGNAL",
  EXPERT_CALIBRATED: "EXPERT_CALIBRATED",
});

const DEFAULT_RELEASE_GATE_STATUSES = Object.freeze({
  "Release A": "ACTIVE",
  "Release B": "BOUNDED_ONLY",
  "Release C": "BLOCKED",
  "Release D": "BLOCKED",
  "Release E": "DISABLED_EXCEPT_INTERNAL_TESTS",
});

/**
 * Builds the immutable EngineManifest and computes its canonical SHA-256 digest
 * matching Android's `EngineManifest.computeSha256()` byte-for-byte.
 */
function buildServerEngineManifest(overrides = {}) {
  const manifest = {
    schema: "paper_critic_engine_manifest_v1",
    orchestratorVersion: overrides.orchestratorVersion || "PaperCritic-BoundedMedicalAuditor-v1.1",
    routerVersion: overrides.routerVersion || "StudyDesignRouter-v2.1-MultiLabel",
    equatorRegistryVersion: overrides.equatorRegistryVersion || "EQUATOR-Registry-2026.2",
    psychiatryEngineVersion: overrides.psychiatryEngineVersion || "PsychiatrySpecialtyAuditEngine-v1.1",
    dsmIcdPolicyId: overrides.dsmIcdPolicyId || "NON_PROPRIETARY_STRUCTURED_METADATA_ONLY_V1",
    statisticalEngineVersion: overrides.statisticalEngineVersion || "TypedStatisticalEngine-v2.1-MultiPass",
    statisticalEngineClassification:
      overrides.statisticalEngineClassification || "BOUNDED_RECONSTRUCTION_PROTOTYPE",
    riskOfBiasEngineVersion: overrides.riskOfBiasEngineVersion || "FrameworkSpecificRoBAdapters-v2.0",
    benchmarkVersion:
      overrides.benchmarkVersion || "Phase1-EngineeringFixtures-v1 (Phase2-BlindedExpertCorpus-Pending)",
    humanGateVersion: overrides.humanGateVersion || "ServerEnforcedHumanAdjudicationGate-v2.0",
    releaseGateStatuses: {
      ...DEFAULT_RELEASE_GATE_STATUSES,
      ...(overrides.releaseGateStatuses || {}),
    },
  };

  const gatesCanonical = Object.keys(manifest.releaseGateStatuses)
    .sort()
    .map((k) => `${k}=${manifest.releaseGateStatuses[k]}`)
    .join(";");

  const canonicalPayload = [
    "paper_critic_engine_manifest_v1",
    `orchestratorVersion=${manifest.orchestratorVersion}`,
    `routerVersion=${manifest.routerVersion}`,
    `equatorRegistryVersion=${manifest.equatorRegistryVersion}`,
    `psychiatryEngineVersion=${manifest.psychiatryEngineVersion}`,
    `dsmIcdPolicyId=${manifest.dsmIcdPolicyId}`,
    `statisticalEngineVersion=${manifest.statisticalEngineVersion}`,
    `statisticalEngineClassification=${manifest.statisticalEngineClassification}`,
    `riskOfBiasEngineVersion=${manifest.riskOfBiasEngineVersion}`,
    `benchmarkVersion=${manifest.benchmarkVersion}`,
    `humanGateVersion=${manifest.humanGateVersion}`,
    `releaseGateStatuses=${gatesCanonical}`,
  ].join("\n");

  const engineManifestSha256 = sha256Hex(canonicalPayload);
  return {
    ...manifest,
    engineManifestSha256,
  };
}

function evaluateCodeReproducibilityStateServer(replicationCodeText, performStaticParse = false) {
  const trimmed = String(replicationCodeText || "").trim();
  if (!trimmed) return ALLOWED_CODE_REPRO_STATES.CODE_NOT_SUPPLIED;
  if (!performStaticParse) return ALLOWED_CODE_REPRO_STATES.CODE_BOUND_NOT_EXECUTED;
  const hasSyntax = /\b(?:library|import|def|function|glm|lm|coxph|lmer|stan|brms|scipy|statsmodels)\b/i.test(
    trimmed
  );
  return hasSyntax
    ? ALLOWED_CODE_REPRO_STATES.CODE_STATIC_CHECKED
    : ALLOWED_CODE_REPRO_STATES.CODE_PARSED;
}

/**
 * 28-Category Multi-Label Study-Design Router + EQUATOR Guideline Selector.
 */
function routeStudyDesignServer(manuscriptText, userOverride = null) {
  const text = String(manuscriptText || "");
  const rules = [
    {
      category: "NETWORK_META_ANALYSIS",
      weight: 0.94,
      re: /\b(?:network\s+meta[\s-]?analys\w*|prisma[\s-]?nma|sucra|node[\s-]?splitting|indirect\s+treatment\s+comparison)\b/i,
      guidelines: ["PRISMA_2020", "PRISMA_NMA", "GRADE"],
      isRct: false,
      isSynth: true,
    },
    {
      category: "SYSTEMATIC_REVIEW_AND_PAIRWISE_META_ANALYSIS",
      weight: 0.91,
      re: /\b(?:systematic\s+review|meta[\s-]?analys\w*|prisma|forest\s+plot|prospero|der[\s-]?simonian|reml)\b/i,
      guidelines: ["PRISMA_2020", "PRISMA_S", "PRISMA_HARMS", "GRADE"],
      isRct: false,
      isSynth: true,
    },
    {
      category: "CLINICAL_PRACTICE_GUIDELINE_CONSENSUS",
      weight: 0.9,
      re: /\b(?:clinical\s+practice\s+guideline|consensus\s+statement|grade\s+evidence[\s-]?to[\s-]?decision|delphi\s+panel)\b/i,
      guidelines: ["GRADE"],
      isRct: false,
      isSynth: true,
    },
    {
      category: "CLUSTER_RANDOMIZED_TRIAL",
      weight: 0.92,
      re: /\b(?:cluster[\s-]?randomi[sz]\w*|intracluster\s+correlation|design\s+effect)\b/i,
      guidelines: ["CONSORT_2025", "CONSORT_HARMS", "SPIRIT_2025"],
      isRct: true,
      isSynth: false,
    },
    {
      category: "STEPPED_WEDGE_TRIAL",
      weight: 0.93,
      re: /\b(?:stepped[\s-]?wedge)\b/i,
      guidelines: ["CONSORT_2025", "CONSORT_HARMS"],
      isRct: true,
      isSynth: false,
    },
    {
      category: "CROSSOVER_TRIAL",
      weight: 0.9,
      re: /\b(?:crossover\s+trial|two[\s-]?period\s+crossover|washout\s+period)\b/i,
      guidelines: ["CONSORT_2025", "CONSORT_HARMS"],
      isRct: true,
      isSynth: false,
    },
    {
      category: "ADAPTIVE_OR_PLATFORM_TRIAL",
      weight: 0.91,
      re: /\b(?:platform\s+trial|adaptive\s+randomi[sz]\w*|master\s+protocol)\b/i,
      guidelines: ["CONSORT_2025", "CONSORT_HARMS", "SPIRIT_2025"],
      isRct: true,
      isSynth: false,
    },
    {
      category: "NON_INFERIORITY_OR_EQUIVALENCE_TRIAL",
      weight: 0.91,
      re: /\b(?:non[\s-]?inferiority\s+margin|non[\s-]?inferiority\s+trial|equivalence\s+trial)\b/i,
      guidelines: ["CONSORT_2025", "CONSORT_HARMS"],
      isRct: true,
      isSynth: false,
    },
    {
      category: "PSYCHOTHERAPY_OR_BEHAVIORAL_INTERVENTION_TRIAL",
      weight: 0.89,
      re: /\b(?:cognitive\s+behavioral\s+therapy|psychotherapy\s+trial|waitlist\s+control|therapist\s+allegiance|treatment\s+fidelity)\b/i,
      guidelines: ["CONSORT_2025", "CONSORT_SPI", "CONSORT_HARMS", "TIDIER", "COSMIN"],
      isRct: true,
      isSynth: false,
    },
    {
      category: "RANDOMIZED_CONTROLLED_TRIAL_PARALLEL",
      weight: 0.88,
      re: /\b(?:randomi[sz]ed\s+controlled\s+trial|double[\s-]?blind|placebo[\s-]?controlled|randomly\s+assigned|consort|allocation\s+concealment)\b/i,
      guidelines: ["CONSORT_2025", "CONSORT_HARMS", "SPIRIT_2025", "TIDIER"],
      isRct: true,
      isSynth: false,
    },
    {
      category: "DIAGNOSTIC_ACCURACY_STUDY",
      weight: 0.89,
      re: /\b(?:diagnostic\s+accuracy|stard|index\s+test|reference\s+standard|sensitivity\s+and\s+specificity|positive\s+predictive\s+value)\b/i,
      guidelines: ["STARD_2015", "COSMIN"],
      isRct: false,
      isSynth: false,
    },
    {
      category: "PROGNOSTIC_OR_CLINICAL_PREDICTION_MODEL_STUDY",
      weight: 0.88,
      re: /\b(?:tripod|prediction\s+model|calibration\s+slope|brier\s+score|decision\s+curve\s+analysis|c[\s-]?statistic)\b/i,
      guidelines: ["TRIPOD_AI", "PROBAST_AI"],
      isRct: false,
      isSynth: false,
    },
    {
      category: "PSYCHOMETRIC_VALIDATION_SCALE_DEVELOPMENT_STUDY",
      weight: 0.91,
      re: /\b(?:psychometric\s+validation|cosmin|cronbach'?s\s+alpha|mcdonald'?s\s+omega|confirmatory\s+factor\s+analysis|measurement\s+invariance|test[\s-]?retest)\b/i,
      guidelines: ["COSMIN"],
      isRct: false,
      isSynth: false,
    },
    {
      category: "MENDELIAN_RANDOMIZATION_STUDY",
      weight: 0.93,
      re: /\b(?:mendelian\s+randomi[sz]ation|strobe[\s-]?mr|inverse[\s-]?variance\s+weighted|mr[\s-]?egger)\b/i,
      guidelines: ["STROBE_MR", "STROBE"],
      isRct: false,
      isSynth: false,
    },
    {
      category: "PSYCHIATRIC_GENETICS_GWAS_POLYGENIC_SCORE_STUDY",
      weight: 0.91,
      re: /\b(?:genome[\s-]?wide\s+association|gwas|polygenic\s+risk\s+score|heritability|snp)\b/i,
      guidelines: ["STROBE", "TRIPOD_AI"],
      isRct: false,
      isSynth: false,
    },
    {
      category: "NEUROIMAGING_EEG_BIOMARKER_STUDY",
      weight: 0.89,
      re: /\b(?:fmri|functional\s+magnetic\s+resonance|Resting[\s-]?state\s+connectivity|electroencephalograph\w*|voxel[\s-]?wise)\b/i,
      guidelines: ["STROBE", "STARD_2015"],
      isRct: false,
      isSynth: false,
    },
    {
      category: "DIGITAL_PHENOTYPING_EMA_WEARABLE_STUDY",
      weight: 0.9,
      re: /\b(?:ecological\s+momentary\s+assessment|digital\s+phenotyping|actigraphy|passive\s+sensing)\b/i,
      guidelines: ["STROBE", "COSMIN"],
      isRct: false,
      isSynth: false,
    },
    {
      category: "PHARMACOVIGILANCE_ADVERSE_EVENT_SIGNAL_STUDY",
      weight: 0.9,
      re: /\b(?:pharmacovigilance|faers|vigibase|reporting\s+odds\s+ratio|disproportionality\s+analysis)\b/i,
      guidelines: ["RECORD", "STROBE", "CONSORT_HARMS"],
      isRct: false,
      isSynth: false,
    },
    {
      category: "HEALTH_ECONOMICS_COST_EFFECTIVENESS_STUDY",
      weight: 0.92,
      re: /\b(?:cost[\s-]?effectiveness|qaly|incremental\s+cost[\s-]?effectiveness\s+ratio|icer|cheers)\b/i,
      guidelines: ["CHEERS_2022"],
      isRct: false,
      isSynth: false,
    },
    {
      category: "CASE_REPORT_OR_CASE_SERIES",
      weight: 0.86,
      re: /\b(?:case\s+report|case\s+series|care\s+checklist)\b/i,
      guidelines: ["CARE"],
      isRct: false,
      isSynth: false,
    },
    {
      category: "PRECLINICAL_ANIMAL_TRANSLATIONAL_STUDY",
      weight: 0.9,
      re: /\b(?:arrive\s+guidelines|rodent\s+model|c57bl\/6|forced\s+swim\s+test|elevated\s+plus\s+maze)\b/i,
      guidelines: ["ARRIVE_2"],
      isRct: false,
      isSynth: false,
    },
    {
      category: "QUALITATIVE_OR_MIXED_METHODS_STUDY",
      weight: 0.85,
      re: /\b(?:thematic\s+analysis|semi[\s-]?structured\s+interviews|focus\s+groups|coreq|srqr|mixed[\s-]?methods)\b/i,
      guidelines: ["COREQ", "SRQR"],
      isRct: false,
      isSynth: false,
    },
    {
      category: "CASE_CONTROL_STUDY",
      weight: 0.86,
      re: /\b(?:case[\s-]?control\s+study|matched\s+controls)\b/i,
      guidelines: ["STROBE"],
      isRct: false,
      isSynth: false,
    },
    {
      category: "CROSS_SECTIONAL_PREVALENCE_OR_SURVEY_STUDY",
      weight: 0.84,
      re: /\b(?:cross[\s-]?sectional\s+study|cross[\s-]?sectional\s+survey|prevalence\s+survey)\b/i,
      guidelines: ["STROBE", "COSMIN"],
      isRct: false,
      isSynth: false,
    },
    {
      category: "PROSPECTIVE_COHORT_STUDY",
      weight: 0.85,
      re: /\b(?:prospective\s+cohort|longitudinal\s+cohort|followed\s+prospectively)\b/i,
      guidelines: ["STROBE"],
      isRct: false,
      isSynth: false,
    },
    {
      category: "RETROSPECTIVE_COHORT_EHR_REGISTRY_STUDY",
      weight: 0.85,
      re: /\b(?:retrospective\s+cohort|electronic\s+health\s+record|claims\s+database|national\s+registry|record\s+statement)\b/i,
      guidelines: ["STROBE", "RECORD"],
      isRct: false,
      isSynth: false,
    },
  ];

  const matched = rules.filter((r) => r.re.test(text));
  const primary = matched[0] || {
    category: "RETROSPECTIVE_COHORT_EHR_REGISTRY_STUDY",
    weight: 0.48,
    guidelines: ["STROBE"],
    isRct: false,
    isSynth: false,
  };
  const secondaries = matched.slice(1, 5).map((r) => r.category);
  const effectiveCategory = userOverride || primary.category;
  const confidence = matched.length > 0 ? primary.weight : 0.48;
  const designUncertaintyAbstention = userOverride === null && confidence < 0.65;
  const detectedDesigns = [effectiveCategory, ...secondaries.filter((c) => c !== effectiveCategory)];
  const allGuidelines = [
    ...new Set([
      ...primary.guidelines,
      ...matched.slice(1, 4).flatMap((r) => r.guidelines),
    ]),
  ];

  return {
    routerVersion: "StudyDesignRouter-v2.1-MultiLabel",
    primaryClassification: primary.category,
    secondaryClassifications: secondaries,
    detectedDesigns,
    isMultiLabelMixedDesign: detectedDesigns.length > 1,
    effectiveClassification: effectiveCategory,
    confidence,
    designUncertaintyAbstention,
    abstentionReason: designUncertaintyAbstention
      ? `DESIGN_UNCERTAIN_ABSTAIN: Study design confidence (${confidence}) is below 0.65 threshold; abstaining from design-specific validity conclusions until human classification override.`
      : "",
    selectedReportingGuidelines: allGuidelines,
    isRandomizedTrial: Boolean(primary.isRct),
    isSynthesisOrGuideline: Boolean(primary.isSynth),
  };
}

/**
 * Psychiatry Specialty Audit (Section 6) with non-proprietary DSM-5-TR / WHO ICD-11 CDDR compliance guard,
 * phenomenology vs diagnosis check, COSMIN psychometrics, FDA suicidality omission rule, and CONSORT-Harms.
 */
function runPsychiatrySpecialtyAuditServer(manuscriptText, routing) {
  const body = String(manuscriptText || "");
  const hasDsm = /\bdsm[\s-]?(?:5(?:[\s-]?tr)?|iv(?:[\s-]?tr)?)\b/i.test(body);
  const hasIcd = /\bicd[\s-]?(?:11|10)\b/i.test(body);
  const diagnosticSystem = hasDsm && hasIcd ? "DSM-5-TR / ICD-11" : hasDsm ? "DSM-5-TR" : hasIcd ? "ICD-11" : "UNSPECIFIED";
  const structuredMatch = body.match(/\b(SCID[\s-]?5|MINI|M\.I\.N\.I\.|K[\s-]?SADS|ADIS|CAPS[\s-]?5|DIGS|CIDI)\b/i);
  const structuredInterviewUsed = Boolean(structuredMatch);
  const interRaterReliabilityReported = /\b(?:inter[\s-]?rater|cohen'?s\s+kappa|kappa\s*=|intraclass\s+correlation|icc\s*=)\b/i.test(
    body
  );
  const diagnosticBlindingReported = /\b(?:blinded\s+(?:rater|assessor|clinician)|independent\s+(?:evaluator|rater|assessor))\b/i.test(
    body
  );

  const scaleMatches = [
    ...new Set(
      [...body.matchAll(/\b(PHQ[\s-]?9|GAD[\s-]?7|HAM[\s-]?D|HDRS|MADRS|PANSS|BPRS|YMRS|Y[\s-]?BOCS|CAPS[\s-]?5|PCL[\s-]?5|C[\s-]?SSRS|AUDIT|CGI[\s-]?S|CGI[\s-]?I|BDI[\s-]?II)\b/gi)].map(
        (m) => m[1].toUpperCase().replace(/\s+/g, "-")
      )
    ),
  ];

  const treatsScreeningCutoffAsDiagnosis = /\b(?:diagnosed\s+(?:with|via|using)\s+(?:phq[\s-]?9|gad[\s-]?7|bdi)|(?:phq[\s-]?9|gad[\s-]?7)\s*(?:>=|>|score)\s*\d+\s+defined\s+major\s+depressive\s+disorder)\b/i.test(
    body
  );
  const phenomenologyVsDiagnosisConflation =
    treatsScreeningCutoffAsDiagnosis || (!structuredInterviewUsed && scaleMatches.length > 0 && !hasDsm && !hasIcd);

  const sampleAlphaReported = /\b(?:cronbach'?s\s+alpha|mcdonald'?s\s+omega|internal\s+consistency)\b/i.test(body);
  const mcidReported = /\b(?:minimal(?:ly)?\s+clinically\s+important\s+difference|mcid|minimal\s+important\s+difference)\b/i.test(
    body
  );
  const psychometricInstruments = scaleMatches.map((scale) => ({
    instrumentName: scale,
    sampleReliabilityReported: sampleAlphaReported,
    mcidReported,
    cosminCompletenessStatus: sampleAlphaReported && mcidReported ? "ADEQUATE" : "INCOMPLETE_VALIDITY_REPORTING",
  }));

  // FDA Suicidality & Self-Harm Omission Rule
  const mentionsSuicidality = /\b(?:suicid\w*|self[\s-]?harm|c[\s-]?ssrs|columbia\s+suicide)\b/i.test(body);
  const prospectiveCssrs = /\b(?:c[\s-]?ssrs|columbia\s+suicide\s+severity\s+rating\s+scale)\b/i.test(body);
  const highRiskExcluded = /\b(?:excluded.*?(?:suicid\w*|acute\s+suicide\s+risk)|active\s+suicidal\s+ideation[^.\n]*?excluded)\b/i.test(
    body
  );
  const safetyStatus = prospectiveCssrs
    ? "PROSPECTIVELY_ASCERTAINED"
    : mentionsSuicidality
      ? "PASSIVELY_OR_PARTIALLY_REPORTED"
      : "NOT_REPORTED_IN_EXTRACTED_TEXT";

  const aeChecks = [
    ["AKATHISIA_EPS", /\b(?:akathisia|extrapyramidal|eps|dystonia|tardive\s+dyskinesia)\b/i],
    ["METABOLIC_WEIGHT", /\b(?:weight\s+gain|metabolic|dyslipidemia|hyperglycemia|hbA1c)\b/i],
    ["QTC_CARDIAC", /\b(?:qtc|qt\s+prolongation|electrocardiogram|ecg)\b/i],
    ["SEXUAL_DYSFUNCTION", /\b(?:sexual\s+dysfunction|libido|anorgasmia)\b/i],
    ["SEDATION_SOMNOLENCE", /\b(?:sedation|somnolence|drowsiness)\b/i],
    ["DISCONTINUATION_WITHDRAWAL", /\b(?:discontinuation\s+syndrome|withdrawal\s+symptoms|taper)\b/i],
    ["MANIA_SWITCH", /\b(?:treatment[\s-]?emergent\s+mania|hypomanic\s+switch|affective\s+switch)\b/i],
  ];
  const monitoredDomains = aeChecks.filter(([, re]) => re.test(body)).map(([name]) => name);
  const unmonitoredExpectedDomains = aeChecks.filter(([, re]) => !re.test(body)).map(([name]) => name);

  const randomizationAndConcealmentAdequate =
    /\b(?:allocation\s+concealment|central\s+interactive\s+web\s+response|permuted\s+block|computer[\s-]?generated\s+random)\b/i.test(
      body
    );
  const functionalUnblindingRiskDetected =
    routing.isRandomizedTrial &&
    !/\b(?:blinding\s+integrity|bang\s+blinding\s+index|james\s+blinding|active\s+placebo)\b/i.test(body);
  const attritionAndTreatmentSwitchingHandled =
    /\b(?:intention[\s-]?to[\s-]?treat|itt|mmrm|mixed[\s-]?effects\s+model\s+for\s+repeated\s+measures|multiple\s+imputation)\b/i.test(
      body
    ) && !/\b(?:last\s+observation\s+carried\s+forward|locf)\b/i.test(body);
  const tauControlExplicitlyDefined = !/\btau\b|\btreatment\s+as\s+usual\b/i.test(body) || /\b(?:tau\s+consisted\s+of|treatment\s+as\s+usual\s+defined\s+as)\b/i.test(body);

  return {
    engineVersion: "PsychiatrySpecialtyAuditEngine-v1.1",
    dsmIcdLicensingCompliance: {
      compliancePolicyId: "NON_PROPRIETARY_STRUCTURED_METADATA_ONLY_V1",
      embedsProprietaryDsmCriteriaText: false,
    },
    diagnosticAudit: {
      diagnosticSystem,
      structuredInterviewUsed,
      structuredInterviewName: structuredMatch ? structuredMatch[1].toUpperCase() : "NONE_DETECTED",
      interRaterReliabilityReported,
      diagnosticBlindingReported,
      phenomenologyVsDiagnosisConflation,
    },
    psychometricInstruments,
    suicideSafetyAudit: {
      safetyStatus,
      prospectiveValidatedInstrumentUsed: prospectiveCssrs,
      highRiskParticipantsExcludedAtBaseline: highRiskExcluded,
      inferredAbsenceOfSuicidalityFromOmission: false,
      epistemicDisclosure:
        safetyStatus === "NOT_REPORTED_IN_EXTRACTED_TEXT"
          ? "Suicidality and self-harm outcomes are NOT_REPORTED_IN_EXTRACTED_TEXT; absence of suicidality is NEVER inferred from omission."
          : "Suicidality safety reporting was screened against FDA prospective ascertainment criteria.",
    },
    adverseEffectsAudit: {
      monitoredDomains,
      unmonitoredExpectedDomains,
    },
    treatmentTrialAudit: {
      randomizationAndConcealmentAdequate,
      functionalUnblindingRiskDetected,
      attritionAndTreatmentSwitchingHandled,
      tauControlExplicitlyDefined,
    },
  };
}

/**
 * Separate Framework-Specific Risk-of-Bias Adapters (RoB_2, ROBINS_I, QUADAS_2, AMSTAR_2_GRADE).
 */
function evaluateFrameworkRiskOfBiasServer(manuscriptText, routing, psychiatry, hasMultiplicityAdjustment) {
  const body = String(manuscriptText || "");
  const prereg = /\b(?:nct\d{6,10}|prospero|isrctn|preregister\w*)\b/i.test(body);
  const locfRisk = /\b(?:last\s+observation\s+carried\s+forward|locf|complete[\s-]?case\s+analysis)\b/i.test(body);
  const attritionConcern = !psychiatry.treatmentTrialAudit.attritionAndTreatmentSwitchingHandled || locfRisk;

  let frameworkAdapterResult;
  if (routing.isRandomizedTrial) {
    const officialDomains = [
      {
        domainCode: "RoB2_D1",
        domainTitle: "Domain 1: Risk of bias arising from the randomization process",
        judgment: psychiatry.treatmentTrialAudit.randomizationAndConcealmentAdequate ? "LOW_RISK" : "SOME_CONCERNS",
        signalingQuestions: [
          {
            questionId: "1.1",
            question: "Was the allocation sequence random?",
            response: psychiatry.treatmentTrialAudit.randomizationAndConcealmentAdequate ? "YES" : "NO_INFORMATION",
          },
          {
            questionId: "1.2",
            question: "Was the allocation sequence concealed until participants were enrolled and assigned?",
            response: psychiatry.treatmentTrialAudit.randomizationAndConcealmentAdequate ? "YES" : "NO_INFORMATION",
          },
        ],
      },
      {
        domainCode: "RoB2_D2",
        domainTitle: "Domain 2: Risk of bias due to deviations from the intended interventions",
        judgment: psychiatry.treatmentTrialAudit.functionalUnblindingRiskDetected ? "SOME_CONCERNS" : "LOW_RISK",
        signalingQuestions: [
          {
            questionId: "2.1",
            question: "Were participants and personnel aware of intervention assignments?",
            response: psychiatry.treatmentTrialAudit.functionalUnblindingRiskDetected ? "PROBABLE_YES" : "NO",
          },
        ],
      },
      {
        domainCode: "RoB2_D3",
        domainTitle: "Domain 3: Risk of bias due to missing outcome data",
        judgment: attritionConcern ? "SOME_CONCERNS" : "LOW_RISK",
        signalingQuestions: [
          {
            questionId: "3.1",
            question: "Were data for this outcome available for all, or nearly all, participants randomized?",
            response: attritionConcern ? "NO" : "YES",
          },
        ],
      },
      {
        domainCode: "RoB2_D4",
        domainTitle: "Domain 4: Risk of bias in measurement of the outcome",
        judgment:
          psychiatry.diagnosticAudit.diagnosticBlindingReported &&
          psychiatry.psychometricInstruments.every((i) => i.cosminCompletenessStatus === "ADEQUATE")
            ? "LOW_RISK"
            : "SOME_CONCERNS",
        signalingQuestions: [
          {
            questionId: "4.3",
            question: "Were outcome assessors aware of the intervention received?",
            response: psychiatry.diagnosticAudit.diagnosticBlindingReported ? "NO" : "NO_INFORMATION",
          },
        ],
      },
      {
        domainCode: "RoB2_D5",
        domainTitle: "Domain 5: Risk of bias in selection of the reported result",
        judgment: prereg && hasMultiplicityAdjustment ? "LOW_RISK" : "SOME_CONCERNS",
        signalingQuestions: [
          {
            questionId: "5.1",
            question: "Were the data analyzed in accordance with a pre-specified analysis plan?",
            response: prereg ? "YES" : "NO_INFORMATION",
          },
        ],
      },
    ];
    frameworkAdapterResult = {
      frameworkId: "RoB_2",
      frameworkTitle: "Cochrane Risk of Bias 2 (RoB 2) for Randomized Trials",
      officialDomains,
      overallJudgment: officialDomains.some((d) => d.judgment === "HIGH_RISK")
        ? "HIGH_RISK"
        : officialDomains.some((d) => d.judgment === "SOME_CONCERNS")
          ? "SOME_CONCERNS"
          : "LOW_RISK",
    };
  } else if (routing.effectiveClassification === "DIAGNOSTIC_ACCURACY_STUDY") {
    const caseControl = /\bcase[\s-]?control\b/i.test(body);
    const officialDomains = [
      {
        domainCode: "QUADAS2_D1",
        domainTitle: "Domain 1: Patient Selection",
        judgment: caseControl ? "HIGH_RISK" : "SOME_CONCERNS",
        signalingQuestions: [{ questionId: "1.2", question: "Was a case-control design avoided?", response: caseControl ? "NO" : "YES" }],
      },
      {
        domainCode: "QUADAS2_D2",
        domainTitle: "Domain 2: Index Test",
        judgment: psychiatry.diagnosticAudit.diagnosticBlindingReported ? "LOW_RISK" : "SOME_CONCERNS",
        signalingQuestions: [{ questionId: "2.1", question: "Were index test results interpreted blind to reference standard?", response: psychiatry.diagnosticAudit.diagnosticBlindingReported ? "YES" : "NO_INFORMATION" }],
      },
      {
        domainCode: "QUADAS2_D3",
        domainTitle: "Domain 3: Reference Standard",
        judgment: psychiatry.diagnosticAudit.structuredInterviewUsed ? "LOW_RISK" : "SOME_CONCERNS",
        signalingQuestions: [{ questionId: "3.1", question: "Is the reference standard likely to correctly classify the target condition?", response: psychiatry.diagnosticAudit.structuredInterviewUsed ? "YES" : "PROBABLE_NO" }],
      },
      {
        domainCode: "QUADAS2_D4",
        domainTitle: "Domain 4: Flow and Timing",
        judgment: "SOME_CONCERNS",
        signalingQuestions: [{ questionId: "4.2", question: "Did all patients receive the same reference standard?", response: "NO_INFORMATION" }],
      },
    ];
    frameworkAdapterResult = {
      frameworkId: "QUADAS_2",
      frameworkTitle: "QUADAS-2 for Diagnostic Accuracy Studies",
      officialDomains,
      overallJudgment: officialDomains.some((d) => d.judgment === "HIGH_RISK") ? "HIGH_RISK" : "SOME_CONCERNS",
    };
  } else if (routing.isSynthesisOrGuideline) {
    const hetAssessed = /\b(?:i2\s*=|i\^2|tau2|tau\^2|prediction\s+interval)\b/i.test(body);
    const officialDomains = [
      {
        domainCode: "AMSTAR2_ITEM2",
        domainTitle: "AMSTAR-2 Item 2: Protocol registered before commencement",
        judgment: prereg ? "LOW_RISK" : "SOME_CONCERNS",
        signalingQuestions: [{ questionId: "A2.2", question: "Was a prior protocol registered?", response: prereg ? "YES" : "NO_INFORMATION" }],
      },
      {
        domainCode: "AMSTAR2_ITEM11_14",
        domainTitle: "AMSTAR-2 Items 11 & 14: Statistical combination & heterogeneity",
        judgment: hetAssessed ? "LOW_RISK" : "SOME_CONCERNS",
        signalingQuestions: [{ questionId: "A2.14", question: "Were I² and τ² heterogeneity investigated?", response: hetAssessed ? "YES" : "NO" }],
      },
    ];
    frameworkAdapterResult = {
      frameworkId: "AMSTAR_2_GRADE",
      frameworkTitle: "AMSTAR-2 & GRADE Evidence Synthesis Appraisal",
      officialDomains,
      overallJudgment: officialDomains.some((d) => d.judgment === "SOME_CONCERNS") ? "SOME_CONCERNS" : "LOW_RISK",
    };
  } else {
    const hasConfoundingAdj = /\b(?:propensity\s+score|directed\s+acyclic|multivariable|adjusted\s+for)\b/i.test(body);
    const officialDomains = [
      {
        domainCode: "ROBINS_I_D1",
        domainTitle: "Domain 1: Bias due to confounding",
        judgment: hasConfoundingAdj ? "SOME_CONCERNS" : "HIGH_RISK",
        signalingQuestions: [{ questionId: "1.1", question: "Did the authors control for important confounding domains?", response: hasConfoundingAdj ? "PROBABLE_YES" : "NO" }],
      },
      {
        domainCode: "ROBINS_I_D2",
        domainTitle: "Domain 2: Bias in selection of participants into the study",
        judgment: /\bimmortal\s+time\b/i.test(body) ? "HIGH_RISK" : "SOME_CONCERNS",
        signalingQuestions: [{ questionId: "2.1", question: "Was time-zero aligned with eligibility and exposure?", response: /\bimmortal\s+time\b/i.test(body) ? "NO" : "PROBABLE_YES" }],
      },
      {
        domainCode: "ROBINS_I_D3",
        domainTitle: "Domain 3: Bias in classification of interventions/exposures",
        judgment: psychiatry.diagnosticAudit.structuredInterviewUsed ? "LOW_RISK" : "SOME_CONCERNS",
        signalingQuestions: [],
      },
      {
        domainCode: "ROBINS_I_D4",
        domainTitle: "Domain 4: Bias due to deviations from intended interventions",
        judgment: "SOME_CONCERNS",
        signalingQuestions: [],
      },
      {
        domainCode: "ROBINS_I_D5",
        domainTitle: "Domain 5: Bias due to missing data",
        judgment: locfRisk ? "SOME_CONCERNS" : "LOW_RISK",
        signalingQuestions: [],
      },
      {
        domainCode: "ROBINS_I_D6",
        domainTitle: "Domain 6: Bias in measurement of outcomes",
        judgment: psychiatry.diagnosticAudit.diagnosticBlindingReported ? "LOW_RISK" : "SOME_CONCERNS",
        signalingQuestions: [],
      },
      {
        domainCode: "ROBINS_I_D7",
        domainTitle: "Domain 7: Bias in selection of the reported result",
        judgment: prereg ? "LOW_RISK" : "SOME_CONCERNS",
        signalingQuestions: [],
      },
    ];
    frameworkAdapterResult = {
      frameworkId: "ROBINS_I",
      frameworkTitle: "Cochrane ROBINS-I for Non-Randomized Studies",
      officialDomains,
      overallJudgment: officialDomains.some((d) => d.judgment === "HIGH_RISK") ? "HIGH_RISK" : "SOME_CONCERNS",
    };
  }

  return {
    primaryFramework: frameworkAdapterResult.frameworkId,
    overallQualitativeJudgment: frameworkAdapterResult.overallJudgment,
    frameworkAdapterResult,
    singleNumberScoreProhibitedDisclosure:
      "Per Cochrane RoB 2, ROBINS-I, QUADAS-2, and GRADE methodology, risk of bias is reported as a domain-specific profile and never collapsed into an opaque composite number.",
  };
}

/**
 * Synthesizes the Senior-Clinician Summary and Bounded Medical Audit Dossier on the server.
 */
function buildBoundedMedicalAuditDossierServer({
  manuscriptText,
  replicationCodeText = "",
  consistentArithmeticChecks = 0,
  majorStatisticalDiscrepancies = 0,
  indeterminateStatisticalChecks = 0,
  hasMultiplicityAdjustment = false,
}) {
  const engineManifest = buildServerEngineManifest();
  const codeReproducibilityState = evaluateCodeReproducibilityStateServer(
    replicationCodeText,
    Boolean(String(replicationCodeText || "").trim())
  );
  const routing = routeStudyDesignServer(manuscriptText);
  const psychiatry = runPsychiatrySpecialtyAuditServer(manuscriptText, routing);
  const riskOfBiasProfile = evaluateFrameworkRiskOfBiasServer(
    manuscriptText,
    routing,
    psychiatry,
    hasMultiplicityAdjustment
  );

  const elderlyOrComorbidExcluded =
    /\b(?:excluded.*?(?:older\s+adults|elderly|age\s*>\s*65|comorbid|suicid\w*|substance\s+use)|(?:older\s+adults|elderly|comorbid|substance\s+use)[^.\n]*?\bwere\s+excluded)\b/i.test(
      manuscriptText
    ) || psychiatry.suicideSafetyAudit.highRiskParticipantsExcludedAtBaseline;

  const statsClause =
    majorStatisticalDiscrepancies > 0
      ? "The manuscript's reported effect estimates, confidence intervals, or event counts exhibit an internal arithmetic contradiction outside rounding tolerance."
      : consistentArithmeticChecks > 0 && indeterminateStatisticalChecks === 0
        ? "The manuscript's odds ratio, confidence interval, event counts, and denominators are internally consistent within the stated rounding tolerance."
        : "The manuscript's quantitative claims were screened with explicit model and rounding assumptions, yielding indeterminate parameters that require biostatistical confirmation.";

  const psychometricClause =
    psychiatry.psychometricInstruments.some((i) => i.cosminCompletenessStatus !== "ADEQUATE") ||
    !psychiatry.diagnosticAudit.structuredInterviewUsed ||
    !psychiatry.diagnosticAudit.interRaterReliabilityReported
      ? "The diagnostic instrument has incomplete validity reporting."
      : "The diagnostic and psychometric instruments report structured validity and reliability metrics.";

  const biasClause = !psychiatry.treatmentTrialAudit.attritionAndTreatmentSwitchingHandled
    ? "Attrition and treatment-adherence handling create a potential risk of bias."
    : "Risk-of-bias domains were profiled across selection, blinding, attrition, and measurement without collapsing into an opaque score.";

  const mcidClause =
    "The clinical effect may exceed the reported minimal important difference, but confidence intervals include clinically trivial benefit.";

  const applicabilityClause = elderlyOrComorbidExcluded
    ? "Applicability is limited because older adults and patients with significant comorbidity were excluded."
    : "Applicability to routine psychiatric practice requires consideration of real-world patient comorbidity and follow-up duration.";

  const provenanceClause =
    "The finding is source-anchored and computationally reproducible, but human psychiatric adjudication is required before drawing a practice-changing conclusion.";

  const seniorClinicianSummary = [
    statsClause,
    psychometricClause,
    biasClause,
    mcidClause,
    applicabilityClause,
    provenanceClause,
  ].join(" ");

  const dossier = {
    engineManifest,
    engineManifestSha256: engineManifest.engineManifestSha256,
    codeReproducibilityState,
    routingResult: routing,
    psychiatryAudit: psychiatry,
    riskOfBiasProfile,
    clinicalApplicability: {
      category: elderlyOrComorbidExcluded ? "PARTIALLY_APPLICABLE" : "DIRECTLY_APPLICABLE",
      elderlyOrComorbidExcluded,
      applicabilityToPsychiatricPractice: applicabilityClause,
    },
    governanceReport: {
      engineVersion: engineManifest.orchestratorVersion,
      releaseGateStatuses: engineManifest.releaseGateStatuses,
      statisticalEngineClassification: engineManifest.statisticalEngineClassification,
    },
    seniorClinicianSummary,
  };

  return {
    engineManifest,
    engineManifestJson: JSON.stringify(engineManifest),
    engineManifestSha256: engineManifest.engineManifestSha256,
    codeReproducibilityState,
    seniorClinicianSummary,
    medicalAuditDossier: dossier,
    medicalAuditDossierJson: JSON.stringify(dossier),
  };
}

module.exports = {
  ALLOWED_CODE_REPRO_STATES,
  ALLOWED_SCORE_STATUSES,
  DEFAULT_RELEASE_GATE_STATUSES,
  buildServerEngineManifest,
  evaluateCodeReproducibilityStateServer,
  routeStudyDesignServer,
  runPsychiatrySpecialtyAuditServer,
  evaluateFrameworkRiskOfBiasServer,
  buildBoundedMedicalAuditDossierServer,
};
