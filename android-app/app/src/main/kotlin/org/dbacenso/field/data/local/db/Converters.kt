package org.dbacenso.field.data.local.db

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.dbacenso.field.domain.model.AnswerValue
import org.dbacenso.field.domain.model.SurveyQuestion

object LocalJson {
    val codec = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun encodeAnswers(answers: Map<String, AnswerValue>): String =
        codec.encodeToString(answers)

    fun decodeAnswers(raw: String): Map<String, AnswerValue> =
        codec.decodeFromString(raw)

    fun encodeQuestions(questions: List<SurveyQuestion>): String =
        codec.encodeToString(questions)

    fun decodeQuestions(raw: String): List<SurveyQuestion> =
        codec.decodeFromString(raw)
}
