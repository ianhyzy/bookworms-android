/* Export the approved vector artwork into independent Android and Play assets. */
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
const args = process.argv.slice(2);
assert(args.every(arg => arg === '--store-only'), 'Only --store-only is supported.');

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
  return sharp(destination).metadata();
}

async function main() {
  fs.mkdirSync(path.join(root, 'design/play'), { recursive: true });
  // The complete drawing remains inside Play's corner mask; the background fills the square.
  const icon = svg(`${background(512, 512)}<g transform="translate(-144 5)">${artwork}</g>`,
    512, 512, 'Bookworms: two pink worms reading a purple book');
  const feature = svg(`${background(1024, 500)}<g transform="translate(-40 14) scale(.90)">${artwork}</g>
<text x="748" y="227" text-anchor="middle" font-family="sans-serif" font-size="58" font-weight="bold" fill="${plum}">Bookworms</text>
<text x="748" y="282" text-anchor="middle" font-family="sans-serif" font-size="24" fill="${plum}">Your reading, on the big screen.</text>`,
    1024, 500, 'Bookworms: your reading, on the big screen');
  const banner = svg(`${background(1280, 720)}<g transform="translate(220 -14) scale(1.05)">${artwork}</g>
<text x="640" y="570" text-anchor="middle" font-family="sans-serif" font-size="100" font-weight="bold" fill="${plum}">Bookworms</text>`,
    1280, 720, 'Bookworms for Android TV');
  const specs = [
    { name: 'icon', xml: icon, output: 'icon-512.png', width: 512, height: 512, alpha: true },
    { name: 'feature', xml: feature, output: 'feature-1024x500.png', width: 1024, height: 500, alpha: false },
    { name: 'tv-banner', xml: banner, output: 'banner-1280x720.png', width: 1280, height: 720, alpha: false },
  ];
  for (const spec of specs) {
    fs.writeFileSync(path.join(root, 'design/play', `${spec.name}.svg`), spec.xml);
    const relative = `docs/store/${spec.output}`;
    const meta = await exportPng(spec.xml, relative, spec.alpha);
    const bytes = fs.statSync(path.join(root, relative)).size;
    assert.equal(meta.width, spec.width);
    assert.equal(meta.height, spec.height);
    assert.equal(meta.channels, spec.alpha ? 4 : 3);
    assert.equal(meta.hasAlpha, spec.alpha);
    assert.equal(meta.space, 'srgb');
    assert.equal(meta.hasProfile, true);
    assert.equal(meta.bitsPerSample, 8);
    assert.equal(meta.isPalette, false);
    if (spec.name === 'icon') assert(bytes <= 1024 * 1024, 'Play icon exceeds 1 MB');
    console.log(`${relative}: ${meta.width}×${meta.height}, ${meta.channels * 8}-bit PNG, sRGB, ${bytes} bytes`);
  }
  // A launcher-size preview of the TV banner, for checking legibility at its smallest size.
  await sharp(path.join(root, 'docs/store/banner-1280x720.png'))
    .resize(320, 180).removeAlpha().withIccProfile('srgb').png()
    .toFile(path.join(root, 'docs/store/banner-320x180.png'));
  // Launcher resources ship inside the app, so they're regenerated unless --store-only is passed.
  if (!args.includes('--store-only')) {
    const foreground = svg(`<g transform="translate(-76 50) scale(.83)">${artwork}</g>`,
      512, 512, 'Bookworms adaptive icon foreground');
    await exportPng(foreground, 'app/src/main/res/drawable-nodpi/launcher_foreground.png', true);
    await exportPng(banner, 'app/src/main/res/drawable-nodpi/tv_banner.png', false);
  }
}
main().catch(error => { console.error(error.message); process.exitCode = 1; });
