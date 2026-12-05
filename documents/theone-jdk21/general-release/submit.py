#!/usr/bin/python3
import re,socket,sys
if len(sys.argv)==2 and re.fullmatch(r'[A-Za-z0-9._-]{1,64}',sys.argv[1]):
    request=sys.argv[1]
elif len(sys.argv)==3 and sys.argv[1]=='--general' and len(sys.argv[2])<=3072 and '\n' not in sys.argv[2]:
    request=sys.argv[2]
else:
    raise SystemExit(2)
with socket.socket(socket.AF_UNIX,socket.SOCK_STREAM) as conn:
    conn.settimeout(7)
    conn.connect('/opt/devops-jdk21-lab/phase-three-ipc/submit.sock')
    conn.sendall((request+'\n').encode('ascii'))
    reply=conn.makefile('rb').readline(64).decode('ascii').strip()
if not re.fullmatch('[0-9a-f-]{36}',reply):
    raise SystemExit(1)
print(reply)
