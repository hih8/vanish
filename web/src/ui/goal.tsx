import { useState } from "preact/hooks";
import type { Goal } from "../engine.ts";
import { t } from "../i18n.ts";
import type { Key } from "../i18n.ts";
import type { Model } from "../model.ts";
import { Dialog } from "./parts.tsx";

type Section = { title: Key; unit: Key; options: number[]; max: number; toGoal: (amount: number) => Goal };

const SECTIONS: Section[] = [
  { title: "goal_time", unit: "minutes", options: [3, 5, 10, 15, 20, 30, 60], max: 600, toGoal: (minutes) => ({ type: "time", minutes }) },
  { title: "goal_word_count", unit: "words", options: [75, 150, 250, 500, 1000], max: 50_000, toGoal: (count) => ({ type: "words", count }) },
];

export function goalText(goal: Goal): string {
  return goal.type === "time" ? t("minutes_option", goal.minutes) : t("words_option", goal.count);
}

/** A choice closes the sheet at once. Custom numbers have to be saved first. */
export function GoalSheet({ model }: { model: Model }) {
  const close = () => model.show(null);
  const select = (goal: Goal) => {
    model.changeNextSession({ goal });
    close();
  };
  return (
    <Dialog kind="sheet" className="goal" label={goalText(model.nextSession.goal)} onClose={close}>
      {SECTIONS.map((section) => (
        <GoalSection key={section.title} section={section} current={model.nextSession.goal} onSelect={select} />
      ))}
    </Dialog>
  );
}

type GoalSectionProps = { section: Section; current: Goal; onSelect: (goal: Goal) => void };

function GoalSection({ section, current, onSelect }: GoalSectionProps) {
  const { title, unit, options, max, toGoal } = section;
  const amount = current.type === "time" ? current.minutes : current.count;
  const isCurrent = toGoal(amount).type === current.type;
  const isCustom = isCurrent && !options.includes(amount);
  const [showField, setShowField] = useState(isCustom);
  const [input, setInput] = useState(isCustom ? String(amount) : "");
  const valid = Number(input) >= 1 && Number(input) <= max;
  const submit = (event: Event) => {
    event.preventDefault();
    if (valid) {
      onSelect(toGoal(Number(input)));
    }
  };
  return (
    <>
      <h2>{t(title)}</h2>
      <div class="chips">
        {options.map((option) => (
          <Chip label={goalText(toGoal(option))} selected={isCurrent && !showField && option === amount} onClick={() => onSelect(toGoal(option))} />
        ))}
        <Chip label={t("custom")} selected={showField} onClick={() => setShowField(!showField)} />
      </div>
      {showField && (
        <form onSubmit={submit}>
          <label class={`field ${input !== "" && !valid ? "invalid" : ""}`}>
            <span>{t(unit)}</span>
            <input
              inputMode="numeric" value={input} ref={focusOnce}
              onInput={(event) => {
                const digits = toAsciiDigits(event.currentTarget.value).slice(0, 5);
                event.currentTarget.value = digits;
                setInput(digits);
              }}
            />
            <small>{t("number_range", 1, max)}</small>
          </label>
          <button class="text-button" disabled={!valid}>
            {t("save")}
          </button>
        </form>
      )}
    </>
  );
}

/** Kept outside of the component, so it only runs when the field appears. */
function focusOnce(field: HTMLInputElement | null): void {
  field?.focus();
}

function Chip({ label, selected, onClick }: { label: string; selected: boolean; onClick: () => void }) {
  return (
    <button type="button" class="chip" aria-pressed={selected} onClick={onClick}>
      {label}
    </button>
  );
}

/** Accepts native digits, such as Arabic or Hindi ones, and drops everything else. */
function toAsciiDigits(input: string): string {
  return [...input]
    .filter((char) => /\p{Nd}/u.test(char))
    .map((char) => {
      const code = char.codePointAt(0)!;
      let zero = code;
      while (code - zero < 9 && /\p{Nd}/u.test(String.fromCodePoint(zero - 1))) {
        zero--;
      }
      return code - zero;
    })
    .join("");
}
