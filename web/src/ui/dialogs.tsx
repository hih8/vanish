import type { ComponentChildren } from "preact";
import { useEffect, useRef, useState } from "preact/hooks";
import { MIN_PASSWORD_LENGTH } from "../crypto.ts";
import { t } from "../i18n.ts";
import type { Key } from "../i18n.ts";
import type { Dialog as DialogState, Model, SortOrder, Theme } from "../model.ts";
import type { Draft, Folder } from "../store.ts";
import { GoalSheet } from "./goal.tsx";
import { Card, Dialog, Icon, IconButton, Menu, Option } from "./parts.tsx";
import type { Action } from "./parts.tsx";

const SORT_GROUPS: [SortOrder, Key][][] = [
  [["NAME_ASC", "sort_name_asc"], ["NAME_DESC", "sort_name_desc"]],
  [["NEWEST", "sort_created_newest"], ["OLDEST", "sort_created_oldest"]],
];
export const THEMES: [Theme, Key][] = [["SYSTEM", "theme_system"], ["LIGHT", "theme_light"], ["DARK", "theme_dark"]];

export function Dialogs({ model }: { model: Model }) {
  const { dialog } = model;
  if (dialog === null) {
    return null;
  }
  // A new key makes sure that no typed text is carried over from one dialog to the next.
  return <CurrentDialog key={JSON.stringify(dialog)} model={model} dialog={dialog} />;
}

function CurrentDialog({ model, dialog }: { model: Model; dialog: DialogState }) {
  const close = () => model.show(null);
  switch (dialog.type) {
    case "folderMenu":
      return <FolderMenu model={model} folder={dialog.folder} at={dialog.at} />;
    case "draftMenu":
      return <DraftMenu model={model} draft={dialog.draft} at={dialog.at} />;
    case "sort":
      return (
        <Options label="sort_order" groups={SORT_GROUPS} current={model.sortOrder} onClose={close} onSelect={(it) => model.setSortOrder(it)} />
      );
    case "goal":
      return <GoalSheet model={model} />;
    case "theme":
      return <Options label="theme" groups={[THEMES]} current={model.theme} onClose={close} onSelect={(it) => model.setTheme(it)} />;
    case "newFolder":
      return <NameDialog title="new_folder" value="" onClose={close} onSave={(name) => model.createFolder(name)} />;
    case "renameFolder":
      return (
        <NameDialog title="rename" value={dialog.folder.name} onClose={close} onSave={(name) => model.renameFolder(dialog.folder.id, name)} />
      );
    case "renameDraft":
      return (
        <NameDialog title="rename" value={dialog.draft.name} onClose={close} onSave={(name) => model.renameDraft(dialog.draft.id, name)} />
      );
    case "deleteDraft":
      return (
        <Confirm title="delete_draft" text="cannot_undo" action="delete" onClose={close} onConfirm={() => model.deleteDraft(dialog.draft.id)} />
      );
    case "deleteFolder":
      return (
        <Confirm
          title="delete_folder"
          text={dialog.folder.protection === "locked" ? "delete_locked_text" : "delete_folder_text"}
          action="delete"
          onClose={close}
          onConfirm={() => model.deleteFolder(dialog.folder.id)}
        />
      );
    case "giveUp":
      return (
        <Confirm
          title="give_up" text="give_up_text" action="erase_and_leave" cancel="keep_writing"
          onClose={close} onConfirm={() => model.leaveSession()}
        />
      );
    case "moveDraft":
      return <MoveSheet model={model} draft={dialog.draft} />;
    case "setPassword":
      return <NewPassword model={model} folder={dialog.folder} />;
    case "unlock":
      return (
        <AskPassword
          title={dialog.folder.name} action="unlock" onClose={close}
          onPassword={async (password) => {
            const isRight = await model.unlockFolder(dialog.folder.id, password);
            if (isRight && model.dialog === dialog) {
              close();
              if (dialog.thenMove !== undefined) {
                await model.moveDraft(dialog.thenMove, dialog.folder.id);
              }
            }
            return isRight;
          }}
        />
      );
    case "exportLocked":
      return (
        <AskPassword
          title={dialog.folder.name} hint="export_locked_text" action="export_locked_zip" onClose={close}
          onPassword={async (password) => {
            const isRight = await model.exportLockedFolder(dialog.folder, password);
            if (isRight) {
              close();
            }
            return isRight;
          }}
        />
      );
    case "importPassword":
      return (
        <AskPassword
          title={t("import_all")} action="unlock" onClose={close}
          onPassword={(password) => model.importLocked(dialog.open, password)}
        />
      );
    case "importing":
      return (
        <Alert title="importing" onClose={() => undefined}>
          <Progress />
        </Alert>
      );
    case "importRefused":
      return (
        <Alert title="import_all" onClose={close} buttons={<Done onClick={close} />}>
          <p>{t("import_refused")}</p>
        </Alert>
      );
    case "imported": {
      const { added, known, blocked } = dialog.result;
      return (
        <Alert title="import_done" onClose={close} buttons={<Done onClick={close} />}>
          <p>{t("import_added", added)}</p>
          {known > 0 && <p>{t("import_known", known)}</p>}
          {blocked > 0 && <p>{t("import_blocked", blocked)}</p>}
        </Alert>
      );
    }
  }
}

