package org.dbacenso.field.domain.engine

sealed interface RuleToken {
    data class Identifier(val name: String) : RuleToken
    data class StringLiteral(val value: String) : RuleToken
    data class NumberLiteral(val value: Double) : RuleToken
    data class BooleanLiteral(val value: Boolean) : RuleToken
    data object Eq : RuleToken
    data object Neq : RuleToken
    data object In : RuleToken
    data object And : RuleToken
    data object Or : RuleToken
    data object Not : RuleToken
    data object LParen : RuleToken
    data object RParen : RuleToken
    data object LBracket : RuleToken
    data object RBracket : RuleToken
    data object Comma : RuleToken
    data object Eof : RuleToken
}

sealed interface ExprNode {
    data class Literal(val value: Any?) : ExprNode
    data class Identifier(val name: String) : ExprNode
    data class ListLiteral(val items: List<ExprNode>) : ExprNode
    data class UnaryNot(val operand: ExprNode) : ExprNode
    data class BinaryComparison(
        val op: ComparisonOp,
        val left: ExprNode,
        val right: ExprNode,
    ) : ExprNode

    data class BinaryLogical(
        val op: LogicalOp,
        val left: ExprNode,
        val right: ExprNode,
    ) : ExprNode
}

enum class ComparisonOp { EQ, NEQ, IN }
enum class LogicalOp { AND, OR }

class RuleParseException(message: String) : IllegalArgumentException(message)
