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

        // 6. Pinned Xposed entry, ProGuard, manifest, AIDL ABI, docs classification & bridge contracts
        val initList = File(appDir, "src/main/resources/META-INF/xposed/java_init.list")
        if (!initList.isFile || !initList.readText().contains("com.eza.hyperglow.root.HookEntry")) {
            violations.add("pinned-contract: META-INF/xposed/java_init.list must keep HookEntry")
        }
        val proguard = File(appDir, "proguard-rules.pro")
        if (!proguard.isFile) {
            violations.add("pinned-contract: app/proguard-rules.pro missing")
        } else {
            val pgText = proguard.readText()
            listOf(
                "com.eza.hyperglow.root.HookEntry",
                "com.eza.hyperglow.diagnostics.SpicySetupProbe"
            ).forEach { required ->
                if (!pgText.contains(required)) {
                    violations.add("pinned-contract: proguard-rules.pro missing keep for $required")
                }
            }
        }
        if (com.eza.hyperglow.aod.AodLyricBridgeService.MAIN_ACTIVITY_CLASS !=
            com.eza.hyperglow.ui.MainActivity::class.java.name
        ) {
            violations.add("pinned-contract: AodLyricBridgeService.MAIN_ACTIVITY_CLASS drifted from MainActivity")
        }

        violations.addAll(checkManifestAndXposedContracts(appDir))
        violations.addAll(checkAidlAbi(aidlRoot))
        violations.addAll(checkSourceHygieneAndProcessBoundaries(javaRoot))
        violations.addAll(checkTestSecretLiterals(File(appDir, "src/test/java")))
        violations.addAll(checkDocsClassificationAndPrivacy(appDir.parentFile))

        assertTrue(
            "Architecture invariant violations (${violations.size}):\n" +
                violations.joinToString("\n"),
            violations.isEmpty()
        )
    }

    @Test
    fun manifestAidlHygieneAndDocsChecksRejectViolationsAndAcceptValidFixtures() {
        val tempRoot = kotlin.io.path.createTempDirectory("hyperglow-invariants-test").toFile()
        try {
            val appDir = File(tempRoot, "app")
            val javaRoot = File(appDir, "src/main/java")
            val aidlRoot = File(appDir, "src/main/aidl")

            fun write(base: File, rel: String, content: String) {
                val target = File(base, rel)
                target.parentFile?.mkdirs()
                target.writeText(content)
            }

            // Clean manifest + scope
            write(
                appDir,
                "src/main/AndroidManifest.xml",
                "<manifest><!-- POST_NOTIFICATIONS deliberately absent --><application /></manifest>"
            )
            write(appDir, "src/main/resources/META-INF/xposed/scope.list", "com.android.systemui\n")
            assertTrue(checkManifestAndXposedContracts(appDir).isEmpty())

            // Violating manifest + scope
            write(
                appDir,
                "src/main/AndroidManifest.xml",
                """<manifest><uses-permission android:name="android.permission.POST_NOTIFICATIONS" />""" +
                    """<application android:forceQueryable="true"><receiver android:name=".bridge.SpotifyPackageReceiver" /></application></manifest>"""
            )
            write(
                appDir,
                "src/main/resources/META-INF/xposed/scope.list",
                "com.android.systemui\ncom.spotify.music\n"
            )
            val manifestViolations = checkManifestAndXposedContracts(appDir)
            assertTrue(manifestViolations.any { it.contains("POST_NOTIFICATIONS") })
            assertTrue(manifestViolations.any { it.contains("forceQueryable") })
            assertTrue(manifestViolations.any { it.contains("SpotifyPackageReceiver") })
            assertTrue(manifestViolations.any { it.contains("scope.list") })

            // Clean AIDL (including additive trailing method)
            write(
                aidlRoot,
                "com/eza/hyperglow/aod/IAodLyricBridge.aidl",
                "interface IAodLyricBridge { oneway void registerCallback(int a); oneway void unregisterCallback(int a); oneway void reportCapabilities(int a); oneway void extra(); }"
            )
            write(
                aidlRoot,
                "com/eza/hyperglow/aod/IAodLyricCallback.aidl",
                "oneway interface IAodLyricCallback { void onState(int a); void onConfiguration(int a); }"
            )
            write(
                aidlRoot,
                "com/eza/hyperglow/bridge/ISpicyLyricBridge.aidl",
                "oneway interface ISpicyLyricBridge { void publishState(int a); void publishDocument(int a); void clearState(int a); }"
            )
            assertTrue(checkAidlAbi(aidlRoot).isEmpty())

            // Reordered AIDL must fail
            write(
                aidlRoot,
                "com/eza/hyperglow/aod/IAodLyricCallback.aidl",
                "oneway interface IAodLyricCallback { void onConfiguration(int a); void onState(int a); }"
            )
            assertTrue(checkAidlAbi(aidlRoot).any { it.contains("aidl-abi-order-violation") })

            // Clean Kotlin hygiene & process boundary
            write(
                javaRoot,
                "com/eza/hyperglow/root/aod/Clean.kt",
                "package com.eza.hyperglow.root.aod\nobject Clean\n"
            )
            assertTrue(
                checkSourceHygieneAndProcessBoundaries(javaRoot, emptyMap(), emptyMap()).isEmpty()
            )

            // Violating Kotlin hygiene & process boundary
            write(
                javaRoot,
                "com/eza/hyperglow/root/aod/Violations.kt",
                "package com.eza.hyperglow.root.aod\n" +
                    "import java.util.*\n" +
                    "\tfun bad(chain: Any, x: String?) {\n" +
                    "    getSharedPreferences()\n" +
                    "    chain.args[0] = 1\n" +
                    "    try { x!! } catch (_: Exception) {}\n" +
                    "}\n"
            )
            val hygieneViolations =
                checkSourceHygieneAndProcessBoundaries(javaRoot, emptyMap(), emptyMap())
            assertTrue(hygieneViolations.any { it.contains("style-tabs-forbidden") })
            assertTrue(hygieneViolations.any { it.contains("style-wildcard-import-forbidden") })
            assertTrue(hygieneViolations.any { it.contains("systemui-process-boundary-violation") })
            assertTrue(hygieneViolations.any { it.contains("hook-chain-args-mutation-forbidden") })
            assertTrue(hygieneViolations.any { it.contains("style-not-null-ratchet") })
            assertTrue(hygieneViolations.any { it.contains("style-empty-catch-ratchet") })

            // Docs classification & private markers (synthetic fixture; no real personal markers)
            write(
                tempRoot,
                "scripts/deploy-public-mirror.sh",
                "PUBLIC_DOCS=(\n  ARCHITECTURE.md\n)\n"
            )
            write(
                tempRoot,
                "scripts/private-markers.txt",
                "# Synthetic marker fixture\nINTERNAL_FIXTURE_MARKER\n"
            )
            write(tempRoot, "docs/ARCHITECTURE.md", "# Clean public doc\n")
            write(tempRoot, "app/src/test/java/CleanMarkerTest.kt", "class CleanMarkerTest\n")
            assertTrue(checkDocsClassificationAndPrivacy(tempRoot).isEmpty())

            write(tempRoot, "docs/UNLISTED.md", "# Unlisted doc\n")
            write(tempRoot, "docs/ARCHITECTURE.md", "# Leaked internal_fixture_marker\n")
            write(
                tempRoot,
                "app/src/test/java/LeakedMarkerTest.kt",
                "val leaked = \"internal_fixture_marker\"\n"
            )
            val docViolations = checkDocsClassificationAndPrivacy(tempRoot)
            assertTrue(docViolations.any { it.contains("docs-classification") })
            assertTrue(docViolations.any { it.contains("public-doc-private-marker") })
            assertTrue(docViolations.any { it.contains("exported-test-private-marker") })

            // Test raw secret literal check (accepts synthetic, rejects raw literal)
            val testRoot = File(appDir, "src/test/java")
            write(
                testRoot,
                "com/eza/hyperglow/CleanTest.kt",
                """val tok = listOf("sk", "abcdefghijklmnopqrstuvwxyz123456").joinToString("-")"""
            )
            assertTrue(checkTestSecretLiterals(testRoot).isEmpty())
            val badToken = listOf("sk", "abcdefghijklmnopqrstuvwxyz123456").joinToString("-")
            write(testRoot, "com/eza/hyperglow/BadSecretTest.kt", "val raw = \"$badToken\"\n")
            assertTrue(checkTestSecretLiterals(testRoot).any { it.contains("test-raw-secret-literal") })
        } finally {
            tempRoot.deleteRecursively()
        }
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

    private fun checkManifestAndXposedContracts(appDir: File): List<String> {
        val violations = mutableListOf<String>()
        val manifest = File(appDir, "src/main/AndroidManifest.xml")
        if (!manifest.isFile) {
            violations.add("manifest-contract: app/src/main/AndroidManifest.xml missing")
        } else {
            val active = XML_COMMENT_REGEX.replace(manifest.readText(), "")
            if (active.contains("android.permission.POST_NOTIFICATIONS")) {
                violations.add("manifest-contract: AndroidManifest.xml must not declare POST_NOTIFICATIONS")
            }
            if (active.contains("android:forceQueryable")) {
                violations.add("manifest-contract: AndroidManifest.xml must not declare android:forceQueryable")
            }
            if (active.contains("SpotifyPackageReceiver")) {
                violations.add("manifest-contract: AndroidManifest.xml must not declare static SpotifyPackageReceiver")
            }
        }
        val scopeList = File(appDir, "src/main/resources/META-INF/xposed/scope.list")
        if (!scopeList.isFile) {
            violations.add("xposed-contract: META-INF/xposed/scope.list missing")
        } else {
            val scopes = scopeList.readLines()
                .map { it.trim() }
                .filter { it.isNotEmpty() && !it.startsWith("#") }
            if (scopes != listOf("com.android.systemui")) {
                violations.add("xposed-contract: META-INF/xposed/scope.list must be [com.android.systemui], got $scopes")
            }
        }
        return violations
    }

    private fun extractAidlMethodNames(source: String): List<String> {
        val stripped = stripCommentsAndStrings(source, allowTemplates = false)
        val body = AIDL_INTERFACE_BODY_REGEX.find(stripped)?.groupValues?.get(1) ?: return emptyList()
        return AIDL_METHOD_REGEX.findAll(body).map { it.groupValues[1] }.toList()
    }

    private fun checkAidlAbi(aidlRoot: File): List<String> {
        val violations = mutableListOf<String>()
        for ((rel, expectedPrefix) in PINNED_AIDL_METHOD_PREFIXES.toSortedMap()) {
            val file = File(aidlRoot, rel)
            if (!file.isFile) {
                violations.add("aidl-abi-missing: $rel")
                continue
            }
            val actual = extractAidlMethodNames(file.readText())
            if (actual.take(expectedPrefix.size) != expectedPrefix) {
                violations.add("aidl-abi-order-violation: $rel expected prefix $expectedPrefix, got $actual")
            }
        }
        return violations
    }

    private fun checkSourceHygieneAndProcessBoundaries(
        javaRoot: File,
        allowedNotNull: Map<String, Int> = ALLOWED_PRODUCTION_NOT_NULL_COUNTS,
        allowedEmptyCatch: Map<String, Int> = ALLOWED_EMPTY_CATCH_COUNTS
    ): List<String> {
        val violations = mutableListOf<String>()
        if (!javaRoot.isDirectory) return violations

        val actualNotNull = linkedMapOf<String, Int>()
        val actualEmptyCatch = linkedMapOf<String, Int>()

        val files = javaRoot.walkTopDown()
            .filter { it.isFile && (it.extension == "kt" || it.extension == "java") }
            .sortedBy { it.path }
            .toList()

        for (file in files) {
            val rel = file.relativeTo(javaRoot).invariantSeparatorsPath
            val raw = file.readText()
            val stripped = stripCommentsAndStrings(raw, allowTemplates = file.extension == "kt")

            if (raw.contains('\t')) {
                violations.add("style-tabs-forbidden: $rel")
            }
            if (WILDCARD_IMPORT_REGEX.containsMatchIn(stripped)) {
                violations.add("style-wildcard-import-forbidden: $rel")
            }
            if (CHAIN_ARGS_MUTATION_REGEX.containsMatchIn(stripped)) {
                violations.add("hook-chain-args-mutation-forbidden: $rel")
            }
            if (rel.startsWith("com/eza/hyperglow/root/")) {
                val hit = FORBIDDEN_SYSTEMUI_SYMBOLS_REGEX.find(stripped)
                if (hit != null) {
                    violations.add("systemui-process-boundary-violation: $rel references ${hit.value}")
                }
            }
            val nnCount = NOT_NULL_ASSERT_REGEX.findAll(stripped).count()
            if (nnCount > 0) actualNotNull[rel] = nnCount

            val ecCount = EMPTY_CATCH_REGEX.findAll(raw).count()
            if (ecCount > 0) actualEmptyCatch[rel] = ecCount
        }

        for ((rel, count) in actualNotNull.toSortedMap()) {
            val limit = allowedNotNull[rel] ?: 0
            if (count > limit) {
                violations.add("style-not-null-ratchet: $rel has $count '!!' site(s) (allowed=$limit)")
            }
        }
        for ((rel, limit) in allowedNotNull.toSortedMap()) {
            val actual = actualNotNull[rel] ?: 0
            if (actual < limit) {
                violations.add("style-not-null-stale-allowlist: shrink $rel from $limit to $actual")
            }
        }
        for ((rel, count) in actualEmptyCatch.toSortedMap()) {
            val limit = allowedEmptyCatch[rel] ?: 0
            if (count > limit) {
                violations.add("style-empty-catch-ratchet: $rel has $count empty catch block(s) (allowed=$limit)")
            }
        }
        for ((rel, limit) in allowedEmptyCatch.toSortedMap()) {
            val actual = actualEmptyCatch[rel] ?: 0
            if (actual < limit) {
                violations.add("style-empty-catch-stale-allowlist: shrink $rel from $limit to $actual")
            }
        }
        return violations
    }

    private fun checkTestSecretLiterals(testRoot: File): List<String> {
        if (!testRoot.isDirectory) return emptyList()
        val violations = mutableListOf<String>()
        testRoot.walkTopDown()
            .filter { it.isFile && (it.extension == "kt" || it.extension == "java") }
            .sortedBy { it.path }
            .forEach { file ->
                if (TEST_RAW_SECRET_REGEX.containsMatchIn(file.readText())) {
                    val rel = file.relativeTo(testRoot).invariantSeparatorsPath
                    violations.add(
                        "test-raw-secret-literal: $rel embeds a literal secret-like token; build it synthetically"
                    )
                }
            }
        return violations
    }

    private fun loadPrivateMarkerPatterns(repoRoot: File): List<Regex> {
        val markersFile = File(repoRoot, "scripts/private-markers.txt")
        if (!markersFile.isFile) return emptyList()
        return markersFile.readLines()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .map { Regex(it, RegexOption.IGNORE_CASE) }
    }

    private fun checkDocsClassificationAndPrivacy(repoRoot: File?): List<String> {
        if (repoRoot == null || !repoRoot.isDirectory) return emptyList()
        val deployScript = File(repoRoot, "scripts/deploy-public-mirror.sh")
        if (!deployScript.isFile) return emptyList()

        val violations = mutableListOf<String>()
        val markerPatterns = loadPrivateMarkerPatterns(repoRoot)
        if (markerPatterns.isEmpty()) {
            violations.add("private-markers-missing: scripts/private-markers.txt missing or empty")
        }
        val block = PUBLIC_DOCS_BLOCK_REGEX.find(deployScript.readText())?.groupValues?.get(1).orEmpty()
        val publicDocs = block.trim().split(Regex("""\s+""")).filter { it.isNotEmpty() }.toSet()
        val docsDir = File(repoRoot, "docs")
        if (docsDir.isDirectory) {
            docsDir.listFiles()
                ?.filter { it.isFile && it.extension == "md" }
                ?.sortedBy { it.name }
                ?.forEach { md ->
                    if (md.name !in publicDocs) {
                        violations.add(
                            "docs-classification: docs/${md.name} is not listed in PUBLIC_DOCS"
                        )
                    }
                }
            for (docName in publicDocs.sorted()) {
                val docFile = File(docsDir, docName)
                if (docFile.isFile) {
                    docFile.readLines().forEachIndexed { idx, line ->
                        val hit = markerPatterns.firstNotNullOfOrNull { it.find(line) }
                        if (hit != null) {
                            violations.add(
                                "public-doc-private-marker: docs/$docName:${idx + 1} matches '${hit.value}'"
                            )
                        }
                    }
                }
            }
        }
        val testDir = File(repoRoot, "app/src/test")
        if (testDir.isDirectory && markerPatterns.isNotEmpty()) {
            testDir.walkTopDown()
                .filter { it.isFile }
                .sortedBy { it.path }
                .forEach { file ->
                    val rel = file.relativeTo(repoRoot).invariantSeparatorsPath
                    file.readLines().forEachIndexed { idx, line ->
                        val hit = markerPatterns.firstNotNullOfOrNull { it.find(line) }
                        if (hit != null) {
                            violations.add(
                                "exported-test-private-marker: $rel:${idx + 1} matches '${hit.value}'"
                            )
                        }
                    }
                }
        }
        return violations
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
        private val XML_COMMENT_REGEX = Regex("""<!--.*?-->""", RegexOption.DOT_MATCHES_ALL)
        private val AIDL_INTERFACE_BODY_REGEX = Regex("""\binterface\s+\w+\s*\{(.*)\}""", RegexOption.DOT_MATCHES_ALL)
        private val AIDL_METHOD_REGEX = Regex("""\b([A-Za-z_]\w*)\s*\([^)]*\)\s*;""")
        private val WILDCARD_IMPORT_REGEX = Regex("""^\s*import\s+[\w.]+\.\*\s*$""", RegexOption.MULTILINE)
        private val CHAIN_ARGS_MUTATION_REGEX = Regex("""\bchain\.args\s*\[[^\]\n]+\]\s*=""")
        private val NOT_NULL_ASSERT_REGEX = Regex("""!!""")
        private val EMPTY_CATCH_REGEX = Regex("""\bcatch\s*\([^)]*\)\s*\{\s*\}""")
        private val TEST_RAW_SECRET_REGEX = Regex(
            """["'](?:sk-(?:proj-|ant-|live-|test-)?[A-Za-z0-9_-]{16,}|gh[pousr]_[A-Za-z0-9]{20,}|github_pat_[A-Za-z0-9_]{20,}|Bearer\s+eyJ[A-Za-z0-9._-]{16,})["']"""
        )
        private val FORBIDDEN_SYSTEMUI_SYMBOLS_REGEX = Regex(
            """\b(?:SharedPreferences|getSharedPreferences|CustomizationRepository|AodRenderPreferences|DiagnosticLoggingPreferences|SpicyLyricBridge\w*)\b"""
        )
        private val PUBLIC_DOCS_BLOCK_REGEX = Regex("""PUBLIC_DOCS=\(([^)]*)\)""", RegexOption.DOT_MATCHES_ALL)

        private val PINNED_AIDL_METHOD_PREFIXES: Map<String, List<String>> = mapOf(
            "com/eza/hyperglow/aod/IAodLyricBridge.aidl" to listOf(
                "registerCallback",
                "unregisterCallback",
                "reportCapabilities"
            ),
            "com/eza/hyperglow/aod/IAodLyricCallback.aidl" to listOf(
                "onState",
                "onConfiguration"
            ),
            "com/eza/hyperglow/bridge/ISpicyLyricBridge.aidl" to listOf(
                "publishState",
                "publishDocument",
                "clearState"
            )
        )

        private val ALLOWED_PRODUCTION_NOT_NULL_COUNTS: Map<String, Int> = mapOf(
            "com/eza/hyperglow/root/render/AodLyricCanvasView.kt" to 1,
            "com/eza/hyperglow/root/symbols/InterfaceMethodQuery.kt" to 1,
            "com/eza/hyperglow/root/xiaomi/lockscreen/LockscreenSurfaceController.kt" to 3
        )

        private val ALLOWED_EMPTY_CATCH_COUNTS: Map<String, Int> = mapOf(
            "com/eza/hyperglow/root/projection/AodLyricClient.kt" to 4
        )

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
