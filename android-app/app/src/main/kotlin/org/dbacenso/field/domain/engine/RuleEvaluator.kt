package org.dbacenso.field.domain.engine

import org.dbacenso.field.domain.model.AnswerValue

class RuleLexer(private val input: String) {
    private var pos = 0

    fun tokenize(): List<RuleToken> {
        val tokens = mutableListOf<RuleToken>()
        while (pos < input.length) {
            val ch = input[pos]
            when {
                ch.isWhitespace() -> pos++
                ch == '(' -> { tokens += RuleToken.LParen; pos++ }
                ch == ')' -> { tokens += RuleToken.RParen; pos++ }
                ch == '[' -> { tokens += RuleToken.LBracket; pos++ }
                ch == ']' -> { tokens += RuleToken.RBracket; pos++ }
                ch == ',' -> { tokens += RuleToken.Comma; pos++ }
                ch == '=' && peek(1) == '=' -> { tokens += RuleToken.Eq; pos += 2 }
                ch == '!' && peek(1) == '=' -> { tokens += RuleToken.Neq; pos += 2 }
                ch == '!' -> { tokens += RuleToken.Not; pos++ }
                ch == '&' && peek(1) == '&' -> { tokens += RuleToken.And; pos += 2 }
                ch == '|' && peek(1) == '|' -> { tokens += RuleToken.Or; pos += 2 }
                ch == '\'' || ch == '"' -> tokens += readString(ch)
                ch.isDigit() || (ch == '-' && peek(1)?.isDigit() == true) -> tokens += readNumber()
                ch.isLetter() || ch == '_' -> tokens += readWord()
                else -> throw RuleParseException("Unexpected character '$ch' at index $pos in '$input'")
            }
        }
        tokens += RuleToken.Eof
        return tokens
    }

    private fun peek(offset: Int): Char? =
        if (pos + offset < input.length) input[pos + offset] else null

    private fun readString(quote: Char): RuleToken.StringLiteral {
        pos++ // skip opening quote
        val sb = StringBuilder()
        while (pos < input.length) {
            val c = input[pos]
            if (c == '\\' && pos + 1 < input.length) {
                pos++
                sb.append(input[pos])
                pos++
            } else if (c == quote) {
                pos++
                return RuleToken.StringLiteral(sb.toString())
            } else {
                sb.append(c)
                pos++
            }
        }
        throw RuleParseException("Unterminated string literal in '$input'")
    }

    private fun readNumber(): RuleToken.NumberLiteral {
        val start = pos
        if (input[pos] == '-') pos++
        while (pos < input.length && (input[pos].isDigit() || input[pos] == '.')) {
            pos++
        }
        val raw = input.substring(start, pos)
        val num = raw.toDoubleOrNull() ?: throw RuleParseException("Invalid number '$raw'")
        return RuleToken.NumberLiteral(num)
    }

    private fun readWord(): RuleToken {
        val start = pos
        while (pos < input.length && (input[pos].isLetterOrDigit() || input[pos] == '_')) {
            pos++
        }
        return when (val word = input.substring(start, pos)) {
            "true" -> RuleToken.BooleanLiteral(true)
            "false" -> RuleToken.BooleanLiteral(false)
            "in" -> RuleToken.In
            else -> RuleToken.Identifier(word)
        }
    }
}

class RuleParser(private val tokens: List<RuleToken>) {
    private var idx = 0

    fun parse(): ExprNode {
        val node = parseOr()
        if (current() !is RuleToken.Eof) {
            throw RuleParseException("Unexpected trailing token: ${current()}")
        }
        return node
    }

    private fun parseOr(): ExprNode {
        var left = parseAnd()
        while (current() is RuleToken.Or) {
            advance()
            val right = parseAnd()
            left = ExprNode.BinaryLogical(LogicalOp.OR, left, right)
        }
        return left
    }

    private fun parseAnd(): ExprNode {
        var left = parseUnary()
        while (current() is RuleToken.And) {
            advance()
            val right = parseUnary()
            left = ExprNode.BinaryLogical(LogicalOp.AND, left, right)
        }
        return left
    }

    private fun parseUnary(): ExprNode {
        if (current() is RuleToken.Not) {
            advance()
            return ExprNode.UnaryNot(parseUnary())
        }
        return parseComparison()
    }

    private fun parseComparison(): ExprNode {
        val left = parsePrimary()
        return when (current()) {
            is RuleToken.Eq -> {
                advance()
                ExprNode.BinaryComparison(ComparisonOp.EQ, left, parsePrimary())
            }
            is RuleToken.Neq -> {
                advance()
                ExprNode.BinaryComparison(ComparisonOp.NEQ, left, parsePrimary())
            }
            is RuleToken.In -> {
                advance()
                ExprNode.BinaryComparison(ComparisonOp.IN, left, parsePrimary())
            }
            else -> left
        }
    }

