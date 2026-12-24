import type { Bytes } from "./crypto.ts";
import { sameKey } from "./names.ts";

export type FileInfo = { path: string; size: number; modified: number };

/** A place with files at the top and in folders one level deep. Paths look like "Folder/file.txt". */
export interface Files {
  list(): Promise<{ files: FileInfo[]; dirs: string[] }>;
  read(path: string): Promise<Bytes>;
  write(path: string, content: Bytes): Promise<void>;
  /** Does nothing if the file is already gone. */
  remove(path: string): Promise<void>;
  makeDir(name: string): Promise<void>;
  renameDir(from: string, to: string): Promise<void>;
  /** Leaves a folder alone that still has something in it. */
  removeDir(name: string): Promise<void>;
}

/** Keeps files in the browser's own database, or in memory if `db` is null, as in tests. */
export class BrowserFiles implements Files {
  private memory = new Map<string, StoredFile>();

  constructor(private readonly db: IDBDatabase | null) {}

  async list(): Promise<{ files: FileInfo[]; dirs: string[] }> {
    const files: FileInfo[] = [];
    const dirs: string[] = [];
    for (const [path, file] of await this.all()) {
      if (path.endsWith("/")) {
        dirs.push(path.slice(0, -1));
      } else {
        files.push({ path, size: file.content.length, modified: file.modified });
      }
    }
    return { files, dirs };
  }

  async read(path: string): Promise<Bytes> {
    const file = (await this.all()).get(path);
    if (file === undefined) {
      throw new Error(`Missing file ${path}`);
    }
    return file.content;
  }

  async write(path: string, content: Bytes): Promise<void> {
    await this.change([[path, { content: content.slice(), modified: Date.now() }]]);
  }

  async remove(path: string): Promise<void> {
    await this.change([[path, null]]);
  }

  async makeDir(name: string): Promise<void> {
    await this.change([[`${name}/`, { content: new Uint8Array(0), modified: Date.now() }]]);
  }

  async renameDir(from: string, to: string): Promise<void> {
    const inside = [...(await this.all())].filter(([path]) => path.startsWith(`${from}/`));
    await this.change([
      ...inside.map(([path]): Change => [path, null]),
      ...inside.map(([path, file]): Change => [to + path.slice(from.length), file]),
    ]);
  }

  async removeDir(name: string): Promise<void> {
    const inside = [...(await this.all()).keys()].filter((path) => path.startsWith(`${name}/`));
    if (inside.length <= 1) {
      await this.change([[`${name}/`, null]]);
    }
  }

  async clear(): Promise<void> {
    await this.change([...(await this.all()).keys()].map((path) => [path, null]));
  }

  private async all(): Promise<Map<string, StoredFile>> {
    if (this.db === null) {
      return this.memory;
    }
    const store = this.db.transaction("files").objectStore("files");
    const [keys, values] = await Promise.all([request(store.getAllKeys()), request(store.getAll())]);
    return new Map(keys.map((key, i) => [key as string, values[i] as StoredFile]));
  }

  /** All changes happen together or not at all. */
  private async change(changes: Change[]): Promise<void> {
    if (this.db === null) {
      changes.forEach(([path, file]) => (file === null ? this.memory.delete(path) : this.memory.set(path, file)));
      return;
    }
    const transaction = this.db.transaction("files", "readwrite", { durability: "strict" });
    const store = transaction.objectStore("files");
    changes.forEach(([path, file]) => (file === null ? store.delete(path) : store.put(file, path)));
    await new Promise<void>((resolve, reject) => {
      transaction.oncomplete = () => resolve();
      transaction.onerror = () => reject(transaction.error);
      transaction.onabort = () => reject(transaction.error);
    });
  }
}

type StoredFile = { content: Bytes; modified: number };
type Change = [string, StoredFile | null];

export function openDatabase(): Promise<IDBDatabase> {
  const open = indexedDB.open("vanish", 1);
  open.onupgradeneeded = () => {
    open.result.createObjectStore("files");
    open.result.createObjectStore("settings");
  };
  return request(open);
}

export function request<T>(source: IDBRequest<T>): Promise<T> {
  return new Promise((resolve, reject) => {
    source.onsuccess = () => resolve(source.result);
    source.onerror = () => reject(source.error);
  });
}

