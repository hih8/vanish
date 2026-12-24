import { buildSync } from "esbuild";
import { spawnSync } from "node:child_process";
import { readdirSync } from "node:fs";

const files = readdirSync("test").filter((it) => it.endsWith(".test.ts"));
buildSync({
  entryPoints: files.map((it) => `test/${it}`), outdir: "build/test", bundle: true, platform: "node", format: "esm",
  outExtension: { ".js": ".mjs" }, external: ["node:*"],
});
const run = spawnSync("node", ["--test", ...files.map((it) => `build/test/${it.replace(".ts", ".mjs")}`)], { stdio: "inherit" });
process.exit(run.status ?? 1);
