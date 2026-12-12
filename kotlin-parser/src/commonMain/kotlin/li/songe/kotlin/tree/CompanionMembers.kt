package li.songe.kotlin.tree

internal fun SyntaxNode.isCompanionExtension(): Boolean =
    (kind == "FUN" || kind == "PROPERTY") && children.any { it.kind == "DOT" } &&
        children.firstOrNull { it.kind == "MODIFIER_LIST" }?.children?.any { it.kind == "COMPANION_KEYWORD" } == true

/** Companion blocks contribute members directly to their class, without a Companion object. */
internal inline fun SyntaxNode.forEachClassMember(visit: (member: SyntaxNode, companionBlock: SyntaxNode?) -> Unit) {
    for (child in children.firstOrNull { it.kind == "CLASS_BODY" }?.children.orEmpty()) {
        if (child.kind == "COMPANION_BLOCK") {
            for (member in child.children.firstOrNull { it.kind == "CLASS_BODY" }?.children.orEmpty()) visit(member, child)
        } else visit(child, null)
    }
}

/** Top-level companion extensions in this document, keyed by the class they extend. */
internal class CompanionExtensions(
    tree: SyntaxNode,
    private val source: String,
    private val index: DefinitionIndex,
    resolve: (List<SyntaxNode>) -> SyntaxNode?,
) {
    private val local = mutableMapOf<Pair<Int, String>, MutableList<SyntaxNode>>()
    private val external = mutableMapOf<Pair<String, String>, MutableList<SyntaxNode>>()
    private val owners = mutableMapOf<Int, SyntaxNode>()
    private fun text(token: SyntaxNode) = source.substring(token.start, token.end).removeSurrounding("`")

    init {
        val script = tree.children.firstOrNull { it.kind == "SCRIPT" }?.children?.firstOrNull { it.kind == "BLOCK" }
        for (node in (script ?: tree).children) {
            if (!node.isCompanionExtension()) continue
            val name = node.children.firstOrNull { it.kind == "IDENTIFIER" }?.let(::text) ?: continue
            val path = node.children.firstOrNull { it.kind == "TYPE_REFERENCE" }?.navigationPath() ?: continue
            val owner = resolve(path)
            if (owner != null) {
                owners[node.start] = owner
                local.getOrPut(owner.start to name) { mutableListOf() }.add(node)
            } else if (path.size == 1 && externalType(path.single())) {
                external.getOrPut(text(path.single()) to name) { mutableListOf() }.add(node)
            }
        }
    }

    fun members(owner: SyntaxNode, name: String): List<SyntaxNode> = local[owner.start to name].orEmpty()

    fun ownerOf(extension: SyntaxNode): SyntaxNode? = owners[extension.start]

    fun external(receiver: SyntaxNode, name: String): List<SyntaxNode> {
        if (external.isEmpty() || receiver.kind != "IDENTIFIER") return emptyList()
        val candidates = external[text(receiver) to name] ?: return emptyList()
        return if (externalType(receiver)) candidates else emptyList()
    }

    // A local value or type shadows the external receiver, even if its spelling is identical.
    private fun externalType(token: SyntaxNode): Boolean {
        val targets = index.definitionsAt(token.start)
        if (targets.isEmpty()) return index.externalReferenceAt(token.start) != null
        return targets.singleOrNull()?.let(index::isExplicitImport) == true
    }
}
