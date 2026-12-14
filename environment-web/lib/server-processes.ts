export type InferredPort = { port: number; address: string; protocol: 'tcp'; confidence: 'INFERRED'; basis: string };
export type DockerProcessListeners = { containerId: string; networkNamespace: string; startTicks: string; listenerStatus: 'observed'; listeners: {address: string; port: number; protocol: 'tcp'; confidence: 'EXACT'}[]; publishedPorts: {containerPort: number; hostIp: string; hostPort: number}[] };
export type Process = { pid: number; ppid: number; user: string; name: string; kind: string; startedAt: string; elapsedSeconds: number; command: string; cpuPercent?: number; memPercent?: number; rssKB?: number; vszKB?: number; ports?: number[]; dockerListeners?: DockerProcessListeners; inferredPorts?: InferredPort[]; system?: boolean };
export type Route = { domains: string[]; listen: string[]; uri: string; directive: string; target: string; upstream: string; context?: string; file?: string; instance?: string; backends: {host: string; port: string | null; resolution: string}[] };
export type AppPort = { app: string; kind: string; port: number; addresses: string[]; pids: number[]; candidatePids?: number[]; ownershipConfidence?: 'INFERRED' | 'AMBIGUOUS' | 'UNKNOWN'; basis?: string };
export type Webapp = { name: string; mtime: string | null };
export type Webapps = { status: string; apps: Webapp[] };
export type ServerUsage = { cpuPercent: number; memPercent: number; memTotalMB: number; memUsedMB: number };
export type DockerInventory = { status: 'complete' | 'partial' | 'failed' | 'not_available'; containers: {id: string; name: string; image: string; initPid: number; command: string; ports: {containerPort: string; hostIp: string; hostPort: string}[]}[] };
export type KubernetesProcess = {pid: number; startTicks: string; podUid: string; containerId: string | null; networkNamespace: string; confidence: 'EXACT'; basis: string; podName?: string; namespace?: string; containerName?: string; image?: string; listeners: {address: string; port: number; protocol: 'tcp'; confidence: 'EXACT'}[]; listenerStatus: 'observed' | 'unknown' | 'not_collected'};
export type KubernetesInventory = {status: 'complete' | 'partial' | 'failed' | 'not_collected'; processes: KubernetesProcess[]; warnings: string[]};
export type Inspection = { sudoStatus?: string; configurationCount?: number; configurationVersion?: string; checkedAt: string; loginStatus: string; reason: string; account?: string; processStatus: string; processes: Process[]; appPorts?: AppPort[]; portStatus?: 'complete' | 'failed' | 'not_collected'; dockerProcessListeners?: {status: 'complete' | 'partial' | 'failed' | 'not_collected'; checked: number; observed: number; truncated?: boolean}; docker?: DockerInventory; kubernetes?: KubernetesInventory; webapps?: Webapps; nginxStatus: string; nginxRoutes: Route[]; warnings: string[]; serverUsage?: ServerUsage; attempts?: {account: string; reason: string}[] };
export type Asset = { id: string; ip: string; hostname: string; inspection?: Inspection };
// 把 location 修饰符翻译成给非 Nginx 读者看的匹配说明；无法识别时返回空串。
export function locationHint(uri: string): string {
  if(uri==='(TCP/UDP)')return '四层 stream 转发，按监听端口匹配';
  if(uri==='/')return '匹配所有请求（默认入口）';
  const parts=uri.split(' ');
  if(parts.length>1){
    const path=parts.slice(1).join(' ');
    if(parts[0]==='=')return `仅精确匹配 ${path}`;
    if(parts[0]==='^~')return `匹配所有以 ${path} 开头的请求`;
    if(parts[0]==='~')return `正则匹配（区分大小写）：${path}`;
    if(parts[0]==='~*')return `正则匹配（不区分大小写）：${path}`;
  }
  if(uri.startsWith('@'))return '命名 location，仅供内部跳转（如 try_files、error_page）';
  if(uri.startsWith('/'))return `匹配所有以 ${uri} 开头的请求`;
  return '';
}
// 在原始配置文本中定位 uri 对应的 location 块，返回 [起始行, 结束行]（0 起、含端点）；无法定位时返回 null。
// uri 为采集器归一化后的 location 参数（如 /fotour、^~ /api、= /login、~ .php$），这里按任意空白还原成原文匹配。
export function findLocationBlock(content: string, uri: string): {start: number; end: number} | null {
  const tokens=uri.trim().split(/\s+/).filter(Boolean);
  if(!tokens.length)return null;
  const escaped=tokens.map(t=>t.replace(/[.*+?^${}()|[\]\\]/g,'\\$&'));
  // location 与参数、参数之间允许任意空白；参数后必须是块起始 {、注释或行尾，避免匹配到更长路径。
  const directive=new RegExp('^[ \\t]*location[ \\t]+'+escaped.join('[ \\t]+')+'(?:[ \\t]*\\{|[ \\t]*#|[ \\t]*$)');
  const lines=content.split(/\r?\n/);
  for(let i=0;i<lines.length;i++){
    if(!directive.test(lines[i]))continue;
    // 从该行起统计花括号，第一次回到 0 即为 location 块结束；块未闭合则放弃定位，避免误高亮。
    let depth=0,opened=false;
    for(let j=i;j<lines.length;j++){
      for(const ch of lines[j]){if(ch==='{'){depth++;opened=true;}else if(ch==='}')depth--;}
      if(opened&&depth<=0)return {start:i,end:j};
    }
    return null;
  }
  return null;
}
export const processTypes = ['全部进程','Tomcat','Java Jar','其他 Java','Nginx','Kong','Elasticsearch','Kibana','ZooKeeper','神策数据','Nacos','Canal','Kafka','RabbitMQ','RocketMQ','ActiveMQ','MongoDB','Redis','MySQL','PostgreSQL','Node','Python','其他进程','系统进程'] as const;
export type ProcessType = typeof processTypes[number];
export const durations = [
  ['all','全部运行时间'],['week','未超过1星期（≤7天）'],['fortnight','未超过2星期（≤14天）'],
  ['month','未超过1个月（≤30天）'],['two_months','未超过2个月（≤60天）'],
  ['half_year','2个月到半年（>60且≤180天）'],['year','半年到一年（>180且≤365天）'],['over_year','超过一年（>365天）'],
] as const;
export type Duration = typeof durations[number][0];
function args(command: string) { return command.match(/"(?:\\.|[^"\\])*"|'[^']*'|[^\s]+/g)?.map(s=>s.replace(/^(['"])(.*)\1$/,'$2')) || []; }
// Extract only JVM launch options, never application arguments after the entry point.
export function jvmMemory(process: Process): {config: string; rssToXmxPercent: number | null} {
  const tokens=args(process.command);
  const executable=(tokens[0]||'').split('/').pop()||'';
  if(!/^(?:java|jsvc)$/i.test(executable))return {config:'',rssToXmxPercent:null};
  const options: string[]=[];
  let xmxBytes: number | null=null;
  const optionsWithValue=new Set(['-cp','-classpath','--class-path','-p','--module-path','--upgrade-module-path','--add-modules','--limit-modules','--add-exports','--add-opens','--add-reads','--patch-module']);
  for(let i=1;i<tokens.length;i++) {
    const token=tokens[i];
    if(token==='-jar'||token==='-m'||token==='--module'||token==='--'||!token.startsWith('-'))break;
    if(optionsWithValue.has(token)){i++;continue;}
    const match=token.match(/^-Xm([sx])(\d+)([kKmMgG]?)$/);
    if(!match)continue;
    options.push(token);
    if(match[1]==='x') {
      const multiplier: Record<string,number>={'':1,k:1024,m:1024**2,g:1024**3};
      const bytes=Number(match[2])*multiplier[match[3].toLowerCase()];
      xmxBytes=Number.isFinite(bytes)&&bytes>0?bytes:null;
    }
  }
  const rss=process.rssKB;
  const percent=xmxBytes!==null&&rss!=null&&Number.isFinite(rss)&&rss>=0?rss*1024/xmxBytes*100:null;
  return {config:options.join(' '),rssToXmxPercent:percent!==null&&Number.isFinite(percent)?percent:null};
}
// Extract -Xmx/-Xms/-Xmn/-Xss flags directly from a raw process command string.
// Returns empty string for non-Java or non-matching commands.
export function extractJvmFlags(command: string): string {
  if(!command) return '';
  const tokens=args(command);
  const executable=(tokens[0]||'').split('/').pop()||'';
  if(!/^(?:java|jsvc)$/i.test(executable)) return '';
  const options: string[]=[];
  const optionsWithValue=new Set(['-cp','-classpath','--class-path','-p','--module-path','--upgrade-module-path','--add-modules','--limit-modules','--add-exports','--add-opens','--add-reads','--patch-module']);
  for(let i=1;i<tokens.length;i++) {
    const token=tokens[i];
    if(token==='-jar'||token==='-m'||token==='--module'||token==='--'||!token.startsWith('-'))break;
    if(optionsWithValue.has(token)){i++;continue;}
    if(/^-Xm[sxn]\d+[kKmMgG]?$/.test(token)) options.push(token);
  }
  return options.join(' ');
}
// Display-only exclusions. Use executable identity, not arbitrary arguments or
// substring matches, so similarly named business processes remain visible.
export function hideOperationalProcess(process: Process): boolean {
  const tokens=args(process.command);
  const executable=tokens[0]||'';
  const base=executable.split('/').pop()||'';
  const named=new Set(['salt-minion','AliYunDunMonitor','systemd-journald',
    'lvmetad','haveged','snmpd','qmgr','pickup','process-exporter','node_exporter']);
  if(named.has(base))return true;
  if(executable==='/usr/local/cloudmonitor/jre/bin/java'&&tokens.includes('com.aliyun.tianji.cloudmonitor.Application'))return true;
  if(executable==='/usr/local/aegis/aegis_update/AliYunDunUpdate'||/^\/usr\/local\/aegis\/aegis_client\/aegis_[^/]+\/AliYunDun$/.test(executable))return true;
  if(executable==='/usr/sbin/tuned'||(/^(?:platform-)?python(?:\d+(?:\.\d+)*)?$/.test(base)&&tokens.slice(1).find(token=>!token.startsWith('-'))==='/usr/sbin/tuned'))return true;
  if(/^python(?:\d+(?:\.\d+)*)?$/.test(base)&&tokens[1]?.split('/').pop()==='salt-minion')return true;
  if(executable==='/usr/sbin/aliyun-service'||executable==='/usr/local/share/aliyun-assist/aliyun-service.symlink')return true;
  if(/^\/usr\/local\/cloudmonitor\/wrapper\//.test(executable)&&base==='wrapper')return true;
  if(base==='rsync'&&tokens.slice(1).includes('--daemon'))return true;
  if(base==='master'&&/^\/usr\/lib(?:exec)?\/postfix\/master$/.test(executable))return true;
  return false;
}
export function jarName(process: Process) {
  const tokens=args(process.command);const i=tokens.indexOf('-jar');
  return i>=0 && tokens[i+1] ? tokens[i+1].split('/').pop() : undefined;
}
export function processType(process: Process): ProcessType {
  if(process.system)return '系统进程';
  const command=process.command;const tokens=args(command);const executable=(tokens[0]||'').split('/').pop()||'';
  const java=/^(?:java|jsvc)$/i.test(process.name)||/^(?:java|jsvc)$/i.test(executable);
  if(java) {
    // Match entry classes or the actual executable jar, not arbitrary application arguments or classpath dependencies.
    const entry=(pattern: RegExp)=>tokens.some(token=>pattern.test(token));
    const jar=jarName(process)||'';
    if(entry(/^(?:org\.elasticsearch\.server\/)?org\.elasticsearch\.bootstrap\.Elasticsearch$/i)||
      (!jar&&entry(/^-Des\.path\.home=\S+$/i)))return 'Elasticsearch';
    if(entry(/^com\.sensorsdata\.cloudatlas\.server\.ScaServerMain$/i))return '神策数据';
    if(entry(/^org\.apache\.zookeeper\.server\.(?:quorum\.QuorumPeerMain|ZooKeeperServerMain)$/i))return 'ZooKeeper';
    if(entry(/^com\.alibaba\.nacos\.Nacos$/i)||/^nacos-server(?:[-.][\w.-]+)?\.jar$/i.test(jar))return 'Nacos';
    if(entry(/^com\.alibaba\.otter\.canal\.(?:deployer\.CanalLauncher|admin\.CanalAdminApplication)$/i)||/^canal\.(?:deployer|admin)(?:[-.][\w.-]+)?\.jar$/i.test(jar))return 'Canal';
    if(entry(/^org\.apache\.rocketmq\.(?:broker\.BrokerStartup|namesrv\.NamesrvStartup|controller\.ControllerStartup|proxy\.ProxyStartup)$/i))return 'RocketMQ';
    if(entry(/^org\.apache\.activemq\.(?:console\.Main|broker\.BrokerService)$/i))return 'ActiveMQ';
    if(/\b(?:org\.apache\.catalina\.|-Dcatalina\.(?:base|home)=)/.test(command))return 'Tomcat';
    if(/\b(?:kafka\.(?:Kafka|server\.|tools\.)|org\.apache\.kafka\.)/.test(command))return 'Kafka';
    return jarName(process)?'Java Jar':'其他 Java';
  }
  const named=(pattern: RegExp)=>pattern.test(executable)||pattern.test(process.name);
  if(named(/^(?:kong|kong-server)$/i)||(/^nginx(?::|$)/i.test(executable)&&/(?:^|\s)-p\s+\S*\/kong\/?(?:\s|$)/i.test(command)))return 'Kong';
  if(named(/^elasticsearch$/i))return 'Elasticsearch';
  if(named(/^(?:rabbitmq-server|rabbitmq)$/i)||(/^(?:beam\.smp|beam)$/i.test(executable)&&/(?:^|\s)-s\s+rabbit\s+boot(?:\s|$)/i.test(command)))return 'RabbitMQ';
  if(named(/^(?:mongod|mongos)$/i))return 'MongoDB';
  if(/(?:^|\s)\S*\/kibana\/(?:\S*\/)?(?:src\/cli|bin\/kibana)(?:\s|$)/i.test(command))return 'Kibana';
  if(/^nginx(?::|$)/i.test(executable)||process.name==='nginx')return 'Nginx';
  if(/^(node|nodejs)$/.test(executable)||/^(node|nodejs)$/.test(process.name))return 'Node';
  if(/^redis-server/.test(executable)||process.name==='redis-server')return 'Redis';
  if(/^(mysqld|mariadbd)$/.test(executable)||/^(mysqld|mariadbd)$/.test(process.name))return 'MySQL';
  if(/^postgres(?::|$)/.test(executable)||process.name==='postgres')return 'PostgreSQL';
  if(/^python[\d.]*$/.test(executable)||/^python[\d.]*$/.test(process.name))return 'Python';
  return '其他进程';
}
// 中间件进程：数据库/缓存/消息队列/搜索等共享基础服务，通常不归属任何 DevOps
// 应用，但同样处于业务链路中，需要与业务应用一样提供“进程分析”入口。
// 已单独归类的中间件按类型判断；MongoDB/Elasticsearch/原生 RabbitMQ 等未归类的
// 中间件按可执行文件名或命令行关键字识别。
const middlewareTypes=new Set<ProcessType>(['MySQL','PostgreSQL','Redis','Kafka','Elasticsearch','Kibana','ZooKeeper','神策数据','Nacos','Kong','Canal','RabbitMQ','RocketMQ','ActiveMQ','MongoDB']);
export function isMiddlewareProcess(process: Process): boolean {
  if(process.system)return false;
  if(middlewareTypes.has(processType(process)))return true;
  const executable=(args(process.command)[0]||'').split('/').pop()||'';
  const name=process.name||'';
  if(/^(?:mongod|mongos)$/i.test(executable)||/^(?:mongod|mongos)$/i.test(name))return true;
  if(/^(?:rabbitmq-server|rabbitmq)$/i.test(executable)||/^rabbitmq/i.test(name))return true;
  if(/elasticsearch/i.test(name)||/elasticsearch/i.test(process.command))return true;
  return /\b(?:rabbitmq|rocketmq|activemq)\b/i.test(process.command);
}
export function runningSeconds(process: Process, checkedAt: string, now: number): number {
  const observed=Date.parse(checkedAt);
  const elapsed=Number.isFinite(process.elapsedSeconds)?Math.max(0,process.elapsedSeconds):0;
  return elapsed+(Number.isFinite(observed)?Math.max(0,Math.floor((now-observed)/1000)):0);
}
export function matchesDuration(seconds: number, filter: Duration) {
  const day=86400;
  switch(filter) {
    case 'week':return seconds<=7*day;
    case 'fortnight':return seconds<=14*day;
    case 'month':return seconds<=30*day;
    case 'two_months':return seconds<=60*day;
    case 'half_year':return seconds>60*day&&seconds<=180*day;
    case 'year':return seconds>180*day&&seconds<=365*day;
    case 'over_year':return seconds>365*day;
    default:return true;
  }
}
export function formatDuration(seconds: number) {
  return `${Math.floor(seconds/86400)}天 ${Math.floor(seconds%86400/3600)}小时 ${Math.floor(seconds%3600/60)}分钟`;
}
// 表格中超过该字符数的进程命令折叠展示，完整内容放到弹窗中查看。
export const COMMAND_COLLAPSE_THRESHOLD = 256;
// 把单行启动命令格式化为便于阅读的多行文本：按空白拆成参数（引号内空白保留），
// 每个参数占一行；超长的冒号分隔参数（如 classpath）按冒号拆行并缩进续行。
export function formatCommand(command: string): string {
  const tokens=command.match(/"[^"]*"|'[^']*'|\S+/g)??[];
  const lines:string[]=[];
  for(const token of tokens) {
    if(token.length>120 && token.includes(':/') && !token.includes('://')) {
      const segments=token.split(':');
      lines.push(segments[0]+':');
      segments.slice(1).forEach((segment,i)=>lines.push('  '+segment+(i<segments.length-2?':':'')));
    } else {
      lines.push(token);
    }
  }
  return lines.join('\n');
}
export type DockerAssociation = { container: DockerInventory['containers'][number]; basis: 'init' | 'descendant' | 'proxy' };
export type ProcessRow = { asset: Asset; process: Process; type: ProcessType; name: string; seconds: number; workerCount?: number; docker?: DockerAssociation; kubernetes?: KubernetesProcess; typeBasis?: 'container-command' | 'container-image' };
function containerProcessType(process: Process, docker?: DockerAssociation): {type: ProcessType; typeBasis?: ProcessRow['typeBasis']} {
  const type=processType(process);
  if(!docker||(docker.basis!=='init'&&docker.basis!=='proxy')||(type!=='其他进程'&&type!=='其他 Java'))return {type};
  const containerArgs=args(docker.container.command);
  const command=/(?:^|\/)docker-entrypoint(?:\.sh)?$/i.test(containerArgs[0]||'')&&containerArgs[1] ? containerArgs.slice(1).join(' ') : docker.container.command;
  const commandType=processType({...process, name:'', command});
  if(commandType!=='其他进程'&&commandType!=='其他 Java'&&commandType!=='系统进程'&&commandType!=='Java Jar'&&commandType!=='Python'&&commandType!=='Node')return {type:commandType,typeBasis:'container-command'};
  const image=docker.container.image.split('@')[0].split('/').pop()?.split(':')[0].toLowerCase();
  const images: Record<string,ProcessType>={rabbitmq:'RabbitMQ',elasticsearch:'Elasticsearch',kibana:'Kibana',zookeeper:'ZooKeeper',nacos:'Nacos','nacos-server':'Nacos',kong:'Kong','canal-server':'Canal',kafka:'Kafka',redis:'Redis',mysql:'MySQL',mariadb:'MySQL',postgres:'PostgreSQL',mongo:'MongoDB',mongodb:'MongoDB',rocketmq:'RocketMQ',activemq:'ActiveMQ'};
  return image&&images[image]?{type:images[image],typeBasis:'container-image'}:{type};
}
function dockerAssociations(inspection: Inspection): Map<number, DockerAssociation> {
  const containers=inspection.docker?.containers||[];
  const byPid=new Map(inspection.processes.map(p=>[p.pid,p]));
  const inits=new Map<number,DockerInventory['containers'][number]>();
  const duplicateInits=new Set<number>();
  for(const c of containers) {
    if(inits.has(c.initPid))duplicateInits.add(c.initPid);
    else inits.set(c.initPid,c);
  }
  const result=new Map<number,DockerAssociation>();
  for(const process of inspection.processes) {
    let pid=process.pid;
    const visited=new Set<number>();
    while(pid>1&&!visited.has(pid)) {
      visited.add(pid);
      if(duplicateInits.has(pid))break;
      const container=inits.get(pid);
      if(container) { result.set(process.pid,{container,basis:pid===process.pid?'init':'descendant'}); break; }
      const parent=byPid.get(pid);
      if(!parent)break;
      pid=parent.ppid;
    }
    if(result.has(process.pid)||!/^docker-proxy(?:[-\w.]*)$/.test(process.name))continue;
    const tokens=args(process.command);
    const option=(name: string)=>{const index=tokens.indexOf(name); return index>=0?tokens[index+1]:undefined;};
    const proto=option('-proto'), hostIp=option('-host-ip'), hostPort=option('-host-port'), containerPort=option('-container-port');
    if(!proto||!hostIp||!hostPort||!containerPort)continue;
    const matches=containers.filter(c=>c.ports.some(p=>p.hostIp===hostIp&&p.hostPort===hostPort&&p.containerPort===`${containerPort}/${proto}`));
    if(matches.length===1)result.set(process.pid,{container:matches[0],basis:'proxy'});
  }
  return result;
}
function isNginxWorker(process: Process): boolean {
  return processType(process)==='Nginx' && /worker process/i.test(process.command);
}
export function processRows(assets: Asset[], now: number): ProcessRow[] {
  return assets.filter(a=>a.inspection?.loginStatus==='can_login').flatMap(asset=>{
    const processes=asset.inspection!.processes;
    const docker=dockerAssociations(asset.inspection!);
    const kubernetes=new Map((asset.inspection!.kubernetes?.processes||[]).map(p=>[p.pid,p]));
    const workers=processes.filter(p=>isNginxWorker(p)&&!docker.has(p.pid)&&!kubernetes.has(p.pid));
    const rows: ProcessRow[]=processes.filter(p=>!isNginxWorker(p)||docker.has(p.pid)||kubernetes.has(p.pid)).map(process=>{const association=docker.get(process.pid);return {asset,process,...containerProcessType(process,association),name:jarName(process)||process.name,seconds:runningSeconds(process,asset.inspection!.checkedAt,now),docker:association,kubernetes:kubernetes.get(process.pid)};});
    if(workers.length) {
      // 同一台服务器的所有 Nginx worker 进程合并为一条记录，提示 worker 数量；
      // 用 PID 最小的 worker 作为代表（通常最早启动），合并各 worker 的监听端口。
      const rep=workers.slice().sort((a,b)=>a.pid-b.pid)[0];
      const ports=[...new Set(workers.flatMap(w=>w.ports||[]))].sort((a,b)=>a-b);
      rows.push({asset,process:{...rep,ports},type:'Nginx',name:rep.name,seconds:runningSeconds(rep,asset.inspection!.checkedAt,now),workerCount:workers.length});
    }
    return rows;
  });
}
function isSingleIpv4(query: string): boolean {
  const parts=query.trim().split('.');
  return parts.length===4&&parts.every(part=>/^(0|[1-9]\d{0,2})$/.test(part)&&Number(part)<=255);
}
function assetHasIp(asset: Asset, ip: string): boolean {
  return asset.ip.split(/[\s,;]+/).includes(ip);
}
export function matchesServerQuery(asset: Asset, query: string): boolean {
  const search=query.trim().toLowerCase();
  if(isSingleIpv4(search))return assetHasIp(asset,search);
  return `${asset.ip} ${asset.hostname} ${asset.inspection?.reason||''} ${asset.inspection?.warnings?.join(' ')||''}`.toLowerCase().includes(search);
}
export function filterProcesses(rows: ProcessRow[], query: string, duration: Duration, type: ProcessType='全部进程') {
  const words=query.trim().toLowerCase().split(/\s+/).filter(Boolean);
  const ip=isSingleIpv4(query)?query.trim():null;
  return rows.filter(r=> (type==='全部进程'||r.type===type) && matchesDuration(r.seconds,duration) && (ip?assetHasIp(r.asset,ip):words.every(word=>`${r.asset.ip} ${r.asset.hostname} ${r.process.pid} ${r.name} ${r.process.command} ${r.docker?.container.name||''} ${r.docker?.container.image||''} ${r.kubernetes?.podName||''} ${r.kubernetes?.namespace||''} ${r.kubernetes?.containerName||''}`.toLowerCase().includes(word))))
    .sort((a,b)=>b.seconds-a.seconds||a.asset.ip.localeCompare(b.asset.ip)||a.process.pid-b.process.pid||a.asset.id.localeCompare(b.asset.id));
}
// 服务器详情框内的进程搜索：按 PID、进程名（含业务名）、监听端口与详细命令匹配；
// 多个关键词以空格分隔，需全部命中（AND）。空查询命中所有行。
export function matchesProcessQuery(row: ProcessRow, query: string) {
  const words=query.trim().toLowerCase().split(/\s+/).filter(Boolean);
  if(!words.length)return true;
  const ports=[...(row.process.ports||[]),...(row.process.inferredPorts||[]).map(p=>p.port),...(row.process.dockerListeners?.listeners||[]).map(p=>p.port),...(row.process.dockerListeners?.publishedPorts||[]).map(p=>p.hostPort)].join(' ');
  const haystack=`${row.process.pid} ${row.process.name} ${row.name} ${ports} ${row.process.command} ${row.docker?.container.name||''} ${row.docker?.container.image||''}`.toLowerCase();
  return words.every(word=>haystack.includes(word));
}
export function paginate<T>(rows: T[], page: number, size: number) {
  const pages=Math.max(1,Math.ceil(rows.length/size));const current=Math.max(1,Math.min(page,pages));
  return {rows:rows.slice((current-1)*size,current*size),page:current,pages,total:rows.length};
}
