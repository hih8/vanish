const TITLE_WORDS = 4;
const TITLE_CHARS = 30;
const SENTENCE_END = /[.!?。！？，、](?=\s|$)|[。！？，、]/;
const EDGE = "[\\s\\p{Pd}\\p{Ps}\\p{Pe}\\p{Pc}\\p{Po}\\p{Pi}\\p{Pf}]+";
const EDGES = new RegExp(`^${EDGE}|${EDGE}$`, "gu");

/** Names a draft after the first few words of its first sentence. Empty if there are none. */
export function draftTitle(text: string): string {
  const sentence = text
    .split(/\r\n|\r|\n/)
    .flatMap((line) => line.split(SENTENCE_END))
    .map((part) => part.replace(EDGES, ""))
    .find((part) => part !== "");
  if (sentence === undefined) {
    return "";
  }
  const words = sentence.split(/\s+/).slice(0, TITLE_WORDS);
  let title = words[0];
  for (const word of words.slice(1)) {
    if (title.length + 1 + word.length > TITLE_CHARS) {
      break;
    }
    title += ` ${word}`;
  }
  if (title.length > TITLE_CHARS) {
    // Never cut an emoji in half.
    title = title.slice(0, TITLE_CHARS).replace(/[\uD800-\uDBFF]$/, "");
  }
  return title.replace(EDGES, "");
}

/** Replaces what computers do not allow in file names. */
export function safeFileName(name: string): string {
  const safe = name
    .replace(/[\\/:*?"<>|\p{Cc}]/gu, "_")
    .slice(0, 100)
    .replace(/[\uD800-\uDBFF]$/, "")
    .replace(/^[\s.]+|[\s.]+$/g, "");
  // Windows reserves these names, whatever the ending.
  return safe === "" || /^(con|prn|aux|nul|com\d|lpt\d)(\.|$)/i.test(safe) ? `_${safe}` : safe;
}

/** Windows and macOS treat "A.txt" and "a.txt" as the same file, and spell accents differently. */
export function sameKey(path: string): string {
  return path.normalize("NFC").toLowerCase();
}

/** Numbers names that were already used. */
export function uniqueName(base: string, isUsed: (name: string) => boolean): string {
  for (let i = 1; ; i++) {
    const name = i === 1 ? base : `${base} (${i})`;
    if (!isUsed(name)) {
      return name;
    }
  }
}

export class UniqueNames {
  private readonly used = new Set<string>();

  next(base: string): string {
    const name = uniqueName(base, (it) => this.used.has(sameKey(it)));
    this.used.add(sameKey(name));
    return name;
  }
}
