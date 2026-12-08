// Служебный скрипт: догружает Material Symbols Rounded (24px, FILL 0) из репозитория
// google/material-design-icons и ДОНУЧАЕТ их в src/icons.json, не затирая существующие.
import { readFileSync, writeFileSync } from 'node:fs';
const requested = process.argv.slice(2);
const file = new URL('../src/icons.json', import.meta.url);
const out = JSON.parse(readFileSync(file, 'utf8'));
for (const name of requested) {
  if (out[name]) { console.log(`KEEP ${name}`); continue; }
  const url = `https://raw.githubusercontent.com/google/material-design-icons/master/symbols/web/${name}/materialsymbolsrounded/${name}_24px.svg`;
  const response = await fetch(url);
  if (!response.ok) { console.error(`SKIP ${name}: HTTP ${response.status}`); continue; }
  const svg = await response.text();
  const paths = [...svg.matchAll(/ d="([^"]+)"/g)].map((match) => match[1]);
  if (!paths.length) { console.error(`SKIP ${name}: no paths`); continue; }
  out[name] = paths;
  console.log(`OK ${name} (${paths.length} path)`);
}
writeFileSync(file, JSON.stringify(out, null, 1));
