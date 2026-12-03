/**
 * Resolve project version using cmake/Version.cmake precedence:
 *   1. KANARIV_PROJECT_VERSION env var
 *   2. git describe --tags --abbrev=0
 *   3. ../VERSION file
 *   4. fallback 0.1.0
 *
 * Emits src/data/project-meta.json and regenerates public/assets/og.png + src/assets/og.png.
 */
import { execSync } from 'node:child_process';
import { existsSync, mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import sharp from 'sharp';

const siteRoot = process.cwd();
const repoRoot = resolve(siteRoot, '..');
const metaPath = join(siteRoot, 'src', 'data', 'project-meta.json');
const ogTargets = [
  join(siteRoot, 'public', 'assets', 'og.png'),
  join(siteRoot, 'src', 'assets', 'og.png'),
];

function normalizeTag(raw) {
  const trimmed = (raw || '').trim();
  const m = trimmed.match(/^v?(\d+\.\d+\.\d+(?:-[0-9A-Za-z.-]+)?)$/);
  if (!m) return null;
  return { version: m[1], tag: `v${m[1]}` };
}

function resolveVersion() {
  if (process.env.KANARIV_PROJECT_VERSION) {
    const parsed = normalizeTag(process.env.KANARIV_PROJECT_VERSION);
    if (parsed) return { ...parsed, source: 'env' };
  }

  try {
    const gitTag = execSync('git describe --tags --abbrev=0', {
      cwd: repoRoot,
      stdio: ['ignore', 'pipe', 'ignore'],
      encoding: 'utf8',
    });
    const parsed = normalizeTag(gitTag);
    if (parsed) return { ...parsed, source: 'git' };
  } catch {
    // No tags or git unavailable
  }

  const versionFile = join(repoRoot, 'VERSION');
  if (existsSync(versionFile)) {
    const parsed = normalizeTag(readFileSync(versionFile, 'utf8'));
    if (parsed) return { ...parsed, source: 'VERSION' };
  }

  return { version: '0.1.0', tag: 'v0.1.0', source: 'fallback' };
}

function buildOgSvg(tag) {
  return Buffer.from(`<svg xmlns="http://www.w3.org/2000/svg" width="1200" height="630" viewBox="0 0 1200 630" fill="none">
  <rect width="1200" height="630" fill="#0a0b0d"/>
  <g opacity="0.14" stroke="#ffffff" stroke-width="1">
    <path d="M0 120H1200M0 240H1200M0 360H1200M0 480H1200M160 0V630M360 0V630M560 0V630M760 0V630M960 0V630"/>
  </g>
  <rect x="88" y="88" width="1024" height="454" rx="12" fill="#111318" stroke="rgba(255,255,255,0.14)"/>
  <g transform="translate(156 172) scale(3.1)">
    <g transform="translate(0 4)" color="#e59a3c">
      <rect x="2" y="2" width="28" height="28" rx="6" stroke="currentColor" stroke-width="2.5"/>
      <rect x="8.5" y="8" width="3.5" height="16" rx="1" fill="currentColor"/>
      <rect x="14.2" y="13" width="3.5" height="6" rx="1" fill="currentColor"/>
      <rect x="20" y="9" width="3.5" height="5.5" rx="1" fill="currentColor"/>
      <rect x="20" y="17.5" width="3.5" height="6.5" rx="1" fill="currentColor"/>
    </g>
    <g transform="translate(42 0)">
      <g fill="#f2f0eb">
        <rect x="0" y="3" width="5" height="33" rx="1"/>
        <polygon points="5,21 17.5,11 23,11 9.5,22.5 23.5,36 17.5,36 5,24"/>
        <path fill-rule="evenodd" d="M37.5 11c-6.6 0-11.5 5.2-11.5 12.5S30.9 36 37.5 36c3.2 0 5.8-1.2 7.5-3.2V36h5V11h-5v3.2C43.3 12.2 40.7 11 37.5 11Zm.5 4.6c4.1 0 7 3.3 7 7.9s-2.9 7.9-7 7.9-7-3.3-7-7.9 2.9-7.9 7-7.9Z"/>
        <path d="M55.5 11h5v3.1c1.7-2.2 4.3-3.4 7.3-3.4 5.2 0 8.7 3.6 8.7 9.4V36h-5V20.9c0-3.5-2-5.6-5.2-5.6-3.4 0-5.8 2.4-5.8 6.1V36h-5V11Z"/>
        <path fill-rule="evenodd" d="M93.5 11c-6.6 0-11.5 5.2-11.5 12.5S86.9 36 93.5 36c3.2 0 5.8-1.2 7.5-3.2V36h5V11h-5v3.2c-1.7-2-4.3-3.2-7.5-3.2Zm.5 4.6c4.1 0 7 3.3 7 7.9s-2.9 7.9-7 7.9-7-3.3-7-7.9 2.9-7.9 7-7.9Z"/>
        <path d="M111.5 11h5v3.8c1.4-2.5 3.8-4 7-4h1.2v4.9h-1.5c-4.2 0-6.7 2.5-6.7 7V36h-5V11Z"/>
        <rect x="128" y="11" width="5" height="25" rx="1"/>
        <polygon points="138,11 143.5,11 150.5,29.5 157.5,11 163,11 153.2,36 147.8,36"/>
      </g>
      <circle cx="130.5" cy="5.5" r="2.8" fill="#e59a3c"/>
    </g>
  </g>
  <text x="156" y="362" fill="#a8adb8" font-family="Segoe UI, Arial, sans-serif" font-size="28">Headless, local-first music player &amp; C++23 / Rust library.</text>
  <rect x="156" y="420" width="252" height="40" rx="6" fill="rgba(229,154,60,0.14)" stroke="rgba(229,154,60,0.45)"/>
  <circle cx="180" cy="440" r="5" fill="#4ade80"/>
  <text x="196" y="446" fill="#e59a3c" font-family="Consolas, monospace" font-size="18">${tag} · MIT</text>
</svg>`);
}

async function run() {
  const info = resolveVersion();
  mkdirSync(dirname(metaPath), { recursive: true });
  writeFileSync(
    metaPath,
    JSON.stringify({ version: info.version, tag: info.tag, source: info.source }, null, 2) + '\n',
    'utf8'
  );

  const ogBuf = await sharp(buildOgSvg(info.tag)).png().toBuffer();
  for (const target of ogTargets) {
    mkdirSync(dirname(target), { recursive: true });
    writeFileSync(target, ogBuf);
  }
  console.log(`Project metadata & og.png built for ${info.tag} (from ${info.source})`);
}

run();
