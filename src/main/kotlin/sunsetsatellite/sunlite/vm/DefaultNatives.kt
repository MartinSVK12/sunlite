package sunsetsatellite.sunlite.vm

import sunsetsatellite.sunlite.lang.CompilerDataReceiver
import sunsetsatellite.sunlite.lang.CompilerError
import sunsetsatellite.sunlite.lang.Sunlite
import sunsetsatellite.sunlite.lang.Type
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import kotlin.concurrent.thread
import kotlin.math.*
import kotlin.random.Random
import kotlin.system.exitProcess

object DefaultNatives : Natives {

    data object DefaultNativesContainer : NativesContainer {
        private val natives: MutableMap<String, AnySLValue> = mutableMapOf()

        init {
            registerNatives(this)
        }

        override fun defineNative(function: SLNativeFunction) {
            natives[function.name] = SLNativeFuncObj(function)
        }

        override fun removeNative(name: String) {
            natives.remove(name)
        }

        override fun getNatives(): Map<String, AnySLValue> {
            return natives
        }
    }

    override fun registerNatives(consumer: NativesContainer) {
        registerCore(consumer)
        registerIO(consumer)
        registerString(consumer)
        registerMath(consumer)
        registerReflect(consumer)
        registerSDK(consumer)
        registerThread(consumer)
    }

    fun registerThread(natives: NativesContainer) {
        natives.defineNative(object : SLNativeFunction(
            "sunlite::stdlib::thread::Thread#getState",
            Type.ofObject("sunlite::stdlib::thread::ThreadState")) {
            override fun call(
                vm: VM,
                args: Array<AnySLValue>,
                typeArgs: Array<SLType>,
                receiver: AnySLValue?
            ): AnySLValue {
                val thread: SLClassInstance = (receiver as SLClassInstanceObj).value
                val stateClass = vm.findClass("sunlite::stdlib::thread::ThreadState")?.value ?: return SLNil
                if(!thread.fields.containsKey("<vm>")){
                    return stateClass.staticFields["UNINITIALIZED"]?.value ?: SLNil
                } else {
                    val threadVm = (thread.fields["<vm>"]?.value as? SLForeignObject)?.value as? VM ?: return SLNil
                    return stateClass.staticFields[threadVm.state.name]?.value ?: SLNil
                }
            }
        })

        natives.defineNative(object : SLNativeFunction(
            "sunlite::stdlib::thread::Thread#getName",
            Type.nullable(Type.STRING)) {
            override fun call(
                vm: VM,
                args: Array<AnySLValue>,
                typeArgs: Array<SLType>,
                receiver: AnySLValue?
            ): AnySLValue {
                val thread: SLClassInstance = (receiver as SLClassInstanceObj).value
                if(!thread.fields.containsKey("<vm>")){
                    return SLNil
                } else {
                    val threadVm = (thread.fields["<vm>"]?.value as? SLForeignObject)?.value as? VM ?: return SLNil
                    return SLString(threadVm.name)
                }
            }
        })

        natives.defineNative(object : SLNativeFunction(
            "sunlite::stdlib::thread::Thread#start",
            Type.NIL,
            arrayOf(Type.STRING, Type.FUNCTION, Type.ofArray(Type.STRING))) {
            override fun call(
                vm: VM,
                args: Array<AnySLValue>,
                typeArgs: Array<SLType>,
                receiver: AnySLValue?
            ): AnySLValue {
                val thread: SLClassInstance = (receiver as SLClassInstanceObj).value
                if(!thread.fields.containsKey("<vm>")){
                    val threadVm = VM(vm.sunlite, (args[2] as SLArrayObj).value.internal().map { it.value.toString() }.toTypedArray())
                    val name = (args[0] as SLString).value
                    threadVm.name = name
                    threadVm.globals["<thread>"] = SLClassInstanceObj(thread)
                    threadVm.compiled = vm.compiled
                    threadVm.depth = vm.depth+1
                    threadVm.moduleLoader = vm.moduleLoader
                    val f = args[1] as SLClosureObj
                    threadVm.call(f,0)
                    threadVm.currentFrame = threadVm.frameStack.peek()
                    threadVm.state = VM.ThreadState.INITIALIZED
                    thread.fields["<vm>"] = SLField(Type.UNKNOWN, SLForeignObject(threadVm))
                    var t: Thread? = null
                    if(vm.sunlite.useRealThreads){
                        t = thread(name = name, start = false) {
                            while(threadVm.state != VM.ThreadState.TERMINATED){
                                try {
                                    while(threadVm.state == VM.ThreadState.SUSPENDED) {
                                        Thread.onSpinWait()
                                        // waiting
                                    }
                                    threadVm.run()
                                } catch (e: UnhandledException) {
                                    if (threadVm.sunlite.stacktrace) {
                                        e.printStackTrace()
                                    }
                                    threadVm.printStacktrace(e.e)

                                } catch (e: VMError) {
                                    e.printStackTrace()
                                } catch (e: Exception) {
                                    if (threadVm.sunlite.stacktrace) {
                                        e.printStackTrace()
                                    }
                                    threadVm.printStacktrace("InternalError: $e")
                                }
                                if(threadVm.state == VM.ThreadState.RUNNING) {
                                    threadVm.state = VM.ThreadState.TERMINATED
                                }
                            }
                        }
                        thread.fields["<thread>"] = SLField(Type.UNKNOWN, SLForeignObject(t))
                        t.start()
                    }
                    VM.threads[thread] = t to threadVm
                    return SLNil
                } else {
                    vm.runtimeError(VMExceptions.INVALID_OPERATION,"Thread already started!")
                    return SLNil
                }
            }
        })

        natives.defineNative(object : SLNativeFunction(
            "sunlite::stdlib::thread::Thread#stop",
            Type.NIL) {
            override fun call(
                vm: VM,
                args: Array<AnySLValue>,
                typeArgs: Array<SLType>,
                receiver: AnySLValue?
            ): AnySLValue {
                val thread: SLClassInstance = (receiver as SLClassInstanceObj).value
                if(thread.fields.containsKey("<vm>")){
                    VM.threads[thread]?.let {
                        it.second.state = VM.ThreadState.TERMINATED
                        it.first?.stop()
                    }
                }
                return SLNil
            }
        })

        natives.defineNative(object : SLNativeFunction(
            "sunlite::stdlib::thread::Thread#current",
            Type.nullable(Type.ofObject("sunlite::stdlib::thread::Thread"))) {
            override fun call(
                vm: VM,
                args: Array<AnySLValue>,
                typeArgs: Array<SLType>,
                receiver: AnySLValue?
            ): AnySLValue {
                return vm.globals["<thread>"] ?: SLNil
            }
        })
    }

