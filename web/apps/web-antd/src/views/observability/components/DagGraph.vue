<script lang="ts" setup>
import type {
  DagAttemptView,
  DagNodeView,
} from '#/api/aether/observability';

import { computed, nextTick, ref, watch } from 'vue';

import { formatDateTime, formatDurationMs } from '../observability-utils';
import StatusPill from './StatusPill.vue';

const props = withDefaults(
  defineProps<{
    attempts?: DagAttemptView[];
    modelValue?: string;
    nodes?: DagNodeView[];
  }>(),
  {
    attempts: () => [],
    modelValue: '',
    nodes: () => [],
  },
);
const emit = defineEmits<{
  'update:modelValue': [value: string];
}>();

const NODE_WIDTH = 216;
const NODE_HEIGHT = 96;
const DUMMY_HEIGHT = 14;
const COLUMN_GAP = 108;
const ROW_GAP = 26;
const PAD_X = 28;
const PAD_Y = 32;
const MIN_ZOOM = 0.25;
const MAX_ZOOM = 1.6;
const MAX_FIT_ZOOM = 1.1;
const COMPONENT_COLORS = [
  'bg-sky-500',
  'bg-violet-500',
  'bg-emerald-500',
  'bg-amber-500',
  'bg-rose-500',
  'bg-cyan-500',
  'bg-indigo-500',
  'bg-lime-500',
];

interface PositionedNode {
  component: number;
  layer: number;
  node: DagNodeView;
  x: number;
  y: number;
}

interface GraphEdge {
  arrow: string;
  from: string;
  key: string;
  path: string;
  to: string;
}

interface GraphStage {
  attention: number;
  count: number;
  index: number;
  retryWaiting: number;
  running: number;
  succeeded: number;
  x: number;
}

interface GraphComponent {
  colorClass: string;
  index: number;
  isolated: boolean;
  name: string;
  nodeCount: number;
}

interface RelationCounts {
  chain: number;
  fork: number;
  isolated: number;
  join: number;
  mixed: number;
}

interface GraphModel {
  components: GraphComponent[];
  edges: GraphEdge[];
  hasCycle: boolean;
  height: number;
  layers: number;
  layoutKey: string;
  missing: string[];
  nodeChildren: Record<string, string[]>;
  nodeParents: Record<string, string[]>;
  nodes: PositionedNode[];
  relations: RelationCounts;
  stages: GraphStage[];
  width: number;
}

interface LayoutVertex {
  centerY: number;
  component: number;
  height: number;
  id: string;
  node: DagNodeView | null;
  stage: number;
  x: number;
  y: number;
}

interface SegmentDef {
  edgeKey: string;
  from: string;
  to: string;
}

interface Point {
  x: number;
  y: number;
}

interface StatusVisual {
  dot: string;
  label: string;
}

const STATUS_VISUALS: Record<string, StatusVisual> = {
  blocked: { dot: 'bg-amber-500', label: '阻塞' },
  canceled: { dot: 'bg-zinc-500', label: '已取消' },
  canceling: { dot: 'bg-amber-500', label: '取消中' },
  created: { dot: 'bg-zinc-400', label: '已创建' },
  failed: { dot: 'bg-red-500', label: '失败' },
  pending: { dot: 'bg-zinc-400', label: '等待' },
  ready: { dot: 'bg-sky-500', label: '就绪' },
  retry_wait: { dot: 'bg-amber-500', label: '等待重试' },
  running: { dot: 'bg-sky-500 animate-pulse', label: '运行中' },
  succeeded: { dot: 'bg-emerald-500', label: '成功' },
  unknown: { dot: 'bg-amber-500', label: '未知' },
};
const STATUS_ORDER = ['running', 'retry_wait', 'ready', 'succeeded', 'failed', 'blocked', 'unknown', 'canceled', 'pending', 'created'];

const selectedNodeId = computed(() => props.modelValue || '');
const graph = computed<GraphModel>(() => buildGraph(props.nodes));
const attemptCounts = computed(() => {
  const counts = new Map<string, number>();
  for (const attempt of props.attempts ?? []) {
    if (!attempt.nodeId) continue;
    counts.set(attempt.nodeId, (counts.get(attempt.nodeId) ?? 0) + 1);
  }
  return counts;
});
const attemptDurations = computed(() => {
  const durations = new Map<string, number>();
  for (const attempt of props.attempts ?? []) {
    if (!attempt.nodeId || !attempt.startedAt || !attempt.endedAt) continue;
    const started = Date.parse(attempt.startedAt);
    const ended = Date.parse(attempt.endedAt);
    if (Number.isFinite(started) && Number.isFinite(ended) && ended >= started) {
      durations.set(attempt.nodeId, ended - started);
    }
  }
  return durations;
});
const selectedPosition = computed(
  () => graph.value.nodes.find((item) => item.node.id === selectedNodeId.value) ?? null,
);
const selectedNode = computed(() => selectedPosition.value?.node ?? null);
const selectedIncoming = computed(
  () => graph.value.edges.filter((edge) => edge.to === selectedNodeId.value).length,
);
const selectedOutgoing = computed(
  () => graph.value.edges.filter((edge) => edge.from === selectedNodeId.value).length,
);
const selectedAncestors = computed(() =>
  selectedNode.value ? reachableCount(selectedNode.value.id, graph.value.nodeParents) : 0,
);
const selectedDescendants = computed(() =>
  selectedNode.value ? reachableCount(selectedNode.value.id, graph.value.nodeChildren) : 0,
);
const selectedComponentName = computed(() =>
  selectedPosition.value ? componentName(selectedPosition.value.component) : '',
);
const statusLegend = computed(() => {
  const counts = new Map<string, number>();
  for (const node of props.nodes ?? []) {
    const key = (node.status || 'unknown').toLowerCase();
    counts.set(key, (counts.get(key) ?? 0) + 1);
  }
  return STATUS_ORDER.filter((key) => counts.has(key)).map((key) => ({
    count: counts.get(key) ?? 0,
    dot: STATUS_VISUALS[key]?.dot ?? 'bg-muted-foreground',
    key,
    label: STATUS_VISUALS[key]?.label ?? key,
  }));
});

