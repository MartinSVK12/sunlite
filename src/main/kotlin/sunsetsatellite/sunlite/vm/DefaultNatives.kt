package sunsetsatellite.sunlite.vm

import sunsetsatellite.sunlite.lang.CompilerDataReceiver
import sunsetsatellite.sunlite.lang.CompilerError
import sunsetsatellite.sunlite.lang.Sunlite
import sunsetsatellite.sunlite.lang.Type
import sunsetsatellite.sunlite.lang.Type.Companion.ARRAY
import sunsetsatellite.sunlite.lang.Type.Companion.BOOLEAN
import sunsetsatellite.sunlite.lang.Type.Companion.BYTE
import sunsetsatellite.sunlite.lang.Type.Companion.CLASS
import sunsetsatellite.sunlite.lang.Type.Companion.DOUBLE
import sunsetsatellite.sunlite.lang.Type.Companion.FUNCTION
import sunsetsatellite.sunlite.lang.Type.Companion.INT
import sunsetsatellite.sunlite.lang.Type.Companion.NIL
import sunsetsatellite.sunlite.lang.Type.Companion.NULLABLE_ANY
import sunsetsatellite.sunlite.lang.Type.Companion.OBJECT
import sunsetsatellite.sunlite.lang.Type.Companion.STRING
import sunsetsatellite.sunlite.lang.Type.Companion.TUPLE
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.FileReader
import java.io.FileWriter
import java.io.IOException
import java.io.OutputStream
import java.nio.file.CopyOption
import java.nio.file.Files
import kotlin.concurrent.thread
import kotlin.io.path.Path
import kotlin.math.*
import kotlin.random.Random
import kotlin.system.exitProcess

