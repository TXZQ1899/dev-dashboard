'use client';

import { useEffect, useMemo, useState } from 'react';
import { formatBeijingTime } from '@/lib/datetime';

type Service = {id?:string; name?:string; host?:string};
type Route = {id?:string; name?:string; paths?:string[]; service?:{id?:string}; hosts?:boolean; methods?:boolean; headers?:boolean; snis?:boolean; sources?:boolean; destinations?:boolean};
type Upstream = {id?:string; name?:string};
type Target = {target?:string; weight?:number};
type Data = {gateway:string; environment:string; observedAt:string|null; config:null|{services:Service[]; routes:Route[]; upstreams:Upstream[]; targets:Record<string, Target[]>}};
type Tab = 'services'|'routes'|'upstreams'|'targets';
type Row = {key:string; cells:string[]};
const tabs: {id:Tab; label:string}[] = [{id:'services',label:'Service'}, {id:'routes',label:'Route'}, {id:'upstreams',label:'Upstream'}, {id:'targets',label:'Target'}];
const headers: Record<Tab,string[]> = {services:['名称','ID','Host'], routes:['名称','ID','路径','Service','其他匹配条件'], upstreams:['名称','ID','Target 数'], targets:['Upstream','Upstream ID','Target 地址','权重']};
const show = (value:unknown) => value === undefined || value === null || value === '' ? '—' : String(value);

export function KongConfigView({unitId,gateway}:{unitId:string;gateway:string}) {
  const [data,setData] = useState<Data|null>(null);
  const [error,setError] = useState('');
  const [tab,setTab] = useState<Tab>('services');
  const [search,setSearch] = useState('');
  const [page,setPage] = useState(1);
  useEffect(() => {
    const controller = new AbortController();
    const params = new URLSearchParams({unitId,gateway});
    fetch(`/api/catalog/kong-config?${params}`,{cache:'no-store',signal:controller.signal}).then(async response => {
      const body = await response.json() as Data & {error?:string};
      if (!response.ok) throw new Error(body.error || '无法读取配置');
      setData(body); setError('');
    }).catch((e:unknown) => {if (!controller.signal.aborted) setError(e instanceof Error ? e.message : '无法读取配置');});
    return () => controller.abort();
  },[unitId,gateway]);
  const rows = useMemo<Record<Tab,Row[]>>(() => {
    const c = data?.config;
    if (!c) return {services:[],routes:[],upstreams:[],targets:[]};
    const services = new Map(c.services.map(s => [s.id, s.name || s.id || '—']));
    return {
      services:c.services.map((s,i) => ({key:`${s.id}-${i}`,cells:[show(s.name),show(s.id),show(s.host)]})),
      routes:c.routes.map((r,i) => ({key:`${r.id}-${i}`,cells:[show(r.name),show(r.id),r.paths?.join('、') || '—',show(services.get(r.service?.id) || r.service?.id),(['hosts','methods','headers','snis','sources','destinations'] as const).filter(k=>r[k]).join('、') || '—']})),
      upstreams:c.upstreams.map((u,i) => ({key:`${u.id}-${i}`,cells:[show(u.name),show(u.id),String((c.targets[u.id || ''] || []).length)]})),
      targets:c.upstreams.flatMap((u,i) => (c.targets[u.id || ''] || []).map((t,j) => ({key:`${i}-${j}`,cells:[show(u.name),show(u.id),show(t.target),show(t.weight)]}))),
    };
  },[data]);
  const filtered = rows[tab].filter(row => row.cells.some(cell => cell.toLocaleLowerCase().includes(search.trim().toLocaleLowerCase())));
  const pages = Math.max(1,Math.ceil(filtered.length/50));
  const current = Math.min(page,pages);
  return <>
    <h1>Kong 配置</h1>
    {error && <p role="alert">{error}</p>}
    {!data && !error && <p>正在读取网关配置…</p>}
    {data && <>
      <p>网关 {data.gateway} · 环境 {data.environment} · 缓存观察时间 {data.observedAt ? formatBeijingTime(data.observedAt) : '暂无'}</p>
      <p>此页面展示定时同步缓存中的精简字段，配置可能已变化；Route 的其他匹配条件仅显示条件类型，未保存具体值。</p>
      {!data.config ? <p>该网关尚无可用的完整配置缓存，请查看 Settings → 定时任务的同步状态。</p> : <>
        <nav className="kong-config-tabs" aria-label="配置类型">{tabs.map(item => <button key={item.id} type="button" aria-current={tab === item.id ? 'page' : undefined} onClick={() => {setTab(item.id);setSearch('');setPage(1);}}>{item.label} ({rows[item.id].length})</button>)}</nav>
        <label className="kong-config-search">搜索 {tabs.find(item=>item.id===tab)?.label}<input type="search" value={search} onChange={e=>{setSearch(e.target.value);setPage(1);}} placeholder="名称、ID、路径或地址" /></label>
        <p>匹配 {filtered.length} 条 · 第 {current} / {pages} 页</p>
        <div className="kong-config-table"><table><thead><tr>{headers[tab].map(h=><th key={h} scope="col">{h}</th>)}</tr></thead><tbody>{filtered.slice((current-1)*50,current*50).map(row=><tr key={row.key}>{row.cells.map((cell,i)=><td key={i}>{cell}</td>)}</tr>)}</tbody></table></div>
        {!filtered.length && <p>没有匹配的配置。</p>}
        <div className="kong-config-pagination"><button type="button" disabled={current<=1} onClick={()=>setPage(current-1)}>上一页</button><button type="button" disabled={current>=pages} onClick={()=>setPage(current+1)}>下一页</button></div>
      </>}
    </>}
  </>;
}
