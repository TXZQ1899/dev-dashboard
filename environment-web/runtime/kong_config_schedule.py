"""Refresh the shared Kong configuration cache in the application container."""
import datetime as dt
import json
import threading
from pathlib import Path

try:
    from environment_inspection import kong_scan
    from kong_log_segments import atomic_json
except ModuleNotFoundError:
    from runtime.environment_inspection import kong_scan
    from runtime.kong_log_segments import atomic_json


class Scheduler:
    def __init__(self, data):
        self.root = Path(data) / 'kong-config-schedule'
        self.root.mkdir(parents=True, exist_ok=True, mode=0o700)
        self.root.chmod(0o700)
        self.path = self.root / 'status.json'
        self.lock = threading.RLock()
        self.running = False
        try:
            self.status = json.loads(self.path.read_text())
            if not isinstance(self.status, dict) or not isinstance(self.status.get('gateways'), dict) or not isinstance(self.status.get('history', []), list): raise ValueError()
        except FileNotFoundError:
            self.status = {'gateways': {}}
        except (OSError, ValueError, TypeError):
            self.status = {'gateways': {}, 'error': '无法读取历史同步状态'}
        for item in self.status['gateways'].values():
            if isinstance(item, dict) and item.get('status') == 'running': item.update(status='interrupted', message='容器重启，同步将重新执行')
        self.last_slot = None

    def view(self):
        with self.lock:
            gateways = []
            for env, hosts in kong_scan.GATEWAYS.items():
                for host in hosts:
                    cached = kong_scan.read_cache(env, host)
                    gateways.append({'environment': env, 'ip': host, **self.status['gateways'].get(env + '/' + host, {}),
                                     'observedAt': cached.get('observedAt') if cached else None})
            now = dt.datetime.now(dt.timezone.utc)
            next_run = dt.datetime.fromtimestamp((int(now.timestamp()) // 1800 + 1) * 1800, dt.timezone.utc)
            return {'gateways': gateways, 'nextRunAt': next_run.isoformat(), 'error': self.status.get('error', ''), 'history': self.status.get('history', [])[-100:]}

    def record(self, env, host, status, message, errors=None):
        with self.lock:
            entry = {'status': status, 'message': message[:500], 'errors': errors or [],
                'updatedAt': dt.datetime.now(dt.timezone.utc).isoformat()}
            self.status['gateways'][env + '/' + host] = entry
            if status in ('partial', 'failed'):
                history = self.status.setdefault('history', [])
                history.append({'environment': env, 'ip': host, **entry})
                self.status['history'] = history[-100:]
            atomic_json(self.path, self.status)

    def run(self):
        try:
            for env, hosts in kong_scan.GATEWAYS.items():
                for host in hosts:
                    self.record(env, host, 'running', '正在读取网关配置')
                    try:
                        result = kong_scan.scan_kong(env, [], force_refresh=True, only_host=host, use_cache=True)
                        ok = result['queried'] == 1
                        partial = result.get('partial', 0) > 0
                        errors = [warning for warning in result['warnings'] if '查询失败' in warning or '读取失败' in warning]
                        status = 'complete' if ok else 'partial' if partial else 'failed'
                        message = '同步完成' if ok else '部分配置查询失败，保留上次完整缓存' if partial else '同步失败，保留旧缓存'
                        self.record(env, host, status, message, errors or ([] if ok else result['warnings']))
                    except Exception as exc:
                        self.record(env, host, 'failed', '同步失败，保留旧缓存', [type(exc).__name__])
        finally:
            with self.lock: self.running = False

    def tick(self, stamp=None):
        slot = int((stamp or dt.datetime.now(dt.timezone.utc)).timestamp()) // 1800
        with self.lock:
            if self.running or self.last_slot == slot: return
            self.last_slot = slot
            self.running = True
            threading.Thread(target=self.run, daemon=True, name='kong-config-refresh').start()

    def loop(self):
        while True:
            try: self.tick()
            except Exception as exc:
                with self.lock: self.status['error'] = '调度失败：' + type(exc).__name__
            threading.Event().wait(30)
