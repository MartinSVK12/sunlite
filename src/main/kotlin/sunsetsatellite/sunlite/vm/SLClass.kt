package sunsetsatellite.sunlite.vm

import sunsetsatellite.sunlite.lang.Type

class SLClass(
    val name: String,
    val methods: MutableMap<String, SLClosureObj>,
    val fieldDefaults: MutableMap<String, SLField>,
    val staticFields: MutableMap<String, SLField>,
    val typeParams: MutableMap<String, Type>,
    val isAbstract: Boolean = false,
    val isInterface: Boolean = false,
    val isSealed: Boolean = false,
    val isEnum: Boolean = false,
    var isLocked: Boolean = false,
) {

    override fun toString(): String {
        return "<class '${name}'@${Integer.toHexString(this.hashCode())}>"
    }

    fun copy(): SLClass {
        return this
    }
}