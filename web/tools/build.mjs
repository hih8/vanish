// Builds one HTML file with everything inside, which works by double-click and on any web server.
import { build } from "esbuild";
import { createHash } from "node:crypto";
import { mkdirSync, readFileSync, writeFileSync } from "node:fs";

const { version } = JSON.parse(readFileSync("package.json", "utf8"));
const common = { bundle: true, minify: true, write: false, target: ["chrome111", "firefox121", "safari16.4"] };
const script = await build({ ...common, entryPoints: ["src/main.tsx"], format: "iife", jsx: "automatic", jsxImportSource: "preact", charset: "utf8" });
const style = await build({ ...common, entryPoints: ["src/style.css"] });
const js = script.outputFiles[0].text.replaceAll("</script", "<\\/script").trim();
const css = style.outputFiles[0].text.trim();
const icon =
  '<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 108 108"><rect width="108" height="108" rx="24" fill="#d13b2e"/>' +
  '<g fill="#fff"><path d="M24 34h60v9H24z"/><path opacity=".6" d="M24 52h46v9H24z"/><path opacity=".3" d="M24 70h30v9H24z"/></g></svg>';
// Only this script may run, and it cannot connect to other servers.
const policy = [
  "default-src 'none'", `script-src 'sha256-${createHash("sha256").update(js).digest("base64")}'`, "style-src 'unsafe-inline'",
  "img-src data: 'self'", "connect-src 'self'", "manifest-src 'self'", "worker-src 'self'", "base-uri 'none'", "form-action 'none'",
].join("; ");
const html = `<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta http-equiv="Content-Security-Policy" content="${policy}">
<meta name="viewport" content="width=device-width, initial-scale=1, interactive-widget=resizes-content">
<title>Vanish</title>
<link rel="icon" href="data:image/svg+xml,${encodeURIComponent(icon)}">
<style>${css}</style>
</head>
<body>
<div id="root"></div>
<script>${js}</script>
</body>
</html>
`;
const hash = createHash("sha256").update(html).digest("hex").slice(0, 12);
mkdirSync("../docs", { recursive: true });
writeFileSync("../docs/index.html", html);
writeFileSync("../docs/icon.svg", icon);
writeFileSync(
  "../docs/manifest.webmanifest",
  JSON.stringify({
    name: "Vanish", short_name: "Vanish", start_url: "./", display: "standalone", background_color: "#faf8f5", theme_color: "#faf8f5",
    icons: [{ src: "icon.svg", sizes: "any", type: "image/svg+xml", purpose: "any" }],
  }),
);
writeFileSync(
  "../docs/sw.js",
  `// Uses the newest version when online, and the last one seen otherwise.
const CACHE = "vanish-${hash}";
self.addEventListener("install", (event) => {
  event.waitUntil(caches.open(CACHE).then((cache) => cache.addAll(["./", "icon.svg", "manifest.webmanifest"])).then(() => self.skipWaiting()));
});
self.addEventListener("activate", (event) => {
  const old = (names) => names.filter((name) => name.startsWith("vanish-") && name !== CACHE);
  event.waitUntil(caches.keys().then((names) => Promise.all(old(names).map((name) => caches.delete(name)))).then(() => self.clients.claim()));
});
self.addEventListener("fetch", (event) => {
  if (event.request.method === "GET" && new URL(event.request.url).origin === location.origin) {
    event.respondWith(fetch(event.request).catch(() => caches.match(event.request, { ignoreSearch: true })));
  }
});
`,
);
console.log(`Vanish ${version}: ${Math.round(html.length / 1024)} KB`);
