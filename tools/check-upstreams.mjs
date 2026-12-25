#!/usr/bin/env node
// Shows what changed in the projects this fork follows since the versions in upstreams.json:
//   node tools/check-upstreams.mjs                    report all of them
//   node tools/check-upstreams.mjs --mark xposed      record its latest release as taken in
//   node tools/check-upstreams.mjs --mark piko v3.13.0
// Only needs git and Node. Copies are kept in .upstreams/, which git ignores.
import { execFileSync } from 'node:child_process';
import { existsSync, mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

const root = join(dirname(fileURLToPath(import.meta.url)), '..');
const stateFile = join(root, 'upstreams.json');
const state = JSON.parse(readFileSync(stateFile, 'utf8'));
const STABLE = /^v\d+\.\d+\.\d+$/;
const MAX_LINES = 60;

const run = (cwd, ...args) => execFileSync('git', ['-c', 'core.longpaths=true', '-C', cwd, ...args],
    { encoding: 'utf8', maxBuffer: 64 * 1024 * 1024, stdio: ['ignore', 'pipe', 'pipe'] }).trim();

function open(name, { url }) {
    const dir = join(root, '.upstreams', `${name}.git`);
    if (existsSync(join(dir, 'HEAD'))) {
        run(dir, 'fetch', '--quiet', '--prune', '--force', '--tags', 'origin', '+refs/heads/*:refs/heads/*');
    } else {
        mkdirSync(dirname(dir), { recursive: true });
        run(root, 'clone', '--quiet', '--bare', '--filter=blob:none', url, dir);
    }
    return dir;
}

const latest = dir => run(dir, 'tag', '--list', '--sort=-v:refname').split('\n').find(tag => STABLE.test(tag));
/** Compares the numbers in two X version names, as Constants.kt does. */
function compareX(a, b) {
    const [x, y] = [a, b].map(version => version.match(/\d+/g).map(Number));
    for (let i = 0; i < Math.max(x.length, y.length); i++) {
        const difference = (x[i] ?? 0) - (y[i] ?? 0);
        if (difference) return difference;
    }
    return 0;
}

const commit = (dir, ref) => run(dir, 'rev-parse', '--verify', `${ref}^{commit}`);

function print(title, text) {
    if (!text) return;
    const lines = text.split('\n');
    console.log(`\n${title}`);
    for (const line of lines.slice(0, MAX_LINES)) console.log(`  ${line}`);
    if (lines.length > MAX_LINES) console.log(`  ... ${lines.length - MAX_LINES} more lines`);
}

/** The X versions a piko release lists as supported. */
function xVersions(dir, ref, file) {
    try {
        return [...run(dir, 'show', `${ref}:${file}`).matchAll(/AppTarget\(version = "([^"]+)"/g)].map(match => match[1]);
    } catch {
        console.log(`  Could not read ${file} at ${ref}. It may have moved: find it and update versionsFile in upstreams.json.`);
        return [];
    }
}

function report(name, upstream) {
    const dir = open(name, upstream);
    const tag = latest(dir);
    const to = commit(dir, tag);
    console.log(`\n=== ${name}: ${upstream.why}`);
    console.log(`Taken in: ${upstream.version} (${upstream.commit.slice(0, 7)}). Latest release: ${tag} (${to.slice(0, 7)}).`);
    const changed = to !== upstream.commit;
    if (!changed) {
        console.log('Up to date.');
    } else {
        const range = `${upstream.commit}..${to}`;
        print('Commits:', run(dir, 'log', '--no-merges', '--format=%h %ad %s', '--date=short', range));
        print('Changed files that matter here:', run(dir, 'diff', '--stat=120', upstream.commit, to, '--', ...upstream.watch));
        console.log(`\nDetails: git -C .upstreams/${name}.git diff ${upstream.commit.slice(0, 7)} ${tag} -- <path>`);
    }
    if (upstream.versionsFile) {
        const constants = readFileSync(join(root, 'patches/src/main/kotlin/app/xposed/patches/twitter/Constants.kt'), 'utf8');
        const minimum = constants.match(/MIN_VERSION = "([^"]+)"/)[1];
        const listed = xVersions(dir, tag, upstream.versionsFile);
        const untested = listed.filter(version => !state.testedX.includes(version) && compareX(version, minimum) >= 0);
        console.log(`X versions in ${name} ${tag}: ${listed.join(', ') || 'unknown'}`);
        console.log(`Of those from ${minimum} on, not recorded as tested with these patches: ${untested.join(', ') || 'none'}`);
    }
    return changed;
}

function mark(name, wanted) {
    const upstream = state.upstreams[name];
    if (!upstream) throw new Error(`Unknown upstream "${name}". Use one of: ${Object.keys(state.upstreams).join(', ')}`);
    const dir = open(name, upstream);
    upstream.version = wanted ?? latest(dir);
    upstream.commit = commit(dir, upstream.version);
    writeFileSync(stateFile, JSON.stringify(state, null, 2) + '\n');
    console.log(`${name} is now recorded at ${upstream.version} (${upstream.commit.slice(0, 7)}).`);
}

try {
    const [flag, name, ref] = process.argv.slice(2);
    if (flag === '--mark') {
        mark(name, ref);
    } else if (flag) {
        throw new Error('Usage: check-upstreams.mjs [--mark <name> [tag]]');
    } else {
        const changed = Object.entries(state.upstreams).filter(([key, upstream]) => report(key, upstream)).map(([key]) => key);
        console.log(`\nUpstreams with a newer release: ${changed.join(', ') || 'none'}`);
    }
} catch (error) {
    console.error(error.stderr?.toString().trim() || error.message);
    process.exit(1);
}