    fun registerSDK(natives: NativesContainer) {
        natives.defineNative(object : SLNativeFunction(
            "sunlite::sdk::compiler::Compiler#compileFile",
            Type.Union(Type.ofArray(Type.STRING), Type.BOOLEAN),
            arrayOf(Type.STRING, Type.STRING, Type.ofArray(Type.STRING))) {
            override fun call(vm: VM, args: Array<AnySLValue>, typeArgs: Array<SLType>, receiver: AnySLValue?): AnySLValue {
                vm.isType<String>(args[0])?.let { src -> vm.isType<String>(args[1])?.let { dest ->
                    if(vm.typeChecker.checkType(Type.ofArray(Type.STRING), Type.fromValue(args[2].value), true)){
                        val paths = (args[2].value as SLArray).internal().map { vm.isType<String>(it)!! }
                        val sunlite = Sunlite(vm.sunlite)
                        sunlite.reset()
                        sunlite.path.addAll(paths)
                        sunlite.compileOnly = true
                        sunlite.compileDest = dest
                        val errs = mutableListOf<String>()
                        sunlite.compilerDataReceivers.add(object : CompilerDataReceiver {
                            override fun error(error: CompilerError) {
                                errs.add("[${error.token.file}, line ${error.token.line}${", ${error.token.pos}"}] Error: ${error.message}")
                            }
                        })
                        try {
                            vm.sunlite.readFunction.apply(src)?.let {
                                sunlite.runString(it, src)
                                return if(sunlite.hadError) SLArrayObj.of(vm, Type.STRING, *errs.toTypedArray()) else SLBool.TRUE
                            }
                        } catch (e: Exception) {
                            return SLArrayObj.of(vm, Type.STRING, e.message ?: "Compilation failed.")
                        }
                    }
                    return SLBool.FALSE
                } }
                return SLBool.FALSE
            }
        })

        natives.defineNative(object : SLNativeFunction(
            "sunlite::sdk::compiler::Compiler#compile",
            Type.Union(Type.ofArray(Type.STRING), Type.ofArray(Type.BYTE)),
            arrayOf(Type.STRING, Type.ofArray(Type.STRING))) {
            override fun call(
                vm: VM,
                args: Array<AnySLValue>,
                typeArgs: Array<SLType>,
                receiver: AnySLValue?
            ): AnySLValue {
                val src = args[0].value as String
                val paths = (args[1].value as SLArray).internal().map { vm.isType<String>(it)!! }
                val sunlite = Sunlite(vm.sunlite)
                sunlite.reset()
                sunlite.path.addAll(paths)
                sunlite.dontRun = true
                val errs = mutableListOf<String>()
                sunlite.compilerDataReceivers.add(object : CompilerDataReceiver {
                    override fun error(error: CompilerError) {
                        errs.add("[${error.token.file}, line ${error.token.line}${", ${error.token.pos}"}] Error: ${error.message}")
                    }
                })
                val bytes = mutableListOf<Byte>()
                try {
                    sunlite.runString(src, null)
                        ?.frameStack?.peek()?.closure?.function
                        ?.write(DataOutputStream(object : OutputStream() {
                            override fun write(b: Int) {
                                bytes.add(b.toByte())
                            }
                        })) ?: return SLArrayObj.of(vm, Type.STRING, *errs.toTypedArray())
                    return SLArrayObj.of(vm, Type.BYTE, *bytes.toTypedArray())
                } catch (e: Exception) {
                    if(vm.sunlite.stacktrace){
                        e.printStackTrace()
                    }
                    return SLArrayObj.of(vm, Type.STRING, e.message ?: "Compilation failed.")
                }
            }
        })
    }

    fun registerIO(natives: NativesContainer) {
        natives.defineNative(object : SLNativeFunction("print", Type.NIL, arrayOf(Type.NULLABLE_ANY)) {
            override fun call(vm: VM, args: Array<AnySLValue>, typeArgs: Array<SLType>, receiver: AnySLValue?): AnySLValue {
                val value = args[0]
                vm.sunlite.printInfo(if (value is SLString) value.value else value.toString())
                return SLNil
            }
        })

        natives.defineNative(object : SLNativeFunction("sunlite::stdlib::file::File#open", Type.ofObject("sunlite::stdlib::file::File")) {
            override fun call(
                vm: VM,
                args: Array<AnySLValue>,
                typeArgs: Array<SLType>,
                receiver: AnySLValue?
            ): AnySLValue {
                val slFile = receiver!!.value as SLClassInstance
                vm.typeChecker.checkType(Type.ofObject("sunlite::stdlib::file::File"), Type.fromValue(slFile), true)
                val filename = (slFile.fields["filename"]?.value as SLString).value
                val file = File(filename)
                try {
                    file.createNewFile()
                    slFile.fields["<foreign>fileHandle"] = SLField(Type.UNKNOWN, SLForeignObject(file))
                    return receiver
                } catch (e: IOException) {
                    vm.runtimeError(VMExceptions.IO_ERROR, e.message ?: "null")
                    return SLNil
                }
            }
        })

        natives.defineNative(object : SLNativeFunction("sunlite::stdlib::file::File#readBytes", Type.ofArray(Type.BYTE)) {
            override fun call(
                vm: VM,
                args: Array<AnySLValue>,
                typeArgs: Array<SLType>,
                receiver: AnySLValue?
            ): AnySLValue {
                val file = ((receiver!! as SLClassInstanceObj).value.fields["<foreign>fileHandle"]?.value as SLForeignObject).value as File
                file.readBytes().let { return SLArrayObj(SLArray(it.size, vm, Type.BYTE).overwrite(it.map { SLByte(it) }.toTypedArray())) }
            }
        })

        natives.defineNative(object : SLNativeFunction("sunlite::stdlib::file::File#readText", Type.STRING) {
            override fun call(
                vm: VM,
                args: Array<AnySLValue>,
                typeArgs: Array<SLType>,
                receiver: AnySLValue?
            ): AnySLValue {
                val file = ((receiver!! as SLClassInstanceObj).value.fields["<foreign>fileHandle"]?.value as SLForeignObject).value as File
                return SLString(file.readText())
            }
        })
    }

