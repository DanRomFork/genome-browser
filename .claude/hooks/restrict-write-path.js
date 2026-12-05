#!/usr/bin/env node
'use strict';

const path = require('path');

// Per-role write scope. Enforced as a PreToolUse hook on Edit/Write so dev
// can't touch tests and qa can't touch production code, regardless of instructions.
// Neither role may change the agent setup (.claude/**, CLAUDE.md). Only Edit/Write
// are covered; code-reviewer checks files created through the shell.
const TEST_PATHS = ['**/src/test/**', '**/test/**', '**/spec/**', '**/*.test.*', '**/*.spec.*'];
const RULES = {
  dev: {
    deny: [...TEST_PATHS, '.claude/**', 'CLAUDE.md'],
    allow: [],
  },
  qa: {
    deny: ['.claude/**', 'CLAUDE.md'],
    allow: TEST_PATHS,
  },
};

function globToRegex(glob) {
  let re = '';
  for (let i = 0; i < glob.length; i++) {
    const c = glob[i];
    if (c === '*' && glob[i + 1] === '*') {
      i++;
      if (glob[i + 1] === '/') {
        i++;
        re += '(?:.*/)?';
      } else {
        re += '.*';
      }
    } else if (c === '*') {
      re += '[^/]*';
    } else if ('.+^${}()|[]\\'.includes(c)) {
      re += '\\' + c;
    } else {
      re += c;
    }
  }
  return new RegExp('^' + re + '$');
}

function main() {
  const role = process.argv[2];
  const rules = RULES[role];
  if (!rules) {
    process.exit(0); // unknown role: don't block
  }

  let raw = '';
  process.stdin.on('data', (chunk) => { raw += chunk; });
  process.stdin.on('end', () => {
    let payload;
    try {
      payload = JSON.parse(raw);
    } catch {
      process.exit(0); // can't parse payload: fail open
    }

    const filePath = payload && payload.tool_input && payload.tool_input.file_path;
    if (!filePath) {
      process.exit(0);
    }

    const cwd = (payload && payload.cwd) || process.cwd();
    const rel = path.relative(cwd, filePath).split(path.sep).join('/');

    const denyRe = rules.deny.map(globToRegex);
    const allowRe = rules.allow.map(globToRegex);

    if (denyRe.some((re) => re.test(rel))) {
      console.error(`[${role}] blocked: "${rel}" is out of scope for this role (denied path).`);
      process.exit(2);
    }
    if (allowRe.length > 0 && !allowRe.some((re) => re.test(rel))) {
      console.error(`[${role}] blocked: "${rel}" is out of scope for this role (not in allowed paths).`);
      process.exit(2);
    }
    process.exit(0);
  });
}

main();
