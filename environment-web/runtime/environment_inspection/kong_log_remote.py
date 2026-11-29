"""Read-only remote file inventory, digest and bounded chunks for Kong logs."""
import base64
import glob
import hashlib
import json
import os
import re
import stat
import sys

request = json.loads(base64.b64decode(sys.argv[1]))
root = '/usr/local/kong/logs'
pattern = re.compile(r'access\.log(?:[-.]\d{8}(?:\.gz)?|\.\d+(?:\.gz)?|\.gz)?$')

def info(st):
    return {'dev':st.st_dev,'ino':st.st_ino,'size':st.st_size,'mtimeNs':st.st_mtime_ns}

def opened(name):
    if not pattern.fullmatch(name): raise ValueError('invalid name')
    fd = os.open(root+'/'+name, os.O_RDONLY | getattr(os,'O_NOFOLLOW',0))
    source = os.fdopen(fd, 'rb')
    if not stat.S_ISREG(os.fstat(fd).st_mode):
        source.close(); raise ValueError('not regular file')
    return source

if request['op'] == 'directory':
    files = []; errors = 0; total = 0
    with os.scandir(root) as entries:
        for entry in entries:
            total += 1
            if len(files) >= 1000: continue
            try:
                st = entry.stat(follow_symlinks=False)
                kind = 'file' if stat.S_ISREG(st.st_mode) else 'directory' if stat.S_ISDIR(st.st_mode) else 'symlink' if stat.S_ISLNK(st.st_mode) else 'other'
                files.append({'name':entry.name,'kind':kind,'size':st.st_size,'mtimeNs':st.st_mtime_ns})
            except OSError: errors += 1
    result = {'path':root,'files':sorted(files,key=lambda x:x['name']),'errors':errors,'total':total,'truncated':total > 1000}
elif request['op'] == 'list':
    files = []; errors = 0
    for path in sorted(glob.glob(root+'/access.log*')):
        name = os.path.basename(path)
        if not pattern.fullmatch(name): continue
        try:
            with opened(name) as source: files.append({'name':name, **info(os.fstat(source.fileno()))})
        except OSError: errors += 1
    result = {'files':files, 'errors':errors}
else:
    with opened(request['name']) as source:
        before = info(os.fstat(source.fileno()))
        if (before['dev'], before['ino']) != (request['dev'], request['ino']): raise ValueError('file identity changed')
        length = int(request['length'])
        if length < 0 or before['size'] < length: raise ValueError('file shortened')
        if request['op'] == 'chunk':
            offset = int(request['offset']); count = int(request['count'])
            if offset < 0 or count < 0 or count > 524288 or offset+count > length: raise ValueError('invalid range')
            source.seek(offset); data = source.read(count)
            if len(data) != count: raise ValueError('short read')
            result = {'data':base64.b64encode(data).decode(), 'sha256':hashlib.sha256(data).hexdigest()}
        elif request['op'] == 'digest':
            sha = hashlib.sha256(); remaining = length
            while remaining:
                part = source.read(min(1024*1024, remaining))
                if not part: raise ValueError('short read')
                sha.update(part); remaining -= len(part)
            result = {'sha256':sha.hexdigest()}
        else: raise ValueError('invalid operation')
        after = info(os.fstat(source.fileno()))
        path_after = info(os.stat(root+'/'+request['name'], follow_symlinks=False))
        if (after['dev'],after['ino']) != (path_after['dev'],path_after['ino']) or after['size'] < length:
            raise ValueError('file rotated or truncated')
        if request.get('immutable') and (before != after or after != path_after):
            raise ValueError('archive changed during read')
print('ENVSCOPE_KONG_FILE\t'+json.dumps(result))
