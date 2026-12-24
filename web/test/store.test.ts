import assert from "node:assert/strict";
import { mkdirSync, readFileSync, writeFileSync } from "node:fs";
import { test } from "node:test";
import { BlobReader, BlobWriter, Uint8ArrayReader, ZipReader, ZipWriter } from "@zip.js/zip.js";
import type { FileEntry } from "@zip.js/zip.js";
import { lockZip, readBackup, writeBackup, zipTexts } from "../src/backup.ts";
import type { Backup } from "../src/backup.ts";
import { toBytes, toText } from "../src/crypto.ts";
import { BrowserFiles } from "../src/files.ts";
import { DraftStore } from "../src/store.ts";

const open = (files: BrowserFiles) => new DraftStore(files, () => "New");
const paths = async (files: BrowserFiles) =>
  (await files.list()).files.map((it) => it.path).filter((it) => it !== "vanish-index.json").sort();

async function unlock(store: DraftStore, id: number, password: string): Promise<boolean> {
  const key = await store.checkPassword(id, password);
  if (key !== null) {
    await store.unlock(id, key);
  }
  return key !== null;
}

async function assertNothingReadable(files: BrowserFiles, ...secrets: string[]): Promise<void> {
  for (const { path } of (await files.list()).files) {
    const content = `${path} ${toText(await files.read(path))}`;
    secrets.forEach((secret) => assert.ok(!content.includes(secret), `${secret} found in ${path}`));
  }
}

/** "Secret plan" in the folder Leo, "Public note" at the top. */
async function filled() {
  const files = new BrowserFiles(null);
  const store = open(files);
  await store.saveText(1, "Secret plan. Rob the cookie jar 😀", false);
  await store.saveText(2, "Public note", false);
  const leo = await store.createFolder("Leo");
  await store.moveDraft(1, leo);
  return { files, store, leo };
}

async function read(blob: Blob): Promise<Backup> {
  const result = await readBackup(blob);
  assert.ok(result.type === "ready");
  return result.backup;
}

test("drafts are normal files in normal folders", async () => {
  const { files, store, leo } = await filled();
  assert.deepEqual(await paths(files), ["Leo/Secret plan.txt", "Public note.txt"]);
  assert.equal(toText(await files.read("Public note.txt")), "Public note");
  await store.renameDraft(2, "a/b: c?");
  await store.renameFolder(leo, "Leo & Co");
  assert.deepEqual(await paths(files), ["Leo & Co/Secret plan.txt", "a_b_ c_.txt"]);
  const library = await open(files).load();
  assert.deepEqual(library.drafts.map((it) => [it.id, it.name]).sort(), [[1, "Secret plan"], [2, "a/b: c?"]]);
  assert.deepEqual(library.folders, [{ id: leo, name: "Leo & Co", protection: "none" }]);
});

test("names stay unique and follow the text until the user picks one", async () => {
  const files = new BrowserFiles(null);
  const store = open(files);
  await store.saveText(1, "Same words", false);
  await store.saveText(2, "Same words", false);
  await store.saveText(3, "...", false);
  assert.deepEqual(await paths(files), ["New.txt", "Same words (2).txt", "Same words.txt"]);
  await store.saveText(1, "Other words", false);
  assert.ok((await paths(files)).includes("Same words.txt"));
  await store.saveText(1, "Other words", true);
  assert.deepEqual(await paths(files), ["New.txt", "Other words.txt", "Same words (2).txt"]);
  await store.renameDraft(1, "Mine");
  await store.saveText(1, "Changed again", true);
  assert.ok((await paths(files)).includes("Mine.txt"));
  await store.renameDraft(1, "mine");
  assert.deepEqual(await paths(files), ["New.txt", "Same words (2).txt", "mine.txt"]);
  assert.equal(toText(await files.read("mine.txt")), "Changed again");
});

test("changes made outside of Vanish count", async () => {
  const { files, store } = await filled();
  const move = async (from: string, to: string) => {
    const content = await files.read(from);
    await files.write(to, content);
    await files.remove(from);
  };
  await move("Public note.txt", "Leo/Moved.txt");
  await files.write("Leo/Secret plan.txt", toBytes("Edited elsewhere"));
  await files.write("Dropped in.txt", toBytes("Hello"));
  await files.write("picture.jpg", toBytes("no draft"));
  await files.makeDir("New folder");
  const library = await store.load();
  const leo = library.folders.find((it) => it.name === "Leo")!.id;
  assert.deepEqual(library.folders.map((it) => it.name).sort(), ["Leo", "New folder"]);
  const byName = new Map(library.drafts.map((it) => [it.name, it]));
  assert.deepEqual([byName.get("Moved")!.id, byName.get("Moved")!.folderId], [2, leo]);
  assert.equal(byName.get("Secret plan")!.text, "Edited elsewhere");
  assert.equal(byName.get("Dropped in")!.text, "Hello");
  assert.equal(library.drafts.length, 3);
  await files.renameDir("Leo", "Leopold");
  await files.remove("Dropped in.txt");
  const later = await store.load();
  assert.equal(later.folders.find((it) => it.name === "Leopold")!.id, leo);
  assert.deepEqual(later.drafts.map((it) => it.id).sort(), [1, 2]);
});

