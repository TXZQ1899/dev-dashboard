"""Keep one topology index in a private Node worker between queries."""
import json
import os
import select
import subprocess
import threading
import time


class TopologyWorker:
    def __init__(self):
        self.lock = threading.Lock()
        self.process = None

    def query(self, command, *, cwd, timeout):
        deadline = time.monotonic() + timeout
        if not self.lock.acquire(timeout=timeout):
            raise subprocess.TimeoutExpired(command, timeout)
        try:
            if self.process is None or self.process.poll() is not None:
                self._close()
                self.process = subprocess.Popen(
                    [*command[:2], '--worker'], cwd=cwd, stdin=subprocess.PIPE,
                    stdout=subprocess.PIPE, stderr=subprocess.DEVNULL,
                )
            proc = self.process
            proc.stdin.write(json.dumps(command[2:]).encode() + b'\n')
            proc.stdin.flush()
            parts = []
            while True:
                remaining = deadline - time.monotonic()
                if remaining <= 0 or not select.select([proc.stdout], [], [], remaining)[0]:
                    raise subprocess.TimeoutExpired(command, timeout)
                chunk = os.read(proc.stdout.fileno(), 65536)
                if not chunk:
                    raise OSError('topology worker closed the response')
                parts.append(chunk)
                if chunk.endswith(b'\n'):
                    break
            reply = json.loads(b''.join(parts))
            if 'error' in reply:
                return subprocess.CompletedProcess(command, 1, '', reply['error'])
            return subprocess.CompletedProcess(command, 0, json.dumps(reply['result']), '')
        except (OSError, ValueError, KeyError, subprocess.TimeoutExpired):
            self._close()
            raise
        finally:
            self.lock.release()

    def _close(self):
        if self.process is not None:
            if self.process.poll() is None:
                self.process.kill()
            self.process.wait()
            try:
                self.process.stdin.close()
            except BrokenPipeError:
                pass
            self.process.stdout.close()
            self.process = None
