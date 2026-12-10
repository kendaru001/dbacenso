import type { AnswerValue, SurveyQuestion } from "../types";

type Token =
  | { kind: "IDENT"; value: string }
  | { kind: "STRING"; value: string }
  | { kind: "NUMBER"; value: number }
  | { kind: "BOOL"; value: boolean }
  | { kind: "OP"; value: "==" | "!=" | "&&" | "||" | "in" }
  | { kind: "LPAREN" }
  | { kind: "RPAREN" }
  | { kind: "LBRACK" }
  | { kind: "RBRACK" }
  | { kind: "COMMA" };

function tokenize(expr: string): Token[] {
  const tokens: Token[] = [];
  let i = 0;

  while (i < expr.length) {
    const ch = expr[i];
    if (/\s/.test(ch)) {
      i++;
      continue;
    }
    if (ch === "(") {
      tokens.push({ kind: "LPAREN" });
      i++;
      continue;
    }
    if (ch === ")") {
      tokens.push({ kind: "RPAREN" });
      i++;
      continue;
    }
    if (ch === "[") {
      tokens.push({ kind: "LBRACK" });
      i++;
      continue;
    }
    if (ch === "]") {
      tokens.push({ kind: "RBRACK" });
      i++;
      continue;
    }
    if (ch === ",") {
      tokens.push({ kind: "COMMA" });
      i++;
      continue;
    }
    const twoChar = expr.slice(i, i + 2);
    if (twoChar === "==" || twoChar === "!=" || twoChar === "&&" || twoChar === "||") {
      tokens.push({ kind: "OP", value: twoChar });
      i += 2;
      continue;
    }
    if (ch === "'" || ch === '"') {
      const quote = ch;
      i++;
      let buf = "";
      while (i < expr.length && expr[i] !== quote) {
        if (expr[i] === "\\" && i + 1 < expr.length) {
          i++;
        }
        buf += expr[i];
        i++;
      }
      i++;
      tokens.push({ kind: "STRING", value: buf });
      continue;
    }
    if (/[0-9-]/.test(ch)) {
      let numStr = ch;
      i++;
      while (i < expr.length && /[0-9.]/.test(expr[i])) {
        numStr += expr[i];
        i++;
      }
      const n = Number(numStr);
      if (Number.isFinite(n)) {
        tokens.push({ kind: "NUMBER", value: n });
        continue;
      }
    }
    if (/[A-Za-z_]/.test(ch)) {
      let id = ch;
      i++;
      while (i < expr.length && /[A-Za-z0-9_]/.test(expr[i])) {
        id += expr[i];
        i++;
      }
      if (id === "in") {
        tokens.push({ kind: "OP", value: "in" });
      } else if (id === "true") {
        tokens.push({ kind: "BOOL", value: true });
      } else if (id === "false") {
        tokens.push({ kind: "BOOL", value: false });
      } else {
        tokens.push({ kind: "IDENT", value: id });
      }
      continue;
    }
    i++;
  }
  return tokens;
}

class RuleParser {
  private pos = 0;

  constructor(
    private readonly tokens: Token[],
    private readonly answers: Record<string, AnswerValue>,
  ) {}

  private peek(): Token | undefined {
    return this.tokens[this.pos];
  }

  private next(): Token | undefined {
    const t = this.tokens[this.pos];
    this.pos++;
    return t;
  }

  parseOr(): boolean {
    let left = this.parseAnd();
    while (true) {
      const tok = this.peek();
      if (tok?.kind === "OP" && tok.value === "||") {
        this.next();
        const right = this.parseAnd();
        left = left || right;
      } else {
        break;
      }
    }
    return left;
  }

  private parseAnd(): boolean {
    let left = this.parsePrimaryExpr();
    while (true) {
      const tok = this.peek();
      if (tok?.kind === "OP" && tok.value === "&&") {
        this.next();
        const right = this.parsePrimaryExpr();
        left = left && right;
      } else {
        break;
      }
    }
    return left;
  }

