import { useMemo, useState } from "react";
import {
  AlertTriangle,
  Cat,
  Check,
  ChevronLeft,
  Dog,
  Heart,
  HelpCircle,
  Minus,
  Plus,
  ShieldCheck,
  Tag,
  X,
} from "lucide-react";
import {
  evaluateRuleExpression,
  getVisibleQuestions,
  recalculateDependentAnswers,
} from "../engine/ruleEvaluator";
import type { AnswerValue, SurveyTemplatePayload } from "../types";

interface CampoQuickCaptureSheetProps {
  template: SurveyTemplatePayload;
  pinDistanceMeters: number | null;
  onCancel: () => void;
  onSave: (payload: {
    answers: Record<string, AnswerValue>;
    animalCount: number;
    notes: string | null;
  }) => Promise<void>;
}

function renderQuestionIcon(iconKey: string) {
  const key = iconKey.toLowerCase();
  if (key.includes("dog")) return <Dog size={26} />;
  if (key.includes("cat")) return <Cat size={26} />;
  if (key.includes("lactating") || key.includes("heart")) return <Heart size={24} />;
  if (key.includes("lesion")) return <AlertTriangle size={24} />;
  if (key.includes("collar") || key.includes("ear_tip")) return <Tag size={24} />;
  if (key.includes("check")) return <ShieldCheck size={24} />;
  if (key.includes("unknown")) return <HelpCircle size={24} />;
  return <Check size={24} />;
}

function vibrateTap(ms = 30): void {
  if (typeof navigator !== "undefined" && typeof navigator.vibrate === "function") {
    try {
      navigator.vibrate(ms);
    } catch {
      // ignora navegadores sin soporte de vibración
    }
  }
}

