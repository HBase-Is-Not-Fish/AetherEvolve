import type { RouteRecordRaw } from 'vue-router';

import { $t } from '#/locales';

const routes: RouteRecordRaw[] = [
  {
    meta: {
      icon: 'lucide:settings-2',
      order: 5,
      title: $t('page.system.title'),
    },
    name: 'AetherSystem',
    path: '/system',
    children: [
      {
        name: 'AetherUpdates',
        path: '/system/update',
        component: () => import('#/views/system/update/index.vue'),
        meta: {
          icon: 'lucide:refresh-cw',
          title: $t('page.system.update'),
        },
      },
    ],
  },
];

export default routes;