const zoom = ref(1);
const viewport = ref<HTMLElement | null>(null);
const fittedLayoutKey = ref('');
const panning = ref(false);
const panStart = { left: 0, top: 0, x: 0, y: 0 };

function round(value: number) {
  return Math.round(value * 10) / 10;
}

function componentLetter(index: number) {
  return index < 26 ? String.fromCharCode(65 + index) : `C${index + 1}`;
}

function componentName(index: number) {
  return graph.value.components.find((component) => component.index === index)?.name ?? `子图 ${componentLetter(index)}`;
}

function componentShortName(index: number) {
  return componentLetter(index);
}

function componentColor(index: number) {
  return graph.value.components.find((component) => component.index === index)?.colorClass ?? 'bg-sky-500';
}

function relationLabel(node: DagNodeView) {
  const inDegree = graph.value.nodeParents[node.id]?.length ?? 0;
  const outDegree = graph.value.nodeChildren[node.id]?.length ?? 0;
  if (inDegree === 0 && outDegree === 0) return '孤立节点';
  if (inDegree <= 1 && outDegree <= 1) return '1:1 链';
  if (inDegree <= 1 && outDegree > 1) return '1:N 扇出';
  if (inDegree > 1 && outDegree <= 1) return 'N:1 汇合';
  return 'N:N 交叉';
}

function reachableCount(startId: string, adjacency: Record<string, string[]>) {
  const seen = new Set<string>();
  const stack = [...(adjacency[startId] ?? [])];
  while (stack.length > 0) {
    const id = stack.pop();
    if (!id || seen.has(id)) continue;
    seen.add(id);
    stack.push(...(adjacency[id] ?? []));
  }
  return seen.size;
}

function emptyGraph(hasCycle = false, missing: string[] = []): GraphModel {
  return {
    components: [],
    edges: [],
    hasCycle,
    height: 0,
    layers: 0,
    layoutKey: '',
    missing,
    nodeChildren: {},
    nodeParents: {},
    nodes: [],
    relations: { chain: 0, fork: 0, isolated: 0, join: 0, mixed: 0 },
    stages: [],
    width: 0,
  };
}

