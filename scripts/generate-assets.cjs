/* Export the approved vector artwork into the app's launcher icon and TV banner. */
const fs = require('node:fs');
const path = require('node:path');
const assert = require('node:assert/strict');
const root = path.resolve(__dirname, '..');
const sharp = require(path.join(root, '.local/artwork/node_modules/sharp'));
const source = fs.readFileSync(path.join(root, 'design/icon/bookworms.svg'), 'utf8');
const body = source.slice(source.indexOf('>') + 1, source.lastIndexOf('</svg>'));
const artwork = body
  .replace(/<title\b[^>]*>[\s\S]*?<\/title>/g, '')
  .replace(/<desc\b[^>]*>[\s\S]*?<\/desc>/g, '')
  .replace(/<g id="background"[^>]*>[\s\S]*?<\/g>/, '');
assert(artwork.includes('id="worms"') && artwork.includes('id="book"'));
assert(!artwork.includes('id="background"'));
const cream = '#F7EEDB';
const plum = '#50344D';
function svg(content, width, height, title) {
  return `<svg xmlns="http://www.w3.org/2000/svg" width="${width}" height="${height}" viewBox="0 0 ${width} ${height}" role="img" aria-labelledby="asset-title">\n<title id="asset-title">${title}</title>\n${content}\n</svg>\n`;
}
function background(width, height) {
  return `<rect width="${width}" height="${height}" fill="${cream}"/>`;
}

async function exportPng(xml, output, alpha) {
  const destination = path.join(root, output);
  fs.mkdirSync(path.dirname(destination), { recursive: true });
  let pipeline = sharp(Buffer.from(xml));
  pipeline = alpha ? pipeline.ensureAlpha() : pipeline.flatten({ background: cream }).removeAlpha();
  await pipeline.withIccProfile('srgb').png({ compressionLevel: 9, palette: false }).toFile(destination);
}

async function main() {
  const banner = svg(`${background(1280, 720)}<g transform="translate(220 -14) scale(1.05)">${artwork}</g>
<text x="640" y="570" text-anchor="middle" font-family="sans-serif" font-size="100" font-weight="bold" fill="${plum}">Bookworms</text>`,
    1280, 720, 'Bookworms for Android TV');
  const foreground = svg(`<g transform="translate(-76 50) scale(.83)">${artwork}</g>`,
    512, 512, 'Bookworms adaptive icon foreground');
  await exportPng(foreground, 'app/src/main/res/drawable-nodpi/launcher_foreground.png', true);
  await exportPng(banner, 'app/src/main/res/drawable-nodpi/tv_banner.png', false);
}
main().catch(error => { console.error(error.message); process.exitCode = 1; });
