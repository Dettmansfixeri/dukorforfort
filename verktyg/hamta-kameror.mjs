// Hämtar Trafikverkets lista över fartkameror (ATK-mätplatser, CC0) från Lastkajen
// och gör om den till appens format: data/kameror.txt
//
// Kör:  node verktyg/hamta-kameror.mjs                (inloggning: LASTKAJEN_USER och LASTKAJEN_PASSWORD)
//       node verktyg/hamta-kameror.mjs ATK_matplats.csv    (gör om en redan hämtad fil, ingen inloggning)
//
// Formatet: första raden "DKFK1;antal", sedan en rad per kamera: öst;nord;vinkel (SWEREF 99 TM, meter).
// Vinkeln är dit kameran tittar, alltså MOT bilarna den mäter (grader medsols från norr). Kontrollerat 2026-12-29
// mot vägarna i ISA-datan: 98 % av kamerorna står då på höger sida för dem de mäter.

import { mkdirSync, mkdtempSync, readFileSync, writeFileSync } from "node:fs";
import { execFileSync } from "node:child_process";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { fileURLToPath } from "node:url";

const BASE = "https://lastkajen.trafikverket.se/api";
const PAKET_ID = 10139; // "ATK"
const FIL = "ATK_matplats_CSV.zip";
const UT = fileURLToPath(new URL("../data/", import.meta.url));
/** Färre än så: något är fel med listan, behåll den gamla. (2 826 kameror i december 2026.) */
const MINST = 1500;

async function hamta() {
  const user = (process.env.LASTKAJEN_USER ?? "").trim();
  const pass = process.env.LASTKAJEN_PASSWORD ?? "";
  if (!user || !pass) throw new Error("LASTKAJEN_USER/LASTKAJEN_PASSWORD saknas");
  const inlogg = await fetch(`${BASE}/Identity/Login`, {
    method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify({ UserName: user, Password: pass }),
  });
  // Skriv aldrig ut svaret, det kan innehålla känsligt.
  if (!inlogg.ok) throw new Error(`Inloggningen till Lastkajen misslyckades (HTTP ${inlogg.status}).`);
  const headers = { Authorization: `Bearer ${(await inlogg.json()).access_token}` };
  const t = await fetch(`${BASE}/file/GetDataPackageDownloadToken?id=${PAKET_ID}&fileName=${encodeURIComponent(FIL)}`, { headers });
  if (!t.ok) throw new Error(`${FIL}: ingen nedladdningslänk (HTTP ${t.status})`);
  const f = await fetch(`${BASE}/File/GetDataPackageFile?token=${encodeURIComponent(String(await t.json()))}`);
  if (!f.ok) throw new Error(`${FIL}: HTTP ${f.status}`);
  const mapp = mkdtempSync(join(tmpdir(), "atk-"));
  const zip = join(mapp, FIL);
  writeFileSync(zip, Buffer.from(await f.arrayBuffer()));
  if (process.platform === "win32") execFileSync("tar", ["-xf", zip, "-C", mapp]);
  else execFileSync("unzip", ["-o", "-q", zip, "-d", mapp]);
  return join(mapp, "ATK_matplats.csv");
}

const csv = readFileSync(process.argv[2] ?? await hamta(), "utf8").replace(/^\uFEFF/, "").trim().split(/\r?\n/);
const kolumner = csv[0].split(";").map((k) => k.trim().toLowerCase());
const [iE, iN, iV] = ["easting", "northing", "vinkel"].map((k) => {
  const i = kolumner.indexOf(k);
  if (i < 0) throw new Error(`Kolumnen "${k}" saknas. Finns: ${kolumner.join(", ")}`);
  return i;
});
const rader = [];
let trasiga = 0;
for (const rad of csv.slice(1)) {
  const v = rad.split(";");
  const tal = (i) => (v[i] ?? "").trim() === "" ? NaN : Math.round(Number(v[i].replace(",", ".")));
  const [e, n, vinkel] = [tal(iE), tal(iN), tal(iV)];
  if (e > 200000 && e < 1000000 && n > 6000000 && n < 7800000 && vinkel >= 0 && vinkel <= 360) rader.push(`${e};${n};${vinkel % 360}`);
  else trasiga++;
}
if (rader.length < MINST) throw new Error(`Bara ${rader.length} kameror (${trasiga} trasiga rader) – använder inte listan.`);
mkdirSync(UT, { recursive: true });
writeFileSync(join(UT, "kameror.txt"), `DKFK1;${rader.length}\n${rader.join("\n")}\n`);
console.log(`${rader.length} kameror sparade, ${trasiga} trasiga rader hoppades över.`);
