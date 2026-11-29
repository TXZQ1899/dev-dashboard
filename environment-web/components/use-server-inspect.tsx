'use client';
import { useState } from 'react';
import { Input } from '@/components/ui/input';
import type { Asset } from '@/lib/server-processes';

type ElevationChoice = {method:'su'; password:string} | {method:'sudo-su'};

// 提权失败服务器的单独采集弹窗：可选择填写新的 root 密码（su -l 提权，更新密码映射表中这一台服务器的记录），
// 或选择 sudo su 提权（自动使用已保存的 folidev 密码，无需 root 密码）；也可以不更新映射、按原有流程直接采集。
function RootPasswordDialog({asset, busy, error, onConfirm, onDirect, onClose}: {asset: Asset; busy: boolean; error: string; onConfirm: (choice: ElevationChoice)=>void; onDirect: ()=>void; onClose: ()=>void}) {
  const [method,setMethod]=useState<'su'|'sudo-su'>('su');
  const [password,setPassword]=useState('');
  return <div className="fixed inset-0 z-50 flex items-center justify-center bg-black/50 p-4" role="dialog" aria-modal="true" aria-labelledby="root-password-dialog-title">
    <div className="w-full max-w-md space-y-4 rounded-lg border bg-background p-6 shadow-lg">
      <h3 id="root-password-dialog-title" className="font-semibold">{asset.ip} · {asset.hostname}</h3>
      <p className="text-sm text-muted-foreground">该服务器提权失败，仅使用普通用户采集，进程采集不完整。可选择提权方式后重新采集；也可以不更新密码，按原有流程直接采集（不提权，仅采集当前账号可见进程）。</p>
      <div className="space-y-2 text-sm">
        <label className="flex items-start gap-2">
          <input type="radio" name="elevation-method" aria-label="使用新的 root 密码" checked={method==='su'} onChange={()=>setMethod('su')} disabled={busy} className="mt-1"/>
          <span>使用新的 root 密码（su -l）</span>
        </label>
        <label className="flex items-start gap-2">
          <input type="radio" name="elevation-method" aria-label="使用 sudo su" checked={method==='sudo-su'} onChange={()=>setMethod('sudo-su')} disabled={busy} className="mt-1"/>
          <span>使用 sudo su（自动使用已保存的 folidev 密码，无需 root 密码）</span>
        </label>
      </div>
      {method==='su'
        ? <Input type="password" aria-label="新的 root 密码" placeholder="新的 root 密码" value={password} onChange={e=>setPassword(e.target.value)}/>
        : <p className="text-sm text-muted-foreground">确认后更新密码映射表中这台服务器的提权方式为 sudo su 并重新采集。</p>}
      {error&&<p role="alert" className="text-sm text-red-700">{error}</p>}
      <div className="flex flex-wrap justify-end gap-2">
        <button className="border rounded p-2 text-sm" disabled={busy} onClick={onClose}>取消</button>
        <button className="border rounded p-2 text-sm" disabled={busy} onClick={onDirect}>直接采集</button>
        <button className="rounded bg-foreground p-2 text-sm font-medium text-background disabled:opacity-40" disabled={busy||(method==='su'&&!password.trim())} onClick={()=>onConfirm(method==='su'?{method,password}:{method})}>确认并采集</button>
      </div>
    </div>
  </div>;
}

export function useServerInspect() {
  // 摘要行单机采集按钮状态（按 asset.id 隔离）。
  const [inspect,setInspect]=useState<Record<string,{busy:boolean;message:string;error:string}>>({});
  // 提权失败弹窗：目标资产、提交忙态与错误消息。
  const [pwTarget,setPwTarget]=useState<Asset|null>(null);
  const [pwBusy,setPwBusy]=useState(false);
  const [pwError,setPwError]=useState('');
  // 单独采集入口：提权失败的服务器先弹出提权方式选择框，其余走原有流程。
  function requestInspect(asset: Asset) {
    if (asset.inspection?.sudoStatus==='password_error') {setPwError('');setPwTarget(asset);return;}
    void startInspect(asset);
  }
  // choice 存在时，后端先更新密码映射表中这台服务器的提权方式再开始采集；否则按原有流程采集。
  async function startInspect(asset: Asset, choice?: ElevationChoice) {
    setPwBusy(true);setPwError('');
    setInspect(prev=>({...prev,[asset.id]:{busy:true,message:'',error:''}}));
    try {
      const body = choice?.method==='su' ? {asset:asset.id,rootPassword:choice.password}
        : choice?.method==='sudo-su' ? {asset:asset.id,method:'sudo-su'}
        : {asset:asset.id};
      const response=await fetch('/api/settings/jumpserver-inspect',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify(body)});
      const result=await response.json() as {error?:string};
      if(!response.ok)throw new Error(result.error||'操作失败');
      const message = choice?.method==='su' ? '已更新这台服务器的 root 密码，采集任务已启动，完成后刷新页面查看最新结果'
        : choice?.method==='sudo-su' ? '已更新这台服务器的提权方式为 sudo su，采集任务已启动，完成后刷新页面查看最新结果'
        : '采集任务已启动，完成后刷新页面查看最新结果';
      setInspect(prev=>({...prev,[asset.id]:{busy:false,message,error:''}}));
      setPwTarget(null);
    } catch(e) {
      const errorMessage=e instanceof Error?e.message:'操作失败';
      setInspect(prev=>({...prev,[asset.id]:{busy:false,message:'',error:errorMessage}}));
      if(choice===undefined) setPwTarget(null); else setPwError(errorMessage);
    } finally {setPwBusy(false);}
  }
  const dialog = pwTarget && <RootPasswordDialog asset={pwTarget} busy={pwBusy} error={pwError} onConfirm={choice=>startInspect(pwTarget,choice)} onDirect={()=>startInspect(pwTarget)} onClose={()=>setPwTarget(null)}/>;
  return { inspect, requestInspect, dialog };
}
