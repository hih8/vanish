import type { Backup, BackupDraft, BackupFolder } from "./backup.ts";
import { concat, createLock, decrypt, encrypt, longBytes, openLock, sha256, toBytes, toText } from "./crypto.ts";
import type { Bytes } from "./crypto.ts";
import type { FileInfo, Files } from "./files.ts";
import { draftTitle, safeFileName, sameKey, uniqueName } from "./names.ts";

/** "unlocked" means the folder has a password, but is open right now. */
export type Protection = "none" | "locked" | "unlocked";
export type Folder = { id: number; name: string; protection: Protection };

/** Ids are creation times in milliseconds. */
export type Draft = { id: number; name: string; text: string; folderId: number | null; modified: number };
export type Library = { folders: Folder[]; drafts: Draft[] };
export type ImportResult = { added: number; known: number; blocked: number };

const INDEX = "vanish-index.json";
const KEY_FILE = "vanish.key";
const MAGIC = "VNSH1";
const HEADER_BYTES = MAGIC.length + 8;
const MAX_DRAFT_BYTES = 5 * 1024 * 1024;

/** How long the details of a missing file are kept, in case a cloud app is still fetching it. */
const FORGET_MS = 30 * 24 * 60 * 60 * 1000;

type FolderEntry = { dir: string; id: number; name: string; gone?: number };
type DraftEntry = {
  path: string;
  id: number;
  name: string;
  auto: boolean;
  hash: string;
  modified: number;
  gone?: number;
};
type Index = { folders: Map<string, FolderEntry>; drafts: Map<string, DraftEntry> };

type FoundFolder = { dir: string; id: number; name: string; lock: string | null };
type FoundDraft = Draft & { path: string; auto: boolean; dir: string | null };

/** Everything as it is on disk right now. */
type Scan = { index: Index; files: FileInfo[]; dirs: string[]; folders: FoundFolder[]; drafts: FoundDraft[] };

/**
 * Drafts are text files that people can see and edit, in folders one level deep. The files are
 * in charge: whatever was changed outside of Vanish counts. The index only adds what a file
 * cannot hold, such as creation times, and can be rebuilt.
 *
 * A folder with a password has a key file, and its drafts are "<id>.enc", with the name inside.
 * New files are always written before old ones are deleted, so an interruption loses nothing.
 */
export class DraftStore {
  private readonly keys = new Map<number, CryptoKey>();
  private readonly cache = new Map<string, { info: FileInfo; content: Bytes; hash: string }>();
  private queue: Promise<unknown> = Promise.resolve();

  constructor(
    private readonly files: Files,
    private readonly fallbackName: () => string,
  ) {}

  get hasUnlockedFolders(): boolean {
    return this.keys.size > 0;
  }

  /** Drafts in locked folders are left out entirely. */
  load(): Promise<Library> {
    return this.run(async (scan) => ({
      folders: scan.folders.map((it) => ({ id: it.id, name: it.name, protection: this.protection(it) })),
      drafts: scan.drafts.map(({ id, name, text, folderId, modified }) => ({ id, name, text, folderId, modified })),
    }));
  }

  /**
   * Creates the draft or replaces its text. With `rename`, a name that the app chose follows
   * the new first words.
   */
  saveText(id: number, text: string, rename: boolean): Promise<void> {
    return this.run(async (scan) => {
      const draft = scan.drafts.find((it) => it.id === id);
      const auto = draft?.auto ?? true;
      if (draft !== undefined && draft.text === text && !(rename && auto)) {
        return;
      }
      const others = scan.drafts.filter((it) => it !== draft).map((it) => it.name);
      const title = uniqueName(draftTitle(text) || this.fallbackName(), (name) => others.includes(name));
      const name = draft === undefined || (rename && auto) ? title : draft.name;
      const target = { id, name, auto, text, modified: draft?.text === text ? draft.modified : Date.now() };
      await this.replace(scan, draft, target, draft?.dir ?? null);
    });
  }

