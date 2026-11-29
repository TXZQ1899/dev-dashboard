'use client';
/* oxlint-disable next/no-html-link-for-pages -- Native navigation avoids the deployed vinext client router failure. */

import { useEffect, useRef, useState } from 'react';
import { Shell } from '@/components/shell';
import { formatBeijingTime } from '@/lib/datetime';
import { Button } from '@/components/ui/button';

type Config = { enabled: boolean; retentionMonths: number; rateBytesPerSecond: number; intervalMinutes: number; minuteOffset: number };
type FileItem = { name: string; kind: string; status: string; size?: number | null; day?: string; source?: string; retentionUntil?: string | null; key?: string | null; version?: string };
type RemoteDirectory = { path: string; observedAt: string; total: number; errors: number; truncated: boolean; files: Array<{name:string;kind:string;size:number;mtimeNs:number}> };
type Gateway = { ip: string; status?: string; message?: string; phase?: string; file?: string; offset?: number; totalBytes?: number; updatedAt?: string; lastSuccessfulAt?: string; deletedFiles?: number; deletedBytes?: number; segmentDeletedFiles?: number; segmentDeletedBytes?: number; segmentStatus?: string; segmentFile?: string; segmentError?: string; bytes?: number; backlog?: boolean; oneShot?: { status?: string; message?: string; downloadedBytes?: number; totalBytes?: number; updatedAt?: string; candidateName?: string }; files: FileItem[] };
type State = { config: Config; gateways: Gateway[]; nextRunAt?: string | null; history: Array<Gateway>; schedulerError?: string };
type ConfigSyncEntry = {environment:string;ip:string;status?:string;message?:string;errors?:string[];updatedAt?:string;observedAt?:string|null};
type ConfigSchedule = { gateways: ConfigSyncEntry[]; history?: ConfigSyncEntry[]; nextRunAt:string; error?:string };
const labels: Record<string,string> = { running:'运行中', complete:'已完成', partial:'部分完成', failed:'失败', interrupted:'已中断', idle:'已停用', available:'可用', missing:'缺失', unresolved:'待核查' };
const time = (value?: string | null) => value ? formatBeijingTime(value, '—') : '—';
const fileKinds: Record<string,string> = {active:'活动日志', archive:'原始归档', daily:'按日归档', file:'文件', directory:'目录', symlink:'符号链接', other:'其他'};
function sortLogFiles<T extends {name:string;kind:string}>(files: T[]): T[] {
  const active = (file: T) => file.kind === 'active' || (file.kind === 'file' && file.name === 'access.log');
  return [...files].sort((a, b) => Number(active(b)) - Number(active(a)) || b.name.localeCompare(a.name));
}
const size = (value?: number | null) => value == null ? '—' : value < 1024*1024 ? `${(value/1024).toFixed(1)} KiB` : `${(value/1024/1024).toFixed(1)} MiB`;

