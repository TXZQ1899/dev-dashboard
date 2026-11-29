'use client';
import { useState } from 'react';
import { Shell } from '@/components/shell';
import { snapshotPage } from '@/components/snapshot-page';
import { processSnapshots } from '@/lib/snapshot-profiles';
import {
  Activity,
  ArrowUpRight,
  Boxes,
  Maximize,
  Server,
  ShieldAlert,
  ArrowRight,
} from 'lucide-react';
import { Button } from '@/components/ui/button';
import {
  Table,
  TableHeader,
  TableBody,
  TableRow,
  TableHead,
  TableCell,
} from '@/components/ui/table';
import {
  apps,
  inventoryDate,
  stats,
  singles,
  labels,
  sharedProductionServers,
} from '@/lib/inventory';
import { formatBeijingTime } from '@/lib/datetime';
const EnvironmentServers = snapshotPage<Record<string, never>>(processSnapshots, () =>
  import('@/components/environment-servers').then(module => ({ default: module.EnvironmentServers })),
);

export default function Home() {
  const [fullError, setFullError] = useState('');
  const [expandedServers, setExpandedServers] = useState<
    Record<string, boolean>
  >({});
  async function fullscreen() {
    try {
      if (document.fullscreenElement) await document.exitFullscreen();
      else await document.documentElement.requestFullscreen();
    } catch {
      setFullError('当前浏览器不支持全屏，请使用浏览器全屏功能。');
    }
  }
  return (
    <Shell>
      <main>
        <div className="page-heading">
          <div>
            <div className="eyebrow">ENVIRONMENT OVERVIEW</div>
            <h1>应用环境总览</h1>
            <p>从应用到服务器，掌握每一个环境的部署分布。</p>
          </div>
          <Button variant="outline" onClick={fullscreen}>
            <Maximize />
            大屏模式
          </Button>
        </div>
        {fullError && <p role="status">{fullError}</p>}
        <div className="metric-grid">
          <a href="/applications" className="metric">
            <span>
              应用总数 <Boxes />
            </span>
            <strong>
              {apps.length}
              <small>个</small>
            </strong>
            <footer>
              全部纳管应用 <ArrowUpRight />
            </footer>
          </a>
          {stats.map((s) => (
            <a
              href={`/applications?env=${s.env}`}
              className={'metric ' + s.env}
              key={s.env}
            >
              <span>
                {labels[s.env]}服务器 <Server />
              </span>
              <strong>
                {s.servers}
                <small>台</small>
              </strong>
              <footer>
                {s.deployed} 个应用 · {s.instances} 条部署记录 <ArrowUpRight />
              </footer>
            </a>
          ))}
        </div>
        <div className="overview-grid">
          <section className="panel distribution">
            <div className="panel-title">
              <div>
                <h2>环境资源分布</h2>
                <p>各环境内按服务器 IP 去重统计</p>
              </div>
              <span className="subtle-tag">SERVER DISTRIBUTION</span>
            </div>
            <div className="bars">
              {stats.map((s) => (
                <div className={'bar-row ' + s.env} key={s.env}>
                  <div>
                    <span>
                      <i />
                      {labels[s.env]}
                    </span>
                    <b>
                      {s.servers}
                      <small> 台</small>
                    </b>
                  </div>
                  <div className="track">
                    <div style={{ width: `${(s.servers / 100) * 100}%` }} />
                  </div>
                  <footer>
                    <span>{s.deployed} 个已知部署应用</span>
                    <span>{s.instances} 条部署记录</span>
                  </footer>
                </div>
              ))}
            </div>
            <div className="chart-note">
              <Activity size={15} />
              共享服务器可承载多个应用，各环境服务器数不可直接视为全局去重总数。
            </div>
          </section>
          <section className="risk-panel">
            <div className="risk-top">
              <span>
                <ShieldAlert size={19} />
                生产单点关注
              </span>
              <span className="risk-badge">需关注</span>
            </div>
            <div className="risk-number">
              {singles.length}
              <span>个应用</span>
            </div>
            <p>生产环境仅部署在 1 个已知服务器 IP 上</p>
            <div className="risk-ratio">
              <span>占全部应用</span>
              <strong>
                {((singles.length / apps.length) * 100).toFixed(1)}%
              </strong>
            </div>
            <div className="risk-track">
              <div
                style={{ width: `${(singles.length / apps.length) * 100}%` }}
              />
            </div>
            <a href="/applications?filter=single" className="risk-link">
              查看单点应用 <ArrowRight size={17} />
            </a>
            <small>基于清单识别，未判断负载均衡及跨应用容灾。</small>
          </section>
        </div>
        <EnvironmentServers />
        <section className="panel shared-servers">
          <div className="panel-title">
            <div>
              <h2>
                共用服务器应用清单{' '}
                <span className="count-pill">
                  {sharedProductionServers.length} 台
                </span>
              </h2>
              <p>
                生产环境 · 按应用 ID
                去重，按部署应用总数从多到少排列。点击应用名称定位明细。
              </p>
            </div>
            <span className="shared-scope">生产环境</span>
          </div>
          <div className="shared-table-scroll">
            <Table className="shared-table">
              <TableHeader>
                <TableRow>
                  <TableHead>服务器 IP</TableHead>
                  <TableHead>部署应用总数</TableHead>
                  <TableHead>应用名称列表</TableHead>
                </TableRow>
              </TableHeader>
              <TableBody>
                {sharedProductionServers.map((server) => (
                  <TableRow key={server.ip}>
                    <TableCell>
                      <code>{server.ip}</code>
                    </TableCell>
                    <TableCell>
                      <strong className="shared-total">
                        {server.apps.length}
                      </strong>
                      <span className="shared-unit"> 个应用</span>
                    </TableCell>
                    <TableCell>
                      <div className="shared-apps" id={`shared-${server.ip}`}>
                        {(expandedServers[server.ip]
                          ? server.apps
                          : server.apps.slice(0, 5)
                        ).map((app) => (
                          <a
                            key={app.id}
                            href={`/applications?appId=${encodeURIComponent(app.id)}#app-${encodeURIComponent(app.id)}`}
                            className="shared-app-link"
                          >
                            {app.name}
                            <ArrowUpRight size={12} />
                          </a>
                        ))}
                      </div>
                      {server.apps.length > 5 && (
                        <Button
                          variant="ghost"
                          className="expand-shared"
                          aria-expanded={!!expandedServers[server.ip]}
                          aria-controls={`shared-${server.ip}`}
                          onClick={() =>
                            setExpandedServers((previous) => ({
                              ...previous,
                              [server.ip]: !previous[server.ip],
                            }))
                          }
                        >
                          {expandedServers[server.ip]
                            ? '收起'
                            : `展开全部 ${server.apps.length} 个应用（另 ${server.apps.length - 5} 个）`}
                        </Button>
                      )}
                    </TableCell>
                  </TableRow>
                ))}
                {!sharedProductionServers.length && (
                  <TableRow>
                    <TableCell colSpan={3}>
                      未发现生产环境共用服务器。
                    </TableCell>
                  </TableRow>
                )}
              </TableBody>
            </Table>
          </div>
        </section>
        <section className="panel health">
          <div className="panel-title">
            <div>
              <h2>数据完整性</h2>
              <p>读取失败或缺少 IP 的应用环境单独标记，不计为零部署。</p>
            </div>
            <a href="/applications?filter=unknown">
              查看异常 <ArrowUpRight size={15} />
            </a>
          </div>
          <div className="health-grid">
            {stats.map((s) => (
              <a href={`/applications?filter=unknown&env=${s.env}`} key={s.env}>
                <span>{labels[s.env]}</span>
                <strong>
                  {s.unknown}
                  <small>个应用待核实</small>
                </strong>
                <div className="completion">
                  <i
                    style={{
                      width: `${((apps.length - s.unknown) / apps.length) * 100}%`,
                    }}
                  />
                </div>
                <footer>
                  数据完整率{' '}
                  {(((apps.length - s.unknown) / apps.length) * 100).toFixed(1)}
                  %<ArrowUpRight size={14} />
                </footer>
              </a>
            ))}
          </div>
        </section>
        <footer className="page-footer">
          <span>
            <i />
            清单采集时间：{formatBeijingTime(inventoryDate)}
          </span>
          <span>统计仅反映导出时状态，不代表实时运行健康度</span>
        </footer>
      </main>
    </Shell>
  );
}
