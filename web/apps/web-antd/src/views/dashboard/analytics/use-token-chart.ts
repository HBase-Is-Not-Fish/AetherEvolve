import type { ComputedRef, Ref } from 'vue';

import type { ECOption, EchartsUIType } from '@vben/plugins/echarts';

import { computed, nextTick, onActivated, onMounted, watch } from 'vue';

import { usePreferences } from '@vben/preferences';
import { useEcharts } from '@vben/plugins/echarts';

export interface TokenChartTheme {
  axisLine: string;
  axisText: string;
  legendText: string;
  splitLine: string;
  tooltipBg: string;
  tooltipBorder: string;
  tooltipText: string;
}

/**
 * Neutral chart tokens tuned for both Vben themes. The ECharts wrapper itself
 * takes care of re-initialising the canvas when the app theme changes; these
 * values only keep axis / legend / tooltip readable in either mode.
 */
export function useTokenChartTheme() {
  const { isDark } = usePreferences();
  return computed<TokenChartTheme>(() =>
    isDark.value
      ? {
          axisLine: 'rgba(255, 255, 255, 0.18)',
          axisText: '#A1A7B3',
          legendText: '#C9CDD4',
          splitLine: 'rgba(255, 255, 255, 0.09)',
          tooltipBg: 'rgba(28, 28, 32, 0.96)',
          tooltipBorder: 'rgba(255, 255, 255, 0.14)',
          tooltipText: '#F3F4F6',
        }
      : {
          axisLine: 'rgba(15, 23, 42, 0.14)',
          axisText: '#64748B',
          legendText: '#475569',
          splitLine: 'rgba(15, 23, 42, 0.07)',
          tooltipBg: 'rgba(255, 255, 255, 0.98)',
          tooltipBorder: 'rgba(15, 23, 42, 0.12)',
          tooltipText: '#1F2937',
        },
  );
}

/**
 * Bridges a computed ECharts option to EchartsUI.
 *
 * - data-only changes merge into the existing option so bars / lines animate
 *   from their previous positions, and a legend selection made by the user
 *   survives the poll;
 * - structural changes (metric switch, series added / removed) fully replace
 *   the series so nothing stale remains;
 * - theme changes use `renderEcharts` so the wrapper's cached option stays in
 *   sync with the new axis / tooltip colours.
 */
export function useTokenChartRenderer(
  chartRef: Ref<EchartsUIType | undefined>,
  option: ComputedRef<ECOption>,
  /**
   * Describes the chart structure (series type / names). When it changes the
   * option is replaced with `notMerge: true`; otherwise it is merged.
   */
  signature: ComputedRef<string>,
) {
  const { getChartInstance, renderEcharts, updateData } = useEcharts(chartRef);
  const { isDark } = usePreferences();
  let mounted = false;
  let appliedSignature: null | string = null;

  function apply(next: ECOption) {
    if (!mounted) return;
    const nextSignature = signature.value;
    if (getChartInstance()) {
      void updateData(next, nextSignature !== appliedSignature);
      appliedSignature = nextSignature;
      return;
    }
    void renderEcharts(next);
    appliedSignature = nextSignature;
  }

  onMounted(() => {
    mounted = true;
    apply(option.value);
  });

  watch(option, (next) => apply(next));

  watch(isDark, async () => {
    if (!mounted) return;
    await nextTick();
    await renderEcharts(option.value);
    appliedSignature = signature.value;
  });

  onActivated(() => {
    if (!mounted) return;
    void nextTick(async () => {
      await renderEcharts(option.value);
      appliedSignature = signature.value;
    });
  });
}
