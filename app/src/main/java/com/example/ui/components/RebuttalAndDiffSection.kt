package com.example.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CompareArrows
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.filled.Save
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.R
import com.example.data.model.FindingRebuttalItem
import com.example.data.model.FindingResolutionStatus
import com.example.data.model.PaperReview
import com.example.data.model.ReviewFinding
import com.example.data.model.RevisionDiffItem
import com.example.data.model.RevisionDiffReport
import com.example.data.model.RevisionMatchStatus
import com.example.ui.theme.CupertinoAmber
import com.example.ui.theme.CupertinoBlue
import com.example.ui.theme.CupertinoGreen
import com.example.ui.theme.CupertinoIndigo
import com.example.ui.theme.CupertinoRed
import com.example.ui.theme.JetBrainsMonoFamily
import com.example.ui.theme.PlayfairDisplayFamily
import com.example.util.DossierFormattingEngine
import com.example.util.RebuttalExporter
import java.util.Locale
import kotlinx.coroutines.launch

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RebuttalChecklistSection(
  review: PaperReview,
  findings: List<ReviewFinding>,
  rebuttals: List<FindingRebuttalItem>,
  aiDraftingFindingIds: Set<String>,
  onUpdateRebuttal: (FindingRebuttalItem) -> Unit,
  onAiDraftRebuttal: (ReviewFinding) -> Unit
) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  var selectedFilterName by rememberSaveable(review.id) { mutableStateOf("ALL") }
  var isExportingPdf by remember { mutableStateOf(false) }

  val merged = remember(findings, rebuttals) {
    RebuttalExporter.mergeFindingsWithRebuttals(findings, rebuttals)
  }
  val addressedCount = remember(merged) {
    merged.count { (_, item) ->
      item.resolutionStatus == FindingResolutionStatus.ADDRESSED_IN_REVISION ||
        item.resolutionStatus == FindingResolutionStatus.REBUTTAL_DRAFTED
    }
  }
  val readinessRatio = if (merged.isEmpty()) 0f else addressedCount.toFloat() / merged.size.toFloat()

  val createMdLauncher = rememberLauncherForActivityResult(
    contract = ActivityResultContracts.CreateDocument("text/markdown")
  ) { uri ->
    if (uri != null) {
      scope.launch {
        val res = RebuttalExporter.writeMarkdownToUri(context, uri, review, rebuttals)
        val msg = if (res.isSuccess) {
          "Exported Response-to-Reviewers Markdown"
        } else {
          "Markdown export failed: ${res.exceptionOrNull()?.localizedMessage}"
        }
        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
      }
    }
  }

  Column(
    verticalArrangement = Arrangement.spacedBy(12.dp),
    modifier = Modifier
      .fillMaxWidth()
      .testTag("rebuttal_checklist_section")
  ) {
    IosGroupedCard(
      header = stringResource(R.string.rebuttal_tab_title),
      footer = "Link revision actions, author responses, and AI-assisted rebuttal drafts directly to each structured finding."
    ) {
      Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically
        ) {
          Column(modifier = Modifier.weight(1f)) {
            Text(
              text = "Rebuttal Readiness",
              style = MaterialTheme.typography.titleSmall,
              fontWeight = FontWeight.Bold
            )
            Text(
              text = "$addressedCount of ${merged.size} finding(s) addressed or drafted",
              style = MaterialTheme.typography.labelSmall,
              fontFamily = JetBrainsMonoFamily,
              color = if (addressedCount == merged.size && merged.isNotEmpty()) CupertinoGreen else CupertinoBlue
            )
          }
          Text(
            text = "${(readinessRatio * 100).toInt()}%",
            style = MaterialTheme.typography.titleMedium,
            fontFamily = JetBrainsMonoFamily,
            fontWeight = FontWeight.ExtraBold,
            color = if (addressedCount == merged.size && merged.isNotEmpty()) CupertinoGreen else CupertinoBlue
          )
        }

        NeuProgressBar(
          progress = readinessRatio,
          height = 10.dp,
          fillColor = if (addressedCount == merged.size && merged.isNotEmpty()) CupertinoGreen else CupertinoBlue
        )

        Row(
          modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
          horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
          val filters = listOf("ALL" to "All (${merged.size})") +
            FindingResolutionStatus.entries.map { st ->
              val c = merged.count { (_, item) -> item.resolutionStatus == st }
              st.name to "${st.label} ($c)"
            }
          filters.forEach { (key, label) ->
            val selected = selectedFilterName == key
            val shape = SquircleShape(cornerRadius = 9.dp, smoothing = 0.86f)
            Box(
              contentAlignment = Alignment.Center,
              modifier = Modifier
                .minimumInteractiveComponentSize()
                .clip(shape)
                .background(if (selected) CupertinoBlue else CupertinoBlue.copy(alpha = 0.10f))
                .border(0.7.dp, CupertinoBlue.copy(alpha = if (selected) 1f else 0.30f), shape)
                .clickable { selectedFilterName = key }
                .padding(horizontal = 10.dp, vertical = 8.dp)
                .testTag("rebuttal_filter_$key")
            ) {
              Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                fontFamily = JetBrainsMonoFamily,
                fontWeight = FontWeight.Bold,
                color = if (selected) Color.White else CupertinoBlue
              )
            }
          }
        }

        FlowRow(
          horizontalArrangement = Arrangement.spacedBy(8.dp),
          verticalArrangement = Arrangement.spacedBy(8.dp),
          modifier = Modifier.fillMaxWidth()
        ) {
          IosSecondarySquircleButton(
            text = stringResource(R.string.btn_copy_rebuttal),
            icon = Icons.Default.ContentCopy,
            onClick = {
              val plain = RebuttalExporter.toClipboardPlainText(review, rebuttals)
              val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
              cm?.setPrimaryClip(ClipData.newPlainText("Response to Reviewers", plain))
              Toast.makeText(context, "Rebuttal checklist copied", Toast.LENGTH_SHORT).show()
            },
            tintColor = CupertinoBlue,
            modifier = Modifier.testTag("export_rebuttal_copy_button")
          )
          IosSecondarySquircleButton(
            text = stringResource(R.string.btn_export_rebuttal_md),
            icon = Icons.Default.Download,
            onClick = {
              val slug = review.title.lowercase(Locale.US)
                .replace(Regex("""[^a-z0-9]+"""), "_")
                .trim('_')
                .take(28)
                .ifBlank { "manuscript" }
              createMdLauncher.launch("rebuttal_${slug}.md")
            },
            tintColor = CupertinoIndigo,
            modifier = Modifier.testTag("export_rebuttal_md_button")
          )
          IosSecondarySquircleButton(
            text = if (isExportingPdf) "Exporting PDF..." else stringResource(R.string.btn_export_rebuttal_pdf),
            icon = Icons.Default.PictureAsPdf,
            enabled = !isExportingPdf,
            onClick = {
              isExportingPdf = true
              scope.launch {
                val res = RebuttalExporter.shareRebuttalPdf(context, review, rebuttals)
                isExportingPdf = false
                res.onFailure { err ->
                  Toast.makeText(context, "PDF export failed: ${err.localizedMessage}", Toast.LENGTH_SHORT).show()
                }
              }
            },
            tintColor = CupertinoRed,
            modifier = Modifier.testTag("export_rebuttal_pdf_button")
          )
        }
      }
    }

    val visiblePairs = remember(merged, selectedFilterName) {
      if (selectedFilterName == "ALL") merged
      else merged.filter { (_, item) -> item.resolutionStatus.name == selectedFilterName }
    }

    if (visiblePairs.isEmpty()) {
      IosGroupedCard {
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(10.dp),
          modifier = Modifier.fillMaxWidth()
        ) {
          Icon(
            imageVector = Icons.Default.CheckCircle,
            contentDescription = null,
            tint = CupertinoBlue,
            modifier = Modifier.size(20.dp)
          )
          Text(
            text = if (merged.isEmpty()) {
              "No structured flaw findings were recorded for this dossier run. Upload a full manuscript with empirical or statistical checks enabled to generate finding-linked rebuttal items."
            } else {
              "No findings match the selected checklist filter."
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f)
          )
        }
      }
    } else {
      visiblePairs.forEach { (finding, item) ->
        FindingRebuttalItemCard(
          finding = finding,
          item = item,
          isAiDrafting = finding.id in aiDraftingFindingIds,
          onSave = onUpdateRebuttal,
          onAiDraft = { onAiDraftRebuttal(finding) }
        )
      }
    }
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FindingRebuttalItemCard(
  finding: ReviewFinding,
  item: FindingRebuttalItem,
  isAiDrafting: Boolean,
  onSave: (FindingRebuttalItem) -> Unit,
  onAiDraft: () -> Unit
) {
  val context = LocalContext.current
  var locationDraft by remember(finding.id, item.manuscriptChangeLocation) {
    mutableStateOf(item.manuscriptChangeLocation)
  }
  var responseDraft by remember(finding.id, item.authorResponseText, item.aiDraftedRebuttalText) {
    mutableStateOf(item.authorResponseText.ifBlank { item.aiDraftedRebuttalText })
  }
  val hasUnsavedChanges = locationDraft != item.manuscriptChangeLocation ||
    responseDraft != item.authorResponseText.ifBlank { item.aiDraftedRebuttalText }

  val severityTint = when (finding.severity.uppercase(Locale.US)) {
    "CRITICAL" -> CupertinoRed
    "MAJOR" -> CupertinoAmber
    "MINOR" -> CupertinoIndigo
    else -> CupertinoBlue
  }

  IosGroupedCard(
    header = "${finding.id} • ${finding.severity}"
  ) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
      Text(
        text = finding.title,
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.Bold,
        color = MaterialTheme.colorScheme.onSurface
      )
      Text(
        text = DossierFormattingEngine.humanizeInternalEnums(finding.allegation),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
      )
      finding.supportingEvidence.firstOrNull()?.let { anchor ->
        if (anchor.pageNumber > 0 || anchor.exactQuote.isNotBlank()) {
          Text(
            text = "Anchor: Page ${anchor.pageNumber.coerceAtLeast(1)} • \"${anchor.exactQuote.take(120)}\"",
            style = MaterialTheme.typography.labelSmall,
            fontFamily = JetBrainsMonoFamily,
            color = severityTint
          )
        }
      }

      FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
      ) {
        FindingResolutionStatus.entries.forEach { st ->
          val active = item.resolutionStatus == st
          val stColor = when (st) {
            FindingResolutionStatus.OPEN -> CupertinoRed
            FindingResolutionStatus.IN_PROGRESS -> CupertinoAmber
            FindingResolutionStatus.REBUTTAL_DRAFTED -> CupertinoBlue
            FindingResolutionStatus.ADDRESSED_IN_REVISION -> CupertinoGreen
          }
          val shape = SquircleShape(cornerRadius = 8.dp, smoothing = 0.86f)
          Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
              .minimumInteractiveComponentSize()
              .clip(shape)
              .background(if (active) stColor else stColor.copy(alpha = 0.10f))
              .border(0.7.dp, stColor.copy(alpha = if (active) 1f else 0.35f), shape)
              .clickable {
                onSave(
                  item.copy(
                    resolutionStatus = st,
                    manuscriptChangeLocation = locationDraft,
                    authorResponseText = responseDraft
                  )
                )
              }
              .padding(horizontal = 9.dp, vertical = 6.dp)
              .testTag("rebuttal_status_${finding.id}_${st.name}")
          ) {
            Text(
              text = st.label,
              style = MaterialTheme.typography.labelSmall,
              fontFamily = JetBrainsMonoFamily,
              fontWeight = FontWeight.Bold,
              color = if (active) Color.White else stColor
            )
          }
        }
      }

      OutlinedTextField(
        value = locationDraft,
        onValueChange = { locationDraft = it },
        label = { Text("Manuscript Revision Location (Section / Page / Table)") },
        placeholder = { Text("e.g., Section 3.2, Page 6, Eq. (4) & Table 2") },
        singleLine = true,
        modifier = Modifier
          .fillMaxWidth()
          .testTag("rebuttal_location_${finding.id}")
      )

      OutlinedTextField(
        value = responseDraft,
        onValueChange = { responseDraft = it },
        label = { Text("Author Response / Rebuttal Statement") },
        placeholder = { Text("Write point-by-point response or tap AI Draft...") },
        minLines = 3,
        maxLines = 8,
        modifier = Modifier
          .fillMaxWidth()
          .testTag("rebuttal_response_${finding.id}")
      )

      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
      ) {
        IosSecondarySquircleButton(
          text = if (isAiDrafting) "Drafting..." else stringResource(R.string.btn_ai_draft_rebuttal),
          icon = if (isAiDrafting) null else Icons.Default.AutoAwesome,
          enabled = !isAiDrafting,
          onClick = onAiDraft,
          tintColor = CupertinoIndigo,
          modifier = Modifier
            .weight(1f)
            .testTag("ai_draft_rebuttal_${finding.id}")
        )
        if (isAiDrafting) {
          CircularProgressIndicator(
            modifier = Modifier.size(20.dp),
            strokeWidth = 2.dp,
            color = CupertinoIndigo
          )
        }
        IosSquircleButton(
          text = if (hasUnsavedChanges) "Save" else "Saved",
          icon = if (hasUnsavedChanges) Icons.Default.Save else Icons.Default.CheckCircle,
          onClick = {
            onSave(
              item.copy(
                manuscriptChangeLocation = locationDraft.trim(),
                authorResponseText = responseDraft.trim()
              )
            )
            Toast.makeText(context, "Saved rebuttal for ${finding.id}", Toast.LENGTH_SHORT).show()
          },
          containerColor = if (hasUnsavedChanges) CupertinoBlue else CupertinoGreen,
          modifier = Modifier
            .weight(1f)
            .testTag("save_rebuttal_${finding.id}")
        )
      }
    }
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RevisionDiffComparisonModal(
  report: RevisionDiffReport,
  onDismiss: () -> Unit
) {
  BackHandler { onDismiss() }
  val palette = LocalNeumorphicPalette.current
  var filterBucket by rememberSaveable(report.v1ReviewId, report.v2ReviewId) { mutableStateOf("ALL") }

  val allItems = remember(report) {
    report.resolvedItems + report.severityChangedItems + report.persistingItems + report.newlyFlaggedItems
  }
  val visibleItems = remember(allItems, filterBucket) {
    if (filterBucket == "ALL") allItems
    else allItems.filter { it.matchStatus.name == filterBucket }
  }

  Dialog(
    onDismissRequest = onDismiss,
    properties = DialogProperties(usePlatformDefaultWidth = false)
  ) {
    Surface(
      modifier = Modifier
        .fillMaxSize()
        .statusBarsPadding()
        .navigationBarsPadding()
        .testTag("revision_diff_modal"),
      color = palette.canvas
    ) {
      Column(modifier = Modifier.fillMaxSize()) {
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically
        ) {
          Row(
            modifier = Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
          ) {
            Icon(
              imageVector = Icons.Default.CompareArrows,
              contentDescription = null,
              tint = CupertinoBlue,
              modifier = Modifier.size(22.dp)
            )
            Column {
              Text(
                text = stringResource(R.string.revision_diff_title),
                style = MaterialTheme.typography.titleMedium,
                fontFamily = PlayfairDisplayFamily,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
              )
              Text(
                text = "${report.v1Title.take(28)} → ${report.v2Title.take(28)}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
              )
            }
          }
          IconButton(
            onClick = onDismiss,
            modifier = Modifier
              .minimumInteractiveComponentSize()
              .testTag("close_revision_diff_button")
          ) {
            Icon(
              imageVector = Icons.Default.Close,
              contentDescription = "Close revision diff"
            )
          }
        }

        LazyColumn(
          modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 14.dp),
          verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
          item {
            IosGroupedCard(
              header = "Revision Delta Summary",
              footer = report.coverageUpgradeNote
            ) {
              Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                  modifier = Modifier.fillMaxWidth(),
                  horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                  val deltaPrefix = if (report.credibilityDelta > 0) "+" else ""
                  val deltaColor = when {
                    report.credibilityDelta > 0 -> CupertinoGreen
                    report.credibilityDelta < 0 -> CupertinoRed
                    else -> CupertinoBlue
                  }
                  DiffSummaryMetricTile(
                    value = "$deltaPrefix${report.credibilityDelta} pts",
                    label = "Score Delta",
                    tint = deltaColor,
                    modifier = Modifier.weight(1f)
                  )
                  DiffSummaryMetricTile(
                    value = "${report.resolutionRatePercent}%",
                    label = "v1 Resolved",
                    tint = CupertinoGreen,
                    modifier = Modifier.weight(1f)
                  )
                  DiffSummaryMetricTile(
                    value = "${report.newlyFlaggedItems.size}",
                    label = "New in v2",
                    tint = CupertinoAmber,
                    modifier = Modifier.weight(1f)
                  )
                }

                if (report.axisDeltas.isNotEmpty()) {
                  FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                  ) {
                    report.axisDeltas.forEach { (axis, delta) ->
                      val sign = if (delta > 0) "+" else ""
                      val tint = when {
                        delta > 0 -> CupertinoGreen
                        delta < 0 -> CupertinoRed
                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                      }
                      EditorialMetricPill(
                        label = axis.uppercase(Locale.US),
                        value = "$sign$delta",
                        accentColor = tint
                      )
                    }
                  }
                }

                Row(
                  modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                  horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                  val buckets = listOf(
                    "ALL" to "All (${allItems.size})",
                    RevisionMatchStatus.RESOLVED.name to "Resolved (${report.resolvedItems.size})",
                    RevisionMatchStatus.SEVERITY_CHANGED.name to "Severity (${report.severityChangedItems.size})",
                    RevisionMatchStatus.PERSISTING.name to "Persisting (${report.persistingItems.size})",
                    RevisionMatchStatus.NEWLY_FLAGGED.name to "New v2 (${report.newlyFlaggedItems.size})"
                  )
                  buckets.forEach { (key, label) ->
                    val selected = filterBucket == key
                    val shape = SquircleShape(cornerRadius = 8.dp, smoothing = 0.86f)
                    Box(
                      contentAlignment = Alignment.Center,
                      modifier = Modifier
                        .heightIn(min = 48.dp)
                        .clip(shape)
                        .background(if (selected) CupertinoBlue else CupertinoBlue.copy(alpha = 0.10f))
                        .clickable { filterBucket = key }
                        .padding(horizontal = 10.dp, vertical = 6.dp)
                        .testTag("diff_filter_$key")
                    ) {
                      Text(
                        text = label,
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = JetBrainsMonoFamily,
                        fontWeight = FontWeight.Bold,
                        color = if (selected) Color.White else CupertinoBlue
                      )
                    }
                  }
                }
              }
            }
          }

          items(visibleItems) { diffItem ->
            RevisionDiffItemCard(item = diffItem)
          }
          item { Spacer(modifier = Modifier.height(16.dp)) }
        }
      }
    }
  }
}

