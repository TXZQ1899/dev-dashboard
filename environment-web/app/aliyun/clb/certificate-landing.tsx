'use client';

import { useState } from 'react';
import { useSearchParams } from 'next/navigation';
import { Shell } from '@/components/shell';
import { TenantFilter, resourceTenantId } from '@/components/tenant-filter';
import { clb, certificatesFromClb } from '@/lib/clb';
import { formatBeijingTime } from '@/lib/datetime';
import { CertificateView } from './clb-certificates';
import './clb.css';

const otherViews = [
  ['instances', 'CLB 实例'], ['dns', 'DNS 域名'], ['eip', '弹性公网 IP'], ['nat', 'NAT 网关'],
] as const;

export default function CertificateLanding() {
  const params = useSearchParams();
  const [query, setQuery] = useState(params.get('q') ?? '');
  const [tenant, setTenant] = useState(params.get('tenant') ?? '');
  const [expanded, setExpanded] = useState<Record<string, boolean>>({});
  function update(name: string, value: string) {
    const next = new URLSearchParams(window.location.search);
    if (value) next.set(name, value);
    else next.delete(name);
    window.history.replaceState(null, '', `?${next}`);
  }
  function link(view: string) {
    const next = new URLSearchParams(params.toString());
    next.set('view', view);
    return `?${next}`;
  }
  function expand() {
    const scoped = clb.instances.filter(row => !tenant || resourceTenantId(row) === tenant);
    const keys = certificatesFromClb(scoped, query).flatMap(certificate => [
      certificate.key,
      ...certificate.instances.flatMap(({ instance, listeners }) =>
        listeners.map(listener => `${certificate.key}-${instance.id}-${listener.protocol}-${listener.port}`),
      ),
    ]);
    setExpanded(Object.fromEntries(keys.map(key => [key, true])));
  }

  return <Shell active="clb"><main className="clb-page">
    <div className="page-heading"><div><h1>CLB 全景</h1><p>已配置地域 · 全部 {clb.instances.length} 个 CLB</p></div></div>
    <TenantFilter rows={clb.instances} value={tenant} onChange={value => {
      setTenant(value);
      setExpanded({});
      update('tenant', value);
    }} />
    {(clb.tenants ?? []).filter(row => !tenant || row.tenantId === tenant).map(row =>
      <p key={`${row.tenantId}/${row.region}`} className="clb-note">{row.tenantName} · {row.region} · 采集：{formatBeijingTime(row.collectedAt, '时间未知')}</p>,
    )}
    {!clb.available && <section className="panel clb-empty"><h2>该版本尚未采集 CLB</h2><p>在 Settings 配置租户凭据并同步，或切换到包含 CLB 的版本。</p><a href="/settings">打开 Settings</a></section>}
    <nav className="panel clb-tabs" aria-label="CLB 视图">
      <button className="active" aria-current="page" type="button">域名证书</button>
      {otherViews.map(([view, label]) => <a key={view} href={link(view)}>{label}{view === 'instances' ? `（${clb.instances.length}）` : ''}</a>)}
    </nav>
    <CertificateView tenant={tenant} query={query} expanded={expanded}
      onQuery={value => { setQuery(value); update('q', value); }} onExpand={expand}
      onCollapse={() => setExpanded({})} toggle={(key, open) => setExpanded(previous => ({ ...previous, [key]: open }))} />
  </main></Shell>;
}
