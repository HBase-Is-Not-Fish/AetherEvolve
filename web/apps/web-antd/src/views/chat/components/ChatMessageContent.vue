<script lang="ts">
import { computed, defineComponent, h, type VNode, type VNodeChild } from 'vue';

type InlineNode =
  | { children: InlineNode[]; type: 'del' | 'em' | 'strong' }
  | { children: InlineNode[]; href: string; title?: string; type: 'link' }
  | { alt: string; src: string; title?: string; type: 'image' }
  | { text: string; type: 'code' | 'text' };

type TableAlign = 'center' | 'left' | 'right' | null;

type BlockNode =
  | { blocks: BlockNode[]; type: 'blockquote' }
  | { code: string; language: string; type: 'code' }
  | { level: number; text: string; type: 'heading' }
  | { items: string[]; ordered: boolean; start: number; type: 'list' }
  | { text: string; type: 'paragraph' }
  | { aligns: TableAlign[]; headers: string[]; rows: string[][]; type: 'table' }
  | { type: 'hr' };

const FENCE = /^ {0,3}(`{3,}|~{3,})(.*)$/;
const HEADING = /^ {0,3}(#{1,6})(?:\s+(.*?))?\s*#*\s*$/;
const HR = /^ {0,3}(?:(?:\*\s*){3,}|(?:-\s*){3,}|(?:_\s*){3,})$/;
const UNORDERED = /^ {0,3}[-*+]\s+(.*)$/;
const ORDERED = /^ {0,3}(\d{1,9})[.)]\s+(.*)$/;
const QUOTE = /^ {0,3}>\s?(.*)$/;
const HEADING_TAGS = ['h1', 'h2', 'h3', 'h4', 'h5', 'h6'] as const;
const HEADING_CLASSES = [
  'mt-4 mb-2 text-lg font-semibold first:mt-0',
  'mt-4 mb-2 text-base font-semibold first:mt-0',
  'mt-3 mb-2 text-sm font-semibold first:mt-0',
  'mt-3 mb-1.5 text-sm font-semibold first:mt-0',
  'mt-2 mb-1 text-xs font-semibold first:mt-0',
  'mt-2 mb-1 text-xs font-semibold first:mt-0',
];

function splitTableRow(line: string) {
  let value = line.trim();
  if (value.startsWith('|')) value = value.slice(1);
  if (value.endsWith('|') && !value.endsWith('\\|')) value = value.slice(0, -1);
  const cells: string[] = [];
  let cell = '';
  let escaped = false;
  for (const character of value) {
    if (escaped) {
      if (character === '|') cell += '|';
      else cell += `\\${character}`;
      escaped = false;
      continue;
    }
    if (character === '\\') {
      escaped = true;
      continue;
    }
    if (character === '|') {
      cells.push(cell.trim());
      cell = '';
      continue;
    }
    cell += character;
  }
  if (escaped) cell += '\\';
  cells.push(cell.trim());
  return cells;
}

function tableAlign(cell: string): TableAlign {
  const trimmed = cell.trim();
  const left = trimmed.startsWith(':');
  const right = trimmed.endsWith(':');
  if (left && right) return 'center';
  if (right) return 'right';
  if (left) return 'left';
  return null;
}

function isTableStart(lines: string[], index: number) {
  const headerLine = lines[index];
  const delimiterLine = lines[index + 1];
  if (!headerLine?.includes('|') || !delimiterLine?.includes('-')) return false;
  const headers = splitTableRow(headerLine);
  const delimiters = splitTableRow(delimiterLine);
  if (headers.length === 0 || headers.length !== delimiters.length) return false;
  return delimiters.every((cell) => /^:?-{3,}:?$/.test(cell.trim()));
}

function startsBlock(lines: string[], index: number) {
  const line = lines[index] ?? '';
  return (
    FENCE.test(line)
    || HEADING.test(line)
    || HR.test(line)
    || QUOTE.test(line)
    || UNORDERED.test(line)
    || ORDERED.test(line)
    || isTableStart(lines, index)
  );
}

function parseBlocks(source: string): BlockNode[] {
  const lines = source.replace(/\r\n?/g, '\n').split('\n');
  const blocks: BlockNode[] = [];
  let index = 0;
  while (index < lines.length) {
    const line = lines[index] ?? '';
    if (!line.trim()) {
      index += 1;
      continue;
    }

    const fenceMatch = FENCE.exec(line);
    if (fenceMatch) {
      const marker = fenceMatch[1] ?? '```';
      const language = (fenceMatch[2] ?? '').trim().split(/\s+/)[0] ?? '';
      const fenceCharacter = marker[0] === '~' ? '~' : '`';
      const closing = new RegExp(`^ {0,3}${fenceCharacter}{${marker.length},}\\s*$`);
      const codeLines: string[] = [];
      index += 1;
      while (index < lines.length && !closing.test(lines[index] ?? '')) {
        codeLines.push(lines[index] ?? '');
        index += 1;
      }
      if (index < lines.length) index += 1;
      blocks.push({ type: 'code', code: codeLines.join('\n'), language });
      continue;
    }

    const headingMatch = HEADING.exec(line);
    if (headingMatch) {
      blocks.push({ type: 'heading', level: headingMatch[1]?.length ?? 1, text: headingMatch[2] ?? '' });
      index += 1;
      continue;
    }

    if (HR.test(line)) {
      blocks.push({ type: 'hr' });
      index += 1;
      continue;
    }

    if (QUOTE.test(line)) {
      const quoted: string[] = [];
      while (index < lines.length) {
        const quoteMatch = QUOTE.exec(lines[index] ?? '');
        if (!quoteMatch) break;
        quoted.push(quoteMatch[1] ?? '');
        index += 1;
      }
      blocks.push({ type: 'blockquote', blocks: parseBlocks(quoted.join('\n')) });
      continue;
    }

    const unorderedMatch = UNORDERED.exec(line);
    const orderedMatch = ORDERED.exec(line);
    if (unorderedMatch || orderedMatch) {
      const ordered = Boolean(orderedMatch);
      const start = ordered ? Number(orderedMatch?.[1] ?? '1') : 1;
      const items: string[] = [];
      while (index < lines.length) {
        const current = lines[index] ?? '';
        if (!current.trim()) break;
        const currentUnordered = UNORDERED.exec(current);
        const currentOrdered = ORDERED.exec(current);
        if (ordered && currentOrdered) {
          items.push(currentOrdered[2] ?? '');
          index += 1;
          continue;
        }
        if (!ordered && currentUnordered) {
          items.push(currentUnordered[1] ?? '');
          index += 1;
          continue;
        }
        if (items.length > 0 && /^ {2,}\S/.test(current)) {
          items[items.length - 1] = `${items[items.length - 1]}\n${current.trim()}`;
          index += 1;
          continue;
        }
        break;
      }
      blocks.push({ type: 'list', ordered, start, items });
      continue;
    }

    if (isTableStart(lines, index)) {
      const headers = splitTableRow(line);
      const delimiters = splitTableRow(lines[index + 1] ?? '');
      const aligns = delimiters.map(tableAlign);
      const rows: string[][] = [];
      index += 2;
      while (index < lines.length && (lines[index] ?? '').includes('|') && (lines[index] ?? '').trim()) {
        if (startsBlock(lines, index)) break;
        const cells = splitTableRow(lines[index] ?? '');
        rows.push(headers.map((_, column) => cells[column] ?? ''));
        index += 1;
      }
      blocks.push({ type: 'table', headers, aligns, rows });
      continue;
    }

    const paragraphLines: string[] = [line.replace(/\s+$/, '')];
    index += 1;
    while (index < lines.length) {
      const next = lines[index] ?? '';
      if (!next.trim() || startsBlock(lines, index)) break;
      paragraphLines.push(next.replace(/\s+$/, ''));
      index += 1;
    }
    blocks.push({ type: 'paragraph', text: paragraphLines.join('\n') });
  }
  return blocks;
}

