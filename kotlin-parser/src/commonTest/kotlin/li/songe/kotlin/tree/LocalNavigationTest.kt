package li.songe.kotlin.tree

import li.songe.kotlin.parsing.IncrementalDocument
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertContentEquals
import kotlin.test.assertNotEquals

class LocalNavigationTest {
    @Test fun fileDeclarationsAcrossUnknownReceivers() {
        check("val «appScope» by lazy { MainScope() }; class App : Application() { fun f() { Thread.handler { t, e -> ‹appScope›.launch() } } }")
        check("val appScope = scope; class App : Base() { fun f(«appScope»: Any) = handler { ‹appScope›.launch() } }")
        check("val appScope = scope; fun f() = handler { «appScope» -> ‹appScope›.launch() }")
        check("val «value» = 1; class R { val «value» = 2 }; fun f(r: R) = r.run { ‹value› }")
        check("fun «save»() {}; fun f() = handler { ::‹save› }")
        check("import other.appScope; val appScope = scope; fun f() = handler { ‹appScope›.launch() }")
        val source = "val appScope = scope; fun f() = handler { appScope.launch() }"
        val document = IncrementalDocument(source)
        assertEquals(emptyList(), DefinitionIndex(document.tree, source).definitionsAt(source.lastIndexOf("appScope")))
    }
    private fun check(marked: String) {
        val expected = mutableListOf<Int>()
        val source = StringBuilder()
        var query = -1
        var copied = 0
        for (match in Regex("«([^»]*)»|‹([^›]*)›").findAll(marked)) {
            source.append(marked.substring(copied, match.range.first))
            if (match.value.startsWith("«")) expected.add(source.length) else query = source.length
            source.append(match.groupValues[1].ifEmpty { match.groupValues[2] })
            copied = match.range.last + 1
        }
        source.append(marked.substring(copied))
        val document = IncrementalDocument(source.toString())
        val highlights = document.classificationData().copyOf()
        assertEquals(expected.sorted(), document.definitionsAt(query).map { it.nameStart }.sorted(), marked)
        assertEquals(expected.sorted(), document.definitionsAt(query).map { it.nameStart }.sorted(), "cached: $marked")
        assertContentEquals(highlights, document.classificationData())
        document.edit(0, 0, "// edit\n")
        assertEquals(expected.map { it + 8 }.sorted(), document.definitionsAt(query + 8).map { it.nameStart }.sorted(), "edited: $marked")
    }

    @Test fun localIdentityAndVisibility() {
        check("class User { fun save() {} }; fun f() { class User { fun «save»() {} }; val user = User(); user.‹save›() }")
        check("class User { fun save() {} }; fun f() { class User { fun «save»() {} }; val user = User(); val alias = user; alias.‹save›() }")
        check("class User { fun save() {} }; fun f() { class User { fun «save»() {} }; fun g(user: User) = user.‹save›() }")
        check("class User { private fun save() {} }; fun f(user: User) = user.‹save›()")
        check("class User { private fun «save»() {}; fun f(user: User) = user.‹save›() }")
        check("object Store { private object Inner { fun save() {} } }; fun f() = Store.Inner.‹save›()")
        check("class User { fun save() {} }; fun User() = 1; fun f() { val user = User(); user.‹save›() }")
    }

    @Test fun errorSafeAccessAndUnionReferences() {
        check("class «Missing»; fun f(u: User | ‹Missing›) = u")
        check("class User(val «name»: String); fun f(u: User | Missing) = u|.‹name›")
        check("class User(val name: String); fun f(u: User | Missing) = u.‹name›")
        check("class User { fun «save»() {} }; class Box(val u: User | Missing); fun f(b: Box) = b.u|.‹save›()")
        check("class User { fun «save»() {} }; class Box(val u: User); fun f(b: Box | Missing) = b|.u.‹save›()")
        check("fun foo() = 1; fun f(u: External | Missing) = u|.‹foo›()")
        check("fun f(«x»: Int, u: External | Missing) = u|.foo(‹x›)")
    }

    @Test fun companionBlocksAndExtensionsUseClassIdentity() {
        check("class User { companion { fun «create»() = User() } }; val u = User.‹create›()")
        check("class User { companion { val «kind» = 1 } }; val k = User::‹kind›")
        check("class User { companion { fun create() = User() } }; fun f(u: User) = u.‹create›()")
        check("class User { companion { private fun create() = User() } }; val u = User.‹create›()")
        check("class User; companion fun User.«create»() = User(); val u = User.‹create›()")
        check("class User; companion fun User.create(«id»: Int) = User(); val u = User.create(‹id› = 1)")
        check("class User; companion val User.«kind» get() = 1; val x = User.‹kind›")
        check("class User; companion fun User.create() = User(); fun f(u: User) = u.‹create›()")
        check("class User; companion fun User.create() = User(); fun f() { class User; User.‹create›() }")
        check("class User; companion fun User.create() = User(); fun f(User: User) = User.‹create›()")
        check("class User { companion { fun «create»() {} } }; companion fun User.create() {}; val x = User.‹create›()")
        check("class User { companion object { fun create() {} } }; companion fun User.«create»() {}; val x = User.‹create›()")
        check("class A { class User }; companion fun A.User.«create»() {}; val x = A.User.‹create›()")
        check("class User; typealias Account = User; companion fun Account.«create»() {}; val x = User.‹create›()")
        check("companion fun String.«create»() = 1; val x = String.‹create›()")
        check("import lib.User as U; companion fun U.«create»() = 1; val x = U.‹create›()")
        check("import lib.User; companion fun User.create() = 1; fun f(User: Any) = User.‹create›()")
        check("class User(val id: Int) { companion { fun create() = this.‹id› } }")
    }

