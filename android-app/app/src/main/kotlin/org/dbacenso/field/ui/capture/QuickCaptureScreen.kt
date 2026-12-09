package org.dbacenso.field.ui.capture

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.HelpOutline
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Female
import androidx.compose.material.icons.filled.Healing
import androidx.compose.material.icons.filled.Male
import androidx.compose.material.icons.filled.Pets
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Tag
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.dbacenso.field.domain.engine.SurveyFormState
import org.dbacenso.field.domain.engine.SurveyStateMachine
import org.dbacenso.field.domain.model.AnswerValue
import org.dbacenso.field.domain.model.Observation
import org.dbacenso.field.domain.model.QuestionOption
import org.dbacenso.field.domain.model.QuestionType
import org.dbacenso.field.domain.model.SurveyQuestion
import org.dbacenso.field.domain.model.SurveyTemplate

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QuickCaptureModalBottomSheet(
    template: SurveyTemplate,
    initialObservation: Observation?,
    manualPinDistanceMeters: Int?,
    onDismiss: () -> Unit,
    onConfirmSave: (answers: Map<String, AnswerValue>, animalCount: Int, notes: String) -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val stateMachine = remember { SurveyStateMachine() }
    var formState by remember(template.id, initialObservation?.obsId) {
        mutableStateOf(
            stateMachine.initialize(
                template = template,
                initialAnswers = initialObservation?.answers ?: emptyMap(),
            ),
        )
    }
    var animalCount by remember(initialObservation?.obsId) {
        mutableIntStateOf(initialObservation?.animalCount ?: 1)
    }
    var notes by remember(initialObservation?.obsId) {
        mutableStateOf(initialObservation?.notes.orEmpty())
    }
    var validationError by remember { mutableStateOf<String?>(null) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 420.dp, max = 680.dp)
                .padding(horizontal = 16.dp)
                .padding(bottom = 18.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (initialObservation != null) "Editar Avistamiento" else "Captura Rápida",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.ExtraBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (manualPinDistanceMeters != null) {
                        Text(
                            text = "Pin manual · a $manualPinDistanceMeters m de tu posición",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.secondary,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Default.Close, contentDescription = "Cerrar captura")
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            QuickCaptureBody(
                form = formState,
                animalCount = animalCount,
                notes = notes,
                isSaving = false,
                errorMessage = validationError,
                onSelectSingle = { value ->
                    validationError = null
                    formState = stateMachine.selectSingleChoice(formState, value)
                },
                onToggleMulti = { value ->
                    validationError = null
                    formState = stateMachine.toggleMultiChoice(formState, value)
                },
                onCounterChange = { value ->
                    formState = stateMachine.setCounterValue(formState, value)
                },
                onTextChange = { value ->
                    formState = stateMachine.setTextValue(formState, value)
                },
                onAdvance = {
                    formState = stateMachine.advanceNext(formState)
                },
                onJumpToQuestion = { qId ->
                    formState = stateMachine.jumpToQuestion(formState, qId)
                },
                onCountDelta = { delta ->
                    animalCount = (animalCount + delta).coerceIn(1, 500)
                },
                onNotesChanged = { notes = it },
                onSave = {
                    if (!formState.canSave()) {
                        validationError = "Faltan respuestas obligatorias."
                    } else {
                        onConfirmSave(formState.answers, animalCount, notes)
                    }
                },
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QuickCaptureScreen(
    viewModel: QuickCaptureViewModel,
    onBack: () -> Unit,
    onSaved: () -> Unit,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    LaunchedEffect(state.savedDone) {
        if (state.savedDone) {
            onSaved()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("Captura Rápida", fontWeight = FontWeight.Bold)
                        state.manualPinDistanceMeters?.let { distMeters ->
                            Text(
                                text = "Pin manual · a $distMeters m",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.secondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Cancelar")
                    }
                },
            )
        },
    ) { padding ->
        when {
            state.isLoading -> {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(padding),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    CircularProgressIndicator()
                }
            }
            state.formState == null -> {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(padding)
                        .padding(24.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(state.errorMessage ?: "Sin plantilla", color = MaterialTheme.colorScheme.error)
                }
            }
            else -> {
                QuickCaptureBody(
                    form = state.formState!!,
                    animalCount = state.animalCount,
                    notes = state.notes,
                    isSaving = state.isSaving,
                    errorMessage = state.errorMessage,
                    onSelectSingle = viewModel::selectSingleChoice,
                    onToggleMulti = viewModel::toggleMultiChoice,
                    onCounterChange = viewModel::setCounterValue,
                    onTextChange = viewModel::setTextValue,
                    onAdvance = viewModel::advanceNext,
                    onJumpToQuestion = viewModel::jumpToQuestion,
                    onCountDelta = viewModel::onAnimalCountChanged,
                    onNotesChanged = viewModel::onNotesChanged,
                    onSave = viewModel::saveObservation,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(padding)
                        .padding(16.dp),
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun QuickCaptureBody(
    form: SurveyFormState,
    animalCount: Int,
    notes: String,
    isSaving: Boolean,
    errorMessage: String?,
    onSelectSingle: (String) -> Unit,
    onToggleMulti: (String) -> Unit,
    onCounterChange: (Int) -> Unit,
    onTextChange: (String) -> Unit,
    onAdvance: () -> Unit,
    onJumpToQuestion: (String) -> Unit,
    onCountDelta: (Int) -> Unit,
    onNotesChanged: (String) -> Unit,
    onSave: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val haptic = LocalHapticFeedback.current
    val progress = form.progress()

    Column(modifier = modifier) {
        SegmentedSurveyProgress(
            currentStep = progress.currentStep,
            totalSteps = progress.totalSteps,
            isSummary = progress.isSummary,
        )
        Spacer(modifier = Modifier.height(10.dp))

        val answered = form.answeredPreviousQuestions()
        if (answered.isNotEmpty()) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                answered.forEach { q ->
                    val summary = formatAnswerSummary(q, form.answers[q.id])
                    FilterChip(
                        selected = true,
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onJumpToQuestion(q.id)
                        },
                        label = {
                            Text(
                                text = "${q.title}: $summary",
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                    )
                }
            }
            Spacer(modifier = Modifier.height(10.dp))
        }

        val currentQ = form.currentQuestion
        if (!form.isCompleted && currentQ != null) {
            ActiveQuestionView(
                form = form,
                question = currentQ,
                onSelectSingle = { value ->
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    onSelectSingle(value)
                },
                onToggleMulti = { value ->
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onToggleMulti(value)
                },
                onCounterChange = onCounterChange,
                onTextChange = onTextChange,
                onAdvance = onAdvance,
                modifier = Modifier.weight(1f),
            )
        } else {
            SummarySaveView(
                animalCount = animalCount,
                notes = notes,
                isSaving = isSaving,
                errorMessage = errorMessage,
                onCountDelta = onCountDelta,
                onNotesChanged = onNotesChanged,
                onSave = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    onSave()
                },
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun SegmentedSurveyProgress(
    currentStep: Int,
    totalSteps: Int,
    isSummary: Boolean,
) {
    val totalSegments = (totalSteps + 1).coerceAtLeast(2)
    val completedSegments = if (isSummary) totalSegments else currentStep.coerceIn(1, totalSegments)

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = if (isSummary) {
                    "Paso final · Confirmar (${totalSteps}/${totalSteps})"
                } else {
                    "Pregunta $currentStep de $totalSteps"
                },
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = "${((completedSegments.toFloat() / totalSegments) * 100).toInt()}%",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            for (segment in 1..totalSegments) {
                val active = segment <= completedSegments
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(8.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(
                            if (active) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.surfaceVariant,
                        ),
                )
            }
        }
    }
}

@Composable
private fun ActiveQuestionView(
    form: SurveyFormState,
    question: SurveyQuestion,
    onSelectSingle: (String) -> Unit,
    onToggleMulti: (String) -> Unit,
    onCounterChange: (Int) -> Unit,
    onTextChange: (String) -> Unit,
    onAdvance: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val visibleOptions = form.visibleOptionsFor(question)
    val currentAnswer = form.answers[question.id]

    Column(modifier = modifier.fillMaxWidth()) {
        Text(
            text = question.title,
            style = MaterialTheme.typography.headlineSmall,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Spacer(modifier = Modifier.height(12.dp))

        when (question.type) {
            QuestionType.SINGLE_CHOICE -> {
                val selected = (currentAnswer as? AnswerValue.TextVal)?.value
                OptionGrid(
                    options = visibleOptions,
                    isSelected = { it.value == selected },
                    onTap = { onSelectSingle(it.value) },
                    modifier = Modifier.weight(1f),
                )
                if (!question.autoAdvance || !form.isQuestionRequired(question)) {
                    Spacer(modifier = Modifier.height(10.dp))
                    Button(
                        onClick = onAdvance,
                        enabled = form.isCurrentQuestionValid(),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(54.dp),
                    ) {
                        Text("Siguiente", style = MaterialTheme.typography.titleMedium)
                    }
                }
            }
            QuestionType.MULTI_CHOICE -> {
                val selectedSet = ((currentAnswer as? AnswerValue.MultiVal)?.values ?: emptyList()).toSet()
                OptionGrid(
                    options = visibleOptions,
                    isSelected = { it.value in selectedSet },
                    onTap = { onToggleMulti(it.value) },
                    modifier = Modifier.weight(1f),
                )
                Spacer(modifier = Modifier.height(10.dp))
                Button(
                    onClick = onAdvance,
                    enabled = form.isCurrentQuestionValid(),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(54.dp),
                ) {
                    Text("Siguiente", style = MaterialTheme.typography.titleMedium)
                }
            }
            QuestionType.COUNTER -> {
                val countVal = (currentAnswer as? AnswerValue.IntVal)?.value ?: (question.minValue ?: 1)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedButton(onClick = { onCounterChange(countVal - 1) }) {
                        Icon(Icons.Default.Remove, contentDescription = "Restar")
                    }
                    Text(
                        text = countVal.toString(),
                        style = MaterialTheme.typography.displaySmall,
                        modifier = Modifier.padding(horizontal = 24.dp),
                    )
                    OutlinedButton(onClick = { onCounterChange(countVal + 1) }) {
                        Icon(Icons.Default.Add, contentDescription = "Sumar")
                    }
                }
                Spacer(modifier = Modifier.weight(1f))
                Button(
                    onClick = {
                        if (currentAnswer == null) onCounterChange(countVal)
                        onAdvance()
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(54.dp),
                ) {
                    Text("Siguiente", style = MaterialTheme.typography.titleMedium)
                }
            }
            QuestionType.TEXT -> {
                val textVal = (currentAnswer as? AnswerValue.TextVal)?.value.orEmpty()
                OutlinedTextField(
                    value = textVal,
                    onValueChange = onTextChange,
                    label = { Text(question.title) },
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(modifier = Modifier.weight(1f))
                Button(
                    onClick = onAdvance,
                    enabled = form.isCurrentQuestionValid(),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(54.dp),
                ) {
                    Text("Siguiente", style = MaterialTheme.typography.titleMedium)
                }
            }
        }
    }
}

@Composable
private fun OptionGrid(
    options: List<QuestionOption>,
    isSelected: (QuestionOption) -> Boolean,
    onTap: (QuestionOption) -> Unit,
    modifier: Modifier = Modifier,
) {
    LazyVerticalGrid(
        columns = GridCells.Fixed(2),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = modifier.fillMaxWidth(),
    ) {
        items(options, key = { it.value }) { option ->
            val selected = isSelected(option)
            Card(
                onClick = { onTap(option) },
                border = BorderStroke(
                    width = 2.dp,
                    color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline.copy(alpha = 0.55f),
                ),
                colors = CardDefaults.cardColors(
                    containerColor = if (selected) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceVariant
                    },
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 76.dp),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 10.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Icon(
                        imageVector = iconForKey(option.iconKey),
                        contentDescription = option.label,
                        tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.size(36.dp),
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = option.label,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun SummarySaveView(
    animalCount: Int,
    notes: String,
    isSaving: Boolean,
    errorMessage: String?,
    onCountDelta: (Int) -> Unit,
    onNotesChanged: (String) -> Unit,
    onSave: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = "Confirmar avistamiento",
            style = MaterialTheme.typography.headlineSmall,
        )

        Card(
            border = BorderStroke(1.5.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.45f)),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(14.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Cantidad de individuos", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { onCountDelta(-1) }) {
                        Icon(Icons.Default.Remove, contentDescription = "Menos")
                    }
                    Text(
                        text = animalCount.toString(),
                        style = MaterialTheme.typography.headlineSmall,
                    )
                    IconButton(onClick = { onCountDelta(1) }) {
                        Icon(Icons.Default.Add, contentDescription = "Más")
                    }
                }
            }
        }

        OutlinedTextField(
            value = notes,
            onValueChange = onNotesChanged,
            label = { Text("Notas adicionales (opcional)") },
            minLines = 2,
            modifier = Modifier.fillMaxWidth(),
        )

        if (errorMessage != null) {
            Text(text = errorMessage, color = MaterialTheme.colorScheme.error, fontWeight = FontWeight.Bold)
        }

        Spacer(modifier = Modifier.weight(1f))

        Button(
            onClick = onSave,
            enabled = !isSaving,
            modifier = Modifier
                .fillMaxWidth()
                .height(60.dp),
        ) {
            Icon(Icons.Default.Save, contentDescription = null)
            Spacer(modifier = Modifier.width(8.dp))
            Text("Guardar Avistamiento", style = MaterialTheme.typography.titleMedium)
        }
    }
}

private fun formatAnswerSummary(question: SurveyQuestion, answer: AnswerValue?): String = when (answer) {
    null -> "-"
    is AnswerValue.TextVal -> question.options.firstOrNull { it.value == answer.value }?.label ?: answer.value
    is AnswerValue.IntVal -> answer.value.toString()
    is AnswerValue.BoolVal -> if (answer.value) "Sí" else "No"
    is AnswerValue.MultiVal -> answer.values.joinToString(", ") { v ->
        question.options.firstOrNull { it.value == v }?.label ?: v
    }
}

private fun iconForKey(iconKey: String): ImageVector = when {
    "male" in iconKey && "fe" !in iconKey -> Icons.Default.Male
    "female" in iconKey || "lact" in iconKey -> Icons.Default.Female
    "lesion" in iconKey || "skin" in iconKey || "sick" in iconKey -> Icons.Default.Healing
    "collar" in iconKey || "ear" in iconKey || "tnr" in iconKey -> Icons.Default.Tag
    "unknown" in iconKey -> Icons.AutoMirrored.Filled.HelpOutline
    "check" in iconKey -> Icons.Default.Check
    else -> Icons.Default.Pets
}
