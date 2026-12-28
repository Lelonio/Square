package coil

/** What the phone app plugs into its image loader; the desktop's loader takes nothing. */
class ComponentRegistry {
    fun add(factory: Any) = Unit
}