/** A real folder on the computer that the user chose. */
export class FolderFiles implements Files {
  constructor(private readonly root: FileSystemDirectoryHandle) {}

  async list(): Promise<{ files: FileInfo[]; dirs: string[] }> {
    const files: Promise<FileInfo>[] = [];
    const dirs: string[] = [];
    const add = (path: string, handle: FileSystemFileHandle) => {
      files.push(handle.getFile().then((file) => ({ path, size: file.size, modified: file.lastModified })));
    };
    for await (const [name, handle] of this.root.entries()) {
      // Hidden files and folders belong to other programs.
      if (name.startsWith(".")) {
        continue;
      }
      if (handle.kind === "file") {
        add(name, handle as FileSystemFileHandle);
        continue;
      }
      dirs.push(name);
      for await (const [child, childHandle] of (handle as FileSystemDirectoryHandle).entries()) {
        if (childHandle.kind === "file" && !child.startsWith(".")) {
          add(`${name}/${child}`, childHandle as FileSystemFileHandle);
        }
      }
    }
    return { files: await Promise.all(files), dirs };
  }

  async read(path: string): Promise<Bytes> {
    const { dir, name } = await this.locate(path);
    const file = await (await dir.getFileHandle(name)).getFile();
    return new Uint8Array(await file.arrayBuffer());
  }

  async write(path: string, content: Bytes): Promise<void> {
    const { dir, name } = await this.locate(path);
    await writeFile(dir, name, content);
  }

  async remove(path: string): Promise<void> {
    try {
      const { dir, name } = await this.locate(path);
      await dir.removeEntry(name);
    } catch (error) {
      if (!isNamed(error, "NotFoundError")) {
        throw error;
      }
    }
  }

  async makeDir(name: string): Promise<void> {
    await this.root.getDirectoryHandle(name, { create: true });
  }

  /** Browsers cannot rename folders, so everything is copied first and removed afterwards. */
  async renameDir(from: string, to: string): Promise<void> {
    if (sameKey(from) === sameKey(to)) {
      // "leo" and "Leo" can be the same folder, so a direct copy would delete itself.
      const between = `${to}~`;
      await this.moveDir(from, between);
      await this.moveDir(between, to);
    } else {
      await this.moveDir(from, to);
    }
  }

  async removeDir(name: string): Promise<void> {
    try {
      await this.root.removeEntry(name);
    } catch (error) {
      if (!isNamed(error, "NotFoundError") && !isNamed(error, "InvalidModificationError")) {
        throw error;
      }
    }
  }

  private async moveDir(from: string, to: string): Promise<void> {
    const source = await this.root.getDirectoryHandle(from);
    await copyDir(source, await this.root.getDirectoryHandle(to, { create: true }));
    await this.root.removeEntry(from, { recursive: true });
  }

  private async locate(path: string): Promise<{ dir: FileSystemDirectoryHandle; name: string }> {
    const slash = path.indexOf("/");
    if (slash < 0) {
      return { dir: this.root, name: path };
    }
    return { dir: await this.root.getDirectoryHandle(path.slice(0, slash)), name: path.slice(slash + 1) };
  }
}

async function copyDir(from: FileSystemDirectoryHandle, to: FileSystemDirectoryHandle): Promise<void> {
  for await (const [name, handle] of from.entries()) {
    if (handle.kind === "file") {
      const file = await (handle as FileSystemFileHandle).getFile();
      await writeFile(to, name, new Uint8Array(await file.arrayBuffer()));
    } else {
      await copyDir(handle as FileSystemDirectoryHandle, await to.getDirectoryHandle(name, { create: true }));
    }
  }
}

/** The browser writes to a temporary file and swaps it in on close, so a crash leaves no half file. */
async function writeFile(dir: FileSystemDirectoryHandle, name: string, content: Bytes): Promise<void> {
  const stream = await (await dir.getFileHandle(name, { create: true })).createWritable();
  try {
    await stream.write(content);
  } catch (error) {
    await stream.abort();
    throw error;
  }
  await stream.close();
}

export function isNamed(error: unknown, name: string): boolean {
  return error instanceof DOMException && error.name === name;
}
