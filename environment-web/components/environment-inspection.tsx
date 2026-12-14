'use client';
import { useEffect, useRef, useState } from 'react';
import { Button } from '@/components/ui/button';
import { formatBeijingTime } from '@/lib/datetime';

type Item = {name: string; status: string; reason?: string; details?: string[][]};
type Node = {instanceId: string; ip: string | null; pid: number | null; status: string; reason?: string};
type Job = {id: string; unitName?: string; environment: string; sourceVersion: string; tcpDuration?: number; apiTrafficDays?: number; status: string; currentIndex?: number | null; items: Item[]; nodes: Node[]; events: {at: string; item: number; message: string}[]; error?: string};
type State = {job: Job; reportReady?: boolean};
type HistoryJob = {id: string; startedAt?: string; finishedAt?: string; status: string; sourceVersion?: string; selectedItems?: string[]; reportReady: boolean};
type History = {jobs: HistoryJob[]; nextCursor: string | null};
const items = ['Nginx', '配置引用', 'Kong网关', 'API 流量', 'DNS', '进程与 JVM', '日志采集与分析', '应用配置与关联组件', 'Dubbo', 'XXL-Job 任务定义', 'TCP 检查'];
const defaultItems = ['Nginx', '配置引用', 'Kong网关', 'DNS', 'Dubbo'];
const status: Record<string, string> = {skipped:'未选择', pending:'待巡检', running:'巡检中', complete:'已完成', partial:'部分完成', failed:'失败', unresolved:'待确认', unknown:'未确认', cancelled:'已取消'};
const envLabels: Record<string, string> = {PRODUCT:'生产环境', TEST:'测试环境', SIMULATION:'仿真环境'};

