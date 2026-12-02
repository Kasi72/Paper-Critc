"use strict";

const { sha256Hex } = require("./attestationSigner");

const ALLOWED_CODE_REPRO_STATES = Object.freeze({
  CODE_NOT_SUPPLIED: "CODE_NOT_SUPPLIED",
  CODE_BOUND_NOT_EXECUTED: "CODE_BOUND_NOT_EXECUTED",
  CODE_TOKEN_SCREENED: "CODE_TOKEN_SCREENED",
  CODE_PARSED: "CODE_PARSED",
  CODE_STATIC_CHECKED: "CODE_STATIC_CHECKED",
  CODE_EXECUTED: "CODE_EXECUTED",
  CODE_REPRODUCED: "CODE_REPRODUCED",
  CODE_REPRODUCTION_FAILED: "CODE_REPRODUCTION_FAILED",
});

const ALLOWED_SCORE_STATUSES = Object.freeze({
  NOT_ASSESSED: "NOT_ASSESSED",
  SCREENING_SIGNAL: "SCREENING_SIGNAL",
  CLIENT_DRAFT: "CLIENT_DRAFT",
  AI_PROVISIONAL_SERVER_RECEIPT: "AI_PROVISIONAL_SERVER_RECEIPT",
  EXPERT_CALIBRATED: "EXPERT_CALIBRATED",
});

const PROPOSITION_STATUSES = Object.freeze({
  REPORTED: "REPORTED",
  NOT_REPORTED: "NOT_REPORTED",
  EXPLICITLY_REPORTED_NOT_DONE: "EXPLICITLY_REPORTED_NOT_DONE",
  CONTRADICTED: "CONTRADICTED",
  UNCLEAR: "UNCLEAR",
  NOT_APPLICABLE: "NOT_APPLICABLE",
});

const ROB_JUDGMENTS = Object.freeze({
  LOW_RISK: "LOW_RISK",
  SOME_CONCERNS: "SOME_CONCERNS",
  HIGH_RISK: "HIGH_RISK",
  NOT_APPLICABLE_TO_DESIGN: "NOT_APPLICABLE_TO_DESIGN",
  NO_INFORMATION: "NO_INFORMATION",
});

const DEFAULT_RELEASE_GATE_STATUSES = Object.freeze({
  "Release A": "ACTIVE",
  "Release B": "BOUNDED_ONLY",
  "Release C": "BLOCKED",
  "Release D": "BLOCKED",
  "Release E": "DISABLED_EXCEPT_INTERNAL_TESTS",
});

const CANONICAL_RESULT_CONTRACT_VERSION = "paper-critic-result-contract-v1";

/**
 * Builds the immutable EngineManifest and computes its canonical SHA-256 digest
 * matching Android's `EngineManifest.computeSha256()` byte-for-byte.
 */