function buildGraph(input: DagNodeView[]): GraphModel {
  const nodes: DagNodeView[] = [];
  const byId = new Map<string, DagNodeView>();
  const missing = new Set<string>();
  for (const raw of Array.isArray(input) ? input : []) {
    if (!raw?.id) continue;
    if (byId.has(raw.id)) {
      missing.add(`重复节点 ${raw.id}`);
      continue;
    }
    nodes.push(raw);
    byId.set(raw.id, raw);
  }
  if (nodes.length === 0) {
    return emptyGraph(false, [...missing]);
  }

  const parents = new Map<string, string[]>();
  const children = new Map<string, string[]>();
  for (const node of nodes) {
    parents.set(node.id, []);
    children.set(node.id, []);
  }
  const edges: Array<{ from: string; key: string; to: string }> = [];
  for (const node of nodes) {
    for (const dependency of new Set(node.dependsOn ?? [])) {
      if (dependency === node.id) {
        missing.add(`自依赖 ${node.id}`);
        continue;
      }
      if (!byId.has(dependency)) {
        missing.add(dependency);
        continue;
      }
      parents.get(node.id)?.push(dependency);
      children.get(dependency)?.push(node.id);
      edges.push({ from: dependency, key: `${dependency}->${node.id}`, to: node.id });
    }
  }

  // Kahn longest-path pass: dependencies are always placed in an earlier stage
  // than their dependents. Components keep this layering but are grouped
  // contiguously inside every stage.
  const indegree = new Map<string, number>();
  for (const node of nodes) {
    indegree.set(node.id, parents.get(node.id)?.length ?? 0);
  }
  const level = new Map<string, number>();
  for (const node of nodes) {
    level.set(node.id, 0);
  }
  const queue = nodes
    .filter((node) => (indegree.get(node.id) ?? 0) === 0)
    .map((node) => node.id);
  const queued = new Set(queue);
  let head = 0;
  const processed = new Set<string>();
  while (head < queue.length) {
    const id = queue[head++];
    if (!id || processed.has(id)) continue;
    processed.add(id);
    for (const child of children.get(id) ?? []) {
      level.set(child, Math.max(level.get(child) ?? 0, (level.get(id) ?? 0) + 1));
      const next = (indegree.get(child) ?? 0) - 1;
      indegree.set(child, next);
      if (next === 0 && !queued.has(child)) {
        queued.add(child);
        queue.push(child);
      }
    }
  }
  const hasCycle = processed.size < byId.size;
  if (hasCycle) {
    let nextLevel = 0;
    for (const value of level.values()) {
      nextLevel = Math.max(nextLevel, value);
    }
    nextLevel += 1;
    for (const node of nodes) {
      if (!processed.has(node.id)) {
        level.set(node.id, nextLevel++);
      }
    }
  }

  // Connected components over the undirected dependency graph.
  const componentOf = new Map<string, number>();
  const components: GraphComponent[] = [];
  for (const node of nodes) {
    if (componentOf.has(node.id)) continue;
    const index = components.length;
    const stack = [node.id];
    const members: string[] = [];
    componentOf.set(node.id, index);
    while (stack.length > 0) {
      const current = stack.pop();
      if (!current) continue;
      members.push(current);
      for (const next of [...(parents.get(current) ?? []), ...(children.get(current) ?? [])]) {
        if (!componentOf.has(next)) {
          componentOf.set(next, index);
          stack.push(next);
        }
      }
    }
    const only = members.length === 1 ? members[0] : undefined;
    const isolated = Boolean(
      only
      && (parents.get(only)?.length ?? 0) === 0
      && (children.get(only)?.length ?? 0) === 0,
    );
    components.push({
      colorClass: COMPONENT_COLORS[index % COMPONENT_COLORS.length] ?? 'bg-sky-500',
      index,
      isolated,
      name: '',
      nodeCount: members.length,
    });
  }
  for (const component of components) {
    const letter = componentLetter(component.index);
    component.name = component.isolated ? `独立节点 ${letter}` : `子图 ${letter}`;
  }

  const levelValues = [...new Set(nodes.map((node) => level.get(node.id) ?? 0))].sort((a, b) => a - b);
  const stageIndex = new Map(levelValues.map((value, index) => [value, index]));
  const stageCount = levelValues.length;
  const layers = new Map<number, LayoutVertex[]>();
  const vertices = new Map<string, LayoutVertex>();
  const pushVertex = (vertex: LayoutVertex) => {
    const list = layers.get(vertex.stage) ?? [];
    list.push(vertex);
    layers.set(vertex.stage, list);
    vertices.set(vertex.id, vertex);
  };

  for (const node of nodes) {
    pushVertex({
      centerY: 0,
      component: componentOf.get(node.id) ?? 0,
      height: NODE_HEIGHT,
      id: node.id,
      node,
      stage: stageIndex.get(level.get(node.id) ?? 0) ?? 0,
      x: 0,
      y: 0,
    });
  }

  // Route long edges through invisible vertices in each intermediate stage.
  // This is a lightweight Sugiyama pass: it keeps an edge from cutting across
  // node boxes and gives branching/merging edges deterministic routing lanes.
  const segments: SegmentDef[] = [];
  const chains = new Map<string, string[]>();
  const up = new Map<string, string[]>();
  const down = new Map<string, string[]>();
  const addNeighbor = (map: Map<string, string[]>, key: string, value: string) => {
    const list = map.get(key) ?? [];
    list.push(value);
    map.set(key, list);
  };
  if (!hasCycle) {
    for (const edge of edges) {
      const source = vertices.get(edge.from);
      const target = vertices.get(edge.to);
      if (!source || !target) continue;
      const chain = [source.id];
      for (let stage = source.stage + 1; stage < target.stage; stage++) {
        const dummyId = `__edge:${edge.key}:${stage}`;
        pushVertex({
          centerY: 0,
          component: source.component,
          height: DUMMY_HEIGHT,
          id: dummyId,
          node: null,
          stage,
          x: 0,
          y: 0,
        });
        chain.push(dummyId);
      }
      chain.push(target.id);
      chains.set(edge.key, chain);
      for (let index = 0; index < chain.length - 1; index++) {
        const from = chain[index];
        const to = chain[index + 1];
        if (!from || !to) continue;
        segments.push({ edgeKey: edge.key, from, to });
        addNeighbor(down, from, to);
        addNeighbor(up, to, from);
      }
    }
  }

  // Barycenter sweeps reduce edge crossings while keeping every connected
  // component as one contiguous vertical block in each stage.
  for (let sweep = 0; sweep < 8; sweep++) {
    const downward = sweep % 2 === 0;
    const order = [...Array.from({ length: stageCount }, (_, index) => index)];
    if (!downward) order.reverse();
    for (const stage of order) {
      const neighborStage = downward ? stage - 1 : stage + 1;
      if (neighborStage < 0 || neighborStage >= stageCount) continue;
      const neighborPositions = new Map(
        (layers.get(neighborStage) ?? []).map((vertex, index) => [vertex.id, index]),
      );
      const grouped = new Map<number, Array<{ barycenter: number; index: number; vertex: LayoutVertex }>>();
      (layers.get(stage) ?? []).forEach((vertex, index) => {
        const neighbors = (downward ? up.get(vertex.id) : down.get(vertex.id)) ?? [];
        const positions = neighbors
          .map((neighbor) => neighborPositions.get(neighbor))
          .filter((position): position is number => position !== undefined);
        const barycenter = positions.length > 0
          ? positions.reduce((sum, position) => sum + position, 0) / positions.length
          : index;
        const group = grouped.get(vertex.component) ?? [];
        group.push({ barycenter, index, vertex });
        grouped.set(vertex.component, group);
      });
      const sorted: LayoutVertex[] = [];
      for (const component of components) {
        const group = grouped.get(component.index);
        if (!group) continue;
        group.sort((left, right) => left.barycenter - right.barycenter || left.index - right.index);
        sorted.push(...group.map((item) => item.vertex));
      }
      layers.set(stage, sorted);
    }
  }

  // Vertical coordinates: each stage is centered inside the common canvas.
  let innerHeight = NODE_HEIGHT;
  for (let stage = 0; stage < stageCount; stage++) {
    const list = layers.get(stage) ?? [];
    const total = list.reduce((sum, vertex) => sum + vertex.height, 0) + Math.max(0, list.length - 1) * ROW_GAP;
    innerHeight = Math.max(innerHeight, total);
  }
  const stageX = (stage: number) => PAD_X + stage * (NODE_WIDTH + COLUMN_GAP);
  const positionedNodes: PositionedNode[] = [];
  for (let stage = 0; stage < stageCount; stage++) {
    const list = layers.get(stage) ?? [];
    const total = list.reduce((sum, vertex) => sum + vertex.height, 0) + Math.max(0, list.length - 1) * ROW_GAP;
    let cursor = PAD_Y + (innerHeight - total) / 2;
    for (const vertex of list) {
      vertex.x = stageX(stage);
      vertex.y = cursor;
      vertex.centerY = cursor + vertex.height / 2;
      if (vertex.node) {
        positionedNodes.push({
          component: vertex.component,
          layer: stage,
          node: vertex.node,
          x: vertex.x,
          y: vertex.y,
        });
      }
      cursor += vertex.height + ROW_GAP;
    }
  }

  const width = PAD_X * 2 + stageCount * NODE_WIDTH + Math.max(0, stageCount - 1) * COLUMN_GAP;
  const height = PAD_Y * 2 + innerHeight;

  const stages: GraphStage[] = [];
  for (let stage = 0; stage < stageCount; stage++) {
    const realNodes = (layers.get(stage) ?? []).filter((vertex) => vertex.node).map((vertex) => vertex.node!);
    stages.push({
      attention: realNodes.filter((node) => ['blocked', 'canceled', 'failed', 'unknown'].includes((node.status ?? '').toLowerCase())).length,
      count: realNodes.length,
      index: stage,
      retryWaiting: realNodes.filter((node) => (node.status ?? '').toLowerCase() === 'retry_wait').length,
      running: realNodes.filter((node) => (node.status ?? '').toLowerCase() === 'running').length,
      succeeded: realNodes.filter((node) => (node.status ?? '').toLowerCase() === 'succeeded').length,
      x: stageX(stage),
    });
  }

  const arrowFor = (endX: number, endY: number) =>
    `M ${round(endX - 10)} ${round(endY - 5)} L ${round(endX)} ${round(endY)} L ${round(endX - 10)} ${round(endY + 5)} Z`;

  const finalEdges: GraphEdge[] = [];
  if (hasCycle) {
    for (const edge of edges) {
      const source = vertices.get(edge.from);
      const target = vertices.get(edge.to);
      if (!source || !target) continue;
      const startX = source.x + NODE_WIDTH;
      const startY = source.centerY;
      const endX = target.x - 2;
      const endY = target.centerY;
      const bend = Math.max(48, Math.abs(endX - startX) * 0.38);
      const path = endX >= startX + 12
        ? `M ${round(startX)} ${round(startY)} C ${round(startX + bend)} ${round(startY)}, ${round(endX - bend)} ${round(endY)}, ${round(endX)} ${round(endY)}`
        : `M ${round(startX)} ${round(startY)} C ${round(startX + 70)} ${round(startY + 68)}, ${round(endX - 70)} ${round(endY + 68)}, ${round(endX)} ${round(endY)}`;
      finalEdges.push({ arrow: arrowFor(endX, endY), from: edge.from, key: edge.key, path, to: edge.to });
    }
  } else {
    // Distribute edge endpoints along the right/left node borders. Without
    // this, every edge of a fan-out/fan-in shares one pixel and visually
    // collapses into a single stroke.
    const outgoing = new Map<string, SegmentDef[]>();
    const incoming = new Map<string, SegmentDef[]>();
    for (const segment of segments) {
      const outList = outgoing.get(segment.from) ?? [];
      outList.push(segment);
      outgoing.set(segment.from, outList);
      const inList = incoming.get(segment.to) ?? [];
      inList.push(segment);
      incoming.set(segment.to, inList);
    }
    const segmentKey = (segment: SegmentDef) => `${segment.edgeKey}#${segment.from}->${segment.to}`;
    const starts = new Map<string, Point>();
    const ends = new Map<string, Point>();
    for (const vertex of vertices.values()) {
      const outList = [...(outgoing.get(vertex.id) ?? [])].sort((left, right) =>
        (vertices.get(left.to)?.centerY ?? 0) - (vertices.get(right.to)?.centerY ?? 0)
        || left.edgeKey.localeCompare(right.edgeKey));
      const inList = [...(incoming.get(vertex.id) ?? [])].sort((left, right) =>
        (vertices.get(left.from)?.centerY ?? 0) - (vertices.get(right.from)?.centerY ?? 0)
        || left.edgeKey.localeCompare(right.edgeKey));
      const port = (list: SegmentDef[], index: number) => {
        if (!vertex.node || list.length <= 1) return vertex.centerY;
        const usable = Math.max(0, NODE_HEIGHT - 34);
        const step = Math.min(18, usable / (list.length - 1));
        return vertex.centerY + (index - (list.length - 1) / 2) * step;
      };
      outList.forEach((segment, index) => {
        starts.set(segmentKey(segment), {
          x: vertex.node ? vertex.x + NODE_WIDTH : vertex.x + NODE_WIDTH / 2,
          y: port(outList, index),
        });
      });
      inList.forEach((segment, index) => {
        ends.set(segmentKey(segment), {
          x: vertex.node ? vertex.x : vertex.x + NODE_WIDTH / 2,
          y: port(inList, index),
        });
      });
    }
    for (const edge of edges) {
      const chain = chains.get(edge.key) ?? [];
      const points: Point[] = [];
      for (let index = 0; index < chain.length - 1; index++) {
        const from = chain[index];
        const to = chain[index + 1];
        if (!from || !to) continue;
        const segment: SegmentDef = { edgeKey: edge.key, from, to };
        const start = starts.get(segmentKey(segment));
        const end = ends.get(segmentKey(segment));
        if (!start || !end) continue;
        if (points.length === 0) points.push(start);
        points.push(end);
      }
      if (points.length === 0) continue;
      let path = `M ${round(points[0]!.x)} ${round(points[0]!.y)}`;
      for (let index = 1; index < points.length; index++) {
        const previous = points[index - 1]!;
        const current = points[index]!;
        const handle = Math.max(18, Math.min(90, Math.abs(current.x - previous.x) * 0.5));
        path += ` C ${round(previous.x + handle)} ${round(previous.y)}, ${round(current.x - handle)} ${round(current.y)}, ${round(current.x)} ${round(current.y)}`;
      }
      const tail = points[points.length - 1]!;
      finalEdges.push({ arrow: arrowFor(tail.x, tail.y), from: edge.from, key: edge.key, path, to: edge.to });
    }
  }

  const relations: RelationCounts = { chain: 0, fork: 0, isolated: 0, join: 0, mixed: 0 };
  const nodeParents: Record<string, string[]> = {};
  const nodeChildren: Record<string, string[]> = {};
  for (const node of nodes) {
    const inDegree = parents.get(node.id)?.length ?? 0;
    const outDegree = children.get(node.id)?.length ?? 0;
    nodeParents[node.id] = [...(parents.get(node.id) ?? [])];
    nodeChildren[node.id] = [...(children.get(node.id) ?? [])];
    if (inDegree === 0 && outDegree === 0) {
      relations.isolated++;
    } else if (inDegree <= 1 && outDegree <= 1) {
      relations.chain++;
    } else if (inDegree <= 1 && outDegree > 1) {
      relations.fork++;
    } else if (inDegree > 1 && outDegree <= 1) {
      relations.join++;
    } else {
      relations.mixed++;
    }
  }

  return {
    components,
    edges: finalEdges,
    hasCycle,
    height,
    layers: stageCount,
    layoutKey: `${nodes.map((node) => node.id).join(',')}|${edges.map((edge) => edge.key).join(',')}`,
    missing: [...missing],
    nodeChildren,
    nodeParents,
    nodes: positionedNodes,
    relations,
    stages,
    width,
  };
}

