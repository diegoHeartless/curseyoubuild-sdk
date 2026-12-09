package com.curseyoubuild.sdk.internal

import com.curseyoubuild.sdk.CybCheck

/**
 * Registry of checks declared by the host app through [CybCheck.register].
 *
 * Registration happens during app startup, before or after the SDK is installed, so definitions are
 * kept here (not inside the installation) and survive `uninstall()`/`install()` cycles in tests.
 */
internal object CheckRegistry {

    class Definition(
        val name: String,
        val description: String,
        val block: (CybCheck.Scope) -> CybCheck.Result,
    )

    private val lock = Any()
    private val definitions = LinkedHashMap<String, Definition>()

    fun register(name: String, description: String, block: (CybCheck.Scope) -> CybCheck.Result): Boolean {
        synchronized(lock) {
            definitions[name] = Definition(name, description, block)
        }
        return CybRuntime.isInstalled()
    }

    fun unregister(name: String): Boolean = synchronized(lock) { definitions.remove(name) != null }

    fun names(): List<String> = synchronized(lock) { definitions.keys.toList() }

    fun definitions(): List<Definition> = synchronized(lock) { definitions.values.toList() }
}
