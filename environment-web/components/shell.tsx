'use client';

import { useEffect, useState } from 'react';
import {
  Activity, Boxes, Database, Layers3, LayoutDashboard, List, Network,
  PanelLeftClose, PanelLeftOpen, Route, Server,
} from 'lucide-react';
import { SettingsLink } from '@/components/settings-link';
import { snapshotPage } from '@/components/snapshot-page';
import { currentSnapshot, loadedSnapshot } from '@/lib/runtime-snapshots';
import { formatBeijingDate } from '@/lib/datetime';

const ServerTabs = snapshotPage<{ active: string }>(['ecs-snapshot.json'], () =>
  import('./server-tabs').then(module => ({ default: module.ServerTabs })),
);

const NAV_COLLAPSE_KEY = 'atlas:nav-collapsed';

export function Shell({
  children,
  active = 'dashboard',
}: {
  children: React.ReactNode;
  active?: string;
}) {
  const [navCollapsed, setNavCollapsed] = useState(false);
  useEffect(() => {
    try {
      setNavCollapsed(window.localStorage.getItem(NAV_COLLAPSE_KEY) === '1');
    } catch {
      // 本地存储不可用时保持默认展开
    }
  }, []);
  function toggleNav() {
    setNavCollapsed((previous) => {
      const next = !previous;
      try {
        window.localStorage.setItem(NAV_COLLAPSE_KEY, next ? '1' : '0');
      } catch {
        // 本地存储不可用时仅切换当前会话
      }
      return next;
    });
  }
  const [inventoryDate, setInventoryDate] = useState<string>();
  useEffect(() => {
    let mounted = true;
    currentSnapshot().then(manifest => {
      if (mounted) setInventoryDate(manifest.inventoryDate);
    }).catch(() => {});
    return () => { mounted = false; };
  }, []);
  const snapshotDate =
    active === 'topology'
      ? '实时查询'
      : active === 'clb'
        ? formatBeijingDate(loadedSnapshot<{ collectedAt?: string }>('clb-snapshot.json')?.collectedAt, '未采集')
        : active === 'jumpserver'
          ? formatBeijingDate((loadedSnapshot<{ collectedAt?: string }>('jumpserver-assets.json') ?? loadedSnapshot<{ collectedAt?: string }>('jumpserver-snapshot.json'))?.collectedAt)
          : active === 'datacenter'
            ? formatBeijingDate(loadedSnapshot<{ collectedAt?: string }>('server-specs.json')?.collectedAt, '未采集')
            : (active.startsWith('ecs-') || active.startsWith('server-'))
              ? formatBeijingDate(loadedSnapshot<{ fetchedAt?: string }>('ecs-snapshot.json')?.fetchedAt)
              : active === 'repos'
                ? formatBeijingDate(loadedSnapshot<{ accessDate?: string }>('repositories.json')?.accessDate)
                : formatBeijingDate(inventoryDate, '—');
  return (
    <div className={'shell' + (navCollapsed ? ' is-nav-collapsed' : '')}>
      <aside className="sidebar">
        <a href="/" className="brand">
          <span className="brand-icon">
            <Boxes size={24} />
          </span>
          <span>
            Application Atlas<small>应用架构图谱</small>
          </span>
        </a>
        <div className="nav-label">工作空间</div>
        <nav>
          <a className={active === 'dashboard' ? 'active' : ''} href="/" title={navCollapsed ? '环境总览' : undefined}>
            <LayoutDashboard size={18} />
            环境总览
          </a>
          <a className={active === 'apps' ? 'active' : ''} href="/applications" title={navCollapsed ? '应用列表' : undefined}>
            <List size={18} />
            应用列表
          </a>
          <a className={active === 'deployment-units' ? 'active' : ''} href="/deployment-units" title={navCollapsed ? '部署单元' : undefined}>
            <Layers3 size={18} />
            部署单元
          </a>
          <a className={active === 'api-monitoring' ? 'active' : ''} href="/api-monitoring" title={navCollapsed ? 'API 监测' : undefined}>
            <Activity size={18} />
            API 监测
          </a>
          <a className={active === 'topology' ? 'active' : ''} href="/topology" title={navCollapsed ? '拓扑路径查询' : undefined}>
            <Route size={18} />
            拓扑路径查询
          </a>
          <a
            className={active === 'repos' ? 'active' : ''}
            href="/repositories"
            title={navCollapsed ? '代码库全景' : undefined}
          >
            <Boxes size={18} />
            代码库全景
          </a>
          <a
            className={active.startsWith('ecs-') || active.startsWith('server-') || active === 'datacenter' ? 'active' : ''}
            href="/servers"
            title={navCollapsed ? '服务器资源' : undefined}
          >
            <Server size={18} />
            服务器资源
          </a>
          <a className={active === 'dms' ? 'active' : ''} href="/aliyun/dms" title={navCollapsed ? '阿里云DMS资源' : undefined}>
            <Database size={18} />
            阿里云DMS资源
          </a>
          <a
            className={active === 'clb' ? 'active' : ''}
            href="/aliyun/clb"
            title={navCollapsed ? 'CLB 全景' : undefined}
          >
            <Network size={18} />
            CLB 全景
          </a>
          <a
            className={active === 'jumpserver' ? 'active' : ''}
            href="/jumpserver"
            title={navCollapsed ? 'JumpServer 纳管服务器' : undefined}
          >
            <Server size={18} />
            JumpServer 纳管服务器
          </a>
          <a
            className={active === 'resources' ? 'active' : ''}
            href="/resources"
            title={navCollapsed ? 'IP 资源全景' : undefined}
          >
            <Database size={18} />
            IP 资源全景
          </a>
        </nav>
        <button
          type="button"
          className="nav-toggle"
          onClick={toggleNav}
          aria-label={navCollapsed ? '展开导航' : '折叠导航'}
          aria-expanded={!navCollapsed}
          title={navCollapsed ? '展开导航' : '折叠导航'}
        >
          {navCollapsed ? <PanelLeftOpen size={18} /> : <PanelLeftClose size={18} />}
        </button>
        <div className="side-bottom">
          <span className="avatar">OP</span>
          <div>
            运维工作台<small>Infrastructure workspace</small>
          </div>
        </div>
      </aside>
      <div className="workspace">
        <header className="topbar">
          <SettingsLink />
          <span>
            工作空间 <b>/</b>{' '}
            {active === 'api-monitoring' ? 'API 监测' : active === 'topology' ? '拓扑路径查询' : active === 'clb' ? 'CLB 全景' : active === 'dms'
              ? '阿里云DMS资源'
              : active === 'resources'
              ? 'IP 资源全景'
              : active === 'settings'
                ? 'Settings · 数据同步'
                : active === 'jumpserver'
                  ? 'JumpServer 纳管服务器'
                  : active === 'datacenter' || active.startsWith('server-')
                    ? '服务器资源'
                    : active === 'ecs-summary'
                      ? '阿里云ECS资源汇总'
                      : active === 'ecs-list'
                        ? '阿里云ECS资源列表'
                        : active === 'repos'
                          ? '代码库全景'
                          : active === 'apps'
                            ? '应用列表'
                            : active === 'deployment-units'
                              ? '部署单元'
                            : '环境总览'}
          </span>
          <span className="snapshot">
            <i />
            快照模式 <b>·</b>{' '}
            {snapshotDate}
          </span>
        </header>
        {(active.startsWith('server-') || active === 'datacenter') && <ServerTabs active={active} />}
        {children}
      </div>
    </div>
  );
}