function isSelected(id: string) {
  return selectedNodeId.value === id;
}

/** Prefer the measured attempt duration; fall back to no value instead of showing a configured delay as elapsed time. */
function nodeDuration(node: DagNodeView) {
  return attemptDurations.value.get(node.id) ?? null;
}

function edgeConnected(edge: GraphEdge) {
  if (!selectedNodeId.value) return false;
  return edge.from === selectedNodeId.value || edge.to === selectedNodeId.value;
}

function edgeClass(edge: GraphEdge) {
  if (!selectedNodeId.value) return 'text-muted-foreground';
  return edgeConnected(edge) ? 'text-primary' : 'text-muted-foreground opacity-25';
}

function edgeWidth(edge: GraphEdge) {
  return edgeConnected(edge) ? 2.2 : 1.5;
}

function nodeBorderClass(node: DagNodeView) {
  switch ((node.status ?? '').toLowerCase()) {
    case 'failed':
      return 'border-red-500/70 hover:border-red-400';
    case 'ready':
    case 'running':
      return 'border-sky-500/70 hover:border-sky-400';
    case 'succeeded':
      return 'border-emerald-500/70 hover:border-emerald-400';
    case 'blocked':
    case 'unknown':
    case 'retry_wait':
      return 'border-amber-500/70 hover:border-amber-400';
    default:
      return 'border-border hover:border-primary/60';
  }
}