  renameDraft(id: number, name: string): Promise<void> {
    return this.run(async (scan) => {
      const draft = scan.drafts.find((it) => it.id === id);
      if (draft !== undefined) {
        await this.replace(scan, draft, { ...draft, name, auto: false }, draft.dir);
      }
    });
  }

  /** Moves the draft, encrypting or decrypting it as needed. Does nothing if a lock is in the way. */
  moveDraft(id: number, folderId: number | null): Promise<void> {
    return this.run(async (scan) => {
      const draft = scan.drafts.find((it) => it.id === id);
      const folder = scan.folders.find((it) => it.id === folderId);
      const isLocked = folder !== undefined && this.protection(folder) === "locked";
      if (draft === undefined || draft.folderId === folderId || isLocked || (folderId !== null && !folder)) {
        return;
      }
      await this.replace(scan, draft, draft, folder?.dir ?? null);
    });
  }

  deleteDraft(id: number): Promise<void> {
    return this.run(async (scan) => {
      const draft = scan.drafts.find((it) => it.id === id);
      if (draft !== undefined) {
        await this.files.remove(draft.path);
        scan.index.drafts.delete(sameKey(draft.path));
        await this.writeIndex(scan.index);
      }
    });
  }

  createFolder(name: string): Promise<number> {
    return this.run(async (scan) => {
      const id = freeId(scan, Date.now());
      const dir = freeDir(scan, name);
      await this.files.makeDir(dir);
      scan.index.folders.set(sameKey(dir), { dir, id, name });
      await this.writeIndex(scan.index);
      return id;
    });
  }

  renameFolder(id: number, name: string): Promise<void> {
    return this.run(async (scan) => {
      const folder = scan.folders.find((it) => it.id === id);
      if (folder === undefined) {
        return;
      }
      const dir = freeDir(scan, name, folder.dir);
      if (dir !== folder.dir) {
        await this.files.renameDir(folder.dir, dir);
        for (const [key, entry] of [...scan.index.drafts]) {
          if (key.startsWith(`${sameKey(folder.dir)}/`)) {
            const path = dir + entry.path.slice(folder.dir.length);
            scan.index.drafts.delete(key);
            scan.index.drafts.set(sameKey(path), { ...entry, path });
          }
        }
      }
      scan.index.folders.delete(sameKey(folder.dir));
      scan.index.folders.set(sameKey(dir), { dir, id, name });
      await this.writeIndex(scan.index);
    });
  }

  /**
   * Removes the folder and moves its drafts to the top level. The drafts of a locked folder
   * cannot be read, so they are deleted with it.
   */
  deleteFolder(id: number): Promise<void> {
    return this.run(async (scan) => {
      const folder = scan.folders.find((it) => it.id === id);
      if (folder === undefined) {
        return;
      }
      if (this.protection(folder) === "locked") {
        const own = scan.files.filter((it) => isInside(it.path, folder.dir) && /\.(enc|txt)$/i.test(it.path));
        for (const file of own) {
          await this.files.remove(file.path);
          scan.index.drafts.delete(sameKey(file.path));
        }
      } else {
        this.checkReadable(scan, folder);
        for (const draft of scan.drafts.filter((it) => it.folderId === id)) {
          await this.replace(scan, draft, draft, null);
        }
      }
      if (folder.lock !== null) {
        await this.files.remove(`${folder.dir}/${KEY_FILE}`);
      }
      this.keys.delete(id);
      await this.files.removeDir(folder.dir);
      scan.index.folders.delete(sameKey(folder.dir));
      await this.writeIndex(scan.index);
    });
  }

  /** Slow on purpose. Returns null for a wrong password. Pass the key to `unlock` to use it. */
  async checkPassword(id: number, password: string): Promise<CryptoKey | null> {
    const lock = await this.run(async (scan) => scan.folders.find((it) => it.id === id)?.lock ?? null);
    return lock === null ? null : openLock(lock, id, password);
  }

