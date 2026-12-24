import type { ComponentChildren } from "preact";
import { useLayoutEffect, useRef } from "preact/hooks";
import { countWords } from "../engine.ts";
import { formatDate, LANGUAGES, t } from "../i18n.ts";
import type { Key } from "../i18n.ts";
import type { Model } from "../model.ts";
import { THEMES } from "./dialogs.tsx";
import { FolderNotice } from "./drawer.tsx";
import { Card, IconButton, Option, Setting } from "./parts.tsx";

export function ErasedScreen({ model, words }: { model: Model; words: number }) {
  return (
    <main class="page erased">
      <h1>{t("gone")}</h1>
      <p>{t("stopped_typing", words)}</p>
      <button type="button" class="filled" autoFocus onClick={() => model.open({ type: "setup" })}>
        {t("try_again")}
      </button>
    </main>
  );
}

export function ReaderScreen({ model, draftId }: { model: Model; draftId: number }) {
  const page = useRef<HTMLElement>(null);
  useLayoutEffect(() => page.current?.scrollTo(0, 0), [draftId]);
  const draft = model.library.drafts.find((it) => it.id === draftId);
  if (draft === undefined) {
    return null;
  }
  return (
    <main class="page reader" ref={page}>
      <header>
        <IconButton icon="sidebar" label="saved_drafts" className="round" onClick={() => model.toggleDrawer()} />
        <IconButton
          icon="more" label="more_options" className="round"
          onClick={(event) => model.show({ type: "draftMenu", draft, at: { x: event.clientX, y: event.clientY } })}
        />
      </header>
      <h1 dir="auto">
        <button type="button" title={t("rename")} onClick={() => model.show({ type: "renameDraft", draft })}>
          {draft.name}
        </button>
      </h1>
      <p class="details">
        {formatDate(draft.id)} · {t("words_count", countWords(draft.text))}
      </p>
      <article dir="auto">{draft.text}</article>
    </main>
  );
}

function SubPage({ model, title, children }: { model: Model; title: Key; children: ComponentChildren }) {
  return (
    <main class="page sub">
      <header>
        <IconButton icon="back" label="back" className="round" onClick={() => model.back()} />
        <h2 class="grow">{t(title)}</h2>
      </header>
      {children}
    </main>
  );
}

export function SettingsScreen({ model }: { model: Model }) {
  const picker = useRef<HTMLInputElement>(null);
  const { storage } = model;
  const theme = THEMES.find(([it]) => it === model.theme)![1];
  const languageName = LANGUAGES.find((it) => it.tag === model.languageTag)?.name ?? t("system_default");
  return (
    <SubPage model={model} title="settings">
      <Card>
        <Setting title={t("theme")} value={t(theme)} onClick={() => model.show({ type: "theme" })} />
        <Setting title={t("language")} value={languageName} onClick={() => model.open({ type: "languages" })} />
      </Card>
      <Card>
        <Setting
          title={t("storage")} value={storage.type === "browser" ? t("storage_browser") : storage.name}
          onClick={() => model.open({ type: "storage" })}
        />
      </Card>
      <Card>
        <Setting title={t("export_all")} value={t("export_all_text")} onClick={() => void model.exportAll()} />
        <Setting title={t("import_all")} value={t("import_text")} onClick={() => picker.current!.click()} />
      </Card>
      <input
        ref={picker} type="file" accept=".zip,application/zip" hidden
        onChange={(event) => {
          const file = event.currentTarget.files?.[0];
          // Allows choosing the same file again.
          event.currentTarget.value = "";
          if (file !== undefined) {
            void model.importFile(file);
          }
        }}
      />
    </SubPage>
  );
}

export function StorageScreen({ model }: { model: Model }) {
  const { storage } = model;
  return (
    <SubPage model={model} title="storage">
      <FolderNotice model={model} />
      <Card>
        {storage.type === "browser" ? (
          <Setting title={t("storage_browser")} value={t("storage_browser_text")} />
        ) : (
          <>
            <Setting title={storage.name} value={t("storage_folder_text")} />
            <Setting title={t("storage_stop")} value={t("storage_stop_text")} onClick={() => void model.stopUsingFolder()} />
          </>
        )}
      </Card>
      <Card>
        {model.canUseFolders ? (
          <Setting title={t("backup_folder")} value={t("storage_folder_text")} onClick={() => void model.chooseFolder()} />
        ) : (
          <Setting title={t("backup_folder")} value={t("folder_unsupported")} />
        )}
      </Card>
    </SubPage>
  );
}

export function LanguagesScreen({ model }: { model: Model }) {
  return (
    <SubPage model={model} title="language">
      <Card>
        <Option label={t("system_default")} selected={model.languageTag === null} onClick={() => model.setLanguage(null)} />
      </Card>
      <Card>
        {LANGUAGES.map((it) => (
          <Option label={it.name} selected={it.tag === model.languageTag} onClick={() => model.setLanguage(it.tag)} />
        ))}
      </Card>
    </SubPage>
  );
}