function nodeAccentClass(node: DagNodeView) {
  switch ((node.status ?? '').toLowerCase()) {
    case 'failed':
      return 'bg-red-500';
    case 'ready':
    case 'running':
      return 'bg-sky-500';
    case 'succeeded':
      return 'bg-emerald-500';
    case 'blocked':
    case 'unknown':
    case 'retry_wait':
      return 'bg-amber-500';
    default:
      return 'bg-muted-foreground/50';
  }
}

function toggleNode(id: string) {
  emit('update:modelValue', isSelected(id) ? '' : id);
}

function clearSelection() {
  emit('update:modelValue', '');
}

function normalizeZoom(value: number) {
  return Math.max(MIN_ZOOM, Math.min(MAX_ZOOM, Math.round(value * 100) / 100));
}

function zoomIn() {
  zoom.value = normalizeZoom(zoom.value + 0.1);
}

function zoomOut() {
  zoom.value = normalizeZoom(zoom.value - 0.1);
}

async function fitGraph() {
  const available = (viewport.value?.clientWidth ?? 0) - 24;
  if (available > 0 && graph.value.width > 0) {
    zoom.value = normalizeZoom(Math.min(MAX_FIT_ZOOM, available / graph.value.width));
  } else {
    zoom.value = 1;
  }
  await nextTick();
  viewport.value?.scrollTo?.({ left: 0, top: 0 });
}