  /** Keeps the key in memory, which makes the folder readable. */
  async unlock(id: number, key: CryptoKey): Promise<void> {
    this.keys.set(id, key);
    await this.run(async (scan) => {
      const folder = scan.folders.find((it) => it.id === id);
      if (folder !== undefined) {
        await this.encryptTexts(scan, folder);
      }
    });
  }

  lock(id: number): void {
    this.keys.delete(id);
  }

  lockAll(): void {
    this.keys.clear();
  }

  /** The drafts of a protected folder, which stays locked if it was. */
  readWithKey(id: number, key: CryptoKey): Promise<Draft[]> {
    return this.run(async (scan) => {
      const folder = scan.folders.find((it) => it.id === id);
      return folder === undefined ? [] : this.readSecrets(scan.files, folder, key);
    });
  }

  /** Encrypts everything in the folder and leaves it locked. */
  async protect(id: number, password: string, iterations?: number): Promise<void> {
    const { lock, key } = await createLock(id, password, iterations);
    await this.run(async (scan) => {
      const folder = scan.folders.find((it) => it.id === id);
      if (folder === undefined || folder.lock !== null) {
        return;
      }
      await this.write(`${folder.dir}/${KEY_FILE}`, toBytes(JSON.stringify({ id, lock })));
      this.keys.set(id, key);
      try {
        await this.encryptTexts(scan, folder);
      } finally {
        this.keys.delete(id);
      }
    });
  }

  /** Decrypts everything in an unlocked folder and forgets its password. */
  unprotect(id: number): Promise<void> {
    return this.run(async (scan) => {
      const folder = scan.folders.find((it) => it.id === id);
      if (folder === undefined || !this.keys.has(id)) {
        return;
      }
      this.checkReadable(scan, folder);
      const secrets = scan.drafts.filter((it) => it.folderId === id);
      const texts: { path: string; content: Bytes }[] = [];
      for (const draft of secrets) {
        const path = freePath(scan, folder.dir, draft.name);
        const content = toBytes(draft.text);
        texts.push({ path, content });
        await this.addEntry(scan, path, draft, content);
      }
      // The index comes first: if this is interrupted, the next unlock knows these files.
      await this.writeIndex(scan.index);
      for (const text of texts) {
        await this.write(text.path, text.content);
      }
      await this.files.remove(`${folder.dir}/${KEY_FILE}`);
      for (const draft of secrets) {
        await this.files.remove(draft.path);
      }
      this.keys.delete(id);
    });
  }

  /** Everything as it is on disk, so locked folders need no password and stay encrypted. */
  backup(): Promise<Backup> {
    return this.run(async (scan) => {
      const folders = scan.folders.map(({ id, name, lock }): BackupFolder => ({ id, name, lock }));
      const drafts: BackupDraft[] = [];
      for (const draft of scan.drafts.filter((it) => !isSecret(it.path))) {
        const { id, folderId, name, auto, modified } = draft;
        drafts.push({ id, folderId, name, auto, modified, content: (await this.readFile(scan.files, draft.path)).content });
      }
      for (const secret of secretFiles(scan)) {
        const content = await this.files.read(secret.info.path);
        const { id, folderId } = secret;
        drafts.push({ id, folderId, name: null, auto: null, modified: secret.info.modified, content });
      }
      return { folders, drafts };
    });
  }

