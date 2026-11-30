package com.eza.hyperglow

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Machine-enforced package DAG, monotonic Tarjan SCC cycle ratchet, and OEM host isolation gate.
 *
 * Wired directly into `:app:testDebugUnitTest` so every local and CI test run rejects new package
 * cycles, stale allowlist entries, cross-OEM imports, or upward imports from shared floors/core
 * into Xiaomi or Samsung host packages.
 */
class ArchitectureInvariantsTest {

    @Test
    fun packageGraphRespectsCycleRatchetAndOemBoundaries() {
        val appDir = resolveAppModuleDir()
        val javaRoot = File(appDir, "src/main/java")
        val aidlRoot = File(appDir, "src/main/aidl")
        assertTrue("Main source directory missing: ${javaRoot.absolutePath}", javaRoot.isDirectory)

        val (graph, evidence) = buildPackageGraph(javaRoot, aidlRoot)
        assertTrue("Expected production packages under $BASE_PACKAGE", graph.isNotEmpty())

        val violations = mutableListOf<String>()

        // 1. Direct mutual 2-cycle monotonic ratchet
        val actualPairs = linkedSetOf<Pair<String, String>>()
        for (a in graph.keys.sorted()) {
            for (b in graph.getValue(a).sorted()) {
                if (a < b && a in graph[b].orEmpty()) {
                    actualPairs.add(a to b)
                }
            }
        }
        (actualPairs - ALLOWED_PACKAGE_CYCLE_PAIRS).sortedWith(compareBy({ it.first }, { it.second }))
            .forEach { (a, b) -> violations.add("package-cycle-new: $a <-> $b") }
        (ALLOWED_PACKAGE_CYCLE_PAIRS - actualPairs).sortedWith(compareBy({ it.first }, { it.second }))
            .forEach { (a, b) ->
                violations.add("package-cycle-stale-allowlist: remove resolved pair ($a, $b)")
            }

        // 2. Tarjan SCC monotonic ratchet
        val sccs = findPackageSccs(graph)
        val actualSccMembers = sccs.flatten().toSet()
        val newScc = (actualSccMembers - ALLOWED_PACKAGE_SCC_MEMBERS).sorted()
        val staleScc = (ALLOWED_PACKAGE_SCC_MEMBERS - actualSccMembers).sorted()
        if (newScc.isNotEmpty()) {
            violations.add("package-scc-new: $newScc (sccs=$sccs)")
        }
        if (staleScc.isNotEmpty()) {
            violations.add("package-scc-stale-allowlist: remove resolved members $staleScc")
        }

        // 3. Hard OEM isolation: zero imports between Xiaomi and Samsung host packages
        for ((src, dsts) in graph.toSortedMap()) {
            for (dst in dsts.sorted()) {
                if ((isXiaomiPkg(src) && isSamsungPkg(dst)) || (isSamsungPkg(src) && isXiaomiPkg(dst))) {
                    val sample = evidence[src to dst]?.firstOrNull() ?: "?"
                    violations.add("oem-isolation-violation: $src -> $dst via $sample")
                }
            }
        }

        // 4. Zero upward imports from shared floors / host-neutral core into OEM packages
        for (src in graph.keys.sorted()) {
            if (src !in HOST_NEUTRAL_PACKAGES) continue
            for (dst in graph.getValue(src).sorted()) {
                if (isOemPkg(dst)) {
                    val sample = evidence[src to dst]?.firstOrNull() ?: "?"
                    violations.add("neutral-to-oem-violation: $src -> $dst via $sample")
                }
            }
        }

        // 5. Hard floor outgoing dependency ceilings
        for ((floorPkg, allowedDeps) in FLOOR_ALLOWED_DEPS.toSortedMap()) {
            val deps = graph[floorPkg] ?: continue
            for (dst in (deps - allowedDeps).sorted()) {
                val sample = evidence[floorPkg to dst]?.firstOrNull() ?: "?"
                violations.add(
                    "floor-boundary-violation: $floorPkg -> $dst (allowed=${allowedDeps.sorted()}) via $sample"
                )
            }
        }

        // 6. Pinned Xposed entry & bridge notification component contracts
        val initList = File(appDir, "src/main/resources/META-INF/xposed/java_init.list")
        if (!initList.isFile || !initList.readText().contains("com.eza.hyperglow.root.HookEntry")) {
            violations.add("pinned-contract: META-INF/xposed/java_init.list must keep HookEntry")
        }
        if (com.eza.hyperglow.aod.AodLyricBridgeService.MAIN_ACTIVITY_CLASS !=
            com.eza.hyperglow.ui.MainActivity::class.java.name
        ) {
            violations.add("pinned-contract: AodLyricBridgeService.MAIN_ACTIVITY_CLASS drifted from MainActivity")
        }

        assertTrue(
            "Architecture invariant violations (${violations.size}):\n" +
                violations.joinToString("\n"),
            violations.isEmpty()
        )
    }

