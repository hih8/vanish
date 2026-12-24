import data from "./generated/strings.json";

export type Key = keyof typeof data.strings.en;
export type Language = { tag: string; name: string };
export const LANGUAGES: Language[] = data.languages;

const strings = data.strings as unknown as Record<string, Record<Key, string>>;
let current = "en";

export function language(): string {
  return current;
}

/** Null follows the browser. */
export function useLanguage(tag: string | null): void {
  current = tag !== null && tag in strings ? tag : browserLanguage();
  document.documentElement.lang = current;
  document.documentElement.dir = current === "ar" || current === "fa" ? "rtl" : "ltr";
}

function browserLanguage(): string {
  for (const wanted of navigator.languages) {
    const base = wanted.split("-")[0].toLowerCase();
    if (base === "zh") {
      return /hant|tw|hk|mo/i.test(wanted) ? "zh-Hant" : "zh-Hans";
    }
    const tag = base === "in" ? "id" : base;
    if (tag in strings) {
      return tag;
    }
  }
  return "en";
}

/** Fills in "%d", "%s" and numbered ones like "%1$d", as in the Android texts. */
export function t(key: Key, ...values: (string | number)[]): string {
  let next = 0;
  return strings[current][key].replace(/%(?:(\d)\$)?[ds]/g, (_, index?: string) => {
    return String(values[index === undefined ? next++ : Number(index) - 1]);
  });
}

export function formatDate(time: number): string {
  return new Intl.DateTimeFormat(current, { dateStyle: "medium", timeStyle: "short" }).format(time);
}
