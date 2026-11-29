import datetime as dt
import tempfile
import unittest
import io
import json
import os
from pathlib import Path
from urllib.error import URLError, HTTPError
from unittest.mock import patch

from runtime import kong_config_schedule as schedule


class ConfigScheduleTest(unittest.TestCase):
    def test_refreshes_all_configured_gateways_and_records_failure(self):
        with tempfile.TemporaryDirectory() as folder, patch.dict(schedule.kong_scan.GATEWAYS, {'PRODUCT': ['one'], 'TEST': ['two'], 'SIMULATION': []}, clear=True), patch.object(schedule.kong_scan, 'scan_kong', side_effect=[{'queried': 1, 'warnings': []}, {'queried': 0, 'warnings': ['query failed']}]) as scan, patch.object(schedule.kong_scan, 'read_cache', return_value=None):
            scheduler = schedule.Scheduler(Path(folder))
            scheduler.run()
            self.assertEqual(scan.call_count, 2)
            self.assertTrue(all(call.kwargs['force_refresh'] and call.kwargs['use_cache'] for call in scan.call_args_list))
            rows = scheduler.view()['gateways']
            self.assertEqual([row['status'] for row in rows], ['complete', 'failed'])
            self.assertIn('query failed', rows[1]['errors'])
            self.assertEqual(schedule.Scheduler(Path(folder)).view()['gateways'][1]['status'], 'failed')

    def test_partial_target_failure_continues_and_preserves_cache(self):
        scan = schedule.kong_scan
        with tempfile.TemporaryDirectory() as folder, patch.dict(scan.GATEWAYS, {'TEST': ['gateway']}, clear=True), patch.dict(os.environ, {'ENVSCOPE_DATA': folder}), patch.object(scan.time, 'sleep') as sleep:
            seen = []
            def request(url, timeout):
                seen.append(url)
                if '/upstreams?' in url: rows = [{'id': 'a', 'name': 'broken'}, {'id': 'b', 'name': 'working'}]
                elif '/upstreams/a/' in url: raise URLError(TimeoutError('timed out'))
                else: rows = []
                return io.BytesIO(json.dumps({'data': rows, 'next': None}).encode())
            old = scan.save_cache('TEST', 'gateway', {'upstreams': [], 'services': [], 'routes': [], 'targets': {}})
            result = scan.scan_kong('TEST', [], opener=request, force_refresh=True, only_host='gateway', use_cache=True)
            self.assertEqual((result['queried'], result['partial']), (0, 1))
            self.assertEqual(sum('/upstreams/a/' in url for url in seen), 3)
            self.assertTrue(any('/upstreams/b/' in url for url in seen))
            self.assertEqual(sleep.call_count, 2)
            self.assertTrue(any('broken' in w and '连接超时' in w for w in result['warnings']))
            self.assertEqual(scan.read_cache('TEST', 'gateway'), old)
            with patch.object(scan, 'scan_kong', return_value=result):
                scheduler = schedule.Scheduler(Path(folder)); scheduler.run()
            row = scheduler.view()['gateways'][0]
            self.assertEqual(row['status'], 'partial')
            self.assertTrue(any('broken' in error for error in row['errors']))
            self.assertEqual(scheduler.view()['history'][-1]['status'], 'partial')

    def test_retry_transient_http_and_not_client_errors(self):
        scan = schedule.kong_scan
        def response(): return io.BytesIO(b'{"data":[],"next":null}')
        with patch.object(scan.time, 'sleep') as sleep:
            calls = []
            def transient(url, timeout):
                calls.append(url)
                if len(calls) < 3: raise HTTPError(url, 503, 'unavailable', {}, None)
                return response()
            result = {'matches': [], 'queried': 0, 'partial': 0, 'warnings': []}
            scan.scan_gateway('gateway', transient, set(), result)
            self.assertEqual(result['queried'], 1)
            self.assertEqual(len(calls), 5)
            self.assertEqual(sleep.call_count, 2)
            calls.clear(); sleep.reset_mock()
            def denied(url, timeout):
                calls.append(url); raise HTTPError(url, 403, 'denied', {}, None)
            result = {'matches': [], 'queried': 0, 'partial': 0, 'warnings': []}
            scan.scan_gateway('gateway', denied, set(), result)
            self.assertEqual(len(calls), 1)
            sleep.assert_not_called()
            self.assertIn('HTTP 403', result['warnings'][0])

    def test_service_failure_does_not_stop_routes_or_targets(self):
        scan = schedule.kong_scan
        calls = []
        def request(url, timeout):
            calls.append(url)
            if '/services?' in url: raise HTTPError(url, 403, 'denied', {}, None)
            rows = [{'id': 'a', 'name': 'up'}] if '/upstreams?' in url else []
            return io.BytesIO(json.dumps({'data': rows, 'next': None}).encode())
        result = {'matches': [], 'queried': 0, 'partial': 0, 'warnings': []}
        scan.scan_gateway('gateway', request, set(), result)
        self.assertEqual(result['partial'], 1)
        self.assertTrue(any('/routes?' in url for url in calls))
        self.assertTrue(any('/upstreams/a/targets?' in url for url in calls))
        self.assertTrue(any('Service' in warning and 'HTTP 403' in warning for warning in result['warnings']))

    def test_coalesces_slots_and_does_not_overlap(self):
        with tempfile.TemporaryDirectory() as folder, patch.object(schedule.threading, 'Thread') as thread:
            scheduler = schedule.Scheduler(Path(folder))
            now = dt.datetime(2026, 11, 29, 14, 0, tzinfo=dt.timezone.utc)
            scheduler.tick(now)
            scheduler.tick(now + dt.timedelta(minutes=30))
            self.assertEqual(thread.call_count, 1)
            scheduler.running = False
            scheduler.tick(now + dt.timedelta(minutes=30))
            scheduler.tick(now + dt.timedelta(minutes=31))
            self.assertEqual(thread.call_count, 2)


if __name__ == '__main__': unittest.main()