    @Test
    fun kotlinStringTemplateExpressionsRemainInspectableWhileLiteralsAndEscapesAreBlanked() {
        val sample = """
            package com.eza.hyperglow.root.xiaomi.aod
            // com.eza.hyperglow.root.samsung.CommentOnly
            val literal = "com.eza.hyperglow.root.samsung.LiteralOnly"
            val escaped = "\${'$'}{com.eza.hyperglow.root.samsung.EscapedOnly}"
            val multiLiteral = ${'$'}${'$'}"${'$'}{com.eza.hyperglow.root.samsung.MultiDollarLiteralOnly}"
            val nested = "outer ${'$'}{run { val `}` = 1; "inner ${'$'}{com.eza.hyperglow.root.samsung.NestedHit}" }}"
            val raw = ${'"'}${'"'}${'"'}raw ${'$'}{com.eza.hyperglow.root.samsung.RawHit}${'"'}${'"'}${'"'}
            val multiHit = ${'$'}${'$'}"${'$'}${'$'}${'$'}{com.eza.hyperglow.root.`samsung`.MultiDollarHit}"
            import com.eza.hyperglow.root.`samsung`.`${'$'}S`
            val templateDollarHit = "${'$'}{com.eza.hyperglow.root.`samsung`.`${'$'}T`}"
        """.trimIndent()

        val stripped = stripCommentsAndStrings(sample, allowTemplates = true)
        val knownPackages = setOf(
            "com.eza.hyperglow.root.xiaomi.aod",
            "com.eza.hyperglow.root.samsung"
        )
        val matchedRefs = stripped.lines()
            .filterNot { it.trimStart().startsWith("package ") }
            .flatMap { line -> REF_REGEX.findAll(line).map { it.value }.toList() }

        assertFalse(stripped.contains("CommentOnly"))
        assertFalse(stripped.contains("LiteralOnly"))
        assertFalse(stripped.contains("EscapedOnly"))
        assertFalse(stripped.contains("MultiDollarLiteralOnly"))
        assertTrue(matchedRefs.contains("com.eza.hyperglow.root.samsung.NestedHit"))
        assertTrue(matchedRefs.contains("com.eza.hyperglow.root.samsung.RawHit"))
        assertTrue(matchedRefs.contains("com.eza.hyperglow.root.samsung.MultiDollarHit"))
        assertTrue(matchedRefs.contains("com.eza.hyperglow.root.samsung._S"))
        assertTrue(matchedRefs.contains("com.eza.hyperglow.root.samsung._T"))
        assertTrue(
            matchedRefs.all { ref ->
                resolveTargetPackage(ref, knownPackages) == "com.eza.hyperglow.root.samsung"
            }
        )
    }

    private fun resolveAppModuleDir(): File {
        val cwd = File(System.getProperty("user.dir") ?: ".")
        if (File(cwd, "src/main/java").isDirectory) return cwd
        val nested = File(cwd, "app")
        if (File(nested, "src/main/java").isDirectory) return nested
        error("Could not locate app module directory from ${cwd.absolutePath}")
    }