function FolderMenu({ model, folder, at }: { model: Model; folder: Folder; at: { x: number; y: number } }) {
  const locking: Record<Folder["protection"], Action[]> = {
    none: [{ icon: "lock", label: "lock_with_password", onClick: () => model.show({ type: "setPassword", folder }) }],
    locked: [{ icon: "lock_open", label: "unlock", onClick: () => model.show({ type: "unlock", folder }) }],
    unlocked: [
      { icon: "lock", label: "lock", onClick: () => void model.lockFolder(folder.id) },
      { icon: "lock_open", label: "remove_password", onClick: () => void model.unprotectFolder(folder.id) },
    ],
  };
  // A folder with a password is never exported unencrypted.
  const exporting: Action =
    folder.protection === "none"
      ? { icon: "export", label: "export_zip", onClick: () => void model.exportFolder(folder) }
      : { icon: "export", label: "export_locked_zip", onClick: () => model.show({ type: "exportLocked", folder }) };
  const editing: Action[] = [
    { icon: "rename", label: "rename", onClick: () => model.show({ type: "renameFolder", folder }) },
    { icon: "delete", label: "delete", danger: true, onClick: () => model.show({ type: "deleteFolder", folder }) },
  ];
  return <Menu label={folder.name} at={at} groups={[locking[folder.protection], [exporting], editing]} onClose={() => model.show(null)} />;
}

function DraftMenu({ model, draft, at }: { model: Model; draft: Draft; at: { x: number; y: number } }) {
  const sharing: Action[] = [{ icon: "copy", label: "copy", onClick: () => void model.copy(draft.text) }];
  if (canShare()) {
    sharing.push({ icon: "share", label: "share", onClick: () => share(draft.text) });
  }
  const groups: Action[][] = [
    [
      { icon: "move", label: "move", onClick: () => model.show({ type: "moveDraft", draft }) },
      { icon: "export", label: "export_file", onClick: () => model.exportDraft(draft) },
    ],
    sharing,
    [
      { icon: "rename", label: "rename", onClick: () => model.show({ type: "renameDraft", draft }) },
      { icon: "delete", label: "delete", danger: true, onClick: () => model.show({ type: "deleteDraft", draft }) },
    ],
  ];
  return <Menu label={draft.name} at={at} groups={groups} onClose={() => model.show(null)} />;
}

export function canShare(): boolean {
  return typeof navigator.share === "function";
}

export function share(text: string): void {
  // Fails if the user closes the share menu, which is fine.
  navigator.share({ text }).catch(() => undefined);
}

type OptionsProps<T> = { label: Key; groups: [T, Key][][]; current: T; onSelect: (value: T) => void; onClose: () => void };

function Options<T>({ label, groups, current, onSelect, onClose }: OptionsProps<T>) {
  return (
    <Dialog kind="sheet" label={t(label)} onClose={onClose}>
      {groups.map((group) => (
        <Card>
          {group.map(([value, text]) => (
            <Option
              label={t(text)}
              selected={value === current}
              onClick={() => {
                onClose();
                onSelect(value);
              }}
            />
          ))}
        </Card>
      ))}
    </Dialog>
  );
}

