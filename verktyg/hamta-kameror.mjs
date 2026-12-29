// Hämtar Trafikverkets lista över fartkameror (ATK-mätplatser) från Lastkajen.
//
// Kör:  node verktyg/hamta-kameror.mjs [mapp]      (standard: kameror-test)
// Inloggning från LASTKAJEN_USER och LASTKAJEN_PASSWORD (repots secrets).
//
// Resultat: ATK_matplats_GeoJSON.zip och ATK_matplats_CSV.zip i mappen, som de kommer från Trafikverket (CC0).
// Fältet "Vinkel" = vad kameran är riktad mot, medsols grader från norr.

import { mkdirSync, writeFileSync } from "node:fs";
import { join } from "node:path";

const BASE = "https://lastkajen.trafikverket.se/api";
const PAKET_ID = 10139; // "ATK"
const FILER = ["ATK_matplats_GeoJSON.zip", "ATK_matplats_CSV.zip"];
const ut = process.argv[2] ?? "kameror-test";
const user = (process.env.LASTKAJEN_USER ?? "").trim();
const pass = process.env.LASTKAJEN_PASSWORD ?? "";
if (!user || !pass) { console.error("LASTKAJEN_USER/LASTKAJEN_PASSWORD saknas"); process.exit(1); }

const inlogg = await fetch(`${BASE}/Identity/Login`, {
  method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify({ UserName: user, Password: pass }),
});
// Skriv aldrig ut svaret, det kan innehålla känsligt.
if (!inlogg.ok) throw new Error(`Inloggningen till Lastkajen misslyckades (HTTP ${inlogg.status}).`);
const headers = { Authorization: `Bearer ${(await inlogg.json()).access_token}` };

mkdirSync(ut, { recursive: true });
for (const namn of FILER) {
  const t = await fetch(`${BASE}/file/GetDataPackageDownloadToken?id=${PAKET_ID}&fileName=${encodeURIComponent(namn)}`, { headers });
  if (!t.ok) throw new Error(`${namn}: ingen nedladdningslänk (HTTP ${t.status})`);
  const f = await fetch(`${BASE}/File/GetDataPackageFile?token=${encodeURIComponent(String(await t.json()))}`);
  if (!f.ok) throw new Error(`${namn}: HTTP ${f.status}`);
  const b = Buffer.from(await f.arrayBuffer());
  if (b.subarray(0, 2).toString() !== "PK") throw new Error(`${namn}: inte en zip-fil`);
  writeFileSync(join(ut, namn), b);
  console.log(`${namn}: ${(b.length / 1024).toFixed(1)} kB`);
}
