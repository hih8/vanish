// Drives the built page in a real browser, both opened as a file and from a web server.
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { createServer } from "node:http";
import { createRequire } from "node:module";

const { chromium } = createRequire(import.meta.url)("playwright");
const root = new URL("..", import.meta.url).pathname;
const fileUrl = `file://${root}../docs/index.html`;
const types = { html: "text/html", js: "text/javascript", svg: "image/svg+xml", webmanifest: "application/manifest+json" };
const server = createServer((request, response) => {
  const name = request.url === "/" ? "index.html" : request.url.slice(1);
  try {
    const content = readFileSync(`${root}../docs/${name}`);
    response.writeHead(200, { "content-type": types[name.split(".").pop()] }).end(content);
  } catch {
    response.writeHead(404).end();
  }
});
await new Promise((resolve) => server.listen(0, "127.0.0.1", resolve));
const webUrl = `http://localhost:${server.address().port}/`;

/** Stands in for the folder dialog, which tests cannot click. The folder itself behaves like a real one. */
function fakePicker() {
  window.showDirectoryPicker = async () => (await navigator.storage.getDirectory()).getDirectoryHandle("Documents", { create: true });
  const state = () => localStorage.getItem("test-permission") ?? "granted";
  FileSystemHandle.prototype.queryPermission = async () => state();
  FileSystemHandle.prototype.requestPermission = async () => {
    localStorage.setItem("test-permission", localStorage.getItem("test-answer") ?? "granted");
    return state();
  };
}

const button = (page, name) => page.getByRole("button", { name, exact: true });

/** A click is not needed, because the page has the focus on computers. */
const ready = (page) => page.locator("textarea:focus").waitFor();

async function write(page, text) {
  await page.locator(".pill-button").first().click();
  if ((await page.locator("dialog form").count()) === 0) {
    await button(page, "Custom").last().click();
  }
  await page.locator("dialog input").fill(String(text.split(" ").length));
  await page.keyboard.press("Enter");
  await page.locator("dialog").waitFor({ state: "detached" });
  await ready(page);
  await page.keyboard.type(text);
  await page.getByText("Goal reached. Draft saved.").waitFor();
}

async function finish(page, text) {
  await write(page, text);
  await button(page, "Done").click();
  await page.locator(".controls").waitFor();
}

async function menu(page, row, item) {
  await page.locator(".row", { hasText: row }).click({ button: "right" });
  await page.locator("dialog .line", { hasText: item }).click();
}

async function newFolder(page, name) {
  await button(page, "New folder").click();
  await page.locator("dialog input").fill(name);
  await button(page, "Save").click();
  await page.locator(".folder", { hasText: name }).waitFor();
}

const files = (page) =>
  page.evaluate(async () => {
    const found = {};
    const walk = async (dir, prefix) => {
      for await (const [name, handle] of dir.entries()) {
        if (handle.kind === "directory") {
          await walk(handle, `${prefix}${name}/`);
        } else {
          found[prefix + name] = await (await handle.getFile()).text();
        }
      }
    };
    await walk(await navigator.storage.getDirectory(), "");
    return found;
  });

const useFolder = async (page) => {
  await button(page, "Settings").click();
  await page.getByText("Storage location").click();
  await page.getByText("Choose a folder").click();
  await page.getByText("Stop using this folder").waitFor();
};