    private fun buildPackageGraph(
        javaRoot: File,
        aidlRoot: File
    ): Pair<Map<String, Set<String>>, Map<Pair<String, String>, List<String>>> {
        val pkgRegex = Regex("""^\s*package\s+([\w.]+)""", RegexOption.MULTILINE)
        val refRegex = REF_REGEX

        val sourceFiles = javaRoot.walkTopDown()
            .filter { it.isFile && (it.extension == "kt" || it.extension == "java") }
            .sortedBy { it.path }
            .toList()

        val knownPackages = linkedSetOf<String>()
        val parsed = ArrayList<Triple<File, String, String>>(sourceFiles.size)
        for (file in sourceFiles) {
            val stripped = stripCommentsAndStrings(
                file.readText(),
                allowTemplates = file.extension == "kt"
            )
            val fullPkg = pkgRegex.find(stripped)?.groupValues?.get(1) ?: continue
            if (fullPkg != BASE_PACKAGE && !fullPkg.startsWith("$BASE_PACKAGE.")) continue
            knownPackages.add(fullPkg)
            parsed.add(Triple(file, fullPkg, stripped))
        }
        if (aidlRoot.isDirectory) {
            aidlRoot.walkTopDown().filter { it.isFile && it.extension == "aidl" }.forEach { file ->
                val fullPkg = pkgRegex.find(file.readText())?.groupValues?.get(1) ?: return@forEach
                if (fullPkg == BASE_PACKAGE || fullPkg.startsWith("$BASE_PACKAGE.")) {
                    knownPackages.add(fullPkg)
                }
            }
        }

        val graph = linkedMapOf<String, MutableSet<String>>()
        for (pkg in knownPackages.sorted()) {
            graph[shortPackage(pkg)] = linkedSetOf()
        }
        val evidence = linkedMapOf<Pair<String, String>, MutableList<String>>()
        val pkgLinePrefix = Regex("""^\s*package\s+""")

        for ((file, fullPkg, stripped) in parsed) {
            val src = shortPackage(fullPkg)
            stripped.lines().forEachIndexed { zeroIdx, line ->
                if (pkgLinePrefix.containsMatchIn(line)) return@forEachIndexed
                for (match in refRegex.findAll(line)) {
                    val targetFull = resolveTargetPackage(match.value, knownPackages) ?: continue
                    if (targetFull == fullPkg) continue
                    val dst = shortPackage(targetFull)
                    graph.getValue(src).add(dst)
                    evidence.getOrPut(src to dst) { mutableListOf() }
                        .add("${file.name}:${zeroIdx + 1} (${match.value})")
                }
            }
        }
        return graph to evidence
    }

    private fun resolveTargetPackage(ref: String, knownPackages: Set<String>): String? {
        val prefix = "$BASE_PACKAGE."
        if (!ref.startsWith(prefix)) return null
        val first = ref.removePrefix(prefix).substringBefore('.')
        if (first in GENERATED_ROOT_SYMBOLS) return null
        if (ref.endsWith(".*")) {
            val candidate = ref.removeSuffix(".*")
            if (candidate in knownPackages) return candidate
        }
        val parts = ref.split('.')
        for (end in parts.size - 1 downTo 1) {
            val candidate = parts.subList(0, end).joinToString(".")
            if (candidate in knownPackages) return candidate
        }
        return null
    }

    private fun shortPackage(fullPkg: String): String =
        if (fullPkg == BASE_PACKAGE) "(root)" else fullPkg.removePrefix("$BASE_PACKAGE.")

    private fun findPackageSccs(graph: Map<String, Set<String>>): List<List<String>> {
        var nextIndex = 0
        val indices = HashMap<String, Int>()
        val lowlink = HashMap<String, Int>()
        val stack = ArrayDeque<String>()
        val onStack = HashSet<String>()
        val sccs = ArrayList<List<String>>()

        fun strongConnect(node: String) {
            indices[node] = nextIndex
            lowlink[node] = nextIndex
            nextIndex++
            stack.addLast(node)
            onStack.add(node)
            for (neighbor in graph[node].orEmpty().sorted()) {
                if (neighbor !in indices) {
                    strongConnect(neighbor)
                    lowlink[node] = minOf(lowlink.getValue(node), lowlink.getValue(neighbor))
                } else if (neighbor in onStack) {
                    lowlink[node] = minOf(lowlink.getValue(node), indices.getValue(neighbor))
                }
            }
            if (lowlink[node] == indices[node]) {
                val component = ArrayList<String>()
                while (true) {
                    val member = stack.removeLast()
                    onStack.remove(member)
                    component.add(member)
                    if (member == node) break
                }
                if (component.size > 1) {
                    sccs.add(component.sorted())
                }
            }
        }

        for (node in graph.keys.sorted()) {
            if (node !in indices) strongConnect(node)
        }
        return sccs.sortedBy { it.first() }
    }