  /** Adds what is missing here. Drafts and folders are recognized by their creation time. */
  import(backup: Backup): Promise<ImportResult> {
    return this.run(async (scan) => {
      const present = new Set([...scan.drafts.map((it) => it.id), ...secretFiles(scan).map((it) => it.id)]);
      const missing = backup.drafts.filter((it) => !present.has(it.id));
      const dirs = new Map<number, { dir: string; lock: string | null }>(scan.folders.map((it) => [it.id, it]));
      for (const folder of backup.folders.filter((it) => !dirs.has(it.id))) {
        const dir = freeDir(scan, folder.name);
        scan.dirs.push(dir);
        dirs.set(folder.id, { dir, lock: folder.lock });
        await this.files.makeDir(dir);
        if (folder.lock !== null) {
          const key = JSON.stringify({ id: folder.id, lock: folder.lock });
          await this.write(`${dir}/${KEY_FILE}`, toBytes(key));
        }
        scan.index.folders.set(sameKey(dir), { dir, id: folder.id, name: folder.name });
      }
      const files: { path: string; content: Bytes }[] = [];
      let blocked = 0;
      for (const draft of missing) {
        const folder = draft.folderId === null ? undefined : dirs.get(draft.folderId);
        if (draft.name === null) {
          // Encrypted drafts can only be opened in a folder with exactly the key they were made with.
          const origin = backup.folders.find((it) => it.id === draft.folderId);
          if (folder === undefined || folder.lock === null || folder.lock !== origin?.lock) {
            blocked++;
          } else {
            files.push({ path: `${folder.dir}/${draft.id}.enc`, content: draft.content });
          }
          continue;
        }
        // A readable draft cannot go into a folder that has a password by now.
        const path = freePath(scan, folder?.lock === null ? folder.dir : null, draft.name);
        const { id, name, auto, modified } = draft;
        await this.addEntry(scan, path, { id, name, auto: auto ?? false, modified }, draft.content);
        files.push({ path, content: draft.content });
      }
      // The index comes first: if this is interrupted, importing again adds the rest.
      await this.writeIndex(scan.index);
      for (const file of files) {
        await this.write(file.path, file.content);
      }
      return { added: files.length, known: backup.drafts.length - missing.length, blocked };
    });
  }

  private protection(folder: FoundFolder): Protection {
    return folder.lock === null ? "none" : this.keys.has(folder.id) ? "unlocked" : "locked";
  }

  /** Changes run one after the other, also when Vanish is open in two tabs. */
  private run<T>(action: (scan: Scan) => Promise<T>): Promise<T> {
    const work = async () => action(await this.scan());
    const locked = () => (globalThis.navigator?.locks ? (navigator.locks.request("vanish", work) as Promise<T>) : work());
    const result = this.queue.then(locked);
    this.queue = result.catch(() => undefined);
    return result;
  }

  private async scan(): Promise<Scan> {
    const { files, dirs } = await this.files.list();
    const index = await this.readIndex(files);
    const before = serialize(index);
    const scan: Scan = { index, files, dirs, folders: [], drafts: [] };
    await this.findFolders(scan);
    await this.findTexts(scan);
    for (const folder of scan.folders) {
      const key = this.keys.get(folder.id);
      if (folder.lock !== null && key !== undefined) {
        scan.drafts.push(...(await this.readSecrets(files, folder, key)));
      }
    }
    if (serialize(index) !== before) {
      await this.writeIndex(index);
    }
    return scan;
  }

  private async findFolders(scan: Scan): Promise<void> {
    const { index, files, dirs } = scan;
    const missing = [...index.folders.values()].filter((entry) => {
      return entry.gone === undefined && !dirs.some((dir) => sameKey(dir) === sameKey(entry.dir));
    });
    const unknown = dirs.filter((dir) => !index.folders.has(sameKey(dir)));
    for (const dir of dirs) {
      const lock = await this.readKeyFile(files, dir);
      let entry = index.folders.get(sameKey(dir));
      if (entry === undefined) {
        // One folder gone and one new: it was renamed.
        const renamed = missing.length === 1 && unknown.length === 1 && lock === null ? missing[0] : undefined;
        if (renamed !== undefined) {
          index.folders.delete(sameKey(renamed.dir));
        }
        entry = { dir, id: lock?.id ?? renamed?.id ?? freeId(scan, Date.now()), name: dir };
      }
      const id = lock?.id ?? entry.id;
      // A copy of a locked folder has the same key. Only one of them can be shown.
      if (scan.folders.some((it) => it.id === id)) {
        continue;
      }
      index.folders.set(sameKey(dir), { dir, id, name: entry.name });
      scan.folders.push({ dir, id, name: entry.name, lock: lock?.lock ?? null });
    }
    forget(index.folders, (key) => dirs.some((dir) => sameKey(dir) === key));
  }