@Composable
private fun DiffSummaryMetricTile(
  value: String,
  label: String,
  tint: Color,
  modifier: Modifier = Modifier
) {
  val palette = LocalNeumorphicPalette.current
  Column(
    modifier = modifier
      .neuRecessed(cornerRadius = 12.dp, depth = 2.5.dp, cavityColor = palette.surfaceRecessed)
      .padding(vertical = 8.dp, horizontal = 6.dp),
    horizontalAlignment = Alignment.CenterHorizontally
  ) {
    Text(
      text = value,
      style = MaterialTheme.typography.titleSmall,
      fontFamily = JetBrainsMonoFamily,
      fontWeight = FontWeight.ExtraBold,
      color = tint
    )
    Text(
      text = label,
      style = MaterialTheme.typography.labelSmall,
      fontSize = 10.sp,
      color = MaterialTheme.colorScheme.onSurfaceVariant
    )
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RevisionDiffItemCard(item: RevisionDiffItem) {
  val badgeTint = when (item.matchStatus) {
    RevisionMatchStatus.RESOLVED -> CupertinoGreen
    RevisionMatchStatus.PERSISTING -> CupertinoAmber
    RevisionMatchStatus.SEVERITY_CHANGED -> CupertinoIndigo
    RevisionMatchStatus.NEWLY_FLAGGED -> CupertinoRed
  }
  val primary = item.v2Finding ?: item.v1Finding
  IosGroupedCard {
    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
      FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.spacedBy(4.dp)
      ) {
        Text(
          text = item.matchStatus.label.uppercase(Locale.US),
          style = MaterialTheme.typography.labelSmall,
          fontFamily = JetBrainsMonoFamily,
          fontWeight = FontWeight.ExtraBold,
          color = badgeTint
        )
        Text(
          text = "${primary?.id.orEmpty()} • ${item.matchBasis}",
          style = MaterialTheme.typography.labelSmall,
          fontFamily = JetBrainsMonoFamily,
          color = MaterialTheme.colorScheme.onSurfaceVariant
        )
      }
      if (primary != null) {
        Text(
          text = primary.title,
          style = MaterialTheme.typography.titleSmall,
          fontWeight = FontWeight.Bold
        )
        Text(
          text = DossierFormattingEngine.humanizeInternalEnums(primary.allegation),
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant
        )
      }
      if (item.v1Finding != null && item.v2Finding != null) {
        Text(
          text = "Severity: ${item.v1Finding.severity} → ${item.v2Finding.severity}",
          style = MaterialTheme.typography.labelSmall,
          fontFamily = JetBrainsMonoFamily,
          color = badgeTint
        )
      }
    }
  }
}
