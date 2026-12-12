import { test } from 'node:test';
import assert from 'node:assert/strict';
import * as parser from '../dist/parser/kotlin-parser.mjs';
import { resolveNavigation } from '../src/navigation.ts';
import { matchesCounterpart } from '../src/expect-actual.ts';
import { NameResolver } from '../src/type-resolution.ts';
import { declarationPaths, samePath, type SymbolContext, type SymbolLookup } from '../src/symbols.ts';
import type { FileSymbols } from '../src/protocol.ts';

function document(file: string, source: string, word = 'work') {
  const id = parser.openDocument(source, false);
  try {
    const offset = source.lastIndexOf(word);
    const symbols: FileSymbols = JSON.parse(parser.documentSymbols(id));
    symbols.query = JSON.parse(parser.documentNavigationQuery(id, offset));
    return { file, symbols, offset, ranges: [...parser.documentDefinitions(id, offset)] };
  } finally { parser.closeDocument(id); }
}
const lookup = (files: SymbolContext[]): SymbolLookup => async path => files.flatMap(file => file.symbols.declarations
  .filter(d => declarationPaths(d).some(parts => samePath([...file.symbols.packageName, ...parts], path)))
  .map(declaration => ({ ...file, declaration })));
const member = (file: SymbolContext, name: string) => ({ ...file, declaration: file.symbols.declarations.find(d => d.name === name)! });

test('companion members win over extensions and stay separate from instances', async () => {
  const model = document('Model.kt', `package model
class User {
  val code = 2
  companion {
    val code = 1
    fun create(id: Int) = User()
    private fun hidden() {}
  }
}`);
  const extensions = document('Extensions.kt', 'package ext\nimport model.User\ncompanion fun User.create(id: Int) = User()');
  const find = async (call: string, name: string) => {
    const caller = document('Caller.kt', 'package app\nimport model.User\nimport ext.create\nfun run(u: User) = ' + call, name);
    return resolveNavigation(caller, new NameResolver(lookup([model, extensions, caller])));
  };
  assert.deepEqual((await find('User.create(id = 1)', 'create')).map(t => t.file), ['Model.kt']);
  assert.deepEqual((await find('User.create(id = 1)', 'id')).map(t => t.declaration.kind), ['VALUE_PARAMETER']);
  assert.deepEqual((await find('User.code', 'code')).map(t => t.declaration.static), [true]);
  assert.deepEqual((await find('u.code', 'code')).map(t => t.declaration.static), [false]);
  assert.deepEqual(await find('User.hidden()', 'hidden'), []);
  assert.deepEqual(await find('u.create(1)', 'create'), []);
});

test('a companion extension precedes an implicit companion object but not an explicit one', async () => {
  const model = document('User.kt', 'package model\nclass User { companion object { fun create() = User() } }');
  const extension = document('Factory.kt', 'package ext\nimport model.User\ncompanion fun User.create() = User()');
  const find = async (imports: string, call: string) => {
    const caller = document('Caller.kt', 'package app\nimport model.User as Account\n' + imports + '\nval u = ' + call, 'create');
    const results = await resolveNavigation(caller, new NameResolver(lookup([model, extension, caller])));
    return results.map(t => t.file);
  };
  assert.deepEqual(await find('import ext.create', 'Account.create()'), ['Factory.kt']);
  assert.deepEqual(await find('import ext.create', 'Account.Companion.create()'), ['User.kt']);
  assert.deepEqual(await find('', 'Account.create()'), ['User.kt']);
});

