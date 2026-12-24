import { useState } from "preact/hooks";
import { t } from "../i18n.ts";
import type { Model } from "../model.ts";
import type { Draft, Folder } from "../store.ts";
import { Icon, IconButton } from "./parts.tsx";

const DRAG_TYPE = "application/x-vanish-draft";

/** Where a dragged draft would land: a folder's id, or "top". */
type Target = number | "top" | null;

export function Drawer({ model }: { model: Model }) {
  const [target, setTarget] = useState<Target>(null);
  const { folders, drafts } = model.library;
  const isExpanded = (folder: Folder) => folder.protection !== "locked" && model.expanded.has(folder.id);
  const openable = folders.filter((it) => it.protection !== "locked");
  const anyExpanded = openable.some(isExpanded);
  const draftsIn = (folderId: number | null) => model.sorted(drafts.filter((it) => it.folderId === folderId));

  const dropZone = (zone: Exclude<Target, null>) => ({
    onDragOver: (event: DragEvent) => {
      if (event.dataTransfer?.types.includes(DRAG_TYPE)) {
        event.preventDefault();
        event.stopPropagation();
        setTarget(zone);
      }
    },
    onDrop: (event: DragEvent) => {
      event.preventDefault();
      event.stopPropagation();
      setTarget(null);
      const id = Number(event.dataTransfer?.getData(DRAG_TYPE));
      const folderId = zone === "top" ? null : zone;
      if (drafts.some((it) => it.id === id && it.folderId !== folderId)) {
        void model.moveDraft(id, folderId);
      }
    },
  });

  const { storage } = model;
  const isOpen = storage.type === "browser" || storage.state === "open";
  return (
    <nav class="drawer" aria-label={t("saved_drafts")}>
      <div
        class={`tree ${target === "top" ? "target" : ""}`}
        {...dropZone("top")}
        onDragLeave={(event) => !event.currentTarget.contains(event.relatedTarget as Node | null) && setTarget(null)}
        onDragEnd={() => setTarget(null)}
      >
        {!isOpen && <FolderNotice model={model} />}
        {model.sorted(folders).map((folder) => (
          <div key={folder.id} class={`folder ${target === folder.id ? "target" : ""}`} {...dropZone(folder.id)}>
            <FolderRow model={model} folder={folder} expanded={isExpanded(folder)} />
            {isExpanded(folder) && draftsIn(folder.id).map((it) => <DraftRow key={it.id} model={model} draft={it} />)}
          </div>
        ))}
        {draftsIn(null).map((it) => (
          <DraftRow key={it.id} model={model} draft={it} />
        ))}
        {isOpen && drafts.length === 0 && folders.length === 0 && <p class="hint">{t("no_drafts")}</p>}
      </div>
      <div class="toolbar">
        <IconButton icon="new_draft" label="new_draft" onClick={() => model.open({ type: "setup" })} />
        <IconButton icon="new_folder" label="new_folder" disabled={!isOpen} onClick={() => model.show({ type: "newFolder" })} />
        <IconButton icon="sort" label="sort_order" onClick={() => model.show({ type: "sort" })} />
        <IconButton
          icon={anyExpanded ? "collapse_all" : "expand_all"}
          label={anyExpanded ? "collapse_all" : "expand_all"}
          disabled={openable.length === 0}
          onClick={() => model.setExpanded(anyExpanded ? [] : folders.map((it) => it.id))}
        />
      </div>
    </nav>
  );
}

/** Shown while the folder on the computer cannot be used. */
export function FolderNotice({ model }: { model: Model }) {
  const { storage } = model;
  if (storage.type === "browser" || storage.state === "open") {
    return null;
  }
  if (storage.state === "failed") {
    return (
      <button type="button" class="notice danger" onClick={() => model.open({ type: "storage" })}>
        {t("storage_failed", storage.name)}
      </button>
    );
  }
  return (
    <div class="notice">
      <button type="button" class="tonal" onClick={() => void model.openFolder()}>
        {t("storage_open", storage.name)}
      </button>
      <small>{t("storage_open_text")}</small>
    </div>
  );
}

function FolderRow({ model, folder, expanded }: { model: Model; folder: Folder; expanded: boolean }) {
  const isLocked = folder.protection === "locked";
  const showMenu = (event: MouseEvent) => {
    event.preventDefault();
    model.show({ type: "folderMenu", folder, at: { x: event.clientX, y: event.clientY } });
  };
  return (
    <div class="row" onContextMenu={showMenu}>
      <button
        type="button" class="name" aria-expanded={expanded}
        onClick={() => (isLocked ? model.show({ type: "unlock", folder }) : model.toggleFolder(folder.id))}
      >
        <Icon name="chevron" className={`small arrow ${expanded ? "open" : ""}`} />
        <strong>{folder.name}</strong>
      </button>
      <IconButton icon="more" label="more_options" className="more" onClick={showMenu} />
      {folder.protection !== "none" && (
        <IconButton
          icon={isLocked ? "lock" : "lock_open"} label={isLocked ? "unlock" : "lock"} className={isLocked ? "" : "accent"}
          onClick={() => (isLocked ? model.show({ type: "unlock", folder }) : void model.lockFolder(folder.id))}
        />
      )}
    </div>
  );
}

function DraftRow({ model, draft }: { model: Model; draft: Draft }) {
  const { screen } = model;
  const isOpen = screen.type === "reader" && screen.draftId === draft.id;
  const showMenu = (event: MouseEvent) => {
    event.preventDefault();
    model.show({ type: "draftMenu", draft, at: { x: event.clientX, y: event.clientY } });
  };
  return (
    <div
      class={`row draft ${draft.folderId === null ? "" : "inside"} ${isOpen ? "current" : ""}`}
      draggable
      onContextMenu={showMenu}
      onDragStart={(event) => event.dataTransfer?.setData(DRAG_TYPE, String(draft.id))}
    >
      <button type="button" class="name" aria-current={isOpen} onClick={() => model.open({ type: "reader", draftId: draft.id })}>
        <span>{draft.name}</span>
      </button>
      <IconButton icon="more" label="more_options" className="more" onClick={showMenu} />
    </div>
  );
}