test("a lost or damaged index costs no text", async () => {
  const { files } = await filled();
  await files.write("vanish-index.json", toBytes("{broken"));
  const library = await open(files).load();
  assert.deepEqual(library.drafts.map((it) => it.name).sort(), ["Public note", "Secret plan"]);
  assert.equal(library.folders.length, 1);
});

test("locked folders reveal only their name", async () => {
  const { files, store, leo } = await filled();
  await store.protect(leo, "geheim", 10);
  await assertNothingReadable(files, "Secret", "cookie");
  assert.deepEqual((await store.load()).drafts.map((it) => it.id), [2]);
  assert.equal(await unlock(store, leo, "Geheim"), false);
  assert.equal(await unlock(store, leo, "geheim"), true);
  assert.equal((await store.load()).folders[0].protection, "unlocked");
  await store.renameDraft(1, "New name");
  await store.moveDraft(2, leo);
  await assertNothingReadable(files, "Secret", "cookie", "New name", "Public");
  store.lockAll();
  await store.moveDraft(1, null);
  assert.deepEqual((await store.load()).drafts, []);

  const restarted = open(files);
  assert.equal(await unlock(restarted, leo, "geheim"), true);
  assert.deepEqual((await restarted.load()).drafts.map((it) => it.name).sort(), ["New name", "Public note"]);
  await restarted.moveDraft(2, null);
  await restarted.unprotect(leo);
  assert.deepEqual(await paths(files), ["Leo/New name.txt", "Public note.txt"]);
  const drafts = (await open(files).load()).drafts;
  assert.equal(drafts.find((it) => it.id === 1)!.text, "Secret plan. Rob the cookie jar 😀");
});

test("texts dropped into a locked folder are encrypted at the next unlock", async () => {
  const { files, store, leo } = await filled();
  await store.protect(leo, "geheim", 10);
  await files.write("Leo/Dropped.txt", toBytes("Fresh secret"));
  assert.equal((await store.load()).drafts.length, 1);
  await unlock(store, leo, "geheim");
  await assertNothingReadable(files, "Dropped", "Fresh secret");
  assert.equal((await store.load()).drafts.find((it) => it.name === "Dropped")!.text, "Fresh secret");
});

test("damaged files are not mistaken for text and keep the password", async () => {
  const { files, store, leo } = await filled();
  await store.protect(leo, "geheim", 10);
  const data = await files.read("Leo/1.enc");
  data[data.length - 1] ^= 1;
  await files.write("Leo/1.enc", data);
  await unlock(store, leo, "geheim");
  assert.deepEqual((await store.load()).drafts.map((it) => it.id), [2]);
  await assert.rejects(store.unprotect(leo));
  await assert.rejects(store.deleteFolder(leo));
  assert.ok((await paths(files)).includes("Leo/1.enc"));
});

test("deleting a folder keeps its drafts unless it is locked", async () => {
  const { files, store, leo } = await filled();
  await store.deleteFolder(leo);
  assert.deepEqual(await paths(files), ["Public note.txt", "Secret plan.txt"]);
  const second = await store.createFolder("Leo");
  await store.moveDraft(1, second);
  await store.protect(second, "geheim", 10);
  await files.write("Leo/picture.jpg", toBytes("not ours"));
  await store.deleteFolder(second);
  assert.deepEqual(await paths(files), ["Leo/picture.jpg", "Public note.txt"]);
  assert.equal((await store.load()).drafts.length, 1);
});

/** Fails after a number of writes and deletions, as if the computer had been switched off. */
class FailingFiles extends BrowserFiles {
  left = Infinity;
  private use() {
    if (this.left-- <= 0) {
      throw new Error("Switched off");
    }
  }
  override async write(...args: Parameters<BrowserFiles["write"]>) {
    this.use();
    await super.write(...args);
  }
  override async remove(path: string) {
    this.use();
    await super.remove(path);
  }
}

