'use client';
import { useEffect, useState } from 'react';
import { ChevronRight, ListChecks } from 'lucide-react';
import { Shell } from '@/components/shell';
import { JumpserverOverview } from '@/components/jumpserver-overview';
import { snapshotPage } from '@/components/snapshot-page';
import { Input } from '@/components/ui/input';
import { Button } from '@/components/ui/button';
import { Collapsible, CollapsibleTrigger, CollapsibleContent } from '@/components/ui/collapsible';
import { Table, TableHeader, TableBody, TableHead, TableRow, TableCell } from '@/components/ui/table';
import jumpserver from '@/lib/jumpserver-assets.json';
import { summarizeJumpserverGroups } from '@/lib/jumpserver-groups';
import { processSnapshots } from '@/lib/snapshot-profiles';
import { formatBeijingTime } from '@/lib/datetime';

const ProcessTab = snapshotPage(processSnapshots, () => import('./jumpserver-process-tab'));
const { topGroups, distribution, serverGroups } = summarizeJumpserverGroups(jumpserver);
const colors = [
  '#24866a',
  '#60a5fa',
  '#eab85d',
  '#a78bfa',
  '#ed8796',
  '#5cbaba',
  '#81936b',
  '#d38b56',
  '#7483a0',
  '#b47cb4',
  '#a3a3a3',
];

