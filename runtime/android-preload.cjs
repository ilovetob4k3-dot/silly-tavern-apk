'use strict';
// Loaded with `node --require` before SillyTavern starts.
//
// The bundled Node.js is the Termux build, whose child_process uses
// /data/data/com.termux/files/usr/bin/sh whenever `shell: true` is requested
// (exec, execSync, spawn with shell, ...). That path does not exist inside this
// app, so every shell spawn is redirected to the system shell instead.
const childProcess = require('node:child_process');
const { syncBuiltinESMExports } = require('node:module');

const SHELL = process.env.TAVERNDROID_SHELL || '/system/bin/sh';

// 记下进程号，app 下次启动时能清理掉意外残留的服务器进程。
if (process.env.JIUGUAN_PID_FILE) {
    try {
        require('node:fs').writeFileSync(process.env.JIUGUAN_PID_FILE, String(process.pid));
    } catch {
        // 写不了也不影响运行
    }
    // 只记服务器自己：它再启动的 node 子进程（比如插件）不要覆盖这个文件
    delete process.env.JIUGUAN_PID_FILE;
}

function withShell(options, defaultShell) {
    if (options === null || typeof options !== 'object') {
        return defaultShell ? { shell: SHELL } : options;
    }
    if (options.shell === true || (defaultShell && options.shell === undefined)) {
        return { ...options, shell: SHELL };
    }
    return options;
}

// exec/execSync always run through a shell; spawn/execFile only when asked.
const original = {};
for (const name of ['exec', 'execSync', 'execFile', 'execFileSync', 'spawn', 'spawnSync']) {
    original[name] = childProcess[name];
}

childProcess.exec = function exec(command, options, callback) {
    if (typeof options === 'function') {
        return original.exec.call(this, command, withShell(undefined, true), options);
    }
    return original.exec.call(this, command, withShell(options, true), callback);
};

childProcess.execSync = function execSync(command, options) {
    return original.execSync.call(this, command, withShell(options, true));
};

// The bundled git is also a Termux build: it needs the GIT_* variables the app
// sets (GIT_EXEC_PATH for git-remote-https, GIT_SSL_CAINFO for certificates, ...),
// or it looks under /data/data/com.termux and every clone and pull fails.
// simple-git 4 (SillyTavern 1.20+) strips every GIT_* variable from the env it
// hands to git. Put back the values the app started Node with, for git only.
const GIT_ENV = {};
for (const [key, value] of Object.entries(process.env)) {
    if (key.startsWith('GIT_') && value) GIT_ENV[key] = value;
}

function isGit(file) {
    return typeof file === 'string' && require('node:path').basename(file) === 'git';
}

function withGitEnv(file, options) {
    if (!isGit(file) || options.env === null || typeof options.env !== 'object') return options;
    const missing = Object.keys(GIT_ENV).filter((key) => options.env[key] === undefined);
    if (missing.length === 0) return options;
    const env = { ...options.env };
    for (const key of missing) env[key] = GIT_ENV[key];
    return { ...options, env };
}

// (file, args?, options?, ...rest): the options object is the first plain object after the file.
function patchOptionsArg(fnName) {
    childProcess[fnName] = function (file, ...rest) {
        for (let i = 0; i < rest.length; i++) {
            const arg = rest[i];
            if (arg !== null && typeof arg === 'object' && !Array.isArray(arg)) {
                rest[i] = withGitEnv(file, withShell(arg, false));
                break;
            }
        }
        return original[fnName].call(this, file, ...rest);
    };
}
['execFile', 'execFileSync', 'spawn', 'spawnSync'].forEach(patchOptionsArg);

syncBuiltinESMExports();

// ------------------------------------------------------------------ local login
// SillyTavern listens on 127.0.0.1, which every app on the phone can reach, and its own basic auth
// only works when it listens on the network (listen: true), which also changes its request filter.
// So in local mode the app passes its login here, and every request and upgrade to SillyTavern's
// port must carry it. The app's WebViews answer the challenge themselves; Chrome on the phone asks
// the person (App settings shows the user name and password). Other ports are left alone.
const LOGIN = process.env.JIUGUAN_BASIC_AUTH;
const LOGIN_PORT = Number(process.env.JIUGUAN_AUTH_PORT);
// The app's WebView answers only this realm (it names the app's own server), so a local server
// with its own basic auth never gets the login. Quotes and backslashes cannot appear in it.
const LOGIN_REALM = String(process.env.JIUGUAN_AUTH_REALM || 'SillyTavern (Jiuguan)').replace(/["\\\r\n]/g, '');
delete process.env.JIUGUAN_BASIC_AUTH; // not for SillyTavern, its plugins or anything they start
delete process.env.JIUGUAN_AUTH_PORT;
delete process.env.JIUGUAN_AUTH_REALM;

if (LOGIN && LOGIN_PORT > 0) {
    const crypto = require('node:crypto');
    const digest = (value) => crypto.createHash('sha256').update(value).digest();
    const expected = digest(LOGIN);

    const hasLogin = (req) => {
        const header = req && req.headers && req.headers.authorization;
        const match = typeof header === 'string' && /^Basic\s+([A-Za-z0-9+/=]+)\s*$/i.exec(header);
        if (!match) return false;
        return crypto.timingSafeEqual(digest(Buffer.from(match[1], 'base64').toString('utf8')), expected);
    };
    const guarded = (server) => {
        const address = typeof server.address === 'function' ? server.address() : null;
        return !!address && typeof address === 'object' && address.port === LOGIN_PORT;
    };
    const CHALLENGE = `Basic realm="${LOGIN_REALM}", charset="UTF-8"`;
    const refuse = (res) => {
        res.statusCode = 401;
        res.setHeader('WWW-Authenticate', CHALLENGE);
        res.setHeader('Content-Type', 'text/plain; charset=utf-8');
        res.setHeader('Connection', 'close');
        res.end('Log in with the user name and password shown in the Jiuguan app: App settings (酒馆 App 设置) → 高级.\n');
    };
    const refuseSocket = (socket) => {
        try {
            socket.end(`HTTP/1.1 401 Unauthorized\r\nWWW-Authenticate: ${CHALLENGE}\r\nConnection: close\r\nContent-Length: 0\r\n\r\n`);
        } catch {
            socket.destroy();
        }
    };

    // On the prototype, so it covers every way a server is made (createServer, app.listen, new
    // Server) and every listener, however it was added.
    const REQUESTS = new Set(['request', 'checkContinue', 'checkExpectation']);
    const SOCKETS = new Set(['upgrade', 'connect']);
    for (const mod of [require('node:http'), require('node:https')]) {
        const emit = mod.Server.prototype.emit;
        mod.Server.prototype.emit = function (event, ...args) {
            if (REQUESTS.has(event) && guarded(this) && !hasLogin(args[0])) {
                refuse(args[1]);
                return true;
            }
            if (SOCKETS.has(event) && guarded(this) && !hasLogin(args[0])) {
                refuseSocket(args[1]);
                return true;
            }
            return emit.call(this, event, ...args);
        };
    }
}
