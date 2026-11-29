import datetime as dt
import gzip
import hashlib
import json
from pathlib import Path
import tempfile
import unittest
import kong_log_segments as s


def line(stamp):
    return ('192.0.2.1 - - ['+stamp+'] "GET /x HTTP/1.1" 200 1 "-" "agent"\n').encode()


class SegmentsTests(unittest.TestCase):
    def test_split_by_beijing_day_and_retention(self):
        with tempfile.TemporaryDirectory() as d:
            root=Path(d); source=root/'access.log.gz'
            payload=line('25/Sep/2026:15:59:59 +0000')+line('25/Sep/2026:16:00:00 +0000')
            source.write_bytes(gzip.compress(payload)); digest=hashlib.sha256(source.read_bytes()).hexdigest()
            item=s.commit_segments(source,root/'segments',root/'index.json',digest)
            self.assertEqual(item['days'],['2026-09-25','2026-09-26'])
            result=s.cleanup_segments(root/'segments',root/'index.json',dt.date(2026,11,26),2)
            self.assertEqual(result['files'],1)
            self.assertTrue((root/'segments'/digest/'2026-09-26.gz').is_file())
            self.assertEqual(json.loads((root/'index.json').read_text())['sources'][digest]['days'],['2026-09-26'])

    def test_invalid_log_never_publishes_or_deletes_source(self):
        with tempfile.TemporaryDirectory() as d:
            root=Path(d); source=root/'bad.gz';source.write_bytes(gzip.compress(b'bad line\n'))
            with self.assertRaises(ValueError): s.commit_segments(source,root/'segments',root/'index.json','a'*64)
            self.assertTrue(source.exists());self.assertFalse((root/'index.json').exists())

    def test_month_end_clamped(self):
        self.assertEqual(s.subtract_months(dt.date(2026,3,31),1),dt.date(2026,2,28))
        self.assertEqual(s.expiry_date(dt.date(2026,2,28),1),dt.date(2026,4,1))

    def test_corrupted_expired_shard_is_not_deleted(self):
        with tempfile.TemporaryDirectory() as d:
            root=Path(d);source=root/'source.gz';source.write_bytes(gzip.compress(line('01/Aug/2026:12:00:00 +0800')))
            digest=hashlib.sha256(source.read_bytes()).hexdigest();s.commit_segments(source,root/'segments',root/'index.json',digest)
            shard=root/'segments'/digest/'2026-08-01.gz';shard.write_bytes(b'corrupt')
            result=s.cleanup_segments(root/'segments',root/'index.json',dt.date(2026,11,26),2)
            self.assertEqual(result['files'],0);self.assertTrue(result['warnings']);self.assertTrue(shard.exists())

    def test_cleanup_refuses_symlinked_segment_directory(self):
        with tempfile.TemporaryDirectory() as d:
            root=Path(d);outside=root/'outside';outside.mkdir();victim=outside/'2020-01-01.gz';victim.write_bytes(b'data')
            output=root/'segments';output.mkdir();digest='a'*64;(output/digest).symlink_to(outside,target_is_directory=True)
            index=root/'index.json';index.write_text(json.dumps({'sources':{digest:{'days':['2020-01-01'],'sha256':{'2020-01-01':hashlib.sha256(b'data').hexdigest()}}}}))
            result=s.cleanup_segments(output,index,dt.date(2026,11,26),2)
            self.assertTrue(victim.exists());self.assertTrue(result['warnings'])
            with self.assertRaises(ValueError):s.cleanup_segments(output,index,dt.date(2026,11,26),-1)

    def test_many_days_and_cutoff_are_streamed(self):
        with tempfile.TemporaryDirectory() as d:
            root=Path(d);source=root/'source.gz';start=dt.date(2026,9,1)
            days=[start+dt.timedelta(days=i) for i in range(25)]
            payload=b''.join(line(day.strftime('%d/%b/%Y')+':12:00:00 +0800') for day in days)
            source.write_bytes(gzip.compress(payload));digest=hashlib.sha256(source.read_bytes()).hexdigest()
            item=s.commit_segments(source,root/'segments',root/'index.json',digest,cutoff='2026-09-05')
            self.assertEqual(len(item['days']),21)
            self.assertEqual(item['days'][0],'2026-09-05')
            for day in item['days']:
                self.assertTrue(gzip.decompress((root/'segments'/digest/(day+'.gz')).read_bytes()).endswith(b'\n'))

if __name__ == '__main__':unittest.main()
