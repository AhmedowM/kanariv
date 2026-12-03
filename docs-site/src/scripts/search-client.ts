export interface SearchEntry {
  title: string;
  description?: string;
  url: string;
  section?: string;
  kind?: string;
  searchText?: string;
}

let indexPromise: Promise<SearchEntry[]> | null = null;

export function getBasePath(): string {
  return document.documentElement.dataset.base?.replace(/\/$/, '') || '';
}

export function loadSearchIndex(): Promise<SearchEntry[]> {
  if (!indexPromise) {
    const base = getBasePath();
    indexPromise = fetch(`${base}/search-index.json`).then((response) => {
      if (!response.ok) {
        indexPromise = null;
        throw new Error(`Search index request failed (${response.status})`);
      }
      return response.json();
    });
  }
  return indexPromise;
}

export function normalizeQuery(query: string): string[] {
  return query
    .toLowerCase()
    .normalize('NFKD')
    .replace(/[^\p{Letter}\p{Number}]+/gu, ' ')
    .trim()
    .split(/\s+/)
    .filter(Boolean);
}

export function searchEntries(index: SearchEntry[], rawQuery: string, limit = 10): SearchEntry[] {
  const terms = normalizeQuery(rawQuery);
  if (terms.length === 0) return [];

  return index
    .map((item) => {
      const title = (item.title || '').toLowerCase();
      const desc = (item.description || '').toLowerCase();
      const text = item.searchText || `${title} ${desc}`;

      let allMatch = true;
      let score = 0;

      for (const term of terms) {
        const inTitle = title.includes(term);
        const inDesc = desc.includes(term);
        const inBody = text.includes(term);
        if (!inTitle && !inDesc && !inBody) {
          allMatch = false;
          break;
        }
        if (inTitle) score += 6;
        if (inDesc) score += 2;
        if (inBody) score += 1;
      }

      if (!allMatch) return null;
      if (item.kind !== 'doxygen') score += 1;
      return { item, score };
    })
    .filter((entry): entry is { item: SearchEntry; score: number } => entry !== null)
    .sort((a, b) => b.score - a.score)
    .slice(0, limit)
    .map((entry) => entry.item);
}

const SECTION_LABELS: Record<string, string> = {
  'getting-started': 'Start',
  guides: 'Guide',
  reference: 'Reference',
  concepts: 'Concept',
  contributing: 'Project',
  'release-notes': 'Release',
  download: 'Download',
  index: 'Home',
};

export function formatSectionLabel(item: SearchEntry): string {
  if (item.kind === 'doxygen') return 'C++ API';
  return SECTION_LABELS[item.section || ''] || 'Docs';
}

export function renderSearchResultsDom(
  container: HTMLElement,
  matches: SearchEntry[],
  options: { itemClass: string; activeIndex?: number }
): HTMLAnchorElement[] {
  const base = getBasePath();
  const links: HTMLAnchorElement[] = [];

  const nodes = matches.map((item, idx) => {
    const a = document.createElement('a');
    a.href = `${base}${item.url}`;
    a.className = options.itemClass;
    if (options.activeIndex === idx) {
      a.classList.add('is-selected');
      a.setAttribute('aria-current', 'true');
    }

    const head = document.createElement('div');
    head.className = 'search-item-head';

    const title = document.createElement('span');
    title.className = 'search-item-title';
    title.textContent = item.title;

    const badge = document.createElement('span');
    badge.className = 'search-item-badge';
    badge.textContent = formatSectionLabel(item);

    head.append(title, badge);
    a.append(head);

    if (item.description) {
      const desc = document.createElement('span');
      desc.className = 'search-item-desc';
      desc.textContent = item.description;
      a.append(desc);
    }

    links.push(a);
    return a;
  });

  container.replaceChildren(...nodes);
  return links;
}

export function renderStatusDom(container: HTMLElement, message: string, className = 'search-status-msg'): void {
  const el = document.createElement('p');
  el.className = className;
  el.textContent = message;
  container.replaceChildren(el);
}