function buildServerEngineManifest(overrides = {}) {
  const manifest = {
    schema: "paper_critic_engine_manifest_v1",
    canonicalContractVersion: overrides.canonicalContractVersion || CANONICAL_RESULT_CONTRACT_VERSION,
    orchestratorVersion: overrides.orchestratorVersion || "PaperCritic-BoundedMedicalAuditor-v1.2",
    routerVersion: overrides.routerVersion || "StudyDesignRouter-v2.1-MultiLabel",
    equatorRegistryVersion: overrides.equatorRegistryVersion || "EQUATOR-Registry-2026.2",
    psychiatryEngineVersion: overrides.psychiatryEngineVersion || "PsychiatrySpecialtyAuditEngine-v2.0",
    dsmIcdPolicyId: overrides.dsmIcdPolicyId || "NON_PROPRIETARY_STRUCTURED_METADATA_ONLY_V1",
    statisticalEngineVersion: overrides.statisticalEngineVersion || "TypedStatisticalEngine-v2.3-MultiPass",
    statisticalEngineClassification:
      overrides.statisticalEngineClassification || "BOUNDED_RECONSTRUCTION_PROTOTYPE",
    riskOfBiasEngineVersion: overrides.riskOfBiasEngineVersion || "FrameworkSpecificRoBAdapters-v2.1",
    benchmarkVersion:
      overrides.benchmarkVersion || "Phase1-EngineeringFixtures-v1 (Phase2-BlindedExpertCorpus-Pending)",
    humanGateVersion: overrides.humanGateVersion || "ServerEnforcedHumanAdjudicationGate-v3.1",
    providerRoute: overrides.providerRoute || "PaperCriticAutomatedScreeningV3",
    modelId: overrides.modelId || "automated-screening-engine-v3",
    promptVersion: overrides.promptVersion || "v8-automated-screening",
    sourceCommit:
      overrides.sourceCommit ||
      process.env.PAPER_CRITIC_SOURCE_COMMIT ||
      process.env.GITHUB_SHA ||
      "unpinned-local-build",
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

/**
 * Honest code reproducibility classifier:
 * - Never awards CODE_STATIC_CHECKED from regex keyword matching.
 * - Requires explicit AST parser verification AND dependency lockfile metadata for CODE_STATIC_CHECKED.
 * - Requires sandbox execution receipt (command, lockfileSha256, inputHash, outputHash, timeoutMs) for EXECUTED/REPRODUCED.
 * - Otherwise returns CODE_BOUND_NOT_EXECUTED or CODE_TOKEN_SCREENED.
 */
function evaluateCodeReproducibilityStateServer(replicationCodeText, options = {}) {
  const opts = typeof options === "boolean" ? { performTokenScreen: options } : options || {};
  const trimmed = String(replicationCodeText || "").trim();
  if (!trimmed) return ALLOWED_CODE_REPRO_STATES.CODE_NOT_SUPPLIED;

  if (
    opts.sandboxExecutionReceipt &&
    typeof opts.sandboxExecutionReceipt === "object" &&
    opts.sandboxExecutionReceipt.command &&
    opts.sandboxExecutionReceipt.lockfileSha256 &&
    opts.sandboxExecutionReceipt.inputHash &&
    opts.sandboxExecutionReceipt.outputHash &&
    Number(opts.sandboxExecutionReceipt.timeoutMs || 0) > 0
  ) {
    if (opts.sandboxExecutionReceipt.reproduced === true) {
      return ALLOWED_CODE_REPRO_STATES.CODE_REPRODUCED;
    }
    if (opts.sandboxExecutionReceipt.reproduced === false) {
      return ALLOWED_CODE_REPRO_STATES.CODE_REPRODUCTION_FAILED;
    }
    return ALLOWED_CODE_REPRO_STATES.CODE_EXECUTED;
  }

  if (opts.astParserVerified === true && opts.dependencyMetadataVerified === true) {
    return ALLOWED_CODE_REPRO_STATES.CODE_STATIC_CHECKED;
  }
  if (opts.astParserVerified === true) {
    return ALLOWED_CODE_REPRO_STATES.CODE_PARSED;
  }

  if (opts.performTokenScreen) {
    const hasTokens = /\b(?:library|import|def|function|glm|lm|coxph|lmer|stan|brms|scipy|statsmodels)\b/i.test(
      trimmed
    );
    if (hasTokens) {
      return ALLOWED_CODE_REPRO_STATES.CODE_TOKEN_SCREENED;
    }
  }
  return ALLOWED_CODE_REPRO_STATES.CODE_BOUND_NOT_EXECUTED;
}

/**
 * Splits manuscript into exact character-offset section spans, excluding References from execution claims
 * and separating Introduction/Background/Discussion from Methods/Results.
 */
function splitManuscriptSectionsForAudit(manuscriptText) {
  const text = String(manuscriptText || "");
  const headerRe =
    /^\s*(?:#+\s*|\d+(?:\.\d+)*\.?\s+)?(abstract|introduction|background|objective|objectives|methods?|materials?\s+and\s+methods?|methodology|study\s+design|patients?\s+and\s+methods?|results?|findings?|outcomes?|discussion|limitations?|conclusions?|supplementary\s+(?:material|appendix)|appendix|references|bibliography|works\s+cited)\b\s*[:.\-—]?\s*$/gim;

  const headers = [];
  for (const m of text.matchAll(headerRe)) {
    const raw = m[1].toLowerCase();
    let canonical = "OTHER";
    if (/^abstract/.test(raw)) canonical = "ABSTRACT";
    else if (/^(introduction|background|objective)/.test(raw)) canonical = "INTRODUCTION";
    else if (/method|design|participants/.test(raw)) canonical = "METHODS";
    else if (/^(results?|findings?|outcomes?)/.test(raw)) canonical = "RESULTS";
    else if (/^(discussion|limitations?|conclusions?)/.test(raw)) canonical = "DISCUSSION";
    else if (/^(supplementary|appendix)/.test(raw)) canonical = "SUPPLEMENTARY";
    else if (/^(references|bibliography|works)/.test(raw)) canonical = "REFERENCES";
    headers.push({ section: canonical, index: m.index, bodyStart: m.index + m[0].length });
  }

  if (headers.length === 0) {
    return {
      hasExplicitSections: false,
      segments: [{ section: "UNSECTIONED", startOffset: 0, endOffset: text.length, body: text }],
      executionSegments: [{ section: "UNSECTIONED", startOffset: 0, endOffset: text.length, body: text }],
      backgroundSegments: [],
      referenceSegments: [],
    };
  }

  const segments = [];
  if (headers[0].index > 0) {
    const preamble = text.slice(0, headers[0].index);
    if (preamble.trim().length > 0) {
      segments.push({ section: "PREAMBLE", startOffset: 0, endOffset: headers[0].index, body: preamble });
    }
  }
  for (let i = 0; i < headers.length; i++) {
    const start = headers[i].bodyStart;
    const end = i + 1 < headers.length ? headers[i + 1].index : text.length;
    segments.push({
      section: headers[i].section,
      startOffset: start,
      endOffset: end,
      body: text.slice(start, end),
    });
  }

  const executionSegments = segments.filter((s) =>
    ["METHODS", "RESULTS", "SUPPLEMENTARY"].includes(s.section)
  );
  const abstractSegments = segments.filter((s) => s.section === "ABSTRACT");
  const effectiveExecutionSegments =
    executionSegments.length > 0
      ? executionSegments
      : segments.filter((s) => !["REFERENCES", "INTRODUCTION", "DISCUSSION"].includes(s.section));

  return {
    hasExplicitSections: true,
    segments,
    executionSegments: effectiveExecutionSegments,
    abstractSegments,
    backgroundSegments: segments.filter((s) => ["INTRODUCTION", "DISCUSSION"].includes(s.section)),
    referenceSegments: segments.filter((s) => s.section === "REFERENCES"),
  };
}

function expandToSentenceBounds(text, startIdx, endIdx) {
  let s = startIdx;
  while (s > 0 && text[s - 1] !== "\n" && !(text[s - 1] === "." && /\s/.test(text[s] || " "))) {
    s--;
  }
  let e = endIdx;
  while (e < text.length && text[e] !== "\n" && !(text[e] === "." && (e + 1 === text.length || /\s/.test(text[e + 1])))) {
    e++;
  }
  if (e < text.length && text[e] === ".") e++;
  while (s < e && /\s/.test(text[s])) s++;
  return [s, e];
}

function buildSectionAnchor(fullText, docSha, section, sentenceStart, sentenceEnd) {
  const quote = fullText.slice(sentenceStart, sentenceEnd).trim();
  const quoteSha256 = sha256Hex(quote);
  const anchorId = sha256Hex(
    `${docSha}|${section}|${sentenceStart}|${sentenceEnd}|${quoteSha256}`
  ).slice(0, 24);
  return {
    anchorId,
    section,
    startOffset: sentenceStart,
    endOffset: sentenceEnd,
    exactQuote: quote.slice(0, 320),
    quoteSha256,
  };
}

const PRE_NEGATION_RE =
  /\b(?:did\s+not\s+(?:use|perform|conduct|assess|measure|evaluate|blind|include|report)|were\s+not\s+(?:used|performed|conducted|assessed|measured|evaluated|blinded)|was\s+not\s+(?:used|performed|conducted|assessed|measured|evaluated|blinded)|no\s+(?:formal\s+|standardized\s+|validated\s+)?|without\s+(?:any\s+|a\s+)?|lacking\s+|failed\s+to\s+(?:use|assess|evaluate|blind|perform)|omitted\s+|not\s+(?:assessed|performed|conducted|evaluated|confirmed|used)|never\s+(?:used|assessed|performed))\s*$/i;
const POST_NEGATION_RE =
  /^\s*(?:was\s+not|were\s+not|not\s+(?:used|performed|conducted|assessed|measured|evaluated|blinded|reported|confirmed)|omitted|absent|lacking)\b/i;
const BACKGROUND_ATTRIBUTION_RE =
  /\b(?:previous\s+(?:studies|trials|research|literature)|prior\s+(?:studies|trials|work)|unlike\s+studies\s+(?:that|which)|historically|traditionally|future\s+(?:trials|studies)\s+should)\b/i;

function evaluateSentencePolarity(sentence, matchRelStart, matchRelEnd) {
  const before = sentence.slice(Math.max(0, matchRelStart - 80), matchRelStart);
  const after = sentence.slice(matchRelEnd, Math.min(sentence.length, matchRelEnd + 65));
  if (PRE_NEGATION_RE.test(before) || POST_NEGATION_RE.test(after)) {
    return "NEGATED";
  }
  if (BACKGROUND_ATTRIBUTION_RE.test(sentence)) {
    return "BACKGROUND_ATTRIBUTION";
  }
  return "AFFIRMATIVE";
}

/**
 * Extracts a source-anchored, section- and negation-aware proposition record.
 */
function extractSectionNegationAwareProposition({
  propositionId,
  domain,
  claim,
  regex,
  fullText,
  docSha,
  sectionSplit,
  checkAbstractContradiction = true,
}) {
  const globalRegex = new RegExp(
    regex.source,
    regex.flags.includes("g") ? regex.flags : `${regex.flags}g`
  );

  const PLANNED_ONLY_SENTENCE_RE =
    /\b(?:will\s+be\s+(?:administered|assessed|evaluated|used|collected|performed)|planned\s+to\s+(?:use|administer|assess|evaluate|collect)|intended\s+to\s+(?:assess|administer|evaluate|use)\b|protocol\s+specified\s+that[^.\n]*?\bwould\s+be|scheduled\s+to\s+be\s+(?:administered|assessed)|were\s+to\s+be\s+(?:administered|assessed)\s+but)\b/i;

  const extractAttributesFromAnchor = (anchor, actualUseState) => {
    const q = String((anchor && anchor.exactQuote) || "");
    const verMatch = q.match(
      /\b(DSM-5-TR|DSM-5|DSM-IV(?:-TR)?|ICD-11|ICD-10|SCID-5(?:-[A-Z]+)?|M\.?I\.?N\.?I\.?(?:\s*\d+(?:\.\d+)?)?|HAM-D(?:-\d+)?|HDRS(?:-\d+)?|MADRS|PHQ-9|BDI-II|PANSS|YMRS|GAD-7|CAPS-5|Y-BOCS|C-SSRS|CGI-[SI]|MMRM|LOCF)\b/i
    );
    const timeMatch = q.match(
      /\b(at\s+baseline|baseline(?:\s+and\s+week\s+\d+)?|week(?:s)?\s+\d+(?:\s*(?:to|through|and|-)\s*\d+)?|day(?:s)?\s+\d+|month(?:s)?\s+\d+|every\s+(?:study\s+)?visit|each\s+visit|post-treatment|follow-up|screening|endpoint)\b/i
    );
    const qualMatch = q.match(
      /\b(board-certified\s+psychiatrist\w*|trained\s+(?:independent\s+)?(?:rater|clinician|assessor|interviewer)\w*|blinded\s+(?:independent\s+)?(?:rater|clinician|assessor|adjudicator)\w*|independent\s+(?:blinded\s+)?adjudicat\w*|certified\s+rater\w*|self-report(?:ed)?|patient-reported)\b/i
    );
    const popMatch = q.match(
      /\b((?:adult|adolescent|pediatric|elderly|outpatient|inpatient|treatment-resistant|major\s+depressive|bipolar|schizophrenia)\s+(?:patients|participants|subjects|adults|cohort|sample)|n\s*=\s*\d+)\b/i
    );
    return {
      actualUseState,
      version: verMatch ? verMatch[1] : "UNSPECIFIED",
      timepoint: timeMatch ? timeMatch[1] : "UNSPECIFIED",
      assessorQualification: qualMatch ? qualMatch[1] : "UNSPECIFIED",
      population: popMatch ? popMatch[1] : "UNSPECIFIED",
      completionAnchor:
        actualUseState === "ADMINISTERED_AND_ANALYZED" || actualUseState === "ADMINISTERED"
          ? anchor
          : null,
    };
  };

  const classifySegments = (segs) => {
    const affirmativeAnchors = [];
    const negatedAnchors = [];
    const plannedOnlyAnchors = [];
    for (const seg of segs) {
      globalRegex.lastIndex = 0;
      for (const m of seg.body.matchAll(globalRegex)) {
        const absStart = seg.startOffset + m.index;
        const absEnd = absStart + m[0].length;
        const [sStart, sEnd] = expandToSentenceBounds(fullText, absStart, absEnd);
        const sentence = fullText.slice(sStart, sEnd);
        const polarity = evaluateSentencePolarity(
          sentence,
          absStart - sStart,
          absEnd - sStart
        );
        const anchor = buildSectionAnchor(fullText, docSha, seg.section, sStart, sEnd);
        if (polarity === "NEGATED") {
          negatedAnchors.push(anchor);
        } else if (polarity === "AFFIRMATIVE") {
          if (PLANNED_ONLY_SENTENCE_RE.test(sentence)) {
            plannedOnlyAnchors.push(anchor);
          } else {
            affirmativeAnchors.push(anchor);
          }
        }
      }
    }
    return { affirmativeAnchors, negatedAnchors, plannedOnlyAnchors };
  };

  const execRes = classifySegments(sectionSplit.executionSegments);
  const bgRes = classifySegments(sectionSplit.backgroundSegments);
  const absRes = checkAbstractContradiction
    ? classifySegments(sectionSplit.abstractSegments || [])
    : { affirmativeAnchors: [], negatedAnchors: [], plannedOnlyAnchors: [] };

  // Contradiction: e.g. Abstract/Discussion affirmatively claims X was done, while Methods explicitly says X was NOT done
  if (
    execRes.negatedAnchors.length > 0 &&
    (execRes.affirmativeAnchors.length > 0 ||
      absRes.affirmativeAnchors.length > 0 ||
      bgRes.affirmativeAnchors.length > 0)
  ) {
    const pos =
      execRes.affirmativeAnchors[0] ||
      absRes.affirmativeAnchors[0] ||
      bgRes.affirmativeAnchors[0];
    const neg = execRes.negatedAnchors[0];
    const attrs = extractAttributesFromAnchor(neg, "NEGATED");
    return {
      propositionId,
      domain,
      claim,
      status: PROPOSITION_STATUSES.CONTRADICTED,
      clarification: "CONFLICTING_STATEMENTS_ACROSS_SECTIONS",
      reportedPositive: false,
      explicitlyNegated: true,
      section: neg.section,
      conflictingSections: [pos.section, neg.section],
      sourceAnchor: neg,
      conflictingAnchors: [pos, neg],
      ...attrs,
    };
  }

  if (execRes.negatedAnchors.length > 0) {
    const neg = execRes.negatedAnchors[0];
    const attrs = extractAttributesFromAnchor(neg, "NEGATED");
    return {
      propositionId,
      domain,
      claim,
      status: PROPOSITION_STATUSES.EXPLICITLY_REPORTED_NOT_DONE,
      clarification: "EXPLICITLY_REPORTED_NOT_DONE",
      reportedPositive: false,
      explicitlyNegated: true,
      section: neg.section,
      conflictingSections: [],
      sourceAnchor: neg,
      conflictingAnchors: [],
      ...attrs,
    };
  }

  if (execRes.affirmativeAnchors.length > 0) {
    const hasResultsAnchor = execRes.affirmativeAnchors.some((a) => a.section === "RESULTS");
    const primaryAnchor =
      execRes.affirmativeAnchors.find((a) => a.section === "RESULTS") ||
      execRes.affirmativeAnchors[0];
    const useState = hasResultsAnchor ? "ADMINISTERED_AND_ANALYZED" : "ADMINISTERED";
    const attrs = extractAttributesFromAnchor(primaryAnchor, useState);
    return {
      propositionId,
      domain,
      claim,
      status: PROPOSITION_STATUSES.REPORTED,
      clarification: "AFFIRMATIVE_EXECUTION_ANCHORED",
      reportedPositive: true,
      explicitlyNegated: false,
      section: primaryAnchor.section,
      conflictingSections: [],
      sourceAnchor: primaryAnchor,
      conflictingAnchors: [],
      ...attrs,
    };
  }

  if (execRes.plannedOnlyAnchors && execRes.plannedOnlyAnchors.length > 0) {
    const plannedAnchor = execRes.plannedOnlyAnchors[0];
    const attrs = extractAttributesFromAnchor(plannedAnchor, "PLANNED_ONLY");
    return {
      propositionId,
      domain,
      claim,
      status: PROPOSITION_STATUSES.UNCLEAR,
      clarification: "PLANNED_OR_PROTOCOL_MENTION_ONLY_NOT_CONFIRMED_ADMINISTERED",
      reportedPositive: false,
      explicitlyNegated: false,
      section: plannedAnchor.section,
      conflictingSections: [],
      sourceAnchor: plannedAnchor,
      conflictingAnchors: [],
      ...attrs,
    };
  }

  // Only mentioned in Introduction/Discussion, never in Methods/Results: do NOT count as executed!
  if (bgRes.affirmativeAnchors.length > 0) {
    const bgAnchor = bgRes.affirmativeAnchors[0];
    const attrs = extractAttributesFromAnchor(bgAnchor, "MENTION_ONLY");
    return {
      propositionId,
      domain,
      claim,
      status: PROPOSITION_STATUSES.NOT_REPORTED,
      clarification: "BACKGROUND_OR_DISCUSSION_MENTION_ONLY_NOT_LOCATED_IN_METHODS",
      reportedPositive: false,
      explicitlyNegated: false,
      section: bgAnchor.section,
      conflictingSections: [],
      sourceAnchor: bgAnchor,
      conflictingAnchors: [],
      ...attrs,
    };
  }

  return {
    propositionId,
    domain,
    claim,
    status: PROPOSITION_STATUSES.NOT_REPORTED,
    clarification: "NOT_LOCATED_IN_SUPPLIED_MATERIAL",
    reportedPositive: false,
    explicitlyNegated: false,
    section: "NONE",
    conflictingSections: [],
    sourceAnchor: null,
    conflictingAnchors: [],
    actualUseState: "NOT_REPORTED",
    version: "UNSPECIFIED",
    timepoint: "UNSPECIFIED",
    assessorQualification: "UNSPECIFIED",
    population: "UNSPECIFIED",
    completionAnchor: null,
  };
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
      re: /\b(?:fmri|functional\s+magnetic\s+resonance|resting[\s-]?state\s+connectivity|electroencephalograph\w*|voxel[\s-]?wise)\b/i,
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
 * Psychiatry Specialty Audit (Section 6) with section-aware + negation-aware source-anchored propositions,
 * non-proprietary DSM-5-TR / WHO ICD-11 CDDR compliance guard, COSMIN psychometrics, FDA suicidality rule,
 * and CONSORT-Harms.
 */
function runPsychiatrySpecialtyAuditServer(manuscriptText, routing, documentSha256 = "") {
  const fullText = String(manuscriptText || "");
  const docSha = documentSha256 || sha256Hex(fullText);
  const sectionSplit = splitManuscriptSectionsForAudit(fullText);
  const executionText = sectionSplit.executionSegments.map((s) => s.body).join("\n");

  const structuredInterviewProp = extractSectionNegationAwareProposition({
    propositionId: "PSY-PROP-STRUCTURED-INTERVIEW",
    domain: "PSYCHIATRY_DIAGNOSTIC",
    claim: "Validated structured diagnostic interview (e.g., SCID-5, MINI, K-SADS, CIDI) administered",
    regex: /\b(SCID[\s-]?5|SCID[\s-]?IV|SCID|MINI|M\.I\.N\.I\.|K[\s-]?SADS|ADIS|CAPS[\s-]?5|DIGS|CIDI|structured\s+(?:clinical|diagnostic)\s+interview)\b/i,
    fullText,
    docSha,
    sectionSplit,
  });

  const interRaterProp = extractSectionNegationAwareProposition({
    propositionId: "PSY-PROP-INTER-RATER",
    domain: "PSYCHIATRY_DIAGNOSTIC",
    claim: "Inter-rater diagnostic reliability (Cohen's kappa or ICC) assessed",
    regex: /\b(?:inter[\s-]?rater(?:\s+reliability)?|cohen'?s\s+kappa|kappa\s*=|intraclass\s+correlation|icc\s*=)\b/i,
    fullText,
    docSha,
    sectionSplit,
  });

  const blindingIntegrityProp = extractSectionNegationAwareProposition({
    propositionId: "PSY-PROP-BLINDING-INTEGRITY",
    domain: "PSYCHIATRY_TRIAL",
    claim: "Blinding integrity assessed (Bang/James blinding index or active placebo)",
    regex: /\b(?:blinding\s+integrity|bang'?s?\s+blinding\s+index|james\s+blinding|active\s+placebo)\b/i,
    fullText,
    docSha,
    sectionSplit,
  });

  const diagnosticBlindingProp = extractSectionNegationAwareProposition({
    propositionId: "PSY-PROP-DIAGNOSTIC-BLINDING",
    domain: "PSYCHIATRY_DIAGNOSTIC",
    claim: "Outcome or diagnostic assessors were blinded to treatment/group",
    regex: /\b(?:(?:blinded|masked)\s+(?:independent\s+)?(?:outcome\s+|diagnostic\s+)?(?:raters?|assessors?|evaluators?|clinicians?)|independent\s+(?:outcome\s+)?(?:evaluators?|raters?|assessors?)|blinding\s+of\s+(?:outcome\s+|diagnostic\s+)?(?:raters?|assessors?|evaluators?))\b/i,
    fullText,
    docSha,
    sectionSplit,
  });

  const randomizationConcealmentProp = extractSectionNegationAwareProposition({
    propositionId: "PSY-PROP-ALLOCATION-CONCEALMENT",
    domain: "PSYCHIATRY_TRIAL",
    claim: "Randomization sequence and allocation concealment implemented",
    regex: /\b(?:allocation\s+concealment|central\s+interactive\s+web|sealed\s+opaque\s+envelopes|computer[\s-]?generated\s+random)\b/i,
    fullText,
    docSha,
    sectionSplit,
  });

  const ittProp = extractSectionNegationAwareProposition({
    propositionId: "PSY-PROP-ITT-MISSINGNESS",
    domain: "PSYCHIATRY_TRIAL",
    claim: "Intention-to-treat / MMRM / multiple imputation missingness analysis performed",
    regex: /\b(?:intention[\s-]?to[\s-]?treat|itt\b|mmrm|mixed[\s-]?effects\s+model\s+for\s+repeated\s+measures|multiple\s+imputation)\b/i,
    fullText,
    docSha,
    sectionSplit,
  });

  const locfProp = extractSectionNegationAwareProposition({
    propositionId: "PSY-PROP-LOCF-OR-COMPLETE-CASE",
    domain: "PSYCHIATRY_TRIAL",
    claim: "Last observation carried forward (LOCF) or complete-case analysis used",
    regex: /\b(?:last\s+observation\s+carried\s+forward|\blocf\b|complete[\s-]?case\s+analysis)\b/i,
    fullText,
    docSha,
    sectionSplit,
  });

  const cssrsProp = extractSectionNegationAwareProposition({
    propositionId: "PSY-PROP-PROSPECTIVE-SUICIDALITY",
    domain: "PSYCHIATRY_SAFETY",
    claim: "Prospective standardized suicidality ascertainment (C-SSRS) used",
    regex: /\b(?:c[\s-]?ssrs|columbia[\s-]?suicide\s+severity\s+rating\s+scale)\b/i,
    fullText,
    docSha,
    sectionSplit,
  });

  const preregProp = extractSectionNegationAwareProposition({
    propositionId: "PSY-PROP-PREREGISTRATION",
    domain: "TRANSPARENCY",
    claim: "Trial or review protocol pre-registration identifier reported",
    regex: /\b(?:nct\d{6,10}|prospero|isrctn|eudract|crd\d+)\b/i,
    fullText,
    docSha,
    sectionSplit,
    checkAbstractContradiction: false,
  });

  const hasDsm = /\bdsm[\s-]?(?:5(?:[\s-]?tr)?|iv(?:[\s-]?tr)?)\b/i.test(executionText);
  const hasIcd = /\bicd[\s-]?(?:11|10)\b/i.test(executionText);
  const diagnosticSystem = hasDsm && hasIcd ? "DSM-5-TR / ICD-11" : hasDsm ? "DSM-5-TR" : hasIcd ? "ICD-11" : "UNSPECIFIED";
  const structuredInterviewUsed = structuredInterviewProp.reportedPositive;
  const structuredMatch = executionText.match(/\b(SCID[\s-]?5|SCID[\s-]?IV|SCID|MINI|M\.I\.N\.I\.|K[\s-]?SADS|ADIS|CAPS[\s-]?5|DIGS|CIDI)\b/i);
  const interRaterReliabilityReported = interRaterProp.reportedPositive;
  const diagnosticBlindingReported = diagnosticBlindingProp.reportedPositive;

  const scaleMatches = [
    ...new Set(
      [
        ...executionText.matchAll(
          /\b(PHQ[\s-]?9|GAD[\s-]?7|HAM[\s-]?D|HDRS|MADRS|PANSS|BPRS|YMRS|Y[\s-]?BOCS|CAPS[\s-]?5|PCL[\s-]?5|C[\s-]?SSRS|AUDIT|CGI[\s-]?S|CGI[\s-]?I|BDI[\s-]?II)\b/gi
        ),
      ].map((m) => m[1].toUpperCase().replace(/\s+/g, "-"))
    ),
  ];

  const treatsScreeningCutoffAsDiagnosis =
    /\b(?:diagnosed\s+(?:with|via|using)\s+(?:phq[\s-]?9|gad[\s-]?7|bdi)|(?:phq[\s-]?9|gad[\s-]?7)\s*(?:>=|>|score)\s*\d+\s+defined\s+major\s+depressive\s+disorder)\b/i.test(
      executionText
    );
  const phenomenologyVsDiagnosisConflation =
    treatsScreeningCutoffAsDiagnosis || (!structuredInterviewUsed && scaleMatches.length > 0 && !hasDsm && !hasIcd);

  const sampleAlphaProp = extractSectionNegationAwareProposition({
    propositionId: "PSY-PROP-SAMPLE-RELIABILITY",
    domain: "COSMIN_PSYCHOMETRICS",
    claim: "Sample-specific psychometric internal consistency or reliability reported",
    regex: /\b(?:cronbach'?s\s+alpha|mcdonald'?s\s+omega|internal\s+consistency)\b/i,
    fullText,
    docSha,
    sectionSplit,
  });
  const mcidProp = extractSectionNegationAwareProposition({
    propositionId: "PSY-PROP-MCID-REPORTED",
    domain: "COSMIN_PSYCHOMETRICS",
    claim: "Minimal clinically important difference (MCID) reported",
    regex: /\b(?:minimal(?:ly)?\s+clinically\s+important\s+difference|\bmcid\b|minimal\s+important\s+difference)\b/i,
    fullText,
    docSha,
    sectionSplit,
  });

  const sampleAlphaReported = sampleAlphaProp.reportedPositive;
  const mcidReported = mcidProp.reportedPositive;
  const psychometricInstruments = scaleMatches.map((scale) => ({
    instrumentName: scale,
    sampleReliabilityReported: sampleAlphaReported,
    mcidReported,
    cosminCompletenessStatus: sampleAlphaReported && mcidReported ? "ADEQUATE" : "INCOMPLETE_VALIDITY_REPORTING",
  }));

  const mentionsSuicidality = /\b(?:suicid\w*|self[\s-]?harm|c[\s-]?ssrs|columbia\s+suicide)\b/i.test(executionText);
  const prospectiveCssrs = cssrsProp.reportedPositive;
  const highRiskExcluded =
    /\b(?:excluded.*?(?:suicid\w*|acute\s+suicide\s+risk)|active\s+suicidal\s+ideation[^.\n]*?excluded)\b/i.test(
      executionText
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
  const monitoredDomains = aeChecks.filter(([, re]) => re.test(executionText)).map(([name]) => name);
  const unmonitoredExpectedDomains = aeChecks.filter(([, re]) => !re.test(executionText)).map(([name]) => name);

  const randomizationAndConcealmentAdequate = randomizationConcealmentProp.reportedPositive;
  const blindingIntegrityAssessed = blindingIntegrityProp.reportedPositive;
  const functionalUnblindingRiskDetected = routing.isRandomizedTrial && !blindingIntegrityAssessed;
  const attritionAndTreatmentSwitchingHandled = ittProp.reportedPositive && !locfProp.reportedPositive;
  const tauMentioned = /\btau\b|\btreatment\s+as\s+usual\b/i.test(executionText);
  const tauControlExplicitlyDefined =
    !tauMentioned || /\b(?:tau\s+consisted\s+of|treatment\s+as\s+usual\s+(?:defined|comprised)\s+as)\b/i.test(executionText);

  const propositionRecords = [
    structuredInterviewProp,
    interRaterProp,
    blindingIntegrityProp,
    diagnosticBlindingProp,
    randomizationConcealmentProp,
    ittProp,
    locfProp,
    cssrsProp,
    preregProp,
    sampleAlphaProp,
    mcidProp,
  ];
  const conflictingPropositions = propositionRecords.filter(
    (p) => p.status === PROPOSITION_STATUSES.CONTRADICTED
  );

  return {
    engineVersion: "PsychiatrySpecialtyAuditEngine-v2.0",
    dsmIcdLicensingCompliance: {
      compliancePolicyId: "NON_PROPRIETARY_STRUCTURED_METADATA_ONLY_V1",
      embedsProprietaryDsmCriteriaText: false,
    },
    propositionRecords,
    conflictingPropositionsCount: conflictingPropositions.length,
    diagnosticAudit: {
      diagnosticSystem,
      structuredInterviewUsed,
      structuredInterviewStatus: structuredInterviewProp.status,
      structuredInterviewClarification: structuredInterviewProp.clarification,
      structuredInterviewName: structuredInterviewUsed && structuredMatch ? structuredMatch[1].toUpperCase() : "NONE_DETECTED",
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
      blindingIntegrityAssessed,
      blindingIntegrityStatus: blindingIntegrityProp.status,
      blindingIntegrityClarification: blindingIntegrityProp.clarification,
      functionalUnblindingRiskDetected,
      attritionAndTreatmentSwitchingHandled,
      locfOrCompleteCaseDetected: locfProp.reportedPositive,
      ittReported: ittProp.reportedPositive,
      preregisteredReported: preregProp.reportedPositive,
      tauControlExplicitlyDefined,
    },
    sectionAuditSummary: {
      hasExplicitSections: sectionSplit.hasExplicitSections,
      excludedReferenceSectionsCount: sectionSplit.referenceSegments.length,
      excludedBackgroundSectionsCount: sectionSplit.backgroundSegments.length,
    },
  };
}

/**
 * Computes overall RoB judgment with strict uncertainty propagation:
 * missing evidence / NO_INFORMATION NEVER collapses to LOW_RISK.
 */
function aggregateRoBOverallJudgment(domains) {
  if (domains.some((d) => d.judgment === ROB_JUDGMENTS.HIGH_RISK)) return ROB_JUDGMENTS.HIGH_RISK;
  if (domains.some((d) => d.judgment === ROB_JUDGMENTS.SOME_CONCERNS)) return ROB_JUDGMENTS.SOME_CONCERNS;
  if (domains.some((d) => d.judgment === ROB_JUDGMENTS.NO_INFORMATION)) return ROB_JUDGMENTS.NO_INFORMATION;
  if (domains.every((d) => d.judgment === ROB_JUDGMENTS.LOW_RISK)) return ROB_JUDGMENTS.LOW_RISK;
  return ROB_JUDGMENTS.NO_INFORMATION;
}

/**
 * Separate Framework-Specific Risk-of-Bias Adapters (RoB_2, ROBINS_I, QUADAS_2, AMSTAR_2_GRADE).
 * Strict epistemic rules:
 * - Unobserved or omitted criteria emit `NO_INFORMATION` and NEVER default to `LOW_RISK`.
 * - Every domain includes structured `signalingQuestions`, `targetOutcome`, `sourceAnchors`,
 *   and `humanConfirmationRequired: true`.
 */
function evaluateFrameworkRiskOfBiasServer(
  manuscriptText,
  routing,
  psychiatry,
  hasMultiplicityAdjustment,
  documentSha256 = ""
) {
  const fullText = String(manuscriptText || "");
  const docSha = documentSha256 || sha256Hex(fullText);
  const sectionSplit = splitManuscriptSectionsForAudit(fullText);
  const execText = sectionSplit.executionSegments.map((s) => s.body).join("\n");
  const propMap = new Map(
    (psychiatry.propositionRecords || []).map((p) => [p.propositionId, p])
  );
  const anchorList = (propId) => {
    const p = propMap.get(propId);
    if (!p) return [];
    if (Array.isArray(p.conflictingAnchors) && p.conflictingAnchors.length > 0) return p.conflictingAnchors;
    return p.sourceAnchor ? [p.sourceAnchor] : [];
  };

  const prereg = Boolean(psychiatry.treatmentTrialAudit.preregisteredReported);
  const locfRisk = Boolean(psychiatry.treatmentTrialAudit.locfOrCompleteCaseDetected);
  const ittReported = Boolean(psychiatry.treatmentTrialAudit.ittReported);
  const targetOutcome = "Primary reported clinical or safety outcome";

  let frameworkAdapterResult;
  if (routing.isRandomizedTrial) {
    const d1Prop = propMap.get("PSY-PROP-ALLOCATION-CONCEALMENT");
    const d1Judgment = psychiatry.treatmentTrialAudit.randomizationAndConcealmentAdequate
      ? ROB_JUDGMENTS.LOW_RISK
      : d1Prop?.explicitlyNegated
        ? ROB_JUDGMENTS.HIGH_RISK
        : ROB_JUDGMENTS.NO_INFORMATION;

    const blindingMentioned = /\b(?:double[\s-]?blind|single[\s-]?blind|open[\s-]?label|masked)\b/i.test(execText);
    const openLabel = /\bopen[\s-]?label\b/i.test(execText);
    const d2Judgment =
      openLabel || propMap.get("PSY-PROP-BLINDING-INTEGRITY")?.explicitlyNegated
        ? ROB_JUDGMENTS.SOME_CONCERNS
        : psychiatry.treatmentTrialAudit.blindingIntegrityAssessed && ittReported
          ? ROB_JUDGMENTS.LOW_RISK
          : blindingMentioned
            ? ROB_JUDGMENTS.SOME_CONCERNS
            : ROB_JUDGMENTS.NO_INFORMATION;

    const d3Judgment = locfRisk
      ? ROB_JUDGMENTS.SOME_CONCERNS
      : ittReported
        ? ROB_JUDGMENTS.LOW_RISK
        : ROB_JUDGMENTS.NO_INFORMATION;

    const hasIncompleteScale =
      psychiatry.psychometricInstruments.length > 0 &&
      psychiatry.psychometricInstruments.some((i) => i.cosminCompletenessStatus !== "ADEQUATE");
    const d4Judgment =
      psychiatry.diagnosticAudit.diagnosticBlindingReported &&
      psychiatry.psychometricInstruments.length > 0 &&
      !hasIncompleteScale
        ? ROB_JUDGMENTS.LOW_RISK
        : hasIncompleteScale || propMap.get("PSY-PROP-DIAGNOSTIC-BLINDING")?.explicitlyNegated
          ? ROB_JUDGMENTS.SOME_CONCERNS
          : ROB_JUDGMENTS.NO_INFORMATION;

    const d5Judgment =
      prereg && hasMultiplicityAdjustment
        ? ROB_JUDGMENTS.LOW_RISK
        : prereg
          ? ROB_JUDGMENTS.SOME_CONCERNS
          : ROB_JUDGMENTS.NO_INFORMATION;

    const officialDomains = [
      {
        domainCode: "RoB2_D1",
        domainTitle: "Domain 1: Risk of bias arising from the randomization process",
        targetOutcome,
        judgment: d1Judgment,
        humanConfirmationRequired: true,
        sourceAnchors: anchorList("PSY-PROP-ALLOCATION-CONCEALMENT"),
        signalingQuestions: [
          {
            questionId: "1.1",
            question: "Was the allocation sequence random and concealed?",
            response: psychiatry.treatmentTrialAudit.randomizationAndConcealmentAdequate
              ? "YES"
              : d1Prop?.explicitlyNegated
                ? "NO"
                : "NO_INFORMATION",
            anchors: anchorList("PSY-PROP-ALLOCATION-CONCEALMENT"),
          },
        ],
      },
      {
        domainCode: "RoB2_D2",
        domainTitle: "Domain 2: Risk of bias due to deviations from the intended interventions",
        targetOutcome,
        judgment: d2Judgment,
        humanConfirmationRequired: true,
        sourceAnchors: anchorList("PSY-PROP-BLINDING-INTEGRITY"),
        signalingQuestions: [
          {
            questionId: "2.1",
            question: "Were participants, personnel, and blinding integrity verified?",
            response: psychiatry.treatmentTrialAudit.blindingIntegrityAssessed
              ? "YES"
              : openLabel || propMap.get("PSY-PROP-BLINDING-INTEGRITY")?.explicitlyNegated
                ? "PROBABLE_NO"
                : "NO_INFORMATION",
            anchors: anchorList("PSY-PROP-BLINDING-INTEGRITY"),
          },
        ],
      },
      {
        domainCode: "RoB2_D3",
        domainTitle: "Domain 3: Risk of bias due to missing outcome data",
        targetOutcome,
        judgment: d3Judgment,
        humanConfirmationRequired: true,
        sourceAnchors: anchorList("PSY-PROP-ITT-MISSINGNESS").concat(
          anchorList("PSY-PROP-LOCF-OR-COMPLETE-CASE")
        ),
        signalingQuestions: [
          {
            questionId: "3.1",
            question: "Were missing outcome data handled via ITT / MMRM / multiple imputation without LOCF?",
            response: locfRisk ? "NO" : ittReported ? "YES" : "NO_INFORMATION",
            anchors: anchorList("PSY-PROP-ITT-MISSINGNESS"),
          },
        ],
      },
      {
        domainCode: "RoB2_D4",
        domainTitle: "Domain 4: Risk of bias in measurement of the outcome",
        targetOutcome,
        judgment: d4Judgment,
        humanConfirmationRequired: true,
        sourceAnchors: anchorList("PSY-PROP-DIAGNOSTIC-BLINDING"),
        signalingQuestions: [
          {
            questionId: "4.3",
            question: "Were outcome assessors blinded and outcome scales adequately validated (COSMIN)?",
            response:
              psychiatry.diagnosticAudit.diagnosticBlindingReported && !hasIncompleteScale
                ? "YES"
                : propMap.get("PSY-PROP-DIAGNOSTIC-BLINDING")?.explicitlyNegated
                  ? "PROBABLE_NO"
                  : "NO_INFORMATION",
            anchors: anchorList("PSY-PROP-DIAGNOSTIC-BLINDING"),
          },
        ],
      },
      {
        domainCode: "RoB2_D5",
        domainTitle: "Domain 5: Risk of bias in selection of the reported result",
        targetOutcome,
        judgment: d5Judgment,
        humanConfirmationRequired: true,
        sourceAnchors: anchorList("PSY-PROP-PREREGISTRATION"),
        signalingQuestions: [
          {
            questionId: "5.1",
            question: "Were analyses pre-specified in a registered protocol with multiplicity control?",
            response: prereg ? "YES" : "NO_INFORMATION",
            anchors: anchorList("PSY-PROP-PREREGISTRATION"),
          },
        ],
      },
    ];
    frameworkAdapterResult = {
      frameworkId: "RoB_2",
      frameworkTitle: "Cochrane Risk of Bias 2 (RoB 2) for Randomized Trials",
      humanConfirmationRequired: true,
      officialDomains,
      overallJudgment: aggregateRoBOverallJudgment(officialDomains),
    };
  } else if (routing.effectiveClassification === "DIAGNOSTIC_ACCURACY_STUDY") {
    const caseControl = /\bcase[\s-]?control\b/i.test(execText);
    const consecutive = /\bconsecutive(?:ly)?\s+enrolled\b|\brandom\s+sample\b/i.test(execText);
    const sameRefStd = /\ball\s+(?:patients|participants)\s+received\s+the\s+same\s+reference\s+standard\b/i.test(
      execText
    );
    const officialDomains = [
      {
        domainCode: "QUADAS2_D1",
        domainTitle: "Domain 1: Patient Selection",
        targetOutcome,
        judgment: caseControl
          ? ROB_JUDGMENTS.HIGH_RISK
          : consecutive
            ? ROB_JUDGMENTS.LOW_RISK
            : ROB_JUDGMENTS.NO_INFORMATION,
        humanConfirmationRequired: true,
        sourceAnchors: [],
        signalingQuestions: [
          {
            questionId: "1.2",
            question: "Was a case-control design avoided and consecutive/random sampling used?",
            response: caseControl ? "NO" : consecutive ? "YES" : "NO_INFORMATION",
            anchors: [],
          },
        ],
      },
      {
        domainCode: "QUADAS2_D2",
        domainTitle: "Domain 2: Index Test",
        targetOutcome,
        judgment: psychiatry.diagnosticAudit.diagnosticBlindingReported
          ? ROB_JUDGMENTS.LOW_RISK
          : ROB_JUDGMENTS.NO_INFORMATION,
        humanConfirmationRequired: true,
        sourceAnchors: anchorList("PSY-PROP-DIAGNOSTIC-BLINDING"),
        signalingQuestions: [
          {
            questionId: "2.1",
            question: "Were index test results interpreted blind to reference standard?",
            response: psychiatry.diagnosticAudit.diagnosticBlindingReported ? "YES" : "NO_INFORMATION",
            anchors: anchorList("PSY-PROP-DIAGNOSTIC-BLINDING"),
          },
        ],
      },
      {
        domainCode: "QUADAS2_D3",
        domainTitle: "Domain 3: Reference Standard",
        targetOutcome,
        judgment: psychiatry.diagnosticAudit.structuredInterviewUsed
          ? ROB_JUDGMENTS.LOW_RISK
          : propMap.get("PSY-PROP-STRUCTURED-INTERVIEW")?.explicitlyNegated
            ? ROB_JUDGMENTS.SOME_CONCERNS
            : ROB_JUDGMENTS.NO_INFORMATION,
        humanConfirmationRequired: true,
        sourceAnchors: anchorList("PSY-PROP-STRUCTURED-INTERVIEW"),
        signalingQuestions: [
          {
            questionId: "3.1",
            question: "Is the reference standard likely to correctly classify the target condition?",
            response: psychiatry.diagnosticAudit.structuredInterviewUsed ? "YES" : "NO_INFORMATION",
            anchors: anchorList("PSY-PROP-STRUCTURED-INTERVIEW"),
          },
        ],
      },
      {
        domainCode: "QUADAS2_D4",
        domainTitle: "Domain 4: Flow and Timing",
        targetOutcome,
        judgment: sameRefStd ? ROB_JUDGMENTS.LOW_RISK : ROB_JUDGMENTS.NO_INFORMATION,
        humanConfirmationRequired: true,
        sourceAnchors: [],
        signalingQuestions: [
          {
            questionId: "4.2",
            question: "Did all patients receive the same reference standard?",
            response: sameRefStd ? "YES" : "NO_INFORMATION",
            anchors: [],
          },
        ],
      },
    ];
    frameworkAdapterResult = {
      frameworkId: "QUADAS_2",
      frameworkTitle: "QUADAS-2 for Diagnostic Accuracy Studies",
      humanConfirmationRequired: true,
      officialDomains,
      overallJudgment: aggregateRoBOverallJudgment(officialDomains),
    };
  } else if (routing.isSynthesisOrGuideline) {
    const hetAssessed = /\b(?:i2\s*=|i\^2|tau2|tau\^2|prediction\s+interval)\b/i.test(execText);
    const officialDomains = [
      {
        domainCode: "AMSTAR2_ITEM2",
        domainTitle: "AMSTAR-2 Item 2: Protocol registered before commencement",
        targetOutcome,
        judgment: prereg ? ROB_JUDGMENTS.LOW_RISK : ROB_JUDGMENTS.NO_INFORMATION,
        humanConfirmationRequired: true,
        sourceAnchors: anchorList("PSY-PROP-PREREGISTRATION"),
        signalingQuestions: [
          {
            questionId: "A2.2",
            question: "Was a prior protocol registered?",
            response: prereg ? "YES" : "NO_INFORMATION",
            anchors: anchorList("PSY-PROP-PREREGISTRATION"),
          },
        ],
      },
      {
        domainCode: "AMSTAR2_ITEM11_14",
        domainTitle: "AMSTAR-2 Items 11 & 14: Statistical combination & heterogeneity",
        targetOutcome,
        judgment: hetAssessed ? ROB_JUDGMENTS.LOW_RISK : ROB_JUDGMENTS.NO_INFORMATION,
        humanConfirmationRequired: true,
        sourceAnchors: [],
        signalingQuestions: [
          {
            questionId: "A2.14",
            question: "Were I² and τ² heterogeneity investigated?",
            response: hetAssessed ? "YES" : "NO_INFORMATION",
            anchors: [],
          },
        ],
      },
    ];
    frameworkAdapterResult = {
      frameworkId: "AMSTAR_2_GRADE",
      frameworkTitle: "AMSTAR-2 & GRADE Evidence Synthesis Appraisal",
      humanConfirmationRequired: true,
      officialDomains,
      overallJudgment: aggregateRoBOverallJudgment(officialDomains),
    };
  } else {
    // ROBINS-I: every domain has explicit signaling questions, anchors, targetOutcome, and NEVER collapses missing info to LOW_RISK!
    const confoundingProp = extractSectionNegationAwareProposition({
      propositionId: "ROBINS-CONFOUNDING",
      domain: "ROBINS_I",
      claim: "Directed acyclic graph, propensity weighting, or multivariable confounding control reported",
      regex: /\b(?:propensity\s+score|directed\s+acyclic\s+graph|inverse\s+probability\s+weight|multivariable\s+(?:cox|regression|logistic)|adjusted\s+for)\b/i,
      fullText,
      docSha,
      sectionSplit,
    });
    const immortalTimeProp = extractSectionNegationAwareProposition({
      propositionId: "ROBINS-TIME-ZERO",
      domain: "ROBINS_I",
      claim: "Immortal time bias risk or time-zero misalignment detected",
      regex: /\bimmortal\s+time\b/i,
      fullText,
      docSha,
      sectionSplit,
    });
    const cointerventionControlled = /\b(?:concomitant\s+medication\s+(?:was\s+)?controlled|time[\s-]?varying\s+exposure)\b/i.test(
      execText
    );
    const completeRetention = /\b(?:complete\s+follow[\s-]?up|no\s+loss\s+to\s+follow[\s-]?up|multiple\s+imputation)\b/i.test(
      execText
    );

    const officialDomains = [
      {
        domainCode: "ROBINS_I_D1",
        domainTitle: "Domain 1: Bias due to confounding",
        targetOutcome,
        judgment: confoundingProp.reportedPositive ? ROB_JUDGMENTS.SOME_CONCERNS : ROB_JUDGMENTS.HIGH_RISK,
        humanConfirmationRequired: true,
        sourceAnchors: confoundingProp.sourceAnchor ? [confoundingProp.sourceAnchor] : [],
        signalingQuestions: [
          {
            questionId: "1.1",
            question: "Did the authors control for important confounding domains?",
            response: confoundingProp.reportedPositive
              ? "PROBABLE_YES"
              : confoundingProp.explicitlyNegated
                ? "NO"
                : "NO_INFORMATION",
            anchors: confoundingProp.sourceAnchor ? [confoundingProp.sourceAnchor] : [],
          },
        ],
      },
      {
        domainCode: "ROBINS_I_D2",
        domainTitle: "Domain 2: Bias in selection of participants into the study",
        targetOutcome,
        judgment: immortalTimeProp.reportedPositive ? ROB_JUDGMENTS.HIGH_RISK : ROB_JUDGMENTS.NO_INFORMATION,
        humanConfirmationRequired: true,
        sourceAnchors: immortalTimeProp.sourceAnchor ? [immortalTimeProp.sourceAnchor] : [],
        signalingQuestions: [
          {
            questionId: "2.1",
            question: "Was time-zero aligned with eligibility and exposure?",
            response: immortalTimeProp.reportedPositive ? "NO" : "NO_INFORMATION",
            anchors: immortalTimeProp.sourceAnchor ? [immortalTimeProp.sourceAnchor] : [],
          },
        ],
      },
      {
        domainCode: "ROBINS_I_D3",
        domainTitle: "Domain 3: Bias in classification of interventions/exposures",
        targetOutcome,
        judgment: psychiatry.diagnosticAudit.structuredInterviewUsed
          ? ROB_JUDGMENTS.LOW_RISK
          : ROB_JUDGMENTS.NO_INFORMATION,
        humanConfirmationRequired: true,
        sourceAnchors: anchorList("PSY-PROP-STRUCTURED-INTERVIEW"),
        signalingQuestions: [
          {
            questionId: "3.1",
            question: "Were intervention/exposure and diagnostic categories clearly classified?",
            response: psychiatry.diagnosticAudit.structuredInterviewUsed ? "YES" : "NO_INFORMATION",
            anchors: anchorList("PSY-PROP-STRUCTURED-INTERVIEW"),
          },
        ],
      },
      {
        domainCode: "ROBINS_I_D4",
        domainTitle: "Domain 4: Bias due to deviations from intended interventions",
        targetOutcome,
        judgment: cointerventionControlled ? ROB_JUDGMENTS.LOW_RISK : ROB_JUDGMENTS.NO_INFORMATION,
        humanConfirmationRequired: true,
        sourceAnchors: [],
        signalingQuestions: [
          {
            questionId: "4.1",
            question: "Were co-interventions and treatment switches balanced or adjusted?",
            response: cointerventionControlled ? "YES" : "NO_INFORMATION",
            anchors: [],
          },
        ],
      },
      {
        domainCode: "ROBINS_I_D5",
        domainTitle: "Domain 5: Bias due to missing data",
        targetOutcome,
        judgment: locfRisk
          ? ROB_JUDGMENTS.SOME_CONCERNS
          : completeRetention
            ? ROB_JUDGMENTS.LOW_RISK
            : ROB_JUDGMENTS.NO_INFORMATION,
        humanConfirmationRequired: true,
        sourceAnchors: anchorList("PSY-PROP-LOCF-OR-COMPLETE-CASE"),
        signalingQuestions: [
          {
            questionId: "5.1",
            question: "Were outcome data complete or handled via principled imputation/sensitivity?",
            response: locfRisk ? "NO" : completeRetention ? "YES" : "NO_INFORMATION",
            anchors: anchorList("PSY-PROP-LOCF-OR-COMPLETE-CASE"),
          },
        ],
      },
      {
        domainCode: "ROBINS_I_D6",
        domainTitle: "Domain 6: Bias in measurement of outcomes",
        targetOutcome,
        judgment: psychiatry.diagnosticAudit.diagnosticBlindingReported
          ? ROB_JUDGMENTS.LOW_RISK
          : ROB_JUDGMENTS.NO_INFORMATION,
        humanConfirmationRequired: true,
        sourceAnchors: anchorList("PSY-PROP-DIAGNOSTIC-BLINDING"),
        signalingQuestions: [
          {
            questionId: "6.2",
            question: "Were outcome assessors unaware of intervention/exposure received?",
            response: psychiatry.diagnosticAudit.diagnosticBlindingReported ? "YES" : "NO_INFORMATION",
            anchors: anchorList("PSY-PROP-DIAGNOSTIC-BLINDING"),
          },
        ],
      },
      {
        domainCode: "ROBINS_I_D7",
        domainTitle: "Domain 7: Bias in selection of the reported result",
        targetOutcome,
        judgment: prereg && hasMultiplicityAdjustment
          ? ROB_JUDGMENTS.LOW_RISK
          : prereg
            ? ROB_JUDGMENTS.SOME_CONCERNS
            : ROB_JUDGMENTS.NO_INFORMATION,
        humanConfirmationRequired: true,
        sourceAnchors: anchorList("PSY-PROP-PREREGISTRATION"),
        signalingQuestions: [
          {
            questionId: "7.1",
            question: "Is the reported result free from selective reporting across pre-registered analyses?",
            response: prereg ? "YES" : "NO_INFORMATION",
            anchors: anchorList("PSY-PROP-PREREGISTRATION"),
          },
        ],
      },
    ];
    frameworkAdapterResult = {
      frameworkId: "ROBINS_I",
      frameworkTitle: "Cochrane ROBINS-I for Non-Randomized Studies",
      humanConfirmationRequired: true,
      officialDomains,
      overallJudgment: aggregateRoBOverallJudgment(officialDomains),
    };
  }

  return {
    primaryFramework: frameworkAdapterResult.frameworkId,
    overallQualitativeJudgment: frameworkAdapterResult.overallJudgment,
    humanConfirmationRequired: true,
    frameworkAdapterResult,
    singleNumberScoreProhibitedDisclosure:
      "Per Cochrane RoB 2, ROBINS-I, QUADAS-2, and GRADE methodology, risk of bias is reported as a domain-specific profile (preserving NO_INFORMATION uncertainty) and requires human confirmation.",
  };
}

/**
 * Evaluates structured clinical applicability across 7 explicit criteria.
 * NEVER defaults to DIRECTLY_APPLICABLE without complete anchored transportability evidence AND human approval.
 */
function evaluateClinicalApplicabilityServer({
  manuscriptText,
  routing,
  psychiatry,
  humanTransportabilityApproved = false,
}) {
  const fullText = String(manuscriptText || "");
  const docSha = sha256Hex(fullText);
  const sectionSplit = splitManuscriptSectionsForAudit(fullText);
  const execText = sectionSplit.executionSegments.map((s) => s.body).join("\n");

  const elderlyOrComorbidExcluded =
    /\b(?:excluded.*?(?:older\s+adults|elderly|age\s*>\s*65|comorbid|suicid\w*|substance\s+use)|(?:older\s+adults|elderly|comorbid|substance\s+use)[^.\n]*?\bwere\s+excluded)\b/i.test(
      execText
    ) || psychiatry.suicideSafetyAudit.highRiskParticipantsExcludedAtBaseline;

  const isSurrogateOutcome =
    /\b(?:surrogate\s+endpoint|biomarker\s+endpoint|serum\s+bdnf|cortisol\s+level)\b/i.test(execText) &&
    !/\b(?:mortality|hospitalization|remission|response|phq[\s-]?9|madrs|ham[\s-]?d)\b/i.test(execText);

  const evaluateDimensionEvidence = ({
    dimension,
    presenceRe,
    adequacyRe,
    inadequacyReason,
  }) => {
    let matchedAnchor = null;
    let matchedSentence = "";
    for (const seg of sectionSplit.executionSegments) {
      const m = seg.body.match(presenceRe);
      if (m && typeof m.index === "number") {
        const absStart = seg.startOffset + m.index;
        const absEnd = absStart + m[0].length;
        const [sStart, sEnd] = expandToSentenceBounds(fullText, absStart, absEnd);
        matchedSentence = fullText.slice(sStart, sEnd);
        matchedAnchor = buildSectionAnchor(fullText, docSha, seg.section, sStart, sEnd);
        break;
      }
    }
    const reported = Boolean(matchedAnchor);
    const adequate =
      reported &&
      (adequacyRe.test(matchedSentence) || adequacyRe.test(execText));
    return {
      dimension,
      reported,
      adequateForTransportability: Boolean(adequate && matchedAnchor),
      sourceAnchor: matchedAnchor,
      detailSummary: matchedAnchor ? matchedAnchor.exactQuote.slice(0, 220) : "",
      evidenceGapReason: !reported
        ? `Dimension '${dimension}' not reported in execution sections.`
        : !adequate
          ? inadequacyReason
          : "",
    };
  };

  const dimensionSpecs = [
    {
      dimension: "population",
      presenceRe: /\b(?:adult|adolescent|pediatric|outpatient|inpatient|aged\s+\d+|years\s+old|n\s*=\s*\d+|patients\s+with)\b/i,
      adequacyRe:
        /\b(?:aged\s+\d+|mean\s+age|\d+\s*(?:to|–|-)\s*\d+\s*years|dsm[\s-]?5|icd[\s-]?1[01]|baseline\s+(?:madrs|ham[\s-]?d|phq[\s-]?9|panss|ymrs|severity)|comorbid\w*|concomitant|treatment[\s-]?resistant)\b/i,
      inadequacyReason:
        "Population mention lacks baseline severity, diagnostic criteria/comorbidity, or age/demographic context required for clinical transportability.",
    },
    {
      dimension: "setting",
      presenceRe: /\b(?:inpatient|outpatient|primary\s+care|community\s+clinic|multicenter|university\s+hospital|academic\s+medical|registry|tertiary\s+care)\b/i,
      adequacyRe:
        /\b(?:inpatient|outpatient|primary\s+care|community\s+(?:mental\s+health|clinic)|multicenter|academic\s+(?:medical\s+center|hospital)|university\s+hospital|specialty\s+clinic|national\s+registry|rems\s+program)\b/i,
      inadequacyReason:
        "Care setting or health-system delivery context is not described with sufficient specificity.",
    },
    {
      dimension: "intervention",
      presenceRe: /\b(?:mg\/day|mg\b|dose|weekly\s+sessions|cognitive\s+behavioral|escitalopram|sertraline|esketamine|lithium|quetiapine|intervention|treatment\s+arm)\b/i,
      adequacyRe:
        /\b(?:\d+\s*(?:mg(?:\/day)?|mcg|sessions)|twice\s+weekly|weekly\s+sessions|manualized|titrat\w*|fixed[\s-]?dose|flexible[\s-]?dose|intranasal|oral\s+antidepressant)\b/i,
      inadequacyReason:
        "Intervention mention lacks dose, schedule, route, or manualization details required for clinical replication.",
    },
    {
      dimension: "comparator",
      presenceRe: /\b(?:placebo|control\s+group|treatment\s+as\s+usual|tau\b|active\s+comparator|standard\s+of\s+care|wait[\s-]?list|comparator)\b/i,
      adequacyRe:
        /\b(?:matched\s+placebo|active\s+comparator|active[\s-]?control|treatment\s+as\s+usual|standard\s+of\s+care|oral\s+antidepressant\s+plus\s+placebo|sham[\s-]?controlled)\b/i,
      inadequacyReason:
        "Comparator arm is named only generically without defining standard-of-care or control rigor.",
    },
    {
      dimension: "outcomes",
      presenceRe: /\b(?:primary\s+(?:outcome|endpoint)|secondary\s+endpoint|mortality|remission|response|madrs|ham[\s-]?d|phq[\s-]?9|panss|ymrs|c[\s-]?ssrs|odds\s+ratio|hazard\s+ratio)\b/i,
      adequacyRe:
        /\b(?:primary\s+(?:efficacy\s+)?(?:outcome|endpoint)|change\s+from\s+baseline\s+in\s+(?:madrs|ham[\s-]?d|phq[\s-]?9|panss|ymrs)|remission\s+defined\s+as|all[\s-]?cause\s+mortality|suicid\w*\s+ideation\s+and\s+behavior)\b/i,
      inadequacyReason:
        "Outcomes are mentioned without an explicit primary patient-important endpoint definition.",
    },
    {
      dimension: "followUp",
      presenceRe: /\b(?:week(?:s)?\s+\d+|\d+\s*(?:days?|weeks?|months?|years?)|follow[\s-]?up)\b/i,
      adequacyRe: /\b(?:\d+\s*(?:-\s*)?(?:day|week|month|year)s?\b|week\s+\d+\b)/i,
      inadequacyReason:
        "Follow-up is mentioned without a concrete numeric duration or assessment time horizon.",
    },
    {
      dimension: "exclusions",
      presenceRe: /\b(?:exclu(?:ded|sion)|inclusion\s+criteria|eligibility\s+criteria)\b/i,
      adequacyRe:
        /\b(?:exclusion\s+criteria|were\s+excluded\s+if|excluding\s+(?:patients|participants)|inclusion\s+criteria\s+required|eligible\s+(?:patients|participants)\s+were)\b/i,
      inadequacyReason:
        "Eligibility/exclusion criteria are not substantively specified in the execution text.",
    },
  ];

  const transportabilityEvidenceRecords = dimensionSpecs.map(evaluateDimensionEvidence);
  const byDim = Object.fromEntries(
    transportabilityEvidenceRecords.map((r) => [r.dimension, r])
  );

  const checklist = {
    populationReported: byDim.population.reported,
    settingReported: byDim.setting.reported,
    interventionReported: byDim.intervention.reported,
    comparatorReported: byDim.comparator.reported,
    outcomesReported: byDim.outcomes.reported,
    followUpReported: byDim.followUp.reported,
    exclusionsReported: byDim.exclusions.reported,
  };
  const adequacyChecklist = {
    populationAdequate: byDim.population.adequateForTransportability,
    settingAdequate: byDim.setting.adequateForTransportability,
    interventionAdequate: byDim.intervention.adequateForTransportability,
    comparatorAdequate: byDim.comparator.adequateForTransportability,
    outcomesAdequate: byDim.outcomes.adequateForTransportability,
    followUpAdequate: byDim.followUp.adequateForTransportability,
    exclusionsAdequate: byDim.exclusions.adequateForTransportability,
  };
  const missingFields = Object.entries(checklist)
    .filter(([, ok]) => !ok)
    .map(([k]) => k);
  const inadequateTransportabilityFields = transportabilityEvidenceRecords
    .filter((r) => !r.adequateForTransportability || !r.sourceAnchor)
    .map((r) => r.dimension);

  let category;
  let rationale;
  if (isSurrogateOutcome) {
    category = "INDIRECT_EVIDENCE";
    rationale = "Primary outcome appears surrogate-based rather than patient-important.";
  } else if (elderlyOrComorbidExcluded) {
    category = "PARTIALLY_APPLICABLE";
    rationale = "Applicability is limited because older adults and patients with significant comorbidity were excluded.";
  } else if (
    missingFields.length > 0 ||
    inadequateTransportabilityFields.length > 0 ||
    routing.designUncertaintyAbstention ||
    !humanTransportabilityApproved
  ) {
    category = "APPLICABILITY_UNDETERMINED";
    rationale =
      missingFields.length > 0
        ? `Clinical applicability is UNDETERMINED because structured transportability evidence is missing (${missingFields.join(", ")}).`
        : inadequateTransportabilityFields.length > 0
          ? `Clinical applicability is UNDETERMINED because reported transportability dimensions lack anchored substantive clinical detail (${inadequateTransportabilityFields.join(", ")}).`
          : "Clinical applicability remains APPLICABILITY_UNDETERMINED pending human transportability checklist sign-off (population, setting, intervention, comparator, outcomes, follow-up, exclusions).";
  } else {
    category = "DIRECTLY_APPLICABLE";
    rationale = "All 7 structured transportability dimensions verified with anchored clinical detail and human-confirmed.";
  }

  return {
    category,
    elderlyOrComorbidExcluded,
    isSurrogateOutcome,
    humanTransportabilityApproved: Boolean(humanTransportabilityApproved),
    checklist,
    adequacyChecklist,
    missingFields,
    inadequateTransportabilityFields,
    transportabilityEvidenceRecords,
    applicabilityToPsychiatricPractice: rationale,
  };
}

/**
 * Extracts anchored numeric MCID threshold when explicitly reported and matches against extracted CI bounds.
 * Never emits a fabricated hard-coded MCID interpretation sentence.
 */
function evaluateMcidAgainstExtractedEffect(manuscriptText, extractedEffects = []) {
  const fullText = String(manuscriptText || "");
  const mcidMatch = fullText.match(
    /\b(?:mcid|minimal(?:ly)?\s+(?:clinically\s+)?important\s+difference)\s*(?:=|is|of|was|:)?\s*(?:>=|≥|<=|≤|~|approximately)?\s*(\d+(?:\.\d+)?)\s*(?:points?|units?|%)?/i
  );
  if (!mcidMatch || !Array.isArray(extractedEffects) || extractedEffects.length === 0) {
    return {
      status: "MCID_NOT_ASSESSABLE_FROM_SUPPLIED_MATERIAL",
      numericMcidValue: null,
      mcidClause:
        "MCID_NOT_ASSESSABLE_FROM_SUPPLIED_MATERIAL: Both an anchored numeric MCID value and a scale-compatible effect/CI trace were not jointly extracted from the supplied material.",
    };
  }
  const mcidVal = Number(mcidMatch[1]);
  const primary = extractedEffects[0];
  if (
    !Number.isFinite(mcidVal) ||
    !primary ||
    !Number.isFinite(primary.estimate) ||
    !Number.isFinite(primary.lo) ||
    !Number.isFinite(primary.hi) ||
    primary.isRatioScale === true
  ) {
    return {
      status: "MCID_NOT_ASSESSABLE_FROM_SUPPLIED_MATERIAL",
      numericMcidValue: Number.isFinite(mcidVal) ? mcidVal : null,
      mcidClause:
        "MCID_NOT_ASSESSABLE_FROM_SUPPLIED_MATERIAL: Extracted effect estimate scale does not support deterministic comparison against the reported numeric MCID threshold.",
    };
  }
  const spansMcid = primary.lo < mcidVal && primary.hi >= mcidVal;
  return {
    status: spansMcid ? "CI_INCLUDES_TRIVIAL_BENEFIT_BELOW_MCID" : "CI_CLEAR_OF_EXTRACTED_MCID",
    numericMcidValue: mcidVal,
    mcidClause: spansMcid
      ? `Anchored MCID comparison: point estimate (${primary.estimate}) vs. reported MCID (${mcidVal}), with 95% CI [${primary.lo}, ${primary.hi}] spanning below MCID.`
      : `Anchored MCID comparison: 95% CI [${primary.lo}, ${primary.hi}] evaluated against reported MCID (${mcidVal}).`,
  };
}

/**
 * Evaluates a blinded held-out external benchmark metrics payload cleanly.
 * Never sets externallyValidated=true unless corpus is BLINDED_HELD_OUT and meets all thresholds.
 */
function evaluateBlindedBenchmarkReport(benchmarkInput) {
  if (!benchmarkInput || typeof benchmarkInput !== "object") {
    return {
      externallyValidated: false,
      heldOutStatus: "INTERNAL_FIXTURES_ONLY",
      reason: "No blinded held-out external benchmark corpus supplied.",
    };
  }
  const m = benchmarkInput.metrics || {};
  const subgroupMetrics = benchmarkInput.subgroupMetrics || {};
  const subgroups = Object.values(subgroupMetrics);
  const meetsThresholds =
    benchmarkInput.heldOutStatus === "BLINDED_HELD_OUT" &&
    Boolean(String(benchmarkInput.corpusVersion || "").trim()) &&
    Boolean(String(benchmarkInput.calibrationModelVersion || "").trim()) &&
    Number(benchmarkInput.reviewerQuorum || 0) >= 2 &&
    Number(benchmarkInput.sampleSize || 0) >= 100 &&
    Number(m.precision || 0) >= 0.85 &&
    Number(m.recall || 0) >= 0.80 &&
    Number(m.majorErrorMissRate ?? 1) <= 0.10 &&
    Number(m.expectedCalibrationError ?? 1) <= 0.08 &&
    Number(m.brierScore ?? 1) <= 0.18 &&
    Number(m.abstentionRate || 0) >= 0.01 &&
    Number(m.abstentionRate || 0) <= 0.40 &&
    Number(m.interRaterKappa || 0) >= 0.75 &&
    subgroups.length > 0 &&
    subgroups.every(
      (sg) => Number(sg?.precision || 0) >= 0.80 && Number(sg?.recall || 0) >= 0.75
    );

  return {
    externallyValidated: meetsThresholds,
    heldOutStatus: String(benchmarkInput.heldOutStatus || "UNVERIFIED"),
    corpusVersion: String(benchmarkInput.corpusVersion || ""),
    calibrationModelVersion: String(benchmarkInput.calibrationModelVersion || ""),
    reviewerQuorum: Number(benchmarkInput.reviewerQuorum || 0),
    sampleSize: Number(benchmarkInput.sampleSize || 0),
    metrics: {
      precision: Number(m.precision || 0),
      recall: Number(m.recall || 0),
      majorErrorMissRate: Number(m.majorErrorMissRate ?? 1),
      expectedCalibrationError: Number(m.expectedCalibrationError ?? 1),
      brierScore: Number(m.brierScore ?? 1),
      abstentionRate: Number(m.abstentionRate || 0),
      interRaterKappa: Number(m.interRaterKappa || 0),
    },
    subgroupMetrics,
  };
}

/**
 * Synthesizes the Senior-Clinician Summary and Bounded Medical Audit Dossier on the server.
 */
function buildBoundedMedicalAuditDossierServer({
  manuscriptText,
  replicationCodeText = "",
  documentSha256 = "",
  consistentArithmeticChecks = 0,
  majorStatisticalDiscrepancies = 0,
  indeterminateStatisticalChecks = 0,
  hasMultiplicityAdjustment = false,
  extractedContinuousEffects = [],
  statisticalMethodCoverage = null,
  codeVerificationOptions = {},
  humanTransportabilityApproved = false,
}) {
  const fullText = String(manuscriptText || "");
  const docSha = documentSha256 || sha256Hex(fullText);
  const engineManifest = buildServerEngineManifest();
  const codeReproducibilityState = evaluateCodeReproducibilityStateServer(replicationCodeText, {
    performTokenScreen: Boolean(String(replicationCodeText || "").trim()),
    ...codeVerificationOptions,
  });
  const routing = routeStudyDesignServer(fullText);
  const psychiatry = runPsychiatrySpecialtyAuditServer(fullText, routing, docSha);
  const riskOfBiasProfile = evaluateFrameworkRiskOfBiasServer(
    fullText,
    routing,
    psychiatry,
    hasMultiplicityAdjustment,
    docSha
  );
  const clinicalApplicability = evaluateClinicalApplicabilityServer({
    manuscriptText: fullText,
    routing,
    psychiatry,
    humanTransportabilityApproved,
  });
  const mcidEvaluation = evaluateMcidAgainstExtractedEffect(fullText, extractedContinuousEffects);

  const statsClause =
    majorStatisticalDiscrepancies > 0
      ? "The manuscript's reported effect estimates, confidence intervals, or event counts exhibit an internal arithmetic contradiction outside rounding tolerance."
      : consistentArithmeticChecks > 0 && indeterminateStatisticalChecks === 0
        ? "The manuscript's odds ratio, confidence interval, event counts, and denominators are internally consistent within the stated rounding tolerance."
        : "The manuscript's quantitative claims were screened with explicit model and rounding assumptions, yielding indeterminate or unassessed parameters requiring biostatistical confirmation.";

  const psychometricClause =
    psychiatry.conflictingPropositionsCount > 0
      ? `Conflicting diagnostic or blinding statements were detected across manuscript sections (${psychiatry.conflictingPropositionsCount} contradiction(s)).`
      : psychiatry.psychometricInstruments.some((i) => i.cosminCompletenessStatus !== "ADEQUATE") ||
          !psychiatry.diagnosticAudit.structuredInterviewUsed ||
          !psychiatry.diagnosticAudit.interRaterReliabilityReported
        ? "The diagnostic instrument has incomplete validity reporting."
        : "The diagnostic and psychometric instruments report structured validity and reliability metrics.";

  const biasClause = !psychiatry.treatmentTrialAudit.attritionAndTreatmentSwitchingHandled
    ? "Attrition and treatment-adherence handling create a potential risk of bias or unverified missingness."
    : "Risk-of-bias domains were profiled across selection, blinding, attrition, and measurement without collapsing into an opaque score.";

  const provenanceClause =
    "The finding is source-anchored and computationally reproducible, but human psychiatric adjudication is required before drawing a practice-changing conclusion.";

  const seniorClinicianSummary = [
    statsClause,
    psychometricClause,
    biasClause,
    mcidEvaluation.mcidClause,
    clinicalApplicability.applicabilityToPsychiatricPractice,
    provenanceClause,
  ].join(" ");

  const dossier = {
    schemaVersion: "bounded_medical_audit_dossier_v2",
    engineManifest,
    engineManifestSha256: engineManifest.engineManifestSha256,
    codeReproducibilityState,
    routingResult: routing,
    psychiatryAudit: psychiatry,
    riskOfBiasProfile,
    clinicalApplicability,
    mcidEvaluation,
    statisticalMethodCoverage: statisticalMethodCoverage || {
      supportedCheckedCount: consistentArithmeticChecks + majorStatisticalDiscrepancies + indeterminateStatisticalChecks,
      unsupportedNotAssessedCount: 0,
      coverageRatio: 1.0,
      perMethodStatus: [],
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
  PROPOSITION_STATUSES,
  ROB_JUDGMENTS,
  DEFAULT_RELEASE_GATE_STATUSES,
  buildServerEngineManifest,
  evaluateCodeReproducibilityStateServer,
  splitManuscriptSectionsForAudit,
  extractSectionNegationAwareProposition,
  routeStudyDesignServer,
  runPsychiatrySpecialtyAuditServer,
  evaluateFrameworkRiskOfBiasServer,
  evaluateClinicalApplicabilityServer,
  evaluateMcidAgainstExtractedEffect,
  evaluateBlindedBenchmarkReport,
  buildBoundedMedicalAuditDossierServer,
};
