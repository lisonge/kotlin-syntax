package li.songe.kotlin.parsing

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import li.songe.kotlin.tree.SyntaxNode

class ParserTest {
    @Test fun unionGroupsIntersectionsAndErrorSafeAccessKeepsItsOperator() {
        val source = "val x: T & Any | E | F? = load()\n|.read()"
        val property = parseFile(source).children.single { it.kind == "PROPERTY" }
        val type = property.children.single { it.kind == "TYPE_REFERENCE" }
        val union = type.children.single { it.kind == "UNION_TYPE" }
        val branches = union.children.filter { it.kind == "TYPE_REFERENCE" }
        assertEquals(listOf("T & Any", "E", "F?"), branches.map { source.substring(it.start, it.end) })
        assertEquals("INTERSECTION_TYPE", branches.first().children.single().kind)
        val access = property.children.single { it.kind == "ERROR_SAFE_ACCESS_EXPRESSION" }
        val operator = access.children.single { it.kind == "ERROR_SAFE_ACCESS" }
        assertEquals("|.", source.substring(operator.start, operator.end))
    }

    @Test fun supportedTreesAreLossless() {
        for ((source, script) in ParserCases.sources.map { it to false } + ControlCases.scripts.map { it to true }) {
            val tree = if (script) parseScript(source) else parseFile(source)
            fun leaves(node: SyntaxNode): String {
                assertTrue(node.start <= node.end && node.end <= source.length)
                return if (node.children.isEmpty()) source.substring(node.start, node.end)
                else node.children.joinToString("") { leaves(it) }
            }
            assertEquals(source, leaves(tree), source)
        }
    }
}