    fun registerCore(natives: NativesContainer) {
        natives.defineNative(object : SLNativeFunction(
            "setModuleLoader",
            Type.NIL,
            arrayOf(Type.ofObject("sunlite::stdlib::loader::ModuleLoader"))) {
            override fun call(
                vm: VM,
                args: Array<AnySLValue>,
                typeArgs: Array<SLType>,
                receiver: AnySLValue?
            ): AnySLValue {
                val arg = args[0]
                if(arg is SLNil){
                    vm.moduleLoader = null
                    vm.sunlite.printDebug("Module loader set to null from '${vm.frameStack.peek()}'!")
                    return SLNil
                }
                val obj = arg.value
                vm.typeChecker.checkType(Type.ofObject("sunlite::stdlib::loader::ModuleLoader"), Type.fromValue(obj), true)
                vm.moduleLoader = obj as SLClassInstance
                if(vm.sunlite.debug) {
                    vm.sunlite.printDebug("Module loader set to '${Type.fromValue(obj)}' from '${vm.frameStack.peek()}'!")
                }
                return SLNil
            }
        })

        natives.defineNative(object : SLNativeFunction(
            "getModuleLoader",
            Type.Union(listOf(Type.ofObject("sunlite::stdlib::loader::ModuleLoader"), Type.NIL))) {
            override fun call(
                vm: VM,
                args: Array<AnySLValue>,
                typeArgs: Array<SLType>,
                receiver: AnySLValue?
            ): AnySLValue {
                return vm.moduleLoader?.let { SLClassInstanceObj(it) } ?: SLNil
            }
        })

        natives.defineNative(object : SLNativeFunction("yield", Type.NULLABLE_ANY, arrayOf(Type.NULLABLE_ANY)) {
            override fun call(vm: VM, args: Array<AnySLValue>, typeArgs: Array<SLType>, receiver: AnySLValue?): AnySLValue {
                vm.yield(args[0])
                return SLNil
            }
        })

        /*natives.defineNative(object : SLNativeFunction("BaseModuleLoader#loadNative", Type.ofFunction("", Type.NIL, listOf()), 2) {
            override fun call(
                vm: VM,
                args: Array<AnySLValue>,
                typeArgs: Array<SLType>,
                receiver: AnySLValue?
            ): AnySLValue {
                val name = (args[0] as SLString).value
                val path = (args[1] as SLString).value
                TODO()
                //vm.loadModuleNative(name, path)
            }
        })

        natives.defineNative(object : SLNativeFunction("BaseModuleLoader#getNative", Type.Union(listOf(Type.ofObject("Module"), Type.NIL)), 3) {
            override fun call(
                vm: VM,
                args: Array<AnySLValue>,
                typeArgs: Array<SLType>,
                receiver: AnySLValue?
            ): AnySLValue {
                val name = (args[0] as SLString).value
                val path = (args[1] as SLString).value
                val module = (args[2] as SLClassInstanceObj).value
                //todo:
                return SLNil//vm.loadModuleNative(name, path)
            }
        })*/

        natives.defineNative(object : SLNativeFunction("clock", Type.DOUBLE) {
            override fun call(vm: VM, args: Array<AnySLValue>, typeArgs: Array<SLType>, receiver: AnySLValue?): AnySLValue {
                return SLDouble(System.currentTimeMillis().toDouble() / 1000)
            }
        })

        natives.defineNative(object : SLNativeFunction("str", Type.STRING, arrayOf(Type.NULLABLE_ANY)) {
            override fun call(vm: VM, args: Array<AnySLValue>, typeArgs: Array<SLType>, receiver: AnySLValue?): AnySLValue {
                return SLString(args[0].toString())
            }
        })

        natives.defineNative(object : SLNativeFunction("hash", Type.INT, arrayOf(Type.NULLABLE_ANY)) {
            override fun call(vm: VM, args: Array<AnySLValue>, typeArgs: Array<SLType>, receiver: AnySLValue?): AnySLValue {
                return SLInt(args[0].hashCode())
            }
        })

        natives.defineNative(object : SLNativeFunction("parseDouble", Type.DOUBLE, arrayOf(Type.STRING)) {
            override fun call(vm: VM, args: Array<AnySLValue>, typeArgs: Array<SLType>, receiver: AnySLValue?): AnySLValue {
                val s = (args[0] as SLString).value
                return SLDouble(s.toDouble())
            }
        })

        natives.defineNative(object : SLNativeFunction("parseInt", Type.INT, arrayOf(Type.STRING)) {
            override fun call(vm: VM, args: Array<AnySLValue>, typeArgs: Array<SLType>, receiver: AnySLValue?): AnySLValue {
                val s = (args[0] as SLString).value
                return SLInt(s.toInt())
            }
        })

        natives.defineNative(object : SLNativeFunction("ord", Type.SHORT, arrayOf(Type.STRING)) {
            override fun call(vm: VM, args: Array<AnySLValue>, typeArgs: Array<SLType>, receiver: AnySLValue?): AnySLValue {
                return SLShort((args[0] as SLString).value.codePointAt(0).toShort())
            }
        })

        natives.defineNative(object : SLNativeFunction("chr", Type.STRING, arrayOf(Type.INT)) {
            override fun call(vm: VM, args: Array<AnySLValue>, typeArgs: Array<SLType>, receiver: AnySLValue?): AnySLValue {
                return SLString((args[0] as SLNumber).value.toInt().toChar().toString())
            }
        })

        natives.defineNative(object : SLNativeFunction("rand", Type.INT, arrayOf(Type.INT)) {
            override fun call(vm: VM, args: Array<AnySLValue>, typeArgs: Array<SLType>, receiver: AnySLValue?): AnySLValue {
                val number = (args[0] as SLNumber).value
                return SLInt(Random.nextInt(number.toInt()))
            }
        })


        natives.defineNative(object : SLNativeFunction("emptyArray", Type.ofArray(Type.NULLABLE_ANY), arrayOf(Type.INT), 1) {
            override fun call(
                vm: VM,
                args: Array<AnySLValue>,
                typeArgs: Array<SLType>,
                receiver: AnySLValue?
            ): AnySLValue {
                return SLArrayObj(SLArray((args[0] as SLNumber).value.toInt(), vm, typeArgs[0].value))
            }
        })

        natives.defineNative(object : SLNativeFunction("emptyTable", Type.ofTable(Type.NULLABLE_ANY, Type.NULLABLE_ANY), arrayOf(), 2) {
            override fun call(
                vm: VM,
                args: Array<AnySLValue>,
                typeArgs: Array<SLType>,
                receiver: AnySLValue?
            ): AnySLValue {
                return SLTableObj(SLTable(vm, typeArgs[0].value to typeArgs[1].value))
            }
        })

        natives.defineNative(object : SLNativeFunction("arrayOf", Type.ofArray(Type.NULLABLE_ANY), arrayOf(), 1, true) {
            override fun call(
                vm: VM,
                args: Array<AnySLValue>,
                typeArgs: Array<SLType>,
                receiver: AnySLValue?
            ): AnySLValue {
                return SLArrayObj(SLArray(args.size, vm, typeArgs[0].value).overwrite(args))
            }
        })

        natives.defineNative(object : SLNativeFunction("tupleOf", Type.TUPLE, arrayOf(), 0, true) {
            override fun call(
                vm: VM,
                args: Array<AnySLValue>,
                typeArgs: Array<SLType>,
                receiver: AnySLValue?
            ): AnySLValue {
                return SLTupleObj(SLTuple(vm, args.map { Type.fromValue(it.value) }).overwrite(args))
            }
        })

        natives.defineNative(object : SLNativeFunction("tableEntries",
            Type.ofArray(Type.ofTuple(listOf(Type.Parameter("K"), Type.Parameter("V")))),
            arrayOf(Type.TABLE), 2) {
            override fun call(
                vm: VM,
                args: Array<AnySLValue>,
                typeArgs: Array<SLType>,
                receiver: AnySLValue?
            ): AnySLValue {
                val table = (args[0] as SLTableObj).value
                val list: MutableList<SLTupleObj> = mutableListOf()
                table.internal().forEach { (k, v) ->
                    list.add(SLTupleObj(SLTuple(vm, listOf(table.types.first, table.types.second)).overwrite(arrayOf(k, v))))
                }
                return SLArrayObj(SLArray(list.size, vm, Type.ofTuple(listOf(table.types.first, table.types.second))).overwrite(list.toTypedArray()))
            }
        })

        natives.defineNative(object : SLNativeFunction("resize", Type.NIL, arrayOf(Type.ARRAY, Type.INT)) {
            override fun call(
                vm: VM,
                args: Array<AnySLValue>,
                typeArgs: Array<SLType>,
                receiver: AnySLValue?
            ): AnySLValue {
                val array = args[0] as SLArrayObj
                val newSize = args[1] as SLNumber
                array.value.resize(newSize.value.toInt())
                return SLNil
            }
        })

        natives.defineNative(object : SLNativeFunction("sizeOf", Type.INT, arrayOf(Type.Union(Type.ARRAY, Type.TABLE, Type.TUPLE))) {
            override fun call(
                vm: VM,
                args: Array<AnySLValue>,
                typeArgs: Array<SLType>,
                receiver: AnySLValue?
            ): AnySLValue {
                val obj = args[0] //as SLArrayObj
                if(obj is SLArrayObj){
                    return SLInt(obj.value.size)
                } else if(obj is SLTableObj){
                    return SLInt(obj.value.internal().size)
                } else if(obj is SLTupleObj){
                    return SLInt(obj.value.size)
                }
                return SLInt(-1)
            }
        })

        natives.defineNative(object : SLNativeFunction("typeOf", Type.STRING, arrayOf(Type.NULLABLE_ANY)) {
            override fun call(
                vm: VM,
                args: Array<AnySLValue>,
                typeArgs: Array<SLType>,
                receiver: AnySLValue?
            ): AnySLValue {
                val type = Type.fromValue(args[0].value)
                return SLString(type.toString())
            }
        })

        natives.defineNative(object : SLNativeFunction("launchArgs", Type.ofArray(Type.STRING)) {
            override fun call(
                vm: VM,
                args: Array<AnySLValue>,
                typeArgs: Array<SLType>,
                receiver: AnySLValue?
            ): AnySLValue {
                return SLArrayObj(SLArray(vm.launchArgs.size, vm, Type.STRING).overwrite(vm.launchArgs.map { SLString(it) }
                    .toTypedArray()))
            }
        })

        natives.defineNative(object : SLNativeFunction("cls", Type.CLASS, arrayOf(Type.OBJECT)) {
            override fun call(
                vm: VM,
                args: Array<AnySLValue>,
                typeArgs: Array<SLType>,
                receiver: AnySLValue?
            ): AnySLValue {
                val obj = args[0] as SLClassInstanceObj
                return SLClassObj(obj.value.clazz)
            }
        })

        natives.defineNative(object : SLNativeFunction("loadClass", Type.Union(listOf(Type.NIL,Type.CLASS)), arrayOf(Type.STRING)) {
            override fun call(
                vm: VM,
                args: Array<AnySLValue>,
                typeArgs: Array<SLType>,
                receiver: AnySLValue?
            ): AnySLValue {
                vm.isType<String>(args[0])?.let {
                    return vm.findClass(it) ?: SLNil
                }
                return SLNil
            }
        })

        natives.defineNative(object : SLNativeFunction(
            "loadFile",
            Type.nullable(Type.ofFunction("", Type.NIL, listOf())),
            arrayOf(Type.STRING)) {
            override fun call(
                vm: VM,
                args: Array<AnySLValue>,
                typeArgs: Array<SLType>,
                receiver: AnySLValue?
            ): AnySLValue {
                vm.isType<String>(args[0])?.let { file ->
                    try {
                        vm.sunlite.readStreamFunction.apply(file)?.use { s ->
                            val program: SLFunction = SLFunction.read(DataInputStream(s), vm)
                            program.chunk.debugInfo.classData.forEach { (string, data) ->
                                vm.classes[string] = data
                            }
                            return SLClosureObj(SLClosure(program))
                        }
                    } catch (e: Exception){
                        return SLNil
                    }
                }
                return SLNil
            }
        })

        natives.defineNative(object : SLNativeFunction(
            "load",
            Type.nullable(Type.ofFunction("", Type.NIL, listOf())),
            arrayOf(Type.ofArray(Type.BYTE))) {
            override fun call(
                vm: VM,
                args: Array<AnySLValue>,
                typeArgs: Array<SLType>,
                receiver: AnySLValue?
            ): AnySLValue {
                val bytes = (args[0].value as SLArray).internal().map { it.value as Byte }.toByteArray()
                try {
                    bytes.inputStream().use { s ->
                        val program: SLFunction = SLFunction.read(DataInputStream(s), vm)
                        program.chunk.debugInfo.classData.forEach { (string, data) ->
                            vm.classes[string] = data
                        }
                        return SLClosureObj(SLClosure(program))
                    }
                } catch (e: Exception){
                    return SLNil
                }
            }
        })

        //todo: think about if this is the best idea
        /*natives.defineNative(object : SLNativeFunction("load", Type.Union(listOf(Type.NIL, Type.ofFunction("", Type.NIL, listOf()))), 1) {
            override fun call(
                vm: VM,
                args: Array<AnySLValue>,
                typeArgs: Array<SLType>,
                receiver: AnySLValue?
            ): AnySLValue {
                vm.isType<String>(args[0])?.let {
                    return SLClosureObj(SLClosure(vm.sunlite.compile(it) ?: return SLNil))
                }
                return SLNil
            }
        })

        natives.defineNative(object : SLNativeFunction("loadFile", Type.Union(listOf(Type.NIL, Type.ofFunction("", Type.NIL, listOf()))), 1) {
            override fun call(
                vm: VM,
                args: Array<AnySLValue>,
                typeArgs: Array<SLType>,
                receiver: AnySLValue?
            ): AnySLValue {
                vm.isType<String>(args[0])?.let {
                    return SLClosureObj(SLClosure(vm.sunlite.compile(vm.sunlite.readFunction.apply(it) ?: return SLNil, it) ?: return SLNil))
                }
                return SLNil
            }
        })*/

        /*natives.defineNative(object : SLNativeFunction("load", Type.ofFunction("", Type.NIL, listOf()), 1) {
            override fun call(
                vm: VM,
                args: Array<AnySLValue>,
                typeArgs: Array<SLType>,
                receiver: AnySLValue?
            ): AnySLValue {
                val code = args[0] as SLString
                return vm.loadString(code.value) ?: SLNil
            }
        })*/

        natives.defineNative(object : SLNativeFunction("getStacktrace", Type.ofArray(Type.STRING), arrayOf(Type.BOOLEAN)) {
            override fun call(
                vm: VM,
                args: Array<AnySLValue>,
                typeArgs: Array<SLType>,
                receiver: AnySLValue?
            ): AnySLValue {
                val trace = vm.getCurrentStacktrace((args[0] as SLBool).value)
                return SLArrayObj(SLArray(trace.size, vm, Type.STRING).overwrite(trace as Array<AnySLValue>))
            }
        })

        natives.defineNative(object : SLNativeFunction(
            "sunlite::stdlib::enum::Enum#entries",
            Type.ofArray(Type.ofObject("sunlite::stdlib::enum::Enum"))) {
            override fun call(
                vm: VM,
                args: Array<AnySLValue>,
                typeArgs: Array<SLType>,
                receiver: AnySLValue?
            ): AnySLValue {
	            val clazz: SLClass =
                    when (receiver) {
                        is SLClassObj -> {
	                        receiver.value
                        }
                        is SLClassInstanceObj -> {
                            receiver.value.clazz
                        }
                        else -> {
                            vm.throwException("Invalid receiver: ${receiver}.")
                            return SLNil
                        }
	                }
                val list = mutableListOf<AnySLValue>()
                clazz.staticFields.filter { Type.contains(it.value.type, Type.ofObject("sunlite::stdlib::enum::Enum"), vm, vm.sunlite) }.forEach {
                    list.add(it.value.value)
                }
                return SLArrayObj(SLArray(list.size, vm, Type.ofObject("sunlite::stdlib::enum::Enum")).overwrite(list.toTypedArray()))
            }
        })
        natives.defineNative(object : SLNativeFunction("sunlite::stdlib::enum::Enum#fromName",
            Type.ofObject("sunlite::stdlib::enum::Enum"),
            arrayOf(Type.STRING)) {
            override fun call(
                vm: VM,
                args: Array<AnySLValue>,
                typeArgs: Array<SLType>,
                receiver: AnySLValue?
            ): AnySLValue {
                val clazz: SLClass =
                    when (receiver) {
                        is SLClassObj -> {
	                        receiver.value
                        }
                        is SLClassInstanceObj -> {
                            receiver.value.clazz
                        }
                        else -> {
                            vm.throwException("Invalid receiver: ${receiver}.")
                            return SLNil
                        }
                    }
                val name: String = (args[0] as SLString).value
                clazz.staticFields.filter { Type.contains(it.value.type, Type.ofObject("sunlite::stdlib::enum::Enum"), vm, vm.sunlite) }.forEach {
                    if(it.key == name){
                        return it.value.value
                    }
                }
                vm.throwException("Enum value '$name; not found in enum '${clazz.name}'.")
                return SLNil
            }
        })
    }

