/**
 * Fetch GitHub Release artifacts for the Download page at build time.
 *
 * Scenarios handled:
 *   1. push: master (no version change) -> resolves release matching projectMeta.tag (or latest with assets).
 *   2. Release workflow completed -> resolves new tag's 6 platform archives + SHA256SUMS.
 *   3. New tag exists but Release is still running or failed (0 package assets) ->
 *      falls back to the most recent previous release that has valid package assets and sets pendingTag.
 */
import { existsSync, mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

const REPO = 'AhmedowM/kanariv';
const PACKAGE_RE = /\.(tar\.gz|zip)$/i;

export function classifyAsset(name) {
  const lower = name.toLowerCase();
  let os = 'Other';
  let arch = 'any';

  if (lower.includes('linux')) os = 'Linux';
  else if (lower.includes('macos') || lower.includes('darwin')) os = 'macOS';
  else if (lower.includes('windows') || lower.includes('win')) os = 'Windows';

  if (lower.includes('x86_64') || lower.includes('amd64') || lower.includes('x64')) arch = 'x86_64';
  else if (lower.includes('arm64') || lower.includes('aarch64')) arch = 'arm64';

  const variant = lower.includes('-dev') || lower.includes('devel') ? 'SDK / Dev' : 'Runtime + CLI';
  return { os, arch, variant };
}

export function parseSha256Sums(rawText) {
  const map = new Map();
  for (const line of (rawText || '').split(/\r?\n/)) {
    const m = line.trim().match(/^([a-fA-F0-9]{64})\s+\*?(.+)$/);
    if (m) {
      map.set(m[2].trim(), m[1].toLowerCase());
    }
  }
  return map;
}

export function selectReleaseArtifacts(releases, currentTag, checksumMap = new Map()) {
  const published = (releases || []).filter(
    (r) => !r.draft && Array.isArray(r.assets) && r.assets.some((a) => PACKAGE_RE.test(a.name))
  );

  if (published.length === 0) {
    return {
      release: null,
      pendingTag: currentTag || null,
      assets: [],
      checksumUrl: null,
    };
  }

  const exactMatch = currentTag
    ? published.find((r) => r.tag_name === currentTag)
    : null;
  const chosen = exactMatch || published[0];
  const pendingTag = currentTag && chosen.tag_name !== currentTag ? currentTag : null;

  const checksumAsset = chosen.assets.find((a) => /^SHA256SUMS(\.txt)?$/i.test(a.name)) || null;
  const packageAssets = chosen.assets
    .filter((a) => PACKAGE_RE.test(a.name))
    .map((a) => {
      const meta = classifyAsset(a.name);
      return {
        name: a.name,
        size: a.size || 0,
        url: a.browser_download_url,
        os: meta.os,
        arch: meta.arch,
        variant: meta.variant,
        sha256: checksumMap.get(a.name) || null,
      };
    });

  return {
    release: {
      tag: chosen.tag_name,
      name: chosen.name || chosen.tag_name,
      publishedAt: chosen.published_at || null,
      htmlUrl: chosen.html_url || `https://github.com/${REPO}/releases/tag/${chosen.tag_name}`,
      prerelease: Boolean(chosen.prerelease),
    },
    pendingTag,
    assets: packageAssets,
    checksumUrl: checksumAsset ? checksumAsset.browser_download_url : null,
  };
}

async function fetchJson(url, headers) {
  const res = await fetch(url, { headers, signal: AbortSignal.timeout(8000) });
  if (!res.ok) throw new Error(`HTTP ${res.status} for ${url}`);
  return res.json();
}

async function fetchText(url, headers) {
  const res = await fetch(url, { headers, signal: AbortSignal.timeout(8000) });
  if (!res.ok) throw new Error(`HTTP ${res.status} for ${url}`);
  return res.text();
}

export async function build(siteRoot = process.cwd()) {
  const metaPath = join(siteRoot, 'src', 'data', 'project-meta.json');
  const outPath = join(siteRoot, 'src', 'data', 'release-artifacts.json');

  let currentTag = null;
  if (existsSync(metaPath)) {
    try {
      currentTag = JSON.parse(readFileSync(metaPath, 'utf8')).tag || null;
    } catch {
      currentTag = null;
    }
  }

  const headers = {
    Accept: 'application/vnd.github+json',
    'User-Agent': 'kanariv-docs-builder',
  };
  if (process.env.GITHUB_TOKEN) {
    headers.Authorization = `Bearer ${process.env.GITHUB_TOKEN}`;
  }

  try {
    const releases = await fetchJson(
      `https://api.github.com/repos/${REPO}/releases?per_page=10`,
      headers
    );
    const initial = selectReleaseArtifacts(releases, currentTag);
    let checksumMap = new Map();
    if (initial.checksumUrl) {
      try {
        const sumsText = await fetchText(initial.checksumUrl, headers);
        checksumMap = parseSha256Sums(sumsText);
      } catch {
        // Checksum file optional
      }
    }
    const finalModel = selectReleaseArtifacts(releases, currentTag, checksumMap);
    mkdirSync(dirname(outPath), { recursive: true });
    writeFileSync(outPath, JSON.stringify(finalModel, null, 2) + '\n', 'utf8');
    console.log(
      finalModel.release
        ? `Release artifacts: ${finalModel.assets.length} packages for ${finalModel.release.tag}${finalModel.pendingTag ? ` (pending ${finalModel.pendingTag})` : ''}`
        : 'Release artifacts: 0 published packages found (source-build fallback active)'
    );
  } catch (err) {
    if (existsSync(outPath)) {
      console.warn(`Release artifacts fetch skipped (${err.message}); keeping cached release-artifacts.json`);
      return;
    }
    mkdirSync(dirname(outPath), { recursive: true });
    writeFileSync(
      outPath,
      JSON.stringify(
        { release: null, pendingTag: currentTag, assets: [], checksumUrl: null },
        null,
        2
      ) + '\n',
      'utf8'
    );
    console.warn(`Release artifacts fetch unavailable (${err.message}); wrote empty fallback`);
  }
}

if (process.argv[1] && fileURLToPath(import.meta.url) === process.argv[1]) {
  build();
}
