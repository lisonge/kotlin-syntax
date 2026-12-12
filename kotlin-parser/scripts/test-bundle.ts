import { readFile } from 'node:fs/promises';
import { deepStrictEqual, strictEqual } from 'node:assert';
// Editor utilities must work even in an environment without a WASM engine.
const wasm = Reflect.get(globalThis, 'WebAssembly');
Reflect.set(globalThis, 'WebAssembly', undefined);
const { tokenTypes, tokenModifiers, replacement } = await import('kotlin-parser/editor');
strictEqual(tokenTypes.length, 19);
deepStrictEqual(replacement('val x = 1', 'val x = 2'), { start: 8, end: 9, text: '2' });
Reflect.set(globalThis, 'WebAssembly', wasm);
const firstLoad = import('kotlin-parser/wasm');
strictEqual(firstLoad instanceof Promise, true);
const [parser, repeated] = await Promise.all([firstLoad, import('kotlin-parser/wasm')]);
strictEqual(parser, repeated);
strictEqual(typeof parser.parseFile('val x = 1'), 'string');
const { tokenize, parseFile, parseScript } = parser;
console.log('Editor entry imports without WASM; the WASM subpath shares the module and parsing stays synchronous');
const fixtures = JSON.parse(await readFile(new URL('../build/oracle/lexer.json', import.meta.url), 'utf8'));
for (const { source, tokens } of fixtures) deepStrictEqual(JSON.parse(tokenize(source)), tokens, JSON.stringify(source));
console.log(`WASM package matches ${fixtures.length} JVM-verified official lexer fixtures`);
const parserFixtures = JSON.parse(await readFile(new URL('../build/oracle/parser.json', import.meta.url), 'utf8'));
for (const { source, script, tree } of parserFixtures) deepStrictEqual(JSON.parse(script ? parseScript(source) : parseFile(source)), tree, JSON.stringify(source));
console.log(`WASM package matches ${parserFixtures.length} JVM-verified official parser fixtures`);

deepStrictEqual(tokenTypes, ['namespace', 'type', 'class', 'interface', 'enumMember', 'typeParameter', 'parameter', 'variable', 'property', 'function', 'keyword', 'comment', 'string', 'number', 'operator', 'decorator', 'enum', 'method', 'label']);
deepStrictEqual(tokenModifiers, ['declaration', 'readonly', 'abstract', 'async', 'documentation']);
console.log('Kotlin-generated token legend preserves the existing wire IDs');

const companion = 'class C { companion object { fun make(id: Int) {} } }; val x = C.make(id = 1)';
const doc = parser.openDocument(companion, false);
const make = companion.lastIndexOf('make');
const declaration = companion.indexOf('make');
strictEqual(parser.documentDefinitionNeedsWorkspace(doc, make), true);
deepStrictEqual(Array.from(parser.documentDefinitions(doc, make)),
  [companion.indexOf('fun'), companion.indexOf('{}') + 2, declaration, declaration + 4]);
strictEqual(parser.documentDefinitionNeedsWorkspace(doc, companion.lastIndexOf('id')), true);
strictEqual(parser.documentDefinitionNeedsWorkspace(doc, declaration), false);
parser.closeDocument(doc);
