package com.eza.hyperglow.root.symbols

import org.luckypray.dexkit.query.FindMethod
import org.luckypray.dexkit.query.matchers.ClassMatcher
import org.luckypray.dexkit.query.matchers.MethodMatcher
import java.lang.reflect.Method

/**
 * Structural fingerprint for an obfuscated method implementing a stable SystemUI plugin interface.
 *
 * OEM hosts define their own descriptors (such as Samsung's `PluginAOD` entry) and pass them to
 * [SymbolResolver.resolveInterfaceMethod], keeping OEM class and interface names out of the shared
 * symbol engine.
 */
internal data class InterfaceMethodDescriptor(
    val interfaceName: String,
    val parameterTypeNames: List<String>,
    val returnTypeName: String
) {
    val wireDescriptor: String
        get() = "interface=$interfaceName params=(${parameterTypeNames.joinToString(",")}) return=$returnTypeName"

    fun toDexKitQuery(): FindMethod = FindMethod.create().matcher(
        MethodMatcher.create().apply {
            declaredClass(ClassMatcher.create().addInterface(interfaceName))
            if (parameterTypeNames.isEmpty()) {
                paramTypes()
            } else {
                paramTypes(parameterTypeNames)
            }
            returnType(returnTypeName)
        }
    )

    fun toCacheRequest(memberKey: String = "<interface:$interfaceName>"): SymbolRequest = SymbolRequest(
        ownerClassName = null,
        memberName = memberKey,
        parameterTypeNames = parameterTypeNames,
        expectedFieldType = returnTypeName
    )
}

/** Plain method metadata used to validate structural DexKit results without loading Android/DexKit. */
internal data class InterfaceMethodCandidate(
    val ownerClassName: String,
    val methodName: String,
    val interfaceNames: Set<String>,
    val parameterTypeNames: List<String>,
    val returnTypeName: String
) {
    val descriptor: String
        get() = "$ownerClassName#$methodName(${parameterTypeNames.joinToString(",")})"
}

internal enum class InterfaceMethodSelectionStatus { RESOLVED, NO_MATCH, AMBIGUOUS }

internal data class InterfaceMethodSelection(
    val status: InterfaceMethodSelectionStatus,
    val candidate: InterfaceMethodCandidate? = null,
    val matches: List<InterfaceMethodCandidate> = emptyList()
)

internal enum class InterfaceMethodResolutionStatus {
    RESOLVED,
    NO_MATCH,
    AMBIGUOUS,
    QUERY_ERROR
}

internal data class InterfaceMethodResolution(
    val status: InterfaceMethodResolutionStatus,
    val method: Method? = null,
    val candidate: InterfaceMethodCandidate? = null,
    val candidates: List<InterfaceMethodCandidate> = emptyList(),
    val error: Throwable? = null
)

/**
 * Selects one exact interface-method shape. Zero matches and more than one distinct match fail
 * closed; ordering or a score never guesses between renamed controllers or overloads.
 */
internal fun selectInterfaceMethodCandidate(
    descriptor: InterfaceMethodDescriptor,
    candidates: Collection<InterfaceMethodCandidate>
): InterfaceMethodSelection {
    val matches = candidates
        .filter { candidate ->
            descriptor.interfaceName in candidate.interfaceNames &&
                candidate.parameterTypeNames == descriptor.parameterTypeNames &&
                candidate.returnTypeName == descriptor.returnTypeName
        }
        .distinctBy { it.descriptor }
        .sortedBy { it.descriptor }
    return when (matches.size) {
        0 -> InterfaceMethodSelection(InterfaceMethodSelectionStatus.NO_MATCH)
        1 -> InterfaceMethodSelection(
            InterfaceMethodSelectionStatus.RESOLVED,
            matches.single(),
            matches
        )
        else -> InterfaceMethodSelection(
            InterfaceMethodSelectionStatus.AMBIGUOUS,
            matches = matches
        )
    }
}

internal object InterfaceMethodDexKit {
    fun resolve(
        bridges: List<DexBridgeHandle>,
        loader: ClassLoader,
        descriptor: InterfaceMethodDescriptor
    ): InterfaceMethodResolution {
        return try {
            val entries = bridges.flatMap { bridge -> bridge.findInterfaceMethods(descriptor, loader) }
            val candidates = entries.map { it.first }
            val selection = selectInterfaceMethodCandidate(descriptor, candidates)
            when (selection.status) {
                InterfaceMethodSelectionStatus.NO_MATCH ->
                    InterfaceMethodResolution(InterfaceMethodResolutionStatus.NO_MATCH)
                InterfaceMethodSelectionStatus.AMBIGUOUS ->
                    InterfaceMethodResolution(
                        InterfaceMethodResolutionStatus.AMBIGUOUS,
                        candidates = selection.matches
                    )
                InterfaceMethodSelectionStatus.RESOLVED -> {
                    val chosen = selection.candidate!!
                    val resolver = entries.first { it.first.descriptor == chosen.descriptor }.second
                    try {
                        val method = resolver()
                        InterfaceMethodResolution(
                            InterfaceMethodResolutionStatus.RESOLVED,
                            method = method,
                            candidate = chosen,
                            candidates = selection.matches
                        )
                    } catch (error: Exception) {
                        InterfaceMethodResolution(
                            InterfaceMethodResolutionStatus.QUERY_ERROR,
                            candidate = chosen,
                            error = error
                        )
                    } catch (error: LinkageError) {
                        InterfaceMethodResolution(
                            InterfaceMethodResolutionStatus.QUERY_ERROR,
                            candidate = chosen,
                            error = error
                        )
                    }
                }
            }
        } catch (error: Exception) {
            InterfaceMethodResolution(
                InterfaceMethodResolutionStatus.QUERY_ERROR,
                error = error
            )
        }
    }
}
