package li.songe.kotlin.tree

/** On-demand navigation over declaration identities, including function-local declarations. */
internal class LocalNavigation(private val tree: SyntaxNode, private val source: String, private val index: DefinitionIndex) {
    private val nodes = mutableMapOf<Int, SyntaxNode>()
    private val owners = mutableMapOf<Int, SyntaxNode>()
    private fun id(node: SyntaxNode) = node.children.firstOrNull { it.kind == "IDENTIFIER" }
    private fun text(node: SyntaxNode) = source.substring(node.start, node.end).removeSurrounding("`")
    private fun flag(node: SyntaxNode, flag: String) = node.children.firstOrNull { it.kind == "MODIFIER_LIST" }?.children?.any { it.kind == flag } == true
    private fun collect(node: SyntaxNode, owner: SyntaxNode?) {
        if (node.kind in declarationKinds) {
            nodes[node.start] = node
            if (owner != null) owners[node.start] = owner
        }
        val next = if (node.kind in typeKinds) node else owner
        node.children.filter { it.children.isNotEmpty() }.forEach { collect(it, next) }
    }
    init { collect(tree, null) }
    private fun ancestors(offset: Int): List<SyntaxNode> {
        val result = mutableListOf<SyntaxNode>()
        fun visit(node: SyntaxNode) {
            if (offset < node.start || offset >= node.end) return
            result.add(node)
            node.children.firstOrNull { it.start <= offset && offset < it.end }?.let(::visit)
        }
        visit(tree)
        return result
    }
    private fun visible(node: SyntaxNode, offset: Int): Boolean {
        var current: SyntaxNode? = node
        while (current != null) {
            val owner = owners[current.start]
            if (owner != null && (flag(current, "PRIVATE_KEYWORD") || flag(current, "PROTECTED_KEYWORD")) && offset !in owner.start until owner.end) return false
            current = owner
        }
        return true
    }
    private fun declarations(token: SyntaxNode) = index.navigationDefinitionsAt(token.start).mapNotNull { nodes[it.start] }
    private fun select(owner: SyntaxNode, name: String, instance: Boolean, callable: Boolean, offset: Int): List<SyntaxNode> {
        val direct = mutableListOf<SyntaxNode>()
        val companions = mutableListOf<SyntaxNode>()
        fun matches(node: SyntaxNode): Boolean {
            val declared = id(node)?.let(::text) ?: if (node.kind == "OBJECT_DECLARATION" && flag(node, "COMPANION_KEYWORD")) "Companion" else null
            return declared == name && visible(node, offset) && node.children.none { it.kind == "DOT" }
        }
        owner.forEachClassMember { member, block ->
            if (member.kind !in declarationKinds) return@forEachClassMember
            if (member.kind == "OBJECT_DECLARATION" && flag(member, "COMPANION_KEYWORD")) companions.add(member)
            val eligible = when {
                block != null -> !instance
                owner.kind == "OBJECT_DECLARATION" || callable -> true
                instance -> member.kind !in staticKinds
                else -> member.kind in staticKinds
            }
            if (eligible && matches(member)) direct.add(member)
        }
        if (instance || callable) {
            val constructor = owner.children.firstOrNull { it.kind == "PRIMARY_CONSTRUCTOR" }
            val parameters = constructor?.children?.firstOrNull { it.kind == "VALUE_PARAMETER_LIST" }?.children.orEmpty()
            parameters.filterTo(direct) { it.kind == "VALUE_PARAMETER" && matches(it) &&
                it.children.any { c -> c.kind == "VAL_KEYWORD" || c.kind == "VAR_KEYWORD" } }
        }
        if (direct.isNotEmpty() || instance) return direct
        return index.companionExtensions.members(owner, name)
            .ifEmpty { companions.flatMap { select(it, name, false, callable, offset) } }
    }
    private fun types(node: SyntaxNode, offset: Int, seen: Set<Int> = emptySet(), errorSafe: Boolean = false): List<SyntaxNode> {
        if (node.start in seen) return emptyList()
        if (node.kind in typeKinds) return listOf(node)
        val next = seen + node.start
        val annotation = node.declaredTypePath(errorSafe)
        val path = annotation ?: node.constructorPath()
        if (path == null) {
            if (node.kind != "PROPERTY") return emptyList()
            val initializer = node.children.dropWhile { it.kind != "EQ" }.drop(1).firstOrNull { it.children.isNotEmpty() }
            val alias = initializer?.takeIf { it.kind == "REFERENCE_EXPRESSION" }?.let(::id) ?: return emptyList()
            return declarations(alias).flatMap { types(it, offset, next, errorSafe) }
        }
        val bindings = declarations(path.first())
        if (annotation == null && bindings.any { it.kind !in typeKinds && it.kind != "TYPEALIAS" }) return emptyList()
        var current = bindings.filter { it.kind in typeKinds || it.kind == "TYPEALIAS" }
        for (token in path.drop(1)) current = current.flatMap { types(it, offset, next) }.flatMap { select(it, text(token), false, false, offset) }
        return current.flatMap { types(it, offset, next) }
    }
    private class Candidates(val nodes: List<SyntaxNode>, val needsWorkspace: Boolean = false)
    private fun pathTargets(path: List<SyntaxNode>, offset: Int, qualified: SyntaxNode): Candidates {
        if (path.isEmpty()) return Candidates(emptyList())
        var current = if (path.first().kind == "THIS_EXPRESSION") {
            val context = ancestors(offset)
            val owner = context.indexOfLast { it.kind in typeKinds }
            if (owner < 0 || context.drop(owner + 1).any { it.kind == "COMPANION_BLOCK" || it.kind == "FUNCTION_LITERAL" || (it.kind == "FUN" && it.children.any { c -> c.kind == "DOT" }) }) emptyList()
            else listOf(context[owner])
        } else declarations(path.first())
        var instance = path.first().kind == "THIS_EXPRESSION"
        val classPath = !instance && qualified.kind in qualifiedReferenceKinds &&
            (current.isEmpty() || current.singleOrNull()?.kind in staticKinds)
        var needsWorkspace = false
        for ((i, token) in path.drop(1).withIndex()) {
            val errorSafe = qualified.isErrorSafeReceiver(path[i])
            val selected = i == path.size - 2
            val callable = qualified.kind == "CALLABLE_REFERENCE_EXPRESSION" && selected
            current = if (i == 0 && current.isEmpty()) {
                // The external class may provide a companion block that outranks our extension.
                needsWorkspace = classPath && selected
                index.companionExtensions.external(path.first(), text(token))
            } else current.flatMap { declaration ->
                types(declaration, offset, errorSafe = errorSafe).flatMap { owner ->
                    val matches = select(owner, text(token), instance || declaration.kind !in staticKinds, callable, offset)
                    // A visible extension can outrank a companion object accessed via its class.
                    if (classPath && selected && owner.kind == "CLASS" && matches.any { member ->
                            val origin = owners[member.start]
                            (member.kind == "FUN" || member.kind == "PROPERTY") &&
                                origin?.kind == "OBJECT_DECLARATION" && flag(origin, "COMPANION_KEYWORD")
                        }) needsWorkspace = true
                    matches
                }
            }
            instance = false
        }
        return Candidates(current.filter { visible(it, offset) }.distinctBy { it.start }, needsWorkspace)
    }
    private fun lexical(token: SyntaxNode, context: List<SyntaxNode>): List<SyntaxNode> {
        val direct = declarations(token)
        // Captured locals are certain; a member across an unknown receiver is only a candidate.
        if (index.definitionsAt(token.start).isNotEmpty()) return direct
        // The property in a destructuring pattern belongs to the lambda argument.
        if (context.lastOrNull { it.kind != "IDENTIFIER" && it.kind != "REFERENCE_EXPRESSION" }?.kind == "DESTRUCTURING_DECLARATION_ENTRY") return emptyList()
        val possible = mutableListOf<SyntaxNode>()
        for ((i, node) in context.withIndex()) {
            if (node.kind != "FUNCTION_LITERAL") continue
            val callIndex = context.take(i).indexOfLast { it.kind == "CALL_EXPRESSION" }
            val qualified = context.getOrNull(callIndex - 1)?.takeIf { it.kind == "DOT_QUALIFIED_EXPRESSION" } ?: continue
            val receiver = qualified.children.firstOrNull { it.children.isNotEmpty() }?.navigationPath() ?: continue
            for (value in pathTargets(receiver, token.start, qualified).nodes) for (owner in types(value, token.start)) {
                possible.addAll(select(owner, text(token), true, false, token.start))
            }
        }
        return (possible + direct).distinctBy { it.start }
    }
    private fun target(node: SyntaxNode): DefinitionTarget? {
        val name = id(node) ?: node.children.firstOrNull { it.kind == "OBJECT_KEYWORD" } ?: return null
        return DefinitionTarget(node.start, node.end, name.start, name.end)
    }
    private fun destructuredProperty(source: SyntaxNode, token: SyntaxNode): List<DefinitionTarget> {
        val receiver = source.navigationPath()?.singleOrNull() ?: return emptyList()
        val declaration = declarations(receiver).singleOrNull() ?: return emptyList()
        if (source.kind == "CALL_EXPRESSION" && declaration.kind !in setOf("CLASS", "TYPEALIAS")) return emptyList()
        if (source.kind == "REFERENCE_EXPRESSION" && declaration.kind !in setOf("VALUE_PARAMETER", "PROPERTY", "OBJECT_DECLARATION")) return emptyList()
        val owner = types(declaration, token.start).singleOrNull() ?: return emptyList()
        return select(owner, text(token), instance = true, callable = false, token.start)
            .filter { it.kind == "PROPERTY" || it.kind == "VALUE_PARAMETER" }.mapNotNull(::target)
    }
    class Lookup(val offset: Int, val targets: List<DefinitionTarget> = emptyList(), val needsWorkspace: Boolean = false)
    private var lastLookup: Lookup? = null
    fun lookup(offset: Int): Lookup = lastLookup?.takeIf { it.offset == offset } ?: resolve(offset).also { lastLookup = it }
    private fun resolve(offset: Int): Lookup {
        val context = ancestors(offset)
        val token = context.lastOrNull()?.takeIf { it.kind == "IDENTIFIER" } ?: return Lookup(offset)
        if (context.any { it.kind in setOf("IMPORT_DIRECTIVE", "PACKAGE_DIRECTIVE") }) return Lookup(offset)
        context.destructuringSource()?.let { return Lookup(offset, destructuredProperty(it, token)) }
        val parameter = context.any { it.kind == "VALUE_ARGUMENT_NAME" }
        val selectedToken = if (parameter) context.lastOrNull { it.kind == "CALL_EXPRESSION" }?.navigationPath()?.lastOrNull() ?: return Lookup(offset) else token
        val selectedContext = if (parameter) ancestors(selectedToken.start) else context
        val qualified = selectedContext.firstOrNull { it.kind in navigationKinds && it.navigationPath()?.any { p -> p.start == selectedToken.start } == true }
        val path = qualified?.navigationPath()
        val position = path?.indexOfFirst { it.start == selectedToken.start } ?: -1
        fun hasReceiverCall(node: SyntaxNode): Boolean = (node.kind == "CALL_EXPRESSION" && node.end <= selectedToken.start) || node.children.any(::hasReceiverCall)
        val candidates = if (path != null && position > 0) {
            if (hasReceiverCall(qualified)) return Lookup(offset)
            pathTargets(path.take(position + 1), offset, qualified)
        } else Candidates(lexical(selectedToken, selectedContext))
        val targets = if (!parameter) {
            val resolved = candidates.nodes.mapNotNull(::target)
            if (resolved.isNotEmpty() || position > 0) resolved else index.navigationDefinitionsAt(offset)
        } else candidates.nodes.flatMap { declaration ->
            val callable = if (declaration.kind == "TYPEALIAS") types(declaration, offset) else listOf(declaration)
            callable.flatMap { node ->
                val owner = if (node.kind == "CLASS") node.children.firstOrNull { it.kind == "PRIMARY_CONSTRUCTOR" } else node.takeIf { it.kind == "FUN" }
                owner?.children?.firstOrNull { it.kind == "VALUE_PARAMETER_LIST" }?.children.orEmpty()
                    .filter { it.kind == "VALUE_PARAMETER" && id(it)?.let(::text) == text(token) }.mapNotNull(::target)
            }
        }.distinctBy { it.nameStart }
        return Lookup(offset, targets, targets.isNotEmpty() && candidates.needsWorkspace)
    }
}

private val typeKinds = setOf("CLASS", "OBJECT_DECLARATION")
private val staticKinds = typeKinds + setOf("TYPEALIAS", "ENUM_ENTRY")
private val declarationKinds = staticKinds + setOf("FUN", "PROPERTY", "VALUE_PARAMETER")
