// Temporary script: fetches Material Symbols Rounded (24px, FILL 0) path data
// from the google/material-design-icons repo and writes src/icons.json.
const names = process.argv.slice(2);
const out = {};
for (const name of names) {
  const url = `https://raw.githubusercontent.com/google/material-design-icons/master/symbols/web/${name}/materialsymbolsrounded/${name}_24px.svg`;
  const response = await fetch(url);
  if (!response.ok) { console.error(`SKIP ${name}: HTTP ${response.status}`); continue; }
  const svg = await response.text();
  const paths = [...svg.matchAll(/ d="([^"]+)"/g)].map((match) => match[1]);
  if (!paths.length) { console.error(`SKIP ${name}: no paths`); continue; }
  out[name] = paths;
  console.log(`OK ${name} (${paths.length} path)`);
}
const { writeFileSync } = await import('node:fs');
writeFileSync(new URL('../src/icons.json', import.meta.url), JSON.stringify(out));
