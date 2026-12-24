import { lockZip, readBackup, writeBackup, zipTexts } from "./backup.ts";
import type { Backup, LockedBackup } from "./backup.ts";
import { SessionEngine } from "./engine.ts";
import type { SessionConfig } from "./engine.ts";
import { BrowserFiles, FolderFiles, isNamed, openDatabase, request } from "./files.ts";
import { language, t, useLanguage } from "./i18n.ts";
import type { Key } from "./i18n.ts";
import { safeFileName } from "./names.ts";
import { DraftStore } from "./store.ts";
import type { Draft, Folder, ImportResult, Library } from "./store.ts";

export type Screen =
  | { type: "setup" | "writing" | "settings" | "languages" | "storage" }
  | { type: "erased"; words: number }
  | { type: "reader"; draftId: number };

export type Point = { x: number; y: number };

export type Dialog =
  | { type: "newFolder" | "sort" | "theme" | "giveUp" | "goal" }
  | { type: "folderMenu"; folder: Folder; at: Point }
  | { type: "draftMenu"; draft: Draft; at: Point }
  | { type: "renameFolder" | "deleteFolder" | "setPassword" | "exportLocked"; folder: Folder }
  | { type: "unlock"; folder: Folder; thenMove?: number }
  | { type: "renameDraft" | "deleteDraft" | "moveDraft"; draft: Draft }
  | { type: "importing" | "importRefused" }
  | { type: "importPassword"; open: LockedBackup }
  | { type: "imported"; result: ImportResult };

export type SortOrder = "NAME_ASC" | "NAME_DESC" | "NEWEST" | "OLDEST";
export type Theme = "SYSTEM" | "LIGHT" | "DARK";

/** "closed" means the browser wants the user's permission again, which needs a click. */
export type Storage = { type: "browser" } | { type: "folder"; name: string; state: "open" | "closed" | "failed" };
export type SaveState = "saved" | "saving" | "failed";

const REMIND_MS = 14 * 24 * 60 * 60 * 1000;

export class Model {
  screen: Screen = { type: "setup" };
  dialog: Dialog | null = null;
  toast: string | null = null;
  library: Library = { folders: [], drafts: [] };
  storage: Storage = { type: "browser" };
  engine: SessionEngine | null = null;
  saveState: SaveState = "saved";
  sortOrder = (localStorage.getItem("sort") ?? "NAME_ASC") as SortOrder;
  expanded = new Set<number>(JSON.parse(localStorage.getItem("expanded") ?? "[]") as number[]);
  theme = (localStorage.getItem("theme") ?? "SYSTEM") as Theme;
  languageTag = localStorage.getItem("language");

  /** What the next session will use. Remembered, so most people choose it only once. */
  nextSession: SessionConfig = JSON.parse(localStorage.getItem("session") ?? "null") ?? {
    goal: { type: "time", minutes: 5 },
    hardcore: false,
  };
  drawerOpen = isWide() && localStorage.getItem("drawer") !== "closed";

  private readonly listeners = new Set<() => void>();
  private db: IDBDatabase | null = null;
  private browserFiles = new BrowserFiles(null);
  private store = this.newStore(this.browserFiles);
  private folder: FileSystemDirectoryHandle | null = null;
  private ticker = 0;
  private saveTimer = 0;
  private draftId = 0;
  private savedText: string | null = null;
  private toastTimer = 0;

  /** Goes up whenever the page is hidden, so slow password checks from before are dropped. */
  private timesHidden = 0;

  get canUseFolders(): boolean {
    return typeof window.showDirectoryPicker === "function";
  }

  /** Browser storage can be cleared by accident, so remind people to export. */
  get needsExport(): boolean {
    const { drafts } = this.library;
    const since = Math.max(Number(localStorage.getItem("exported")), Math.min(...drafts.map((it) => it.id)));
    return this.storage.type === "browser" && drafts.length > 0 && Date.now() - since > REMIND_MS;
  }

  async init(): Promise<void> {
    useLanguage(this.languageTag);
    this.applyTheme();
    document.addEventListener("visibilitychange", () => (document.hidden ? this.onHidden() : void this.refresh()));
    window.addEventListener("focus", () => void this.refresh());
    window.addEventListener("beforeunload", (event) => {
      if (this.engine?.status === "writing" || this.hasUnsavedText()) {
        event.preventDefault();
      }
    });
    try {
      this.db = await openDatabase();
      this.browserFiles = new BrowserFiles(this.db);
      this.store = this.newStore(this.browserFiles);
      this.folder = (await this.setting("folder")) ?? null;
    } catch {
      // Without a database, as in some private windows, drafts last until the page is closed.
      this.say("storage_browser_text");
    }
    if (this.folder !== null) {
      const isOpen = (await this.folder.queryPermission({ mode: "readwrite" })) === "granted";
      this.useFolder(this.folder, isOpen);
    }
    await this.refresh();
  }

