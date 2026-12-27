import fs from 'node:fs';
import path from 'node:path';
import { pathToFileURL } from 'node:url';

const ES_GLOBALS = new Set([
  'globalThis',
  'undefined',
  'NaN',
  'Infinity',
  'isFinite',
  'isNaN',
  'parseFloat',
  'parseInt',
  'decodeURI',
  'decodeURIComponent',
  'encodeURI',
  'encodeURIComponent',
  'Object',
  'Function',
  'Boolean',
  'Symbol',
  'Error',
  'AggregateError',
  'EvalError',
  'RangeError',
  'ReferenceError',
  'SyntaxError',
  'TypeError',
  'URIError',
  'Number',
  'BigInt',
  'Math',
  'Date',
  'String',
  'RegExp',
  'Array',
  'Int8Array',
  'Uint8Array',
  'Uint8ClampedArray',
  'Int16Array',
  'Uint16Array',
  'Int32Array',
  'Uint32Array',
  'Float32Array',
  'Float64Array',
  'BigInt64Array',
  'BigUint64Array',
  'Map',
  'Set',
  'WeakMap',
  'WeakSet',
  'ArrayBuffer',
  'SharedArrayBuffer',
  'Atomics',
  'DataView',
  'JSON',
  'Promise',
  'Proxy',
  'Reflect',
  'Intl',
  'WebAssembly',
  'eval',
  'structuredClone',
  'queueMicrotask',
  'atob',
  'btoa',
]);

const COMMON_RUNTIME_GLOBALS = [
  'console',
  'fetch',
  'Headers',
  'Request',
  'Response',
  'URL',
  'URLSearchParams',
  'AbortController',
  'AbortSignal',
  'TextDecoder',
  'TextEncoder',
  'setTimeout',
  'clearTimeout',
  'setInterval',
  'clearInterval',
  'performance',
  'crypto',
  'Event',
  'CustomEvent',
  'MessageChannel',
  'MessagePort',
];

const BROWSER_GLOBALS = new Set([
  ...ES_GLOBALS,
  ...COMMON_RUNTIME_GLOBALS,
  'window',
  'document',
  'navigator',
  'location',
  'history',
  'localStorage',
  'sessionStorage',
  'Worker',
  'PointerEvent',
  'MouseEvent',
  'KeyboardEvent',
  'EventTarget',
  'HTMLElement',
  'HTMLCanvasElement',
  'ImageData',
  'Blob',
  'File',
  'FileReader',
  'ReadableStream',
  'CompressionStream',
  'DecompressionStream',
  'ClipboardItem',
  'requestAnimationFrame',
  'cancelAnimationFrame',
]);

const WORKER_GLOBALS = new Set([
  ...ES_GLOBALS,
  ...COMMON_RUNTIME_GLOBALS,
  'self',
  'navigator',
  'location',
  'importScripts',
  'MessageEvent',
]);

const NODE_GLOBALS = new Set([
  ...ES_GLOBALS,
  ...COMMON_RUNTIME_GLOBALS,
  'process',
  'Buffer',
  'WebSocket',
  'require',
  '__dirname',
  '__filename',
]);

const UNIVERSAL_GLOBALS = new Set([
  ...BROWSER_GLOBALS,
  ...WORKER_GLOBALS,
  ...NODE_GLOBALS,
]);

function globalsForEnv(env) {
  switch (env) {
    case 'browser':
      return BROWSER_GLOBALS;
    case 'worker':
      return WORKER_GLOBALS;
    case 'node':
      return NODE_GLOBALS;
    case 'universal':
      return UNIVERSAL_GLOBALS;
    default:
      throw new Error('Unknown JS environment: ' + env);
  }
}

function makeScope(kind, parent, ownerNode = null) {
  const scope = {
    kind,
    parent,
    ownerNode,
    bindings: new Map(),
    get varScope() {
      if (this.kind === 'program' || this.kind === 'function') return this;
      return this.parent.varScope;
    },
  };
  return scope;
}

function addBinding(scope, name, info) {
  if (!scope.bindings.has(name)) {
    scope.bindings.set(name, { name, scope, ...info });
  }
}