    private sealed class ScanMode {
        class Code(var braceDepth: Int) : ScanMode()
        class Str(val dollars: Int) : ScanMode()
        class Triple(val dollars: Int) : ScanMode()
    }

    private fun hasDollarTemplateStart(source: String, index: Int, dollars: Int): Boolean {
        if (index + dollars >= source.length || source[index + dollars] != '{') return false
        for (offset in 0 until dollars) {
            if (source[index + offset] != '$') return false
        }
        return true
    }

    private fun stripCommentsAndStrings(source: String, allowTemplates: Boolean = true): String {
        val out = StringBuilder(source.length)
        var i = 0
        val n = source.length
        var blockDepth = 0
        var inLine = false
        var inChar = false
        var inBacktick = false
        val modes = ArrayDeque<ScanMode>()
        modes.addLast(ScanMode.Code(0))
        while (i < n) {
            val ch = source[i]
            val nxt = if (i + 1 < n) source[i + 1] else '\u0000'
            val hasTriple = i + 2 < n && ch == '"' && source[i + 1] == '"' && source[i + 2] == '"'
            when {
                inLine -> {
                    if (ch == '\n') {
                        inLine = false
                        out.append('\n')
                    }
                    i++
                }
                blockDepth > 0 -> {
                    if (ch == '/' && nxt == '*') {
                        blockDepth++
                        i += 2
                    } else if (ch == '*' && nxt == '/') {
                        blockDepth--
                        i += 2
                    } else {
                        if (ch == '\n') out.append('\n')
                        i++
                    }
                }
                inChar -> {
                    if (ch == '\\' && i + 1 < n) {
                        i += 2
                    } else if (ch == '\'') {
                        inChar = false
                        out.append(' ')
                        i++
                    } else {
                        if (ch == '\n') out.append('\n')
                        i++
                    }
                }
                inBacktick -> {
                    if (ch == '`') {
                        inBacktick = false
                        i++
                    } else if (ch == '\n') {
                        inBacktick = false
                        out.append('\n')
                        i++
                    } else if (ch.isLetterOrDigit() || ch == '_') {
                        out.append(ch)
                        i++
                    } else {
                        out.append('_')
                        i++
                    }
                }
                modes.last() is ScanMode.Triple -> {
                    val dollars = (modes.last() as ScanMode.Triple).dollars
                    if (allowTemplates && ch == '$' && hasDollarTemplateStart(source, i, dollars)) {
                        out.append(' ')
                        modes.addLast(ScanMode.Code(1))
                        i += dollars + 1
                    } else if (hasTriple && (i + 3 >= n || source[i + 3] != '"')) {
                        modes.removeLast()
                        out.append(' ')
                        i += 3
                    } else {
                        if (ch == '\n') out.append('\n')
                        i++
                    }
                }
                modes.last() is ScanMode.Str -> {
                    val dollars = (modes.last() as ScanMode.Str).dollars
                    if (ch == '\\' && i + 1 < n) {
                        i += 2
                    } else if (allowTemplates && ch == '$' && hasDollarTemplateStart(source, i, dollars)) {
                        out.append(' ')
                        modes.addLast(ScanMode.Code(1))
                        i += dollars + 1
                    } else if (ch == '"') {
                        modes.removeLast()
                        out.append(' ')
                        i++
                    } else {
                        if (ch == '\n') out.append('\n')
                        i++
                    }
                }
                ch == '/' && nxt == '/' -> {
                    inLine = true
                    i += 2
                }
                ch == '/' && nxt == '*' -> {
                    blockDepth = 1
                    i += 2
                }
                allowTemplates && ch == '$' -> {
                    var k = 1
                    while (i + k < n && source[i + k] == '$') k++
                    if (i + k + 2 < n &&
                        source[i + k] == '"' &&
                        source[i + k + 1] == '"' &&
                        source[i + k + 2] == '"'
                    ) {
                        modes.addLast(ScanMode.Triple(k))
                        i += k + 3
                    } else if (i + k < n && source[i + k] == '"') {
                        modes.addLast(ScanMode.Str(k))
                        i += k + 1
                    } else {
                        out.append(ch)
                        i++
                    }
                }
                hasTriple -> {
                    modes.addLast(ScanMode.Triple(1))
                    i += 3
                }
                ch == '"' -> {
                    modes.addLast(ScanMode.Str(1))
                    i++
                }
                ch == '\'' -> {
                    inChar = true
                    i++
                }
                allowTemplates && ch == '`' -> {
                    inBacktick = true
                    i++
                }
                modes.size > 1 && ch == '{' -> {
                    (modes.last() as ScanMode.Code).braceDepth++
                    out.append(ch)
                    i++
                }
                modes.size > 1 && ch == '}' -> {
                    val code = modes.last() as ScanMode.Code
                    code.braceDepth--
                    if (code.braceDepth == 0) {
                        modes.removeLast()
                        out.append(' ')
                    } else {
                        out.append(ch)
                    }
                    i++
                }
                else -> {
                    out.append(ch)
                    i++
                }
            }
        }
        return out.toString()
    }

