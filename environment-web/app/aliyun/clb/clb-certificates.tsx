import { clb, certificateRoutes, certificatesFromClb, type Clb, type Group } from '@/lib/clb';
import { resourceIdentity, resourceTenantId, tenantLabel } from '@/lib/tenants';
import { Input } from '@/components/ui/input';
import { Button } from '@/components/ui/button';

function CompactBackends({ group, port }: { group?: Group; port?: number | null }) {
  if (!group) return <p className="clb-warning">服务器组数据缺失</p>;
  return <div className="clb-group"><strong>{group.name}</strong><small>{group.id === 'default' ? '默认服务器组' : group.id}</small>
    {group.servers.length ? <div className="clb-backends">{group.servers.map((s,index) => <div key={`${s.id}-${s.port}-${index}`}>
      <code>{s.ip || 'IP 未提供'} : {s.port ?? port ?? '由监听器指定'}</code>
    </div>)}</div> : <p className="clb-warning">无后端成员</p>}
  </div>;
}
function CertificateListener({ instance, listener, certificateId, keyPrefix, expanded, toggle }: { instance: Clb; listener: Clb['listeners'][number]; certificateId: string; keyPrefix: string; expanded: Record<string, boolean>; toggle: (key: string, open: boolean) => void }) {
  const key = `${keyPrefix}-${listener.protocol}-${listener.port}`;
  const routes = certificateRoutes(listener, certificateId);
  return <details className="clb-listener" open={!!expanded[key]} onToggle={e => { e.stopPropagation(); toggle(key, e.currentTarget.open); }}>
    <summary><strong>{listener.protocol} : {listener.port}</strong><span>绑定该证书</span></summary>
    <div className="clb-routes">
      {routes.defaultRoute && <section><h3>默认服务器组</h3><CompactBackends group={instance.groups.find(g => g.id === listener.groupId)} port={listener.backendPort} /></section>}
      {routes.rules.map(rule => <section key={rule.id}><h3>域名：{rule.domain} · 路径：{rule.path || '未限定'}</h3><CompactBackends group={instance.groups.find(g => g.id === rule.groupId)} /></section>)}
      {!routes.defaultRoute && !routes.rules.length && <p className="clb-note">域名扩展未找到域名一致的转发规则，后端待确认。</p>}
    </div>
  </details>;
}
export function Toolbar({ label, placeholder, query, onQuery, onExpand, onCollapse }: { label: string; placeholder: string; query: string; onQuery: (value: string) => void; onExpand: () => void; onCollapse: () => void }) {
  return <section className="panel clb-toolbar"><Input aria-label={label} placeholder={placeholder} value={query} onChange={e => onQuery(e.target.value)} /><Button variant="outline" onClick={onExpand}>展开全部</Button><Button variant="outline" onClick={onCollapse}>折叠全部</Button></section>;
}
export function CertificateView({ tenant, query, expanded, onQuery, onExpand, onCollapse, toggle }: { tenant: string; query: string; expanded: Record<string, boolean>; onQuery: (value: string) => void; onExpand: () => void; onCollapse: () => void; toggle: (key: string, open: boolean) => void }) {
  const scoped = clb.instances.filter(instance => !tenant || resourceTenantId(instance) === tenant);
  const rows = certificatesFromClb(scoped, query);
  const allCertificates = certificatesFromClb(scoped);
  const certificateInstances = new Set(allCertificates.flatMap(c => c.instances.map(i => i.instance.id)));
  return <><div className="clb-stats">{[['域名证书', rows.length], ['全部 CLB 实例', clb.instances.length], ['证书关联 CLB', certificateInstances.size], ['未配置证书', scoped.filter(i => !certificateInstances.has(i.id)).length]].map(([name,count]) => <section className="panel" key={name}><small>{name}</small><strong>{count}</strong></section>)}</div>
    <Toolbar label="搜索域名证书" placeholder="搜索证书、域名、CLB、IP、端口或路由" query={query} onQuery={onQuery} onExpand={onExpand} onCollapse={onCollapse} /><p className="clb-note">证书页只展示实际绑定证书的 CLB；当前证书关联 {certificateInstances.size} 个实例，全部 CLB 为 {clb.instances.length} 个，差异为未配置证书或没有可识别证书绑定的实例。</p>
    {!rows.length && <p>没有匹配的证书，或当前快照尚未采集 CLB。</p>}{rows.map(certificate => <details className="panel clb-instance" key={certificate.key} open={!!expanded[certificate.key]} onToggle={e => toggle(certificate.key, e.currentTarget.open)}>
      <summary><strong>{certificate.certificate.domain || certificate.certificate.commonName || '未命名证书'}</strong><span>{certificate.certificate.name || certificate.certificate.id} · 到期：{certificate.certificate.expiresAt || '未提供'} · {certificate.instances.length} 个 CLB</span></summary><div className="clb-branches">
        {certificate.instances.map(({ instance, listeners }) => <section key={resourceIdentity(instance)} className="clb-certificate-clb"><div className="clb-clb-heading"><strong>{instance.name} · {tenantLabel(instance)}</strong><code>{instance.ip}</code><small>{instance.addressType === 'intranet' ? '内网' : '公网'} · {instance.status} · {instance.id}</small></div>{listeners.map(listener => <CertificateListener key={`${listener.protocol}-${listener.port}`} instance={instance} listener={listener} certificateId={certificate.certificate.id} keyPrefix={`${certificate.key}-${instance.id}`} expanded={expanded} toggle={toggle} />)}</section>)}
      </div></details>)}</>;
}
