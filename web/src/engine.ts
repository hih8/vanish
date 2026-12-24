export type Goal = { type: "time"; minutes: number } | { type: "words"; count: number };
export type SessionConfig = { goal: Goal; hardcore: boolean };
export type Status = "waiting" | "writing" | "completed" | "erased";

const WARN_MS = 1_500;
const ERASE_MS = 5_000;

/** Longest unfinished word, or keyboard composition, that stays editable in hardcore mode. */
const OPEN_CHARS = 30;

/**
 * Pure session rules, the same as in the Android app. All times are in milliseconds from one
 * monotonic clock. The session starts with the first keystroke.
 */
export class SessionEngine {
  status: Status = "waiting";
  text = "";
  elapsedMs = 0;
  wordCount = 0;
  /** Finished words in hardcore mode. It only grows, so nobody can delete back word by word. */
  private locked = "";
  private startedAt = 0;
  private lastInputAt = 0;

  constructor(readonly config: SessionConfig) {}

  /** Applies an edit. Returns false when the edit is refused. */
  onTextChanged(newText: string, now: number): boolean {
    this.tick(now);
    if (this.status === "erased") {
      return false;
    }
    if (this.status === "completed") {
      this.setText(newText);
      return true;
    }
    if (this.config.hardcore && !newText.startsWith(this.locked)) {
      return false;
    }
    if (newText === this.text) {
      return true;
    }
    // Deleting is allowed, but only real input resets the idle clock.
    const typed = !isPureDeletion(this.text, newText);
    this.setText(newText);
    if (typed) {
      if (this.status === "waiting") {
        this.status = "writing";
        this.startedAt = now;
      }
      this.lastInputAt = now;
    }
    const goal = this.config.goal;
    if (this.status === "writing" && goal.type === "words" && this.wordCount >= goal.count) {
      this.elapsedMs = now - this.startedAt;
      this.status = "completed";
    }
    return true;
  }

  /** Advances the clock. Stays correct if ticks were delayed in a background tab. */
  tick(now: number): void {
    if (this.status !== "writing") {
      return;
    }
    this.elapsedMs = now - this.startedAt;
    const eraseAt = this.lastInputAt + ERASE_MS;
    const goal = this.config.goal;
    if (goal.type === "time") {
      const completeAt = this.startedAt + goal.minutes * 60_000;
      if (now >= completeAt && completeAt <= eraseAt) {
        this.elapsedMs = completeAt - this.startedAt;
        this.status = "completed";
        return;
      }
    }
    if (now >= eraseAt) {
      this.setText("");
      this.status = "erased";
    }
  }

  /** 0 = safe, 1 = about to be erased. */
  danger(now: number): number {
    if (this.status !== "writing") {
      return 0;
    }
    return clamp((now - this.lastInputAt - WARN_MS) / (ERASE_MS - WARN_MS));
  }

  progress(): number {
    if (this.status === "completed") {
      return 1;
    }
    const goal = this.config.goal;
    return clamp(goal.type === "time" ? this.elapsedMs / (goal.minutes * 60_000) : this.wordCount / goal.count);
  }

  private setText(newText: string): void {
    this.text = newText;
    this.wordCount = countWords(newText);
    const finished = lockedPrefix(newText);
    if (finished.length > this.locked.length) {
      this.locked = finished;
    }
  }
}

function clamp(value: number): number {
  return Math.min(1, Math.max(0, value));
}

const THAI = /\p{Script=Thai}/u;
const CHARACTER = /[\p{Script=Han}\p{Script=Hiragana}\p{Script=Katakana}]/u;
const SEPARATOR = /[\s\u3000-\u303F\uFF00-\uFF0F\uFF1A-\uFF20]/u;

/**
 * Counts space-separated words. Chinese and Japanese characters count one each, and Thai is
 * split with a dictionary, because these scripts have no spaces.
 */
export function countWords(text: string): number {
  let count = 0;
  let inWord = false;
  let thai = "";
  for (const char of text) {
    if (THAI.test(char)) {
      thai += char;
      inWord = false;
      continue;
    }
    count += countThaiWords(thai);
    thai = "";
    if (CHARACTER.test(char)) {
      count++;
      inWord = false;
    } else if (SEPARATOR.test(char)) {
      inWord = false;
    } else if (!inWord) {
      count++;
      inWord = true;
    }
  }
  return count + countThaiWords(thai);
}

function countThaiWords(text: string): number {
  if (text === "") {
    return 0;
  }
  if (typeof Intl.Segmenter !== "function") {
    return 1;
  }
  return [...new Intl.Segmenter("th", { granularity: "word" }).segment(text)].length;
}

/** True if `next` is `old` with one stretch removed and nothing put in its place. */
function isPureDeletion(old: string, next: string): boolean {
  if (next.length >= old.length) {
    return false;
  }
  let prefix = 0;
  while (prefix < next.length && old[prefix] === next[prefix]) {
    prefix++;
  }
  let suffix = 0;
  while (suffix < next.length && old[old.length - 1 - suffix] === next[next.length - 1 - suffix]) {
    suffix++;
  }
  return prefix + suffix >= next.length;
}

/** Finished words are locked; the current word stays open for autocorrect. */
function lockedPrefix(text: string): string {
  const wordStart = text.search(/\S*$/);
  return text.slice(0, Math.max(wordStart, text.length - OPEN_CHARS)).trimEnd();
}