  private async findTexts(scan: Scan): Promise<void> {
    const { index, files } = scan;
    const texts = files.filter((it) => /\.txt$/i.test(it.path) && it.size <= MAX_DRAFT_BYTES);
    const present = new Set(texts.map((it) => sameKey(it.path)));
    for (const info of texts) {
      const dir = dirOf(info.path);
      const folder = dir === null ? undefined : scan.folders.find((it) => it.dir === dir);
      if (dir !== null && (folder === undefined || folder.lock !== null)) {
        // Texts in a folder with a password wait until it is unlocked, and are encrypted then.
        continue;
      }
      const { content, hash } = await this.readFile(files, info.path);
      let entry = index.drafts.get(sameKey(info.path));
      if (entry === undefined) {
        const fileName = info.path.slice(dir === null ? 0 : dir.length + 1, -4);
        // The same text under another name was renamed or moved outside of Vanish.
        const moved = [...index.drafts].find(([key, it]) => it.hash === hash && !present.has(key));
        if (moved !== undefined) {
          index.drafts.delete(moved[0]);
        }
        const id = moved?.[1].id ?? freeId(scan, info.modified);
        entry = { path: info.path, id, name: fileName, auto: false, hash, modified: moved?.[1].modified ?? info.modified };
      } else if (entry.hash !== hash) {
        entry = { ...entry, hash, modified: info.modified };
      }
      const { gone: _, ...current } = entry;
      index.drafts.set(sameKey(info.path), { ...current, path: info.path });
      const { id, name, auto, modified } = entry;
      scan.drafts.push({ id, name, auto, modified, text: toText(content), path: info.path, dir, folderId: folder?.id ?? null });
    }
    forget(index.drafts, (key) => present.has(key));
  }

  private async readSecrets(files: FileInfo[], folder: FoundFolder, key: CryptoKey): Promise<FoundDraft[]> {
    const drafts: FoundDraft[] = [];
    for (const { info, id } of secretsIn(files, folder)) {
      const content = await decryptDraft(await this.files.read(info.path), folder.id, id, key);
      if (content !== null) {
        drafts.push({ id, ...content, modified: info.modified, path: info.path, dir: folder.dir, folderId: folder.id });
      }
    }
    return drafts;
  }

  /** Writes the new version of a draft into `dir`, and only then removes the old one. */
  private async replace(
    scan: Scan,
    old: FoundDraft | undefined,
    draft: { id: number; name: string; auto: boolean; text: string; modified: number },
    dir: string | null,
  ): Promise<void> {
    const folder = scan.folders.find((it) => it.dir === dir);
    let path: string;
    if (folder !== undefined && folder.lock !== null) {
      path = await this.writeSecret(folder, draft);
    } else {
      path = freePath(scan, dir, draft.name, old?.path);
      const content = toBytes(draft.text);
      if (old !== undefined && old.path !== path && sameKey(old.path) === sameKey(path)) {
        // "leo.txt" and "Leo.txt" can be the same file, so the old one has to go first.
        const between = `${path.slice(0, -4)}~.txt`;
        await this.write(between, content);
        await this.files.remove(old.path);
        await this.write(path, content);
        await this.files.remove(between);
      } else if (old === undefined || old.path !== path || old.text !== draft.text) {
        await this.write(path, content);
      }
      await this.addEntry(scan, path, draft, content);
    }
    if (old !== undefined && old.path !== path) {
      if (!isSecret(old.path) && sameKey(old.path) !== sameKey(path)) {
        scan.index.drafts.delete(sameKey(old.path));
      }
      await this.writeIndex(scan.index);
      await this.files.remove(old.path);
    } else {
      await this.writeIndex(scan.index);
    }
  }

