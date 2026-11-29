'use client';

import { Fragment, useEffect, useMemo, useState } from 'react';
import { strFromU8, unzipSync } from 'fflate';
import { Shell } from '../page';
import { formatBeijingTime } from '@/lib/datetime';
import { applicationGroups, classifyApplicationLists, domainGroups, endpointIps, environmentForRow, groupStats, sortApplicationDetails, validApi, type DeploymentEnvironment, type ProcessObservation } from '@/lib/api-monitoring.mjs';

type Status = { sourceVersion: string; result: { sourceVersion: string; generatedAt: string; downloads: Record<string, string> } | null };
type Row = Record<string, string>;
type Lists = { backend: Row[]; frontend: Row[] };
const columns = {
  backend: [['域名', '域名'], ['URI', 'URI'], ['后端URL', '后端URL'], ['服务IP+端口', '服务IP+端口'], ['应用匹配说明', '应用匹配说明'], ['应用ID', '应用ID'], ['应用名称', '应用名'], ['Nginx服务器IP', 'Nginx服务器IP'], ['Kong网关IP', 'Kong Admin']],
  frontend: [['域名', '域名'], ['URI', 'URI'], ['前端URL', '前端URL'], ['Nginx服务器IP', 'Nginx服务器IP'], ['部署目录', '本地部署目录']],
} as const;

function readSheet(bytes: Uint8Array, required: readonly (readonly [string, string])[], extra: string[] = []): Row[] {
  const doc = new DOMParser().parseFromString(strFromU8(bytes), 'application/xml');
  if (doc.querySelector('parsererror')) throw new Error('应用清单格式无法读取');
  const rows = Array.from(doc.getElementsByTagName('row')).map(row => {
    const cells: string[] = [];
    for (const cell of Array.from(row.getElementsByTagName('c'))) {
      const letters = cell.getAttribute('r')?.match(/^[A-Z]+/)?.[0];
      if (!letters) continue;
      const index = Array.from(letters).reduce((n, c) => n * 26 + c.charCodeAt(0) - 64, 0) - 1;
      cells[index] = cell.getElementsByTagName('t')[0]?.textContent ?? cell.getElementsByTagName('v')[0]?.textContent ?? '';
    }
    return cells;
  });
  const headers = rows.shift() ?? [];
  if ([...required.map(([, key]) => key), ...extra].some(key => !headers.includes(key))) throw new Error('应用清单缺少必要的列，请重新生成导出文件');
  return rows.map(cells => Object.fromEntries([...required.map(([, key]) => key), ...extra].map(key => [key, cells[headers.indexOf(key)] ?? ''])));
}

function gatewayIps(value: string) {
  return [...new Set(endpointIps(value))].join('、');
}

