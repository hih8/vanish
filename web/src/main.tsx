import { render } from "preact";
import { useEffect, useState } from "preact/hooks";
import { Model } from "./model.ts";
import { Dialogs } from "./ui/dialogs.tsx";
import { Drawer } from "./ui/drawer.tsx";
import { PageScreen } from "./ui/page.tsx";
import {
  ErasedScreen, LanguagesScreen, ReaderScreen, SettingsScreen, StorageScreen,
} from "./ui/screens.tsx";

function App({ model }: { model: Model }) {
  const [, redraw] = useState(0);
  useEffect(() => model.subscribe(() => redraw((it) => it + 1)), []);
  const { screen } = model;
  // Never during a session, where a stray click could cost the text.
  const hasDrawer = model.drawerOpen && screen.type !== "writing" && screen.type !== "erased";
  return (
    <>
      <div class="app">
        {hasDrawer && (
          <>
            <Drawer model={model} />
            <div class="scrim" onClick={() => model.toggleDrawer(false)} />
          </>
        )}
        {/* Keeps the page in place when the first letter hides the drafts. */}
        {model.drawerOpen && screen.type === "writing" && <div class="drawer-space" />}
        <CurrentScreen model={model} />
      </div>
      <Dialogs model={model} />
      {model.toast !== null && (
        <div class="toast" role="status">
          {model.toast}
        </div>
      )}
    </>
  );
}

function CurrentScreen({ model }: { model: Model }) {
  const { screen } = model;
  switch (screen.type) {
    // One page for both, so the text field stays the same when the first letter starts the clock.
    case "setup":
    case "writing":
      return <PageScreen model={model} />;
    case "erased":
      return <ErasedScreen model={model} words={screen.words} />;
    case "reader":
      return <ReaderScreen model={model} draftId={screen.draftId} />;
    case "settings":
      return <SettingsScreen model={model} />;
    case "storage":
      return <StorageScreen model={model} />;
    case "languages":
      return <LanguagesScreen model={model} />;
  }
}

const model = new Model();
document.addEventListener("keydown", (event) => {
  if (event.key === "Escape" && !event.isComposing && model.dialog === null) {
    // The same key press would close a dialog that opens now.
    event.preventDefault();
    model.back();
  }
});
void model.init().then(() => {
  render(<App model={model} />, document.getElementById("root")!);
});

if (location.protocol === "https:" || location.hostname === "localhost") {
  const link = document.createElement("link");
  link.rel = "manifest";
  link.href = "manifest.webmanifest";
  document.head.append(link);
  // Keeps the page available without a connection.
  void navigator.serviceWorker?.register("sw.js").catch(() => undefined);
}