export default function ScheduledTasksPage() {
  const [state,setState] = useState<State | null>(null);
  const [config,setConfig] = useState<Config | null>(null);
  const [error,setError] = useState('');
  const [message,setMessage] = useState('');
  const [busy,setBusy] = useState(false);
  const [selected,setSelected] = useState<Record<string,Record<string,string>>>({});
  const [remote,setRemote] = useState<Record<string,RemoteDirectory>>({});
  const [configSchedule,setConfigSchedule] = useState<ConfigSchedule | null>(null);
  const revision=useRef(0);
  useEffect(() => {
    let live=true; let initialized=false;
    async function refresh() {
      const requestRevision=revision.current;
      try {
        const response=await fetch('/api/settings/kong-log-schedule',{cache:'no-store'});
        if (!response.ok) throw new Error('无法读取定时任务');
        const data=await response.json() as State;
        if (!live || requestRevision!==revision.current) return;
        setState(data); if (!initialized) {setConfig(data.config); initialized=true;}
      } catch (e) { if (live) setError(e instanceof Error ? e.message : '读取失败'); }
    }
    void refresh(); const timer=setInterval(refresh,4000);
    async function refreshConfig() {
      try {
        const response = await fetch('/api/settings/kong-config-schedule',{cache:'no-store'});
        if (!response.ok) throw new Error('无法读取 Kong 配置同步状态');
        const data = await response.json() as ConfigSchedule;
        if (live) setConfigSchedule(data);
      } catch (e) { if (live) setError(e instanceof Error ? e.message : '读取失败'); }
    }
    void refreshConfig(); const configTimer=setInterval(refreshConfig,4000);
    return () => {live=false;clearInterval(timer);clearInterval(configTimer);};
  },[]);
  async function save() {
    if (!config) return;
    revision.current++;
    setBusy(true);setError('');setMessage('');
    try {
      const response=await fetch('/api/settings/kong-log-schedule',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify(config)});
      const data=await response.json() as State & {error?:string};
      if (!response.ok) throw new Error(data.error || '保存失败');
      setState(data);setConfig(data.config);setMessage(data.config.enabled ? '设置已保存，定时同步已开启' : '设置已保存，定时同步已停用');
    } catch(e) {setError(e instanceof Error ? e.message : '保存失败');}
    finally {setBusy(false);}
  }
  async function removeFiles(ip:string) {
    const files=Object.entries(selected[ip] || {}).map(([key,version])=>({key,version}));
    if(files.length>100) {setError('单次最多删除 100 项，请分批操作');return;}
    if (!files.length || !window.confirm(`确定删除 ${ip} 容器数据卷内选中的 ${files.length} 项日志吗？此操作无法撤销；下次同步可能重新下载。`)) return;
    setBusy(true);setError('');setMessage('');
    try {
      const response=await fetch('/api/settings/kong-log-schedule/delete-files',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({ip,files})});
      const data=await response.json() as {deleted?:string[];error?:string};
      if (!response.ok || data.error) throw new Error(`${data.error || '删除失败'}（已删除 ${data.deleted?.length || 0} 项）`);
      setSelected(prev=>({...prev,[ip]:{}}));setMessage(`已删除 ${ip} 的 ${data.deleted?.length || 0} 项容器日志`);
      const refresh=await fetch('/api/settings/kong-log-schedule',{cache:'no-store'});if(refresh.ok)setState(await refresh.json() as State);
    } catch(e) {setError(e instanceof Error ? e.message : '删除失败');}
    finally {setBusy(false);}
  }
  async function preview(ip:string) {
    setBusy(true);setError('');
    try {
      const response=await fetch('/api/settings/kong-log-schedule/remote-directory',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({ip})});
      const data=await response.json() as RemoteDirectory & {error?:string};
      if(!response.ok)throw new Error(data.error || '无法读取服务器日志目录');
      setRemote(prev=>({...prev,[ip]:data}));
    } catch(e) {setError(e instanceof Error ? e.message : '读取失败');}
    finally {setBusy(false);}
  }
  return <Shell active="settings"><main className="settings-page">
    <div className="page-heading"><div><h1>定时任务</h1><p><a href="/settings">返回 Settings</a></p></div></div>
    {error && <p role="alert" className="settings-error">{error}</p>}{message && <output>{message}</output>}
    <section className="panel settings-panel"><h2>Kong 配置缓存同步</h2>
      <p>每 30 分钟同步已配置网关的 Service、Route、Upstream 和 Target；部分查询失败时继续处理其他配置，并保留上次完整缓存。</p>
      {configSchedule ? <>
        {configSchedule.error && <p role="alert">{configSchedule.error}</p>}
        <p>下次计划：{time(configSchedule.nextRunAt)}</p>
        {configSchedule.gateways.map(gateway => <div key={`${gateway.environment}-${gateway.ip}`}><p>{gateway.environment} · {gateway.ip} · {labels[gateway.status || ''] || gateway.status || '待执行'} · {gateway.message || '—'} · 缓存观察时间 {time(gateway.observedAt)} · 更新 {time(gateway.updatedAt)}</p>{gateway.errors?.map((error,index) => <p key={index}>查询错误：{error}</p>)}</div>)}
        {!!configSchedule.history?.length && <details><summary>最近配置同步错误记录</summary>{[...configSchedule.history].reverse().map((entry,index) => <div key={index}><p>{time(entry.updatedAt)} · {entry.environment} · {entry.ip} · {labels[entry.status || ''] || entry.status} · {entry.message}</p>{entry.errors?.map((error,errorIndex) => <p key={errorIndex}>{error}</p>)}</div>)}</details>}
      </> : <p>正在读取配置同步状态…</p>}
    </section>
    {!state || !config ? <p>正在读取任务…</p> : <>
      <section className="panel settings-panel"><h2>Kong AccessLog 同步</h2>
        {state.schedulerError && <p role="alert" className="settings-error">{state.schedulerError}</p>}
        <p>每小时 20 分、50 分检查四台生产网关；只读取业务日志。轮转和异常文件保留待核查。</p>
        <p>下载按保留期筛选文件：带日期的归档按文件名日期，其余文件按修改日期；文件内可能包含更早的日志记录。</p>
        <p>已保存状态：<strong>{state.config.enabled ? '已开启' : '已停用'}</strong>{(config.enabled!==state.config.enabled || config.retentionMonths!==state.config.retentionMonths || config.rateBytesPerSecond!==state.config.rateBytesPerSecond) && ' · 有未保存的更改'}</p>
        <p><label><input type="checkbox" disabled={busy} checked={config.enabled} onChange={e=>{setMessage('');setConfig({...config,enabled:e.target.checked});}}/> 启用定时同步</label></p>
        <p><label>保留时间 <select disabled={busy} value={config.retentionMonths} onChange={e=>{setMessage('');setConfig({...config,retentionMonths:Number(e.target.value)});}}><option value={1}>1 个月</option><option value={2}>2 个月</option></select></label></p>
        <p><label>单次传输速率上限 <select disabled={busy} value={config.rateBytesPerSecond} onChange={e=>{setMessage('');setConfig({...config,rateBytesPerSecond:Number(e.target.value)});}}><option value={32768}>32 KiB/s</option><option value={65536}>64 KiB/s</option><option value={131072}>128 KiB/s</option><option value={262144}>256 KiB/s</option><option value={524288}>512 KiB/s</option><option value={1048576}>1 MiB/s</option></select></label></p>
        <p><Button disabled={busy} onClick={()=>void save()}>{busy ? '处理中…' : '保存设置'}</Button> 下次计划：{time(state.nextRunAt)}</p>
        <p className="settings-hint">勾选或取消后需点击保存；启用后开始调度，停用后完成当前分块并保留断点。正在进行的本地校验会在当前步骤后停止；清理只作用于数据卷，不删除网关日志。</p>
      </section>
      <section className="panel settings-panel"><h2>网关执行情况与文件</h2>
        {state.gateways.map(gateway=><details key={gateway.ip} className="settings-log"><summary>{gateway.ip} · {labels[gateway.status || ''] || gateway.status || '待执行'} · {size(gateway.bytes)}</summary>
          <p>{gateway.phase || '—'} {gateway.file || ''} {gateway.totalBytes ? `${size(gateway.offset)} / ${size(gateway.totalBytes)}` : ''}</p>
          <p>{gateway.message || '—'} · 更新 {time(gateway.updatedAt)}{gateway.backlog ? ' · 等待续传' : ''}</p>
          {gateway.segmentStatus && <p>归档处理：{labels[gateway.segmentStatus] || gateway.segmentStatus} · {gateway.segmentFile || '—'} {gateway.segmentError || ''}</p>}
          {gateway.oneShot && <p>既有一次性任务：{gateway.oneShot.status || '未知'} · {gateway.oneShot.message || '—'} {gateway.oneShot.totalBytes ? `${size(gateway.oneShot.downloadedBytes)} / ${size(gateway.oneShot.totalBytes)}` : ''} · 更新 {time(gateway.oneShot.updatedAt)}</p>}
          <p>最近完整同步 {time(gateway.lastSuccessfulAt)} · 本次清理 {gateway.deletedFiles || 0} 个文件，释放 {size(gateway.deletedBytes || 0)}</p>
          {gateway.segmentStatus === 'complete' && <p>最近归档处理清理 {gateway.segmentDeletedFiles || 0} 个文件，释放 {size(gateway.segmentDeletedBytes || 0)}</p>}
          <h3>容器内文件</h3><p>仅删除容器数据卷内选中的文件；活动日志和未完成归档可能在后续同步时重新下载。</p>
          <div className="kong-files-table-wrap"><table className="kong-files-table"><thead><tr><th scope="col">选择</th><th scope="col">文件</th><th scope="col">类型</th><th scope="col">日志日期 / 来源</th><th scope="col">到期日期</th><th scope="col">大小</th><th scope="col">状态</th></tr></thead><tbody>
            {sortLogFiles(gateway.files).map((file,index)=><tr key={`${file.kind}-${file.name}-${file.source || ''}-${index}`}><td><input type="checkbox" aria-label={`选择 ${file.name} ${file.source || file.kind}`} disabled={!file.key || !file.version || busy} checked={!!file.key && selected[gateway.ip]?.[file.key]===file.version} onChange={e=>{const key=file.key,version=file.version;if(!key||!version)return;setSelected(prev=>{const next={...prev[gateway.ip]};if(e.target.checked)next[key]=version;else delete next[key];return {...prev,[gateway.ip]:next};});}}/></td><td className="kong-file-name">{file.name}</td><td><span className="kong-file-kind">{fileKinds[file.kind] || file.kind}</span></td><td>{file.day || '—'}{file.source && <small className="kong-file-source">来源：{file.source}</small>}</td><td>{file.retentionUntil || '—'}</td><td className="kong-file-size">{size(file.size)}</td><td><span className={`kong-file-status ${file.status === 'available' ? 'is-available' : ''}`}>{labels[file.status] || file.status}</span></td></tr>)}
          </tbody></table></div>{!gateway.files.length && <p>暂无已登记文件。</p>}
          <p><Button variant="destructive" disabled={busy || !Object.keys(selected[gateway.ip] || {}).length} onClick={()=>void removeFiles(gateway.ip)}>删除选中文件</Button></p>
          <h3>Kong 服务器日志目录</h3><p><Button variant="outline" disabled={busy} onClick={()=>void preview(gateway.ip)}>查看服务器日志目录</Button> 只读查看，不删除服务器文件。</p>
          {remote[gateway.ip] && <><p>{remote[gateway.ip].path} · 查看时间 {time(remote[gateway.ip].observedAt)} · 共 {remote[gateway.ip].total} 项{remote[gateway.ip].truncated ? '（仅显示前 1000 项）' : ''}{remote[gateway.ip].errors ? ` · ${remote[gateway.ip].errors} 项读取失败` : ''}</p><div className="kong-files-table-wrap"><table className="kong-files-table"><thead><tr><th scope="col">文件名</th><th scope="col">类型</th><th scope="col">大小</th><th scope="col">修改时间</th></tr></thead><tbody>{sortLogFiles(remote[gateway.ip].files).map((file,index)=><tr key={`${file.name}-${index}`}><td className="kong-file-name">{file.name}</td><td><span className="kong-file-kind">{fileKinds[file.kind] || file.kind}</span></td><td className="kong-file-size">{size(file.size)}</td><td>{time(new Date(file.mtimeNs/1000000).toISOString())}</td></tr>)}</tbody></table></div></>}
        </details>)}
      </section>
      <section className="panel settings-panel"><h2>最近执行记录</h2>
        {state.history.slice(-20).reverse().map((entry,index)=><p key={`${entry.ip}-${entry.updatedAt}-${index}`}>{time(entry.updatedAt)} · {entry.ip} · {labels[entry.status || ''] || entry.status} · {entry.message || '—'}</p>)}
        {!state.history.length && <p>暂无执行记录。</p>}
      </section>
    </>}
  </main></Shell>;
}