    private fun isXiaomiPkg(pkg: String): Boolean =
        pkg == "root.xiaomi" || pkg.startsWith("root.xiaomi.")

    private fun isSamsungPkg(pkg: String): Boolean =
        pkg == "root.samsung" || pkg.startsWith("root.samsung.")

    private fun isOemPkg(pkg: String): Boolean = isXiaomiPkg(pkg) || isSamsungPkg(pkg)

    companion object {
        private const val BASE_PACKAGE = "com.eza.hyperglow"
        private val REF_REGEX = Regex("""\bcom\.eza\.hyperglow(?:\.[\p{L}\p{N}_*$]+)+""")
        private val GENERATED_ROOT_SYMBOLS = setOf("BuildConfig", "R")

        private val ALLOWED_PACKAGE_CYCLE_PAIRS: Set<Pair<String, String>> = emptySet()

        private val ALLOWED_PACKAGE_SCC_MEMBERS: Set<String> = emptySet()

        private val HOST_NEUTRAL_PACKAGES: Set<String> = setOf(
            "logging",
            "customization",
            "bridge",
            "producer",
            "aod",
            "diagnostics",
            "update",
            "ui",
            "root.utils",
            "root.platform",
            "root.symbols",
            "root.capability",
            "root.surface",
            "root.customization",
            "root.projection",
            "root.render",
            "root.aod"
        )

        private val FLOOR_ALLOWED_DEPS: Map<String, Set<String>> = mapOf(
            "logging" to emptySet(),
            "customization" to emptySet(),
            "root.utils" to emptySet(),
            "root.capability" to emptySet(),
            "root.surface" to setOf("customization"),
            "root.customization" to setOf("customization", "root.surface"),
            "root.platform" to setOf("logging", "root.capability"),
            "root.symbols" to setOf("root.platform"),
            "root.projection" to setOf(
                "logging",
                "aod",
                "customization",
                "root.capability",
                "root.customization",
                "root.platform",
                "root.surface"
            ),
            "root.render" to setOf("customization", "root.platform", "root.projection", "root.surface"),
            "root.aod" to setOf(
                "customization",
                "root.capability",
                "root.platform",
                "root.projection",
                "root.render",
                "root.surface"
            ),
            "root" to setOf(
                "root.capability",
                "root.platform",
                "root.projection",
                "root.render",
                "root.symbols",
                "root.xiaomi",
                "root.samsung"
            )
        )
    }
}
