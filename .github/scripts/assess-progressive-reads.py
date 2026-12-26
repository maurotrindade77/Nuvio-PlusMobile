"""Local range experiment. Models two 16 MiB blocks, not a device energy test.

The server accepts loopback traffic only. A single sequential consumer cancels
the outstanding request(s) after either 1 MiB or the entire 32 MiB resource.
"""
import concurrent.futures
import http.client
import http.server
import json
import statistics
import threading
import time

MIB = 1024 * 1024
BLOCK = 16 * MIB
STEP = 64 * 1024
PAYLOAD = bytes(STEP)


class Server(http.server.ThreadingHTTPServer):
    daemon_threads = False

    def __init__(self):
        super().__init__(("127.0.0.1", 0), Handler)
        self.lock = threading.Lock()
        self.sent = self.active = self.peak = self.calls = 0


class Handler(http.server.BaseHTTPRequestHandler):
    def log_message(self, *_):
        pass

    def do_GET(self):
        lo, hi = map(int, self.headers["Range"].removeprefix("bytes=").split("-"))
        server = self.server
        with server.lock:
            server.calls += 1
            server.active += 1
            server.peak = max(server.active, server.peak)
        try:
            time.sleep(0.025)
            self.send_response(206)
            self.send_header("Content-Range", f"bytes {lo}-{hi}/{2 * BLOCK}")
            self.send_header("Content-Length", str(hi - lo + 1))
            self.end_headers()
            for _ in range(lo, hi + 1, STEP):
                # Independent 16 MiB/s ceilings deliberately favor parallel reading.
                time.sleep(STEP / (16 * MIB))
                self.wfile.write(PAYLOAD)
                with server.lock:
                    server.sent += STEP
        except (BrokenPipeError, ConnectionResetError):
            pass
        finally:
            with server.lock:
                server.active -= 1


def run(lanes, wanted):
    stop = threading.Event()
    server = Server()
    serving = threading.Thread(target=server.serve_forever, args=(0.01,))
    serving.start()
    started = time.monotonic()
    usable = threading.Event()
    result = {}

    def read(lane):
        conn = http.client.HTTPConnection(*server.server_address, timeout=10)
        lo, hi = lane * BLOCK, (lane + 1) * BLOCK - 1 if lanes == 2 else 2 * BLOCK - 1
        try:
            conn.request("GET", "/local", headers={"Range": f"bytes={lo}-{hi}"})
            response = conn.getresponse()
            assert response.status == 206 and response.length == hi + 1 - lo
            received = 0
            while not stop.is_set() and received <= hi - lo:
                assert len(response.read(STEP)) == STEP
                received += STEP
                if lane == 0 and received == MIB:
                    result["first_mib_ms"] = 1000 * (time.monotonic() - started)
                    if wanted == MIB:
                        stop.set()
                    usable.set()
            response.close()
            return received
        finally:
            conn.close()

    try:
        with concurrent.futures.ThreadPoolExecutor(max_workers=lanes) as workers:
            jobs = [workers.submit(read, lane) for lane in range(lanes)]
            assert usable.wait(10)
            received = sum(job.result(timeout=10) for job in jobs)
            assert received >= wanted
            result["elapsed_ms"] = 1000 * (time.monotonic() - started)
    finally:
        server.shutdown()
        serving.join()
        server.server_close()
    assert server.calls == lanes
    return dict(result, calls=server.calls, peak=server.peak, sent_bytes=server.sent,
                extra_bytes=server.sent - wanted)


if __name__ == "__main__":
    output = []
    for wanted in (MIB, 2 * BLOCK):
        series = {1: [], 2: []}
        for order in ((1, 2), (2, 1), (1, 2)):
            for lane in order:
                series[lane].append(run(lane, wanted))
        for lane, samples in series.items():
            summary = {k: round(statistics.median(t[k] for t in samples), 1) for k in samples[0]}
            output.append(dict(used_bytes=wanted, lanes=lane, median=summary, samples=samples))
    print(json.dumps(output, indent=2))
