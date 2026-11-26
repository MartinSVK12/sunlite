package sunsetsatellite.sunlite.vm

import sunsetsatellite.sunlite.lang.Descriptor
import sunsetsatellite.sunlite.lang.FunctionModifier
import sunsetsatellite.sunlite.lang.Param
import sunsetsatellite.sunlite.lang.Token
import sunsetsatellite.sunlite.lang.Type
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException



class SLFunction(
    val name: String,
    val returnType: Type,
    val params: List<Param>,
    val typeParams: List<Param>,
    val chunk: Chunk,
    val arity: Int = 0,
    val upvalueCount: Int,
    val localsCount: Int,
    val modifier: Array<FunctionModifier> = arrayOf(FunctionModifier.NORMAL),
    val annotations: List<String> = listOf(),
    var belongsTo: String = ""
) {

    companion object {
        const val MAGIC = 0x534C43 // SLC

        fun read(s: DataInputStream, vm: VM): SLFunction {
	        if (s.readInt() != MAGIC) {
                throw IOException("Invalid data in stream.")
	        }
            val name = s.readUTF()
            val returnType = Descriptor(s.readUTF()).getType()
            val paramsSize = s.readInt()
            val params = mutableListOf<Param>()
	        (0 until paramsSize).forEach { _ ->
		        val paramName = s.readUTF()
		        val paramType = Descriptor(s.readUTF()).getType()
		        params.add(Param(Token.identifier(paramName), paramType))
	        }
            val typeParamsSize = s.readInt()
            val typeParams = mutableListOf<Param>()
	        (0 until typeParamsSize).forEach { _ ->
		        val typeParamName = s.readUTF()
		        val typeParamType = Descriptor(s.readUTF()).getType()
		        params.add(Param(Token.identifier(typeParamName), typeParamType))
	        }
            val chunk = Chunk.read(s, vm)
            val arity = s.readInt()
            val upvalueCount = s.readInt()
            val localsCount = s.readInt()
            val modCount = s.readInt()
            val modifier = mutableListOf<FunctionModifier>()
            for (i in 0 until modCount) {
                modifier.add(FunctionModifier.entries[s.readInt()])
            }
            val annotationCount = s.readInt()
            val annotations = mutableListOf<String>()
            for (i in 0 until annotationCount) {
                annotations.add(s.readUTF())
            }
            return SLFunction(name, returnType, params, typeParams, chunk, arity, upvalueCount, localsCount, modifier.toTypedArray(), annotations)
        }
    }

    override fun toString(): String {
        return "<function '${name.replace(Regex("\\(.*\\).*;"),"")}(${params.map { it.type }.joinToString()}): ${returnType}'>"
    }

    fun copy(): SLFunction {
        return SLFunction(name, returnType, params, typeParams, chunk, arity, upvalueCount, localsCount, modifier, annotations)
    }

    fun write(s: DataOutputStream){
        s.writeInt(MAGIC)
        s.writeUTF(name)
        s.writeUTF(returnType.getDescriptor())
        s.writeInt(params.size)
        for (param in params) {
            s.writeUTF(param.token.lexeme)
            s.writeUTF(param.type.getDescriptor())
        }
        s.writeInt(typeParams.size)
        for (param in typeParams) {
            s.writeUTF(param.token.lexeme)
            s.writeUTF(param.type.getDescriptor())
        }
        chunk.write(s)
        s.writeInt(arity)
        s.writeInt(upvalueCount)
        s.writeInt(localsCount)
        s.writeInt(modifier.size)
        for (mod in modifier) {
            s.writeInt(mod.ordinal)
        }
        s.writeInt((annotations.size))
        for (name in annotations) {
            s.writeUTF(name)
        }
    }
}