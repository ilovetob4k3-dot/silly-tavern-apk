"""runtime/android-preload.cjs: SillyTavern's port asks for the app's login in local mode.

SillyTavern listens on 127.0.0.1, which every app on the phone can reach, and its own basic auth
only works when it listens on the network. So in local mode the app starts Node with
JIUGUAN_BASIC_AUTH (user:password) and JIUGUAN_AUTH_PORT, and the preload refuses any request or
upgrade to that port without those credentials. The app's WebViews answer the challenge; Chrome
on the phone asks the person.
"""
import json
import os
import shutil
import socket
import subprocess
import tempfile
import textwrap
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
PRELOAD = ROOT / "runtime" / "android-preload.cjs"
NODE = shutil.which("node")

CLIENT = r"""
import http from 'node:http';
import net from 'node:net';

export function get(port, auth, path = '/') {
    return new Promise((resolve, reject) => {
        const headers = auth === undefined ? {} : { Authorization: auth };
        const req = http.request({ host: '127.0.0.1', port, path, headers, agent: false }, (res) => {
            let body = '';
            res.on('data', (c) => (body += c));
            res.on('end', () => resolve({ status: res.statusCode, auth: res.headers['www-authenticate'] || null, body }));
        });
        req.on('error', reject);
        req.end();
    });
}

export function upgrade(port, auth) {
    return new Promise((resolve) => {
        const sock = net.connect(port, '127.0.0.1', () => {
            sock.write('GET /ws HTTP/1.1\r\nHost: 127.0.0.1\r\nConnection: Upgrade\r\nUpgrade: websocket\r\n' +
                (auth ? `Authorization: ${auth}\r\n` : '') + '\r\n');
        });
        let data = '';
        sock.on('data', (c) => (data += c));
        sock.on('close', () => resolve(data.split('\r\n')[0]));
        sock.on('error', () => {});
        setTimeout(() => sock.destroy(), 2000);
    });
}

export const basic = (s) => 'Basic ' + Buffer.from(s).toString('base64');
"""


def free_port() -> int:
    with socket.socket() as s:
        s.bind(("127.0.0.1", 0))
        return s.getsockname()[1]


@unittest.skipUnless(NODE, "node is not installed")
class PreloadLocalAuthTest(unittest.TestCase):
    def setUp(self):
        self.tmp = Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, self.tmp)
        (self.tmp / "client.mjs").write_text(CLIENT)
        self.port = free_port()
        self.other = free_port()

    def run_node(self, source, auth_env=True):
        script = self.tmp / "case.mjs"
        script.write_text(textwrap.dedent(source))
        env = {"PATH": os.environ.get("PATH", ""), "ST_PORT": str(self.port), "OTHER_PORT": str(self.other)}
        if auth_env:
            env.update({"JIUGUAN_BASIC_AUTH": "tavern:s3cret:with:colons", "JIUGUAN_AUTH_PORT": str(self.port),
                        "JIUGUAN_AUTH_REALM": f"SillyTavern (Jiuguan) 127.0.0.1:{self.port}"})
        result = subprocess.run([NODE, "--require", str(PRELOAD), str(script)],
                                capture_output=True, text=True, env=env, timeout=30, cwd=self.tmp)
        self.assertEqual(result.returncode, 0, result.stderr)
        return json.loads(result.stdout)

    SERVER = """
        import http from 'node:http';
        import { createServer } from 'node:http';
        import { get, upgrade, basic } from './client.mjs';
        const st = createServer((req, res) => res.end('sillytavern'));     // SillyTavern's shape
        st.on('upgrade', (req, sock) => { sock.end('HTTP/1.1 101 Switching Protocols\\r\\n\\r\\n'); });
        const other = new http.Server((req, res) => res.end('other'));     // e.g. a plugin's own server
        await new Promise((r) => st.listen(+process.env.ST_PORT, '127.0.0.1', r));
        await new Promise((r) => other.listen(+process.env.OTHER_PORT, '127.0.0.1', r));
        const P = +process.env.ST_PORT;
    """

    def test_requests_without_the_login_are_refused_with_a_basic_challenge(self):
        out = self.run_node(self.SERVER + """
            const results = {
                none: await get(P),
                wrong: await get(P, basic('tavern:guess')),
                otherUser: await get(P, basic('admin:s3cret:with:colons')),
                bearer: await get(P, 'Bearer s3cret'),
                api: await get(P, undefined, '/csrf-token'),
            };
            process.stdout.write(JSON.stringify(results));
            process.exit(0);
        """)
        for name, r in out.items():
            self.assertEqual(r["status"], 401, name)
            self.assertNotIn("sillytavern", r["body"], name)
        # The app's WebView answers only this realm, so it must be the one the app passed in.
        self.assertEqual(out["none"]["auth"], f'Basic realm="SillyTavern (Jiuguan) 127.0.0.1:{self.port}", charset="UTF-8"')

    def test_the_apps_login_gets_through(self):
        out = self.run_node(self.SERVER + """
            const results = {
                right: await get(P, basic('tavern:s3cret:with:colons')),
                lowercase: await get(P, 'basic ' + Buffer.from('tavern:s3cret:with:colons').toString('base64')),
            };
            process.stdout.write(JSON.stringify(results));
            process.exit(0);
        """)
        self.assertEqual(out["right"], {"status": 200, "auth": None, "body": "sillytavern"})
        self.assertEqual(out["lowercase"]["status"], 200)

    def test_upgrades_need_the_login_too(self):
        out = self.run_node(self.SERVER + """
            process.stdout.write(JSON.stringify({
                without: await upgrade(P),
                with: await upgrade(P, basic('tavern:s3cret:with:colons')),
            }));
            process.exit(0);
        """)
        self.assertTrue(out["without"].startswith("HTTP/1.1 401"), out)
        self.assertEqual(out["with"], "HTTP/1.1 101 Switching Protocols")

    def test_only_sillytavern_port_is_guarded_and_the_secret_leaves_the_environment(self):
        out = self.run_node(self.SERVER + """
            const r = await get(+process.env.OTHER_PORT);
            process.stdout.write(JSON.stringify({
                other: r.status, body: r.body,
                env: [process.env.JIUGUAN_BASIC_AUTH ?? null, process.env.JIUGUAN_AUTH_PORT ?? null,
                      process.env.JIUGUAN_AUTH_REALM ?? null],
            }));
            process.exit(0);
        """)
        self.assertEqual(out, {"other": 200, "body": "other", "env": [None, None, None]})

    def test_without_the_variables_nothing_is_guarded(self):
        # LAN mode: SillyTavern's own basic auth does the job (per-user logins included).
        out = self.run_node(self.SERVER + """
            process.stdout.write(JSON.stringify(await get(P)));
            process.exit(0);
        """, auth_env=False)
        self.assertEqual(out["status"], 200)


if __name__ == "__main__":
    unittest.main()
