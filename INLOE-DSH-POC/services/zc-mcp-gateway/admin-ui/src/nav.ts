import type { ComponentType, SVGProps } from 'react';
import {
  IconAudit, IconKnowledge, IconMemory, IconOverview, IconPackage,
  IconShield, IconSliders, IconToken, IconUsers,
} from './components/icons';

export interface NavItem {
  path: string;
  label: string;
  icon: ComponentType<SVGProps<SVGSVGElement> & { size?: number }>;
  tag?: string;
}
export interface NavGroup {
  title: string;
  items: NavItem[];
}

export const NAV: NavGroup[] = [
  {
    title: '总览',
    items: [{ path: '/', label: '平台概览', icon: IconOverview }],
  },
  {
    title: '运维监控',
    items: [{ path: '/audit', label: '审计日志', icon: IconAudit }],
  },
  {
    title: '权限与账号',
    items: [
      { path: '/users', label: '应用账号', icon: IconUsers },
      { path: '/tokens', label: '令牌管理', icon: IconToken },
      { path: '/policy', label: '角色与配额', icon: IconShield },
    ],
  },
  {
    title: '能力与扩展',
    items: [
      { path: '/packages', label: '扩展仓库', icon: IconPackage },
      { path: '/managed', label: '受管设置', icon: IconSliders },
    ],
  },
  {
    title: '记忆与知识',
    items: [
      { path: '/memories', label: '用户记忆', icon: IconMemory },
      { path: '/knowledge', label: '知识库', icon: IconKnowledge, tag: '规划中' },
    ],
  },
];

export const ALL_ITEMS: NavItem[] = NAV.flatMap((g) => g.items);