  subscribe(listener: () => void): () => void {
    this.listeners.add(listener);
    return () => this.listeners.delete(listener);
  }

  private changed(): void {
    this.listeners.forEach((listener) => listener());
  }

  private newStore(files: BrowserFiles | FolderFiles): DraftStore {
    return new DraftStore(files, () => t("new_draft"));
  }

  private say(key: Key, ...values: string[]): void {
    this.toast = t(key, ...values);
    clearTimeout(this.toastTimer);
    this.toastTimer = window.setTimeout(() => {
      this.toast = null;
      this.changed();
    }, 4_000);
    this.changed();
  }

  // Navigation

  open(screen: Screen): void {
    this.screen = screen;
    if (!isWide()) {
      this.drawerOpen = false;
    }
    this.changed();
  }

  show(dialog: Dialog | null): void {
    this.dialog = dialog;
    this.changed();
  }

  toggleDrawer(open = !this.drawerOpen): void {
    this.drawerOpen = open;
    if (isWide()) {
      localStorage.setItem("drawer", open ? "open" : "closed");
    }
    this.changed();
  }

  back(): void {
    const { type } = this.screen;
    if (type === "writing") {
      if (this.engine?.status === "writing") {
        this.show({ type: "giveUp" });
      } else {
        void this.leaveSession();
      }
    } else if (type === "languages" || type === "storage") {
      this.open({ type: "settings" });
    } else if (type !== "setup") {
      this.open({ type: "setup" });
    }
  }

  // Settings

  setTheme(theme: Theme): void {
    this.theme = theme;
    localStorage.setItem("theme", theme);
    this.applyTheme();
    this.changed();
  }

  private applyTheme(): void {
    document.documentElement.dataset.theme = this.theme.toLowerCase();
  }

  setLanguage(tag: string | null): void {
    this.languageTag = tag;
    if (tag === null) {
      localStorage.removeItem("language");
    } else {
      localStorage.setItem("language", tag);
    }
    useLanguage(tag);
    this.changed();
  }

  setSortOrder(order: SortOrder): void {
    this.sortOrder = order;
    localStorage.setItem("sort", order);
    this.changed();
  }

  // Storage

  private useFolder(folder: FileSystemDirectoryHandle, isOpen: boolean): void {
    this.folder = folder;
    this.store = this.newStore(new FolderFiles(folder));
    this.storage = { type: "folder", name: folder.name, state: isOpen ? "open" : "closed" };
  }

  private async setting<T>(key: string): Promise<T | undefined> {
    return this.db === null ? undefined : request(this.db.transaction("settings").objectStore("settings").get(key));
  }

  private async saveSetting(key: string, value: unknown): Promise<void> {
    if (this.db !== null) {
      const settings = this.db.transaction("settings", "readwrite").objectStore("settings");
      await (value === undefined ? request(settings.delete(key)) : request(settings.put(value, key)));
    }
  }

  /** Asks for a folder and moves the drafts from the browser into it. */
  async chooseFolder(): Promise<void> {
    let picked: FileSystemDirectoryHandle;
    try {
      picked = await window.showDirectoryPicker({ id: "vanish", mode: "readwrite", startIn: "documents" });
    } catch (error) {
      if (!isNamed(error, "AbortError")) {
        this.say("error");
      }
      return;
    }
    await this.attempt(async () => {
      const folder = await vanishFolder(picked);
      const fromBrowser = this.storage.type === "browser";
      const backup = fromBrowser ? await this.store.backup() : null;
      this.lockAll();
      const store = this.newStore(new FolderFiles(folder));
      const result = backup === null ? null : await store.import(backup);
      if (result !== null && result.added + result.known > 0 && result.blocked === 0) {
        await this.browserFiles.clear();
      }
      await this.saveSetting("folder", folder);
      this.useFolder(folder, true);
      if (result !== null && result.added > 0) {
        this.dialog = { type: "imported", result };
      }
    });
  }