export function CampoQuickCaptureSheet({
  template,
  pinDistanceMeters,
  onCancel,
  onSave,
}: CampoQuickCaptureSheetProps) {
  const [answers, setAnswers] = useState<Record<string, AnswerValue>>({});
  const [stepIndex, setStepIndex] = useState(0);
  const [animalCount, setAnimalCount] = useState(1);
  const [notes, setNotes] = useState("");
  const [saving, setSaving] = useState(false);

  const visibleQuestions = useMemo(
    () => getVisibleQuestions(template.questions, answers),
    [template.questions, answers],
  );

  const safeIndex = Math.min(stepIndex, Math.max(0, visibleQuestions.length - 1));
  const currentQuestion = visibleQuestions[safeIndex];

  const handleSaveFinal = async (finalAnswers: Record<string, AnswerValue>) => {
    setSaving(true);
    try {
      await onSave({
        answers: finalAnswers,
        animalCount,
        notes: notes.trim() ? notes.trim() : null,
      });
    } finally {
      setSaving(false);
    }
  };

  const handleSingleChoice = (value: string) => {
    if (!currentQuestion || saving) return;
    vibrateTap(30);
    const updated = recalculateDependentAnswers(template.questions, {
      ...answers,
      [currentQuestion.id]: value,
    });
    const nextVisible = getVisibleQuestions(template.questions, updated);
    setAnswers(updated);

    if (currentQuestion.auto_advance) {
      if (safeIndex + 1 < nextVisible.length) {
        setStepIndex(safeIndex + 1);
      } else {
        void handleSaveFinal(updated);
      }
    }
  };

  const handleToggleMulti = (value: string) => {
    if (!currentQuestion || saving) return;
    vibrateTap(30);
    const currentList = Array.isArray(answers[currentQuestion.id])
      ? ([...(answers[currentQuestion.id] as string[])])
      : [];
    const exists = currentList.includes(value);
    const nextList = exists
      ? currentList.filter((item) => item !== value)
      : [...currentList, value];
    setAnswers((prev) => ({ ...prev, [currentQuestion.id]: nextList }));
  };

  const isLastStep = safeIndex >= visibleQuestions.length - 1;
  const visibleOptions = currentQuestion
    ? currentQuestion.options.filter((opt) => evaluateRuleExpression(opt.visible_if, answers, true))
    : [];

  return (
    <div className="campo-sheet-backdrop" role="dialog" aria-modal="true">
      <div className="campo-sheet">
        <div style={{ display: "flex", alignItems: "center", justifyContent: "space-between", gap: 8 }}>
          <div>
            <div style={{ fontSize: "0.72rem", fontWeight: 800, color: "#6d1a2e" }}>
              CAPTURA RÁPIDA · PASO {safeIndex + 1} DE {Math.max(1, visibleQuestions.length)}
            </div>
            {pinDistanceMeters !== null && (
              <div style={{ fontSize: "0.76rem", fontWeight: 700, color: "#6b4e00", marginTop: 2 }}>
                Pin a distancia: {pinDistanceMeters} m desde tu ubicación
              </div>
            )}
          </div>
          <button
            type="button"
            className="campo-btn-secondary"
            style={{ minHeight: 38, padding: "6px 10px", borderRadius: 10, cursor: "pointer" }}
            onClick={onCancel}
            disabled={saving}
          >
            <X size={17} />
          </button>
        </div>

        {/* Barra de progreso segmentada */}
        <div
          className="campo-progress-segments"
          style={{ gridTemplateColumns: `repeat(${Math.max(1, visibleQuestions.length)}, 1fr)` }}
        >
          {visibleQuestions.map((q, idx) => (
            <button
              key={q.id}
              type="button"
              aria-label={`Ir a ${q.title}`}
              onClick={() => {
                if (idx <= safeIndex && !saving) setStepIndex(idx);
              }}
              className={`campo-progress-seg ${
                idx < safeIndex ? "done" : idx === safeIndex ? "active" : ""
              }`}
              style={{ border: "none", padding: 0, cursor: idx <= safeIndex ? "pointer" : "default" }}
            />
          ))}
        </div>

        {currentQuestion && (
          <>
            <h2 style={{ margin: "2px 0 4px", fontSize: "1.16rem", fontWeight: 800 }}>
              {currentQuestion.title}
            </h2>

            {currentQuestion.type === "single_choice" && (
              <div className="campo-option-grid">
                {visibleOptions.map((opt) => {
                  const selected = answers[currentQuestion.id] === opt.value;
                  return (
                    <button
                      key={opt.value}
                      type="button"
                      disabled={saving}
                      className={`campo-option-card ${selected ? "selected" : ""}`}
                      style={{ minHeight: 72 }}
                      onClick={() => handleSingleChoice(opt.value)}
                    >
                      {renderQuestionIcon(opt.icon_key)}
                      <span>{opt.label}</span>
                    </button>
                  );
                })}
              </div>
            )}

            {currentQuestion.type === "multi_choice" && (
              <>
                <div className="campo-option-grid">
                  {visibleOptions.map((opt) => {
                    const selected =
                      Array.isArray(answers[currentQuestion.id]) &&
                      (answers[currentQuestion.id] as string[]).includes(opt.value);
                    return (
                      <button
                        key={opt.value}
                        type="button"
                        disabled={saving}
                        className={`campo-option-card ${selected ? "selected" : ""}`}
                        style={{ minHeight: 72 }}
                        onClick={() => handleToggleMulti(opt.value)}
                      >
                        {renderQuestionIcon(opt.icon_key)}
                        <span>{opt.label}</span>
                      </button>
                    );
                  })}
                </div>

                {isLastStep && (
                  <div
                    style={{
                      borderTop: "1px solid #e6dfdf",
                      paddingTop: 10,
                      display: "flex",
                      flexDirection: "column",
                      gap: 10,
                    }}
                  >
                    <div
                      style={{
                        display: "flex",
                        alignItems: "center",
                        justifyContent: "space-between",
                        background: "#f7f5f4",
                        borderRadius: 12,
                        padding: "8px 12px",
                      }}
                    >
                      <span style={{ fontWeight: 800, fontSize: "0.88rem" }}>Individuos en grupo</span>
                      <div style={{ display: "flex", alignItems: "center", gap: 10 }}>
                        <button
                          type="button"
                          className="campo-btn-secondary"
                          style={{ width: 42, height: 42, borderRadius: 10, cursor: "pointer" }}
                          onClick={() => {
                            vibrateTap(20);
                            setAnimalCount((c) => Math.max(1, c - 1));
                          }}
                        >
                          <Minus size={16} />
                        </button>
                        <strong style={{ minWidth: 26, textAlign: "center", fontSize: "1.08rem" }}>
                          {animalCount}
                        </strong>
                        <button
                          type="button"
                          className="campo-btn-secondary"
                          style={{ width: 42, height: 42, borderRadius: 10, cursor: "pointer" }}
                          onClick={() => {
                            vibrateTap(20);
                            setAnimalCount((c) => Math.min(50, c + 1));
                          }}
                        >
                          <Plus size={16} />
                        </button>
                      </div>
                    </div>

                    <input
                      className="campo-input"
                      placeholder="Nota rápida opcional (ej. jauría junto a tienda)"
                      value={notes}
                      onChange={(e) => setNotes(e.target.value)}
                    />
                  </div>
                )}
              </>
            )}

            <div style={{ display: "flex", gap: 8, marginTop: 4 }}>
              {safeIndex > 0 && (
                <button
                  type="button"
                  className="campo-btn-giant campo-btn-secondary"
                  style={{ minHeight: 54, padding: "0 16px" }}
                  disabled={saving}
                  onClick={() => setStepIndex((i) => Math.max(0, i - 1))}
                >
                  <ChevronLeft size={18} /> Atrás
                </button>
              )}

              {(currentQuestion.type === "multi_choice" || !currentQuestion.auto_advance) && (
                <button
                  type="button"
                  className="campo-btn-giant campo-btn-emerald"
                  style={{ flex: 1, minHeight: 58 }}
                  disabled={saving}
                  onClick={() => {
                    vibrateTap(30);
                    if (isLastStep) {
                      void handleSaveFinal(answers);
                    } else {
                      setStepIndex((i) => i + 1);
                    }
                  }}
                >
                  <Check size={20} />
                  {saving ? "Guardando..." : isLastStep ? "Guardar Avistamiento" : "Siguiente"}
                </button>
              )}
            </div>
          </>
        )}
      </div>
    </div>
  );
}