@Suppress("unused")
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

    fun stdlib(s: String) = "sunlite::stdlib::$s"

    fun NativesContainer.makeNative(name: String, returnType: Type, arity: Array<Type> = arrayOf(), typeArity: Int = 0, varargs: Boolean = false,
                                    call: (vm: VM, args: Array<AnySLValue>, typeArgs: Array<SLType>, receiver: AnySLValue?) -> AnySLValue) {
        return this.defineNative(object : SLNativeFunction(name, returnType, arity, typeArity, varargs) {
            override fun call(
                vm: VM,
                args: Array<AnySLValue>,
                typeArgs: Array<SLType>,
                receiver: AnySLValue?
            ): AnySLValue {
                return call(vm, args, typeArgs, receiver)
            }
        })
    }

    inline fun <reified T : Throwable> protectedFrom(vm: VM, err: VMExceptions, whenCaught: ()->Unit = {}, f: ()->Unit) {
        try {
            f()
        } catch (e: T) {
            vm.runtimeError(err, e.message)
            whenCaught()
        }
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
            Type.nullable(STRING)) {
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
            NIL,
            arrayOf(STRING, FUNCTION, Type.ofArray(STRING))) {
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
                    threadVm.classLoader = vm.classLoader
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
                                    threadVm.terminate()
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
            NIL
        ) {
            @Suppress("DEPRECATION")
            override fun call(
                vm: VM,
                args: Array<AnySLValue>,
                typeArgs: Array<SLType>,
                receiver: AnySLValue?
            ): AnySLValue {
                val thread: SLClassInstance = (receiver as SLClassInstanceObj).value
                if(thread.fields.containsKey("<vm>")){
	                VM.threads[thread]?.second?.terminate()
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
            Type.Union(Type.ofArray(STRING), BOOLEAN),
            arrayOf(STRING, Type.ofArray(STRING))) {
            override fun call(vm: VM, args: Array<AnySLValue>, typeArgs: Array<SLType>, receiver: AnySLValue?): AnySLValue {
                val src = args[0].value as String
                val paths = (args[1].value as SLArray).internal().map { vm.isType<String>(it)!! }
                val sunlite = Sunlite(vm.sunlite)
                sunlite.path.addAll(paths)
                sunlite.dontRun = true
                //sunlite.logToStdout = true
                //sunlite.debug = true
                val errs = mutableListOf<String>()
                sunlite.compilerDataReceivers.add(object : CompilerDataReceiver {
                    override fun error(error: CompilerError) {
                        errs.add("[${error.token.file}, line ${error.token.line}${", ${error.token.pos}"}] Error: ${error.message}")
                    }
                })
                val bytes = mutableListOf<Byte>()
                try {
                    vm.sunlite.readFunction.apply(src)?.let {
                        sunlite.runString( it, src)
                        ?.frameStack?.peek()?.closure?.function
                        ?.write(DataOutputStream(object : OutputStream() {
                            override fun write(b: Int) {
                                bytes.add(b.toByte())
                            }
                        })) ?: return SLArrayObj.of(vm, STRING, *errs.toTypedArray())
                        return SLArrayObj.of(vm, BYTE, *bytes.toTypedArray())
                    }
                    return SLArrayObj.of(vm, STRING, "Failed to open file '$src'.")
                } catch (e: Exception) {
                    if(vm.sunlite.stacktrace){
                        e.printStackTrace()
                    }
                    return SLArrayObj.of(vm, STRING, e.message ?: "Compilation failed.")
                }
            }
        })

        natives.defineNative(object : SLNativeFunction(
            "sunlite::sdk::compiler::Compiler#compile",
            Type.Union(Type.ofArray(STRING), Type.ofArray(BYTE)),
            arrayOf(STRING, Type.ofArray(STRING))) {
            override fun call(
                vm: VM,
                args: Array<AnySLValue>,
                typeArgs: Array<SLType>,
                receiver: AnySLValue?
            ): AnySLValue {
                try {
                    val bytes = vm.compile(
                        args[0].value as String,
                        (args[1].value as SLArray).internal().map { vm.isType<String>(it)!! })
                    return SLArrayObj.of(vm, BYTE, *bytes.toTypedArray())
                } catch (e: CompilationException) {
                    return SLArrayObj.of(vm, STRING, *e.errs.toTypedArray())
                }
            }
        })
    }

    fun registerIO(natives: NativesContainer) {
        natives.defineNative(object : SLNativeFunction("print", NIL, arrayOf(NULLABLE_ANY)) {
            override fun call(vm: VM, args: Array<AnySLValue>, typeArgs: Array<SLType>, receiver: AnySLValue?): AnySLValue {
                val value = args[0]
                vm.sunlite.printInfo(if (value is SLString) value.value else value.toString())
                return SLNil
            }
        })

        natives.makeNative(
            stdlib("io::File#create"),
            BOOLEAN
        )
        {
            vm, args, typeArgs, receiver ->
            val path = SLClassInstance.getFieldValue<String>(receiver, "path")
            protectedFrom<IOException>(vm, VMExceptions.IO_ERROR) {
                return@makeNative SLBool.of(File(path).createNewFile())
            }
            return@makeNative SLNil
        }

        natives.makeNative(
            stdlib("io::File#createDir"),
            BOOLEAN, arrayOf(BOOLEAN))
        {
            vm, args, typeArgs, receiver ->
            val path = SLClassInstance.getFieldValue<String>(receiver, "path")

            return@makeNative if(args[0].value as Boolean)
                SLBool.of(File(path).mkdirs())
            else
                SLBool.of(File(path).mkdir())
        }

        natives.makeNative(
            stdlib("io::File#parent"),
            Type.nullable(STRING)
        )
        {
                vm, args, typeArgs, receiver ->
            val path = SLClassInstance.getFieldValue<String>(receiver, "path")

            return@makeNative SLString(File(path).parent ?: return@makeNative SLNil)
        }

        natives.makeNative(
            stdlib("io::File#exists"),
            BOOLEAN
        )
        {
                vm, args, typeArgs, receiver ->
            val path = SLClassInstance.getFieldValue<String>(receiver, "path")

            return@makeNative SLBool.of(File(path).exists())
        }

        natives.makeNative(
            stdlib("io::File#isDir"),
            BOOLEAN
        )
        {
                vm, args, typeArgs, receiver ->
            val path = SLClassInstance.getFieldValue<String>(receiver, "path")

            return@makeNative SLBool.of(File(path).isDirectory)
        }

        natives.makeNative(
            stdlib("io::File#isFile"),
            BOOLEAN
        )
        {
                vm, args, typeArgs, receiver ->
            val path = SLClassInstance.getFieldValue<String>(receiver, "path")

            return@makeNative SLBool.of(File(path).isFile)
        }

        natives.makeNative(
            stdlib("io::File#list"),
            Type.ofArray(STRING))
        {
            vm, args, typeArgs, receiver ->
            val path = SLClassInstance.getFieldValue<String>(receiver, "path")
            val paths = vm.sunlite.dirListFunction.apply(Path(path))
                .map { it.toString() }
                .toTypedArray()
            return@makeNative SLArrayObj.of(vm, STRING, *paths)
        }

        natives.makeNative(
            stdlib("io::File#delete"),
            BOOLEAN
        )
        {
                vm, args, typeArgs, receiver ->
            val path = SLClassInstance.getFieldValue<String>(receiver, "path")

            return@makeNative SLBool.of(File(path).delete())
        }

        natives.makeNative(
            stdlib("io::File#move"),
            BOOLEAN, arrayOf(STRING)
        )
        {
                vm, args, typeArgs, receiver ->
            val path = SLClassInstance.getFieldValue<String>(receiver, "path")
            protectedFrom<IOException>(vm, VMExceptions.IO_ERROR){
                val newPath = Files.move(Path(path),Path(args[0].value as String))
                SLClassInstance.setFieldValue(receiver, "path", SLString(newPath.toString()))
                return@makeNative SLBool.of(true)
            }

            return@makeNative SLBool.of(false)
        }

        natives.makeNative(
            stdlib("io::FileInputStream#open"),
            NIL, arrayOf(Type.ofObject(stdlib("io::File"))))
        {
                vm, args, typeArgs, receiver ->
            val stream = receiver!!.value as SLClassInstance
            val path = SLClassInstance.getFieldValue<String>(args[0], "path")

            protectedFrom<FileNotFoundException>(vm, VMExceptions.IO_ERROR) {
                stream.fields["<stream>"] = SLField(Type.UNKNOWN, SLForeignObject(FileInputStream(path)))
            }

            return@makeNative SLNil
        }

        natives.makeNative(
            stdlib("io::FileInputStream#close"),
            NIL
        )
        {
                vm, args, typeArgs, receiver ->
            val javaStream = SLClassInstance.getFieldValue<FileInputStream>(receiver, "<stream>")
            protectedFrom<IOException>(vm, VMExceptions.IO_ERROR) {
                javaStream.close()
                (receiver!!.value as SLClassInstance).fields["closed"]!!.value = SLBool.TRUE
            }
            return@makeNative SLNil
        }

        natives.makeNative(
            stdlib("io::FileInputStream#read0"),
            Type.nullable(BYTE))
        {
                vm, args, typeArgs, receiver ->
            val javaStream = SLClassInstance.getFieldValue<FileInputStream>(receiver, "<stream>")
            protectedFrom<IOException>(vm, VMExceptions.IO_ERROR) {
                val byte = javaStream.read()
                if(byte == -1) return@makeNative SLNil
                return@makeNative SLByte(byte.toByte())
            }
            return@makeNative SLNil
        }

        natives.makeNative(
            stdlib("io::FileOutputStream#open"),
            NIL, arrayOf(Type.ofObject(stdlib("io::File"))))
        {
                vm, args, typeArgs, receiver ->
            val stream = receiver!!.value as SLClassInstance
            val path = SLClassInstance.getFieldValue<String>(args[0], "path")

            protectedFrom<FileNotFoundException>(vm, VMExceptions.IO_ERROR) {
                stream.fields["<stream>"] = SLField(Type.UNKNOWN, SLForeignObject(FileOutputStream(path)))
            }

            return@makeNative SLNil
        }

        natives.makeNative(
            stdlib("io::FileOutputStream#close"),
            NIL
        )
        {
                vm, args, typeArgs, receiver ->
            val javaStream = SLClassInstance.getFieldValue<FileOutputStream>(receiver, "<stream>")
            protectedFrom<IOException>(vm, VMExceptions.IO_ERROR) {
                javaStream.close()
                (receiver!!.value as SLClassInstance).fields["closed"]!!.value = SLBool.TRUE
            }
            return@makeNative SLNil
        }

        natives.makeNative(
            stdlib("io::FileOutputStream#write0"),
            NIL, arrayOf(BYTE))
        {
                vm, args, typeArgs, receiver ->
            val javaStream = SLClassInstance.getFieldValue<FileOutputStream>(receiver, "<stream>")
            protectedFrom<IOException>(vm, VMExceptions.IO_ERROR) {
                javaStream.write((args[0].value as Byte).toInt())
            }
            return@makeNative SLNil
        }

        natives.makeNative(
            stdlib("io::FileReader#open"),
            NIL, arrayOf(Type.ofObject(stdlib("io::File"))))
        {
                vm, args, typeArgs, receiver ->
            val reader = receiver!!.value as SLClassInstance
            val path = SLClassInstance.getFieldValue<String>(args[0], "path")

            protectedFrom<FileNotFoundException>(vm, VMExceptions.IO_ERROR) {
                reader.fields["<stream>"] = SLField(Type.UNKNOWN, SLForeignObject(BufferedReader(FileReader(path))))
            }

            return@makeNative SLNil
        }

        natives.makeNative(
            stdlib("io::FileReader#close"),
            NIL
        )
        {
                vm, args, typeArgs, receiver ->
            val javaReader = SLClassInstance.getFieldValue<BufferedReader>(receiver, "<stream>")
            protectedFrom<IOException>(vm, VMExceptions.IO_ERROR) {
                javaReader.close()
                (receiver!!.value as SLClassInstance).fields["closed"]!!.value = SLBool.TRUE
            }
            return@makeNative SLNil
        }

        natives.makeNative(
            stdlib("io::FileReader#read0"),
            Type.nullable(STRING))
        {
                vm, args, typeArgs, receiver ->
            val javaReader = SLClassInstance.getFieldValue<BufferedReader>(receiver, "<stream>")
            protectedFrom<IOException>(vm, VMExceptions.IO_ERROR) {
                val short = javaReader.read()
                if(short == -1) return@makeNative SLNil
                return@makeNative SLString(short.toChar().toString())
            }
            return@makeNative SLNil
        }

        natives.makeNative(
            stdlib("io::FileReader#readLine0"),
            Type.nullable(STRING))
        {
                vm, args, typeArgs, receiver ->
            val javaReader = SLClassInstance.getFieldValue<BufferedReader>(receiver, "<stream>")
            protectedFrom<IOException>(vm, VMExceptions.IO_ERROR) {
	            val line = javaReader.readLine() ?: return@makeNative SLNil
	            return@makeNative SLString(line)
            }
            return@makeNative SLNil
        }

        natives.makeNative(
            stdlib("io::FileReader#readAllLines0"),
            Type.nullable(Type.ofArray(STRING)))
        {
                vm, args, typeArgs, receiver ->
            val javaReader = SLClassInstance.getFieldValue<BufferedReader>(receiver, "<stream>")
            protectedFrom<IOException>(vm, VMExceptions.IO_ERROR) {
                val line = javaReader.readLines()
                return@makeNative SLArrayObj.of(vm, STRING, *line.toTypedArray())
            }
            return@makeNative SLNil
        }

        natives.makeNative(
            stdlib("io::FileWriter#open"),
            NIL, arrayOf(Type.ofObject(stdlib("io::File"))))
        {
                vm, args, typeArgs, receiver ->
            val writer = receiver!!.value as SLClassInstance
            val path = SLClassInstance.getFieldValue<String>(args[0], "path")

            protectedFrom<FileNotFoundException>(vm, VMExceptions.IO_ERROR) {
                writer.fields["<stream>"] = SLField(Type.UNKNOWN, SLForeignObject(BufferedWriter(FileWriter(path))))
            }

            return@makeNative SLNil
        }

        natives.makeNative(
            stdlib("io::FileWriter#close"),
            NIL
        )
        {
                vm, args, typeArgs, receiver ->
            val javaWriter = SLClassInstance.getFieldValue<BufferedReader>(receiver, "<stream>")
            protectedFrom<IOException>(vm, VMExceptions.IO_ERROR) {
                javaWriter.close()
                (receiver!!.value as SLClassInstance).fields["closed"]!!.value = SLBool.TRUE
            }
            return@makeNative SLNil
        }

        natives.makeNative(
            stdlib("io::FileWriter#write0"),
            NIL, arrayOf(STRING)
        )
        {
                vm, args, typeArgs, receiver ->
            val javaWriter = SLClassInstance.getFieldValue<BufferedWriter>(receiver, "<stream>")
            protectedFrom<IOException>(vm, VMExceptions.IO_ERROR) {
                javaWriter.write(args[0].value as String)
                return@makeNative SLNil
            }
            return@makeNative SLNil
        }
    }

    fun registerCore(natives: NativesContainer) {
        natives.defineNative(object : SLNativeFunction(
            "setClassLoader",
            NIL,
            arrayOf(Type.ofObject("sunlite::stdlib::loader::ClassLoader"))) {
            override fun call(
                vm: VM,
                args: Array<AnySLValue>,
                typeArgs: Array<SLType>,
                receiver: AnySLValue?
            ): AnySLValue {
                val arg = args[0]
                if(arg is SLNil){
                    vm.classLoader = null
                    vm.sunlite.printDebug("Class loader set to null from '${vm.frameStack.peek()}'!")
                    return SLNil
                }
                val obj = arg.value
                vm.typeChecker.checkType(Type.ofObject("sunlite::stdlib::loader::ClassLoader"), Type.fromValue(obj), true)
                vm.classLoader = obj as SLClassInstance
                if(vm.sunlite.debug) {
                    vm.sunlite.printDebug("Class loader set to '${Type.fromValue(obj)}' from '${vm.frameStack.peek()}'!")
                }
                return SLNil
            }
        })

        natives.defineNative(object : SLNativeFunction(
            "getClassLoader",
            Type.Union(listOf(Type.ofObject("sunlite::stdlib::loader::ClassLoader"), NIL))) {
            override fun call(
                vm: VM,
                args: Array<AnySLValue>,
                typeArgs: Array<SLType>,
                receiver: AnySLValue?
            ): AnySLValue {
                return vm.classLoader?.let { SLClassInstanceObj(it) } ?: SLNil
            }
        })

        natives.defineNative(object : SLNativeFunction("yield", NULLABLE_ANY, arrayOf(NULLABLE_ANY)) {
            override fun call(vm: VM, args: Array<AnySLValue>, typeArgs: Array<SLType>, receiver: AnySLValue?): AnySLValue {
                vm.yield(args[0])
                return SLNil
            }
        })

        natives.defineNative(object : SLNativeFunction("clock", DOUBLE) {
            override fun call(vm: VM, args: Array<AnySLValue>, typeArgs: Array<SLType>, receiver: AnySLValue?): AnySLValue {
                return SLDouble(System.currentTimeMillis().toDouble() / 1000)
            }
        })

        natives.defineNative(object : SLNativeFunction("str", STRING, arrayOf(NULLABLE_ANY)) {
            override fun call(vm: VM, args: Array<AnySLValue>, typeArgs: Array<SLType>, receiver: AnySLValue?): AnySLValue {
                return SLString(args[0].toString())
            }
        })

        natives.defineNative(object : SLNativeFunction("hash", INT, arrayOf(NULLABLE_ANY)) {
            override fun call(vm: VM, args: Array<AnySLValue>, typeArgs: Array<SLType>, receiver: AnySLValue?): AnySLValue {
                return SLInt(args[0].hashCode())
            }
        })

        natives.defineNative(object : SLNativeFunction("parseDouble", DOUBLE, arrayOf(STRING)) {
            override fun call(vm: VM, args: Array<AnySLValue>, typeArgs: Array<SLType>, receiver: AnySLValue?): AnySLValue {
                val s = (args[0] as SLString).value
                return SLDouble(s.toDouble())
            }
        })

        natives.defineNative(object : SLNativeFunction("parseInt", INT, arrayOf(STRING)) {
            override fun call(vm: VM, args: Array<AnySLValue>, typeArgs: Array<SLType>, receiver: AnySLValue?): AnySLValue {
                val s = (args[0] as SLString).value
                return SLInt(s.toInt())
            }
        })

        natives.defineNative(object : SLNativeFunction("ord", Type.SHORT, arrayOf(STRING)) {
            override fun call(vm: VM, args: Array<AnySLValue>, typeArgs: Array<SLType>, receiver: AnySLValue?): AnySLValue {
                return SLShort((args[0] as SLString).value.codePointAt(0).toShort())
            }
        })

        natives.defineNative(object : SLNativeFunction("chr", STRING, arrayOf(INT)) {
            override fun call(vm: VM, args: Array<AnySLValue>, typeArgs: Array<SLType>, receiver: AnySLValue?): AnySLValue {
                return SLString((args[0] as SLNumber).value.toInt().toChar().toString())
            }
        })

        natives.defineNative(object : SLNativeFunction("rand", INT, arrayOf(INT)) {
            override fun call(vm: VM, args: Array<AnySLValue>, typeArgs: Array<SLType>, receiver: AnySLValue?): AnySLValue {
                val number = (args[0] as SLNumber).value
                return SLInt(Random.nextInt(number.toInt()))
            }
        })


        natives.defineNative(object : SLNativeFunction("emptyArray", Type.ofArray(NULLABLE_ANY), arrayOf(INT), 1) {
            override fun call(
                vm: VM,
                args: Array<AnySLValue>,
                typeArgs: Array<SLType>,
                receiver: AnySLValue?
            ): AnySLValue {
                return SLArrayObj(SLArray((args[0] as SLNumber).value.toInt(), vm, typeArgs[0].value))
            }
        })

        natives.defineNative(object : SLNativeFunction("emptyTable", Type.ofTable(NULLABLE_ANY, NULLABLE_ANY), arrayOf(), 2) {
            override fun call(
                vm: VM,
                args: Array<AnySLValue>,
                typeArgs: Array<SLType>,
                receiver: AnySLValue?
            ): AnySLValue {
                return SLTableObj(SLTable(vm, typeArgs[0].value to typeArgs[1].value))
            }
        })

        natives.defineNative(object : SLNativeFunction("arrayOf", Type.ofArray(NULLABLE_ANY), arrayOf(), 1, true) {
            override fun call(
                vm: VM,
                args: Array<AnySLValue>,
                typeArgs: Array<SLType>,
                receiver: AnySLValue?
            ): AnySLValue {
                return SLArrayObj(SLArray(args.size, vm, typeArgs[0].value).overwrite(args))
            }
        })

        natives.defineNative(object : SLNativeFunction("tupleOf", TUPLE, arrayOf(), 0, true) {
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

        natives.defineNative(object : SLNativeFunction("resize", NIL, arrayOf(ARRAY, INT)) {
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

        natives.defineNative(object : SLNativeFunction("sizeOf", INT, arrayOf(Type.Union(ARRAY, Type.TABLE, TUPLE))) {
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

        natives.defineNative(object : SLNativeFunction("typeOf", STRING, arrayOf(NULLABLE_ANY)) {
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

        natives.defineNative(object : SLNativeFunction("launchArgs", Type.ofArray(STRING)) {
            override fun call(
                vm: VM,
                args: Array<AnySLValue>,
                typeArgs: Array<SLType>,
                receiver: AnySLValue?
            ): AnySLValue {
                return SLArrayObj(SLArray(vm.launchArgs.size, vm, STRING).overwrite(vm.launchArgs.map { SLString(it) }
                    .toTypedArray()))
            }
        })

        natives.defineNative(object : SLNativeFunction("cls", CLASS, arrayOf(OBJECT)) {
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

        natives.defineNative(object : SLNativeFunction("loadClass", Type.Union(listOf(NIL, CLASS)), arrayOf(
            STRING
        )) {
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
            Type.nullable(Type.ofFunction("", NIL, listOf())),
            arrayOf(STRING)) {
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
            Type.nullable(Type.ofFunction("", NIL, listOf())),
            arrayOf(Type.ofArray(BYTE))) {
            override fun call(
                vm: VM,
                args: Array<AnySLValue>,
                typeArgs: Array<SLType>,
                receiver: AnySLValue?
            ): AnySLValue {
                val bytes = (args[0].value as SLArray).internal().map { it.value as Byte }.toByteArray()
                return vm.load(bytes) ?: SLNil
            }
        })

        natives.defineNative(object : SLNativeFunction("getStacktrace", Type.ofArray(STRING), arrayOf(BOOLEAN)) {
            @Suppress("UNCHECKED_CAST")
            override fun call(
                vm: VM,
                args: Array<AnySLValue>,
                typeArgs: Array<SLType>,
                receiver: AnySLValue?
            ): AnySLValue {
                val trace = vm.getCurrentStacktrace((args[0] as SLBool).value)
                return SLArrayObj(SLArray(trace.size, vm, STRING).overwrite(trace as Array<AnySLValue>))
            }
        })

        natives.defineNative(object : SLNativeFunction("sunlite::stdlib::exception::Exception#getStacktrace", STRING) {
            override fun call(
                vm: VM,
                args: Array<AnySLValue>,
                typeArgs: Array<SLType>,
                receiver: AnySLValue?
            ): AnySLValue {
                return SLString(vm.getStacktrace(receiver as SLClassInstanceObj))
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
            arrayOf(STRING)) {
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
            Type.Union(listOf(STRING, NIL)),
            arrayOf(STRING, STRING)) {
            override fun call(vm: VM, args: Array<AnySLValue>, typeArgs: Array<SLType>, receiver: AnySLValue?): AnySLValue {
                vm.isType<String>(args[0])?.let { s -> vm.isType<String>(args[1])?.let { pattern ->
                    pattern.toRegex().find(s)?.let { return SLString(it.value) }
                    return SLNil
                } }
                return SLNil
            }
        })

        natives.defineNative(object : SLNativeFunction("sunlite::stdlib::string::Strings#len", INT, arrayOf(STRING)) {
            override fun call(vm: VM, args: Array<AnySLValue>, typeArgs: Array<SLType>, receiver: AnySLValue?): AnySLValue {
                val s = (args[0] as SLString).value
                return SLInt(s.length)
            }
        })

        natives.defineNative(object : SLNativeFunction("sunlite::stdlib::string::Strings#reverse",
            STRING, arrayOf(STRING)) {
            override fun call(vm: VM, args: Array<AnySLValue>, typeArgs: Array<SLType>, receiver: AnySLValue?): AnySLValue {
                val s = (args[0] as SLString).value
                return SLString(s.reversed())
            }
        })

        natives.defineNative(object : SLNativeFunction("sunlite::stdlib::string::Strings#sub",
            STRING, arrayOf(STRING, INT, INT)) {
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

        natives.defineNative(object : SLNativeFunction("sunlite::stdlib::string::Strings#repeat",
            STRING, arrayOf(STRING, INT, STRING)) {
            override fun call(vm: VM, args: Array<AnySLValue>, typeArgs: Array<SLType>, receiver: AnySLValue?): AnySLValue {
                val s = (args[0] as SLString).value
                val n = (args[1] as SLNumber).value.toInt()
                val separator = (args[2] as SLString).value
                return SLString(Array(n) { s }.joinToString(separator))
            }
        })

        natives.defineNative(object : SLNativeFunction("sunlite::stdlib::string::Strings#format",
            STRING, arrayOf(STRING, ARRAY)) {
            override fun call(vm: VM, args: Array<AnySLValue>, typeArgs: Array<SLType>, receiver: AnySLValue?): AnySLValue {
                val s = (args[0] as SLString).value
                val fmt = (args[1] as SLArrayObj).value.internal()
                return SLString(s.format(*fmt))
            }
        })

        natives.defineNative(object : SLNativeFunction("sunlite::stdlib::string::Strings#replace",
            STRING, arrayOf(STRING, STRING, STRING)) {
            override fun call(vm: VM, args: Array<AnySLValue>, typeArgs: Array<SLType>, receiver: AnySLValue?): AnySLValue {
                val s = (args[0] as SLString).value
                val replace = (args[0] as SLString).value
                val with = (args[0] as SLString).value
                return SLString(s.replace(replace, with))
            }
        })

        natives.defineNative(object : SLNativeFunction("sunlite::stdlib::string::Strings#trim", STRING,arrayOf(STRING)) {
            override fun call(vm: VM, args: Array<AnySLValue>, typeArgs: Array<SLType>, receiver: AnySLValue?): AnySLValue {
                val s = (args[0] as SLString).value
                return SLString(s.filterNot { it.isWhitespace() })
            }
        })

        natives.defineNative(object : SLNativeFunction("sunlite::stdlib::string::Strings#contains", BOOLEAN, arrayOf(
            STRING,
            STRING
        )) {
            override fun call(vm: VM, args: Array<AnySLValue>, typeArgs: Array<SLType>, receiver: AnySLValue?): AnySLValue {
                val s = (args[0] as SLString).value
                val s2 = (args[1] as SLString).value
                return SLBool.of(s.contains(s2))
            }
        })

        natives.defineNative(object : SLNativeFunction("sunlite::stdlib::string::Strings#at",
            STRING, arrayOf(STRING, INT)) {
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

        natives.makeNative(
            stdlib("string::Strings#split"),
            Type.ofArray(STRING),
            arrayOf(STRING, STRING, INT)
        ) {
                vm, args, typeArgs, receiver ->
            val s = (args[0] as SLString).value
            val pattern = (args[1] as SLString).value
            val index = (args[2] as SLInt).value
            return@makeNative SLArrayObj.of(vm, STRING, *s.split(pattern.toRegex(), index).toTypedArray())
        }
    }

    fun registerMath(natives: NativesContainer) {
        natives.defineNative(object : SLNativeFunction("abs", DOUBLE, arrayOf(DOUBLE)) {
            override fun call(vm: VM, args: Array<AnySLValue>, typeArgs: Array<SLType>, receiver: AnySLValue?): AnySLValue {
                val number = (args[0] as SLNumber).value
                return SLDouble(abs(number.toDouble()))
            }
        })

        natives.defineNative(object : SLNativeFunction("acos", DOUBLE, arrayOf(DOUBLE)) {
            override fun call(vm: VM, args: Array<AnySLValue>, typeArgs: Array<SLType>, receiver: AnySLValue?): AnySLValue {
                val number = (args[0] as SLNumber).value
                return SLDouble(acos(number.toDouble()))
            }
        })

        natives.defineNative(object : SLNativeFunction("asin", DOUBLE, arrayOf(DOUBLE)) {
            override fun call(vm: VM, args: Array<AnySLValue>, typeArgs: Array<SLType>, receiver: AnySLValue?): AnySLValue {
                val number = (args[0] as SLNumber).value
                return SLDouble(asin(number.toDouble()))
            }
        })

        natives.defineNative(object : SLNativeFunction("atan", DOUBLE, arrayOf(DOUBLE)) {
            override fun call(vm: VM, args: Array<AnySLValue>, typeArgs: Array<SLType>, receiver: AnySLValue?): AnySLValue {
                val number = (args[0] as SLNumber).value
                return SLDouble(atan(number.toDouble()))
            }
        })

        natives.defineNative(object : SLNativeFunction("atan2", DOUBLE, arrayOf(DOUBLE, DOUBLE)) {
            override fun call(vm: VM, args: Array<AnySLValue>, typeArgs: Array<SLType>, receiver: AnySLValue?): AnySLValue {
                val y = (args[0] as SLNumber).value
                val x = (args[1] as SLNumber).value
                return SLDouble(atan2(y.toDouble(), x.toDouble()))
            }
        })

        natives.defineNative(object : SLNativeFunction("ceil", DOUBLE, arrayOf(DOUBLE)) {
            override fun call(vm: VM, args: Array<AnySLValue>, typeArgs: Array<SLType>, receiver: AnySLValue?): AnySLValue {
                val number = (args[0] as SLNumber).value
                return SLDouble(ceil(number.toDouble()))
            }
        })

        natives.defineNative(object : SLNativeFunction("cos", DOUBLE, arrayOf(DOUBLE)) {
            override fun call(vm: VM, args: Array<AnySLValue>, typeArgs: Array<SLType>, receiver: AnySLValue?): AnySLValue {
                val number = (args[0] as SLNumber).value
                return SLDouble(cos(number.toDouble()))
            }
        })

        natives.defineNative(object : SLNativeFunction("deg", DOUBLE, arrayOf(DOUBLE)) {
            override fun call(vm: VM, args: Array<AnySLValue>, typeArgs: Array<SLType>, receiver: AnySLValue?): AnySLValue {
                val number = (args[0] as SLNumber).value
                return SLDouble(Math.toDegrees(number.toDouble()))
            }
        })

        natives.defineNative(object : SLNativeFunction("rad", DOUBLE, arrayOf(DOUBLE)) {
            override fun call(vm: VM, args: Array<AnySLValue>, typeArgs: Array<SLType>, receiver: AnySLValue?): AnySLValue {
                val number = (args[0] as SLNumber).value
                return SLDouble(Math.toRadians(number.toDouble()))
            }
        })

        natives.defineNative(object : SLNativeFunction("exp", DOUBLE, arrayOf(DOUBLE)) {
            override fun call(vm: VM, args: Array<AnySLValue>, typeArgs: Array<SLType>, receiver: AnySLValue?): AnySLValue {
                val number = (args[0] as SLNumber).value
                return SLDouble(exp(number.toDouble()))
            }
        })

        natives.defineNative(object : SLNativeFunction("floor", DOUBLE, arrayOf(DOUBLE)) {
            override fun call(vm: VM, args: Array<AnySLValue>, typeArgs: Array<SLType>, receiver: AnySLValue?): AnySLValue {
                val number = (args[0] as SLNumber).value
                return SLDouble(floor(number.toDouble()))
            }
        })

        natives.defineNative(object : SLNativeFunction("fmod", DOUBLE, arrayOf(DOUBLE, DOUBLE)) {
            override fun call(vm: VM, args: Array<AnySLValue>, typeArgs: Array<SLType>, receiver: AnySLValue?): AnySLValue {
                val x = (args[0] as SLNumber).value
                val y = (args[1] as SLNumber).value
                return SLDouble(Math.floorMod(x.toInt(), y.toInt()).toDouble())
            }
        })

        natives.defineNative(object : SLNativeFunction("log", DOUBLE, arrayOf(DOUBLE, DOUBLE)) {
            override fun call(vm: VM, args: Array<AnySLValue>, typeArgs: Array<SLType>, receiver: AnySLValue?): AnySLValue {
                val x = (args[0] as SLNumber).value
                val base = (args[1] as SLNumber).value
                return SLDouble(log(x.toDouble(), base.toDouble()))
            }
        })

        natives.defineNative(object : SLNativeFunction("max", DOUBLE, arrayOf(DOUBLE, DOUBLE)) {
            override fun call(vm: VM, args: Array<AnySLValue>, typeArgs: Array<SLType>, receiver: AnySLValue?): AnySLValue {
                val x = (args[0] as SLNumber).value
                val y = (args[1] as SLNumber).value
                return SLDouble(max(x.toDouble(), y.toDouble()))
            }
        })

        natives.defineNative(object : SLNativeFunction("min", DOUBLE, arrayOf(DOUBLE, DOUBLE)) {
            override fun call(vm: VM, args: Array<AnySLValue>, typeArgs: Array<SLType>, receiver: AnySLValue?): AnySLValue {
                val x = (args[0] as SLNumber).value
                val y = (args[1] as SLNumber).value
                return SLDouble(min(x.toDouble(), y.toDouble()))
            }
        })

        natives.defineNative(object : SLNativeFunction("pow", DOUBLE, arrayOf(DOUBLE, DOUBLE)) {
            override fun call(vm: VM, args: Array<AnySLValue>, typeArgs: Array<SLType>, receiver: AnySLValue?): AnySLValue {
                val x = (args[0] as SLNumber).value
                val y = (args[1] as SLNumber).value
                return SLDouble(x.toDouble().pow(y.toDouble()))
            }
        })

        natives.defineNative(object : SLNativeFunction("pi", DOUBLE) {
            override fun call(vm: VM, args: Array<AnySLValue>, typeArgs: Array<SLType>, receiver: AnySLValue?): AnySLValue {
                return SLDouble(Math.PI)
            }
        })

        natives.defineNative(object : SLNativeFunction("sin", DOUBLE, arrayOf(DOUBLE)) {
            override fun call(vm: VM, args: Array<AnySLValue>, typeArgs: Array<SLType>, receiver: AnySLValue?): AnySLValue {
                val number = (args[0] as SLNumber).value
                return SLDouble(sin(number.toDouble()))
            }
        })

        natives.defineNative(object : SLNativeFunction("sqrt", DOUBLE, arrayOf(DOUBLE)) {
            override fun call(vm: VM, args: Array<AnySLValue>, typeArgs: Array<SLType>, receiver: AnySLValue?): AnySLValue {
                val number = (args[0] as SLNumber).value
                return SLDouble(sqrt(number.toDouble()))
            }
        })

        natives.defineNative(object : SLNativeFunction("tan", DOUBLE, arrayOf(DOUBLE)) {
            override fun call(vm: VM, args: Array<AnySLValue>, typeArgs: Array<SLType>, receiver: AnySLValue?): AnySLValue {
                val number = (args[0] as SLNumber).value
                return SLDouble(tan(number.toDouble()))
            }
        })

        natives.defineNative(object : SLNativeFunction("exit", DOUBLE, arrayOf(INT)) {
            override fun call(vm: VM, args: Array<AnySLValue>, typeArgs: Array<SLType>, receiver: AnySLValue?): AnySLValue {
                val number = (args[0] as SLNumber).value
                exitProcess(number.toInt())
            }
        })

        natives.defineNative(object : SLNativeFunction("cosh", DOUBLE, arrayOf(DOUBLE)) {
            override fun call(vm: VM, args: Array<AnySLValue>, typeArgs: Array<SLType>, receiver: AnySLValue?): AnySLValue {
                val number = (args[0] as SLNumber).value
                return SLDouble(cosh(number.toDouble()))
            }
        })

        natives.defineNative(object : SLNativeFunction("sinh", DOUBLE, arrayOf(DOUBLE)) {
            override fun call(vm: VM, args: Array<AnySLValue>, typeArgs: Array<SLType>, receiver: AnySLValue?): AnySLValue {
                val number = (args[0] as SLNumber).value
                return SLDouble(sinh(number.toDouble()))
            }
        })

        natives.defineNative(object : SLNativeFunction("tanh", DOUBLE, arrayOf(DOUBLE)) {
            override fun call(vm: VM, args: Array<AnySLValue>, typeArgs: Array<SLType>, receiver: AnySLValue?): AnySLValue {
                val number = (args[0] as SLNumber).value
                return SLDouble(tanh(number.toDouble()))
            }
        })
    }

    fun registerReflect(natives: NativesContainer) {
        natives.defineNative(object : SLNativeFunction(
            "sunlite::stdlib::reflect::Reflect#getMethodNames",
            Type.ofArray(STRING),
            arrayOf(Type.Union(OBJECT, CLASS))) {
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
                return SLArrayObj(SLArray(array.size, vm, STRING).overwrite(array))
            }
        })
        natives.defineNative(object : SLNativeFunction("sunlite::stdlib::reflect::Reflect#getFieldNames",
            Type.ofArray(STRING),
            arrayOf(Type.Union(OBJECT, CLASS))) {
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
                return SLArrayObj(SLArray(array.size, vm, STRING).overwrite(array))
            }
        })
        natives.defineNative(object : SLNativeFunction("sunlite::stdlib::reflect::Reflect#getAnnotations",
            Type.ofArray(STRING),
            arrayOf(FUNCTION)) {
            override fun call(
                vm: VM,
                args: Array<AnySLValue>,
                typeArgs: Array<SLType>,
                receiver: AnySLValue?
            ): AnySLValue {
                val o = args[0]
                vm.typeChecker.checkType(FUNCTION, Type.fromValue(o.value), true)
                val func: SLFunction = when(o){
                    is SLClosureObj -> o.value.function
                    is SLBoundMethodObj -> o.value.method.function
                    else -> return SLNil
                }
                return SLArrayObj(SLArray(func.annotations.size, vm, STRING).overwrite(func.annotations.map { SLString(it) }.toTypedArray()))
            }
        })

        natives.defineNative(object : SLNativeFunction("sunlite::stdlib::reflect::Reflect#getMethod",
            Type.Union(listOf(FUNCTION, NIL)),
            arrayOf(Type.Union(OBJECT, CLASS), STRING)) {
            override fun call(
                vm: VM,
                args: Array<AnySLValue>,
                typeArgs: Array<SLType>,
                receiver: AnySLValue?
            ): AnySLValue {
                val clazz = args[0]
                val arg1 = args[1]
	            if (!vm.typeChecker.checkType(STRING, Type.fromValue(arg1), true)) {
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

        natives.defineNative(object : SLNativeFunction("sunlite::stdlib::reflect::Field#loadField", NIL) {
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
        natives.defineNative(object : SLNativeFunction("sunlite::stdlib::reflect::Field#get", NULLABLE_ANY,arrayOf(),1) {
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
        natives.defineNative(object : SLNativeFunction("sunlite::stdlib::reflect::Field#set", NIL,arrayOf(NULLABLE_ANY)) {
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