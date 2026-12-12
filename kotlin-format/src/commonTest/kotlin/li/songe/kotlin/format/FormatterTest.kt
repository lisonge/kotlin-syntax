package li.songe.kotlin.format

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails

class FormatterTest {
    @Test fun unicodeAndLineEndings() {
        val source = "fun f(){println(\"😀中文\")}\r\n"
        val expected = "fun f() {\r\n    println(\"😀中文\")\r\n}\r\n"
        assertEquals(expected, format(source))
        assertEquals(expected, format(expected))
    }
    @Test fun scriptAndStyle() {
        assertEquals("println(1 + 2)\n", format("println(1+2)", script = true))
        assertEquals("fun f() {\n  foo()\n}\n", format("fun f(){foo()}", formattingOptions(FormatStyle.GOOGLE)))
    }
    @Test fun unionTypesAndErrorSafeCalls() {
        val source = "fun read(x:Data|Missing|Failure):String?|Failure=x |. decode(1+2)?.text"
        val expected = "fun read(x: Data | Missing | Failure): String? | Failure = x|.decode(1 + 2)?.text\n"
        for (style in FormatStyle.entries) {
            val options = formattingOptions(style)
            assertEquals(expected, format(source, options))
            assertEquals(expected, format(expected, options))
        }
    }
    @Test fun nestedUnionPreservesImportsAndParentheses() {
        assertEquals("import a.Failure\n\ntypealias Result = List<(Data | Failure)?>\n",
            format("import a.Unused\nimport a.Failure\ntypealias Result=List<(Data|Failure)?>"))
    }
    @Test fun softKeywordsInEnumEntriesAndAfterDestructuring() {
        assertEquals("enum class E(val id: Int) {\n    open(1),\n    data(2),\n}\n",
            format("enum class E(val id:Int){open(1),data(2)}"))
        assertEquals("(val x, val y) = point\n\nget(x)\n",
            format("(val x,val y)=point\nget(x)", script = true))
    }
    @Test fun incompleteSourceIsRejected() {
        val inputs = listOf("fun {", "val a =", "/* unfinished", "val x = \"unfinished", "typealias R = A |", "val x = r|.")
        for (source in inputs) assertFails(source) { format(source) }
        assertFails { format("val x=1", formattingOptions().copy(maxWidth = 0)) }
    }
    @Test fun importsAndComments() {
        assertEquals("/** Uses [Foo]. */\nimport a.Foo\n\nfun f(): Foo = Foo()\n",
            format("/** Uses [Foo]. */\nimport z.Unused\nimport a.Foo\nfun f():Foo=Foo()"))
    }
    @Test fun destructuringPropertyImports() {
        val imports = "import a.ext\nimport a.left\nimport a.original as `when`\n"
        fun checkImports(statement: String, vararg expected: String) {
            val formatted = format(imports + "fun f(p: Point) { $statement }")
            assertEquals(expected.toList(), formatted.lines().filter { it.startsWith("import ") }, statement)
            assertEquals(formatted, format(formatted), statement)
        }
        checkImports("(val ext, val y) = p; println(y)", "import a.ext")
        checkImports("(var ext: Int, val y) = p", "import a.ext")
        checkImports("val (ext, y) = p", "import a.ext")
        checkImports("(val left = ext, val y) = p", "import a.ext")
        checkImports("(val `when`, val y) = p", "import a.original as `when`")
        checkImports("for ((val ext, val y) in listOf(p)) println(y)", "import a.ext")
        checkImports("listOf(p).map { (val ext, val y) -> y }", "import a.ext")
        checkImports("val [ext, y] = p")
        checkImports("[val ext, val y] = p")
    }
    @Test fun kdocLinksExcludeMarkdownTextAndCode() {
        assertEquals(setOf("Foo"), kdocReferences("/** [label][Foo] and `[Code]` */"))
        assertEquals(emptySet(), kdocReferences("/**\n * ```kotlin\n * [Code]\n * ```\n */"))
        assertEquals("import a.Foo\n\n/** [label][Foo] */\nfun f() {}\n",
            format("import a.Foo\nimport a.label\n/** [label][Foo] */\nfun f(){}"))
    }
}