test("no interruption at any step loses a draft", async () => {
  type Step = [string, (store: DraftStore, leo: number, other: number) => Promise<unknown>];
  const steps: Step[] = [
    ["save", (store) => store.saveText(1, "Secret plan. Rob the cookie jar 😀", true)],
    ["rename", (store) => store.renameDraft(1, "secret PLAN")],
    ["move", (store, _, other) => store.moveDraft(1, other)],
    ["protect", (store, leo) => store.protect(leo, "geheim", 10)],
    ["move into lock", async (store, _, other) => {
      await store.unlock(other, (await store.checkPassword(other, "anders"))!);
      await store.moveDraft(1, other);
    }],
    ["delete folder", (store, leo) => store.deleteFolder(leo)],
    ["unprotect", async (store, _, other) => {
      await store.unlock(other, (await store.checkPassword(other, "anders"))!);
      await store.unprotect(other);
    }],
  ];
  for (const [name, step] of steps) {
    for (let left = 0; left < 14; left++) {
      const files = new FailingFiles(null);
      const store = open(files);
      await store.saveText(1, "Secret plan. Rob the cookie jar 😀", false);
      await store.saveText(3, "Third text", false);
      const leo = await store.createFolder("Leo");
      const other = await store.createFolder("Other");
      await store.moveDraft(1, leo);
      if (name !== "move") {
        await store.moveDraft(3, other);
        await store.protect(other, "anders", 10);
      }
      files.left = left;
      await step(store, leo, other).catch(() => undefined);
      files.left = Infinity;
      const restarted = open(files);
      for (const folder of (await restarted.load()).folders.filter((it) => it.protection === "locked")) {
        const opened = (await unlock(restarted, folder.id, "geheim")) || (await unlock(restarted, folder.id, "anders"));
        assert.ok(opened);
      }
      const texts = (await restarted.load()).drafts.map((it) => it.text);
      assert.ok(texts.includes("Secret plan. Rob the cookie jar 😀"), `${name} stopped after ${left}`);
      assert.ok(texts.includes("Third text"), `${name} stopped after ${left}`);
    }
  }
});

test("an export brings everything back, and only once", async () => {
  const { files, store, leo } = await filled();
  await store.protect(leo, "geheim", 10);
  const blob = await writeBackup(await store.backup());
  const target = open(new BrowserFiles(null));
  assert.deepEqual(await target.import(await read(blob)), { added: 2, known: 0, blocked: 0 });
  assert.deepEqual(await target.import(await read(blob)), { added: 0, known: 2, blocked: 0 });
  assert.equal(await unlock(target, leo, "geheim"), true);
  assert.deepEqual((await target.load()).drafts.map((it) => it.name).sort(), ["Public note", "Secret plan"]);

  // With another password, the old encrypted draft must not get in.
  await unlock(store, leo, "geheim");
  await store.unprotect(leo);
  await store.deleteDraft(1);
  await store.protect(leo, "anders", 10);
  assert.deepEqual(await store.import(await read(blob)), { added: 0, known: 1, blocked: 1 });
  assert.deepEqual(await paths(files), ["Leo/vanish.key", "Public note.txt"]);
});

test("exports from the Android app can be opened, and changed ones cannot", async () => {
  const sample = new Blob([readFileSync("test/samples/android-backup.zip")]);
  const store = open(new BrowserFiles(null));
  assert.deepEqual(await store.import(await read(sample)), { added: 3, known: 0, blocked: 0 });
  const library = await store.load();
  assert.equal(library.drafts.find((it) => it.id === 2)!.text, "Größe 😀\r\nline two");
  assert.equal(library.drafts.find((it) => it.id === 2)!.name, "a/b");
  assert.deepEqual(library.drafts.map((it) => it.modified).sort(), [1_000_000, 2_000_000]);
  const secret = library.folders.find((it) => it.protection === "locked")!;
  assert.equal(await unlock(store, secret.id, "falsch"), false);
  assert.equal(await unlock(store, secret.id, "geheim"), true);
  assert.equal((await store.load()).drafts.find((it) => it.id === 3)!.text, "Hidden diary entry");

  const reader = new ZipReader(new BlobReader(sample));
  const writer = new ZipWriter(new BlobWriter());
  for (const entry of (await reader.getEntries()) as FileEntry[]) {
    const text = await (await entry.getData(new BlobWriter())).arrayBuffer();
    const changed = entry.filename === "Top draft here.txt" ? toBytes("Changed") : new Uint8Array(text);
    await writer.add(entry.filename, new Uint8ArrayReader(changed));
  }
  assert.equal((await readBackup(await writer.close())).type, "refused");
  assert.equal((await readBackup(new Blob(["Just text"]))).type, "refused");
  assert.equal((await readBackup(new Blob([]))).type, "refused");
});

test("samples for the Android tests are written", async () => {
  const { store, leo } = await filled();
  await store.protect(leo, "pa\u0308ss", 1000);
  mkdirSync("build", { recursive: true });
  const save = async (name: string, blob: Blob) => writeFileSync(`build/${name}`, Buffer.from(await blob.arrayBuffer()));
  await save("web-backup.zip", await writeBackup(await store.backup()));
  const texts = await zipTexts([{ name: "Größe", text: "Hallo", modified: Date.now() }]);
  await save("web-locked.zip", await lockZip(texts, "secret word"));
});