function collectPatternIdentifiers(pattern, out = []) {
  if (!pattern) return out;
  switch (pattern.type) {
    case 'Identifier':
      out.push(pattern);
      break;
    case 'ObjectPattern':
      for (const prop of pattern.properties) {
        if (prop.type === 'Property') {
          collectPatternIdentifiers(prop.value, out);
        } else if (prop.type === 'RestElement') {
          collectPatternIdentifiers(prop.argument, out);
        }
      }
      break;
    case 'ArrayPattern':
      for (const elem of pattern.elements) {
        if (elem) collectPatternIdentifiers(elem, out);
      }
      break;
    case 'AssignmentPattern':
      collectPatternIdentifiers(pattern.left, out);
      break;
    case 'RestElement':
      collectPatternIdentifiers(pattern.argument, out);
      break;
    default:
      break;
  }
  return out;
}

function unwrapFunctionInit(node) {
  if (!node) return null;
  if (node.type === 'FunctionExpression' || node.type === 'ArrowFunctionExpression') {
    return node;
  }
  return null;
}

function resolveBinding(scope, name) {
  for (let cur = scope; cur; cur = cur.parent) {
    if (cur.bindings.has(name)) {
      return cur.bindings.get(name);
    }
  }
  return null;
}

function buildScopes(ast) {
  const scopeMap = new WeakMap();
  const functionBindingByNode = new Map();
  const programScope = makeScope('program', null, ast);
  scopeMap.set(ast, programScope);

  function visitNode(node, scope) {
    if (!node || typeof node !== 'object') return;
    if (Array.isArray(node)) {
      for (const item of node) visitNode(item, scope);
      return;
    }

    switch (node.type) {
      case 'Program': {
        for (const stmt of node.body) visitNode(stmt, programScope);
        return;
      }
      case 'ImportDeclaration': {
        for (const spec of node.specifiers) {
          if (spec.local && spec.local.type === 'Identifier') {
            addBinding(programScope, spec.local.name, {
              kind: 'import',
              declStart: spec.start,
              declEnd: spec.end,
              declLine: spec.loc.start.line,
              node: spec,
            });
          }
        }
        return;
      }
      case 'VariableDeclaration': {
        const targetScope = node.kind === 'var' ? scope.varScope : scope;
        for (const decl of node.declarations) {
          const fnInit = unwrapFunctionInit(decl.init);
          for (const id of collectPatternIdentifiers(decl.id)) {
            const binding = {
              kind: node.kind,
              declStart: decl.start,
              declEnd: decl.end,
              declLine: decl.loc.start.line,
              declarator: decl,
              fnBodyNode: fnInit && decl.id.type === 'Identifier' ? fnInit : null,
            };
            addBinding(targetScope, id.name, binding);
            if (binding.fnBodyNode) {
              functionBindingByNode.set(fnInit, targetScope.bindings.get(id.name));
            }
          }
          if (decl.init) visitNode(decl.init, scope);
          visitNodePatternDefaults(decl.id, scope);
        }
        return;
      }
      case 'FunctionDeclaration': {
        if (node.id && node.id.type === 'Identifier') {
          const binding = {
            kind: 'function',
            declStart: node.start,
            declEnd: node.end,
            declLine: node.loc.start.line,
            declarator: node,
            fnBodyNode: node,
          };
          addBinding(scope, node.id.name, binding);
          functionBindingByNode.set(node, scope.bindings.get(node.id.name));
        }
        const fnScope = makeScope('function', scope, node);
        scopeMap.set(node, fnScope);
        for (const p of node.params) {
          for (const id of collectPatternIdentifiers(p)) {
            addBinding(fnScope, id.name, {
              kind: 'param',
              declStart: p.start,
              declEnd: p.end,
              declLine: p.loc.start.line,
              declarator: p,
            });
          }
          visitNodePatternDefaults(p, fnScope);
        }
        visitFunctionBody(node.body, fnScope);
        return;
      }
      case 'FunctionExpression':
      case 'ArrowFunctionExpression': {
        let parentScope = scope;
        if (node.type === 'FunctionExpression' && node.id && node.id.type === 'Identifier') {
          const nameScope = makeScope('block', scope, null);
          addBinding(nameScope, node.id.name, {
            kind: 'function',
            declStart: node.id.start,
            declEnd: node.id.end,
            declLine: node.id.loc.start.line,
            declarator: node.id,
            fnBodyNode: node,
          });
          parentScope = nameScope;
        }
        const fnScope = makeScope('function', parentScope, node);
        scopeMap.set(node, fnScope);
        for (const p of node.params) {
          for (const id of collectPatternIdentifiers(p)) {
            addBinding(fnScope, id.name, {
              kind: 'param',
              declStart: p.start,
              declEnd: p.end,
              declLine: p.loc.start.line,
              declarator: p,
            });
          }
          visitNodePatternDefaults(p, fnScope);
        }
        if (node.body.type === 'BlockStatement') {
          visitFunctionBody(node.body, fnScope);
        } else {
          visitNode(node.body, fnScope);
        }
        return;
      }
      case 'ClassDeclaration': {
        if (node.id && node.id.type === 'Identifier') {
          addBinding(scope, node.id.name, {
            kind: 'class',
            declStart: node.start,
            declEnd: node.end,
            declLine: node.loc.start.line,
            declarator: node,
          });
        }
        if (node.superClass) visitNode(node.superClass, scope);
        const classScope = makeScope('class', scope, node);
        scopeMap.set(node, classScope);
        visitNode(node.body, classScope);
        return;
      }
      case 'ClassExpression': {
        if (node.superClass) visitNode(node.superClass, scope);
        const classScope = makeScope('class', scope, node);
        if (node.id && node.id.type === 'Identifier') {
          addBinding(classScope, node.id.name, {
            kind: 'class',
            declStart: node.id.start,
            declEnd: node.id.end,
            declLine: node.id.loc.start.line,
            declarator: node.id,
          });
        }
        scopeMap.set(node, classScope);
        visitNode(node.body, classScope);
        return;
      }
      case 'StaticBlock': {
        const sbScope = makeScope('function', scope, node);
        scopeMap.set(node, sbScope);
        for (const stmt of node.body) visitNode(stmt, sbScope);
        return;
      }
      case 'BlockStatement': {
        const blockScope = makeScope('block', scope, node);
        scopeMap.set(node, blockScope);
        for (const stmt of node.body) visitNode(stmt, blockScope);
        return;
      }
      case 'ForStatement': {
        const forScope = makeScope('block', scope, node);
        scopeMap.set(node, forScope);
        if (node.init) visitNode(node.init, forScope);
        if (node.test) visitNode(node.test, forScope);
        if (node.update) visitNode(node.update, forScope);
        visitNode(node.body, forScope);
        return;
      }
      case 'ForInStatement':
      case 'ForOfStatement': {
        const forScope = makeScope('block', scope, node);
        scopeMap.set(node, forScope);
        if (node.left.type === 'VariableDeclaration') {
          visitNode(node.left, forScope);
        } else {
          visitNode(node.left, forScope);
        }
        visitNode(node.right, forScope);
        visitNode(node.body, forScope);
        return;
      }
      case 'SwitchStatement': {
        visitNode(node.discriminant, scope);
        const swScope = makeScope('block', scope, node);
        scopeMap.set(node, swScope);
        for (const c of node.cases) {
          if (c.test) visitNode(c.test, swScope);
          for (const s of c.consequent) visitNode(s, swScope);
        }
        return;
      }
      case 'CatchClause': {
        const catchScope = makeScope('block', scope, node);
        scopeMap.set(node, catchScope);
        if (node.param) {
          for (const id of collectPatternIdentifiers(node.param)) {
            addBinding(catchScope, id.name, {
              kind: 'catch',
              declStart: node.param.start,
              declEnd: node.param.end,
              declLine: node.param.loc.start.line,
              declarator: node.param,
            });
          }
          visitNodePatternDefaults(node.param, catchScope);
        }
        visitFunctionBody(node.body, catchScope);
        return;
      }
      default: {
        for (const key of Object.keys(node)) {
          if (key === 'loc' || key === 'start' || key === 'end' || key === 'type') continue;
          const val = node[key];
          if (val && typeof val === 'object') visitNode(val, scope);
        }
      }
    }
  }

  function visitFunctionBody(block, fnScope) {
    scopeMap.set(block, fnScope);
    for (const stmt of block.body) {
      visitNode(stmt, fnScope);
    }
  }

  function visitNodePatternDefaults(pattern, scope) {
    if (!pattern) return;
    switch (pattern.type) {
      case 'ObjectPattern':
        for (const prop of pattern.properties) {
          if (prop.type === 'Property') {
            if (prop.computed) visitNode(prop.key, scope);
            visitNodePatternDefaults(prop.value, scope);
          } else if (prop.type === 'RestElement') {
            visitNodePatternDefaults(prop.argument, scope);
          }
        }
        break;
      case 'ArrayPattern':
        for (const elem of pattern.elements) {
          if (elem) visitNodePatternDefaults(elem, scope);
        }
        break;
      case 'AssignmentPattern':
        visitNode(pattern.right, scope);
        visitNodePatternDefaults(pattern.left, scope);
        break;
      case 'RestElement':
        visitNodePatternDefaults(pattern.argument, scope);
        break;
      default:
        break;
    }
  }

  visitNode(ast, programScope);
  return { programScope, scopeMap, functionBindingByNode };
}