    @Test fun workspaceMayOverrideQualifiedCompanionCandidates() {
        fun verify(source: String, expected: Boolean, vararg names: String) {
            val document = IncrementalDocument(source)
            for (name in names) {
                val offset = source.lastIndexOf(name)
                assertEquals(expected, document.definitionNeedsWorkspace(offset), "$name in $source")
                assertEquals(listOf(source.indexOf(name)), document.definitionsAt(offset).map { it.nameStart }, source)
                assertEquals(expected, document.definitionNeedsWorkspace(offset), source)
                if (expected) assertNotEquals("null", document.navigationQueryAt(offset), source)
            }
        }
        verify("import lib.User as U; companion fun U.make(id: Int) = 1; val u = U.make(id = 1)", true, "make", "id")
        verify("companion val String.kind get() = 1; val k = String.kind", true, "kind")
        verify("class C { companion object { val kind = 1 } }; val k = C.kind", true, "kind")
        verify("class C { companion object { val kind = 1 } }; val k = C.Companion.kind", false, "kind")
        check("class C { companion «object» { val kind = 1 } }; val k = C.‹Companion›.kind")
        val named = "class C { companion object Maker { fun make(id: Int) {} } }; "
        verify(named + "val x = C.make(id = 1)", true, "make", "id")
        verify(named + "val x = C::make", true, "make")
        verify(named + "val x = C.Maker.make(id = 1)", false, "make", "id")
        verify("class C { companion { fun make(id: Int) {} } }; val x = C.make(id = 1)", false, "make", "id")
        verify("class C; companion fun C.make(id: Int) {}; val x = C.make(id = 1)", false, "make", "id")
        verify("class C { fun make(id: Int) {} }; fun f(c: C) = c.make(id = 1)", false, "make", "id")
        verify("fun make(id: Int) {}; val x = make(id = 1)", false, "make", "id")
    }

    @Test fun workspaceHintTracksTheSelectedOffsetAndEdits() {
        val source = "class C { companion object { fun make(id: Int) {} } }; val x = C.make(other = 1)"
        val document = IncrementalDocument(source)
        val offset = source.lastIndexOf("make")
        assertEquals(true, document.definitionNeedsWorkspace(offset))
        assertEquals(false, document.definitionNeedsWorkspace(source.indexOf("other")))
        assertEquals(false, document.definitionNeedsWorkspace(source.indexOf("make")))
        assertEquals(true, document.definitionNeedsWorkspace(offset))
        val start = source.indexOf("object")
        document.edit(start, start + 6, "      ")
        assertEquals(false, document.definitionNeedsWorkspace(offset))
        assertEquals(source.indexOf("make"), document.definitionsAt(offset).single().nameStart)
    }

    @Test fun destructuringSelectsOnlyThePropertyOnTheKnownValue() {
        check("class P(val «x»: Int); fun f(p: P) { val x = 1; (val left = ‹x›) = p }")
        check("class P(val «x»: Int); fun f() { (val left = ‹x›) = P(1) }")
        check("class P { val «x» = 1 }; fun f() { val p = P(); (val left = ‹x›) = p }")
        check("class P { private val x = 1 }; fun f(p: P) { (val left = ‹x›) = p }")
        check("class P { fun x() {} }; fun f(p: P) { (val left = ‹x›) = p }")
        check("class P(val x: Int); fun load(): P = TODO(); fun f() { (val left = ‹x›) = load() }")
    }

    @Test fun memberReferencesAndReceiverCandidates() {
        check("object S { val «value» = 1; fun f() = lock { ‹value› } }")
        check("object S { fun «save»() {}; fun f() = lock { ::‹save› } }")
        check("class User { fun «save»() {} }; val ref = User::‹save›")
        check("class User { fun «save»() {} }; fun f(user: User) = user::‹save›")
        check("class R { fun «save»() {} }; object S { fun «save»() {}; fun f(r: R) = r.run { ‹save›() } }")
        check("class R { fun save() {} }; object S { fun save() {}; fun f(r: R, «save»: () -> Unit) = r.run { ‹save›() } }")
    }

    @Test fun namedParametersAndAliases() {
        check("object S { fun save(«x»: Int) {}; fun f() = lock { save(‹x› = 1) } }")
        check("fun save(«x»: Int) {}; fun save(«x»: String) {}; fun f() = save(‹x› = 1)")
        check("fun f() { fun save(«x»: Int) {}; save(‹x› = 1) }")
        check("class User(val «name»: String); typealias Account = User; val a = Account(‹name› = \"a\")")
        check("class R { fun save(«x»: Int) {} }; object S { fun save(«x»: Int) {}; fun f(r: R) = r.run { save(‹x› = 1) } }")
        check("typealias A = B; typealias B = A; val a = A(‹x› = 1)")
    }
}
