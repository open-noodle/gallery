"""Receives uploads, keeps headers, size, SHA-1 and the first bytes. Never stores a body."""
import hashlib
import sys
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

out = open(sys.argv[1], 'a', buffering=1)
DELAY = float(sys.argv[2]) if len(sys.argv) > 2 else 0


def say(s):
    out.write(f'{time.strftime("%H:%M:%S")} {s}\n')


class H(BaseHTTPRequestHandler):
    protocol_version = 'HTTP/1.1'

    def log_message(self, *a):
        pass

    def body(self):
        h, total, first = hashlib.sha1(), 0, b''
        if self.headers.get('Transfer-Encoding', '').lower() == 'chunked':
            while True:
                size = int(self.rfile.readline().split(b';')[0], 16)
                b = self.rfile.read(size)
                self.rfile.readline()
                if size == 0:
                    break
                h.update(b)
                total += size
                first = (first + b)[:12]
        else:
            left = int(self.headers.get('Content-Length') or 0)
            while left:
                b = self.rfile.read(min(left, 1 << 16))
                if not b:
                    break
                left -= len(b)
                h.update(b)
                total += len(b)
                first = (first + b)[:12]
        return total, h.hexdigest(), first

    def answer(self, code, headers=()):
        self.send_response(code)
        for k, v in headers:
            self.send_header(k, v)
        self.send_header('Content-Length', '0')
        self.end_headers()

    def do_OPTIONS(self):
        say(f'OPTIONS {self.path} {dict(self.headers)}')
        self.answer(501)

    def do_GET(self):
        say(f'GET {self.path}')
        self.answer(200)

    do_HEAD = do_GET

    def do_POST(self):
        if self.path == '/log':
            b = self.rfile.read(int(self.headers.get('Content-Length') or 0))
            say('LOG ' + b.decode(errors='replace'))
            return self.answer(200)
        total, sha, first = self.body()
        if self.path.startswith('/raw'):
            say(f'RAW {self.path} {total} bytes sha1 {sha[:12]} starts {first!r} headers {dict(self.headers)}')
        else:
            say(f'POST {self.path} {total}')
        time.sleep(DELAY)
        self.answer(201, [('x-gallery-asset-id', 'spike-' + sha[:8]), ('x-gallery-status', 'created')])

    do_PUT = do_POST


ThreadingHTTPServer(('0.0.0.0', 8899), H).serve_forever()
