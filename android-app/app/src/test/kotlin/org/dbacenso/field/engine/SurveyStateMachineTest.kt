package org.dbacenso.field.domain.engine

import org.dbacenso.field.domain.model.AnswerValue
import org.dbacenso.field.domain.model.QuestionOption
import org.dbacenso.field.domain.model.QuestionType
import org.dbacenso.field.domain.model.SurveyQuestion
import org.dbacenso.field.domain.model.SurveyTemplate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SurveyStateMachineTest {

    private val template = SurveyTemplate(
        id = "tpl-1",
        slug = "dba_urbano_rural",
        version = 1,
        title = "Avistamiento",
        schemaSha256 = "a".repeat(64),
        questions = listOf(
            SurveyQuestion(
                id = "species",
                order = 1,
                title = "Especie",
                type = QuestionType.SINGLE_CHOICE,
                autoAdvance = true,
                visibleIf = null,
                requiredIf = "true",
                options = listOf(
                    QuestionOption("dog", "Perro", "ic_dog"),
                    QuestionOption("cat", "Gato", "ic_cat"),
                ),
            ),
            SurveyQuestion(
                id = "dog_pack_size",
                order = 2,
                title = "Tamaño de jauría",
                type = QuestionType.SINGLE_CHOICE,
                autoAdvance = true,
                visibleIf = "species == 'dog'",
                requiredIf = "species == 'dog'",
                options = listOf(
                    QuestionOption("single", "Solitario", "ic_dog"),
                    QuestionOption("pack", "Jauría", "ic_dog"),
                ),
            ),
            SurveyQuestion(
                id = "indicators",
                order = 3,
                title = "Indicadores",
                type = QuestionType.MULTI_CHOICE,
                autoAdvance = false,
                visibleIf = "species in ['dog', 'cat']",
                requiredIf = "false",
                options = listOf(
                    QuestionOption("collar", "Collar", "ic_collar"),
                    QuestionOption("ear_tip", "Muesca TNR", "ic_ear_tip", visibleIf = "species == 'cat'"),
                ),
            ),
        ),
    )

    private val sm = SurveyStateMachine()

    @Test
    fun oneClickAutoAdvancesAndSkipsInvisibleQuestions() {
        var state = sm.initialize(template)
        assertEquals("species", state.currentQuestion?.id)

        // Tocar 'cat' debe auto-avanzar saltándose dog_pack_size hasta 'indicators'
        state = sm.selectSingleChoice(state, "cat")
        assertEquals("indicators", state.currentQuestion?.id)
        assertEquals(AnswerValue.TextVal("cat"), state.answers["species"])

        // Marcar muesca TNR (solo visible para gato) y avanzar al resumen final
        state = sm.toggleMultiChoice(state, "ear_tip")
        state = sm.advanceNext(state)
        assertTrue(state.isCompleted)
        assertTrue(state.canSave())
    }

    @Test
    fun changingPreviousAnswerCascadesAndClearsDependentAnswers() {
        var state = sm.initialize(template)
        state = sm.selectSingleChoice(state, "cat")
        state = sm.toggleMultiChoice(state, "ear_tip")
        state = sm.advanceNext(state)
        assertTrue(state.isCompleted)

        // Volver a 'species' y cambiar a 'dog': debe limpiar 'ear_tip' y pedir 'dog_pack_size'
        state = sm.jumpToQuestion(state, "species")
        assertEquals("species", state.currentQuestion?.id)

        state = sm.selectSingleChoice(state, "dog")
        assertEquals("dog_pack_size", state.currentQuestion?.id)
        assertNull(state.answers["indicators"])
        assertFalse(state.canSave()) // dog_pack_size es requerido cuando species == 'dog'

        state = sm.selectSingleChoice(state, "single")
        assertEquals("indicators", state.currentQuestion?.id)
        assertTrue(state.canSave())
    }

    @Test
    fun progressTracksVisibleQuestionsAndRecomputesOnBranchChange() {
        var state = sm.initialize(template)
        val initialProgress = state.progress()
        assertEquals(1, initialProgress.currentStep)
        assertFalse(initialProgress.isSummary)
        assertTrue(initialProgress.fraction > 0f)

        // Al elegir 'cat', solo quedan 2 preguntas visibles: species e indicators
        state = sm.selectSingleChoice(state, "cat")
        val catProgress = state.progress()
        assertEquals(2, catProgress.currentStep)
        assertEquals(2, catProgress.totalSteps)
        assertEquals(2f / 3f, catProgress.fraction, 0.001f)
        assertFalse(catProgress.isSummary)

        state = sm.advanceNext(state)
        val completedProgress = state.progress()
        assertTrue(completedProgress.isSummary)
        assertEquals(1f, completedProgress.fraction, 0.001f)

        // Al volver a species y cambiar a 'dog', ahora son 3 preguntas visibles
        state = sm.jumpToQuestion(state, "species")
        state = sm.selectSingleChoice(state, "dog")
        val dogProgress = state.progress()
        assertEquals("dog_pack_size", state.currentQuestion?.id)
        assertEquals(2, dogProgress.currentStep)
        assertEquals(3, dogProgress.totalSteps)
        assertEquals(2f / 4f, dogProgress.fraction, 0.001f)
    }
}