function lintJsFile(fileSpec, acorn) {
  const diagnostics = [];
  const filePath = fileSpec.path;
  const code = fileSpec.code !== undefined ? fileSpec.code : fs.readFileSync(filePath, 'utf8');
  let ast;
  try {
    ast = acorn.parse(code, { ecmaVersion: 'latest', sourceType: 'module', locations: true });
  } catch (err) {
    const loc = err && err.loc ? err.loc : { line: 1, column: 0 };
    diagnostics.push({
      file: filePath,
      line: loc.line || 1,
      column: (loc.column || 0) + 1,
      rule: 'parse-error',
      message: err && err.message ? err.message : String(err),
    });
    return { diagnostics, ast: null };
  }

  const allowedGlobals = globalsForEnv(fileSpec.env || 'browser');
  const { scopeMap, functionBindingByNode } = buildScopes(ast);
  const directDepsByFn = new Map();
  const calleesByFn = new Map();
  const topLevelCalls = [];

  for (const fnBinding of functionBindingByNode.values()) {
    directDepsByFn.set(fnBinding, []);
    calleesByFn.set(fnBinding, new Set());
  }

  function recordDiagnostic(node, rule, message) {
    const line = node && node.loc ? node.loc.start.line : 1;
    const column = node && node.loc ? node.loc.start.column + 1 : 1;
    diagnostics.push({ file: filePath, line, column, rule, message });
  }

  function isInsideDeclaratorBodyFunction(fnAncestors, declarator) {
    if (!declarator || declarator.type !== 'VariableDeclarator' || !declarator.init) {
      return false;
    }
    return fnAncestors.some(
      (fnNode) => fnNode.start >= declarator.init.start && fnNode.end <= declarator.init.end,
    );
  }

  function walk(node, scope, enclosingFnBinding, fnAncestors, syncExec) {
    if (!node || typeof node !== 'object') return;
    if (Array.isArray(node)) {
      for (const item of node) walk(item, scope, enclosingFnBinding, fnAncestors, syncExec);
      return;
    }

    const activeScope = scopeMap.get(node) || scope;

    switch (node.type) {
      case 'Identifier': {
        const binding = resolveBinding(activeScope, node.name);
        if (!binding) {
          if (!allowedGlobals.has(node.name)) {
            recordDiagnostic(
              node,
              'no-undef',
              `'${node.name}' is not defined in ${fileSpec.env || 'browser'} scope`,
            );
          }
          return;
        }
        const isVarLike =
          binding.kind === 'let' ||
          binding.kind === 'const' ||
          binding.kind === 'class' ||
          binding.kind === 'var';
        if (isVarLike) {
          if (node.start < binding.declStart) {
            recordDiagnostic(
              node,
              'no-use-before-define',
              `'${node.name}' was used before it was defined (declared at line ${binding.declLine})`,
            );
          } else if (
            node.start < binding.declEnd &&
            !isInsideDeclaratorBodyFunction(fnAncestors, binding.declarator)
          ) {
            recordDiagnostic(
              node,
              'no-use-before-define',
              `'${node.name}' was used before initialization completed (declared at line ${binding.declLine})`,
            );
          }
        }
        if (
          enclosingFnBinding &&
          (binding.kind === 'let' || binding.kind === 'const' || binding.kind === 'class') &&
          binding.scope.kind === 'program'
        ) {
          directDepsByFn.get(enclosingFnBinding).push({
            varName: binding.name,
            declEnd: binding.declEnd,
            declLine: binding.declLine,
          });
        }
        return;
      }
      case 'ImportDeclaration':
        return;
      case 'ExportNamedDeclaration': {
        if (node.declaration) {
          walk(node.declaration, activeScope, enclosingFnBinding, fnAncestors, syncExec);
        } else if (!node.source) {
          for (const spec of node.specifiers) {
            if (spec.local && spec.local.type === 'Identifier') {
              walk(spec.local, activeScope, enclosingFnBinding, fnAncestors, syncExec);
            }
          }
        }
        return;
      }
      case 'ExportDefaultDeclaration':
        walk(node.declaration, activeScope, enclosingFnBinding, fnAncestors, syncExec);
        return;
      case 'ExportAllDeclaration':
        return;
      case 'VariableDeclaration': {
        for (const decl of node.declarations) {
          if (decl.init) {
            walk(decl.init, activeScope, enclosingFnBinding, fnAncestors, syncExec);
          }
          walkPatternDefaults(decl.id, activeScope, enclosingFnBinding, fnAncestors, syncExec);
        }
        return;
      }
      case 'FunctionDeclaration': {
        const fnBinding = functionBindingByNode.get(node) || enclosingFnBinding;
        const nextAncestors = [...fnAncestors, node];
        for (const p of node.params) {
          walkPatternDefaults(p, activeScope, fnBinding, nextAncestors, false);
        }
        walk(node.body, activeScope, fnBinding, nextAncestors, false);
        return;
      }
      case 'FunctionExpression':
      case 'ArrowFunctionExpression': {
        const fnBinding = functionBindingByNode.get(node) || enclosingFnBinding;
        const nextAncestors = [...fnAncestors, node];
        for (const p of node.params) {
          walkPatternDefaults(p, activeScope, fnBinding, nextAncestors, false);
        }
        walk(node.body, activeScope, fnBinding, nextAncestors, false);
        return;
      }
      case 'ClassDeclaration':
      case 'ClassExpression': {
        if (node.superClass) {
          walk(node.superClass, scope, enclosingFnBinding, fnAncestors, syncExec);
        }
        walk(node.body, activeScope, enclosingFnBinding, fnAncestors, syncExec);
        return;
      }
      case 'StaticBlock': {
        for (const stmt of node.body) {
          walk(stmt, activeScope, null, fnAncestors, true);
        }
        return;
      }
      case 'MethodDefinition':
      case 'PropertyDefinition': {
        if (node.computed) {
          walk(node.key, scope, enclosingFnBinding, fnAncestors, syncExec);
        }
        if (node.value) {
          walk(
            node.value,
            scope,
            enclosingFnBinding,
            fnAncestors,
            node.type === 'PropertyDefinition' ? false : syncExec,
          );
        }
        return;
      }
      case 'MemberExpression': {
        walk(node.object, activeScope, enclosingFnBinding, fnAncestors, syncExec);
        if (node.computed) {
          walk(node.property, activeScope, enclosingFnBinding, fnAncestors, syncExec);
        }
        return;
      }
      case 'Property': {
        if (node.computed) {
          walk(node.key, activeScope, enclosingFnBinding, fnAncestors, syncExec);
        }
        walk(node.value, activeScope, enclosingFnBinding, fnAncestors, syncExec);
        return;
      }
      case 'CallExpression':
      case 'NewExpression': {
        const isDirectIife =
          node.type === 'CallExpression' &&
          (node.callee.type === 'FunctionExpression' ||
            node.callee.type === 'ArrowFunctionExpression');
        if (isDirectIife && syncExec) {
          const iifeScope = scopeMap.get(node.callee) || activeScope;
          const nextAncestors = [...fnAncestors, node.callee];
          for (const p of node.callee.params) {
            walkPatternDefaults(p, iifeScope, enclosingFnBinding, nextAncestors, true);
          }
          walk(node.callee.body, iifeScope, enclosingFnBinding, nextAncestors, true);
        } else {
          walk(node.callee, activeScope, enclosingFnBinding, fnAncestors, syncExec);
        }
        for (const arg of node.arguments) {
          walk(arg, activeScope, enclosingFnBinding, fnAncestors, syncExec);
        }
        if (node.callee.type === 'Identifier') {
          const calleeBinding = resolveBinding(activeScope, node.callee.name);
          if (calleeBinding && functionBindingByNode.has(calleeBinding.fnBodyNode)) {
            if (enclosingFnBinding) {
              calleesByFn.get(enclosingFnBinding).add(calleeBinding);
            }
            if (syncExec) {
              topLevelCalls.push({
                callNode: node,
                calleeName: node.callee.name,
                calleeBinding,
              });
            }
          }
        }
        return;
      }
      case 'AssignmentExpression': {
        walkAssignmentTarget(node.left, activeScope, enclosingFnBinding, fnAncestors, syncExec);
        walk(node.right, activeScope, enclosingFnBinding, fnAncestors, syncExec);
        return;
      }
      case 'ForInStatement':
      case 'ForOfStatement': {
        if (node.left.type === 'VariableDeclaration') {
          walk(node.left, activeScope, enclosingFnBinding, fnAncestors, syncExec);
        } else {
          walkAssignmentTarget(node.left, activeScope, enclosingFnBinding, fnAncestors, syncExec);
        }
        walk(node.right, activeScope, enclosingFnBinding, fnAncestors, syncExec);
        walk(node.body, activeScope, enclosingFnBinding, fnAncestors, syncExec);
        return;
      }
      case 'CatchClause': {
        if (node.param) {
          walkPatternDefaults(node.param, activeScope, enclosingFnBinding, fnAncestors, syncExec);
        }
        walk(node.body, activeScope, enclosingFnBinding, fnAncestors, syncExec);
        return;
      }
      case 'LabeledStatement': {
        walk(node.body, activeScope, enclosingFnBinding, fnAncestors, syncExec);
        return;
      }
      case 'BreakStatement':
      case 'ContinueStatement':
      case 'MetaProperty':
      case 'PrivateIdentifier':
      case 'Literal':
      case 'ThisExpression':
      case 'Super':
      case 'EmptyStatement':
      case 'DebuggerStatement':
        return;
      default: {
        for (const key of Object.keys(node)) {
          if (key === 'loc' || key === 'start' || key === 'end' || key === 'type') continue;
          const val = node[key];
          if (val && typeof val === 'object') {
            walk(val, activeScope, enclosingFnBinding, fnAncestors, syncExec);
          }
        }
      }
    }
  }

  function walkPatternDefaults(pattern, scope, enclosingFnBinding, fnAncestors, syncExec) {
    if (!pattern) return;
    switch (pattern.type) {
      case 'ObjectPattern':
        for (const prop of pattern.properties) {
          if (prop.type === 'Property') {
            if (prop.computed) {
              walk(prop.key, scope, enclosingFnBinding, fnAncestors, syncExec);
            }
            walkPatternDefaults(prop.value, scope, enclosingFnBinding, fnAncestors, syncExec);
          } else if (prop.type === 'RestElement') {
            walkPatternDefaults(prop.argument, scope, enclosingFnBinding, fnAncestors, syncExec);
          }
        }
        break;
      case 'ArrayPattern':
        for (const elem of pattern.elements) {
          if (elem) walkPatternDefaults(elem, scope, enclosingFnBinding, fnAncestors, syncExec);
        }
        break;
      case 'AssignmentPattern':
        walk(pattern.right, scope, enclosingFnBinding, fnAncestors, syncExec);
        walkPatternDefaults(pattern.left, scope, enclosingFnBinding, fnAncestors, syncExec);
        break;
      case 'RestElement':
        walkPatternDefaults(pattern.argument, scope, enclosingFnBinding, fnAncestors, syncExec);
        break;
      default:
        break;
    }
  }

  function walkAssignmentTarget(target, scope, enclosingFnBinding, fnAncestors, syncExec) {
    if (!target) return;
    switch (target.type) {
      case 'ObjectPattern':
        for (const prop of target.properties) {
          if (prop.type === 'Property') {
            if (prop.computed) walk(prop.key, scope, enclosingFnBinding, fnAncestors, syncExec);
            walkAssignmentTarget(prop.value, scope, enclosingFnBinding, fnAncestors, syncExec);
          } else if (prop.type === 'RestElement') {
            walkAssignmentTarget(prop.argument, scope, enclosingFnBinding, fnAncestors, syncExec);
          }
        }
        break;
      case 'ArrayPattern':
        for (const elem of target.elements) {
          if (elem) walkAssignmentTarget(elem, scope, enclosingFnBinding, fnAncestors, syncExec);
        }
        break;
      case 'AssignmentPattern':
        walkAssignmentTarget(target.left, scope, enclosingFnBinding, fnAncestors, syncExec);
        walk(target.right, scope, enclosingFnBinding, fnAncestors, syncExec);
        break;
      case 'RestElement':
        walkAssignmentTarget(target.argument, scope, enclosingFnBinding, fnAncestors, syncExec);
        break;
      default:
        walk(target, scope, enclosingFnBinding, fnAncestors, syncExec);
    }
  }

  walk(ast, scopeMap.get(ast), null, [], true);

  // Transitive hoisted-function call-graph TDZ analysis:
  // If top-level code invokes `f(...)`, and `f -> ... -> g` touches module-level `let`/`const`/`class`
  // binding `v` whose declaration ends AFTER `f(...)`, calling `f(...)` risks hitting TDZ.
  function findReachableTdzViolations(startBinding, callStart) {
    const visited = new Set([startBinding]);
    const queue = [{ binding: startBinding, chain: [startBinding.name] }];
    const hits = [];
    while (queue.length > 0) {
      const { binding, chain } = queue.shift();
      for (const dep of directDepsByFn.get(binding) || []) {
        if (callStart < dep.declEnd) {
          hits.push({
            chain: [...chain, dep.varName],
            declLine: dep.declLine,
          });
        }
      }
      for (const callee of calleesByFn.get(binding) || []) {
        if (!visited.has(callee)) {
          visited.add(callee);
          queue.push({ binding: callee, chain: [...chain, callee.name] });
        }
      }
    }
    return hits;
  }

  for (const call of topLevelCalls) {
    const hits = findReachableTdzViolations(call.calleeBinding, call.callNode.start);
    const seen = new Set();
    for (const hit of hits) {
      const key = hit.chain.join('->') + '@' + hit.declLine;
      if (seen.has(key)) continue;
      seen.add(key);
      recordDiagnostic(
        call.callNode,
        'no-transitive-tdz',
        `Top-level call '${call.calleeName}()' transitively accesses '${hit.chain[hit.chain.length - 1]}' before initialization (` +
          hit.chain.join(' -> ') +
          `, declared at line ${hit.declLine})`,
      );
    }
  }

  return { diagnostics, ast };
}