test('companion extension imports bind the receiver at the declaration and the alias at the call', async () => {
  const files = [
    document('Account.kt', 'package model\nclass User'),
    document('Other.kt', 'package other\nclass User'),
    document('Factory.kt', `package factory
import model.User as Target
companion fun Target.open(id: Int) = Target()
companion val Target.current: Target get() = Target()
companion fun String.greet() = "hello"
private companion fun Target.hidden() = Target()
fun Target.ordinary() = this`),
    document('Unrelated.kt', 'package factory\nimport other.User\ncompanion fun User.open() = User()'),
  ];
  const find = async (imports: string, expression: string, word: string) => {
    const caller = document('Caller.kt', 'package app\nimport model.User as Account\n' + imports + '\nval x = ' + expression, word);
    const result = await resolveNavigation(caller, new NameResolver(lookup([...files, caller])));
    return result.map(t => [t.file, t.declaration.name]);
  };
  assert.deepEqual(await find('import factory.open as make', 'Account.make(1)', 'make'), [['Factory.kt', 'open']]);
  assert.deepEqual(await find('import factory.*', 'Account.open(id = 1)', 'id'), [['Factory.kt', 'id']]);
  assert.deepEqual(await find('import factory.*', 'Account.current', 'current'), [['Factory.kt', 'current']]);
  assert.deepEqual(await find('import factory.*', 'String.greet()', 'greet'), [['Factory.kt', 'greet']]);
  assert.deepEqual(await find('import factory.*', 'Account.ordinary()', 'ordinary'), []);
  assert.deepEqual(await find('import factory.*', 'Account.hidden()', 'hidden'), []);
  assert.deepEqual(await find('', 'Account.open(1)', 'open'), []);
});

test('companion extensions expand type aliases in the declaring file on both sides', async () => {
  const files = [
    document('User.kt', 'package model\nclass User'),
    document('Other.kt', 'package other\nclass User'),
    document('Aliases.kt', 'package domain\nimport model.User as Real\ntypealias Account = Real'),
    document('Public.kt', 'package api\nimport domain.Account as Imported\ntypealias Client = Imported'),
    document('Factory.kt', `package factory
import api.Client as Receiver
import other.User
companion fun Receiver.create(id: Int) = Receiver()
companion val User.create: Int get() = 2`),
    document('Direct.kt', 'package factory\nimport model.User\ncompanion fun User.direct() = User()'),
  ];
  const find = async (target: string, expression: string, selected: string) => {
    const caller = document('Caller.kt', `package app
import ${target} as Person
import factory.create as make
import factory.direct
val result = ${expression}`, selected);
    const results = await resolveNavigation(caller, new NameResolver(lookup([...files, caller])));
    return results.map(t => [t.file, t.declaration.kind, t.declaration.name]);
  };
  for (const target of ['model.User', 'domain.Account', 'api.Client']) {
    assert.deepEqual(await find(target, 'Person.make(id = 1)', 'make'), [['Factory.kt', 'FUN', 'create']]);
    assert.deepEqual(await find(target, 'Person.make(id = 1)', 'id'), [['Factory.kt', 'VALUE_PARAMETER', 'id']]);
    assert.deepEqual(await find(target, 'Person.direct()', 'direct'), [['Direct.kt', 'FUN', 'direct']]);
  }
  assert.deepEqual(await find('other.User', 'Person.make', 'make'), [['Factory.kt', 'PROPERTY', 'create']]);
});

test('qualified and imported aliases keep the direct companion member ahead of an extension', async () => {
  const model = document('User.kt', 'package model\nclass User { companion { fun create() = User() } }');
  const alias = document('Alias.kt', 'package domain\nimport model.User\ntypealias Account = User');
  const ext = document('Factory.kt', 'package factory\nimport model.User\ncompanion fun User.create() = User()');
  for (const source of ['val item = domain.Account.create()', 'import domain.Account as A\nval item = A.create()']) {
    const caller = document('Caller.kt', 'package app\nimport factory.create\n' + source, 'create');
    const results = await resolveNavigation(caller, new NameResolver(lookup([model, alias, ext, caller])));
    assert.deepEqual(results.map(item => item.file), ['User.kt']);
  }
});

