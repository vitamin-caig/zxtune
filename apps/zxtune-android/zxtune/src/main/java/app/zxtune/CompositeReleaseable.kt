package app.zxtune

/**
 * Releases watched resources in reverse order; a failure is logged and does not stop the rest.
 */
open class CompositeReleaseable : Releaseable {
    private val nested = ArrayList<Releaseable>(5)
    private var releasing = false
    private var released = false
    private val log = Logger(javaClass.name)

    protected fun watch(value: Releaseable) {
        check(!released) { "Already released" }
        nested.add(value)
    }

    protected fun releaseNow(value: Releaseable?) {
        try {
            value?.release()
        } catch (e: Exception) {
            log.w(e) { "Failed to release ${value?.javaClass?.simpleName}" }
        }
    }

    protected open fun onRelease() {}

    protected open fun afterRelease() {}

    final override fun release() {
        if (releasing || released) return
        releasing = true
        try {
            onRelease()
        } finally {
            releasing = false
            released = true
            try {
                releaseNested()
            } finally {
                afterRelease()
            }
        }
    }

    protected fun releaseQuietly(value: Releaseable) {
        check(nested.remove(value)) { "Releaseable is not owned" }
        releaseNow(value)
    }

    private fun releaseNested() {
        try {
            while (nested.isNotEmpty()) {
                releaseQuietly(nested.last())
            }
        } finally {
            nested.clear()
        }
    }
}
