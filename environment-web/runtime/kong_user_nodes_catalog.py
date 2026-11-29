"""Create explicitly requested per-node Kong records from current read-only evidence."""
import argparse
import contextlib
import json
import os
import re
import sys
from pathlib import Path

import application_check as check
import deployment_catalog as db

NODES = {'10.179.4.73': 'd0a9e766-112b-4d64-94d2-99ec7d48b06b',
         '10.58.16.5': 'c47abc23-efe2-42f0-946c-8e020251805b'}


def main():
    parser=argparse.ArgumentParser(description='用户指定的 Kong 节点核查导入')
    parser.add_argument('--apply', action='store_true', help='核查后写入部署目录；默认仅预览')
    args=parser.parse_args()
    data = Path(os.environ.get('ENVSCOPE_DATA', '/data'))
    read = lambda path: json.loads(path.read_text())
    version = read(data/'current.json')['id']
    snapshot = read(data/'versions'/version/'jumpserver-snapshot.json')
    saved, mapping = read(data/'secrets/cookies.json'), read(data/'secrets/ip-password-map.json')
    observed = []
    for ip, expected in NODES.items():
        assets = [a for a in snapshot.get('assets', []) if a.get('ip') == ip]
        if len(assets) != 1: raise ValueError('资产不唯一：'+ip)
        asset = assets[0]
        processes = [p for p in (asset.get('inspection') or {}).get('processes', []) if 'nginx: master process' in str(p.get('command','')) and '-p /usr/local/kong' in str(p.get('command',''))]
        if len(processes) != 1: raise ValueError('Kong 主进程不唯一：'+ip)
        process = processes[0]; pid = process.get('pid'); ports = process.get('ports') or []
        if not isinstance(pid,int) or not process.get('startedAt') or not {8000,8001}.issubset(set(ports)): raise ValueError('进程监听证据不完整：'+ip)
        terminal = None
        try:
            with contextlib.redirect_stdout(sys.stderr): terminal, _ = check.open_terminal(asset, saved, mapping)
            command = "ps -p %d -o args=; curl -fsS --max-time 5 http://127.0.0.1:8001/ | python3 -c 'import json,sys;x=json.load(sys.stdin);print(\"KONG_NODE=\"+str(x.get(\"node_id\"))+\" VERSION=\"+str(x.get(\"version\")))'" % pid
            rc, output = terminal.run(command, timeout=20)
            match = re.search(r'KONG_NODE=([0-9a-f-]{36}) VERSION=([0-9.]+)', output, re.I)
            if rc or not match or match.group(1) != expected or not re.search(r'nginx: master process.*-p /usr/local/kong', output): raise ValueError('实时节点或进程身份不一致：'+ip)
            observed.append({'ip':ip, 'assetId':asset['id'], 'nodeId':expected, 'pid':pid, 'startedAt':process['startedAt'], 'ports':ports, 'version':match.group(2), 'observedAt':db.utcnow().isoformat()+'Z'})
        finally:
            if terminal: terminal.close()
    if read(data/'current.json')['id'] != version: raise ValueError('来源版本已切换')
    evidence = {'sourceVersion':version,'basis':'USER_PER_NODE_PENDING','observations':observed,'limitations':['节点按用户要求分别建档，集群编组待确认','快照监听与实时进程及 Admin 身份交叉核对，未复核完整 worker TCP 或历史成员']}
    if not args.apply:
        print(json.dumps(evidence, ensure_ascii=False)); return
    payload = db.encode(evidence); folder=data/'checks/kong-review/evidence'; folder.mkdir(parents=True,exist_ok=True,mode=0o700)
    path=folder/(db.digest(payload)+'.json')
    if not path.exists():
        temp=path.with_suffix('.tmp');temp.write_text(payload);temp.chmod(0o600);os.replace(temp,path)
    store=db.Catalog.from_environment(); source=store.source_key+':kong'; created=[]
    with store.connection() as conn, store.database_lock(conn,'component-kong'):
        conn.begin()
        try:
            now=db.utcnow(); run=db.identifier()
            store.insert(conn,'catalog_import_run',{'id':run,'source_instance_key':source,'source_version':version,'source_relative_path':str(path.relative_to(data)),'snapshot_sha256':db.digest(payload),'mapper_version':'kong-user-node-v1','scope_json':db.encode({'type':'Kong','ips':list(NODES)}),'completeness_json':db.encode({'complete':False}),'observed_at':now,'imported_at':now,'status':'WRITING'})
            for row in observed:
                key={'assetId':row['assetId'],'nodeId':row['nodeId']}; kh=db.digest(key)
                found=store.execute(conn,"SELECT s.unit_id,u.name FROM deployment_unit_source s JOIN deployment_unit u ON u.id=s.unit_id WHERE s.source_instance_key=%s AND s.object_kind='KONG_NODE_UNIT' AND s.native_key_hash=%s",(source,kh))
                if found: created.append({'ip':row['ip'],'name':found[0]['name'],'existing':True}); continue
                conflict=store.execute(conn,"SELECT id FROM deployment_unit_source WHERE source_instance_key=%s AND object_kind='KONG_NODE_UNIT' AND (JSON_UNQUOTE(JSON_EXTRACT(native_key_json,'$.assetId'))=%s OR JSON_UNQUOTE(JSON_EXTRACT(native_key_json,'$.nodeId'))=%s)",(source,row['assetId'],row['nodeId']))
                if conflict: raise ValueError('节点身份与现有记录冲突：'+row['ip'])
                store.execute(conn,"INSERT INTO catalog_component_counter (technology,next_number) VALUES ('Kong',1) ON DUPLICATE KEY UPDATE technology=technology")
                number=store.execute(conn,"SELECT next_number FROM catalog_component_counter WHERE technology='Kong' FOR UPDATE")[0]['next_number']
                store.execute(conn,"UPDATE catalog_component_counter SET next_number=next_number+1 WHERE technology='Kong'")
                name='Kong_cluster_'+str(number); unit,env,instance=db.identifier(),db.identifier(),db.identifier()
                if store.execute(conn,'SELECT id FROM deployment_unit WHERE name=%s',(name,)): raise ValueError('单元名称冲突')
                ev={**row,'sourceVersion':version,'groupingBasis':'USER_PER_NODE_PENDING','groupingState':'PENDING','reportPaths':[str(path.relative_to(data))]}
                store.insert(conn,'deployment_unit',{'id':unit,'code':'DU-'+unit,'name':name,'unit_type':'MIDDLEWARE','technology_code':'Kong','creation_origin':'PROCESS_REVIEW','name_policy':'MANUAL','created_at':now,'updated_at':now})
                store.insert(conn,'deployment_unit_environment',{'id':env,'unit_id':unit,'environment':'UNIDENTIFIED','configuration_state':'HAS_DEPLOYMENTS','coverage_state':'PARTIAL','observed_at':now,'updated_at':now})
                store.insert(conn,'deployment_instance',{'id':instance,'unit_environment_id':env,'instance_kind':'SERVICE_PROCESS','primary_ip':row['ip'],'declared_port_raw':None,'transport_protocol':'tcp','host_reference_json':db.encode({'assetId':row['assetId']}),'identity_quality':'INFERRED','presence_status':'PRESENT','first_seen_at':now,'last_seen_at':now,'created_at':now,'updated_at':now})
                def observation(kind,owner,attrs):
                    oid=db.identifier(); loc={**key,'kind':kind};store.insert(conn,'catalog_observation',{'id':oid,'import_run_id':run,'record_kind':kind,**owner,'source_locator_json':db.encode(loc),'source_locator_hash':db.digest(loc),'observed_at':now,'time_basis':'LIVE_CHECK','source_presence':'PRESENT','confidence':'INFERRED','matching_basis':'USER_NODE_SNAPSHOT_ADMIN','source_attributes_json':db.encode(attrs),'evidence_json':db.encode(ev),'semantic_hash':db.digest(attrs)});return oid
                uobs=observation('COMPONENT',{'unit_id':unit},{'technology':'Kong','groupingState':'PENDING'})
                eobs=observation('ENVIRONMENT',{'unit_environment_id':env},{'unresolvedCount':0})
                endpoints=[{'port':p,'protocol':'tcp'} for p in row['ports'] if isinstance(p,int)]
                iobs=observation('DEPLOYMENT',{'instance_id':instance},{'portBasis':'SNAPSHOT_PROCESS_LISTENER','observedEndpoints':endpoints,'groupingBasis':'USER_PER_NODE_PENDING','groupingState':'PENDING'})
                store.update(conn,'deployment_unit_environment',env,{'current_observation_id':eobs});store.update(conn,'deployment_instance',instance,{'current_observation_id':iobs})
                store.insert(conn,'deployment_unit_source',{'id':db.identifier(),'unit_id':unit,'source_instance_key':source,'object_kind':'KONG_NODE_UNIT','native_key_json':db.encode(key),'native_key_hash':kh,'presence_status':'PRESENT','first_seen_at':now,'last_seen_at':now,'latest_observation_id':uobs,'confidence':'INFERRED','evidence_json':db.encode(ev)})
                store.insert(conn,'deployment_instance_source',{'id':db.identifier(),'instance_id':instance,'unit_environment_id':env,'source_instance_key':source,'object_kind':'KONG_NODE','native_key_json':db.encode(key),'native_key_hash':kh,'identity_strength':'INFERRED','confidence':'INFERRED','matching_basis':'ASSET_AND_KONG_NODE_ID','first_seen_at':now,'last_seen_at':now,'evidence_json':db.encode(ev)})
                for kind,ident in (('UNIT',unit),('INSTANCE',instance)):
                    store.insert(conn,'catalog_change',{'id':db.identifier(),'change_batch_id':run,'object_type':kind,'object_id':ident,'action':'CREATE','after_json':db.encode({'name':name,'ip':row['ip']}),'actor_type':'IMPORT','import_run_id':run,'changed_at':now,'reason':'用户指定 Kong 节点单独建档，编组待确认'})
                created.append({'ip':row['ip'],'name':name,'existing':False})
            if read(data/'current.json')['id'] != version: raise ValueError('来源版本已切换')
            store.update(conn,'catalog_import_run',run,{'status':'READY','counts_json':db.encode({'createdUnits':sum(not x['existing'] for x in created)})});conn.commit()
        except Exception: conn.rollback();raise
    print(json.dumps({'sourceVersion':version,'units':created},ensure_ascii=False))

if __name__ == '__main__': main()
