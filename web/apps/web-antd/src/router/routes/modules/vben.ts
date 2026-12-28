import type { RouteRecordRaw } from 'vue-router';

import {
  VBEN_ANTDV_NEXT_PREVIEW_URL,
  VBEN_DOC_URL,
  VBEN_ELE_PREVIEW_URL,
  VBEN_GITHUB_URL,
  VBEN_LOGO_URL,
  VBEN_NAIVE_PREVIEW_URL,
  VBEN_TD_PREVIEW_URL,
} from '@vben/constants';
import { SvgAntdvNextLogoIcon, SvgTDesignIcon } from '@vben/icons';

import { IFrameView } from '#/layouts';
import { $t } from '#/locales';

const AETHER_EVOLVE_GITHUB_URL = 'https://github.com/HBase-Is-Not-Fish/AetherEvolve';
const AETHER_EVOLVE_DOCS_URL = `${AETHER_EVOLVE_GITHUB_URL}/tree/main/docs`;

const routes: RouteRecordRaw[] = [
  {
    meta: {
      icon: 'lucide:library-big',
      order: 9998,
      title: $t('demos.vben.title'),
    },
    name: 'VbenProject',
    path: '/vben-admin',
    children: [
      {
        // 太衍的文档、代码、以及后续插件库/Agent库/skill库/官方套件库/友情链接，都作为本组 children 扩展。
        name: 'AetherProject',
        path: '/vben-admin/aether',
        meta: {
          icon: 'lucide:orbit',
          title: $t('demos.aether.title'),
        },
        children: [
          {
            name: 'AetherEvolveDocument',
            path: '/vben-admin/aether-document',
            component: IFrameView,
            meta: {
              icon: 'lucide:book-open-text',
              link: AETHER_EVOLVE_DOCS_URL,
              title: $t('demos.aether.document'),
            },
          },
          {
            name: 'AetherEvolveGithub',
            path: '/vben-admin/aether-github',
            component: IFrameView,
            meta: {
              icon: 'mdi:github',
              link: AETHER_EVOLVE_GITHUB_URL,
              title: $t('demos.aether.github'),
            },
          },
        ],
      },
      {
        name: 'VbenResources',
        path: '/vben-admin/vben',
        meta: {
          icon: VBEN_LOGO_URL,
          title: $t('demos.vben.resources'),
        },
        children: [
          {
            name: 'VbenDocument',
            path: '/vben-admin/document',
            component: IFrameView,
            meta: {
              icon: 'lucide:book-open-text',
              link: VBEN_DOC_URL,
              title: $t('demos.vben.document'),
            },
          },
          {
            name: 'VbenGithub',
            path: '/vben-admin/github',
            component: IFrameView,
            meta: {
              icon: 'mdi:github',
              link: VBEN_GITHUB_URL,
              title: $t('demos.vben.github'),
            },
          },
          {
            name: 'VbenAbout',
            path: '/vben-admin/vben/about',
            component: () => import('#/views/_core/about/index.vue'),
            meta: {
              icon: 'lucide:copyright',
              title: $t('demos.vben.about'),
            },
          },
          {
            name: 'VbenAntdVNext',
            path: '/vben-admin/antdv-next',
            component: IFrameView,
            meta: {
              badgeType: 'dot',
              icon: SvgAntdvNextLogoIcon,
              link: VBEN_ANTDV_NEXT_PREVIEW_URL,
              title: $t('demos.vben.antdv-next'),
            },
          },
          {
            name: 'VbenNaive',
            path: '/vben-admin/naive',
            component: IFrameView,
            meta: {
              badgeType: 'dot',
              icon: 'logos:naiveui',
              link: VBEN_NAIVE_PREVIEW_URL,
              title: $t('demos.vben.naive-ui'),
            },
          },
          {
            name: 'VbenTDesign',
            path: '/vben-admin/tdesign',
            component: IFrameView,
            meta: {
              badgeType: 'dot',
              icon: SvgTDesignIcon,
              link: VBEN_TD_PREVIEW_URL,
              title: $t('demos.vben.tdesign'),
            },
          },
          {
            name: 'VbenElementPlus',
            path: '/vben-admin/ele',
            component: IFrameView,
            meta: {
              badgeType: 'dot',
              icon: 'logos:element',
              link: VBEN_ELE_PREVIEW_URL,
              title: $t('demos.vben.element-plus'),
            },
          },
        ],
      },
    ],
  },
  {
    name: 'AetherEvolveAbout',
    path: '/aether-about',
    component: () => import('#/views/_core/about/aether.vue'),
    meta: {
      icon: 'lucide:copyright',
      title: $t('demos.vben.aether-about'),
      order: 9999,
    },
  },
  {
    name: 'Profile',
    path: '/profile',
    component: () => import('#/views/_core/profile/index.vue'),
    meta: {
      icon: 'lucide:user',
      hideInMenu: true,
      title: $t('page.auth.profile'),
    },
  },
];

export default routes;
