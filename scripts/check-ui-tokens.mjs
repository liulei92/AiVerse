#!/usr/bin/env node
/**
 * 菜单浮层 token 守卫。
 *
 * 项目口径：下拉菜单统一走 `core/ui/AppMenu.kt` 的 `AppDropdownMenu` / `AppMenuItem`，
 * 容器圆角、底色、阴影、描边由 `LocalUIDensityTokens` 与主题色推导，不再直接调 M3 默认值。
 *
 * 本脚本拦两类回退：
 *   1. 直接调用 M3 `DropdownMenu` / `ExposedDropdownMenu` 且未显式传 `shape`；
 *   2. `HorizontalDivider()` 未指定 `color`（分隔线跟随菜单时统一用 `outlineVariant`）。
 *
 * P2 文件（表单类下拉跟随 TextField、暂不迁移）走白名单，名单只减不增；
 * 新增豁免必须在 PR 里说明理由。
 *
 * 用法：node scripts/check-ui-tokens.mjs
 * 退出码：0 通过；1 有裸调用。
 */

import { readFileSync, readdirSync, statSync } from 'node:fs';
import { dirname, join, relative } from 'node:path';
import { fileURLToPath } from 'node:url';

const root = join(dirname(fileURLToPath(import.meta.url)), '..');
const SOURCE_ROOT = 'app/src/main/java';

/** 未迁移的 P2 文件白名单（只减不增）：Git / 远程表单下拉已全部收口，名单清空。 */
const ALLOWLIST = [];

const MENU_CALL = /(?<![A-Za-z0-9_])(DropdownMenu|ExposedDropdownMenu)\(/g;
const APP_MENU_CALL = /(?<![A-Za-z0-9_])(?<!fun )AppDropdownMenu\(/g;
const DIVIDER_CALL = /(?<![A-Za-z0-9_])HorizontalDivider\(/g;

function walk(dir, out) {
  for (const name of readdirSync(dir)) {
    const full = join(dir, name);
    if (statSync(full).isDirectory()) walk(full, out);
    else if (name.endsWith('.kt')) out.push(full);
  }
}

/** 从 start 处的左括号开始，返回括号平衡的代码块文本。 */
function balancedBlock(source, start) {
  let depth = 0;
  for (let i = start; i < source.length; i += 1) {
    if (source[i] === '(') depth += 1;
    else if (source[i] === ')') {
      depth -= 1;
      if (depth === 0) return source.slice(start, i + 1);
    }
  }
  return source.slice(start);
}

function lineOf(source, index) {
  return source.slice(0, index).split('\n').length;
}

/**
 * 判断调用块里是否有指定命名参数，且该参数位于顶层参数区：
 * 括号深度为 1、大括号深度为 0。嵌套 lambda 或子调用里的同名参数不算，
 * 避免 `Surface(shape = ...)` 或表达式的 `DropdownMenuItem(shape = ...)` 让裸调用蒙混过关。
 */
function hasTopLevelArg(block, name) {
  let paren = 0;
  let brace = 0;
  const needle = `${name} =`;
  for (let i = 0; i < block.length; i += 1) {
    const c = block[i];
    if (c === '(') paren += 1;
    else if (c === ')') paren -= 1;
    else if (c === '{') brace += 1;
    else if (c === '}') brace -= 1;
    else if (paren === 1 && brace === 0 && block.startsWith(needle, i)) {
      const prev = block[i - 1] ?? '';
      if (!/[A-Za-z0-9_]/.test(prev)) return true;
    }
  }
  return false;
}

function main() {
  const files = [];
  walk(join(root, SOURCE_ROOT), files);

  const problems = [];
  let appMenuCount = 0;
  const allowlistHits = new Map(ALLOWLIST.map((suffix) => [suffix, 0]));

  for (const file of files) {
    const rel = relative(join(root, SOURCE_ROOT), file).replaceAll('\\', '/');
    const allowlistedKey = ALLOWLIST.find((suffix) => rel.endsWith(suffix));
    const allowlisted = allowlistedKey !== undefined;
    if (allowlisted) allowlistHits.set(allowlistedKey, allowlistHits.get(allowlistedKey) + 1);

    const source = readFileSync(file, 'utf8');

    const appMenuCalls = [...source.matchAll(APP_MENU_CALL)].length;
    appMenuCount += appMenuCalls;
    // 分隔线只查已在用 AppMenu 的文件：其余界面的分隔线不属菜单口径，避免误报。
    const menuFile = appMenuCalls > 0 || source.includes('AppMenuItem(') || source.includes('AppMenuDivider(');

    if (!allowlisted) {
      for (const match of source.matchAll(MENU_CALL)) {
        const open = match.index + match[0].length - 1;
        const block = balancedBlock(source, open);
        if (!hasTopLevelArg(block, 'shape')) {
          problems.push(
            `${rel}:${lineOf(source, match.index)} 裸调 ${match[1]}(，改用 AppDropdownMenu（或显式传 shape）`
          );
        }
      }
    }

    if (menuFile) {
      for (const match of source.matchAll(DIVIDER_CALL)) {
        const open = match.index + match[0].length - 1;
        const block = balancedBlock(source, open);
        if (!hasTopLevelArg(block, 'color')) {
          problems.push(
            `${rel}:${lineOf(source, match.index)} HorizontalDivider() 未指定 color，改用 AppMenuDivider（或传 outlineVariant）`
          );
        }
      }
    }
  }

  for (const [suffix, hits] of allowlistHits) {
    if (hits === 0) {
      problems.push(`白名单条目未命中：${suffix}（文件已迁移、改名或删除，请更新 ALLOWLIST）`);
    }
  }

  if (appMenuCount === 0) {
    problems.push('未解析到任何 AppDropdownMenu 调用，正则可能已失效');
  }

  if (problems.length > 0) {
    console.error(`菜单浮层 token 检查未通过（${problems.length} 处）：`);
    for (const problem of problems) console.error(`\n  ${problem}`);
    process.exit(1);
  }

  console.log(
    `菜单浮层 token 检查通过：AppDropdownMenu ${appMenuCount} 处，豁免 P2 文件 ${allowlistHits.size} 个`
  );
}

main();