export function EnvironmentInspection({ unitId, environment }: {unitId: string; environment: string}) {
  const started = useRef(false);
  const [state, setState] = useState<State | null>(null);
  const [history, setHistory] = useState<History | null>(null);
  const [historyError, setHistoryError] = useState('');
  const [historyLoading, setHistoryLoading] = useState(false);
  const [activeId, setActiveId] = useState<string | null>(null);
  const [preview, setPreview] = useState<{unitName?: string; nodes: Node[]} | null>(null);
  const [selected, setSelected] = useState<string[]>(defaultItems);
  const [nodeIds, setNodeIds] = useState<string[]>([]);
  const [duration, setDuration] = useState(300);
  const [apiTrafficDays, setApiTrafficDays] = useState(1);
  const [starting, setStarting] = useState(false);
  const [error, setError] = useState('');
  const [followLog, setFollowLog] = useState(true);
  const logRef = useRef<HTMLDivElement>(null);
  const key = `environment-check:${unitId}:${environment}`;
  const tcpSelected = selected.includes('TCP 检查');
  async function loadHistory(before?: string) {
    setHistoryLoading(true); setHistoryError('');
    try {
      const query = new URLSearchParams({history:'1', unitId, environment});
      if (before) query.set('before', before);
      const response = await fetch(`/api/catalog/environment-check?${query}`, {cache:'no-store', signal:AbortSignal.timeout(30000)});
      const body = await response.json() as History & {error?: string};
      if (!response.ok) throw new Error(body.error || '无法读取历史巡检');
      setHistory(previous => before && previous ? {jobs:[...previous.jobs, ...body.jobs], nextCursor:body.nextCursor} : body);
    } catch (e) { setHistoryError(e instanceof Error ? e.message : '无法读取历史巡检'); }
    finally { setHistoryLoading(false); }
  }
  async function openJob(id: string) {
    setError('');
    try {
      const response = await fetch(`/api/catalog/environment-check?id=${encodeURIComponent(id)}`, {cache:'no-store', signal:AbortSignal.timeout(30000)});
      const body = await response.json() as State & {error?: string};
      if (!response.ok) throw new Error(body.error || '无法读取巡检结果');
      setState(body);
      if (id === activeId && body.job.status !== 'running') { setActiveId(null); void loadHistory(); }
    } catch (e) { setError(e instanceof Error ? e.message : '无法读取巡检结果'); }
  }
  async function newInspection() {
    setError('');
    try {
      const response = await fetch(`/api/catalog/environment-check?preview=1&unitId=${encodeURIComponent(unitId)}&environment=${encodeURIComponent(environment)}`, {cache:'no-store', signal:AbortSignal.timeout(30000)});
      const body = await response.json() as {unitName?: string; nodes: Node[]; error?: string};
      if (!response.ok) throw new Error(body.error || '无法读取巡检项目');
      setPreview(body); setSelected(defaultItems); setNodeIds(body.nodes.map(node => node.instanceId)); setState(null);
    } catch (e) { setError(e instanceof Error ? e.message : '无法读取巡检项目'); }
  }
  useEffect(() => {
    if (started.current) return;
    started.current = true;
    void loadHistory();
    async function open() {
      try {
        const activeResponse = await fetch(`/api/catalog/environment-check?unitId=${encodeURIComponent(unitId)}&environment=${encodeURIComponent(environment)}`, {cache:'no-store', signal:AbortSignal.timeout(30000)});
        const active = await activeResponse.json() as {job: Job | null; reportReady?: boolean; error?: string};
        if (!activeResponse.ok) throw new Error(active.error || '无法读取巡检状态');
        if (active.job) {
          sessionStorage.setItem(key, active.job.id);
          setActiveId(active.job.id);
          setState({job:active.job, reportReady:active.reportReady});
          return;
        }
        const response = await fetch(`/api/catalog/environment-check?preview=1&unitId=${encodeURIComponent(unitId)}&environment=${encodeURIComponent(environment)}`, {cache:'no-store', signal:AbortSignal.timeout(30000)});
        const body = await response.json() as {unitName?: string; nodes: Node[]; error?: string};
        if (!response.ok) throw new Error(body.error || '无法读取巡检项目');
        setPreview(body);
        setNodeIds(body.nodes.map((node: Node) => node.instanceId));
      } catch (e) { setError(e instanceof Error && e.name !== 'TimeoutError' ? e.message : '读取巡检配置超时，请稍后重试'); }
    }
    void open();
  }, [unitId, environment, key]);
  async function start() {
    setStarting(true); setError('');
    try {
      const response = await fetch('/api/catalog/environment-check', {method:'POST', headers:{'Content-Type':'application/json'}, body:JSON.stringify({unitId, environment, items:selected, tcpDuration:duration, tcpNodeIds:tcpSelected ? nodeIds : [], apiTrafficDays}), signal:AbortSignal.timeout(30000)});
      const body = await response.json() as State & {error?: string};
      if (!response.ok) throw new Error(body.error || '无法启动巡检');
      sessionStorage.setItem(key, body.job.id); setActiveId(body.job.status === 'running' ? body.job.id : null); setState(body); void loadHistory();
    } catch (e) { setError(e instanceof Error ? e.message : '启动巡检失败'); }
    finally { setStarting(false); }
  }
  const jobId = state?.job.id;
  const jobStatus = state?.job.status;
  useEffect(() => {
    if (!jobId || jobStatus !== 'running') return;
    let live = true;
    let timer: number;
    const id = jobId;
    async function poll() {
      try {
        const response = await fetch(`/api/catalog/environment-check?id=${encodeURIComponent(id)}`, {cache:'no-store', signal:AbortSignal.timeout(30000)});
        const body = await response.json() as State & {error?: string};
        if (!response.ok) throw new Error(body.error || '读取进度失败');
        if (live) {setState(body); setError(''); if (body.job.status !== 'running') {setActiveId(null); void loadHistory();}}
      } catch (e) {
        if (live) setError(e instanceof Error && e.name !== 'TimeoutError' ? e.message : '读取巡检进度超时，正在重试');
      } finally {
        if (live) timer = window.setTimeout(poll, 2000);
      }
    }
    timer = window.setTimeout(poll, 2000);
    return () => {live = false; clearTimeout(timer);};
  }, [jobId, jobStatus]);
  const job = state?.job;
  const jobHasTcp = job?.items.some(item => item.name === 'TCP 检查' && item.status !== 'skipped');
  const logs = job?.events || [];
  useEffect(() => {
    if (followLog && logRef.current) logRef.current.scrollTop = logRef.current.scrollHeight;
  }, [logs, followLog]);
  return <section className="application-check-panel" aria-label="环境巡检">
    <div className="check-heading"><div><h2>环境巡检{(job?.unitName || preview?.unitName) ? ` · ${job?.unitName || preview?.unitName}` : ''}</h2><p>{envLabels[environment] || environment} · 选择巡检项目后开始执行</p></div>
      {state?.reportReady && <a className="catalog-config-button" href={`/api/catalog/environment-check/download?id=${encodeURIComponent(job!.id)}`}>下载 Excel 巡检报告</a>}</div>
    {error && <p role="alert" className="check-error">{error}</p>}
    {!job ? preview ? <>
      <p>请选择需要执行的巡检项目：</p>
      {items.map(item => <p key={item}><label><input type="checkbox" checked={selected.includes(item)} onChange={event => setSelected(event.target.checked ? [...selected, item] : selected.filter(value => value !== item))} /> {item}</label></p>)}
      {selected.includes('API 流量') && <fieldset><legend>API 流量分析范围</legend>
        <label>分析最近 <select value={apiTrafficDays} onChange={event => setApiTrafficDays(Number(event.target.value))}>{[[1,'1 天'],[2,'2 天'],[3,'3 天'],[7,'1 星期'],[14,'2 星期'],[21,'3 星期'],[30,'1 个月（30 天）']].map(([value,label]) => <option key={value} value={value}>{label}</option>)}</select></label>
        <p className="check-note">按北京时间自然日统计，包含今天；未完成分片的归档不会纳入。</p>
      </fieldset>}
      {tcpSelected && <fieldset><legend>TCP 巡检设置</legend>
        <label>巡检时长 <select value={duration} onChange={event => setDuration(Number(event.target.value))}>{[30,60,120,300].map(value => <option key={value} value={value}>{value} 秒</option>)}</select></label>
        <p>选择巡检节点：</p>{preview.nodes.map(node => <p key={node.instanceId}><label><input type="checkbox" checked={nodeIds.includes(node.instanceId)} onChange={event => setNodeIds(event.target.checked ? [...nodeIds, node.instanceId] : nodeIds.filter(id => id !== node.instanceId))} /> {node.ip || '未提供 IP'} · PID {node.pid ?? '待确认'}{node.reason ? ` · ${node.reason}` : ''}</label></p>)}
      </fieldset>}
      <p className="check-note">API 流量需要查询 Kong；Dubbo 需要分析应用配置；XXL-Job 任务定义基于应用配置中的绑定声明，不查询调度台。无法确认进程的节点会保留为待确认。</p>
      <Button type="button" disabled={starting || !!activeId || !selected.length || (tcpSelected && !nodeIds.length)} onClick={start}>{starting ? '正在启动…' : '开始巡检'}</Button>{activeId && <p className="check-note">当前环境已有巡检运行中，请等待结束。</p>}
    </> : !error && <p>正在读取巡检项目…</p> : <>
      <p className="check-note">状态：{status[job.status] || job.status} · 来源版本：{job.sourceVersion}{jobHasTcp && job.tcpDuration ? ` · TCP 每节点 ${job.tcpDuration} 秒` : ''}{job.apiTrafficDays && job.items.some(item => item.name === 'API 流量' && item.status !== 'skipped') ? ` · API 流量近 ${job.apiTrafficDays} 天` : ''}{jobHasTcp && '。无法确认进程的实例保留为待确认。'}</p>
      <div className="overflow-auto"><table className="w-full text-sm text-left"><thead><tr><th>巡检内容</th><th>状态</th><th>说明</th></tr></thead><tbody>
        {job.items.map(item => <tr key={item.name} className="border-t"><td>{item.name}</td><td>{status[item.status] || item.status}</td><td>{item.reason || (item.name === 'TCP 检查' && item.status === 'pending' && job.status === 'running' ? '等待前面的巡检项目完成，尚未开始采样' : '') || item.details?.map(row => ['Nginx', 'Kong网关', 'Dubbo'].includes(item.name) && row[0] === item.name ? (row[2] || row[1]) : `${row[0]}：${row[2] || row[1]}`).join('；') || '—'}</td></tr>)}
      </tbody></table></div>
      {jobHasTcp && <details open><summary>本环境实例（{job.nodes.length}）</summary>{job.nodes.map(node => <p key={node.instanceId}>{node.ip || '未提供 IP'} · PID {node.pid ?? '待确认'} · {node.status === 'skipped' ? '未选择 TCP 巡检' : node.status === 'pending' && job.status === 'running' ? '等待 TCP 检查' : status[node.status] || node.status}{node.status !== 'skipped' && node.reason ? ` · ${node.reason}` : ''}</p>)}</details>}
      {job.status !== 'running' && !activeId && <Button type="button" onClick={() => void newInspection()}>开始新的巡检</Button>}
      {activeId && activeId !== job.id && <button type="button" onClick={() => void openJob(activeId)}>查看正在进行的巡检</button>}
      <h3>巡检日志</h3>
      <p className="check-note">{job.status === 'running' ? '自动更新 · ' : ''}最近事件：{logs.length ? formatBeijingTime(logs[logs.length - 1].at, '—') : '暂无'} · 显示最近 {logs.length} 条</p>
      {!followLog && <button type="button" onClick={() => setFollowLog(true)}>查看最新日志</button>}
      <div ref={logRef} className="catalog-message" role="log" aria-live="polite" onScroll={event => {
        const box = event.currentTarget;
        setFollowLog(box.scrollHeight - box.scrollTop - box.clientHeight < 24);
      }} style={{display:'block', maxHeight:300, overflowY:'auto'}}>
        {logs.length ? logs.map((event, index) => <div key={index}>{formatBeijingTime(event.at, '—')} {event.message}</div>) : <p>{job.status === 'running' ? '等待巡检开始…' : '巡检已结束。'}</p>}
      </div>
      {job.error && <p role="alert" className="check-error">{job.error}</p>}
    </>}
    <section className="environment-check-history" aria-label="历史巡检记录">
      <div className="environment-check-history-heading"><h3>历史巡检记录</h3><button type="button" onClick={() => void loadHistory()} disabled={historyLoading}>刷新记录</button></div>
      {historyError && <p role="alert" className="check-error">{historyError}</p>}
      {!history ? !historyError && <p>正在读取历史记录…</p> : history.jobs.length ? <>
        <div className="overflow-auto"><table className="w-full text-sm text-left"><thead><tr><th>开始时间</th><th>状态</th><th>来源版本</th><th>巡检项目</th><th>操作</th></tr></thead><tbody>
          {history.jobs.map(entry => <tr key={entry.id} className="border-t"><td>{formatBeijingTime(entry.startedAt, '—')}</td><td>{status[entry.status] || entry.status}</td><td>{entry.sourceVersion || '—'}</td><td>{entry.selectedItems?.join('、') || '—'}</td><td><button type="button" onClick={() => void openJob(entry.id)}>查看结果</button>{entry.reportReady && <> · <a href={`/api/catalog/environment-check/download?id=${encodeURIComponent(entry.id)}`}>下载报告</a></>}</td></tr>)}
        </tbody></table></div>
        {history.nextCursor && <button type="button" disabled={historyLoading} onClick={() => void loadHistory(history.nextCursor || undefined)}>{historyLoading ? '读取中…' : '查看更多'}</button>}
      </> : <p>暂无历史巡检记录。</p>}
    </section>
  </section>;
}