  /** Must be called from a click, because the browser may ask for permission. */
  async openFolder(): Promise<boolean> {
    if (this.storage.type === "browser" || this.folder === null) {
      return true;
    }
    if (this.storage.state !== "open") {
      const permission = await this.folder.requestPermission({ mode: "readwrite" }).catch(() => "denied");
      this.storage = { ...this.storage, state: permission === "granted" ? "open" : "closed" };
      await this.refresh();
    }
    return this.storage.type === "folder" && this.storage.state === "open";
  }

  async stopUsingFolder(): Promise<void> {
    await this.attempt(async () => {
      this.lockAll();
      await this.saveSetting("folder", undefined);
      this.folder = null;
      this.store = this.newStore(this.browserFiles);
      this.storage = { type: "browser" };
      this.library = { folders: [], drafts: [] };
    });
  }

  /** Loads the drafts again, because files may have changed outside of Vanish. */
  async refresh(): Promise<void> {
    if (this.storage.type === "folder" && this.storage.state === "closed") {
      this.library = { folders: [], drafts: [] };
      this.changed();
      return;
    }
    const store = this.store;
    try {
      const library = await store.load();
      if (store !== this.store) {
        return;
      }
      this.library = library;
      if (this.storage.type === "folder") {
        this.storage = { ...this.storage, state: "open" };
      }
    } catch (error) {
      if (this.storage.type === "folder") {
        const state = isNamed(error, "NotAllowedError") ? "closed" : "failed";
        this.storage = { ...this.storage, state };
        this.library = { folders: [], drafts: [] };
      } else {
        this.say("error");
      }
    }
    const { screen } = this;
    if (screen.type === "reader" && !this.library.drafts.some((it) => it.id === screen.draftId)) {
      this.screen = { type: "setup" };
    }
    this.changed();
  }

  /** Runs a change and shows the result. Problems are reported instead of being swallowed. */
  private async attempt(action: () => Promise<unknown>): Promise<boolean> {
    try {
      await action();
      return true;
    } catch (error) {
      console.error(error);
      this.say("error");
      return false;
    } finally {
      await this.refresh();
    }
  }

  // Sessions

  changeNextSession(config: Partial<SessionConfig>): void {
    this.nextSession = { ...this.nextSession, ...config };
    localStorage.setItem("session", JSON.stringify(this.nextSession));
    this.changed();
  }

  /** Without access to the folder, a finished text could not be saved. */
  get canWrite(): boolean {
    return this.storage.type === "browser" || this.storage.state === "open";
  }

  /** For a click on the page while it cannot be written on. */
  async askToWrite(): Promise<void> {
    if (!(await this.openFolder()) && this.storage.type === "folder") {
      this.say("storage_failed", this.storage.name);
    }
  }

  /** Opens the writing screen. The clock waits for the first letter. */
  openPage(): void {
    if (this.engine === null && this.canWrite) {
      this.start(this.nextSession);
    }
  }

  private start(config: SessionConfig): SessionEngine {
    this.lockAll();
    const engine = new SessionEngine(config);
    this.engine = engine;
    this.draftId = 0;
    this.savedText = null;
    this.saveState = "saved";
    this.open({ type: "writing" });
    clearInterval(this.ticker);
    this.ticker = window.setInterval(() => {
      this.engine?.tick(performance.now());
      this.afterSessionStep();
    }, 50);
    return engine;
  }

  /** Typing also works on the start screen, without a click. Returns the text that the field should show. */
  onInput(text: string): string {
    if (this.engine === null && (text === "" || !this.canWrite)) {
      return "";
    }
    const engine = this.engine ?? this.start(this.nextSession);
    engine.onTextChanged(text, performance.now());
    const result = engine.text;
    if (engine.status === "writing" && result === "") {
      // Everything was deleted, such as a letter typed by accident. The clock waits again.
      this.start(engine.config);
      return "";
    }
    this.afterSessionStep();
    if (engine.status === "completed" && this.hasUnsavedText()) {
      clearTimeout(this.saveTimer);
      this.saveTimer = window.setTimeout(() => void this.save(false), 800);
    }
    return result;
  }

  private lastWords = 0;

  private afterSessionStep(): void {
    const { engine } = this;
    if (engine === null) {
      return;
    }
    if (engine.status === "erased") {
      this.endSession({ type: "erased", words: this.lastWords });
      return;
    }
    this.lastWords = engine.wordCount;
    if (engine.status === "completed" && this.draftId === 0) {
      clearInterval(this.ticker);
      this.draftId = Date.now();
      this.dialog = null;
      void this.save(false);
      // Asks the browser not to clear the drafts when space runs low.
      void navigator.storage?.persist?.().catch(() => false);
    }
    this.changed();
  }