function stripHtmlComments(html) {
  return html.replace(/<!--[\s\S]*?-->/g, '');
}

function lineNumberAt(text, index) {
  let line = 1;
  for (let i = 0; i < index; i++) {
    if (text.charCodeAt(i) === 10) line++;
  }
  return line;
}

function lintHtmlFile(htmlSpec) {
  const diagnostics = [];
  const filePath = htmlSpec.path;
  const raw = htmlSpec.code !== undefined ? htmlSpec.code : fs.readFileSync(filePath, 'utf8');
  const html = stripHtmlComments(raw);

  const styleMatch = /<style\b/i.exec(html);
  if (styleMatch) {
    diagnostics.push({
      file: filePath,
      line: lineNumberAt(html, styleMatch.index),
      column: 1,
      rule: 'csp-no-inline-style',
      message: 'HTML entrypoints must link external CSS stylesheets instead of inline <style> blocks',
    });
  }

  const scriptRe = /<script\b([^>]*)>([\s\S]*?)<\/script>/gi;
  let m;
  while ((m = scriptRe.exec(html)) !== null) {
    const attrs = m[1] || '';
    const body = (m[2] || '').trim();
    const hasSrc = /\bsrc\s*=\s*["'][^"']+["']/i.test(attrs);
    if (!hasSrc || body.length > 0) {
      diagnostics.push({
        file: filePath,
        line: lineNumberAt(html, m.index),
        column: 1,
        rule: 'csp-no-inline-script',
        message:
          'HTML entrypoints must load external scripts via <script src="..."> with an empty body',
      });
    }
  }

  return diagnostics;
}