function safeLinkUrl(raw: string) {
  const value = raw.trim();
  if (/^(?:https?:|mailto:)/i.test(value)) return value;
  if (value.startsWith('#')) return value;
  return null;
}

function safeImageUrl(raw: string) {
  const value = raw.trim();
  if (/^https?:\/\//i.test(value)) return value;
  return null;
}

function precedingIsWord(character: string | undefined) {
  return Boolean(character && /[A-Za-z0-9_]/.test(character));
}

function parseInline(source: string, depth = 0): InlineNode[] {
  if (depth > 8) return source ? [{ type: 'text', text: source }] : [];
  const nodes: InlineNode[] = [];
  let index = 0;
  while (index < source.length) {
    const remaining = source.slice(index);

    if (remaining.startsWith('`')) {
      const codeMatch = /^(`+)([\s\S]*?)\1/.exec(remaining);
      if (codeMatch) {
        nodes.push({ type: 'code', text: (codeMatch[2] ?? '').replace(/\n/g, ' ').trim() });
        index += codeMatch[0].length;
        continue;
      }
    }

    if (remaining.startsWith('![')) {
      const imageMatch = /^!\[([^\]]*)\]\(\s*([^\s)]+)(?:\s+"([^"]*)")?\s*\)/.exec(remaining);
      if (imageMatch) {
        const src = safeImageUrl(imageMatch[2] ?? '');
        if (src) nodes.push({ type: 'image', alt: imageMatch[1] ?? '', src, title: imageMatch[3] });
        else if (imageMatch[1]) nodes.push({ type: 'text', text: imageMatch[1] });
        index += imageMatch[0].length;
        continue;
      }
    }

    if (remaining.startsWith('[')) {
      const linkMatch = /^\[([^\]]+)\]\(\s*([^\s)]+)(?:\s+"([^"]*)")?\s*\)/.exec(remaining);
      if (linkMatch) {
        const href = safeLinkUrl(linkMatch[2] ?? '');
        const children = parseInline(linkMatch[1] ?? '', depth + 1);
        if (href) nodes.push({ type: 'link', href, title: linkMatch[3], children });
        else nodes.push(...children);
        index += linkMatch[0].length;
        continue;
      }
    }

    if (remaining.startsWith('<')) {
      const autoLink = /^<((?:https?:\/\/|mailto:)[^>\s]+)>/i.exec(remaining);
      if (autoLink) {
        nodes.push({
          type: 'link',
          href: (autoLink[1] ?? '').replace(/^mailto:\/\/?/i, 'mailto:'),
          children: [{ type: 'text', text: autoLink[1] ?? '' }],
        });
        index += autoLink[0].length;
        continue;
      }
    }

    const strongMatch = /^(\*\*|__)(?=\S)([\s\S]*?\S)\1/.exec(remaining);
    if (strongMatch) {
      const marker = strongMatch[1] ?? '';
      if (!(marker === '__' && precedingIsWord(source[index - 1]))) {
        nodes.push({ type: 'strong', children: parseInline(strongMatch[2] ?? '', depth + 1) });
        index += strongMatch[0].length;
        continue;
      }
    }

    const emphasisMatch = /^(\*|_)(?=\S)([\s\S]*?\S)\1/.exec(remaining);
    if (emphasisMatch) {
      const marker = emphasisMatch[1] ?? '';
      if (!(marker === '_' && precedingIsWord(source[index - 1]))) {
        nodes.push({ type: 'em', children: parseInline(emphasisMatch[2] ?? '', depth + 1) });
        index += emphasisMatch[0].length;
        continue;
      }
    }

    const strikeMatch = /^~~(?=\S)([\s\S]*?\S)~~/.exec(remaining);
    if (strikeMatch) {
      nodes.push({ type: 'del', children: parseInline(strikeMatch[1] ?? '', depth + 1) });
      index += strikeMatch[0].length;
      continue;
    }

    if (remaining.startsWith('\\')) {
      const escapeMatch = /^\\([\\`*_{}[\]()#+\-.!>~|])/.exec(remaining);
      if (escapeMatch) {
        nodes.push({ type: 'text', text: escapeMatch[1] ?? '' });
        index += escapeMatch[0].length;
        continue;
      }
    }

    const special = remaining[0] ?? '';
    const isSpecial = /[\\`*_~![<]/.test(special);
    if (!isSpecial) {
      let end = 1;
      while (end < remaining.length && !/[\\`*_~![<]/.test(remaining[end] ?? '')) end += 1;
      nodes.push({ type: 'text', text: remaining.slice(0, end) });
      index += end;
      continue;
    }
    nodes.push({ type: 'text', text: special });
    index += 1;
  }
  return nodes;
}

function renderInline(nodes: InlineNode[]): VNodeChild[] {
  return nodes.map((node) => {
    switch (node.type) {
      case 'code': {
        return h(
          'code',
          { class: 'rounded bg-background-deep/80 px-1 py-0.5 font-mono text-[0.9em]' },
          node.text,
        );
      }
      case 'del': {
        return h('del', { class: 'opacity-80 line-through' }, renderInline(node.children));
      }
      case 'em': {
        return h('em', { class: 'italic' }, renderInline(node.children));
      }
      case 'image': {
        return h('img', {
          alt: node.alt,
          class: 'my-2 max-h-96 max-w-full rounded-lg border border-border object-contain',
          loading: 'lazy',
          referrerpolicy: 'no-referrer',
          src: node.src,
          title: node.title,
        });
      }
      case 'link': {
        return h(
          'a',
          {
            class: 'underline decoration-current underline-offset-2 hover:opacity-80',
            href: node.href,
            rel: 'noopener noreferrer nofollow',
            target: '_blank',
            title: node.title,
          },
          renderInline(node.children),
        );
      }
      case 'strong': {
        return h('strong', { class: 'font-semibold' }, renderInline(node.children));
      }
      case 'text': {
        return node.text;
      }
    }
  });
}

function renderTable(block: Extract<BlockNode, { type: 'table' }>) {
  return h('div', { class: 'my-3 overflow-x-auto' }, [
    h('table', { class: 'min-w-full border-collapse text-left text-xs' }, [
      h(
        'thead',
        {},
        [
          h(
            'tr',
            {},
            block.headers.map((header, column) =>
              h(
                'th',
                {
                  class: 'border border-border bg-background-deep px-2 py-1.5 font-semibold',
                  style: block.aligns[column] ? `text-align: ${block.aligns[column]}` : undefined,
                },
                renderInline(parseInline(header)),
              ),
            ),
          ),
        ],
      ),
      h(
        'tbody',
        {},
        block.rows.map((row) =>
          h(
            'tr',
            {},
            block.headers.map((_, column) =>
              h(
                'td',
                {
                  class: 'border border-border px-2 py-1.5 align-top',
                  style: block.aligns[column] ? `text-align: ${block.aligns[column]}` : undefined,
                },
                renderInline(parseInline(row[column] ?? '')),
              ),
            ),
          ),
        ),
      ),
    ]),
  ]);
}

function renderBlocks(blocks: BlockNode[]): VNode[] {
  return blocks.map((block) => {
    switch (block.type) {
      case 'blockquote': {
        return h('blockquote', { class: 'my-3 border-l-2 border-border pl-3 text-muted-foreground' }, renderBlocks(block.blocks));
      }
      case 'code': {
        return h('div', { class: 'my-3 overflow-hidden rounded-md border border-border bg-background-deep text-foreground' }, [
          block.language
            ? h('div', { class: 'border-b border-border px-3 py-1 font-mono text-[11px] text-muted-foreground' }, block.language)
            : null,
          h('pre', { class: 'overflow-x-auto p-3 text-xs leading-5' }, [
            h('code', block.code),
          ]),
        ]);
      }
      case 'heading': {
        const index = Math.min(Math.max(block.level, 1), 6) - 1;
        return h(HEADING_TAGS[index] ?? 'h6', { class: HEADING_CLASSES[index] ?? HEADING_CLASSES[5] }, renderInline(parseInline(block.text)));
      }
      case 'hr': {
        return h('hr', { class: 'my-4 border-border' });
      }
      case 'list': {
        return h(
          block.ordered ? 'ol' : 'ul',
          {
            class: block.ordered ? 'my-2 list-decimal space-y-1 pl-6' : 'my-2 list-disc space-y-1 pl-6',
            start: block.ordered ? block.start : undefined,
          },
          block.items.map((item) =>
            h('li', { class: 'whitespace-pre-wrap break-words' }, renderInline(parseInline(item))),
          ),
        );
      }
      case 'paragraph': {
        return h(
          'p',
          { class: 'my-2 whitespace-pre-wrap break-words first:mt-0 last:mb-0' },
          renderInline(parseInline(block.text)),
        );
      }
      case 'table': {
        return renderTable(block);
      }
    }
  });
}

export default defineComponent({
  name: 'ChatMessageContent',
  props: {
    content: {
      default: '',
      type: String,
    },
  },
  setup(props) {
    const blocks = computed(() => parseBlocks(props.content || ''));
    return () => {
      if (blocks.value.length === 0) {
        return h('span', { class: 'whitespace-pre-wrap text-muted-foreground' }, '（空响应）');
      }
      return h('div', { class: 'min-w-0 break-words' }, renderBlocks(blocks.value));
    };
  },
});
</script>