  private hasUnsavedText(): boolean {
    return this.engine?.status === "completed" && this.engine.text !== this.savedText;
  }

  private async save(rename: boolean): Promise<void> {
    const { engine, draftId, store } = this;
    if (engine === null || engine.status !== "completed") {
      return;
    }
    clearTimeout(this.saveTimer);
    const { text } = engine;
    this.saveState = "saving";
    this.changed();
    try {
      await store.saveText(draftId, text, rename);
      this.savedText = text;
      this.saveState = this.hasUnsavedText() ? "saving" : "saved";
    } catch (error) {
      console.error(error);
      this.saveState = "failed";
    }
    this.changed();
  }

  /** Stays on the page if the text could not be saved, so it can still be copied. */
  async leaveSession(): Promise<void> {
    if (this.engine?.status === "completed") {
      if (this.storage.type === "folder" && this.saveState === "failed") {
        await this.folder?.requestPermission({ mode: "readwrite" }).catch(() => "denied");
      }
      await this.save(true);
      if (this.hasUnsavedText()) {
        return;
      }
    }
    this.endSession({ type: "setup" });
    await this.refresh();
  }

  private endSession(next: Screen): void {
    clearInterval(this.ticker);
    clearTimeout(this.saveTimer);
    this.engine = null;
    this.dialog = null;
    this.open(next);
  }

  // Drafts and folders

  renameDraft(id: number, name: string): Promise<boolean> {
    return this.attempt(() => this.store.renameDraft(id, name));
  }

  deleteDraft(id: number): Promise<boolean> {
    return this.attempt(() => this.store.deleteDraft(id));
  }

  /** Asks for the password first if the target folder is locked. */
  async moveDraft(id: number, folderId: number | null): Promise<void> {
    const folder = this.library.folders.find((it) => it.id === folderId);
    if (folder?.protection === "locked") {
      this.show({ type: "unlock", folder, thenMove: id });
      return;
    }
    await this.attempt(() => this.store.moveDraft(id, folderId));
    if (folderId !== null) {
      this.setExpanded([...this.expanded, folderId]);
    }
  }

  createFolder(name: string): Promise<boolean> {
    return this.attempt(() => this.store.createFolder(name));
  }

  renameFolder(id: number, name: string): Promise<boolean> {
    return this.attempt(() => this.store.renameFolder(id, name));
  }

  deleteFolder(id: number): Promise<boolean> {
    return this.attempt(() => this.store.deleteFolder(id));
  }

  toggleFolder(id: number): void {
    this.setExpanded(this.expanded.has(id) ? [...this.expanded].filter((it) => it !== id) : [...this.expanded, id]);
  }

  setExpanded(ids: number[]): void {
    this.expanded = new Set(ids);
    localStorage.setItem("expanded", JSON.stringify([...this.expanded]));
    this.changed();
  }

  // Locks

  protectFolder(id: number, password: string): Promise<boolean> {
    return this.attempt(() => this.store.protect(id, password));
  }

  unprotectFolder(id: number): Promise<boolean> {
    return this.attempt(() => this.store.unprotect(id));
  }

  /** Returns false for a wrong password. */
  async unlockFolder(id: number, password: string): Promise<boolean> {
    const before = this.timesHidden;
    let key: CryptoKey | null = null;
    const worked = await this.attempt(async () => (key = await this.store.checkPassword(id, password)));
    if (!worked || before !== this.timesHidden) {
      this.show(null);
      return true;
    }
    if (key === null) {
      return false;
    }
    const found: CryptoKey = key;
    await this.attempt(() => this.store.unlock(id, found));
    this.setExpanded([...this.expanded, id]);
    return true;
  }

  async lockFolder(id: number): Promise<void> {
    this.store.lock(id);
    await this.refresh();
  }

  private lockAll(): boolean {
    const hadKeys = this.store.hasUnlockedFolders;
    this.store.lockAll();
    if (hadKeys) {
      // Nothing readable may stay on the screen while the files are loaded again.
      const locked = new Set(this.library.folders.filter((it) => it.protection !== "none").map((it) => it.id));
      const drafts = this.library.drafts.filter((it) => it.folderId === null || !locked.has(it.folderId));
      const folders = this.library.folders.map((it): Folder => (locked.has(it.id) ? { ...it, protection: "locked" } : it));
      this.library = { folders, drafts };
      this.dialog = null;
      const { screen } = this;
      if (screen.type === "reader" && !drafts.some((it) => it.id === screen.draftId)) {
        this.screen = { type: "setup" };
      }
    }
    return hadKeys;
  }