function extractHtmlIds(html) {
  const cleaned = stripHtmlComments(html);
  const ids = new Set();
  const re = /\bid\s*=\s*(?:"([^"]+)"|'([^']+)')/gi;
  let m;
  while ((m = re.exec(cleaned)) !== null) {
    ids.add(m[1] ?? m[2]);
  }
  return ids;
}

function extractSelectOptions(html, selectId) {
  const cleaned = stripHtmlComments(html);
  const selectRe = new RegExp(
    `<select\\b[^>]*\\bid\\s*=\\s*(?:"${selectId}"|'${selectId}')[^>]*>([\\s\\S]*?)<\\/select>`,
    'i',
  );
  const selectMatch = selectRe.exec(cleaned);
  if (!selectMatch) return null;
  const options = new Set();
  const optRe = /<option\b[^>]*\bvalue\s*=\s*(?:"([^"]+)"|'([^']+)')/gi;
  let m;
  while ((m = optRe.exec(selectMatch[1])) !== null) {
    options.add(m[1] ?? m[2]);
  }
  return options;
}

function collectGetElementByIdAndPresets(ast) {
  const getElementIds = [];
  const presetKeys = new Set();

  function propKeyName(prop) {
    if (prop.computed) return null;
    if (prop.key.type === 'Identifier') return prop.key.name;
    if (prop.key.type === 'Literal' && typeof prop.key.value === 'string') return prop.key.value;
    return null;
  }

  function visit(node) {
    if (!node || typeof node !== 'object') return;
    if (Array.isArray(node)) {
      for (const item of node) visit(item);
      return;
    }
    if (
      node.type === 'VariableDeclarator' &&
      node.id &&
      node.id.type === 'Identifier' &&
      (node.id.name === 'PRESETS' || node.id.name === 'SCENE_PRESETS') &&
      node.init &&
      node.init.type === 'ObjectExpression'
    ) {
      for (const prop of node.init.properties) {
        if (prop.type === 'Property') {
          const name = propKeyName(prop);
          if (name !== null) presetKeys.add(name);
        }
      }
    }
    if (
      node.type === 'CallExpression' &&
      node.callee.type === 'MemberExpression' &&
      !node.callee.computed &&
      node.callee.object.type === 'Identifier' &&
      node.callee.object.name === 'document' &&
      node.callee.property.type === 'Identifier' &&
      node.callee.property.name === 'getElementById' &&
      node.arguments.length >= 1 &&
      node.arguments[0].type === 'Literal' &&
      typeof node.arguments[0].value === 'string'
    ) {
      getElementIds.push({
        id: node.arguments[0].value,
        line: node.loc ? node.loc.start.line : 1,
        column: node.loc ? node.loc.start.column + 1 : 1,
      });
    }
    for (const key of Object.keys(node)) {
      if (key === 'loc' || key === 'start' || key === 'end' || key === 'type') continue;
      const val = node[key];
      if (val && typeof val === 'object') visit(val);
    }
  }

  visit(ast);
  return { getElementIds, presetKeys };
}

