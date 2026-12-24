// Parts of the File System Access API that TypeScript does not know yet.
interface FileSystemHandle {
  queryPermission(options: { mode: "readwrite" }): Promise<PermissionState>;
  requestPermission(options: { mode: "readwrite" }): Promise<PermissionState>;
}

interface Window {
  showDirectoryPicker(options: { id: string; mode: "readwrite"; startIn: "documents" }): Promise<FileSystemDirectoryHandle>;
}
