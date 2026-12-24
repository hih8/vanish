import { BlobReader, BlobWriter, configure, Uint8ArrayReader, Uint8ArrayWriter, ZipReader, ZipWriter } from "@zip.js/zip.js";
import type { FileEntry } from "@zip.js/zip.js";
import { decrypt, equalBytes, hmacSha256, openLock, sha256, toBytes, toText } from "./crypto.ts";
import type { Bytes } from "./crypto.ts";
import { safeFileName, UniqueNames } from "./names.ts";
import { SEAL_KEY } from "./generated/seal.ts";

configure({ useWebWorkers: false });

/** `lock` is the folder's lock as JSON text, or null for a folder without a password. */
export type BackupFolder = { id: number; name: string; lock: string | null };

/** Without a name the content is encrypted, with the name inside it. */
export type BackupDraft = {
  id: number;
  folderId: number | null;
  name: string | null;
  auto: boolean | null;
  modified: number;
  content: Bytes;
};

export type Backup = { folders: BackupFolder[]; drafts: BackupDraft[] };

type PackedFile = { path: string; content: Bytes; modified: number };

const LIST = "vanish.json";
const SEAL = "vanish.seal";
const LOCK = "vanish.lock";
const ENCRYPTED = "vanish.enc";
const LOCK_CONTEXT = "vanish backup";
const MAX_BYTES = 64 * 1024 * 1024;

export async function zip(files: PackedFile[], password?: string): Promise<Blob> {
  const options = password === undefined ? {} : { password: password.normalize("NFC"), encryptionStrength: 3 as const };
  const writer = new ZipWriter(new BlobWriter("application/zip"), options);
  for (const file of files) {
    await writer.add(file.path, new Uint8ArrayReader(file.content), { lastModDate: new Date(file.modified) });
  }
  return writer.close();
}

/** Text files in a ZIP, for people. */
export function zipTexts(drafts: { name: string; text: string; modified: number }[]): Promise<Blob> {
  const names = new UniqueNames();
  return zip(
    drafts.map((draft) => ({
      path: `${names.next(safeFileName(draft.name))}.txt`,
      content: toBytes(draft.text),
      modified: draft.modified,
    })),
  );
}

/** File names in an encrypted ZIP stay readable, so the drafts are in a second ZIP inside. */
export async function lockZip(inner: Blob, password: string): Promise<Blob> {
  const content = new Uint8Array(await inner.arrayBuffer());
  return zip([{ path: "drafts.zip", content, modified: Date.now() }], password);
}

/** The same format as in the Android app, so either one can read the other's files. */
export async function writeBackup(backup: Backup): Promise<Blob> {
  const folderNames = new UniqueNames();
  const paths = new Map(backup.folders.map((it) => [it.id, `${folderNames.next(safeFileName(it.name))}/`]));
  const names = new Map<number | null, UniqueNames>();
  const files: PackedFile[] = [];
  const drafts: ListedDraft[] = [];
  for (const draft of backup.drafts) {
    const used = names.get(draft.folderId) ?? new UniqueNames();
    names.set(draft.folderId, used);
    const base = used.next(safeFileName(draft.name ?? String(draft.id)));
    const folder = draft.folderId === null ? "" : (paths.get(draft.folderId) ?? "");
    const path = `${folder}${base}${draft.name === null ? ".enc" : ".txt"}`;
    files.push({ path, content: draft.content, modified: draft.modified });
    drafts.push({
      id: draft.id,
      file: path,
      sha256: await sha256(draft.content),
      modified: draft.modified,
      folder: draft.folderId ?? undefined,
      name: draft.name ?? undefined,
      auto: draft.auto ?? undefined,
    });
  }
  const folders = backup.folders.map((it) => ({ id: it.id, name: it.name, lock: it.lock ?? undefined }));
  const list = toBytes(JSON.stringify({ version: 1, folders, drafts }));
  const now = Date.now();
  files.push({ path: LIST, content: list, modified: now });
  files.push({ path: SEAL, content: toBytes(await hmacSha256(SEAL_KEY, list)), modified: now });
  return zip(files);
}

type ListedDraft = {
  id: number;
  file: string;
  sha256: string;
  modified: number;
  folder?: number;
  name?: string;
  auto?: boolean;
};

/** A backup that needs a password before it can be read. Returns null for a wrong one. */
export type LockedBackup = (password: string) => Promise<Blob | null>;

export type ReadResult = { type: "ready"; backup: Backup } | { type: "locked"; open: LockedBackup } | { type: "refused" };

/** Refuses anything that is not an export from Vanish, or that was damaged. */
export async function readBackup(file: Blob): Promise<ReadResult> {
  try {
    const files = await unzip(file);
    const lock = files.get(LOCK);
    const encrypted = files.get(ENCRYPTED);
    if (lock !== undefined && encrypted !== undefined) {
      const open = async (password: string) => {
        const key = await openLock(toText(lock), 0, password);
        const plain = key && (await decrypt(key, encrypted, toBytes(LOCK_CONTEXT)));
        return plain && new Blob([plain]);
      };
      return { type: "locked", open };
    }
    const backup = await parse(files);
    return backup === null ? { type: "refused" } : { type: "ready", backup };
  } catch {
    return { type: "refused" };
  }
}

async function parse(files: Map<string, Bytes>): Promise<Backup | null> {
  const list = files.get(LIST);
  const seal = files.get(SEAL);
  if (list === undefined || seal === undefined || !equalBytes(seal, toBytes(await hmacSha256(SEAL_KEY, list)))) {
    return null;
  }
  const json = JSON.parse(toText(list)) as { version: number; folders: Partial<BackupFolder>[]; drafts: ListedDraft[] };
  if (json.version !== 1) {
    return null;
  }
  const drafts: BackupDraft[] = [];
  for (const it of json.drafts) {
    const content = files.get(it.file);
    if (content === undefined || (await sha256(content)) !== it.sha256) {
      return null;
    }
    drafts.push({
      id: it.id,
      folderId: it.folder ?? null,
      name: it.name ?? null,
      auto: it.auto ?? null,
      modified: it.modified,
      content,
    });
  }
  return { folders: json.folders.map((it) => ({ id: it.id!, name: it.name!, lock: it.lock ?? null })), drafts };
}

async function unzip(file: Blob): Promise<Map<string, Bytes>> {
  const reader = new ZipReader(new BlobReader(file));
  try {
    const entries = (await reader.getEntries()).filter((it): it is FileEntry => !it.directory);
    // A tiny ZIP can unpack to more than the memory holds.
    if (entries.reduce((sum, it) => sum + it.uncompressedSize, 0) > MAX_BYTES) {
      throw new Error("Too large");
    }
    const files = new Map<string, Bytes>();
    for (const entry of entries) {
      files.set(entry.filename, (await entry.getData(new Uint8ArrayWriter())) as Bytes);
    }
    return files;
  } finally {
    await reader.close();
  }
}
