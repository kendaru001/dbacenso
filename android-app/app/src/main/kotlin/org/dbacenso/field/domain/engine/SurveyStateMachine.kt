package org.dbacenso.field.domain.engine

import org.dbacenso.field.domain.model.AnswerValue
import org.dbacenso.field.domain.model.QuestionOption
import org.dbacenso.field.domain.model.QuestionType
import org.dbacenso.field.domain.model.SurveyQuestion
import org.dbacenso.field.domain.model.SurveyTemplate

data class SurveyProgress(
    val currentStep: Int,
    val totalSteps: Int,
    val fraction: Float,
    val isSummary: Boolean,
)

data class SurveyFormState(
    val template: SurveyTemplate,
    val orderedQuestions: List<SurveyQuestion>,
    val answers: Map<String, AnswerValue>,
    val currentQuestionIndex: Int,
    val isCompleted: Boolean,
) {
    val currentQuestion: SurveyQuestion?
        get() = if (!isCompleted && currentQuestionIndex in orderedQuestions.indices) {
            orderedQuestions[currentQuestionIndex]
        } else {
            null
        }

    fun visibleQuestions(): List<SurveyQuestion> =
        orderedQuestions.filter { RuleEvaluator.evaluateBoolean(it.visibleIf, answers) }

    fun progress(): SurveyProgress {
        val visible = visibleQuestions()
        val total = visible.size.coerceAtLeast(1)
        if (isCompleted) {
            return SurveyProgress(
                currentStep = total,
                totalSteps = total,
                fraction = 1f,
                isSummary = true,
            )
        }
        val cur = currentQuestion
        val visibleIdx = if (cur != null) visible.indexOfFirst { it.id == cur.id } else -1
        val step = if (visibleIdx >= 0) visibleIdx + 1 else 1
        val fraction = (step.toFloat() / (total + 1).toFloat()).coerceIn(0f, 1f)
        return SurveyProgress(
            currentStep = step,
            totalSteps = total,
            fraction = fraction,
            isSummary = false,
        )
    }

    fun visibleOptionsFor(question: SurveyQuestion): List<QuestionOption> =
        question.options.filter { RuleEvaluator.evaluateBoolean(it.visibleIf, answers) }

    fun answeredPreviousQuestions(): List<SurveyQuestion> {
        val currentOrder = currentQuestion?.order ?: Int.MAX_VALUE
        return visibleQuestions().filter { q ->
            q.order < currentOrder && answers.containsKey(q.id)
        }
    }

    fun isQuestionRequired(question: SurveyQuestion): Boolean =
        RuleEvaluator.evaluateBoolean(question.requiredIf, answers)

    fun isCurrentQuestionValid(): Boolean {
        val q = currentQuestion ?: return true
        return isAnsweredOrOptional(q, answers)
    }

    fun canSave(): Boolean {
        return visibleQuestions().all { q -> isAnsweredOrOptional(q, answers) }
    }

    private fun isAnsweredOrOptional(q: SurveyQuestion, map: Map<String, AnswerValue>): Boolean {
        val required = RuleEvaluator.evaluateBoolean(q.requiredIf, map)
        if (!required) return true
        return when (val ans = map[q.id]) {
            null -> false
            is AnswerValue.TextVal -> ans.value.isNotBlank()
            is AnswerValue.MultiVal -> ans.values.isNotEmpty()
            is AnswerValue.IntVal -> {
                val minOk = q.minValue == null || ans.value >= q.minValue
                val maxOk = q.maxValue == null || ans.value <= q.maxValue
                minOk && maxOk
            }
            is AnswerValue.BoolVal -> true
        }
    }
}

class SurveyStateMachine {

    fun initialize(
        template: SurveyTemplate,
        initialAnswers: Map<String, AnswerValue> = emptyMap(),
    ): SurveyFormState {
        val ordered = template.questions.sortedBy { it.order }
        val sanitized = sanitizeCascadingAnswers(ordered, initialAnswers)
        val firstIdx = findNextVisibleIndex(ordered, sanitized, startIndex = 0)
        return SurveyFormState(
            template = template,
            orderedQuestions = ordered,
            answers = sanitized,
            currentQuestionIndex = firstIdx ?: ordered.size,
            isCompleted = firstIdx == null,
        )
    }

    fun selectSingleChoice(state: SurveyFormState, optionValue: String): SurveyFormState {
        val q = state.currentQuestion ?: return state
        require(q.type == QuestionType.SINGLE_CHOICE) {
            "selectSingleChoice called on non-single_choice question ${q.id}"
        }
        val cleaned = updateAndCascade(state.orderedQuestions, state.answers, q.id, AnswerValue.TextVal(optionValue))
        return if (q.autoAdvance) {
            advanceFrom(state.copy(answers = cleaned), state.currentQuestionIndex)
        } else {
            state.copy(answers = cleaned)
        }
    }

    fun toggleMultiChoice(state: SurveyFormState, optionValue: String): SurveyFormState {
        val q = state.currentQuestion ?: return state
        require(q.type == QuestionType.MULTI_CHOICE) {
            "toggleMultiChoice called on non-multi_choice question ${q.id}"
        }
        val currentList = (state.answers[q.id] as? AnswerValue.MultiVal)?.values ?: emptyList()
        val updatedList = if (optionValue in currentList) {
            currentList - optionValue
        } else {
            currentList + optionValue
        }
        val updatedAnswers = if (updatedList.isEmpty()) {
            state.answers - q.id
        } else {
            state.answers + (q.id to AnswerValue.MultiVal(updatedList))
        }
        val cleaned = sanitizeCascadingAnswers(state.orderedQuestions, updatedAnswers)
        return state.copy(answers = cleaned)
    }

