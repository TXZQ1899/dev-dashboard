'use client';
import { useServerInspect } from '@/components/use-server-inspect';
import { Fragment, useEffect, useMemo, useRef, useState } from 'react';
import { ChevronRight, Download, X } from 'lucide-react';
import { jumpserver, jumpserverLoginUrl } from '@/lib/jumpserver';
import { Input } from '@/components/ui/input';
import { Button } from '@/components/ui/button';
import { ApplicationCheckLink } from '@/components/application-check-link';
import { IpMetaCell } from '@/components/ip-meta-cell';
import { loginClass } from '@/lib/jumpserver-overview';
import { instances } from '@/lib/ecs';

import { processType, processTypes, durations, processRows, filterProcesses, hideOperationalProcess, jvmMemory, matchesProcessQuery, matchesServerQuery, formatDuration, paginate, locationHint, findLocationBlock, isMiddlewareProcess, formatCommand, COMMAND_COLLAPSE_THRESHOLD, type Asset, type Inspection, type ProcessRow, type ProcessType, type Duration, type Route } from '@/lib/server-processes';
import { ipSpecSummary, tomcatInstanceName, tomcatProcessApp, jarBusinessName, jarProcessApp, ipDeployEnvironments, appDeployEnvironments } from '@/lib/process-comparison';
import { apps, envs, shortLabels, labels, type Env } from '@/lib/inventory';
import { isLocalDatacenterIp } from '@/lib/datacenter-networks';
import { formatBeijingTime } from '@/lib/datetime';
import { createServerProcessWorkbook, serverProcessExportRows } from '@/lib/server-process-export';
import { buildExportAssociations } from '@/lib/server-process-export-associations';
import { findUpstreamDefinitions } from '@/lib/nginx-upstream-config';
type ConfigFile = { path: string; instance: string; content: string; base64: string; bytes: number };
const statuses: Record<string,string> = {complete:'采集完整',partial:'采集不完整',failed:'采集失败',not_collected:'未采集',not_running:'未发现运行中的 Nginx',unknown:'无法确认',sudo_password_error:'sudo 密码错误，Nginx 未采集',sudo_unavailable:'sudo 不可用，Nginx 未采集'};
const webappStatuses: Record<string,string> = {complete:'采集完整',partial:'采集不完整',failed:'采集失败',not_collected:'未采集',absent:'目录不存在'};
// 采集时间统一按北京时间展示。
function date(value: string) { return formatBeijingTime(value, '—'); }
// 进程启动时间：日期第一行，时间第二行。
function startTimeCell(value: string) {
  const text = formatBeijingTime(value, '—');
  if (text === '—') return '—';
  const [day, time] = text.split(' ');
  return <>{day}<small className="block text-muted-foreground">{time}</small></>;
}
// 运行时间只保留天和小时，去掉分钟。
function elapsedCell(seconds: number) {
  return `${Math.floor(seconds/86400)}天 ${Math.floor(seconds%86400/3600)}小时`;
}
function ListeningPortInventory({inspection}: {inspection: Inspection}) {
  if(inspection.portStatus==='failed')return <p role="status" className="text-sm text-amber-700">TCP 监听端口采集失败，不能据此判断没有监听。</p>;
  if(!inspection.appPorts?.length)return inspection.portStatus==='complete'?<p className="text-sm text-muted-foreground">本次未观察到服务器 TCP 监听端口。</p>:null;
  const count=new Set(inspection.appPorts.map(p=>p.port)).size;
  return <details><summary className="cursor-pointer font-medium">服务器 TCP 监听端口（{count}）</summary>
    <p className="text-xs text-muted-foreground">端口可见不代表 PID 可见；推断归属与直接确认的 PID 分开显示。</p>
    <ul className="text-sm space-y-0.5">{inspection.appPorts.map((p,i)=><li key={i} title={p.basis}>
      <code>{p.port}</code> · {p.addresses.join(', ')||'绑定地址未知'} · {p.pids.length?`${p.app} · PID ${p.pids.join(', ')}`:p.ownershipConfidence==='INFERRED'?`归属推断 · 候选 PID ${p.candidatePids?.join(', ')}`:p.ownershipConfidence==='AMBIGUOUS'?`归属有歧义 · 候选 PID ${p.candidatePids?.join(', ')}`:'进程归属未确认'}
    </li>)}</ul></details>;
}
function ProcessListeningPorts({process}: {process: ProcessRow['process']}) {
  const exact=process.ports||[];
  const inferred=(process.inferredPorts||[]).filter(p=>!exact.includes(p.port));
  const ports=[...new Set(inferred.map(p=>p.port))].sort((a,b)=>a-b);
  const docker=process.dockerListeners;
  if(!exact.length&&!ports.length&&!docker)return <span title="未确认该进程的监听端口；不能据此判断没有监听">—</span>;
  return <>{!!exact.length&&<code>{exact.join(', ')}</code>}{!!ports.length&&<span className="block text-amber-700" title={inferred.map(p=>`${p.address}:${p.port}/tcp：${p.basis}`).join('；')}><code>{ports.join(', ')}</code>（推断）</span>}{docker&&<div className="text-xs text-muted-foreground" title={`容器 ID：${docker.containerId}；网络空间：${docker.networkNamespace}。容器内监听与 Docker 映射均为独立观察，不代表转发成功或对外可达。`}>容器 TCP：{docker.listeners.length?docker.listeners.map(p=>`${p.address}:${p.port}`).join(', '):'未观察到 PID 监听'}{docker.publishedPorts.length>0&&<div>Docker 映射配置：{docker.publishedPorts.map((p,i)=><span key={i}>{i>0?'、':''}{p.hostIp||'绑定地址未知'}:{p.hostPort} → {p.containerPort}/tcp</span>)}</div>}</div>}</>;
}
function csvCell(value: string): string {
  return /[",\n]/.test(value) ? '"' + value.replace(/"/g, '""') + '"' : value;
}
// 导出“不可登录/未检查”服务器列表，列与页面展示完全一致。
function exportServersCsv(assets: Asset[], login: string) {
  const statusText = login === 'unchecked' ? '未检查' : '不可登录';
  const header = ['IP','主机名','登录状态','原因','检查时间','账号尝试'];
  const lines = [header.map(csvCell).join(',')];
  for (const a of assets) {
    lines.push([
      a.ip || '',
      a.hostname || '',
      statusText,
      a.inspection?.reason || '当前版本未采集',
      a.inspection ? date(a.inspection.checkedAt) : '—',
      a.inspection?.attempts?.map(t => `${t.account}：${t.reason}`).join('；') || '—',
    ].map(csvCell).join(','));
  }
  const bom = '\uFEFF';
  const blob = new Blob([bom + lines.join('\r\n')], { type: 'text/csv;charset=utf-8;' });
  const url = URL.createObjectURL(blob);
  const link = document.createElement('a');
  link.href = url;
  link.download = login === 'unchecked' ? 'unchecked-servers.csv' : 'unreachable-servers.csv';
  link.click();
  setTimeout(() => URL.revokeObjectURL(url), 1000);
}
function downloadConfigFile(asset: Asset, file: ConfigFile) {
  const bytes=Uint8Array.from(atob(file.base64),c=>c.charCodeAt(0));
  const url=URL.createObjectURL(new Blob([bytes],{type:'application/octet-stream'}));
  const link=document.createElement('a');link.href=url;link.download=asset.ip+'-'+file.path.split('/').pop();link.click();
  setTimeout(()=>URL.revokeObjectURL(url),1000);
}
function ConfigFileContent({asset, file, route, files}: {asset: Asset; file: ConfigFile; route: Route; files: ConfigFile[]}) {
  const uri=route.uri;
  // 按 URI 在原始配置文本中定位对应 location 块，渲染时高亮并在挂载后滚动到该行。
  const block=uri?findLocationBlock(file.content,uri):null;
  const boxRef=useRef<HTMLPreElement>(null);
  const lineRef=useRef<HTMLSpanElement>(null);
  useEffect(()=>{
    const box=boxRef.current, line=lineRef.current;
    // 把定位行滚到配置框顶部附近，避免整页跟着跳动。
    if(box&&line)box.scrollTop=Math.max(0,line.offsetTop-12);
  },[file.path,uri]);
  const lines=file.content.split(/\r?\n/);
  const missNote=!block&&uri?(uri==='(TCP/UDP)'?'该路由为四层 stream 转发，没有 location 块。':uri==='/'?'该路由由 server 级默认配置处理，未找到显式 location 块。':`未在原始配置中找到 ${uri} 对应的 location 块。`):'';
  return <div className="space-y-2">
    <p className="text-xs break-all text-muted-foreground">来源配置文件：<code>{file.path}</code> · {file.instance} · {file.bytes} 字节</p>
    <div className="flex flex-wrap items-center gap-2">
      <button className="border rounded p-2 text-sm" onClick={()=>downloadConfigFile(asset,file)}>下载原始文件</button>
      <RouteTargetEditor asset={asset} route={route} files={files}/>
    </div>
    {block&&<p className="text-xs text-muted-foreground">已定位到该 URI 的配置块：第 {block.start+1}–{block.end+1} 行，已高亮。</p>}
    {!!missNote&&<p className="text-xs text-muted-foreground">{missNote}</p>}
    <pre ref={boxRef} className="relative overflow-auto max-h-96 bg-muted rounded p-3 text-xs whitespace-pre">{lines.map((line,i)=>
      <span key={i} ref={block&&i===block.start?lineRef:undefined} className={block&&i>=block.start&&i<=block.end?'nginx-location-line':''}>{line}{'\n'}</span>)}
    </pre>
  </div>;
}
// "修改转发目标"入口是否可用；不可用时返回给用户看的原因。
function routeModifyBlockReason(route: Route): string {
  if(route.directive!=='proxy_pass')return '仅支持 proxy_pass 路由';
  if(route.backends.length!==1)return '该路由后端不唯一，暂不支持在线修改';
  const backend=route.backends[0];
  if(backend.resolution==='hostname')return '后端是域名，暂不支持在线修改';
  if(backend.resolution==='dynamic')return '转发目标含变量，暂不支持在线修改';
  if(backend.resolution==='unix')return '后端是 Unix socket，暂不支持在线修改';
  if(backend.resolution!=='ip')return '后端不是直连 IP:端口，暂不支持在线修改';
  return '';
}
type TargetChange={line:number;old:string;new:string|null;oldSha256:string};
type TargetFields={host:string;port:string;remove?:boolean};
type TargetPreview={conf:string;changes:TargetChange[];backupPrefix:string;previewToken:string;request:Record<string,unknown>;
  relatedRoutes:{uri:string;domains:string[];listen:string[];directive:string}[]};
type TargetResult={status:'reloaded'|'test_failed'|'reload_failed'|'restore_failed'|'unknown';testOutput:string;reloadOutput?:string;error?:string;backup?:string};
function RouteTargetEditor({asset, route, files}: {asset: Asset; route: Route; files: ConfigFile[]}) {
  const [host,setHost]=useState('');
  const [port,setPort]=useState('');
  const [stage,setStage]=useState<'form'|'preview'|'result'>('form');
  const [busy,setBusy]=useState(false);
  const [error,setError]=useState('');
  const [preview,setPreview]=useState<TargetPreview|null>(null);
  const [result,setResult]=useState<TargetResult|null>(null);
  const [open,setOpen]=useState(false);
  const [drafts,setDrafts]=useState<Record<string,TargetFields>>({});
  const authority=route.target.match(/^https?:\/\/([A-Za-z0-9_][A-Za-z0-9_.-]*)(?:\/|$)/)?.[1];
  const upstream=route.directive==='proxy_pass'&&authority===route.upstream&&authority&&!/\$/.test(route.target)
    &&!/^\d+(?:\.\d+){3}$/.test(authority)?authority:'';
  const definitions=useMemo(()=>findUpstreamDefinitions(files,route.instance||'',upstream),[files,route.instance,upstream]);
  const definition=definitions.length===1?definitions[0]:null;
  const endpoints=route.backends.filter(backend=>backend.resolution==='ip'&&backend.port&&/^\d+(?:\.\d+){3}$/.test(backend.host))
    .map(backend=>`${backend.host}:${backend.port}`);
  const members=endpoints.filter(endpoint=>endpoints.indexOf(endpoint)===endpoints.lastIndexOf(endpoint));
  function memberFields(endpoint: string): TargetFields {
    const [originalHost,originalPort]=endpoint.split(':');
    return drafts[endpoint]??{host:originalHost,port:originalPort};
  }
  let reason='';
  if(route.context==='stream')reason='仅支持 HTTP 反向代理路由';
  else if(definitions.length>1)reason='命名 upstream 的来源文件不唯一';
  else if(definition)reason=members.length?'':'没有可唯一选择的 IPv4 成员';
  else if(upstream&&endpoints.length)reason='未在同一 Nginx 实例的采集归档中找到 upstream 定义';
  else reason=routeModifyBlockReason(route);
  if(reason||!route.file)return <p className="text-xs text-muted-foreground">修改转发目标：{reason||'未记录来源配置文件，请重新采集'}</p>;
  async function call(path: string, body: Record<string, unknown>) {
    const response=await fetch(path,{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify(body)});
    const data=await response.json() as Record<string, unknown>;
    if(!response.ok)throw new Error((data.error as string)||'请求失败');
    return data;
  }
  async function runPreview() {
    const targets: (TargetFields&{member:string})[]=definition?members.map(member=>({member,...memberFields(member)}))
      .filter(target=>target.remove||`${target.host.trim()}:${target.port.trim()}`!==target.member):[{member:'',host,port}];
    if(!targets.length){setError('请至少修改一个 upstream 成员');return;}
    for(const target of targets) {
      if(target.remove)continue;
      const label=target.member?`${target.member}：`:'';
      if(!/^\d{1,3}(\.\d{1,3}){3}$/.test(target.host.trim())){setError(label+'请输入合法的 IPv4 地址');return;}
      const portNumber=Number(target.port);
      if(!/^\d+$/.test(target.port.trim())||portNumber<1||portNumber>65535){setError(label+'端口必须是 1-65535 的整数');return;}
    }
    const edits=targets.map(target=>target.remove?{member:target.member,operation:'remove'}:
      {member:target.member,newHost:target.host.trim(),newPort:Number(target.port)});
    const request={asset:asset.id,conf:route.file,uri:route.uri,
      ...(definition?{memberEdits:edits}:{newHost:host.trim(),newPort:Number(port)})};
    setBusy(true);setError('');
    try {
      const data=await call('/api/nginx/route-target/preview',request);
      setPreview({...data,request} as unknown as TargetPreview);setStage('preview');
    } catch(e) {setError(e instanceof Error?e.message:'预览失败');} finally {setBusy(false);}
  }
  async function runApply() {
    if(!preview)return;
    setBusy(true);setError('');
    try {
      const data=await call('/api/nginx/route-target/apply',{...preview.request,previewToken:preview.previewToken,
        ...('memberEdits' in preview.request?{}:{oldSha256:preview.changes[0].oldSha256})});
      setResult(data as unknown as TargetResult);setStage('result');
    } catch(e) {setError(e instanceof Error?e.message:'执行失败');} finally {setBusy(false);}
  }
  function reset() {setStage('form');setPreview(null);setResult(null);setError('');}
  const removals=preview?.changes.filter(change=>change.new===null).length||0;
  const statusText: Record<TargetResult['status'],string>={reloaded:'已请求 Nginx reload',test_failed:'校验失败，已自动还原',reload_failed:'配置已写入但 reload 失败',restore_failed:'校验失败且自动还原失败',unknown:'执行结果待核实'};
  return <div className={open?'basis-full space-y-2 border-t pt-3':'contents'}>
    {!open&&<button className="border rounded p-2 text-sm" onClick={()=>setOpen(true)}>{definition?'修改 upstream 成员':'修改转发目标'}</button>}
    {!open&&definition&&<p className="text-xs text-muted-foreground break-all"><code>{upstream}</code> · <code>{definition.path}</code></p>}
    {open&&stage==='form'&&<div className="space-y-2">
      {definition?<>
        <p className="text-sm font-medium"><code>{route.uri}</code> 引用 <code>{upstream}</code>，成员定义在 <code className="break-all">{definition.path}</code></p>
        <p className="text-xs text-muted-foreground">可在同一批次替换地址或勾选移除。确认后一次写入，通过校验后统一 reload。</p>
        {members.map(endpoint=>{
          const fields=memberFields(endpoint);
          return <div className="flex flex-wrap items-center gap-2" key={endpoint}>
            <code className="min-w-40 text-sm">{endpoint}</code>
            <Input className="max-w-[180px]" type="text" aria-label={`${endpoint} 的新 IP`} value={fields.host} disabled={busy||fields.remove}
              onChange={e=>setDrafts({...drafts,[endpoint]:{...fields,host:e.target.value}})}/>
            <Input className="max-w-[120px]" type="text" inputMode="numeric" aria-label={`${endpoint} 的新端口`} value={fields.port} disabled={busy||fields.remove}
              onChange={e=>setDrafts({...drafts,[endpoint]:{...fields,port:e.target.value}})}/>
            <label className="inline-flex items-center gap-2 text-sm">
              <input type="checkbox" aria-label={`移除成员 ${endpoint}`} checked={!!fields.remove} disabled={busy}
                onChange={e=>setDrafts({...drafts,[endpoint]:{...fields,remove:e.target.checked}})}/>
              移除
            </label>
          </div>;
        })}
      </>:<>
        <p className="text-sm font-medium">修改 {route.uri} 的转发目标（当前 {route.backends[0].host} / {route.backends[0].port||'—'}）</p>
        <div className="flex flex-wrap items-center gap-2">
          <Input className="max-w-[180px]" type="text" aria-label="新的后端 IP" placeholder="新的后端 IP，如 10.179.5.147" value={host} disabled={busy} onChange={e=>setHost(e.target.value)}/>
          <Input className="max-w-[120px]" type="text" inputMode="numeric" aria-label="新的端口" placeholder="端口，如 8091" value={port} disabled={busy} onChange={e=>setPort(e.target.value)}/>
        </div>
      </>}
      <div className="flex flex-wrap items-center gap-2">
        <button className="border rounded p-2 text-sm" disabled={busy} onClick={()=>{void runPreview();}}>{busy?'预览中…':'预览变更'}</button>
        <button className="border rounded p-2 text-sm" disabled={busy} onClick={()=>setOpen(false)}>收起</button>
      </div>
      <p className="text-xs text-muted-foreground">提交后先返回差异预览，确认后才写盘执行；nginx -t 校验失败会自动还原备份且不 reload，通过后才 reload。reload 会立即生效该机上所有 Nginx 配置变更（包括其他未发布的修改）；Nginx 进程若重启过，请先「单独重新采集此服务器」。</p>
    </div>}
    {open&&stage==='preview'&&preview&&<div className="space-y-2">
      <p className="text-sm font-medium break-all">变更预览（{preview.conf}）</p>
      {removals>0&&<p className="text-sm">将替换 {preview.changes.length-removals} 个成员，移除 {removals} 个成员。</p>}
      <pre className="overflow-auto max-h-60 bg-muted rounded p-3 text-xs"><code>{preview.changes.map(change=>change.new===null
        ?`第 ${change.line} 行（移除成员）\n- ${change.old}`:`第 ${change.line} 行\n- ${change.old}\n+ ${change.new}`).join('\n\n')}{`\n\n将创建备份：${preview.backupPrefix}<时间戳>.<唯一后缀>`}</code></pre>
      {definition&&<div className="space-y-1 text-sm">
        <p className="text-amber-700">修改 <code>{upstream}</code> 的成员会影响引用它的路由。当前磁盘配置中识别到 {preview.relatedRoutes?.length||0} 条静态引用。</p>
        <ul className="max-h-40 overflow-auto list-disc pl-5">{preview.relatedRoutes?.map((related,i)=><li key={i}>{related.domains.join(', ')||'未配置域名'} · {related.listen.join(', ')||'默认监听'} · <code>{related.uri}</code></li>)}</ul>
      </div>}
      <div className="flex gap-2">
        <button className="border rounded p-2 text-sm font-medium" disabled={busy} onClick={()=>{void runApply();}}>{busy?'执行中…':definition?`确认提交 ${preview.changes.length} 项变更并 reload`:'确认执行（写盘并 reload）'}</button>
        <button className="border rounded p-2 text-sm" disabled={busy} onClick={reset}>取消</button>
      </div>
    </div>}
    {open&&stage==='result'&&result&&<div className="space-y-2">
      <p role="status" className={result.status==='reloaded'?'text-sm text-green-700':'text-sm text-red-700'}>{statusText[result.status]}{result.backup?` · 备份：${result.backup}`:''}</p>
      {result.error&&<p role="alert" className="text-sm text-red-700">{result.error}</p>}
      {result.testOutput&&<pre className="overflow-auto max-h-60 bg-muted rounded p-3 text-xs">{result.testOutput}</pre>}
      {result.reloadOutput&&<pre className="overflow-auto max-h-60 bg-muted rounded p-3 text-xs">{result.reloadOutput}</pre>}
      <button className="border rounded p-2 text-sm" onClick={reset}>返回</button>
    </div>}
    {!!error&&<p role="alert" className="text-sm text-red-700">{error}</p>}
  </div>;
}
// 配置文件加载状态由 ServerDetails 持有并共享：路由行展开与原始配置列表复用同一次请求。
function NginxConfigs({asset, inspection, files, busy, error, load}: {asset: Asset; inspection: Inspection; files: ConfigFile[]|null; busy: boolean; error: string; load: ()=>void}) {
  return <div className="space-y-3">
    <h3 className="font-medium">Nginx 原始配置文件（{inspection.configurationCount||0}）</h3>
    {!!inspection.configurationCount && !files && <button className="border rounded p-2" disabled={busy} onClick={load}>{busy?'读取中…':'查看原始配置文件'}</button>}
    {error&&<p role="alert">{error}</p>}
    {files?.map((file,i)=><details className="border rounded p-3" key={i}><summary className="cursor-pointer">{file.path} · {file.bytes} 字节 · {file.instance}</summary><button className="border rounded p-2 my-2" onClick={()=>downloadConfigFile(asset,file)}>下载原始文件</button><pre className="overflow-auto max-h-96 bg-muted rounded p-3 text-xs whitespace-pre">{file.content}</pre></details>)}
  </div>;
}
// 复制到剪贴板：优先 Clipboard API，不可用时回退到临时 textarea。
async function copyToClipboard(text: string) {
  if (navigator.clipboard?.writeText) {
    await navigator.clipboard.writeText(text);
    return;
  }
  const area = document.createElement('textarea');
  area.value = text;
  area.style.position = 'fixed';
  area.style.opacity = '0';
  document.body.appendChild(area);
  area.select();
  document.execCommand('copy');
  document.body.removeChild(area);
}
// 长命令弹窗：展示格式化后的完整命令，支持复制与关闭。
function CommandDialog({command, onClose}: {command: string; onClose: ()=>void}) {
  const [copied,setCopied]=useState(false);
  const formatted=formatCommand(command);
  return <div className="fixed inset-0 z-50 flex items-center justify-center bg-black/50 p-4" role="dialog" aria-modal="true" aria-labelledby="process-command-dialog-title">
    <div className="flex max-h-[85vh] w-full max-w-4xl flex-col gap-3 rounded-lg border bg-background p-6 shadow-lg">
      <div className="flex items-start justify-between gap-4">
        <h3 id="process-command-dialog-title" className="font-semibold">进程完整命令</h3>
        <button type="button" aria-label="关闭" className="command-dialog-close" onClick={onClose}><X size={16}/></button>
      </div>
      <pre className="command-dialog-pre">{formatted}</pre>
      <div className="flex justify-end">
        <Button size="sm" onClick={()=>{void copyToClipboard(formatted).then(()=>setCopied(true)).catch(()=>setCopied(false));}}>{copied?'已复制':'复制'}</Button>
      </div>
    </div>
  </div>;
}
// 进程命令列：超长命令折叠为预览，通过"展开详情"打开完整命令弹窗。
function ProcessCommand({command, onExpand}: {command: string; onExpand: (command: string)=>void}) {
  const long=command.length>COMMAND_COLLAPSE_THRESHOLD;
  return <>
    <span className={long?'command-preview text-xs font-mono':'text-xs whitespace-pre-wrap break-all font-mono'}>{command}</span>
    {long&&<button type="button" className="command-expand" onClick={()=>onExpand(command)}>展开详情</button>}
  </>;
}
// 单独采集的忙态/消息由 ServerInspections 统一持有（行内按钮与详情按钮共用同一状态）。
function ServerDetails({asset, inspectState, onInspect}: {asset: Asset; inspectState?: {busy:boolean;message:string;error:string}; onInspect: (asset: Asset)=>void}) {
  const inspection=asset.inspection!;
  const [routeQuery,setRouteQuery]=useState('');
  const [webappQuery,setWebappQuery]=useState('');
  const [routeIndex,setRouteIndex]=useState(-1);
  const [files,setFiles]=useState<ConfigFile[]|null>(null);
  const [filesBusy,setFilesBusy]=useState(false);
  const [filesError,setFilesError]=useState('');
  async function loadFiles() {
    setFilesBusy(true);setFilesError('');
    try {
      const response=await fetch('/api/settings/nginx-configs?'+new URLSearchParams({version:inspection.configurationVersion||'',asset:asset.id}),{cache:'no-store'});
      const result=await response.json() as {files?: ConfigFile[]; error?: string};
      if(!response.ok)throw new Error(result.error||'无法读取原始配置');
      setFiles(result.files||[]);
    } catch(e) {setFilesError(e instanceof Error?e.message:'读取失败');} finally {setFilesBusy(false);}
  }
  const routeFilter=routeQuery.trim().toLowerCase();
  const routes=routeFilter?inspection.nginxRoutes.filter(r=>(r.domains.join(' ')+' '+r.uri).toLowerCase().includes(routeFilter)):inspection.nginxRoutes;
  const webappFilter=webappQuery.trim().toLowerCase();
  const webappRows=inspection.webapps&&webappFilter?inspection.webapps.apps.filter(a=>a.name.toLowerCase().includes(webappFilter)):inspection.webapps?.apps||[];
  function toggleRoute(i: number) {
    if(routeIndex===i) {setRouteIndex(-1);return;}
    setRouteIndex(i);
    if(inspection.configurationCount&&!files&&!filesBusy&&!filesError)loadFiles();
  }
  const expandedRoute=routeIndex>=0&&routeIndex<routes.length?routes[routeIndex]:null;
  // 旧快照未记录路由来源文件：仅采集到一个配置文件时可直接关联，否则不猜测。
  const expandedFile=expandedRoute?(expandedRoute.file?files?.find(f=>f.path===expandedRoute.file):(files&&files.length===1?files[0]:undefined)):undefined;
  return <div className="space-y-4 border rounded-lg p-4">
    <h3 className="font-semibold">{asset.ip} · {asset.hostname} · 服务器详情</h3>
    <p>检查时间：{date(inspection.checkedAt)} · 账号：{inspection.account||'—'} · 进程：{statuses[inspection.processStatus]} · Nginx：{statuses[inspection.nginxStatus]}</p>
    <p>sudo：{({root:'已是 root',passwordless:'免密提权成功',password:'密码提权成功',password_error:'提权失败',password_required:'未配置密码',denied:'无权限',timeout:'超时'} as Record<string,string>)[inspection.sudoStatus||'']||'未检查'}</p>
    {inspection.serverUsage&&<p>CPU 使用率：<strong className={inspection.serverUsage.cpuPercent>=80?'text-red-600':inspection.serverUsage.cpuPercent>=50?'text-amber-600':''}>{inspection.serverUsage.cpuPercent}%</strong> · 内存使用率：<strong className={inspection.serverUsage.memPercent>=80?'text-red-600':inspection.serverUsage.memPercent>=50?'text-amber-600':''}>{inspection.serverUsage.memPercent}%</strong>（{inspection.serverUsage.memUsedMB>=1024?`${(inspection.serverUsage.memUsedMB/1024).toFixed(1)}G`:`${inspection.serverUsage.memUsedMB}M`} / {inspection.serverUsage.memTotalMB>=1024?`${(inspection.serverUsage.memTotalMB/1024).toFixed(1)}G`:`${inspection.serverUsage.memTotalMB}M`}）</p>}
    <div className="space-y-1">
      <button className="border rounded p-2 text-sm" disabled={inspectState?.busy} onClick={()=>onInspect(asset)}>{inspectState?.busy?'任务启动中…':'单独重新采集此服务器'}</button>
      <p className="text-xs text-muted-foreground">仅重新采集这台服务器的进程、Docker 容器、Nginx 配置与 Webapps 应用目录，不影响其他数据；完成后需刷新页面。提权失败的服务器会先弹出提权方式选择框（新的 root 密码或 sudo su）。</p>
      {inspectState?.message&&<p role="status" className="text-sm text-green-700">{inspectState.message}</p>}
      {inspectState?.error&&<p role="alert" className="text-sm text-red-700">{inspectState.error}</p>}
    </div>
    {!!inspection.warnings?.length&&<p className="text-amber-700">{inspection.warnings.join('；')}</p>}
    {!!inspection.attempts?.length&&<p>连接尝试：{inspection.attempts.map(a=>`${a.account}：${a.reason}`).join('；')}</p>}
    <ListeningPortInventory inspection={inspection}/>{inspection.dockerProcessListeners?.status==='partial'&&<p className="text-xs text-amber-700">部分 Docker 进程监听未能核实{inspection.dockerProcessListeners.truncated?'（超过采集上限）':''}。</p>}
    {inspection.docker&&<details><summary className="cursor-pointer font-medium">Docker 运行中容器（{inspection.docker.containers.length}）</summary>
      <p className="text-sm text-muted-foreground">状态：{({complete:'采集完整',partial:'部分采集',failed:'采集失败或无 Docker 权限',not_available:'Docker 命令不可用'} as Record<string,string>)[inspection.docker.status]}。PID 为容器 init 的宿主机 PID；端口为 Docker 配置，不能证明实际监听。</p>
      {!!inspection.docker.containers.length&&<div className="overflow-auto"><table className="w-full text-sm text-left"><thead><tr>{['容器','宿主机 PID','镜像','启动命令','容器端口 / 宿主机发布'].map(h=><th className="p-2" key={h}>{h}</th>)}</tr></thead><tbody>
        {inspection.docker.containers.map(c=><tr key={c.id} className="border-t"><td className="p-2">{c.name}</td><td className="p-2">{c.initPid}</td><td className="p-2 break-all">{c.image}</td><td className="p-2 break-all font-mono">{c.command}</td><td className="p-2">{c.ports.map((p,i)=><div key={i}>{p.containerPort}{p.hostPort?` → ${p.hostIp||'*'}:${p.hostPort}`:'（未发布）'}</div>)}</td></tr>)}
      </tbody></table></div>}
    </details>}
    {!!inspection.webapps&&<details><summary className="cursor-pointer font-medium">Webapps 应用目录（{inspection.webapps.apps.length}）</summary>
      <p className="text-sm text-muted-foreground">采集 /var/www/webapps 一级子目录；已忽略 __ 开头、_buff 结尾及日期时间戳后缀的备份目录 · {webappStatuses[inspection.webapps.status]||inspection.webapps.status}</p>
      {!!inspection.webapps.apps.length&&<Input className="my-2 max-w-xs" type="search" aria-label="按名称查找 Webapps 应用目录" placeholder="按应用名查找" value={webappQuery} onChange={e=>setWebappQuery(e.target.value)}/>}
      {!!webappRows.length&&<div className="overflow-auto max-h-96"><table className="w-full text-sm text-left"><thead><tr>{['应用名','更新时间'].map(h=><th className="p-2" key={h}>{h}</th>)}</tr></thead><tbody>
        {webappRows.map((a,i)=><tr key={i} className="border-t"><td className="p-2"><code>{a.name}</code></td><td className="p-2 whitespace-nowrap">{a.mtime?date(a.mtime):'—'}</td></tr>)}
      </tbody></table></div>}
      {!!inspection.webapps.apps.length&&!webappRows.length&&<p className="text-sm">没有匹配的应用目录。</p>}
      {!inspection.webapps.apps.length&&<p className="text-sm">{inspection.webapps.status==='absent'?'该服务器没有 /var/www/webapps 目录':'没有符合采集规则的应用目录'}</p>}
    </details>}
    <details><summary className="cursor-pointer font-medium">Nginx 域名 / URI / Upstream（{inspection.nginxRoutes.length} 条）</summary>
      {!!inspection.nginxRoutes.length&&<Input className="my-2 max-w-xs" type="search" aria-label="按域名或 URI 筛选 Nginx 路由" placeholder="按域名或 URI 筛选，例如 /api" value={routeQuery} onChange={e=>{setRouteQuery(e.target.value);setRouteIndex(-1);}}/>}
      <div className="overflow-auto max-h-96"><table className="w-full text-sm text-left"><thead><tr>{['实例 / 监听','域名','URI','URI 说明','转发目标','后端 IP / 端口'].map(h=><th className="p-2" key={h}>{h}</th>)}</tr></thead><tbody>
      {routes.map((r,i)=><Fragment key={i}>
        <tr className={`border-t ${routeIndex===i?'bg-muted/60':'hover:bg-muted/40'} cursor-pointer`} title="点击展开/收起这条配置的原始配置文件" onClick={()=>toggleRoute(i)}><td className="p-2">{r.instance}<br/>{r.listen.join(', ')}</td><td className="p-2">{r.domains.join(', ')||'未配置域名'}</td><td className="p-2">{r.uri}</td><td className="p-2 text-muted-foreground">{locationHint(r.uri)||'—'}</td><td className="p-2 break-all">{r.directive}<br/>{r.target||'无代理目标'}</td><td className="p-2">{r.backends.map((b,j)=><div key={j}>{b.host} / {b.port||'—'}{b.resolution==='hostname'?'（域名，未解析 IP）':b.resolution==='dynamic'?'（动态变量）':b.resolution==='unix'?'（Unix socket）':''}</div>)}</td></tr>
        {routeIndex===i&&<tr><td colSpan={6} className="border-t bg-muted/30 p-3">
          {!inspection.configurationCount&&<p className="text-sm">该服务器未采集到 Nginx 配置文件，无法展开原始配置。</p>}
          {!!inspection.configurationCount&&!files&&!filesError&&<button className="border rounded p-2 text-sm" disabled={filesBusy} onClick={loadFiles}>{filesBusy?'读取中…':'查看相关原始配置文件'}</button>}
          {filesError&&<p role="alert" className="text-sm text-red-700">{filesError}</p>}
          {files&&expandedFile&&<ConfigFileContent asset={asset} file={expandedFile} route={r} files={files}/>}
          {files&&!expandedFile&&<p className="text-sm text-muted-foreground">{r.file?`未在采集到的配置文件中找到 ${r.file}（可能读取失败）`:'该快照未记录这条路由的来源配置文件，且采集到多个配置文件无法确定来源；重新采集后可自动关联'}</p>}
        </td></tr>}
      </Fragment>)}
      </tbody></table></div>
      {!routes.length&&<p className="text-sm">没有匹配的 Nginx 路由。</p>}
    </details>
    <NginxConfigs key={asset.id+inspection.configurationVersion} asset={asset} inspection={inspection} files={files} busy={filesBusy} error={filesError} load={loadFiles}/>
  </div>;
}
// 展开详情框中进程列表的每页条数。
const DETAIL_SIZE=10;
// 统计一台服务器的进程类别数量，按 processTypes 顺序返回有进程的类别。
function categoryCounts(rows: ProcessRow[]): [ProcessType,number][] {
  const counts=new Map<ProcessType,number>();
  for(const r of rows)counts.set(r.type,(counts.get(r.type)||0)+1);
  return processTypes.filter((t): t is ProcessType=>t!=='全部进程').map(t=>[t,counts.get(t)||0] as [ProcessType,number]).filter(([,n])=>n>0);
}
// 服务器监听端口列表：优先取采集的 appPorts，旧快照回退到各进程端口的并集；
// 完全没有端口数据（旧快照）时返回 null，页面显示“—”。
function listeningPorts(asset: Asset): number[]|null {
  const inspection=asset.inspection!;
  if(inspection.portStatus==='failed'||inspection.portStatus==='not_collected')return null;
  if(inspection.appPorts)return [...new Set(inspection.appPorts.map(p=>p.port))].sort((a,b)=>a-b);
  const ports=new Set<number>();let collected=false;
  for(const p of inspection.processes)if(p.ports){collected=true;for(const port of p.ports)ports.add(port);}
  return collected?[...ports].sort((a,b)=>a-b):null;
}
function exportProcessName(r: ProcessRow): string {
  if(r.workerCount)return 'Nginx worker';
  const business=!r.docker&&!r.kubernetes&&r.type==='Tomcat'?tomcatInstanceName(r.process.command)
    :!r.docker&&!r.kubernetes&&r.type==='Java Jar'?jarBusinessName(r.process.command):undefined;
  return r.docker?r.docker.container.name:business||r.name;
}
function exportProcessWorkbook(groups: {asset: Asset; rows: ProcessRow[]}[], assets: Asset[], allRows: ProcessRow[]) {
  const associations=buildExportAssociations(assets,instances,apps);
  const rows=serverProcessExportRows(groups,{spec:ipSpecSummary,ports:listeningPorts,categories:categoryCounts,name:exportProcessName,date,instance:associations.instance,application:associations.match,canAssociate:associations.canAssociate,allRows});
  const bytes=createServerProcessWorkbook(rows);
  const url=URL.createObjectURL(new Blob([new Uint8Array(bytes).buffer],{type:'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet'}));
  const link=document.createElement('a');link.href=url;link.download='JumpServer服务器与进程.xlsx';link.click();
  setTimeout(()=>URL.revokeObjectURL(url),1000);
}
// 将规格文本（如 "2C 4G"）解析为可比较的数值，CPU 权重高于内存；无数据返回 -1。
function specScore(ip: string): number {
  const s=ipSpecSummary(ip);
  const cpu=s.match(/(\d+)C/);
  const mem=s.match(/(\d+(?:\.\d+)?)G/);
  if(!cpu&&!mem)return -1;
  return (cpu?parseInt(cpu[1],10):0)*1000+(mem?parseFloat(mem[1]):0);
}
export function ServerInspections({processRequest}: {processRequest?: {ip: string; exact?: boolean} | null}) {
  const [login,setLogin]=useState('can_login');
  const [query,setQuery]=useState(processRequest?.exact ? processRequest.ip : '');
  const [duration,setDuration]=useState<Duration>('all');
  const [env,setEnv]=useState<Env|'all'|'unknown'>('all');
  const [owner,setOwner]=useState<'all'|'local'|'aliyun'>('all');
  const [page,setPage]=useState(1);
  const [size,setSize]=useState(25);
  const [sort,setSort]=useState<{field:'ip'|'spec'|'cpu'|'mem';dir:'asc'|'desc'}>({field:'ip',dir:'asc'});
  // 每个可登录 IP 的展开状态：进程类别 + 详情分页页码。
  const [expanded,setExpanded]=useState<Record<string,{type:ProcessType;page:number}>>({});
  const [selected,setSelected]=useState('');
  // 进程详情表排序：按 asset.id 隔离，默认内存%降序。
  const [procSort,setProcSort]=useState<Record<string,{field:'cpu'|'mem';dir:'asc'|'desc'}>>({});
  // 展开详情框内的进程搜索：按 asset.id 隔离，匹配 PID / 进程名 / 监听端口 / 详细命令。
  const [procQuery,setProcQuery]=useState<Record<string,string>>({});
  const {inspect,requestInspect,dialog: inspectDialog}=useServerInspect();
  // 长命令弹窗的当前命令；null 表示关闭。
  const [commandDialog,setCommandDialog]=useState<string|null>(null);
  // Stable SSR/hydration; after mount advance to the browser clock once a minute.
  const [now,setNow]=useState(()=>Date.parse(jumpserver.collectedAt));
  useEffect(()=>{
    if(!processRequest)return;
    const asset=(jumpserver.assets as Asset[]).find(item=>item.ip===processRequest.ip);
    setLogin(processRequest.exact ? asset?.inspection?.loginStatus || 'unchecked' : 'can_login');setQuery(processRequest.ip);setDuration('all');setEnv('all');setOwner('all');setPage(1);setSelected('');
    setExpanded(Object.fromEntries((jumpserver.assets as Asset[]).filter(asset=>asset.ip===processRequest.ip).map(asset=>[asset.id,{type:'全部进程',page:1}] )));
    setProcQuery({});
  },[processRequest]);
  useEffect(()=>{setNow(Date.now());const timer=setInterval(()=>setNow(Date.now()),60000);return ()=>clearInterval(timer);},[]);
  useEffect(()=>{if(selected)document.getElementById('selected-server-details')?.scrollIntoView({behavior:'smooth',block:'start'});},[selected]);
  const assets=jumpserver.assets as Asset[];
  // 资源归属筛选：本地机房四个网段为本地，其余一律阿里云 ECS。
  const ownedAssets=useMemo(
    () => owner==='all' ? assets : assets.filter(a=>owner==='local' ? isLocalDatacenterIp(a.ip) : !isLocalDatacenterIp(a.ip)),
    [assets,owner],
  );
  const focusedIp=processRequest?.exact && query===processRequest.ip ? processRequest.ip : '';
  const processAssets=useMemo(()=>focusedIp ? ownedAssets.filter(asset=>asset.ip===focusedIp) : ownedAssets,[ownedAssets,focusedIp]);
  const rows=useMemo(()=>processRows(processAssets,now),[processAssets,now]);
  const searched=useMemo(()=>{
    const filtered=filterProcesses(rows,query,duration).filter(row=>!focusedIp || row.asset.ip===focusedIp);
    if(env==='all')return filtered;
    return filtered.filter(r=>{
      const deployed=ipDeployEnvironments(r.asset.ip);
      return env==='unknown'?deployed.length===0:deployed.includes(env);
    });
  },[rows,query,duration,env,focusedIp]);
  // 筛选后的进程按服务器分组，每个 IP 一行；按当前排序字段排列。
  const ipGroups=useMemo(()=>{
    const byId=new Map<string,ProcessRow[]>();
    for(const r of searched){const list=byId.get(r.asset.id);if(list)list.push(r);else byId.set(r.asset.id,[r]);}
    const groups=[...byId.values()].map(list=>({asset:list[0].asset,rows:list}));
    const dir=sort.dir==='asc'?1:-1;
    return groups.sort((a,b)=>{
      if(sort.field==='ip')return a.asset.ip.localeCompare(b.asset.ip,undefined,{numeric:true})*dir;
      if(sort.field==='spec')return (specScore(a.asset.ip)-specScore(b.asset.ip))*dir;
      if(sort.field==='cpu')return ((a.asset.inspection!.serverUsage?.cpuPercent??-1)-(b.asset.inspection!.serverUsage?.cpuPercent??-1))*dir;
      return ((a.asset.inspection!.serverUsage?.memPercent??-1)-(b.asset.inspection!.serverUsage?.memPercent??-1))*dir;
    });
  },[searched,sort]);
  const ipPage=paginate(ipGroups,page,size);
  const loginCount=(status: string)=>ownedAssets.filter(a=>(a.inspection?.loginStatus||'unchecked')===status).length;
  const serverMatches=(a: Asset)=>matchesServerQuery(a,query);
  const serverRows=ownedAssets.filter(a=>(a.inspection?.loginStatus||'unchecked')===login&&(!focusedIp||a.ip===focusedIp)&&serverMatches(a));
  const serverPage=paginate(serverRows,page,size);
  const current=login==='can_login'?ipPage:serverPage;
  const selectedAsset=assets.find(a=>a.id===selected);
  function reset() {setPage(1);setSelected('');}
  function cycleSort(field: 'ip'|'spec'|'cpu'|'mem') {
    setSort(prev=>prev.field===field?{field,dir:prev.dir==='asc'?'desc':'asc'}:{field,dir:'desc'});
    setPage(1);
  }
  const sortArrow=(field: string)=>sort.field===field?(sort.dir==='asc'?'\u2191':'\u2193'):'';
  function cycleProcSort(id: string,field: 'cpu'|'mem') {
    setProcSort(prev=>{const cur=prev[id];return {...prev,[id]:cur&&cur.field===field?{field,dir:cur.dir==='asc'?'desc':'asc'}:{field,dir:'desc'}};});
    setAssetView(id,expanded[id]?.type||'全部进程',1);
  }
  function toggleAsset(id: string) {setExpanded(prev=>{const next={...prev};if(next[id])delete next[id];else next[id]={type:'全部进程',page:1};return next;});}
  function setAssetView(id: string,type: ProcessType,viewPage: number) {setExpanded(prev=>({...prev,[id]:{type,page:viewPage}}));}
  // 更新某台服务器详情的进程搜索词，并把分页回到第 1 页（保留当前类别）。
  function setProcSearch(id: string,value: string) {setProcQuery(prev=>({...prev,[id]:value}));setAssetView(id,expanded[id]?.type||'全部进程',1);}
  const tabClass=(active: boolean)=>`rounded-md px-4 py-2 text-sm border ${active?'bg-foreground text-background font-medium':'bg-background hover:bg-muted'}`;
  // 单条进程行（IP 详情框内复用原进程表的列，去掉 IP 列）。
  function processDetailRow(r: ProcessRow) {
    // 有监听端口的进程均可检测；保留原有 Java/中间件入口。
    const checkProcess = r.process;
    const jvm = r.workerCount ? {config:'',rssToXmxPercent:null} : jvmMemory(r.process);
    const rss = !r.workerCount && r.process.rssKB != null && Number.isFinite(r.process.rssKB) && r.process.rssKB >= 0
      ? `${(r.process.rssKB/1024).toFixed(1)} MiB` : '—';
    const isNginxMaster = r.type === 'Nginx' && /^nginx:\s+master process(?:\s|$)/i.test(checkProcess.command);
    const checkButton = !r.workerCount && (isNginxMaster || (r.type !== 'Nginx' && (checkProcess.ports?.length || ['Tomcat','Java Jar','其他 Java'].includes(r.type) || isMiddlewareProcess(checkProcess))))
      ? <ApplicationCheckLink asset={r.asset.id} pid={checkProcess.pid} disabled={inspect[r.asset.id]?.busy} /> : null;
    // 进程名增强：Tomcat 取 catalina 实例目录业务名（如
    // /opt/apache-tomcat_dolphin-webhook → dolphin-webhook），Java Jar 取 -jar 的
    // jar 文件名去 .jar/.war 后缀；能关联到在本机有部署记录的 DevOps 应用时，
    // 展示「业务名（应用ID）」并跳转应用列表；否则纯文本（无业务名回退原进程名）。
    const businessName=!r.docker&&!r.kubernetes&&!r.workerCount&&r.type==='Tomcat'?tomcatInstanceName(r.process.command)
      :!r.docker&&!r.kubernetes&&!r.workerCount&&r.type==='Java Jar'?jarBusinessName(r.process.command)
      :undefined;
    const linkedApp=businessName
      ?(r.type==='Tomcat'?tomcatProcessApp(r.asset.ip,r.process):jarProcessApp(r.asset.ip,r.process))
      :undefined;
    // 多环境主机：为每条进程标注其 DevOps 部署环境，避免同机测试/仿真进程混淆。
    // 仅 IP 存在多个部署环境时追加标签；关联到应用的取该应用在此 IP 的环境，
    // 关联不到（中间件/系统进程等）标「环境待识别」；Nginx worker 合并行不标注。
    let envLabel: string|undefined;
    if(!r.workerCount && ipDeployEnvironments(r.asset.ip).length>1) {
      const appEnvs=linkedApp?appDeployEnvironments(linkedApp,r.asset.ip):[];
      envLabel=appEnvs.length===1?labels[appEnvs[0]]:appEnvs.length>1?appEnvs.map(e=>labels[e]).join('、'):'环境待识别';
    }
    const namePart=linkedApp
      ? <a className="ip-app-link" href={`/applications?appId=${encodeURIComponent(linkedApp.id)}#app-${encodeURIComponent(linkedApp.id)}`} title="跳转到应用列表中该应用">{businessName}</a>
      : (r.docker?r.docker.container.name:(businessName||r.name));
    const processNameNode=envLabel
      ? <>{namePart}<span className="inline-block rounded bg-muted px-1 text-xs text-muted-foreground">{envLabel}</span></>
      : <>{namePart}</>;
    return <tr className="border-t align-top" key={r.asset.id+':'+(r.workerCount?'workers':r.process.pid)}><td className="p-3">{r.workerCount?<span title={`${r.workerCount} 个 Nginx worker 进程`}>×{r.workerCount}</span>:r.process.pid}</td><td className="p-3 break-all">{r.workerCount?<span>Nginx worker<small className="block text-muted-foreground">{r.type} · {r.process.user} · 共 {r.workerCount} 个进程</small></span>:<>{processNameNode}{linkedApp&&<small className="block text-muted-foreground" title="DevOps 应用ID">{linkedApp.id}</small>}<small className="block text-muted-foreground">{r.docker?.basis==='proxy'?'Docker 端口代理 · 容器 ':''}{r.type}{r.typeBasis&&<span title={r.typeBasis==='container-image'?'根据容器镜像推断，未确认进程角色':'根据容器启动命令推断，未确认进程角色'}>（容器推断）</span>}</small><small className="block text-muted-foreground">{r.process.user}</small>{r.docker&&<span className="inline-block rounded bg-muted px-1 text-xs text-muted-foreground" title={r.docker.container.image}>Docker</span>}{r.kubernetes&&<span className="block text-xs text-muted-foreground" title={`Pod UID: ${r.kubernetes.podUid} · 容器 ID: ${r.kubernetes.containerId||'未知'}`}>Kubernetes · {r.kubernetes.namespace||'命名空间未知'} / {r.kubernetes.podName||'Pod 名称未知'} / {r.kubernetes.containerName||'容器名称未知'}</span>}</>}</td><td className="p-3 whitespace-nowrap text-right" title={r.process.cpuPercent!=null?`CPU ${r.process.cpuPercent}%`:'旧快照无 CPU 数据'}>{r.process.cpuPercent!=null?<span className={r.process.cpuPercent>=80?'text-red-600 font-medium':r.process.cpuPercent>=50?'text-amber-600':''}>{r.process.cpuPercent}%</span>:'—'}</td><td className="p-3 whitespace-nowrap text-right" title={r.process.memPercent!=null?`内存 ${r.process.memPercent}%${r.process.rssKB!=null?` · RSS ${(r.process.rssKB/1024).toFixed(0)}M`:''}`:'旧快照无内存数据'}>{r.process.memPercent!=null?<span className={r.process.memPercent>=80?'text-red-600 font-medium':r.process.memPercent>=50?'text-amber-600':''}>{r.process.memPercent}%</span>:'—'}</td><td className="p-3">{jvm.config?jvm.config.split(/\s+/).map(part=><span key={part} className="block">{part}</span>):'—'}</td><td className="p-3 whitespace-nowrap text-right">{rss}</td><td className="p-3 whitespace-nowrap text-right" title="RSS 包含堆外内存，可能超过 Xmx">{jvm.rssToXmxPercent!==null?`${jvm.rssToXmxPercent.toFixed(1)}%`:'—'}</td><td className="p-3"><ProcessListeningPorts process={r.process}/>{r.kubernetes&&<div className="text-xs text-muted-foreground" title="此端口位于 Pod 网络空间，不代表宿主机监听或对外可达">Pod TCP：{r.kubernetes.listeners.length?r.kubernetes.listeners.map(p=>`${p.address}:${p.port}`).join(', '):r.kubernetes.listenerStatus==='observed'?'未观察到 PID 监听':'未能采集'}</div>}</td><td className="p-3 whitespace-nowrap">{r.workerCount?'—':startTimeCell(r.process.startedAt)}</td><td className="p-3 whitespace-nowrap" title={r.workerCount?'worker 进程启动时间各异，已合并展示':`采集时：${formatDuration(r.process.elapsedSeconds)}；采集时间：${date(r.asset.inspection!.checkedAt)}`}>{r.workerCount?'—':elapsedCell(r.seconds)}</td><td className="p-3 min-w-80 max-w-2xl">{r.workerCount?<pre className="text-xs whitespace-pre-wrap break-all font-mono">{`nginx: worker process（共 ${r.workerCount} 个）`}</pre>:<><ProcessCommand command={r.process.command} onExpand={setCommandDialog}/>{r.docker&&<div className="mt-2 text-xs"><span className="text-muted-foreground">容器启动命令：</span><ProcessCommand command={r.docker.container.command} onExpand={setCommandDialog}/></div>}</>}</td><td className="p-3">{r.type==='Nginx'&&!r.typeBasis&&<button className="border rounded p-2 whitespace-nowrap" title="查看该服务器的 Nginx 转发与原始配置" onClick={()=>setSelected(selected===r.asset.id?'':r.asset.id)}>Nginx</button>}{checkButton}{r.docker&&!r.workerCount&&<a className="inline-block border rounded p-2 whitespace-nowrap text-sm" href={`/jumpserver/container/${encodeURIComponent(r.asset.id)}/${r.process.pid}/${encodeURIComponent(r.docker.container.id)}`} target="_blank" rel="noopener noreferrer">容器信息</a>}</td></tr>;
  }
  return <section className="panel p-6 space-y-5">
    <h2 className="text-lg font-semibold">服务器与进程</h2>
    <div role="tablist" aria-label="服务器登录状态" className="flex flex-wrap gap-2">
      {[['can_login','可登录'],['cannot_login','不可登录'],...(loginCount('unchecked')?[['unchecked','未检查']]:[])].map(([key,label])=><button key={key} id={`login-tab-${key}`} role="tab" aria-selected={login===key} aria-controls="server-inventory-panel" className={tabClass(login===key)} onClick={()=>{setLogin(key);setQuery('');reset();}}>{label}（{loginCount(key)} 台）</button>)}
    </div>
    <div id="server-inventory-panel" role="tabpanel" aria-labelledby={`login-tab-${login}`} className="space-y-4">
      <Input className="max-w-2xl" type="search" aria-label={login==='can_login'?'搜索进程详细命令、IP、进程名或 PID':'搜索服务器 IP、主机名或失败原因'} placeholder={login==='can_login'?'搜索详细命令，例如 app-api.jar；也支持 IP、进程名、PID':'搜索 IP、主机名或失败原因'} value={query} onChange={e=>{setQuery(e.target.value);reset();}}/>
      <div className="flex flex-wrap items-center gap-3">
        <label htmlFor="process-owner">资源归属</label>
        <select id="process-owner" aria-label="按资源归属筛选" className="border rounded p-2" value={owner} onChange={e=>{setOwner(e.target.value as 'all'|'local'|'aliyun');reset();}}><option value="all">全部</option><option value="local">本地机房</option><option value="aliyun">阿里云</option></select>
      </div>
      {login==='can_login'?<>
        <div className="flex flex-wrap items-center gap-3">
          <label htmlFor="process-duration">运行时间</label><select id="process-duration" className="border rounded p-2" value={duration} onChange={e=>{setDuration(e.target.value as Duration);reset();}}>{durations.map(([key,label])=><option key={key} value={key}>{label}</option>)}</select>
          <label htmlFor="process-env">环境</label><select id="process-env" className="border rounded p-2" value={env} onChange={e=>{setEnv(e.target.value as Env|'all'|'unknown');reset();}}><option value="all">全部环境</option>{envs.map(e=><option key={e} value={e}>{shortLabels[e]}</option>)}<option value="unknown">待识别</option></select>
          <button className="border rounded p-2 text-sm" onClick={()=>{setQuery('');setDuration('all');setEnv('all');setOwner('all');reset();}}>清空筛选</button>
          <Button variant="default" size="sm" className="export-button" disabled={!ipGroups.length} onClick={()=>exportProcessWorkbook(ipGroups,assets,rows)} aria-label="导出筛选结果 Excel"><Download size={16}/>导出 Excel（{ipGroups.length} 台）</Button>
        </div>
        <div className="overflow-x-auto process-table-scroll">
          <table className="w-full text-left text-sm"><thead><tr>
            <th className="p-3 whitespace-nowrap"></th>
            <th className="p-3 whitespace-nowrap cursor-pointer hover:bg-muted/50" onClick={()=>cycleSort('ip')}>IP {sortArrow('ip')}</th>
            <th className="p-3 whitespace-nowrap cursor-pointer hover:bg-muted/50" onClick={()=>cycleSort('spec')}>规格 {sortArrow('spec')}</th>
            <th className="p-3 whitespace-nowrap cursor-pointer hover:bg-muted/50 text-right" onClick={()=>cycleSort('cpu')}>CPU% {sortArrow('cpu')}</th>
            <th className="p-3 whitespace-nowrap cursor-pointer hover:bg-muted/50 text-right" onClick={()=>cycleSort('mem')}>内存% {sortArrow('mem')}</th>
            <th className="p-3 whitespace-nowrap">监听端口数</th>
            <th className="p-3 whitespace-nowrap">进程分类</th>
            <th className="p-3 whitespace-nowrap">操作</th>
          </tr></thead><tbody>
          {ipPage.rows.map(group=>{
            const asset=group.asset;
            const open=!!expanded[asset.id];
            const requested=expanded[asset.id]||{type:'全部进程' as ProcessType,page:1};
            // 系统进程默认隐藏；当非系统进程 CPU 合计与整机 CPU 偏差 >5% 时展示系统进程。
            const allNonSystemRows=group.rows.filter(r=>r.type!=='系统进程');
            const nonSystemRows=allNonSystemRows.filter(r=>!hideOperationalProcess(r.process));
            const systemRows=group.rows.filter(r=>r.type==='系统进程'&&!hideOperationalProcess(r.process));
            const sumNonSystemCPU=allNonSystemRows.reduce((s,r)=>s+(r.process.cpuPercent??0),0);
            const serverCPU=asset.inspection!.serverUsage?.cpuPercent??0;
            const showSystem=systemRows.length>0&&serverCPU-sumNonSystemCPU>5;
            const categories=categoryCounts(nonSystemRows);
            const present=new Set(nonSystemRows.map(r=>r.type));
            const viewType: ProcessType = requested.type==='全部进程'||present.has(requested.type)||(showSystem&&requested.type==='系统进程') ? requested.type : '全部进程';
            const ps=procSort[asset.id]||{field:'mem' as const,dir:'desc' as const};
            const sortFn=(a:ProcessRow,b:ProcessRow)=>{
              const av=a.process[ps.field==='cpu'?'cpuPercent':'memPercent']??0;
              const bv=b.process[ps.field==='cpu'?'cpuPercent':'memPercent']??0;
              return ps.dir==='asc'?av-bv:bv-av;
            };
            const baseRows=viewType==='全部进程'?nonSystemRows:viewType==='系统进程'?systemRows:nonSystemRows.filter(r=>r.type===viewType);
            const search=procQuery[asset.id]||'';
            // 详情框内的搜索按 PID / 进程名 / 监听端口 / 详细命令过滤当前类别下的行。
            const viewRows=[...baseRows].filter(r=>matchesProcessQuery(r,search)).sort(sortFn);
            const detailPage=paginate(viewRows,requested.page,DETAIL_SIZE);
            const usage=asset.inspection!.serverUsage;
            const ports=listeningPorts(asset);
            return <Fragment key={asset.id}>
              <tr className={'border-t align-middle ip-summary-row'+(open?' open':'')} aria-expanded={open} title="点击展开/收起该服务器的进程列表" onClick={()=>toggleAsset(asset.id)}>
                <td className="p-3 w-8"><ChevronRight size={16} className="chevron"/></td>
                <td className="p-3"><IpMetaCell ip={asset.ip} hostName={asset.hostname} href={jumpserverLoginUrl(asset.id)} leadingChip={loginClass(asset)==='ordinary'?<img src="/permissions-icon.png" alt="仅普通权限" title="仅普通权限" className="h-5 w-5"/>:undefined}/></td>
                <td className="p-3 whitespace-nowrap">{ipSpecSummary(asset.ip)||'—'}</td>
                <td className="p-3 whitespace-nowrap text-right" title="采集时刻的整机 CPU 使用率">{usage?<span className={usage.cpuPercent>=80?'text-red-600 font-medium':usage.cpuPercent>=50?'text-amber-600':''}>{usage.cpuPercent}%</span>:'—'}</td>
                <td className="p-3 whitespace-nowrap text-right" title={usage?`整机内存 ${usage.memUsedMB>=1024?`${(usage.memUsedMB/1024).toFixed(1)}G`:`${usage.memUsedMB}M`} / ${usage.memTotalMB>=1024?`${(usage.memTotalMB/1024).toFixed(1)}G`:`${usage.memTotalMB}M`}`:'旧快照无整机用量数据'}>{usage?<span className={usage.memPercent>=80?'text-red-600 font-medium':usage.memPercent>=50?'text-amber-600':''}>{usage.memPercent}%</span>:'—'}</td>
                <td className="p-3 whitespace-nowrap">{ports?<span title={ports.join(', ')}>{ports.length}</span>:'—'}</td>
                <td className="p-3">{categories.map(([t,n])=><span key={t} className="proc-chip">{t} {n}</span>)}{showSystem&&<span className="proc-chip proc-chip-warn" title={`整机 CPU ${serverCPU}% - 非系统进程合计 ${sumNonSystemCPU.toFixed(1)}% > 5%，可能有系统进程占用 CPU`}>系统进程 {systemRows.length}</span>}</td>
                <td className="p-3 whitespace-nowrap" onClick={e=>e.stopPropagation()}>
                  <button className="border rounded p-2 text-sm" disabled={inspect[asset.id]?.busy} onClick={()=>requestInspect(asset)}>{inspect[asset.id]?.busy?'采集中…':'单独采集'}</button>
                  {inspect[asset.id]?.message&&<p role="status" className="text-xs text-green-700 mt-1">{inspect[asset.id].message}</p>}
                  {inspect[asset.id]?.error&&<p role="alert" className="text-xs text-red-700 mt-1">{inspect[asset.id].error}</p>}
                </td>
              </tr>
              {open&&<tr className="border-t"><td colSpan={8} className="p-0">
                <div className="ip-detail-box space-y-3">
                  <ListeningPortInventory inspection={asset.inspection!}/>
                  <div role="tablist" aria-label={`${asset.ip} 的进程类别`} className="flex flex-wrap gap-2">
                    <button role="tab" aria-selected={viewType==='全部进程'} className={tabClass(viewType==='全部进程')} onClick={()=>setAssetView(asset.id,'全部进程',1)}>全部进程（{nonSystemRows.length}）</button>
                    {categories.map(([t,n])=><button key={t} role="tab" aria-selected={viewType===t} className={tabClass(viewType===t)} onClick={()=>setAssetView(asset.id,t,1)}>{t==='Java Jar'?'普通 Java Jar':t}（{n}）</button>)}
                    {showSystem&&<button role="tab" aria-selected={viewType==='系统进程'} className={tabClass(viewType==='系统进程')} onClick={()=>setAssetView(asset.id,'系统进程',1)} title={`整机 CPU ${serverCPU}% - 非系统进程 ${sumNonSystemCPU.toFixed(1)}% > 5%`}>系统进程（{systemRows.length}）</button>}
                  </div>
                  <div className="flex flex-wrap items-center gap-3">
                    <Input className="max-w-sm" type="search" aria-label={`${asset.ip} 的进程搜索`} placeholder="搜索进程ID / 进程名 / 监听端口" value={search} onChange={e=>setProcSearch(asset.id,e.target.value)}/>
                    {search.trim()&&<span className="text-sm text-muted-foreground">匹配 {viewRows.length} 条进程</span>}
                    {search.trim()&&!viewRows.length&&<span className="text-sm text-muted-foreground">没有匹配“{search.trim()}”的进程，可清空搜索后重试。</span>}
                  </div>
                  <div className="overflow-x-auto process-detail-scroll"><table className="w-full text-left text-sm process-detail-table"><thead><tr>{(['进程ID','进程名','CPU%','内存%','JVM 配置','实际 RSS','RSS/XMX','监听端口','进程启动时间','运行时间','详细命令','服务器详情'] as const).map(h=>{
                    const sortable=h==='CPU%'||h==='内存%';
                    const sf=h==='CPU%'?'cpu':'mem';
                    return <th key={h} className={'p-3 whitespace-nowrap'+(sortable?' cursor-pointer hover:bg-muted/50':'')} onClick={sortable?()=>cycleProcSort(asset.id,sf as 'cpu'|'mem'):undefined}>{h}{sortable&&(ps.field===sf?(ps.dir==='asc'?'\u2191':'\u2193'):'')}</th>;
                  })}</tr></thead><tbody>
                    {detailPage.rows.map(processDetailRow)}
                  </tbody></table></div>
                  <div className="flex flex-wrap items-center justify-between gap-3 text-sm">
                    <span>共 {detailPage.total} 条进程</span>
                    <div className="flex items-center gap-3"><button className="border rounded px-3 py-2 disabled:opacity-40" disabled={detailPage.page===1} onClick={()=>setAssetView(asset.id,viewType,detailPage.page-1)}>上一页</button><span aria-live="polite">第 {detailPage.page} / {detailPage.pages} 页</span><button className="border rounded px-3 py-2 disabled:opacity-40" disabled={detailPage.page===detailPage.pages} onClick={()=>setAssetView(asset.id,viewType,detailPage.page+1)}>下一页</button></div>
                  </div>
                </div>
              </td></tr>}
            </Fragment>;
          })}
          </tbody></table>
          {!searched.length&&<p className="py-8 text-center text-muted-foreground">没有符合条件的进程。可清空筛选后重试。</p>}
        </div>
      </>:<div className="space-y-3">
        <div className="flex justify-end">
          <Button variant="default" size="sm" className="export-button" disabled={!serverRows.length} onClick={()=>exportServersCsv(serverRows,login)} aria-label="导出当前服务器列表 CSV（与展示列一致）">
            <Download size={16}/>导出 CSV（{serverRows.length} 台）
          </Button>
        </div>
        <div className="overflow-x-auto"><table className="w-full text-left text-sm"><thead><tr>{['IP','主机名','登录状态','原因','检查时间','账号尝试'].map(h=><th className="p-3" key={h}>{h}</th>)}</tr></thead><tbody>{serverPage.rows.map(a=><tr className="border-t align-top" key={a.id}><td className="p-3"><code>{a.ip}</code>{login==='cannot_login'&&<> <button type="button" className="text-primary underline text-xs ml-1 disabled:opacity-40" disabled={inspect[a.id]?.busy} onClick={()=>requestInspect(a)} aria-label={`重试采集 ${a.ip}`}>{inspect[a.id]?.busy?'采集中…':'重试'}</button>{inspect[a.id]?.message&&<output className="block text-xs text-green-700">{inspect[a.id].message}</output>}{inspect[a.id]?.error&&<p role="alert" className="text-xs text-red-700">{inspect[a.id].error}</p>}</>}</td><td className="p-3">{a.hostname}</td><td className="p-3">{login==='unchecked'?'未检查':'不可登录'}</td><td className="p-3">{a.inspection?.reason||'当前版本未采集'}</td><td className="p-3 whitespace-nowrap">{a.inspection?date(a.inspection.checkedAt):'—'}</td><td className="p-3">{a.inspection?.attempts?.map(t=>`${t.account}：${t.reason}`).join('；')||'—'}</td></tr>)}</tbody></table>{!serverPage.total&&<p className="py-8 text-center">没有符合条件的服务器。</p>}</div>
      </div>}
      <div className="flex flex-wrap items-center justify-between gap-3 text-sm">
        <label>每页 <select aria-label="每页台数" className="border rounded p-2" value={size} onChange={e=>{setSize(Number(e.target.value));setPage(1);}}>{[25,50,100].map(n=><option key={n} value={n}>{n}</option>)}</select> 台 · 共 {current.total} 台</label>
        <div className="flex items-center gap-3"><button className="border rounded px-3 py-2 disabled:opacity-40" disabled={current.page===1} onClick={()=>setPage(current.page-1)}>上一页</button><span aria-live="polite">第 {current.page} / {current.pages} 页</span><button className="border rounded px-3 py-2 disabled:opacity-40" disabled={current.page===current.pages} onClick={()=>setPage(current.page+1)}>下一页</button></div>
      </div>
      {login==='can_login'&&selectedAsset?.inspection&&<div id="selected-server-details" className="space-y-3 scroll-mt-6"><button className="text-sm underline" onClick={()=>setSelected('')}>收起服务器详情</button><ServerDetails key={selectedAsset.id} asset={selectedAsset} inspectState={inspect[selectedAsset.id]} onInspect={requestInspect}/></div>}
      {inspectDialog}
      {commandDialog!==null&&<CommandDialog command={commandDialog} onClose={()=>setCommandDialog(null)}/>}
      {!assets.some(a=>a.inspection)&&<p>当前历史版本没有服务器采集结果，请在设置中同步 JumpServer。</p>}
    </div>
  </section>;
}