  private async addEntry(
    scan: Scan,
    path: string,
    draft: { id: number; name: string; auto: boolean; modified: number },
    content: Bytes,
  ): Promise<void> {
    const { id, name, auto, modified } = draft;
    scan.index.drafts.set(sameKey(path), { path, id, name, auto, hash: await sha256(content), modified });
    scan.files.push({ path, size: content.length, modified });
  }

  private async encryptTexts(scan: Scan, folder: FoundFolder): Promise<void> {
    const texts = scan.files.filter((it) => dirOf(it.path) === folder.dir && /\.txt$/i.test(it.path));
    for (const info of texts) {
      const entry = scan.index.drafts.get(sameKey(info.path));
      const { content } = await this.readFile(scan.files, info.path);
      const id = entry?.id ?? freeId(scan, info.modified);
      const name = entry?.name ?? info.path.slice(folder.dir.length + 1, -4);
      const path = await this.writeSecret(folder, { id, name, auto: entry?.auto ?? false, text: toText(content) });
      scan.files.push({ path, size: 0, modified: info.modified });
      scan.index.drafts.delete(sameKey(info.path));
    }
    await this.writeIndex(scan.index);
    for (const info of texts) {
      await this.files.remove(info.path);
      this.cache.delete(info.path);
    }
  }

  private async writeSecret(
    folder: FoundFolder,
    draft: { id: number; name: string; auto: boolean; text: string },
  ): Promise<string> {
    const key = this.keys.get(folder.id);
    if (key === undefined) {
      throw new Error("The folder is locked");
    }
    const path = `${folder.dir}/${draft.id}.enc`;
    const json = JSON.stringify({ name: draft.name, auto: draft.auto, text: draft.text });
    const context = concat(header(folder.id), longBytes(draft.id));
    await this.write(path, concat(header(folder.id), await encrypt(key, toBytes(json), context)));
    // The readable original is deleted after this, so make sure it can be restored.
    const check = await decryptDraft(await this.files.read(path), folder.id, draft.id, key);
    if (check?.text !== JSON.parse(json).text) {
      throw new Error("Could not encrypt the draft");
    }
    return path;
  }

  /** Before giving up a key, every file must have been readable with it. */
  private checkReadable(scan: Scan, folder: FoundFolder): void {
    const readable = scan.drafts.filter((it) => it.folderId === folder.id).length;
    if (folder.lock !== null && readable < secretsIn(scan.files, folder).length) {
      throw new Error("A draft is damaged, so the password stays");
    }
  }

  private async write(path: string, content: Bytes): Promise<void> {
    this.cache.delete(path);
    await this.files.write(path, content);
  }

  private async readFile(files: FileInfo[], path: string): Promise<{ content: Bytes; hash: string }> {
    const info = files.find((it) => it.path === path)!;
    const known = this.cache.get(path);
    if (known !== undefined && known.info.size === info.size && known.info.modified === info.modified) {
      return known;
    }
    const content = await this.files.read(path);
    const fresh = { info, content, hash: await sha256(content) };
    this.cache.set(path, fresh);
    return fresh;
  }

  private async readKeyFile(files: FileInfo[], dir: string): Promise<{ id?: number; lock: string } | null> {
    const path = `${dir}/${KEY_FILE}`;
    if (!files.some((it) => it.path === path)) {
      return null;
    }
    const text = toText(await this.files.read(path));
    try {
      const { id, lock } = JSON.parse(text) as { id: number; lock: string };
      return { id, lock };
    } catch {
      // Perhaps a cloud app is still fetching it. Until then the folder is locked for good.
      return { lock: "" };
    }
  }