    fun registerString(natives: NativesContainer) {
        natives.defineNative(object : SLNativeFunction(
            "sunlite::stdlib::string::Strings#find",
            Type.Union(listOf(Type.STRING, Type.NIL)),
            arrayOf(Type.STRING, Type.STRING)) {
            override fun call(vm: VM, args: Array<AnySLValue>, typeArgs: Array<SLType>, receiver: AnySLValue?): AnySLValue {
                vm.isType<String>(args[0])?.let { s -> vm.isType<String>(args[1])?.let { pattern ->
                    pattern.toRegex().find(s)?.let { return SLString(it.value) }
                    return SLNil
                } }
                return SLNil
            }
        })

        natives.defineNative(object : SLNativeFunction("sunlite::stdlib::string::Strings#len", Type.INT, arrayOf(Type.STRING)) {
            override fun call(vm: VM, args: Array<AnySLValue>, typeArgs: Array<SLType>, receiver: AnySLValue?): AnySLValue {
                val s = (args[0] as SLString).value
                return SLInt(s.length)
            }
        })

        natives.defineNative(object : SLNativeFunction("sunlite::stdlib::string::Strings#reverse", Type.STRING, arrayOf(Type.STRING)) {
            override fun call(vm: VM, args: Array<AnySLValue>, typeArgs: Array<SLType>, receiver: AnySLValue?): AnySLValue {
                val s = (args[0] as SLString).value
                return SLString(s.reversed())
            }
        })

        natives.defineNative(object : SLNativeFunction("sunlite::stdlib::string::Strings#sub", Type.STRING, arrayOf(Type.STRING, Type.INT, Type.INT)) {
            override fun call(vm: VM, args: Array<AnySLValue>, typeArgs: Array<SLType>, receiver: AnySLValue?): AnySLValue {
                val s = (args[0] as SLString).value
                val from = (args[1] as SLNumber).value.toInt()
                val to = (args[2] as SLNumber).value.toInt().coerceAtMost(s.length)
                try {
                    return SLString(s.substring(from, to))
                } catch (e: IndexOutOfBoundsException) {
                    vm.runtimeError(VMExceptions.INDEX_OUT_OF_BOUNDS, e.message ?: "null")
                }
                return SLString("")
            }
        })

        natives.defineNative(object : SLNativeFunction("sunlite::stdlib::string::Strings#repeat", Type.STRING, arrayOf(Type.STRING, Type.INT, Type.STRING)) {
            override fun call(vm: VM, args: Array<AnySLValue>, typeArgs: Array<SLType>, receiver: AnySLValue?): AnySLValue {
                val s = (args[0] as SLString).value
                val n = (args[1] as SLNumber).value.toInt()
                val separator = (args[2] as SLString).value
                return SLString(Array(n) { s }.joinToString(separator))
            }
        })

        natives.defineNative(object : SLNativeFunction("sunlite::stdlib::string::Strings#format", Type.STRING, arrayOf(Type.STRING, Type.ARRAY)) {
            override fun call(vm: VM, args: Array<AnySLValue>, typeArgs: Array<SLType>, receiver: AnySLValue?): AnySLValue {
                val s = (args[0] as SLString).value
                val fmt = (args[1] as SLArrayObj).value.internal()
                return SLString(s.format(*fmt))
            }
        })

        natives.defineNative(object : SLNativeFunction("sunlite::stdlib::string::Strings#replace", Type.STRING, arrayOf(Type.STRING, Type.STRING, Type.STRING)) {
            override fun call(vm: VM, args: Array<AnySLValue>, typeArgs: Array<SLType>, receiver: AnySLValue?): AnySLValue {
                val s = (args[0] as SLString).value
                val replace = (args[0] as SLString).value
                val with = (args[0] as SLString).value
                return SLString(s.replace(replace, with))
            }
        })

        natives.defineNative(object : SLNativeFunction("sunlite::stdlib::string::Strings#trim", Type.STRING,arrayOf(Type.STRING)) {
            override fun call(vm: VM, args: Array<AnySLValue>, typeArgs: Array<SLType>, receiver: AnySLValue?): AnySLValue {
                val s = (args[0] as SLString).value
                return SLString(s.filterNot { it.isWhitespace() })
            }
        })

        natives.defineNative(object : SLNativeFunction("sunlite::stdlib::string::Strings#contains", Type.BOOLEAN, arrayOf(Type.STRING, Type.STRING)) {
            override fun call(vm: VM, args: Array<AnySLValue>, typeArgs: Array<SLType>, receiver: AnySLValue?): AnySLValue {
                val s = (args[0] as SLString).value
                val s2 = (args[1] as SLString).value
                return SLBool.of(s.contains(s2))
            }
        })

        natives.defineNative(object : SLNativeFunction("sunlite::stdlib::string::Strings#at", Type.STRING, arrayOf(Type.STRING, Type.INT)) {
            override fun call(vm: VM, args: Array<AnySLValue>, typeArgs: Array<SLType>, receiver: AnySLValue?): AnySLValue {
                val s = (args[0] as SLString).value
                val index = (args[1] as SLInt).value
                try {
                    return SLString(s[index].toString())
                } catch (e: IndexOutOfBoundsException) {
                    vm.runtimeError(VMExceptions.INDEX_OUT_OF_BOUNDS, e.message ?: "null")
                }
                return SLString("")
            }
        })
    }

