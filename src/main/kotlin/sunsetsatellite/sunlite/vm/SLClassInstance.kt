package sunsetsatellite.sunlite.vm

import sunsetsatellite.sunlite.lang.Type

class SLClassInstance(
    val clazz: SLClass,
    val typeParams: MutableMap<String, Type>,
    val fields: MutableMap<String, SLField>
) {

    override fun toString(): String {
        return "<object '${clazz.name}<${typeParams.map { "${it.key}: ${it.value}" }.joinToString(", ")}>'@${Integer.toHexString(this.hashCode())}>"
    }

    fun copy(): SLClassInstance {
        return SLClassInstance(
            clazz,
            typeParams.toMutableMap(),
            fields.mapValues { it.value.copy() }.toMutableMap()
        )
    }

    companion object {
        fun <T> getFieldValue(clazz: AnySLValue?, field: String): T = (clazz!!.value as SLClassInstance).fields[field]!!.value.value as T
        fun setFieldValue(clazz: AnySLValue?, field: String, value: AnySLValue) {
            (clazz!!.value as SLClassInstance).fields[field]!!.value = value
        }
    }

}