    fun setCounterValue(state: SurveyFormState, value: Int): SurveyFormState {
        val q = state.currentQuestion ?: return state
        require(q.type == QuestionType.COUNTER) {
            "setCounterValue called on non-counter question ${q.id}"
        }
        val clamped = value.coerceIn(q.minValue ?: 0, q.maxValue ?: 500)
        val cleaned = updateAndCascade(state.orderedQuestions, state.answers, q.id, AnswerValue.IntVal(clamped))
        return state.copy(answers = cleaned)
    }

    fun setTextValue(state: SurveyFormState, text: String): SurveyFormState {
        val q = state.currentQuestion ?: return state
        require(q.type == QuestionType.TEXT) {
            "setTextValue called on non-text question ${q.id}"
        }
        val updated = if (text.isBlank()) {
            state.answers - q.id
        } else {
            state.answers + (q.id to AnswerValue.TextVal(text))
        }
        val cleaned = sanitizeCascadingAnswers(state.orderedQuestions, updated)
        return state.copy(answers = cleaned)
    }

    fun advanceNext(state: SurveyFormState): SurveyFormState {
        val q = state.currentQuestion ?: return state
        if (!state.isCurrentQuestionValid()) {
            return state
        }
        return advanceFrom(state, state.currentQuestionIndex)
    }

    fun jumpToQuestion(state: SurveyFormState, questionId: String): SurveyFormState {
        val idx = state.orderedQuestions.indexOfFirst { it.id == questionId }
        if (idx < 0) return state
        if (!RuleEvaluator.evaluateBoolean(state.orderedQuestions[idx].visibleIf, state.answers)) {
            return state
        }
        return state.copy(
            currentQuestionIndex = idx,
            isCompleted = false,
        )
    }

    private fun advanceFrom(state: SurveyFormState, currentIdx: Int): SurveyFormState {
        val nextIdx = findNextVisibleIndex(state.orderedQuestions, state.answers, startIndex = currentIdx + 1)
        return if (nextIdx == null) {
            state.copy(
                currentQuestionIndex = state.orderedQuestions.size,
                isCompleted = true,
            )
        } else {
            state.copy(
                currentQuestionIndex = nextIdx,
                isCompleted = false,
            )
        }
    }

    private fun updateAndCascade(
        orderedQuestions: List<SurveyQuestion>,
        currentAnswers: Map<String, AnswerValue>,
        changedQuestionId: String,
        newValue: AnswerValue,
    ): Map<String, AnswerValue> {
        val changedIdx = orderedQuestions.indexOfFirst { it.id == changedQuestionId }
        val previousValue = currentAnswers[changedQuestionId]
        val baseMap = if (changedIdx >= 0 && previousValue != null && previousValue != newValue) {
            // Limpia respuestas posteriores dependientes al modificar una pregunta previa
            val keptIds = orderedQuestions.take(changedIdx).map { it.id }.toSet()
            currentAnswers.filterKeys { it in keptIds } + (changedQuestionId to newValue)
        } else {
            currentAnswers + (changedQuestionId to newValue)
        }
        return sanitizeCascadingAnswers(orderedQuestions, baseMap)
    }

    private fun sanitizeCascadingAnswers(
        orderedQuestions: List<SurveyQuestion>,
        rawAnswers: Map<String, AnswerValue>,
    ): Map<String, AnswerValue> {
        var working = rawAnswers.toMutableMap()
        var changed = true
        while (changed) {
            changed = false
            for (q in orderedQuestions) {
                val existing = working[q.id] ?: continue
                if (!RuleEvaluator.evaluateBoolean(q.visibleIf, working)) {
                    working.remove(q.id)
                    changed = true
                    continue
                }
                val visibleOptValues = q.options
                    .filter { RuleEvaluator.evaluateBoolean(it.visibleIf, working) }
                    .map { it.value }
                    .toSet()
                when (q.type) {
                    QuestionType.SINGLE_CHOICE -> {
                        val selected = (existing as? AnswerValue.TextVal)?.value
                        if (selected != null && selected !in visibleOptValues) {
                            working.remove(q.id)
                            changed = true
                        }
                    }
                    QuestionType.MULTI_CHOICE -> {
                        val selected = (existing as? AnswerValue.MultiVal)?.values ?: emptyList()
                        val filtered = selected.filter { it in visibleOptValues }
                        if (filtered.size != selected.size) {
                            if (filtered.isEmpty()) {
                                working.remove(q.id)
                            } else {
                                working[q.id] = AnswerValue.MultiVal(filtered)
                            }
                            changed = true
                        }
                    }
                    QuestionType.COUNTER, QuestionType.TEXT -> Unit
                }
            }
        }
        return working.toMap()
    }

    private fun findNextVisibleIndex(
        orderedQuestions: List<SurveyQuestion>,
        answers: Map<String, AnswerValue>,
        startIndex: Int,
    ): Int? {
        for (i in startIndex until orderedQuestions.size) {
            if (RuleEvaluator.evaluateBoolean(orderedQuestions[i].visibleIf, answers)) {
                return i
            }
        }
        return null
    }
}