const tests = {
  "a finished draft is saved, readable, and there after a reload": async (page) => {
    await page.goto(fileUrl);
    await finish(page, "Dear diary, today was long");
    await page.reload();
    await page.getByText("Dear diary, today was").click();
    assert.equal(await page.locator("article").textContent(), "Dear diary, today was long");
    await page.locator("h1 button").click();
    await page.locator("dialog input").fill("My day");
    await page.keyboard.press("Enter");
    await page.locator(".row", { hasText: "My day" }).waitFor();
    await menu(page, "My day", "Delete");
    await button(page, "Delete").click();
    await page.getByText("No drafts yet").waitFor();
  },
  "stopping erases everything and saves nothing": async (page) => {
    await page.goto(fileUrl);
    await ready(page);
    await page.keyboard.type("Doomed text");
    await page.waitForTimeout(3_500);
    assert.ok(Number(await page.locator("textarea").evaluate((it) => it.style.opacity)) < 0.7);
    await page.locator(".erased").waitFor({ timeout: 4_000 });
    assert.match(await page.locator(".erased p").textContent(), /2/);
    await page.locator(".erased button").click();
    await page.getByText("No drafts yet").waitFor();
  },
  "a click opens the page, and the clock waits": async (page) => {
    await page.goto(fileUrl);
    await page.locator("textarea").click();
    await page.getByText("5:00 left").waitFor();
    await page.waitForTimeout(5_200);
    await page.getByText("5:00 left").waitFor();
    await page.keyboard.press("Escape");
    await page.locator(".controls").waitFor();
    await page.locator("textarea").click();
    await page.keyboard.type("Go");
    await page.getByText("Words: 1").waitFor();
  },
  "leaving a running session asks first": async (page) => {
    await page.goto(fileUrl);
    await ready(page);
    await page.keyboard.type("Some words");
    await page.keyboard.press("Escape");
    await button(page, "Keep writing").click();
    await page.waitForTimeout(100);
    await page.keyboard.type(" more");
    assert.equal(await page.locator("textarea").inputValue(), "Some words more");
    await button(page, "Back").click();
    await page.locator("dialog .buttons button").last().click();
    await page.locator(".controls").waitFor();
  },
  "deleting an accidental letter stops the clock, and choices are remembered": async (page) => {
    await page.goto(fileUrl);
    await page.locator(".pill-button").first().click();
    await button(page, "20 min").click();
    await ready(page);
    await page.keyboard.type("a");
    await page.getByText("20:00 left").waitFor();
    await page.keyboard.press("Backspace");
    await page.waitForTimeout(5_200);
    await page.getByText("20:00 left").waitFor();
    await page.keyboard.type("Fast typing loses nothing");
    assert.equal(await page.locator("textarea").inputValue(), "Fast typing loses nothing");
    await page.reload();
    await page.locator(".pill-button", { hasText: "20 min" }).waitFor();
    assert.equal(await page.locator("textarea").inputValue(), "");
  },
  "hardcore hides the text and locks finished words": async (page) => {
    await page.goto(fileUrl);
    await page.getByRole("switch").click();
    await ready(page);
    await page.keyboard.type("one two th");
    for (let i = 0; i < 6; i++) {
      await page.keyboard.press("Backspace");
    }
    assert.equal(await page.locator("textarea").inputValue(), "one two");
    assert.match(await page.locator("textarea").evaluate((it) => getComputedStyle(it).filter), /blur/);
  },
  "folders can be filled by dragging and by the move menu": async (page) => {
    await page.goto(fileUrl);
    await finish(page, "First text here");
    await finish(page, "Second text here");
    await newFolder(page, "Leo");
    await page.locator(".row.draft", { hasText: "First" }).dragTo(page.locator(".folder", { hasText: "Leo" }));
    await page.locator(".folder .draft", { hasText: "First" }).waitFor();
    await menu(page, "Second", "Move");
    await page.locator(".search input").fill("le");
    await page.keyboard.press("Enter");
    await page.locator(".folder .draft", { hasText: "Second" }).waitFor();
    await page.locator(".row.draft", { hasText: "First" }).dragTo(page.locator(".tree"), { targetPosition: { x: 100, y: 400 } });
    await page.locator(".tree > .draft", { hasText: "First" }).waitFor();
  },
  "a password hides a folder until it is typed, and again when the tab is hidden": async (page) => {
    await page.goto(fileUrl);
    await finish(page, "Secret cookie plan");
    await newFolder(page, "Leo");
    await menu(page, "Secret", "Move");
    await page.locator("dialog .line", { hasText: "Leo" }).click();
    await menu(page, "Leo", "Lock with password");
    await page.locator("dialog input").nth(0).fill("geheim");
    await page.locator("dialog input").nth(1).fill("geheim");
    await page.keyboard.press("Enter");
    await page.locator("dialog").waitFor({ state: "detached" });
    assert.equal(await page.getByText("Secret").count(), 0);
    const unlock = async (password) => {
      await page.locator(".row .name", { hasText: "Leo" }).click();
      await page.locator("dialog input").fill(password);
      await page.keyboard.press("Enter");
    };
    await unlock("wrong");
    await page.locator("dialog [role=alert]").waitFor();
    await page.locator("dialog input").fill("geheim");
    await page.keyboard.press("Enter");
    await page.getByText("Secret cookie plan").click();
    await page.locator("article").waitFor();
    await page.evaluate(() => {
      Object.defineProperty(document, "hidden", { value: true, configurable: true });
      document.dispatchEvent(new Event("visibilitychange"));
    });
    await page.locator("article").waitFor({ state: "detached" });
    assert.equal(await page.getByText("Secret").count(), 0);
  },
  "drafts move into a folder and live there as files": async (page) => {
    await page.addInitScript(fakePicker);
    await page.goto(webUrl);
    await finish(page, "From the browser");
    await useFolder(page);
    await page.locator("dialog button").click();
    assert.equal((await files(page))["Documents/From the browser.txt"], "From the browser");
    await button(page, "Back").click();
    await button(page, "Back").click();
    await finish(page, "Straight to disk");
    await newFolder(page, "Leo");
    await menu(page, "From the browser", "Move");
    await page.locator("dialog .line", { hasText: "Leo" }).click();
    await page.locator(".folder .draft").waitFor();
    await menu(page, "Leo", "Rename");
    await page.locator("dialog input").fill("leo");
    await button(page, "Save").click();
    await page.locator(".row strong", { hasText: /^leo$/ }).waitFor();
    const paths = Object.keys(await files(page)).sort();
    assert.deepEqual(paths, ["Documents/Straight to disk.txt", "Documents/leo/From the browser.txt", "Documents/vanish-index.json"]);

    await page.evaluate(async () => {
      const documents = await (await navigator.storage.getDirectory()).getDirectoryHandle("Documents");
      const stream = await (await documents.getFileHandle("Added outside.txt", { create: true })).createWritable();
      await stream.write("Hello from Notepad");
      await stream.close();
      window.dispatchEvent(new Event("focus"));
    });
    await page.getByText("Added outside").click();
    assert.equal(await page.locator("article").textContent(), "Hello from Notepad");
  },
  "after a restart the folder is opened with one click": async (page) => {
    await page.addInitScript(fakePicker);
    await page.goto(webUrl);
    await useFolder(page);
    await button(page, "Back").click();
    await button(page, "Back").click();
    await finish(page, "Still here tomorrow");
    await page.evaluate(() => localStorage.setItem("test-permission", "prompt"));
    await page.reload();
    await page.locator("main .notice button").click();
    await page.locator(".row", { hasText: "Still here tomorrow" }).waitFor();
    await page.evaluate(() => {
      localStorage.setItem("test-permission", "prompt");
      localStorage.setItem("test-answer", "denied");
    });
    await page.reload();
    await page.locator("textarea").click();
    await page.locator(".toast").waitFor();
    await page.keyboard.type("Not possible");
    assert.equal(await page.locator("textarea").inputValue(), "");
  },
  "a text that cannot be saved stays on the screen": async (page) => {
    await page.addInitScript(fakePicker);
    await page.goto(webUrl);
    await useFolder(page);
    await button(page, "Back").click();
    await button(page, "Back").click();
    await page.evaluate(() => {
      window.realWritable = FileSystemFileHandle.prototype.createWritable;
      FileSystemFileHandle.prototype.createWritable = () => Promise.reject(new DOMException("Full", "QuotaExceededError"));
    });
    await page.locator(".pill-button").first().click();
    await button(page, "Custom").last().click();
    await page.locator("dialog input").fill("2");
    await page.keyboard.press("Enter");
    await ready(page);
    await page.keyboard.type("Keep me");
    await page.getByText("Could not save").waitFor();
    await button(page, "Done").click();
    await page.waitForTimeout(300);
    assert.equal(await page.locator("textarea").inputValue(), "Keep me");
    await page.evaluate(() => (FileSystemFileHandle.prototype.createWritable = window.realWritable));
    await button(page, "Done").click();
    await page.locator(".row", { hasText: "Keep me" }).waitFor();
  },
  "other files in a chosen folder are left alone": async (page) => {
    await page.addInitScript(fakePicker);
    await page.goto(webUrl);
    await page.evaluate(async () => {
      const documents = await window.showDirectoryPicker();
      await documents.getFileHandle("taxes.txt", { create: true });
    });
    await useFolder(page);
    await button(page, "Back").click();
    await button(page, "Back").click();
    await finish(page, "My own text");
    assert.equal(await page.getByText("taxes").count(), 0);
    assert.equal((await files(page))["Documents/Vanish/My own text.txt"], "My own text");
  },
  "an export can be imported, also one from the Android app": async (page) => {
    await page.goto(fileUrl);
    await finish(page, "Export me please");
    await button(page, "Settings").click();
    const [download] = await Promise.all([page.waitForEvent("download"), page.getByText("Export everything").click()]);
    assert.match(download.suggestedFilename(), /^Vanish \d{4}-\d\d-\d\d\.zip$/);
    const load = async (path) => {
      await page.locator("input[type=file]").setInputFiles(path);
      await page.locator("dialog h2", { hasText: "Import finished" }).waitFor();
      const text = await page.locator("dialog").textContent();
      await page.locator("dialog button").click();
      return text;
    };
    assert.match(await load(await download.path()), /1/);
    assert.equal(await page.locator(".row.draft").count(), 1);
    await load(`${root}test/samples/android-backup.zip`);
    await page.getByText("Top draft here").waitFor();
    await page.locator("input[type=file]").setInputFiles(`${root}package.json`);
    await page.locator("dialog h2", { hasText: "Import" }).waitFor();
    assert.equal(await page.locator("dialog h2", { hasText: "finished" }).count(), 0);
  },
  "language, direction and theme can be changed and are remembered": async (page) => {
    await page.goto(fileUrl);
    await button(page, "Settings").click();
    await page.getByText("Language", { exact: true }).click();
    await page.getByRole("radio", { name: "العربية" }).click();
    assert.equal(await page.locator("html").getAttribute("dir"), "rtl");
    await page.getByRole("radio", { name: "Deutsch" }).click();
    await button(page, "Zurück").click();
    await page.locator(".setting").first().click();
    await page.locator("dialog [role=radio]").nth(2).click();
    assert.equal(await page.locator("body").evaluate((it) => getComputedStyle(it).backgroundColor), "rgb(20, 19, 19)");
    await page.reload();
    await page.locator("h1").waitFor();
    assert.equal(await page.locator("html").getAttribute("lang"), "de");
    assert.equal(await page.locator("html").getAttribute("data-theme"), "dark");
  },
  "it opens without a connection after the first visit": async (page, context) => {
    await page.goto(webUrl);
    await page.evaluate(() => navigator.serviceWorker.ready);
    await context.setOffline(true);
    await page.reload();
    await page.locator(".controls").waitFor();
  },
};