test('aliases to standard and explicitly imported library types work without source declarations', async () => {
  const aliases = document('Aliases.kt', `package types
import platform.Remote as Target
typealias Text = String
typealias Service = Target`);
  const extensions = document('Extensions.kt', `package ext
import types.Text
import platform.Remote
companion val Text.empty: String get() = ""
companion fun Remote.connect() = 1`);
  for (const [receiver, name] of [['Text', 'empty'], ['String', 'empty'], ['Service', 'connect']]) {
    const caller = document('Caller.kt', `package app
import types.*
import ext.*
val x = ${receiver}.${name}`, name);
    const results = await resolveNavigation(caller, new NameResolver(lookup([aliases, extensions, caller])));
    assert.deepEqual(results.map(t => t.declaration.name), [name], receiver);
  }
});

test('cyclic and ambiguous companion receiver aliases do not select an extension', async () => {
  const files = [
    document('A.kt', 'package a\nclass User\ntypealias Account = User'),
    document('B.kt', 'package b\nclass User\ntypealias Account = User'),
    document('Aliases.kt', 'package types\nimport a.*\nimport b.*\ntypealias Ambiguous = User\ntypealias X = Y\ntypealias Y = X'),
    document('Factory.kt', 'package ext\nimport a.User\nimport types.*\ncompanion fun User.make() {}\ncompanion fun Ambiguous.bad() {}\ncompanion fun X.loop() {}'),
  ];
  for (const [receiver, name] of [['a.User', 'bad'], ['types.X', 'loop'], ['types.Ambiguous', 'make'], ['Account', 'make'], ['User', 'make']]) {
    const caller = document('Caller.kt', `package app
import a.*
import b.*
import ext.*
val u = ${receiver}.${name}()`, name);
    assert.deepEqual(await resolveNavigation(caller, new NameResolver(lookup([...files, caller]))), [], receiver);
  }
});

test('renamed destructuring properties use the source type, never a same-named function or local', async () => {
  const model = document('Model.kt', 'package model\nclass User(val name: String) { fun save() {} }');
  for (const [value, field, expected] of [['u', 'name', ['name']], ['User("a")', 'name', ['name']], ['u', 'save', []]] as const) {
    const caller = document('Caller.kt', `import model.User
fun f(u: User) { val name = 1; (val alias = ${field}, val id) = ${value} }`, field);
    const results = await resolveNavigation(caller, new NameResolver(lookup([model, caller])));
    assert.deepEqual(results.map(t => t.declaration.name), expected);
  }
});

test('moving a nested receiver type to another file preserves the single-file target', async () => {
  for (const initializer of ['val value: Value = Value()', 'val value = Value()']) {
    const model = `package demo\nclass Box { class Value { fun work() {} }; ${initializer} }`;
    const call = 'fun use(box: Box) { box.value.work() }';
    const single = document('Single.kt', model + '\n' + call);
    assert.equal(single.ranges[2], model.indexOf('work'), initializer);
    const modelDoc = document('Model.kt', model);
    const caller = document('Caller.kt', 'package demo\n' + call);
    const unrelated = document('Other.kt', 'package demo\nclass Value { fun work() {} }');
    for (const files of [[modelDoc, caller], [modelDoc, caller, unrelated]]) {
      const targets = await resolveNavigation(caller, new NameResolver(lookup(files)));
      assert.deepEqual(targets.map(t => [t.file, t.declaration.path]), [['Model.kt', ['Box', 'Value', 'work']]], initializer);
    }
  }
});

test('alias targets retain the declaring scope through receiver chains', async () => {
  const model = document('Model.kt', `package demo
import other.Value as Remote
typealias Alias = Remote
class Box { val value: Alias? = null }
class Value { fun work() {} }`);
  const remote = document('Remote.kt', 'package other\nclass Value { fun work() {} }');
  const caller = document('Caller.kt', 'package demo\nfun use(box: Box) { box.value?.work() }');
  const targets = await resolveNavigation(caller, new NameResolver(lookup([model, remote, caller])));
  assert.deepEqual(targets.map(t => [t.file, t.declaration.path]), [['Remote.kt', ['Value', 'work']]]);
});