export default function ApiMonitoringPage() {
  const [status, setStatus] = useState<Status | null>(null);
  const [lists, setLists] = useState<Lists | null>(null);
  const [error, setError] = useState('');
  const [tab, setTab] = useState<'backend' | 'frontend'>('backend');
  const [deployments, setDeployments] = useState<DeploymentEnvironment[]>([]);
  const [environmentError, setEnvironmentError] = useState('');
  const [processError, setProcessError] = useState('');
  const [movedCount, setMovedCount] = useState(0);
  const [groupBy, setGroupBy] = useState<'domain' | 'application'>('domain');
  const [category, setCategory] = useState<'valid' | 'invalid'>('valid');
  const [expanded, setExpanded] = useState<Record<string, boolean>>({});
  const [query, setQuery] = useState('');
  const [page, setPage] = useState(1);
  useEffect(() => {
    const controller = new AbortController();
    async function load() {
      try {
        const response = await fetch('/api/settings/nginx-export', { cache: 'no-store', signal: controller.signal });
        if (!response.ok) throw new Error('无法读取 Nginx 导出状态');
        const data: Status = await response.json();
        setStatus(data);
        if (!data.result) return;
        try {
          const envResponse = await fetch(`/api/api-monitoring/environments?version=${encodeURIComponent(data.result.sourceVersion)}`, { cache: 'no-store', signal: controller.signal });
          if (!envResponse.ok) throw new Error();
          const envData = await envResponse.json() as { sourceVersion: string; deployments: DeploymentEnvironment[] };
          if (envData.sourceVersion !== data.result.sourceVersion || !Array.isArray(envData.deployments)) throw new Error();
          setDeployments(envData.deployments);
        } catch { if (!controller.signal.aborted) setEnvironmentError('环境信息读取失败，请刷新页面重试。'); }
        let observations: ProcessObservation[] = [];
        try {
          const processResponse = await fetch(`/api/api-monitoring/processes?version=${encodeURIComponent(data.result.sourceVersion)}`, { cache: 'no-store', signal: controller.signal });
          if (!processResponse.ok) throw new Error();
          const processData = await processResponse.json() as { sourceVersion: string; endpoints: ProcessObservation[] };
          if (processData.sourceVersion !== data.result.sourceVersion || !Array.isArray(processData.endpoints)) throw new Error();
          observations = processData.endpoints;
        } catch { if (!controller.signal.aborted) setProcessError('进程校验未完成，清单沿用原始导出分类；请刷新重试。'); }
        const file = await fetch(data.result.downloads['nginx-applications.xlsx'], { cache: 'no-store', signal: controller.signal });
        if (!file.ok) throw new Error('无法读取应用导出文件');
        const zip = unzipSync(new Uint8Array(await file.arrayBuffer()));
        if (!zip['xl/worksheets/sheet1.xml'] || !zip['xl/worksheets/sheet2.xml']) throw new Error('应用清单工作表缺失');
        const classified = classifyApplicationLists(readSheet(zip['xl/worksheets/sheet1.xml'], columns.backend), readSheet(zip['xl/worksheets/sheet2.xml'], columns.frontend, ['静态文件服务器IP+端口']), observations);
        setMovedCount(classified.moved);
        setLists(classified);
      } catch (err) {
        if (!controller.signal.aborted) setError(err instanceof Error ? err.message : '无法读取应用清单');
      }
    }
    void load();
    return () => controller.abort();
  }, []);
  const validCount = lists?.backend.filter(validApi).length ?? 0;
  const filtered = useMemo(() => (lists?.[tab] ?? []).filter(row =>
    (tab !== 'backend' || validApi(row) === (category === 'valid')) &&
    Object.values(row).some(value => value.toLowerCase().includes(query.trim().toLowerCase()))
  ), [lists, tab, category, query]);
  const grouped = tab === 'frontend' || category === 'valid';
  const byApplication = tab === 'backend' && category === 'valid' && groupBy === 'application';
  const groups = useMemo(() => grouped ? (byApplication ? applicationGroups(filtered).map(group => ({ ...group, domain: '' })) : domainGroups(filtered).map(group => ({ key: group.domain, id: '', name: '', endpoint: '', ...group }))) : [], [filtered, grouped, byApplication]);
  const count = grouped ? groups.length : filtered.length;
  const pages = Math.max(1, Math.ceil(count / 50));
  const currentPage = Math.min(page, pages);
  const envLabel = (row: Row) => {
    const values = environmentForRow(row, deployments);
    const labels = { TEST: '测试', SIMULATION: '仿真', PRODUCT: '生产' };
    return values.length === 1 ? labels[values[0]] + (row['应用ID'] ? '' : '（端点候选）') : values.length > 1 ? `待确认：${values.map(value => labels[value]).join(' / ')}` : '环境未知';
  };
  const detailTable = (rows: Row[]) => <div className="api-monitoring-scroll"><table><thead><tr>{columns[tab].map(([label]) => <th key={label}>{label}</th>)}</tr></thead><tbody>{rows.map((row, index) => <tr key={index}>{columns[tab].map(([label, key]) => <td key={label}>{(key === 'Kong Admin' ? gatewayIps(row[key]) : row[key]) || '—'}{key === '前端URL' && row.__process && <span className="api-environment" title={`最终端点进程：${row.__process}；采集时间：${row.__observedAt || '未知'}；部署目录未采集`}>非 Java 进程：{row.__process}</span>}{key === '服务IP+端口' && <span className="api-environment" title="基于同版本 DevOps 应用部署端点声明">{envLabel(row)}</span>}</td>)}</tr>)}</tbody></table></div>;

  return <Shell active="api-monitoring"><main>
    <div className="page-heading"><div><div className="eyebrow">API MONITORING</div><h1>API 监测</h1><p>查看 Nginx 导出的前端与后端应用清单。</p></div></div>
    {error ? <section className="panel"><p role="alert">{error}</p></section> : !status ? <section className="panel"><p>正在读取应用清单…</p></section> : !status.result ? <section className="panel"><p>当前版本尚无 Nginx 应用导出，请先在 <a href="/settings#nginx-export-settings">Settings 生成导出文件</a>。</p></section> : !lists ? <section className="panel"><p>正在读取应用清单…</p></section> : <>
      <p>来源版本 {status.result.sourceVersion} · 生成时间 {formatBeijingTime(status.result.generatedAt, '—')}</p>
      {status.result.sourceVersion !== status.sourceVersion && <p role="status">当前采集版本 {status.sourceVersion} 暂无可用导出，正在展示之前版本的数据，可能不反映最新变化。</p>}
      <p className="api-monitoring-hint">依据同版本监听进程校验，{movedCount} 条有效后端记录归入前端；归类只适用于页面，无法确认的记录保留原分类。{processError && ` ${processError}`}</p>
      <div className="api-monitoring-tabs" role="tablist" aria-label="应用类型">{(['frontend', 'backend'] as const).map(kind => <button key={kind} role="tab" aria-selected={tab === kind} className={tab === kind ? 'active' : ''} onClick={() => { setTab(kind); setPage(1); setExpanded({}); }}>{kind === 'frontend' ? '前端应用' : '后端应用'}（{lists[kind].length}）</button>)}</div>
      <section className="panel api-monitoring-list" role="tabpanel" aria-label={tab === 'frontend' ? '前端应用' : '后端应用'}>
        {tab === 'backend' && <div className="api-monitoring-categories" aria-label="API 分类">{(['valid', 'invalid'] as const).map(kind => <button key={kind} aria-pressed={category === kind} className={category === kind ? 'active' : ''} onClick={() => { setCategory(kind); setPage(1); setExpanded({}); }}>{kind === 'valid' ? `有效API（${validCount}）` : `无效API（${lists.backend.length - validCount}）`}</button>)}</div>}
        {tab === 'backend' && category === 'valid' && <div className="api-monitoring-categories" aria-label="归类方式">{(['domain', 'application'] as const).map(kind => <button key={kind} aria-pressed={groupBy === kind} className={groupBy === kind ? 'active' : ''} onClick={() => { setGroupBy(kind); setPage(1); setExpanded({}); }}>{kind === 'domain' ? '按域名' : '按应用'}</button>)}</div>}
        {tab === 'backend' && <p className="api-monitoring-hint">环境基于同版本 DevOps 部署声明的 IP 和端口；未匹配应用时标为端点候选，匹配多个环境时显示待确认。{environmentError && ` ${environmentError}`}</p>}
        <label>搜索 <input aria-label="搜索应用清单" value={query} onChange={event => { setQuery(event.target.value); setPage(1); }} placeholder="搜索当前清单" /></label>
        {grouped ? <><p className="api-monitoring-hint">{byApplication ? '按应用 ID 分组；未匹配应用的按服务 IP 和端口分组。' : '按导出中的完整域名分组。'} URI 和服务器 IP 去重统计，未知地址不计入服务器数。{query.trim() && '统计仅包含搜索匹配的明细。'}</p><div className="api-monitoring-scroll"><table><thead><tr>{byApplication ? <><th>应用ID</th><th>应用名</th><th>域名数</th></> : <th>域名</th>}<th>URI 个数</th><th>{tab === 'frontend' ? '部署服务器数' : '后端服务器节点数'}</th>{tab === 'backend' && <><th>Nginx服务器数</th><th>Kong网关数</th></>}</tr></thead><tbody>{groups.slice((currentPage - 1) * 50, currentPage * 50).map(group => {
          const stats = groupStats(group.rows, tab);
          const domainCount = new Set(group.rows.map(row => (row['域名'] || '').trim()).filter(Boolean)).size;
          return <Fragment key={group.key}><tr>{byApplication ? <><td><button className="api-monitoring-domain" aria-expanded={!!expanded[group.key]} onClick={() => setExpanded(previous => ({ ...previous, [group.key]: !previous[group.key] }))}>{expanded[group.key] ? '▾' : '▸'} {group.id || '未匹配'}</button></td><td>{group.id ? group.name || '—' : group.endpoint || '端点未知'}</td><td>{domainCount}</td></> : <td><button className="api-monitoring-domain" aria-expanded={!!expanded[group.key]} onClick={() => setExpanded(previous => ({ ...previous, [group.key]: !previous[group.key] }))}>{expanded[group.key] ? '▾' : '▸'} {group.domain || '未指定域名'}</button></td>}<td>{stats.uris}</td><td>{stats.servers}</td>{tab === 'backend' && <><td>{stats.nginx}</td><td>{stats.kong}</td></>}</tr>{expanded[group.key] && <tr><td colSpan={byApplication ? 7 : tab === 'frontend' ? 3 : 5} className="api-monitoring-detail">{detailTable(byApplication ? sortApplicationDetails(group.rows, deployments) : group.rows)}</td></tr>}</Fragment>;
        })}</tbody></table></div></> : detailTable(filtered.slice((currentPage - 1) * 50, currentPage * 50))}
        {!count && <p>没有匹配的记录。</p>}
        <div className="pagination"><span>共 {count} {grouped ? (byApplication ? '组应用 / 端点' : '个域名') : '条'} · 第 {currentPage} / {pages} 页</span><div><button disabled={currentPage === 1} onClick={() => setPage(currentPage - 1)}>上一页</button><button disabled={currentPage === pages} onClick={() => setPage(currentPage + 1)}>下一页</button></div></div>
      </section>
    </>}
  </main></Shell>;
}