export default function JumpServerPage() {
  const [activeTab, setActiveTab] = useState<'overview' | 'servers'>('overview');
  const [serversOpened, setServersOpened] = useState(false);
  const [processRequest, setProcessRequest] = useState<{ip: string; exact?: boolean} | null>(null);
  const [query, setQuery] = useState('');
  const [exactIp, setExactIp] = useState('');
  const [open, setOpen] = useState<Record<string, boolean>>({});
  const search = query.trim();
  const groups = serverGroups.map((g) => ({
    ...g,
    assets: g.assets.filter((a) => exactIp ? a.ip === exactIp : a.ip.includes(search)),
  }));
  const matched = jumpserver.assets.filter((a) => exactIp ? a.ip === exactIp : a.ip.includes(search)).length;
  function showServers() { setServersOpened(true); setActiveTab('servers'); }
  function updateSearch(value: string) {
    setQuery(value);
    setExactIp('');
    setOpen(
      Object.fromEntries(
        serverGroups.map((g) => [
          g.id,
          !!value.trim() && g.assets.some((a) => a.ip.includes(value.trim())),
        ]),
      ),
    );
  }
  useEffect(() => {
    const params = new URLSearchParams(window.location.search);
    const search = params.get('q');
    if (search) {
      showServers();
      updateSearch(search);
      const exact = params.get('exact') === '1';
      if (exact) setExactIp(search);
      if (params.get('view') === 'processes') setProcessRequest({ip: search, exact});
    }
  }, []);
  let angle = 0;
  const gradient = distribution
    .map((d, i) => {
      const start = angle;
      angle += (d.value / jumpserver.assets.length) * 360;
      return `${colors[i % colors.length]} ${start}deg ${angle}deg`;
    })
    .join(',');
  return (
    <Shell active="jumpserver">
      <main className="main-content jumpserver-page">
        <div className="page-heading">
          <div>
            <h1>JumpServer 纳管服务器</h1>
            <p>当前账号授权资产 · 登录状态、进程类型、运行时间与命令搜索</p>
          </div>
        </div>
        <div role="tablist" aria-label="JumpServer 页面" className="flex flex-wrap gap-2 mb-6">
          <button type="button" role="tab" id="jump-tab-overview" aria-selected={activeTab==='overview'} aria-controls="jump-panel-overview" className={`rounded border px-4 py-2 text-sm ${activeTab==='overview'?'bg-primary text-primary-foreground':'bg-background'}`} onClick={()=>setActiveTab('overview')}>信息总览</button>
          <button type="button" role="tab" id="jump-tab-servers" aria-selected={activeTab==='servers'} aria-controls="jump-panel-servers" className={`rounded border px-4 py-2 text-sm ${activeTab==='servers'?'bg-primary text-primary-foreground':'bg-background'}`} onClick={showServers}>服务器与进程</button>
        </div>
        <div id="jump-panel-overview" role="tabpanel" aria-labelledby="jump-tab-overview" hidden={activeTab!=='overview'}><JumpserverOverview onShowProcesses={ip=>{setProcessRequest({ip});showServers();}} /></div>
        <div id="jump-panel-servers" role="tabpanel" aria-labelledby="jump-tab-servers" hidden={activeTab!=='servers'}>
        {serversOpened && <ProcessTab processRequest={processRequest} onRestore={showServers} />}
        <details className="mt-6"><summary className="cursor-pointer p-4 font-medium"><ListChecks size={14} className="inline mr-1" />资产分组概览</summary>
        <section className="panel jump-summary">
          <div>
            <p className="text-sm text-muted-foreground">服务器总数</p>
            <div className="jump-total">
              {jumpserver.assets.length}
              <small> 台</small>
            </div>
            <p>
              {new Set(jumpserver.assets.map((a) => a.ip)).size} 个独立 IP ·{' '}
              {topGroups.length} 个一级分组
            </p>
            <p className="mt-3 text-sm text-muted-foreground">
              采集时间：{formatBeijingTime(jumpserver.collectedAt)}
            </p>
          </div>
          <div
            className="jump-pie"
            role="img"
            aria-label={`服务器分组占比：${distribution.map((d) => `${d.name} ${d.value} 台，占 ${((d.value / jumpserver.assets.length) * 100).toFixed(1)}%`).join('；')}`}
            style={{ background: `conic-gradient(${gradient})` }}
          />
          <div className="jump-legend">
            {distribution.map((d, i) => (
              <div key={d.name}>
                <span style={{ background: colors[i % colors.length] }} />
                <span>
                  {d.name}（{d.value}）
                </span>
                <strong>
                  {((d.value / jumpserver.assets.length) * 100).toFixed(1)}%
                </strong>
              </div>
            ))}
          </div>
          <p className="jump-note">
            饼图按资产去重：跨组服务器单列，其余分组展示独占数量。下方原始分组包含子组及跨组资产，数量不可直接相加。
          </p>
        </section>
        <section className="panel environment-servers">
          <div className="panel-title">
            <div>
              <h2>按分组查看服务器 IP</h2>
              <p>点击组名展开；支持完整或部分 IP 搜索。</p>
            </div>
          </div>
          <div className="flex flex-wrap items-center gap-3 px-6 pb-5">
            <Input
              type="search"
              className="max-w-sm"
              aria-label="搜索 JumpServer 服务器 IP"
              placeholder="搜索服务器 IP，支持部分 IP"
              value={query}
              onChange={(e) => updateSearch(e.target.value)}
            />
            {query && (
              <Button variant="ghost" onClick={() => updateSearch('')}>
                清空
              </Button>
            )}
            <span role="status" className="text-sm text-muted-foreground">
              {search
                ? `匹配 ${matched} 台服务器（按资产去重）`
                : '所有分组默认折叠'}
            </span>
          </div>
          {groups
            .filter((g) => !search || g.assets.length)
            .map((g) => (
              <Collapsible
                key={g.id}
                open={!!open[g.id]}
                onOpenChange={(value) =>
                  setOpen((prev) => ({ ...prev, [g.id]: value }))
                }
              >
                <h3>
                  <CollapsibleTrigger className="environment-server-trigger">
                    <ChevronRight size={18} />
                    {g.path.replace(/^Default \/ /, '')}
                    <span>（{g.assets.length} 台服务器）</span>
                  </CollapsibleTrigger>
                </h3>
                <CollapsibleContent>
                  <div className="shared-table-scroll">
                    <Table>
                      <TableHeader>
                        <TableRow>
                          <TableHead>服务器 IP</TableHead>
                          <TableHead>主机名</TableHead>
                          <TableHead>操作系统</TableHead>
                        </TableRow>
                      </TableHeader>
                      <TableBody>
                        {g.assets.map((a) => (
                          <TableRow key={a.id}>
                            <TableCell>
                              <code>{a.ip || '无'}</code>
                            </TableCell>
                            <TableCell>{a.hostname}</TableCell>
                            <TableCell>
                              {a.os || a.platform || '未提供'}
                            </TableCell>
                          </TableRow>
                        ))}
                      </TableBody>
                    </Table>
                  </div>
                </CollapsibleContent>
              </Collapsible>
            ))}
          {!matched && <p className="px-6 pb-6">没有匹配的服务器 IP。</p>}
        </section>
        </details>
        </div>
      </main>
    </Shell>
  );
}
