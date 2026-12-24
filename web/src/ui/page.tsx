import { useEffect, useRef, useState } from "preact/hooks";
import { t } from "../i18n.ts";
import type { Model } from "../model.ts";
import { draftTitle } from "../names.ts";
import { canShare, share } from "./dialogs.tsx";
import { FolderNotice } from "./drawer.tsx";
import { goalText } from "./goal.tsx";
import { Icon, IconButton } from "./parts.tsx";

/** The start screen. A click on the page opens it for writing, and the first letter starts the clock. */
export function PageScreen({ model }: { model: Model }) {
  const field = useRef<HTMLTextAreaElement>(null);
  const [hasFocus, setHasFocus] = useState(false);
  const { engine, canWrite, nextSession } = model;
  const isLive = engine !== null;
  const isDone = engine?.status === "completed";
  const isHidden = engine?.status === "writing" && engine.config.hardcore;
  const danger = engine?.danger(performance.now()) ?? 0;

  useEffect(() => {
    // On phones this would open the keyboard before anyone asked for it.
    if (model.dialog === null && canWrite && (isLive || hasMouse())) {
      // When a dialog closes, the browser may hand the focus back without accepting any typing,
      // until the field loses it once more.
      field.current!.blur();
      field.current!.focus();
    }
  }, [model.dialog === null, canWrite, model.screen.type === "setup" ? model.screen : null]);
  useEffect(() => {
    if (!isLive) {
      field.current!.value = "";
      return;
    }
    let lock: WakeLockSentinel | undefined;
    let isOver = false;
    // Refused on low battery, for example. The session works without it.
    navigator.wakeLock?.request("screen").then((it) => (isOver ? void it.release() : (lock = it)), () => undefined);
    return () => {
      isOver = true;
      void lock?.release();
    };
  }, [isLive]);

  const onInput = (event: InputEvent) => {
    const element = field.current!;
    const text = model.onInput(element.value);
    if (element.value !== text) {
      element.value = text;
    }
    // Moving the cursor would interrupt input methods that build a character from several keys.
    if (model.engine?.config.hardcore && model.engine.status === "writing" && !event.isComposing) {
      element.setSelectionRange(text.length, text.length);
    }
  };
  const refuse = (event: Event) => isHidden && event.preventDefault();
  return (
    <main class="writing">
      {isLive && (
        <div key="progress" class="progress" role="progressbar" aria-valuenow={Math.round(engine.progress() * 100)}>
          <div style={{ width: `${engine.progress() * 100}%` }} />
        </div>
      )}
      {isLive ? (
        <header key="status">
          <IconButton icon="back" label="back" className="round" onClick={() => model.back()} />
          <span class={`grow ${model.saveState === "failed" && isDone ? "danger" : ""}`} role={isDone ? "status" : undefined}>
            {statusLine(model)}
          </span>
          <span>{t("words_count", engine.wordCount)}</span>
        </header>
      ) : (
        <header key="menu">
          <IconButton icon="sidebar" label="saved_drafts" className="round" onClick={() => model.toggleDrawer()} />
          <IconButton icon="settings" label="settings" className="round" onClick={() => model.open({ type: "settings" })} />
        </header>
      )}
      {isDone && <DoneBar key="done" model={model} />}
      {!canWrite && <FolderNotice key="folder" model={model} />}
      {!isLive && model.needsExport && (
        <button key="export" type="button" class="notice" onClick={() => model.open({ type: "storage" })}>
          {t("storage_browser_text")}
        </button>
      )}
      {!isLive && (
        <h1 key="title">
          {t("start_writing")}
          {/* The real cursor takes over once the page has the focus. */}
          {!hasFocus && <i />}
        </h1>
      )}
      <div key="paper" class="sheet-of-paper">
        {!isLive && <p class="intro" id="intro">{t("intro")}</p>}
        <textarea
          key="field" ref={field} class={isHidden ? "hidden" : ""} dir="auto" readOnly={!canWrite && !isLive}
          aria-label={t("start_writing")} aria-describedby={isLive ? undefined : "intro"} spellcheck={!isHidden} autoComplete="off"
          style={{ opacity: 1 - danger * 0.9, "--danger": `${danger * 100}%` }}
          onInput={onInput} onCopy={refuse} onCut={refuse} onFocus={() => setHasFocus(true)} onBlur={() => setHasFocus(false)}
          onClick={() => (canWrite ? model.openPage() : void model.askToWrite())}
          placeholder={isLive ? t("placeholder") : undefined}
        />
      </div>
      {!isLive && (
        <div key="controls" class="controls">
          <span>{t(nextSession.hardcore ? "hardcore_description" : "placeholder")}</span>
          <div class="pills">
            <button type="button" class="pill-button" aria-haspopup="dialog" onClick={() => model.show({ type: "goal" })}>
              {goalText(nextSession.goal)}
              <Icon name="expand" className="small" />
            </button>
            <button
              type="button" class="pill-button" role="switch" aria-checked={nextSession.hardcore}
              onClick={(event) => {
                model.changeNextSession({ hardcore: !nextSession.hardcore });
                // After a mouse click, typing should go to the page. Keyboard users stay where they are.
                if (event.detail > 0 && hasMouse()) {
                  field.current!.focus();
                }
              }}
            >
              {t("hardcore")}
            </button>
          </div>
        </div>
      )}
    </main>
  );
}

function hasMouse(): boolean {
  return matchMedia("(pointer: fine)").matches;
}

function DoneBar({ model }: { model: Model }) {
  const { text } = model.engine!;
  return (
    <div class="buttons start">
      <button type="button" class="text-button" onClick={() => void model.leaveSession()}>
        {t("done")}
      </button>
      <button type="button" class="text-button" onClick={() => void model.copy(text)}>
        {t("copy")}
      </button>
      {canShare() && (
        <button type="button" class="text-button" onClick={() => share(text)}>
          {t("share")}
        </button>
      )}
      <button type="button" class="text-button" onClick={() => model.exportDraft({ name: draftTitle(text) || t("new_draft"), text })}>
        {t("export_file")}
      </button>
    </div>
  );
}

function statusLine(model: Model): string {
  const engine = model.engine!;
  if (engine.status === "completed") {
    return t(({ saved: "goal_reached", saving: "saving", failed: "save_failed" } as const)[model.saveState]);
  }
  const { goal } = engine.config;
  if (goal.type === "words") {
    return t("goal_words", goal.count);
  }
  const left = Math.floor(Math.max(0, goal.minutes * 60_000 - engine.elapsedMs + 999) / 1000);
  return t("time_left", `${Math.floor(left / 60)}:${String(left % 60).padStart(2, "0")}`);
}