function checkHtmlPair(pair, acorn) {
  const diagnostics = [];
  const htmlCode =
    pair.htmlCode !== undefined ? pair.htmlCode : fs.readFileSync(pair.htmlPath, 'utf8');
  const jsCode = pair.jsCode !== undefined ? pair.jsCode : fs.readFileSync(pair.jsPath, 'utf8');

  let ast;
  try {
    ast = acorn.parse(jsCode, { ecmaVersion: 'latest', sourceType: 'module', locations: true });
  } catch {
    return diagnostics;
  }

  const htmlIds = extractHtmlIds(htmlCode);
  const { getElementIds, presetKeys } = collectGetElementByIdAndPresets(ast);

  for (const ref of getElementIds) {
    if (!htmlIds.has(ref.id)) {
      diagnostics.push({
        file: pair.jsPath,
        line: ref.line,
        column: ref.column,
        rule: 'html-js-id-mismatch',
        message: `document.getElementById('${ref.id}') does not exist in ${path.basename(pair.htmlPath)}`,
      });
    }
  }

  if (pair.selectId) {
    const htmlOptions = extractSelectOptions(htmlCode, pair.selectId);
    if (!htmlOptions) {
      diagnostics.push({
        file: pair.htmlPath,
        line: 1,
        column: 1,
        rule: 'html-js-select-missing',
        message: `<select id="${pair.selectId}"> was not found in ${path.basename(pair.htmlPath)}`,
      });
    } else {
      for (const opt of htmlOptions) {
        if (!presetKeys.has(opt)) {
          diagnostics.push({
            file: pair.htmlPath,
            line: 1,
            column: 1,
            rule: 'html-js-preset-mismatch',
            message: `<option value="${opt}"> in ${path.basename(pair.htmlPath)} has no matching preset in ${path.basename(pair.jsPath)}`,
          });
        }
      }
      for (const key of presetKeys) {
        if (!htmlOptions.has(key)) {
          diagnostics.push({
            file: pair.jsPath,
            line: 1,
            column: 1,
            rule: 'html-js-preset-mismatch',
            message: `Preset '${key}' in ${path.basename(pair.jsPath)} has no <option value="${key}"> in ${path.basename(pair.htmlPath)}`,
          });
        }
      }
    }
  }

  return diagnostics;
}

const inputPath = process.argv[2];
const req = JSON.parse(
  inputPath ? fs.readFileSync(inputPath, 'utf8') : fs.readFileSync(0, 'utf8'),
);
const acorn = await import(pathToFileURL(req.acornPath).href);
const diagnostics = [];

for (const fileSpec of req.files || []) {
  diagnostics.push(...lintJsFile(fileSpec, acorn).diagnostics);
}
for (const htmlSpec of req.htmlFiles || []) {
  diagnostics.push(...lintHtmlFile(htmlSpec));
}
for (const pair of req.htmlPairs || []) {
  diagnostics.push(...checkHtmlPair(pair, acorn));
}

process.stdout.write(JSON.stringify({ diagnostics }, null, 2));