  private parsePrimaryExpr(): boolean {
    const tok = this.peek();
    if (!tok) return true;
    if (tok.kind === "LPAREN") {
      this.next();
      const val = this.parseOr();
      if (this.peek()?.kind === "RPAREN") this.next();
      return val;
    }
    if (tok.kind === "BOOL") {
      this.next();
      return tok.value;
    }
    const leftVal = this.resolveOperand();
    const op = this.peek();
    if (op?.kind !== "OP") {
      return Boolean(leftVal);
    }
    this.next();

    if (op.value === "in") {
      const listVals = this.parseArrayLiteral();
      if (Array.isArray(leftVal)) {
        return leftVal.some((v) => listVals.includes(v));
      }
      return leftVal !== undefined && listVals.includes(leftVal);
    }

    const rightVal = this.resolveOperand();
    if (op.value === "==") {
      return leftVal === rightVal;
    }
    if (op.value === "!=") {
      return leftVal !== rightVal;
    }
    return false;
  }

  private resolveOperand(): string | number | boolean | string[] | undefined {
    const tok = this.next();
    if (!tok) return undefined;
    if (tok.kind === "IDENT") {
      return this.answers[tok.value];
    }
    if (tok.kind === "STRING" || tok.kind === "NUMBER" || tok.kind === "BOOL") {
      return tok.value;
    }
    return undefined;
  }

  private parseArrayLiteral(): Array<string | number | boolean> {
    const out: Array<string | number | boolean> = [];
    if (this.peek()?.kind === "LBRACK") this.next();
    while (this.pos < this.tokens.length) {
      const t = this.next();
      if (!t || t.kind === "RBRACK") break;
      if (t.kind === "COMMA") continue;
      if (t.kind === "STRING" || t.kind === "NUMBER" || t.kind === "BOOL") {
        out.push(t.value);
      }
    }
    return out;
  }
}

export function evaluateRuleExpression(
  expr: string | null | undefined,
  answers: Record<string, AnswerValue>,
  defaultIfNull = true,
): boolean {
  if (!expr || !expr.trim()) return defaultIfNull;
  const trimmed = expr.trim();
  if (trimmed === "true") return true;
  if (trimmed === "false") return false;
  try {
    const tokens = tokenize(trimmed);
    if (tokens.length === 0) return defaultIfNull;
    return new RuleParser(tokens, answers).parseOr();
  } catch {
    return defaultIfNull;
  }
}

export function getVisibleQuestions(
  questions: SurveyQuestion[],
  answers: Record<string, AnswerValue>,
): SurveyQuestion[] {
  const ordered = [...questions].sort((a, b) => a.order - b.order);
  const visible: SurveyQuestion[] = [];
  const workingAnswers: Record<string, AnswerValue> = {};

  for (const q of ordered) {
    if (evaluateRuleExpression(q.visible_if, workingAnswers, true)) {
      visible.push(q);
      if (answers[q.id] !== undefined) {
        workingAnswers[q.id] = answers[q.id];
      }
    }
  }
  return visible;
}

export function recalculateDependentAnswers(
  questions: SurveyQuestion[],
  candidateAnswers: Record<string, AnswerValue>,
): Record<string, AnswerValue> {
  const ordered = [...questions].sort((a, b) => a.order - b.order);
  const clean: Record<string, AnswerValue> = {};

  for (const q of ordered) {
    if (!evaluateRuleExpression(q.visible_if, clean, true)) {
      continue;
    }
    const existing = candidateAnswers[q.id];
    if (existing === undefined) continue;

    if (q.type === "single_choice" && typeof existing === "string") {
      const allowedValues = new Set(
        q.options
          .filter((opt) => evaluateRuleExpression(opt.visible_if, clean, true))
          .map((opt) => opt.value),
      );
      if (allowedValues.size === 0 || allowedValues.has(existing)) {
        clean[q.id] = existing;
      }
    } else {
      clean[q.id] = existing;
    }
  }
  return clean;
}