    private fun parsePrimary(): ExprNode = when (val tok = current()) {
        is RuleToken.BooleanLiteral -> { advance(); ExprNode.Literal(tok.value) }
        is RuleToken.StringLiteral -> { advance(); ExprNode.Literal(tok.value) }
        is RuleToken.NumberLiteral -> { advance(); ExprNode.Literal(tok.value) }
        is RuleToken.Identifier -> { advance(); ExprNode.Identifier(tok.name) }
        is RuleToken.LParen -> {
            advance()
            val inner = parseOr()
            if (current() !is RuleToken.RParen) {
                throw RuleParseException("Expected ')' after parenthesized expression")
            }
            advance()
            inner
        }
        is RuleToken.LBracket -> parseListLiteral()
        else -> throw RuleParseException("Unexpected token in primary expression: $tok")
    }

    private fun parseListLiteral(): ExprNode.ListLiteral {
        advance() // consume '['
        val items = mutableListOf<ExprNode>()
        if (current() !is RuleToken.RBracket) {
            items += parsePrimary()
            while (current() is RuleToken.Comma) {
                advance()
                items += parsePrimary()
            }
        }
        if (current() !is RuleToken.RBracket) {
            throw RuleParseException("Expected ']' closing list literal")
        }
        advance()
        return ExprNode.ListLiteral(items)
    }

    private fun current(): RuleToken = tokens.getOrElse(idx) { RuleToken.Eof }
    private fun advance(): RuleToken = current().also { idx++ }
}

object RuleEvaluator {
    fun compile(expression: String): ExprNode {
        val tokens = RuleLexer(expression).tokenize()
        return RuleParser(tokens).parse()
    }

    fun evaluateBoolean(expression: String?, answers: Map<String, AnswerValue>): Boolean {
        if (expression.isNullOrBlank()) return true
        val ast = compile(expression)
        return toBoolean(evalNode(ast, answers))
    }

    private fun evalNode(node: ExprNode, answers: Map<String, AnswerValue>): Any? = when (node) {
        is ExprNode.Literal -> node.value
        is ExprNode.Identifier -> unwrapAnswer(answers[node.name])
        is ExprNode.ListLiteral -> node.items.map { evalNode(it, answers) }
        is ExprNode.UnaryNot -> !toBoolean(evalNode(node.operand, answers))
        is ExprNode.BinaryLogical -> when (node.op) {
            LogicalOp.AND -> toBoolean(evalNode(node.left, answers)) && toBoolean(evalNode(node.right, answers))
            LogicalOp.OR -> toBoolean(evalNode(node.left, answers)) || toBoolean(evalNode(node.right, answers))
        }
        is ExprNode.BinaryComparison -> evalComparison(node.op, evalNode(node.left, answers), evalNode(node.right, answers))
    }

    private fun evalComparison(op: ComparisonOp, left: Any?, right: Any?): Boolean = when (op) {
        ComparisonOp.EQ -> valuesEqual(left, right)
        ComparisonOp.NEQ -> !valuesEqual(left, right)
        ComparisonOp.IN -> evalIn(left, right)
    }

    private fun evalIn(left: Any?, right: Any?): Boolean {
        if (left == null || right == null) return false
        return when (right) {
            is Collection<*> -> {
                if (left is Collection<*>) {
                    left.any { item -> right.any { target -> valuesEqual(item, target) } }
                } else {
                    right.any { target -> valuesEqual(left, target) }
                }
            }
            is String -> left is String && right.contains(left)
            else -> false
        }
    }

    private fun valuesEqual(a: Any?, b: Any?): Boolean {
        if (a == null && b == null) return true
        if (a == null || b == null) return false
        if (a is Number && b is Number) {
            return a.toDouble() == b.toDouble()
        }
        return a == b
    }

    private fun unwrapAnswer(answer: AnswerValue?): Any? = when (answer) {
        null -> null
        is AnswerValue.TextVal -> answer.value
        is AnswerValue.IntVal -> answer.value.toDouble()
        is AnswerValue.BoolVal -> answer.value
        is AnswerValue.MultiVal -> answer.values
    }

    private fun toBoolean(value: Any?): Boolean = when (value) {
        null -> false
        is Boolean -> value
        is Number -> value.toDouble() != 0.0
        is String -> value.isNotBlank() && !value.equals("false", ignoreCase = true)
        is Collection<*> -> value.isNotEmpty()
        else -> true
    }
}