/** Lists all folders with a search field below, which picks the first match on Enter. */
function MoveSheet({ model, draft }: { model: Model; draft: Draft }) {
  const [query, setQuery] = useState("");
  const close = () => model.show(null);
  const move = (folderId: number | null) => {
    close();
    void model.moveDraft(draft.id, folderId);
  };
  const wanted = query.trim().toLowerCase();
  const sorted = model.sorted(model.library.folders);
  // While searching, real folders come first, because Enter picks the first match.
  const folders: (Folder | null)[] = wanted === "" ? [null, ...sorted] : [...sorted, null];
  const matches = folders.filter((folder) => {
    const names = folder === null ? ["/", t("top_level")] : [folder.name];
    return names.some((name) => name.toLowerCase().includes(wanted));
  });
  return (
    <Dialog kind="sheet" className="move" label={t("move")} onClose={close}>
      <div class="folders" role="radiogroup">
        {matches.map((folder, i) => {
          const isCurrent = (folder?.id ?? null) === draft.folderId;
          return (
            <button
              type="button" role="radio" aria-checked={isCurrent} class={`line pill ${i === 0 ? "first" : ""}`}
              title={folder === null ? t("top_level") : undefined}
              onClick={() => move(folder?.id ?? null)}
            >
              <span class="grow">{folder?.name ?? "/"}</span>
              {folder?.protection === "locked" && <Icon name="lock" className="small" />}
              {isCurrent && <Icon name="check" className="small" />}
            </button>
          );
        })}
        {matches.length === 0 && <p>{t("folder_not_found")}</p>}
      </div>
      <form
        class="search"
        onSubmit={(event) => {
          event.preventDefault();
          if (matches.length > 0) {
            move(matches[0]?.id ?? null);
          }
        }}
      >
        <input
          value={query} placeholder={t("folder_search")} aria-label={t("folder_search")}
          autoFocus={matchMedia("(pointer: fine)").matches} onInput={(event) => setQuery(event.currentTarget.value)}
        />
        <IconButton icon="clear" label="cancel" onClick={() => (query === "" ? close() : setQuery(""))} />
      </form>
    </Dialog>
  );
}

type AlertProps = { title: Key | { text: string }; buttons?: ComponentChildren; onClose: () => void; children: ComponentChildren };

function Alert({ title, buttons, onClose, children }: AlertProps) {
  const text = typeof title === "string" ? t(title) : title.text;
  return (
    <Dialog kind="alert" label={text} onClose={onClose}>
      <h2>{text}</h2>
      {children}
      <div class="buttons">{buttons}</div>
    </Dialog>
  );
}

function Done({ onClick }: { onClick: () => void }) {
  return (
    <button type="button" class="text-button" onClick={onClick}>
      {t("done")}
    </button>
  );
}

type ConfirmProps = { title: Key; text: Key; action: Key; cancel?: Key; onClose: () => void; onConfirm: () => unknown };

function Confirm({ title, text, action, cancel = "cancel", onClose, onConfirm }: ConfirmProps) {
  const buttons = (
    <>
      <button type="button" class="text-button" autoFocus onClick={onClose}>
        {t(cancel)}
      </button>
      <button
        type="button"
        class="text-button"
        onClick={() => {
          onClose();
          onConfirm();
        }}
      >
        {t(action)}
      </button>
    </>
  );
  return (
    <Alert title={title} buttons={buttons} onClose={onClose}>
      <p>{t(text)}</p>
    </Alert>
  );
}

type NameDialogProps = { title: Key; value: string; onClose: () => void; onSave: (name: string) => unknown };

function NameDialog({ title, value, onClose, onSave }: NameDialogProps) {
  const [name, setName] = useState(value);
  const field = useRef<HTMLInputElement>(null);
  useEffect(() => field.current?.select(), []);
  const submit = (event: Event) => {
    event.preventDefault();
    onClose();
    onSave(name.trim());
  };
  return (
    <Alert title={title} onClose={onClose}>
      <form onSubmit={submit}>
        <label class="field">
          <span>{t("name")}</span>
          <input ref={field} value={name} maxLength={100} autoFocus onInput={(event) => setName(event.currentTarget.value)} />
        </label>
        <FormButtons action="save" ready={name.trim() !== ""} onClose={onClose} />
      </form>
    </Alert>
  );
}

