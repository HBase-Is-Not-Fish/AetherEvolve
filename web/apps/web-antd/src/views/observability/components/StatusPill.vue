<script lang="ts" setup>
import { computed } from 'vue';

type Tone = 'danger' | 'info' | 'neutral' | 'success' | 'violet' | 'warning';

const props = withDefaults(
  defineProps<{
    label?: string;
    status?: null | string;
    tone?: '' | Tone;
  }>(),
  { label: '', status: '', tone: '' },
);

const statusMap: Record<string, { label: string; tone: Tone }> = {
  blocked: { label: '阻塞', tone: 'warning' },
  canceled: { label: '已取消', tone: 'neutral' },
  canceling: { label: '取消中', tone: 'warning' },
  completed: { label: '已完成', tone: 'success' },
  created: { label: '已创建', tone: 'neutral' },
  failed: { label: '失败', tone: 'danger' },
  interrupted: { label: '已中断', tone: 'warning' },
  limited: { label: '已限流', tone: 'warning' },
  not_executed: { label: '未执行', tone: 'neutral' },
  not_started: { label: '未开始', tone: 'neutral' },
  pass: { label: 'pass', tone: 'success' },
  passed: { label: '通过', tone: 'success' },
  paused: { label: '已暂停', tone: 'violet' },
  pausing: { label: '暂停中', tone: 'warning' },
  pending: { label: '等待', tone: 'neutral' },
  rejected: { label: '被拒绝', tone: 'danger' },
  ready: { label: '就绪', tone: 'info' },
  revise: { label: 'revise', tone: 'info' },
  revised: { label: '已修订', tone: 'info' },
  retry_wait: { label: '等待重试', tone: 'warning' },
  running: { label: '运行中', tone: 'info' },
  succeeded: { label: '成功', tone: 'success' },
  timeout: { label: '超时', tone: 'danger' },
  timedout: { label: '超时', tone: 'danger' },
  unknown: { label: '未知', tone: 'warning' },
};

const toneClasses: Record<Tone, string> = {
  danger: 'bg-red-500/15 text-red-600 dark:text-red-400',
  info: 'bg-sky-500/15 text-sky-700 dark:text-sky-300',
  neutral: 'bg-muted text-muted-foreground',
  success: 'bg-emerald-500/15 text-emerald-700 dark:text-emerald-300',
  violet: 'bg-violet-500/15 text-violet-700 dark:text-violet-300',
  warning: 'bg-amber-500/15 text-amber-700 dark:text-amber-300',
};

const resolved = computed(() => {
  const key = (props.status ?? '').trim().toLowerCase();
  const known = key ? statusMap[key] : undefined;
  return {
    label: props.label || known?.label || (props.status ?? '—'),
    tone: (props.tone || known?.tone || 'neutral') as Tone,
  };
});
</script>

<template>
  <span
    class="inline-flex shrink-0 items-center rounded-full px-2 py-0.5 text-xs font-medium"
    :class="toneClasses[resolved.tone]"
  >
    {{ resolved.label }}
  </span>
</template>
