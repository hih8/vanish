// Takes the texts, icons and the seal key from the Android project, so both versions stay the same.
import { mkdirSync, readdirSync, readFileSync, writeFileSync } from "node:fs";

const root = new URL("..", import.meta.url).pathname;
const android = process.argv[2] ?? `${root}../android`;
const res = `${android}/app/src/main/res`;
const code = `${android}/app/src/main/java/com/vanish/writer`;
const out = `${root}src/generated`;
mkdirSync(out, { recursive: true });

const FOLDERS = { en: "values", id: "values-in", "zh-Hans": "values-zh", "zh-Hant": "values-b+zh+Hant" };
const WEB_KEYS = [
  "storage", "storage_browser", "storage_browser_text", "storage_folder_text", "storage_stop", "storage_stop_text",
  "storage_open", "storage_open_text", "storage_failed", "save_failed", "folder_unsupported", "error", "saving", "copied",
];
const UNUSED = /^(backup_(?!folder$)|auto_backup|on$|off$)/;

const unescape = (text) =>
  text.replace(/&lt;/g, "<").replace(/&gt;/g, ">").replace(/&amp;/g, "&").replace(/\\(['"n@?])/g, (_, c) => (c === "n" ? "\n" : c));

const source = readFileSync(`${code}/Languages.kt`, "utf8");
const languages = [...source.matchAll(/Language\("([^"]+)", "([^"]+)"\)/g)].map(([, tag, name]) => ({ tag, name }));
const web = new Map(
  readFileSync(`${root}tools/web-strings.txt`, "utf8").trim().split("\n").map((line) => {
    const [tag, ...texts] = line.split("|");
    if (texts.length !== WEB_KEYS.length) {
      throw new Error(`${tag} has ${texts.length} texts`);
    }
    return [tag, texts];
  }),
);
const strings = {};
for (const { tag } of languages) {
  const xml = readFileSync(`${res}/${FOLDERS[tag] ?? `values-${tag}`}/strings.xml`, "utf8");
  const texts = {};
  for (const [, key, text] of xml.matchAll(/<string name="([^"]+)"[^>]*>([\s\S]*?)<\/string>/g)) {
    if (!UNUSED.test(key)) {
      texts[key] = unescape(text);
    }
  }
  WEB_KEYS.forEach((key, i) => (texts[key] = web.get(tag)[i]));
  strings[tag] = texts;
}
const keys = Object.keys(strings.en);
for (const [tag, texts] of Object.entries(strings)) {
  const missing = keys.filter((key) => key !== "app_name" && texts[key] === undefined);
  if (missing.length > 0) {
    throw new Error(`${tag} lacks ${missing}`);
  }
}
writeFileSync(`${out}/strings.json`, JSON.stringify({ languages, strings }));

const icons = {};
for (const file of readdirSync(`${res}/drawable`).filter((it) => it !== "ic_foreground.xml")) {
  const xml = readFileSync(`${res}/drawable/${file}`, "utf8");
  const paths = [...xml.matchAll(/<path([\s\S]*?)\/>/g)].map(([, attributes]) => {
    const get = (name) => attributes.match(new RegExp(`android:${name}="([^"]*)"`))?.[1];
    return { d: get("pathData"), stroke: get("strokeWidth"), evenOdd: get("fillType") === "evenOdd" };
  });
  icons[file.slice(3, -4)] = { paths, mirrored: xml.includes('autoMirrored="true"') };
}
writeFileSync(`${out}/icons.json`, JSON.stringify(icons));

const key = readFileSync(`${code}/Backup.kt`, "utf8").match(/SEAL_KEY = "([0-9a-f]+)"/)[1];
writeFileSync(
  `${out}/seal.ts`,
  `/** Same as in the Android app. It only shows that a file is complete and unchanged, because anyone can read it here. */\nexport const SEAL_KEY = "${key}";\n`,
);
console.log(`${languages.length} languages, ${keys.length} texts, ${Object.keys(icons).length} icons`);
