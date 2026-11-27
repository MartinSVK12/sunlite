package sunsetsatellite.sunlite.vm

import sunsetsatellite.sunlite.lang.Type

abstract class SLNativeFunction(val name: String, val returnType: Type, val arity: Array<Type> = arrayOf(), val typeArity: Int = 0, val varargs: Boolean = false) {

    override fun toString(): String {
        return "<native fn '${name}'>"
    }

    abstract fun call(vm: VM, args: Array<AnySLValue>, typeArgs: Array<SLType>, receiver: AnySLValue? = null): AnySLValue
}