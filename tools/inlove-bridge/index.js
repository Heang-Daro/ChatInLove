#!/usr/bin/env node
import fs from 'node:fs/promises';
import path from 'node:path';
import os from 'node:os';
import { execFile } from 'node:child_process';
import { promisify } from 'node:util';
import readline from 'node:readline/promises';
import { stdin as input, stdout as output } from 'node:process';

const execFileAsync = promisify(execFile);

const args = process.argv.slice(2);
const apiArgIdx = args.indexOf('--api');
const API_BASE = (
  (apiArgIdx !== -1 && args[apiArgIdx + 1]) ||
  process.env.CHATINLOVE_API_URL ||
  'http://localhost:2026'
).replace(/\/+$/, '');
const AUTO_APPROVE = args.includes('--auto-approve');
const WORKSPACE_ROOT = path.resolve(process.cwd());

const BLOCKED_SEGMENTS = new Set(['.git', 'node_modules', '.env']);
const BLOCKED_FILES = new Set(['.env', '.env.local', '.env.production', 'id_rsa', 'id_ed25519']);

function resolveSafePath(relPath = '.') {
  const cleaned = (relPath || '.').trim();
  const target = path.resolve(WORKSPACE_ROOT, cleaned);
  if (target !== WORKSPACE_ROOT && !target.startsWith(WORKSPACE_ROOT + path.sep)) {
    throw new Error(`Access denied: path escapes workspace (${relPath})`);
  }
  const rel = path.relative(WORKSPACE_ROOT, target);
  const parts = rel.split(path.sep).filter(Boolean);
  for (const part of parts) {
    if (BLOCKED_SEGMENTS.has(part) || BLOCKED_FILES.has(part) || part.endsWith('.pem') || part.endsWith('.key')) {
      throw new Error(`Access denied to protected path: ${part}`);
    }
  }
  return target;
}

async function confirmWrite(action, relPath) {
  if (AUTO_APPROVE) return true;
  const rl = readline.createInterface({ input, output });
  try {
    const answer = await rl.question(`\n[InLove Bridge] Allow ${action} on "${relPath}"? (y/N): `);
    return answer.trim().toLowerCase() === 'y' || answer.trim().toLowerCase() === 'yes';
  } finally {
    rl.close();
  }
}

async function handleCommand(cmd) {
  const { action, path: targetPath, content, patch } = cmd;
  switch (action) {
    case 'list_dir': {
      const dir = resolveSafePath(targetPath || '.');
      const entries = await fs.readdir(dir, { withFileTypes: true });
      return entries
        .filter((e) => !BLOCKED_SEGMENTS.has(e.name))
        .slice(0, 200)
        .map((e) => ({ name: e.name, type: e.isDirectory() ? 'dir' : 'file' }));
    }
    case 'read_file': {
      if (!targetPath) throw new Error('path is required');
      const file = resolveSafePath(targetPath);
      const stat = await fs.stat(file);
      if (stat.size > 512 * 1024) {
        throw new Error(`File too large (${stat.size} bytes; max 512KB)`);
      }
      return await fs.readFile(file, 'utf8');
    }
    case 'write_file': {
      if (!targetPath) throw new Error('path is required');
      if (typeof content !== 'string') throw new Error('content is required');
      const file = resolveSafePath(targetPath);
      const approved = await confirmWrite('write_file', targetPath);
      if (!approved) throw new Error('User declined write_file');
      await fs.mkdir(path.dirname(file), { recursive: true });
      await fs.writeFile(file, content, 'utf8');
      return { written: true, path: targetPath, bytes: Buffer.byteLength(content, 'utf8') };
    }
    case 'apply_patch': {
      if (!targetPath || typeof patch !== 'string') {
        throw new Error('path and patch (JSON {target, replacement}) are required');
      }
      const file = resolveSafePath(targetPath);
      const { target, replacement } = JSON.parse(patch);
      if (typeof target !== 'string' || typeof replacement !== 'string') {
        throw new Error('patch must be JSON with string fields "target" and "replacement"');
      }
      const existing = await fs.readFile(file, 'utf8');
      if (!existing.includes(target)) {
        throw new Error('Target snippet not found in file');
      }
      const approved = await confirmWrite('apply_patch', targetPath);
      if (!approved) throw new Error('User declined apply_patch');
      const updated = existing.replace(target, replacement);
      await fs.writeFile(file, updated, 'utf8');
      return { patched: true, path: targetPath };
    }
    case 'git_status': {
      const { stdout } = await execFileAsync('git', ['status', '--short'], { cwd: WORKSPACE_ROOT });
      return stdout;
    }
    case 'git_diff': {
      const gitArgs = targetPath ? ['diff', '--', path.relative(WORKSPACE_ROOT, resolveSafePath(targetPath))] : ['diff'];
      const { stdout } = await execFileAsync('git', gitArgs, { cwd: WORKSPACE_ROOT, maxBuffer: 1024 * 1024 });
      return stdout.slice(0, 64000);
    }
    default:
      throw new Error(`Unsupported action: ${action}`);
  }
}

async function main() {
  console.log(`Connecting workspace: ${WORKSPACE_ROOT}`);
  console.log(`Backend: ${API_BASE}`);

  const pairRes = await fetch(`${API_BASE}/api/code-bridge/pair`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({
      deviceName: os.hostname(),
      workspaceName: path.basename(WORKSPACE_ROOT) || WORKSPACE_ROOT,
    }),
  });

  if (!pairRes.ok) {
    console.error(`Failed to initialize pairing (${pairRes.status}): ${await pairRes.text()}`);
    process.exit(1);
  }

  const { bridgeId, pairingCode, bridgeToken, expiresAt } = await pairRes.json();
  console.log('\n==================================================');
  console.log(`  Pairing Code: ${pairingCode}`);
  console.log(`  Expires At:   ${expiresAt}`);
  console.log('  Send `/pair ' + pairingCode + '` to In Love Assistance in chat!');
  console.log('==================================================\n');

  while (true) {
    try {
      const pollRes = await fetch(`${API_BASE}/api/code-bridge/poll?timeoutSeconds=15`, {
        headers: { 'X-Bridge-Token': bridgeToken },
      });
      if (pollRes.status === 401 || pollRes.status === 403) {
        console.error(`Bridge ${bridgeId} revoked or unauthorized (${pollRes.status}). Exiting.`);
        process.exit(1);
      }
      if (!pollRes.ok) {
        await new Promise((r) => setTimeout(r, 3000));
        continue;
      }
      const { commands = [] } = await pollRes.json();
      for (const cmd of commands) {
        console.log(`[Exec] ${cmd.action} ${cmd.path || ''}`);
        let payload;
        try {
          const out = await handleCommand(cmd);
          payload = { ok: true, output: out, error: null };
        } catch (err) {
          payload = { ok: false, output: null, error: err?.message || String(err) };
        }
        await fetch(`${API_BASE}/api/code-bridge/commands/${cmd.commandId}/result`, {
          method: 'POST',
          headers: {
            'Content-Type': 'application/json',
            'X-Bridge-Token': bridgeToken,
          },
          body: JSON.stringify(payload),
        });
      }
    } catch (err) {
      console.warn(`[Poll] Error: ${err?.message || err}`);
      await new Promise((r) => setTimeout(r, 3000));
    }
  }
}

main();
