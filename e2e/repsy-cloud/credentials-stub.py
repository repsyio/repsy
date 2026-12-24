# Copyright 2026 the original author or authors.
#
# Licensed under the Apache License, Version 2.0 (the "License");
# you may not use this file except in compliance with the License.
# You may obtain a copy of the License at
#
#      https://www.apache.org/licenses/LICENSE-2.0
#
# Unless required by applicable law or agreed to in writing, software
# distributed under the License is distributed on an "AS IS" BASIS,
# WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
# See the License for the specific language governing permissions and
# limitations under the License.

"""RPS-2954: a stand-in for POST /api/storage/credentials of Repsy Cloud (RPS-2968) in the encrypted e2e stack.

Answers the MinIO user of the account prefix as the short-lived key, in the shape of repsy-mono's
StorageCredentialResponse. The mode file (STUB_MODE_FILE) holds "rw" (the default) or "ro"; with "ro" the
stub answers the read-only user and readOnly: true, as Repsy Cloud does for an account over its disk
limit. The specs write it with `docker exec`. Only the made-up link token of the stack is accepted.
"""

import json
import os
from datetime import datetime, timedelta, timezone
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

TOKEN = os.environ["STUB_LINK_TOKEN"]
LIFETIME = int(os.environ.get("STUB_KEY_LIFETIME_SECONDS", "75"))
MODE_FILE = os.environ["STUB_MODE_FILE"]


def mode():
    try:
        with open(MODE_FILE, encoding="utf-8") as handle:
            return handle.read().strip() or "rw"
    except FileNotFoundError:
        return "rw"


class Handler(BaseHTTPRequestHandler):
    def do_GET(self):  # noqa: N802 (the name http.server calls)
        if self.path == "/health":
            self.answer(200, {"mode": mode()})
            return
        self.send_error(404)

    def do_POST(self):  # noqa: N802
        if self.path != "/api/storage/credentials":
            self.send_error(404)
            return
        if self.headers.get("Authorization") != "Bearer " + TOKEN:
            self.answer(401, {"status": 401, "code": "accessNotAllowed"})
            return
        read_only = mode() == "ro"
        kind = "RO" if read_only else "RW"
        expires = datetime.now(timezone.utc) + timedelta(seconds=LIFETIME)
        self.answer(
            200,
            {
                "endpoint": os.environ["STUB_S3_ENDPOINT"],
                "region": "us-east-1",
                "bucket": os.environ["STUB_BUCKET"],
                "prefix": os.environ["STUB_PREFIX"],
                "keyId": os.environ["STUB_" + kind + "_KEY_ID"],
                "applicationKey": os.environ["STUB_" + kind + "_APPLICATION_KEY"],
                "expiresAt": expires.strftime("%Y-%m-%dT%H:%M:%SZ"),
                "readOnly": read_only,
            },
        )

    def answer(self, status, payload):
        body = json.dumps(payload).encode()
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def log_message(self, fmt, *args):
        # One line per call, without the Authorization header: the log shows when Repsy asked for a key.
        print("cloud-stub: " + (fmt % args), flush=True)


ThreadingHTTPServer(("0.0.0.0", 8000), Handler).serve_forever()
