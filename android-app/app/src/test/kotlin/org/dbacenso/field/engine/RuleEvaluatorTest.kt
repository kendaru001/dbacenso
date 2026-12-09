package org.dbacenso.field.domain.engine

import org.dbacenso.field.domain.model.AnswerValue
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RuleEvaluatorTest {

    @Test
    fun nullOrBlankExpressionEvaluatesTrue() {
        assertTrue(RuleEvaluator.evaluateBoolean(null, emptyMap()))
        assertTrue(RuleEvaluator.evaluateBoolean("   ", emptyMap()))
    }

    @Test
    fun supportsEqualityInequalityInAndLogicalOperators() {
        val answers = mapOf(
            "species" to AnswerValue.TextVal("dog"),
            "age_group" to AnswerValue.TextVal("adult"),
            "indicators" to AnswerValue.MultiVal(listOf("collar", "skin_lesion")),
        )

        assertTrue(RuleEvaluator.evaluateBoolean("species == 'dog'", answers))
        assertFalse(RuleEvaluator.evaluateBoolean("species != 'dog'", answers))
        assertTrue(RuleEvaluator.evaluateBoolean("species in ['dog', 'cat']", answers))
        assertTrue(RuleEvaluator.evaluateBoolean("species == 'dog' && age_group == 'adult'", answers))
        assertFalse(RuleEvaluator.evaluateBoolean("species == 'cat' || age_group == 'juvenile'", answers))
        assertTrue(RuleEvaluator.evaluateBoolean("!(species == 'cat') && ('collar' in indicators || species == 'dog')", answers))
    }

    @Test
    fun respectsOperatorPrecedenceAndMissingIdentifiers() {
        val answers = mapOf("species" to AnswerValue.TextVal("cat"))
        // '||' tiene menor precedencia que '&&'
        assertTrue(RuleEvaluator.evaluateBoolean("species == 'cat' || species == 'dog' && age_group == 'adult'", answers))
        assertFalse(RuleEvaluator.evaluateBoolean("missing_field == 'x'", answers))
        assertTrue(RuleEvaluator.evaluateBoolean("missing_field != 'x'", answers))
    }
}
