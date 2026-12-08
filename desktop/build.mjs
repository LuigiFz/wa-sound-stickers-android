// node desktop/build.mjs → copia sender.js de la app y empaqueta la extensión para la web.
import { copyFileSync, readFileSync, rmSync } from "node:fs";
import { execFileSync } from "node:child_process";
import { fileURLToPath } from "node:url";
import { dirname, join } from "node:path";

const here = dirname(fileURLToPath(import.meta.url));
const ext = join(here, "sound-stickers");
const out = join(here, "..", "docs", "assets", "sound-stickers-extension.zip");

// Un solo enviador para Android y ordenador: la extensión usa una copia exacta del de la app.
copyFileSync(join(here, "..", "app", "src", "main", "assets", "sender", "sender.js"), join(ext, "sender.js"));

const version = JSON.parse(readFileSync(join(ext, "manifest.json"), "utf8")).version;
rmSync(out, { force: true });
// bsdtar crea .zip con -a. En Windows se usa el del sistema: el de Git Bash es GNU tar y no hace zip.
const tar = process.platform === "win32" ? join(process.env.SystemRoot || "C:\\Windows", "System32", "tar.exe") : "bsdtar";
// La carpeta dentro del zip se llama «sound-stickers»: es la que se elige en «Cargar descomprimida».
execFileSync(tar, ["-a", "-c", "-f", out, "-C", here, "sound-stickers"], { stdio: "inherit" });
console.log(`Extensión ${version} → ${out}`);