    fun registerMath(natives: NativesContainer) {
        natives.defineNative(object : SLNativeFunction("abs", Type.DOUBLE, arrayOf(Type.DOUBLE)) {
            override fun call(vm: VM, args: Array<AnySLValue>, typeArgs: Array<SLType>, receiver: AnySLValue?): AnySLValue {
                val number = (args[0] as SLNumber).value
                return SLDouble(abs(number.toDouble()))
            }
        })

        natives.defineNative(object : SLNativeFunction("acos", Type.DOUBLE, arrayOf(Type.DOUBLE)) {
            override fun call(vm: VM, args: Array<AnySLValue>, typeArgs: Array<SLType>, receiver: AnySLValue?): AnySLValue {
                val number = (args[0] as SLNumber).value
                return SLDouble(acos(number.toDouble()))
            }
        })

        natives.defineNative(object : SLNativeFunction("asin", Type.DOUBLE, arrayOf(Type.DOUBLE)) {
            override fun call(vm: VM, args: Array<AnySLValue>, typeArgs: Array<SLType>, receiver: AnySLValue?): AnySLValue {
                val number = (args[0] as SLNumber).value
                return SLDouble(asin(number.toDouble()))
            }
        })

        natives.defineNative(object : SLNativeFunction("atan", Type.DOUBLE, arrayOf(Type.DOUBLE)) {
            override fun call(vm: VM, args: Array<AnySLValue>, typeArgs: Array<SLType>, receiver: AnySLValue?): AnySLValue {
                val number = (args[0] as SLNumber).value
                return SLDouble(atan(number.toDouble()))
            }
        })

        natives.defineNative(object : SLNativeFunction("atan2", Type.DOUBLE, arrayOf(Type.DOUBLE, Type.DOUBLE)) {
            override fun call(vm: VM, args: Array<AnySLValue>, typeArgs: Array<SLType>, receiver: AnySLValue?): AnySLValue {
                val y = (args[0] as SLNumber).value
                val x = (args[1] as SLNumber).value
                return SLDouble(atan2(y.toDouble(), x.toDouble()))
            }
        })

        natives.defineNative(object : SLNativeFunction("ceil", Type.DOUBLE, arrayOf(Type.DOUBLE)) {
            override fun call(vm: VM, args: Array<AnySLValue>, typeArgs: Array<SLType>, receiver: AnySLValue?): AnySLValue {
                val number = (args[0] as SLNumber).value
                return SLDouble(ceil(number.toDouble()))
            }
        })

        natives.defineNative(object : SLNativeFunction("cos", Type.DOUBLE, arrayOf(Type.DOUBLE)) {
            override fun call(vm: VM, args: Array<AnySLValue>, typeArgs: Array<SLType>, receiver: AnySLValue?): AnySLValue {
                val number = (args[0] as SLNumber).value
                return SLDouble(cos(number.toDouble()))
            }
        })

        natives.defineNative(object : SLNativeFunction("deg", Type.DOUBLE, arrayOf(Type.DOUBLE)) {
            override fun call(vm: VM, args: Array<AnySLValue>, typeArgs: Array<SLType>, receiver: AnySLValue?): AnySLValue {
                val number = (args[0] as SLNumber).value
                return SLDouble(Math.toDegrees(number.toDouble()))
            }
        })

        natives.defineNative(object : SLNativeFunction("rad", Type.DOUBLE, arrayOf(Type.DOUBLE)) {
            override fun call(vm: VM, args: Array<AnySLValue>, typeArgs: Array<SLType>, receiver: AnySLValue?): AnySLValue {
                val number = (args[0] as SLNumber).value
                return SLDouble(Math.toRadians(number.toDouble()))
            }
        })

        natives.defineNative(object : SLNativeFunction("exp", Type.DOUBLE, arrayOf(Type.DOUBLE)) {
            override fun call(vm: VM, args: Array<AnySLValue>, typeArgs: Array<SLType>, receiver: AnySLValue?): AnySLValue {
                val number = (args[0] as SLNumber).value
                return SLDouble(exp(number.toDouble()))
            }
        })

        natives.defineNative(object : SLNativeFunction("floor", Type.DOUBLE, arrayOf(Type.DOUBLE)) {
            override fun call(vm: VM, args: Array<AnySLValue>, typeArgs: Array<SLType>, receiver: AnySLValue?): AnySLValue {
                val number = (args[0] as SLNumber).value
                return SLDouble(floor(number.toDouble()))
            }
        })

        natives.defineNative(object : SLNativeFunction("fmod", Type.DOUBLE, arrayOf(Type.DOUBLE, Type.DOUBLE)) {
            override fun call(vm: VM, args: Array<AnySLValue>, typeArgs: Array<SLType>, receiver: AnySLValue?): AnySLValue {
                val x = (args[0] as SLNumber).value
                val y = (args[1] as SLNumber).value
                return SLDouble(Math.floorMod(x.toInt(), y.toInt()).toDouble())
            }
        })

        natives.defineNative(object : SLNativeFunction("log", Type.DOUBLE, arrayOf(Type.DOUBLE, Type.DOUBLE)) {
            override fun call(vm: VM, args: Array<AnySLValue>, typeArgs: Array<SLType>, receiver: AnySLValue?): AnySLValue {
                val x = (args[0] as SLNumber).value
                val base = (args[1] as SLNumber).value
                return SLDouble(log(x.toDouble(), base.toDouble()))
            }
        })

        natives.defineNative(object : SLNativeFunction("max", Type.DOUBLE, arrayOf(Type.DOUBLE, Type.DOUBLE)) {
            override fun call(vm: VM, args: Array<AnySLValue>, typeArgs: Array<SLType>, receiver: AnySLValue?): AnySLValue {
                val x = (args[0] as SLNumber).value
                val y = (args[1] as SLNumber).value
                return SLDouble(max(x.toDouble(), y.toDouble()))
            }
        })

        natives.defineNative(object : SLNativeFunction("min", Type.DOUBLE, arrayOf(Type.DOUBLE, Type.DOUBLE)) {
            override fun call(vm: VM, args: Array<AnySLValue>, typeArgs: Array<SLType>, receiver: AnySLValue?): AnySLValue {
                val x = (args[0] as SLNumber).value
                val y = (args[1] as SLNumber).value
                return SLDouble(min(x.toDouble(), y.toDouble()))
            }
        })

        natives.defineNative(object : SLNativeFunction("pow", Type.DOUBLE, arrayOf(Type.DOUBLE, Type.DOUBLE)) {
            override fun call(vm: VM, args: Array<AnySLValue>, typeArgs: Array<SLType>, receiver: AnySLValue?): AnySLValue {
                val x = (args[0] as SLNumber).value
                val y = (args[1] as SLNumber).value
                return SLDouble(x.toDouble().pow(y.toDouble()))
            }
        })

        natives.defineNative(object : SLNativeFunction("pi", Type.DOUBLE) {
            override fun call(vm: VM, args: Array<AnySLValue>, typeArgs: Array<SLType>, receiver: AnySLValue?): AnySLValue {
                return SLDouble(Math.PI)
            }
        })

        natives.defineNative(object : SLNativeFunction("sin", Type.DOUBLE, arrayOf(Type.DOUBLE)) {
            override fun call(vm: VM, args: Array<AnySLValue>, typeArgs: Array<SLType>, receiver: AnySLValue?): AnySLValue {
                val number = (args[0] as SLNumber).value
                return SLDouble(sin(number.toDouble()))
            }
        })

        natives.defineNative(object : SLNativeFunction("sqrt", Type.DOUBLE, arrayOf(Type.DOUBLE)) {
            override fun call(vm: VM, args: Array<AnySLValue>, typeArgs: Array<SLType>, receiver: AnySLValue?): AnySLValue {
                val number = (args[0] as SLNumber).value
                return SLDouble(sqrt(number.toDouble()))
            }
        })

        natives.defineNative(object : SLNativeFunction("tan", Type.DOUBLE, arrayOf(Type.DOUBLE)) {
            override fun call(vm: VM, args: Array<AnySLValue>, typeArgs: Array<SLType>, receiver: AnySLValue?): AnySLValue {
                val number = (args[0] as SLNumber).value
                return SLDouble(tan(number.toDouble()))
            }
        })

        natives.defineNative(object : SLNativeFunction("exit", Type.DOUBLE, arrayOf(Type.INT)) {
            override fun call(vm: VM, args: Array<AnySLValue>, typeArgs: Array<SLType>, receiver: AnySLValue?): AnySLValue {
                val number = (args[0] as SLNumber).value
                exitProcess(number.toInt())
            }
        })

        natives.defineNative(object : SLNativeFunction("cosh", Type.DOUBLE, arrayOf(Type.DOUBLE)) {
            override fun call(vm: VM, args: Array<AnySLValue>, typeArgs: Array<SLType>, receiver: AnySLValue?): AnySLValue {
                val number = (args[0] as SLNumber).value
                return SLDouble(cosh(number.toDouble()))
            }
        })

        natives.defineNative(object : SLNativeFunction("sinh", Type.DOUBLE, arrayOf(Type.DOUBLE)) {
            override fun call(vm: VM, args: Array<AnySLValue>, typeArgs: Array<SLType>, receiver: AnySLValue?): AnySLValue {
                val number = (args[0] as SLNumber).value
                return SLDouble(sinh(number.toDouble()))
            }
        })

        natives.defineNative(object : SLNativeFunction("tanh", Type.DOUBLE, arrayOf(Type.DOUBLE)) {
            override fun call(vm: VM, args: Array<AnySLValue>, typeArgs: Array<SLType>, receiver: AnySLValue?): AnySLValue {
                val number = (args[0] as SLNumber).value
                return SLDouble(tanh(number.toDouble()))
            }
        })
    }

