"""Disposable pair fixture. Lose the first response only after Spring commits the notice."""

from http.client import HTTPConnection
from http.server import BaseHTTPRequestHandler, HTTPServer


RECEIVER = "/api/v1/ai/order-notifications"


class SpringCallback(BaseHTTPRequestHandler):
    def do_POST(self):
        if self.path not in {RECEIVER, "/api/v1/ai/files/upload", "/api/v1/ai/tools/execute"}:
            self.send_error(404)
            return
        payload = self.rfile.read(int(self.headers["Content-Length"]))
        headers = {k: v for k, v in self.headers.items() if k.lower() not in {"host", "connection", "accept-encoding"}}
        spring = HTTPConnection("spring", 8080, timeout=30)
        try:
            spring.request("POST", self.path, payload, headers)
            response = spring.getresponse()
            body = response.read()
        finally:
            spring.close()
        if self.path == RECEIVER and response.status == 200 and not self.server.dropped:
            self.server.dropped = True
            self.log_message("Closing the connection after Spring accepted the order notification")
            self.close_connection = True
            return
        self.send_response(response.status)
        self.send_header("Content-Type", response.getheader("Content-Type", "application/json"))
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)


if __name__ == "__main__":
    with HTTPServer(("0.0.0.0", 8090), SpringCallback) as server:
        server.dropped = False
        server.serve_forever()