function onPointerDown(event: PointerEvent) {
  if (event.button !== 0) return;
  const target = event.target as HTMLElement | null;
  if (target?.closest('button')) return;
  const element = viewport.value;
  if (!element) return;
  panning.value = true;
  panStart.left = element.scrollLeft;
  panStart.top = element.scrollTop;
  panStart.x = event.clientX;
  panStart.y = event.clientY;
  element.setPointerCapture?.(event.pointerId);
}

function onPointerMove(event: PointerEvent) {
  if (!panning.value) return;
  const element = viewport.value;
  if (!element) return;
  element.scrollLeft = panStart.left - (event.clientX - panStart.x);
  element.scrollTop = panStart.top - (event.clientY - panStart.y);
}

function endPan(event: PointerEvent) {
  if (!panning.value) return;
  panning.value = false;
  const element = viewport.value;
  if (element?.hasPointerCapture?.(event.pointerId)) {
    element.releasePointerCapture(event.pointerId);
  }
}

function onWheel(event: WheelEvent) {
  if (!event.ctrlKey && !event.metaKey) return;
  event.preventDefault();
  zoom.value = normalizeZoom(zoom.value + (event.deltaY < 0 ? 0.1 : -0.1));
}

watch(
  () => graph.value.layoutKey,
  async (key, oldKey) => {
    if (!key || key === oldKey || key === fittedLayoutKey.value) return;
    fittedLayoutKey.value = key;
    await nextTick();
    await fitGraph();
  },
  { immediate: true },
);
</script>