    fun registerReflect(natives: NativesContainer) {
        natives.defineNative(object : SLNativeFunction(
            "sunlite::stdlib::reflect::Reflect#getMethodNames",
            Type.ofArray(Type.STRING),
            arrayOf(Type.Union(Type.OBJECT, Type.CLASS))) {
            override fun call(vm: VM, args: Array<AnySLValue>, typeArgs: Array<SLType>, receiver: AnySLValue?): AnySLValue {
                val clazz = args[0]
                val array: Array<AnySLValue>
                if(clazz is SLClassObj){
                    array = clazz.value.methods.keys.map { SLString(it) }.toTypedArray()
                } else if(clazz is SLClassInstanceObj){
                    array = clazz.value.clazz.methods.map { SLString(it.key) }.toTypedArray()
                } else {
                    vm.throwException("Only classes and class instances can have methods.")
                    return SLNil
                }
                return SLArrayObj(SLArray(array.size, vm, Type.STRING).overwrite(array))
            }
        })
        natives.defineNative(object : SLNativeFunction("sunlite::stdlib::reflect::Reflect#getFieldNames",
            Type.ofArray(Type.STRING),
            arrayOf(Type.Union(Type.OBJECT, Type.CLASS))) {
            override fun call(vm: VM, args: Array<AnySLValue>, typeArgs: Array<SLType>, receiver: AnySLValue?): AnySLValue {
                val clazz = args[0]
                val array: Array<AnySLValue>
                if(clazz is SLClassObj){
                    array = clazz.value.staticFields.map { SLString(it.key) }.toTypedArray()
                } else if(clazz is SLClassInstanceObj){
                    array = clazz.value.fields.map { SLString(it.key) }.toTypedArray()
                } else {
                    vm.throwException("Only classes and class instances can have fields.")
                    return SLNil
                }
                return SLArrayObj(SLArray(array.size, vm, Type.STRING).overwrite(array))
            }
        })
        natives.defineNative(object : SLNativeFunction("sunlite::stdlib::reflect::Reflect#getAnnotations",
            Type.ofArray(Type.STRING),
            arrayOf(Type.FUNCTION)) {
            override fun call(
                vm: VM,
                args: Array<AnySLValue>,
                typeArgs: Array<SLType>,
                receiver: AnySLValue?
            ): AnySLValue {
                val o = args[0]
                vm.typeChecker.checkType(Type.FUNCTION, Type.fromValue(o.value), true)
                val func: SLFunction = when(o){
                    is SLClosureObj -> o.value.function
                    is SLBoundMethodObj -> o.value.method.function
                    else -> return SLNil
                }
                return SLArrayObj(SLArray(func.annotations.size, vm, Type.STRING).overwrite(func.annotations.map { SLString(it) }.toTypedArray()))
            }
        })

        natives.defineNative(object : SLNativeFunction("sunlite::stdlib::reflect::Reflect#getMethod",
            Type.Union(listOf(Type.FUNCTION, Type.NIL)),
            arrayOf(Type.Union(Type.OBJECT, Type.CLASS), Type.STRING)) {
            override fun call(
                vm: VM,
                args: Array<AnySLValue>,
                typeArgs: Array<SLType>,
                receiver: AnySLValue?
            ): AnySLValue {
                val clazz = args[0]
                val arg1 = args[1]
	            if (!vm.typeChecker.checkType(Type.STRING, Type.fromValue(arg1), true)) {
		            return SLNil
	            }
                val name = arg1.value as String
	            when (clazz) {
		            is SLClassObj -> {
			            return clazz.value.methods[name] ?: SLNil
		            }

		            is SLClassInstanceObj -> {
			            return clazz.value.clazz.methods[name] ?: SLNil
		            }

		            else -> {
			            vm.throwException("Only classes and class instances can have methods.")
			            return SLNil
		            }
	            }
            }
        })

        natives.defineNative(object : SLNativeFunction("sunlite::stdlib::reflect::Field#loadField", Type.NIL) {
            override fun call(vm: VM, args: Array<AnySLValue>, typeArgs: Array<SLType>, receiver: AnySLValue?): AnySLValue {
                val obj = receiver!!.value as SLClassInstance
                vm.typeChecker.checkType(Type.ofObject("sunlite::stdlib::reflect::Field"), Type.fromValue(obj), true)
                val c = obj.fields["clazz"]!!.value.value
                val name = obj.fields["name"]!!.value.value as String
                val field: SLField
                if(c is SLClass){
	                if (c.staticFields[name] == null) {
                        vm.throwException("No static field '$name' in class '${c.name}'.")
                        return SLNil
                    }
	                field = c.staticFields[name]!!
                } else if(c is SLClassInstance){
                    if (c.fields[name] == null) {
	                    if (c.clazz.staticFields[name] == null) {
                            vm.throwException("No static or instance field '$name' in class '${c.clazz.name}'.")
		                    return SLNil
	                    } else {
                            field = c.clazz.staticFields[name]!!
                        }
                    } else {
                        field = c.fields[name]!!
                    }
                } else {
                    vm.throwException("Only classes and class instances can have fields.")
                    return SLNil
                }
                obj.fields["<foreign>field"] = field
                return SLNil
            }
        })
        natives.defineNative(object : SLNativeFunction("sunlite::stdlib::reflect::Field#get", Type.NULLABLE_ANY,arrayOf(),1) {
            override fun call(
                vm: VM,
                args: Array<AnySLValue>,
                typeArgs: Array<SLType>,
                receiver: AnySLValue?
            ): AnySLValue {
                val field = receiver!!.value as SLClassInstance
                vm.typeChecker.checkType(Type.ofObject("sunlite::stdlib::reflect::Field"), Type.fromValue(field), true)
                field.fields["<foreign>field"]?.let {
                    return it.value
                }
                vm.throwException("Tried to get value from uninitialized field.")
                return SLNil
            }
        })
        natives.defineNative(object : SLNativeFunction("sunlite::stdlib::reflect::Field#set", Type.NIL,arrayOf(Type.NULLABLE_ANY)) {
            override fun call(
                vm: VM,
                args: Array<AnySLValue>,
                typeArgs: Array<SLType>,
                receiver: AnySLValue?
            ): AnySLValue {
                val field = receiver!!.value as SLClassInstance
                val value = args[0]
                vm.typeChecker.checkType(Type.ofObject("sunlite::stdlib::reflect::Field"), Type.fromValue(field), true)
                field.fields["<foreign>field"]?.let {
                    vm.typeChecker.checkType(it.type, Type.fromValue(value.value), true)
                    it.value = value
                    return SLNil
                }
                vm.throwException("Tried to set value of uninitialized field.")
                return SLNil
            }
        })
    }

}