test('member and signature resolution share enclosing, explicit-import and package priorities', async () => {
  const from = document('Common.kt', `package demo
import other.Value
class Value
expect class Box { class Value; fun work(value: Value) }
expect fun use(value: Value)`);
  const to = document('Actual.kt', `package demo
actual class Box { actual class Value; actual fun work(value: demo.Box.Value) {} }
actual fun use(value: other.Value) {}`);
  const resolver = new NameResolver(lookup([from, to]));
  for (const name of ['work', 'use']) {
    const a = member(from, name), b = member(to, name);
    assert.ok(await matchesCounterpart(a, b, resolver));
    const binding = await resolver.type(['Value'], a);
    assert.equal(binding.status, 'resolved');
    if (binding.status === 'resolved') assert.deepEqual(binding.value.path, name === 'work' ? ['demo', 'Box', 'Value'] : ['other', 'Value']);
  }
});

test('ambiguous and unavailable wildcard types never create signature matches', async () => {
  const a = document('A.kt', 'package a\nclass Value');
  const b = document('B.kt', 'package b\nclass Value');
  for (const imports of ['import a.*\nimport b.*', 'import unavailable.*']) {
    const from = document('Common.kt', `package demo\n${imports}\nexpect fun work(value: Value)`);
    const to = document('Actual.kt', `package demo\n${imports}\nactual fun work(value: Value) {}`);
    const resolver = new NameResolver(lookup([a, b, from, to]));
    const type = await resolver.type(['Value'], member(from, 'work'));
    assert.equal(type.status, imports.includes('unavailable') ? 'unresolved' : 'ambiguous');
    assert.equal(await matchesCounterpart(member(from, 'work'), member(to, 'work'), resolver), false);
  }
});

test('unresolved names do not acquire fabricated default-package identities', async () => {
  const from = document('Common.kt', 'package demo\nexpect fun work(value: Missing)');
  const to = document('Actual.kt', 'package demo\nactual fun work(value: kotlin.Missing) {}');
  const resolver = new NameResolver(lookup([from, to]));
  assert.equal((await resolver.type(['Missing'], member(from, 'work'))).status, 'unresolved');
  assert.equal(await matchesCounterpart(member(from, 'work'), member(to, 'work'), resolver), false);
});

test('private types are visible in their declaration file but do not shadow another file defaults', async () => {
  const model = document('Model.kt', 'package demo\nprivate class Result\nfun work(value: Result) {}');
  const caller = document('Caller.kt', 'package demo\nfun work(value: Result<String>) {}');
  const resolver = new NameResolver(lookup([model, caller]));
  const local = await resolver.type(['Result'], member(model, 'work'));
  const external = await resolver.type(['Result'], member(caller, 'work'));
  assert.equal(local.status, 'resolved'); assert.equal(external.status, 'resolved');
  if (local.status === 'resolved' && external.status === 'resolved') {
    assert.deepEqual(local.value.path, ['demo', 'Result']);
    assert.deepEqual(external.value.path, ['kotlin', 'Result']);
  }
});

test('ordinary overloads remain multiple navigation targets without enabling constructor inference', async () => {
  const library = document('Library.kt', 'package demo\nfun build() = 1\nfun build(value: Int) = value');
  const caller = document('Caller.kt', 'package demo\nfun use() { build() }', 'build');
  const resolver = new NameResolver(lookup([library, caller]));
  const overloads = await resolver.declarations(['build'], caller);
  assert.equal(overloads.status, 'ambiguous');
  if (overloads.status === 'ambiguous') assert.equal(overloads.candidates.length, 2);
  const invalid = document('Invalid.kt', 'package demo\nval item = build()\nfun use() { item.work() }');
  assert.deepEqual(await resolveNavigation(invalid, new NameResolver(lookup([library, invalid]))), []);
});
