import type { RouteRecordRaw } from 'vue-router';

import { $t } from '#/locales';

const routes: RouteRecordRaw[] = [
  {
    name: 'AetherChat',
    path: '/chat',
    component: () => import('#/views/chat/index.vue'),
    meta: {
      icon: 'lucide:message-square',
      order: -2,
      title: $t('page.chat.title'),
    },
  },
  {
    name: 'AetherObservability',
    path: '/observability',
    component: () => import('#/views/observability/index.vue'),
    meta: {
      icon: 'lucide:activity',
      order: 0,
      title: $t('page.observability.title'),
    },
  },
  {
    name: 'AetherModels',
    path: '/models',
    component: () => import('#/views/models/index.vue'),
    meta: {
      icon: 'lucide:bot',
      order: 1,
      title: $t('page.models.title'),
    },
  },
];

export default routes;
