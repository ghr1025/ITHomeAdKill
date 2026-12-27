package io.github.ghsssss.ithomeadkill.hook

import io.github.ghsssss.ithomeadkill.settings.ModuleSettings
import java.lang.reflect.Method

/** Installs the proven Retrofit parse-result boundary once per host class loader. */
internal class FeedWebPromoHook(
    private val hooks: ModernHooks,
    private val settings: () -> ModuleSettings?,
    private val moduleLog: (String) -> Unit,
) {
    private val installed = mutableSetOf<Method>()
    private val unavailable = mutableSetOf<String>()

    @Synchronized
    fun install(loader: ClassLoader) {
        val parser = FeedWebPromoFilter.parser(loader) ?: run {
            reportOnce(loader, "parser unavailable")
            return
        }
        if (parser in installed) return
        val filter = FeedWebPromoFilter.resolve(loader) ?: run {
            reportOnce(loader, "Gson boundary unavailable")
            return
        }
        val handle = hooks.transformResult(parser) { result ->
            val removed = runCatching { filter.remove(result, settings()) }.getOrDefault(0)
            if (removed > 0) {
                runCatching { moduleLog("feed-web-promo:removed=$removed") }
            }
            result
        }
        if (handle == null) {
            reportOnce(loader, "result hook unavailable")
            return
        }
        installed += parser
        runCatching { moduleLog("feed-web-promo-hook-installed") }
    }

    private fun reportOnce(loader: ClassLoader, message: String) {
        val key = "${loader.javaClass.name}:$message"
        if (unavailable.add(key)) runCatching { moduleLog("feed-web-promo:$message") }
    }
}