  private async readIndex(files: FileInfo[]): Promise<Index> {
    const index: Index = { folders: new Map(), drafts: new Map() };
    if (files.some((it) => it.path === INDEX)) {
      try {
        const json = JSON.parse(toText(await this.files.read(INDEX))) as { folders: FolderEntry[]; drafts: DraftEntry[] };
        json.folders.forEach((it) => index.folders.set(sameKey(it.dir), it));
        json.drafts.forEach((it) => index.drafts.set(sameKey(it.path), it));
      } catch (error) {
        if (!(error instanceof SyntaxError || error instanceof TypeError)) {
          throw error;
        }
        // A damaged index only costs creation times. The files have the texts and names.
      }
    }
    return index;
  }

  private async writeIndex(index: Index): Promise<void> {
    await this.write(INDEX, toBytes(serialize(index)));
  }
}

function serialize(index: Index): string {
  return JSON.stringify({ version: 1, folders: [...index.folders.values()], drafts: [...index.drafts.values()] }, null, 1);
}

/** Marks missing entries, and drops them after a while. */
function forget<T extends { gone?: number }>(entries: Map<string, T>, isPresent: (key: string) => boolean): void {
  const now = Date.now();
  for (const [key, entry] of [...entries]) {
    if (isPresent(key)) {
      continue;
    }
    if (entry.gone === undefined) {
      entries.set(key, { ...entry, gone: now });
    } else if (now - entry.gone > FORGET_MS) {
      entries.delete(key);
    }
  }
}

function dirOf(path: string): string | null {
  const slash = path.indexOf("/");
  return slash < 0 ? null : path.slice(0, slash);
}

function isInside(path: string, dir: string): boolean {
  return dirOf(path) === dir;
}

function isSecret(path: string): boolean {
  return path.endsWith(".enc");
}

function secretsIn(files: FileInfo[], folder: FoundFolder): { info: FileInfo; id: number }[] {
  return files
    .filter((it) => isInside(it.path, folder.dir) && /\/\d+\.enc$/.test(it.path))
    .map((info) => ({ info, id: Number(info.path.slice(folder.dir.length + 1, -4)) }));
}

function secretFiles(scan: Scan): { info: FileInfo; id: number; folderId: number }[] {
  return scan.folders
    .filter((it) => it.lock !== null)
    .flatMap((folder) => secretsIn(scan.files, folder).map((it) => ({ ...it, folderId: folder.id })));
}

/** Draft and folder ids are creation times, moved a little if two are the same. */
function freeId(scan: Scan, time: number): number {
  const used = new Set([
    ...[...scan.index.drafts.values()].map((it) => it.id),
    ...[...scan.index.folders.values()].map((it) => it.id),
    ...scan.files.filter((it) => isSecret(it.path)).map((it) => Number(it.path.replace(/^.*\/|\.enc$/g, ""))),
  ]);
  let id = Math.floor(time);
  while (used.has(id)) {
    id++;
  }
  return id;
}

function freePath(scan: Scan, dir: string | null, name: string, own?: string): string {
  const used = new Set(scan.files.filter((it) => it.path !== own).map((it) => sameKey(it.path)));
  const prefix = dir === null ? "" : `${dir}/`;
  return `${prefix}${uniqueName(safeFileName(name), (it) => used.has(sameKey(`${prefix}${it}.txt`)))}.txt`;
}

function freeDir(scan: Scan, name: string, own?: string): string {
  const used = new Set([...scan.dirs, ...scan.files.map((it) => it.path)].filter((it) => it !== own).map(sameKey));
  return uniqueName(safeFileName(name), (it) => used.has(sameKey(it)));
}

function header(folderId: number): Bytes {
  return concat(toBytes(MAGIC), longBytes(folderId));
}

async function decryptDraft(
  data: Bytes,
  folderId: number,
  id: number,
  key: CryptoKey,
): Promise<{ name: string; auto: boolean; text: string } | null> {
  const start = header(folderId);
  if (!start.every((value, i) => data[i] === value)) {
    return null;
  }
  const plain = await decrypt(key, data.slice(HEADER_BYTES), concat(start, longBytes(id)));
  return plain && (JSON.parse(toText(plain)) as { name: string; auto: boolean; text: string });
}