<template>
  <section class="overflow-hidden rounded-lg border border-border" data-dag-graph aria-labelledby="dag-graph-title">
    <div class="flex flex-wrap items-center justify-between gap-2 border-b border-border bg-background-deep/50 px-3 py-2">
      <div class="flex min-w-0 flex-wrap items-center gap-x-3 gap-y-1">
        <h4 id="dag-graph-title" class="text-sm font-semibold text-foreground">DAG Graph</h4>
        <span class="text-xs text-muted-foreground">
          {{ graph.nodes.length }} 个节点 · {{ graph.edges.length }} 条有向边 · {{ graph.layers }} 个 Stage · {{ graph.components.length }} 个子图
        </span>
        <span class="hidden text-[11px] text-muted-foreground lg:inline">依赖（左）→ 下游（右）</span>
      </div>
      <div class="flex items-center gap-1.5" role="group" aria-label="DAG Graph 缩放">
        <button
          type="button"
          class="h-7 w-7 rounded border border-border bg-background text-sm text-foreground transition-colors hover:border-primary/60 hover:text-primary"
          title="缩小"
          aria-label="缩小 DAG Graph"
          @click="zoomOut"
        >
          −
        </button>
        <span class="w-10 text-center font-mono text-[11px] text-muted-foreground">{{ Math.round(zoom * 100) }}%</span>
        <button
          type="button"
          class="h-7 w-7 rounded border border-border bg-background text-sm text-foreground transition-colors hover:border-primary/60 hover:text-primary"
          title="放大"
          aria-label="放大 DAG Graph"
          @click="zoomIn"
        >
          +
        </button>
        <button
          type="button"
          class="h-7 rounded border border-border bg-background px-2 text-[11px] text-foreground transition-colors hover:border-primary/60 hover:text-primary"
          title="适应可用宽度"
          @click="fitGraph"
        >
          适应
        </button>
      </div>
    </div>

    <div v-if="graph.nodes.length > 0" class="flex flex-wrap items-center gap-x-3 gap-y-1 border-b border-border bg-background-deep/25 px-3 py-1.5 text-[11px] text-muted-foreground">
      <span v-for="item in statusLegend" :key="item.key" class="inline-flex items-center gap-1.5">
        <span class="h-1.5 w-1.5 rounded-full" :class="item.dot"></span>
        {{ item.label }} {{ item.count }}
      </span>
      <span class="ml-auto hidden sm:inline">拖拽空白平移 · Ctrl/⌘ + 滚轮缩放 · 点击节点高亮关联边</span>
    </div>

    <div v-if="graph.nodes.length > 0" class="flex flex-wrap items-center gap-x-3 gap-y-1 border-b border-border px-3 py-1.5 text-[11px] text-muted-foreground" aria-label="DAG 关系与子图">
      <span data-dag-relation-count="chain" class="inline-flex items-center gap-1">1:1 链 <strong class="font-mono text-foreground">{{ graph.relations.chain }}</strong></span>
      <span data-dag-relation-count="fork" class="inline-flex items-center gap-1">1:N 扇出 <strong class="font-mono text-foreground">{{ graph.relations.fork }}</strong></span>
      <span data-dag-relation-count="join" class="inline-flex items-center gap-1">N:1 汇合 <strong class="font-mono text-foreground">{{ graph.relations.join }}</strong></span>
      <span data-dag-relation-count="mixed" class="inline-flex items-center gap-1">N:N 交叉 <strong class="font-mono text-foreground">{{ graph.relations.mixed }}</strong></span>
      <span data-dag-relation-count="isolated" class="inline-flex items-center gap-1">孤立 <strong class="font-mono text-foreground">{{ graph.relations.isolated }}</strong></span>
      <span class="mx-1 hidden h-3 w-px bg-border sm:inline"></span>
      <span
        v-for="component in graph.components"
        :key="component.index"
        class="inline-flex items-center gap-1.5"
        :title="component.name"
      >
        <span class="h-1.5 w-1.5 rounded-full" :class="component.colorClass"></span>
        {{ component.name }} {{ component.nodeCount }}
      </span>
    </div>

    <div v-if="graph.nodes.length === 0" class="px-4 py-8 text-sm text-muted-foreground">
      当前计划没有节点，无法绘制 DAG Graph。
    </div>
    <div
      v-else
      ref="viewport"
      class="max-h-[560px] overflow-auto bg-background-deep/20 p-3"
      :class="panning ? 'cursor-grabbing' : 'cursor-grab'"
      @pointercancel="endPan"
      @pointerdown="onPointerDown"
      @pointermove="onPointerMove"
      @pointerup="endPan"
      @wheel="onWheel"
    >
      <div
        class="mx-auto"
        :style="{ height: `${Math.max(1, Math.round(graph.height * zoom))}px`, width: `${Math.max(1, Math.round(graph.width * zoom))}px` }"
      >
        <div
          class="relative"
          :style="{ height: `${graph.height}px`, transform: `scale(${zoom})`, transformOrigin: 'top left', width: `${graph.width}px` }"
        >
          <div
            v-for="stage in graph.stages"
            :key="`stage-${stage.index}`"
            class="pointer-events-none absolute bottom-0 top-0 rounded-md border border-border/50 bg-background-deep/25"
            :data-dag-stage="stage.index"
            :style="{ left: `${stage.x - 16}px`, width: `${NODE_WIDTH + 32}px` }"
          >
            <div class="flex flex-wrap items-center justify-between gap-x-2 gap-y-0.5 px-2 py-1.5 text-[10px] tracking-[0.14em] text-muted-foreground uppercase">
              <span>Stage {{ stage.index }}</span>
              <span class="normal-case tracking-normal">{{ stage.count }} 节点</span>
              <span v-if="stage.count > 0" class="w-full normal-case tracking-normal">
                {{ stage.succeeded }}/{{ stage.count }} 成功
                <template v-if="stage.running > 0"> · 运行 {{ stage.running }}</template>
                <template v-if="stage.retryWaiting > 0"> · 重试等待 {{ stage.retryWaiting }}</template>
                <template v-if="stage.attention > 0"> · 异常 {{ stage.attention }}</template>
              </span>
            </div>
          </div>

          <svg
            class="pointer-events-none absolute inset-0 overflow-visible"
            :height="graph.height"
            :width="graph.width"
            :viewBox="`0 0 ${graph.width} ${graph.height}`"
            aria-hidden="true"
          >
            <g
              v-for="edge in graph.edges"
              :key="edge.key"
              :class="edgeClass(edge)"
              :data-dag-edge="edge.key"
              :data-dag-edge-from="edge.from"
              :data-dag-edge-to="edge.to"
            >
              <path
                :d="edge.path"
                fill="none"
                stroke="currentColor"
                stroke-linecap="round"
                :stroke-width="edgeWidth(edge)"
              />
              <path data-dag-arrow :d="edge.arrow" fill="currentColor" />
            </g>
          </svg>

          <button
            v-for="item in graph.nodes"
            :key="item.node.id"
            type="button"
            class="absolute flex flex-col overflow-hidden rounded-lg border-2 bg-background px-3 py-2 text-left shadow-sm transition-[border-color,box-shadow] hover:shadow-md"
            :class="[nodeBorderClass(item.node), isSelected(item.node.id) ? 'ring-2 ring-primary/50' : '']"
            :style="{ height: `${NODE_HEIGHT}px`, left: `${item.x}px`, top: `${item.y}px`, width: `${NODE_WIDTH}px` }"
            :aria-label="`DAG 节点 ${item.node.title || item.node.id}，状态 ${item.node.status || '未知'}`"
            :aria-pressed="isSelected(item.node.id)"
            :data-dag-component="componentShortName(item.component)"
            :data-dag-node="item.node.id"
            :data-dag-node-id="item.node.id"
            @click="toggleNode(item.node.id)"
          >
            <span class="absolute bottom-0 left-0 top-0 w-1" :class="nodeAccentClass(item.node)"></span>
            <div class="flex min-w-0 items-start justify-between gap-2 pl-1">
              <div class="min-w-0">
                <div class="truncate text-[13px] font-semibold leading-5 text-foreground" :title="item.node.title || item.node.id">
                  {{ item.node.title || item.node.id }}
                </div>
                <div class="truncate font-mono text-[10px] leading-4 text-muted-foreground" :title="item.node.id">
                  {{ item.node.id }}
                </div>
              </div>
              <StatusPill class="shrink-0" :status="item.node.status" />
            </div>
            <div class="mt-auto flex min-w-0 flex-wrap items-center gap-x-2 gap-y-1 pl-1 text-[10px] text-muted-foreground">
              <span v-if="graph.components.length > 1" class="inline-flex items-center gap-1" :title="componentName(item.component)">
                <span class="h-1.5 w-1.5 rounded-full" :class="componentColor(item.component)"></span>{{ componentShortName(item.component) }}
              </span>
              <span v-if="item.node.kind" class="rounded border border-border bg-background-deep px-1.5 py-0.5 font-mono">
                {{ item.node.kind }}
              </span>
              <span v-if="item.node.toolName" class="min-w-0 max-w-[96px] truncate font-mono" :title="item.node.toolName">
                {{ item.node.toolName }}
              </span>
              <span
                v-if="(attemptCounts.get(item.node.id) ?? 0) > 1"
                class="rounded bg-amber-500/15 px-1.5 py-0.5 font-mono text-amber-700 dark:text-amber-300"
              >
                尝试 {{ attemptCounts.get(item.node.id) }}
              </span>
              <span v-if="nodeDuration(item.node) !== null" class="ml-auto shrink-0 font-mono">
                {{ formatDurationMs(nodeDuration(item.node)) }}
              </span>
            </div>
          </button>
        </div>
      </div>
    </div>

    <div v-if="selectedNode" class="border-t border-border bg-primary/5 px-3 py-2">
      <div class="flex flex-wrap items-center gap-2 text-xs">
        <span class="font-semibold text-foreground">{{ selectedNode.title || selectedNode.id }}</span>
        <span class="break-all font-mono text-[10px] text-muted-foreground">{{ selectedNode.id }}</span>
        <StatusPill :status="selectedNode.status" />
        <button
          type="button"
          class="ml-auto rounded border border-border bg-background px-2 py-0.5 text-[11px] text-foreground transition-colors hover:border-primary/60 hover:text-primary"
          @click="clearSelection"
        >
          取消选中
        </button>
      </div>
      <div class="mt-1 flex flex-wrap gap-x-4 gap-y-1 text-[11px] text-muted-foreground">
        <span>子图 {{ selectedComponentName }}</span>
        <span>关系 {{ relationLabel(selectedNode) }}</span>
        <span>类型 {{ selectedNode.kind || '—' }}</span>
        <span>工具 {{ selectedNode.toolName || '—' }}</span>
        <span>入边 {{ selectedIncoming }} · 出边 {{ selectedOutgoing }}</span>
        <span>祖先 {{ selectedAncestors }} · 后代 {{ selectedDescendants }}</span>
        <span>耗时 {{ formatDurationMs(nodeDuration(selectedNode)) }}</span>
        <span v-if="selectedNode.timeoutMs">超时预算 {{ formatDurationMs(selectedNode.timeoutMs) }}</span>
        <span>尝试 {{ attemptCounts.get(selectedNode.id) ?? 0 }} / 自动上限 {{ selectedNode.maxAttempts ?? '—' }} 次</span>
        <span v-if="selectedNode.retryCount">已重试 {{ selectedNode.retryCount }} 次</span>
        <span v-if="selectedNode.nextAttemptAt">下次重试 {{ formatDateTime(selectedNode.nextAttemptAt) }}</span>
        <span class="break-all font-mono">attemptId {{ selectedNode.attemptId || '—' }}</span>
      </div>
    </div>

    <div v-if="graph.missing.length > 0 || graph.hasCycle" class="border-t border-border bg-amber-500/10 px-3 py-2 text-[11px] text-amber-700 dark:text-amber-300">
      <span v-if="graph.hasCycle">检测到循环依赖，Graph 布局已降级展示。</span>
      <span v-if="graph.missing.length > 0">依赖或节点数据异常：{{ graph.missing.join('、') }}。</span>
    </div>
    <div v-if="graph.nodes.length === 1" class="border-t border-border px-3 py-2 text-[11px] text-muted-foreground">
      当前计划只有 1 个节点、没有依赖边；多节点 DAG 会在这里显示节点框、Stage 分层与有向箭头。
    </div>
    <div v-else-if="graph.nodes.length > 1" class="border-t border-border px-3 py-2 text-[11px] text-muted-foreground">
      跨层边通过虚拟中转点绕开中间节点，分支/汇合端点分散在节点边缘；点击节点可高亮其入边、出边和上下游数量。下方“节点明细”与 Attempts 保留完整字段。
    </div>
  </section>
</template>