  private onHidden(): void {
    this.timesHidden++;
    if (this.hasUnsavedText()) {
      void this.save(false);
    }
    if (this.lockAll()) {
      this.changed();
    }
  }

  // Export and import

  exportDraft(draft: { name: string; text: string }): void {
    download(new Blob([draft.text], { type: "text/plain" }), `${safeFileName(draft.name)}.txt`);
  }

  async exportFolder(folder: Folder): Promise<void> {
    const drafts = this.library.drafts.filter((it) => it.folderId === folder.id).sort((a, b) => a.id - b.id);
    if (drafts.length === 0) {
      this.say("folder_empty");
      return;
    }
    await this.attempt(async () => download(await zipTexts(drafts), `${safeFileName(folder.name)}.zip`));
  }

  /** Returns false for a wrong password. The folder stays locked if it was. */
  async exportLockedFolder(folder: Folder, password: string): Promise<boolean> {
    let isRight = true;
    await this.attempt(async () => {
      const key = await this.store.checkPassword(folder.id, password);
      if (key === null) {
        isRight = false;
        return;
      }
      const drafts = await this.store.readWithKey(folder.id, key);
      if (drafts.length === 0) {
        this.say("folder_empty");
        return;
      }
      download(await lockZip(await zipTexts(drafts), password), `${safeFileName(folder.name)}.zip`);
    });
    return isRight;
  }

  async exportAll(): Promise<void> {
    if (this.library.drafts.length === 0 && this.library.folders.length === 0) {
      this.say("no_drafts");
      return;
    }
    const worked = await this.attempt(async () => {
      const now = new Date();
      const day = [now.getFullYear(), now.getMonth() + 1, now.getDate()].map((it) => String(it).padStart(2, "0")).join("-");
      download(await writeBackup(await this.store.backup()), `Vanish ${day}.zip`);
    });
    if (worked) {
      localStorage.setItem("exported", String(Date.now()));
      this.changed();
    }
  }

  async importFile(file: Blob): Promise<void> {
    this.show({ type: "importing" });
    const result = await readBackup(file);
    if (result.type === "ready") {
      await this.importBackup(result.backup);
    } else {
      this.show(result.type === "locked" ? { type: "importPassword", open: result.open } : { type: "importRefused" });
    }
  }

  /** Returns false for a wrong password. */
  async importLocked(open: LockedBackup, password: string): Promise<boolean> {
    const file = await open(password).catch(() => null);
    if (file === null) {
      return false;
    }
    await this.importFile(file);
    return true;
  }

  private async importBackup(backup: Backup): Promise<void> {
    let result: ImportResult | null = null;
    await this.attempt(async () => (result = await this.store.import(backup)));
    this.show(result === null ? null : { type: "imported", result });
  }

  async copy(text: string): Promise<void> {
    try {
      await navigator.clipboard.writeText(text);
      this.say("copied");
    } catch {
      this.say("error");
    }
  }

  get collator(): Intl.Collator {
    return new Intl.Collator(language(), { numeric: true });
  }

  sorted<T extends { id: number; name: string }>(items: T[]): T[] {
    const { collator } = this;
    const byName = (a: T, b: T) => collator.compare(a.name, b.name) || a.id - b.id;
    const compare = {
      NAME_ASC: byName,
      NAME_DESC: (a: T, b: T) => byName(b, a),
      NEWEST: (a: T, b: T) => b.id - a.id,
      OLDEST: (a: T, b: T) => a.id - b.id,
    }[this.sortOrder];
    return [...items].sort(compare);
  }
}

export function isWide(): boolean {
  return window.matchMedia("(min-width: 860px)").matches;
}

/** Keeps away from other people's files: uses an empty folder or an earlier Vanish folder, or creates one inside. */
async function vanishFolder(picked: FileSystemDirectoryHandle): Promise<FileSystemDirectoryHandle> {
  let isEmpty = true;
  for await (const name of picked.keys()) {
    if (name === "vanish-index.json") {
      return picked;
    }
    isEmpty &&= name.startsWith(".") || name === "desktop.ini";
  }
  return isEmpty ? picked : picked.getDirectoryHandle("Vanish", { create: true });
}

function download(blob: Blob, name: string): void {
  const link = document.createElement("a");
  link.href = URL.createObjectURL(blob);
  link.download = name;
  link.click();
  setTimeout(() => URL.revokeObjectURL(link.href), 60_000);
}
