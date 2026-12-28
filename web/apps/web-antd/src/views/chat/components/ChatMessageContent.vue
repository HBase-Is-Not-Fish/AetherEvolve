<script lang="ts" setup>
import { computed } from 'vue';

defineOptions({ name: 'ChatMessageContent' });

interface ContentPart {
  type: 'code' | 'text';
  text: string;
  language?: string;
}

const props = defineProps<{ content: string }>();

const parts = computed<ContentPart[]>(() => {
  const result: ContentPart[] = [];
  const segments = (props.content || '').split('```');
  segments.forEach((segment, index) => {
    if (index % 2 === 0) {
      if (segment) result.push({ type: 'text', text: segment });
      return;
    }
    let text = segment;
    let language = '';
    const firstLineBreak = segment.indexOf('\n');
    if (firstLineBreak > 0) {
      const firstLine = segment.slice(0, firstLineBreak).trim();
      if (/^[\w+#.-]+$/.test(firstLine)) {
        language = firstLine;
        text = segment.slice(firstLineBreak + 1);
      }
    }
    result.push({ type: 'code', text, language });
  });
  return result;
});
</script>

<template>
  <div class="min-w-0">
    <template v-for="(part, index) in parts" :key="index">
      <span v-if="part.type === 'text'" class="whitespace-pre-wrap break-words">{{ part.text }}</span>
      <div v-else class="my-2 overflow-hidden rounded-md border border-border bg-background-deep text-foreground">
        <div v-if="part.language" class="border-b border-border px-3 py-1 font-mono text-[11px] text-muted-foreground">{{ part.language }}</div>
        <pre class="overflow-x-auto p-3 text-xs leading-5"><code>{{ part.text }}</code></pre>
      </div>
    </template>
    <span v-if="!content" class="whitespace-pre-wrap text-muted-foreground">（空响应）</span>
  </div>
</template>