function FormButtons({ action, ready, onClose }: { action: Key; ready: boolean; onClose: () => void }) {
  return (
    <div class="buttons">
      <button type="button" class="text-button" onClick={onClose}>
        {t("cancel")}
      </button>
      <button class="text-button" disabled={!ready}>
        {t(action)}
      </button>
    </div>
  );
}

function Progress() {
  return <div class="progress endless" role="progressbar" />;
}

type PasswordFieldProps = {
  label: Key;
  value: string;
  error: Key | null;
  disabled: boolean;
  autoFocus?: boolean;
  onInput: (value: string) => void;
};

function PasswordField({ label, value, error, disabled, autoFocus, onInput }: PasswordFieldProps) {
  const field = useRef<HTMLInputElement>(null);
  useEffect(() => {
    if (autoFocus && !disabled) {
      field.current?.focus();
    }
  }, [disabled]);
  return (
    <label class={`field ${error === null ? "" : "invalid"}`}>
      <span>{t(label)}</span>
      <input
        ref={field} type="password" autoComplete="off" value={value} disabled={disabled} aria-invalid={error !== null}
        onInput={(event) => onInput(event.currentTarget.value)}
      />
      {error !== null && <small role="alert">{t(error)}</small>}
    </label>
  );
}

type AskPasswordProps = {
  title: string;
  hint?: Key;
  action: Key;
  onClose: () => void;
  /** Returns whether the password was right. */
  onPassword: (password: string) => Promise<boolean>;
};

function AskPassword({ title, hint, action, onClose, onPassword }: AskPasswordProps) {
  const [password, setPassword] = useState("");
  const [wrong, setWrong] = useState(false);
  const [busy, setBusy] = useState(false);
  const submit = async (event: Event) => {
    event.preventDefault();
    if (busy || password === "") {
      return;
    }
    setBusy(true);
    if (!(await onPassword(password))) {
      setPassword("");
      setWrong(true);
    }
    setBusy(false);
  };
  return (
    <Alert title={{ text: title }} onClose={onClose}>
      <form onSubmit={submit}>
        {hint && <p>{t(hint)}</p>}
        <PasswordField
          label="password" value={password} error={wrong ? "password_wrong" : null} disabled={busy} autoFocus
          onInput={(value) => {
            setPassword(value);
            setWrong(false);
          }}
        />
        {busy && <Progress />}
        <FormButtons action={action} ready={password !== "" && !busy} onClose={onClose} />
      </form>
    </Alert>
  );
}

/** Asks for the password twice, because a typing mistake would lock everyone out. */
function NewPassword({ model, folder }: { model: Model; folder: Folder }) {
  const [password, setPassword] = useState("");
  const [repeated, setRepeated] = useState("");
  const [busy, setBusy] = useState(false);
  const close = () => model.show(null);
  const isLong = password.length >= MIN_PASSWORD_LENGTH;
  const ready = isLong && password === repeated && !busy;
  const submit = async (event: Event) => {
    event.preventDefault();
    if (ready) {
      setBusy(true);
      await model.protectFolder(folder.id, password);
      close();
    }
  };
  return (
    <Alert title="lock_with_password" onClose={busy ? () => undefined : close}>
      <form onSubmit={submit}>
        <p>{t("password_warning")}</p>
        <PasswordField
          label="password" value={password} error={password !== "" && !isLong ? "password_short" : null}
          disabled={busy} autoFocus onInput={setPassword}
        />
        <PasswordField
          label="password_repeat" value={repeated} disabled={busy} onInput={setRepeated}
          // Stay quiet while the start still matches what was typed above.
          error={password.startsWith(repeated) ? null : "password_mismatch"}
        />
        {busy && <Progress />}
        <FormButtons action="lock" ready={ready} onClose={close} />
      </form>
    </Alert>
  );
}
