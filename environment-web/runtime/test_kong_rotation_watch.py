import base64
import gzip
import hashlib
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

import kong_rotation_watch as watch


class RotationWatchTests(unittest.TestCase):
    def test_requires_new_active_inode_and_new_archive(self):
        baseline = {'activeIdentity':[1,2], 'activeMtimeNs':10, 'archives':['access.log-20261126.gz']}
        live = {'name':'access.log','dev':1,'ino':2,'size':10,'mtimeNs':30}
        archive = {'name':'access.log-20261127.gz','dev':1,'ino':4,'size':20,'mtimeNs':20}
        self.assertIsNone(watch.rotation_candidate(baseline,[live,archive]))
        live['ino'] = 3
        self.assertEqual(watch.rotation_candidate(baseline,[live,archive]),archive)
        self.assertIsNone(watch.rotation_candidate(baseline,[live,{**archive,'name':'access.log-20261126.gz'}]))
        self.assertIsNone(watch.rotation_candidate(baseline,[live,{**archive,'mtimeNs':9}]))

    def test_download_resume_and_publish_only_verified_gzip(self):
        with tempfile.TemporaryDirectory() as directory:
            data = Path(directory); work = data/'job'; work.mkdir()
            raw = gzip.compress(b'example log\n'*100)
            entry = {'name':'access.log-20261127.gz','dev':1,'ino':3,'size':len(raw),'mtimeNs':10}
            part = work/(entry['name']+'.part'); cut=10; part.write_bytes(raw[:cut])
            state = {'gateway':'10.58.16.5','downloadedBytes':cut,'prefixSha256':hashlib.sha256(raw[:cut]).hexdigest()}
            path = work/'state.json'; watch.save(path,state); offsets=[]
            def remote(terminal,request):
                offsets.append(request['offset']); block=raw[request['offset']:request['offset']+request['count']]
                return {'data':base64.b64encode(block).decode(),'sha256':hashlib.sha256(block).hexdigest()}
            with patch.object(watch,'low_priority_remote',side_effect=remote), patch.object(watch,'entries',return_value=[entry]), patch.object(watch.time,'sleep'), patch.object(watch,'DATA',data):
                downloaded,digest=watch.download(None,entry,work,path,state)
                self.assertEqual(offsets,[cut])
                watch.publish(downloaded,entry,digest,'asset',path,state)
            self.assertEqual(state['status'],'completed')
            cached=Path(state['cachePath']); self.assertEqual(gzip.decompress(cached.read_bytes()),b'example log\n'*100)
            self.assertEqual(cached.stat().st_mode & 0o777,0o600)
            self.assertEqual(json.loads((cached.parent/'manifest.json').read_text())[entry['name']]['sha256'],digest)

    def test_corrupt_partial_is_not_reused(self):
        with tempfile.TemporaryDirectory() as directory:
            work=Path(directory); entry={'name':'access.log-20261127.gz','dev':1,'ino':3,'size':100,'mtimeNs':10}
            (work/(entry['name']+'.part')).write_bytes(b'changed')
            state={'downloadedBytes':7,'prefixSha256':'incorrect'}
            with self.assertRaises(ValueError): watch.download(None,entry,work,work/'state.json',state)

if __name__ == '__main__': unittest.main()
