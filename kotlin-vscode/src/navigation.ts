import { NameResolver } from './type-resolution.ts';
import { accessible, candidates, declarationPaths, samePath as same, typeKinds as types, uniqueSymbols,
  type SymbolContext, type SymbolLocation } from './symbols.ts';

export async function resolveNavigation(context: SymbolContext, resolver: NameResolver): Promise<SymbolLocation[]> {
  const query = context.symbols.query;
  if (!query) return [];
  const { root } = query;
  let { members } = query;
  const allowCompanion = root.mode === 'symbol' && !query.type && !query.destructured;
  const owners = async (item: SymbolLocation) => (await resolver.receiverTypes(item)).flatMap(type => type.declarations);
  // Ordinary companion objects export a shorter path (C.member) as well as C.Companion.member.
  // Only the shorter path yields to companion extensions. Block members have a direct class path.
  const classMembers = async (matches: SymbolLocation[], receiver: string[], name: string) => {
    const direct = matches.filter(item => same([...item.symbols.packageName, ...item.declaration.path], [...receiver, name]));
    if (direct.length) return direct;
    const extensions = await resolver.companionExtensions(name, receiver, context);
    return extensions.length ? extensions : matches;
  };
  const selected = async (items: SymbolLocation[]): Promise<SymbolLocation[]> => {
    if (query.parameter == null) return items;
    const result: SymbolLocation[] = [];
    for (const item of items) {
      const callables = item.declaration.kind === 'TYPEALIAS' ? await owners(item) : [item];
      for (const callable of callables) for (const p of callable.declaration.parameters ?? []) {
        if (p.name === query.parameter) result.push({ ...callable, declaration: {
          ...callable.declaration, ...p, kind: 'VALUE_PARAMETER', parameters: [], path: [...callable.declaration.path, p.name], aliases: [],
        } });
      }
    }
    return uniqueSymbols(result);
  };
  // Static qualified paths are validated against declaration ownership, not spelling/capitalization.
  if (root.mode === 'symbol' && root.bindingStart === undefined && !root.typeOnly && !query.destructured) {
    const direct = candidates(await resolver.declarations([...root.path, ...members], context)).filter(item =>
      item.declaration.static && !item.declaration.extension && (!query.type || types.has(item.declaration.kind)));
    if (allowCompanion && members.length && direct.some(item => item.declaration.aliases.length)) {
      const receiver = await resolver.expandedType([...root.path, ...members.slice(0, -1)], context);
      if (receiver) return selected(await classMembers(direct, receiver.path, members.at(-1)!));
    }
    if (direct.length) return selected(direct);
  }
  let current = root.bindingStart === undefined
    ? candidates(await resolver.declarations(root.path, context))
    : context.symbols.declarations.filter(d => d.nameStart === root.bindingStart).map(declaration => ({ ...context, declaration }));
  for (const name of root.typeMembers ?? []) {
    const nested: SymbolLocation[] = [];
    for (const item of current) for (const owner of await owners(item)) {
      nested.push(...owner.symbols.declarations.filter(d => types.has(d.kind) && accessible(d, owner.file === context.file, query.offset) &&
        declarationPaths(d).some(path => same(path, [...owner.declaration.path, name]))).map(declaration => ({ ...owner, declaration })));
    }
    current = uniqueSymbols(nested);
  }
  let instance = root.mode !== 'symbol';
  if (root.typeOnly) current = current.filter(item => types.has(item.declaration.kind));
  if (root.mode === 'constructor' && current.some(item => !types.has(item.declaration.kind))) return [];
  if (instance) current = current.filter(item => types.has(item.declaration.kind));
  // A package-qualified alias can lead to a class with direct members, or to a library without sources.
  if (allowCompanion && !current.length && root.bindingStart === undefined && members.length) {
    const receiver = await resolver.expandedType([...root.path, ...members.slice(0, -1)], context);
    if (!receiver) return [];
    if (!receiver.declarations.length) return selected(await resolver.companionExtensions(members.at(-1)!, receiver.path, context));
    current = receiver.declarations;
    members = members.slice(-1);
  }
  for (const [memberIndex, name] of members.entries()) {
    const found: SymbolLocation[] = [];
    // An available extension cannot disambiguate two possible receiver types.
    const canExtend = allowCompanion && current.length === 1;
    for (const item of current) {
      const valueReceiver = instance || !types.has(item.declaration.kind);
      if (query.destructured && !valueReceiver && item.declaration.kind !== 'OBJECT_DECLARATION') continue;
      const receivers = await resolver.receiverTypes(item);
      if (canExtend && !valueReceiver && receivers.length === 1 && !receivers[0].declarations.length) {
        found.push(...await resolver.companionExtensions(name, receivers[0].path, context));
      }
      for (const owner of receivers.flatMap(receiver => receiver.declarations)) {
        const ownerPath = owner.declaration.path;
        const matches = owner.symbols.declarations.filter(d => !d.extension &&
          (!query.destructured || d.kind === 'PROPERTY' || d.kind === 'VALUE_PARAMETER') &&
          accessible(d, owner.file === context.file, query.offset) &&
          declarationPaths(d).some(path => same(path, [...ownerPath, name])) &&
          (owner.declaration.kind === 'OBJECT_DECLARATION' || (query.callable && memberIndex === members.length - 1) || (valueReceiver ? !d.static : d.static)));
        const locations = matches.map(declaration => ({ ...owner, declaration }));
        if (canExtend && !valueReceiver && owner.declaration.kind === 'CLASS') {
          found.push(...await classMembers(locations, [...owner.symbols.packageName, ...ownerPath], name));
        } else found.push(...locations);
      }
    }
    current = uniqueSymbols(found);
    // A selected property has a value receiver for the next segment; a selected nested type does not.
    instance = false;
  }
  return selected(current.filter(item => !query.type || types.has(item.declaration.kind)));
}