const browser = await chromium.launch();
const wanted = Object.entries(tests).filter(([name]) => name.includes(process.argv[2] ?? ""));
let failed = 0;
const queue = [...wanted];
const worker = async () => {
  for (let next = queue.shift(); next !== undefined; next = queue.shift()) {
    const [name, run] = next;
    const context = await browser.newContext({ viewport: { width: 1200, height: 760 }, locale: "en-US" });
    context.setDefaultTimeout(8_000);
    const page = await context.newPage();
    const errors = [];
    page.on("pageerror", (error) => errors.push(error.message));
    page.on("dialog", (dialog) => void dialog.accept());
    try {
      await run(page, context);
      assert.deepEqual(errors, []);
      console.log(`ok     ${name}`);
    } catch (error) {
      failed++;
      const shown = await page.locator("body").innerText().catch(() => "");
      console.log(`FAILED ${name}\n${error.message.slice(0, 600)}\nOn the page: ${shown.replace(/\s+/g, " ").slice(0, 400)}\n${errors.join("\n")}`);
    }
    await context.close();
  }
};
await Promise.all([worker(), worker(), worker(), worker()]);
await browser.close();
server.close();
console.log(`${wanted.length - failed} of ${wanted.length} passed`);
process.exit(failed === 0 ? 0 : 1);
